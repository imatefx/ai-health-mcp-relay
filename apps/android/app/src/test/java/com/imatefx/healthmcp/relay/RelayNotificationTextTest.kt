package com.imatefx.healthmcp.relay

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class RelayNotificationTextTest {
    private val url = "https://health.example.com"
    private val now = 1_800_000_000_000L

    private fun connected(lastCall: LastCall? = null) =
        RelayState(phase = RelayPhase.CONNECTED, detail = "Protocol 1", lastError = "Closed (1006)", lastCall = lastCall)

    @Test
    fun connectedWithoutRequestsSaysSo() {
        val c = RelayNotificationText.ongoing(connected(), url, now)
        assertEquals("Health relay connected", c.title)
        assertEquals("Connected to health.example.com · No requests yet", c.text)
        assertEquals(RelayNotificationText.PUBLIC_CONNECTED, c.publicTitle)
        assertNull("no header time without a call", c.whenMillis)
    }

    @Test
    fun connectedShowsLastRequestToolAndRelativeTime() {
        val at = now - 2 * 60_000L - 5_000
        val c = RelayNotificationText.ongoing(connected(LastCall("get_steps", at, ok = true)), url, now)
        assertEquals("Connected to health.example.com · Last request 2 min ago (get_steps)", c.text)
        assertEquals(at, c.whenMillis)

        val failed = RelayNotificationText.ongoing(connected(LastCall("get_sleep", now, ok = false)), url, now)
        assertEquals("Connected to health.example.com · Last request just now (get_sleep, failed)", failed.text)
    }

    @Test
    fun connectingNamesTheHostOnly() {
        val state = RelayState(RelayPhase.CONNECTING, "Connecting to $url/prefix", lastError = "HTTP 502")
        val c = RelayNotificationText.ongoing(state, "$url/prefix", now)
        assertEquals("Health relay connecting…", c.title)
        assertEquals("Connecting to health.example.com…", c.text)
        assertEquals(RelayNotificationText.PUBLIC_CONNECTING, c.publicTitle)
        assertEquals("Connecting…", RelayNotificationText.ongoing(state, "", now).text)
    }

    @Test
    fun offlineRetryingShowsAShortHumanError() {
        val state = RelayState(
            RelayPhase.OFFLINE, "${RelayConnection.RETRYING_DETAIL_PREFIX}4s",
            "Unable to resolve host \"health.example.com\": No address associated with hostname",
        )
        val c = RelayNotificationText.ongoing(state, url, now)
        assertEquals("Health relay offline", c.title)
        assertEquals("Offline · retrying · No internet connection", c.text)
        assertEquals(RelayNotificationText.PUBLIC_OFFLINE, c.publicTitle)

        val halted = RelayState(RelayPhase.OFFLINE, RelayConnection.HALTED_DETAIL, "Replaced by another phone connection (4000)")
        assertEquals("Offline · Another phone took over", RelayNotificationText.ongoing(halted, url, now).text)

        // Stopped by the user: no stale error.
        val stopped = RelayState(RelayPhase.OFFLINE, "Stopped", "Closed (1006)")
        assertEquals("Offline", RelayNotificationText.ongoing(stopped, url, now).text)
    }

    @Test
    fun revokedAndPausedTexts() {
        val revokedState = RelayState(RelayPhase.OFFLINE, RelayConnection.HALTED_DETAIL, RelayConnection.REVOKED_MESSAGE)
        assertTrue(RelayNotificationText.isRevoked(revokedState))
        val ongoing = RelayNotificationText.ongoing(revokedState, url, now)
        assertEquals(RelayNotificationText.revoked(), ongoing)
        assertEquals("Removed from your account", ongoing.title)
        assertEquals("Tap to pair again", ongoing.text)
        assertFalse(RelayNotificationText.isRevoked(revokedState.copy(phase = RelayPhase.CONNECTING)))

        val paused = RelayNotificationText.paused()
        assertEquals("Relay paused — your AI can't read health data", paused.title)
        assertEquals(RelayNotificationText.PUBLIC_PAUSED, paused.publicTitle)
    }

    @Test
    fun noValuesLeakFromToolNamesOrErrors() {
        // A tool name carrying data, and a raw error echoing a payload, are both replaced by fixed text.
        val sneaky = LastCall("get_steps: 8421 steps, hr 72", now, ok = true)
        val rawError = "Closed (4999: weight=81.2kg glucose 5.4)"
        val state = connected(sneaky).copy(lastError = rawError)
        val all = listOf(
            RelayNotificationText.ongoing(state, url, now),
            RelayNotificationText.ongoing(
                RelayState(RelayPhase.OFFLINE, "${RelayConnection.RETRYING_DETAIL_PREFIX}1s", rawError, lastCall = sneaky),
                url, now,
            ),
        )
        for (c in all) {
            val shown = listOf(c.title, c.text, c.publicTitle).joinToString("\n")
            for (value in listOf("8421", "72", "81.2", "5.4", "weight", "glucose", "steps,")) {
                assertFalse("'$value' leaked into: $shown", value in shown)
            }
        }
        assertEquals("Connected to health.example.com · Last request just now (unknown tool)", all[0].text)
        assertEquals("Offline · retrying · Connection lost", all[1].text)
        assertEquals("unknown tool", RelayNotificationText.toolName("x".repeat(41)))
        assertEquals("get_health_overview", RelayNotificationText.toolName(" get_health_overview "))
    }

    @Test
    fun publicVersionsCarryNoDetail() {
        val states = listOf(
            connected(LastCall("get_steps", now, ok = true)),
            RelayState(RelayPhase.CONNECTING),
            RelayState(RelayPhase.OFFLINE, "${RelayConnection.RETRYING_DETAIL_PREFIX}1s", "HTTP 503"),
        )
        for (s in states) {
            val p = RelayNotificationText.ongoing(s, url, now).publicTitle
            assertFalse(p, "get_steps" in p || "example" in p)
        }
    }

    @Test
    fun humanErrorMapsKnownFailures() {
        val cases = mapOf(
            "HTTP 401" to "Device token rejected",
            "Unauthorized (HTTP 401): check the device token" to "Device token rejected",
            "Relay rejected hello (4002): bad version" to "Relay rejected this app",
            "Relay URL and device token are not set" to "Not set up",
            "Relay URL must start with https:// or http://, got 'x'" to "Invalid relay address",
            "HTTP 502" to "Relay server error",
            "HTTP 404" to "Relay refused the connection",
            "timeout" to "Relay not responding",
            "Failed to connect to /10.0.0.1:443" to "Can't reach the relay",
            "Closed (1006)" to "Connection lost",
            RelayConnection.REVOKED_MESSAGE to "Removed from your account",
        )
        cases.forEach { (raw, human) -> assertEquals(raw, human, RelayNotificationText.humanError(raw)) }
        assertNull(RelayNotificationText.humanError(null))
        assertNull(RelayNotificationText.humanError(" "))
    }

    @Test
    fun hostAndRelativeTime() {
        assertEquals("health.example.com", RelayNotificationText.host("https://health.example.com/"))
        assertEquals("10.0.2.2:8080", RelayNotificationText.host("http://10.0.2.2:8080/relay"))
        assertEquals("relay.local", RelayNotificationText.host("relay.local/x y"))
        assertNull(RelayNotificationText.host("  "))
        assertNull(RelayNotificationText.host("https:///path"))

        assertEquals("just now", RelayNotificationText.relativeTime(now + 5_000, now))
        assertEquals("just now", RelayNotificationText.relativeTime(now - 59_999, now))
        assertEquals("1 min ago", RelayNotificationText.relativeTime(now - 60_000, now))
        assertEquals("3 h ago", RelayNotificationText.relativeTime(now - 3 * 3_600_000L - 1, now))
        assertEquals("2 d ago", RelayNotificationText.relativeTime(now - 2 * 86_400_000L, now))
    }

    @Test
    fun contentEqualityDedupesUnchangedNotifications() {
        val a = RelayNotificationText.ongoing(connected(LastCall("get_steps", now - 120_000, true)), url, now)
        val b = RelayNotificationText.ongoing(connected(LastCall("get_steps", now - 120_000, true)), url, now + 20_000)
        assertEquals("same minute, same content: not re-posted", a, b)
        // Flapping between offline retries only changes the countdown detail, not the text.
        val r1 = RelayState(RelayPhase.OFFLINE, "${RelayConnection.RETRYING_DETAIL_PREFIX}1s", "Closed (1006)")
        val r2 = r1.copy(detail = "${RelayConnection.RETRYING_DETAIL_PREFIX}4s", sinceMillis = 1)
        assertEquals(RelayNotificationText.ongoing(r1, url, now), RelayNotificationText.ongoing(r2, url, now))
    }
}
