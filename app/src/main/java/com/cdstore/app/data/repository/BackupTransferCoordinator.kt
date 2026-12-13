// Copyright 2026 Paul Shaw
// SPDX-License-Identifier: Apache-2.0

package com.cdstore.app.data.repository

import android.net.Uri
import com.cdstore.app.data.backup.CollectionBackupManager
import com.cdstore.app.data.backup.DriveSyncProgress
import com.cdstore.app.data.backup.DriveUploadSummary
import com.cdstore.app.data.backup.GoogleDriveSyncClient
import com.cdstore.app.data.backup.ImportResult
import com.cdstore.app.data.backup.ParsedBackupResult
import com.cdstore.app.data.backup.PdfCatalogExporter
import com.cdstore.app.data.backup.RestoreMode
import com.cdstore.app.data.backup.ZipBackupManager
import com.cdstore.app.data.backup.ZipExportSummary
import com.cdstore.app.data.local.CdCondition
import com.cdstore.app.data.local.CdDao
import com.cdstore.app.data.local.CdEntity
import com.cdstore.app.data.local.CdPhotoEntity
import com.cdstore.app.data.local.CdWithTracks
import com.cdstore.app.data.local.MergedCdUpdate
import com.cdstore.app.data.local.PlayHistoryEntity
import com.cdstore.app.data.media.FileMediaStorage
import com.cdstore.app.data.media.MediaCategory
import com.cdstore.app.data.remote.BarcodeUtils
import com.cdstore.app.util.UrlSafety
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.async
import kotlinx.coroutines.awaitAll
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.sync.Semaphore
import kotlinx.coroutines.sync.withPermit
import kotlinx.coroutines.withContext
import java.io.InputStream
import java.io.OutputStream
import java.util.concurrent.atomic.AtomicInteger

/**
 * Orchestrates collection export, import, backup packaging (JSON, CSV, PDF, ZIP), Google Drive
 * cloud sync, and bounded-concurrency album cover pre-caching.
 *
 * Depends on [MediaStoreGateway] and [PreferencesGateway] rather than concrete Android classes so
 * backup/restore logic (including duplicate matching and smart merging) is testable on the JVM.
 *
 * @property onLibraryMutated Callback invoked whenever an import inserts or updates at least one CD
 * (used by the app container to refresh home-screen widgets and backup state).
 */
class BackupTransferCoordinator(
    private val cdDao: CdDao,
    private val mediaStore: MediaStoreGateway,
    private val driveSyncClient: GoogleDriveSyncClient,
    private val preferences: PreferencesGateway,
    private val onLibraryMutated: () -> Unit
) {
    // --- JSON & CSV Export / Import ---

    /**
     * Serializes the entire library—including tracks, photo metadata, play history, and portfolio
     * snapshots—into a versioned JSON backup envelope.
     */
    suspend fun exportJson(): String = withContext(Dispatchers.IO) {
        val all = cdDao.getAllWithTracks()
        val historyByCdId = cdDao.getAllPlayHistory().groupBy { it.cdId }
        val snapshots = cdDao.getAllPortfolioSnapshots()
        CollectionBackupManager.exportToJson(
            items = all,
            playHistoryByCdId = historyByCdId,
            portfolioSnapshots = snapshots
        )
    }

    /** Serializes all CDs and flattened track listings into a spreadsheet-friendly CSV document. */
    suspend fun exportCsv(): String = withContext(Dispatchers.IO) {
        val all = cdDao.getAllWithTracks()
        CollectionBackupManager.exportToCsv(all)
    }

    /** Convenience overload mapping [skipDuplicates] to [RestoreMode.SKIP_DUPLICATES] or [RestoreMode.IMPORT_ALL]. */
    suspend fun importJson(content: String, skipDuplicates: Boolean): ImportResult =
        importJson(content, if (skipDuplicates) RestoreMode.SKIP_DUPLICATES else RestoreMode.IMPORT_ALL)

    /** Parses a JSON backup string and ingests it using [restoreMode]. */
    suspend fun importJson(content: String, restoreMode: RestoreMode): ImportResult {
        val parsed = CollectionBackupManager.parseJson(content)
        return importParsedBackup(parsed, restoreMode)
    }

    /** Convenience overload mapping [skipDuplicates] to [RestoreMode.SKIP_DUPLICATES] or [RestoreMode.IMPORT_ALL]. */
    suspend fun importCsv(content: String, skipDuplicates: Boolean): ImportResult =
        importCsv(content, if (skipDuplicates) RestoreMode.SKIP_DUPLICATES else RestoreMode.IMPORT_ALL)

    /** Parses a CSV catalog export and ingests it using [restoreMode]. */
    suspend fun importCsv(content: String, restoreMode: RestoreMode): ImportResult {
        val parsed = CollectionBackupManager.parseCsv(content)
        return importParsedBackup(parsed, restoreMode)
    }

    // --- Cover Art Pre-Caching ---

    /**
     * Ensures every CD with a remote `coverArtUrl` has its cover cached locally on disk before
     * exporting (ZIP, Google Drive), re-querying Room only if at least one cover was newly cached.
     */
    suspend fun ensureAllCoverArtCached(
        onProgress: (DriveSyncProgress) -> Unit = {}
    ): List<CdWithTracks> = withContext(Dispatchers.IO) {
        val all = cdDao.getAllWithTracks()
        val updatedCount = downloadMissingCovers(all.map { it.cd }, onProgress)
        if (updatedCount > 0) cdDao.getAllWithTracks() else all
    }

    /**
     * Lightweight variant of [ensureAllCoverArtCached] that skips loading track and photo relations
     * when callers (such as PDF catalog export) only need [CdEntity] rows.
     */
    private suspend fun ensureAllCoverArtCachedCdsOnly(
        onProgress: (DriveSyncProgress) -> Unit = {}
    ): List<CdEntity> = withContext(Dispatchers.IO) {
        val all = cdDao.getAllCdsOnly()
        val updatedCount = downloadMissingCovers(all, onProgress)
        if (updatedCount > 0) cdDao.getAllCdsOnly() else all
    }

    /**
     * Downloads local cover art for any CD in [cds] that has a remote URL but no valid cover file
     * on disk, bounding parallel HTTP downloads with a [Semaphore] of [COVER_DOWNLOAD_CONCURRENCY]
     * permits and persisting all new file names in a single batched DAO update.
     *
     * @return Number of CDs whose `localCoverFileName` was updated.
     */
    suspend fun downloadMissingCovers(
        cds: List<CdEntity>,
        onProgress: (DriveSyncProgress) -> Unit
    ): Int {
        val existingCoverFiles = mediaStore.listFileNames(MediaCategory.COVER)
        val missingCovers = cds.filter { cd ->
            !cd.coverArtUrl.isNullOrBlank() &&
                (cd.localCoverFileName.isNullOrBlank() ||
                    // Re-download if the DB points to a file that was purged or never synced to disk.
                    FileMediaStorage.sanitizeFileName(cd.localCoverFileName) !in existingCoverFiles)
        }
        if (missingCovers.isEmpty()) return 0

        val total = missingCovers.size
        val completed = AtomicInteger(0)
        // Bound concurrent network/disk writes so large libraries don't exhaust sockets or trigger art-host throttling.
        val semaphore = Semaphore(COVER_DOWNLOAD_CONCURRENCY)
        val updates = coroutineScope {
            missingCovers.map { cd ->
                async(Dispatchers.IO) {
                    semaphore.withPermit {
                        val idx = completed.incrementAndGet()
                        onProgress(
                            DriveSyncProgress(
                                completedSteps = idx - 1,
                                totalSteps = total,
                                message = "Caching album cover ($idx/$total)..."
                            )
                        )
                        val downloaded = mediaStore.downloadCoverArt(cd.coverArtUrl.orEmpty())
                        if (downloaded != null) cd.id to downloaded else null
                    }
                }
            }.awaitAll().filterNotNull()
        }

        if (updates.isNotEmpty()) {
            cdDao.updateLocalCoverFileNames(updates, System.currentTimeMillis())
        }
        return updates.size
    }

    // --- Printable PDF & Full ZIP Archive Export / Import ---

    /** Pre-caches missing cover art and writes a printable PDF catalog directly to [outputStream]. */
    suspend fun exportCatalogPdfToStream(
        outputStream: OutputStream,
        onProgress: (DriveSyncProgress) -> Unit = {}
    ): Int = withContext(Dispatchers.IO) {
        val refreshed = ensureAllCoverArtCachedCdsOnly(onProgress)
        onProgress(DriveSyncProgress(0, 1, "Generating printable PDF report..."))
        PdfCatalogExporter.exportCatalogPdfFromEntities(
            cds = refreshed,
            mediaStorage = mediaStore,
            outputStream = outputStream,
            currency = preferences.currentCurrency()
        )
    }

    /**
     * Generates a printable PDF catalog into a temporary export file and returns its shareable
     * `FileProvider` [Uri] paired with the exported CD count.
     */
    suspend fun createShareablePdfReport(
        fileName: String,
        onProgress: (DriveSyncProgress) -> Unit = {}
    ): Pair<Uri, Int> = withContext(Dispatchers.IO) {
        val refreshed = ensureAllCoverArtCachedCdsOnly(onProgress)
        onProgress(DriveSyncProgress(0, 1, "Generating printable PDF report..."))
        val (file, uri) = mediaStore.createTempPdfExportTarget(fileName)
        val count = file.outputStream().buffered().use { out ->
            PdfCatalogExporter.exportCatalogPdfFromEntities(
                cds = refreshed,
                mediaStorage = mediaStore,
                outputStream = out,
                currency = preferences.currentCurrency()
            )
        }
        uri to count
    }

    /**
     * Pre-caches missing cover art and packages all library data (JSON, play history, portfolio
     * snapshots) together with cover/photo image files into a ZIP archive written to [outputStream].
     */
    suspend fun exportFullZipToStream(
        outputStream: OutputStream,
        onProgress: (DriveSyncProgress) -> Unit = {}
    ): ZipExportSummary = withContext(Dispatchers.IO) {
        val refreshed = ensureAllCoverArtCached(onProgress)
        val historyByCdId = cdDao.getAllPlayHistory().groupBy { it.cdId }
        val snapshots = cdDao.getAllPortfolioSnapshots()
        onProgress(DriveSyncProgress(0, 1, "Packaging ZIP archive with data & images..."))
        ZipBackupManager.writeZipBackup(
            items = refreshed,
            mediaStorage = mediaStore,
            outputStream = outputStream,
            playHistoryByCdId = historyByCdId,
            portfolioSnapshots = snapshots
        )
    }

    /**
     * Builds a full data+media ZIP archive in temporary storage and returns its shareable [Uri]
     * and [ZipExportSummary].
     */
    suspend fun createShareableZipBackup(
        fileName: String,
        onProgress: (DriveSyncProgress) -> Unit = {}
    ): Pair<Uri, ZipExportSummary> = withContext(Dispatchers.IO) {
        val refreshed = ensureAllCoverArtCached(onProgress)
        val historyByCdId = cdDao.getAllPlayHistory().groupBy { it.cdId }
        val snapshots = cdDao.getAllPortfolioSnapshots()
        onProgress(DriveSyncProgress(0, 1, "Building ZIP archive for Google Drive..."))
        val (file, uri) = mediaStore.createTempZipExportTarget(fileName)
        val summary = file.outputStream().use { out ->
            ZipBackupManager.writeZipBackup(
                items = refreshed,
                mediaStorage = mediaStore,
                outputStream = out,
                playHistoryByCdId = historyByCdId,
                portfolioSnapshots = snapshots
            )
        }
        uri to summary
    }

    /** Convenience overload mapping [skipDuplicates] to [RestoreMode.SKIP_DUPLICATES] or [RestoreMode.IMPORT_ALL]. */
    suspend fun importFullZipFromStream(
        inputStream: InputStream,
        skipDuplicates: Boolean
    ): ImportResult = importFullZipFromStream(
        inputStream = inputStream,
        restoreMode = if (skipDuplicates) RestoreMode.SKIP_DUPLICATES else RestoreMode.IMPORT_ALL
    )

    /**
     * Extracts cover/photo assets from a ZIP backup stream into [mediaStore] first, then ingests
     * the parsed JSON catalog according to [restoreMode] so disk validation sees the restored media.
     */
    suspend fun importFullZipFromStream(
        inputStream: InputStream,
        restoreMode: RestoreMode
    ): ImportResult = withContext(Dispatchers.IO) {
        val zipRead = ZipBackupManager.readZipBackup(inputStream, mediaStore)
        importParsedBackup(
            parsed = zipRead.parsedBackup,
            restoreMode = restoreMode,
            restoredImagesCount = zipRead.restoredImagesCount
        )
    }

    // --- Google Drive Cloud Sync ---

    /**
     * Pre-caches missing cover art and uploads the full catalog, play history, portfolio snapshots,
     * and local media files to the user's Google Drive app folder.
     *
     * @param allowOverwriteWithEmpty Safety guard: when `false`, [GoogleDriveSyncClient] refuses to
     * overwrite a non-empty cloud backup with an empty local library (prevents accidental wipe on a fresh install).
     */
    suspend fun uploadAllToGoogleDrive(
        accessToken: String,
        allowOverwriteWithEmpty: Boolean = false,
        onProgress: (DriveSyncProgress) -> Unit = {}
    ): DriveUploadSummary = withContext(Dispatchers.IO) {
        val refreshed = ensureAllCoverArtCached(onProgress)
        val historyByCdId = cdDao.getAllPlayHistory().groupBy { it.cdId }
        val snapshots = cdDao.getAllPortfolioSnapshots()
        driveSyncClient.uploadBackup(
            accessToken = accessToken,
            items = refreshed,
            mediaStorage = mediaStore,
            playHistoryByCdId = historyByCdId,
            portfolioSnapshots = snapshots,
            allowOverwriteWithEmpty = allowOverwriteWithEmpty,
            onProgress = onProgress
        )
    }

    /** Convenience overload mapping [skipDuplicates] to [RestoreMode.SKIP_DUPLICATES] or [RestoreMode.IMPORT_ALL]. */
    suspend fun restoreFromGoogleDrive(
        accessToken: String,
        skipDuplicates: Boolean,
        onProgress: (DriveSyncProgress) -> Unit = {}
    ): ImportResult = restoreFromGoogleDrive(
        accessToken = accessToken,
        restoreMode = if (skipDuplicates) RestoreMode.SKIP_DUPLICATES else RestoreMode.IMPORT_ALL,
        onProgress = onProgress
    )

    /**
     * Downloads the cloud backup payload and missing image files from Google Drive into [mediaStore],
     * then ingests the parsed catalog according to [restoreMode].
     */
    suspend fun restoreFromGoogleDrive(
        accessToken: String,
        restoreMode: RestoreMode,
        onProgress: (DriveSyncProgress) -> Unit = {}
    ): ImportResult = withContext(Dispatchers.IO) {
        val downloaded = driveSyncClient.downloadBackup(
            accessToken = accessToken,
            mediaStorage = mediaStore,
            onProgress = onProgress
        )
        importParsedBackup(
            parsed = downloaded.parsedBackup,
            restoreMode = restoreMode,
            restoredImagesCount = downloaded.downloadedImagesCount
        )
    }

    // --- Parsed Backup Ingestion & Smart Merge ---

    /** Convenience overload mapping [skipDuplicates] to [RestoreMode.SKIP_DUPLICATES] or [RestoreMode.IMPORT_ALL]. */
    suspend fun importParsedBackup(
        parsed: ParsedBackupResult,
        skipDuplicates: Boolean,
        restoredImagesCount: Int = 0
    ): ImportResult = importParsedBackup(
        parsed = parsed,
        restoreMode = if (skipDuplicates) RestoreMode.SKIP_DUPLICATES else RestoreMode.IMPORT_ALL,
        restoredImagesCount = restoredImagesCount
    )

    /**
     * Core ingestion pipeline shared by JSON, CSV, ZIP, Google Drive, and Discogs account imports.
     *
     * Supports three [RestoreMode] behaviors:
     * - [RestoreMode.IMPORT_ALL]: skips duplicate detection and inserts every row as a new CD
     *   (useful for clean restores or intentionally importing multiple copies).
     * - [RestoreMode.SKIP_DUPLICATES]: loads lightweight dedup keys (`getAllDedupKeys`) and skips
     *   any incoming item matching an existing CD.
     * - [RestoreMode.MERGE_EXISTING]: loads full CD graphs and play-history timestamps; matching CDs
     *   are updated in place via [mergeIncomingIntoExisting] and receive only deduplicated new play
     *   events, while non-matching CDs are batch-inserted.
     *
     * Also validates image file names against on-disk storage, sanitizes remote URLs to HTTPS,
     * deduplicates portfolio snapshots by timestamp, and triggers [onLibraryMutated] on changes.
     */
    suspend fun importParsedBackup(
        parsed: ParsedBackupResult,
        restoreMode: RestoreMode,
        restoredImagesCount: Int = 0
    ): ImportResult = withContext(Dispatchers.IO) {
        val items = parsed.items
        if (items.isEmpty() && parsed.portfolioSnapshots.isEmpty()) {
            return@withContext ImportResult(
                importedCount = 0,
                skippedDuplicatesCount = 0,
                failedRowsCount = parsed.failedRows,
                restoredImagesCount = restoredImagesCount
            )
        }

        val checkExisting = restoreMode != RestoreMode.IMPORT_ALL
        val existingByMbid = HashMap<String, Long>()
        val existingByDiscogsId = HashMap<Long, Long>()
        val existingByBarcode = HashMap<String, Long>()
        val existingByTitleArtist = HashMap<Pair<String, String>, Long>()
        val existingFullById = HashMap<Long, CdWithTracks>()
        val existingHistoryTimestampsByCd = HashMap<Long, MutableSet<Long>>()

        if (checkExisting) {
            if (restoreMode == RestoreMode.MERGE_EXISTING) {
                // MERGE_EXISTING needs full CD/track/photo graphs and play timestamps to compute non-destructive merges.
                cdDao.getAllWithTracks().forEach { full ->
                    val cd = full.cd
                    existingFullById[cd.id] = full
                    cd.musicBrainzReleaseId?.takeIf(String::isNotBlank)?.let { existingByMbid.putIfAbsent(it, cd.id) }
                    cd.discogsReleaseId?.takeIf { it > 0L }?.let { existingByDiscogsId.putIfAbsent(it, cd.id) }
                    if (cd.normalizedBarcode.isNotEmpty()) existingByBarcode.putIfAbsent(cd.normalizedBarcode, cd.id)
                    val normTitle = cd.title.trim().lowercase()
                    val normArtist = cd.artist.trim().lowercase()
                    if (normTitle.isNotEmpty() && normArtist.isNotEmpty()) {
                        existingByTitleArtist.putIfAbsent(normTitle to normArtist, cd.id)
                    }
                }
                cdDao.getAllPlayHistory().forEach { event ->
                    existingHistoryTimestampsByCd.getOrPut(event.cdId) { HashSet() }.add(event.playedAtEpochMs)
                }
            } else {
                // SKIP_DUPLICATES only needs key columns; sentinel -1L marks presence without loading full relations.
                cdDao.getAllDedupKeys().forEach { key ->
                    key.musicBrainzReleaseId?.takeIf(String::isNotBlank)?.let { existingByMbid.putIfAbsent(it, -1L) }
                    key.discogsReleaseId?.takeIf { it > 0L }?.let { existingByDiscogsId.putIfAbsent(it, -1L) }
                    if (key.normalizedBarcode.isNotEmpty()) existingByBarcode.putIfAbsent(key.normalizedBarcode, -1L)
                    val normTitle = key.title.trim().lowercase()
                    val normArtist = key.artist.trim().lowercase()
                    if (normTitle.isNotEmpty() && normArtist.isNotEmpty()) {
                        existingByTitleArtist.putIfAbsent(normTitle to normArtist, -1L)
                    }
                }
            }
        }

        val existingCoverFiles = mediaStore.listFileNames(MediaCategory.COVER)
        val existingPhotoFiles = mediaStore.listFileNames(MediaCategory.PHOTO)
        val toInsert = ArrayList<CdWithTracks>(items.size)
        // Re-indexes play history from parsed item positions to compacted `toInsert` positions.
        val remappedHistory = LinkedHashMap<Int, List<PlayHistoryEntity>>()
        // Accumulates merged CD updates and new play events so MERGE_EXISTING commits in one transaction.
        val mergedUpdatesByCdId = LinkedHashMap<Long, MergedCdUpdate>()
        val mergedPlayHistory = ArrayList<PlayHistoryEntity>()
        val mergeTimestamp = System.currentTimeMillis()
        var skippedDuplicates = 0
        var updatedExisting = 0

        items.forEachIndexed { originalIndex, item ->
            val cd = item.cd
            val cleanBarcode = BarcodeUtils.sanitize(cd.barcode)
            val normalizedBarcode = BarcodeUtils.normalizeForComparison(cleanBarcode)
            val mbid = cd.musicBrainzReleaseId?.takeIf(String::isNotBlank)
            val discogsId = cd.discogsReleaseId?.takeIf { it > 0L }
            val titleArtistKey = cd.title.trim().lowercase() to cd.artist.trim().lowercase()

            // Drop dangling image references (e.g., JSON-only backups or failed downloads) and sanitize names against traversal.
            val validLocalCover = cd.localCoverFileName?.takeIf {
                it.isNotBlank() && FileMediaStorage.sanitizeFileName(it) in existingCoverFiles
            }
            val validPhotos = item.photos.filter {
                it.fileName.isNotBlank() && FileMediaStorage.sanitizeFileName(it.fileName) in existingPhotoFiles
            }

            if (checkExisting) {
                val hasDistinctReleaseId = mbid != null || discogsId != null
                // Duplicate match precedence: MBID -> Discogs ID -> normalized barcode -> (title, artist).
                // The title+artist fallback is disabled when an explicit release ID is present so different
                // pressings/reissues of the same album are not falsely merged.
                val matchedExistingId: Long? = when {
                    mbid != null && mbid in existingByMbid -> existingByMbid[mbid]
                    discogsId != null && discogsId in existingByDiscogsId -> existingByDiscogsId[discogsId]
                    normalizedBarcode.isNotEmpty() && normalizedBarcode in existingByBarcode -> existingByBarcode[normalizedBarcode]
                    !hasDistinctReleaseId &&
                        titleArtistKey.first.isNotEmpty() &&
                        titleArtistKey.second.isNotEmpty() &&
                        titleArtistKey in existingByTitleArtist -> existingByTitleArtist[titleArtistKey]
                    else -> null
                }

                if (matchedExistingId != null) {
                    if (restoreMode == RestoreMode.MERGE_EXISTING && matchedExistingId > 0L) {
                        val currentFull = existingFullById[matchedExistingId]
                        if (currentFull != null) {
                            val merged = mergeIncomingIntoExisting(
                                existing = currentFull,
                                incomingCd = cd.copy(
                                    barcode = cleanBarcode,
                                    normalizedBarcode = normalizedBarcode,
                                    coverArtUrl = UrlSafety.sanitizeHttpsUrl(cd.coverArtUrl),
                                    localCoverFileName = validLocalCover
                                ),
                                incomingTracks = item.tracks,
                                incomingPhotos = validPhotos
                            )
                            val incomingEvents = parsed.playHistoryByItemIndex[originalIndex].orEmpty()
                            val knownTimes = existingHistoryTimestampsByCd.getOrPut(matchedExistingId) { HashSet() }
                            val newEvents = incomingEvents.filter { knownTimes.add(it.playedAtEpochMs) }
                                .map { it.copy(id = 0L, cdId = matchedExistingId) }

                            val tracksChanged = merged.tracks != currentFull.tracks
                            val photosChanged = merged.photos != currentFull.photos
                            val recordChanged = merged.cd != currentFull.cd || tracksChanged || photosChanged
                            if (recordChanged || newEvents.isNotEmpty()) {
                                if (recordChanged) {
                                    val previous = mergedUpdatesByCdId[matchedExistingId]
                                    mergedUpdatesByCdId[matchedExistingId] = MergedCdUpdate(
                                        cd = merged.cd.copy(updatedAtEpochMs = mergeTimestamp),
                                        tracks = merged.tracks,
                                        photos = merged.photos,
                                        // Preserve any prior track/photo dirty flag if the same CD merged twice in one file.
                                        updateTracks = (previous?.updateTracks == true) || tracksChanged,
                                        updatePhotos = (previous?.updatePhotos == true) || photosChanged
                                    )
                                    existingFullById[matchedExistingId] = merged
                                }
                                if (newEvents.isNotEmpty()) {
                                    mergedPlayHistory.addAll(newEvents)
                                }
                                updatedExisting++
                            } else {
                                skippedDuplicates++
                            }
                            return@forEachIndexed
                        }
                    }
                    skippedDuplicates++
                    return@forEachIndexed
                }

                // Register newly accepted keys with sentinel -1L so duplicate rows within the same backup file are skipped.
                if (mbid != null) existingByMbid[mbid] = -1L
                if (discogsId != null) existingByDiscogsId[discogsId] = -1L
                if (normalizedBarcode.isNotEmpty()) existingByBarcode[normalizedBarcode] = -1L
                if (titleArtistKey.first.isNotEmpty() && titleArtistKey.second.isNotEmpty()) {
                    existingByTitleArtist[titleArtistKey] = -1L
                }
            }

            val prepared = cd.copy(
                id = 0L,
                barcode = cleanBarcode,
                normalizedBarcode = normalizedBarcode,
                coverArtUrl = UrlSafety.sanitizeHttpsUrl(cd.coverArtUrl),
                localCoverFileName = validLocalCover
            )
            val targetIndex = toInsert.size
            toInsert.add(CdWithTracks(prepared, item.tracks, validPhotos))
            parsed.playHistoryByItemIndex[originalIndex]?.takeIf { it.isNotEmpty() }?.let { events ->
                remappedHistory[targetIndex] = events
            }
        }

        if (mergedUpdatesByCdId.isNotEmpty() || mergedPlayHistory.isNotEmpty()) {
            cdDao.applyMergedUpdatesTransaction(
                updates = mergedUpdatesByCdId.values.toList(),
                newPlayHistory = mergedPlayHistory
            )
        }

        if (toInsert.isNotEmpty()) {
            cdDao.insertBatchWithTracksAndPhotos(toInsert, remappedHistory)
        }

        if (parsed.portfolioSnapshots.isNotEmpty()) {
            // Deduplicate portfolio history by exact recording timestamp against both DB and incoming payload.
            val existingTimes = cdDao.getAllPortfolioSnapshots()
                .mapTo(HashSet()) { it.recordedAtEpochMs }
            val newSnapshots = parsed.portfolioSnapshots
                .filter { it.recordedAtEpochMs !in existingTimes }
                .distinctBy { it.recordedAtEpochMs }
            if (newSnapshots.isNotEmpty()) {
                cdDao.insertPortfolioSnapshots(newSnapshots)
            }
        }

        if (toInsert.isNotEmpty() || updatedExisting > 0) {
            onLibraryMutated()
        }

        ImportResult(
            importedCount = toInsert.size,
            skippedDuplicatesCount = skippedDuplicates,
            failedRowsCount = parsed.failedRows,
            restoredImagesCount = restoredImagesCount,
            updatedCount = updatedExisting
        )
    }

    /**
     * Performs a non-destructive smart merge of an incoming backup entry into an [existing] CD
     * during [RestoreMode.MERGE_EXISTING]:
     * - Scalar metadata & collector fields preserve existing non-blank/specified values and backfill
     *   missing fields from [incomingCd].
     * - `estimatedValue` prefers [incomingCd] when present so synced valuations can refresh.
     * - `isRipped` uses logical OR (ripped status is sticky); `isWishlist` uses logical AND
     *   (owned in either source promotes the item to owned).
     * - `playCount` takes `maxOf` (backups represent snapshots of the same CD rather than separate
     *   copies) and `lastPlayedEpochMs` keeps the latest timestamp.
     * - Tags and photos are unioned (case-insensitive for tags, by file name for photos); notes are
     *   appended unless already contained; tracks are backfilled only when [existing] has none.
     */
    private fun mergeIncomingIntoExisting(
        existing: CdWithTracks,
        incomingCd: CdEntity,
        incomingTracks: List<com.cdstore.app.data.local.TrackEntity>,
        incomingPhotos: List<CdPhotoEntity>
    ): CdWithTracks {
        val base = existing.cd
        val mergedTags = (base.parsedTags() + incomingCd.parsedTags())
            .distinctBy { it.lowercase() }
            .joinToString(", ")
        val mergedNotes = when {
            base.notes.isBlank() -> incomingCd.notes
            incomingCd.notes.isBlank() || base.notes.contains(incomingCd.notes.trim(), ignoreCase = true) -> base.notes
            else -> "${base.notes.trim()}\n${incomingCd.notes.trim()}"
        }
        val mergedPlayCount = maxOf(base.playCount, incomingCd.playCount)
        val mergedLastPlayed = listOfNotNull(base.lastPlayedEpochMs, incomingCd.lastPlayedEpochMs).maxOrNull()
        val mergedCd = base.copy(
            barcode = base.barcode.ifBlank { incomingCd.barcode },
            normalizedBarcode = base.normalizedBarcode.ifBlank { incomingCd.normalizedBarcode },
            musicBrainzReleaseId = base.musicBrainzReleaseId ?: incomingCd.musicBrainzReleaseId,
            musicBrainzReleaseGroupId = base.musicBrainzReleaseGroupId ?: incomingCd.musicBrainzReleaseGroupId,
            discogsReleaseId = base.discogsReleaseId ?: incomingCd.discogsReleaseId,
            releaseYear = base.releaseYear ?: incomingCd.releaseYear,
            releaseDate = base.releaseDate ?: incomingCd.releaseDate,
            label = base.label ?: incomingCd.label,
            catalogNumber = base.catalogNumber ?: incomingCd.catalogNumber,
            country = base.country ?: incomingCd.country,
            genre = base.genre ?: incomingCd.genre,
            coverArtUrl = base.coverArtUrl ?: incomingCd.coverArtUrl,
            localCoverFileName = base.localCoverFileName ?: incomingCd.localCoverFileName,
            condition = if (base.condition != CdCondition.UNSPECIFIED) base.condition else incomingCd.condition,
            sleeveCondition = if (base.sleeveCondition != CdCondition.UNSPECIFIED) base.sleeveCondition else incomingCd.sleeveCondition,
            packagingType = base.packagingType.ifBlank { incomingCd.packagingType },
            matrixRunout = base.matrixRunout.ifBlank { incomingCd.matrixRunout },
            ifpiCode = base.ifpiCode.ifBlank { incomingCd.ifpiCode },
            isRipped = base.isRipped || incomingCd.isRipped,
            ripFormat = base.ripFormat.ifBlank { incomingCd.ripFormat },
            rippedDate = base.rippedDate ?: incomingCd.rippedDate,
            purchasePrice = base.purchasePrice ?: incomingCd.purchasePrice,
            purchaseDate = base.purchaseDate ?: incomingCd.purchaseDate,
            purchaseStore = base.purchaseStore.ifBlank { incomingCd.purchaseStore },
            estimatedValue = incomingCd.estimatedValue ?: base.estimatedValue,
            rating = if (base.rating > 0) base.rating else incomingCd.rating,
            location = base.location.ifBlank { incomingCd.location },
            notes = mergedNotes,
            tags = mergedTags,
            isWishlist = base.isWishlist && incomingCd.isWishlist,
            loanedTo = base.loanedTo.ifBlank { incomingCd.loanedTo },
            loanedDate = base.loanedDate ?: incomingCd.loanedDate,
            playCount = mergedPlayCount,
            lastPlayedEpochMs = mergedLastPlayed
        )
        val mergedTracks = if (existing.tracks.isNotEmpty()) existing.tracks else incomingTracks
        val seenPhotos = existing.photos.mapTo(HashSet()) { it.fileName }
        val mergedPhotos = existing.photos + incomingPhotos.filter { seenPhotos.add(it.fileName) }
        return CdWithTracks(cd = mergedCd, tracks = mergedTracks, photos = mergedPhotos)
    }

    companion object {
        /** Maximum number of simultaneous album-cover HTTP downloads in [downloadMissingCovers]. */
        private const val COVER_DOWNLOAD_CONCURRENCY = 4
    }
}
