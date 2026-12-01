package com.imatefx.healthmcp.ui

import androidx.compose.animation.AnimatedContent
import androidx.compose.animation.core.tween
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.animation.slideInVertically
import androidx.compose.animation.togetherWith
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ColumnScope
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.KeyboardActions
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Scaffold
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.semantics.LiveRegionMode
import androidx.compose.ui.semantics.heading
import androidx.compose.ui.semantics.liveRegion
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.ImeAction
import androidx.compose.ui.text.input.KeyboardCapitalization
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.imatefx.healthmcp.BuildConfig
import com.imatefx.healthmcp.pairing.PairingDefaults

/** User actions on the pairing screen; see [PairViewModel]. */
class PairActions(
    val editManual: (relayUrl: String, code: String) -> Unit = { _, _ -> },
    val setCustomRelay: (Boolean) -> Unit = {},
    val submitManual: () -> Unit = {},
    val confirm: () -> Unit = {},
    val retry: () -> Unit = {},
    val toManual: () -> Unit = {},
    val cancel: () -> Unit = {},
    val done: () -> Unit = {},
)

@Composable
fun PairContent(state: PairUiState, obscuredTouch: Boolean, actions: PairActions) {
    Scaffold(containerColor = MaterialTheme.colorScheme.surface) { padding ->
        Column(
            modifier = Modifier
                .fillMaxSize()
                .padding(padding)
                .verticalScroll(rememberScrollState())
                .padding(horizontal = 20.dp, vertical = 8.dp),
            verticalArrangement = Arrangement.spacedBy(20.dp),
        ) {
            Row(verticalAlignment = Alignment.CenterVertically) {
                IconButton(onClick = actions.cancel) {
                    Icon(AppIcons.ArrowBack, contentDescription = "Back")
                }
                Spacer(Modifier.size(4.dp))
                Text(
                    "Pair this phone",
                    style = MaterialTheme.typography.titleLarge,
                    modifier = Modifier.semantics { heading() },
                )
            }
            if (obscuredTouch) {
                Banner(
                    "Another app is drawing over this screen, so taps here are ignored. Close its overlay " +
                        "(chat bubble, screen filter or similar) and try again.",
                )
            }
            // Animate between steps, not on every keystroke inside one step.
            AnimatedContent(
                targetState = state,
                contentKey = { it::class },
                transitionSpec = {
                    (fadeIn(tween(220)) + slideInVertically(tween(260)) { it / 12 }) togetherWith fadeOut(tween(120))
                },
                label = "pairStep",
            ) { s ->
                Column(verticalArrangement = Arrangement.spacedBy(20.dp)) {
                    when (s) {
                        is PairUiState.Manual -> ManualStep(s, actions)
                        is PairUiState.Confirm -> ConfirmStep(s, actions)
                        is PairUiState.InvalidLink -> InvalidLinkStep(s, actions)
                        is PairUiState.Redeeming -> RedeemingStep(s)
                        is PairUiState.Paired -> PairedStep(s, actions)
                        is PairUiState.Failed -> FailedStep(s, actions)
                    }
                }
            }
        }
    }
}

@Composable
private fun StepTitle(title: String, body: String? = null) {
    Column(verticalArrangement = Arrangement.spacedBy(6.dp)) {
        Text(title, style = MaterialTheme.typography.headlineSmall, modifier = Modifier.semantics { heading() })
        body?.let {
            Text(it, style = MaterialTheme.typography.bodyLarge, color = MaterialTheme.colorScheme.onSurfaceVariant)
        }
    }
}

@Composable
private fun SecondaryButton(text: String, onClick: () -> Unit) {
    OutlinedButton(
        onClick = onClick,
        modifier = Modifier
            .fillMaxWidth()
            .heightIn(min = 56.dp),
        shape = RoundedCornerShape(18.dp),
    ) { Text(text, style = MaterialTheme.typography.titleMedium) }
}

@Composable
private fun ManualStep(s: PairUiState.Manual, actions: PairActions) {
    IconTile(
        AppIcons.QrCode,
        size = 64.dp,
        container = MaterialTheme.colorScheme.primaryContainer,
        tint = MaterialTheme.colorScheme.onPrimaryContainer,
    )
    if (s.custom) {
        StepTitle(
            "Pair with your relay",
            "Create a code on your relay's dashboard, then enter its address and the code.",
        )
        OutlinedTextField(
            value = s.relayUrl,
            onValueChange = { actions.editManual(it, s.code) },
            label = { Text("Relay URL") },
            placeholder = { Text("https://relay.example.com") },
            singleLine = true,
            keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Uri, imeAction = ImeAction.Next),
            modifier = Modifier.fillMaxWidth(),
        )
    } else {
        StepTitle("Enter your pairing code", "On the dashboard, choose Pair a phone. The code is under the QR.")
        Pill(
            "Pairing with ${PairingDefaults.displayHost(s.relayUrl)}",
            icon = AppIcons.Cloud,
            container = MaterialTheme.colorScheme.secondaryContainer,
            content = MaterialTheme.colorScheme.onSecondaryContainer,
        )
    }
    OutlinedTextField(
        value = s.code,
        onValueChange = { actions.editManual(s.relayUrl, it) },
        label = { Text("Pairing code") },
        placeholder = { Text("ABCD-1234", fontFamily = Mono) },
        singleLine = true,
        isError = s.error != null,
        textStyle = MaterialTheme.typography.titleLarge.copy(fontFamily = Mono, letterSpacing = 3.sp),
        keyboardOptions = KeyboardOptions(
            keyboardType = KeyboardType.Ascii,
            capitalization = KeyboardCapitalization.Characters,
            autoCorrectEnabled = false,
            imeAction = ImeAction.Done,
        ),
        keyboardActions = KeyboardActions(onDone = { actions.submitManual() }),
        modifier = Modifier.fillMaxWidth(),
    )
    s.error?.let { Banner(it) }
    BigButton("Pair", AppIcons.Link, actions.submitManual)
    if (!s.custom) {
        Banner(
            "Tip: scan the QR with your camera instead. It opens this screen with everything filled in.",
            icon = AppIcons.Info,
            container = MaterialTheme.colorScheme.surfaceContainerHigh,
            content = MaterialTheme.colorScheme.onSurfaceVariant,
        )
    }
    TextButton(
        onClick = { actions.setCustomRelay(!s.custom) },
        modifier = Modifier.heightIn(min = 48.dp),
    ) {
        Icon(if (s.custom) AppIcons.Cloud else AppIcons.Server, contentDescription = null, modifier = Modifier.size(18.dp))
        Spacer(Modifier.size(8.dp))
        Text(
            if (s.custom) "Use ${PairingDefaults.displayHost(BuildConfig.DEFAULT_RELAY_URL)} instead"
            else "Use a self-hosted relay",
        )
    }
}

@Composable
private fun ConfirmStep(s: PairUiState.Confirm, actions: PairActions) {
    IconTile(
        AppIcons.Shield,
        size = 64.dp,
        container = MaterialTheme.colorScheme.primaryContainer,
        tint = MaterialTheme.colorScheme.onPrimaryContainer,
    )
    StepTitle("Pair with this relay?")
    Surface(
        shape = RoundedCornerShape(20.dp),
        color = MaterialTheme.colorScheme.surfaceContainerHigh,
        modifier = Modifier.fillMaxWidth(),
    ) {
        Column(Modifier.padding(18.dp), verticalArrangement = Arrangement.spacedBy(12.dp)) {
            Labeled("RELAY") {
                Text(
                    s.request.host,
                    style = MaterialTheme.typography.titleLarge,
                    fontFamily = Mono,
                    fontWeight = FontWeight.Bold,
                )
            }
            HorizontalDivider(color = MaterialTheme.colorScheme.outlineVariant)
            Labeled("CODE") {
                Text(s.request.code, style = MaterialTheme.typography.titleMedium, fontFamily = Mono)
            }
        }
    }
    Text(
        "Your AI assistant will be able to run read-only health queries on this phone through this relay. " +
            "Only continue if you created this code yourself.",
        style = MaterialTheme.typography.bodyLarge,
        color = MaterialTheme.colorScheme.onSurfaceVariant,
    )
    s.currentHost?.let { Banner("This replaces the current relay ($it).") }
    // Disabled for TapjackGuard.ARM_DELAY_MS after each new link.
    BigButton("Pair", AppIcons.Link, actions.confirm, enabled = s.armed)
    SecondaryButton("Cancel", actions.cancel)
}

@Composable
private fun Labeled(label: String, content: @Composable ColumnScope.() -> Unit) {
    Column(verticalArrangement = Arrangement.spacedBy(2.dp)) {
        Text(label, style = MaterialTheme.typography.labelSmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
        content()
    }
}

@Composable
private fun ErrorTile() {
    IconTile(
        AppIcons.Warning,
        size = 64.dp,
        container = MaterialTheme.colorScheme.errorContainer,
        tint = MaterialTheme.colorScheme.onErrorContainer,
    )
}

@Composable
private fun InvalidLinkStep(s: PairUiState.InvalidLink, actions: PairActions) {
    ErrorTile()
    StepTitle("This link can't be used", s.message)
    BigButton("Enter code manually", AppIcons.Keyboard, actions.toManual)
    SecondaryButton("Close", actions.cancel)
}

@Composable
private fun RedeemingStep(s: PairUiState.Redeeming) {
    Column(
        modifier = Modifier
            .fillMaxWidth()
            .padding(top = 64.dp)
            .semantics(mergeDescendants = true) { liveRegion = LiveRegionMode.Polite },
        horizontalAlignment = Alignment.CenterHorizontally,
        verticalArrangement = Arrangement.spacedBy(20.dp),
    ) {
        CircularProgressIndicator(Modifier.size(64.dp), strokeWidth = 5.dp)
        Text("Pairing…", style = MaterialTheme.typography.headlineSmall)
        Pill(s.host, icon = AppIcons.Cloud, mono = true)
    }
}

@Composable
private fun PairedStep(s: PairUiState.Paired, actions: PairActions) {
    Column(
        modifier = Modifier
            .fillMaxWidth()
            .padding(top = 40.dp)
            .semantics(mergeDescendants = true) { liveRegion = LiveRegionMode.Polite },
        horizontalAlignment = Alignment.CenterHorizontally,
        verticalArrangement = Arrangement.spacedBy(16.dp),
    ) {
        StatusOrb(
            color = LocalStatusColors.current.connected,
            animate = true,
            fast = false,
            icon = AppIcons.Check,
            size = 128.dp,
        )
        Text("You're connected", style = MaterialTheme.typography.headlineMedium)
        Pill(s.host, icon = AppIcons.Cloud, mono = true)
        Text(
            "Keep connected is on, so your AI can reach this phone whenever it needs to.",
            style = MaterialTheme.typography.bodyLarge,
            color = MaterialTheme.colorScheme.onSurfaceVariant,
            textAlign = TextAlign.Center,
        )
    }
    BigButton("Done", AppIcons.Check, actions.done)
}

@Composable
private fun FailedStep(s: PairUiState.Failed, actions: PairActions) {
    ErrorTile()
    StepTitle("Couldn't pair", s.message)
    BigButton("Try again", AppIcons.Sync, actions.retry)
    SecondaryButton("Enter a new code", actions.toManual)
}
