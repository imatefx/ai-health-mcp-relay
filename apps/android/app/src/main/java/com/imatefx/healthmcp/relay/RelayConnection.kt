package com.imatefx.healthmcp.relay

import android.content.Context
import android.os.Build
import android.util.Log
import com.imatefx.healthmcp.BuildConfig
import com.imatefx.healthmcp.data.Settings
import com.imatefx.healthmcp.data.SettingsStore
import com.imatefx.healthmcp.relay.tools.ToolEnv
import com.imatefx.healthmcp.relay.tools.ToolEnvFactory
import com.imatefx.healthmcp.relay.tools.ToolRegistry
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Job
import kotlinx.coroutines.TimeoutCancellationException
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Semaphore
import kotlinx.coroutines.sync.withPermit
import kotlinx.coroutines.withTimeout
import okhttp3.OkHttpClient
import okhttp3.Request
import okhttp3.Response
import okhttp3.WebSocket
import okhttp3.WebSocketListener
import java.time.ZoneId
import java.util.concurrent.TimeUnit

/**
 * One outbound WebSocket to `<relay>/device/ws` (docs/relay-protocol.md): sends `hello` on open, runs each
 * `call` concurrently (at most [MAX_CONCURRENT_CALLS]) under its `timeoutMs`, and reconnects with [Backoff].
 *
 * Permanent failures (401, close 4000 "replaced", close 4002 bad hello) halt reconnection until [start] is
 * called again, so two phones or a bad token do not loop forever.
 *
 * Revocation (hosted relay, docs/relay-protocol.md "Pairing"): close 4003, or HTTP 401 at the upgrade while the
 * settings come from a pairing, halts with [REVOKED_MESSAGE] and runs [Dependencies.onRevoked], which clears the
 * token and turns Keep connected off.
 */
class RelayConnection internal constructor(
    private val scope: CoroutineScope,
    private val deps: Dependencies,
) {
    constructor(context: Context, scope: CoroutineScope, afterRevoked: (newlyRevoked: Boolean) -> Unit = {}) :
        this(scope, Dependencies.forApp(context.applicationContext, afterRevoked))

    /**
     * Everything the connection talks to besides the socket protocol itself. Production wiring is [forApp]; JVM
     * tests substitute settings, device info (Build.MODEL is null off-device), tools, the HTTP client and backoff.
     */
    internal class Dependencies(
        val settings: suspend () -> Settings,
        val deviceId: suspend () -> String,
        val deviceModel: () -> String,
        val appVersion: String,
        val timezone: () -> ZoneId,
        val registry: ToolRegistry,
        val toolEnv: suspend () -> ToolEnv,
        val http: OkHttpClient,
        val backoffMs: (attempt: Int) -> Long,
        /** The relay revoked this phone: persist that (clear the token, stop auto-connecting). */
        val onRevoked: suspend () -> Unit = {},
    ) {
        companion object {
            fun forApp(appContext: Context, afterRevoked: (newlyRevoked: Boolean) -> Unit = {}): Dependencies {
                val store = SettingsStore(appContext)
                val envFactory = ToolEnvFactory(appContext)
                return Dependencies(
                    settings = { store.current() },
                    deviceId = { store.deviceId() },
                    deviceModel = { Build.MODEL },
                    appVersion = BuildConfig.VERSION_NAME,
                    timezone = { ZoneId.systemDefault() },
                    registry = ToolRegistry(),
                    toolEnv = { envFactory.create() },
                    http = OkHttpClient.Builder()
                        .pingInterval(20, TimeUnit.SECONDS)
                        .connectTimeout(15, TimeUnit.SECONDS)
                        .readTimeout(0, TimeUnit.MILLISECONDS)
                        .build(),
                    backoffMs = { attempt -> Backoff.delayMs(attempt) },
                    onRevoked = { afterRevoked(store.markRevoked()) },
                )
            }
        }
    }

    private val registry = deps.registry
    private val callPermits = Semaphore(MAX_CONCURRENT_CALLS)
    private val http = deps.http

    // Guarded by `this`.
    private var socket: WebSocket? = null
    private var attempt = 0
    private var reconnectJob: Job? = null
    private var running = false
    private var halted = false
    private var paired = false

    fun start() {
        synchronized(this) {
            if (running && !halted) return
            running = true
            halted = false
            attempt = 0
        }
        connect()
    }

    fun stop() {
        val old = synchronized(this) {
            running = false
            reconnectJob?.cancel()
            reconnectJob = null
            socket.also { socket = null }
        }
        old?.close(1000, "stopped")
        RelayStatus.set(RelayPhase.OFFLINE, "Stopped")
    }

    /** Network came back: skip the remaining backoff and reconnect now. */
    fun onNetworkAvailable() {
        val reconnect = synchronized(this) {
            if (!running || halted || socket != null) return
            reconnectJob?.cancel()
            reconnectJob = null
            attempt = 0
            true
        }
        if (reconnect) connect()
    }

    private fun connect() {
        scope.launch {
            val settings = deps.settings()
            if (!settings.isConfigured) {
                halt("Relay URL and device token are not set")
                return@launch
            }
            val url = try {
                RelayUrls.deviceSocketUrl(settings.relayUrl)
            } catch (e: IllegalArgumentException) {
                halt(e.message ?: "Invalid relay URL")
                return@launch
            }
            val request = Request.Builder()
                .url(url)
                .header("Authorization", "Bearer ${settings.deviceToken}")
                .build()
            synchronized(this@RelayConnection) {
                if (!running || halted || socket != null) return@launch
                paired = settings.paired
                RelayStatus.set(RelayPhase.CONNECTING, "Connecting to ${settings.relayUrl}")
                socket = http.newWebSocket(request, Listener())
            }
        }
    }

    private fun isCurrent(ws: WebSocket) = synchronized(this) { socket === ws }

    private fun halt(message: String) {
        synchronized(this) { halted = true }
        RelayStatus.set(RelayPhase.OFFLINE, HALTED_DETAIL, message)
    }

    private fun onDisconnected(ws: WebSocket, closeCode: Int?, httpCode: Int?, reason: String) {
        val wasPaired = synchronized(this) {
            if (socket !== ws) return
            socket = null
            if (!running) return
            paired
        }
        if (closeCode == RelayProtocol.CLOSE_REVOKED || (httpCode == 401 && wasPaired)) {
            halt(REVOKED_MESSAGE)
            scope.launch { deps.onRevoked() }
            return
        }
        val permanent = when {
            httpCode == 401 -> "Unauthorized (HTTP 401): check the device token"
            closeCode == RelayProtocol.CLOSE_REPLACED -> "Replaced by another phone connection (4000)"
            closeCode == RelayProtocol.CLOSE_BAD_HELLO -> "Relay rejected hello (4002): $reason"
            else -> null
        }
        if (permanent != null) {
            halt(permanent)
            return
        }
        val wait = synchronized(this) { deps.backoffMs(attempt++) }
        RelayStatus.set(RelayPhase.OFFLINE, "$RETRYING_DETAIL_PREFIX${(wait + 999) / 1000}s", reason)
        synchronized(this) {
            reconnectJob?.cancel()
            reconnectJob = scope.launch {
                delay(wait)
                synchronized(this@RelayConnection) { reconnectJob = null }
                connect()
            }
        }
    }

    private suspend fun hello(): String = RelayProtocol.encodeHello(
        RelayProtocol.Hello(
            device = RelayProtocol.Device(
                id = deps.deviceId(),
                model = deps.deviceModel(),
                appVersion = deps.appVersion,
            ),
            timezone = deps.timezone().id,
            tools = registry.manifest(),
        )
    )

    private fun handleCall(ws: WebSocket, call: RelayProtocol.Call) {
        scope.launch {
            var ok = false
            val result = try {
                withTimeout(call.timeoutMs) {
                    callPermits.withPermit {
                        val outcome = registry.call(call.tool, call.arguments) { deps.toolEnv() }
                        ok = !outcome.isError
                        if (outcome.isError) RelayProtocol.error(call.id, outcome.text)
                        else RelayProtocol.success(call.id, outcome.text)
                    }
                }
            } catch (e: TimeoutCancellationException) {
                RelayProtocol.error(call.id, "Timed out on the phone after ${call.timeoutMs} ms")
            }
            // Only the tool name and the outcome: never the arguments or the result text.
            RelayStatus.recordCall(call.tool, ok)
            // Send on the socket the call arrived on; if it has closed, the relay already failed the call.
            ws.send(RelayProtocol.encodeResult(result))
        }
    }

    private inner class Listener : WebSocketListener() {
        override fun onOpen(webSocket: WebSocket, response: Response) {
            if (!isCurrent(webSocket)) return
            RelayStatus.set(RelayPhase.CONNECTING, "Connected, sending hello")
            scope.launch { webSocket.send(hello()) }
        }

        override fun onMessage(webSocket: WebSocket, text: String) {
            if (!isCurrent(webSocket)) return
            val message = try {
                RelayProtocol.decode(text)
            } catch (e: Exception) {
                Log.w(TAG, "Ignoring malformed frame", e)
                return
            }
            when (message) {
                is RelayProtocol.Incoming.WelcomeMsg -> {
                    synchronized(this@RelayConnection) { attempt = 0 }
                    RelayStatus.set(RelayPhase.CONNECTED, "Protocol ${message.welcome.protocol}")
                }
                is RelayProtocol.Incoming.CallMsg -> handleCall(webSocket, message.call)
                is RelayProtocol.Incoming.Unknown -> Log.d(TAG, "Ignoring message type ${message.type}")
            }
        }

        override fun onClosing(webSocket: WebSocket, code: Int, reason: String) {
            webSocket.close(1000, null)
        }

        override fun onClosed(webSocket: WebSocket, code: Int, reason: String) {
            onDisconnected(webSocket, code, null, "Closed ($code${if (reason.isNotEmpty()) ": $reason" else ""})")
        }

        override fun onFailure(webSocket: WebSocket, t: Throwable, response: Response?) {
            val reason = response?.let { "HTTP ${it.code}" } ?: (t.message ?: t::class.java.simpleName)
            onDisconnected(webSocket, null, response?.code, reason)
        }
    }

    companion object {
        /** Shown when the hosted relay removed this phone (close 4003, or 401 after pairing). */
        const val REVOKED_MESSAGE = "This phone was removed from your account. Pair again."
        /** [RelayState.detail] after a permanent failure: no reconnect is scheduled. */
        const val HALTED_DETAIL = "Not reconnecting"
        /** [RelayState.detail] prefix while a reconnect is scheduled. */
        const val RETRYING_DETAIL_PREFIX = "Reconnecting in "
        private const val TAG = "RelayConnection"
        private const val MAX_CONCURRENT_CALLS = 4
    }
}
