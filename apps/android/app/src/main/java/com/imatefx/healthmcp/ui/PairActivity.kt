package com.imatefx.healthmcp.ui

import android.content.Intent
import android.os.Bundle
import android.view.MotionEvent
import androidx.activity.ComponentActivity
import androidx.activity.compose.setContent
import androidx.activity.enableEdgeToEdge
import androidx.activity.viewModels
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.lifecycle.compose.collectAsStateWithLifecycle

/**
 * Cloud mode pairing. Opened by the `aihealthmcp://pair?relay=…&code=…` deep link (always asks for confirmation
 * and shows the relay host first) or from the main screen's "Pair with code" button (manual entry).
 */
class PairActivity : ComponentActivity() {
    private val viewModel: PairViewModel by viewModels()

    /** Set once a touch was rejected because another app's window covered this one (see [TapjackGuard]). */
    private var obscuredTouch by mutableStateOf(false)

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        enableEdgeToEdge()
        // Framework-level filter for fully obscured touches; dispatchTouchEvent also rejects partly obscured ones.
        window.decorView.filterTouchesWhenObscured = true
        if (savedInstanceState == null) viewModel.onLink(linkOf(intent))
        setContent {
            HealthMcpTheme {
                PairScreen(
                    vm = viewModel,
                    obscuredTouch = obscuredTouch,
                    onCancel = { finish() },
                    onDone = {
                        startActivity(
                            Intent(this, MainActivity::class.java).addFlags(Intent.FLAG_ACTIVITY_CLEAR_TOP),
                        )
                        finish()
                    },
                )
            }
        }
    }

    /**
     * Rejects touches that arrive while another window covers this one, fully or partly: an overlay could hide
     * the relay host while the user taps Pair. The gesture is cancelled so no button sees a half-delivered tap.
     */
    override fun dispatchTouchEvent(ev: MotionEvent): Boolean {
        if (!TapjackGuard.isObscured(ev.flags)) return super.dispatchTouchEvent(ev)
        obscuredTouch = true
        val cancel = MotionEvent.obtain(ev).apply { action = MotionEvent.ACTION_CANCEL }
        try {
            super.dispatchTouchEvent(cancel)
        } finally {
            cancel.recycle()
        }
        return true
    }

    override fun onNewIntent(intent: Intent) {
        super.onNewIntent(intent)
        setIntent(intent)
        viewModel.onLink(linkOf(intent))
    }

    private fun linkOf(intent: Intent?): String? =
        intent?.takeIf { it.action == Intent.ACTION_VIEW }?.dataString
}

@Composable
internal fun PairScreen(vm: PairViewModel, obscuredTouch: Boolean, onCancel: () -> Unit, onDone: () -> Unit) {
    val state by vm.state.collectAsStateWithLifecycle()
    PairContent(
        state = state,
        obscuredTouch = obscuredTouch,
        actions = PairActions(
            editManual = vm::editManual,
            setCustomRelay = vm::setCustomRelay,
            submitManual = vm::submitManual,
            confirm = vm::confirm,
            retry = vm::retry,
            toManual = vm::toManual,
            cancel = onCancel,
            done = onDone,
        ),
    )
}
