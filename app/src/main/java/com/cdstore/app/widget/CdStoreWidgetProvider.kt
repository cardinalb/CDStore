// Copyright 2026 Paul Shaw
// SPDX-License-Identifier: Apache-2.0

package com.cdstore.app.widget

import android.app.PendingIntent
import android.appwidget.AppWidgetManager
import android.appwidget.AppWidgetProvider
import android.content.ComponentName
import android.content.Context
import android.content.Intent
import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.graphics.Canvas
import android.graphics.Paint
import android.graphics.PorterDuff
import android.graphics.PorterDuffXfermode
import android.graphics.RectF
import android.view.View
import android.widget.RemoteViews
import com.cdstore.app.CdStoreApplication
import com.cdstore.app.MainActivity
import com.cdstore.app.R
import com.cdstore.app.data.media.MediaCategory
import com.cdstore.app.util.PriceUtils
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.launch

/**
 * Home-screen App Widget displaying collection summary stats (owned CDs, disc count, total value)
 * and a featured CD with quick actions to open the CD, launch the scanner, log a play, or spin
 * for a new random pick.
 *
 * **BroadcastReceiver / `goAsync()` lifecycle**: Because [AppWidgetProvider] extends
 * `BroadcastReceiver`, its callbacks run on the main thread and the process may be killed as soon
 * as `onReceive` returns. Both [onUpdate] and custom action branches in [onReceive] call
 * [goAsync] before dispatching Room queries and bitmap decoding to [Dispatchers.IO], and always
 * release the broadcast via `pending.finish()` in a `finally` block to prevent ANRs or leaks.
 */
class CdStoreWidgetProvider : AppWidgetProvider() {

    /**
     * Refreshes all active widget instances on system-scheduled updates or library mutations,
     * preserving the currently displayed CD while updating stats and metadata.
     */
    override fun onUpdate(
        context: Context,
        appWidgetManager: AppWidgetManager,
        appWidgetIds: IntArray
    ) {
        // Extend the BroadcastReceiver lifecycle while DB queries and bitmap decode run on IO.
        val pending = goAsync()
        widgetScope.launch {
            try {
                updateWidgets(
                    context = context.applicationContext,
                    manager = appWidgetManager,
                    appWidgetIds = appWidgetIds,
                    forceNewPick = false
                )
            } finally {
                // Always finish the PendingResult so the system reclaims the broadcast cleanly.
                pending.finish()
            }
        }
    }

    /**
     * Dispatches standard widget lifecycle broadcasts via `super` and handles custom button
     * clicks ([ACTION_SPIN_WIDGET] and [ACTION_LOG_PLAY]) asynchronously with [goAsync].
     */
    override fun onReceive(context: Context, intent: Intent) {
        // Must run first so standard AppWidgetProvider callbacks (onUpdate, onDeleted, etc.) fire.
        super.onReceive(context, intent)
        val appCtx = context.applicationContext
        val manager = AppWidgetManager.getInstance(appCtx)
        val ids = manager.getAppWidgetIds(ComponentName(appCtx, CdStoreWidgetProvider::class.java))
        if (ids.isEmpty()) return

        when (intent.action) {
            ACTION_SPIN_WIDGET -> {
                val pending = goAsync()
                widgetScope.launch {
                    try {
                        updateWidgets(appCtx, manager, ids, forceNewPick = true)
                    } finally {
                        pending.finish()
                    }
                }
            }
            ACTION_LOG_PLAY -> {
                val cdId = intent.getLongExtra(EXTRA_CD_ID, -1L)
                if (cdId <= 0L) return
                val pending = goAsync()
                widgetScope.launch {
                    try {
                        val app = appCtx as? CdStoreApplication
                        app?.repository?.recordPlay(cdId)
                        // Pin the just-played CD so the user immediately sees its incremented play count.
                        updateWidgets(appCtx, manager, ids, forceNewPick = false, preferredCdId = cdId)
                    } finally {
                        pending.finish()
                    }
                }
            }
        }
    }

    /**
     * Queries owned-library aggregate stats and a single featured CD in SQL (avoiding loading the
     * full collection into RAM), decodes its rounded cover thumbnail, wires click [PendingIntent]s,
     * and pushes updated [RemoteViews] to every active widget ID.
     *
     * @param forceNewPick When `true` (Spin button), picks a fresh random CD excluding the previous one.
     * @param preferredCdId Optional CD ID to keep displayed (e.g., after logging a play).
     */
    private suspend fun updateWidgets(
        context: Context,
        manager: AppWidgetManager,
        appWidgetIds: IntArray,
        forceNewPick: Boolean,
        preferredCdId: Long? = null
    ) {
        val app = context.applicationContext as? CdStoreApplication ?: return
        val dao = app.database.cdDao()
        val stats = dao.getWidgetStats()
        // Prefer estimated collection value when available; otherwise fall back to purchase price sum.
        val totalValue = stats.totalEstimatedValue ?: stats.totalPurchasePrice
        val currency = app.appPreferences.appearanceSettings.value.currency

        val summaryText = buildString {
            append("${stats.ownedCount} CDs • ${stats.totalDiscs} discs")
            if (totalValue != null) {
                append(" • ${PriceUtils.formatCurrency(totalValue, currency)}")
            }
        }

        val widgetPrefs = context.getSharedPreferences(WIDGET_PREFS, Context.MODE_PRIVATE)
        val lastPickedId = widgetPrefs.getLong(KEY_LAST_PICKED_ID, -1L).takeIf { it > 0L }

        // Selection priority: explicit preferredCdId -> last persisted pick (unless spinning) -> SQL random pick.
        val picked = if (stats.ownedCount == 0) {
            null
        } else {
            val existing = when {
                preferredCdId != null -> dao.getOwnedCdById(preferredCdId)
                !forceNewPick && lastPickedId != null -> dao.getOwnedCdById(lastPickedId)
                else -> null
            }
            existing
                ?: (if (forceNewPick && lastPickedId != null) dao.getRandomOwnedCdExcluding(lastPickedId) else null)
                ?: dao.getAnyRandomOwnedCd()
        }

        if (picked != null) {
            widgetPrefs.edit().putLong(KEY_LAST_PICKED_ID, picked.id).apply()
        }

        val coverBitmap = picked?.localCoverFileName?.let { fileName ->
            decodeRoundedWidgetThumb(app.mediaStore.resolveFile(MediaCategory.COVER, fileName).absolutePath)
        }

        // Distinct request codes (1001–1004) prevent PendingIntent collisions across buttons.
        // Activity launches require FLAG_ACTIVITY_NEW_TASK when started from an App Widget context.
        val scanIntent = Intent(context, MainActivity::class.java).apply {
            action = MainActivity.ACTION_SCAN
            flags = Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_CLEAR_TOP
        }
        val scanPending = PendingIntent.getActivity(
            context,
            1001,
            scanIntent,
            PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE
        )

        val spinIntent = Intent(context, CdStoreWidgetProvider::class.java).apply {
            action = ACTION_SPIN_WIDGET
        }
        val spinPending = PendingIntent.getBroadcast(
            context,
            1002,
            spinIntent,
            PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE
        )

        val openIntent = Intent(context, MainActivity::class.java).apply {
            if (picked != null) {
                action = MainActivity.ACTION_OPEN_CD
                putExtra(MainActivity.EXTRA_CD_ID, picked.id)
            }
            flags = Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_CLEAR_TOP
        }
        val openPending = PendingIntent.getActivity(
            context,
            1003,
            openIntent,
            PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE
        )

        val playedPending = if (picked != null) {
            val playedIntent = Intent(context, CdStoreWidgetProvider::class.java).apply {
                action = ACTION_LOG_PLAY
                putExtra(EXTRA_CD_ID, picked.id)
            }
            PendingIntent.getBroadcast(
                context,
                1004,
                playedIntent,
                PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE
            )
        } else {
            openPending
        }

        for (widgetId in appWidgetIds) {
            val views = RemoteViews(context.packageName, R.layout.widget_cdstore)
            views.setTextViewText(R.id.widget_summary, summaryText)
            if (picked != null) {
                views.setTextViewText(R.id.widget_cd_title, picked.title)
                views.setTextViewText(R.id.widget_cd_artist, picked.artist)
                val metaParts = buildList {
                    if (picked.location.isNotBlank()) add("Shelf: ${picked.location}")
                    if (picked.playCount > 0) add("${picked.playCount} play${if (picked.playCount == 1) "" else "s"}")
                }
                if (metaParts.isNotEmpty()) {
                    views.setTextViewText(R.id.widget_cd_meta, metaParts.joinToString(" • "))
                    views.setViewVisibility(R.id.widget_cd_meta, View.VISIBLE)
                } else {
                    views.setViewVisibility(R.id.widget_cd_meta, View.GONE)
                }
                views.setViewVisibility(R.id.widget_btn_played, View.VISIBLE)
            } else {
                views.setTextViewText(R.id.widget_cd_title, "No CDs yet")
                views.setTextViewText(R.id.widget_cd_artist, "Tap Scan to add your first CD")
                views.setViewVisibility(R.id.widget_cd_meta, View.GONE)
                views.setViewVisibility(R.id.widget_btn_played, View.GONE)
            }
            if (coverBitmap != null) {
                views.setImageViewBitmap(R.id.widget_cover, coverBitmap)
            } else {
                views.setImageViewResource(R.id.widget_cover, R.drawable.ic_cdstore_logo)
            }

            views.setOnClickPendingIntent(R.id.widget_root, openPending)
            views.setOnClickPendingIntent(R.id.widget_btn_scan, scanPending)
            views.setOnClickPendingIntent(R.id.widget_btn_played, playedPending)
            views.setOnClickPendingIntent(R.id.widget_btn_spin, spinPending)
            manager.updateAppWidget(widgetId, views)
        }
        // Safe to recycle now that updateAppWidget has marshalled the bitmap into Binder IPC.
        coverBitmap?.recycle()
    }

    /**
     * Downsamples, center-crops to a square, and clips rounded corners on a local cover image
     * for [RemoteViews].
     *
     * Uses a two-pass `BitmapFactory` decode (`inJustDecodeBounds` -> power-of-2 `inSampleSize`
     * targeting `<= 220px`) to stay well within RemoteViews Binder transaction size limits.
     */
    private fun decodeRoundedWidgetThumb(path: String): Bitmap? {
        return try {
            val bounds = BitmapFactory.Options().apply { inJustDecodeBounds = true }
            BitmapFactory.decodeFile(path, bounds)
            if (bounds.outWidth <= 0 || bounds.outHeight <= 0) return null
            var sample = 1
            while (bounds.outWidth / sample > 220 || bounds.outHeight / sample > 220) {
                sample *= 2
            }
            val raw = BitmapFactory.decodeFile(
                path,
                BitmapFactory.Options().apply {
                    inSampleSize = sample
                    // Source JPEG has no alpha; RGB_565 halves temporary decode memory before masking.
                    inPreferredConfig = Bitmap.Config.RGB_565
                }
            ) ?: return null
            val size = minOf(raw.width, raw.height).coerceAtLeast(1)
            val rounded = Bitmap.createBitmap(size, size, Bitmap.Config.ARGB_8888)
            val canvas = Canvas(rounded)
            val paint = Paint(Paint.ANTI_ALIAS_FLAG)
            val rect = RectF(0f, 0f, size.toFloat(), size.toFloat())
            val radius = size * 0.16f
            // Draw the rounded destination mask first, then composite the centered square crop via SRC_IN.
            canvas.drawRoundRect(rect, radius, radius, paint)
            paint.xfermode = PorterDuffXfermode(PorterDuff.Mode.SRC_IN)
            val srcLeft = (raw.width - size) / 2
            val srcTop = (raw.height - size) / 2
            val srcRect = android.graphics.Rect(srcLeft, srcTop, srcLeft + size, srcTop + size)
            val dstRect = android.graphics.Rect(0, 0, size, size)
            canvas.drawBitmap(raw, srcRect, dstRect, paint)
            raw.recycle()
            rounded
        } catch (_: Exception) {
            null
        }
    }

    companion object {
        // Shared supervised IO scope avoids allocating a new CoroutineScope on every broadcast.
        private val widgetScope = CoroutineScope(SupervisorJob() + Dispatchers.IO)

        const val ACTION_SPIN_WIDGET = "com.cdstore.app.ACTION_SPIN_WIDGET"
        const val ACTION_LOG_PLAY = "com.cdstore.app.ACTION_WIDGET_LOG_PLAY"
        private const val EXTRA_CD_ID = "extra_widget_cd_id"
        private const val WIDGET_PREFS = "cdstore_widget_state"
        private const val KEY_LAST_PICKED_ID = "last_picked_cd_id"

        /**
         * Broadcasts an [AppWidgetManager.ACTION_APPWIDGET_UPDATE] refresh whenever the CD
         * library is mutated, no-oping immediately if no widget instances are pinned.
         */
        fun requestUpdate(context: Context) {
            val appCtx = context.applicationContext
            val manager = AppWidgetManager.getInstance(appCtx)
            val ids = manager.getAppWidgetIds(ComponentName(appCtx, CdStoreWidgetProvider::class.java))
            if (ids.isEmpty()) return
            val intent = Intent(appCtx, CdStoreWidgetProvider::class.java).apply {
                action = AppWidgetManager.ACTION_APPWIDGET_UPDATE
                putExtra(AppWidgetManager.EXTRA_APPWIDGET_IDS, ids)
            }
            appCtx.sendBroadcast(intent)
        }
    }
}
