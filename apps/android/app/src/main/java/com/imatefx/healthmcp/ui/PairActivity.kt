package com.imatefx.healthmcp.ui

import android.content.Intent
import android.os.Bundle
import android.view.MotionEvent
import androidx.activity.ComponentActivity
import androidx.activity.compose.setContent
import androidx.activity.enableEdgeToEdge
import androidx.activity.viewModels
import androidx.compose.foundation.isSystemInDarkTheme
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.Button
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Scaffold
import androidx.compose.material3.Text
import androidx.compose.material3.darkColorScheme
import androidx.compose.material3.lightColorScheme
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.KeyboardCapitalization
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.unit.dp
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
            MaterialTheme(colorScheme = if (isSystemInDarkTheme()) darkColorScheme() else lightColorScheme()) {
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
private fun PairScreen(vm: PairViewModel, obscuredTouch: Boolean, onCancel: () -> Unit, onDone: () -> Unit) {
    val state by vm.state.collectAsStateWithLifecycle()
    Scaffold { padding ->
        Column(
            modifier = Modifier
                .fillMaxSize()
                .padding(padding)
                .verticalScroll(rememberScrollState())
                .padding(16.dp),
            verticalArrangement = Arrangement.spacedBy(16.dp),
        ) {
            Text("Pair with code", style = MaterialTheme.typography.headlineSmall)
            if (obscuredTouch) {
                Text(
                    "Another app is drawing over this screen, so taps here are ignored. Close that app's overlay " +
                        "(chat bubble, screen filter or similar) and try again.",
                    style = MaterialTheme.typography.bodyMedium,
                    color = MaterialTheme.colorScheme.error,
                )
            }
            when (val s = state) {
                is PairUiState.Manual -> ManualEntry(s, vm, onCancel)
                is PairUiState.Confirm -> {
                    Text("Pair this phone with this relay?")
                    Text(s.request.host, style = MaterialTheme.typography.titleLarge, fontWeight = FontWeight.Bold)
                    Text("Code: ${s.request.code}", fontFamily = FontFamily.Monospace)
                    Text(
                        "Your AI assistant will be able to run read-only health queries on this phone through " +
                            "this relay. Only continue if you created this code yourself.",
                        style = MaterialTheme.typography.bodyMedium,
                    )
                    s.currentHost?.let {
                        Text(
                            "This replaces the current relay ($it).",
                            style = MaterialTheme.typography.bodyMedium,
                            color = MaterialTheme.colorScheme.error,
                        )
                    }
                    Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                        // Disabled for TapjackGuard.ARM_DELAY_MS after each new link.
                        Button(onClick = vm::confirm, enabled = s.armed) { Text("Pair") }
                        OutlinedButton(onClick = onCancel) { Text("Cancel") }
                    }
                }
                is PairUiState.InvalidLink -> {
                    Text("This pairing link can't be used.", style = MaterialTheme.typography.titleMedium)
                    Text(s.message, color = MaterialTheme.colorScheme.error)
                    Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                        Button(onClick = vm::toManual) { Text("Enter code manually") }
                        OutlinedButton(onClick = onCancel) { Text("Close") }
                    }
                }
                is PairUiState.Redeeming -> Row(
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(12.dp),
                ) {
                    CircularProgressIndicator()
                    Text("Pairing with ${s.host}…")
                }
                is PairUiState.Paired -> {
                    Text("Paired with ${s.host}.", style = MaterialTheme.typography.titleMedium)
                    Text("Keep connected is on. The phone now connects to your account's relay.")
                    Button(onClick = onDone) { Text("Done") }
                }
                is PairUiState.Failed -> {
                    Text("Pairing failed", style = MaterialTheme.typography.titleMedium)
                    Text(s.message, color = MaterialTheme.colorScheme.error)
                    Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                        Button(onClick = vm::retry) { Text("Try again") }
                        OutlinedButton(onClick = vm::toManual) { Text("Enter a new code") }
                    }
                }
            }
        }
    }
}

@Composable
private fun ManualEntry(s: PairUiState.Manual, vm: PairViewModel, onCancel: () -> Unit) {
    Text("Create a code on your relay's dashboard, then enter the relay address and the code here.")
    OutlinedTextField(
        value = s.relayUrl,
        onValueChange = { vm.editManual(it, s.code) },
        label = { Text("Relay URL") },
        placeholder = { Text("https://relay.example.com") },
        singleLine = true,
        keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Uri),
        modifier = Modifier.fillMaxWidth(),
    )
    OutlinedTextField(
        value = s.code,
        onValueChange = { vm.editManual(s.relayUrl, it) },
        label = { Text("Pairing code") },
        placeholder = { Text("ABCD-1234") },
        singleLine = true,
        keyboardOptions = KeyboardOptions(
            keyboardType = KeyboardType.Ascii,
            capitalization = KeyboardCapitalization.Characters,
            autoCorrectEnabled = false,
        ),
        modifier = Modifier.fillMaxWidth(),
    )
    s.error?.let { Text(it, color = MaterialTheme.colorScheme.error) }
    Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
        Button(onClick = vm::submitManual) { Text("Pair") }
        OutlinedButton(onClick = onCancel) { Text("Cancel") }
    }
}
