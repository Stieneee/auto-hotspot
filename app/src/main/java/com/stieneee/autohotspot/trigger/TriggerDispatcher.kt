package com.stieneee.autohotspot.trigger

import android.content.Context
import androidx.work.*
import com.stieneee.autohotspot.core.*
import com.stieneee.autohotspot.data.ActivityLog
import com.stieneee.autohotspot.data.SettingsRepository
import com.stieneee.autohotspot.privilege.ArmCoordinator
import com.stieneee.autohotspot.privilege.ArmState
import com.stieneee.autohotspot.privilege.Hotspot
import com.stieneee.autohotspot.privilege.HotspotResult
import com.stieneee.autohotspot.privilege.NotificationFallback
import com.stieneee.autohotspot.privilege.attemptWithSelfHeal
import java.util.concurrent.TimeUnit

class TriggerDispatcher(
    private val context: Context,
    private val repo: SettingsRepository,
    private val hotspot: Hotspot,
) {
    private val offTimerWork = "off_timer"

    suspend fun onEvent(event: TriggerEvent) {
        ActivityLog.log(context, ActivityEventType.TRIGGER, triggerText(event))
        val settings = repo.current()
        // Only query the daemon when the event could turn the hotspot ON. For a
        // clearing event the reduce path never needs current hotspot state, so we
        // avoid an unnecessary (~socket-timeout-bounded) round-trip inside the
        // broadcast receiver.
        val hotspotState =
            if (event.active) hotspot.status() else HotspotState.UNKNOWN
        val decision = StateMachine.reduce(
            settings.state, event, hotspotState, settings.offDelayMinutes)

        // Run the decided actions, then persist a state consistent with what
        // actually happened. The state machine drives which actions to attempt;
        // the dispatcher reconciles the FINAL persisted ownership bit with the
        // actuation result. activeTriggers always reflect the reduce() result.
        var finalState = decision.newState
        for (a in decision.actions) when (a) {
            is HotspotAction.TurnOn -> {
                val cfg = SoftApConfig(
                    settings.hotspotSsid, settings.hotspotPassword, settings.hotspotBand)
                // Ownership is only claimed when an on() call actually returns Ok. If the daemon is
                // unreachable, self-heal re-arms and retries once (see attemptWithSelfHeal).
                var armState: ArmState? = null
                val result = attemptWithSelfHeal(
                    attempt = { hotspot.on(cfg) },
                    rearm = { rearmForTrigger().also { armState = it } is ArmState.Armed },
                    onRearmed = {
                        ActivityLog.log(context, ActivityEventType.ARM, "Re-armed daemon for trigger")
                    },
                )
                finalState = when (result) {
                    is HotspotResult.Ok -> {
                        ActivityLog.log(context, ActivityEventType.HOTSPOT, "Hotspot turned on (saved config)")
                        finalState.copy(ownedByApp = true)
                    }
                    is HotspotResult.Unavailable -> {
                        // Still unreachable. Report WHY (wireless debugging off / pairing revoked)
                        // so the user fixes the cause instead of just toggling the hotspot by hand.
                        ActivityLog.log(context, ActivityEventType.HOTSPOT, hotspotOnFailedText(armState))
                        NotificationFallback.postEnablePrompt(context, armState)
                        finalState.copy(ownedByApp = false)
                    }
                    is HotspotResult.Error -> {
                        ActivityLog.log(context, ActivityEventType.HOTSPOT, "Hotspot on error: ${result.msg}")
                        finalState.copy(ownedByApp = false)
                    }
                }
            }
            is HotspotAction.StartOffTimer -> {
                ActivityLog.log(context, ActivityEventType.TIMER, "Off-timer started (${a.delayMinutes} min)")
                scheduleOffTimer(a.delayMinutes)
            }
            is HotspotAction.CancelOffTimer -> {
                ActivityLog.log(context, ActivityEventType.TIMER, "Off-timer cancelled")
                cancelOffTimer()
            }
            // reduce() never emits TurnOff/None on this path; handled for exhaustiveness.
            is HotspotAction.TurnOff -> hotspot.off()
            is HotspotAction.None -> {}
        }
        persist(finalState)
    }

    suspend fun onOffTimerFired() {
        ActivityLog.log(context, ActivityEventType.TIMER, "Off-timer fired")
        val settings = repo.current()
        val decision = StateMachine.onOffTimerFired(settings.state)

        var finalState = decision.newState
        for (a in decision.actions) when (a) {
            is HotspotAction.TurnOff -> {
                // Same self-heal as the ON path. Without it the first fire after the daemon was
                // reaped always failed on the socket timeout and the hotspot stayed up for another
                // whole off-delay, which the activity log showed happening on ~40% of fires.
                val result = attemptWithSelfHeal(
                    attempt = { hotspot.off() },
                    rearm = { rearmForTrigger() is ArmState.Armed },
                    onRearmed = {
                        ActivityLog.log(context, ActivityEventType.ARM, "Re-armed daemon for off-timer")
                    },
                )
                if (result is HotspotResult.Ok) {
                    // Success: persist the cleared state (owned=false, triggers empty).
                    ActivityLog.log(context, ActivityEventType.HOTSPOT, "Hotspot turned off")
                    finalState = decision.newState
                } else {
                    ActivityLog.log(context, ActivityEventType.TIMER, "Hotspot off failed — retry scheduled")
                    // Daemon momentarily unavailable: do NOT clear ownership,
                    // else the hotspot is left physically ON with no owner and no
                    // timer (stuck ON). Keep ownership and re-schedule the retry.
                    // Floor the retry delay at 1 min so a 0-minute user setting
                    // cannot spin a tight WorkManager loop while the daemon is down.
                    finalState = settings.state.copy(ownedByApp = true)
                    scheduleOffTimer(maxOf(settings.offDelayMinutes, 1))
                }
            }
            is HotspotAction.None -> {}
            is HotspotAction.TurnOn -> {}
            is HotspotAction.StartOffTimer -> scheduleOffTimer(a.delayMinutes)
            is HotspotAction.CancelOffTimer -> cancelOffTimer()
        }
        persist(finalState)
    }

    /**
     * Re-arm the daemon on the actuation path. ensureArmed() is a no-op fast path when the daemon
     * is already up, so this only does real work when it was genuinely unreachable. Both callers
     * run inside a bounded background window (a goAsync broadcast, ~10s, or a WorkManager job), so
     * the budget is SHORT: a 4s connect plus ~1.5s of polling stays well inside it. A daemon that
     * can't come back quickly falls through to the fallback rather than blocking the caller to death.
     */
    private suspend fun rearmForTrigger(): ArmState =
        ArmCoordinator(context).ensureArmed(connectTimeoutMs = 4_000, pollBudgetMs = 1_500)

    /** Name the actual blocker in the log, so the history shows why a trip failed. */
    private fun hotspotOnFailedText(armState: ArmState?): String = when (armState) {
        ArmState.NeedsWirelessDebugging -> "Hotspot on failed — Wireless debugging is off"
        ArmState.NeedsPairing -> "Hotspot on failed — needs re-pairing"
        else -> "Hotspot on failed — showed enable notification"
    }

    private fun triggerText(event: TriggerEvent): String = when (event.source) {
        TriggerSource.BLUETOOTH -> if (event.active) "Bluetooth connected" else "Bluetooth disconnected"
        TriggerSource.CHARGER -> if (event.active) "On wireless charger" else "Off wireless charger"
    }

    private suspend fun persist(state: AutoHotspotState) {
        repo.update { it.copy(state = state) }
    }

    private fun cancelOffTimer() {
        WorkManager.getInstance(context).cancelUniqueWork(offTimerWork)
    }

    private fun scheduleOffTimer(delayMinutes: Int) {
        val work = OneTimeWorkRequestBuilder<OffTimerWorker>()
            .setInitialDelay(delayMinutes.toLong(), TimeUnit.MINUTES)
            .build()
        WorkManager.getInstance(context)
            .enqueueUniqueWork(offTimerWork, ExistingWorkPolicy.REPLACE, work)
    }
}
