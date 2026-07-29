package com.stieneee.autohotspot.privilege

import android.app.Notification
import android.app.NotificationManager
import android.app.PendingIntent
import android.content.Context
import android.content.Intent
import android.provider.Settings
import com.stieneee.autohotspot.App

object NotificationFallback {
    private const val NOTIF_ID = 42

    /**
     * Nudge the user with the action that actually unblocks automation, chosen by [prompt].
     *
     * [armState] is the outcome of the re-arm attempt made during the failed trigger, or null if no
     * re-arm ran. It decides both the wording and where tapping goes — a lost wireless-debugging
     * switch is fixed in Developer options, not in tethering settings.
     */
    fun postEnablePrompt(context: Context, armState: ArmState? = null) {
        val prompt = FallbackPrompt.forArmState(armState)
        val pi = PendingIntent.getActivity(
            context, prompt.ordinal, destinationFor(prompt),
            PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT)
        val n = Notification.Builder(context, App.CHANNEL_ID)
            .setContentTitle(prompt.title)
            .setContentText(prompt.text)
            .setStyle(Notification.BigTextStyle().bigText(prompt.text))
            .setSmallIcon(com.stieneee.autohotspot.R.drawable.ic_stat_hotspot)
            .setContentIntent(pi)
            .setAutoCancel(true)
            .build()
        context.getSystemService(NotificationManager::class.java).notify(NOTIF_ID, n)
    }

    /**
     * Where tapping the notification lands. Wireless debugging (and its pairing dialog) live under
     * Developer options; there is no stable public action for the sub-screen itself, matching the
     * reasoning in [com.stieneee.autohotspot.ui.openDeveloperOptions].
     */
    private fun destinationFor(prompt: FallbackPrompt): Intent = when (prompt) {
        FallbackPrompt.ENABLE_HOTSPOT ->
            Intent(Intent.ACTION_MAIN).setClassName(
                "com.android.settings", "com.android.settings.TetherSettings")
        FallbackPrompt.WIRELESS_DEBUGGING, FallbackPrompt.PAIRING ->
            Intent(Settings.ACTION_APPLICATION_DEVELOPMENT_SETTINGS)
    }.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
}
