// Copyright 2026 Paul Shaw
// SPDX-License-Identifier: Apache-2.0

package com.cdstore.app.data.backup

import android.content.Context
import androidx.work.Constraints
import androidx.work.CoroutineWorker
import androidx.work.ExistingPeriodicWorkPolicy
import androidx.work.NetworkType
import androidx.work.PeriodicWorkRequestBuilder
import androidx.work.WorkManager
import androidx.work.WorkerParameters
import com.cdstore.app.CdStoreApplication
import com.cdstore.app.data.local.AutoBackupFrequency
import com.google.android.gms.auth.api.identity.AuthorizationRequest
import com.google.android.gms.auth.api.identity.Identity
import com.google.android.gms.common.api.Scope
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.suspendCancellableCoroutine
import java.util.concurrent.TimeUnit
import kotlin.coroutines.resume

/**
 * Sentinel error distinguishing missing/revoked OAuth user consent (which cannot be resolved from
 * a background worker and should not trigger retries) from transient Play Services failures.
 */
private class DriveAuthNeedsUserActionException(message: String) : IllegalStateException(message)

/**
 * Periodic [CoroutineWorker] that silently backs up the local collection and newly added media to
 * Google Drive on the schedule configured via [DriveAutoBackupScheduler].
 *
 * Key safety invariants:
 * - Never launches interactive consent UI; if authorization requires user interaction, records an
 *   actionable status message in preferences and returns [Result.success] to avoid pointless retry storms.
 * - Always passes `allowOverwriteWithEmpty = false` so a wiped/fresh device never overwrites an
 *   existing cloud backup with an empty library.
 */
class DriveAutoBackupWorker(
    appContext: Context,
    workerParams: WorkerParameters
) : CoroutineWorker(appContext, workerParams) {

    override suspend fun doWork(): Result {
        val app = applicationContext as? CdStoreApplication ?: return Result.failure()
        val prefs = app.appPreferences

        val tokenResult = acquireSilentDriveToken(applicationContext)
        val token = tokenResult.getOrElse { err ->
            if (err is DriveAuthNeedsUserActionException) {
                // Interactive consent cannot run in the background; wait until the user opens Backup & Drive.
                prefs.recordAutoBackupResult(err.message ?: "Open Backup & Import once to authorize Drive sync")
                return Result.success()
            }
            val msg = err.localizedMessage ?: "Google Play Services unavailable"
            return if (runAttemptCount < 3) {
                prefs.recordAutoBackupResult("Auto-backup retrying: $msg")
                Result.retry()
            } else {
                prefs.recordAutoBackupResult("Auto-backup failed: $msg")
                Result.failure()
            }
        }

        return try {
            val summary = app.repository.uploadAllToGoogleDrive(
                accessToken = token,
                allowOverwriteWithEmpty = false
            )
            val msg = "Backed up ${summary.cdCount} CDs (${summary.uploadedImagesCount} new image(s))"
            prefs.recordAutoBackupResult(msg)
            Result.success()
        } catch (ce: CancellationException) {
            throw ce
        } catch (e: EmptyBackupOverwriteException) {
            // Treat as a clean skip rather than a failure so WorkManager does not repeatedly retry.
            prefs.recordAutoBackupResult("Skipped auto-backup: local library is empty while a Drive backup exists")
            Result.success()
        } catch (e: Exception) {
            val detail = e.localizedMessage ?: "network error"
            if (runAttemptCount < 3) {
                prefs.recordAutoBackupResult("Auto-backup retrying: $detail")
                Result.retry()
            } else {
                prefs.recordAutoBackupResult("Auto-backup failed: $detail")
                Result.failure()
            }
        }
    }

    /**
     * Attempts a non-interactive Google Play Services Identity authorization for
     * [GoogleDriveSyncClient.DRIVE_FILE_SCOPE]. Succeeds only when consent was previously granted
     * and an access token is immediately available without a resolution `PendingIntent`.
     */
    private suspend fun acquireSilentDriveToken(context: Context): kotlin.Result<String> =
        suspendCancellableCoroutine { cont ->
            val request = AuthorizationRequest.Builder()
                .setRequestedScopes(listOf(Scope(GoogleDriveSyncClient.DRIVE_FILE_SCOPE)))
                .build()

            Identity.getAuthorizationClient(context)
                .authorize(request)
                .addOnSuccessListener { result ->
                    if (!cont.isActive) return@addOnSuccessListener
                    val token = result.accessToken
                    if (!result.hasResolution() && !token.isNullOrBlank()) {
                        cont.resume(kotlin.Result.success(token))
                    } else {
                        cont.resume(
                            kotlin.Result.failure(
                                DriveAuthNeedsUserActionException("Open Backup & Google Drive once to authorize sync")
                            )
                        )
                    }
                }
                .addOnFailureListener { err ->
                    if (!cont.isActive) return@addOnFailureListener
                    cont.resume(kotlin.Result.failure(err))
                }
        }
}

/**
 * Manages the unique periodic [WorkManager] schedule for [DriveAutoBackupWorker].
 */
object DriveAutoBackupScheduler {

    private const val UNIQUE_WORK_NAME = "cdstore_google_drive_auto_backup"

    /**
     * Applies or cancels the periodic Google Drive auto-backup job.
     *
     * Uses [ExistingPeriodicWorkPolicy.UPDATE] so changing cadence or the Wi-Fi-only toggle updates
     * constraints and interval in place without losing schedule continuity.
     */
    fun applySchedule(
        context: Context,
        frequency: AutoBackupFrequency,
        wifiOnly: Boolean
    ) {
        val workManager = WorkManager.getInstance(context.applicationContext)
        if (frequency == AutoBackupFrequency.OFF || frequency.intervalDays <= 0L) {
            workManager.cancelUniqueWork(UNIQUE_WORK_NAME)
            return
        }

        val constraints = Constraints.Builder()
            .setRequiredNetworkType(if (wifiOnly) NetworkType.UNMETERED else NetworkType.CONNECTED)
            .setRequiresBatteryNotLow(true)
            .build()

        val request = PeriodicWorkRequestBuilder<DriveAutoBackupWorker>(
            frequency.intervalDays,
            TimeUnit.DAYS
        )
            .setConstraints(constraints)
            .build()

        workManager.enqueueUniquePeriodicWork(
            UNIQUE_WORK_NAME,
            ExistingPeriodicWorkPolicy.UPDATE,
            request
        )
    }
}
