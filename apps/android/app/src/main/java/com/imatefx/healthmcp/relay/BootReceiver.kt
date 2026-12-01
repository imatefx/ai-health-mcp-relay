package com.imatefx.healthmcp.relay

import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.util.Log
import com.imatefx.healthmcp.data.SettingsStore
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch

/** Restarts [RelayService] after boot or an app update when "Keep connected" is on. */
class BootReceiver : BroadcastReceiver() {
    override fun onReceive(context: Context, intent: Intent) {
        if (intent.action != Intent.ACTION_BOOT_COMPLETED && intent.action != Intent.ACTION_MY_PACKAGE_REPLACED) return
        val pending = goAsync()
        val appContext = context.applicationContext
        CoroutineScope(Dispatchers.IO).launch {
            try {
                val settings = SettingsStore(appContext).current()
                if (settings.keepConnected && settings.isConfigured) RelayService.start(appContext)
            } catch (e: Exception) {
                // e.g. ForegroundServiceStartNotAllowedException; the user can reconnect from the app.
                Log.w("BootReceiver", "Could not start relay service", e)
            } finally {
                pending.finish()
            }
        }
    }
}
