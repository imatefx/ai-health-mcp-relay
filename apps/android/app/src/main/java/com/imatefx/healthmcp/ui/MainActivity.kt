package com.imatefx.healthmcp.ui

import android.annotation.SuppressLint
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
            allowBackground = { context.startActivity(batteryExemptionIntent(context.packageName)) },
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

/** Sideloaded personal app, so the direct exemption request is acceptable (Play policy would restrict it). */
@SuppressLint("BatteryLife")
private fun batteryExemptionIntent(packageName: String): Intent =
    Intent(Settings.ACTION_REQUEST_IGNORE_BATTERY_OPTIMIZATIONS, "package:$packageName".toUri())
