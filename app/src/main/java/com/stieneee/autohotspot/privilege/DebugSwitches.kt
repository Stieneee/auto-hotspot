package com.stieneee.autohotspot.privilege

import android.content.Context
import android.content.pm.PackageManager
import android.os.PowerManager
import android.provider.Settings

interface DebugSwitches {
    fun hasPermission(): Boolean
    /** False if the write threw (no WRITE_SECURE_SETTINGS). */
    fun setUsbDebugging(on: Boolean): Boolean
    fun setWirelessDebugging(on: Boolean): Boolean
    fun wirelessDebuggingOn(): Boolean
    fun bootCount(): Int
    /**
     * True when the app is on the battery-optimisation allowlist. Without it Android's background
     * network restrictions block the app's own loopback connections (adb and the helper) whenever
     * it is in the background and outside a temporary exemption.
     */
    fun backgroundAllowed(): Boolean
}

/** Never reads adb_enabled: Android 17 reports 0 for it even when it is 1. */
class SystemDebugSwitches(context: Context) : DebugSwitches {
    private val appContext = context.applicationContext
    private val resolver get() = appContext.contentResolver

    override fun hasPermission(): Boolean =
        appContext.checkSelfPermission(android.Manifest.permission.WRITE_SECURE_SETTINGS) ==
            PackageManager.PERMISSION_GRANTED

    override fun setUsbDebugging(on: Boolean): Boolean = put("adb_enabled", on)

    override fun setWirelessDebugging(on: Boolean): Boolean = put("adb_wifi_enabled", on)

    override fun wirelessDebuggingOn(): Boolean =
        Settings.Global.getInt(resolver, "adb_wifi_enabled", 0) == 1

    override fun bootCount(): Int = Settings.Global.getInt(resolver, Settings.Global.BOOT_COUNT, 0)

    override fun backgroundAllowed(): Boolean =
        appContext.getSystemService(PowerManager::class.java)
            ?.isIgnoringBatteryOptimizations(appContext.packageName) ?: false

    private fun put(name: String, on: Boolean): Boolean = try {
        Settings.Global.putInt(resolver, name, if (on) 1 else 0)
    } catch (_: SecurityException) {
        false
    }
}
