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

interface PreferencesGateway {
    fun getDiscogsToken(): String
    fun currentCurrency(): AppCurrency
}

interface MediaStoreGateway : MediaStorage {
    suspend fun importFromUri(uri: Uri, category: MediaCategory = MediaCategory.PHOTO): String?
    suspend fun downloadCoverArt(url: String): String?
    suspend fun downloadImageAsPhoto(url: String): String?
    suspend fun saveCroppedCoverBitmap(bitmap: Bitmap): String?
    suspend fun deleteTempFile(file: File?)
    fun createTempZipExportTarget(fileName: String): Pair<File, Uri>
    fun createTempPdfExportTarget(fileName: String): Pair<File, Uri>
    fun createTempCollageExportTarget(fileName: String): Pair<File, Uri>
    fun cacheUsageBytes(): Long
    fun clearAppCaches(): Long
}

data class StorageUsageSummary(
    val coverCount: Int = 0,
    val coverBytes: Long = 0L,
    val photoCount: Int = 0,
    val photoBytes: Long = 0L,
    val orphanCount: Int = 0,
    val orphanBytes: Long = 0L,
    val cacheBytes: Long = 0L
) {
    val totalBytes: Long
        get() = coverBytes + photoBytes + orphanBytes + cacheBytes
}

data class StorageCleanResult(
    val deletedOrphansCount: Int = 0,
    val freedBytes: Long = 0L
)

data class BatchEnrichmentSummary(
    val metadataUpdatedCount: Int = 0,
    val tracksAddedCount: Int = 0,
    val coversCachedCount: Int = 0,
    val valuesUpdatedCount: Int = 0,
    val reachedTimeBudget: Boolean = false
)

sealed interface OfflineEnqueueOutcome {
    data class Queued(val barcode: String) : OfflineEnqueueOutcome
    data class AlreadyQueued(val barcode: String) : OfflineEnqueueOutcome
    data class AlreadyOwned(val existing: CdEntity) : OfflineEnqueueOutcome
    data class OnWishlist(val existing: CdEntity) : OfflineEnqueueOutcome
}

data class OfflineQueueSyncSummary(
    val autoAddedCount: Int = 0,
    val needsReviewCount: Int = 0,
    val notFoundCount: Int = 0,
    val failedCount: Int = 0
)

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

data class MergeDuplicatesResult(
    val keptCdId: Long,
    val mergedCount: Int,
    val photosCombined: Int
)
