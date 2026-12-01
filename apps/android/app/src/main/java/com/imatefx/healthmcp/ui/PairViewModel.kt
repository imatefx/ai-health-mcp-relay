package com.imatefx.healthmcp.ui

import android.app.Application
import android.os.Build
import android.os.SystemClock
import androidx.lifecycle.AndroidViewModel
import androidx.lifecycle.viewModelScope
import com.imatefx.healthmcp.BuildConfig
import com.imatefx.healthmcp.data.SettingsStore
import com.imatefx.healthmcp.pairing.Pairer
import com.imatefx.healthmcp.pairing.PairingClient
import com.imatefx.healthmcp.pairing.PairingDefaults
import com.imatefx.healthmcp.pairing.PairingLink
import com.imatefx.healthmcp.pairing.PairingRequest
import com.imatefx.healthmcp.pairing.PairingValidationException
import com.imatefx.healthmcp.pairing.RedeemResult
import com.imatefx.healthmcp.relay.RelayService
import kotlinx.coroutines.Job
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch

sealed interface PairUiState {
    /** Manual "Pair with code" entry. */
    /** [custom] shows the relay address field; otherwise the code is redeemed at [relayUrl] (the hosted relay). */
    data class Manual(
        val relayUrl: String = BuildConfig.DEFAULT_RELAY_URL,
        val code: String = "",
        val error: String? = null,
        val custom: Boolean = false,
    ) : PairUiState

    /**
     * A deep link arrived: show the relay host and wait for the user to confirm. [armed] turns true
     * [TapjackGuard.ARM_DELAY_MS] after the link arrived; until then the Pair button is disabled.
     */
    data class Confirm(val request: PairingRequest, val currentHost: String?, val armed: Boolean = false) : PairUiState

    /** The deep link was rejected before anything was sent. */
    data class InvalidLink(val message: String) : PairUiState

    data class Redeeming(val host: String) : PairUiState

    data class Paired(val host: String) : PairUiState

    data class Failed(val request: PairingRequest, val message: String) : PairUiState
}

class PairViewModel(app: Application) : AndroidViewModel(app) {
    private val store = SettingsStore(app)
    private val allowLocalHttp = BuildConfig.DEBUG
    private val pairer = Pairer(
        client = PairingClient(),
        installationId = { store.deviceId() },
        model = { Build.MODEL.orEmpty().ifBlank { "Android" } },
        appVersion = BuildConfig.VERSION_NAME,
        allowLocalHttp = allowLocalHttp,
        savePaired = { url, token -> store.setPaired(url, token) },
        startRelay = { RelayService.start(getApplication()) },
    )

    private val _state = MutableStateFlow<PairUiState>(PairUiState.Manual())
    val state: StateFlow<PairUiState> = _state.asStateFlow()

    private val confirmGate = ConfirmGate(clock = SystemClock::uptimeMillis)
    private var armJob: Job? = null

    /** Handles the launching intent's data: a deep link goes to confirmation, no data goes to manual entry. */
    fun onLink(link: String?) {
        if (link == null) {
            if (_state.value !is PairUiState.Manual) _state.value = PairUiState.Manual()
            // Keep a self-hoster's existing relay instead of pointing them at the hosted one.
            viewModelScope.launch {
                val target = PairingDefaults.manualTarget(store.current(), BuildConfig.DEFAULT_RELAY_URL)
                _state.update {
                    if (it is PairUiState.Manual && it.code.isEmpty() && !it.custom) {
                        it.copy(relayUrl = target.relayUrl, custom = target.custom)
                    } else it
                }
            }
            return
        }
        // Every new link (including one swapped in through onNewIntent) disarms the Pair button again.
        armJob?.cancel()
        confirmGate.rearm()
        _state.value = try {
            val request = PairingLink.parse(link, allowLocalHttp)
            PairUiState.Confirm(request, currentHost = null)
        } catch (e: PairingValidationException) {
            PairUiState.InvalidLink(e.message.orEmpty())
        }
        armJob = viewModelScope.launch {
            delay(confirmGate.remainingMs())
            _state.update { if (it is PairUiState.Confirm) it.copy(armed = true) else it }
        }
        viewModelScope.launch {
            val current = store.current()
            val confirm = _state.value as? PairUiState.Confirm ?: return@launch
            if (current.isConfigured) {
                val host = runCatching { PairingLink.validateRelayUrl(current.relayUrl, true).second }.getOrNull()
                _state.update { if (it is PairUiState.Confirm && it.request == confirm.request) it.copy(currentHost = host) else it }
            }
        }
    }

    fun editManual(relayUrl: String, code: String) {
        val custom = (_state.value as? PairUiState.Manual)?.custom ?: false
        _state.value = PairUiState.Manual(relayUrl, code, custom = custom)
    }

    /** Shows the relay address field (self-hosted), or goes back to the hosted relay with [custom] = false. */
    fun setCustomRelay(custom: Boolean) {
        val manual = _state.value as? PairUiState.Manual ?: return
        _state.value = if (custom) {
            manual.copy(custom = true, relayUrl = if (manual.custom) manual.relayUrl else "", error = null)
        } else {
            manual.copy(custom = false, relayUrl = BuildConfig.DEFAULT_RELAY_URL, error = null)
        }
    }

    fun submitManual() {
        val manual = _state.value as? PairUiState.Manual ?: return
        try {
            redeem(PairingLink.validate(manual.relayUrl, manual.code, allowLocalHttp))
        } catch (e: PairingValidationException) {
            _state.value = manual.copy(error = e.message)
        }
    }

    fun confirm() {
        val confirm = _state.value as? PairUiState.Confirm ?: return
        // Ignore a tap that lands before the link has been on screen long enough to be read.
        if (!confirm.armed || !confirmGate.canConfirm()) return
        confirmGate.clear()
        redeem(confirm.request)
    }

    fun retry() {
        val failed = _state.value as? PairUiState.Failed ?: return
        redeem(failed.request)
    }

    fun toManual() {
        val prefill = when (val s = _state.value) {
            is PairUiState.Failed -> manualFor(s.request.relayUrl, "")
            is PairUiState.Confirm -> manualFor(s.request.relayUrl, s.request.code)
            else -> PairUiState.Manual()
        }
        _state.value = prefill
    }

    private fun manualFor(relayUrl: String, code: String): PairUiState.Manual {
        val hosted = PairingDefaults.manualTarget(null, BuildConfig.DEFAULT_RELAY_URL).relayUrl
        val isHosted = PairingDefaults.displayHost(relayUrl).equals(PairingDefaults.displayHost(hosted), ignoreCase = true)
        return PairUiState.Manual(if (isHosted) hosted else relayUrl, code, custom = !isHosted)
    }

    private fun redeem(request: PairingRequest) {
        _state.value = PairUiState.Redeeming(request.host)
        viewModelScope.launch {
            val result = pairer.pair(request)
            _state.value = if (result is RedeemResult.Success) {
                PairUiState.Paired(request.host)
            } else {
                PairUiState.Failed(request, Pairer.describe(result))
            }
        }
    }
}
