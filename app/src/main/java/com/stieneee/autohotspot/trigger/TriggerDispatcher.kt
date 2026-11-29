package com.stieneee.autohotspot.trigger

import android.content.Context
import android.os.SystemClock
import androidx.work.*
import com.stieneee.autohotspot.core.*
import com.stieneee.autohotspot.data.ActivityLog
import com.stieneee.autohotspot.data.SettingsRepository
import com.stieneee.autohotspot.privilege.FallbackPrompt
import com.stieneee.autohotspot.privilege.HotspotResult
import com.stieneee.autohotspot.privilege.HotspotSessions
import com.stieneee.autohotspot.privilege.NotificationFallback
import com.stieneee.autohotspot.privilege.SessionResult
import java.util.concurrent.TimeUnit

/**
 * Android side of trigger handling: logging, notifications and WorkManager. The read → decide →
 * act → persist sequence is [TriggerFlow.handleEvent], serialised process-wide by [TriggerLock].
 */
class TriggerDispatcher(
    private val context: Context,
    private val repo: SettingsRepository,
    private val sessions: HotspotSessions,
) {
    private val offTimerWork = "off_timer"

    suspend fun onEvent(event: TriggerEvent) {
        ActivityLog.log(context, ActivityEventType.TRIGGER, triggerText(event))
        TriggerFlow.handleEvent(
            event,
            load = { repo.current() },
            sessions = sessions,
            save = ::persist,
            report = { out, tookMs -> report(out, formatDuration(tookMs)) },
            elapsedMs = SystemClock::elapsedRealtime,
        )
    }

    private fun report(out: OnOutcome, took: String) {
        when (val session = out.session) {
            null -> {}
            is SessionResult.Done -> when (val r = session.value) {
                null -> ActivityLog.log(context, ActivityEventType.HOTSPOT,
                    "Hotspot already on, left alone ($took)")
                HotspotResult.Ok -> ActivityLog.log(context, ActivityEventType.HOTSPOT,
                    "Hotspot turned on ($took)")
                is HotspotResult.Error -> ActivityLog.log(context, ActivityEventType.HOTSPOT,
                    "Hotspot on error: ${r.msg} ($took)")
                HotspotResult.Unavailable -> ActivityLog.log(context, ActivityEventType.HOTSPOT,
                    "Hotspot on failed — helper unavailable ($took)")
            }
            else -> {
                ActivityLog.log(context, ActivityEventType.HOTSPOT, onFailedLine(session, took))
                FallbackPrompt.forResult(session)?.let { NotificationFallback.postEnablePrompt(context, it) }
                if (session is SessionResult.NotPrimed) {
                    SetupScheduler.runSoon(context)
                }
            }
        }
        // A failed on-session also posted a prompt above; the Done-but-refused cases get one too.
        if (out.session is SessionResult.Done && out.session.value is HotspotResult &&
            out.session.value != HotspotResult.Ok) {
            NotificationFallback.postEnablePrompt(context, FallbackPrompt.ENABLE_HOTSPOT)
        }

        for (a in out.actions) when (a) {
            is HotspotAction.StartOffTimer -> {
                ActivityLog.log(context, ActivityEventType.TIMER, "Off-timer started (${a.delayMinutes} min)")
                scheduleOffTimer(a.delayMinutes)
            }
            is HotspotAction.CancelOffTimer -> {
                ActivityLog.log(context, ActivityEventType.TIMER, "Off-timer cancelled")
                cancelOffTimer()
            }
            // The turn-on already happened inside the session; reduce() never emits TurnOff here.
            is HotspotAction.TurnOn, is HotspotAction.TurnOff, is HotspotAction.None -> {}
        }
    }

    suspend fun onOffTimerFired() {
        ActivityLog.log(context, ActivityEventType.TIMER, "Off-timer fired")
        TriggerFlow.handleOffTimer(
            load = { repo.current() },
            sessions = sessions,
            save = ::persist,
            report = { settings, out, tookMs ->
                val took = formatDuration(tookMs)
                if (out.retry) {
                    ActivityLog.log(context, ActivityEventType.TIMER, offFailedLine(out.session, took))
                    // Floor the retry delay at 1 min so a 0-minute setting cannot spin a tight loop.
                    scheduleOffTimer(maxOf(settings.offDelayMinutes, 1))
                } else if (settings.state.ownedByApp && !out.state.ownedByApp) {
                    ActivityLog.log(context, ActivityEventType.HOTSPOT, "Hotspot turned off ($took)")
                }
            },
            elapsedMs = SystemClock::elapsedRealtime,
        )
    }

    private fun formatDuration(ms: Long): String = "%.1f s".format(ms / 1000.0)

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
