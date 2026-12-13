// Copyright 2026 Paul Shaw
// SPDX-License-Identifier: Apache-2.0

package com.cdstore.app.data.backup

import android.Manifest
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.os.Build
import androidx.core.app.NotificationCompat
import androidx.core.app.NotificationManagerCompat
import androidx.core.content.ContextCompat
import androidx.work.Constraints
import androidx.work.CoroutineWorker
import androidx.work.ExistingWorkPolicy
import androidx.work.NetworkType
import androidx.work.OneTimeWorkRequestBuilder
import androidx.work.WorkManager
import androidx.work.WorkerParameters
import androidx.work.workDataOf
import com.cdstore.app.CdStoreApplication
import com.cdstore.app.MainActivity
import com.cdstore.app.R
import kotlinx.coroutines.CancellationException

/**
 * One-time [CoroutineWorker] that refreshes album metadata, tracklists, cover art, and market
 * values in the background across the user's collection.
 *
 * WorkManager enforces a ~10-minute execution limit per run, so this worker caps each invocation
 * at [WORKER_TIME_BUDGET_MS] (7.5 minutes), persists the last processed CD ID as a checkpoint in
 * app preferences, and automatically chains a follow-up unique work request until the full library
 * has been processed.
 */
class BatchEnrichmentWorker(
    appContext: Context,
    workerParams: WorkerParameters
) : CoroutineWorker(appContext, workerParams) {

    override suspend fun doWork(): Result {
        val app = applicationContext as? CdStoreApplication ?: return Result.failure()
        // Defer via WorkManager backoff if an interactive/foreground enrichment run is already active.
        if (app.repository.isBatchEnrichmentInProgress()) {
            return Result.retry()
        }
        val refreshMetadata = inputData.getBoolean(KEY_REFRESH_METADATA, true)
        val refreshValues = inputData.getBoolean(KEY_REFRESH_VALUES, true)
        val startAfterCdId = app.appPreferences.getEnrichmentCheckpointCdId()

        return try {
            val summary = app.repository.batchRefreshMetadataAndValues(
                refreshMetadata = refreshMetadata,
                refreshValues = refreshValues,
                startAfterCdId = startAfterCdId,
                maxDurationMs = WORKER_TIME_BUDGET_MS,
                onCheckpoint = { lastCdId ->
                    app.appPreferences.setEnrichmentCheckpointCdId(lastCdId)
                },
                onProgress = { progress ->
                    setProgressAsync(
                        workDataOf(
                            KEY_PROGRESS_MESSAGE to progress.message,
                            KEY_PROGRESS_COMPLETED to progress.completedSteps,
                            KEY_PROGRESS_TOTAL to progress.totalSteps
                        )
                    )
                }
            )
            if (summary.reachedTimeBudget) {
                val pausedText = "Paused at checkpoint (${summary.metadataUpdatedCount} metadata, ${summary.valuesUpdatedCount} value(s) updated so far). Continuing automatically..."
                app.appPreferences.recordEnrichmentStatus(pausedText)
                // Chain a fresh worker to resume from the persisted checkpoint; APPEND_OR_REPLACE
                // schedules the continuation right behind this finishing run without cancelling it.
                enqueue(
                    context = applicationContext,
                    refreshMetadata = refreshMetadata,
                    refreshValues = refreshValues,
                    policy = ExistingWorkPolicy.APPEND_OR_REPLACE
                )
                return Result.success(workDataOf(KEY_PROGRESS_MESSAGE to pausedText))
            }
            val statusText = "Updated ${summary.metadataUpdatedCount} metadata, ${summary.tracksAddedCount} tracklist(s), " +
                "${summary.coversCachedCount} cover(s), ${summary.valuesUpdatedCount} value(s)."
            app.appPreferences.recordEnrichmentStatus(statusText)
            postCompletionNotification(applicationContext, statusText)
            Result.success(workDataOf(KEY_PROGRESS_MESSAGE to statusText))
        } catch (ce: CancellationException) {
            app.appPreferences.recordEnrichmentStatus("Background refresh cancelled.")
            // Always rethrow CancellationException so WorkManager marks the run as cancelled.
            throw ce
        } catch (e: Exception) {
            val detail = e.localizedMessage ?: "network error"
            // Allow up to 2 retries (attempts 0 and 1) for transient network/API hiccups.
            if (runAttemptCount < 2) {
                app.appPreferences.recordEnrichmentStatus("Background refresh retrying: $detail")
                Result.retry()
            } else {
                app.appPreferences.recordEnrichmentStatus("Background refresh failed: $detail")
                Result.failure()
            }
        }
    }

    /**
     * Posts a low-priority completion notification that opens [MainActivity] when tapped.
     * Silently skips notification posting if Android 13+ `POST_NOTIFICATIONS` permission is not granted.
     */
    private fun postCompletionNotification(context: Context, body: String) {
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU &&
            ContextCompat.checkSelfPermission(context, Manifest.permission.POST_NOTIFICATIONS) !=
            PackageManager.PERMISSION_GRANTED
        ) {
            return
        }
        ensureChannel(context)
        val openIntent = Intent(context, MainActivity::class.java).apply {
            flags = Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_CLEAR_TOP
        }
        val pending = PendingIntent.getActivity(
            context,
            NOTIFICATION_ID,
            openIntent,
            PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE
        )
        val notification = NotificationCompat.Builder(context, CHANNEL_ID)
            .setSmallIcon(R.drawable.ic_stat_cdstore)
            .setContentTitle("CDStore Library Refresh Complete")
            .setContentText(body)
            .setStyle(NotificationCompat.BigTextStyle().bigText(body))
            .setPriority(NotificationCompat.PRIORITY_LOW)
            .setAutoCancel(true)
            .setContentIntent(pending)
            .build()
        try {
            NotificationManagerCompat.from(context).notify(NOTIFICATION_ID, notification)
        } catch (_: SecurityException) {
            // Permission may be revoked between the check above and notify().
        }
    }

    companion object {
        const val CHANNEL_ID = "cdstore_batch_enrichment"
        const val UNIQUE_WORK_NAME = "cdstore_batch_enrichment"
        const val KEY_REFRESH_METADATA = "refresh_metadata"
        const val KEY_REFRESH_VALUES = "refresh_values"
        const val KEY_PROGRESS_MESSAGE = "progress_message"
        const val KEY_PROGRESS_COMPLETED = "progress_completed"
        const val KEY_PROGRESS_TOTAL = "progress_total"
        private const val NOTIFICATION_ID = 43_001
        // Leave headroom under WorkManager's 10-minute execution cap so large collections checkpoint cleanly
        private const val WORKER_TIME_BUDGET_MS = 7L * 60L * 1000L + 30_000L

        /**
         * Creates (or updates) the low-importance notification channel used for completion alerts.
         * Safe to call repeatedly; Android treats duplicate channel creation as a no-op.
         */
        fun ensureChannel(context: Context) {
            val channel = NotificationChannel(
                CHANNEL_ID,
                "Library Refresh Status",
                NotificationManager.IMPORTANCE_LOW
            ).apply {
                description = "Notifies when background metadata and market value refresh finishes."
            }
            val nm = context.getSystemService(Context.NOTIFICATION_SERVICE) as NotificationManager
            nm.createNotificationChannel(channel)
        }

        /**
         * Schedules a unique background enrichment job constrained to connected network and
         * non-low battery.
         *
         * @param policy defaults to [ExistingWorkPolicy.KEEP] so repeated UI taps do not restart
         *   an already-running enrichment pass; checkpoint continuations pass `APPEND_OR_REPLACE`.
         */
        fun enqueue(
            context: Context,
            refreshMetadata: Boolean = true,
            refreshValues: Boolean = true,
            policy: ExistingWorkPolicy = ExistingWorkPolicy.KEEP
        ) {
            ensureChannel(context.applicationContext)
            val constraints = Constraints.Builder()
                .setRequiredNetworkType(NetworkType.CONNECTED)
                .setRequiresBatteryNotLow(true)
                .build()
            val request = OneTimeWorkRequestBuilder<BatchEnrichmentWorker>()
                .setConstraints(constraints)
                .setInputData(
                    workDataOf(
                        KEY_REFRESH_METADATA to refreshMetadata,
                        KEY_REFRESH_VALUES to refreshValues
                    )
                )
                .build()
            WorkManager.getInstance(context.applicationContext)
                .enqueueUniqueWork(UNIQUE_WORK_NAME, policy, request)
        }

        /** Cancels any queued or running batch enrichment work (checkpoint remains preserved). */
        fun cancel(context: Context) {
            WorkManager.getInstance(context.applicationContext)
                .cancelUniqueWork(UNIQUE_WORK_NAME)
        }
    }
}
