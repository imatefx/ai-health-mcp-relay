package com.imatefx.healthmcp.ui

import android.app.Application
import android.os.PowerManager
import androidx.lifecycle.AndroidViewModel
import androidx.lifecycle.viewModelScope
import com.imatefx.healthmcp.data.Settings
import com.imatefx.healthmcp.data.SettingsStore
import com.imatefx.healthmcp.health.HealthConnectGateway
import com.imatefx.healthmcp.relay.RelayService
import com.imatefx.healthmcp.relay.RelayPhase
import com.imatefx.healthmcp.relay.RelayState
import com.imatefx.healthmcp.relay.RelayStatus
import com.imatefx.healthmcp.relay.tools.ToolEnvFactory
import com.imatefx.healthmcp.relay.tools.ToolRegistry
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.SharingStarted
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.stateIn
import kotlinx.coroutines.launch
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.JsonObject

data class HealthState(
    val availability: HealthConnectGateway.Availability = HealthConnectGateway.Availability.UNAVAILABLE,
    val requestable: Set<String> = emptySet(),
    val granted: Set<String> = emptySet(),
    val backgroundReadAvailable: Boolean = false,
    val historyReadAvailable: Boolean = false,
) {
    val missing: Set<String> get() = requestable - granted
}

class MainViewModel(app: Application) : AndroidViewModel(app) {
    private val store = SettingsStore(app)
    private val registry = ToolRegistry()
    private val envFactory = ToolEnvFactory(app)
    val gateway = HealthConnectGateway(app)

    private val _health = MutableStateFlow(HealthState())
    val health: StateFlow<HealthState> = _health.asStateFlow()

    private val _batteryExempt = MutableStateFlow(true)
    val batteryExempt: StateFlow<Boolean> = _batteryExempt.asStateFlow()

    private val _toolOutput = MutableStateFlow<String?>(null)
    val toolOutput: StateFlow<String?> = _toolOutput.asStateFlow()

    val settings: StateFlow<Settings?> = store.settings
        .stateIn(viewModelScope, SharingStarted.WhileSubscribed(5_000), null)

    val relay: StateFlow<RelayState> = RelayStatus.state

    /** Re-reads Health Connect status and the battery exemption (called on every resume). */
    fun refresh() {
        val power = getApplication<Application>().getSystemService(PowerManager::class.java)
        _batteryExempt.value = power.isIgnoringBatteryOptimizations(getApplication<Application>().packageName)
        viewModelScope.launch {
            val availability = gateway.availability()
            val client = gateway.clientOrNull()
            _health.value = if (client == null) {
                HealthState(availability = availability)
            } else {
                HealthState(
                    availability = availability,
                    requestable = gateway.requestablePermissions(client),
                    granted = gateway.grantedPermissions(client),
                    backgroundReadAvailable = gateway.backgroundReadAvailable(client),
                    historyReadAvailable = gateway.historyReadAvailable(client),
                )
            }
        }
    }

    fun saveRelay(url: String, token: String) {
        viewModelScope.launch { store.setRelay(url, token) }
    }

    /** Saves the fields, persists the toggle and starts/stops the foreground service. */
    fun setKeepConnected(enabled: Boolean, url: String, token: String) {
        viewModelScope.launch {
            store.setRelay(url, token)
            store.setKeepConnected(enabled)
            if (enabled) RelayService.start(getApplication()) else RelayService.stop(getApplication())
        }
    }

    /** Paired mode: flips Keep connected without touching the stored relay credentials. */
    fun setKeepConnected(enabled: Boolean) {
        viewModelScope.launch {
            store.setKeepConnected(enabled)
            if (enabled) RelayService.start(getApplication()) else RelayService.stop(getApplication())
        }
    }

    /**
     * Forgets the pairing (relay URL and token) and stops the service. The settings are cleared first so the boot
     * receiver or a late reconnect cannot bring the old connection back.
     */
    fun unpair() {
        viewModelScope.launch {
            store.unpair()
            RelayService.stop(getApplication())
            RelayStatus.set(RelayPhase.OFFLINE, "Unpaired")
        }
    }

    /** Runs `get_health_overview` in-process, exactly as a relay call would, and shows the JSON. */
    fun testToolLocally() {
        _toolOutput.value = "Running get_health_overview…"
        viewModelScope.launch {
            val outcome = registry.call("get_health_overview", JsonObject(emptyMap())) { envFactory.create() }
            _toolOutput.value = if (outcome.isError) {
                "isError: ${outcome.text}"
            } else {
                pretty.encodeToString(
                    JsonElement.serializer(),
                    pretty.parseToJsonElement(outcome.text),
                )
            }
        }
    }

    private companion object {
        val pretty = Json { prettyPrint = true }
    }
}
