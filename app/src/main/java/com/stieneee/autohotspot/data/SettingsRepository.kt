package com.stieneee.autohotspot.data

import android.content.Context
import androidx.datastore.core.DataStore
import androidx.datastore.preferences.core.*
import androidx.datastore.preferences.preferencesDataStore
import com.stieneee.autohotspot.core.AppSettings
import com.stieneee.autohotspot.core.AutoHotspotState
import com.stieneee.autohotspot.core.TriggerSource
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.map

private val Context.dataStore: DataStore<Preferences> by preferencesDataStore("settings")

interface SettingsRepository {
    val settings: Flow<AppSettings>
    suspend fun current(): AppSettings
    suspend fun update(transform: (AppSettings) -> AppSettings)
}

class DataStoreSettingsRepository(private val context: Context) : SettingsRepository {
    private object Keys {
        val delay = intPreferencesKey("offDelayMinutes")
        val macs = stringSetPreferencesKey("carDeviceMacs")
        val charger = booleanPreferencesKey("chargerTriggerEnabled")
        val ssid = stringPreferencesKey("hotspotSsid")
        val pass = stringPreferencesKey("hotspotPassword")
        val band = stringPreferencesKey("hotspotBand")
        val active = stringSetPreferencesKey("activeTriggers")
        val owned = booleanPreferencesKey("ownedByApp")
    }

    private fun map(p: Preferences): AppSettings = AppSettings(
        offDelayMinutes = p[Keys.delay] ?: 5,
        carDeviceMacs = p[Keys.macs] ?: emptySet(),
        chargerTriggerEnabled = p[Keys.charger] ?: true,
        hotspotSsid = p[Keys.ssid] ?: "",
        hotspotPassword = p[Keys.pass] ?: "",
        hotspotBand = p[Keys.band] ?: "2",
        state = AutoHotspotState(
            activeTriggers = (p[Keys.active] ?: emptySet())
                .mapNotNull { runCatching { TriggerSource.valueOf(it) }.getOrNull() }.toSet(),
            ownedByApp = p[Keys.owned] ?: false,
        ),
    )

    override val settings: Flow<AppSettings> = context.dataStore.data.map(::map)
    override suspend fun current(): AppSettings = map(context.dataStore.data.first())

    override suspend fun update(transform: (AppSettings) -> AppSettings) {
        context.dataStore.edit { prefs ->
            val next = transform(map(prefs))
            prefs[Keys.delay] = next.offDelayMinutes
            prefs[Keys.macs] = next.carDeviceMacs
            prefs[Keys.charger] = next.chargerTriggerEnabled
            prefs[Keys.ssid] = next.hotspotSsid
            prefs[Keys.pass] = next.hotspotPassword
            prefs[Keys.band] = next.hotspotBand
            prefs[Keys.active] = next.state.activeTriggers.map { it.name }.toSet()
            prefs[Keys.owned] = next.state.ownedByApp
        }
    }
}
