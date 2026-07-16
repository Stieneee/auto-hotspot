package com.stieneee.autohotspot.ui

import android.content.ActivityNotFoundException
import android.content.Context
import android.content.Intent
import android.provider.Settings

/**
 * Jump the user to Developer options, where "Wireless debugging" (and its "Pair device with
 * pairing code" dialog) lives. There is no stable public action for the Wireless-debugging
 * sub-screen, so Developer options is the reliable target. Falls back to the top-level Settings
 * screen if the OEM doesn't expose the development-settings action.
 */
fun openDeveloperOptions(context: Context) {
    val dev = Intent(Settings.ACTION_APPLICATION_DEVELOPMENT_SETTINGS)
        .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
    try {
        context.startActivity(dev)
    } catch (_: ActivityNotFoundException) {
        val settings = Intent(Settings.ACTION_SETTINGS)
            .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
        try {
            context.startActivity(settings)
        } catch (_: ActivityNotFoundException) {
            // Nothing sensible to open; the on-screen guidance still tells the user where to go.
        }
    }
}
