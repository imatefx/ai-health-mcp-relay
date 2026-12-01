package com.imatefx.healthmcp.relay

import androidx.health.connect.client.records.StepsRecord
import com.imatefx.healthmcp.BuildConfig
import com.imatefx.healthmcp.data.Settings
import com.imatefx.healthmcp.relay.tools.HealthTool
import com.imatefx.healthmcp.relay.tools.OFFSET
import com.imatefx.healthmcp.relay.tools.ToolEnv
import com.imatefx.healthmcp.relay.tools.ToolRegistry
import com.imatefx.healthmcp.relay.tools.at
import com.imatefx.healthmcp.relay.tools.fakeClient
import com.imatefx.healthmcp.relay.tools.meta
import com.imatefx.healthmcp.relay.tools.seed
import com.imatefx.healthmcp.relay.tools.testEnv
import kotlinx.coroutines.CancellableContinuation
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.Delay
import kotlinx.coroutines.DisposableHandle
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.InternalCoroutinesApi
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.Runnable
import kotlinx.coroutines.test.TestCoroutineScheduler
import kotlinx.coroutines.test.TestDispatcher
import kotlinx.coroutines.test.UnconfinedTestDispatcher
import kotlinx.coroutines.withTimeout
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.int
import kotlinx.serialization.json.jsonArray
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import kotlinx.serialization.json.long
import kotlinx.serialization.json.put
import mockwebserver3.MockResponse
import mockwebserver3.MockWebServer
import mockwebserver3.RecordedRequest
import okhttp3.OkHttpClient
import okhttp3.Response
import okhttp3.WebSocket
import okhttp3.WebSocketListener
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import java.time.ZoneId
import java.util.concurrent.CopyOnWriteArrayList
import java.util.concurrent.LinkedBlockingQueue
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicInteger
import kotlin.coroutines.CoroutineContext

/**
 * RelayConnection (the phone's protocol client, docs/relay-protocol.md) against a real WebSocket server
 * (OkHttp MockWebServer). Coroutines run on an unconfined test dispatcher, so work started from OkHttp's threads
 * runs immediately while `delay` (reconnect backoff) and `withTimeout` (call timeouts) only advance when the test
 * moves the virtual clock: no real sleeps for backoff or timeouts.
 */
@OptIn(ExperimentalCoroutinesApi::class, InternalCoroutinesApi::class)
class RelayConnectionTest {
    private val server = MockWebServer()
    private val scheduler = TestCoroutineScheduler()
    private val dispatcher = DelayCountingDispatcher(UnconfinedTestDispatcher(scheduler))
    private val scope = CoroutineScope(SupervisorJob() + dispatcher)
    private val http = OkHttpClient.Builder().readTimeout(0, TimeUnit.MILLISECONDS).build()
    private val backoffAttempts = CopyOnWriteArrayList<Int>()
    private val revocations = AtomicInteger()

    @Volatile private var settings = Settings(relayUrl = "", deviceToken = TOKEN, keepConnected = true)
    private var connection: RelayConnection? = null

    @Before
    fun setUp() {
        // RelayStatus is process-wide: start every test from a clean state so a status wait can't
        // match something a previous test left behind.
        RelayStatus.reset()
        server.start()
        settings = settings.copy(relayUrl = server.url("/relay").toString())
    }

    @After
    fun tearDown() {
        connection?.stop()
        scope.cancel()
        server.close()
        http.dispatcher.executorService.shutdown()
        http.connectionPool.evictAll()
    }

    // --- fixtures ------------------------------------------------------------------------------------------

    /** Server side of one WebSocket connection: records frames and close codes it receives. */
    private class ServerSocket : WebSocketListener() {
        val opened = CompletableDeferred<WebSocket>()
        val messages = LinkedBlockingQueue<String>()
        val closeCodes = LinkedBlockingQueue<Int>()

        override fun onOpen(webSocket: WebSocket, response: Response) {
            opened.complete(webSocket)
        }

        override fun onMessage(webSocket: WebSocket, text: String) {
            messages += text
        }

        override fun onClosing(webSocket: WebSocket, code: Int, reason: String) {
            closeCodes += code
            webSocket.close(code, null)
        }

        fun socket(): WebSocket = runBlocking { withTimeout(WAIT_MS) { opened.await() } }

        fun next(): JsonObject {
            val text = messages.poll(WAIT_MS, TimeUnit.MILLISECONDS) ?: throw AssertionError("no frame from the phone")
            return Json.parseToJsonElement(text).jsonObject
        }

        fun send(json: String) {
            assertTrue(socket().send(json))
        }

        /** Completes the handshake: consumes `hello` and answers `welcome`. */
        fun welcome(): JsonObject {
            val hello = next()
            send("""{"type":"welcome","protocol":1}""")
            return hello
        }
    }

    private fun upgrade(side: ServerSocket = ServerSocket()): ServerSocket {
        server.enqueue(MockResponse.Builder().webSocketUpgrade(side).build())
        return side
    }

    private fun httpStatus(code: Int) = server.enqueue(MockResponse.Builder().code(code).build())

    private fun connection(
        registry: ToolRegistry = ToolRegistry(),
        env: suspend () -> ToolEnv = { testEnv() },
        backoff: (Int) -> Long = { attempt -> 1_000L * (attempt + 1) },
    ): RelayConnection = RelayConnection(
        scope,
        RelayConnection.Dependencies(
            settings = { settings },
            deviceId = { DEVICE_ID },
            deviceModel = { MODEL },
            appVersion = BuildConfig.VERSION_NAME,
            timezone = { ZoneId.of("Asia/Kolkata") },
            registry = registry,
            toolEnv = env,
            http = http,
            backoffMs = { attempt -> backoffAttempts += attempt; backoff(attempt) },
            onRevoked = { revocations.incrementAndGet() },
        ),
    ).also { connection = it }

    private fun takeRequest(): RecordedRequest =
        server.takeRequest(WAIT_MS, TimeUnit.MILLISECONDS) ?: throw AssertionError("phone did not connect")

    private fun assertNoRequest() = assertNull(server.takeRequest(QUIET_MS, TimeUnit.MILLISECONDS))

    private fun awaitStatus(predicate: (RelayState) -> Boolean): RelayState =
        runBlocking { withTimeout(WAIT_MS) { RelayStatus.state.first(predicate) } }

    private fun call(id: String, tool: String, arguments: JsonObject = JsonObject(emptyMap()), timeoutMs: Long = 60_000) =
        buildJsonObject {
            put("type", "call")
            put("id", id)
            put("tool", tool)
            put("arguments", arguments)
            put("timeoutMs", timeoutMs)
        }.toString()

    private fun JsonObject.text(): String = this["content"]!!.jsonArray.single().jsonObject["text"]!!.jsonPrimitive.content

    /** A tool that blocks until [gate] opens, tracking how many invocations run at once. */
    private class GateTool(override val name: String = "gate") : HealthTool {
        val gate = CompletableDeferred<Unit>()
        val started = AtomicInteger()
        val active = AtomicInteger()
        val maxActive = AtomicInteger()
        val cancelled = AtomicInteger()
        override val title = "Gate"
        override val description = "Waits for the test"
        override val inputSchema = buildJsonObject { put("type", "object") }

        override suspend fun invoke(args: JsonObject, env: ToolEnv): JsonElement {
            started.incrementAndGet()
            maxActive.accumulateAndGet(active.incrementAndGet()) { a, b -> maxOf(a, b) }
            try {
                gate.await()
            } catch (e: kotlinx.coroutines.CancellationException) {
                cancelled.incrementAndGet()
                throw e
            } finally {
                active.decrementAndGet()
            }
            return JsonPrimitive("opened")
        }
    }

    /**
     * The test dispatcher, plus a count of virtual-time delays registered on it. RelayConnection publishes the
     * "Reconnecting in Ns" status just before it schedules the backoff `delay`, so tests wait for the delay to be
     * registered before moving the clock (otherwise the clock could move first and the delay start later).
     */
    private class DelayCountingDispatcher(private val inner: TestDispatcher) : CoroutineDispatcher(), Delay {
        val delays = AtomicInteger()

        override fun isDispatchNeeded(context: CoroutineContext) = inner.isDispatchNeeded(context)
        override fun dispatch(context: CoroutineContext, block: Runnable) = inner.dispatch(context, block)

        override fun scheduleResumeAfterDelay(timeMillis: Long, continuation: CancellableContinuation<Unit>) {
            inner.scheduleResumeAfterDelay(timeMillis, continuation)
            delays.incrementAndGet()
        }

        override fun invokeOnTimeout(timeMillis: Long, block: Runnable, context: CoroutineContext): DisposableHandle =
            inner.invokeOnTimeout(timeMillis, block, context)
    }

    /** Waits until the backoff delay number [n] (1-based) is scheduled, then advances the clock by [ms]. */
    private fun afterBackoff(n: Int, ms: Long) {
        awaitCount(dispatcher.delays, n)
        scheduler.advanceTimeBy(ms)
    }

    private fun awaitCount(counter: AtomicInteger, expected: Int) {
        val deadline = System.nanoTime() + TimeUnit.MILLISECONDS.toNanos(WAIT_MS)
        while (counter.get() < expected && System.nanoTime() < deadline) Thread.onSpinWait()
        assertEquals(expected, counter.get())
    }

    // --- handshake ---------------------------------------------------------------------------------------------

    @Test
    fun connectsToDeviceWsWithBearerTokenAndSendsHelloPerProtocolDoc() {
        val side = upgrade()
        connection().start()

        val req = takeRequest()
        assertEquals("GET", req.method)
        assertEquals("/relay/device/ws", req.url.encodedPath)
        assertEquals("Bearer $TOKEN", req.headers["Authorization"])
        assertEquals("websocket", req.headers["Upgrade"])

        val hello = side.next()
        assertEquals(setOf("type", "protocol", "device", "timezone", "tools"), hello.keys)
        assertEquals("hello", hello["type"]!!.jsonPrimitive.content)
        assertEquals(1, hello["protocol"]!!.jsonPrimitive.int)
        assertTrue(hello["protocol"]!!.jsonPrimitive.isString.not())
        val device = hello["device"]!!.jsonObject
        assertEquals(setOf("id", "model", "appVersion"), device.keys)
        assertEquals(DEVICE_ID, device["id"]!!.jsonPrimitive.content)
        assertEquals(MODEL, device["model"]!!.jsonPrimitive.content)
        assertEquals(BuildConfig.VERSION_NAME, device["appVersion"]!!.jsonPrimitive.content)
        assertEquals("Asia/Kolkata", hello["timezone"]!!.jsonPrimitive.content)

        // Exactly the registry's manifest, each an MCP Tool definition within the doc's limits.
        val tools = hello["tools"]!!.jsonArray.map { it.jsonObject }
        assertEquals(ToolRegistry().manifest(), tools)
        assertEquals(9, tools.size)
        tools.forEach { t ->
            val name = t["name"]!!.jsonPrimitive.content
            assertTrue(name, Regex("[a-zA-Z0-9_-]{1,64}").matches(name))
            assertTrue(name, t["title"]!!.jsonPrimitive.content.length <= 128)
            assertTrue(name, t["description"]!!.jsonPrimitive.content.length <= 2048)
            assertEquals(name, "object", t["inputSchema"]!!.jsonObject["type"]!!.jsonPrimitive.content)
            val annotations = t["annotations"]!!.jsonObject
            assertTrue(name, annotations.keys.all { it in setOf("title", "readOnlyHint", "openWorldHint", "idempotentHint", "destructiveHint") })
            assertEquals(name, "true", annotations["readOnlyHint"]!!.jsonPrimitive.content)
        }
        assertTrue(hello.toString().length < 256 * 1024)

        // Until welcome arrives the phone is not CONNECTED.
        assertEquals(RelayPhase.CONNECTING, RelayStatus.state.value.phase)
        side.send("""{"type":"welcome","protocol":1}""")
        val state = awaitStatus { it.phase == RelayPhase.CONNECTED }
        assertEquals("Protocol 1", state.detail)
    }

    // --- calls -----------------------------------------------------------------------------------------------

    @Test
    fun callRoundTripsThroughTheRealToolRegistry() {
        val client = fakeClient()
        client.seed(StepsRecord(at("2026-12-01", "06:00"), OFFSET, at("2026-12-01", "06:30"), OFFSET, 1234, meta()))
        val side = upgrade()
        connection(env = { testEnv(client) }).start()
        side.welcome()
        awaitStatus { it.phase == RelayPhase.CONNECTED }

        // Malformed and unknown frames are ignored; the connection keeps serving calls.
        side.send("not json")
        side.send("""{"type":"ping","x":1}""")
        val stepsArgs = buildJsonObject { put("type", "steps") }
        side.send(call("c-1", "get_raw_records", stepsArgs))

        val ok = side.next()
        assertEquals("result", ok["type"]!!.jsonPrimitive.content)
        assertEquals("c-1", ok["id"]!!.jsonPrimitive.content)
        assertFalse("isError omitted on success", "isError" in ok)
        val content = ok["content"]!!.jsonArray.single().jsonObject
        assertEquals("text", content["type"]!!.jsonPrimitive.content)
        val payload = Json.parseToJsonElement(content["text"]!!.jsonPrimitive.content).jsonObject
        assertEquals("steps", payload["type"]!!.jsonPrimitive.content)
        assertEquals(1L, payload["count"]!!.jsonPrimitive.long)
        val record = payload["records"]!!.jsonArray.single().jsonObject
        assertEquals(1234L, record["data"]!!.jsonObject["count"]!!.jsonPrimitive.long)
        // The finished call is tracked for the notification: tool name and outcome only.
        val tracked = awaitStatus { it.lastCall?.tool == "get_raw_records" }.lastCall!!
        assertTrue(tracked.ok)

        // Unknown tool and a tool-level error both come back as isError results with the call's id.
        side.send(call("c-2", "no_such_tool"))
        val unknown = side.next()
        assertEquals("c-2", unknown["id"]!!.jsonPrimitive.content)
        assertEquals(true, unknown["isError"]!!.jsonPrimitive.content.toBooleanStrict())
        assertEquals("Unknown tool 'no_such_tool'", unknown.text())
        assertEquals(LastCall("no_such_tool", RelayStatus.state.value.lastCall!!.atMillis, ok = false), RelayStatus.state.value.lastCall)

        side.send(call("c-3", "get_raw_records"))
        val bad = side.next()
        assertEquals("c-3", bad["id"]!!.jsonPrimitive.content)
        assertEquals("true", bad["isError"]!!.jsonPrimitive.content)
        assertTrue(bad.text(), bad.text().contains("'type' is required"))
    }

    @Test
    fun atMostFourCallsRunConcurrently() {
        val gate = GateTool()
        val side = upgrade()
        connection(registry = ToolRegistry(listOf(gate))).start()
        side.welcome()
        awaitStatus { it.phase == RelayPhase.CONNECTED }

        (1..6).forEach { side.send(call("g-$it", "gate")) }
        // Barrier: frames are handled in order, so once this welcome is applied all six calls were dispatched.
        side.send("""{"type":"welcome","protocol":42}""")
        awaitStatus { it.detail == "Protocol 42" }
        assertEquals(4, gate.started.get())
        assertEquals(4, gate.active.get())
        assertNull(side.messages.poll(QUIET_MS, TimeUnit.MILLISECONDS))

        gate.gate.complete(Unit)
        val results = (1..6).map { side.next() }
        assertEquals((1..6).map { "g-$it" }.toSet(), results.map { it["id"]!!.jsonPrimitive.content }.toSet())
        results.forEach { assertEquals("\"opened\"", it.text()) }
        assertEquals(6, gate.started.get())
        assertEquals(4, gate.maxActive.get())
    }

    @Test
    fun callThatExceedsItsTimeoutIsCancelledAndReportedAsAnError() {
        val gate = GateTool()
        val side = upgrade()
        connection(registry = ToolRegistry(listOf(gate))).start()
        side.welcome()
        awaitStatus { it.phase == RelayPhase.CONNECTED }

        side.send(call("slow", "gate", timeoutMs = 1_500))
        awaitCount(gate.started, 1)
        scheduler.advanceTimeBy(1_499)
        assertNull("no result before timeoutMs", side.messages.poll(QUIET_MS, TimeUnit.MILLISECONDS))

        // Reach exactly 1500 ms: advanceTimeBy runs only tasks due strictly before the new time,
        // so nothing may fire yet; runCurrent() then runs the timeout due at exactly 1500 ms.
        scheduler.advanceTimeBy(1)
        assertEquals(1_500L, scheduler.currentTime)
        assertNull("no result before the 1500 ms deadline is processed", side.messages.poll(QUIET_MS, TimeUnit.MILLISECONDS))
        scheduler.runCurrent()
        val result = side.next()
        assertEquals("slow", result["id"]!!.jsonPrimitive.content)
        assertEquals("true", result["isError"]!!.jsonPrimitive.content)
        assertEquals("Timed out on the phone after 1500 ms", result.text())
        assertEquals("a timeout is a failed call", false, RelayStatus.state.value.lastCall?.ok)
        assertEquals("gate", RelayStatus.state.value.lastCall?.tool)
        assertEquals(1, gate.cancelled.get())
        assertEquals(0, gate.active.get())
    }

    // --- permanent failures --------------------------------------------------------------------------------

    /** onRevoked runs in a coroutine launched right after the halt status is published. */
    private fun awaitRevocations(expected: Int) {
        val deadline = System.currentTimeMillis() + WAIT_MS
        while (revocations.get() < expected && System.currentTimeMillis() < deadline) Thread.onSpinWait()
        assertEquals(expected, revocations.get())
    }

    private fun assertHaltsOnServerClose(code: Int, reason: String, expectedError: String) {
        val side = upgrade()
        connection().start()
        takeRequest()
        side.welcome()
        awaitStatus { it.phase == RelayPhase.CONNECTED }

        side.socket().close(code, reason)
        val state = awaitStatus { it.phase == RelayPhase.OFFLINE }
        assertEquals("Not reconnecting", state.detail)
        assertEquals(expectedError, state.lastError)

        // No reconnect is ever scheduled, however long we wait.
        upgrade()
        scheduler.advanceTimeBy(TimeUnit.HOURS.toMillis(1))
        scheduler.runCurrent()
        assertNoRequest()
        assertEquals(emptyList<Int>(), backoffAttempts.toList())
        assertEquals(1, server.requestCount)
    }

    @Test
    fun closeCode4000ReplacedStopsReconnecting() =
        assertHaltsOnServerClose(4000, "replaced", "Replaced by another phone connection (4000)")

    @Test
    fun closeCode4002BadHelloStopsReconnecting() =
        assertHaltsOnServerClose(4002, "bad hello", "Relay rejected hello (4002): Closed (4002: bad hello)")

    @Test
    fun http401AtUpgradeStopsReconnecting() {
        httpStatus(401)
        connection().start()
        assertEquals("Bearer $TOKEN", takeRequest().headers["Authorization"])

        val state = awaitStatus { it.phase == RelayPhase.OFFLINE && it.detail == "Not reconnecting" }
        assertEquals("Unauthorized (HTTP 401): check the device token", state.lastError)
        upgrade()
        scheduler.advanceTimeBy(TimeUnit.HOURS.toMillis(1))
        scheduler.runCurrent()
        assertNoRequest()
        assertEquals(emptyList<Int>(), backoffAttempts.toList())
    }

    @Test
    fun http401InSelfHostModeIsNotARevocation() {
        httpStatus(401)
        connection().start()
        takeRequest()
        awaitStatus { it.detail == "Not reconnecting" }
        assertEquals(0, revocations.get())
    }

    @Test
    fun closeCode4003RevokedClearsThePairingAndStopsReconnecting() {
        settings = settings.copy(paired = true)
        assertHaltsOnServerClose(4003, "revoked", RelayConnection.REVOKED_MESSAGE)
        awaitRevocations(1)
    }

    @Test
    fun closeCode4003IsARevocationEvenWithoutThePairedFlag() {
        assertHaltsOnServerClose(4003, "revoked", "This phone was removed from your account. Pair again.")
        awaitRevocations(1)
    }

    @Test
    fun http401AtUpgradeAfterPairingIsARevocation() {
        settings = settings.copy(paired = true)
        httpStatus(401)
        connection().start()
        takeRequest()

        val state = awaitStatus { it.phase == RelayPhase.OFFLINE && it.detail == "Not reconnecting" }
        assertEquals(RelayConnection.REVOKED_MESSAGE, state.lastError)
        awaitRevocations(1)
        upgrade()
        scheduler.advanceTimeBy(TimeUnit.HOURS.toMillis(1))
        scheduler.runCurrent()
        assertNoRequest()
        assertEquals(emptyList<Int>(), backoffAttempts.toList())
    }

    @Test
    fun otherHttpErrorsAfterPairingStillReconnect() {
        settings = settings.copy(paired = true)
        httpStatus(503)
        connection().start()
        takeRequest()
        awaitStatus { it.detail?.startsWith("Reconnecting in") == true }
        assertEquals(0, revocations.get())
        assertEquals(listOf(0), backoffAttempts.toList())
    }

    @Test
    fun startAfterAHaltConnectsAgain() {
        httpStatus(401)
        val conn = connection()
        conn.start()
        takeRequest()
        awaitStatus { it.detail == "Not reconnecting" }

        val side = upgrade()
        conn.start()
        takeRequest()
        side.welcome()
        assertEquals(RelayPhase.CONNECTED, awaitStatus { it.phase == RelayPhase.CONNECTED }.phase)
    }

    @Test
    fun unconfiguredOrInvalidSettingsHaltWithoutConnecting() {
        settings = settings.copy(deviceToken = "")
        val conn = connection()
        conn.start()
        assertEquals("Relay URL and device token are not set", awaitStatus { it.detail == "Not reconnecting" && it.lastError == "Relay URL and device token are not set" }.lastError)

        settings = settings.copy(relayUrl = "ftp://relay.example.com", deviceToken = TOKEN)
        conn.start()
        val state = awaitStatus { it.lastError?.startsWith("Relay URL must start with") == true }
        assertEquals("Not reconnecting", state.detail)
        assertNoRequest()
        assertEquals(0, server.requestCount)
    }

    // --- reconnect -----------------------------------------------------------------------------------------

    @Test
    fun transientFailuresReconnectWithBackoffThatResetsAfterWelcome() {
        httpStatus(503)
        val conn = connection()
        conn.start()
        takeRequest()

        // Attempt 0 -> 1 s (from the injected backoff); nothing happens until the virtual clock reaches it.
        var state = awaitStatus { it.detail == "Reconnecting in 1s" }
        assertEquals(RelayPhase.OFFLINE, state.phase)
        assertEquals("HTTP 503", state.lastError)
        assertEquals(listOf(0), backoffAttempts.toList())
        httpStatus(503)
        afterBackoff(1, 999)
        assertNoRequest()
        scheduler.advanceTimeBy(1)
        scheduler.runCurrent()
        takeRequest()

        // Attempt 1 -> 2 s.
        state = awaitStatus { it.detail == "Reconnecting in 2s" }
        assertEquals(listOf(0, 1), backoffAttempts.toList())
        val side = upgrade()
        afterBackoff(2, 1_999)
        assertNoRequest()
        scheduler.advanceTimeBy(1)
        scheduler.runCurrent()
        takeRequest()
        side.welcome()
        awaitStatus { it.phase == RelayPhase.CONNECTED }

        // A normal server close after welcome is transient and restarts the backoff at attempt 0.
        val next = upgrade()
        side.socket().close(1011, "restarting")
        state = awaitStatus { it.phase == RelayPhase.OFFLINE }
        assertEquals("Reconnecting in 1s", state.detail)
        assertEquals("Closed (1011: restarting)", state.lastError)
        assertEquals(listOf(0, 1, 0), backoffAttempts.toList())
        afterBackoff(3, 1_000)
        scheduler.runCurrent()
        takeRequest()
        next.welcome()
        awaitStatus { it.phase == RelayPhase.CONNECTED }
        assertEquals(4, server.requestCount)
    }

    @Test
    fun networkAvailableSkipsTheRemainingBackoff() {
        httpStatus(503)
        val conn = connection(backoff = { 60_000L })
        conn.start()
        takeRequest()
        awaitStatus { it.detail == "Reconnecting in 60s" }

        val side = upgrade()
        conn.onNetworkAvailable() // no virtual time passes
        takeRequest()
        side.welcome()
        awaitStatus { it.phase == RelayPhase.CONNECTED }
        // While connected, network callbacks do not open a second socket.
        conn.onNetworkAvailable()
        assertNoRequest()
        // Make a stale timer observable. The skipped backoff was due at t=60s. Drop the live socket at
        // t=30s: the fresh backoff (60s) is then due at t=90s. If onNetworkAvailable had not cancelled
        // the old timer, it would fire at t=60s and reconnect early.
        scheduler.advanceTimeBy(30_000)
        scheduler.runCurrent()
        val reconnect = upgrade()
        side.socket().close(1011, "restarting")
        awaitCount(dispatcher.delays, 2) // the skipped backoff + the fresh one
        scheduler.advanceTimeBy(30_001) // t = 60.001s: past the cancelled deadline
        scheduler.runCurrent()
        assertNoRequest()
        assertEquals(2, server.requestCount)
        scheduler.advanceTimeBy(30_000) // t = 90.001s: the fresh backoff fires
        scheduler.runCurrent()
        takeRequest()
        reconnect.welcome()
        awaitStatus { it.phase == RelayPhase.CONNECTED }
        assertEquals(3, server.requestCount)
    }

    @Test
    fun stopClosesNormallyAndNeverReconnects() {
        val side = upgrade()
        val conn = connection()
        conn.start()
        takeRequest()
        side.welcome()
        awaitStatus { it.phase == RelayPhase.CONNECTED }

        conn.stop()
        assertEquals(1000, side.closeCodes.poll(WAIT_MS, TimeUnit.MILLISECONDS))
        val state = RelayStatus.state.value
        assertEquals(RelayPhase.OFFLINE, state.phase)
        assertEquals("Stopped", state.detail)
        upgrade()
        scheduler.advanceTimeBy(TimeUnit.HOURS.toMillis(1))
        scheduler.runCurrent()
        assertNoRequest()
        assertEquals(emptyList<Int>(), backoffAttempts.toList())
    }

    private companion object {
        const val TOKEN = "device-token-0123456789"
        const val DEVICE_ID = "3f2b8c1e-0000-4000-8000-000000000001"
        const val MODEL = "Pixel Test"
        const val WAIT_MS = 5_000L
        /** How long to watch for something that must NOT happen. */
        const val QUIET_MS = 300L
    }
}
