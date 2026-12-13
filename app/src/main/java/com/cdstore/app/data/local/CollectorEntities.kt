// Copyright 2026 Paul Shaw
// SPDX-License-Identifier: Apache-2.0

package com.cdstore.app.data.local

import androidx.room.Entity
import androidx.room.ForeignKey
import androidx.room.Fts4
import androidx.room.Index
import androidx.room.PrimaryKey

/**
 * Individual listening session logged against a [CdEntity].
 *
 * Linked to `cds(id)` with `ON DELETE CASCADE` so deleting a CD cleans up its history. Note that
 * duplicate-merge operations must reassign `cdId` to the surviving CD *before* deleting duplicate
 * rows so listening history is not lost to the cascade.
 *
 * Indexed on `cdId` (for per-CD history queries and FK cascades) and `playedAtEpochMs` (for
 * chronological listening timelines).
 */
@Entity(
    tableName = "play_history",
    foreignKeys = [
        ForeignKey(
            entity = CdEntity::class,
            parentColumns = ["id"],
            childColumns = ["cdId"],
            onDelete = ForeignKey.CASCADE
        )
    ],
    indices = [
        Index(value = ["cdId"]),
        Index(value = ["playedAtEpochMs"])
    ]
)
data class PlayHistoryEntity(
    @PrimaryKey(autoGenerate = true)
    val id: Long = 0L,
    val cdId: Long,
    val playedAtEpochMs: Long = System.currentTimeMillis(),
    val note: String = ""
)

/**
 * Point-in-time aggregate snapshot of collection size, cumulative spend, and estimated market
 * value, used to render portfolio valuation trends over time.
 *
 * Indexed on [recordedAtEpochMs] for fast chronological chart queries and latest-snapshot lookups.
 */
@Entity(
    tableName = "portfolio_snapshots",
    indices = [Index(value = ["recordedAtEpochMs"])]
)
data class PortfolioSnapshotEntity(
    @PrimaryKey(autoGenerate = true)
    val id: Long = 0L,
    val recordedAtEpochMs: Long = System.currentTimeMillis(),
    val ownedCount: Int = 0,
    val totalSpent: Double = 0.0,
    val totalEstimatedValue: Double = 0.0
)

/**
 * Queued barcode scan captured while offline (or deferred for batch lookup) awaiting remote
 * metadata resolution.
 *
 * Captures the user's chosen [defaultCondition] and [defaultLocation] at scan time so resolved
 * entries inherit them automatically. Indexed on [normalizedBarcode] to prevent duplicate queue
 * entries for repeated scans.
 *
 * @property status Processing state — one of [STATUS_PENDING], [STATUS_NEEDS_REVIEW],
 *   [STATUS_NOT_FOUND], or [STATUS_FAILED].
 */
@Entity(
    tableName = "pending_scans",
    indices = [Index(value = ["normalizedBarcode"])]
)
data class PendingScanEntity(
    @PrimaryKey(autoGenerate = true)
    val id: Long = 0L,
    val barcode: String,
    val normalizedBarcode: String,
    val scannedAtEpochMs: Long = System.currentTimeMillis(),
    val defaultCondition: CdCondition = CdCondition.VERY_GOOD_PLUS,
    val defaultLocation: String = "",
    val status: String = STATUS_PENDING,
    val lastError: String? = null
) {
    companion object {
        const val STATUS_PENDING = "PENDING"
        const val STATUS_NEEDS_REVIEW = "NEEDS_REVIEW"
        const val STATUS_NOT_FOUND = "NOT_FOUND"
        const val STATUS_FAILED = "FAILED"
    }
}

/**
 * SQLite FTS4 external-content virtual table indexing [TrackEntity.title] for fast token-based
 * track search across large collections.
 *
 * Because `contentEntity = TrackEntity::class` uses SQLite's external-content FTS4 mode, track
 * titles are not duplicated on disk; instead, Room generates `BEFORE UPDATE`, `BEFORE DELETE`,
 * `AFTER UPDATE`, and `AFTER INSERT` triggers on `tracks` (mirrored in `CdDatabase.MIGRATION_6_7`)
 * that keep `tracks_fts.docid` synchronized with `tracks.rowid` (which aliases `tracks.id`).
 */
@Entity(tableName = "tracks_fts")
@Fts4(contentEntity = TrackEntity::class)
data class TrackFtsEntity(
    val title: String
)
