// Copyright 2026 Paul Shaw
// SPDX-License-Identifier: Apache-2.0

package com.cdstore.app.data.local

import androidx.room.Dao
import androidx.room.Insert
import androidx.room.OnConflictStrategy
import androidx.room.Query
import androidx.room.Transaction
import androidx.room.Update
import kotlinx.coroutines.flow.Flow

/** Batched update payload for a single merged CD during [CdDao.applyMergedUpdatesTransaction]. */
data class MergedCdUpdate(
    val cd: CdEntity,
    val tracks: List<TrackEntity>,
    val photos: List<CdPhotoEntity>,
    val updateTracks: Boolean,
    val updatePhotos: Boolean
)

/** Compact SQL aggregate row used by [com.cdstore.app.widget.CdStoreWidgetProvider] to avoid loading all CDs. */
data class WidgetStatsRow(
    val ownedCount: Int,
    val totalDiscs: Int,
    val totalEstimatedValue: Double?,
    val totalPurchasePrice: Double?
)

/**
 * Room Data Access Object for all tables in [CdDatabase] (`cds`, `tracks`, `tracks_fts`,
 * `cd_photos`, `play_history`, `portfolio_snapshots`, and `pending_scans`).
 *
 * Key invariants:
 * - Queries returning [CdWithTracks] use `@Transaction` because Room executes separate parent and
 *   child `@Relation` queries and needs a consistent snapshot.
 * - Deleting rows from `cds` automatically cascades to `tracks`, `cd_photos`, and `play_history`
 *   via SQLite `ON DELETE CASCADE` foreign keys; callers must check media reference counts before
 *   deleting image files on disk and reassign `play_history` before deleting merged duplicates.
 * - Multi-ID operations chunk `IN (:ids)` lists into batches of 500 to stay safely below SQLite's
 *   `SQLITE_MAX_VARIABLE_NUMBER` bound (999 on older Android SQLite builds).
 */
@Dao
interface CdDao {

    // --- Collection & Detail Reads ---

    @Transaction
    @Query("SELECT * FROM cds ORDER BY addedAtEpochMs DESC")
    fun observeAllWithTracks(): Flow<List<CdWithTracks>>

    @Transaction
    @Query("SELECT * FROM cds ORDER BY addedAtEpochMs DESC")
    suspend fun getAllWithTracks(): List<CdWithTracks>

    /**
     * Streams lightweight [CdSummary] rows with a grouped SQL `LEFT JOIN` track count so list
     * screens avoid hydrating full track/photo relations and SQLite aggregates track counts in a
     * single pass over `index_tracks_cdId` instead of a correlated subquery per CD.
     */
    @Query(
        """
        SELECT cds.*, COALESCE(t.cnt, 0) AS trackCount
        FROM cds
        LEFT JOIN (SELECT cdId, COUNT(*) AS cnt FROM tracks GROUP BY cdId) t ON t.cdId = cds.id
        ORDER BY addedAtEpochMs DESC
        """
    )
    fun observeAllSummaries(): Flow<List<CdSummary>>

    /** Computes home-screen widget summary KPIs in SQL without loading every [CdEntity] into RAM. */
    @Query(
        """
        SELECT
            COUNT(*) AS ownedCount,
            COALESCE(SUM(CASE WHEN discCount > 1 THEN discCount ELSE 1 END), 0) AS totalDiscs,
            SUM(estimatedValue) AS totalEstimatedValue,
            SUM(purchasePrice) AS totalPurchasePrice
        FROM cds
        WHERE isWishlist = 0
        """
    )
    suspend fun getWidgetStats(): WidgetStatsRow

    /** Loads a single owned CD by primary key for home-screen widget display. */
    @Query("SELECT * FROM cds WHERE id = :id AND isWishlist = 0 LIMIT 1")
    suspend fun getOwnedCdById(id: Long): CdEntity?

    /** Picks a random owned CD directly in SQL, excluding [excludeId] when another copy exists. */
    @Query("SELECT * FROM cds WHERE isWishlist = 0 AND id != :excludeId ORDER BY RANDOM() LIMIT 1")
    suspend fun getRandomOwnedCdExcluding(excludeId: Long): CdEntity?

    /** Picks any single random owned CD directly in SQL (fallback when only one owned CD exists). */
    @Query("SELECT * FROM cds WHERE isWishlist = 0 ORDER BY RANDOM() LIMIT 1")
    suspend fun getAnyRandomOwnedCd(): CdEntity?

    @Query("SELECT * FROM cds ORDER BY addedAtEpochMs DESC")
    fun observeAllCdsOnly(): Flow<List<CdEntity>>

    @Query("SELECT * FROM cds ORDER BY addedAtEpochMs DESC")
    suspend fun getAllCdsOnly(): List<CdEntity>

    /** Streams aggregate CD, cover-art (local or remote), and attached-photo counts for backup UI. */
    @Query(
        """
        SELECT
            COUNT(*) AS cdCount,
            COALESCE(SUM(CASE WHEN (localCoverFileName IS NOT NULL AND localCoverFileName != '')
                OR (coverArtUrl IS NOT NULL AND coverArtUrl != '') THEN 1 ELSE 0 END), 0) AS coversCount,
            (SELECT COUNT(*) FROM cd_photos) AS photosCount
        FROM cds
        """
    )
    fun observeBackupCounts(): Flow<BackupCountsRow>

    // --- Search, Deduplication & Media Reference Checks ---

    /**
     * Substring track-title search fallback using SQLite `INSTR` (avoids `LIKE` wildcard escaping
     * and matches mid-word substrings that FTS4 prefix queries cannot match).
     *
     * @param lowerQuery Pre-lowercased search query string.
     */
    @Query("SELECT DISTINCT cdId FROM tracks WHERE INSTR(LOWER(title), :lowerQuery) > 0")
    suspend fun findCdIdsMatchingTrackTitle(lowerQuery: String): List<Long>

    /**
     * Fast token/prefix track-title search backed by the `tracks_fts` external-content FTS4 table.
     * Joins on `tracks.id = tracks_fts.rowid` (which equals `docid` in SQLite FTS4).
     *
     * @param ftsQuery Pre-sanitized FTS4 `MATCH` expression (e.g., `"word1* word2*"`).
     */
    @Query("SELECT DISTINCT t.cdId FROM tracks t JOIN tracks_fts f ON t.id = f.rowid WHERE tracks_fts MATCH :ftsQuery")
    suspend fun findCdIdsMatchingTrackTitleFts(ftsQuery: String): List<Long>

    /** Returns owned (non-wishlist) MusicBrainz release IDs present in [mbids] for search badges. */
    @Query("SELECT DISTINCT musicBrainzReleaseId FROM cds WHERE musicBrainzReleaseId IN (:mbids) AND isWishlist = 0")
    suspend fun findOwnedMusicBrainzIds(mbids: List<String>): List<String>

    /** Loads minimal identity keys for every CD to support fast duplicate checks during imports. */
    @Query("SELECT musicBrainzReleaseId, discogsReleaseId, normalizedBarcode, title, artist FROM cds")
    suspend fun getAllDedupKeys(): List<CdDedupKey>

    /** Counts CDs referencing [fileName] so local cover files are only deleted when unreferenced. */
    @Query("SELECT COUNT(*) FROM cds WHERE localCoverFileName = :fileName")
    suspend fun countByLocalCoverFileName(fileName: String): Int

    /** Counts photo rows referencing [fileName] so photo files are only deleted when unreferenced. */
    @Query("SELECT COUNT(*) FROM cd_photos WHERE fileName = :fileName")
    suspend fun countPhotosByFileName(fileName: String): Int

    @Transaction
    @Query("SELECT * FROM cds WHERE id = :id")
    fun observeByIdWithTracks(id: Long): Flow<CdWithTracks?>

    @Transaction
    @Query("SELECT * FROM cds WHERE id = :id")
    suspend fun getByIdWithTracks(id: Long): CdWithTracks?

    @Query("SELECT * FROM cds WHERE normalizedBarcode = :normalizedBarcode AND normalizedBarcode != '' ORDER BY addedAtEpochMs DESC")
    suspend fun findByNormalizedBarcode(normalizedBarcode: String): List<CdEntity>

    @Query("SELECT * FROM cds WHERE musicBrainzReleaseId = :mbid ORDER BY addedAtEpochMs DESC")
    suspend fun findByMusicBrainzReleaseId(mbid: String): List<CdEntity>

    @Query("SELECT * FROM cds WHERE LOWER(TRIM(title)) = LOWER(TRIM(:title)) AND LOWER(TRIM(artist)) = LOWER(TRIM(:artist)) ORDER BY addedAtEpochMs DESC")
    suspend fun findByTitleAndArtist(title: String, artist: String): List<CdEntity>

    // --- Filter Facets & Distinct Values ---

    @Query("SELECT DISTINCT location FROM cds WHERE TRIM(location) != '' ORDER BY location COLLATE NOCASE ASC")
    fun observeDistinctLocations(): Flow<List<String>>

    @Query("SELECT DISTINCT genre FROM cds WHERE genre IS NOT NULL AND TRIM(genre) != '' ORDER BY genre COLLATE NOCASE ASC")
    fun observeDistinctGenres(): Flow<List<String>>

    @Query("SELECT DISTINCT purchaseStore FROM cds WHERE TRIM(purchaseStore) != '' ORDER BY purchaseStore COLLATE NOCASE ASC")
    fun observeDistinctStores(): Flow<List<String>>

    @Query("SELECT DISTINCT tags FROM cds WHERE TRIM(tags) != ''")
    fun observeRawTags(): Flow<List<String>>

    // --- Single & Bulk CD Writes ---

    @Insert(onConflict = OnConflictStrategy.REPLACE)
    suspend fun insertCd(cd: CdEntity): Long

    @Update
    suspend fun updateCd(cd: CdEntity)

    @Insert(onConflict = OnConflictStrategy.REPLACE)
    suspend fun insertTracks(tracks: List<TrackEntity>)

    @Query("DELETE FROM tracks WHERE cdId = :cdId")
    suspend fun deleteTracksForCd(cdId: Long)

    @Insert(onConflict = OnConflictStrategy.REPLACE)
    suspend fun insertPhotos(photos: List<CdPhotoEntity>)

    @Query("DELETE FROM cd_photos WHERE cdId = :cdId")
    suspend fun deletePhotosForCd(cdId: Long)

    /**
     * Deletes a CD by ID. SQLite `ON DELETE CASCADE` automatically removes its `tracks` (and
     * `tracks_fts` entries via triggers), `cd_photos`, and `play_history` rows.
     */
    @Query("DELETE FROM cds WHERE id = :id")
    suspend fun deleteCdById(id: Long)

    @Query("UPDATE cds SET rating = :rating, updatedAtEpochMs = :updatedAt WHERE id = :id")
    suspend fun updateRating(id: Long, rating: Int, updatedAt: Long)

    @Query("UPDATE cds SET condition = :condition, updatedAtEpochMs = :updatedAt WHERE id = :id")
    suspend fun updateCondition(id: Long, condition: CdCondition, updatedAt: Long)

    @Query("UPDATE cds SET sleeveCondition = :sleeveCondition, updatedAtEpochMs = :updatedAt WHERE id = :id")
    suspend fun updateSleeveCondition(id: Long, sleeveCondition: CdCondition, updatedAt: Long)

    @Query("UPDATE cds SET isRipped = :isRipped, ripFormat = :ripFormat, rippedDate = :rippedDate, updatedAtEpochMs = :updatedAt WHERE id = :id")
    suspend fun updateRipStatus(
        id: Long,
        isRipped: Boolean,
        ripFormat: String,
        rippedDate: String?,
        updatedAt: Long
    )

    @Query("UPDATE cds SET location = :location, updatedAtEpochMs = :updatedAt WHERE id = :id")
    suspend fun updateLocation(id: Long, location: String, updatedAt: Long)

    /** Renames a shelf/location case-insensitively across all matching CDs; returns rows updated. */
    @Query("UPDATE cds SET location = :newLocation, updatedAtEpochMs = :updatedAt WHERE LOWER(TRIM(location)) = LOWER(TRIM(:oldLocation))")
    suspend fun renameLocation(oldLocation: String, newLocation: String, updatedAt: Long): Int

    @Query("UPDATE cds SET isWishlist = :isWishlist, updatedAtEpochMs = :updatedAt WHERE id IN (:ids)")
    suspend fun bulkUpdateWishlist(ids: List<Long>, isWishlist: Boolean, updatedAt: Long)

    @Query("UPDATE cds SET location = :location, updatedAtEpochMs = :updatedAt WHERE id IN (:ids)")
    suspend fun bulkUpdateLocation(ids: List<Long>, location: String, updatedAt: Long)

    @Query("UPDATE cds SET condition = :condition, updatedAtEpochMs = :updatedAt WHERE id IN (:ids)")
    suspend fun bulkUpdateCondition(ids: List<Long>, condition: CdCondition, updatedAt: Long)

    @Query("UPDATE cds SET isRipped = :isRipped, ripFormat = :ripFormat, rippedDate = :rippedDate, updatedAtEpochMs = :updatedAt WHERE id IN (:ids)")
    suspend fun bulkUpdateRipStatus(
        ids: List<Long>,
        isRipped: Boolean,
        ripFormat: String,
        rippedDate: String?,
        updatedAt: Long
    )

    @Query("SELECT * FROM cds WHERE id IN (:ids)")
    suspend fun getCdsByIds(ids: List<Long>): List<CdEntity>

    @Transaction
    @Query("SELECT * FROM cds WHERE id IN (:ids)")
    suspend fun getAllWithTracksByIds(ids: List<Long>): List<CdWithTracks>

    @Query("DELETE FROM cds WHERE id IN (:ids)")
    suspend fun deleteCdsByIds(ids: List<Long>)

    /** Returns all owned CDs currently marked as loaned out, oldest loan date first. */
    @Query("SELECT * FROM cds WHERE isWishlist = 0 AND TRIM(loanedTo) != '' ORDER BY loanedDate ASC")
    suspend fun getLoanedOutCds(): List<CdEntity>

    // --- Play History ---
    @Insert(onConflict = OnConflictStrategy.REPLACE)
    suspend fun insertPlayHistory(entry: PlayHistoryEntity): Long

    @Insert(onConflict = OnConflictStrategy.REPLACE)
    suspend fun insertPlayHistoryBatch(entries: List<PlayHistoryEntity>)

    @Query("SELECT * FROM play_history WHERE cdId = :cdId ORDER BY playedAtEpochMs DESC LIMIT 50")
    fun observePlayHistoryForCd(cdId: Long): Flow<List<PlayHistoryEntity>>

    @Query("SELECT * FROM play_history ORDER BY playedAtEpochMs DESC LIMIT 500")
    fun observeRecentPlayHistory(): Flow<List<PlayHistoryEntity>>

    @Query("SELECT * FROM play_history ORDER BY playedAtEpochMs DESC")
    suspend fun getAllPlayHistory(): List<PlayHistoryEntity>

    @Query("SELECT * FROM play_history WHERE cdId IN (:cdIds) ORDER BY playedAtEpochMs ASC")
    suspend fun getPlayHistoryForCds(cdIds: List<Long>): List<PlayHistoryEntity>

    /** Reassigns play history rows from duplicate CDs to [toCdId] prior to deleting duplicates. */
    @Query("UPDATE play_history SET cdId = :toCdId WHERE cdId IN (:fromCdIds)")
    suspend fun reassignPlayHistory(fromCdIds: List<Long>, toCdId: Long)

    @Query("DELETE FROM play_history WHERE id = :entryId")
    suspend fun deletePlayHistoryById(entryId: Long)

    @Query("SELECT MAX(playedAtEpochMs) FROM play_history WHERE cdId = :cdId")
    suspend fun getLatestPlayedAtForCd(cdId: Long): Long?

    /** Decrements `playCount` (clamped at 0) and reconciles `lastPlayedEpochMs` after deleting a play entry. */
    @Query("UPDATE cds SET playCount = MAX(0, playCount - 1), lastPlayedEpochMs = :lastPlayed, updatedAtEpochMs = :updatedAt WHERE id = :id")
    suspend fun decrementPlayCount(id: Long, lastPlayed: Long?, updatedAt: Long)

    /** Atomically increments a CD's play counter and inserts a matching [PlayHistoryEntity] row. */
    @Transaction
    suspend fun recordPlayWithHistory(id: Long, playedAt: Long, note: String = "") {
        recordPlay(id, playedAt)
        insertPlayHistory(PlayHistoryEntity(cdId = id, playedAtEpochMs = playedAt, note = note.trim()))
    }

    /** Atomically deletes a play history entry, recomputes the latest remaining timestamp, and decrements `playCount`. */
    @Transaction
    suspend fun deletePlayHistoryAndDecrement(entryId: Long, cdId: Long, updatedAt: Long) {
        deletePlayHistoryById(entryId)
        val latest = getLatestPlayedAtForCd(cdId)
        decrementPlayCount(cdId, latest, updatedAt)
    }

    /** Returns every non-blank local cover filename referenced in `cds` (used by orphan media cleanup). */
    @Query("SELECT localCoverFileName FROM cds WHERE localCoverFileName IS NOT NULL AND localCoverFileName != ''")
    suspend fun getAllReferencedCoverFileNames(): List<String>

    /** Returns every non-blank photo filename referenced in `cd_photos` (used by orphan media cleanup). */
    @Query("SELECT fileName FROM cd_photos WHERE fileName != ''")
    suspend fun getAllReferencedPhotoFileNames(): List<String>

    @Query("UPDATE cds SET discogsReleaseId = :discogsReleaseId, updatedAtEpochMs = :updatedAt WHERE id = :id")
    suspend fun updateDiscogsReleaseId(id: Long, discogsReleaseId: Long, updatedAt: Long)

    // --- Portfolio Value Snapshots ---
    @Insert(onConflict = OnConflictStrategy.REPLACE)
    suspend fun insertPortfolioSnapshot(snapshot: PortfolioSnapshotEntity): Long

    @Insert(onConflict = OnConflictStrategy.REPLACE)
    suspend fun insertPortfolioSnapshots(snapshots: List<PortfolioSnapshotEntity>)

    @Query("SELECT * FROM portfolio_snapshots ORDER BY recordedAtEpochMs ASC")
    fun observePortfolioSnapshots(): Flow<List<PortfolioSnapshotEntity>>

    @Query("SELECT * FROM portfolio_snapshots ORDER BY recordedAtEpochMs ASC")
    suspend fun getAllPortfolioSnapshots(): List<PortfolioSnapshotEntity>

    @Query("SELECT * FROM portfolio_snapshots ORDER BY recordedAtEpochMs DESC LIMIT 1")
    suspend fun getLatestPortfolioSnapshot(): PortfolioSnapshotEntity?

    // --- Offline Pending Barcode Queue ---
    @Insert(onConflict = OnConflictStrategy.REPLACE)
    suspend fun insertPendingScan(scan: PendingScanEntity): Long

    @Query("SELECT * FROM pending_scans ORDER BY scannedAtEpochMs DESC")
    fun observePendingScans(): Flow<List<PendingScanEntity>>

    @Query("SELECT * FROM pending_scans ORDER BY scannedAtEpochMs ASC")
    suspend fun getAllPendingScans(): List<PendingScanEntity>

    @Query("SELECT * FROM pending_scans WHERE normalizedBarcode = :normalizedBarcode LIMIT 1")
    suspend fun findPendingScanByBarcode(normalizedBarcode: String): PendingScanEntity?

    @Query("UPDATE pending_scans SET status = :status, lastError = :lastError WHERE id = :id")
    suspend fun updatePendingScanStatus(id: Long, status: String, lastError: String?)

    @Query("DELETE FROM pending_scans WHERE id = :id")
    suspend fun deletePendingScanById(id: Long)

    @Query("DELETE FROM pending_scans")
    suspend fun clearAllPendingScans()

    // --- Enrichment & Targeted Field Updates ---

    /**
     * Merges enriched remote metadata into a CD row using SQL `COALESCE` so any `null` parameter
     * preserves the existing local value instead of overwriting user-curated fields.
     */
    @Query("UPDATE cds SET genre = COALESCE(:genre, genre), label = COALESCE(:label, label), catalogNumber = COALESCE(:catalogNumber, catalogNumber), releaseYear = COALESCE(:releaseYear, releaseYear), releaseDate = COALESCE(:releaseDate, releaseDate), country = COALESCE(:country, country), coverArtUrl = COALESCE(:coverArtUrl, coverArtUrl), musicBrainzReleaseId = COALESCE(:mbid, musicBrainzReleaseId), updatedAtEpochMs = :updatedAt WHERE id = :id")
    suspend fun updateEnrichedMetadata(
        id: Long,
        genre: String?,
        label: String?,
        catalogNumber: String?,
        releaseYear: Int?,
        releaseDate: String?,
        country: String?,
        coverArtUrl: String?,
        mbid: String?,
        updatedAt: Long
    )

    @Query("SELECT DISTINCT cdId FROM tracks")
    suspend fun getCdIdsWithTracks(): List<Long>

    @Query("SELECT COUNT(*) FROM tracks WHERE cdId = :cdId")
    suspend fun countTracksForCd(cdId: Long): Int

    @Query("SELECT fileName FROM cd_photos WHERE cdId IN (:cdIds)")
    suspend fun getPhotoFileNamesForCds(cdIds: List<Long>): List<String>

    @Query("SELECT * FROM cd_photos WHERE cdId = :cdId")
    suspend fun getPhotosForCd(cdId: Long): List<CdPhotoEntity>

    @Query("UPDATE cds SET purchasePrice = :purchasePrice, updatedAtEpochMs = :updatedAt WHERE id = :id")
    suspend fun updatePurchasePrice(id: Long, purchasePrice: Double?, updatedAt: Long)

    @Query("UPDATE cds SET purchaseDate = :purchaseDate, purchaseStore = :purchaseStore, updatedAtEpochMs = :updatedAt WHERE id = :id")
    suspend fun updatePurchaseDetails(id: Long, purchaseDate: String?, purchaseStore: String, updatedAt: Long)

    /** Updates estimated market value while preserving an existing `discogsReleaseId` when `null`. */
    @Query("UPDATE cds SET estimatedValue = :estimatedValue, discogsReleaseId = COALESCE(:discogsReleaseId, discogsReleaseId), updatedAtEpochMs = :updatedAt WHERE id = :id")
    suspend fun updateEstimatedValue(id: Long, estimatedValue: Double?, discogsReleaseId: Long?, updatedAt: Long)

    @Query("UPDATE cds SET tags = :tags, updatedAtEpochMs = :updatedAt WHERE id = :id")
    suspend fun updateTags(id: Long, tags: String, updatedAt: Long)

    @Query("UPDATE cds SET loanedTo = :loanedTo, loanedDate = :loanedDate, updatedAtEpochMs = :updatedAt WHERE id = :id")
    suspend fun updateLoan(id: Long, loanedTo: String, loanedDate: String?, updatedAt: Long)

    @Query("UPDATE cds SET playCount = playCount + 1, lastPlayedEpochMs = :playedAt, updatedAtEpochMs = :playedAt WHERE id = :id")
    suspend fun recordPlay(id: Long, playedAt: Long)

    /** Promotes a wishlist item into the owned collection with initial condition and purchase details. */
    @Query("UPDATE cds SET isWishlist = 0, condition = :condition, purchasePrice = :purchasePrice, purchaseDate = :purchaseDate, location = :location, updatedAtEpochMs = :updatedAt WHERE id = :id")
    suspend fun moveWishlistToCollection(
        id: Long,
        condition: CdCondition,
        purchasePrice: Double?,
        purchaseDate: String?,
        location: String,
        updatedAt: Long
    )

    @Query("UPDATE cds SET localCoverFileName = :fileName, updatedAtEpochMs = :updatedAt WHERE id = :id")
    suspend fun updateLocalCoverFileName(id: Long, fileName: String?, updatedAt: Long)

    // --- Atomic Multi-Table Transactions ---

    @Transaction
    suspend fun updateLocalCoverFileNames(updates: List<Pair<Long, String>>, updatedAt: Long) {
        for ((cdId, fileName) in updates) {
            updateLocalCoverFileName(cdId, fileName, updatedAt)
        }
    }

    /**
     * Inserts a CD together with its tracks and photos in one transaction, resetting child primary
     * keys to `0L` and stamping the newly generated `cdId`.
     */
    @Transaction
    suspend fun insertCdWithTracksAndPhotos(
        cd: CdEntity,
        tracks: List<TrackEntity>,
        photos: List<CdPhotoEntity> = emptyList()
    ): Long {
        val insertedId = insertCd(cd)
        if (tracks.isNotEmpty()) {
            insertTracks(tracks.map { it.copy(id = 0L, cdId = insertedId) })
        }
        if (photos.isNotEmpty()) {
            insertPhotos(photos.map { it.copy(id = 0L, cdId = insertedId) })
        }
        return insertedId
    }

    /**
     * Bulk-inserts CDs alongside their tracks, photos, and optional play history (keyed by item
     * index in [items]) inside a single transaction for backup restores, CSV/Discogs imports, and
     * undo-delete restoration.
     */
    @Transaction
    suspend fun insertBatchWithTracksAndPhotos(
        items: List<CdWithTracks>,
        playHistoryByItemIndex: Map<Int, List<PlayHistoryEntity>> = emptyMap()
    ) {
        items.forEachIndexed { index, item ->
            val insertedId = insertCd(item.cd)
            if (item.tracks.isNotEmpty()) {
                insertTracks(item.tracks.map { it.copy(id = 0L, cdId = insertedId) })
            }
            if (item.photos.isNotEmpty()) {
                insertPhotos(item.photos.map { it.copy(id = 0L, cdId = insertedId) })
            }
            val history = playHistoryByItemIndex[index]
            if (!history.isNullOrEmpty()) {
                insertPlayHistoryBatch(history.map { it.copy(id = 0L, cdId = insertedId) })
            }
        }
    }

    @Transaction
    suspend fun bulkUpdateTagsTransaction(updates: List<Pair<Long, String>>, updatedAt: Long) {
        for ((cdId, tags) in updates) {
            updateTags(cdId, tags, updatedAt)
        }
    }

    /**
     * Captures a full undo snapshot (CDs, tracks, photos, and play history) and deletes [uniqueIds]
     * atomically. Chunks `IN` queries to 500 IDs to stay under SQLite's bind-variable limit.
     */
    @Transaction
    suspend fun snapshotAndDeleteCdsTransaction(uniqueIds: List<Long>): Pair<List<CdWithTracks>, List<PlayHistoryEntity>> {
        val items = mutableListOf<CdWithTracks>()
        val history = mutableListOf<PlayHistoryEntity>()
        // Chunking at 500 avoids exceeding SQLITE_MAX_VARIABLE_NUMBER (999 on older Android builds).
        for (chunk in uniqueIds.chunked(500)) {
            items.addAll(getAllWithTracksByIds(chunk))
            history.addAll(getPlayHistoryForCds(chunk))
            deleteCdsByIds(chunk)
        }
        return items to history
    }

    /**
     * Merges duplicate CDs into [primaryId] atomically: migrates listening history first, updates
     * the surviving CD (and optionally its tracks/photos), then deletes [removedIds].
     */
    @Transaction
    suspend fun mergeDuplicateCdsTransaction(
        primaryId: Long,
        removedIds: List<Long>,
        mergedCd: CdEntity,
        bestTracks: List<TrackEntity>,
        combinedPhotos: List<CdPhotoEntity>,
        updateTracks: Boolean,
        updatePhotos: Boolean
    ) {
        // Reassign play_history BEFORE deleting duplicates; otherwise ON DELETE CASCADE wipes it.
        for (chunk in removedIds.chunked(500)) {
            reassignPlayHistory(chunk, primaryId)
        }
        updateCdWithTracksAndPhotos(
            cd = mergedCd,
            tracks = bestTracks,
            photos = combinedPhotos,
            updateTracks = updateTracks,
            updatePhotos = updatePhotos
        )
        for (chunk in removedIds.chunked(500)) {
            deleteCdsByIds(chunk)
        }
    }

    /**
     * Commits all merged CD updates and newly deduplicated play-history rows in a single SQLite
     * transaction during `MERGE_EXISTING` restores, skipping track/photo table rewrites (and
     * `tracks_fts` trigger churn) whenever child lists did not change.
     */
    @Transaction
    suspend fun applyMergedUpdatesTransaction(
        updates: List<MergedCdUpdate>,
        newPlayHistory: List<PlayHistoryEntity>
    ) {
        for (update in updates) {
            updateCdWithTracksAndPhotos(
                cd = update.cd,
                tracks = update.tracks,
                photos = update.photos,
                updateTracks = update.updateTracks,
                updatePhotos = update.updatePhotos
            )
        }
        if (newPlayHistory.isNotEmpty()) {
            insertPlayHistoryBatch(newPlayHistory)
        }
    }

    /**
     * Updates a CD row and, when requested via [updateTracks] / [updatePhotos], replaces its child
     * tracklist and/or photo rows in a single transaction.
     */
    @Transaction
    suspend fun updateCdWithTracksAndPhotos(
        cd: CdEntity,
        tracks: List<TrackEntity>,
        photos: List<CdPhotoEntity> = emptyList(),
        updateTracks: Boolean = true,
        updatePhotos: Boolean = true
    ) {
        updateCd(cd.copy(updatedAtEpochMs = System.currentTimeMillis()))
        if (updateTracks) {
            deleteTracksForCd(cd.id)
            if (tracks.isNotEmpty()) {
                insertTracks(tracks.map { it.copy(id = 0L, cdId = cd.id) })
            }
        }
        if (updatePhotos) {
            deletePhotosForCd(cd.id)
            if (photos.isNotEmpty()) {
                insertPhotos(photos.map { it.copy(id = 0L, cdId = cd.id) })
            }
        }
    }
}
