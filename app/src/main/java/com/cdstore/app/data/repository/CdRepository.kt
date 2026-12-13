// Copyright 2026 Paul Shaw
// SPDX-License-Identifier: Apache-2.0

package com.cdstore.app.data.repository

import android.net.Uri
import com.cdstore.app.data.backup.CollageMode
import com.cdstore.app.data.backup.DriveSyncProgress
import com.cdstore.app.data.backup.DriveUploadSummary
import com.cdstore.app.data.backup.GoogleDriveSyncClient
import com.cdstore.app.data.backup.ImportResult
import com.cdstore.app.data.backup.RestoreMode
import com.cdstore.app.data.backup.ZipExportSummary
import com.cdstore.app.data.local.BackupCountsRow
import com.cdstore.app.data.local.CdCondition
import com.cdstore.app.data.local.CdDao
import com.cdstore.app.data.local.CdEntity
import com.cdstore.app.data.local.CdPhotoEntity
import com.cdstore.app.data.local.CdSummary
import com.cdstore.app.data.local.CdWithTracks
import com.cdstore.app.data.local.PendingScanEntity
import com.cdstore.app.data.local.PlayHistoryEntity
import com.cdstore.app.data.local.PortfolioSnapshotEntity
import com.cdstore.app.data.local.TrackEntity
import com.cdstore.app.data.media.MediaCategory
import com.cdstore.app.data.remote.BarcodeUtils
import com.cdstore.app.data.remote.CdLookupDetails
import com.cdstore.app.data.remote.DiscogsClient
import com.cdstore.app.data.remote.DiscogsValueEstimate
import com.cdstore.app.data.remote.MusicBrainzClient
import com.cdstore.app.data.remote.ReleaseSearchCandidate
import com.cdstore.app.util.UrlSafety
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.withContext
import java.io.InputStream
import java.io.OutputStream
import java.time.LocalDate
import kotlin.math.abs

class CdRepository(
    private val cdDao: CdDao,
    musicBrainzClient: MusicBrainzClient,
    discogsClient: DiscogsClient,
    appPreferences: PreferencesGateway,
    val mediaStore: MediaStoreGateway,
    driveSyncClient: GoogleDriveSyncClient,
    private val onLibraryMutated: () -> Unit = {}
) {
    private val lookupService = CatalogLookupService(
        cdDao = cdDao,
        musicBrainzClient = musicBrainzClient,
        discogsClient = discogsClient,
        preferences = appPreferences
    )

    private val backupCoordinator = BackupTransferCoordinator(
        cdDao = cdDao,
        mediaStore = mediaStore,
        driveSyncClient = driveSyncClient,
        preferences = appPreferences,
        onLibraryMutated = onLibraryMutated
    )

    private val maintenanceService = LibraryMaintenanceService(
        cdDao = cdDao,
        musicBrainzClient = musicBrainzClient,
        discogsClient = discogsClient,
        lookupService = lookupService,
        backupCoordinator = backupCoordinator,
        mediaStore = mediaStore,
        preferences = appPreferences,
        saveLookupDraftQuickly = ::saveLookupDraftQuickly,
        recordPortfolioSnapshotIfChanged = ::recordPortfolioSnapshotIfChanged,
        onLibraryMutated = onLibraryMutated
    )

    private val _pendingUndoDelete = MutableStateFlow<DeletedCdsSnapshot?>(null)
    val pendingUndoDelete: StateFlow<DeletedCdsSnapshot?> = _pendingUndoDelete.asStateFlow()

    // --- Collection Observations & Queries ---
    fun observeAllCds(): Flow<List<CdWithTracks>> = cdDao.observeAllWithTracks()

    fun observeAllSummaries(): Flow<List<CdSummary>> = cdDao.observeAllSummaries()

    fun observeAllCdsOnly(): Flow<List<CdEntity>> = cdDao.observeAllCdsOnly()

    fun observeBackupCounts(): Flow<BackupCountsRow> = cdDao.observeBackupCounts()

    fun observeCdById(id: Long): Flow<CdWithTracks?> = cdDao.observeByIdWithTracks(id)

    suspend fun findCdIdsMatchingTrackTitle(query: String): Set<Long> {
        val trimmed = query.trim()
        if (trimmed.isEmpty()) return emptySet()
        val ftsQuery = buildFtsPrefixQuery(trimmed)
        if (ftsQuery != null) {
            var ftsSucceeded = false
            val ftsHits = try {
                cdDao.findCdIdsMatchingTrackTitleFts(ftsQuery).also { ftsSucceeded = true }
            } catch (_: Exception) {
                emptyList()
            }
            if (ftsHits.isNotEmpty()) {
                return ftsHits.toHashSet()
            }
            // Avoid scanning the full tracks table on every artist/album/barcode query;
            // only fall back to INSTR when FTS errored or the query contains non-ASCII letters/diacritics.
            if (ftsSucceeded && trimmed.none { it.code > 127 }) {
                return emptySet()
            }
        }
        return cdDao.findCdIdsMatchingTrackTitle(trimmed.lowercase()).toHashSet()
    }

    suspend fun findOwnedMusicBrainzIds(mbids: Collection<String>): Set<String> {
        val valid = mbids
            .filter { it.isNotBlank() && !it.startsWith("discogs:") }
            .distinct()
        if (valid.isEmpty()) return emptySet()
        val owned = HashSet<String>()
        for (chunk in valid.chunked(900)) {
            owned.addAll(cdDao.findOwnedMusicBrainzIds(chunk))
        }
        return owned
    }

    fun observeDistinctLocations(): Flow<List<String>> = cdDao.observeDistinctLocations()

    fun observeDistinctGenres(): Flow<List<String>> = cdDao.observeDistinctGenres()

    fun observeDistinctStores(): Flow<List<String>> = cdDao.observeDistinctStores()

    fun observeDistinctTags(): Flow<List<String>> = cdDao.observeRawTags().map { rawList ->
        rawList
            .flatMap { it.split(",") }
            .map { it.trim() }
            .filter { it.isNotEmpty() }
            .distinctBy { it.lowercase() }
            .sortedBy { it.lowercase() }
    }

    suspend fun getCdById(id: Long): CdWithTracks? = cdDao.getByIdWithTracks(id)

    suspend fun findDuplicatesByBarcode(rawBarcode: String): List<CdEntity> {
        val normalized = BarcodeUtils.normalizeForComparison(rawBarcode)
        if (normalized.isEmpty()) return emptyList()
        return cdDao.findByNormalizedBarcode(normalized)
    }

    suspend fun findDuplicates(
        musicBrainzReleaseId: String? = null,
        rawBarcode: String? = null,
        title: String? = null,
        artist: String? = null,
        excludeCdId: Long? = null
    ): List<CdEntity> {
        val matchesById = LinkedHashMap<Long, CdEntity>()
        if (!musicBrainzReleaseId.isNullOrBlank()) {
            cdDao.findByMusicBrainzReleaseId(musicBrainzReleaseId).forEach { matchesById[it.id] = it }
        }
        if (!rawBarcode.isNullOrBlank()) {
            val normalized = BarcodeUtils.normalizeForComparison(rawBarcode)
            if (normalized.isNotEmpty()) {
                cdDao.findByNormalizedBarcode(normalized).forEach { matchesById[it.id] = it }
            }
        }
        if (!title.isNullOrBlank() && !artist.isNullOrBlank()) {
            cdDao.findByTitleAndArtist(title, artist).forEach { matchesById[it.id] = it }
        }
        if (excludeCdId != null) matchesById.remove(excludeCdId)
        return matchesById.values.toList()
    }

    // --- Remote Catalog Lookups (delegated to CatalogLookupService) ---
    suspend fun lookupByBarcode(rawBarcode: String): Result<List<ReleaseSearchCandidate>> =
        lookupService.lookupByBarcode(rawBarcode)

    suspend fun lookupByCatalogNumber(rawCatNo: String): Result<List<ReleaseSearchCandidate>> =
        lookupService.lookupByCatalogNumber(rawCatNo)

    suspend fun searchCatalog(title: String, artist: String): Result<List<ReleaseSearchCandidate>> =
        lookupService.searchCatalog(title, artist)

    suspend fun fetchCandidateDetails(
        candidate: ReleaseSearchCandidate,
        fallbackBarcode: String = ""
    ): Result<CdLookupDetails> = lookupService.fetchCandidateDetails(candidate, fallbackBarcode)

    suspend fun refreshDiscogsEstimatedValue(cd: CdEntity): Result<DiscogsValueEstimate?> {
        val result = lookupService.refreshDiscogsEstimatedValue(cd)
        if (result.getOrNull()?.let { !it.currencyMismatch } == true) {
            recordPortfolioSnapshotIfChanged()
            onLibraryMutated()
        }
        return result
    }

    // --- CD Save & Field Updates ---
    suspend fun saveCd(
        cd: CdEntity,
        tracks: List<TrackEntity>,
        photos: List<CdPhotoEntity> = emptyList()
    ): Long {
        val cleanBarcode = BarcodeUtils.sanitize(cd.barcode)
        val safeCoverUrl = UrlSafety.sanitizeHttpsUrl(cd.coverArtUrl)

        val resolvedLocalCover = when {
            !cd.localCoverFileName.isNullOrBlank() &&
                mediaStore.exists(MediaCategory.COVER, cd.localCoverFileName) -> cd.localCoverFileName
            safeCoverUrl != null -> mediaStore.downloadCoverArt(safeCoverUrl)
            else -> null
        }

        val prepared = cd.copy(
            barcode = cleanBarcode,
            normalizedBarcode = BarcodeUtils.normalizeForComparison(cleanBarcode),
            coverArtUrl = safeCoverUrl,
            localCoverFileName = resolvedLocalCover,
            title = cd.title.trim(),
            artist = cd.artist.trim(),
            location = cd.location.trim(),
            purchaseStore = cd.purchaseStore.trim(),
            notes = cd.notes.trim(),
            tags = cd.parsedTags().joinToString(", "),
            loanedTo = cd.loanedTo.trim(),
            rating = cd.rating.coerceIn(0, 5),
            discCount = cd.discCount.coerceAtLeast(1)
        )

        val savedId = if (prepared.id == 0L) {
            cdDao.insertCdWithTracksAndPhotos(prepared, tracks, photos)
        } else {
            val previous = cdDao.getByIdWithTracks(prepared.id)
            val tracksChanged = previous == null || !areTracksEquivalent(previous.sortedTracks, tracks)
            val photosChanged = previous == null || !arePhotosEquivalent(previous.sortedPhotos, photos)

            cdDao.updateCdWithTracksAndPhotos(
                cd = prepared,
                tracks = tracks,
                photos = photos,
                updateTracks = tracksChanged,
                updatePhotos = photosChanged
            )

            if (previous != null) {
                val oldCover = previous.cd.localCoverFileName
                val removedCover = oldCover?.takeIf {
                    it.isNotBlank() && it != prepared.localCoverFileName
                }
                val keptPhotoNames = photos.mapTo(HashSet()) { it.fileName }
                val removedPhotos = previous.photos
                    .map { it.fileName }
                    .filter { it.isNotBlank() && it !in keptPhotoNames }

                cleanupUnreferencedMedia(
                    covers = listOfNotNull(removedCover),
                    photos = removedPhotos
                )
            }
            prepared.id
        }
        recordPortfolioSnapshotIfChanged()
        onLibraryMutated()
        return savedId
    }

    suspend fun saveLookupDraftQuickly(
        details: CdLookupDetails,
        condition: CdCondition,
        location: String,
        isWishlist: Boolean = false
    ): Long {
        val entity = CdEntity(
            barcode = details.barcode,
            musicBrainzReleaseId = details.musicBrainzReleaseId,
            musicBrainzReleaseGroupId = details.musicBrainzReleaseGroupId,
            discogsReleaseId = details.discogsReleaseId,
            title = details.title,
            artist = details.artist,
            releaseYear = details.releaseYear,
            releaseDate = details.releaseDate,
            label = details.label,
            catalogNumber = details.catalogNumber,
            country = details.country,
            format = details.format,
            discCount = details.discCount,
            genre = details.genre,
            coverArtUrl = details.primaryCoverArtUrl,
            condition = condition,
            estimatedValue = details.estimatedValue,
            location = location,
            isWishlist = isWishlist
        )
        val tracks = details.tracks.map {
            TrackEntity(
                discNumber = it.discNumber,
                trackNumber = it.trackNumber,
                trackNumberDisplay = it.trackNumberDisplay,
                title = it.title,
                durationMs = it.durationMs
            )
        }
        return saveCd(entity, tracks)
    }

    suspend fun updateRating(id: Long, rating: Int) {
        cdDao.updateRating(id, rating.coerceIn(0, 5), System.currentTimeMillis())
    }

    suspend fun updateCondition(id: Long, condition: CdCondition) {
        cdDao.updateCondition(id, condition, System.currentTimeMillis())
    }

    suspend fun updateSleeveCondition(id: Long, sleeveCondition: CdCondition) {
        cdDao.updateSleeveCondition(id, sleeveCondition, System.currentTimeMillis())
    }

    suspend fun updateRipStatus(id: Long, isRipped: Boolean, ripFormat: String, rippedDate: String?) {
        val cleanFormat = if (isRipped) ripFormat.trim().ifBlank { "FLAC" } else ""
        val cleanDate = if (isRipped) {
            rippedDate?.trim()?.ifBlank { null } ?: LocalDate.now().toString()
        } else {
            null
        }
        cdDao.updateRipStatus(id, isRipped, cleanFormat, cleanDate, System.currentTimeMillis())
    }

    suspend fun updatePurchasePrice(id: Long, purchasePrice: Double?) {
        val sanitized = purchasePrice?.takeIf { it >= 0.0 && !it.isNaN() && !it.isInfinite() }
        cdDao.updatePurchasePrice(id, sanitized, System.currentTimeMillis())
        recordPortfolioSnapshotIfChanged()
    }

    suspend fun updatePurchaseDetails(id: Long, purchaseDate: String?, purchaseStore: String) {
        cdDao.updatePurchaseDetails(
            id = id,
            purchaseDate = purchaseDate?.trim()?.ifBlank { null },
            purchaseStore = purchaseStore.trim(),
            updatedAt = System.currentTimeMillis()
        )
    }

    suspend fun updateEstimatedValue(id: Long, estimatedValue: Double?) {
        val sanitized = estimatedValue?.takeIf { it >= 0.0 && !it.isNaN() && !it.isInfinite() }
        cdDao.updateEstimatedValue(id, sanitized, null, System.currentTimeMillis())
        recordPortfolioSnapshotIfChanged()
    }

    suspend fun updateLocation(id: Long, location: String) {
        cdDao.updateLocation(id, location.trim(), System.currentTimeMillis())
        onLibraryMutated()
    }

    suspend fun updateTags(id: Long, tags: List<String>) {
        val formatted = tags
            .map { it.trim() }
            .filter { it.isNotEmpty() }
            .distinctBy { it.lowercase() }
            .joinToString(", ")
        cdDao.updateTags(id, formatted, System.currentTimeMillis())
    }

    suspend fun updateLoan(id: Long, loanedTo: String, loanedDate: String?) {
        val cleanName = loanedTo.trim()
        val resolvedDate = if (cleanName.isBlank()) {
            null
        } else {
            loanedDate?.trim()?.ifBlank { null } ?: LocalDate.now().toString()
        }
        cdDao.updateLoan(id, cleanName, resolvedDate, System.currentTimeMillis())
    }

    suspend fun recordPlay(id: Long, note: String = "") {
        cdDao.recordPlayWithHistory(id, System.currentTimeMillis(), note)
    }

    suspend fun deletePlayHistoryEntry(entryId: Long, cdId: Long) {
        cdDao.deletePlayHistoryAndDecrement(entryId, cdId, System.currentTimeMillis())
    }

    fun observePlayHistoryForCd(cdId: Long): Flow<List<PlayHistoryEntity>> =
        cdDao.observePlayHistoryForCd(cdId)

    fun observeRecentPlayHistory(): Flow<List<PlayHistoryEntity>> =
        cdDao.observeRecentPlayHistory()

    fun observePortfolioSnapshots(): Flow<List<PortfolioSnapshotEntity>> =
        cdDao.observePortfolioSnapshots()

    suspend fun recordPortfolioSnapshotIfChanged(): Boolean = withContext(Dispatchers.IO) {
        val owned = cdDao.getAllCdsOnly().filter { !it.isWishlist }
        if (owned.isEmpty()) return@withContext false
        val totalSpent = owned.sumOf { it.purchasePrice ?: 0.0 }
        val totalEstimated = owned.sumOf { it.estimatedValue ?: 0.0 }
        val latest = cdDao.getLatestPortfolioSnapshot()
        val now = System.currentTimeMillis()
        val changedEnough = latest == null ||
            latest.ownedCount != owned.size ||
            abs(latest.totalSpent - totalSpent) >= 0.01 ||
            abs(latest.totalEstimatedValue - totalEstimated) >= 0.01
        if (changedEnough) {
            cdDao.insertPortfolioSnapshot(
                PortfolioSnapshotEntity(
                    recordedAtEpochMs = now,
                    ownedCount = owned.size,
                    totalSpent = totalSpent,
                    totalEstimatedValue = totalEstimated
                )
            )
            true
        } else {
            false
        }
    }

    suspend fun moveWishlistToCollection(
        id: Long,
        condition: CdCondition,
        purchasePrice: Double?,
        purchaseDate: String?,
        location: String
    ) {
        val sanitized = purchasePrice?.takeIf { it >= 0.0 && !it.isNaN() && !it.isInfinite() }
        cdDao.moveWishlistToCollection(
            id = id,
            condition = condition,
            purchasePrice = sanitized,
            purchaseDate = purchaseDate?.trim()?.ifBlank { null } ?: LocalDate.now().toString(),
            location = location.trim(),
            updatedAt = System.currentTimeMillis()
        )
        recordPortfolioSnapshotIfChanged()
        onLibraryMutated()
    }

    suspend fun revertWishlistPromotion(
        id: Long,
        previousCondition: CdCondition,
        previousLocation: String
    ) = withContext(Dispatchers.IO) {
        val existing = cdDao.getByIdWithTracks(id) ?: return@withContext
        cdDao.updateCd(
            existing.cd.copy(
                isWishlist = true,
                condition = previousCondition,
                location = previousLocation,
                updatedAtEpochMs = System.currentTimeMillis()
            )
        )
        recordPortfolioSnapshotIfChanged()
        onLibraryMutated()
    }

    // --- Delete & Undo Support ---
    suspend fun deleteCd(id: Long) {
        val snapshot = deleteCdsWithUndoSnapshot(listOf(id), retainPendingUndo = false)
        if (snapshot != null) {
            commitDeletedSnapshot(snapshot)
        }
    }

    suspend fun deleteCdForUndo(id: Long): DeletedCdsSnapshot? {
        return deleteCdsWithUndoSnapshot(listOf(id), retainPendingUndo = true)
    }

    suspend fun bulkDeleteCds(ids: List<Long>) {
        val snapshot = deleteCdsWithUndoSnapshot(ids, retainPendingUndo = false)
        if (snapshot != null) {
            commitDeletedSnapshot(snapshot)
        }
    }

    suspend fun bulkDeleteCdsForUndo(ids: List<Long>): DeletedCdsSnapshot? {
        return deleteCdsWithUndoSnapshot(ids, retainPendingUndo = true)
    }

    suspend fun undoPendingDelete(): Int = withContext(Dispatchers.IO) {
        val snapshot = _pendingUndoDelete.value ?: return@withContext 0
        _pendingUndoDelete.value = null
        restoreDeletedSnapshot(snapshot)
    }

    suspend fun dismissPendingUndoDelete() = withContext(Dispatchers.IO) {
        val snapshot = _pendingUndoDelete.value ?: return@withContext
        _pendingUndoDelete.value = null
        commitDeletedSnapshot(snapshot)
    }

    suspend fun restoreDeletedSnapshot(snapshot: DeletedCdsSnapshot): Int = withContext(Dispatchers.IO) {
        if (snapshot.items.isEmpty()) return@withContext 0
        val historyByIndex = LinkedHashMap<Int, List<PlayHistoryEntity>>()
        snapshot.items.forEachIndexed { idx, item ->
            snapshot.playHistoryByCdId[item.cd.id]?.takeIf { it.isNotEmpty() }?.let { events ->
                historyByIndex[idx] = events
            }
        }
        cdDao.insertBatchWithTracksAndPhotos(snapshot.items, historyByIndex)
        onLibraryMutated()
        snapshot.items.size
    }

    suspend fun commitDeletedSnapshot(snapshot: DeletedCdsSnapshot) = withContext(Dispatchers.IO) {
        val covers = snapshot.items.mapNotNull { it.cd.localCoverFileName?.takeIf(String::isNotBlank) }
        val photos = snapshot.items.flatMap { it.photos }.mapNotNull { it.fileName.takeIf(String::isNotBlank) }
        cleanupUnreferencedMedia(covers, photos)
    }

    private suspend fun deleteCdsWithUndoSnapshot(
        ids: List<Long>,
        retainPendingUndo: Boolean
    ): DeletedCdsSnapshot? = withContext(Dispatchers.IO) {
        val uniqueIds = ids.distinct()
        if (uniqueIds.isEmpty()) return@withContext null

        // If a previous undoable delete was still awaiting dismissal, finalize its file cleanup first
        if (retainPendingUndo) {
            _pendingUndoDelete.value?.let { previous ->
                _pendingUndoDelete.value = null
                commitDeletedSnapshot(previous)
            }
        }

        val (items, history) = cdDao.snapshotAndDeleteCdsTransaction(uniqueIds)
        if (items.isEmpty()) return@withContext null

        val snapshot = DeletedCdsSnapshot(
            items = items,
            playHistoryByCdId = history.groupBy { it.cdId }
        )
        if (retainPendingUndo) {
            _pendingUndoDelete.value = snapshot
        }
        recordPortfolioSnapshotIfChanged()
        onLibraryMutated()
        snapshot
    }

    private suspend fun cleanupUnreferencedMedia(covers: List<String>, photos: List<String>) {
        val orphanCovers = covers.distinct().filter { cdDao.countByLocalCoverFileName(it) == 0 }
        val orphanPhotos = photos.distinct().filter { cdDao.countPhotosByFileName(it) == 0 }
        if (orphanCovers.isNotEmpty() || orphanPhotos.isNotEmpty()) {
            withContext(Dispatchers.IO) {
                orphanCovers.forEach { mediaStore.delete(MediaCategory.COVER, it) }
                orphanPhotos.forEach { mediaStore.delete(MediaCategory.PHOTO, it) }
            }
        }
    }

    // --- Multi-Select Bulk Actions ---
    suspend fun bulkUpdateLocation(ids: List<Long>, location: String) {
        if (ids.isEmpty()) return
        val now = System.currentTimeMillis()
        for (chunk in ids.chunked(900)) {
            cdDao.bulkUpdateLocation(chunk, location.trim(), now)
        }
    }

    suspend fun bulkUpdateCondition(ids: List<Long>, condition: CdCondition) {
        if (ids.isEmpty()) return
        val now = System.currentTimeMillis()
        for (chunk in ids.chunked(900)) {
            cdDao.bulkUpdateCondition(chunk, condition, now)
        }
    }

    suspend fun bulkMarkRipped(ids: List<Long>, isRipped: Boolean, ripFormat: String) {
        if (ids.isEmpty()) return
        val now = System.currentTimeMillis()
        val cleanFormat = if (isRipped) ripFormat.trim().ifBlank { "FLAC" } else ""
        val cleanDate = if (isRipped) LocalDate.now().toString() else null
        for (chunk in ids.chunked(900)) {
            cdDao.bulkUpdateRipStatus(chunk, isRipped, cleanFormat, cleanDate, now)
        }
    }

    suspend fun bulkUpdateWishlist(ids: List<Long>, isWishlist: Boolean) {
        if (ids.isEmpty()) return
        val now = System.currentTimeMillis()
        for (chunk in ids.chunked(500)) {
            cdDao.bulkUpdateWishlist(chunk, isWishlist, now)
        }
        recordPortfolioSnapshotIfChanged()
        onLibraryMutated()
    }

    suspend fun bulkAddTag(ids: List<Long>, tag: String) = withContext(Dispatchers.IO) {
        val cleanTag = tag.trim()
        if (ids.isEmpty() || cleanTag.isEmpty()) return@withContext
        val now = System.currentTimeMillis()
        val updates = mutableListOf<Pair<Long, String>>()
        for (chunk in ids.chunked(500)) {
            val cds = cdDao.getCdsByIds(chunk)
            for (cd in cds) {
                val merged = (cd.parsedTags() + cleanTag)
                    .distinctBy { it.lowercase() }
                    .joinToString(", ")
                updates.add(cd.id to merged)
            }
        }
        if (updates.isNotEmpty()) {
            cdDao.bulkUpdateTagsTransaction(updates, now)
        }
    }

    suspend fun renameOrMergeLocation(oldLocation: String, newLocation: String): Int =
        maintenanceService.renameOrMergeLocation(oldLocation, newLocation)

    suspend fun renameOrMergeTag(oldTag: String, newTag: String?): Int =
        maintenanceService.renameOrMergeTag(oldTag, newTag)

    fun isBatchEnrichmentInProgress(): Boolean = maintenanceService.isBatchEnrichmentInProgress()

    // --- Maintenance & Collector Services (delegated) ---
    suspend fun importFromDiscogsAccount(
        usernameOverride: String? = null,
        includeWantlist: Boolean = true,
        skipDuplicates: Boolean = true,
        restoreMode: RestoreMode = if (skipDuplicates) RestoreMode.SKIP_DUPLICATES else RestoreMode.IMPORT_ALL,
        onProgress: (DriveSyncProgress) -> Unit = {}
    ): Result<ImportResult> = maintenanceService.importFromDiscogsAccount(
        usernameOverride = usernameOverride,
        includeWantlist = includeWantlist,
        skipDuplicates = skipDuplicates,
        restoreMode = restoreMode,
        onProgress = onProgress
    )

    suspend fun fetchAndAttachExtraArtwork(cdId: Long, mbid: String): Result<Int> =
        maintenanceService.fetchAndAttachExtraArtwork(cdId, mbid)

    suspend fun batchRefreshMetadataAndValues(
        refreshMetadata: Boolean = true,
        refreshValues: Boolean = true,
        startAfterCdId: Long = 0L,
        maxDurationMs: Long = Long.MAX_VALUE,
        onCheckpoint: (Long) -> Unit = {},
        onProgress: (DriveSyncProgress) -> Unit = {}
    ): BatchEnrichmentSummary = maintenanceService.batchRefreshMetadataAndValues(
        refreshMetadata = refreshMetadata,
        refreshValues = refreshValues,
        startAfterCdId = startAfterCdId,
        maxDurationMs = maxDurationMs,
        onCheckpoint = onCheckpoint,
        onProgress = onProgress
    )

    suspend fun mergeDuplicateCds(primaryId: Long, duplicateIds: List<Long>): MergeDuplicatesResult =
        maintenanceService.mergeDuplicateCds(primaryId, duplicateIds)

    fun observePendingScans(): Flow<List<PendingScanEntity>> = maintenanceService.observePendingScans()

    suspend fun enqueueOfflineBarcode(
        rawBarcode: String,
        defaultCondition: CdCondition,
        defaultLocation: String
    ): OfflineEnqueueOutcome = maintenanceService.enqueueOfflineBarcode(
        rawBarcode, defaultCondition, defaultLocation
    )

    suspend fun removePendingScan(id: Long) = maintenanceService.removePendingScan(id)

    suspend fun clearPendingScans() = maintenanceService.clearPendingScans()

    suspend fun processOfflineScanQueue(
        onProgress: (DriveSyncProgress) -> Unit = {}
    ): OfflineQueueSyncSummary = maintenanceService.processOfflineScanQueue(onProgress)

    suspend fun getOverdueLoanedCds(overdueDays: Int): List<CdEntity> =
        maintenanceService.getOverdueLoanedCds(overdueDays)

    suspend fun createShareableCollage(
        mode: CollageMode,
        onProgress: (DriveSyncProgress) -> Unit = {}
    ): Pair<Uri, Int> = maintenanceService.createShareableCollage(mode, onProgress)

    suspend fun createShareableNowSpinningCard(cdId: Long): Uri =
        maintenanceService.createShareableNowSpinningCard(cdId)

    suspend fun pushCdToDiscogsCollection(cd: CdEntity): Result<Long> =
        maintenanceService.pushCdToDiscogsCollection(cd)

    suspend fun inspectStorageUsage(): StorageUsageSummary =
        maintenanceService.inspectStorageUsage(_pendingUndoDelete.value)

    suspend fun cleanOrphanMediaAndCache(): StorageCleanResult =
        maintenanceService.cleanOrphanMediaAndCache(_pendingUndoDelete.value)

    // --- Backup, Export & Drive Transfer (delegated) ---
    suspend fun exportJson(): String = backupCoordinator.exportJson()

    suspend fun exportCsv(): String = backupCoordinator.exportCsv()

    suspend fun importJson(content: String, skipDuplicates: Boolean): ImportResult =
        importJson(content, if (skipDuplicates) RestoreMode.SKIP_DUPLICATES else RestoreMode.IMPORT_ALL)

    suspend fun importJson(content: String, restoreMode: RestoreMode): ImportResult =
        backupCoordinator.importJson(content, restoreMode).also {
            if (it.importedCount > 0 || it.updatedCount > 0) recordPortfolioSnapshotIfChanged()
        }

    suspend fun importCsv(content: String, skipDuplicates: Boolean): ImportResult =
        importCsv(content, if (skipDuplicates) RestoreMode.SKIP_DUPLICATES else RestoreMode.IMPORT_ALL)

    suspend fun importCsv(content: String, restoreMode: RestoreMode): ImportResult =
        backupCoordinator.importCsv(content, restoreMode).also {
            if (it.importedCount > 0 || it.updatedCount > 0) recordPortfolioSnapshotIfChanged()
        }

    suspend fun ensureAllCoverArtCached(
        onProgress: (DriveSyncProgress) -> Unit = {}
    ): List<CdWithTracks> = backupCoordinator.ensureAllCoverArtCached(onProgress)

    suspend fun exportCatalogPdfToStream(
        outputStream: OutputStream,
        onProgress: (DriveSyncProgress) -> Unit = {}
    ): Int = backupCoordinator.exportCatalogPdfToStream(outputStream, onProgress)

    suspend fun createShareablePdfReport(
        fileName: String,
        onProgress: (DriveSyncProgress) -> Unit = {}
    ): Pair<Uri, Int> = backupCoordinator.createShareablePdfReport(fileName, onProgress)

    suspend fun exportFullZipToStream(
        outputStream: OutputStream,
        onProgress: (DriveSyncProgress) -> Unit = {}
    ): ZipExportSummary = backupCoordinator.exportFullZipToStream(outputStream, onProgress)

    suspend fun createShareableZipBackup(
        fileName: String,
        onProgress: (DriveSyncProgress) -> Unit = {}
    ): Pair<Uri, ZipExportSummary> = backupCoordinator.createShareableZipBackup(fileName, onProgress)

    suspend fun importFullZipFromStream(
        inputStream: InputStream,
        skipDuplicates: Boolean
    ): ImportResult = importFullZipFromStream(
        inputStream = inputStream,
        restoreMode = if (skipDuplicates) RestoreMode.SKIP_DUPLICATES else RestoreMode.IMPORT_ALL
    )

    suspend fun importFullZipFromStream(
        inputStream: InputStream,
        restoreMode: RestoreMode
    ): ImportResult = backupCoordinator.importFullZipFromStream(inputStream, restoreMode).also {
        if (it.importedCount > 0 || it.updatedCount > 0) recordPortfolioSnapshotIfChanged()
    }

    suspend fun uploadAllToGoogleDrive(
        accessToken: String,
        allowOverwriteWithEmpty: Boolean = false,
        onProgress: (DriveSyncProgress) -> Unit = {}
    ): DriveUploadSummary = backupCoordinator.uploadAllToGoogleDrive(
        accessToken = accessToken,
        allowOverwriteWithEmpty = allowOverwriteWithEmpty,
        onProgress = onProgress
    )

    suspend fun restoreFromGoogleDrive(
        accessToken: String,
        skipDuplicates: Boolean,
        onProgress: (DriveSyncProgress) -> Unit = {}
    ): ImportResult = restoreFromGoogleDrive(
        accessToken = accessToken,
        restoreMode = if (skipDuplicates) RestoreMode.SKIP_DUPLICATES else RestoreMode.IMPORT_ALL,
        onProgress = onProgress
    )

    suspend fun restoreFromGoogleDrive(
        accessToken: String,
        restoreMode: RestoreMode,
        onProgress: (DriveSyncProgress) -> Unit = {}
    ): ImportResult = backupCoordinator.restoreFromGoogleDrive(
        accessToken = accessToken,
        restoreMode = restoreMode,
        onProgress = onProgress
    ).also {
        if (it.importedCount > 0 || it.updatedCount > 0) recordPortfolioSnapshotIfChanged()
    }

    private fun areTracksEquivalent(existing: List<TrackEntity>, incoming: List<TrackEntity>): Boolean {
        if (existing.size != incoming.size) return false
        for (i in existing.indices) {
            val a = existing[i]
            val b = incoming[i]
            if (a.discNumber != b.discNumber ||
                a.trackNumber != b.trackNumber ||
                a.trackNumberDisplay != b.trackNumberDisplay ||
                a.title != b.title ||
                a.durationMs != b.durationMs
            ) {
                return false
            }
        }
        return true
    }

    private fun arePhotosEquivalent(existing: List<CdPhotoEntity>, incoming: List<CdPhotoEntity>): Boolean {
        if (existing.size != incoming.size) return false
        for (i in existing.indices) {
            val a = existing[i]
            val b = incoming[i]
            if (a.fileName != b.fileName || a.caption != b.caption) {
                return false
            }
        }
        return true
    }

    companion object {
        private val FTS_TOKEN_SPLIT = Regex("[^\\p{L}\\p{N}]+")

        internal fun buildFtsPrefixQuery(raw: String): String? {
            val tokens = raw.trim()
                .split(FTS_TOKEN_SPLIT)
                .filter { it.isNotEmpty() }
            if (tokens.isEmpty()) return null
            return tokens.joinToString(" ") { "$it*" }
        }
    }
}
