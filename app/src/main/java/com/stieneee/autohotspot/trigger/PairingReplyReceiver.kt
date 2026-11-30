package com.stieneee.autohotspot.trigger

import android.app.RemoteInput
import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import com.stieneee.autohotspot.core.ActivityEventType
import com.stieneee.autohotspot.core.owingWirelessOffAfterPairing
import com.stieneee.autohotspot.data.ActivityLog
import com.stieneee.autohotspot.data.DataStorePrivilegeStateStore
import com.stieneee.autohotspot.privilege.AdbManager
import com.stieneee.autohotspot.privilege.PairingDiscovery
import com.stieneee.autohotspot.privilege.PairingNotification
import kotlinx.coroutines.runBlocking

/**
 * Receives the direct-reply (RemoteInput) 6-digit code from [PairingNotification] and completes the
 * wireless-debugging pairing.
 *
 * CRITICAL TIMING: this fires the instant the user hits send on the notification reply. At that
 * moment the shade collapses and the system "Pair device with pairing code" dialog is STILL the
 * foreground activity, so it is STILL advertising `_adb-tls-pairing._tcp`. That is the only window
 * in which [PairingDiscovery.discoverPairingEndpoint] can find the endpoint — so we discover and
 * pair right here, off the main thread, within [goAsync]'s window.
 */
class PairingReplyReceiver : BroadcastReceiver() {
    override fun onReceive(context: Context, intent: Intent) {
        val code = RemoteInput.getResultsFromIntent(intent)
            ?.getCharSequence(PairingNotification.RESULT_KEY)
            ?.toString()
            ?.trim()

        if (code.isNullOrBlank()) {
            ActivityLog.log(context, ActivityEventType.PAIRING, "Pairing: no code entered")
            PairingNotification.update(
                context,
                "No code entered — tap Enter code and type the 6 digits.",
            )
            return
        }

        val appContext = context.applicationContext
        val pending = goAsync()
        Thread {
            try {
                runBlocking {
                    ActivityLog.log(appContext, ActivityEventType.PAIRING, "Pairing…")
                    PairingNotification.update(appContext, "Pairing…")

                    // The pair dialog is still foreground right now, so it's advertising and
                    // discovery normally resolves in ~1s; a 10s cap keeps the whole receiver well
                    // inside the broadcast execution window even on the failure path.
                    val ep = PairingDiscovery
                        .discoverPairingEndpoint(appContext, 10_000)
                        .getOrNull()
                    if (ep == null) {
                        ActivityLog.log(appContext, ActivityEventType.PAIRING, "Pairing failed: service not found")
                        PairingNotification.update(
                            appContext,
                            "Couldn't find the pairing service. Make sure the 'Pair device with " +
                                "pairing code' dialog is still open, then tap Enter code again.",
                        )
                        return@runBlocking
                    }

                    val pr = AdbManager.pair(appContext, ep.host, ep.port, code)
                    if (pr.isFailure) {
                        val msg = pr.exceptionOrNull()?.message ?: "unknown error"
                        ActivityLog.log(appContext, ActivityEventType.PAIRING, "Pairing failed: wrong or expired code")
                        PairingNotification.update(
                            appContext,
                            "Pairing failed (wrong or expired code). Reopen the pair dialog and " +
                                "try again: $msg",
                        )
                        return@runBlocking
                    }

                    // Pairing succeeded. Set-up can take minutes (lock wait, dialog wait, adb), far
                    // beyond this broadcast window, so hand it to background work; the worker
                    // updates this notification with the final result.
                    // The owner's Wireless debugging is on for pairing and the app has promised to
                    // switch it off. Record that before handing over, so every later run (crash
                    // recovery, the periodic check, an already-primed set-up) honours it.
                    DataStorePrivilegeStateStore(appContext).update {
                        it.owingWirelessOffAfterPairing(System.currentTimeMillis())
                    }
                    SetupScheduler.recoveryGuard(appContext, SetupScheduler.WIRELESS_RECOVERY).arm()
                    ActivityLog.log(appContext, ActivityEventType.PAIRING, "Paired successfully")
                    PairingNotification.update(appContext, "Paired ✓ — setting up…")
                    SetupScheduler.runAfterPairing(appContext)
                }
            } catch (t: Throwable) {
                // No exception must escape onReceive/goAsync; surface it on the notification.
                PairingNotification.update(appContext, "Pairing error: ${t.message}")
            } finally {
                pending.finish()
            }
        }.start()
    }
}
