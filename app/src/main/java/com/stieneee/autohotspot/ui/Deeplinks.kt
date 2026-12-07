package com.stieneee.autohotspot.ui

import android.content.ActivityNotFoundException
import android.content.Context
import android.content.Intent
import android.net.Uri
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

/**
 * Ask Android to exempt the app from battery optimisation, which also lifts the background
 * network restrictions that block its loopback connections. Falls back to the system's list of
 * battery-optimisation exemptions if the request dialog is missing.
 */
fun openBatteryOptimisationRequest(context: Context) {
    val request = Intent(
        Settings.ACTION_REQUEST_IGNORE_BATTERY_OPTIMIZATIONS,
        Uri.parse("package:" + context.packageName),
    ).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
    try {
        context.startActivity(request)
    } catch (_: ActivityNotFoundException) {
        val list = Intent(Settings.ACTION_IGNORE_BATTERY_OPTIMIZATION_SETTINGS)
            .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
        try {
            context.startActivity(list)
        } catch (_: ActivityNotFoundException) {
            // Nothing sensible to open; the warning stays on the card.
        }
    }
}
