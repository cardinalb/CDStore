// Copyright 2026 Paul Shaw
// SPDX-License-Identifier: Apache-2.0

package com.cdstore.app.data.repository

import android.graphics.Bitmap
import android.net.Uri
import com.cdstore.app.data.local.AppCurrency
import com.cdstore.app.data.local.CdEntity
import com.cdstore.app.data.local.CdWithTracks
import com.cdstore.app.data.local.PlayHistoryEntity
import com.cdstore.app.data.media.MediaCategory
import com.cdstore.app.data.media.MediaStorage
import java.io.File

/**
 * Minimal read-only gateway over user preferences consumed by repository services.
 *
 * Abstracting [com.cdstore.app.data.local.AppPreferences] behind this interface keeps
 * catalog lookups, backup exports, and maintenance services decoupled from Android
 * `SharedPreferences` and trivially testable on the JVM.
 */
interface PreferencesGateway {
    /** Returns the user's Discogs Personal Access Token, or an empty string if unconfigured. */
    fun getDiscogsToken(): String

    /** Returns the active currency used for Discogs market valuations and PDF reports. */
    fun currentCurrency(): AppCurrency
}

/**
 * Extended media-storage contract used by the repository layer for importing, downloading,
 * exporting, and managing local cover art, user photos, and temporary shareable files.
 *
 * Extending [MediaStorage] behind an interface allows repository services to be unit-tested
 * without Android `Context`, `ContentResolver`, `FileProvider`, or network I/O.
 */
interface MediaStoreGateway : MediaStorage {
    /** Copies and compresses an image from a content [uri] into [category], returning the saved file name or `null` on failure. */
    suspend fun importFromUri(uri: Uri, category: MediaCategory = MediaCategory.PHOTO): String?

    /** Downloads remote album cover art from [url] into [MediaCategory.COVER], returning the saved file name or `null`. */
    suspend fun downloadCoverArt(url: String): String?

    /** Downloads a remote image from [url] into [MediaCategory.PHOTO] (e.g., extra booklet/back art), returning the file name or `null`. */
    suspend fun downloadImageAsPhoto(url: String): String?

    /** Persists an in-memory cropped cover [bitmap] into [MediaCategory.COVER], returning the saved file name or `null`. */
    suspend fun saveCroppedCoverBitmap(bitmap: Bitmap): String?

    /** Best-effort deletion of a temporary file (e.g., camera capture scratch file). */
    suspend fun deleteTempFile(file: File?)

    /** Allocates a temporary ZIP export file and its shareable `FileProvider` [Uri]. */
    fun createTempZipExportTarget(fileName: String): Pair<File, Uri>

    /** Allocates a temporary printable PDF export file and its shareable `FileProvider` [Uri]. */
    fun createTempPdfExportTarget(fileName: String): Pair<File, Uri>

    /** Allocates a temporary PNG collage/card export file and its shareable `FileProvider` [Uri]. */
    fun createTempCollageExportTarget(fileName: String): Pair<File, Uri>

    /** Returns total disk space (in bytes) currently occupied by app caches. */
    fun cacheUsageBytes(): Long

    /** Clears transient app caches and returns the number of bytes reclaimed. */
    fun clearAppCaches(): Long
}

/**
 * Disk footprint breakdown for app-managed media and caches, reported by
 * [LibraryMaintenanceService.inspectStorageUsage].
 *
 * Orphan files are on-disk covers or photos not referenced by any CD row (nor by a pending
 * undo-delete snapshot).
 */
data class StorageUsageSummary(
    val coverCount: Int = 0,
    val coverBytes: Long = 0L,
    val photoCount: Int = 0,
    val photoBytes: Long = 0L,
    val orphanCount: Int = 0,
    val orphanBytes: Long = 0L,
    val cacheBytes: Long = 0L
) {
    /** Combined byte size across referenced covers, referenced photos, orphans, and app caches. */
    val totalBytes: Long
        get() = coverBytes + photoBytes + orphanBytes + cacheBytes
}

/**
 * Outcome of [LibraryMaintenanceService.cleanOrphanMediaAndCache].
 *
 * @property deletedOrphansCount Number of unreferenced cover/photo files removed from disk.
 * @property freedBytes Total bytes reclaimed across deleted orphan files and cleared app caches.
 */
data class StorageCleanResult(
    val deletedOrphansCount: Int = 0,
    val freedBytes: Long = 0L
)

/**
 * Aggregate counters returned by [LibraryMaintenanceService.batchRefreshMetadataAndValues].
 *
 * @property reachedTimeBudget `true` if the run stopped early due to its duration budget and
 * should resume from the last emitted checkpoint on a subsequent invocation.
 */
data class BatchEnrichmentSummary(
    val metadataUpdatedCount: Int = 0,
    val tracksAddedCount: Int = 0,
    val coversCachedCount: Int = 0,
    val valuesUpdatedCount: Int = 0,
    val reachedTimeBudget: Boolean = false
)

/**
 * Result of attempting to add a scanned barcode to the offline store-mode queue.
 */
sealed interface OfflineEnqueueOutcome {
    /** Barcode was added to the pending offline queue. */
    data class Queued(val barcode: String) : OfflineEnqueueOutcome

    /** Normalized barcode is already present in the pending queue. */
    data class AlreadyQueued(val barcode: String) : OfflineEnqueueOutcome

    /** Normalized barcode matches an owned CD already in the collection. */
    data class AlreadyOwned(val existing: CdEntity) : OfflineEnqueueOutcome

    /** Normalized barcode matches an item currently on the user's wishlist. */
    data class OnWishlist(val existing: CdEntity) : OfflineEnqueueOutcome
}

/**
 * Per-outcome tally from draining the offline barcode scan queue via
 * [LibraryMaintenanceService.processOfflineScanQueue].
 */
data class OfflineQueueSyncSummary(
    val autoAddedCount: Int = 0,
    val needsReviewCount: Int = 0,
    val notFoundCount: Int = 0,
    val failedCount: Int = 0
)

/**
 * In-memory snapshot of deleted CDs and their play history, held by [CdRepository.pendingUndoDelete]
 * so deletions can be undone before referenced cover/photo files are physically removed from disk.
 *
 * @property items Full CD graphs (including tracks and photos) removed from Room.
 * @property playHistoryByCdId Deleted play-history rows keyed by each CD's original database ID.
 */
data class DeletedCdsSnapshot(
    val items: List<CdWithTracks>,
    val playHistoryByCdId: Map<Long, List<PlayHistoryEntity>> = emptyMap()
) {
    val count: Int get() = items.size
    val displaySummary: String
        get() = when {
            items.isEmpty() -> ""
            items.size == 1 -> "Deleted \"${items.first().cd.title}\""
            else -> "Deleted ${items.size} CDs"
        }
}

/**
 * Summary returned after consolidating duplicate CD entries via
 * [LibraryMaintenanceService.mergeDuplicateCds].
 *
 * @property keptCdId Database ID of the surviving primary CD.
 * @property mergedCount Number of duplicate CD rows merged into [keptCdId] and deleted.
 * @property photosCombined Number of distinct photos carried over from merged duplicates.
 */
data class MergeDuplicatesResult(
    val keptCdId: Long,
    val mergedCount: Int,
    val photosCombined: Int
)
