package com.imatefx.healthmcp.ui

import android.annotation.SuppressLint
import android.view.MotionEvent

/**
 * Tapjacking protection for the pairing screen. `PairActivity` is reachable from any app or web page through the
 * `aihealthmcp://pair` deep link, and its confirmation is the only thing that stops a malicious link from moving
 * the phone to someone else's relay. On Android 9-11 an untrusted overlay can still pass touches through to the
 * window below, so:
 *  - touches delivered while another window covers ours (fully or partly) are rejected, and
 *  - the Pair button only arms [ARM_DELAY_MS] after a link arrives, so a tap already in progress cannot land on a
 *    link that was swapped in underneath it.
 */
object TapjackGuard {
    const val ARM_DELAY_MS = 1_000L

    // FLAG_WINDOW_IS_PARTIALLY_OBSCURED is API 29; on older releases the bit is simply never set.
    @SuppressLint("InlinedApi")
    const val OBSCURED_FLAGS = MotionEvent.FLAG_WINDOW_IS_OBSCURED or MotionEvent.FLAG_WINDOW_IS_PARTIALLY_OBSCURED

    /** True when a touch with these [MotionEvent.getFlags] arrived through or beside another app's window. */
    fun isObscured(eventFlags: Int): Boolean = eventFlags and OBSCURED_FLAGS != 0
}

/**
 * Arms the pairing confirmation [delayMs] after each new link. [clock] is a monotonic millisecond clock
 * (SystemClock.uptimeMillis in the app, a fake in tests).
 */
class ConfirmGate(private val clock: () -> Long, private val delayMs: Long = TapjackGuard.ARM_DELAY_MS) {
    private var armedAt: Long? = null

    /** A new link arrived: the confirmation is disarmed until [delayMs] has passed. */
    fun rearm() {
        armedAt = clock() + delayMs
    }

    /** Milliseconds until [canConfirm] turns true (0 when it already is or no link is pending). */
    fun remainingMs(): Long = armedAt?.let { (it - clock()).coerceAtLeast(0) } ?: 0

    /** True only for a link that has been on screen for at least [delayMs]. */
    fun canConfirm(): Boolean = armedAt?.let { clock() >= it } ?: false

    fun clear() {
        armedAt = null
    }
}
