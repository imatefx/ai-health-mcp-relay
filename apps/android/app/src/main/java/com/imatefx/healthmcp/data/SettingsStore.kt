package com.imatefx.healthmcp.data

import android.content.Context
import androidx.datastore.core.DataStore
import androidx.datastore.preferences.core.Preferences
import androidx.datastore.preferences.core.booleanPreferencesKey
import androidx.datastore.preferences.core.edit
import androidx.datastore.preferences.core.stringPreferencesKey
import androidx.datastore.preferences.preferencesDataStore
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.map
import java.util.UUID

private val Context.dataStore: DataStore<Preferences> by preferencesDataStore(name = "settings")

data class Settings(
    val relayUrl: String,
    val deviceToken: String,
    val keepConnected: Boolean,
) {
    val isConfigured: Boolean get() = relayUrl.isNotBlank() && deviceToken.isNotBlank()
}

/**
 * Relay settings, persisted with Preferences DataStore.
 *
 * The device token is stored in plain DataStore (app-private storage). Jetpack Security's
 * EncryptedSharedPreferences is deprecated, so no extra encryption layer is applied; see README.
 */
class SettingsStore(context: Context) {
    private val store = context.applicationContext.dataStore

    val settings: Flow<Settings> = store.data.map { p ->
        Settings(
            relayUrl = p[RELAY_URL].orEmpty(),
            deviceToken = p[DEVICE_TOKEN].orEmpty(),
            keepConnected = p[KEEP_CONNECTED] ?: false,
        )
    }

    suspend fun current(): Settings = settings.first()

    suspend fun setRelay(url: String, token: String) {
        store.edit {
            it[RELAY_URL] = url.trim().trimEnd('/')
            it[DEVICE_TOKEN] = token.trim()
        }
    }

    suspend fun setKeepConnected(enabled: Boolean) {
        store.edit { it[KEEP_CONNECTED] = enabled }
    }

    /** Stable per-install device id sent in `hello.device.id`. */
    suspend fun deviceId(): String {
        store.data.first()[DEVICE_ID]?.let { return it }
        var id = ""
        store.edit { p ->
            id = p[DEVICE_ID] ?: UUID.randomUUID().toString().also { p[DEVICE_ID] = it }
        }
        return id
    }

    private companion object {
        val RELAY_URL = stringPreferencesKey("relay_url")
        val DEVICE_TOKEN = stringPreferencesKey("device_token")
        val KEEP_CONNECTED = booleanPreferencesKey("keep_connected")
        val DEVICE_ID = stringPreferencesKey("device_id")
    }
}
