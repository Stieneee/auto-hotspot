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
)
