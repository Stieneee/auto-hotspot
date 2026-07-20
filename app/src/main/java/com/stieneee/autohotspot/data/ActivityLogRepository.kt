package com.stieneee.autohotspot.data

import android.content.Context
import androidx.datastore.core.DataStore
import androidx.datastore.preferences.core.Preferences
import androidx.datastore.preferences.core.edit
import androidx.datastore.preferences.core.stringPreferencesKey
import androidx.datastore.preferences.preferencesDataStore
import com.stieneee.autohotspot.core.ActivityEvent
import com.stieneee.autohotspot.core.ActivityEventType
import com.stieneee.autohotspot.core.ActivityLogCodec
import com.stieneee.autohotspot.core.ActivityLogReducer
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.launch

// A DEDICATED DataStore file (separate from "settings") so the append-heavy log never contends with
// or bloats the settings store, and clearing the log can't touch user configuration.
private val Context.activityLogDataStore: DataStore<Preferences> by preferencesDataStore("activity_log")

interface ActivityLogRepository {
    /** Decoded events as stored: chronological, oldest first. */
    val events: Flow<List<ActivityEvent>>
    suspend fun log(type: ActivityEventType, message: String)
    suspend fun clear()
}

/**
 * Stores the whole log as ONE string preference ([ActivityLogCodec.encodeAll]). Wall-clock time is
 * captured here (via [System.currentTimeMillis]) so the reducer/codec stay pure and JVM-testable.
 */
class DataStoreActivityLogRepository(context: Context) : ActivityLogRepository {
    private val appContext = context.applicationContext
    private val key = stringPreferencesKey("events")

    override val events: Flow<List<ActivityEvent>> =
        appContext.activityLogDataStore.data.map { ActivityLogCodec.decodeAll(it[key] ?: "") }

    override suspend fun log(type: ActivityEventType, message: String) {
        appContext.activityLogDataStore.edit { prefs ->
            val existing = ActivityLogCodec.decodeAll(prefs[key] ?: "")
            val next = ActivityLogReducer.append(
                existing,
                ActivityEvent(System.currentTimeMillis(), type, message),
            )
            prefs[key] = ActivityLogCodec.encodeAll(next)
        }
    }

    override suspend fun clear() {
        appContext.activityLogDataStore.edit { it[key] = "" }
    }
}

/**
 * Process-wide accessor so components without DI (broadcast receivers, coordinators) can record
 * events with minimal churn. Logging is best-effort: [log] is fire-and-forget on a background IO
 * scope and swallows all failures — recording an event must NEVER crash or block the operation path.
 */
object ActivityLog {
    @Volatile private var instance: ActivityLogRepository? = null
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)

    fun get(context: Context): ActivityLogRepository =
        instance ?: synchronized(this) {
            instance ?: DataStoreActivityLogRepository(context.applicationContext).also { instance = it }
        }

    /** Fire-and-forget logging for non-suspend call sites; failures are swallowed. */
    fun log(context: Context, type: ActivityEventType, message: String) {
        val repo = get(context)
        scope.launch {
            runCatching { repo.log(type, message) }
        }
    }
}
