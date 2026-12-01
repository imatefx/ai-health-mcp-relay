package com.imatefx.healthmcp.relay.tools

import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonObjectBuilder
import kotlinx.serialization.json.add
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.put
import kotlinx.serialization.json.putJsonArray
import kotlinx.serialization.json.putJsonObject

/** JSON Schema builders for tool `inputSchema`s. */
object Schemas {

    fun obj(required: List<String> = emptyList(), properties: JsonObjectBuilder.() -> Unit): JsonObject =
        buildJsonObject {
            put("type", "object")
            putJsonObject("properties", properties)
            if (required.isNotEmpty()) putJsonArray("required") { required.forEach { add(it) } }
            put("additionalProperties", false)
        }

    fun JsonObjectBuilder.dateProp(name: String, description: String) {
        putJsonObject(name) {
            put("type", "string")
            put("format", "date")
            put("pattern", "^\\d{4}-\\d{2}-\\d{2}$")
            put("description", description)
        }
    }

    /** `from`/`to` properties with the default and maximum span spelled out for the model. */
    fun JsonObjectBuilder.dateRangeProps(defaultDays: Long, maxDays: Long, defaultLabel: String? = null) {
        val default = defaultLabel ?: "the last $defaultDays days ending today"
        dateProp("from", "First local date (inclusive, YYYY-MM-DD, phone's timezone). Default: $default. Max span $maxDays days.")
        dateProp("to", "Last local date (inclusive, YYYY-MM-DD). Default: today. If only 'to' is given, the default span ending on 'to' is used.")
    }

    fun JsonObjectBuilder.enumProp(name: String, values: List<String>, description: String, default: String? = null) {
        putJsonObject(name) {
            put("type", "string")
            putJsonArray("enum") { values.forEach { add(it) } }
            if (default != null) put("default", default)
            put("description", description)
        }
    }

    fun JsonObjectBuilder.intProp(name: String, min: Int, max: Int, default: Int, description: String) {
        putJsonObject(name) {
            put("type", "integer")
            put("minimum", min)
            put("maximum", max)
            put("default", default)
            put("description", description)
        }
    }
}
