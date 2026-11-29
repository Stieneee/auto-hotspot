// PrivilegeState.kt
package com.stieneee.autohotspot.core

/** A refused (or unanswered) authorisation dialog on one network, for back-off. */
data class Refusal(val fingerprint: String, val count: Int, val lastAtMs: Long)

/** Persisted facts about on-demand debugging set-up. Pure data; storage lives elsewhere. */
data class PrivilegeState(
    val primedBootCount: Int? = null,
    val knownNetworks: Set<String> = emptySet(),
    val refusal: Refusal? = null,
    val sessionInProgress: Boolean = false,
    val lastSessionAtMs: Long? = null,
    val lastSeenBootCount: Int? = null,
    /** The app switched Wireless debugging on (or promised to after pairing) and owes the off. */
    val wirelessOffOwed: Boolean = false,
    /** The owner has been told the app could not switch Wireless debugging off for this debt. */
    val wirelessLeftOnNotified: Boolean = false,
    /** A session found the key unauthorised; set-up must re-prove pairing before Ready. */
    val pairingLost: Boolean = false,
    /** Consecutive sessions whose switched-on adbd never opened the port. */
    val portMisses: Int = 0,
    /** Consecutive failed set-up attempts, for back-off. */
    val setupFailures: Int = 0,
    val lastSetupFailureAtMs: Long? = null,
    /** The last set-up line written to the activity log, so repeats are not logged again. */
    val lastLoggedSetupOutcome: String? = null,
)
