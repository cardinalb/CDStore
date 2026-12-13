// Copyright 2026 Paul Shaw
// SPDX-License-Identifier: Apache-2.0

package com.cdstore.app.ui.collection

import com.cdstore.app.data.local.CdCondition
import com.cdstore.app.data.local.CdEntity
import com.cdstore.app.data.local.CdSummary
import com.cdstore.app.data.local.CdWithTracks

enum class SortOption(val label: String) {
    DATE_ADDED_DESC("Recently Added"),
    DATE_ADDED_ASC("Oldest Added"),
    ARTIST_ASC("Artist (A–Z)"),
    TITLE_ASC("Title (A–Z)"),
    YEAR_DESC("Release Year (Newest)"),
    YEAR_ASC("Release Year (Oldest)"),
    RATING_DESC("Highest Rated"),
    PRICE_DESC("Price Paid (High–Low)"),
    PRICE_ASC("Price Paid (Low–High)"),
    PLAYS_DESC("Most Played");

    companion object {
        fun fromName(name: String?): SortOption =
            entries.firstOrNull { it.name.equals(name, ignoreCase = true) } ?: DATE_ADDED_DESC
    }
}

enum class GroupMode(val label: String) {
    NONE("No Grouping"),
    ARTIST("Group by Artist"),
    LOCATION("Group by Shelf"),
    DECADE("Group by Decade");

    companion object {
        fun fromName(name: String?): GroupMode =
            entries.firstOrNull { it.name.equals(name, ignoreCase = true) } ?: NONE
    }
}

data class CdGroupSection(
    val key: String,
    val title: String,
    val items: List<CdSummary>
)

data class CollectionFilterState(
    val query: String = "",
    val showWishlist: Boolean = false,
    val loanedOutOnly: Boolean = false,
    val unrippedOnly: Boolean = false,
    val rippedOnly: Boolean = false,
    val selectedArtist: String? = null,
    val selectedDecade: Int? = null,
    val selectedCondition: CdCondition? = null,
    val selectedLocation: String? = null,
    val selectedGenre: String? = null,
    val selectedTag: String? = null,
    val minRating: Int = 0,
    val sortOption: SortOption = SortOption.DATE_ADDED_DESC,
    val groupMode: GroupMode = GroupMode.NONE
) {
    val activeFilterCount: Int
        get() {
            var count = 0
            if (selectedCondition != null) count++
            if (selectedLocation != null) count++
            if (selectedGenre != null) count++
            if (selectedTag != null) count++
            if (!selectedArtist.isNullOrBlank()) count++
            if (selectedDecade != null) count++
            if (minRating > 0) count++
            if (loanedOutOnly) count++
            if (unrippedOnly) count++
            if (rippedOnly) count++
            if (groupMode != GroupMode.NONE) count++
            return count
        }
}

object CollectionFilterEngine {

    private val LEADING_ARTICLE_REGEX = Regex("^(?:the|a|an)\\s+", RegexOption.IGNORE_CASE)

    /**
     * Strips leading English articles ("The ", "A ", "An ") when followed by non-blank text
     * so "The Beatles" sorts and indexes under B rather than piling under T.
     */
    fun sortKeyIgnoringArticles(raw: String): String {
        val trimmed = raw.trim()
        if (trimmed.isEmpty()) return ""
        val stripped = LEADING_ARTICLE_REGEX.replaceFirst(trimmed, "").trim()
        return stripped.ifEmpty { trimmed }
    }

    private val CD_DATE_ADDED_DESC = compareByDescending<CdEntity> { it.addedAtEpochMs }
    private val CD_DATE_ADDED_ASC = compareBy<CdEntity> { it.addedAtEpochMs }
    private val CD_ARTIST_ASC = compareBy<CdEntity, String>(String.CASE_INSENSITIVE_ORDER) {
        sortKeyIgnoringArticles(it.artist)
    }
        .thenBy { it.releaseYear ?: Int.MAX_VALUE }
        .thenBy(String.CASE_INSENSITIVE_ORDER) { sortKeyIgnoringArticles(it.title) }
    private val CD_TITLE_ASC = compareBy<CdEntity, String>(String.CASE_INSENSITIVE_ORDER) {
        sortKeyIgnoringArticles(it.title)
    }
        .thenBy(String.CASE_INSENSITIVE_ORDER) { sortKeyIgnoringArticles(it.artist) }
    private val CD_YEAR_DESC = compareByDescending<CdEntity> { it.releaseYear ?: Int.MIN_VALUE }
        .thenBy(String.CASE_INSENSITIVE_ORDER) { sortKeyIgnoringArticles(it.artist) }
    private val CD_YEAR_ASC = compareBy<CdEntity> { it.releaseYear ?: Int.MAX_VALUE }
        .thenBy(String.CASE_INSENSITIVE_ORDER) { sortKeyIgnoringArticles(it.artist) }
    private val CD_RATING_DESC = compareByDescending<CdEntity> { it.rating }
        .thenByDescending { it.addedAtEpochMs }
    private val CD_PRICE_DESC = compareByDescending<CdEntity> { it.purchasePrice ?: Double.NEGATIVE_INFINITY }
        .thenBy(String.CASE_INSENSITIVE_ORDER) { sortKeyIgnoringArticles(it.artist) }
    private val CD_PRICE_ASC = compareBy<CdEntity> { it.purchasePrice ?: Double.POSITIVE_INFINITY }
        .thenBy(String.CASE_INSENSITIVE_ORDER) { sortKeyIgnoringArticles(it.artist) }
    private val CD_PLAYS_DESC = compareByDescending<CdEntity> { it.playCount }
        .thenByDescending { it.lastPlayedEpochMs ?: 0L }

    fun apply(items: List<CdWithTracks>, filter: CollectionFilterState): List<CdWithTracks> {
        val needle = filter.query.trim()
        val filtered = items.filter { item ->
            matchesBaseFilters(item.cd, filter) &&
                (needle.isEmpty() ||
                    matchesCdText(item.cd, needle) ||
                    item.tracks.any { it.title.contains(needle, ignoreCase = true) })
        }
        val cdComparator = comparatorFor(filter.sortOption)
        return filtered.sortedWith { a, b -> cdComparator.compare(a.cd, b.cd) }
    }

    fun applySummaries(
        items: List<CdSummary>,
        filter: CollectionFilterState,
        matchingTrackCdIds: Set<Long> = emptySet()
    ): List<CdSummary> {
        val needle = filter.query.trim()
        val filtered = items.filter { item ->
            matchesBaseFilters(item.cd, filter) &&
                (needle.isEmpty() ||
                    item.cd.id in matchingTrackCdIds ||
                    matchesCdText(item.cd, needle))
        }
        val cdComparator = comparatorFor(filter.sortOption)
        return filtered.sortedWith { a, b -> cdComparator.compare(a.cd, b.cd) }
    }

    private fun matchesBaseFilters(cd: CdEntity, filter: CollectionFilterState): Boolean {
        if (cd.isWishlist != filter.showWishlist) return false
        if (filter.loanedOutOnly && !cd.isLoanedOut) return false
        if (filter.unrippedOnly && cd.isRipped) return false
        if (filter.rippedOnly && !cd.isRipped) return false
        if (!filter.selectedArtist.isNullOrBlank() &&
            !cd.artist.trim().equals(filter.selectedArtist.trim(), ignoreCase = true)
        ) {
            return false
        }
        if (filter.selectedDecade != null) {
            val year = cd.releaseYear ?: return false
            if ((year / 10) * 10 != filter.selectedDecade) return false
        }
        if (filter.selectedCondition != null && cd.condition != filter.selectedCondition) return false
        if (!filter.selectedLocation.isNullOrBlank() &&
            !cd.location.trim().equals(filter.selectedLocation.trim(), ignoreCase = true)
        ) {
            return false
        }
        if (!filter.selectedGenre.isNullOrBlank() &&
            !hasMatchingCsvToken(cd.genre.orEmpty(), filter.selectedGenre)
        ) {
            return false
        }
        if (!filter.selectedTag.isNullOrBlank() && !hasMatchingCsvToken(cd.tags, filter.selectedTag)) {
            return false
        }
        if (filter.minRating > 0 && cd.rating < filter.minRating) return false
        return true
    }

    private fun hasMatchingCsvToken(rawCsv: String, target: String): Boolean {
        val cleanTarget = target.trim()
        if (rawCsv.isBlank() || cleanTarget.isEmpty()) return false
        var start = 0
        val len = rawCsv.length
        while (start <= len) {
            val comma = rawCsv.indexOf(',', start).let { if (it == -1) len else it }
            var tokenStart = start
            var tokenEnd = comma
            while (tokenStart < tokenEnd && rawCsv[tokenStart].isWhitespace()) tokenStart++
            while (tokenEnd > tokenStart && rawCsv[tokenEnd - 1].isWhitespace()) tokenEnd--
            if (tokenEnd - tokenStart == cleanTarget.length &&
                rawCsv.regionMatches(tokenStart, cleanTarget, 0, cleanTarget.length, ignoreCase = true)
            ) {
                return true
            }
            start = comma + 1
        }
        return false
    }

    private fun matchesCdText(cd: CdEntity, needle: String): Boolean {
        return cd.title.contains(needle, ignoreCase = true) ||
            cd.artist.contains(needle, ignoreCase = true) ||
            cd.barcode.contains(needle, ignoreCase = true) ||
            cd.label?.contains(needle, ignoreCase = true) == true ||
            cd.catalogNumber?.contains(needle, ignoreCase = true) == true ||
            cd.genre?.contains(needle, ignoreCase = true) == true ||
            cd.location.contains(needle, ignoreCase = true) ||
            cd.purchaseStore.contains(needle, ignoreCase = true) ||
            cd.tags.contains(needle, ignoreCase = true) ||
            cd.loanedTo.contains(needle, ignoreCase = true) ||
            cd.notes.contains(needle, ignoreCase = true) ||
            cd.packagingType.contains(needle, ignoreCase = true) ||
            cd.matrixRunout.contains(needle, ignoreCase = true) ||
            cd.ifpiCode.contains(needle, ignoreCase = true) ||
            cd.ripFormat.contains(needle, ignoreCase = true) ||
            cd.releaseYear?.toString()?.contains(needle) == true
    }

    fun groupSummaries(items: List<CdSummary>, groupMode: GroupMode): List<CdGroupSection> {
        if (groupMode == GroupMode.NONE || items.isEmpty()) return emptyList()
        return when (groupMode) {
            GroupMode.NONE -> emptyList()
            GroupMode.ARTIST -> items
                .groupBy { it.cd.artist.trim().ifBlank { "Unknown Artist" }.lowercase() }
                .values
                .map { group ->
                    val label = group.first().cd.artist.trim().ifBlank { "Unknown Artist" }
                    CdGroupSection(key = "artist:${label.lowercase()}", title = label, items = group)
                }
                .sortedWith(compareBy(String.CASE_INSENSITIVE_ORDER) { sortKeyIgnoringArticles(it.title) })
            GroupMode.LOCATION -> items
                .groupBy { it.cd.location.trim().ifBlank { "No Shelf Assigned" }.lowercase() }
                .values
                .map { group ->
                    val label = group.first().cd.location.trim().ifBlank { "No Shelf Assigned" }
                    CdGroupSection(key = "loc:${label.lowercase()}", title = label, items = group)
                }
                .sortedWith(
                    compareBy<CdGroupSection> { it.title == "No Shelf Assigned" }
                        .thenBy(String.CASE_INSENSITIVE_ORDER) { it.title }
                )
            GroupMode.DECADE -> items
                .groupBy { summary ->
                    summary.cd.releaseYear?.let { (it / 10) * 10 } ?: Int.MAX_VALUE
                }
                .entries
                .sortedBy { it.key }
                .map { (decade, group) ->
                    val label = if (decade == Int.MAX_VALUE) "Unknown Year" else "${decade}s"
                    CdGroupSection(key = "decade:$decade", title = label, items = group)
                }
        }
    }

    private fun comparatorFor(sortOption: SortOption): Comparator<CdEntity> = when (sortOption) {
        SortOption.DATE_ADDED_DESC -> CD_DATE_ADDED_DESC
        SortOption.DATE_ADDED_ASC -> CD_DATE_ADDED_ASC
        SortOption.ARTIST_ASC -> CD_ARTIST_ASC
        SortOption.TITLE_ASC -> CD_TITLE_ASC
        SortOption.YEAR_DESC -> CD_YEAR_DESC
        SortOption.YEAR_ASC -> CD_YEAR_ASC
        SortOption.RATING_DESC -> CD_RATING_DESC
        SortOption.PRICE_DESC -> CD_PRICE_DESC
        SortOption.PRICE_ASC -> CD_PRICE_ASC
        SortOption.PLAYS_DESC -> CD_PLAYS_DESC
    }
}
