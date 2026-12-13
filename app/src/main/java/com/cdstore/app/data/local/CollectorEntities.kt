// Copyright 2026 Paul Shaw
// SPDX-License-Identifier: Apache-2.0

package com.cdstore.app.data.local

import androidx.room.Entity
import androidx.room.ForeignKey
import androidx.room.Fts4
import androidx.room.Index
import androidx.room.PrimaryKey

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

@Entity(tableName = "tracks_fts")
@Fts4(contentEntity = TrackEntity::class)
data class TrackFtsEntity(
    val title: String
)
