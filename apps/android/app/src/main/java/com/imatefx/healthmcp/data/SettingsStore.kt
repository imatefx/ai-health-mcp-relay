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
    /** True when [relayUrl] and [deviceToken] came from redeeming a pairing code (hosted relay). */
    val paired: Boolean = false,
    /** True after the hosted relay revoked this phone (close 4003, or 401 after pairing); cleared by pairing again. */
    val revoked: Boolean = false,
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
            paired = p[PAIRED] ?: false,
            revoked = p[REVOKED] ?: false,
        )
    }

    suspend fun current(): Settings = settings.first()

    /**
     * Self-host mode: the user typed the URL and token. If either value changes, the settings no longer
     * describe a paired phone, so the pairing flags are cleared; re-saving the same values keeps them.
     */
    suspend fun setRelay(url: String, token: String) {
        val newUrl = url.trim().trimEnd('/')
        val newToken = token.trim()
        store.edit {
            if (it[RELAY_URL].orEmpty() != newUrl || it[DEVICE_TOKEN].orEmpty() != newToken) {
                it[PAIRED] = false
                it[REVOKED] = false
            }
            it[RELAY_URL] = newUrl
            it[DEVICE_TOKEN] = newToken
        }
    }

    /** Cloud mode: stores the credentials from a redeemed pairing code and turns Keep connected on. */
    suspend fun setPaired(url: String, token: String) {
        store.edit {
            it[RELAY_URL] = url.trim().trimEnd('/')
            it[DEVICE_TOKEN] = token.trim()
            it[KEEP_CONNECTED] = true
            it[PAIRED] = true
            it[REVOKED] = false
        }
    }

    /**
     * The relay removed this phone: forget the token, stop auto-connecting and remember to tell the user.
     * Returns true only when the phone was not already marked revoked, so the user is alerted once per revocation.
     */
    suspend fun markRevoked(): Boolean {
        var newlyRevoked = false
        store.edit {
            newlyRevoked = it[REVOKED] != true
            it[DEVICE_TOKEN] = ""
            it[KEEP_CONNECTED] = false
            it[PAIRED] = false
            it[REVOKED] = true
        }
        return newlyRevoked
    }

    /**
     * The user unpaired this phone: forget the relay address and token, stop auto-connecting and clear the pairing
     * and revoked flags, so the app is back to its first-run state. The device id is kept.
     */
    suspend fun unpair() {
        store.edit {
            it[RELAY_URL] = ""
            it[DEVICE_TOKEN] = ""
            it[KEEP_CONNECTED] = false
            it[PAIRED] = false
            it[REVOKED] = false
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
        val PAIRED = booleanPreferencesKey("paired")
        val REVOKED = booleanPreferencesKey("revoked")
    }
}
