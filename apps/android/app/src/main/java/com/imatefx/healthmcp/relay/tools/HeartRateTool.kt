package com.imatefx.healthmcp.relay.tools

import androidx.health.connect.client.aggregate.AggregateMetric
import androidx.health.connect.client.records.HeartRateRecord
import androidx.health.connect.client.records.HeartRateVariabilityRmssdRecord
import androidx.health.connect.client.records.RestingHeartRateRecord
import androidx.health.connect.client.request.AggregateGroupByDurationRequest
import androidx.health.connect.client.request.AggregateGroupByPeriodRequest
import androidx.health.connect.client.time.TimeRangeFilter
import com.imatefx.healthmcp.health.HealthType
import com.imatefx.healthmcp.relay.tools.Schemas.dateRangeProps
import com.imatefx.healthmcp.relay.tools.Schemas.enumProp
import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.add
import kotlinx.serialization.json.addJsonObject
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.put
import kotlinx.serialization.json.putJsonArray
import java.time.Duration
import java.time.Period

class HeartRateTool : HealthTool {
    override val name = "get_heart_rate"
    override val title = "Heart rate"
    override val description =
        "Heart rate min/avg/max bpm per bucket (aggregate API, de-duplicated across apps). bucket=day (default): " +
            "one row per local date, default last 7 days, max 92. bucket=hour: one row per local hour labelled " +
            "YYYY-MM-DDTHH:00, default today only, max 7 days. Also returns per-day resting heart rate (avg) and " +
            "HRV RMSSD in ms (avg/min/max of readings) when permitted."
    override val inputSchema: JsonObject = Schemas.obj {
        dateRangeProps(DAY_DEFAULT, DAY_MAX, defaultLabel = "last 7 days for bucket=day, today for bucket=hour")
        enumProp("bucket", listOf("day", "hour"), "Aggregation bucket. hour allows at most 7 days.", default = "day")
    }

    override suspend fun invoke(args: JsonObject, env: ToolEnv): JsonElement {
        val bucket = Args.optEnum(args, "bucket", listOf("day", "hour"), "day")
        val range = if (bucket == "hour") {
            Args.dateRange(args, env.today, HOUR_DEFAULT, HOUR_MAX)
        } else {
            Args.dateRange(args, env.today, DAY_DEFAULT, DAY_MAX)
        }
        val client = env.requireClient()
        env.require(HealthType.HEART_RATE)
        val zone = env.timezone
        val hrMetrics = setOf<AggregateMetric<*>>(HeartRateRecord.BPM_MIN, HeartRateRecord.BPM_AVG, HeartRateRecord.BPM_MAX)

        val buckets = if (bucket == "hour") {
            client.aggregateGroupByDuration(
                AggregateGroupByDurationRequest(
                    metrics = hrMetrics,
                    // Padded one hour early for the same first-bucket quirk as paddedStartLocal().
                    timeRangeFilter = TimeRangeFilter.between(range.startInstant(zone).minus(Duration.ofHours(1)), range.endInstant(zone)),
                    timeRangeSlicer = Duration.ofHours(1),
                )
            ).filter { it.startTime.atZone(zone).toLocalDate() in range }
                .map { Fmt.hour(it.startTime, zone) to it.result }
        } else {
            client.aggregateGroupByPeriod(
                AggregateGroupByPeriodRequest(
                    metrics = hrMetrics,
                    timeRangeFilter = TimeRangeFilter.between(range.paddedStartLocal(), range.endLocal()),
                    timeRangeSlicer = Period.ofDays(1),
                )
            ).filter { it.startTime.toLocalDate() in range }
                .map { it.startTime.toLocalDate().toString() to it.result }
        }

        val resting = if (env.has(HealthType.RESTING_HEART_RATE)) {
            client.aggregateGroupByPeriod(
                AggregateGroupByPeriodRequest(
                    metrics = setOf(RestingHeartRateRecord.BPM_AVG),
                    timeRangeFilter = TimeRangeFilter.between(range.paddedStartLocal(), range.endLocal()),
                    timeRangeSlicer = Period.ofDays(1),
                )
            ).associate { it.startTime.toLocalDate() to it.result[RestingHeartRateRecord.BPM_AVG] }
        } else emptyMap()

        val hrv = if (env.has(HealthType.HRV_RMSSD)) {
            client.readAll(HeartRateVariabilityRmssdRecord::class, range.startInstant(zone), range.endInstant(zone))
                .records
                .groupBy({ it.time.atZone(zone).toLocalDate() }, { it.heartRateVariabilityMillis })
        } else emptyMap()

        return buildJsonObject {
            put("from", range.from.toString())
            put("to", range.to.toString())
            put("timezone", zone.id)
            put("bucket", bucket)
            putJsonArray("skippedMetrics") {
                if (!env.has(HealthType.RESTING_HEART_RATE)) add(HealthType.RESTING_HEART_RATE.wireName)
                if (!env.has(HealthType.HRV_RMSSD)) add(HealthType.HRV_RMSSD.wireName)
            }
            putJsonArray("heartRate") {
                buckets.forEach { (label, r) ->
                    val avg = r[HeartRateRecord.BPM_AVG] ?: return@forEach
                    addJsonObject {
                        put(if (bucket == "hour") "hour" else "date", label)
                        put("min", r[HeartRateRecord.BPM_MIN])
                        put("avg", avg)
                        put("max", r[HeartRateRecord.BPM_MAX])
                    }
                }
            }
            putJsonArray("daily") {
                range.dates().forEach { day ->
                    val rest = resting[day]
                    val values = hrv[day]
                    if (rest == null && values.isNullOrEmpty()) return@forEach
                    addJsonObject {
                        put("date", day.toString())
                        put("restingHeartRateAvg", rest)
                        if (!values.isNullOrEmpty()) {
                            put("hrvRmssdAvgMs", Fmt.round(values.average(), 1))
                            put("hrvRmssdMinMs", Fmt.round(values.min(), 1))
                            put("hrvRmssdMaxMs", Fmt.round(values.max(), 1))
                            put("hrvReadings", values.size)
                        }
                    }
                }
            }
        }
    }

    private companion object {
        const val DAY_DEFAULT = 7L
        const val DAY_MAX = 92L
        const val HOUR_DEFAULT = 1L
        const val HOUR_MAX = 7L
    }
}
