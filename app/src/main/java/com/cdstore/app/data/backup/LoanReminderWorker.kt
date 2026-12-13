// Copyright 2026 Paul Shaw
// SPDX-License-Identifier: Apache-2.0

package com.cdstore.app.data.backup

import android.Manifest
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.os.Build
import androidx.core.app.NotificationCompat
import androidx.core.app.NotificationManagerCompat
import androidx.core.content.ContextCompat
import androidx.work.Constraints
import androidx.work.CoroutineWorker
import androidx.work.ExistingPeriodicWorkPolicy
import androidx.work.PeriodicWorkRequestBuilder
import androidx.work.WorkManager
import androidx.work.WorkerParameters
import com.cdstore.app.CdStoreApplication
import com.cdstore.app.MainActivity
import com.cdstore.app.R
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import java.util.concurrent.TimeUnit

/**
 * Daily periodic [CoroutineWorker] that checks for CDs loaned out longer than the user's configured
 * threshold and posts actionable reminder notifications.
 *
 * Notification behavior:
 * - Deduplicates alerts using a sorted digest of overdue `(id, borrower, loanedDate)` tuples:
 *   an unchanged overdue set only re-notifies once every 7 days ([REPEAT_REMINDER_INTERVAL_MS]),
 *   whereas any newly overdue CD triggers an immediate alert.
 * - Caps individual notifications at [MAX_INDIVIDUAL_NOTIFICATIONS] (5), each with a deep-link to
 *   the CD detail view and an inline "Mark Returned" action handled by [LoanReturnReceiver]; any
 *   additional overdue CDs are rolled into a single overflow summary notification.
 */
class LoanReminderWorker(
    appContext: Context,
    workerParams: WorkerParameters
) : CoroutineWorker(appContext, workerParams) {

    override suspend fun doWork(): Result {
        val app = applicationContext as? CdStoreApplication ?: return Result.failure()
        val prefs = app.appPreferences
        if (!prefs.isLoanReminderEnabled()) {
            return Result.success()
        }
        // On Android 13+ (API 33), bail out quietly if runtime notification permission was not granted.
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU &&
            ContextCompat.checkSelfPermission(applicationContext, Manifest.permission.POST_NOTIFICATIONS) !=
            PackageManager.PERMISSION_GRANTED
        ) {
            return Result.success()
        }

        val thresholdDays = prefs.getLoanReminderDays()
        val overdue = app.repository.getOverdueLoanedCds(thresholdDays)
        if (overdue.isEmpty()) {
            // Clear the stored digest so future overdue loans trigger immediately even if the same CD is loaned again.
            prefs.recordLoanNotification("", 0L)
            return Result.success()
        }

        // Avoid spamming the user every single day for the exact same unchanged overdue loans;
        // re-notify immediately when a new loan becomes overdue, or remind weekly.
        val digest = overdue.map { "${it.id}:${it.loanedTo}:${it.loanedDate.orEmpty()}" }
            .sorted()
            .joinToString("|")
        val now = System.currentTimeMillis()
        val lastDigest = prefs.getLastNotifiedLoanDigest()
        val lastNotifiedMs = prefs.getLastLoanNotifiedEpochMs()
        if (digest == lastDigest && (now - lastNotifiedMs) < REPEAT_REMINDER_INTERVAL_MS) {
            return Result.success()
        }

        ensureChannel(applicationContext)
        val manager = NotificationManagerCompat.from(applicationContext)

        overdue.take(MAX_INDIVIDUAL_NOTIFICATIONS).forEach { cd ->
            // Deterministic per-CD ID so repeated reminders update in place rather than stacking.
            val notificationId = NOTIFICATION_ID_BASE + (cd.id % 10_000L).toInt()

            val openIntent = Intent(applicationContext, MainActivity::class.java).apply {
                action = MainActivity.ACTION_OPEN_CD
                putExtra(MainActivity.EXTRA_CD_ID, cd.id)
                flags = Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_CLEAR_TOP
            }
            val openPending = PendingIntent.getActivity(
                applicationContext,
                notificationId,
                openIntent,
                PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE
            )

            val returnIntent = Intent(applicationContext, LoanReturnReceiver::class.java).apply {
                action = LoanReturnReceiver.ACTION_MARK_RETURNED
                putExtra(LoanReturnReceiver.EXTRA_CD_ID, cd.id)
                putExtra(LoanReturnReceiver.EXTRA_NOTIFICATION_ID, notificationId)
            }
            val returnPending = PendingIntent.getBroadcast(
                applicationContext,
                // Offset request code so the broadcast PendingIntent never collides with openPending.
                notificationId + 50_000,
                returnIntent,
                PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE
            )

            val dateSuffix = cd.loanedDate?.let { " since $it" }.orEmpty()
            val notification = NotificationCompat.Builder(applicationContext, CHANNEL_ID)
                .setSmallIcon(R.drawable.ic_stat_cdstore)
                .setContentTitle("Overdue CD Loan: ${cd.title}")
                .setContentText("Loaned to ${cd.loanedTo}$dateSuffix")
                .setStyle(
                    NotificationCompat.BigTextStyle()
                        .bigText("\"${cd.title}\" by ${cd.artist} has been loaned to ${cd.loanedTo}$dateSuffix.")
                )
                .setPriority(NotificationCompat.PRIORITY_DEFAULT)
                .setAutoCancel(true)
                .setContentIntent(openPending)
                .addAction(0, "Mark Returned", returnPending)
                .build()

            try {
                manager.notify(notificationId, notification)
            } catch (_: SecurityException) {
            }
        }

        val extraCount = overdue.size - MAX_INDIVIDUAL_NOTIFICATIONS
        if (extraCount > 0) {
            val openAppIntent = Intent(applicationContext, MainActivity::class.java).apply {
                flags = Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_CLEAR_TOP
            }
            val openAppPending = PendingIntent.getActivity(
                applicationContext,
                SUMMARY_NOTIFICATION_ID,
                openAppIntent,
                PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE
            )
            val summaryNotification = NotificationCompat.Builder(applicationContext, CHANNEL_ID)
                .setSmallIcon(R.drawable.ic_stat_cdstore)
                .setContentTitle("$extraCount more overdue CD loan(s)")
                .setContentText("Open CDStore Library Health to review all ${overdue.size} overdue loans.")
                .setPriority(NotificationCompat.PRIORITY_DEFAULT)
                .setAutoCancel(true)
                .setContentIntent(openAppPending)
                .build()
            try {
                manager.notify(SUMMARY_NOTIFICATION_ID, summaryNotification)
            } catch (_: SecurityException) {
            }
        }

        prefs.recordLoanNotification(digest, now)
        return Result.success()
    }

    companion object {
        const val CHANNEL_ID = "cdstore_loan_reminders"
        private const val NOTIFICATION_ID_BASE = 42_000
        private const val SUMMARY_NOTIFICATION_ID = 42_999
        private const val MAX_INDIVIDUAL_NOTIFICATIONS = 5
        private const val REPEAT_REMINDER_INTERVAL_MS = 7L * 24L * 60L * 60L * 1000L
        private const val UNIQUE_WORK_NAME = "cdstore_loan_reminder_daily"

        /** Ensures the default-importance notification channel for overdue loan alerts exists. */
        fun ensureChannel(context: Context) {
            val channel = NotificationChannel(
                CHANNEL_ID,
                "Overdue CD Loan Reminders",
                NotificationManager.IMPORTANCE_DEFAULT
            ).apply {
                description = "Reminds you when a loaned CD has been out longer than your chosen threshold."
            }
            val nm = context.getSystemService(Context.NOTIFICATION_SERVICE) as NotificationManager
            nm.createNotificationChannel(channel)
        }

        /**
         * Enables or disables the daily battery-friendly periodic [LoanReminderWorker].
         * Uses [ExistingPeriodicWorkPolicy.UPDATE] so re-applying settings refreshes constraints cleanly.
         */
        fun applySchedule(context: Context, enabled: Boolean) {
            val wm = WorkManager.getInstance(context.applicationContext)
            if (!enabled) {
                wm.cancelUniqueWork(UNIQUE_WORK_NAME)
                return
            }
            ensureChannel(context.applicationContext)
            val constraints = Constraints.Builder()
                .setRequiresBatteryNotLow(true)
                .build()
            val request = PeriodicWorkRequestBuilder<LoanReminderWorker>(1, TimeUnit.DAYS)
                .setConstraints(constraints)
                .build()
            wm.enqueueUniquePeriodicWork(
                UNIQUE_WORK_NAME,
                ExistingPeriodicWorkPolicy.UPDATE,
                request
            )
        }
    }
}

/**
 * [BroadcastReceiver] invoked by the "Mark Returned" action button on overdue-loan notifications.
 *
 * Uses [goAsync] to clear the CD's loan fields in Room on [Dispatchers.IO] without blocking the
 * main thread, then dismisses the corresponding notification before calling `finish()`.
 */
class LoanReturnReceiver : BroadcastReceiver() {

    override fun onReceive(context: Context, intent: Intent) {
        if (intent.action != ACTION_MARK_RETURNED) return
        val cdId = intent.getLongExtra(EXTRA_CD_ID, -1L)
        val notificationId = intent.getIntExtra(EXTRA_NOTIFICATION_ID, -1)
        if (cdId <= 0L) return

        val app = context.applicationContext as? CdStoreApplication ?: return
        // Keep the receiver process alive while the Room write runs asynchronously.
        val pendingResult = goAsync()
        CoroutineScope(Dispatchers.IO).launch {
            try {
                app.repository.updateLoan(cdId, "", null)
                if (notificationId >= 0) {
                    NotificationManagerCompat.from(context.applicationContext).cancel(notificationId)
                }
            } finally {
                pendingResult.finish()
            }
        }
    }

    companion object {
        const val ACTION_MARK_RETURNED = "com.cdstore.app.ACTION_MARK_LOAN_RETURNED"
        const val EXTRA_CD_ID = "extra_cd_id"
        const val EXTRA_NOTIFICATION_ID = "extra_notification_id"
    }
}
