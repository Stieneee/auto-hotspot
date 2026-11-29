package com.stieneee.autohotspot.privilege

/**
 * Which nudge to show when a trigger could not turn the hotspot on, chosen from WHY the session failed.
 *
 * Pure and Android-free so the mapping is unit-testable; [NotificationFallback] turns the selected
 * prompt into a notification with a matching destination. Sending every failure to tethering
 * settings (the old behaviour) let the real cause — wireless debugging switched off — persist for
 * hours across many trips, because the user fixed the symptom by hand each time.
 */
enum class FallbackPrompt(val title: String, val text: String) {
    /** The session ran but the toggle failed: only the manual hotspot switch helps. */
    ENABLE_HOTSPOT(
        title = "Tap to enable hotspot",
        text = "Auto-Hotspot could not toggle automatically",
    ),

    /** The phone restarted, so the helper is not primed until it is on home Wi-Fi again. */
    RESTARTED(
        title = "Auto-Hotspot is waiting for home Wi-Fi",
        text = "Your phone restarted. Auto-Hotspot will be ready again on your home Wi-Fi. " +
            "Tap to switch the hotspot on yourself for now.",
    ),

    /** Pairing was never done or the auth key was revoked; the user must re-pair. */
    PAIRING(
        title = "Re-pair Auto-Hotspot",
        text = "Auto-Hotspot needs pairing again before the hotspot can be switched",
    ),

    /** Wireless debugging is owed off but the app's write was refused; the owner must do it. */
    WIRELESS_LEFT_ON(
        title = "Turn Wireless debugging off",
        text = "Auto-Hotspot could not switch it off itself. Tap to open Developer options.",
    );

    companion object {
        /** Null when the session succeeded and nothing needs to be shown. */
        fun forResult(r: SessionResult<*>): FallbackPrompt? = when (r) {
            is SessionResult.Done -> null
            SessionResult.NotPrimed -> RESTARTED
            SessionResult.NeedsPairing -> PAIRING
            is SessionResult.Failed -> ENABLE_HOTSPOT
        }
    }
}
