package com.imatefx.healthmcp.ui

import android.view.MotionEvent
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class TapjackGuardTest {
    @Test
    fun rejectsFullyAndPartiallyObscuredTouches() {
        assertTrue(TapjackGuard.isObscured(MotionEvent.FLAG_WINDOW_IS_OBSCURED))
        assertTrue(TapjackGuard.isObscured(MotionEvent.FLAG_WINDOW_IS_PARTIALLY_OBSCURED))
        assertTrue(TapjackGuard.isObscured(MotionEvent.FLAG_WINDOW_IS_OBSCURED or 0x100))
        assertFalse(TapjackGuard.isObscured(0))
        assertFalse(TapjackGuard.isObscured(0x100))
    }

    @Test
    fun confirmationArmsOnlyAfterTheDelayAndRearmsOnEveryNewLink() {
        var now = 10_000L
        val gate = ConfirmGate(clock = { now })
        assertFalse("nothing pending", gate.canConfirm())

        gate.rearm()
        assertFalse(gate.canConfirm())
        assertEquals(TapjackGuard.ARM_DELAY_MS, gate.remainingMs())
        now += TapjackGuard.ARM_DELAY_MS - 1
        assertFalse("a tap 999 ms after the link arrived is ignored", gate.canConfirm())
        now += 1
        assertTrue(gate.canConfirm())
        assertEquals(0, gate.remainingMs())

        // A swapped-in link (onNewIntent) disarms the button again.
        gate.rearm()
        assertFalse(gate.canConfirm())
        now += TapjackGuard.ARM_DELAY_MS
        assertTrue(gate.canConfirm())

        gate.clear()
        assertFalse(gate.canConfirm())
    }
}
