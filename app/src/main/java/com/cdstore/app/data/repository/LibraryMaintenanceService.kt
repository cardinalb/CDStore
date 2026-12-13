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
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.withContext
import java.time.LocalDate
import java.time.temporal.ChronoUnit
import java.util.concurrent.atomic.AtomicBoolean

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
    private val batchEnrichmentRunning = AtomicBoolean(false)

    fun isBatchEnrichmentInProgress(): Boolean = batchEnrichmentRunning.get()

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

    suspend fun fetchAndAttachExtraArtwork(cdId: Long, mbid: String): Result<Int> =
        withContext(Dispatchers.IO) {
            val extraResult = musicBrainzClient.fetchExtraCoverArt(mbid, maxImages = 4)
            extraResult.mapCatching { artworks ->
                if (artworks.isEmpty()) return@mapCatching 0
                val existingCaptions = cdDao.getPhotosForCd(cdId)
                    .map { it.caption.lowercase() }
                    .toMutableSet()
                val newPhotos = mutableListOf<CdPhotoEntity>()
                for (art in artworks) {
                    currentCoroutineContext().ensureActive()
                    val savedFile = mediaStore.downloadImageAsPhoto(art.imageUrl) ?: continue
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

            val coversCached = if (refreshMetadata && !timedOut) {
                currentCoroutineContext().ensureActive()
                backupCoordinator.downloadMissingCovers(cdDao.getAllCdsOnly(), onProgress)
            } else {
                0
            }

            if (!timedOut) {
                for (cd in valueTargets) {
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

    /**
     * Merges redundant duplicate CD entries into [primaryId], preserving the richest metadata,
     * summing play counts, combining tags, photos, and play history, and cleaning up orphaned media.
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
    suspend fun renameOrMergeLocation(oldLocation: String, newLocation: String): Int =
        withContext(Dispatchers.IO) {
            val oldClean = oldLocation.trim()
            val newClean = newLocation.trim()
            if (oldClean.isEmpty() || oldClean == newClean) return@withContext 0
            val count = cdDao.renameLocation(oldClean, newClean, System.currentTimeMillis())
            if (count > 0) onLibraryMutated()
            count
        }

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
    fun observePendingScans(): Flow<List<PendingScanEntity>> = cdDao.observePendingScans()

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

    suspend fun removePendingScan(id: Long) = cdDao.deletePendingScanById(id)

    suspend fun clearPendingScans() = cdDao.clearAllPendingScans()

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

    suspend fun getOverdueLoanedCds(overdueDays: Int): List<CdEntity> = withContext(Dispatchers.IO) {
        val today = LocalDate.now()
        cdDao.getLoanedOutCds().filter { cd ->
            val loanDate = DateUtils.parseFlexibleLocalDate(cd.loanedDate)
            loanDate != null && ChronoUnit.DAYS.between(loanDate, today) >= overdueDays
        }
    }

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

    suspend fun inspectStorageUsage(pendingUndo: DeletedCdsSnapshot? = null): StorageUsageSummary =
        withContext(Dispatchers.IO) {
            val referencedCovers = cdDao.getAllReferencedCoverFileNames()
                .mapTo(HashSet()) { FileMediaStorage.sanitizeFileName(it) }
            val referencedPhotos = cdDao.getAllReferencedPhotoFileNames()
                .mapTo(HashSet()) { FileMediaStorage.sanitizeFileName(it) }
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

    suspend fun cleanOrphanMediaAndCache(pendingUndo: DeletedCdsSnapshot? = null): StorageCleanResult =
        withContext(Dispatchers.IO) {
            val referencedCovers = cdDao.getAllReferencedCoverFileNames()
                .mapTo(HashSet()) { FileMediaStorage.sanitizeFileName(it) }
            val referencedPhotos = cdDao.getAllReferencedPhotoFileNames()
                .mapTo(HashSet()) { FileMediaStorage.sanitizeFileName(it) }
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
