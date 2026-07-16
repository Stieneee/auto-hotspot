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

    private const val ICON = android.R.drawable.stat_sys_data_bluetooth

    /** Post the direct-reply pairing notification (with the RemoteInput "Enter code" action). */
    fun post(context: Context) {
        val remoteInput = RemoteInput.Builder(RESULT_KEY)
            .setLabel("6-digit code")
            .build()

        // MUTABLE is REQUIRED so the platform can fill the typed code into the broadcast intent.
        val replyIntent = Intent(context, PairingReplyReceiver::class.java)
        val pendingIntent = PendingIntent.getBroadcast(
            context,
            0,
            replyIntent,
            PendingIntent.FLAG_MUTABLE or PendingIntent.FLAG_UPDATE_CURRENT,
        )

        val action = Notification.Action.Builder(ICON, "Enter code", pendingIntent)
            .addRemoteInput(remoteInput)
            .setAllowGeneratedReplies(false)
            .build()

        val n = Notification.Builder(context, App.CHANNEL_ID)
            .setContentTitle("Pair Auto-Hotspot")
            .setContentText(
                "Open Wireless debugging ▸ Pair device with pairing code, then type the " +
                    "6-digit code here. Keep that dialog open.",
            )
            .setSmallIcon(ICON)
            .setStyle(
                Notification.BigTextStyle().bigText(
                    "Open Wireless debugging ▸ Pair device with pairing code, then type the " +
                        "6-digit code here. Keep that dialog open.",
                ),
            )
            .addAction(action)
            .setOngoing(true)
            .setAutoCancel(false)
            .build()

        context.getSystemService(NotificationManager::class.java).notify(NOTIF_ID, n)
    }

    /**
     * Re-notify [NOTIF_ID] with progress/result [text]. While [ongoing] is true the notification
     * keeps the RemoteInput "Enter code" action so the user can retry; when [ongoing] is false the
     * action is dropped and the notification becomes a plain, dismissible result so the flow reads
     * as finished.
     */
    fun update(context: Context, text: String, ongoing: Boolean = true) {
        val builder = Notification.Builder(context, App.CHANNEL_ID)
            .setContentTitle("Pair Auto-Hotspot")
            .setContentText(text)
            .setSmallIcon(ICON)
            .setStyle(Notification.BigTextStyle().bigText(text))
            .setOngoing(ongoing)
            .setAutoCancel(!ongoing)

        if (ongoing) {
            val remoteInput = RemoteInput.Builder(RESULT_KEY)
                .setLabel("6-digit code")
                .build()
            val replyIntent = Intent(context, PairingReplyReceiver::class.java)
            val pendingIntent = PendingIntent.getBroadcast(
                context,
                0,
                replyIntent,
                PendingIntent.FLAG_MUTABLE or PendingIntent.FLAG_UPDATE_CURRENT,
            )
            val action = Notification.Action.Builder(ICON, "Enter code", pendingIntent)
                .addRemoteInput(remoteInput)
                .setAllowGeneratedReplies(false)
                .build()
            builder.addAction(action)
        }

        context.getSystemService(NotificationManager::class.java).notify(NOTIF_ID, builder.build())
    }

    /** Cancel the pairing notification (user aborted the flow). */
    fun cancel(context: Context) {
        context.getSystemService(NotificationManager::class.java).cancel(NOTIF_ID)
    }
}
