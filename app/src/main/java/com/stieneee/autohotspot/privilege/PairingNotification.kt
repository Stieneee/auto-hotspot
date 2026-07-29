package com.stieneee.autohotspot.privilege

import android.app.Notification
import android.app.NotificationManager
import android.app.PendingIntent
import android.app.RemoteInput
import android.content.Context
import android.content.Intent
import com.stieneee.autohotspot.App
import com.stieneee.autohotspot.trigger.PairingReplyReceiver

/**
 * Direct-reply notification that carries the wireless-debugging pairing flow.
 *
 * WHY a notification and not an in-app field: the system "Pair device with pairing code" dialog only
 * advertises its `_adb-tls-pairing._tcp` mDNS service while that dialog is in the FOREGROUND.
 * Bringing our app forward to type the code backgrounds the dialog and kills the pairing service
 * (the old "wrong port" bug). Pulling down the NOTIFICATION SHADE does NOT background the dialog, so
 * the user types the 6-digit code into this notification's RemoteInput while the pair dialog stays
 * open; on send the shade collapses, the dialog is still foreground (still advertising), and
 * [PairingReplyReceiver] discovers the endpoint and pairs.
 */
object PairingNotification {
    const val NOTIF_ID = 4711
    const val RESULT_KEY = "pairing_code"

    private val ICON = com.stieneee.autohotspot.R.drawable.ic_stat_hotspot
    private const val PROMPT =
        "Open Wireless debugging ▸ Pair device with pairing code, then type the " +
            "6-digit code here. Keep that dialog open."

    // Single source of truth for the RemoteInput action so post() and update() can't drift on the
    // MUTABLE flag / result key (a mismatch would silently drop the typed code).
    private fun buildReplyAction(context: Context): Notification.Action {
        val remoteInput = RemoteInput.Builder(RESULT_KEY)
            .setLabel("6-digit code")
            .build()
        // MUTABLE is REQUIRED so the platform can fill the typed code into the broadcast intent.
        val pendingIntent = PendingIntent.getBroadcast(
            context,
            0,
            Intent(context, PairingReplyReceiver::class.java),
            PendingIntent.FLAG_MUTABLE or PendingIntent.FLAG_UPDATE_CURRENT,
        )
        return Notification.Action.Builder(ICON, "Enter code", pendingIntent)
            .addRemoteInput(remoteInput)
            .setAllowGeneratedReplies(false)
            .build()
    }

    private fun notify(context: Context, text: String, ongoing: Boolean, withAction: Boolean) {
        // Never let a notification call escape onto the caller (a BroadcastReceiver whose only job is
        // to keep this notification current). Swallow OEM/permission oddities as a last resort.
        runCatching {
            val builder = Notification.Builder(context, App.CHANNEL_ID)
                .setContentTitle("Pair Auto-Hotspot")
                .setContentText(text)
                .setSmallIcon(ICON)
                .setStyle(Notification.BigTextStyle().bigText(text))
                .setOngoing(ongoing)
                .setAutoCancel(!ongoing)
            if (withAction) builder.addAction(buildReplyAction(context))
            context.getSystemService(NotificationManager::class.java).notify(NOTIF_ID, builder.build())
        }
    }

    /** Post the direct-reply pairing notification (with the RemoteInput "Enter code" action). */
    fun post(context: Context) = notify(context, PROMPT, ongoing = true, withAction = true)

    /**
     * Re-notify [NOTIF_ID] with progress/result [text]. While [ongoing] is true the notification
     * keeps the RemoteInput "Enter code" action so the user can retry; when [ongoing] is false the
     * action is dropped and the notification becomes a plain, dismissible result so the flow reads
     * as finished.
     */
    fun update(context: Context, text: String, ongoing: Boolean = true) =
        notify(context, text, ongoing = ongoing, withAction = ongoing)

    /** Cancel the pairing notification (user aborted the flow). */
    fun cancel(context: Context) {
        runCatching { context.getSystemService(NotificationManager::class.java).cancel(NOTIF_ID) }
    }
}
