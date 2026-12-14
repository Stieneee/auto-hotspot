package com.stieneee.autohotspot.ui

import android.app.Application
import android.util.Log
import androidx.lifecycle.AndroidViewModel
import androidx.lifecycle.viewModelScope
import com.stieneee.autohotspot.core.ActivityEvent
import com.stieneee.autohotspot.core.AppSettings
import com.stieneee.autohotspot.data.ActivityLog
import com.stieneee.autohotspot.data.DataStoreSettingsRepository
import com.stieneee.autohotspot.privilege.PairingNotification
import com.stieneee.autohotspot.privilege.SetupCoordinator
import com.stieneee.autohotspot.privilege.SetupOutcome
import com.stieneee.autohotspot.privilege.SystemDebugSwitches
import com.stieneee.autohotspot.trigger.ChargerWatch
import com.stieneee.autohotspot.trigger.OffTimer
import kotlinx.coroutines.CancellationException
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
    val setup: SetupOutcome? = null,
    val busy: Boolean = false,
    val pairing: PairingUi = PairingUi.Idle,
    val message: String? = null,
    /** The app is on the battery-optimisation allowlist; false shows a warning on the card. */
    val backgroundAllowed: Boolean = true,
)

class MainViewModel(app: Application) : AndroidViewModel(app) {
    private val repo = DataStoreSettingsRepository(app)
    private val coordinator = SetupCoordinator.create(app)
    private val switches = SystemDebugSwitches(app)
    private var refreshing = false

    private val extra = MutableStateFlow(UiState())
    val uiState: StateFlow<UiState> = combine(repo.settings, extra) { s, e ->
        e.copy(settings = s)
    }.stateIn(viewModelScope, SharingStarted.WhileSubscribed(5000), UiState())

    /** Activity log for display: newest-first (storage is oldest-first). */
    val activity: StateFlow<List<ActivityEvent>> =
        ActivityLog.get(app).events
            .map { it.reversed() }
            .stateIn(viewModelScope, SharingStarted.WhileSubscribed(5000), emptyList())

    init { refresh() }

    fun clearActivity() = viewModelScope.launch { ActivityLog.get(getApplication()).clear() }

    /**
     * Run (or re-run) set-up with the owner present and store the [SetupOutcome]. Does nothing if a
     * refresh is already running. [SetupCoordinator.ensureReady] can take about two minutes on a bad
     * connection, so it only ever runs from this coroutine.
     */
    fun refresh() {
        // Read even while a refresh runs, so returning from Android's dialog updates the card.
        readBackgroundAllowed()
        if (refreshing) return
        refreshing = true
        extra.update { it.copy(busy = true) }
        viewModelScope.launch {
            try {
                val outcome = coordinator.ensureReady(ownerPresent = true)
                extra.update {
                    if (outcome is SetupOutcome.Ready) {
                        // Pairing is done; only reset the UI flag (the notification shows the result).
                        it.copy(setup = outcome, pairing = PairingUi.Idle, message = null)
                    } else {
                        it.copy(setup = outcome)
                    }
                }
                // E.g. right after "Allow background use": a pending switch-off retry runs now.
                if (outcome is SetupOutcome.Ready) OffTimer.runPendingNow(getApplication())
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                // A storage error must not crash the app; the card keeps its last outcome.
                Log.w("MainViewModel", "Set-up check failed", e)
            } finally {
                refreshing = false
                // Set-up may have just obtained the exemption.
                readBackgroundAllowed()
                extra.update { it.copy(busy = false) }
            }
        }
    }

    private fun readBackgroundAllowed() {
        val allowed = runCatching { switches.backgroundAllowed() }.getOrDefault(true)
        extra.update { it.copy(backgroundAllowed = allowed) }
    }

    /** Re-check set-up when the app returns to the foreground, e.g. after pairing from the shade. */
    fun onResumed() = refresh()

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

    fun setDelay(min: Int) = viewModelScope.launch { repo.update { it.copy(offDelayMinutes = min) } }
    fun setCharger(on: Boolean) = viewModelScope.launch {
        repo.update { it.copy(chargerTriggerEnabled = on) }
        // After the write, so the check sees the new setting: on → watch, off → clear and stop.
        ChargerWatch.arm(getApplication())
    }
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
