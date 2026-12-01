package com.imatefx.healthmcp.relay.tools

import com.imatefx.healthmcp.health.HealthType
import com.imatefx.healthmcp.health.RecordMapper
import com.imatefx.healthmcp.relay.tools.Schemas.dateRangeProps
import com.imatefx.healthmcp.relay.tools.Schemas.enumProp
import com.imatefx.healthmcp.relay.tools.Schemas.intProp
import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.put
import kotlinx.serialization.json.putJsonArray

class RawRecordsTool : HealthTool {
    private val typeNames = HealthType.entries.map { it.wireName }

    override val name = "get_raw_records"
    override val title = "Raw Health Connect records"
    override val description =
        "Raw records of one type exactly as stored in Health Connect (UTC start/end, zoneOffset, source app, " +
            "type-specific data), oldest first. WARNING: raw records from different apps can overlap (e.g. Samsung " +
            "Health and Google Fit both writing steps) and must not be summed; use get_daily_summaries or the " +
            "other aggregate tools for totals. Default today only, max 31 days, limit default 100, max 500."
    override val inputSchema: JsonObject = Schemas.obj(required = listOf("type")) {
        enumProp("type", typeNames, "Record type.")
        dateRangeProps(DEFAULT_DAYS, MAX_DAYS, defaultLabel = "today")
        intProp("limit", 1, MAX_LIMIT, DEFAULT_LIMIT, "Maximum number of records to return.")
    }

    override suspend fun invoke(args: JsonObject, env: ToolEnv): JsonElement {
        val typeName = Args.requireEnum(args, "type", typeNames)
        val type = HealthType.entries.first { it.wireName == typeName }
        val range = Args.dateRange(args, env.today, DEFAULT_DAYS, MAX_DAYS)
        val limit = Args.optInt(args, "limit", DEFAULT_LIMIT, 1, MAX_LIMIT)
        val client = env.requireClient()
        env.require(type)
        val zone = env.timezone

        val read = client.readAll(type.recordClass, range.startInstant(zone), range.endInstant(zone), limit = limit)
        // Heart-rate series can be large; stop adding records before the result outgrows the size budget.
        var bytes = 0
        var sizeTruncated = false
        val records = mutableListOf<JsonObject>()
        for (record in read.records) {
            val json = RecordMapper.toJson(type, record)
            bytes += json.toString().length
            if (bytes > MAX_BYTES) {
                sizeTruncated = true
                break
            }
            records += json
        }
        return buildJsonObject {
            put("type", type.wireName)
            put("from", range.from.toString())
            put("to", range.to.toString())
            put("timezone", zone.id)
            put("count", records.size)
            put("truncated", read.truncated || sizeTruncated)
            if (sizeTruncated) put("note", "Stopped early to keep the result under ~400 KB; narrow the range or lower limit.")
            putJsonArray("records") { records.forEach { add(it) } }
        }
    }

    private companion object {
        const val DEFAULT_DAYS = 1L
        const val MAX_DAYS = 31L
        const val DEFAULT_LIMIT = 100
        const val MAX_LIMIT = 500
        const val MAX_BYTES = 400 * 1024
    }
}
