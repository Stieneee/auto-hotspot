package com.stieneee.autohotspot.privilege

import com.stieneee.autohotspot.core.HotspotState
import com.stieneee.autohotspot.core.SoftApConfig

sealed interface HotspotResult {
    data object Ok : HotspotResult
    data object Unavailable : HotspotResult
    data class Error(val msg: String) : HotspotResult
}

interface Hotspot {
    suspend fun on(cfg: SoftApConfig): HotspotResult
    suspend fun off(): HotspotResult
    suspend fun status(): HotspotState
}
