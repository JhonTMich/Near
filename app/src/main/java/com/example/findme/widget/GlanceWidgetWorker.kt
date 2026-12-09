package com.example.findme.widget

import android.content.Context
import android.os.Build
import androidx.datastore.preferences.core.edit
import androidx.work.*
import com.example.findme.data.local.dataStore
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.TimeoutCancellationException
import kotlinx.coroutines.withTimeout
import java.util.concurrent.TimeUnit

class GlanceWidgetWorker(private val context: Context, params: WorkerParameters) : CoroutineWorker(context, params) {
    override suspend fun doWork(): Result {
        // Recalculate cached schedules even when the network is unavailable.
        NearWidgets.refreshClock(context)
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
        return Result.success()
    }

    private suspend fun markStale(attemptedAt: Long) {
        context.dataStore.edit {
            val cached = WidgetStore.decode(it[WidgetStore.cacheKey])
            if (cached != null && cached.remoteSyncedAt <= attemptedAt) it[WidgetStore.errorKey] = "offline"
        }
        NearWidgets.refreshClock(context)
    }

    companion object {
        private const val WORK_NAME = "GlanceWidgetUpdateWorker"
        fun enqueuePeriodicUpdate(context: Context) {
            WorkManager.getInstance(context).enqueueUniquePeriodicWork(WORK_NAME, ExistingPeriodicWorkPolicy.UPDATE,
                PeriodicWorkRequestBuilder<GlanceWidgetWorker>(15, TimeUnit.MINUTES).build())
        }
        /**
         * The periodic refresh for a phone without widgets: kept if already scheduled, and its first run waits a
         * full period, since the data was just synced. Running at once would race the publish that scheduled it.
         */
        fun ensurePeriodicUpdate(context: Context) {
            WorkManager.getInstance(context).enqueueUniquePeriodicWork(WORK_NAME, ExistingPeriodicWorkPolicy.KEEP,
                PeriodicWorkRequestBuilder<GlanceWidgetWorker>(15, TimeUnit.MINUTES)
                    .setInitialDelay(15, TimeUnit.MINUTES).build())
        }
        /** [latest] gives manual refreshes and push updates priority over an earlier request. */
        fun enqueueRefresh(context: Context, latest: Boolean = false) {
            val request = OneTimeWorkRequestBuilder<GlanceWidgetWorker>()
            if (latest && Build.VERSION.SDK_INT >= Build.VERSION_CODES.S) {
                request.setExpedited(OutOfQuotaPolicy.RUN_AS_NON_EXPEDITED_WORK_REQUEST)
            }
            WorkManager.getInstance(context).enqueueUniqueWork("WidgetManualRefresh",
                if (latest) ExistingWorkPolicy.REPLACE else ExistingWorkPolicy.KEEP,
                request.build())
        }
    }
}
