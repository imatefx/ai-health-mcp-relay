package com.imatefx.healthmcp.pairing

import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.runBlocking
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import mockwebserver3.MockResponse
import mockwebserver3.MockWebServer
import mockwebserver3.SocketEffect
import okhttp3.OkHttpClient
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import java.util.concurrent.TimeUnit

/** PairingClient against a real HTTP server (MockWebServer). */
class PairingClientTest {
    private val server = MockWebServer()
    private val http = OkHttpClient.Builder().callTimeout(10, TimeUnit.SECONDS).retryOnConnectionFailure(false).build()
    private val client = PairingClient(http, Dispatchers.IO)
    private lateinit var request: PairingRequest

    @Before
    fun setUp() {
        server.start()
        // MockWebServer serves http://localhost:<port>; debug builds allow http to loopback.
        request = PairingLink.validate(server.url("/").toString(), "abcd-1234", allowLocalHttp = true)
    }

    @After
    fun tearDown() {
        server.close()
        http.dispatcher.executorService.shutdown()
        http.connectionPool.evictAll()
    }

    private fun respond(code: Int, body: String) =
        server.enqueue(MockResponse.Builder().code(code).addHeader("Content-Type", "application/json").body(body).build())

    private fun redeem(): RedeemResult = runBlocking {
        client.redeem(request, INSTALLATION_ID, "Pixel 9", "0.2.0", allowLocalHttp = true)
    }

    @Test
    fun successPostsTheCodeAndDeviceAndReturnsTheToken() {
        respond(200, """{"deviceId":"dev-1","deviceToken":"tok-secret","relayUrl":"${request.relayUrl}/","extra":1}""")

        val result = redeem()

        assertEquals(RedeemResult.Success("dev-1", "tok-secret", request.relayUrl), result)
        assertFalse("toString must not leak the token", result.toString().contains("tok-secret"))
        val recorded = server.takeRequest(5, TimeUnit.SECONDS)!!
        assertEquals("POST", recorded.method)
        assertEquals("/api/pair/redeem", recorded.url.encodedPath)
        assertTrue(recorded.headers["Content-Type"]!!.startsWith("application/json"))
        assertEquals(null, recorded.headers["Cookie"])
        val body = Json.parseToJsonElement(recorded.body!!.utf8()).jsonObject
        assertEquals("ABCD-1234", body["code"]!!.jsonPrimitive.content)
        val device = body["device"]!!.jsonObject
        assertEquals(INSTALLATION_ID, device["installationId"]!!.jsonPrimitive.content)
        assertEquals("Pixel 9", device["model"]!!.jsonPrimitive.content)
        assertEquals("0.2.0", device["appVersion"]!!.jsonPrimitive.content)
    }

    @Test
    fun successKeepsTheConfirmedUrlWhenTheReportedOneIsMissingInvalidOrElsewhere() {
        respond(200, """{"deviceId":"d","deviceToken":"t"}""")
        assertEquals(request.relayUrl, (redeem() as RedeemResult.Success).relayUrl)

        respond(200, """{"deviceId":"d","deviceToken":"t","relayUrl":"https://evil.example.com"}""")
        assertEquals(request.relayUrl, (redeem() as RedeemResult.Success).relayUrl)

        respond(200, """{"deviceId":"d","deviceToken":"t","relayUrl":"javascript:alert(1)"}""")
        assertEquals(request.relayUrl, (redeem() as RedeemResult.Success).relayUrl)

        // Same host and port but a path prefix: the relay's own public URL is used.
        respond(200, """{"deviceId":"d","deviceToken":"t","relayUrl":"${request.relayUrl}/prefix/"}""")
        assertEquals("${request.relayUrl}/prefix", (redeem() as RedeemResult.Success).relayUrl)
    }

    @Test
    fun invalidCode() {
        respond(400, """{"error":"invalid_code"}""")
        assertEquals(RedeemResult.InvalidCode, redeem())
        assertEquals(
            "That code is invalid, expired or already used. Create a new code and try again.",
            Pairer.describe(RedeemResult.InvalidCode),
        )
    }

    @Test
    fun rateLimited() {
        respond(429, """{"error":"rate_limited"}""")
        assertEquals(RedeemResult.RateLimited, redeem())
        assertEquals("Too many attempts. Wait a minute and try again.", Pairer.describe(RedeemResult.RateLimited))
    }

    @Test
    fun otherHttpErrorsAndUnexpectedBodiesAreServerErrors() {
        respond(400, """{"error":"bad_request"}""")
        assertEquals(RedeemResult.ServerError(400, "The relay answered HTTP 400."), redeem())
        respond(400, "not json")
        assertEquals(RedeemResult.ServerError(400, "The relay answered HTTP 400."), redeem())
        respond(503, "")
        assertEquals(RedeemResult.ServerError(503, "The relay answered HTTP 503."), redeem())
        respond(200, "<html>")
        assertEquals(RedeemResult.ServerError(200, "The relay sent an unexpected response."), redeem())
        respond(200, """{"deviceId":"d"}""")
        assertEquals(RedeemResult.ServerError(200, "The relay sent an unexpected response."), redeem())
        respond(200, """{"deviceId":"d","deviceToken":" "}""")
        val blank = redeem()
        assertEquals(RedeemResult.ServerError(200, "The relay sent an unexpected response."), blank)
        assertEquals("The relay sent an unexpected response.", Pairer.describe(blank))
    }

    @Test
    fun networkError() {
        server.enqueue(MockResponse.Builder().onRequestStart(SocketEffect.CloseSocket()).build())
        val dropped = redeem()
        assertTrue(dropped.toString(), dropped is RedeemResult.NetworkError)

        val port = server.port
        server.close()
        val refused = runBlocking {
            client.redeem(
                PairingLink.validate("http://127.0.0.1:$port", "ABCD1234", allowLocalHttp = true),
                INSTALLATION_ID, "Pixel 9", "0.2.0", allowLocalHttp = true,
            )
        }
        assertTrue(refused.toString(), refused is RedeemResult.NetworkError)
        val message = Pairer.describe(refused)
        assertTrue(message, message.startsWith("Could not reach 127.0.0.1:$port: "))
    }

    private companion object {
        const val INSTALLATION_ID = "3f2b8c1e-0000-4000-8000-000000000001"
    }
}
