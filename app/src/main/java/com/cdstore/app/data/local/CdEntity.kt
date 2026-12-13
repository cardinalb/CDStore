// Copyright 2026 Paul Shaw
// SPDX-License-Identifier: Apache-2.0

package com.cdstore.app.data.local

import androidx.room.Entity
import androidx.room.Index
import androidx.room.PrimaryKey

@Entity(
    tableName = "cds",
    indices = [
        Index(value = ["normalizedBarcode"]),
        Index(value = ["musicBrainzReleaseId"]),
        Index(value = ["artist"]),
        Index(value = ["title"]),
        Index(value = ["addedAtEpochMs"]),
        Index(value = ["isWishlist"]),
        Index(value = ["discogsReleaseId"]),
        Index(value = ["location"])
    ]
)
data class CdEntity(
    @PrimaryKey(autoGenerate = true)
    val id: Long = 0L,
    val barcode: String = "",
    val normalizedBarcode: String = "",
    val musicBrainzReleaseId: String? = null,
    val musicBrainzReleaseGroupId: String? = null,
    val discogsReleaseId: Long? = null,
    val title: String,
    val artist: String,
    val releaseYear: Int? = null,
    val releaseDate: String? = null,
    val label: String? = null,
    val catalogNumber: String? = null,
    val country: String? = null,
    val format: String = "CD",
    val discCount: Int = 1,
    val genre: String? = null,
    val coverArtUrl: String? = null,
    val localCoverFileName: String? = null,
    val condition: CdCondition = CdCondition.UNSPECIFIED,
    val sleeveCondition: CdCondition = CdCondition.UNSPECIFIED,
    val packagingType: String = "",
    val matrixRunout: String = "",
    val ifpiCode: String = "",
    val isRipped: Boolean = false,
    val ripFormat: String = "",
    val rippedDate: String? = null,
    val purchasePrice: Double? = null,
    val purchaseDate: String? = null,
    val purchaseStore: String = "",
    val estimatedValue: Double? = null,
    val rating: Int = 0, // 0 = unrated, 1..5 stars
    val location: String = "",
    val notes: String = "",
    val tags: String = "", // Comma-separated custom tags
    val isWishlist: Boolean = false,
    val loanedTo: String = "",
    val loanedDate: String? = null,
    val playCount: Int = 0,
    val lastPlayedEpochMs: Long? = null,
    val addedAtEpochMs: Long = System.currentTimeMillis(),
    val updatedAtEpochMs: Long = System.currentTimeMillis()
) {
    val isLoanedOut: Boolean
        get() = loanedTo.isNotBlank()

    fun parsedTags(): List<String> = tags
        .split(",")
        .map { it.trim() }
        .filter { it.isNotEmpty() }
        .distinctBy { it.lowercase() }
}
