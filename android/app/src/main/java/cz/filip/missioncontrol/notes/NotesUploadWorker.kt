package cz.filip.missioncontrol.notes

import android.content.Context
import androidx.work.BackoffPolicy
import androidx.work.Constraints
import androidx.work.CoroutineWorker
import androidx.work.ExistingWorkPolicy
import androidx.work.NetworkType
import androidx.work.OneTimeWorkRequestBuilder
import androidx.work.WorkManager
import androidx.work.WorkerParameters
import cz.filip.missioncontrol.data.Store
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import java.io.File
import java.util.concurrent.TimeUnit

class NotesUploadWorker(
    appContext: Context,
    params: WorkerParameters,
) : CoroutineWorker(appContext, params) {

    override suspend fun doWork(): Result = withContext(Dispatchers.IO) {
        val ctx = applicationContext
        val store = NotesQueue.store(ctx)
        val base = Store.notesBaseUrl(ctx).trimEnd('/')
        // mc-desk accepts the app's mc-pi key for uploads only (Filip's choice 2026-12-10); a separate notes key wins if set.
        val token = Store.notesToken(ctx) ?: Store.token(ctx)
        // Not set up yet: keep everything queued, send nothing (never to a default host).
        if (base.isBlank() || token == null) return@withContext Result.success()
        val url = "$base/api/notes/upload"
        val needRetry = processPendingQueue(store, MAX_AUTO_ATTEMPTS) { item ->
            NotesUploader.uploadMultipart(
                urlString = url,
                token = token,
                file = File(item.filePath),
                fileName = item.fileName,
                mimeType = item.mimeType,
                recordedAt = item.recordedAt,
                subject = item.subject,
                transcribeMode = item.transcribeMode,
            )
        }
        if (needRetry) Result.retry() else Result.success()
    }

    companion object {
        const val WORK_NAME = "mc_notes_upload"
        const val MAX_AUTO_ATTEMPTS = 5

        fun schedule(c: Context) {
            val req = OneTimeWorkRequestBuilder<NotesUploadWorker>()
                .setConstraints(
                    Constraints.Builder()
                        .setRequiredNetworkType(NetworkType.CONNECTED)
                        .build()
                )
                .setBackoffCriteria(BackoffPolicy.EXPONENTIAL, 15, TimeUnit.SECONDS)
                .build()
            WorkManager.getInstance(c.applicationContext)
                .enqueueUniqueWork(WORK_NAME, ExistingWorkPolicy.APPEND_OR_REPLACE, req)
        }

        /**
         * Processes all currently queued items in [store] using [uploader].
         * Returns true if any item had a transient failure and should be retried with backoff.
         */
        fun processPendingQueue(
            store: NotesQueueStore,
            maxAttempts: Int = MAX_AUTO_ATTEMPTS,
            uploader: (NoteUploadItem) -> UploadResult,
        ): Boolean {
            var needRetry = false
            for (id in store.pendingIds()) {
                val item = store.get(id) ?: continue
                if (item.state != UploadState.QUEUED) continue
                store.markUploading(id)
                val res = try {
                    uploader(item)
                } catch (e: Exception) {
                    UploadResult(0, "", isSuccess = false, isPermanentError = false, errorMessage = e.message ?: "Upload error")
                }
                when {
                    res.isSuccess -> store.markSent(id, deleteFile = true)
                    res.isPermanentError -> store.markFailed(id, res.errorMessage ?: "HTTP ${res.code}", incrementAttempts = true)
                    item.attempts + 1 >= maxAttempts -> store.markFailed(
                        id,
                        res.errorMessage ?: "Upload failed after $maxAttempts attempts",
                        incrementAttempts = true,
                    )
                    else -> {
                        store.markRetryPending(id, res.errorMessage ?: "Network error")
                        needRetry = true
                    }
                }
            }
            return needRetry
        }
    }
}
