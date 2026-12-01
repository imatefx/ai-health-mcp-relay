package com.imatefx.healthmcp.ui

import android.Manifest
import android.os.Build
import android.text.format.DateUtils
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.animation.AnimatedContent
import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.animateContentSize
import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.animation.expandVertically
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.animation.shrinkVertically
import androidx.compose.animation.togetherWith
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.offset
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.selection.toggleable
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Button
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.FilledTonalButton
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Scaffold
import androidx.compose.material3.Surface
import androidx.compose.material3.Switch
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.rotate
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.semantics.LiveRegionMode
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.liveRegion
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.SpanStyle
import androidx.compose.ui.text.buildAnnotatedString
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.text.withStyle
import androidx.compose.ui.text.input.PasswordVisualTransformation
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.dp
import com.imatefx.healthmcp.AppLinks
import com.imatefx.healthmcp.data.Settings
import com.imatefx.healthmcp.health.HealthConnectGateway.Availability
import com.imatefx.healthmcp.pairing.PairingDefaults
import com.imatefx.healthmcp.relay.RelayPhase
import com.imatefx.healthmcp.relay.RelayState
import java.text.DateFormat
import java.util.Date

/** Everything the main screen renders. [settings] is null until DataStore has loaded. */
data class HomeUiState(
    val health: HealthState,
    val settings: Settings?,
    val relay: RelayState,
    val batteryExempt: Boolean,
    val toolOutput: String?,
    val versionName: String,
    val defaultRelayUrl: String,
)

/** User actions from the main screen. */
class HomeActions(
    val installHealthConnect: () -> Unit = {},
    val grantPermissions: () -> Unit = {},
    val pair: () -> Unit = {},
    val unpair: () -> Unit = {},
    /** Paired mode: the toggle only, the stored relay stays as is. */
    val setKeepConnected: (Boolean) -> Unit = {},
    val saveRelay: (url: String, token: String) -> Unit = { _, _ -> },
    /** Self-hosted mode: saves the typed URL and token, then applies the toggle. */
    val setSelfHostKeepConnected: (enabled: Boolean, url: String, token: String) -> Unit = { _, _, _ -> },
    val allowBackground: () -> Unit = {},
    val testTool: () -> Unit = {},
)

@Composable
fun HomeContent(state: HomeUiState, actions: HomeActions) {
    Scaffold(containerColor = MaterialTheme.colorScheme.surface) { padding ->
        Column(
            modifier = Modifier
                .fillMaxSize()
                .padding(padding)
                .verticalScroll(rememberScrollState())
                .padding(horizontal = 16.dp, vertical = 8.dp),
            verticalArrangement = Arrangement.spacedBy(16.dp),
        ) {
            Header()
            val settings = state.settings
            if (settings != null) {
                when (HomeMode.of(settings)) {
                    HomeMode.PAIRED -> ConnectionCard(
                        settings = settings,
                        relay = state.relay,
                        onKeepConnected = actions.setKeepConnected,
                        onUnpair = actions.unpair,
                    )
                    HomeMode.REVOKED -> RemovedCard(PairingDefaults.displayHost(settings.relayUrl), actions.pair)
                    HomeMode.SELF_HOSTED, HomeMode.NOT_SET_UP -> PairCard(
                        host = PairingDefaults.displayHost(state.defaultRelayUrl),
                        onPair = actions.pair,
                    )
                }
            }
            HealthCard(state.health, actions)
            if (!state.batteryExempt) BatteryCard(actions.allowBackground)
            if (settings != null && !settings.paired) {
                SelfHostedCard(
                    settings = settings,
                    relay = state.relay,
                    onSave = actions.saveRelay,
                    onKeepConnected = actions.setSelfHostKeepConnected,
                )
            }
            TestCard(state.toolOutput, actions.testTool)
            AboutCard(state.versionName)
            Text(
                "Read-only  ·  Shares only what your AI asks for",
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
                textAlign = TextAlign.Center,
                modifier = Modifier
                    .fillMaxWidth()
                    .padding(top = 4.dp, bottom = 16.dp),
            )
        }
    }
}

@Composable
private fun Header() {
    Row(
        modifier = Modifier.padding(top = 12.dp, bottom = 4.dp, start = 4.dp),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(14.dp),
    ) {
        AppMark(48.dp)
        Column {
            Text("AI Health MCP Relay", style = MaterialTheme.typography.titleLarge)
            Text(
                "Your health data, on call for your AI",
                style = MaterialTheme.typography.bodyMedium,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
            )
        }
    }
}

// ---- Connection (paired) -------------------------------------------------------------------------------------

@Composable
private fun ConnectionCard(
    settings: Settings,
    relay: RelayState,
    onKeepConnected: (Boolean) -> Unit,
    onUnpair: () -> Unit,
) {
    val host = PairingDefaults.displayHost(settings.relayUrl)
    val phaseColor = relay.phase.color()
    val paused = relay.phase == RelayPhase.OFFLINE && !settings.keepConnected
    val word = when {
        paused -> "Paused"
        relay.phase == RelayPhase.CONNECTED -> "Connected"
        relay.phase == RelayPhase.CONNECTING -> "Connecting…"
        else -> "Offline"
    }
    val since = sinceText(relay.sinceMillis)
    var confirmUnpair by rememberSaveable { mutableStateOf(false) }
    val requestKeepConnected = rememberNotificationGate(onKeepConnected)

    HeroSurface(tint = phaseColor) {
        Row(
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(16.dp),
            modifier = Modifier.semantics(mergeDescendants = true) {
                contentDescription = "Relay $word, $host, since $since"
                liveRegion = LiveRegionMode.Polite
            },
        ) {
            StatusOrb(
                color = phaseColor,
                animate = relay.phase != RelayPhase.OFFLINE,
                fast = relay.phase == RelayPhase.CONNECTING,
                icon = when (relay.phase) {
                    RelayPhase.CONNECTED -> AppIcons.Check
                    RelayPhase.CONNECTING -> AppIcons.Sync
                    RelayPhase.OFFLINE -> if (paused) AppIcons.Close else AppIcons.Warning
                },
                size = 76.dp,
            )
            Column(verticalArrangement = Arrangement.spacedBy(2.dp)) {
                Text(
                    "RELAY",
                    style = MaterialTheme.typography.labelSmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                )
                AnimatedContent(word, transitionSpec = { fadeIn() togetherWith fadeOut() }, label = "phase") {
                    Text(it, style = MaterialTheme.typography.headlineMedium)
                }
                Text(
                    "since $since",
                    style = MaterialTheme.typography.bodyMedium,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                )
            }
        }
        Row(horizontalArrangement = Arrangement.spacedBy(8.dp), verticalAlignment = Alignment.CenterVertically) {
            Pill(host, icon = AppIcons.Cloud, mono = true)
            Pill(
                "Paired",
                icon = AppIcons.Link,
                container = MaterialTheme.colorScheme.secondaryContainer,
                content = MaterialTheme.colorScheme.onSecondaryContainer,
            )
        }
        if (relay.phase != RelayPhase.CONNECTED && !paused) {
            relay.detail?.let {
                Text(it, style = MaterialTheme.typography.bodyMedium, color = MaterialTheme.colorScheme.onSurfaceVariant)
            }
            relay.lastError?.let { Banner(it) }
        }
        HorizontalDivider(color = MaterialTheme.colorScheme.outlineVariant.copy(alpha = 0.6f))
        SwitchRow(
            icon = AppIcons.Sync,
            title = "Keep connected",
            subtitle = "Stays reachable in the background and after a restart",
            checked = settings.keepConnected,
            onCheckedChange = requestKeepConnected,
        )
        TextButton(
            onClick = { confirmUnpair = true },
            colors = ButtonDefaults.textButtonColors(contentColor = MaterialTheme.colorScheme.error),
            // Optically align the icon with the content above (TextButton has 12 dp of inner padding).
            modifier = Modifier
                .heightIn(min = 48.dp)
                .offset(x = (-12).dp),
        ) {
            Icon(AppIcons.Logout, contentDescription = null, modifier = Modifier.size(18.dp))
            Spacer(Modifier.size(8.dp))
            Text("Unpair this phone")
        }
    }

    if (confirmUnpair) {
        AlertDialog(
            onDismissRequest = { confirmUnpair = false },
            icon = { Icon(AppIcons.Logout, contentDescription = null) },
            title = { Text("Unpair this phone?") },
            text = {
                Text(
                    "Your AI assistant loses access to this phone's health data until you pair it again. " +
                        "You can pair again any time from the dashboard.",
                )
            },
            confirmButton = {
                TextButton(
                    onClick = {
                        confirmUnpair = false
                        onUnpair()
                    },
                    colors = ButtonDefaults.textButtonColors(contentColor = MaterialTheme.colorScheme.error),
                ) { Text("Unpair") }
            },
            dismissButton = { TextButton(onClick = { confirmUnpair = false }) { Text("Cancel") } },
        )
    }
}

@Composable
private fun RemovedCard(host: String, onPair: () -> Unit) {
    HeroSurface(tint = MaterialTheme.colorScheme.error) {
        IconTile(
            AppIcons.Warning,
            size = 56.dp,
            container = MaterialTheme.colorScheme.errorContainer,
            tint = MaterialTheme.colorScheme.onErrorContainer,
        )
        Column(
            verticalArrangement = Arrangement.spacedBy(4.dp),
            modifier = Modifier.semantics(mergeDescendants = true) { liveRegion = LiveRegionMode.Polite },
        ) {
            Text("This phone was removed from your account", style = MaterialTheme.typography.headlineSmall)
            Text(
                "Your AI can't reach it through $host any more. Pair again to reconnect.",
                style = MaterialTheme.typography.bodyMedium,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
            )
        }
        BigButton("Pair again", AppIcons.QrCode, onPair)
    }
}

@Composable
private fun PairCard(host: String, onPair: () -> Unit) {
    HeroSurface(tint = MaterialTheme.colorScheme.primary) {
        IconTile(
            AppIcons.QrCode,
            size = 56.dp,
            container = MaterialTheme.colorScheme.primary,
            tint = MaterialTheme.colorScheme.onPrimary,
        )
        Column(verticalArrangement = Arrangement.spacedBy(4.dp)) {
            Text("Connect your AI", style = MaterialTheme.typography.headlineSmall)
            Text(
                "Pair this phone with your account. Your assistant can then ask read-only health questions.",
                style = MaterialTheme.typography.bodyMedium,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
            )
        }
        Column(verticalArrangement = Arrangement.spacedBy(10.dp)) {
            Step(1) {
                Text(
                    buildAnnotatedString {
                        append("Open ")
                        withStyle(SpanStyle(fontFamily = Mono, fontWeight = FontWeight.SemiBold)) { append(host) }
                        append(" on your computer")
                    },
                    style = MaterialTheme.typography.bodyMedium,
                )
            }
            Step(2) { Text("Choose Pair a phone", style = MaterialTheme.typography.bodyMedium) }
            Step(3) {
                Text(
                    "Scan the QR with your camera, or enter the code below",
                    style = MaterialTheme.typography.bodyMedium,
                )
            }
        }
        BigButton("Enter pairing code", AppIcons.Keyboard, onPair)
    }
}

@Composable
private fun Step(n: Int, content: @Composable () -> Unit) {
    Row(horizontalArrangement = Arrangement.spacedBy(12.dp), verticalAlignment = Alignment.CenterVertically) {
        Box(
            Modifier
                .size(28.dp)
                .clip(CircleShape)
                .background(MaterialTheme.colorScheme.primaryContainer),
            contentAlignment = Alignment.Center,
        ) {
            Text(
                "$n",
                style = MaterialTheme.typography.labelLarge,
                color = MaterialTheme.colorScheme.onPrimaryContainer,
            )
        }
        content()
    }
}

/** The lead card: a soft wash of [tint] fading into the surface. */
@Composable
private fun HeroSurface(tint: Color, content: @Composable androidx.compose.foundation.layout.ColumnScope.() -> Unit) {
    val base = MaterialTheme.colorScheme.surfaceContainerLow
    Surface(shape = RoundedCornerShape(28.dp), color = base, modifier = Modifier.fillMaxWidth()) {
        Column(
            modifier = Modifier
                .background(Brush.verticalGradient(listOf(tint.copy(alpha = 0.16f), base)))
                .padding(20.dp)
                .animateContentSize(),
            verticalArrangement = Arrangement.spacedBy(16.dp),
            content = content,
        )
    }
}

@Composable
private fun SwitchRow(
    icon: ImageVector,
    title: String,
    subtitle: String?,
    checked: Boolean,
    onCheckedChange: (Boolean) -> Unit,
) {
    Row(
        modifier = Modifier
            .fillMaxWidth()
            .clip(RoundedCornerShape(16.dp))
            .toggleable(value = checked, role = Role.Switch, onValueChange = onCheckedChange)
            .heightIn(min = 56.dp)
            .padding(vertical = 4.dp),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(14.dp),
    ) {
        Icon(icon, contentDescription = null, tint = MaterialTheme.colorScheme.onSurfaceVariant)
        Column(Modifier.weight(1f)) {
            Text(title, style = MaterialTheme.typography.bodyLarge)
            subtitle?.let {
                Text(it, style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
            }
        }
        // The whole row is the toggle; the Switch is decoration for screen readers' sake.
        Switch(checked = checked, onCheckedChange = null)
    }
}

/**
 * Wraps a Keep-connected toggle: turning it on first asks for the notification permission (Android 13+). The
 * service runs either way; without the permission its notification is just hidden.
 */
@Composable
private fun rememberNotificationGate(onChange: (Boolean) -> Unit): (Boolean) -> Unit {
    val pending = remember { arrayOfNulls<() -> Unit>(1) }
    val launcher = rememberLauncherForActivityResult(ActivityResultContracts.RequestPermission()) {
        pending[0]?.invoke()
        pending[0] = null
    }
    return { enabled ->
        if (enabled && Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
            pending[0] = { onChange(true) }
            launcher.launch(Manifest.permission.POST_NOTIFICATIONS)
        } else {
            onChange(enabled)
        }
    }
}

private fun sinceText(millis: Long): String =
    if (DateUtils.isToday(millis)) {
        DateFormat.getTimeInstance(DateFormat.SHORT).format(Date(millis))
    } else {
        DateFormat.getDateTimeInstance(DateFormat.MEDIUM, DateFormat.SHORT).format(Date(millis))
    }

// ---- Health Connect ------------------------------------------------------------------------------------------

@OptIn(ExperimentalLayoutApi::class)
@Composable
private fun HealthCard(health: HealthState, actions: HomeActions) {
    SectionCard(title = "Health Connect", icon = AppIcons.Favorite) {
        when (health.availability) {
            Availability.NOT_INSTALLED_OR_UPDATE_REQUIRED -> {
                Text("Health Connect needs to be installed or updated.", style = MaterialTheme.typography.bodyMedium)
                FilledTonalButton(onClick = actions.installHealthConnect, modifier = Modifier.heightIn(min = 48.dp)) {
                    Text("Get Health Connect")
                }
            }
            Availability.UNAVAILABLE -> Text(
                "Health Connect isn't supported on this phone.",
                style = MaterialTheme.typography.bodyMedium,
            )
            Availability.AVAILABLE -> PermissionSummaryBlock(PermissionSummary.of(health), actions.grantPermissions)
        }
    }
}

@OptIn(ExperimentalLayoutApi::class)
@Composable
private fun PermissionSummaryBlock(summary: PermissionSummary, onGrant: () -> Unit) {
    var expanded by rememberSaveable { mutableStateOf(false) }
    val chevron by animateFloatAsState(if (expanded) 180f else 0f, label = "chevron")
    val ok = LocalStatusColors.current.connected
    val warn = LocalStatusColors.current.connecting
    val ringColor = if (summary.everythingGranted) ok else warn

    Row(
        modifier = Modifier
            .fillMaxWidth()
            .clip(RoundedCornerShape(16.dp))
            .clickable(onClickLabel = if (expanded) "Hide data types" else "Show data types") { expanded = !expanded }
            .padding(vertical = 4.dp),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(14.dp),
    ) {
        ProgressRing(summary.grantedTypes, summary.totalTypes, ringColor)
        Column(Modifier.weight(1f)) {
            Text(
                "${summary.grantedTypes} of ${summary.totalTypes} data types allowed",
                style = MaterialTheme.typography.bodyLarge,
            )
            Text(
                extrasLine(summary),
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
            )
        }
        Icon(
            AppIcons.ExpandMore,
            contentDescription = null,
            modifier = Modifier.rotate(chevron),
            tint = MaterialTheme.colorScheme.onSurfaceVariant,
        )
    }
    AnimatedVisibility(visible = expanded, enter = expandVertically() + fadeIn(), exit = shrinkVertically() + fadeOut()) {
        FlowRow(
            horizontalArrangement = Arrangement.spacedBy(8.dp),
            verticalArrangement = Arrangement.spacedBy(8.dp),
        ) {
            summary.types.forEach { GrantChip(it.type.displayName(), it.granted) }
            if (summary.background != Access.UNSUPPORTED) {
                GrantChip("In background", summary.background == Access.GRANTED)
            }
            if (summary.history != Access.UNSUPPORTED) {
                GrantChip("Full history", summary.history == Access.GRANTED)
            }
        }
    }
    if (!summary.everythingGranted) {
        Button(
            onClick = onGrant,
            modifier = Modifier
                .fillMaxWidth()
                .heightIn(min = 48.dp),
        ) { Text("Allow missing access") }
    }
}

private fun extrasLine(s: PermissionSummary): String {
    val missing = buildList {
        if (s.background == Access.MISSING) add("background")
        if (s.history == Access.MISSING) add("history")
    }
    return when {
        missing.isEmpty() && s.background == Access.GRANTED && s.history == Access.GRANTED ->
            "Background and full history on"
        missing.isEmpty() -> "Ready for your AI"
        else -> "No ${missing.joinToString(" or ")} access yet"
    }
}

@Composable
private fun ProgressRing(value: Int, total: Int, color: Color) {
    val fraction by animateFloatAsState(if (total == 0) 0f else value.toFloat() / total, label = "ring")
    val track = MaterialTheme.colorScheme.surfaceContainerHighest
    Box(Modifier.size(52.dp), contentAlignment = Alignment.Center) {
        Canvas(Modifier.size(52.dp)) {
            val w = 5.dp.toPx()
            val stroke = Stroke(width = w, cap = StrokeCap.Round)
            val inset = androidx.compose.ui.geometry.Offset(w / 2, w / 2)
            val arcSize = androidx.compose.ui.geometry.Size(size.width - w, size.height - w)
            drawArc(track, 0f, 360f, useCenter = false, topLeft = inset, size = arcSize, style = stroke)
            drawArc(color, -90f, 360f * fraction, useCenter = false, topLeft = inset, size = arcSize, style = stroke)
        }
        Text("$value", style = MaterialTheme.typography.titleMedium)
    }
}

@Composable
private fun GrantChip(label: String, granted: Boolean) {
    val scheme = MaterialTheme.colorScheme
    val container = if (granted) scheme.secondaryContainer else scheme.errorContainer
    val content = if (granted) scheme.onSecondaryContainer else scheme.onErrorContainer
    Row(
        modifier = Modifier
            .clip(RoundedCornerShape(10.dp))
            .background(container)
            .semantics(mergeDescendants = true) {
                contentDescription = "$label, " + if (granted) "allowed" else "not allowed"
            }
            .padding(horizontal = 10.dp, vertical = 6.dp),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(6.dp),
    ) {
        Icon(
            if (granted) AppIcons.Check else AppIcons.Close,
            contentDescription = null,
            tint = content,
            modifier = Modifier.size(14.dp),
        )
        Text(label, style = MaterialTheme.typography.labelLarge, color = content)
    }
}

// ---- Battery, self-hosted, test ------------------------------------------------------------------------------

@Composable
private fun BatteryCard(onAllow: () -> Unit) {
    SectionCard(
        title = "Stay reachable",
        icon = AppIcons.Bolt,
        container = MaterialTheme.colorScheme.tertiaryContainer.copy(alpha = 0.55f),
    ) {
        Text(
            "Android may pause the connection while the phone sleeps. Turn off battery optimisation for this app so " +
                "your AI can always reach it.",
            style = MaterialTheme.typography.bodyMedium,
        )
        Text(
            "Battery settings opens a list of apps. Pick AI Health MCP Relay (switch the list to All apps if it " +
                "is not shown), then choose Don't optimise. On Samsung, choose Unrestricted.",
            style = MaterialTheme.typography.bodySmall,
            color = MaterialTheme.colorScheme.onSurfaceVariant,
        )
        FilledTonalButton(onClick = onAllow, modifier = Modifier.heightIn(min = 48.dp)) {
            Text("Open battery settings")
        }
    }
}

@Composable
private fun SelfHostedCard(
    settings: Settings,
    relay: RelayState,
    onSave: (String, String) -> Unit,
    onKeepConnected: (Boolean, String, String) -> Unit,
) {
    val selfHosting = HomeMode.of(settings) == HomeMode.SELF_HOSTED
    // Collapsed for new users; open for people already running their own relay.
    var expanded by rememberSaveable { mutableStateOf(selfHosting) }
    val chevron by animateFloatAsState(if (expanded) 180f else 0f, label = "advChevron")

    var url by rememberSaveable { mutableStateOf(settings.relayUrl) }
    var token by rememberSaveable { mutableStateOf(settings.deviceToken) }
    var touched by rememberSaveable { mutableStateOf(false) }
    // DataStore loads asynchronously; adopt stored values until the user edits.
    LaunchedEffect(settings.relayUrl, settings.deviceToken) {
        if (!touched) {
            url = settings.relayUrl
            token = settings.deviceToken
        }
    }
    val requestKeepConnected = rememberNotificationGate { enabled -> onKeepConnected(enabled, url, token) }

    Surface(shape = CardShape, color = MaterialTheme.colorScheme.surfaceContainerLow, modifier = Modifier.fillMaxWidth()) {
        Column(Modifier.animateContentSize()) {
            Row(
                modifier = Modifier
                    .fillMaxWidth()
                    .clickable(onClickLabel = if (expanded) "Collapse" else "Expand") { expanded = !expanded }
                    .padding(horizontal = 20.dp, vertical = 16.dp),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(12.dp),
            ) {
                IconTile(AppIcons.Server, size = 36.dp)
                Column(Modifier.weight(1f)) {
                    Text("Self-hosted relay", style = MaterialTheme.typography.titleMedium)
                    if (selfHosting && settings.keepConnected) {
                        PhaseDot(relay.phase, PairingDefaults.displayHost(settings.relayUrl))
                    } else {
                        Text(
                            "Advanced · for the open-source relay",
                            style = MaterialTheme.typography.bodySmall,
                            color = MaterialTheme.colorScheme.onSurfaceVariant,
                        )
                    }
                }
                Icon(
                    AppIcons.ExpandMore,
                    contentDescription = null,
                    modifier = Modifier.rotate(chevron),
                    tint = MaterialTheme.colorScheme.onSurfaceVariant,
                )
            }
            if (expanded) {
                Column(
                    Modifier.padding(start = 20.dp, end = 20.dp, bottom = 20.dp),
                    verticalArrangement = Arrangement.spacedBy(12.dp),
                ) {
                    Text(
                        "Running your own relay? Enter its address and the device token from its config.",
                        style = MaterialTheme.typography.bodyMedium,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                    )
                    OutlinedTextField(
                        value = url,
                        onValueChange = { url = it; touched = true },
                        label = { Text("Relay URL") },
                        placeholder = { Text("https://relay.example.ts.net") },
                        singleLine = true,
                        keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Uri),
                        modifier = Modifier.fillMaxWidth(),
                    )
                    OutlinedTextField(
                        value = token,
                        onValueChange = { token = it; touched = true },
                        label = { Text("Device token") },
                        singleLine = true,
                        visualTransformation = PasswordVisualTransformation(),
                        keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Password),
                        modifier = Modifier.fillMaxWidth(),
                    )
                    OutlinedButton(onClick = { onSave(url, token) }, modifier = Modifier.heightIn(min = 48.dp)) {
                        Text("Save")
                    }
                    SwitchRow(
                        icon = AppIcons.Sync,
                        title = "Keep connected",
                        subtitle = null,
                        checked = settings.keepConnected,
                        onCheckedChange = requestKeepConnected,
                    )
                    if (selfHosting || settings.keepConnected) {
                        val word = when (relay.phase) {
                            RelayPhase.CONNECTED -> "Connected"
                            RelayPhase.CONNECTING -> "Connecting"
                            RelayPhase.OFFLINE -> "Offline"
                        }
                        Text(
                            "$word since ${sinceText(relay.sinceMillis)}" + (relay.detail?.let { " · $it" } ?: ""),
                            style = MaterialTheme.typography.bodySmall,
                            color = MaterialTheme.colorScheme.onSurfaceVariant,
                            modifier = Modifier.semantics { liveRegion = LiveRegionMode.Polite },
                        )
                        if (relay.phase != RelayPhase.CONNECTED) relay.lastError?.let { Banner(it) }
                    }
                }
            }
        }
    }
}

@Composable
private fun PhaseDot(phase: RelayPhase, host: String) {
    val label = when (phase) {
        RelayPhase.CONNECTED -> "Connected"
        RelayPhase.CONNECTING -> "Connecting"
        RelayPhase.OFFLINE -> "Offline"
    }
    Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(6.dp)) {
        Box(
            Modifier
                .size(8.dp)
                .clip(CircleShape)
                .background(phase.color()),
        )
        Text(
            "$label · $host",
            style = MaterialTheme.typography.bodySmall,
            color = MaterialTheme.colorScheme.onSurfaceVariant,
            maxLines = 1,
            overflow = TextOverflow.Ellipsis,
        )
    }
}

@Composable
private fun TestCard(output: String?, onRun: () -> Unit) {
    SectionCard(title = "Try a query", icon = AppIcons.Play) {
        Text(
            "Runs get_health_overview here on the phone, exactly as your AI would. Nothing is sent anywhere.",
            style = MaterialTheme.typography.bodyMedium,
            color = MaterialTheme.colorScheme.onSurfaceVariant,
        )
        OutlinedButton(onClick = onRun, modifier = Modifier.heightIn(min = 48.dp)) {
            Icon(AppIcons.Play, contentDescription = null, modifier = Modifier.size(18.dp))
            Spacer(Modifier.size(8.dp))
            Text(if (output == null) "Run test" else "Run again")
        }
        AnimatedVisibility(visible = output != null) {
            Box(
                Modifier
                    .fillMaxWidth()
                    .heightIn(max = 360.dp)
                    .clip(RoundedCornerShape(16.dp))
                    .background(MaterialTheme.colorScheme.surfaceContainerHighest)
                    .verticalScroll(rememberScrollState())
                    .padding(14.dp),
            ) {
                Text(
                    output.orEmpty(),
                    style = MaterialTheme.typography.bodySmall,
                    fontFamily = Mono,
                    color = MaterialTheme.colorScheme.onSurface,
                )
            }
        }
    }
}

// ---- About and legal -----------------------------------------------------------------------------------------

@Composable
private fun AboutCard(versionName: String) {
    val open = rememberLinkOpener()
    val links = AppLinks.Default
    SectionCard(title = "About", icon = AppIcons.Info) {
        Text(
            "Health data is read only when your AI asks, sent only to that AI through the relay, never stored on " +
                "our servers, and never used for ads.",
            style = MaterialTheme.typography.bodyMedium,
            color = MaterialTheme.colorScheme.onSurfaceVariant,
        )
        Column {
            LinkRow("Privacy policy") { open(links.privacyPolicy) }
            HorizontalDivider()
            LinkRow("Terms") { open(links.terms) }
            HorizontalDivider()
            LinkRow("Delete account") { open(links.deleteAccount) }
            HorizontalDivider()
            LinkRow("Support") { open(links.support) }
            HorizontalDivider()
            LinkRow("Contact", detail = AppLinks.SUPPORT_EMAIL) { open(AppLinks.SUPPORT_MAILTO) }
            HorizontalDivider()
            LinkRow("Open source licenses", detail = "Source code on GitHub") { open(AppLinks.SOURCE_CODE) }
            HorizontalDivider()
            Row(
                modifier = Modifier
                    .fillMaxWidth()
                    .heightIn(min = 48.dp)
                    .padding(vertical = 12.dp),
                verticalAlignment = Alignment.CenterVertically,
            ) {
                Text("Version", style = MaterialTheme.typography.bodyLarge, modifier = Modifier.weight(1f))
                Text(
                    versionName,
                    style = MaterialTheme.typography.bodyMedium,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                    fontFamily = Mono,
                )
            }
        }
    }
}

@Composable
private fun LinkRow(label: String, detail: String? = null, onClick: () -> Unit) {
    Row(
        modifier = Modifier
            .fillMaxWidth()
            .heightIn(min = 48.dp)
            .clickable(role = Role.Button, onClickLabel = "Open", onClick = onClick)
            .padding(vertical = 12.dp),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(12.dp),
    ) {
        Column(Modifier.weight(1f)) {
            Text(label, style = MaterialTheme.typography.bodyLarge)
            if (detail != null) {
                Text(
                    detail,
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                )
            }
        }
        Icon(
            AppIcons.OpenInNew,
            contentDescription = null,
            tint = MaterialTheme.colorScheme.onSurfaceVariant,
            modifier = Modifier.size(18.dp),
        )
    }
}
