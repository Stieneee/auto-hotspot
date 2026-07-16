package com.stieneee.autohotspot.core

import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class TriggerClassifiersTest {
    private val WIRELESS = 4  // BatteryManager.BATTERY_PLUGGED_WIRELESS
    private val AC = 1
    private val USB = 2

    @Test fun wirelessPlugIsWirelessCharge() { assertTrue(isWirelessCharge(WIRELESS)) }
    @Test fun acPlugIsNotWirelessCharge() { assertFalse(isWirelessCharge(AC)) }
    @Test fun usbPlugIsNotWirelessCharge() { assertFalse(isWirelessCharge(USB)) }
    @Test fun unpluggedIsNotWirelessCharge() { assertFalse(isWirelessCharge(0)) }

    @Test fun selectedMacMatchesCaseInsensitively() {
        assertTrue(matchesCarDevice("AA:BB:CC:DD:EE:FF", setOf("aa:bb:cc:dd:ee:ff")))
    }
    @Test fun unselectedMacDoesNotMatch() {
        assertFalse(matchesCarDevice("11:22:33:44:55:66", setOf("aa:bb:cc:dd:ee:ff")))
    }
    @Test fun nullMacDoesNotMatch() {
        assertFalse(matchesCarDevice(null, setOf("aa:bb:cc:dd:ee:ff")))
    }
}
