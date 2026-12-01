package com.imatefx.healthmcp.relay.tools

import androidx.health.connect.client.records.BodyFatRecord
import androidx.health.connect.client.records.HeightRecord
import androidx.health.connect.client.records.WeightRecord
import com.imatefx.healthmcp.health.HealthType
import com.imatefx.healthmcp.relay.tools.Schemas.dateRangeProps
import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.add
import kotlinx.serialization.json.addJsonObject
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.put
import kotlinx.serialization.json.putJsonArray

class BodyMeasurementsTool : HealthTool {
    override val name = "get_body_measurements"
    override val title = "Body measurements"
    override val description =
        "Individual weight (kg), body fat (percent) and height (meters) readings with local time and source " +
            "app. Default last 90 days, max 731. At most $DEFAULT_READ_LIMIT readings per kind; 'truncated' flags more."
    override val inputSchema: JsonObject = Schemas.obj { dateRangeProps(DEFAULT_DAYS, MAX_DAYS) }

    override suspend fun invoke(args: JsonObject, env: ToolEnv): JsonElement {
        val range = Args.dateRange(args, env.today, DEFAULT_DAYS, MAX_DAYS)
        val client = env.requireClient()
        val kinds = listOf(HealthType.WEIGHT, HealthType.BODY_FAT, HealthType.HEIGHT)
        if (kinds.none { env.has(it) }) {
            throw ToolError("Permission for weight, body_fat and height data not granted on the phone")
        }
        val zone = env.timezone
        val start = range.startInstant(zone)
        val end = range.endInstant(zone)

        return buildJsonObject {
            put("from", range.from.toString())
            put("to", range.to.toString())
            put("timezone", zone.id)
            putJsonArray("skipped") { kinds.filterNot { env.has(it) }.forEach { add(it.wireName) } }
            if (env.has(HealthType.WEIGHT)) {
                val read = client.readAll(WeightRecord::class, start, end)
                put("weightTruncated", read.truncated)
                putJsonArray("weight") {
                    read.records.forEach { r ->
                        addJsonObject {
                            put("time", Fmt.local(r.time, zone))
                            put("kg", Fmt.round(r.weight.inKilograms))
                            put("source", r.metadata.dataOrigin.packageName)
                        }
                    }
                }
            }
            if (env.has(HealthType.BODY_FAT)) {
                val read = client.readAll(BodyFatRecord::class, start, end)
                put("bodyFatTruncated", read.truncated)
                putJsonArray("bodyFat") {
                    read.records.forEach { r ->
                        addJsonObject {
                            put("time", Fmt.local(r.time, zone))
                            put("percent", Fmt.round(r.percentage.value, 1))
                            put("source", r.metadata.dataOrigin.packageName)
                        }
                    }
                }
            }
            if (env.has(HealthType.HEIGHT)) {
                val read = client.readAll(HeightRecord::class, start, end)
                put("heightTruncated", read.truncated)
                putJsonArray("height") {
                    read.records.forEach { r ->
                        addJsonObject {
                            put("time", Fmt.local(r.time, zone))
                            put("meters", Fmt.round(r.height.inMeters, 3))
                            put("source", r.metadata.dataOrigin.packageName)
                        }
                    }
                }
            }
        }
    }

    private companion object {
        const val DEFAULT_DAYS = 90L
        const val MAX_DAYS = 731L
    }
}
