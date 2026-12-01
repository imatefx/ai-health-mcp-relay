package com.imatefx.healthmcp.ui

import android.os.Bundle
import androidx.activity.ComponentActivity
import androidx.activity.compose.setContent
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.Scaffold
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.semantics.heading
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.unit.dp
import com.imatefx.healthmcp.AppLinks

/**
 * Privacy rationale shown by Health Connect (ACTION_SHOW_PERMISSIONS_RATIONALE on Android 13 and below)
 * and by system settings (VIEW_PERMISSION_USAGE activity-alias on Android 14+). Links to the privacy policy.
 */
class PermissionsRationaleActivity : ComponentActivity() {
    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        setContent {
            HealthMcpTheme {
                RationaleContent(onClose = ::finish)
            }
        }
    }
}

@Composable
private fun RationaleContent(onClose: () -> Unit) {
    val open = rememberLinkOpener()
    val links = AppLinks.Default
    Scaffold(containerColor = MaterialTheme.colorScheme.surface) { padding ->
        Column(
            modifier = Modifier
                .fillMaxSize()
                .padding(padding)
                .verticalScroll(rememberScrollState())
                .padding(horizontal = 16.dp, vertical = 8.dp),
            verticalArrangement = Arrangement.spacedBy(16.dp),
        ) {
            Row(
                modifier = Modifier.padding(top = 12.dp, bottom = 4.dp, start = 4.dp),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(14.dp),
            ) {
                AppMark(48.dp)
                Text(
                    "How AI Health MCP Relay uses your health data",
                    style = MaterialTheme.typography.titleLarge,
                    modifier = Modifier.semantics { heading() },
                )
            }
            Point(
                AppIcons.Favorite,
                "What it reads",
                "Steps, distance, calories, exercise, sleep, heart rate, heart rate variability, oxygen saturation, " +
                    "blood pressure, weight, body fat, height, nutrition and hydration from Health Connect. " +
                    "The app only reads. It never writes to Health Connect and keeps no copy of your health data.",
            )
            Point(
                AppIcons.Pulse,
                "Only when you ask",
                "Data is read only when the AI client you connected (for example Claude) asks for it because you " +
                    "asked it a question. The app reads just what that request needs, nothing in advance.",
            )
            Point(
                AppIcons.Cloud,
                "Sent only to your AI",
                "The answer goes only to that AI client, through the relay this phone is paired with. The relay " +
                    "passes it straight through and never stores health data on its servers. It is not shared " +
                    "with anyone else.",
            )
            Point(
                AppIcons.Shield,
                "No ads",
                "The app shows no ads, and your health data is never used for advertising.",
            )
            Point(
                AppIcons.History,
                "Background and history access",
                "Background access lets your AI's questions work while the app is not on screen. History access " +
                    "lets them reach data older than 30 days.",
            )
            Point(
                AppIcons.Tune,
                "You stay in control",
                "Revoke any permission at any time in Health Connect settings, unpair the phone in the app, or " +
                    "delete your account. Questions: ${AppLinks.SUPPORT_EMAIL}.",
            )
            BigButton(text = "Read the privacy policy", icon = AppIcons.OpenInNew, onClick = { open(links.privacyPolicy) })
            OutlinedButton(
                onClick = { open(links.deleteAccount) },
                modifier = Modifier
                    .fillMaxWidth()
                    .heightIn(min = 48.dp),
            ) { Text("Delete account") }
            TextButton(
                onClick = onClose,
                modifier = Modifier
                    .fillMaxWidth()
                    .heightIn(min = 48.dp)
                    .padding(bottom = 8.dp),
            ) { Text("Close") }
        }
    }
}

@Composable
private fun Point(icon: ImageVector, title: String, body: String) {
    SectionCard(title = title, icon = icon) {
        Text(
            body,
            style = MaterialTheme.typography.bodyMedium,
            color = MaterialTheme.colorScheme.onSurfaceVariant,
        )
    }
}
