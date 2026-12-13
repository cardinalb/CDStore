// Copyright 2026 Paul Shaw
// SPDX-License-Identifier: Apache-2.0

package com.cdstore.app.ui.collection

import com.cdstore.app.data.local.CdCondition
import com.cdstore.app.data.local.CdEntity
import com.cdstore.app.data.local.CdSummary
import com.cdstore.app.data.local.CdWithTracks

/**
 * Supported sort orders for the collection list and grid.
 * Enum names are persisted in [com.cdstore.app.data.local.AppPreferences].
 */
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
        /** Restores a persisted enum name, falling back to [DATE_ADDED_DESC] if unrecognized. */
        fun fromName(name: String?): SortOption =
            entries.firstOrNull { it.name.equals(name, ignoreCase = true) } ?: DATE_ADDED_DESC
    }
}

/**
 * Optional collapsible section grouping applied on top of filtered/sorted collection items.
 * Enum names are persisted in [com.cdstore.app.data.local.AppPreferences].
 */
enum class GroupMode(val label: String) {
    NONE("No Grouping"),
    ARTIST("Group by Artist"),
    LOCATION("Group by Shelf"),
    DECADE("Group by Decade");

    companion object {
        /** Restores a persisted enum name, falling back to [NONE] if unrecognized. */
        fun fromName(name: String?): GroupMode =
            entries.firstOrNull { it.name.equals(name, ignoreCase = true) } ?: NONE
    }
}

/**
 * A grouped section of [CdSummary] items displayed under a collapsible header.
 *
 * @property key Stable prefixed key (e.g. `"artist:beatles"`, `"decade:1990"`) used for Lazy list
 * keys and persisted collapse state.
 */
data class CdGroupSection(
    val key: String,
    val title: String,
    val items: List<CdSummary>
)

/**
 * Complete query, facet filter, sort, and grouping configuration for the collection screen.
 * Mutual exclusion between [unrippedOnly] and [rippedOnly] is enforced by [CollectionViewModel].
 */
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
    /**
     * Count of active narrowing filters (plus non-default [groupMode]) shown on the filter toolbar badge.
     * Intentionally excludes [query], [showWishlist], and [sortOption].
     */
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

/**
 * Pure, stateless engine for filtering, sorting, and grouping collection records off the main thread.
 * Supports both full [CdWithTracks] graphs and lightweight [CdSummary] projections paired with
 * precomputed SQLite FTS4 track-title hits.
 */
object CollectionFilterEngine {

    /**
     * Strips leading English articles ("The ", "A ", "An ") when followed by whitespace and non-blank
     * text so "The Beatles" sorts and indexes under B rather than piling under T.
     * Falls back to the trimmed original if the entire value is just an article (e.g. band name "The").
     *
     * Implemented with direct `regionMatches` prefix checks instead of Regex to stay allocation-light
     * on hot sorting and fast-scroller paths.
     */
    fun sortKeyIgnoringArticles(raw: String): String {
        val trimmed = raw.trim()
        if (trimmed.isEmpty()) return ""
        val articleLen = when {
            trimmed.length > 3 &&
                trimmed.regionMatches(0, "the", 0, 3, ignoreCase = true) &&
                trimmed[3].isWhitespace() -> 3
            trimmed.length > 2 &&
                trimmed.regionMatches(0, "an", 0, 2, ignoreCase = true) &&
                trimmed[2].isWhitespace() -> 2
            trimmed.length > 1 &&
                trimmed.regionMatches(0, "a", 0, 1, ignoreCase = true) &&
                trimmed[1].isWhitespace() -> 1
            else -> 0
        }
        if (articleLen == 0) return trimmed
        var idx = articleLen
        while (idx < trimmed.length && trimmed[idx].isWhitespace()) idx++
        return if (idx < trimmed.length) trimmed.substring(idx) else trimmed
    }

    /** Precomputed sort-key wrapper used by Schwartzian transform sorts to avoid O(N log N) key work. */
    private class SortKeyEntry<T>(
        val item: T,
        val cd: CdEntity,
        val artistKey: String,
        val titleKey: String
    )

    // Reusable entity comparators for sorts that do not require article-stripped string keys.
    private val CD_DATE_ADDED_DESC = compareByDescending<CdEntity> { it.addedAtEpochMs }
    private val CD_DATE_ADDED_ASC = compareBy<CdEntity> { it.addedAtEpochMs }
    private val CD_RATING_DESC = compareByDescending<CdEntity> { it.rating }
        .thenByDescending { it.addedAtEpochMs }
    private val CD_PLAYS_DESC = compareByDescending<CdEntity> { it.playCount }
        .thenByDescending { it.lastPlayedEpochMs ?: 0L }

    // Precomputed-key comparators. Nullable numeric fields (releaseYear, purchasePrice) use
    // opposite-extreme sentinels so missing values always sink to the bottom in both asc and desc sorts.
    private val KEY_ARTIST_ASC = compareBy<SortKeyEntry<*>, String>(String.CASE_INSENSITIVE_ORDER) { it.artistKey }
        .thenBy { it.cd.releaseYear ?: Int.MAX_VALUE }
        .thenBy(String.CASE_INSENSITIVE_ORDER) { it.titleKey }
    private val KEY_TITLE_ASC = compareBy<SortKeyEntry<*>, String>(String.CASE_INSENSITIVE_ORDER) { it.titleKey }
        .thenBy(String.CASE_INSENSITIVE_ORDER) { it.artistKey }
    private val KEY_YEAR_DESC = compareByDescending<SortKeyEntry<*>> { it.cd.releaseYear ?: Int.MIN_VALUE }
        .thenBy(String.CASE_INSENSITIVE_ORDER) { it.artistKey }
    private val KEY_YEAR_ASC = compareBy<SortKeyEntry<*>> { it.cd.releaseYear ?: Int.MAX_VALUE }
        .thenBy(String.CASE_INSENSITIVE_ORDER) { it.artistKey }
    private val KEY_PRICE_DESC = compareByDescending<SortKeyEntry<*>> { it.cd.purchasePrice ?: Double.NEGATIVE_INFINITY }
        .thenBy(String.CASE_INSENSITIVE_ORDER) { it.artistKey }
    private val KEY_PRICE_ASC = compareBy<SortKeyEntry<*>> { it.cd.purchasePrice ?: Double.POSITIVE_INFINITY }
        .thenBy(String.CASE_INSENSITIVE_ORDER) { it.artistKey }

    /**
     * Filters and sorts full [CdWithTracks] items completely in memory, scanning embedded track titles
     * directly when [CollectionFilterState.query] is non-blank.
     */
    fun apply(items: List<CdWithTracks>, filter: CollectionFilterState): List<CdWithTracks> {
        val needle = filter.query.trim()
        val filtered = items.filter { item ->
            matchesBaseFilters(item.cd, filter) &&
                (needle.isEmpty() ||
                    matchesCdText(item.cd, needle) ||
                    item.tracks.any { it.title.contains(needle, ignoreCase = true) })
        }
        return sortWithPrecomputedKeys(filtered, filter.sortOption) { it.cd }
    }

    /**
     * Filters and sorts lightweight [CdSummary] rows without loading full track tables into memory.
     *
     * @param matchingTrackCdIds CD IDs whose tracks matched [CollectionFilterState.query] via SQLite FTS4
     * (or its fallback scan), unioned with direct CD metadata substring matches.
     */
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
        return sortWithPrecomputedKeys(filtered, filter.sortOption) { it.cd }
    }

    /**
     * Sorts [items] by [sortOption], precomputing article-stripped sort keys once per item in O(N)
     * (Schwartzian transform) for string-keyed sorts to avoid repeated allocations inside comparators.
     */
    private inline fun <T> sortWithPrecomputedKeys(
        items: List<T>,
        sortOption: SortOption,
        crossinline cdOf: (T) -> CdEntity
    ): List<T> {
        if (items.size <= 1) return items
        val directComparator: Comparator<CdEntity>? = when (sortOption) {
            SortOption.DATE_ADDED_DESC -> CD_DATE_ADDED_DESC
            SortOption.DATE_ADDED_ASC -> CD_DATE_ADDED_ASC
            SortOption.RATING_DESC -> CD_RATING_DESC
            SortOption.PLAYS_DESC -> CD_PLAYS_DESC
            else -> null
        }
        if (directComparator != null) {
            return items.sortedWith { a, b -> directComparator.compare(cdOf(a), cdOf(b)) }
        }
        val needsTitleKey = sortOption == SortOption.ARTIST_ASC || sortOption == SortOption.TITLE_ASC
        val keyed = ArrayList<SortKeyEntry<T>>(items.size)
        for (item in items) {
            val cd = cdOf(item)
            keyed.add(
                SortKeyEntry(
                    item = item,
                    cd = cd,
                    artistKey = sortKeyIgnoringArticles(cd.artist),
                    titleKey = if (needsTitleKey) sortKeyIgnoringArticles(cd.title) else ""
                )
            )
        }
        val keyComparator = when (sortOption) {
            SortOption.ARTIST_ASC -> KEY_ARTIST_ASC
            SortOption.TITLE_ASC -> KEY_TITLE_ASC
            SortOption.YEAR_DESC -> KEY_YEAR_DESC
            SortOption.YEAR_ASC -> KEY_YEAR_ASC
            SortOption.PRICE_DESC -> KEY_PRICE_DESC
            SortOption.PRICE_ASC -> KEY_PRICE_ASC
            else -> KEY_ARTIST_ASC
        }
        keyed.sortWith(keyComparator)
        val result = ArrayList<T>(keyed.size)
        for (entry in keyed) {
            result.add(entry.item)
        }
        return result
    }

    /** Evaluates all non-query structured facets (tab, status flags, drill-downs, condition, rating). */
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

    /**
     * Allocation-free case-insensitive exact match against a comma-separated field (genres or tags).
     * Avoids allocating intermediate lists/substrings via `String.split` during hot filter passes.
     */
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

    /** Case-insensitive substring search across all user-facing CD metadata and pressing fields. */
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

    /**
     * Partitions already-filtered and sorted [items] into ordered [CdGroupSection] buckets while
     * preserving item sort order within each section.
     *
     * - [GroupMode.ARTIST]: merges artist names case-insensitively (using first-seen casing as title)
     *   and orders sections alphabetically ignoring leading articles ("The", "A", "An").
     * - [GroupMode.LOCATION]: merges shelf names case-insensitively and pins `"No Shelf Assigned"` last.
     * - [GroupMode.DECADE]: buckets by `(releaseYear / 10) * 10` ascending and pins `"Unknown Year"` last.
     */
    fun groupSummaries(items: List<CdSummary>, groupMode: GroupMode): List<CdGroupSection> {
        if (groupMode == GroupMode.NONE || items.isEmpty()) return emptyList()
        return when (groupMode) {
            GroupMode.NONE -> emptyList()
            GroupMode.ARTIST -> items
                .groupBy { it.cd.artist.trim().ifBlank { "Unknown Artist" }.lowercase() }
                .values
                .map { group ->
                    val label = group.first().cd.artist.trim().ifBlank { "Unknown Artist" }
                    val section = CdGroupSection(key = "artist:${label.lowercase()}", title = label, items = group)
                    section to sortKeyIgnoringArticles(label)
                }
                .sortedWith(compareBy(String.CASE_INSENSITIVE_ORDER) { it.second })
                .map { it.first }
            GroupMode.LOCATION -> items
                .groupBy { it.cd.location.trim().ifBlank { "No Shelf Assigned" }.lowercase() }
                .values
                .map { group ->
                    val label = group.first().cd.location.trim().ifBlank { "No Shelf Assigned" }
                    CdGroupSection(key = "loc:${label.lowercase()}", title = label, items = group)
                }
                .sortedWith(
                    // Booleans sort false before true, placing unassigned CDs at the bottom.
                    compareBy<CdGroupSection> { it.title == "No Shelf Assigned" }
                        .thenBy(String.CASE_INSENSITIVE_ORDER) { it.title }
                )
            GroupMode.DECADE -> items
                .groupBy { summary ->
                    // Int.MAX_VALUE sentinel sorts missing release years after all known decades.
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
}
