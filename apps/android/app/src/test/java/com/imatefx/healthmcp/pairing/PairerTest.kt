package com.imatefx.healthmcp.pairing

import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.runBlocking
import mockwebserver3.MockResponse
import mockwebserver3.MockWebServer
import okhttp3.OkHttpClient
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Before
import org.junit.Test
import java.util.concurrent.TimeUnit

/** Pairer: redeem, then persist and start the relay only on success. */
class PairerTest {
    private val server = MockWebServer()
    private val http = OkHttpClient()
    private val saved = mutableListOf<Pair<String, String>>()
    private var starts = 0
    private lateinit var request: PairingRequest

    private val pairer = Pairer(
        client = PairingClient(http, Dispatchers.IO),
        installationId = { "install-1" },
        model = { "Pixel 9" },
        appVersion = "0.2.0",
        allowLocalHttp = true,
        savePaired = { url, token -> saved += url to token },
        startRelay = { starts++ },
    )

    @Before
    fun setUp() {
        server.start()
        request = PairingLink.validate(server.url("/").toString(), "ABCD-1234", allowLocalHttp = true)
    }

    @After
    fun tearDown() {
        server.close()
        http.dispatcher.executorService.shutdown()
        http.connectionPool.evictAll()
    }

    @Test
    fun successStoresTheCredentialsAndStartsTheRelay() = runBlocking {
        server.enqueue(MockResponse.Builder().code(200).body("""{"deviceId":"d1","deviceToken":"tok"}""").build())
        val result = pairer.pair(request)
        assertEquals(RedeemResult.Success("d1", "tok", request.relayUrl), result)
        assertEquals(listOf(request.relayUrl to "tok"), saved)
        assertEquals(1, starts)
        assertEquals("Paired with ${request.relayUrl}.", Pairer.describe(result))
        val body = server.takeRequest(5, TimeUnit.SECONDS)!!.body!!.utf8()
        assertEquals(true, body.contains("\"installationId\":\"install-1\""))
    }

    @Test
    fun failureStoresNothing() = runBlocking {
        server.enqueue(MockResponse.Builder().code(400).body("""{"error":"invalid_code"}""").build())
        assertEquals(RedeemResult.InvalidCode, pairer.pair(request))
        assertEquals(emptyList<Pair<String, String>>(), saved)
        assertEquals(0, starts)
    }
}
