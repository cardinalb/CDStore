// Copyright 2026 Paul Shaw
// SPDX-License-Identifier: Apache-2.0

package com.cdstore.app.data.local

import androidx.room.Entity
import androidx.room.ForeignKey
import androidx.room.Index
import androidx.room.PrimaryKey

/**
 * Room entity storing metadata for a user-attached photograph (e.g., booklet, disc face, matrix,
 * or back cover) linked to a [CdEntity].
 *
 * Enforces an `ON DELETE CASCADE` foreign key to `cds(id)` so deleting a CD automatically removes
 * its photo records. The indexed `cdId` column avoids full-table scans during parent deletes and
 * relation joins. Physical JPEG files live in `cd_media/photos/` under [fileName] and must be
 * deleted separately via `CdMediaStore` once unreferenced.
 *
 * @property cdId Foreign key referencing [CdEntity.id].
 * @property fileName Sanitized basename within `cd_media/photos/` (never a full path).
 * @property caption Optional user-entered description shown in the gallery.
 */
@Entity(
    tableName = "cd_photos",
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
data class CdPhotoEntity(
    @PrimaryKey(autoGenerate = true)
    val id: Long = 0L,
    val cdId: Long = 0L,
    val fileName: String,
    val caption: String = "",
    val addedAtEpochMs: Long = System.currentTimeMillis()
)
