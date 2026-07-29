package com.stieneee.autohotspot.privilege

/**
 * Which nudge to show when a trigger could not turn the hotspot on, chosen from WHY arming failed.
 *
 * Pure and Android-free so the mapping is unit-testable; [NotificationFallback] turns the selected
 * prompt into a notification with a matching destination. Sending every failure to tethering
 * settings (the old behaviour) let the real cause — wireless debugging switched off — persist for
 * hours across many trips, because the user fixed the symptom by hand each time.
 */
enum class FallbackPrompt(val title: String, val text: String) {
    /** Daemon answered but the toggle failed: only the manual hotspot switch helps. */
    ENABLE_HOTSPOT(
        title = "Tap to enable hotspot",
        text = "Auto-Hotspot could not toggle automatically",
    ),

    /** adbd unreachable — wireless debugging is off (Android clears it on reboot). */
    WIRELESS_DEBUGGING(
        title = "Turn Wireless debugging back on",
        text = "Auto-Hotspot lost its connection and can't switch the hotspot until it's re-enabled",
    ),

    /** Pairing was never done or the auth key was revoked; the user must re-pair. */
    PAIRING(
        title = "Re-pair Auto-Hotspot",
        text = "Wireless debugging needs a new pairing code before the hotspot can be switched",
    );

    companion object {
        /**
         * [armState] is the outcome of the re-arm attempt, or null when no re-arm was attempted
         * (the daemon answered, so the failure was not a reachability problem).
         */
        fun forArmState(armState: ArmState?): FallbackPrompt = when (armState) {
            ArmState.NeedsWirelessDebugging -> WIRELESS_DEBUGGING
            ArmState.NeedsPairing -> PAIRING
            ArmState.Armed, is ArmState.Failed, null -> ENABLE_HOTSPOT
        }
    }
}
