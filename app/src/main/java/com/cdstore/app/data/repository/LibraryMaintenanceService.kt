// Copyright 2026 Paul Shaw
// SPDX-License-Identifier: Apache-2.0

package com.cdstore.app.data.repository

import android.net.Uri
import com.cdstore.app.data.backup.CollageGenerator
import com.cdstore.app.data.backup.CollageMode
import com.cdstore.app.data.backup.DriveSyncProgress
import com.cdstore.app.data.backup.ImportResult
import com.cdstore.app.data.backup.ParsedBackupResult
import com.cdstore.app.data.backup.RestoreMode
import com.cdstore.app.data.local.CdCondition
import com.cdstore.app.data.local.CdDao
import com.cdstore.app.data.local.CdEntity
import com.cdstore.app.data.local.CdPhotoEntity
import com.cdstore.app.data.local.PendingScanEntity
import com.cdstore.app.data.local.TrackEntity
import com.cdstore.app.data.media.FileMediaStorage
import com.cdstore.app.data.media.MediaCategory
import com.cdstore.app.data.remote.BarcodeUtils
import com.cdstore.app.data.remote.CdLookupDetails
import com.cdstore.app.data.remote.DiscogsClient
import com.cdstore.app.data.remote.MusicBrainzClient
import com.cdstore.app.util.DateUtils
import com.cdstore.app.util.UrlSafety
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.async
import kotlinx.coroutines.awaitAll
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.withContext
import java.time.LocalDate
import java.time.temporal.ChronoUnit
import java.util.concurrent.atomic.AtomicBoolean

/**
 * Handles collector and background maintenance workflows delegated by [CdRepository]:
 * - Discogs account import & collection push
 * - Cover Art Archive extra artwork downloads
 * - Single-flight, checkpointed, time-budgeted batch metadata & valuation enrichment
 * - Smart duplicate CD merging with atomic play-history reassignment and cover cleanup
 * - Global shelf (`location`) and tag rename/merge operations
 * - Offline store-mode barcode scan queue ingestion and remote resolution
 * - Overdue loan detection, shareable collage / Now Spinning card generation, and orphan media cleanup
 */
class LibraryMaintenanceService(
    private val cdDao: CdDao,
    private val musicBrainzClient: MusicBrainzClient,
    private val discogsClient: DiscogsClient,
    private val lookupService: CatalogLookupService,
    private val backupCoordinator: BackupTransferCoordinator,
    private val mediaStore: MediaStoreGateway,
    private val preferences: PreferencesGateway,
    private val saveLookupDraftQuickly: suspend (CdLookupDetails, CdCondition, String, Boolean) -> Long,
    private val recordPortfolioSnapshotIfChanged: suspend () -> Boolean,
    private val onLibraryMutated: () -> Unit
) {
    /** Single-flight mutex preventing overlapping UI-triggered and WorkManager batch enrichment runs. */
    private val batchEnrichmentRunning = AtomicBoolean(false)

    /** Returns `true` while [batchRefreshMetadataAndValues] is actively executing. */
    fun isBatchEnrichmentInProgress(): Boolean = batchEnrichmentRunning.get()

    // --- Discogs Account Import & Extra Artwork ---

    /**
     * Fetches the authenticated user's Discogs collection (and optionally wantlist) and ingests it
     * through [BackupTransferCoordinator.importParsedBackup] so standard deduplication and smart
     * merge rules apply.
     */
    suspend fun importFromDiscogsAccount(
        usernameOverride: String? = null,
        includeWantlist: Boolean = true,
        skipDuplicates: Boolean = true,
        restoreMode: RestoreMode = if (skipDuplicates) RestoreMode.SKIP_DUPLICATES else RestoreMode.IMPORT_ALL,
        onProgress: (DriveSyncProgress) -> Unit = {}
    ): Result<ImportResult> = withContext(Dispatchers.IO) {
        val token = preferences.getDiscogsToken()
        val fetched = discogsClient.fetchUserCollectionAndWantlist(
            token = token,
            usernameOverride = usernameOverride,
            includeWantlist = includeWantlist,
            onProgress = { msg -> onProgress(DriveSyncProgress(0, 1, msg)) }
        )
        fetched.mapCatching { items ->
            onProgress(DriveSyncProgress(0, 1, "Saving ${items.size} Discogs releases to library..."))
            val result = backupCoordinator.importParsedBackup(
                parsed = ParsedBackupResult(items = items, failedRows = 0),
                restoreMode = restoreMode
            )
            recordPortfolioSnapshotIfChanged()
            result
        }
    }

    /**
     * Downloads up to 4 supplementary images (back cover, booklet, disc, etc.) from the
     * MusicBrainz Cover Art Archive for [mbid] and attaches them as [CdPhotoEntity] rows on [cdId].
     *
     * Duplicate artwork captions (e.g., multiple "Booklet" scans) are disambiguated with numeric
     * suffixes (`"Booklet 2"`, `"Booklet 3"`, ...).
     *
     * @return Number of new photos saved and inserted.
     */
    suspend fun fetchAndAttachExtraArtwork(cdId: Long, mbid: String): Result<Int> =
        withContext(Dispatchers.IO) {
            val extraResult = musicBrainzClient.fetchExtraCoverArt(mbid, maxImages = 4)
            extraResult.mapCatching { artworks ->
                if (artworks.isEmpty()) return@mapCatching 0
                val existingCaptions = cdDao.getPhotosForCd(cdId)
                    .map { it.caption.lowercase() }
                    .toMutableSet()
                // Download up to 4 supplementary artwork files concurrently, then assign captions in
                // original artwork order so disambiguated suffixes ("Booklet 2", ...) stay deterministic.
                val downloadedFiles = coroutineScope {
                    artworks.map { art ->
                        async(Dispatchers.IO) {
                            currentCoroutineContext().ensureActive()
                            art to mediaStore.downloadImageAsPhoto(art.imageUrl)
                        }
                    }.awaitAll()
                }
                val newPhotos = mutableListOf<CdPhotoEntity>()
                for ((art, savedFile) in downloadedFiles) {
                    if (savedFile == null) continue
                    var caption = art.typeLabel
                    if (caption.lowercase() in existingCaptions) {
                        var suffix = 2
                        while ("$caption $suffix".lowercase() in existingCaptions) suffix++
                        caption = "$caption $suffix"
                    }
                    existingCaptions.add(caption.lowercase())
                    newPhotos.add(
                        CdPhotoEntity(
                            cdId = cdId,
                            fileName = savedFile,
                            caption = caption,
                            addedAtEpochMs = System.currentTimeMillis()
                        )
                    )
                }
                if (newPhotos.isNotEmpty()) {
                    cdDao.insertPhotos(newPhotos)
                }
                newPhotos.size
            }
        }

    // --- Resumable Batch Metadata & Value Enrichment ---

    /**
     * Enriches owned (non-wishlist) CDs in ascending ID order with missing MusicBrainz metadata,
     * tracklists, cached cover art, and/or Discogs market valuations.
     *
     * Concurrency & resumability invariants:
     * - Guarded by [batchEnrichmentRunning] (single-flight): concurrent callers return an empty
     *   summary immediately rather than racing on remote rate limits or checkpoints.
     * - Checkpoints progress via [onCheckpoint] after each processed CD ID and stops cleanly when
     *   [maxDurationMs] elapses (returning `reachedTimeBudget = true`), allowing WorkManager jobs
     *   to resume via [startAfterCdId] on the next window. Resets the checkpoint to `0L` once a
     *   full pass completes.
     * - Metadata enrichment is strictly non-destructive: only blank/null fields and missing
     *   tracklists are backfilled.
     * - Cover caching runs with bounded concurrency via [BackupTransferCoordinator.downloadMissingCovers],
     *   while MusicBrainz/Discogs API calls run sequentially to respect upstream rate limits.
     */
    suspend fun batchRefreshMetadataAndValues(
        refreshMetadata: Boolean = true,
        refreshValues: Boolean = true,
        startAfterCdId: Long = 0L,
        maxDurationMs: Long = Long.MAX_VALUE,
        onCheckpoint: (Long) -> Unit = {},
        onProgress: (DriveSyncProgress) -> Unit = {}
    ): BatchEnrichmentSummary = withContext(Dispatchers.IO) {
        if (!batchEnrichmentRunning.compareAndSet(false, true)) {
            return@withContext BatchEnrichmentSummary()
        }
        try {
            val startTimeMs = System.currentTimeMillis()
            val owned = cdDao.getAllCdsOnly()
                .filter { !it.isWishlist }
                .sortedBy { it.id }
            if (owned.isEmpty()) return@withContext BatchEnrichmentSummary()

            // Wrap back to the start if every CD past the saved checkpoint has already been processed or deleted.
            val effectiveStartId = if (owned.any { it.id > startAfterCdId }) startAfterCdId else 0L
            val scopedOwned = if (effectiveStartId > 0L) {
                owned.filter { it.id > effectiveStartId }
            } else {
                owned
            }

            var metadataUpdated = 0
            var tracksAdded = 0
            var valuesUpdated = 0
            var timedOut = false
            var lastProcessedId = effectiveStartId

            val token = preferences.getDiscogsToken()
            val canRefreshValues = refreshValues && token.isNotBlank()

            // Single aggregate query eliminates N+1 countTracksForCd calls on large collections
            val cdIdsWithTracks = if (refreshMetadata) {
                cdDao.getCdIdsWithTracks().toHashSet()
            } else {
                emptySet()
            }

            val metadataTargets = if (refreshMetadata) {
                scopedOwned.filter { cd ->
                    val missingFields = cd.genre.isNullOrBlank() ||
                        cd.coverArtUrl.isNullOrBlank() ||
                        cd.label.isNullOrBlank() ||
                        cd.id !in cdIdsWithTracks
                    missingFields && (!cd.musicBrainzReleaseId.isNullOrBlank() || cd.barcode.isNotBlank())
                }
            } else {
                emptyList()
            }

            val valueTargets = if (canRefreshValues) scopedOwned else emptyList()
            val totalSteps = metadataTargets.size + valueTargets.size
            var step = 0

            for (cd in metadataTargets) {
                currentCoroutineContext().ensureActive()
                if (System.currentTimeMillis() - startTimeMs >= maxDurationMs) {
                    timedOut = true
                    break
                }
                onProgress(
                    DriveSyncProgress(
                        completedSteps = step,
                        totalSteps = totalSteps.coerceAtLeast(1),
                        message = "Enriching metadata: ${cd.title} (${step + 1}/${totalSteps.coerceAtLeast(1)})..."
                    )
                )
                step++
                val mbid = cd.musicBrainzReleaseId?.takeIf(String::isNotBlank)
                    ?: cd.barcode.takeIf(String::isNotBlank)?.let {
                        musicBrainzClient.searchByBarcode(it).getOrNull()?.firstOrNull()?.mbid
                    }
                if (!mbid.isNullOrBlank()) {
                    val details = musicBrainzClient.getReleaseDetails(mbid, cd.barcode).getOrNull()
                    if (details != null) {
                        val safeCover = UrlSafety.sanitizeHttpsUrl(details.primaryCoverArtUrl)
                        cdDao.updateEnrichedMetadata(
                            id = cd.id,
                            genre = details.genre?.takeIf { cd.genre.isNullOrBlank() },
                            label = details.label?.takeIf { cd.label.isNullOrBlank() },
                            catalogNumber = details.catalogNumber?.takeIf { cd.catalogNumber.isNullOrBlank() },
                            releaseYear = details.releaseYear?.takeIf { cd.releaseYear == null },
                            releaseDate = details.releaseDate?.takeIf { cd.releaseDate.isNullOrBlank() },
                            country = details.country?.takeIf { cd.country.isNullOrBlank() },
                            coverArtUrl = safeCover?.takeIf { cd.coverArtUrl.isNullOrBlank() },
                            mbid = details.musicBrainzReleaseId?.takeIf { cd.musicBrainzReleaseId.isNullOrBlank() },
                            updatedAt = System.currentTimeMillis()
                        )
                        metadataUpdated++

                        if (details.tracks.isNotEmpty() && cd.id !in cdIdsWithTracks) {
                            cdDao.insertTracks(
                                details.tracks.map { t ->
                                    TrackEntity(
                                        cdId = cd.id,
                                        discNumber = t.discNumber,
                                        trackNumber = t.trackNumber,
                                        trackNumberDisplay = t.trackNumberDisplay,
                                        title = t.title,
                                        durationMs = t.durationMs
                                    )
                                }
                            )
                            tracksAdded++
                        }
                    }
                }
                lastProcessedId = maxOf(lastProcessedId, cd.id)
                onCheckpoint(lastProcessedId)
            }

            // Only re-query Room if metadata enrichment actually added new URLs/MBIDs; otherwise reuse loaded rows.
            val refreshedAllCds = if (metadataUpdated > 0 && !timedOut) {
                cdDao.getAllCdsOnly()
            } else {
                null
            }
            val coversCached = if (refreshMetadata && !timedOut) {
                currentCoroutineContext().ensureActive()
                backupCoordinator.downloadMissingCovers(refreshedAllCds ?: owned, onProgress)
            } else {
                0
            }

            if (!timedOut) {
                val refreshedValueTargets = if (canRefreshValues && refreshedAllCds != null) {
                    val refreshedById = refreshedAllCds.associateBy { it.id }
                    valueTargets.map { refreshedById[it.id] ?: it }
                } else {
                    valueTargets
                }
                for (cd in refreshedValueTargets) {
                    currentCoroutineContext().ensureActive()
                    if (System.currentTimeMillis() - startTimeMs >= maxDurationMs) {
                        timedOut = true
                        break
                    }
                    onProgress(
                        DriveSyncProgress(
                            completedSteps = step,
                            totalSteps = totalSteps.coerceAtLeast(1),
                            message = "Refreshing Discogs value: ${cd.title} (${step + 1}/${totalSteps.coerceAtLeast(1)})..."
                        )
                    )
                    step++
                    val result = lookupService.refreshDiscogsEstimatedValue(cd)
                    if (result.getOrNull()?.let { !it.currencyMismatch } == true) {
                        valuesUpdated++
                    }
                    lastProcessedId = maxOf(lastProcessedId, cd.id)
                    onCheckpoint(lastProcessedId)
                }
            }

            if (!timedOut) {
                // Full pass finished within budget: clear checkpoint so the next scheduled run starts from the beginning.
                onCheckpoint(0L)
            }

            recordPortfolioSnapshotIfChanged()
            if (metadataUpdated > 0 || coversCached > 0 || valuesUpdated > 0) {
                onLibraryMutated()
            }

            BatchEnrichmentSummary(
                metadataUpdatedCount = metadataUpdated,
                tracksAddedCount = tracksAdded,
                coversCachedCount = coversCached,
                valuesUpdatedCount = valuesUpdated,
                reachedTimeBudget = timedOut
            )
        } finally {
            batchEnrichmentRunning.set(false)
        }
    }

    // --- Duplicate CD Merging ---

    /**
     * Merges redundant duplicate CD entries into [primaryId], preserving the richest metadata,
     * summing play counts, combining tags, photos, and play history, and cleaning up orphaned media.
     *
     * Smart merge rules:
     * - Scalar metadata and collector fields keep [primaryId]'s existing non-blank/specified values
     *   and backfill missing fields from each secondary in order.
     * - `rating` keeps the highest value, `playCount` sums across all copies, `lastPlayedEpochMs`
     *   keeps the latest spin, and `addedAtEpochMs` keeps the earliest acquisition timestamp.
     * - `tags` are unioned case-insensitively; non-blank `notes` are deduplicated and joined;
     *   `tracks` keep the primary's tracklist (or fall back to the longest secondary tracklist);
     *   `photos` are combined and deduplicated by file name.
     * - Database reassignment of play history, primary update, and duplicate deletion run atomically,
     *   after which unreferenced secondary covers are removed from disk.
     */
    suspend fun mergeDuplicateCds(
        primaryId: Long,
        duplicateIds: List<Long>
    ): MergeDuplicatesResult = withContext(Dispatchers.IO) {
        val secondaryIds = duplicateIds.filter { it != primaryId }.distinct()
        if (secondaryIds.isEmpty()) {
            return@withContext MergeDuplicatesResult(primaryId, 0, 0)
        }

        val allIds = listOf(primaryId) + secondaryIds
        // Chunk IN-clause lookups to stay comfortably under SQLite's bind-variable limit (999).
        val loaded = allIds.chunked(500)
            .flatMap { cdDao.getAllWithTracksByIds(it) }
            .associateBy { it.cd.id }
        val primary = loaded[primaryId]
            ?: throw IllegalArgumentException("Primary CD not found")
        val secondaries = secondaryIds.mapNotNull { loaded[it] }
        if (secondaries.isEmpty()) {
            return@withContext MergeDuplicatesResult(primaryId, 0, 0)
        }

        val allCopies = listOf(primary) + secondaries
        var mergedCd = primary.cd

        for (copy in secondaries) {
            val other = copy.cd
            mergedCd = mergedCd.copy(
                barcode = mergedCd.barcode.ifBlank { other.barcode },
                normalizedBarcode = mergedCd.normalizedBarcode.ifBlank { other.normalizedBarcode },
                musicBrainzReleaseId = mergedCd.musicBrainzReleaseId ?: other.musicBrainzReleaseId,
                musicBrainzReleaseGroupId = mergedCd.musicBrainzReleaseGroupId ?: other.musicBrainzReleaseGroupId,
                discogsReleaseId = mergedCd.discogsReleaseId ?: other.discogsReleaseId,
                releaseYear = mergedCd.releaseYear ?: other.releaseYear,
                releaseDate = mergedCd.releaseDate ?: other.releaseDate,
                label = mergedCd.label ?: other.label,
                catalogNumber = mergedCd.catalogNumber ?: other.catalogNumber,
                country = mergedCd.country ?: other.country,
                genre = mergedCd.genre ?: other.genre,
                coverArtUrl = mergedCd.coverArtUrl ?: other.coverArtUrl,
                localCoverFileName = mergedCd.localCoverFileName ?: other.localCoverFileName,
                condition = if (mergedCd.condition != CdCondition.UNSPECIFIED) mergedCd.condition else other.condition,
                sleeveCondition = if (mergedCd.sleeveCondition != CdCondition.UNSPECIFIED) mergedCd.sleeveCondition else other.sleeveCondition,
                packagingType = mergedCd.packagingType.ifBlank { other.packagingType },
                matrixRunout = mergedCd.matrixRunout.ifBlank { other.matrixRunout },
                ifpiCode = mergedCd.ifpiCode.ifBlank { other.ifpiCode },
                isRipped = mergedCd.isRipped || other.isRipped,
                ripFormat = mergedCd.ripFormat.ifBlank { other.ripFormat },
                rippedDate = mergedCd.rippedDate ?: other.rippedDate,
                purchasePrice = mergedCd.purchasePrice ?: other.purchasePrice,
                purchaseDate = mergedCd.purchaseDate ?: other.purchaseDate,
                purchaseStore = mergedCd.purchaseStore.ifBlank { other.purchaseStore },
                estimatedValue = mergedCd.estimatedValue ?: other.estimatedValue,
                rating = maxOf(mergedCd.rating, other.rating),
                location = mergedCd.location.ifBlank { other.location },
                loanedTo = mergedCd.loanedTo.ifBlank { other.loanedTo },
                loanedDate = mergedCd.loanedDate ?: other.loanedDate
            )
        }

        val combinedTags = allCopies
            .flatMap { it.cd.parsedTags() }
            .distinctBy { it.lowercase() }
            .joinToString(", ")

        val combinedNotes = allCopies
            .map { it.cd.notes.trim() }
            .filter { it.isNotEmpty() }
            .distinct()
            .joinToString("\n\n")

        val totalPlays = allCopies.sumOf { it.cd.playCount }
        val latestPlayed = allCopies.mapNotNull { it.cd.lastPlayedEpochMs }.maxOrNull()
        val earliestAdded = allCopies.minOf { it.cd.addedAtEpochMs }

        mergedCd = mergedCd.copy(
            tags = combinedTags,
            notes = combinedNotes,
            playCount = totalPlays,
            lastPlayedEpochMs = latestPlayed,
            addedAtEpochMs = earliestAdded,
            updatedAtEpochMs = System.currentTimeMillis()
        )

        val bestTracks = if (primary.tracks.isNotEmpty()) {
            primary.sortedTracks
        } else {
            secondaries.maxByOrNull { it.tracks.size }?.sortedTracks.orEmpty()
        }

        val combinedPhotos = allCopies
            .flatMap { it.sortedPhotos }
            .distinctBy { it.fileName }
            .map { it.copy(id = 0L, cdId = primaryId) }
        val addedPhotos = (combinedPhotos.size - primary.photos.size).coerceAtLeast(0)

        // Collect potential orphan covers from secondaries before deletion
        val candidateOrphanCovers = secondaries
            .mapNotNull { it.cd.localCoverFileName?.takeIf(String::isNotBlank) }
            .filter { it != mergedCd.localCoverFileName }
            .distinct()

        // Perform play-history reassignment, primary update, and duplicate deletion atomically
        val removedIds = secondaries.map { it.cd.id }
        cdDao.mergeDuplicateCdsTransaction(
            primaryId = primaryId,
            removedIds = removedIds,
            mergedCd = mergedCd,
            bestTracks = bestTracks,
            combinedPhotos = combinedPhotos,
            updateTracks = bestTracks.isNotEmpty() && primary.tracks.isEmpty(),
            updatePhotos = addedPhotos > 0
        )

        // Only delete a secondary cover file once no remaining CD row references it.
        candidateOrphanCovers.forEach { cover ->
            if (cdDao.countByLocalCoverFileName(cover) == 0) {
                mediaStore.delete(MediaCategory.COVER, cover)
            }
        }

        recordPortfolioSnapshotIfChanged()
        onLibraryMutated()
        MergeDuplicatesResult(
            keptCdId = primaryId,
            mergedCount = removedIds.size,
            photosCombined = addedPhotos
        )
    }

    // --- Global Shelf & Tag Rename/Merge ---

    /**
     * Globally renames shelf [oldLocation] to [newLocation] across all matching CDs.
     * If [newLocation] is already in use, both shelves merge under [newLocation].
     *
     * @return Number of CD rows updated.
     */
    suspend fun renameOrMergeLocation(oldLocation: String, newLocation: String): Int =
        withContext(Dispatchers.IO) {
            val oldClean = oldLocation.trim()
            val newClean = newLocation.trim()
            if (oldClean.isEmpty() || oldClean == newClean) return@withContext 0
            val count = cdDao.renameLocation(oldClean, newClean, System.currentTimeMillis())
            if (count > 0) onLibraryMutated()
            count
        }

    /**
     * Globally renames, merges, or deletes [oldTag] (matched case-insensitively) across every CD's
     * comma-separated tag list inside a single transaction.
     *
     * Passing `null` or a blank [newTag] strips [oldTag] from all CDs; passing an existing tag
     * name merges both tags and deduplicates case-insensitively per CD.
     *
     * @return Number of CD rows modified.
     */
    suspend fun renameOrMergeTag(oldTag: String, newTag: String?): Int =
        withContext(Dispatchers.IO) {
            val oldClean = oldTag.trim()
            val newClean = newTag?.trim().orEmpty()
            if (oldClean.isEmpty()) return@withContext 0
            val all = cdDao.getAllCdsOnly()
            val updates = mutableListOf<Pair<Long, String>>()
            for (cd in all) {
                val parsed = cd.parsedTags()
                if (parsed.none { it.equals(oldClean, ignoreCase = true) }) continue
                val updated = parsed
                    .mapNotNull { existing ->
                        if (existing.equals(oldClean, ignoreCase = true)) {
                            newClean.ifEmpty { null }
                        } else {
                            existing
                        }
                    }
                    .distinctBy { it.lowercase() }
                    .joinToString(", ")
                updates.add(cd.id to updated)
            }
            if (updates.isNotEmpty()) {
                cdDao.bulkUpdateTagsTransaction(updates, System.currentTimeMillis())
                onLibraryMutated()
            }
            updates.size
        }

    // --- Offline Store-Mode Barcode Queue ---

    /** Observes all queued offline barcode scans ordered for the queue management UI. */
    fun observePendingScans(): Flow<List<PendingScanEntity>> = cdDao.observePendingScans()

    /**
     * Validates and enqueues a scanned barcode for deferred online resolution.
     *
     * Checks the local library first (owned takes precedence over wishlist) and then the existing
     * pending queue using normalized barcodes so duplicate scans are caught immediately offline.
     */
    suspend fun enqueueOfflineBarcode(
        rawBarcode: String,
        defaultCondition: CdCondition,
        defaultLocation: String
    ): OfflineEnqueueOutcome = withContext(Dispatchers.IO) {
        val clean = BarcodeUtils.sanitize(rawBarcode)
        val normalized = BarcodeUtils.normalizeForComparison(clean)
        val matches = if (normalized.isNotEmpty()) cdDao.findByNormalizedBarcode(normalized) else emptyList()
        matches.firstOrNull { !it.isWishlist }?.let { return@withContext OfflineEnqueueOutcome.AlreadyOwned(it) }
        matches.firstOrNull { it.isWishlist }?.let { return@withContext OfflineEnqueueOutcome.OnWishlist(it) }

        if (normalized.isNotEmpty() && cdDao.findPendingScanByBarcode(normalized) != null) {
            return@withContext OfflineEnqueueOutcome.AlreadyQueued(clean)
        }
        cdDao.insertPendingScan(
            PendingScanEntity(
                barcode = clean,
                normalizedBarcode = normalized,
                defaultCondition = defaultCondition,
                defaultLocation = defaultLocation.trim(),
                status = PendingScanEntity.STATUS_PENDING
            )
        )
        OfflineEnqueueOutcome.Queued(clean)
    }

    /** Removes a single entry from the offline barcode queue. */
    suspend fun removePendingScan(id: Long) = cdDao.deletePendingScanById(id)

    /** Clears every entry from the offline barcode queue. */
    suspend fun clearPendingScans() = cdDao.clearAllPendingScans()

    /**
     * Sequentially resolves all `PENDING` and `FAILED` queued barcodes against remote catalogs
     * (MusicBrainz -> Discogs):
     * - Drops entries whose barcode was added to the owned collection in the meantime.
     * - Unambiguous single-candidate hits are fetched and auto-saved using the queued defaults.
     * - Multi-candidate hits are marked `STATUS_NEEDS_REVIEW` so the user can choose the exact pressing.
     * - Empty matches become `STATUS_NOT_FOUND`; transient network/detail errors stay `STATUS_FAILED`
     *   so they will be retried on the next sync.
     */
    suspend fun processOfflineScanQueue(
        onProgress: (DriveSyncProgress) -> Unit = {}
    ): OfflineQueueSyncSummary = withContext(Dispatchers.IO) {
        val pending = cdDao.getAllPendingScans()
            .filter { it.status == PendingScanEntity.STATUS_PENDING || it.status == PendingScanEntity.STATUS_FAILED }
        if (pending.isEmpty()) return@withContext OfflineQueueSyncSummary()

        var autoAdded = 0
        var needsReview = 0
        var notFound = 0
        var failed = 0

        pending.forEachIndexed { idx, scan ->
            currentCoroutineContext().ensureActive()
            onProgress(
                DriveSyncProgress(
                    completedSteps = idx,
                    totalSteps = pending.size,
                    message = "Resolving queued barcode ${scan.barcode} (${idx + 1}/${pending.size})..."
                )
            )
            val existing = cdDao.findByNormalizedBarcode(scan.normalizedBarcode)
            if (existing.any { !it.isWishlist }) {
                cdDao.deletePendingScanById(scan.id)
                return@forEachIndexed
            }

            val lookup = lookupService.lookupByBarcode(scan.barcode)
            lookup.fold(
                onSuccess = { candidates ->
                    when {
                        candidates.isEmpty() -> {
                            cdDao.updatePendingScanStatus(scan.id, PendingScanEntity.STATUS_NOT_FOUND, "Not found in catalog")
                            notFound++
                        }
                        candidates.size == 1 -> {
                            val details = lookupService.fetchCandidateDetails(candidates.first(), scan.barcode).getOrNull()
                            if (details != null) {
                                saveLookupDraftQuickly(
                                    details,
                                    scan.defaultCondition,
                                    scan.defaultLocation,
                                    false
                                )
                                cdDao.deletePendingScanById(scan.id)
                                autoAdded++
                            } else {
                                cdDao.updatePendingScanStatus(scan.id, PendingScanEntity.STATUS_FAILED, "Could not fetch details")
                                failed++
                            }
                        }
                        else -> {
                            cdDao.updatePendingScanStatus(
                                scan.id,
                                PendingScanEntity.STATUS_NEEDS_REVIEW,
                                "${candidates.size} editions found — tap to choose"
                            )
                            needsReview++
                        }
                    }
                },
                onFailure = { err ->
                    cdDao.updatePendingScanStatus(
                        scan.id,
                        PendingScanEntity.STATUS_FAILED,
                        err.localizedMessage ?: "Network unavailable"
                    )
                    failed++
                }
            )
        }

        OfflineQueueSyncSummary(
            autoAddedCount = autoAdded,
            needsReviewCount = needsReview,
            notFoundCount = notFound,
            failedCount = failed
        )
    }

    // --- Overdue Loans, Shareable Cards & Discogs Push ---

    /** Returns all loaned-out CDs whose parsed `loanedDate` is at least [overdueDays] ago. */
    suspend fun getOverdueLoanedCds(overdueDays: Int): List<CdEntity> = withContext(Dispatchers.IO) {
        val today = LocalDate.now()
        cdDao.getLoanedOutCds().filter { cd ->
            val loanDate = DateUtils.parseFlexibleLocalDate(cd.loanedDate)
            loanDate != null && ChronoUnit.DAYS.between(loanDate, today) >= overdueDays
        }
    }

    /**
     * Selects up to 9 CDs for [mode], pre-caches any missing cover art for those titles, and
     * renders a shareable PNG collage into temporary export storage.
     *
     * @return Pair of the shareable `FileProvider` [Uri] and the number of covers rendered.
     */
    suspend fun createShareableCollage(
        mode: CollageMode,
        onProgress: (DriveSyncProgress) -> Unit = {}
    ): Pair<Uri, Int> = withContext(Dispatchers.IO) {
        val all = cdDao.getAllCdsOnly()
        val chosen = CollageGenerator.selectCdsForCollage(all, mode, maxCount = 9)
        if (chosen.isNotEmpty()) {
            backupCoordinator.downloadMissingCovers(chosen, onProgress)
        }
        val refreshed = cdDao.getAllCdsOnly()
        val fileName = "cdstore-collage-${mode.name.lowercase()}-${LocalDate.now()}.png"
        val (file, uri) = mediaStore.createTempCollageExportTarget(fileName)
        val count = file.outputStream().buffered().use { out ->
            CollageGenerator.generateCollagePng(refreshed, mode, mediaStore, out)
        }
        uri to count
    }

    /**
     * Ensures cover art for [cdId] is cached locally and renders a shareable "Now Spinning" PNG
     * summary card into temporary export storage.
     */
    suspend fun createShareableNowSpinningCard(cdId: Long): Uri = withContext(Dispatchers.IO) {
        var item = cdDao.getByIdWithTracks(cdId)
            ?: throw IllegalArgumentException("CD not found")
        if (item.cd.localCoverFileName.isNullOrBlank() && !item.cd.coverArtUrl.isNullOrBlank()) {
            backupCoordinator.downloadMissingCovers(listOf(item.cd)) {}
            item = cdDao.getByIdWithTracks(cdId) ?: item
        }
        val fileName = "cdstore-now-spinning-${cdId}-${LocalDate.now()}.png"
        val (file, uri) = mediaStore.createTempCollageExportTarget(fileName)
        file.outputStream().buffered().use { out ->
            CollageGenerator.generateNowSpinningCardPng(
                cd = item.cd,
                tracks = item.sortedTracks,
                mediaStorage = mediaStore,
                outputStream = out
            )
        }
        uri
    }

    /**
     * Adds [cd] to the user's Discogs collection using the configured Personal Access Token.
     *
     * Resolves a Discogs release ID via existing `discogsReleaseId` -> barcode search ->
     * title+artist search, pushes the release, and backfills the matched `discogsReleaseId`
     * locally when newly discovered.
     */
    suspend fun pushCdToDiscogsCollection(cd: CdEntity): Result<Long> = withContext(Dispatchers.IO) {
        val token = preferences.getDiscogsToken()
        if (token.isBlank()) {
            return@withContext Result.failure(
                IllegalStateException("Add a free Discogs Personal Access Token in Settings first.")
            )
        }
        val resolvedId = cd.discogsReleaseId?.takeIf { it > 0L } ?: run {
            val byBarcode = cd.barcode.takeIf(String::isNotBlank)?.let {
                discogsClient.searchByBarcode(it, token).getOrNull()?.firstOrNull()?.discogsReleaseId
            }
            byBarcode ?: discogsClient.searchByTitleAndArtist(cd.title, cd.artist, token)
                .getOrNull()?.firstOrNull()?.discogsReleaseId
        } ?: return@withContext Result.failure(
            IllegalStateException("Could not find a matching release on Discogs for \"${cd.title}\".")
        )

        val pushed = discogsClient.pushReleaseToCollection(token = token, discogsReleaseId = resolvedId)
        if (pushed.isSuccess && cd.discogsReleaseId != resolvedId) {
            cdDao.updateDiscogsReleaseId(cd.id, resolvedId, System.currentTimeMillis())
        }
        pushed
    }

    // --- Storage Usage & Orphan Media Cleanup ---

    /**
     * Audits on-disk cover art, user photos, unreferenced orphan files, and app caches.
     *
     * @param pendingUndo Optional undo-delete snapshot whose media files are treated as still
     * referenced so they are not misclassified as orphans while an Undo snackbar is active.
     */
    suspend fun inspectStorageUsage(pendingUndo: DeletedCdsSnapshot? = null): StorageUsageSummary =
        withContext(Dispatchers.IO) {
            val referencedCovers = cdDao.getAllReferencedCoverFileNames()
                .mapTo(HashSet()) { FileMediaStorage.sanitizeFileName(it) }
            val referencedPhotos = cdDao.getAllReferencedPhotoFileNames()
                .mapTo(HashSet()) { FileMediaStorage.sanitizeFileName(it) }
            // Protect media owned by a pending undoable delete from being counted as orphaned.
            pendingUndo?.items?.forEach { item ->
                item.cd.localCoverFileName?.takeIf(String::isNotBlank)?.let {
                    referencedCovers.add(FileMediaStorage.sanitizeFileName(it))
                }
                item.photos.forEach { p ->
                    if (p.fileName.isNotBlank()) referencedPhotos.add(FileMediaStorage.sanitizeFileName(p.fileName))
                }
            }

            var coverCount = 0
            var coverBytes = 0L
            var photoCount = 0
            var photoBytes = 0L
            var orphanCount = 0
            var orphanBytes = 0L

            for (fileName in mediaStore.listFileNames(MediaCategory.COVER)) {
                val size = mediaStore.resolveFile(MediaCategory.COVER, fileName).length()
                if (fileName in referencedCovers) {
                    coverCount++
                    coverBytes += size
                } else {
                    orphanCount++
                    orphanBytes += size
                }
            }
            for (fileName in mediaStore.listFileNames(MediaCategory.PHOTO)) {
                val size = mediaStore.resolveFile(MediaCategory.PHOTO, fileName).length()
                if (fileName in referencedPhotos) {
                    photoCount++
                    photoBytes += size
                } else {
                    orphanCount++
                    orphanBytes += size
                }
            }

            StorageUsageSummary(
                coverCount = coverCount,
                coverBytes = coverBytes,
                photoCount = photoCount,
                photoBytes = photoBytes,
                orphanCount = orphanCount,
                orphanBytes = orphanBytes,
                cacheBytes = mediaStore.cacheUsageBytes()
            )
        }

    /**
     * Deletes on-disk cover and photo files no longer referenced by any CD row (excluding files
     * protected by [pendingUndo]) and clears transient app caches.
     *
     * Verifies each file's deletion before adding its size to [StorageCleanResult.freedBytes].
     */
    suspend fun cleanOrphanMediaAndCache(pendingUndo: DeletedCdsSnapshot? = null): StorageCleanResult =
        withContext(Dispatchers.IO) {
            val referencedCovers = cdDao.getAllReferencedCoverFileNames()
                .mapTo(HashSet()) { FileMediaStorage.sanitizeFileName(it) }
            val referencedPhotos = cdDao.getAllReferencedPhotoFileNames()
                .mapTo(HashSet()) { FileMediaStorage.sanitizeFileName(it) }
            // Keep files referenced by an active Undo snackbar intact in case the user restores the CD(s).
            pendingUndo?.items?.forEach { item ->
                item.cd.localCoverFileName?.takeIf(String::isNotBlank)?.let {
                    referencedCovers.add(FileMediaStorage.sanitizeFileName(it))
                }
                item.photos.forEach { p ->
                    if (p.fileName.isNotBlank()) referencedPhotos.add(FileMediaStorage.sanitizeFileName(p.fileName))
                }
            }

            var deletedOrphans = 0
            var freedBytes = 0L

            for (fileName in mediaStore.listFileNames(MediaCategory.COVER)) {
                if (fileName !in referencedCovers) {
                    val file = mediaStore.resolveFile(MediaCategory.COVER, fileName)
                    val len = file.length()
                    if (file.exists()) {
                        mediaStore.delete(MediaCategory.COVER, fileName)
                        if (!file.exists()) {
                            deletedOrphans++
                            freedBytes += len
                        }
                    }
                }
            }
            for (fileName in mediaStore.listFileNames(MediaCategory.PHOTO)) {
                if (fileName !in referencedPhotos) {
                    val file = mediaStore.resolveFile(MediaCategory.PHOTO, fileName)
                    val len = file.length()
                    if (file.exists()) {
                        mediaStore.delete(MediaCategory.PHOTO, fileName)
                        if (!file.exists()) {
                            deletedOrphans++
                            freedBytes += len
                        }
                    }
                }
            }

            freedBytes += mediaStore.clearAppCaches()
            StorageCleanResult(deletedOrphansCount = deletedOrphans, freedBytes = freedBytes)
        }
}
