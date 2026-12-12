package com.stieneee.autohotspot.data

import android.content.Context
import androidx.datastore.core.DataStore
import androidx.datastore.preferences.core.*
import androidx.datastore.preferences.preferencesDataStore
import com.stieneee.autohotspot.core.PrivilegeState
import com.stieneee.autohotspot.core.Refusal
import kotlinx.coroutines.flow.first

private val Context.privilegeDataStore: DataStore<Preferences> by preferencesDataStore("privilege_state")

interface PrivilegeStateStore {
    suspend fun current(): PrivilegeState
    suspend fun update(transform: (PrivilegeState) -> PrivilegeState)
}

class DataStorePrivilegeStateStore(context: Context) : PrivilegeStateStore {
    private val store = context.applicationContext.privilegeDataStore

    private object Keys {
        val primed = intPreferencesKey("primedBootCount")
        val networks = stringSetPreferencesKey("knownNetworks")
        val refusalFp = stringPreferencesKey("refusalFingerprint")
        val refusalCount = intPreferencesKey("refusalCount")
        val refusalAt = longPreferencesKey("refusalLastAtMs")
        val inProgress = booleanPreferencesKey("sessionInProgress")
        val lastSession = longPreferencesKey("lastSessionAtMs")
        val lastBoot = intPreferencesKey("lastSeenBootCount")
        val wirelessOwed = booleanPreferencesKey("wirelessOffOwed")
        val wirelessOwedSince = longPreferencesKey("wirelessOffOwedSinceMs")
        val wirelessNotified = booleanPreferencesKey("wirelessLeftOnNotified")
        val pairingLost = booleanPreferencesKey("pairingLost")
        val portMisses = intPreferencesKey("portMisses")
        val setupFailures = intPreferencesKey("setupFailures")
        val lastFailure = longPreferencesKey("lastSetupFailureAtMs")
        val lastLogged = stringPreferencesKey("lastLoggedSetupOutcome")
        val offRetries = intPreferencesKey("offRetries")
        val lastOffFailure = stringPreferencesKey("lastOffFailure")
    }

    private fun map(p: Preferences): PrivilegeState = PrivilegeState(
        primedBootCount = p[Keys.primed],
        knownNetworks = p[Keys.networks] ?: emptySet(),
        refusal = p[Keys.refusalFp]?.let {
            Refusal(it, p[Keys.refusalCount] ?: 0, p[Keys.refusalAt] ?: 0L)
        },
        sessionInProgress = p[Keys.inProgress] ?: false,
        lastSessionAtMs = p[Keys.lastSession],
        lastSeenBootCount = p[Keys.lastBoot],
        // Absent keys (existing installs) read as the safe defaults: nothing owed, nothing lost.
        wirelessOffOwed = p[Keys.wirelessOwed] ?: false,
        wirelessOffOwedSinceMs = p[Keys.wirelessOwedSince],
        wirelessLeftOnNotified = p[Keys.wirelessNotified] ?: false,
        pairingLost = p[Keys.pairingLost] ?: false,
        portMisses = p[Keys.portMisses] ?: 0,
        setupFailures = p[Keys.setupFailures] ?: 0,
        lastSetupFailureAtMs = p[Keys.lastFailure],
        lastLoggedSetupOutcome = p[Keys.lastLogged],
        offRetries = p[Keys.offRetries] ?: 0,
        lastOffFailure = p[Keys.lastOffFailure],
    )

    private fun <T> MutablePreferences.put(key: Preferences.Key<T>, value: T?) {
        if (value == null) remove(key) else this[key] = value
    }

    override suspend fun current(): PrivilegeState = map(store.data.first())

    override suspend fun update(transform: (PrivilegeState) -> PrivilegeState) {
        store.edit { prefs ->
            val next = transform(map(prefs))
            prefs.put(Keys.primed, next.primedBootCount)
            prefs[Keys.networks] = next.knownNetworks
            prefs.put(Keys.refusalFp, next.refusal?.fingerprint)
            prefs.put(Keys.refusalCount, next.refusal?.count)
            prefs.put(Keys.refusalAt, next.refusal?.lastAtMs)
            prefs[Keys.inProgress] = next.sessionInProgress
            prefs.put(Keys.lastSession, next.lastSessionAtMs)
            prefs.put(Keys.lastBoot, next.lastSeenBootCount)
            prefs[Keys.wirelessOwed] = next.wirelessOffOwed
            prefs.put(Keys.wirelessOwedSince, next.wirelessOffOwedSinceMs)
            prefs[Keys.wirelessNotified] = next.wirelessLeftOnNotified
            prefs[Keys.pairingLost] = next.pairingLost
            prefs[Keys.portMisses] = next.portMisses
            prefs[Keys.setupFailures] = next.setupFailures
            prefs.put(Keys.lastFailure, next.lastSetupFailureAtMs)
            prefs.put(Keys.lastLogged, next.lastLoggedSetupOutcome)
            prefs[Keys.offRetries] = next.offRetries
            prefs.put(Keys.lastOffFailure, next.lastOffFailure)
        }
    }
}
