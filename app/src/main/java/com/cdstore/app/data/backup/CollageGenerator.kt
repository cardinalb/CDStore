// Copyright 2026 Paul Shaw
// SPDX-License-Identifier: Apache-2.0

package com.cdstore.app.data.backup

import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.Paint
import android.graphics.Rect
import android.graphics.RectF
import android.graphics.Typeface
import com.cdstore.app.data.local.CdCondition
import com.cdstore.app.data.local.CdEntity
import com.cdstore.app.data.local.TrackEntity
import com.cdstore.app.data.media.MediaCategory
import com.cdstore.app.data.media.MediaStorage
import java.io.OutputStream

enum class CollageMode(val label: String, val heading: String) {
    TOP_RATED("Top Rated", "My Top Rated CDs"),
    MOST_PLAYED("Most Played", "My Most Played CDs"),
    RECENTLY_ADDED("Recent Hauls", "My Recent CD Additions")
}

object CollageGenerator {

    private const val WIDTH = 1200
    private const val HEIGHT = 1360
    private const val PADDING = 48
    private const val HEADER_HEIGHT = 128
    private const val GAP = 20

    fun selectCdsForCollage(allCds: List<CdEntity>, mode: CollageMode, maxCount: Int = 9): List<CdEntity> {
        val owned = allCds.filter { !it.isWishlist }
        if (owned.isEmpty()) return emptyList()
        val sorted = when (mode) {
            CollageMode.TOP_RATED -> owned.sortedWith(
                compareByDescending<CdEntity> { it.rating }
                    .thenByDescending { !it.localCoverFileName.isNullOrBlank() }
                    .thenByDescending { it.addedAtEpochMs }
            )
            CollageMode.MOST_PLAYED -> owned.sortedWith(
                compareByDescending<CdEntity> { it.playCount }
                    .thenByDescending { it.lastPlayedEpochMs ?: 0L }
                    .thenByDescending { it.rating }
            )
            CollageMode.RECENTLY_ADDED -> owned.sortedByDescending { it.addedAtEpochMs }
        }
        return sorted.take(maxCount)
    }

    fun generateCollagePng(
        cds: List<CdEntity>,
        mode: CollageMode,
        mediaStorage: MediaStorage,
        outputStream: OutputStream
    ): Int {
        val selected = selectCdsForCollage(cds, mode, maxCount = 9)
        val bitmap = Bitmap.createBitmap(WIDTH, HEIGHT, Bitmap.Config.ARGB_8888)
        val canvas = Canvas(bitmap)

        // Rich dark slate background
        canvas.drawColor(Color.rgb(17, 20, 30))

        val titlePaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
            color = Color.WHITE
            textSize = 44f
            typeface = Typeface.create(Typeface.DEFAULT, Typeface.BOLD)
        }
        val subtitlePaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
            color = Color.rgb(164, 178, 214)
            textSize = 24f
        }
        val tileBgPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
            color = Color.rgb(33, 39, 58)
        }
        val labelBgPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
            color = Color.argb(185, 10, 12, 20)
        }
        val tileTitlePaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
            color = Color.WHITE
            textSize = 21f
            typeface = Typeface.create(Typeface.DEFAULT, Typeface.BOLD)
        }
        val tileArtistPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
            color = Color.rgb(203, 213, 225)
            textSize = 18f
        }
        val thumbPaint = Paint(Paint.FILTER_BITMAP_FLAG or Paint.ANTI_ALIAS_FLAG)
        val footerPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
            color = Color.rgb(122, 136, 170)
            textSize = 22f
            textAlign = Paint.Align.CENTER
        }

        canvas.drawText(mode.heading, PADDING.toFloat(), 74f, titlePaint)
        canvas.drawText(
            "${selected.size} CDs  •  CDStore Collection",
            PADDING.toFloat(),
            108f,
            subtitlePaint
        )

        val tileSize = (WIDTH - PADDING * 2 - GAP * 2) / 3f
        val srcRect = Rect()
        val dstRect = RectF()
        val labelRect = RectF()

        for (index in 0 until 9) {
            val row = index / 3
            val col = index % 3
            val left = PADDING + col * (tileSize + GAP)
            val top = HEADER_HEIGHT + row * (tileSize + GAP)
            dstRect.set(left, top, left + tileSize, top + tileSize)

            canvas.drawRoundRect(dstRect, 16f, 16f, tileBgPaint)

            val cd = selected.getOrNull(index) ?: continue
            val cover = decodeTileCover(cd.localCoverFileName, mediaStorage, tileSize.toInt())
            if (cover != null) {
                srcRect.set(0, 0, cover.width, cover.height)
                canvas.drawBitmap(cover, srcRect, dstRect, thumbPaint)
                cover.recycle()
            }

            // Bottom caption scrim
            val scrimHeight = 68f
            labelRect.set(left, top + tileSize - scrimHeight, left + tileSize, top + tileSize)
            canvas.drawRect(labelRect, labelBgPaint)
            val maxTextWidth = tileSize - 20f
            canvas.drawText(
                truncate(cd.title, tileTitlePaint, maxTextWidth),
                left + 10f,
                top + tileSize - 38f,
                tileTitlePaint
            )
            canvas.drawText(
                truncate(cd.artist, tileArtistPaint, maxTextWidth),
                left + 10f,
                top + tileSize - 14f,
                tileArtistPaint
            )
        }

        canvas.drawText("Created with CDStore", WIDTH / 2f, HEIGHT - 28f, footerPaint)

        try {
            bitmap.compress(Bitmap.CompressFormat.PNG, 100, outputStream)
        } finally {
            bitmap.recycle()
        }
        return selected.size
    }

    /**
     * Generates a shareable 1080×1350 vertical "Now Spinning" image card for a single CD.
     */
    fun generateNowSpinningCardPng(
        cd: CdEntity,
        tracks: List<TrackEntity>,
        mediaStorage: MediaStorage,
        outputStream: OutputStream
    ) {
        val cardW = 1080
        val cardH = 1350
        val bitmap = Bitmap.createBitmap(cardW, cardH, Bitmap.Config.ARGB_8888)
        val canvas = Canvas(bitmap)

        canvas.drawColor(Color.rgb(15, 19, 31))

        val accentBarPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
            color = Color.rgb(79, 134, 247)
        }
        canvas.drawRect(0f, 0f, cardW.toFloat(), 14f, accentBarPaint)

        val pillPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
            color = Color.rgb(33, 45, 76)
        }
        val pillTextPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
            color = Color.rgb(165, 196, 255)
            textSize = 26f
            typeface = Typeface.create(Typeface.DEFAULT, Typeface.BOLD)
            textAlign = Paint.Align.CENTER
        }
        val pillRect = RectF(cardW / 2f - 170f, 52f, cardW / 2f + 170f, 102f)
        canvas.drawRoundRect(pillRect, 25f, 25f, pillPaint)
        canvas.drawText("NOW SPINNING", cardW / 2f, 86f, pillTextPaint)

        // Centered 740x740 album cover frame
        val coverSize = 740f
        val coverLeft = (cardW - coverSize) / 2f
        val coverTop = 136f
        val coverRect = RectF(coverLeft, coverTop, coverLeft + coverSize, coverTop + coverSize)
        val framePaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
            color = Color.rgb(30, 36, 56)
        }
        canvas.drawRoundRect(coverRect, 24f, 24f, framePaint)

        val cover = decodeTileCover(cd.localCoverFileName, mediaStorage, coverSize.toInt())
        if (cover != null) {
            val thumbPaint = Paint(Paint.FILTER_BITMAP_FLAG or Paint.ANTI_ALIAS_FLAG)
            canvas.drawBitmap(cover, Rect(0, 0, cover.width, cover.height), coverRect, thumbPaint)
            cover.recycle()
        }

        val titlePaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
            color = Color.WHITE
            textSize = 48f
            typeface = Typeface.create(Typeface.DEFAULT, Typeface.BOLD)
            textAlign = Paint.Align.CENTER
        }
        val artistPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
            color = Color.rgb(147, 197, 253)
            textSize = 34f
            typeface = Typeface.create(Typeface.DEFAULT, Typeface.BOLD)
            textAlign = Paint.Align.CENTER
        }
        val metaPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
            color = Color.rgb(176, 190, 218)
            textSize = 24f
            textAlign = Paint.Align.CENTER
        }
        val starPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
            color = Color.rgb(245, 158, 11)
            textSize = 30f
            textAlign = Paint.Align.CENTER
        }
        val trackPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
            color = Color.rgb(203, 213, 225)
            textSize = 22f
            textAlign = Paint.Align.CENTER
        }
        val footerPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
            color = Color.rgb(122, 136, 170)
            textSize = 22f
            textAlign = Paint.Align.CENTER
        }

        val maxTextW = cardW - 110f
        var y = coverTop + coverSize + 72f
        canvas.drawText(truncate(cd.title, titlePaint, maxTextW), cardW / 2f, y, titlePaint)
        y += 48f
        canvas.drawText(truncate(cd.artist, artistPaint, maxTextW), cardW / 2f, y, artistPaint)
        y += 40f

        val metaParts = buildList {
            cd.releaseYear?.let { add(it.toString()) }
            cd.label?.takeIf(String::isNotBlank)?.let { add(it) }
            if (cd.format.isNotBlank()) add(cd.format)
            if (cd.condition != CdCondition.UNSPECIFIED) add("Disc ${cd.condition.shortLabel}")
            if (cd.playCount > 0) add("${cd.playCount} plays")
        }.joinToString("  •  ")
        if (metaParts.isNotEmpty()) {
            canvas.drawText(truncate(metaParts, metaPaint, maxTextW), cardW / 2f, y, metaPaint)
            y += 40f
        }

        if (cd.rating > 0) {
            val stars = "★".repeat(cd.rating.coerceIn(0, 5)) + "☆".repeat((5 - cd.rating).coerceIn(0, 5))
            canvas.drawText(stars, cardW / 2f, y, starPaint)
            y += 40f
        }

        val highlightTracks = tracks
            .sortedWith(compareBy<TrackEntity> { it.discNumber }.thenBy { it.trackNumber })
            .take(3)
        if (highlightTracks.isNotEmpty()) {
            y += 8f
            highlightTracks.forEach { t ->
                val line = "${t.trackNumberDisplay}. ${t.title}"
                canvas.drawText(truncate(line, trackPaint, maxTextW), cardW / 2f, y, trackPaint)
                y += 32f
            }
        }

        canvas.drawText("Shared from CDStore", cardW / 2f, cardH - 36f, footerPaint)

        try {
            bitmap.compress(Bitmap.CompressFormat.PNG, 100, outputStream)
        } finally {
            bitmap.recycle()
        }
    }

    private fun decodeTileCover(fileName: String?, mediaStorage: MediaStorage, targetPx: Int): Bitmap? {
        if (fileName.isNullOrBlank()) return null
        return try {
            val file = mediaStorage.resolveFile(MediaCategory.COVER, fileName)
            if (!file.exists() || !file.isFile) return null
            val bounds = BitmapFactory.Options().apply { inJustDecodeBounds = true }
            BitmapFactory.decodeFile(file.absolutePath, bounds)
            if (bounds.outWidth <= 0 || bounds.outHeight <= 0) return null
            var sample = 1
            while (bounds.outWidth / sample > targetPx * 2 || bounds.outHeight / sample > targetPx * 2) {
                sample *= 2
            }
            BitmapFactory.decodeFile(
                file.absolutePath,
                BitmapFactory.Options().apply { inSampleSize = sample }
            )
        } catch (_: Exception) {
            null
        }
    }

    private fun truncate(text: String, paint: Paint, maxWidth: Float): String {
        if (text.isEmpty() || paint.measureText(text) <= maxWidth) return text
        val ellipsisWidth = paint.measureText("…")
        val count = paint.breakText(text, true, (maxWidth - ellipsisWidth).coerceAtLeast(0f), null).coerceAtLeast(1)
        return text.substring(0, count) + "…"
    }
}
