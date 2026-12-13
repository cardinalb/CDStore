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

@Dao
interface CdDao {
    @Transaction
    @Query("SELECT * FROM cds ORDER BY addedAtEpochMs DESC")
    fun observeAllWithTracks(): Flow<List<CdWithTracks>>

    @Transaction
    @Query("SELECT * FROM cds ORDER BY addedAtEpochMs DESC")
    suspend fun getAllWithTracks(): List<CdWithTracks>

    @Query(
        """
        SELECT cds.*, (SELECT COUNT(*) FROM tracks WHERE tracks.cdId = cds.id) AS trackCount
        FROM cds
        ORDER BY addedAtEpochMs DESC
        """
    )
    fun observeAllSummaries(): Flow<List<CdSummary>>

    @Query("SELECT * FROM cds ORDER BY addedAtEpochMs DESC")
    fun observeAllCdsOnly(): Flow<List<CdEntity>>

    @Query("SELECT * FROM cds ORDER BY addedAtEpochMs DESC")
    suspend fun getAllCdsOnly(): List<CdEntity>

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

    @Query("SELECT DISTINCT cdId FROM tracks WHERE INSTR(LOWER(title), :lowerQuery) > 0")
    suspend fun findCdIdsMatchingTrackTitle(lowerQuery: String): List<Long>

    @Query("SELECT DISTINCT t.cdId FROM tracks t JOIN tracks_fts f ON t.id = f.rowid WHERE tracks_fts MATCH :ftsQuery")
    suspend fun findCdIdsMatchingTrackTitleFts(ftsQuery: String): List<Long>

    @Query("SELECT DISTINCT musicBrainzReleaseId FROM cds WHERE musicBrainzReleaseId IN (:mbids) AND isWishlist = 0")
    suspend fun findOwnedMusicBrainzIds(mbids: List<String>): List<String>

    @Query("SELECT musicBrainzReleaseId, discogsReleaseId, normalizedBarcode, title, artist FROM cds")
    suspend fun getAllDedupKeys(): List<CdDedupKey>

    @Query("SELECT COUNT(*) FROM cds WHERE localCoverFileName = :fileName")
    suspend fun countByLocalCoverFileName(fileName: String): Int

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

    @Query("SELECT DISTINCT location FROM cds WHERE TRIM(location) != '' ORDER BY location COLLATE NOCASE ASC")
    fun observeDistinctLocations(): Flow<List<String>>

    @Query("SELECT DISTINCT genre FROM cds WHERE genre IS NOT NULL AND TRIM(genre) != '' ORDER BY genre COLLATE NOCASE ASC")
    fun observeDistinctGenres(): Flow<List<String>>

    @Query("SELECT DISTINCT purchaseStore FROM cds WHERE TRIM(purchaseStore) != '' ORDER BY purchaseStore COLLATE NOCASE ASC")
    fun observeDistinctStores(): Flow<List<String>>

    @Query("SELECT DISTINCT tags FROM cds WHERE TRIM(tags) != ''")
    fun observeRawTags(): Flow<List<String>>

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

    @Query("UPDATE play_history SET cdId = :toCdId WHERE cdId IN (:fromCdIds)")
    suspend fun reassignPlayHistory(fromCdIds: List<Long>, toCdId: Long)

    @Query("DELETE FROM play_history WHERE id = :entryId")
    suspend fun deletePlayHistoryById(entryId: Long)

    @Query("SELECT MAX(playedAtEpochMs) FROM play_history WHERE cdId = :cdId")
    suspend fun getLatestPlayedAtForCd(cdId: Long): Long?

    @Query("UPDATE cds SET playCount = MAX(0, playCount - 1), lastPlayedEpochMs = :lastPlayed, updatedAtEpochMs = :updatedAt WHERE id = :id")
    suspend fun decrementPlayCount(id: Long, lastPlayed: Long?, updatedAt: Long)

    @Transaction
    suspend fun recordPlayWithHistory(id: Long, playedAt: Long, note: String = "") {
        recordPlay(id, playedAt)
        insertPlayHistory(PlayHistoryEntity(cdId = id, playedAtEpochMs = playedAt, note = note.trim()))
    }

    @Transaction
    suspend fun deletePlayHistoryAndDecrement(entryId: Long, cdId: Long, updatedAt: Long) {
        deletePlayHistoryById(entryId)
        val latest = getLatestPlayedAtForCd(cdId)
        decrementPlayCount(cdId, latest, updatedAt)
    }

    @Query("SELECT localCoverFileName FROM cds WHERE localCoverFileName IS NOT NULL AND localCoverFileName != ''")
    suspend fun getAllReferencedCoverFileNames(): List<String>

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

    // --- Enrichment helpers ---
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

    @Query("UPDATE cds SET estimatedValue = :estimatedValue, discogsReleaseId = COALESCE(:discogsReleaseId, discogsReleaseId), updatedAtEpochMs = :updatedAt WHERE id = :id")
    suspend fun updateEstimatedValue(id: Long, estimatedValue: Double?, discogsReleaseId: Long?, updatedAt: Long)

    @Query("UPDATE cds SET tags = :tags, updatedAtEpochMs = :updatedAt WHERE id = :id")
    suspend fun updateTags(id: Long, tags: String, updatedAt: Long)

    @Query("UPDATE cds SET loanedTo = :loanedTo, loanedDate = :loanedDate, updatedAtEpochMs = :updatedAt WHERE id = :id")
    suspend fun updateLoan(id: Long, loanedTo: String, loanedDate: String?, updatedAt: Long)

    @Query("UPDATE cds SET playCount = playCount + 1, lastPlayedEpochMs = :playedAt, updatedAtEpochMs = :playedAt WHERE id = :id")
    suspend fun recordPlay(id: Long, playedAt: Long)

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

    @Transaction
    suspend fun updateLocalCoverFileNames(updates: List<Pair<Long, String>>, updatedAt: Long) {
        for ((cdId, fileName) in updates) {
            updateLocalCoverFileName(cdId, fileName, updatedAt)
        }
    }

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

    @Transaction
    suspend fun snapshotAndDeleteCdsTransaction(uniqueIds: List<Long>): Pair<List<CdWithTracks>, List<PlayHistoryEntity>> {
        val items = mutableListOf<CdWithTracks>()
        val history = mutableListOf<PlayHistoryEntity>()
        for (chunk in uniqueIds.chunked(500)) {
            items.addAll(getAllWithTracksByIds(chunk))
            history.addAll(getPlayHistoryForCds(chunk))
            deleteCdsByIds(chunk)
        }
        return items to history
    }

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
