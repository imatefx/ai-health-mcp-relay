package com.imatefx.healthmcp.ui

import android.os.Bundle
import androidx.activity.ComponentActivity
import androidx.activity.compose.setContent
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.Button
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Scaffold
import androidx.compose.material3.Text
import androidx.compose.ui.Modifier
import androidx.compose.ui.unit.dp

/**
 * Privacy rationale shown by Health Connect (ACTION_SHOW_PERMISSIONS_RATIONALE on Android 13 and below)
 * and by system settings (VIEW_PERMISSION_USAGE activity-alias on Android 14+).
 */
class PermissionsRationaleActivity : ComponentActivity() {
    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        setContent {
            HealthMcpTheme {
                Scaffold { padding ->
                    Column(
                        modifier = Modifier
                            .fillMaxSize()
                            .padding(padding)
                            .verticalScroll(rememberScrollState())
                            .padding(16.dp),
                        verticalArrangement = Arrangement.spacedBy(12.dp),
                    ) {
                        Text("How AI Health MCP Relay uses your health data", style = MaterialTheme.typography.headlineSmall)
                        Text(
                            "This app reads health data from Health Connect (steps, distance, calories, exercise, " +
                                "sleep, heart rate, HRV, SpO2, blood pressure, weight, body fat, height, nutrition " +
                                "and hydration). It never writes to Health Connect and stores no health data itself."
                        )
                        Text(
                            "Data is read only when your own relay server (configured in the app with your own " +
                                "device token) asks a question on behalf of your AI assistant, and only the answer to " +
                                "that question is sent back. Nothing is sent to the developer or any third party."
                        )
                        Text(
                            "Background access lets these queries work while the app is not on screen. History " +
                                "access lets them reach data older than 30 days."
                        )
                        Text("You can revoke any permission at any time in Health Connect settings.")
                        Button(onClick = { finish() }) { Text("Close") }
                    }
                }
            }
        }
    }
}
