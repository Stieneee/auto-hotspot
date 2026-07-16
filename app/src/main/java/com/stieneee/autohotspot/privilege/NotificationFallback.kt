package com.stieneee.autohotspot.privilege

import android.app.Notification
import android.app.NotificationManager
import android.app.PendingIntent
import android.content.Context
import android.content.Intent
import com.stieneee.autohotspot.App

object NotificationFallback {
    private const val NOTIF_ID = 42
    fun postEnablePrompt(context: Context) {
        val settings = Intent(Intent.ACTION_MAIN).apply {
            setClassName("com.android.settings",
                "com.android.settings.TetherSettings")
            addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
        }
        val pi = PendingIntent.getActivity(
            context, 0, settings,
            PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT)
        val n = Notification.Builder(context, App.CHANNEL_ID)
            .setContentTitle("Tap to enable hotspot")
            .setContentText("Auto-Hotspot could not toggle automatically")
            .setSmallIcon(android.R.drawable.stat_sys_data_bluetooth)
            .setContentIntent(pi)
            .setAutoCancel(true)
            .build()
        context.getSystemService(NotificationManager::class.java).notify(NOTIF_ID, n)
    }
}
