// Copyright 2026 Paul Shaw
// SPDX-License-Identifier: Apache-2.0

package com.cdstore.app.ui.stats

import com.cdstore.app.data.local.CdCondition
import com.cdstore.app.data.local.CdEntity
import com.cdstore.app.data.local.CdWithTracks
import com.cdstore.app.data.local.PlayHistoryEntity
import java.time.Instant
import java.time.LocalDate
import java.time.YearMonth
import java.time.ZoneId
import java.time.format.DateTimeFormatter
import java.util.EnumMap
import java.util.Locale
import kotlin.random.Random

/** Single label/count datum rendered in a horizontal breakdown bar chart. */
data class StatBar(
    val label: String,
    val count: Int
)

/**
 * Aggregated analytics snapshot for the user's library.
 * All counters, financial totals, and breakdown lists reflect **owned** CDs only (excluding wishlist
 * entries, which are counted separately in [wishlistCount]). Nullable financial metrics stay `null`
 * rather than `0.0` when no priced/valued discs exist so the UI can omit empty financial rows.
 */
data class CollectionStats(
    val ownedCount: Int = 0,
    val wishlistCount: Int = 0,
    val totalDiscs: Int = 0,
    val uniqueArtists: Int = 0,
    val loanedOutCount: Int = 0,
    val totalPlays: Int = 0,
    val rippedCount: Int = 0,
    val unrippedCount: Int = 0,
    val playsThisMonth: Int = 0,
    val listeningStreakDays: Int = 0,
    val monthlyPlays: List<StatBar> = emptyList(),
    val totalSpent: Double? = null,
    val pricedCdsCount: Int = 0,
    val averagePrice: Double? = null,
    val totalEstimatedValue: Double? = null,
    val valuedCdsCount: Int = 0,
    val byDecade: List<StatBar> = emptyList(),
    val topArtists: List<StatBar> = emptyList(),
    val topGenres: List<StatBar> = emptyList(),
    val byCondition: List<StatBar> = emptyList(),
    val byLocation: List<StatBar> = emptyList(),
    val topTags: List<StatBar> = emptyList(),
    val mostPlayed: List<CdWithTracks> = emptyList()
) {
    /** Net unrealized gain/loss (`totalEstimatedValue - totalSpent`), or `null` if either figure is absent. */
    val estimatedProfitLoss: Double?
        get() = if (totalSpent != null && totalEstimatedValue != null) {
            totalEstimatedValue - totalSpent
        } else {
            null
        }
}

/**
 * Pool selection strategies for the "Spin a Random CD" picker.
 * Each mode narrows owned CDs to a preferred subset and falls back to all owned CDs if that subset is empty.
 */
enum class RandomPickMode(val label: String) {
    ANY("Any Owned CD"),
    UNPLAYED("Unplayed / Least Played"),
    REDISCOVER("Not Played 6+ Mos"),
    TOP_RATED("4★+ Favorites"),
    NOT_LOANED("On Shelf (Not Loaned)")
}

/**
 * Pure, stateless analytics and random-CD selection engine designed to run on [kotlinx.coroutines.Dispatchers.Default]
 * and be unit-tested without Android framework dependencies.
 */
object CollectionStatsEngine {

    /** Thread-safe immutable formatter shared across monthly play-history enrichments. */
    private val MONTH_FORMATTER: DateTimeFormatter =
        DateTimeFormatter.ofPattern("MMM yy", Locale.US)

    // Pairs the first-seen display casing with a mutable count so case-insensitive buckets keep clean labels.
    private class LabelCounter(val displayLabel: String, var count: Int = 0)

    private val STAT_BAR_COMPARATOR = compareByDescending<StatBar> { it.count }
        .thenBy(String.CASE_INSENSITIVE_ORDER) { it.label }

    private val MOST_PLAYED_COMPARATOR = compareByDescending<CdEntity> { it.playCount }
        .thenByDescending { it.lastPlayedEpochMs ?: 0L }

    /**
     * Computes full [CollectionStats] from [CdWithTracks] graphs, delegating core aggregation to
     * [computeFromCds] and re-hydrating [CollectionStats.mostPlayed] with their original track lists.
     */
    fun compute(allItems: List<CdWithTracks>): CollectionStats {
        if (allItems.isEmpty()) return CollectionStats()
        val itemById = HashMap<Long, CdWithTracks>(allItems.size)
        val entities = ArrayList<CdEntity>(allItems.size)
        for (item in allItems) {
            itemById[item.cd.id] = item
            entities.add(item.cd)
        }
        val base = computeFromCds(entities)
        return base.copy(
            mostPlayed = base.mostPlayed.map { placeholder ->
                itemById[placeholder.cd.id] ?: placeholder
            }
        )
    }

    /**
     * Single-pass O(N) aggregation over [CdEntity] rows (no track joins required).
     * Counts wishlist items separately, aggregates KPIs and financial totals across owned CDs,
     * caps ranked breakdowns (`topArtists`, `topGenres`, `byLocation`, `topTags`) at top 8,
     * orders `byDecade` chronologically, and returns up to 5 [CollectionStats.mostPlayed] discs.
     */
    fun computeFromCds(allCds: List<CdEntity>): CollectionStats {
        var ownedCount = 0
        var wishlistCount = 0
        var totalDiscs = 0
        var loanedOutCount = 0
        var totalPlays = 0
        var rippedCount = 0
        var totalSpentSum = 0.0
        var pricedCount = 0
        var totalEstSum = 0.0
        var valuedCount = 0

        val decadeCounts = HashMap<Int, Int>()
        val artistCounts = LinkedHashMap<String, LabelCounter>()
        val genreCounts = LinkedHashMap<String, LabelCounter>()
        val conditionCounts = EnumMap<CdCondition, Int>(CdCondition::class.java)
        val locationCounts = LinkedHashMap<String, LabelCounter>()
        val tagCounts = LinkedHashMap<String, LabelCounter>()
        val playedCds = ArrayList<CdEntity>()

        for (cd in allCds) {
            if (cd.isWishlist) {
                wishlistCount++
                continue
            }
            ownedCount++
            totalDiscs += cd.discCount.coerceAtLeast(1)
            if (cd.isLoanedOut) loanedOutCount++
            if (cd.isRipped) rippedCount++
            totalPlays += cd.playCount
            if (cd.playCount > 0) playedCds.add(cd)

            cd.purchasePrice?.let {
                totalSpentSum += it
                pricedCount++
            }
            cd.estimatedValue?.let {
                totalEstSum += it
                valuedCount++
            }
            cd.releaseYear?.let { year ->
                val decade = (year / 10) * 10
                decadeCounts[decade] = (decadeCounts[decade] ?: 0) + 1
            }

            val trimmedArtist = cd.artist.trim()
            val artistKey = trimmedArtist.lowercase()
            artistCounts.getOrPut(artistKey) { LabelCounter(trimmedArtist) }.count++

            val genreRaw = cd.genre
            if (!genreRaw.isNullOrBlank()) {
                forEachCsvToken(genreRaw) { token ->
                    val key = token.lowercase()
                    genreCounts.getOrPut(key) { LabelCounter(token) }.count++
                }
            }

            conditionCounts[cd.condition] = (conditionCounts[cd.condition] ?: 0) + 1

            val trimmedLocation = cd.location.trim()
            if (trimmedLocation.isNotEmpty()) {
                val locKey = trimmedLocation.lowercase()
                locationCounts.getOrPut(locKey) { LabelCounter(trimmedLocation) }.count++
            }

            if (cd.tags.isNotBlank()) {
                // Deduplicate tags per CD so repeated tags on one album cannot inflate its tag count.
                val seenInCd = HashSet<String>()
                forEachCsvToken(cd.tags) { token ->
                    val key = token.lowercase()
                    if (seenInCd.add(key)) {
                        tagCounts.getOrPut(key) { LabelCounter(token) }.count++
                    }
                }
            }
        }

        val totalSpent = if (pricedCount > 0) totalSpentSum else null
        val avgPrice = totalSpent?.let { it / pricedCount }
        val totalEst = if (valuedCount > 0) totalEstSum else null

        val byDecade = decadeCounts.entries
            .sortedBy { it.key }
            .map { (decade, count) -> StatBar("${decade}s", count) }

        val topArtists = artistCounts.values
            .map { StatBar(it.displayLabel, it.count) }
            .sortedWith(STAT_BAR_COMPARATOR)
            .take(8)

        val topGenres = genreCounts.values
            .map { StatBar(it.displayLabel, it.count) }
            .sortedWith(STAT_BAR_COMPARATOR)
            .take(8)

        val byCondition = conditionCounts.entries
            .map { (cond, count) -> StatBar(cond.displayLabel, count) }
            .sortedByDescending { it.count }

        val byLocation = locationCounts.values
            .map { StatBar(it.displayLabel, it.count) }
            .sortedWith(STAT_BAR_COMPARATOR)
            .take(8)

        val topTags = tagCounts.values
            .map { StatBar(it.displayLabel, it.count) }
            .sortedWith(STAT_BAR_COMPARATOR)
            .take(8)

        val mostPlayed = playedCds
            .sortedWith(MOST_PLAYED_COMPARATOR)
            .take(5)
            .map { CdWithTracks(cd = it, tracks = emptyList()) }

        return CollectionStats(
            ownedCount = ownedCount,
            wishlistCount = wishlistCount,
            totalDiscs = totalDiscs,
            uniqueArtists = artistCounts.size,
            loanedOutCount = loanedOutCount,
            totalPlays = totalPlays,
            rippedCount = rippedCount,
            unrippedCount = (ownedCount - rippedCount).coerceAtLeast(0),
            totalSpent = totalSpent,
            pricedCdsCount = pricedCount,
            averagePrice = avgPrice,
            totalEstimatedValue = totalEst,
            valuedCdsCount = valuedCount,
            byDecade = byDecade,
            topArtists = topArtists,
            topGenres = topGenres,
            byCondition = byCondition,
            byLocation = byLocation,
            topTags = topTags,
            mostPlayed = mostPlayed
        )
    }

    /**
     * Enriches base [stats] with timestamped play-history metrics: current-month play count,
     * consecutive-day listening streak, and a fixed 6-month sliding window of monthly play bars.
     *
     * @param nowMs Injectable wall-clock timestamp in epoch milliseconds for deterministic testing.
     * @param zoneId Time zone used to bucket epoch timestamps into calendar days and months.
     */
    fun enrichWithPlayHistory(
        stats: CollectionStats,
        history: List<PlayHistoryEntity>,
        nowMs: Long = System.currentTimeMillis(),
        zoneId: ZoneId = ZoneId.systemDefault()
    ): CollectionStats {
        if (history.isEmpty()) return stats
        val today = Instant.ofEpochMilli(nowMs).atZone(zoneId).toLocalDate()
        val currentMonth = YearMonth.from(today)

        val countsByMonth = HashMap<YearMonth, Int>()
        val activeDays = HashSet<LocalDate>()

        for (entry in history) {
            val date = Instant.ofEpochMilli(entry.playedAtEpochMs).atZone(zoneId).toLocalDate()
            activeDays.add(date)
            val ym = YearMonth.from(date)
            countsByMonth[ym] = (countsByMonth[ym] ?: 0) + 1
        }

        val playsThisMonth = countsByMonth[currentMonth] ?: 0

        // Count consecutive calendar days ending today (or yesterday if not yet spun today so an
        // active streak isn't prematurely reset before the user plays a CD today).
        var streak = 0
        var cursor = if (today in activeDays) today else today.minusDays(1)
        while (cursor in activeDays) {
            streak++
            cursor = cursor.minusDays(1)
        }

        // Fixed 6-month window from oldest to current month, zero-filling quiet months.
        val monthlyBars = (5 downTo 0).map { monthsAgo ->
            val ym = currentMonth.minusMonths(monthsAgo.toLong())
            StatBar(ym.format(MONTH_FORMATTER), countsByMonth[ym] ?: 0)
        }

        return stats.copy(
            playsThisMonth = playsThisMonth,
            listeningStreakDays = streak,
            monthlyPlays = monthlyBars
        )
    }

    /** Convenience overload of [pickRandomCdEntity] returning the matching [CdWithTracks] wrapper. */
    fun pickRandomCd(
        allItems: List<CdWithTracks>,
        mode: RandomPickMode = RandomPickMode.ANY,
        excludeCdId: Long? = null,
        random: Random = Random.Default,
        nowMs: Long = System.currentTimeMillis()
    ): CdWithTracks? {
        val pickedEntity = pickRandomCdEntity(
            allCds = allItems.map { it.cd },
            mode = mode,
            excludeCdId = excludeCdId,
            random = random,
            nowMs = nowMs
        ) ?: return null
        return allItems.firstOrNull { it.cd.id == pickedEntity.id }
    }

    /**
     * Selects a random **owned** (non-wishlist) CD according to [mode] using tiered pool narrowing:
     * - [RandomPickMode.ANY]: uniform pick across all owned CDs.
     * - [RandomPickMode.UNPLAYED]: narrows to CDs tied for the minimum `playCount` (0 first, then least-played).
     * - [RandomPickMode.REDISCOVER]: prioritizes CDs never played or untouched for 180+ days, falling back to all owned CDs.
     * - [RandomPickMode.TOP_RATED]: prioritizes 4★–5★ CDs, falling back to all owned CDs.
     * - [RandomPickMode.NOT_LOANED]: prioritizes on-shelf discs (`!isLoanedOut`), falling back to all owned CDs.
     *
     * When [excludeCdId] is provided and the eligible pool has more than one disc, the previously
     * picked CD is excluded so repeated spins always surface a different album.
     */
    fun pickRandomCdEntity(
        allCds: List<CdEntity>,
        mode: RandomPickMode = RandomPickMode.ANY,
        excludeCdId: Long? = null,
        random: Random = Random.Default,
        nowMs: Long = System.currentTimeMillis()
    ): CdEntity? {
        val owned = allCds.filter { !it.isWishlist }
        if (owned.isEmpty()) return null

        val pool = when (mode) {
            RandomPickMode.ANY -> owned
            RandomPickMode.UNPLAYED -> {
                val minPlays = owned.minOf { it.playCount }
                owned.filter { it.playCount == minPlays }
            }
            RandomPickMode.REDISCOVER -> {
                // 180-day threshold (~6 months) to surface forgotten shelves before falling back to all owned.
                val sixMonthsAgoMs = nowMs - 180L * 24L * 60L * 60L * 1000L
                owned.filter { it.lastPlayedEpochMs == null || it.lastPlayedEpochMs < sixMonthsAgoMs }
                    .ifEmpty { owned }
            }
            RandomPickMode.TOP_RATED -> {
                owned.filter { it.rating >= 4 }.ifEmpty { owned }
            }
            RandomPickMode.NOT_LOANED -> {
                owned.filter { !it.isLoanedOut }.ifEmpty { owned }
            }
        }
        // Prevent consecutive "Spin Again" clicks from repeating the same CD whenever alternatives exist.
        val withoutPrevious = if (excludeCdId != null && pool.size > 1) {
            pool.filterNot { it.id == excludeCdId }
        } else {
            pool
        }
        return withoutPrevious[random.nextInt(withoutPrevious.size)]
    }

    /** Allocation-light inline scanner over comma-separated values that trims whitespace and skips blanks. */
    private inline fun forEachCsvToken(raw: String, action: (String) -> Unit) {
        var start = 0
        val len = raw.length
        while (start <= len) {
            val comma = raw.indexOf(',', start).let { if (it == -1) len else it }
            var tokenStart = start
            var tokenEnd = comma
            while (tokenStart < tokenEnd && raw[tokenStart].isWhitespace()) tokenStart++
            while (tokenEnd > tokenStart && raw[tokenEnd - 1].isWhitespace()) tokenEnd--
            if (tokenEnd > tokenStart) {
                action(raw.substring(tokenStart, tokenEnd))
            }
            start = comma + 1
        }
    }
}
