package com.example.findme.widget

import android.content.Context
import androidx.datastore.preferences.core.edit
import androidx.datastore.preferences.core.longPreferencesKey
import androidx.glance.appwidget.updateAll
import androidx.work.*
import com.example.findme.data.local.dataStore
import com.example.findme.data.repository.StatusRepository
import com.example.findme.domain.model.nextOccurrence
import com.example.findme.domain.model.occurrencesOn
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.TimeoutCancellationException
import kotlinx.coroutines.withTimeout
import java.time.Duration
import java.time.Instant
import java.time.ZoneId
import java.time.ZonedDateTime
import java.util.concurrent.TimeUnit

class GlanceWidgetWorker(private val context: Context, params: WorkerParameters) : CoroutineWorker(context, params) {
    override suspend fun doWork(): Result {
        // Recalculate cached schedules even when the network is unavailable.
        context.dataStore.edit { it[longPreferencesKey("widget_clock")] = System.currentTimeMillis() }
        NearWidgets.updateAll(context)
        // A failed fetch only marks the widget as stale. Retrying with backoff while offline would
        // wake the device repeatedly; the periodic run tries again in 15 minutes anyway.
        val attemptedAt = System.currentTimeMillis()
        try {
            withTimeout(20_000) { WidgetStore.refresh(context) }
        } catch (_: TimeoutCancellationException) {
            markStale(attemptedAt)
        } catch (cancelled: CancellationException) { throw cancelled }
        catch (_: Exception) {
            markStale(attemptedAt)
        }
        enqueueBoundaryUpdate(context)
        return Result.success()
    }

    private suspend fun markStale(attemptedAt: Long) {
        context.dataStore.edit {
            val cached = WidgetStore.decode(it[WidgetStore.cacheKey])
            if (cached != null && cached.remoteSyncedAt <= attemptedAt) it[WidgetStore.errorKey] = "offline"
        }
        context.dataStore.edit { it[longPreferencesKey("widget_clock")] = System.currentTimeMillis() }
        NearWidgets.updateAll(context)
    }

    companion object {
        private const val WORK_NAME = "GlanceWidgetUpdateWorker"
        fun enqueuePeriodicUpdate(context: Context) {
            WorkManager.getInstance(context).enqueueUniquePeriodicWork(WORK_NAME, ExistingPeriodicWorkPolicy.UPDATE,
                PeriodicWorkRequestBuilder<GlanceWidgetWorker>(15, TimeUnit.MINUTES).build())
        }
        /** [latest] replaces a refresh already running, so a change announced by a push is never skipped. */
        /**
         * The periodic refresh for a phone without widgets: kept if already scheduled, and its first run waits a
         * full period, since the data was just synced. Running at once would race the publish that scheduled it.
         */
        fun ensurePeriodicUpdate(context: Context) {
            WorkManager.getInstance(context).enqueueUniquePeriodicWork(WORK_NAME, ExistingPeriodicWorkPolicy.KEEP,
                PeriodicWorkRequestBuilder<GlanceWidgetWorker>(15, TimeUnit.MINUTES)
                    .setInitialDelay(15, TimeUnit.MINUTES).build())
        }
        fun enqueueRefresh(context: Context, latest: Boolean = false) {
            WorkManager.getInstance(context).enqueueUniqueWork("WidgetManualRefresh",
                if (latest) ExistingWorkPolicy.REPLACE else ExistingWorkPolicy.KEEP,
                OneTimeWorkRequestBuilder<GlanceWidgetWorker>().build())
        }
        suspend fun enqueueBoundaryUpdate(context: Context, fromBoundary: Boolean = false) {
            val work = WorkManager.getInstance(context)
            if (!NearWidgets.anyPlaced(context)) return
            val data = WidgetStore.data(context) ?: return
            val instant = Instant.now()
            val boundaries = data.profiles.flatMap { person ->
                val now = ZonedDateTime.now(runCatching { ZoneId.of(person.timezone) }.getOrDefault(ZoneId.systemDefault()))
                val schedules = data.schedules.filter { it.userId == person.id }
                val starts = schedules.mapNotNull { it.nextOccurrence(now)?.window?.start?.toInstant() }
                val ends = schedules.occurrencesOn(now.toLocalDate(), now.zone)
                    .filter { !it.window.start.isAfter(now) && it.window.end.isAfter(now) }
                    .map { it.window.end.toInstant() }
                starts + ends
            } + data.statuses.filter { it.isActive }.mapNotNull { StatusRepository.parseIsoToInstant(it.expiresAt) }
            val next = boundaries.filter { it.isAfter(instant) }.minOrNull()
            if (next == null) { work.cancelUniqueWork("WidgetStatusBoundary"); return }
            WorkManager.getInstance(context).enqueueUniqueWork("WidgetStatusBoundary", if (fromBoundary) ExistingWorkPolicy.APPEND_OR_REPLACE else ExistingWorkPolicy.REPLACE,
                OneTimeWorkRequestBuilder<WidgetBoundaryWorker>()
                    .setInitialDelay(Duration.between(instant, next).toMillis().coerceAtLeast(1000), TimeUnit.MILLISECONDS).build())
        }
    }
}

class WidgetBoundaryWorker(private val context: Context, params: WorkerParameters) : CoroutineWorker(context, params) {
    override suspend fun doWork(): Result {
        context.dataStore.edit { it[longPreferencesKey("widget_clock")] = System.currentTimeMillis() }
        NearWidgets.updateAll(context)
        GlanceWidgetWorker.enqueueBoundaryUpdate(context, fromBoundary = true)
        return Result.success()
    }
}
