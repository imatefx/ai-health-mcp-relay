package com.imatefx.healthmcp.relay.tools

import androidx.health.connect.client.records.SleepSessionRecord
import androidx.health.connect.client.request.ReadRecordsRequest
import androidx.health.connect.client.response.ReadRecordsResponse
import androidx.health.connect.client.testing.stubs.MutableStub
import com.imatefx.healthmcp.health.HealthConnectGateway.Availability
import com.imatefx.healthmcp.health.HealthPermissions
import com.imatefx.healthmcp.health.HealthType
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.runBlocking
import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.put
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertThrows
import org.junit.Assert.assertTrue
import org.junit.Test
import java.time.LocalDate
import java.time.ZoneId

class OverviewToolTest {
    private val tool = OverviewTool()

    @Test
    fun reportsDateZoneAvailabilityAndPermissionSplit() {
        val out = tool.run(
            testEnv(
                client = null,
                granted = setOf(HealthType.STEPS, HealthType.SLEEP),
                extraPermissions = setOf(HealthPermissions.BACKGROUND),
                backgroundReadAvailable = true,
                historyReadAvailable = true,
            )
        )
        assertEquals("2026-12-01", out.str("today"))
        assertEquals("Asia/Kolkata", out.str("timezone"))
        assertEquals("+05:30", out.str("utcOffset"))
        assertEquals("available", out.str("healthConnect"))
        assertEquals(listOf("steps", "sleep"), out.strings("granted"))
        assertEquals(HealthType.entries.map { it.wireName } - setOf("steps", "sleep"), out.strings("missing"))
        assertTrue(out.obj("backgroundRead").bool("available"))
        assertTrue(out.obj("backgroundRead").bool("granted"))
        assertTrue(out.obj("historyRead").bool("available"))
        assertFalse(out.obj("historyRead").bool("granted"))
        assertTrue(out.str("notes").contains("History permission not granted"))
    }

    @Test
    fun historyGrantChangesTheNote() {
        val out = tool.run(testEnv(extraPermissions = setOf(HealthPermissions.HISTORY)))
        assertTrue(out.obj("historyRead").bool("granted"))
        assertTrue(out.str("notes").contains("History permission granted: older data is readable."))
    }

    @Test
    fun availabilityStatesAreNamed() {
        assertEquals("unavailable", tool.run(testEnv(client = null, availability = Availability.UNAVAILABLE)).str("healthConnect"))
        assertEquals(
            "not_installed_or_update_required",
            tool.run(testEnv(client = null, availability = Availability.NOT_INSTALLED_OR_UPDATE_REQUIRED)).str("healthConnect"),
        )
    }

    @Test
    fun utcZoneUsesPlusZeroOffsetNotZ() {
        val out = tool.run(testEnv(zone = ZoneId.of("UTC"), today = LocalDate.of(2026, 6, 1)))
        assertEquals("+00:00", out.str("utcOffset"))
        assertEquals("UTC", out.str("timezone"))
    }
}

class ToolRegistryErrorMappingTest {
    private val sleep = SleepSessionsTool()

    private fun failingReads(error: Exception) = fakeClient().apply {
        overrides.readRecords = MutableStub<ReadRecordsRequest<*>, ReadRecordsResponse<*>>(defaultHandler = { throw error })
    }

    @Test
    fun securityExceptionBecomesPermissionGuidance() {
        val outcome = callTool(sleep, testEnv(failingReads(SecurityException("Caller doesn't have READ_SLEEP"))))
        assertTrue(outcome.isError)
        assertTrue(outcome.text, outcome.text.startsWith("Health Connect denied the read: Caller doesn't have READ_SLEEP."))
        assertTrue(outcome.text, outcome.text.contains("Access data in the background"))
    }

    @Test
    fun otherExceptionsNameTheTool() {
        val outcome = callTool(sleep, testEnv(failingReads(IllegalStateException("quota exceeded"))))
        assertTrue(outcome.isError)
        assertEquals("Health Connect error in get_sleep_sessions: quota exceeded", outcome.text)
    }

    @Test
    fun exceptionWithoutMessageUsesItsClassName() {
        val outcome = callTool(sleep, testEnv(failingReads(java.io.IOException())))
        assertEquals("Health Connect error in get_sleep_sessions: IOException", outcome.text)
    }

    private class FixedTool(override val name: String, private val body: suspend () -> JsonElement) : HealthTool {
        override val title = name
        override val description = name
        override val inputSchema: JsonObject = Schemas.obj { }
        override suspend fun invoke(args: JsonObject, env: ToolEnv): JsonElement = body()
    }

    @Test
    fun oversizedResultIsAnError() {
        val big = FixedTool("big") { buildJsonObject { put("blob", "x".repeat(ToolRegistry.MAX_RESULT_CHARS)) } }
        val outcome = runBlocking { ToolRegistry(listOf(big)).call("big", JsonObject(emptyMap())) { testEnv() } }
        assertTrue(outcome.isError)
        assertTrue(outcome.text, outcome.text.startsWith("Result too large (512 KiB)"))
    }

    @Test
    fun successIsCompactJson() {
        val ok = FixedTool("ok") { buildJsonObject { put("a", 1); put("b", JsonPrimitive("x")) } }
        val outcome = runBlocking { ToolRegistry(listOf(ok)).call("ok", JsonObject(emptyMap())) { testEnv() } }
        assertFalse(outcome.isError)
        assertEquals("""{"a":1,"b":"x"}""", outcome.text)
    }

    @Test
    fun cancellationPropagatesInsteadOfBecomingAnErrorResult() {
        val cancelled = FixedTool("slow") { throw CancellationException("call timeout") }
        assertThrows(CancellationException::class.java) {
            runBlocking { ToolRegistry(listOf(cancelled)).call("slow", JsonObject(emptyMap())) { testEnv() } }
        }
    }

    @Test
    fun envFactoryFailureIsAnErrorResult() {
        val outcome = runBlocking { ToolRegistry().call(sleep.name, JsonObject(emptyMap())) { throw IllegalStateException("binder died") } }
        assertTrue(outcome.isError)
        assertEquals("Health Connect error in get_sleep_sessions: binder died", outcome.text)
    }

    @Test
    fun duplicateToolNamesAreRejected() {
        assertThrows(IllegalArgumentException::class.java) { ToolRegistry(listOf(OverviewTool(), OverviewTool())) }
    }

    @Test
    fun recordsPassThroughWhenClientWorks() {
        val client = fakeClient()
        client.seed(SleepSessionRecord(at("2026-11-30", "01:00"), OFFSET, at("2026-11-30", "07:00"), OFFSET, meta()))
        val outcome = callTool(sleep, testEnv(client), args("from" to "2026-11-30", "to" to "2026-11-30"))
        assertFalse(outcome.text, outcome.isError)
        assertTrue(outcome.text, outcome.text.contains("\"inBedMinutes\":360"))
    }
}

class ToolEnvAndFormattingTest {
    @Test
    fun requireClientExplainsWhyHealthConnectIsMissing() {
        val notInstalled = assertThrows(ToolError::class.java) { testEnv(client = null, availability = Availability.NOT_INSTALLED_OR_UPDATE_REQUIRED).requireClient() }
        assertEquals("Health Connect is not installed or needs an update on the phone", notInstalled.message)
        val unavailable = assertThrows(ToolError::class.java) { testEnv(client = null, availability = Availability.UNAVAILABLE).requireClient() }
        assertEquals("Health Connect is not available on the phone", unavailable.message)
    }

    @Test
    fun permissionChecksUseReadPermissionStrings() {
        val env = testEnv(granted = setOf(HealthType.WEIGHT), extraPermissions = setOf(HealthPermissions.HISTORY))
        assertTrue(env.has(HealthType.WEIGHT))
        assertFalse(env.has(HealthType.HEIGHT))
        assertTrue(env.historyReadGranted)
        assertFalse(env.backgroundReadGranted)
        val e = assertThrows(ToolError::class.java) { env.require(HealthType.HEIGHT) }
        assertEquals("Permission for height data not granted on the phone", e.message)
        assertEquals("android.permission.health.READ_HEIGHT", HealthType.HEIGHT.readPermission)
    }

    @Test
    fun permissionLabels() {
        assertEquals("steps", HealthPermissions.label(HealthType.STEPS.readPermission))
        assertEquals("background read", HealthPermissions.label(HealthPermissions.BACKGROUND))
        assertEquals("history read (> 30 days)", HealthPermissions.label(HealthPermissions.HISTORY))
        assertEquals("READ_SOMETHING_NEW", HealthPermissions.label("android.permission.health.READ_SOMETHING_NEW"))
        assertEquals(HealthType.entries.size, HealthPermissions.dataPermissions.size)
    }

    @Test
    fun formatting() {
        val t = at("2026-11-30", "23:10").plusSeconds(42)
        assertEquals("2026-11-30T23:10+05:30", Fmt.local(t, ZONE))
        assertEquals("2026-11-30T23:00", Fmt.hour(t, ZONE))
        assertEquals("2026-11-30T17:00", Fmt.hour(t, ZoneId.of("UTC")))
        assertEquals(89L, Fmt.minutes(t, t.plusSeconds(89 * 60 + 59)))
        assertEquals(1.24, Fmt.round(1.235000001), 0.0)
        assertEquals(2.0, Fmt.round(1.5, 0), 0.0)
        assertEquals(-1.0, Fmt.round(-1.4, 0), 0.0)
    }

    @Test
    fun dateRangeHelpers() {
        val r = DateRange(LocalDate.of(2026, 11, 29), LocalDate.of(2026, 11, 30))
        assertEquals(2L, r.days)
        assertEquals(listOf(LocalDate.of(2026, 11, 29), LocalDate.of(2026, 11, 30)), r.dates())
        assertEquals(at("2026-11-29", "00:00"), r.startInstant(ZONE))
        assertEquals(at("2026-12-01", "00:00"), r.endInstant(ZONE))
        assertEquals(LocalDate.of(2026, 11, 28).atStartOfDay(), r.paddedStartLocal())
        assertEquals(LocalDate.of(2026, 12, 1).atStartOfDay(), r.endLocal())
        assertTrue(LocalDate.of(2026, 11, 30) in r)
        assertFalse(LocalDate.of(2026, 12, 1) in r)
        assertFalse(LocalDate.of(2026, 11, 28) in r)
    }
}
