package com.stieneee.autohotspot.ui

import android.app.Application
import androidx.lifecycle.AndroidViewModel
import androidx.lifecycle.viewModelScope
import com.stieneee.autohotspot.core.ActivityEvent
import com.stieneee.autohotspot.core.AppSettings
import com.stieneee.autohotspot.data.ActivityLog
import com.stieneee.autohotspot.data.DataStoreSettingsRepository
import com.stieneee.autohotspot.privilege.ArmCoordinator
import com.stieneee.autohotspot.privilege.ArmState
import com.stieneee.autohotspot.privilege.PairingNotification
import kotlinx.coroutines.flow.*
import kotlinx.coroutines.launch

/**
 * Where the notification-based pairing flow currently is. Drives which controls the UI reveals.
 *
 * The 6-digit code is entered via a direct-reply notification (see [PairingNotification]), not an
 * in-app field, because the system pair dialog only advertises its mDNS pairing service while it is
 * in the foreground — so the app must stay backgrounded while the code is typed into the shade.
 */
enum class PairingUi {
    /** Nothing in progress; show the "Pair device" entrypoint. */
    Idle,

    /** Notification posted; the user enters the code from the shade and the receiver pairs. */
    AwaitingCodeViaNotification,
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

    private val extra = MutableStateFlow(UiState())
    val uiState: StateFlow<UiState> = combine(repo.settings, extra) { s, e ->
        e.copy(settings = s)
    }.stateIn(viewModelScope, SharingStarted.WhileSubscribed(5000), UiState())

    /** Activity log for display: newest-first (storage is oldest-first). */
    val activity: StateFlow<List<ActivityEvent>> =
        ActivityLog.get(app).events
            .map { it.reversed() }
            .stateIn(viewModelScope, SharingStarted.WhileSubscribed(5000), emptyList())

    init { autoArm() }

    fun clearActivity() = viewModelScope.launch { ActivityLog.get(getApplication()).clear() }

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
     * Re-check arm status when the app returns to the foreground. Once the notification receiver has
     * paired + armed the daemon, [ArmCoordinator.ensureArmed] returns [ArmState.Armed] and the
     * status card flips to Ready.
     */
    fun onResumed() = autoArm()

    /**
     * Start the notification pairing flow: post the direct-reply pairing notification and tell the
     * user to enter the code from the shade. Discovery/pairing happens in [PairingReplyReceiver] at
     * code-submit time (when the system pair dialog is still foreground and advertising) — NOT here.
     */
    fun beginPairing() {
        PairingNotification.post(getApplication())
        extra.update {
            it.copy(
                pairing = PairingUi.AwaitingCodeViaNotification,
                message = "Check your notifications to enter the code.",
            )
        }
    }

    /** Abandon the pairing flow and clear the pairing notification. */
    fun cancelPairing() {
        PairingNotification.cancel(getApplication())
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
