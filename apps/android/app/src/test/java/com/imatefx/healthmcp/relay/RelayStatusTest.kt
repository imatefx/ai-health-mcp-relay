package com.imatefx.healthmcp.relay

import com.imatefx.healthmcp.data.Settings
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import kotlin.random.Random

class RelayStatusTest {

    @Test
    fun errorIsStickyUntilReplacedAndSinceOnlyMovesOnPhaseChange() {
        RelayStatus.set(RelayPhase.OFFLINE, "reset", error = "baseline")
        RelayStatus.set(RelayPhase.CONNECTING, "Connecting to https://relay")
        val connecting = RelayStatus.state.value
        assertEquals(RelayPhase.CONNECTING, connecting.phase)
        assertEquals("Connecting to https://relay", connecting.detail)
        assertEquals("previous error kept when none is given", "baseline", connecting.lastError)

        RelayStatus.set(RelayPhase.CONNECTING, "Connected, sending hello")
        val sameUnchanged = RelayStatus.state.value
        assertEquals("Connected, sending hello", sameUnchanged.detail)
        assertEquals("same phase keeps its start time", connecting.sinceMillis, sameUnchanged.sinceMillis)

        RelayStatus.set(RelayPhase.OFFLINE, "Reconnecting in 1s", "Closed (1006)")
        val offline = RelayStatus.state.value
        assertEquals(RelayPhase.OFFLINE, offline.phase)
        assertEquals("Closed (1006)", offline.lastError)
        assertTrue(offline.sinceMillis >= connecting.sinceMillis)
    }

    @Test
    fun recordCallKeepsOnlyTheLatestCallAcrossPhaseChanges() {
        RelayStatus.reset()
        assertNull(RelayStatus.state.value.lastCall)
        RelayStatus.set(RelayPhase.CONNECTED, "Protocol 1")
        RelayStatus.recordCall("get_steps", ok = true, atMillis = 1_000)
        RelayStatus.recordCall("get_sleep", ok = false, atMillis = 2_000)
        val connected = RelayStatus.state.value
        assertEquals(LastCall("get_sleep", 2_000, ok = false), connected.lastCall)
        assertEquals("recording a call does not touch the phase", RelayPhase.CONNECTED, connected.phase)
        assertEquals("Protocol 1", connected.detail)

        RelayStatus.set(RelayPhase.OFFLINE, "Reconnecting in 1s", "Closed (1006)")
        assertEquals("kept across reconnects", LastCall("get_sleep", 2_000, ok = false), RelayStatus.state.value.lastCall)
        RelayStatus.reset()
        assertNull(RelayStatus.state.value.lastCall)
    }

    @Test
    fun defaultStateIsOfflineWithoutError() {
        val state = RelayState()
        assertEquals(RelayPhase.OFFLINE, state.phase)
        assertNull(state.detail)
        assertNull(state.lastError)
    }

    @Test
    fun firstBackoffIsBetweenHalfAndOneSecondWithDefaultRandom() {
        repeat(50) {
            val d = Backoff.delayMs(0)
            assertTrue("$d", d in 500L..1000L)
        }
        // Fixed seed: deterministic; negative attempts are clamped to the first step.
        assertEquals(Backoff.delayMs(0, Random(7)), Backoff.delayMs(-3, Random(7)))
    }

    @Test
    fun settingsAreConfiguredOnlyWithUrlAndToken() {
        assertTrue(Settings("https://relay.example", "token-1234567890", keepConnected = false).isConfigured)
        assertFalse(Settings("", "token-1234567890", keepConnected = true).isConfigured)
        assertFalse(Settings("https://relay.example", "   ", keepConnected = true).isConfigured)
    }
}
