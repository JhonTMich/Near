package com.example.findme.data.local

import android.content.Context
import androidx.datastore.preferences.core.edit
import androidx.datastore.preferences.core.stringPreferencesKey
import com.example.findme.data.model.ScheduleDto
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.map
import kotlinx.serialization.Serializable
import kotlinx.serialization.json.Json

@Serializable
enum class DraftSync { Draft, Pending, Synced, Review }

@Serializable
data class ScheduleDraft(
    val id: String,
    val editingId: String?,
    val activities: List<ScheduleDto>,
    val sync: DraftSync = DraftSync.Draft,
    val baseline: Map<String, ScheduleDto> = emptyMap()
)

internal object ScheduleDraftStore {
    private fun key(owner: String) = stringPreferencesKey("schedule_drafts_$owner")
    private fun decode(raw: String?) = raw?.let {
        runCatching { Json.decodeFromString<List<ScheduleDraft>>(it) }.getOrNull()
    }.orEmpty().filter { it.activities.isNotEmpty() }

    fun observe(context: Context, owner: String) =
        context.dataStore.data.map { decode(it[key(owner)]) }.distinctUntilChanged()

    suspend fun save(context: Context, owner: String, draft: ScheduleDraft) {
        require(draft.activities.isNotEmpty())
        context.dataStore.edit { prefs ->
            val setting = key(owner)
            val drafts = decode(prefs[setting]).filterNot { it.id == draft.id }
            prefs[setting] = Json.encodeToString(listOf(draft) + drafts)
        }
    }

    suspend fun mark(context: Context, owner: String, original: ScheduleDraft, status: DraftSync) {
        context.dataStore.edit { prefs ->
            val setting = key(owner)
            val drafts = decode(prefs[setting])
            if (original in drafts) prefs[setting] = Json.encodeToString(drafts.map {
                if (it == original) it.copy(sync = status, baseline = emptyMap()) else it
            }.let { rows ->
                rows.filter { it.sync != DraftSync.Synced } + rows.filter { it.sync == DraftSync.Synced }.take(5)
            })
        }
    }

    suspend fun remove(context: Context, owner: String, id: String) {
        context.dataStore.edit { prefs ->
            val setting = key(owner)
            val drafts = decode(prefs[setting]).filterNot { it.id == id }
            if (drafts.isEmpty()) prefs.remove(setting) else prefs[setting] = Json.encodeToString(drafts)
        }
    }

    suspend fun clear(context: Context, owner: String) {
        context.dataStore.edit { it.remove(key(owner)) }
    }
}
