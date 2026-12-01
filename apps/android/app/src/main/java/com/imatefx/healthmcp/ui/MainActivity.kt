package com.imatefx.healthmcp.ui

import android.Manifest
import android.annotation.SuppressLint
import android.content.Intent
import android.os.Build
import android.os.Bundle
import android.provider.Settings
import androidx.activity.ComponentActivity
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.compose.setContent
import androidx.activity.enableEdgeToEdge
import androidx.activity.result.contract.ActivityResultContracts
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
import androidx.compose.material3.Card
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Scaffold
import androidx.compose.material3.Switch
import androidx.compose.material3.Text
import androidx.compose.material3.darkColorScheme
import androidx.compose.material3.lightColorScheme
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.text.input.PasswordVisualTransformation
import androidx.compose.ui.unit.dp
import androidx.core.net.toUri
import androidx.health.connect.client.PermissionController
import androidx.lifecycle.compose.LifecycleResumeEffect
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.imatefx.healthmcp.health.HealthConnectGateway.Availability
import com.imatefx.healthmcp.health.HealthPermissions
import com.imatefx.healthmcp.relay.RelayConnection
import com.imatefx.healthmcp.relay.RelayPhase
import com.imatefx.healthmcp.relay.RelayState
import java.text.DateFormat
import java.util.Date

class MainActivity : ComponentActivity() {
    private val viewModel: MainViewModel by viewModels()

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        enableEdgeToEdge()
        setContent {
            MaterialTheme(colorScheme = if (isSystemInDarkTheme()) darkColorScheme() else lightColorScheme()) {
                MainScreen(viewModel)
            }
        }
    }
}

@Composable
private fun MainScreen(vm: MainViewModel) {
    val health by vm.health.collectAsStateWithLifecycle()
    val settings by vm.settings.collectAsStateWithLifecycle()
    val relay by vm.relay.collectAsStateWithLifecycle()
    val batteryExempt by vm.batteryExempt.collectAsStateWithLifecycle()
    val toolOutput by vm.toolOutput.collectAsStateWithLifecycle()
    val context = LocalContext.current

    // Re-check availability, grants and battery exemption whenever we come back from another screen.
    LifecycleResumeEffect(Unit) {
        vm.refresh()
        onPauseOrDispose { }
    }

    val permissionLauncher = rememberLauncherForActivityResult(
        PermissionController.createRequestPermissionResultContract()
    ) { vm.refresh() }

    Scaffold { padding ->
        Column(
            modifier = Modifier
                .fillMaxSize()
                .padding(padding)
                .verticalScroll(rememberScrollState())
                .padding(16.dp),
            verticalArrangement = Arrangement.spacedBy(16.dp),
        ) {
            Text("AI Health MCP Relay", style = MaterialTheme.typography.headlineSmall)

            Section("Health Connect") {
                when (health.availability) {
                    Availability.AVAILABLE -> Text("Available")
                    Availability.NOT_INSTALLED_OR_UPDATE_REQUIRED -> {
                        Text("Health Connect needs to be installed or updated.")
                        Button(onClick = { context.startActivity(vm.gateway.installOrUpdateIntent()) }) {
                            Text("Open Play Store")
                        }
                    }
                    Availability.UNAVAILABLE -> Text("Health Connect is not supported on this device.")
                }
            }

            if (health.availability == Availability.AVAILABLE) {
                Section("Permissions") {
                    Text(
                        "Background read: " + when {
                            !health.backgroundReadAvailable -> "not supported on this device"
                            HealthPermissions.BACKGROUND in health.granted -> "granted"
                            else -> "not granted (queries may fail while the app is off screen)"
                        }
                    )
                    Text(
                        "History read: " + when {
                            !health.historyReadAvailable -> "not supported on this device"
                            HealthPermissions.HISTORY in health.granted -> "granted"
                            else -> "not granted (only ~30 days before the first grant are readable)"
                        }
                    )
                    Button(
                        onClick = { permissionLauncher.launch(health.requestable) },
                        enabled = health.missing.isNotEmpty(),
                    ) { Text(if (health.missing.isEmpty()) "All permissions granted" else "Grant permissions") }
                    val granted = health.requestable.intersect(health.granted)
                    Text("Granted (${granted.size}): " + granted.joinToString { HealthPermissions.label(it) }.ifEmpty { "none" })
                    Text("Missing (${health.missing.size}): " + health.missing.joinToString { HealthPermissions.label(it) }.ifEmpty { "none" })
                }
            }

            val loaded = settings
            if (loaded != null) {
                if (loaded.revoked) {
                    Section("Phone removed") {
                        Text(RelayConnection.REVOKED_MESSAGE, color = MaterialTheme.colorScheme.error)
                    }
                }
                Section("Pair with your account") {
                    Text(
                        if (loaded.paired) "Paired with ${loaded.relayUrl}."
                        else "Using a hosted relay? Create a pairing code on its dashboard and enter it here, or " +
                            "open the pairing link on this phone."
                    )
                    Button(onClick = { context.startActivity(Intent(context, PairActivity::class.java)) }) {
                        Text("Pair with code")
                    }
                }
                RelaySection(
                    initialUrl = loaded.relayUrl,
                    initialToken = loaded.deviceToken,
                    keepConnected = loaded.keepConnected,
                    relay = relay,
                    onSave = vm::saveRelay,
                    onKeepConnected = vm::setKeepConnected,
                )
            }

            if (!batteryExempt) {
                Section("Battery") {
                    Text(
                        "Android may suspend the relay connection while the phone is idle. Exempting this app " +
                            "from battery optimisation keeps it reachable."
                    )
                    Button(onClick = { context.startActivity(batteryExemptionIntent(context.packageName)) }) {
                        Text("Allow running in background")
                    }
                }
            }

            Section("Test") {
                OutlinedButton(onClick = vm::testToolLocally) { Text("Test a tool locally (get_health_overview)") }
                toolOutput?.let {
                    Text(it, style = MaterialTheme.typography.bodySmall, fontFamily = FontFamily.Monospace)
                }
            }
        }
    }
}

/** Sideloaded personal app, so the direct exemption request is acceptable (Play policy would restrict it). */
@SuppressLint("BatteryLife")
private fun batteryExemptionIntent(packageName: String): Intent =
    Intent(Settings.ACTION_REQUEST_IGNORE_BATTERY_OPTIMIZATIONS, "package:$packageName".toUri())

@Composable
private fun RelaySection(
    initialUrl: String,
    initialToken: String,
    keepConnected: Boolean,
    relay: RelayState,
    onSave: (String, String) -> Unit,
    onKeepConnected: (Boolean, String, String) -> Unit,
) {
    var url by rememberSaveable { mutableStateOf(initialUrl) }
    var token by rememberSaveable { mutableStateOf(initialToken) }
    var touched by remember { mutableStateOf(false) }
    // DataStore loads asynchronously; adopt stored values until the user edits.
    LaunchedEffect(initialUrl, initialToken) {
        if (!touched) {
            url = initialUrl
            token = initialToken
        }
    }
    // Ask for notification permission (Android 13+) before starting the foreground service; the service
    // runs either way, the notification is just hidden without it.
    val notificationPermission = rememberLauncherForActivityResult(ActivityResultContracts.RequestPermission()) {
        onKeepConnected(true, url, token)
    }

    Section("Relay") {
        OutlinedTextField(
            value = url,
            onValueChange = { url = it; touched = true },
            label = { Text("Relay base URL") },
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
        OutlinedButton(onClick = { onSave(url, token) }) { Text("Save") }
        Row(verticalAlignment = Alignment.CenterVertically) {
            Text("Keep connected", modifier = Modifier.weight(1f))
            Switch(
                checked = keepConnected,
                onCheckedChange = { enabled ->
                    if (enabled && Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
                        notificationPermission.launch(Manifest.permission.POST_NOTIFICATIONS)
                    } else {
                        onKeepConnected(enabled, url, token)
                    }
                },
            )
        }
        val phase = when (relay.phase) {
            RelayPhase.CONNECTED -> "Connected"
            RelayPhase.CONNECTING -> "Connecting"
            RelayPhase.OFFLINE -> "Offline"
        }
        val since = DateFormat.getTimeInstance(DateFormat.SHORT).format(Date(relay.sinceMillis))
        Text("Status: $phase since $since" + (relay.detail?.let { " — $it" } ?: ""))
        relay.lastError?.let { Text("Last error: $it", style = MaterialTheme.typography.bodySmall) }
    }
}

@Composable
private fun Section(title: String, content: @Composable () -> Unit) {
    Card(modifier = Modifier.fillMaxWidth()) {
        Column(Modifier.padding(16.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
            Text(title, style = MaterialTheme.typography.titleMedium)
            content()
        }
    }
}
