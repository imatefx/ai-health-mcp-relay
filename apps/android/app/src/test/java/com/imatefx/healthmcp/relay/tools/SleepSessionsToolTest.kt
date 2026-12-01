package com.imatefx.healthmcp.relay.tools

import androidx.health.connect.client.records.SleepSessionRecord
import androidx.health.connect.client.records.SleepSessionRecord.Companion.STAGE_TYPE_AWAKE
import androidx.health.connect.client.records.SleepSessionRecord.Companion.STAGE_TYPE_DEEP
import androidx.health.connect.client.records.SleepSessionRecord.Companion.STAGE_TYPE_LIGHT
import androidx.health.connect.client.records.SleepSessionRecord.Companion.STAGE_TYPE_REM
import com.imatefx.healthmcp.health.HealthType
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.jsonPrimitive
import kotlinx.serialization.json.long
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class SleepSessionsToolTest {
    private val tool = SleepSessionsTool()
    private val client = fakeClient()

    private fun stage(fromDate: String, from: String, toDate: String, to: String, type: Int) =
        SleepSessionRecord.Stage(at(fromDate, from), at(toDate, to), type)

    private val stagedNight = SleepSessionRecord(
        startTime = at("2026-11-29", "23:00"), startZoneOffset = OFFSET,
        endTime = at("2026-11-30", "07:00"), endZoneOffset = OFFSET,
        metadata = meta(),
        title = "Night",
        stages = listOf(
            stage("2026-11-29", "23:00", "2026-11-30", "01:00", STAGE_TYPE_LIGHT),
            stage("2026-11-30", "01:00", "2026-11-30", "02:30", STAGE_TYPE_DEEP),
            stage("2026-11-30", "02:30", "2026-11-30", "03:30", STAGE_TYPE_REM),
            stage("2026-11-30", "03:30", "2026-11-30", "03:45", STAGE_TYPE_AWAKE),
            stage("2026-11-30", "03:45", "2026-11-30", "07:00", STAGE_TYPE_LIGHT),
        ),
    )

    @Test
    fun stagedSessionHasStageMinutesAndAsleepExcludesAwake() {
        client.seed(stagedNight)
        val out = tool.run(testEnv(client), args("from" to "2026-11-30", "to" to "2026-11-30"))

        assertFalse(out.bool("truncated"))
        val s = out.objects("sessions").single()
        assertEquals("2026-11-30", s.str("date"))
        assertEquals("2026-11-29T23:00+05:30", s.str("start"))
        assertEquals("2026-11-30T07:00+05:30", s.str("end"))
        assertEquals(480L, s.long("inBedMinutes"))
        assertEquals(465L, s.long("asleepMinutes"))
        assertTrue(s.bool("stagesRecorded"))
        val stages = s.obj("stageMinutes").mapValues { it.value.jsonPrimitive.long }
        assertEquals(mapOf("light" to 315L, "deep" to 90L, "rem" to 60L, "awake" to 15L), stages)
        assertEquals("Night", s.str("title"))
        assertEquals(SHEALTH, s.str("source"))
    }

    @Test
    fun sessionWithoutStagesHasAsleepEqualToInBedAndNoStageObject() {
        client.seed(SleepSessionRecord(at("2026-11-30", "13:00"), OFFSET, at("2026-11-30", "13:50"), OFFSET, meta()))
        val s = tool.run(testEnv(client), args("from" to "2026-11-30", "to" to "2026-11-30")).objects("sessions").single()
        assertEquals(50L, s.long("inBedMinutes"))
        assertEquals(50L, s.long("asleepMinutes"))
        assertFalse(s.bool("stagesRecorded"))
        assertFalse("stageMinutes" in s)
        assertFalse("title" in s)
    }

    @Test
    fun sessionsAreDatedByLocalEndDateNotUtcOrStartDate() {
        client.seed(
            // Starts the evening before `from` and ends on `from`: belongs to `from`.
            SleepSessionRecord(at("2026-11-27", "22:30"), OFFSET, at("2026-11-28", "06:00"), OFFSET, meta()),
            // Ends 00:30 local on 11-29 (still 11-28 in UTC): belongs to 11-29.
            SleepSessionRecord(at("2026-11-28", "21:00"), OFFSET, at("2026-11-29", "00:30"), OFFSET, meta()),
            // Read window starts a day early, but this one ends before `from`: excluded.
            SleepSessionRecord(at("2026-11-27", "01:00"), OFFSET, at("2026-11-27", "05:00"), OFFSET, meta()),
            // Ends after `to`: excluded.
            SleepSessionRecord(at("2026-11-29", "23:00"), OFFSET, at("2026-11-30", "06:00"), OFFSET, meta()),
        )
        val out = tool.run(testEnv(client), args("from" to "2026-11-28", "to" to "2026-11-29"))
        val sessions = out.objects("sessions")
        assertEquals(listOf("2026-11-28", "2026-11-29"), sessions.map { it.str("date") })
        assertEquals("2026-11-27T22:30+05:30", sessions[0].str("start"))
        assertEquals("2026-11-29T00:30+05:30", sessions[1].str("end"))
    }

    @Test
    fun readStartsOneDayBeforeFromInLocalTime() {
        val reads = client.spyReads()
        tool.run(testEnv(client), args("from" to "2026-11-28", "to" to "2026-11-29"))
        val filter = reads.single().timeRangeFilter
        assertEquals(at("2026-11-27", "00:00"), filter.startTime)
        assertEquals(at("2026-11-30", "00:00"), filter.endTime)
    }

    @Test
    fun defaultsToSevenDaysAndRejectsMoreThanNinetyTwo() {
        val out = tool.run(testEnv(client))
        assertEquals("2026-11-25", out.str("from"))
        assertEquals("2026-12-01", out.str("to"))
        assertEquals(emptyList<JsonObject>(), out.objects("sessions"))
        assertToolError(tool, testEnv(client), args("from" to "2026-08-01", "to" to "2026-11-01"), "maximum for this tool is 92 days")
    }

    @Test
    fun missingSleepPermissionIsAClearError() {
        client.seed(stagedNight)
        assertToolError(
            tool, testEnv(client, granted = HealthType.entries.toSet() - HealthType.SLEEP), args(),
            "Permission for sleep data not granted on the phone",
        )
    }
}
