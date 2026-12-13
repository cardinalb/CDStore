// Copyright 2026 Paul Shaw
// SPDX-License-Identifier: Apache-2.0

package com.cdstore.app.data.local

import androidx.room.Entity
import androidx.room.ForeignKey
import androidx.room.Index
import androidx.room.PrimaryKey

/**
 * Room entity representing a single track on a [CdEntity].
 *
 * Linked to `cds(id)` with `ON DELETE CASCADE` so deleting a CD automatically removes its tracks
 * (which in turn fires the `tracks_fts` `BEFORE DELETE` sync trigger to purge stale FTS4 entries).
 * The `cdId` index accelerates both `@Relation` joins and cascading deletes.
 *
 * @property cdId Foreign key referencing [CdEntity.id].
 * @property discNumber 1-based disc index for multi-disc sets.
 * @property trackNumber Numeric sort key within a disc.
 * @property trackNumberDisplay Original display label from MusicBrainz/Discogs (e.g., `"1"`, `"A1"`, `"1-01"`).
 * @property title Track title; indexed in the `tracks_fts` FTS4 virtual table ([TrackFtsEntity]).
 * @property durationMs Track length in milliseconds, or `null` when unavailable from metadata.
 */
@Entity(
    tableName = "tracks",
    foreignKeys = [
        ForeignKey(
            entity = CdEntity::class,
            parentColumns = ["id"],
            childColumns = ["cdId"],
            onDelete = ForeignKey.CASCADE
        )
    ],
    indices = [Index(value = ["cdId"])]
)
data class TrackEntity(
    @PrimaryKey(autoGenerate = true)
    val id: Long = 0L,
    val cdId: Long = 0L,
    val discNumber: Int = 1,
    val trackNumber: Int,
    val trackNumberDisplay: String = trackNumber.toString(),
    val title: String,
    val durationMs: Long? = null
)
