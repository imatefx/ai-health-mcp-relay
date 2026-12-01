package com.imatefx.healthmcp.e2e

import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.jsonArray
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import kotlinx.serialization.json.put
import okhttp3.MediaType.Companion.toMediaType
import okhttp3.OkHttpClient
import okhttp3.Request
import okhttp3.RequestBody.Companion.toRequestBody
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicInteger

/**
 * Minimal MCP client for the relay's stateless Streamable HTTP endpoint (`POST <relay>/mcp`, static bearer
 * `MCP_TOKEN`). Accepts both JSON and SSE (`text/event-stream`) responses, as the transport may use either.
 */
class McpHttpClient(baseUrl: String, private val token: String) {
    private val endpoint = baseUrl.trimEnd('/') + "/mcp"
    private val ids = AtomicInteger()
    private val http = OkHttpClient.Builder()
        .connectTimeout(10, TimeUnit.SECONDS)
        .readTimeout(60, TimeUnit.SECONDS)
        .build()

    /** Sends one JSON-RPC request and returns its `result`; throws on HTTP or JSON-RPC errors. */
    fun request(method: String, params: JsonObject = JsonObject(emptyMap())): JsonObject {
        val id = ids.incrementAndGet()
        val body = buildJsonObject {
            put("jsonrpc", "2.0")
            put("id", id)
            put("method", method)
            put("params", params)
        }.toString()
        val req = Request.Builder()
            .url(endpoint)
            .header("Authorization", "Bearer $token")
            .header("Accept", "application/json, text/event-stream")
            .post(body.toRequestBody("application/json".toMediaType()))
            .build()
        http.newCall(req).execute().use { res ->
            val text = res.body.string()
            check(res.isSuccessful) { "$method: HTTP ${res.code}: $text" }
            val contentType = res.header("Content-Type").orEmpty()
            val messages: List<JsonObject> = if (contentType.startsWith("text/event-stream")) {
                text.lineSequence()
                    .filter { it.startsWith("data:") }
                    .map { Json.parseToJsonElement(it.removePrefix("data:").trim()).jsonObject }
                    .toList()
            } else {
                listOf(Json.parseToJsonElement(text).jsonObject)
            }
            val reply = messages.firstOrNull { (it["id"] as? JsonPrimitive)?.content == id.toString() }
                ?: error("$method: no JSON-RPC response with id $id in: $text")
            reply["error"]?.let { error("$method: JSON-RPC error $it") }
            return reply["result"]!!.jsonObject
        }
    }

    fun initialize(): JsonObject = request(
        "initialize",
        buildJsonObject {
            put("protocolVersion", "2025-06-18")
            put("capabilities", JsonObject(emptyMap()))
            put("clientInfo", buildJsonObject {
                put("name", "android-e2e")
                put("version", "0.0.0")
            })
        },
    )

    fun listToolNames(): List<String> =
        request("tools/list")["tools"]!!.jsonArray.map { it.jsonObject["name"]!!.jsonPrimitive.content }

    /** Calls a tool and returns its single text item; fails unless the result is exactly one text item. */
    fun callTool(name: String, arguments: JsonObject = JsonObject(emptyMap())): ToolText {
        val result = request("tools/call", buildJsonObject {
            put("name", name)
            put("arguments", arguments as JsonElement)
        })
        val content = result["content"]!!.jsonArray
        check(content.size == 1 && content[0].jsonObject["type"]?.jsonPrimitive?.content == "text") {
            "expected exactly one text item from $name, got $content"
        }
        val isError = (result["isError"] as? JsonPrimitive)?.content == "true"
        return ToolText(content[0].jsonObject["text"]!!.jsonPrimitive.content, isError)
    }
}
