package com.example.findme.util

import android.content.Context
import androidx.datastore.preferences.core.edit
import androidx.datastore.preferences.core.stringPreferencesKey
import androidx.work.Constraints
import androidx.work.CoroutineWorker
import androidx.work.ExistingPeriodicWorkPolicy
import androidx.work.NetworkType
import androidx.work.PeriodicWorkRequestBuilder
import androidx.work.WorkManager
import androidx.work.WorkerParameters
import com.example.findme.BuildConfig
import com.example.findme.data.local.dataStore
import com.example.findme.data.repository.AppRelease
import com.example.findme.data.repository.AppUpdateRepository
import com.example.findme.data.repository.ReleaseVersion
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.flow.first
import java.util.concurrent.TimeUnit

/**
 * Looks for a new version of Near on GitHub a few times a day, also with Near closed, and notifies it once
 * per version. Tapping the notification opens Near, which shows the update dialog.
 */
class UpdateCheckWorker(context: Context, params: WorkerParameters) : CoroutineWorker(context, params) {
    override suspend fun doWork(): Result {
        val release = try {
            AppUpdateRepository().latest(BuildConfig.VERSION_NAME)
        } catch (cancelled: CancellationException) { throw cancelled }
        // Offline, rate limited or a release without a valid APK: the next periodic run tries again.
        catch (_: Exception) { return Result.success() }
        val notified = applicationContext.dataStore.data.first()[NOTIFIED_KEY]
        if (!UpdateNotice.shouldNotify(release, notified)) return Result.success()
        release ?: return Result.success()
        val (title, text) = UpdateNotice.text(release)
        NotificationHelper.show(applicationContext, NotificationHelper.Channel.Updates, NOTIFICATION_ID, title, text)
        applicationContext.dataStore.edit { it[NOTIFIED_KEY] = release.version }
        return Result.success()
    }

    companion object {
        private const val NAME = "NearUpdateCheck"
        private val NOTIFIED_KEY = stringPreferencesKey("update_notified_version")
        private val NOTIFICATION_ID = "near:update".hashCode()

        fun schedule(context: Context) {
            WorkManager.getInstance(context).enqueueUniquePeriodicWork(NAME, ExistingPeriodicWorkPolicy.KEEP,
                PeriodicWorkRequestBuilder<UpdateCheckWorker>(6, TimeUnit.HOURS)
                    .setConstraints(Constraints.Builder().setRequiredNetworkType(NetworkType.CONNECTED).build())
                    .build())
        }
    }
}

object UpdateNotice {
    /** Only a newer release than the installed one, and only once for each version. */
    fun shouldNotify(release: AppRelease?, notifiedVersion: String?): Boolean =
        release != null && (notifiedVersion == null || !ReleaseVersion.equivalent(release.version, notifiedVersion))

    /** «Near 1.10 está disponible» and the first line of its notes, or how to install it. */
    fun text(release: AppRelease): Pair<String, String> {
        val version = release.version.trim().removePrefix("v").removePrefix("V")
        val summary = release.notes.lineSequence().map { it.trim().trimStart('-', '*', '•', ' ') }
            .firstOrNull { it.isNotEmpty() }
        return "Near $version está disponible" to (summary ?: "Toca para descargarla e instalarla.")
    }
}
