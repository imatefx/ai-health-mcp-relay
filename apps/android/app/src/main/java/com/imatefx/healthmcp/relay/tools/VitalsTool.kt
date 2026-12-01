package com.imatefx.healthmcp.relay.tools

import androidx.health.connect.client.records.BloodPressureRecord
import androidx.health.connect.client.records.OxygenSaturationRecord
import com.imatefx.healthmcp.health.HealthType
import com.imatefx.healthmcp.health.RecordMapper
import com.imatefx.healthmcp.relay.tools.Schemas.dateRangeProps
import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.add
import kotlinx.serialization.json.addJsonObject
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.put
import kotlinx.serialization.json.putJsonArray

class VitalsTool : HealthTool {
    override val name = "get_vitals"
    override val title = "Vitals (SpO2, blood pressure)"
    override val description =
        "Individual oxygen saturation (percent) and blood pressure (systolic/diastolic mmHg, body position, " +
            "measurement location) readings with local time and source app. Default last 30 days, max 366. " +
            "At most $DEFAULT_READ_LIMIT readings per kind (oldest first); 'truncated' flags more."
    override val inputSchema: JsonObject = Schemas.obj { dateRangeProps(DEFAULT_DAYS, MAX_DAYS) }

    override suspend fun invoke(args: JsonObject, env: ToolEnv): JsonElement {
        val range = Args.dateRange(args, env.today, DEFAULT_DAYS, MAX_DAYS)
        val client = env.requireClient()
        if (!env.has(HealthType.OXYGEN_SATURATION) && !env.has(HealthType.BLOOD_PRESSURE)) {
            throw ToolError("Permission for oxygen_saturation and blood_pressure data not granted on the phone")
        }
        val zone = env.timezone
        val start = range.startInstant(zone)
        val end = range.endInstant(zone)

        return buildJsonObject {
            put("from", range.from.toString())
            put("to", range.to.toString())
            put("timezone", zone.id)
            putJsonArray("skipped") {
                if (!env.has(HealthType.OXYGEN_SATURATION)) add(HealthType.OXYGEN_SATURATION.wireName)
                if (!env.has(HealthType.BLOOD_PRESSURE)) add(HealthType.BLOOD_PRESSURE.wireName)
            }
            if (env.has(HealthType.OXYGEN_SATURATION)) {
                val read = client.readAll(OxygenSaturationRecord::class, start, end)
                put("oxygenSaturationTruncated", read.truncated)
                putJsonArray("oxygenSaturation") {
                    read.records.forEach { r ->
                        addJsonObject {
                            put("time", Fmt.local(r.time, zone))
                            put("percent", Fmt.round(r.percentage.value, 1))
                            put("source", r.metadata.dataOrigin.packageName)
                        }
                    }
                }
            }
            if (env.has(HealthType.BLOOD_PRESSURE)) {
                val read = client.readAll(BloodPressureRecord::class, start, end)
                put("bloodPressureTruncated", read.truncated)
                putJsonArray("bloodPressure") {
                    read.records.forEach { r ->
                        addJsonObject {
                            put("time", Fmt.local(r.time, zone))
                            put("systolic", Fmt.round(r.systolic.inMillimetersOfMercury, 0))
                            put("diastolic", Fmt.round(r.diastolic.inMillimetersOfMercury, 0))
                            put("bodyPosition", RecordMapper.bodyPositionName(r.bodyPosition))
                            put("measurementLocation", RecordMapper.measurementLocationName(r.measurementLocation))
                            put("source", r.metadata.dataOrigin.packageName)
                        }
                    }
                }
            }
        }
    }

    private companion object {
        const val DEFAULT_DAYS = 30L
        const val MAX_DAYS = 366L
    }
}
