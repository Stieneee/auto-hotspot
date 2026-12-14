package com.stieneee.autohotspot.trigger

import android.app.AlarmManager
import android.app.PendingIntent
import android.content.Context
import android.content.Intent
import android.os.Build
import android.os.SystemClock
import android.util.Log
import com.stieneee.autohotspot.data.DataStorePrivilegeStateStore
import com.stieneee.autohotspot.data.DataStoreSettingsRepository
import com.stieneee.autohotspot.privilege.LibadbLocalAdb

/** Which AlarmManager call the off-timer uses. */
enum class AlarmKind { EXACT, INEXACT }

/**
 * Exact unless Android 12+ says the app may not schedule exact alarms (USE_EXACT_ALARM is granted
 * at install from Android 13, SCHEDULE_EXACT_ALARM on 12; before 12 no permission is needed).
 */
fun offTimerAlarmKind(sdkInt: Int, canScheduleExact: Boolean): AlarmKind =
    if (sdkInt < Build.VERSION_CODES.S || canScheduleExact) AlarmKind.EXACT else AlarmKind.INEXACT

/**
 * The off-timer: an alarm that fires [OffTimerAlarmReceiver]. A WorkManager delay fired minutes
 * late on the owner's phone; an exact, allow-while-idle alarm fires on time. One fixed
 * [PendingIntent], so a new schedule replaces the pending one.
 *
 * The PendingIntent is [PendingIntent.FLAG_ONE_SHOT]: the system cancels it when the alarm sends
 * it, so [isPending] (a [PendingIntent.FLAG_NO_CREATE] lookup) is true exactly while an alarm is
 * set and has not yet fired. [cancel] cancels the PendingIntent too, for the same reason.
 */
object OffTimer {
    private const val TAG = "OffTimer"
    private const val REQUEST_CODE = 1
    /** Part of the PendingIntent's identity: every lookup must use the same ones. */
    private const val IDENTITY_FLAGS = PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_ONE_SHOT

    @Volatile private var warnedInexact = false

    /**
     * Runs the off-timer after [delayMinutes] (0: now), replacing any pending one. "Now" is an
     * alarm due at once as well, so its delivery holds a wakelock for the switch-off.
     */
    fun schedule(context: Context, delayMinutes: Int) {
        val app = context.applicationContext
        val alarms = app.getSystemService(AlarmManager::class.java)
        val at = SystemClock.elapsedRealtime() + maxOf(delayMinutes, 0) * 60_000L
        val pi = pendingIntent(app, PendingIntent.FLAG_UPDATE_CURRENT)!!
        val canExact = Build.VERSION.SDK_INT < Build.VERSION_CODES.S || alarms.canScheduleExactAlarms()
        if (offTimerAlarmKind(Build.VERSION.SDK_INT, canExact) == AlarmKind.EXACT) {
            try {
                alarms.setExactAndAllowWhileIdle(AlarmManager.ELAPSED_REALTIME_WAKEUP, at, pi)
                return
            } catch (e: SecurityException) {
                warnInexact(e)
            }
        } else {
            warnInexact(null)
        }
        alarms.setAndAllowWhileIdle(AlarmManager.ELAPSED_REALTIME_WAKEUP, at, pi)
    }

    fun cancel(context: Context) {
        val app = context.applicationContext
        val pi = pendingIntent(app, PendingIntent.FLAG_NO_CREATE) ?: return
        app.getSystemService(AlarmManager::class.java).cancel(pi)
        pi.cancel()
    }

    /** An off-timer alarm is set and has not fired yet. */
    fun isPending(context: Context): Boolean =
        pendingIntent(context.applicationContext, PendingIntent.FLAG_NO_CREATE) != null

    /**
     * The safety net for a lost timer (see [offTimerMissing]): schedules it with the normal
     * off-delay. Writes nothing to the activity log.
     */
    suspend fun restoreIfMissing(context: Context) {
        val app = context.applicationContext
        val restored = restoreOffTimerIfMissing(
            load = { DataStoreSettingsRepository(app).current() },
            alarmPending = { isPending(app) },
            schedule = { schedule(app, it) },
        )
        if (restored) Log.i(TAG, "Off-timer was missing; restored")
    }

    /**
     * After a Ready set-up (background check or the app's own refresh): runs a pending retry
     * of a failed switch-off now, if the app can act. See [runOffTimerNowIfDue].
     */
    suspend fun runPendingNow(context: Context) {
        val app = context.applicationContext
        runOffTimerNowIfDue(
            due = {
                offTimerShouldRunNow(
                    DataStoreSettingsRepository(app).current().state,
                    DataStorePrivilegeStateStore(app).current(),
                )
            },
            loopbackBlocked = { LibadbLocalAdb(app).loopbackBlocked() },
            runNow = { schedule(app, delayMinutes = 0) },
        )
    }

    private fun warnInexact(e: SecurityException?) {
        if (warnedInexact) return
        warnedInexact = true
        Log.w(TAG, "Exact alarms not allowed; the off-timer may fire late", e)
    }

    private fun pendingIntent(context: Context, flags: Int): PendingIntent? = PendingIntent.getBroadcast(
        context, REQUEST_CODE, Intent(context, OffTimerAlarmReceiver::class.java), flags or IDENTITY_FLAGS,
    )
}
