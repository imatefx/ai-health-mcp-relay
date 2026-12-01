package com.imatefx.healthmcp.relay.tools

import android.util.Log
import androidx.health.connect.client.aggregate.AggregateMetric
import androidx.health.connect.client.records.ActiveCaloriesBurnedRecord
import androidx.health.connect.client.records.DistanceRecord
import androidx.health.connect.client.records.ExerciseSessionRecord
import androidx.health.connect.client.records.HeartRateRecord
import androidx.health.connect.client.request.AggregateRequest
import androidx.health.connect.client.time.TimeRangeFilter
import com.imatefx.healthmcp.health.HealthType
import com.imatefx.healthmcp.health.RecordMapper
import com.imatefx.healthmcp.relay.tools.Schemas.dateRangeProps
import kotlinx.coroutines.CancellationException
import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.add
import kotlinx.serialization.json.addJsonObject
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.put
import kotlinx.serialization.json.putJsonArray

class ExerciseSessionsTool : HealthTool {
    override val name = "get_exercise_sessions"
    override val title = "Exercise sessions"
    override val description =
        "Workouts dated by local start date: exercise type (name and Health Connect int), title, local start/end, " +
            "durationMinutes, source app, plus best-effort distanceKm, activeKcal and heart rate avg/max " +
            "aggregated over the session's time window (de-duplicated across apps; omitted without permission). " +
            "Default last 14 days, max 366. At most $MAX_SESSIONS sessions (newest first); 'truncated' says if more exist."
    override val inputSchema: JsonObject = Schemas.obj { dateRangeProps(DEFAULT_DAYS, MAX_DAYS) }

    override suspend fun invoke(args: JsonObject, env: ToolEnv): JsonElement {
        val range = Args.dateRange(args, env.today, DEFAULT_DAYS, MAX_DAYS)
        val client = env.requireClient()
        env.require(HealthType.EXERCISE)
        val zone = env.timezone

        val read = client.readAll(
            ExerciseSessionRecord::class, range.startInstant(zone), range.endInstant(zone),
            limit = MAX_SESSIONS, ascending = false,
        )
        val metrics = buildSet<AggregateMetric<*>> {
            if (env.has(HealthType.DISTANCE)) add(DistanceRecord.DISTANCE_TOTAL)
            if (env.has(HealthType.ACTIVE_CALORIES)) add(ActiveCaloriesBurnedRecord.ACTIVE_CALORIES_TOTAL)
            if (env.has(HealthType.HEART_RATE)) {
                add(HeartRateRecord.BPM_AVG)
                add(HeartRateRecord.BPM_MAX)
            }
        }
        val skipped = listOf(HealthType.DISTANCE, HealthType.ACTIVE_CALORIES, HealthType.HEART_RATE).filterNot { env.has(it) }
        var aggregatesFailed: String? = null

        return buildJsonObject {
            put("from", range.from.toString())
            put("to", range.to.toString())
            put("timezone", zone.id)
            put("truncated", read.truncated)
            putJsonArray("skippedMetrics") { skipped.forEach { add(it.wireName) } }
            putJsonArray("sessions") {
                for (s in read.records) {
                    // Per-session aggregates are best effort: after the first failure (e.g. rate limit) stop trying.
                    val agg = if (metrics.isEmpty() || aggregatesFailed != null) null else try {
                        client.aggregate(AggregateRequest(metrics, TimeRangeFilter.between(s.startTime, s.endTime)))
                    } catch (e: CancellationException) {
                        throw e
                    } catch (e: Exception) {
                        Log.w(TAG, "Session aggregate failed", e)
                        aggregatesFailed = e.message ?: e::class.java.simpleName
                        null
                    }
                    addJsonObject {
                        put("date", s.startTime.atZone(zone).toLocalDate().toString())
                        put("exerciseType", s.exerciseType)
                        put("exerciseTypeName", RecordMapper.exerciseTypeName(s.exerciseType))
                        s.title?.let { put("title", it) }
                        put("start", Fmt.local(s.startTime, zone))
                        put("end", Fmt.local(s.endTime, zone))
                        put("durationMinutes", Fmt.minutes(s.startTime, s.endTime))
                        put("source", s.metadata.dataOrigin.packageName)
                        if (agg != null) {
                            agg[DistanceRecord.DISTANCE_TOTAL]?.let { put("distanceKm", Fmt.round(it.inKilometers)) }
                            agg[ActiveCaloriesBurnedRecord.ACTIVE_CALORIES_TOTAL]?.let { put("activeKcal", Fmt.round(it.inKilocalories, 0)) }
                            agg[HeartRateRecord.BPM_AVG]?.let { put("heartRateAvg", it) }
                            agg[HeartRateRecord.BPM_MAX]?.let { put("heartRateMax", it) }
                        }
                    }
                }
            }
            aggregatesFailed?.let { put("aggregateError", "Per-session metrics stopped after an error: $it") }
        }
    }

    private companion object {
        const val TAG = "ExerciseSessionsTool"
        const val DEFAULT_DAYS = 14L
        const val MAX_DAYS = 366L
        const val MAX_SESSIONS = 300
    }
}
