package com.imatefx.healthmcp.ui

import android.content.ActivityNotFoundException
import android.content.Context
import android.content.Intent
import android.os.Bundle
import android.provider.Settings
import androidx.activity.ComponentActivity
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.compose.setContent
import androidx.activity.enableEdgeToEdge
import androidx.activity.viewModels
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.remember
import androidx.compose.ui.platform.LocalContext
import androidx.core.net.toUri
import androidx.health.connect.client.PermissionController
import androidx.lifecycle.compose.LifecycleResumeEffect
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.imatefx.healthmcp.BuildConfig

class MainActivity : ComponentActivity() {
    private val viewModel: MainViewModel by viewModels()

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        enableEdgeToEdge()
        setContent {
            HealthMcpTheme {
                MainScreen(viewModel)
            }
        }
    }
}

@Composable
internal fun MainScreen(vm: MainViewModel) {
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

    val actions = remember(vm) {
        HomeActions(
            installHealthConnect = { context.startActivity(vm.gateway.installOrUpdateIntent()) },
            grantPermissions = { permissionLauncher.launch(vm.health.value.requestable) },
            pair = { context.startActivity(Intent(context, PairActivity::class.java)) },
            unpair = vm::unpair,
            setKeepConnected = vm::setKeepConnected,
            saveRelay = vm::saveRelay,
            setSelfHostKeepConnected = vm::setKeepConnected,
            allowBackground = { openBatteryOptimizationSettings(context) },
            testTool = vm::testToolLocally,
        )
    }

    HomeContent(
        state = HomeUiState(
            health = health,
            settings = settings,
            relay = relay,
            batteryExempt = batteryExempt,
            toolOutput = toolOutput,
            versionName = BuildConfig.VERSION_NAME,
            defaultRelayUrl = BuildConfig.DEFAULT_RELAY_URL,
        ),
        actions = actions,
    )
}

/**
 * Opens the system list of battery optimisation exemptions, where the user picks this app themselves. Play restricts
 * REQUEST_IGNORE_BATTERY_OPTIMIZATIONS (the direct one-tap prompt), so the app does not declare it. Some OEM builds
 * have no such list; fall back to this app's details page, where Battery → Unrestricted lives.
 */
private fun openBatteryOptimizationSettings(context: Context) {
    try {
        context.startActivity(Intent(Settings.ACTION_IGNORE_BATTERY_OPTIMIZATION_SETTINGS))
    } catch (e: ActivityNotFoundException) {
        context.startActivity(
            Intent(Settings.ACTION_APPLICATION_DETAILS_SETTINGS, "package:${context.packageName}".toUri()),
        )
    }
}
