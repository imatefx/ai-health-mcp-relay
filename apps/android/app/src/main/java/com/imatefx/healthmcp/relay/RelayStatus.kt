package com.imatefx.healthmcp.relay

import androidx.annotation.VisibleForTesting
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.update
import kotlin.random.Random

enum class RelayPhase { OFFLINE, CONNECTING, CONNECTED }

data class RelayState(
    val phase: RelayPhase = RelayPhase.OFFLINE,
    val detail: String? = null,
    val lastError: String? = null,
    val sinceMillis: Long = System.currentTimeMillis(),
    /** The last call the relay sent that finished on this phone (any phase); null until the first one. */
    val lastCall: LastCall? = null,
)

/** A finished relay call: only the tool name, when it finished and whether it succeeded. Never any health values. */
data class LastCall(val tool: String, val atMillis: Long, val ok: Boolean)

/** Process-wide connection state shared by [RelayService] (writer) and the UI (reader). */
object RelayStatus {
    private val _state = MutableStateFlow(RelayState())
    val state: StateFlow<RelayState> = _state.asStateFlow()

    fun set(phase: RelayPhase, detail: String? = null, error: String? = null) {
        _state.update { old ->
            RelayState(
                phase = phase,
                detail = detail,
                lastError = error ?: old.lastError,
                sinceMillis = if (old.phase == phase) old.sinceMillis else System.currentTimeMillis(),
                lastCall = old.lastCall,
            )
        }
    }

    /** A relay call finished (result or error sent). Keeps everything else as is. */
    fun recordCall(tool: String, ok: Boolean, atMillis: Long = System.currentTimeMillis()) {
        _state.update { it.copy(lastCall = LastCall(tool, atMillis, ok)) }
    }

    /** Back to the initial state, including [RelayState.lastError] (which [set] never clears). Tests only. */
    @VisibleForTesting
    internal fun reset() {
        _state.value = RelayState()
    }
}

/** Reconnect delay: 1 s doubling per attempt, capped at 60 s, with "equal jitter" (50–100 % of the step). */
object Backoff {
    const val BASE_MS = 1_000L
    const val CAP_MS = 60_000L

    fun delayMs(attempt: Int, random: Random = Random.Default): Long {
        val step = minOf(CAP_MS, BASE_MS shl attempt.coerceIn(0, 6))
        val half = step / 2
        return half + random.nextLong(half + 1)
    }
}

/** URL helpers for the relay WebSocket endpoint. */
object RelayUrls {
    /** `https://host[:port][/prefix]` → `wss://host[:port][/prefix]/device/ws` (http → ws). */
    fun deviceSocketUrl(baseUrl: String): String {
        val base = baseUrl.trim().trimEnd('/')
        val ws = when {
            base.startsWith("https://", ignoreCase = true) -> "wss://" + base.substring("https://".length)
            base.startsWith("http://", ignoreCase = true) -> "ws://" + base.substring("http://".length)
            base.startsWith("wss://", ignoreCase = true) || base.startsWith("ws://", ignoreCase = true) -> base
            else -> throw IllegalArgumentException("Relay URL must start with https:// or http://, got '$baseUrl'")
        }
        require(ws.substringAfter("://").isNotBlank()) { "Relay URL has no host: '$baseUrl'" }
        return "$ws/device/ws"
    }
}
