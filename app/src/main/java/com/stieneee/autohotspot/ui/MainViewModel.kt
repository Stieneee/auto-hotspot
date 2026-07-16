package com.stieneee.autohotspot.ui

import android.app.Application
import androidx.lifecycle.AndroidViewModel
import androidx.lifecycle.viewModelScope
import com.stieneee.autohotspot.core.AppSettings
import com.stieneee.autohotspot.core.TriggerSource
import com.stieneee.autohotspot.data.DataStoreSettingsRepository
import com.stieneee.autohotspot.privilege.AdbManager
import com.stieneee.autohotspot.privilege.DaemonLauncher
import com.stieneee.autohotspot.privilege.HotspotDaemonClient
import kotlinx.coroutines.flow.*
import kotlinx.coroutines.launch

data class UiState(
    val settings: AppSettings = AppSettings(),
    val daemonRunning: Boolean = false,
    val pairingMessage: String? = null,
)

class MainViewModel(app: Application) : AndroidViewModel(app) {
    private val repo = DataStoreSettingsRepository(app)
    private val launcher = DaemonLauncher(app)
    private val hotspot = HotspotDaemonClient()

    private val extra = MutableStateFlow(UiState())
    val uiState: StateFlow<UiState> = combine(repo.settings, extra) { s, e ->
        e.copy(settings = s)
    }.stateIn(viewModelScope, SharingStarted.WhileSubscribed(5000), UiState())

    init { refreshDaemon() }

    fun refreshDaemon() = viewModelScope.launch {
        extra.update { it.copy(daemonRunning = launcher.isDaemonRunning()) }
    }

    fun pairAndArm(host: String, pairPort: Int, code: String, connectPort: Int) =
        viewModelScope.launch {
            val ctx = getApplication<Application>()
            val paired = AdbManager.pair(ctx, host, pairPort, code)
            if (paired.isFailure) {
                extra.update { it.copy(pairingMessage = "Pairing failed: ${paired.exceptionOrNull()?.message}") }
                return@launch
            }
            val armed = launcher.arm(host, connectPort)
            extra.update {
                it.copy(
                    pairingMessage = if (armed.isSuccess) "Daemon armed" else "Arm failed: ${armed.exceptionOrNull()?.message}",
                    daemonRunning = launcher.isDaemonRunning(),
                )
            }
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
