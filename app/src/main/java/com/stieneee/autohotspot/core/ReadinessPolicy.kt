// ReadinessPolicy.kt
package com.stieneee.autohotspot.core

import java.security.MessageDigest

object ReadinessPolicy {
    const val KEY_REFRESH_AFTER_MS = 3L * 24 * 60 * 60 * 1000

    /** Primed means set up since the last boot. */
    fun isPrimed(state: PrivilegeState, bootCount: Int): Boolean =
        state.primedBootCount == bootCount

    /** False for a re-delivered boot broadcast within the same boot. */
    fun isRealBoot(state: PrivilegeState, bootCount: Int): Boolean =
        state.lastSeenBootCount != bootCount

    fun keyNeedsRefresh(state: PrivilegeState, nowMs: Long): Boolean {
        val last = state.lastSessionAtMs ?: return false
        return nowMs - last >= KEY_REFRESH_AFTER_MS
    }

    /** Hashed network identity so raw addresses are never stored; null without a gateway. */
    fun fingerprint(gateway: String?, prefixLength: Int?, dnsServers: List<String>): String? {
        if (gateway == null) return null
        val text = "$gateway/$prefixLength|" + dnsServers.sorted().joinToString(",")
        return MessageDigest.getInstance("SHA-256").digest(text.toByteArray())
            .joinToString("") { "%02x".format(it) }
    }
}
