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
import android.graphics.pdf.PdfDocument
import com.cdstore.app.data.local.AppCurrency
import com.cdstore.app.data.local.CdCondition
import com.cdstore.app.data.local.CdEntity
import com.cdstore.app.data.local.CdWithTracks
import com.cdstore.app.data.media.MediaCategory
import com.cdstore.app.data.media.MediaStorage
import com.cdstore.app.util.PriceUtils
import java.io.OutputStream
import java.time.LocalDate

/**
 * Generates an A4 (595×842 pt) printable PDF catalog & insurance report for owned CDs using
 * Android's built-in [PdfDocument] API.
 *
 * Layout & pagination:
 * - Page 1 opens with a dark navy summary banner showing date, total CDs, total discs, total paid,
 *   and total estimated value; subsequent pages use a compact continuation header so more rows fit.
 * - Owned CDs (excluding wishlist items) are sorted case-insensitively by artist then title and
 *   drawn into fixed [ROW_HEIGHT] (60 pt) rows with a 44×44 pt cover thumbnail, 3 metadata lines,
 *   and right-aligned Paid/Est. currency amounts.
 */
object PdfCatalogExporter {

    private const val PAGE_WIDTH = 595 // A4 points (72 dpi)
    private const val PAGE_HEIGHT = 842
    private const val MARGIN = 36f
    private const val ROW_HEIGHT = 60f
    private const val THUMB_SIZE = 44f

    private val CD_SORT_COMPARATOR = compareBy<CdEntity, String>(String.CASE_INSENSITIVE_ORDER) { it.artist }
        .thenBy(String.CASE_INSENSITIVE_ORDER) { it.title }

    // --- Public Export Entry Points ---

    /**
     * Convenience wrapper over [exportCatalogPdfFromEntities] accepting [CdWithTracks] items.
     *
     * @return The number of owned CDs written to the PDF.
     */
    fun exportCatalogPdf(
        items: List<CdWithTracks>,
        mediaStorage: MediaStorage,
        outputStream: OutputStream,
        currency: AppCurrency = PriceUtils.getDefaultCurrency()
    ): Int = exportCatalogPdfFromEntities(items.map { it.cd }, mediaStorage, outputStream, currency)

    /**
     * Renders all non-wishlist CDs in [cds] to a multi-page A4 PDF written to [outputStream].
     * Always emits at least 1 page (showing an empty-collection notice when [cds] has no owned items)
     * and closes the underlying [PdfDocument] even if writing fails.
     *
     * @return The number of owned CDs included in the report.
     */
    fun exportCatalogPdfFromEntities(
        cds: List<CdEntity>,
        mediaStorage: MediaStorage,
        outputStream: OutputStream,
        currency: AppCurrency = PriceUtils.getDefaultCurrency()
    ): Int {
        val owned = cds
            .filter { !it.isWishlist }
            .sortedWith(CD_SORT_COMPARATOR)

        val document = PdfDocument()

        val titlePaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
            color = Color.WHITE
            textSize = 18f
            typeface = Typeface.create(Typeface.DEFAULT, Typeface.BOLD)
        }
        val subtitlePaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
            color = Color.rgb(219, 234, 254)
            textSize = 10f
        }
        val headerBgPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
            color = Color.rgb(27, 42, 74)
        }
        val itemTitlePaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
            color = Color.rgb(20, 24, 34)
            textSize = 11f
            typeface = Typeface.create(Typeface.DEFAULT, Typeface.BOLD)
        }
        val itemSubPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
            color = Color.rgb(75, 85, 99)
            textSize = 9.5f
        }
        val itemMetaPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
            color = Color.rgb(107, 114, 128)
            textSize = 8.5f
        }
        val estPricePaint = Paint(itemMetaPaint).apply {
            textAlign = Paint.Align.RIGHT
        }
        val pricePaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
            color = Color.rgb(15, 118, 110)
            textSize = 9.5f
            typeface = Typeface.create(Typeface.DEFAULT, Typeface.BOLD)
            textAlign = Paint.Align.RIGHT
        }
        val dividerPaint = Paint().apply {
            color = Color.rgb(226, 232, 240)
            strokeWidth = 0.8f
        }
        val placeholderPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
            color = Color.rgb(226, 232, 240)
        }
        val thumbPaint = Paint(Paint.FILTER_BITMAP_FLAG)
        val footerPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
            color = Color.rgb(100, 116, 139)
            textSize = 8.5f
            textAlign = Paint.Align.CENTER
        }

        var totalDiscs = 0
        var totalPaidSum = 0.0
        var hasPaid = false
        var totalEstSum = 0.0
        var hasEst = false
        for (cd in owned) {
            totalDiscs += cd.discCount.coerceAtLeast(1)
            cd.purchasePrice?.let {
                totalPaidSum += it
                hasPaid = true
            }
            cd.estimatedValue?.let {
                totalEstSum += it
                hasEst = true
            }
        }
        val totalPaid = if (hasPaid) totalPaidSum else null
        val totalEstValue = if (hasEst) totalEstSum else null
        val today = LocalDate.now().toString()

        // Precompute exact page count upfront so every page footer can display "Page X of Y".
        val firstPageStartY = 124f
        val nextPageStartY = 56f
        val maxY = PAGE_HEIGHT - 44f // Reserve space above the bottom page-number footer.

        val rowsOnFirstPage = ((maxY - firstPageStartY) / ROW_HEIGHT).toInt().coerceAtLeast(1)
        val rowsOnNextPages = ((maxY - nextPageStartY) / ROW_HEIGHT).toInt().coerceAtLeast(1)

        val totalPages = if (owned.isEmpty() || owned.size <= rowsOnFirstPage) {
            1
        } else {
            // Ceiling division over remaining items beyond page 1.
            1 + ((owned.size - rowsOnFirstPage + rowsOnNextPages - 1) / rowsOnNextPages)
        }

        // Reuse Rect instances across all rows to avoid per-row allocations during rendering.
        val srcRect = Rect()
        val thumbRect = RectF()
        var itemIndex = 0
        for (pageNumber in 1..totalPages) {
            val pageInfo = PdfDocument.PageInfo.Builder(PAGE_WIDTH, PAGE_HEIGHT, pageNumber).create()
            val page = document.startPage(pageInfo)
            val canvas = page.canvas

            var y: Float
            if (pageNumber == 1) {
                canvas.drawRoundRect(
                    RectF(MARGIN, MARGIN, PAGE_WIDTH - MARGIN, 108f),
                    10f,
                    10f,
                    headerBgPaint
                )
                canvas.drawText("CDStore Collection & Insurance Report", MARGIN + 16f, MARGIN + 26f, titlePaint)
                val summaryLine = buildList {
                    add("Generated $today")
                    add("${owned.size} CDs")
                    add("$totalDiscs Discs")
                    totalPaid?.let { add("Total Paid: ${PriceUtils.formatCurrency(it, currency)}") }
                    totalEstValue?.let { add("Est. Value: ${PriceUtils.formatCurrency(it, currency)}") }
                }.joinToString("  •  ")
                canvas.drawText(
                    truncateText(summaryLine, subtitlePaint, PAGE_WIDTH - 2 * MARGIN - 32f),
                    MARGIN + 16f,
                    MARGIN + 48f,
                    subtitlePaint
                )
                y = firstPageStartY
            } else {
                canvas.drawText("CDStore Catalog — Continued", MARGIN, MARGIN + 6f, itemMetaPaint)
                canvas.drawLine(MARGIN, MARGIN + 14f, PAGE_WIDTH - MARGIN, MARGIN + 14f, dividerPaint)
                y = nextPageStartY
            }

            if (owned.isEmpty()) {
                canvas.drawText("No CDs in collection.", MARGIN, y + 20f, itemSubPaint)
            } else {
                val capacity = if (pageNumber == 1) rowsOnFirstPage else rowsOnNextPages
                var drawn = 0
                while (drawn < capacity && itemIndex < owned.size) {
                    drawCdRow(
                        canvas = canvas,
                        cd = owned[itemIndex],
                        mediaStorage = mediaStorage,
                        currency = currency,
                        topY = y,
                        srcRect = srcRect,
                        thumbRect = thumbRect,
                        itemTitlePaint = itemTitlePaint,
                        itemSubPaint = itemSubPaint,
                        itemMetaPaint = itemMetaPaint,
                        estPricePaint = estPricePaint,
                        pricePaint = pricePaint,
                        placeholderPaint = placeholderPaint,
                        thumbPaint = thumbPaint,
                        dividerPaint = dividerPaint
                    )
                    y += ROW_HEIGHT
                    itemIndex++
                    drawn++
                }
            }

            canvas.drawText("Page $pageNumber of $totalPages", PAGE_WIDTH / 2f, PAGE_HEIGHT - 18f, footerPaint)
            document.finishPage(page)
        }

        try {
            document.writeTo(outputStream)
        } finally {
            document.close()
        }
        return owned.size
    }

    // --- Row Rendering & Thumbnail Helpers ---

    /**
     * Draws a single fixed-height CD entry at [topY]: cover thumbnail (or gray placeholder),
     * 3 left-aligned text lines (title/year, artist/format/condition/rip, catalog/shelf/loan),
     * right-aligned Paid & Estimated Value column (115 pt reserved), and a bottom divider.
     */
    private fun drawCdRow(
        canvas: Canvas,
        cd: CdEntity,
        mediaStorage: MediaStorage,
        currency: AppCurrency,
        topY: Float,
        srcRect: Rect,
        thumbRect: RectF,
        itemTitlePaint: Paint,
        itemSubPaint: Paint,
        itemMetaPaint: Paint,
        estPricePaint: Paint,
        pricePaint: Paint,
        placeholderPaint: Paint,
        thumbPaint: Paint,
        dividerPaint: Paint
    ) {
        thumbRect.set(MARGIN, topY + 6f, MARGIN + THUMB_SIZE, topY + 6f + THUMB_SIZE)

        val thumbBitmap = decodeThumb(cd.localCoverFileName, mediaStorage)
        if (thumbBitmap != null) {
            srcRect.set(0, 0, thumbBitmap.width, thumbBitmap.height)
            canvas.drawBitmap(thumbBitmap, srcRect, thumbRect, thumbPaint)
            thumbBitmap.recycle()
        } else {
            canvas.drawRoundRect(thumbRect, 5f, 5f, placeholderPaint)
        }

        val textX = MARGIN + THUMB_SIZE + 12f
        val rightEdge = PAGE_WIDTH - MARGIN
        // Reserve 115 pt on the right edge for the right-aligned Paid / Est. price column.
        val maxTextWidth = rightEdge - textX - 115f

        val titleLine = if (cd.releaseYear != null) "${cd.title} (${cd.releaseYear})" else cd.title
        canvas.drawText(truncateText(titleLine, itemTitlePaint, maxTextWidth), textX, topY + 18f, itemTitlePaint)

        val artistLine = buildList {
            add(cd.artist)
            if (cd.format.isNotBlank()) add(cd.format)
            if (cd.packagingType.isNotBlank()) add(cd.packagingType)
            if (cd.condition != CdCondition.UNSPECIFIED) {
                val sleevePart = if (cd.sleeveCondition != CdCondition.UNSPECIFIED) {
                    " / Case: ${cd.sleeveCondition.shortLabel}"
                } else {
                    ""
                }
                add("Disc: ${cd.condition.shortLabel}$sleevePart")
            }
            if (cd.isRipped) {
                add(if (cd.ripFormat.isNotBlank()) "Ripped (${cd.ripFormat})" else "Ripped")
            }
        }.joinToString(" • ")
        canvas.drawText(truncateText(artistLine, itemSubPaint, maxTextWidth), textX, topY + 32f, itemSubPaint)

        val metaLine = buildList {
            if (cd.barcode.isNotBlank()) add("Barcode: ${cd.barcode}")
            if (!cd.label.isNullOrBlank()) {
                val cat = cd.catalogNumber?.let { " #$it" }.orEmpty()
                add("${cd.label}$cat")
            }
            if (cd.location.isNotBlank()) add("Shelf: ${cd.location}")
            if (cd.purchaseStore.isNotBlank()) add("From: ${cd.purchaseStore}")
            if (cd.isLoanedOut) add("Loaned to: ${cd.loanedTo}")
        }.joinToString(" • ")
        if (metaLine.isNotBlank()) {
            canvas.drawText(truncateText(metaLine, itemMetaPaint, maxTextWidth), textX, topY + 46f, itemMetaPaint)
        }

        val paidText = cd.purchasePrice?.let { "Paid ${PriceUtils.formatCurrency(it, currency)}" }
        val estText = cd.estimatedValue?.let { "Est ${PriceUtils.formatCurrency(it, currency)}" }
        if (paidText != null) {
            canvas.drawText(paidText, rightEdge, topY + 22f, pricePaint)
        }
        if (estText != null) {
            canvas.drawText(estText, rightEdge, topY + 36f, estPricePaint)
        }

        canvas.drawLine(MARGIN, topY + ROW_HEIGHT - 2f, rightEdge, topY + ROW_HEIGHT - 2f, dividerPaint)
    }

    /**
     * Decodes a CD's local cover art subsampled to ≤180 px per side (sufficient for crisp 44 pt
     * print rendering without bloating PDF size or memory). Falls back to [MediaStorage.readBytes]
     * when the storage implementation is non-file-backed (e.g., in-memory test fakes).
     */
    private fun decodeThumb(localCoverFileName: String?, mediaStorage: MediaStorage): Bitmap? {
        if (localCoverFileName.isNullOrBlank()) return null
        return try {
            val file = mediaStorage.resolveFile(MediaCategory.COVER, localCoverFileName)
            if (file.exists() && file.isFile) {
                val bounds = BitmapFactory.Options().apply { inJustDecodeBounds = true }
                BitmapFactory.decodeFile(file.absolutePath, bounds)
                if (bounds.outWidth <= 0 || bounds.outHeight <= 0) return null
                var sample = 1
                while (bounds.outWidth / sample > 180 || bounds.outHeight / sample > 180) {
                    sample *= 2
                }
                BitmapFactory.decodeFile(
                    file.absolutePath,
                    BitmapFactory.Options().apply {
                        inSampleSize = sample
                        // Opaque JPEG covers have no alpha channel; RGB_565 halves per-thumbnail RAM.
                        inPreferredConfig = Bitmap.Config.RGB_565
                    }
                )
            } else {
                val bytes = mediaStorage.readBytes(MediaCategory.COVER, localCoverFileName) ?: return null
                val bounds = BitmapFactory.Options().apply { inJustDecodeBounds = true }
                BitmapFactory.decodeByteArray(bytes, 0, bytes.size, bounds)
                if (bounds.outWidth <= 0 || bounds.outHeight <= 0) return null
                var sample = 1
                while (bounds.outWidth / sample > 180 || bounds.outHeight / sample > 180) {
                    sample *= 2
                }
                BitmapFactory.decodeByteArray(
                    bytes,
                    0,
                    bytes.size,
                    BitmapFactory.Options().apply {
                        inSampleSize = sample
                        inPreferredConfig = Bitmap.Config.RGB_565
                    }
                )
            }
        } catch (_: Exception) {
            null
        }
    }

    /** Truncates [text] with a trailing ellipsis so its measured width stays within [maxWidth] pt. */
    private fun truncateText(text: String, paint: Paint, maxWidth: Float): String {
        if (text.isEmpty() || paint.measureText(text) <= maxWidth) return text
        val ellipsisWidth = paint.measureText("…")
        val targetWidth = (maxWidth - ellipsisWidth).coerceAtLeast(0f)
        val count = paint.breakText(text, true, targetWidth, null).coerceAtLeast(1)
        return text.substring(0, count) + "…"
    }
}
