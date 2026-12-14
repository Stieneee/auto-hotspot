package com.stieneee.autohotspot.trigger

import android.content.Context
import android.os.SystemClock
import com.stieneee.autohotspot.core.*
import com.stieneee.autohotspot.data.ActivityLog
import com.stieneee.autohotspot.data.DataStorePrivilegeStateStore
import com.stieneee.autohotspot.data.PrivilegeStateStore
import com.stieneee.autohotspot.data.SettingsRepository
import com.stieneee.autohotspot.privilege.FallbackPrompt
import com.stieneee.autohotspot.privilege.HotspotResult
import com.stieneee.autohotspot.privilege.HotspotSessions
import com.stieneee.autohotspot.privilege.NotificationFallback
import com.stieneee.autohotspot.privilege.SessionResult
import kotlinx.coroutines.CancellationException

/**
 * Android side of trigger handling: logging, notifications and the off-timer. The read → decide →
 * act → persist sequence is [TriggerFlow.handleEvent], serialised process-wide by [TriggerLock].
 */
class TriggerDispatcher(
    private val context: Context,
    private val repo: SettingsRepository,
    private val sessions: HotspotSessions,
    /** Holds the off-timer's retry record ([PrivilegeState.offRetries], [PrivilegeState.lastOffFailure]). */
    private val privilege: PrivilegeStateStore = DataStorePrivilegeStateStore(context),
) {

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

    /**
     * A check that decides its own event from the stored settings ([decide]), under one hold of
     * the trigger lock; see [TriggerFlow.handleDecided]. Returns the step decided.
     */
    suspend fun onDecidedEvent(decide: suspend (AppSettings) -> ChargerStep): ChargerStep =
        TriggerFlow.handleDecided(
            load = { repo.current() },
            decide = decide,
            sessions = sessions,
            save = ::persist,
            onDecided = { ActivityLog.log(context, ActivityEventType.TRIGGER, triggerText(it)) },
            report = { out, tookMs -> report(out, formatDuration(tookMs)) },
            elapsedMs = SystemClock::elapsedRealtime,
        )

    private suspend fun report(out: OnOutcome, took: String) {
        when (val session = out.session) {
            null -> {}
            is SessionResult.Done -> when (val r = session.value) {
                null -> ActivityLog.log(context, ActivityEventType.HOTSPOT,
                    "Hotspot already on, left alone ($took)")
                HotspotResult.Ok -> ActivityLog.log(context, ActivityEventType.HOTSPOT,
                    "Hotspot turned on ($took)")
                is HotspotResult.Error, HotspotResult.Unavailable ->
                    ActivityLog.log(context, ActivityEventType.HOTSPOT, onFailedLine(session, took))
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
                OffTimer.schedule(context, a.delayMinutes)
                updateRetries(OffTimerLog::reset)
            }
            is HotspotAction.CancelOffTimer -> {
                ActivityLog.log(context, ActivityEventType.TIMER, "Off-timer cancelled")
                OffTimer.cancel(context)
                updateRetries(OffTimerLog::reset)
            }
            // The turn-on already happened inside the session; reduce() never emits TurnOff here.
            is HotspotAction.TurnOn, is HotspotAction.TurnOff, is HotspotAction.None -> {}
        }
    }

    /**
     * A failed switch-off is retried with a growing delay ([offRetryDelayMinutes]); "Off-timer
     * fired" is logged for a timer's first fire only, and a failure line only when its reason
     * changes ([OffTimerLog]), so a long outage cannot push the history out of the log.
     */
    suspend fun onOffTimerFired() {
        TriggerFlow.handleOffTimer(
            load = { repo.current() },
            sessions = sessions,
            save = ::persist,
            onFired = {
                if (OffTimerLog.logsFired(retryRecord())) {
                    ActivityLog.log(context, ActivityEventType.TIMER, "Off-timer fired")
                }
            },
            report = { settings, out, tookMs ->
                reportOffTimer(
                    wasOwned = settings.state.ownedByApp,
                    out = out,
                    offDelayMinutes = settings.offDelayMinutes,
                    took = formatDuration(tookMs),
                    record = ::retryRecord,
                    persist = ::updateRetries,
                    schedule = { OffTimer.schedule(context, it) },
                    logTimer = { ActivityLog.log(context, ActivityEventType.TIMER, it) },
                    logHotspot = { ActivityLog.log(context, ActivityEventType.HOTSPOT, it) },
                    cancelOthers = { OffTimer.cancel(context) },
                )
            },
            elapsedMs = SystemClock::elapsedRealtime,
        )
    }

    /** The retry record; unreadable storage reads as a fresh timer, which logs as before. */
    private suspend fun retryRecord(): PrivilegeState = try {
        privilege.current()
    } catch (e: CancellationException) {
        throw e
    } catch (_: Exception) {
        PrivilegeState()
    }

    /** Best-effort: a storage error must not stop the off-timer's own work. */
    private suspend fun updateRetries(transform: (PrivilegeState) -> PrivilegeState) {
        try {
            privilege.update(transform)
        } catch (e: CancellationException) {
            throw e
        } catch (_: Exception) {
        }
    }

    private fun formatDuration(ms: Long): String = "%.1f s".format(ms / 1000.0)

    private fun triggerText(event: TriggerEvent): String = when (event.source) {
        TriggerSource.BLUETOOTH -> if (event.active) "Bluetooth connected" else "Bluetooth disconnected"
        TriggerSource.CHARGER -> if (event.active) "On wireless charger" else "Off wireless charger"
    }

    private suspend fun persist(state: AutoHotspotState) {
        repo.update { it.copy(state = state) }
    }
}
