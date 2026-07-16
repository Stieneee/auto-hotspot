package com.stieneee.autohotspot.ui

import android.app.Application
import androidx.lifecycle.AndroidViewModel
import androidx.lifecycle.viewModelScope
import com.stieneee.autohotspot.core.AppSettings
import com.stieneee.autohotspot.data.DataStoreSettingsRepository
import com.stieneee.autohotspot.privilege.AdbManager
import com.stieneee.autohotspot.privilege.ArmCoordinator
import com.stieneee.autohotspot.privilege.ArmState
import com.stieneee.autohotspot.privilege.PairingDiscovery
import kotlinx.coroutines.flow.*
import kotlinx.coroutines.launch

/** Where the code-only pairing flow currently is. Drives which controls the UI reveals. */
enum class PairingUi {
    /** Nothing in progress; show the "Pair device" entrypoint. */
    Idle,

    /** Waiting for the mDNS `_adb-tls-pairing._tcp` endpoint (Pair dialog must be open). */
    Discovering,

    /** Endpoint discovered; reveal the 6-digit code field. */
    AwaitingCode,

    /** A pair/arm round-trip is running. */
    Working,
}

data class UiState(
    val settings: AppSettings = AppSettings(),
    val armState: ArmState? = null,
    val pairing: PairingUi = PairingUi.Idle,
    val message: String? = null,
)

class MainViewModel(app: Application) : AndroidViewModel(app) {
    private val repo = DataStoreSettingsRepository(app)
    private val coordinator = ArmCoordinator(app)

    /** Endpoint discovered by [beginPairing], consumed by [submitPairingCode]. */
    private var pairingEndpoint: PairingDiscovery.Endpoint? = null

    private val extra = MutableStateFlow(UiState())
    val uiState: StateFlow<UiState> = combine(repo.settings, extra) { s, e ->
        e.copy(settings = s)
    }.stateIn(viewModelScope, SharingStarted.WhileSubscribed(5000), UiState())

    init { autoArm() }

    /** Attempt to arm the daemon with zero user input; store the resulting [ArmState]. */
    fun autoArm() = viewModelScope.launch {
        val state = coordinator.ensureArmed()
        extra.update {
            it.copy(
                armState = state,
                message = messageFor(state),
            )
        }
    }

    /** Kept for API parity with the old screen; re-running autoArm re-checks status. */
    fun refreshDaemon() = autoArm()

    /**
     * Start the code-only pairing flow: discover the mDNS pairing endpoint (host/port) so the user
     * only ever types the 6-digit code. The `_adb-tls-pairing._tcp` service is advertised only while
     * the system "Pair device with pairing code" dialog is open, so guide the user there on failure.
     */
    fun beginPairing() = viewModelScope.launch {
        pairingEndpoint = null
        extra.update { it.copy(pairing = PairingUi.Discovering, message = null) }
        val result = PairingDiscovery.discoverPairingEndpoint(getApplication())
        result.fold(
            onSuccess = { endpoint ->
                pairingEndpoint = endpoint
                extra.update { it.copy(pairing = PairingUi.AwaitingCode, message = null) }
            },
            onFailure = {
                extra.update {
                    it.copy(
                        pairing = PairingUi.Idle,
                        message = "Open Settings ▸ Wireless debugging ▸ Pair device with " +
                            "pairing code, then try again",
                    )
                }
            },
        )
    }

    /** Submit the 6-digit code against the discovered endpoint, then arm on success. */
    fun submitPairingCode(code: String) = viewModelScope.launch {
        val endpoint = pairingEndpoint
        if (endpoint == null) {
            extra.update {
                it.copy(pairing = PairingUi.Idle, message = "Tap Pair device first")
            }
            return@launch
        }
        extra.update { it.copy(pairing = PairingUi.Working, message = null) }
        val paired = AdbManager.pair(getApplication(), endpoint.host, endpoint.port, code)
        if (paired.isFailure) {
            extra.update {
                it.copy(
                    pairing = PairingUi.AwaitingCode,
                    message = "Pairing failed: ${paired.exceptionOrNull()?.message}",
                )
            }
            return@launch
        }
        // Paired: autoConnect + launch the daemon.
        val state = coordinator.ensureArmed()
        pairingEndpoint = null
        extra.update {
            it.copy(
                pairing = PairingUi.Idle,
                armState = state,
                message = messageFor(state),
            )
        }
    }

    /** Abandon an in-progress pairing so the user can restart discovery from scratch. */
    fun cancelPairing() {
        pairingEndpoint = null
        extra.update { it.copy(pairing = PairingUi.Idle, message = null) }
    }

    /**
     * Human-readable detail for the message area. The [StatusSection] title already fully describes
     * the armed / needs-wireless-debugging / needs-pairing states, so we return null for those to
     * avoid duplicating that copy; only [ArmState.Failed] carries extra detail worth surfacing.
     */
    private fun messageFor(state: ArmState): String? = when (state) {
        is ArmState.Failed -> "Arm failed: ${state.msg}"
        is ArmState.Armed,
        is ArmState.NeedsWirelessDebugging,
        is ArmState.NeedsPairing -> null
    }

    fun setDelay(min: Int) = viewModelScope.launch { repo.update { it.copy(offDelayMinutes = min) } }
    fun setCharger(on: Boolean) = viewModelScope.launch { repo.update { it.copy(chargerTriggerEnabled = on) } }
    fun toggleDevice(mac: String) = viewModelScope.launch {
        repo.update {
            val next = if (mac in it.carDeviceMacs) it.carDeviceMacs - mac else it.carDeviceMacs + mac
            it.copy(carDeviceMacs = next)
        }
    }
    fun setHotspot(ssid: String, pass: String, band: String) = viewModelScope.launch {
        repo.update { it.copy(hotspotSsid = ssid, hotspotPassword = pass, hotspotBand = band) }
    }
}
