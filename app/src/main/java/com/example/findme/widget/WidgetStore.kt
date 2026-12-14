package com.example.findme.widget

import android.content.Context
import androidx.datastore.preferences.core.edit
import androidx.datastore.preferences.core.stringPreferencesKey
import com.example.findme.data.local.dataStore
import com.example.findme.data.model.AccountProfile
import com.example.findme.data.model.ScheduleDto
import com.example.findme.data.model.StatusOverrideDto
import com.example.findme.data.repository.AccountRepository
import com.example.findme.domain.model.withPauses
import kotlinx.coroutines.async
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.flow.first
import kotlinx.serialization.Serializable
import kotlinx.serialization.json.Json
import java.time.Instant
import java.time.ZoneId
import java.time.format.DateTimeFormatter

@Serializable
data class WidgetData(
    val owner: String,
    val profiles: List<AccountProfile>,
    val schedules: List<ScheduleDto>,
    val statuses: List<StatusOverrideDto>,
    val syncedAt: Long = 0L,
    val remoteSyncedAt: Long = 0L
)

object WidgetStore {
    val cacheKey = stringPreferencesKey("status_widget_cache")
    val errorKey = stringPreferencesKey("status_widget_sync_error")
    fun selectionKey(id: Int) = stringPreferencesKey("status_widget_person_$id")
    private val json = Json { ignoreUnknownKeys = true; encodeDefaults = true }
    fun decode(value: String?): WidgetData? = value?.let { runCatching { json.decodeFromString<WidgetData>(it) }.getOrNull() }

    suspend fun publish(context: Context, owner: String, profiles: List<AccountProfile>, schedules: List<ScheduleDto>,
                        statuses: List<StatusOverrideDto>, requestedAt: Long = Long.MAX_VALUE,
                        remoteSync: Boolean = true, canPublish: () -> Boolean = { true }) {
        context.dataStore.edit {
            if (!canPublish()) return@edit
            val cached = decode(it[cacheKey])
            if (cached?.owner == owner && cached.syncedAt > requestedAt) return@edit
            val now = System.currentTimeMillis()
            val previousRemoteSync = cached?.takeIf { snapshot -> snapshot.owner == owner }?.remoteSyncedAt ?: 0L
            val data = WidgetData(owner, profiles, schedules, statuses, now, if (remoteSync) now else previousRemoteSync)
            it[cacheKey] = json.encodeToString(WidgetData.serializer(), data)
            if (remoteSync) it.remove(errorKey)
        }
        NearWidgets.refreshClock(context)
        // Reminders, attendance and the late warning read this cache, also without a widget: keep it fresh
        // in the background instead of only when Near is opened.
        GlanceWidgetWorker.ensurePeriodicUpdate(context)
        // The reminder before your next activity follows the schedule saved here.
        com.example.findme.reminders.ActivityReminders.reschedule(context)
        // And the warning when you have not reached an activity that already started.
        runCatching { com.example.findme.reminders.LateReminder.schedule(context) }
        // So does the next attendance check; it only reads this cache.
        runCatching { com.example.findme.attendance.AttendanceTracker.check(context) }
    }

    suspend fun clear(context: Context) {
        com.example.findme.util.NoticeHistory.clear(context)
        context.dataStore.edit { it.remove(cacheKey); it.remove(errorKey) }
        WidgetBoundaryAlarm.reschedule(context)
        com.example.findme.reminders.ActivityReminders.cancel(context)
        com.example.findme.reminders.ActivityReminders.cancelTest(context)
        com.example.findme.reminders.ReminderAlarm.cancel(context)
        com.example.findme.reminders.LateReminder.cancel(context)
        com.example.findme.attendance.AttendanceCheckWorker.cancel(context)
        NearWidgets.updateAll(context)
    }

    suspend fun refresh(context: Context) = coroutineScope {
        val requestedAt = System.currentTimeMillis()
        val repo = AccountRepository()
        repo.auth.awaitInitialization()
        // Only a real sign-out clears the cache. A token that could not be renewed yet (no network after
        // waking up) keeps the session: wiping here also cancelled every reminder until Near was opened.
        if (repo.auth.sessionStatus.value is io.github.jan.supabase.auth.status.SessionStatus.NotAuthenticated) {
            clear(context); return@coroutineScope
        }
        val owner = repo.auth.currentUserOrNull()?.id ?: error("La sesión aún no se renovó")
        val profiles = async { repo.profiles() }
        val schedules = async { repo.accessibleSchedules() }
        val statuses = async { repo.accessibleStatuses() }
        val pauses = async { repo.pauses() }
        val people = profiles.await()
        val activities = schedules.await().withPauses(pauses.await())
        val overrides = statuses.await()
        // A request started before logout must never restore the previous account's data.
        if (repo.auth.currentUserOrNull()?.id == owner) publish(context, owner, people, activities, overrides, requestedAt) { repo.auth.currentUserOrNull()?.id == owner }
    }

    internal fun freshnessLabel(syncedAt: Long, failed: Boolean, now: Instant, zone: ZoneId): String =
        syncTime(syncedAt, failed, now, zone)?.let { "Actualizado $it" } ?: "Sin actualizar"

    internal fun syncTime(syncedAt: Long, failed: Boolean, now: Instant, zone: ZoneId): String? {
        if (failed || syncedAt <= 0) return null
        val lastSync = Instant.ofEpochMilli(syncedAt).atZone(zone)
        val pattern = if (lastSync.toLocalDate() == now.atZone(zone).toLocalDate()) "HH:mm" else "dd/MM HH:mm"
        return lastSync.format(DateTimeFormatter.ofPattern(pattern))
    }

    suspend fun select(context: Context, id: Int, owner: String, person: String) {
        context.dataStore.edit { it[selectionKey(id)] = "$owner|$person" }
        NearWidgets.updateAll(context)
    }

    suspend fun data(context: Context) = decode(context.dataStore.data.first()[cacheKey])
}
