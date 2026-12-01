package com.imatefx.healthmcp.relay

import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.int
import kotlinx.serialization.json.jsonArray
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import kotlinx.serialization.json.boolean
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import kotlin.random.Random

class RelayProtocolTest {
    private fun parse(text: String): JsonObject = RelayProtocol.json.parseToJsonElement(text).jsonObject

    @Test
    fun helloHasTypeProtocolDeviceTimezoneAndTools() {
        val tool = JsonObject(mapOf("name" to JsonPrimitive("t")))
        val json = parse(
            RelayProtocol.encodeHello(
                RelayProtocol.Hello(
                    device = RelayProtocol.Device("id-1", "SM-S928B", "0.2.0"),
                    timezone = "Asia/Kolkata",
                    tools = listOf(tool),
                )
            )
        )
        assertEquals("hello", json["type"]!!.jsonPrimitive.content)
        assertEquals(1, json["protocol"]!!.jsonPrimitive.int)
        assertEquals("Asia/Kolkata", json["timezone"]!!.jsonPrimitive.content)
        val device = json["device"]!!.jsonObject
        assertEquals("id-1", device["id"]!!.jsonPrimitive.content)
        assertEquals("SM-S928B", device["model"]!!.jsonPrimitive.content)
        assertEquals("0.2.0", device["appVersion"]!!.jsonPrimitive.content)
        assertEquals(tool, json["tools"]!!.jsonArray.single())
    }

    @Test
    fun successResultOmitsIsError() {
        val json = parse(RelayProtocol.encodeResult(RelayProtocol.success("c1", "{\"a\":1}")))
        assertEquals("result", json["type"]!!.jsonPrimitive.content)
        assertEquals("c1", json["id"]!!.jsonPrimitive.content)
        assertFalse(json.containsKey("isError"))
        val content = json["content"]!!.jsonArray.single().jsonObject
        assertEquals("text", content["type"]!!.jsonPrimitive.content)
        assertEquals("{\"a\":1}", content["text"]!!.jsonPrimitive.content)
    }

    @Test
    fun errorResultSetsIsError() {
        val json = parse(RelayProtocol.encodeResult(RelayProtocol.error("c2", "Permission for sleep data not granted")))
        assertTrue(json["isError"]!!.jsonPrimitive.boolean)
        assertEquals(
            "Permission for sleep data not granted",
            json["content"]!!.jsonArray.single().jsonObject["text"]!!.jsonPrimitive.content,
        )
    }

    @Test
    fun decodesCallWithArguments() {
        val msg = RelayProtocol.decode(
            """{"type":"call","id":"c0f1","tool":"get_sleep_sessions","arguments":{"from":"2026-11-24"},"timeoutMs":25000}"""
        )
        val call = (msg as RelayProtocol.Incoming.CallMsg).call
        assertEquals("c0f1", call.id)
        assertEquals("get_sleep_sessions", call.tool)
        assertEquals("2026-11-24", call.arguments["from"]!!.jsonPrimitive.content)
        assertEquals(25_000L, call.timeoutMs)
    }

    @Test
    fun callDefaultsArgumentsAndTimeoutAndIgnoresUnknownFields() {
        val call = (RelayProtocol.decode("""{"type":"call","id":"x","tool":"t","future":true}""") as RelayProtocol.Incoming.CallMsg).call
        assertTrue(call.arguments.isEmpty())
        assertEquals(RelayProtocol.DEFAULT_TIMEOUT_MS, call.timeoutMs)
    }

    @Test
    fun decodesWelcome() {
        val msg = RelayProtocol.decode("""{"type":"welcome","protocol":1}""")
        assertEquals(1, (msg as RelayProtocol.Incoming.WelcomeMsg).welcome.protocol)
    }

    @Test
    fun unknownTypeIsIgnorable() {
        val msg = RelayProtocol.decode("""{"type":"something_new","x":1}""")
        assertEquals("something_new", (msg as RelayProtocol.Incoming.Unknown).type)
    }

    @Test(expected = Exception::class)
    fun callWithoutIdIsRejected() {
        RelayProtocol.decode("""{"type":"call","tool":"t"}""")
    }

    @Test
    fun backoffDoublesFromOneSecondAndCapsAtSixtySeconds() {
        val random = Random(42)
        for (attempt in 0..20) {
            val step = minOf(60_000L, 1_000L shl minOf(attempt, 6))
            val d = Backoff.delayMs(attempt, random)
            assertTrue("attempt $attempt: $d", d in step / 2..step)
        }
        assertTrue(Backoff.delayMs(100, random) <= 60_000L)
    }

    @Test
    fun socketUrlMapsSchemes() {
        assertEquals("wss://h.ts.net/device/ws", RelayUrls.deviceSocketUrl("https://h.ts.net/"))
        assertEquals("ws://10.0.2.2:3000/device/ws", RelayUrls.deviceSocketUrl("http://10.0.2.2:3000"))
        assertEquals("wss://h/prefix/device/ws", RelayUrls.deviceSocketUrl("https://h/prefix"))
    }

    @Test(expected = IllegalArgumentException::class)
    fun socketUrlRejectsMissingScheme() {
        RelayUrls.deviceSocketUrl("relay.example.com")
    }
}
