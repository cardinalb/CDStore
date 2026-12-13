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

/**
 * Primary data-layer facade consumed by ViewModels, WorkManager workers, and home-screen widgets.
 *
 * Architecture:
 * - Directly owns core Room CRUD, reactive collection `Flow`s, FTS4 track search, single/bulk
 *   field updates, portfolio valuation snapshots, and two-phase undoable deletes with deferred
 *   on-disk media cleanup.
 * - Composes three specialized domain collaborators to keep responsibilities modular:
 *   - [CatalogLookupService] — MusicBrainz -> Discogs catalog search and Discogs valuation refresh.
 *   - [BackupTransferCoordinator] — JSON/CSV/PDF/ZIP/Google Drive export & import and cover caching.
 *   - [LibraryMaintenanceService] — Discogs collection sync, resumable batch enrichment, duplicate
 *     merging, shelf/tag global rename, offline barcode queue, shareable graphics, and storage audit.
 * - Accepts [PreferencesGateway] and [MediaStoreGateway] interfaces so the repository and its
 *   collaborators can be unit-tested on the JVM without Android framework dependencies.
 *
 * @property onLibraryMutated Callback triggered after library-mutating writes (e.g., to refresh
 * home-screen widgets or dirty-backup indicators).
 */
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

    /**
     * Holds the most recent undoable delete snapshot while an Undo snackbar is visible; its
     * referenced media files remain on disk until dismissed, superseded, or restored.
     */
    private val _pendingUndoDelete = MutableStateFlow<DeletedCdsSnapshot?>(null)
    val pendingUndoDelete: StateFlow<DeletedCdsSnapshot?> = _pendingUndoDelete.asStateFlow()

    // --- Collection Observations & Queries ---
    fun observeAllCds(): Flow<List<CdWithTracks>> = cdDao.observeAllWithTracks()

    fun observeAllSummaries(): Flow<List<CdSummary>> = cdDao.observeAllSummaries()

    fun observeAllCdsOnly(): Flow<List<CdEntity>> = cdDao.observeAllCdsOnly()

    fun observeBackupCounts(): Flow<BackupCountsRow> = cdDao.observeBackupCounts()

    fun observeCdById(id: Long): Flow<CdWithTracks?> = cdDao.observeByIdWithTracks(id)

    /**
     * Returns the IDs of CDs containing a track whose title matches [query].
     *
     * Queries the SQLite FTS4 index first using prefix tokens (`buildFtsPrefixQuery`). Falls back
     * to a case-insensitive substring (`INSTR`) scan only if FTS fails or if [query] contains
     * non-ASCII characters (where SQLite's default ASCII tokenizer may miss diacritic matches).
     */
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

    /**
     * Returns the subset of [mbids] already present in the local library, ignoring synthetic
     * `"discogs:..."` candidate keys and chunking SQL `IN` clauses to stay under SQLite's 999
     * bind-parameter limit.
     */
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

    /**
     * Observes the unique, trimmed, case-insensitively deduplicated and alphabetically sorted list
     * of tags across all CDs (splitting each CD's comma-separated `tags` column).
     */
    fun observeDistinctTags(): Flow<List<String>> = cdDao.observeRawTags().map { rawList ->
        rawList
            .flatMap { it.split(",") }
            .map { it.trim() }
            .filter { it.isNotEmpty() }
            .distinctBy { it.lowercase() }
            .sortedBy { it.lowercase() }
    }

    suspend fun getCdById(id: Long): CdWithTracks? = cdDao.getByIdWithTracks(id)

    /** Finds existing CDs matching [rawBarcode] after UPC/EAN normalization. */
    suspend fun findDuplicatesByBarcode(rawBarcode: String): List<CdEntity> {
        val normalized = BarcodeUtils.normalizeForComparison(rawBarcode)
        if (normalized.isEmpty()) return emptyList()
        return cdDao.findByNormalizedBarcode(normalized)
    }

    /**
     * Finds potential duplicate CDs matching any combination of [musicBrainzReleaseId],
     * normalized [rawBarcode], or exact [title]+[artist].
     *
     * Results are deduplicated by CD ID in match-priority order and optionally exclude [excludeCdId]
     * (useful when editing an existing entry).
     */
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

    /**
     * Refreshes [cd]'s Discogs estimated market value and, when a currency-matching valuation was
     * saved, appends a portfolio snapshot if totals changed and triggers [onLibraryMutated].
     */
    suspend fun refreshDiscogsEstimatedValue(cd: CdEntity): Result<DiscogsValueEstimate?> {
        val result = lookupService.refreshDiscogsEstimatedValue(cd)
        if (result.getOrNull()?.let { !it.currencyMismatch } == true) {
            recordPortfolioSnapshotIfChanged()
            onLibraryMutated()
        }
        return result
    }

    // --- CD Save & Field Updates ---

    /**
     * Inserts a new CD (`cd.id == 0L`) or updates an existing CD along with its [tracks] and [photos].
     *
     * Sanitizes barcode, HTTPS cover URL, whitespace, tags, rating (`0..5`), and `discCount` (`>= 1`),
     * and caches remote cover art locally if not already on disk. On updates, diffs tracks and photos
     * so unchanged child tables (and the tracks FTS4 index) are not needlessly rewritten, then
     * deletes any replaced cover or removed photo files that have no remaining DB references.
     *
     * @return Persisted database ID of the saved CD.
     */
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
            // Skip child-table delete+reinsert when tracks/photos didn't change (avoids extra writes & FTS churn).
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

    /**
     * Converts a remote [CdLookupDetails] payload directly into a persisted CD and tracklist via
     * [saveCd], used for quick-add scanning and offline scan queue auto-resolution.
     */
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

    /**
     * Updates digital rip status; when [isRipped] is `true`, defaults blank format to `"FLAC"` and
     * blank date to today, and clears both fields when marked unripped.
     */
    suspend fun updateRipStatus(id: Long, isRipped: Boolean, ripFormat: String, rippedDate: String?) {
        val cleanFormat = if (isRipped) ripFormat.trim().ifBlank { "FLAC" } else ""
        val cleanDate = if (isRipped) {
            rippedDate?.trim()?.ifBlank { null } ?: LocalDate.now().toString()
        } else {
            null
        }
        cdDao.updateRipStatus(id, isRipped, cleanFormat, cleanDate, System.currentTimeMillis())
    }

    /** Updates purchase price (rejecting negative, NaN, or infinite values) and refreshes portfolio history. */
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

    /** Manually sets estimated value (rejecting negative/non-finite values) and refreshes portfolio history. */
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

    /**
     * Records or clears a loan; blank [loanedTo] clears `loanedDate`, while a non-blank borrower
     * defaults a missing [loanedDate] to today's ISO date.
     */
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

    /**
     * Appends a [PortfolioSnapshotEntity] when the owned (non-wishlist) library is non-empty and
     * either the owned count changed or total spent / estimated value shifted by at least `0.01`
     * (filtering out floating-point rounding noise).
     *
     * @return `true` if a new snapshot row was inserted.
     */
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

    /** Promotes a wishlist entry into the owned collection, defaulting blank [purchaseDate] to today. */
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

    /** Undoes a recent [moveWishlistToCollection], restoring wishlist status, condition, and shelf. */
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

    /** Permanently deletes a single CD and immediately cleans up its unreferenced media files. */
    suspend fun deleteCd(id: Long) {
        val snapshot = deleteCdsWithUndoSnapshot(listOf(id), retainPendingUndo = false)
        if (snapshot != null) {
            commitDeletedSnapshot(snapshot)
        }
    }

    /**
     * Deletes a single CD from Room while retaining its [DeletedCdsSnapshot] in [pendingUndoDelete]
     * and deferring cover/photo file removal until [dismissPendingUndoDelete] or another undoable
     * delete runs.
     */
    suspend fun deleteCdForUndo(id: Long): DeletedCdsSnapshot? {
        return deleteCdsWithUndoSnapshot(listOf(id), retainPendingUndo = true)
    }

    /** Permanently deletes multiple CDs and immediately cleans up their unreferenced media files. */
    suspend fun bulkDeleteCds(ids: List<Long>) {
        val snapshot = deleteCdsWithUndoSnapshot(ids, retainPendingUndo = false)
        if (snapshot != null) {
            commitDeletedSnapshot(snapshot)
        }
    }

    /** Deletes multiple CDs from Room while retaining an undoable snapshot in [pendingUndoDelete]. */
    suspend fun bulkDeleteCdsForUndo(ids: List<Long>): DeletedCdsSnapshot? {
        return deleteCdsWithUndoSnapshot(ids, retainPendingUndo = true)
    }

    /** Restores the active [pendingUndoDelete] snapshot (if any) back into Room and clears the pending state. */
    suspend fun undoPendingDelete(): Int = withContext(Dispatchers.IO) {
        val snapshot = _pendingUndoDelete.value ?: return@withContext 0
        _pendingUndoDelete.value = null
        restoreDeletedSnapshot(snapshot)
    }

    /** Finalizes the active [pendingUndoDelete] by deleting any now-unreferenced media files from disk. */
    suspend fun dismissPendingUndoDelete() = withContext(Dispatchers.IO) {
        val snapshot = _pendingUndoDelete.value ?: return@withContext
        _pendingUndoDelete.value = null
        commitDeletedSnapshot(snapshot)
    }

    /** Re-inserts every CD, tracklist, photo record, and play-history event captured in [snapshot]. */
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

    /** Deletes cover and photo files from [snapshot] that are no longer referenced by any remaining CD. */
    suspend fun commitDeletedSnapshot(snapshot: DeletedCdsSnapshot) = withContext(Dispatchers.IO) {
        val covers = snapshot.items.mapNotNull { it.cd.localCoverFileName?.takeIf(String::isNotBlank) }
        val photos = snapshot.items.flatMap { it.photos }.mapNotNull { it.fileName.takeIf(String::isNotBlank) }
        cleanupUnreferencedMedia(covers, photos)
    }

    /**
     * Atomically snapshots and removes [ids] (plus tracks, photos, and play history) from Room.
     *
     * When [retainPendingUndo] is `true`, any previously buffered undo snapshot is committed first
     * so its media files don't leak, and the new snapshot is stored in [_pendingUndoDelete].
     */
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

    /**
     * Reference-counted media deletion: only removes [covers] and [photos] from [mediaStore] when
     * zero remaining DB rows reference those file names (protecting shared covers/photos).
     */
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
    // Bulk SQL queries chunk ID lists (900 or 500 per batch) to stay under SQLite's bind-variable limit (999).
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

    /** Audits storage usage while passing the active undo snapshot so its files aren't flagged as orphans. */
    suspend fun inspectStorageUsage(): StorageUsageSummary =
        maintenanceService.inspectStorageUsage(_pendingUndoDelete.value)

    /** Deletes unreferenced media & caches while protecting files held by the active undo snapshot. */
    suspend fun cleanOrphanMediaAndCache(): StorageCleanResult =
        maintenanceService.cleanOrphanMediaAndCache(_pendingUndoDelete.value)

    // --- Backup, Export & Drive Transfer (delegated) ---
    // Import entry points record a portfolio snapshot whenever rows were inserted or merged.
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

    /** Structural equality check for tracks ignoring database IDs so unchanged edits skip rewriting `tracks`. */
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

    /** Structural equality check for photo records ignoring database IDs/timestamps. */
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
        /** Splits user queries on non-letter/non-digit characters so FTS4 operator punctuation cannot cause syntax errors. */
        private val FTS_TOKEN_SPLIT = Regex("[^\\p{L}\\p{N}]+")

        /**
         * Builds a safe SQLite FTS4 prefix-match query (e.g., `"dark side"` -> `"dark* side*"`),
         * returning `null` if [raw] contains no alphanumeric tokens.
         */
        internal fun buildFtsPrefixQuery(raw: String): String? {
            val tokens = raw.trim()
                .split(FTS_TOKEN_SPLIT)
                .filter { it.isNotEmpty() }
            if (tokens.isEmpty()) return null
            return tokens.joinToString(" ") { "$it*" }
        }
    }
}
