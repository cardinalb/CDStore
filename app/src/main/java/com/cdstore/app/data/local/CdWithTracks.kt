// Copyright 2026 Paul Shaw
// SPDX-License-Identifier: Apache-2.0

package com.cdstore.app.data.local

import androidx.room.Embedded
import androidx.room.Relation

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
    val sortedTracks: List<TrackEntity>
        get() = tracks.sortedWith(TRACK_COMPARATOR)

    val sortedPhotos: List<CdPhotoEntity>
        get() = photos.sortedBy { it.addedAtEpochMs }

    val totalDurationMs: Long
        get() = tracks.sumOf { it.durationMs ?: 0L }

    companion object {
        private val TRACK_COMPARATOR =
            compareBy<TrackEntity> { it.discNumber }.thenBy { it.trackNumber }
    }
}

data class CdSummary(
    @Embedded
    val cd: CdEntity,
    val trackCount: Int
)

data class BackupCountsRow(
    val cdCount: Int,
    val coversCount: Int,
    val photosCount: Int
)

data class CdDedupKey(
    val musicBrainzReleaseId: String?,
    val discogsReleaseId: Long? = null,
    val normalizedBarcode: String,
    val title: String,
    val artist: String
)
