package com.stieneee.autohotspot.trigger

import android.app.Notification
import android.app.NotificationManager
import android.app.PendingIntent
import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import com.stieneee.autohotspot.App
import com.stieneee.autohotspot.core.ActivityEventType
import com.stieneee.autohotspot.data.ActivityLog
import com.stieneee.autohotspot.ui.MainActivity

/**
 * After a reboot, wireless debugging is off, so there is nothing for the daemon to connect to — the
 * app cannot silently re-arm. This receiver only nudges the user with a notification whose tap
 * opens [MainActivity]; opening the app runs `autoArm()`, and the app deep-links the user to turn
 * Wireless debugging back on if needed. We deliberately do NOT attempt any ADB work here.
 */
class BootReceiver : BroadcastReceiver() {
    override fun onReceive(context: Context, intent: Intent) {
        if (intent.action != Intent.ACTION_BOOT_COMPLETED) return

        ActivityLog.log(context, ActivityEventType.SYSTEM, "Device rebooted — re-arm needed")

        val open = Intent(context, MainActivity::class.java)
            .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
        val pi = PendingIntent.getActivity(
            context, 0, open,
            PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT,
        )
        val n = Notification.Builder(context, App.CHANNEL_ID)
            .setContentTitle("Auto-Hotspot needs re-enabling")
            .setContentText("Tap to turn Wireless debugging back on")
            .setSmallIcon(com.stieneee.autohotspot.R.drawable.ic_stat_hotspot)
            .setContentIntent(pi)
            .setAutoCancel(true)
            .build()
        context.getSystemService(NotificationManager::class.java).notify(NOTIF_ID, n)
    }

    private companion object {
        // Distinct from NotificationFallback's id (42) so the two prompts don't clobber each other.
        const val NOTIF_ID = 43
    }
}
