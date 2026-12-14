package com.example.findme.util

import androidx.core.content.edit
import android.content.Context
import kotlinx.serialization.Serializable
import kotlinx.serialization.json.Json

/** A bounded local log. Do not retain the contents of private messages. */
object NoticeHistory {
    @Serializable
    data class Entry(val id: Int, val title: String, val body: String, val at: Long)

    private fun store(context: Context) = context.getSharedPreferences("recent_notices", Context.MODE_PRIVATE)

    fun recent(context: Context, owner: String): List<Entry> {
        val raw = store(context).getString(owner, null) ?: return emptyList()
        return runCatching { Json.decodeFromString<List<Entry>>(raw) }.getOrDefault(emptyList())
            .filter { it.at >= System.currentTimeMillis() - 86_400_000L }
    }

    @Synchronized
    fun record(context: Context, owner: String, id: Int, title: String, body: String, status: Boolean = false): Boolean {
        val now = System.currentTimeMillis()
        val old = recent(context, owner)
        val repeated = status && old.any { it.id == id && now - it.at in 0..60_000 }
        val keep = if (repeated) old.filterNot { it.id == id && now - it.at in 0..60_000 } else old
        val items = listOf(Entry(id, title, body, now)) + keep.take(49)
        store(context).edit { putString(owner, Json.encodeToString(items)) }
        return repeated
    }

    fun clear(context: Context) = store(context).edit { clear() }
}
