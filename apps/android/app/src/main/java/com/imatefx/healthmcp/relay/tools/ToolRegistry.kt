package com.imatefx.healthmcp.relay.tools

import android.util.Log
import kotlinx.coroutines.CancellationException
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.put
import kotlinx.serialization.json.putJsonObject

/** Outcome of one tool call: [text] is the single MCP text content item. */
data class ToolOutcome(val text: String, val isError: Boolean)

/** All phone tools: produces the `hello.tools` manifest and dispatches `call`s. */
class ToolRegistry(val tools: List<HealthTool> = defaultTools()) {
    private val byName: Map<String, HealthTool> = tools.associateBy { it.name }

    init {
        require(byName.size == tools.size) { "Duplicate tool names" }
    }

    /** MCP Tool definitions, passed through verbatim by the relay to `tools/list`. */
    fun manifest(): List<JsonObject> = tools.map { tool ->
        buildJsonObject {
            put("name", tool.name)
            put("title", tool.title)
            put("description", tool.description)
            put("inputSchema", tool.inputSchema)
            putJsonObject("annotations") {
                put("title", tool.title)
                put("readOnlyHint", true)
                put("openWorldHint", false)
            }
        }
    }

    /**
     * Runs [name] with [args]. Tool errors, Health Connect permission/quota errors and unknown tools become
     * `isError` outcomes; only coroutine cancellation (e.g. the call timeout) propagates.
     */
    suspend fun call(name: String, args: JsonObject, env: suspend () -> ToolEnv): ToolOutcome {
        val tool = byName[name] ?: return ToolOutcome("Unknown tool '$name'", isError = true)
        return try {
            val environment = env()
            val text = compact.encodeToString(JsonElement.serializer(), tool.invoke(args, environment))
            if (text.length > MAX_RESULT_CHARS) {
                ToolOutcome("Result too large (${text.length / 1024} KiB); narrow the date range or lower the limit", isError = true)
            } else {
                ToolOutcome(text, isError = false)
            }
        } catch (e: CancellationException) {
            throw e
        } catch (e: ToolError) {
            ToolOutcome(e.message ?: "Tool error", isError = true)
        } catch (e: SecurityException) {
            ToolOutcome(
                "Health Connect denied the read: ${e.message}. Check the data type's permission in Health Connect; " +
                    "if the phone app is not on screen, 'Access data in the background' must also be allowed.",
                isError = true,
            )
        } catch (e: Exception) {
            Log.w(TAG, "Tool $name failed", e)
            ToolOutcome("Health Connect error in $name: ${e.message ?: e::class.java.simpleName}", isError = true)
        }
    }

    companion object {
        private const val TAG = "ToolRegistry"
        /** Protocol guidance: keep a result under ~512 KiB. */
        const val MAX_RESULT_CHARS = 512 * 1024

        private val compact = Json { encodeDefaults = true }

        fun defaultTools(): List<HealthTool> = listOf(
            OverviewTool(),
            DailySummariesTool(),
            SleepSessionsTool(),
            ExerciseSessionsTool(),
            HeartRateTool(),
            VitalsTool(),
            BodyMeasurementsTool(),
            NutritionTool(),
            RawRecordsTool(),
        )
    }
}
