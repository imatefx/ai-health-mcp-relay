package com.imatefx.healthmcp.relay.tools

import androidx.health.connect.client.records.SleepSessionRecord
import com.imatefx.healthmcp.health.HealthType
import com.imatefx.healthmcp.relay.tools.Schemas.dateRangeProps
import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.addJsonObject
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.put
import kotlinx.serialization.json.putJsonArray
import kotlinx.serialization.json.putJsonObject

class SleepSessionsTool : HealthTool {
    override val name = "get_sleep_sessions"
    override val title = "Sleep sessions"
    override val description =
        "Sleep sessions dated by the local date they end on (a night ending this morning is today's). Each has " +
            "local start/end, inBedMinutes, asleepMinutes (in bed minus awake/awake_in_bed/out_of_bed stages when " +
            "stages exist, otherwise equal to inBed), minutes per stage (awake, sleeping, out_of_bed, light, deep, " +
            "rem, awake_in_bed, unknown) and the source app. Several apps may record the same night; check " +
            "'source'. Default last 7 days, max 92."
    override val inputSchema: JsonObject = Schemas.obj { dateRangeProps(DEFAULT_DAYS, MAX_DAYS) }

    override suspend fun invoke(args: JsonObject, env: ToolEnv): JsonElement {
        val range = Args.dateRange(args, env.today, DEFAULT_DAYS, MAX_DAYS)
        val client = env.requireClient()
        env.require(HealthType.SLEEP)
        val zone = env.timezone

        val read = client.readAll(
            SleepSessionRecord::class,
            range.from.minusDays(1).atStartOfDay(zone).toInstant(),
            range.endInstant(zone),
        )
        val sessions = read.records.filter { it.endTime.atZone(zone).toLocalDate() in range }

        return buildJsonObject {
            put("from", range.from.toString())
            put("to", range.to.toString())
            put("timezone", zone.id)
            put("truncated", read.truncated)
            putJsonArray("sessions") {
                sessions.forEach { s ->
                    val b = SleepMath.breakdown(
                        s.startTime, s.endTime,
                        s.stages.map { StageSpan(it.startTime, it.endTime, it.stage) },
                    )
                    addJsonObject {
                        put("date", s.endTime.atZone(zone).toLocalDate().toString())
                        put("start", Fmt.local(s.startTime, zone))
                        put("end", Fmt.local(s.endTime, zone))
                        put("inBedMinutes", b.inBedMinutes)
                        put("asleepMinutes", b.asleepMinutes)
                        put("stagesRecorded", b.hasStages)
                        if (b.hasStages) putJsonObject("stageMinutes") { b.stageMinutes.forEach { (k, v) -> put(k, v) } }
                        s.title?.let { put("title", it) }
                        put("source", s.metadata.dataOrigin.packageName)
                    }
                }
            }
        }
    }

    private companion object {
        const val DEFAULT_DAYS = 7L
        const val MAX_DAYS = 92L
    }
}
