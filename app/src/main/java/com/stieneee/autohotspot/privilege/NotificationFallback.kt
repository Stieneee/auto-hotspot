package com.stieneee.autohotspot.privilege

import android.app.Notification
import android.app.NotificationManager
import android.app.PendingIntent
import android.content.Context
import android.content.Intent
import android.provider.Settings
import com.stieneee.autohotspot.App
import com.stieneee.autohotspot.ui.MainActivity

object NotificationFallback {
    private const val NOTIF_ID = 42
    /** Its own slot, so a later trigger prompt cannot replace the Wireless-debugging warning. */
    private const val WIRELESS_NOTIF_ID = 43

    /** Nudge the user with the action that actually unblocks automation, chosen by [prompt]. */
    fun postEnablePrompt(context: Context, prompt: FallbackPrompt) {
        val pi = PendingIntent.getActivity(
            context, prompt.ordinal, destinationFor(context, prompt),
            PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT)
        val n = Notification.Builder(context, App.CHANNEL_ID)
            .setContentTitle(prompt.title)
            .setContentText(prompt.text)
            .setStyle(Notification.BigTextStyle().bigText(prompt.text))
            .setSmallIcon(com.stieneee.autohotspot.R.drawable.ic_stat_hotspot)
            .setContentIntent(pi)
            .setAutoCancel(true)
            .build()
        context.getSystemService(NotificationManager::class.java).notify(idFor(prompt), n)
    }

    /** Removes [prompt]'s notification if it is showing. */
    fun cancel(context: Context, prompt: FallbackPrompt) {
        context.getSystemService(NotificationManager::class.java).cancel(idFor(prompt))
    }

    private fun idFor(prompt: FallbackPrompt): Int =
        if (prompt == FallbackPrompt.WIRELESS_LEFT_ON) WIRELESS_NOTIF_ID else NOTIF_ID

    /** Where tapping the notification lands. */
    private fun destinationFor(context: Context, prompt: FallbackPrompt): Intent = when (prompt) {
        FallbackPrompt.ENABLE_HOTSPOT, FallbackPrompt.RESTARTED ->
            Intent(Intent.ACTION_MAIN).setClassName(
                "com.android.settings", "com.android.settings.TetherSettings")
        FallbackPrompt.PAIRING -> Intent(context, MainActivity::class.java)
        FallbackPrompt.WIRELESS_LEFT_ON -> Intent(Settings.ACTION_APPLICATION_DEVELOPMENT_SETTINGS)
    }.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
}
