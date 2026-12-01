package com.imatefx.healthmcp.relay.tools

import androidx.health.connect.client.HealthConnectClient
import androidx.health.connect.client.aggregate.AggregateMetric
import androidx.health.connect.client.aggregate.AggregationResult
import androidx.health.connect.client.records.ActiveCaloriesBurnedRecord
import androidx.health.connect.client.records.DistanceRecord
import androidx.health.connect.client.records.ExerciseSessionRecord
import androidx.health.connect.client.records.HeartRateRecord
import androidx.health.connect.client.records.HydrationRecord
import androidx.health.connect.client.records.NutritionRecord
import androidx.health.connect.client.records.RestingHeartRateRecord
import androidx.health.connect.client.records.SleepSessionRecord
import androidx.health.connect.client.records.StepsRecord
import androidx.health.connect.client.records.TotalCaloriesBurnedRecord
import androidx.health.connect.client.request.AggregateGroupByPeriodRequest
import androidx.health.connect.client.request.AggregateRequest
import androidx.health.connect.client.time.TimeRangeFilter
import com.imatefx.healthmcp.health.HealthType
import com.imatefx.healthmcp.relay.tools.Schemas.dateRangeProps
import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.add
import kotlinx.serialization.json.addJsonObject
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.put
import kotlinx.serialization.json.putJsonArray
import java.time.LocalDate
import java.time.Period
import java.time.ZoneId

class DailySummariesTool : HealthTool {
    override val name = "get_daily_summaries"
    override val title = "Daily summaries"
    override val description =
        "Per local calendar day: steps, distanceKm, activeKcal, totalKcal, exerciseMinutes, sleepMinutes (sleep " +
            "sessions ending that day), heart rate min/avg/max, resting heart rate avg, hydrationLiters, " +
            "foodEnergyKcal, and the apps that contributed (dataOrigins). Totals come from Health Connect's " +
            "aggregate API, de-duplicated across apps by the user's app priority. Metrics without permission are " +
            "null and listed in skippedMetrics. Default last 7 days, max 92."
    override val inputSchema: JsonObject = Schemas.obj { dateRangeProps(DEFAULT_DAYS, MAX_DAYS) }

    override suspend fun invoke(args: JsonObject, env: ToolEnv): JsonElement {
        val range = Args.dateRange(args, env.today, DEFAULT_DAYS, MAX_DAYS)
        val client = env.requireClient()

        val metricTypes = listOf(
            HealthType.STEPS, HealthType.DISTANCE, HealthType.ACTIVE_CALORIES, HealthType.TOTAL_CALORIES,
            HealthType.EXERCISE, HealthType.SLEEP, HealthType.HEART_RATE, HealthType.RESTING_HEART_RATE,
            HealthType.HYDRATION, HealthType.NUTRITION,
        )
        val skipped = metricTypes.filterNot { env.has(it) }
        if (skipped.size == metricTypes.size) {
            throw ToolError("No permission for any daily summary metric (${metricTypes.joinToString { it.wireName }})")
        }

        val metrics = buildSet<AggregateMetric<*>> {
            if (env.has(HealthType.STEPS)) add(StepsRecord.COUNT_TOTAL)
            if (env.has(HealthType.DISTANCE)) add(DistanceRecord.DISTANCE_TOTAL)
            if (env.has(HealthType.ACTIVE_CALORIES)) add(ActiveCaloriesBurnedRecord.ACTIVE_CALORIES_TOTAL)
            if (env.has(HealthType.TOTAL_CALORIES)) add(TotalCaloriesBurnedRecord.ENERGY_TOTAL)
            if (env.has(HealthType.EXERCISE)) add(ExerciseSessionRecord.EXERCISE_DURATION_TOTAL)
            if (env.has(HealthType.HEART_RATE)) {
                add(HeartRateRecord.BPM_MIN)
                add(HeartRateRecord.BPM_AVG)
                add(HeartRateRecord.BPM_MAX)
            }
            if (env.has(HealthType.RESTING_HEART_RATE)) add(RestingHeartRateRecord.BPM_AVG)
            if (env.has(HealthType.HYDRATION)) add(HydrationRecord.VOLUME_TOTAL)
            if (env.has(HealthType.NUTRITION)) add(NutritionRecord.ENERGY_TOTAL)
        }
        val byDay: Map<LocalDate, AggregationResult> = if (metrics.isEmpty()) emptyMap() else {
            client.aggregateGroupByPeriod(
                AggregateGroupByPeriodRequest(
                    metrics = metrics,
                    timeRangeFilter = TimeRangeFilter.between(range.paddedStartLocal(), range.endLocal()),
                    timeRangeSlicer = Period.ofDays(1),
                )
            ).associate { it.startTime.toLocalDate() to it.result }
        }
        val sleep = if (env.has(HealthType.SLEEP)) sleepByEndDate(client, env.timezone, range) else emptyMap()

        return buildJsonObject {
            put("from", range.from.toString())
            put("to", range.to.toString())
            put("timezone", env.timezone.id)
            putJsonArray("skippedMetrics") { skipped.forEach { add(it.wireName) } }
            putJsonArray("days") {
                range.dates().forEach { day ->
                    val r = byDay[day]
                    val s = sleep[day]
                    addJsonObject {
                        put("date", day.toString())
                        put("steps", r?.get(StepsRecord.COUNT_TOTAL))
                        put("distanceKm", r?.get(DistanceRecord.DISTANCE_TOTAL)?.inKilometers?.let { Fmt.round(it) })
                        put("activeKcal", r?.get(ActiveCaloriesBurnedRecord.ACTIVE_CALORIES_TOTAL)?.inKilocalories?.let { Fmt.round(it, 0) })
                        put("totalKcal", r?.get(TotalCaloriesBurnedRecord.ENERGY_TOTAL)?.inKilocalories?.let { Fmt.round(it, 0) })
                        put("exerciseMinutes", r?.get(ExerciseSessionRecord.EXERCISE_DURATION_TOTAL)?.toMinutes())
                        put("sleepMinutes", s?.minutes)
                        put("heartRateMin", r?.get(HeartRateRecord.BPM_MIN))
                        put("heartRateAvg", r?.get(HeartRateRecord.BPM_AVG))
                        put("heartRateMax", r?.get(HeartRateRecord.BPM_MAX))
                        put("restingHeartRateAvg", r?.get(RestingHeartRateRecord.BPM_AVG))
                        put("hydrationLiters", r?.get(HydrationRecord.VOLUME_TOTAL)?.inLiters?.let { Fmt.round(it) })
                        put("foodEnergyKcal", r?.get(NutritionRecord.ENERGY_TOTAL)?.inKilocalories?.let { Fmt.round(it, 0) })
                        val origins = (r?.dataOrigins.orEmpty().map { it.packageName } + s?.origins.orEmpty()).toSortedSet()
                        putJsonArray("dataOrigins") { origins.forEach { add(it) } }
                    }
                }
            }
        }
    }

    private class SleepDay(val minutes: Long?, val origins: Set<String>)

    /**
     * Sleep sessions are dated by the local date they *end* on, so an overnight session counts for the
     * morning it ended. For each date we aggregate SLEEP_DURATION_TOTAL over the span of the sessions ending
     * that day, which keeps Health Connect's cross-app de-duplication.
     */
    private suspend fun sleepByEndDate(client: HealthConnectClient, zone: ZoneId, range: DateRange): Map<LocalDate, SleepDay> {
        val sessions = client.readAll(
            SleepSessionRecord::class,
            // A day early so sessions that start the night before `from` are included.
            range.from.minusDays(1).atStartOfDay(zone).toInstant(),
            range.endInstant(zone),
        ).records
        return sessions
            .groupBy { it.endTime.atZone(zone).toLocalDate() }
            .filterKeys { it in range }
            .mapValues { (_, daySessions) ->
                val result = client.aggregate(
                    AggregateRequest(
                        metrics = setOf(SleepSessionRecord.SLEEP_DURATION_TOTAL),
                        timeRangeFilter = TimeRangeFilter.between(
                            daySessions.minOf { it.startTime },
                            daySessions.maxOf { it.endTime },
                        ),
                    )
                )
                SleepDay(
                    minutes = result[SleepSessionRecord.SLEEP_DURATION_TOTAL]?.toMinutes(),
                    origins = result.dataOrigins.map { it.packageName }.toSet(),
                )
            }
    }

    private companion object {
        const val DEFAULT_DAYS = 7L
        const val MAX_DAYS = 92L
    }
}
