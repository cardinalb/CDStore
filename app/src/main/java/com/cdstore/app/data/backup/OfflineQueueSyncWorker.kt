// Copyright 2026 Paul Shaw
// SPDX-License-Identifier: Apache-2.0

package com.cdstore.app.data.backup

import android.content.Context
import androidx.work.Constraints
import androidx.work.CoroutineWorker
import androidx.work.ExistingWorkPolicy
import androidx.work.NetworkType
import androidx.work.OneTimeWorkRequestBuilder
import androidx.work.WorkManager
import androidx.work.WorkerParameters
import com.cdstore.app.CdStoreApplication
import com.cdstore.app.widget.CdStoreWidgetProvider
import kotlinx.coroutines.CancellationException

/**
 * One-time [CoroutineWorker] that drains barcodes queued while offline once network connectivity
 * returns.
 *
 * Refreshes the home-screen collection widget whenever any queued scan is auto-added, and retries
 * up to 3 attempts if items fail due to transient lookup errors.
 */
class OfflineQueueSyncWorker(
    appContext: Context,
    workerParams: WorkerParameters
) : CoroutineWorker(appContext, workerParams) {

    override suspend fun doWork(): Result {
        val app = applicationContext as? CdStoreApplication ?: return Result.failure()
        return try {
            val summary = app.repository.processOfflineScanQueue()
            if (summary.autoAddedCount > 0) {
                CdStoreWidgetProvider.requestUpdate(applicationContext)
            }
            // Retry via WorkManager backoff if any queued lookups failed transiently; after 3 attempts,
            // leave remaining failures visible in the Scan screen queue for manual review.
            if (summary.failedCount > 0 && runAttemptCount < 3) {
                Result.retry()
            } else {
                Result.success()
            }
        } catch (ce: CancellationException) {
            throw ce
        } catch (_: Exception) {
            if (runAttemptCount < 3) Result.retry() else Result.failure()
        }
    }

    companion object {
        const val UNIQUE_WORK_NAME = "cdstore_offline_scan_queue_sync"

        /**
         * Enqueues a unique [NetworkType.CONNECTED] sync job to process queued offline scans as
         * soon as connectivity is available.
         */
        fun scheduleWhenConnected(context: Context) {
            val constraints = Constraints.Builder()
                .setRequiredNetworkType(NetworkType.CONNECTED)
                .build()
            val request = OneTimeWorkRequestBuilder<OfflineQueueSyncWorker>()
                .setConstraints(constraints)
                .build()
            // Use KEEP so deleting a resolved item while ScanScreen is open never cancels an in-flight sync
            WorkManager.getInstance(context.applicationContext)
                .enqueueUniqueWork(UNIQUE_WORK_NAME, ExistingWorkPolicy.KEEP, request)
        }
    }
}
