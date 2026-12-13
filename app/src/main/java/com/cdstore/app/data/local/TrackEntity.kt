// Copyright 2026 Paul Shaw
// SPDX-License-Identifier: Apache-2.0

package com.cdstore.app.data.local

import androidx.room.Entity
import androidx.room.ForeignKey
import androidx.room.Index
import androidx.room.PrimaryKey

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
