package com.stieneee.autohotspot.core

data class AppSettings(
    val offDelayMinutes: Int = 5,
    val carDeviceMacs: Set<String> = emptySet(),
    val chargerTriggerEnabled: Boolean = true,
    val hotspotSsid: String = "",
    val hotspotPassword: String = "",
    val hotspotBand: String = "2",
    val state: AutoHotspotState = AutoHotspotState(),
)

object SettingsReducer {
    fun withActiveTriggers(s: AppSettings, triggers: Set<TriggerSource>) =
        s.copy(state = s.state.copy(activeTriggers = triggers))
    fun withOwnership(s: AppSettings, owned: Boolean) =
        s.copy(state = s.state.copy(ownedByApp = owned))
}
