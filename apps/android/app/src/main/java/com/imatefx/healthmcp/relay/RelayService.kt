package com.imatefx.healthmcp.relay

import android.app.Notification
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.app.Service
import android.content.Context
import android.content.Intent
import android.content.pm.ServiceInfo
import android.net.ConnectivityManager
import android.net.Network
import android.os.Build
import android.os.IBinder
import androidx.core.app.NotificationCompat
import androidx.core.app.ServiceCompat
import androidx.core.content.ContextCompat
import com.imatefx.healthmcp.R
import com.imatefx.healthmcp.data.SettingsStore
import com.imatefx.healthmcp.ui.MainActivity
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.launch

/**
 * Foreground service (type specialUse) that keeps the relay WebSocket open so the user's own MCP server can
 * run live, read-only Health Connect queries on this phone.
 */
class RelayService : Service() {
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
    private lateinit var connection: RelayConnection
    private var networkCallback: ConnectivityManager.NetworkCallback? = null

    override fun onBind(intent: Intent?): IBinder? = null

    override fun onCreate() {
        super.onCreate()
        createChannel()
        startInForeground(RelayStatus.state.value)
        // Revoked by the hosted relay: the token is already cleared and Keep connected is off, so stop too.
        connection = RelayConnection(this, scope) { stopSelf() }
        scope.launch {
            RelayStatus.state.collect { state ->
                getSystemService(NotificationManager::class.java).notify(NOTIFICATION_ID, notification(state))
            }
        }
        val callback = object : ConnectivityManager.NetworkCallback() {
            override fun onAvailable(network: Network) = connection.onNetworkAvailable()
        }
        getSystemService(ConnectivityManager::class.java).registerDefaultNetworkCallback(callback)
        networkCallback = callback
    }

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        if (intent?.action == ACTION_STOP) {
            // Turn the toggle off too, otherwise the boot receiver would start us again.
            scope.launch {
                SettingsStore(this@RelayService).setKeepConnected(false)
                stopSelf()
            }
            return START_NOT_STICKY
        }
        startInForeground(RelayStatus.state.value)
        connection.start()
        return START_STICKY
    }

    override fun onDestroy() {
        networkCallback?.let { getSystemService(ConnectivityManager::class.java).unregisterNetworkCallback(it) }
        connection.stop()
        scope.cancel()
        super.onDestroy()
    }

    private fun startInForeground(state: RelayState) {
        val type = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.UPSIDE_DOWN_CAKE) {
            ServiceInfo.FOREGROUND_SERVICE_TYPE_SPECIAL_USE
        } else {
            0
        }
        ServiceCompat.startForeground(this, NOTIFICATION_ID, notification(state), type)
    }

    private fun createChannel() {
        val channel = NotificationChannel(CHANNEL_ID, "Relay connection", NotificationManager.IMPORTANCE_LOW).apply {
            description = "Shows whether the phone is connected to your health relay"
            setShowBadge(false)
        }
        getSystemService(NotificationManager::class.java).createNotificationChannel(channel)
    }

    private fun notification(state: RelayState): Notification {
        val open = PendingIntent.getActivity(
            this, 0, Intent(this, MainActivity::class.java), PendingIntent.FLAG_IMMUTABLE,
        )
        val stop = PendingIntent.getService(
            this, 1, Intent(this, RelayService::class.java).setAction(ACTION_STOP), PendingIntent.FLAG_IMMUTABLE,
        )
        val title = when (state.phase) {
            RelayPhase.CONNECTED -> "Health relay connected"
            RelayPhase.CONNECTING -> "Health relay connecting…"
            RelayPhase.OFFLINE -> "Health relay offline"
        }
        val text = listOfNotNull(state.detail, state.lastError?.takeIf { state.phase != RelayPhase.CONNECTED })
            .joinToString(" · ")
        return NotificationCompat.Builder(this, CHANNEL_ID)
            .setSmallIcon(R.drawable.ic_stat_relay)
            .setContentTitle(title)
            .setContentText(text)
            .setOngoing(true)
            .setOnlyAlertOnce(true)
            .setContentIntent(open)
            .addAction(0, "Stop", stop)
            .setForegroundServiceBehavior(NotificationCompat.FOREGROUND_SERVICE_IMMEDIATE)
            .build()
    }

    companion object {
        private const val CHANNEL_ID = "relay"
        private const val NOTIFICATION_ID = 1
        private const val ACTION_STOP = "com.imatefx.healthmcp.action.STOP_RELAY"

        fun start(context: Context) {
            ContextCompat.startForegroundService(context, Intent(context, RelayService::class.java))
        }

        fun stop(context: Context) {
            context.stopService(Intent(context, RelayService::class.java))
        }
    }
}
