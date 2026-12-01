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
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.flow
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.launch

/**
 * Foreground service (type specialUse) that keeps the user-initiated WebSocket to the paired relay (hosted or
 * self-hosted) open, so the user's AI assistant can run live, read-only Health Connect queries on this phone on
 * demand. The relay passes results through and stores no health data. Keep the manifest's
 * PROPERTY_SPECIAL_USE_FGS_SUBTYPE text and docs/play-console.md in line with this.
 *
 * Notifications: the ongoing one (channel [CHANNEL_ID]) with a Pause action; after Pause, a dismissible "paused"
 * one with Resume; after a revocation, a one-off alert on [ALERTS_CHANNEL_ID]. Text comes from
 * [RelayNotificationText], which never includes health values.
 */
class RelayService : Service() {
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
    private lateinit var connection: RelayConnection
    private var networkCallback: ConnectivityManager.NetworkCallback? = null

    /** Last relay URL read from settings, for the host shown in the notification. */
    @Volatile private var relayUrl = ""

    override fun onBind(intent: Intent?): IBinder? = null

    override fun onCreate() {
        super.onCreate()
        createChannels()
        startInForeground()
        // Running again (Resume, the in-app toggle, pairing): the paused and revoked notices are out of date.
        notifications().cancel(PAUSED_NOTIFICATION_ID)
        notifications().cancel(REVOKED_NOTIFICATION_ID)
        // Revoked by the hosted relay: the token is already cleared and Keep connected is off, so stop too.
        connection = RelayConnection(this, scope) { newlyRevoked ->
            if (newlyRevoked) notifications().notify(REVOKED_NOTIFICATION_ID, revokedNotification())
            stopSelf()
        }
        val urls = SettingsStore(this).settings.map { it.relayUrl }.distinctUntilChanged()
        scope.launch {
            // Re-post only when something visible changed, so reconnect flapping doesn't churn the shade.
            combine(RelayStatus.state, urls, ticker()) { state, url, now ->
                relayUrl = url
                RelayNotificationText.ongoing(state, url, now)
            }
                .distinctUntilChanged()
                .collect { notifications().notify(NOTIFICATION_ID, ongoingNotification(it)) }
        }
        val callback = object : ConnectivityManager.NetworkCallback() {
            override fun onAvailable(network: Network) = connection.onNetworkAvailable()
        }
        getSystemService(ConnectivityManager::class.java).registerDefaultNetworkCallback(callback)
        networkCallback = callback
    }

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        when (intent?.action) {
            ACTION_PAUSE -> {
                // Like the in-app toggle: Keep connected off (or the boot receiver would start us again), stop, and
                // leave a dismissible notice with Resume.
                scope.launch {
                    SettingsStore(this@RelayService).setKeepConnected(false)
                    notifications().notify(PAUSED_NOTIFICATION_ID, pausedNotification())
                    stopSelf()
                }
                return START_NOT_STICKY
            }
            ACTION_RESUME -> {
                startInForeground()
                scope.launch {
                    val store = SettingsStore(this@RelayService)
                    if (!store.current().isConfigured) {
                        // Unpaired or revoked since pausing: nothing to resume; the app shows what to do.
                        stopSelf()
                        return@launch
                    }
                    store.setKeepConnected(true)
                    connection.start()
                }
                return START_STICKY
            }
        }
        startInForeground()
        connection.start()
        return START_STICKY
    }

    override fun onDestroy() {
        networkCallback?.let { getSystemService(ConnectivityManager::class.java).unregisterNetworkCallback(it) }
        // Stop posting first, so the "Stopped" status below cannot re-post the ongoing notification.
        scope.cancel()
        connection.stop()
        ServiceCompat.stopForeground(this, ServiceCompat.STOP_FOREGROUND_REMOVE)
        super.onDestroy()
    }

    private fun notifications(): NotificationManager = getSystemService(NotificationManager::class.java)

    /** Current time, then every [TICK_MS], so "Last request N min ago" stays roughly current. */
    private fun ticker(): Flow<Long> = flow {
        while (true) {
            emit(System.currentTimeMillis())
            delay(TICK_MS)
        }
    }

    private fun startInForeground() {
        val type = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.UPSIDE_DOWN_CAKE) {
            ServiceInfo.FOREGROUND_SERVICE_TYPE_SPECIAL_USE
        } else {
            0
        }
        val content = RelayNotificationText.ongoing(RelayStatus.state.value, relayUrl, System.currentTimeMillis())
        ServiceCompat.startForeground(this, NOTIFICATION_ID, ongoingNotification(content), type)
    }

    private fun createChannels() {
        val relay = NotificationChannel(CHANNEL_ID, "Relay connection", NotificationManager.IMPORTANCE_LOW).apply {
            description = "Whether the phone is connected to your health relay, when your AI last asked for data, " +
                "and when the relay is paused"
            setShowBadge(false)
        }
        val alerts = NotificationChannel(
            ALERTS_CHANNEL_ID, "Account alerts", NotificationManager.IMPORTANCE_DEFAULT,
        ).apply {
            description = "Tells you when this phone was removed from your account and needs pairing again"
        }
        notifications().createNotificationChannels(listOf(relay, alerts))
    }

    private fun openApp(): PendingIntent = PendingIntent.getActivity(
        this, 0, Intent(this, MainActivity::class.java), PendingIntent.FLAG_IMMUTABLE,
    )

    /** Shared look: brand colour, app open on tap, and only [RelayNotificationContent.publicTitle] on the lock screen. */
    private fun builder(channelId: String, content: RelayNotificationContent): NotificationCompat.Builder {
        val color = ContextCompat.getColor(this, R.color.brand)
        val public = NotificationCompat.Builder(this, channelId)
            .setSmallIcon(R.drawable.ic_stat_relay)
            .setColor(color)
            .setContentTitle(content.publicTitle)
            .build()
        return NotificationCompat.Builder(this, channelId)
            .setSmallIcon(R.drawable.ic_stat_relay)
            .setColor(color)
            .setContentTitle(content.title)
            .setContentText(content.text)
            .setVisibility(NotificationCompat.VISIBILITY_PRIVATE)
            .setPublicVersion(public)
            .setOnlyAlertOnce(true)
            .setContentIntent(openApp())
            .apply {
                val whenMillis = content.whenMillis
                if (whenMillis != null) setWhen(whenMillis).setShowWhen(true) else setShowWhen(false)
            }
    }

    private fun ongoingNotification(content: RelayNotificationContent): Notification {
        val pause = PendingIntent.getService(
            this, 1, Intent(this, RelayService::class.java).setAction(ACTION_PAUSE), PendingIntent.FLAG_IMMUTABLE,
        )
        return builder(CHANNEL_ID, content)
            .setCategory(NotificationCompat.CATEGORY_SERVICE)
            .setOngoing(true)
            .setSilent(true)
            .addAction(0, "Pause", pause)
            .setForegroundServiceBehavior(NotificationCompat.FOREGROUND_SERVICE_IMMEDIATE)
            .build()
    }

    private fun pausedNotification(): Notification {
        // Starting a foreground service from a notification action is an allowed background-start exemption
        // (Android 12+), so Resume can bring the relay back without opening the app.
        val resume = PendingIntent.getForegroundService(
            this, 2, Intent(this, RelayService::class.java).setAction(ACTION_RESUME), PendingIntent.FLAG_IMMUTABLE,
        )
        return builder(CHANNEL_ID, RelayNotificationText.paused())
            .setCategory(NotificationCompat.CATEGORY_STATUS)
            .setAutoCancel(true)
            .addAction(0, "Resume", resume)
            .build()
    }

    private fun revokedNotification(): Notification =
        builder(ALERTS_CHANNEL_ID, RelayNotificationText.revoked())
            .setCategory(NotificationCompat.CATEGORY_ERROR)
            .setAutoCancel(true)
            .build()

    companion object {
        private const val CHANNEL_ID = "relay"
        private const val ALERTS_CHANNEL_ID = "account_alerts"
        private const val NOTIFICATION_ID = 1
        private const val PAUSED_NOTIFICATION_ID = 2
        private const val REVOKED_NOTIFICATION_ID = 3
        private const val ACTION_PAUSE = "com.imatefx.healthmcp.action.PAUSE_RELAY"
        private const val ACTION_RESUME = "com.imatefx.healthmcp.action.RESUME_RELAY"
        private const val TICK_MS = 30_000L

        fun start(context: Context) {
            ContextCompat.startForegroundService(context, Intent(context, RelayService::class.java))
        }

        fun stop(context: Context) {
            context.stopService(Intent(context, RelayService::class.java))
        }
    }
}
