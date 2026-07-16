package com.stieneee.autohotspot.core

data class AutoHotspotState(
    val activeTriggers: Set<TriggerSource> = emptySet(),
    val ownedByApp: Boolean = false,
)
