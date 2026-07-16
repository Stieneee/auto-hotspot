package com.stieneee.autohotspot.core

sealed interface HotspotAction {
    data object TurnOn : HotspotAction
    data object TurnOff : HotspotAction
    data class StartOffTimer(val delayMinutes: Int) : HotspotAction
    data object CancelOffTimer : HotspotAction
    data object None : HotspotAction
}
