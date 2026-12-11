package com.example.findme.data.local

import android.content.Context
import androidx.work.*
import com.example.findme.data.network.accountId
import com.example.findme.data.repository.AccountRepository
import com.example.findme.widget.GlanceWidgetWorker
import io.github.jan.supabase.auth.status.SessionStatus
import io.github.jan.supabase.postgrest.exception.PostgrestRestException
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.withTimeoutOrNull

internal class ScheduleEditWorker(private val context: Context, params: WorkerParameters) : CoroutineWorker(context, params) {
    override suspend fun doWork(): Result {
        val owner = inputData.getString("owner") ?: return Result.failure()
        val id = inputData.getString("draft") ?: return Result.failure()
        val repository = AccountRepository()
        withTimeoutOrNull(15_000) {
            repository.auth.sessionStatus.first { it !is SessionStatus.Initializing }
        } ?: return Result.retry()
        if (repository.auth.accountId() != owner) return Result.success()
        if (repository.auth.currentUserOrNull()?.id != owner) return Result.retry()
        val draft = ScheduleDraftStore.observe(context, owner).first()
            .firstOrNull { it.id == id && it.sync == DraftSync.Pending } ?: return Result.success()
        val result = try {
            repository.applyPendingScheduleEdit(owner, draft)
            DraftSync.Synced
        } catch (cancelled: CancellationException) {
            throw cancelled
        } catch (error: PostgrestRestException) {
            when (error.code) {
                "FM001", "FM004", "FM009", "23505", "23514", "23P01", "22023" -> DraftSync.Review
                else -> return Result.retry()
            }
        } catch (_: Exception) {
            return Result.retry()
        }
        ScheduleDraftStore.mark(context, owner, draft, result)
        if (result == DraftSync.Synced) GlanceWidgetWorker.enqueueRefresh(context, latest = true)
        return Result.success()
    }

    companion object {
        fun enqueue(context: Context, owner: String, id: String) {
            WorkManager.getInstance(context).enqueueUniqueWork("nearScheduleEdit:$owner:$id", ExistingWorkPolicy.KEEP,
                OneTimeWorkRequestBuilder<ScheduleEditWorker>()
                    .setConstraints(Constraints.Builder().setRequiredNetworkType(NetworkType.CONNECTED).build())
                    .setInputData(workDataOf("owner" to owner, "draft" to id)).build())
        }
    }
}
