// Copyright 2026 Paul Shaw
// SPDX-License-Identifier: Apache-2.0

package com.cdstore.app.data.local

import androidx.room.Embedded
import androidx.room.Relation

/**
 * Aggregate Room relation combining a [CdEntity] with its child [TrackEntity] and [CdPhotoEntity]
 * rows.
 *
 * Queries returning this type must be annotated with `@Transaction` because Room fetches the
 * parent and each `@Relation` list in separate SQL statements. Since Room does not guarantee
 * ordering of `@Relation` collections, use [sortedTracks] and [sortedPhotos] for UI display.
 */
data class CdWithTracks(
    @Embedded
    val cd: CdEntity,
    @Relation(
        parentColumn = "id",
        entityColumn = "cdId"
    )
    val tracks: List<TrackEntity>,
    @Relation(
        parentColumn = "id",
        entityColumn = "cdId"
    )
    val photos: List<CdPhotoEntity> = emptyList()
) {
    /** Tracks deterministically ordered by disc number, then track number. */
    val sortedTracks: List<TrackEntity>
        get() = tracks.sortedWith(TRACK_COMPARATOR)

    /** Attached photos ordered chronologically from oldest to newest. */
    val sortedPhotos: List<CdPhotoEntity>
        get() = photos.sortedBy { it.addedAtEpochMs }

    /** Sum of known track durations in milliseconds (tracks with `null` duration contribute `0`). */
    val totalDurationMs: Long
        get() = tracks.sumOf { it.durationMs ?: 0L }

    companion object {
        private val TRACK_COMPARATOR =
            compareBy<TrackEntity> { it.discNumber }.thenBy { it.trackNumber }
    }
}

/**
 * Lightweight list projection pairing a [CdEntity] with its SQL-computed [trackCount], avoiding
 * the memory overhead of hydrating full track and photo lists on collection browse screens.
 */
data class CdSummary(
    @Embedded
    val cd: CdEntity,
    val trackCount: Int
)

/** Aggregate counts displayed on backup and storage screens (CDs, cover images, attached photos). */
data class BackupCountsRow(
    val cdCount: Int,
    val coversCount: Int,
    val photosCount: Int
)

/** Minimal projection of identity fields used for fast in-memory duplicate checks during imports. */
data class CdDedupKey(
    val musicBrainzReleaseId: String?,
    val discogsReleaseId: Long? = null,
    val normalizedBarcode: String,
    val title: String,
    val artist: String
)
