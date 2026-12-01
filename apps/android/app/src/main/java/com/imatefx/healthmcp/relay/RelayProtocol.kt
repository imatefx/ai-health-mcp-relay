package com.imatefx.healthmcp.relay

import kotlinx.serialization.Serializable
import kotlinx.serialization.SerializationException
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.contentOrNull
import kotlinx.serialization.json.jsonObject

/** Messages of docs/relay-protocol.md. Field names must match the doc exactly. */
object RelayProtocol {
    const val VERSION = 1

    /** Close codes sent by the server. */
    const val CLOSE_REPLACED = 4000
    const val CLOSE_BAD_HELLO = 4002

    /** Hosted relay only: this phone's pairing was revoked (or its account deleted). Never reconnect. */
    const val CLOSE_REVOKED = 4003

    val json = Json {
        encodeDefaults = true
        explicitNulls = false
        ignoreUnknownKeys = true
    }

    @Serializable
    data class Device(val id: String, val model: String, val appVersion: String)

    @Serializable
    data class Hello(
        val device: Device,
        val timezone: String,
        val tools: List<JsonObject>,
        val protocol: Int = VERSION,
        val type: String = "hello",
    )

    @Serializable
    data class Call(
        val id: String,
        val tool: String,
        val arguments: JsonObject = JsonObject(emptyMap()),
        val timeoutMs: Long = DEFAULT_TIMEOUT_MS,
    )

    @Serializable
    data class TextContent(val text: String, val type: String = "text")

    @Serializable
    data class Result(
        val id: String,
        val content: List<TextContent>,
        /** Omitted on success; `true` for tool-level failures. */
        val isError: Boolean? = null,
        val type: String = "result",
    )

    @Serializable
    data class Welcome(val protocol: Int)

    const val DEFAULT_TIMEOUT_MS = 25_000L

    sealed interface Incoming {
        data class CallMsg(val call: Call) : Incoming
        data class WelcomeMsg(val welcome: Welcome) : Incoming
        /** Unknown `type`: ignored for forward compatibility. */
        data class Unknown(val type: String?) : Incoming
    }

    fun encodeHello(hello: Hello): String = json.encodeToString(Hello.serializer(), hello)

    fun encodeResult(result: Result): String = json.encodeToString(Result.serializer(), result)

    fun success(id: String, text: String) = Result(id = id, content = listOf(TextContent(text)))

    fun error(id: String, message: String) = Result(id = id, content = listOf(TextContent(message)), isError = true)

    /** Parses one text frame. Throws [SerializationException] / [IllegalArgumentException] on malformed JSON. */
    fun decode(text: String): Incoming {
        val obj = json.parseToJsonElement(text).jsonObject
        return when (val type = (obj["type"] as? JsonPrimitive)?.contentOrNull) {
            "call" -> Incoming.CallMsg(json.decodeFromJsonElement(Call.serializer(), obj))
            "welcome" -> Incoming.WelcomeMsg(json.decodeFromJsonElement(Welcome.serializer(), obj))
            else -> Incoming.Unknown(type)
        }
    }
}
