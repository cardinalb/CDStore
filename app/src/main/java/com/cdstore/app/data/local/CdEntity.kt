// Copyright 2026 Paul Shaw
// SPDX-License-Identifier: Apache-2.0

package com.cdstore.app.data.local

import androidx.room.Entity
import androidx.room.Index
import androidx.room.PrimaryKey

/**
 * Primary Room entity representing a single CD entry in either the owned collection or wishlist.
 *
 * Deleting a row from `cds` cascades automatically via SQLite foreign keys to its child rows in
 * `tracks` ([TrackEntity]), `cd_photos` ([CdPhotoEntity]), and `play_history` ([PlayHistoryEntity]).
 * Local image files referenced by [localCoverFileName] are managed separately on disk by
 * `CdMediaStore` and must be reference-checked before deletion.
 *
 * Indices cover the most frequent query/sort/dedup predicates: barcode, MusicBrainz and Discogs
 * release IDs, artist/title sorting, default `addedAtEpochMs` ordering, wishlist filtering, and
 * storage location filtering.
 *
 * @property barcode Raw barcode string as scanned or entered by the user.
 * @property normalizedBarcode Canonical digit-only barcode used for duplicate matching and lookups.
 * @property localCoverFileName Sanitized filename relative to `cd_media/covers/` when cached locally.
 * @property condition Goldmine grade for the disc media itself.
 * @property sleeveCondition Goldmine grade for the jewel case, digipak, or booklet.
 * @property matrixRunout Pressing matrix / runout etching from the inner disc ring.
 * @property ifpiCode Mastering/mould SID (IFPI) code identifying the pressing plant.
 * @property releaseDate Optional ISO-8601 date string (`YYYY`, `YYYY-MM`, or `YYYY-MM-DD`).
 * @property purchaseDate Optional ISO-8601 date string (`YYYY-MM-DD`).
 * @property rippedDate Optional ISO-8601 date string (`YYYY-MM-DD`) when digitally ripped.
 * @property loanedDate Optional ISO-8601 date string (`YYYY-MM-DD`) when loaned out.
 * @property rating User star rating (`0` = unrated, `1..5` stars).
 * @property tags Comma-separated custom user tags; parse via [parsedTags].
 */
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
    /** `true` when this CD is currently marked as loaned to someone. */
    val isLoanedOut: Boolean
        get() = loanedTo.isNotBlank()

    /**
     * Splits the comma-separated [tags] column into trimmed, non-empty tags, deduplicating
     * case-insensitively while preserving the first-seen casing.
     */
    fun parsedTags(): List<String> = tags
        .split(",")
        .map { it.trim() }
        .filter { it.isNotEmpty() }
        .distinctBy { it.lowercase() }
}
