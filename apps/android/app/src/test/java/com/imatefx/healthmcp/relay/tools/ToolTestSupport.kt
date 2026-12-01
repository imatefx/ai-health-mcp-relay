package com.imatefx.healthmcp.relay.tools

import androidx.health.connect.client.HealthConnectClient
import androidx.health.connect.client.aggregate.AggregateMetric
import androidx.health.connect.client.aggregate.AggregationResult
import androidx.health.connect.client.aggregate.AggregationResultGroupedByDuration
import androidx.health.connect.client.aggregate.AggregationResultGroupedByPeriod
import androidx.health.connect.client.records.Record
import androidx.health.connect.client.records.metadata.DataOrigin
import androidx.health.connect.client.records.metadata.Metadata
import androidx.health.connect.client.request.AggregateGroupByDurationRequest
import androidx.health.connect.client.request.AggregateGroupByPeriodRequest
import androidx.health.connect.client.request.AggregateRequest
import androidx.health.connect.client.request.ReadRecordsRequest
import androidx.health.connect.client.response.ReadRecordsResponse
import androidx.health.connect.client.testing.FakeHealthConnectClient
import androidx.health.connect.client.testing.stubs.MutableStub
import androidx.health.connect.client.time.TimeRangeFilter
import com.imatefx.healthmcp.health.HealthConnectGateway.Availability
import com.imatefx.healthmcp.health.HealthType
import kotlinx.coroutines.runBlocking
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.JsonNull
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.double
import kotlinx.serialization.json.jsonArray
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import kotlinx.serialization.json.long
import org.junit.Assert.assertTrue
import org.junit.Assert.fail
import java.time.Clock
import java.time.Instant
import java.time.LocalDate
import java.time.LocalDateTime
import java.time.ZoneId
import java.time.ZoneOffset
import androidx.health.connect.client.testing.AggregationResult as fakeAggregation

/*
 * Shared fixtures for the JVM tool tests. Tools run against androidx.health.connect:connect-testing's
 * FakeHealthConnectClient through the production ToolEnv seam; aggregate calls are answered by stubs that
 * record every request so tests can assert on the exact time ranges the tools ask for.
 */

/** A non-UTC zone with a half-hour offset catches local-vs-UTC date mistakes. */
val ZONE: ZoneId = ZoneId.of("Asia/Kolkata")
val OFFSET: ZoneOffset = ZoneOffset.ofHoursMinutes(5, 30)
val TODAY: LocalDate = LocalDate.of(2026, 12, 1)
const val SHEALTH = "com.sec.android.app.shealth"
const val FIT = "com.google.android.apps.fitness"

/** Fixed clock so `lastModified` stamped by the fake is deterministic. */
val FIXED_CLOCK: Clock = Clock.fixed(Instant.parse("2026-12-01T06:00:00Z"), ZoneOffset.UTC)

fun fakeClient(packageName: String = SHEALTH) = FakeHealthConnectClient(packageName = packageName, clock = FIXED_CLOCK)

fun testEnv(
    client: HealthConnectClient? = fakeClient(),
    granted: Set<HealthType> = HealthType.entries.toSet(),
    extraPermissions: Set<String> = emptySet(),
    availability: Availability = Availability.AVAILABLE,
    today: LocalDate = TODAY,
    zone: ZoneId = ZONE,
    backgroundReadAvailable: Boolean = false,
    historyReadAvailable: Boolean = false,
) = ToolEnv(
    availability = availability,
    client = client,
    granted = granted.map { it.readPermission }.toSet() + extraPermissions,
    timezone = zone,
    today = today,
    backgroundReadAvailable = backgroundReadAvailable,
    historyReadAvailable = historyReadAvailable,
)

/** Local wall-clock instant in [ZONE], e.g. `at("2026-11-30", "07:15")`. */
fun at(date: String, time: String): Instant = LocalDateTime.parse("${date}T$time").atZone(ZONE).toInstant()

fun meta(): Metadata = Metadata.manualEntry()

fun args(vararg pairs: Pair<String, Any?>): JsonObject = JsonObject(
    pairs.associate { (k, v) ->
        k to when (v) {
            null -> JsonNull
            is String -> JsonPrimitive(v)
            is Number -> JsonPrimitive(v)
            is Boolean -> JsonPrimitive(v)
            else -> error("unsupported arg $v")
        }
    }
)

fun HealthTool.run(env: ToolEnv, args: JsonObject = JsonObject(emptyMap())): JsonObject =
    runBlocking { invoke(args, env).jsonObject }

/** Runs [tool] through the registry, i.e. exactly as a relay `call` would. */
fun callTool(tool: HealthTool, env: ToolEnv, args: JsonObject = JsonObject(emptyMap())): ToolOutcome =
    runBlocking { ToolRegistry().call(tool.name, args) { env } }

/** Asserts the call surfaces as an MCP `isError` result whose text contains every fragment. */
fun assertToolError(tool: HealthTool, env: ToolEnv, args: JsonObject, vararg fragments: String): String {
    val outcome = callTool(tool, env, args)
    assertTrue("expected isError, got: ${outcome.text}", outcome.isError)
    fragments.forEach { assertTrue("'${outcome.text}' should contain '$it'", outcome.text.contains(it)) }
    return outcome.text
}

fun FakeHealthConnectClient.seed(vararg records: Record) = runBlocking { insertRecords(records.toList()) }
fun FakeHealthConnectClient.seed(records: List<Record>) = runBlocking { insertRecords(records) }

// --- JSON accessors -------------------------------------------------------------------------------

fun JsonObject.str(key: String): String = this[key]!!.jsonPrimitive.content
fun JsonObject.long(key: String): Long = this[key]!!.jsonPrimitive.long
fun JsonObject.dbl(key: String): Double = this[key]!!.jsonPrimitive.double
fun JsonObject.bool(key: String): Boolean = this[key]!!.jsonPrimitive.content.toBooleanStrict()
fun JsonObject.isJsonNull(key: String): Boolean = key in this && this[key] is JsonNull
fun JsonObject.objects(key: String): List<JsonObject> = this[key]!!.jsonArray.map { it.jsonObject }
fun JsonObject.strings(key: String): List<String> = (this[key] as JsonArray).map { it.jsonPrimitive.content }
fun JsonObject.obj(key: String): JsonObject = this[key]!!.jsonObject
fun JsonElement.o(): JsonObject = jsonObject

// --- Request introspection --------------------------------------------------------------------------

/**
 * The aggregate request classes keep their fields `internal` to connect-client, so the tests read them through
 * the generated (name-mangled) getters. Fails loudly if a library upgrade renames them.
 */
@Suppress("UNCHECKED_CAST")
fun <T> Any.internalProperty(name: String): T {
    val getter = "get" + name.replaceFirstChar { it.uppercase() }
    val method = javaClass.methods.firstOrNull { it.name == getter || it.name.startsWith("$getter$") }
        ?: fail("No getter for '$name' on ${javaClass.name}") as Nothing
    return method.invoke(this) as T
}

val AggregateGroupByPeriodRequest.filter: TimeRangeFilter get() = internalProperty("timeRangeFilter")
val AggregateGroupByPeriodRequest.metricSet: Set<AggregateMetric<*>> get() = internalProperty("metrics")
val AggregateGroupByPeriodRequest.slicer: java.time.Period get() = internalProperty("timeRangeSlicer")
val AggregateGroupByDurationRequest.filter: TimeRangeFilter get() = internalProperty("timeRangeFilter")
val AggregateGroupByDurationRequest.metricSet: Set<AggregateMetric<*>> get() = internalProperty("metrics")
val AggregateGroupByDurationRequest.slicer: java.time.Duration get() = internalProperty("timeRangeSlicer")
val AggregateRequest.filter: TimeRangeFilter get() = internalProperty("timeRangeFilter")
val AggregateRequest.metricSet: Set<AggregateMetric<*>> get() = internalProperty("metrics")

/** Builds an [AggregationResult] with connect-testing's helper (handles unit conversion per metric). */
@Suppress("UNCHECKED_CAST")
fun aggregation(values: Map<AggregateMetric<*>, Any>, origins: Set<String> = emptySet()): AggregationResult =
    fakeAggregation(
        dataOrigins = origins.map { DataOrigin(it) }.toSet(),
        metrics = values as Map<AggregateMetric<Any>, Any>,
    )

/**
 * Emulates `aggregateGroupByPeriod` with one-day buckets covering the request's local range, returning only the
 * metrics that were requested. It also reproduces the Health Connect quirk seen on a Galaxy S23: records that
 * start exactly at the filter start (Samsung Health's whole-day records) are left out of the FIRST bucket, so
 * that bucket comes back empty. A tool that does not pad its start therefore loses its first day.
 */
class DailyAggregates(
    private val reproduceFirstBucketQuirk: Boolean = true,
    private val perDay: (LocalDate) -> Pair<Map<AggregateMetric<*>, Any>, Set<String>>?,
) {
    val requests = mutableListOf<AggregateGroupByPeriodRequest>()

    fun installOn(client: FakeHealthConnectClient): DailyAggregates {
        client.overrides.aggregateGroupByPeriod = MutableStub(defaultHandler = { req -> requests += req; respond(req) })
        return this
    }

    private fun respond(req: AggregateGroupByPeriodRequest): List<AggregationResultGroupedByPeriod> {
        val filter = req.filter
        var day = filter.localStartTime!!.toLocalDate()
        val end = filter.localEndTime!!.toLocalDate()
        val out = mutableListOf<AggregationResultGroupedByPeriod>()
        var first = true
        while (day.isBefore(end)) {
            // Like Health Connect, days without data produce no bucket at all.
            val data = perDay(day)
            if (data != null) {
                val result = if (first && reproduceFirstBucketQuirk) {
                    aggregation(emptyMap())
                } else {
                    aggregation(data.first.filterKeys { it in req.metricSet }, data.second)
                }
                out += AggregationResultGroupedByPeriod(result, day.atStartOfDay(), day.plusDays(1).atStartOfDay())
            }
            first = false
            day = day.plusDays(1)
        }
        return out
    }
}

/** Same as [DailyAggregates] for hourly `aggregateGroupByDuration` buckets (instant based). */
class HourlyAggregates(private val perHour: (Instant) -> Map<AggregateMetric<*>, Any>?) {
    val requests = mutableListOf<AggregateGroupByDurationRequest>()

    fun installOn(client: FakeHealthConnectClient): HourlyAggregates {
        client.overrides.aggregateGroupByDuration = MutableStub(defaultHandler = { req -> requests += req; respond(req) })
        return this
    }

    private fun respond(req: AggregateGroupByDurationRequest): List<AggregationResultGroupedByDuration> {
        val filter = req.filter
        var t = filter.startTime!!
        val out = mutableListOf<AggregationResultGroupedByDuration>()
        var first = true
        while (t.isBefore(filter.endTime!!)) {
            val data = perHour(t)
            if (data != null) {
                val result = if (first) aggregation(emptyMap()) else aggregation(data.filterKeys { it in req.metricSet })
                out += AggregationResultGroupedByDuration(result, t, t.plusSeconds(3600), OFFSET)
            }
            first = false
            t = t.plusSeconds(3600)
        }
        return out
    }
}

/** Records every `aggregate` request and answers with [answer]. */
class Aggregates(private val answer: (AggregateRequest) -> AggregationResult) {
    val requests = mutableListOf<AggregateRequest>()

    fun installOn(client: FakeHealthConnectClient): Aggregates {
        client.overrides.aggregate = MutableStub(defaultHandler = { req -> requests += req; answer(req) })
        return this
    }
}

/** Spies on `readRecords` without changing the fake's behaviour (a null stub answer falls through). */
fun FakeHealthConnectClient.spyReads(): MutableList<ReadRecordsRequest<*>> {
    val seen = mutableListOf<ReadRecordsRequest<*>>()
    overrides.readRecords = MutableStub<ReadRecordsRequest<*>, ReadRecordsResponse<*>>(defaultHandler = { seen += it; null })
    return seen
}
