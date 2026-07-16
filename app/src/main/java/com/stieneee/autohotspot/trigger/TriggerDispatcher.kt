package com.stieneee.autohotspot.trigger

import android.content.Context
import androidx.work.*
import com.stieneee.autohotspot.core.*
import com.stieneee.autohotspot.data.SettingsRepository
import com.stieneee.autohotspot.privilege.Hotspot
import com.stieneee.autohotspot.privilege.HotspotResult
import com.stieneee.autohotspot.privilege.NotificationFallback
import java.util.concurrent.TimeUnit

class TriggerDispatcher(
    private val context: Context,
    private val repo: SettingsRepository,
    private val hotspot: Hotspot,
) {
    private val offTimerWork = "off_timer"

    suspend fun onEvent(event: TriggerEvent) {
        val settings = repo.current()
        val hotspotState = hotspot.status()
        val decision = StateMachine.reduce(
            settings.state, event, hotspotState, settings.offDelayMinutes)
        persist(decision.newState)
        runActions(decision.actions, settings)
    }

    suspend fun onOffTimerFired() {
        val settings = repo.current()
        val decision = StateMachine.onOffTimerFired(settings.state)
        persist(decision.newState)
        runActions(decision.actions, settings)
    }

    private suspend fun persist(state: AutoHotspotState) {
        repo.update { it.copy(state = state) }
    }

    private suspend fun runActions(actions: List<HotspotAction>, settings: AppSettings) {
        for (a in actions) when (a) {
            is HotspotAction.TurnOn -> {
                val cfg = SoftApConfig(settings.hotspotSsid, settings.hotspotPassword, settings.hotspotBand)
                if (hotspot.on(cfg) == HotspotResult.Unavailable) {
                    NotificationFallback.postEnablePrompt(context)
                }
            }
            is HotspotAction.TurnOff -> hotspot.off()
            is HotspotAction.StartOffTimer -> scheduleOffTimer(a.delayMinutes)
            is HotspotAction.CancelOffTimer ->
                WorkManager.getInstance(context).cancelUniqueWork(offTimerWork)
            is HotspotAction.None -> {}
        }
    }

    private fun scheduleOffTimer(delayMinutes: Int) {
        val work = OneTimeWorkRequestBuilder<OffTimerWorker>()
            .setInitialDelay(delayMinutes.toLong(), TimeUnit.MINUTES)
            .build()
        WorkManager.getInstance(context)
            .enqueueUniqueWork(offTimerWork, ExistingWorkPolicy.REPLACE, work)
    }
}
