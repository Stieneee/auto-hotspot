package com.stieneee.autohotspot.core

const val BATTERY_PLUGGED_WIRELESS = 4

fun isWirelessCharge(pluggedExtra: Int): Boolean =
    pluggedExtra and BATTERY_PLUGGED_WIRELESS == BATTERY_PLUGGED_WIRELESS &&
        pluggedExtra != 0

fun matchesCarDevice(deviceMac: String?, selectedMacs: Set<String>): Boolean {
    if (deviceMac == null) return false
    val lower = selectedMacs.map { it.lowercase() }.toSet()
    return deviceMac.lowercase() in lower
}
