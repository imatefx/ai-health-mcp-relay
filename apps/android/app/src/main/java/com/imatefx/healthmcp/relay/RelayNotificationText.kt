package com.imatefx.healthmcp.relay

import java.net.URI

/** What one relay notification shows. [publicTitle] is all the lock screen gets (VISIBILITY_PRIVATE). */
data class RelayNotificationContent(
    val title: String,
    val text: String,
    val publicTitle: String,
    /** Time the system renders in the header (the last call), or null to hide it. */
    val whenMillis: Long? = null,
)

/**
 * Plain-language notification text for the relay, kept free of Android so it is unit-tested on the JVM.
 *
 * Privacy: the only call data ever shown is the tool name (sanitised to an identifier) and its time. Raw error
 * strings are mapped to short fixed phrases, so nothing a server or tool sends ends up in the notification verbatim.
 */
object RelayNotificationText {
    const val PUBLIC_CONNECTED = "Health relay connected"
    const val PUBLIC_CONNECTING = "Health relay connecting"
    const val PUBLIC_OFFLINE = "Health relay offline"
    const val PUBLIC_PAUSED = "Health relay paused"
    const val PUBLIC_ALERT = "Health relay needs attention"

    private const val MINUTE = 60_000L
    private const val HOUR = 60 * MINUTE
    private const val DAY = 24 * HOUR
    private const val MAX_TOOL_CHARS = 40
    private val TOOL_NAME = Regex("[A-Za-z0-9_.-]+")

    /** The ongoing foreground-service notification for [state]. */
    fun ongoing(state: RelayState, relayUrl: String, nowMillis: Long): RelayNotificationContent {
        val host = host(relayUrl)
        if (isRevoked(state)) return revoked()
        return when (state.phase) {
            RelayPhase.CONNECTED -> {
                val last = state.lastCall
                val lastText = if (last == null) {
                    "No requests yet"
                } else {
                    val outcome = if (last.ok) "" else ", failed"
                    "Last request ${relativeTime(last.atMillis, nowMillis)} (${toolName(last.tool)}$outcome)"
                }
                RelayNotificationContent(
                    title = "Health relay connected",
                    text = listOfNotNull(host?.let { "Connected to $it" } ?: "Connected", lastText).joinToString(" · "),
                    publicTitle = PUBLIC_CONNECTED,
                    whenMillis = last?.atMillis,
                )
            }
            RelayPhase.CONNECTING -> RelayNotificationContent(
                title = "Health relay connecting…",
                text = host?.let { "Connecting to $it…" } ?: "Connecting…",
                publicTitle = PUBLIC_CONNECTING,
            )
            RelayPhase.OFFLINE -> {
                val retrying = state.detail?.startsWith(RelayConnection.RETRYING_DETAIL_PREFIX) == true
                val halted = state.detail == RelayConnection.HALTED_DETAIL
                val parts = buildList {
                    add("Offline")
                    if (retrying) add("retrying")
                    if (retrying || halted) humanError(state.lastError)?.let(::add)
                }
                RelayNotificationContent(
                    title = "Health relay offline",
                    text = parts.joinToString(" · "),
                    publicTitle = PUBLIC_OFFLINE,
                )
            }
        }
    }

    /** Posted after the user taps Pause: the relay is stopped until Resume. */
    fun paused(): RelayNotificationContent = RelayNotificationContent(
        title = "Relay paused — your AI can't read health data",
        text = "Tap Resume to reconnect",
        publicTitle = PUBLIC_PAUSED,
    )

    /** The relay removed this phone from the account. */
    fun revoked(): RelayNotificationContent = RelayNotificationContent(
        title = "Removed from your account",
        text = "Tap to pair again",
        publicTitle = PUBLIC_ALERT,
    )

    fun isRevoked(state: RelayState): Boolean =
        state.phase == RelayPhase.OFFLINE && state.lastError == RelayConnection.REVOKED_MESSAGE

    /** `https://health.example.com/prefix` → `health.example.com` (port kept when not default); null if blank. */
    fun host(relayUrl: String): String? {
        val trimmed = relayUrl.trim()
        if (trimmed.isEmpty()) return null
        val uri = try {
            URI(trimmed)
        } catch (e: Exception) {
            null
        }
        val host = uri?.host ?: trimmed.substringAfter("://").substringBefore('/').substringBefore(':')
        if (host.isBlank()) return null
        val port = uri?.port ?: -1
        return if (port > 0) "$host:$port" else host
    }

    /** "just now", "5 min ago", "3 h ago", "2 d ago". Future times (clock skew) count as just now. */
    fun relativeTime(thenMillis: Long, nowMillis: Long): String {
        val ago = nowMillis - thenMillis
        return when {
            ago < MINUTE -> "just now"
            ago < HOUR -> "${ago / MINUTE} min ago"
            ago < DAY -> "${ago / HOUR} h ago"
            else -> "${ago / DAY} d ago"
        }
    }

    /** The tool name as an identifier only; anything else (e.g. a value smuggled into the name) is dropped. */
    fun toolName(raw: String): String {
        val name = raw.trim()
        return if (name.length <= MAX_TOOL_CHARS && TOOL_NAME.matches(name)) name else "unknown tool"
    }

    /** A short fixed phrase for a raw connection error; never echoes the raw text. */
    fun humanError(raw: String?): String? {
        if (raw.isNullOrBlank()) return null
        val e = raw.lowercase()
        val http = Regex("""http (\d{3})""").find(e)?.groupValues?.get(1)?.toInt()
        return when {
            raw == RelayConnection.REVOKED_MESSAGE -> "Removed from your account"
            http == 401 || "unauthorized" in e -> "Device token rejected"
            "replaced by another phone" in e -> "Another phone took over"
            "rejected hello" in e -> "Relay rejected this app"
            "not set" in e -> "Not set up"
            "relay url" in e -> "Invalid relay address"
            http != null && http >= 500 -> "Relay server error"
            http != null -> "Relay refused the connection"
            "unable to resolve host" in e || "no address associated" in e -> "No internet connection"
            "timeout" in e || "timed out" in e -> "Relay not responding"
            "failed to connect" in e || "refused" in e || "unreachable" in e -> "Can't reach the relay"
            else -> "Connection lost"
        }
    }
}
