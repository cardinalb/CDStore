// Copyright 2026 Paul Shaw
// SPDX-License-Identifier: Apache-2.0

package com.cdstore.app.ui.health

import com.cdstore.app.data.local.CdSummary
import com.cdstore.app.util.DateUtils
import java.time.LocalDate
import java.time.temporal.ChronoUnit

/**
 * A cluster of two or more owned CD copies flagged as potential duplicates.
 *
 * @property reason Human-readable rule that grouped these copies (e.g., same MBID or barcode).
 * @property label Display header derived from the first copy's title and artist.
 */
data class DuplicateAlbumGroup(
    val reason: String,
    val label: String,
    val copies: List<CdSummary>
)

/**
 * Snapshot of all catalog hygiene findings produced by [LibraryHealthEngine.analyze].
 *
 * Owned CDs only — wishlist entries are excluded from every bucket.
 */
data class LibraryHealthReport(
    val ownedCount: Int = 0,
    val duplicateGroups: List<DuplicateAlbumGroup> = emptyList(),
    val missingCovers: List<CdSummary> = emptyList(),
    val missingTracklists: List<CdSummary> = emptyList(),
    val missingPrices: List<CdSummary> = emptyList(),
    val missingLocations: List<CdSummary> = emptyList(),
    val unrippedCds: List<CdSummary> = emptyList(),
    val overdueLoans: List<CdSummary> = emptyList()
) {
    /**
     * Total actionable catalog issues. Intentionally excludes [unrippedCds], since ripping
     * physical discs to digital files is optional and tracked for convenience rather than hygiene.
     */
    val totalIssuesCount: Int
        get() = duplicateGroups.size +
            missingCovers.size +
            missingTracklists.size +
            missingPrices.size +
            missingLocations.size +
            overdueLoans.size
}

/**
 * Pure, stateless analyzer that audits the user's owned CD collection for duplicates,
 * missing metadata, unripped discs, and overdue loans.
 *
 * Designed to run on a background dispatcher (see [LibraryHealthViewModel]) and remain
 * deterministic for unit testing via the injectable [LocalDate] parameter.
 */
object LibraryHealthEngine {

    /**
     * Audits [summaries] in a single pass and groups duplicate owned CDs across three
     * confidence tiers (MusicBrainz release ID, normalized barcode, and normalized artist+title).
     *
     * @param overdueLoanDays Minimum elapsed days since `loanedDate` to classify a loan as overdue.
     * @param today Reference date for overdue-loan calculations (injectable for deterministic tests).
     */
    fun analyze(
        summaries: List<CdSummary>,
        overdueLoanDays: Int = 30,
        today: LocalDate = LocalDate.now()
    ): LibraryHealthReport {
        // Wishlist entries are aspirational and excluded from collection health metrics
        val owned = summaries.filter { !it.cd.isWishlist }
        if (owned.isEmpty()) return LibraryHealthReport()

        val missingCovers = mutableListOf<CdSummary>()
        val missingTracks = mutableListOf<CdSummary>()
        val missingPrices = mutableListOf<CdSummary>()
        val missingLocations = mutableListOf<CdSummary>()
        val unripped = mutableListOf<CdSummary>()
        val overdueLoans = mutableListOf<CdSummary>()

        val byBarcode = LinkedHashMap<String, MutableList<CdSummary>>()
        val byMbid = LinkedHashMap<String, MutableList<CdSummary>>()
        val byArtistTitle = LinkedHashMap<String, MutableList<CdSummary>>()

        for (summary in owned) {
            val cd = summary.cd
            // A cover is considered present if either a locally cached image or remote URL exists
            if (cd.localCoverFileName.isNullOrBlank() && cd.coverArtUrl.isNullOrBlank()) {
                missingCovers.add(summary)
            }
            if (summary.trackCount == 0) {
                missingTracks.add(summary)
            }
            if (cd.purchasePrice == null) {
                missingPrices.add(summary)
            }
            if (cd.location.isBlank()) {
                missingLocations.add(summary)
            }
            if (!cd.isRipped) {
                unripped.add(summary)
            }
            if (cd.isLoanedOut) {
                // Parse ISO or user-entered partial dates defensively; unparseable dates are skipped
                val loanDate = DateUtils.parseFlexibleLocalDate(cd.loanedDate)
                if (loanDate != null && ChronoUnit.DAYS.between(loanDate, today) >= overdueLoanDays) {
                    overdueLoans.add(summary)
                }
            }

            if (cd.normalizedBarcode.isNotBlank()) {
                byBarcode.getOrPut(cd.normalizedBarcode) { mutableListOf() }.add(summary)
            }
            cd.musicBrainzReleaseId?.takeIf(String::isNotBlank)?.let { mbid ->
                byMbid.getOrPut(mbid) { mutableListOf() }.add(summary)
            }
            val artistKey = normalizeForDup(cd.artist)
            val titleKey = normalizeForDup(cd.title)
            if (artistKey.isNotEmpty() && titleKey.isNotEmpty()) {
                byArtistTitle.getOrPut("$artistKey|$titleKey") { mutableListOf() }.add(summary)
            }
        }

        // Deduplicate overlapping duplicate groups by exact member ID set so copies sharing
        // MBID, barcode, and title/artist appear once under the highest-confidence reason
        val seenMemberSets = HashSet<Set<Long>>()
        val duplicateGroups = mutableListOf<DuplicateAlbumGroup>()

        fun collectGroups(map: Map<String, List<CdSummary>>, reason: String) {
            for (group in map.values) {
                if (group.size < 2) continue
                val idSet = group.map { it.cd.id }.toSet()
                if (seenMemberSets.add(idSet)) {
                    val first = group.first().cd
                    duplicateGroups.add(
                        DuplicateAlbumGroup(
                            reason = reason,
                            label = "${first.title} — ${first.artist}",
                            copies = group
                        )
                    )
                }
            }
        }

        // Order from strongest identity signal to fuzzy title+artist fallback
        collectGroups(byMbid, "Same MusicBrainz release")
        collectGroups(byBarcode, "Same barcode")
        collectGroups(byArtistTitle, "Same title & artist (possible alternate pressing)")

        return LibraryHealthReport(
            ownedCount = owned.size,
            duplicateGroups = duplicateGroups,
            missingCovers = missingCovers,
            missingTracklists = missingTracks,
            missingPrices = missingPrices,
            missingLocations = missingLocations,
            unrippedCds = unripped,
            overdueLoans = overdueLoans
        )
    }

    /**
     * Normalizes text in a single allocation-light pass to lowercase ASCII alphanumeric words
     * separated by single spaces so punctuation and spacing differences still match as duplicates.
     */
    private fun normalizeForDup(raw: String): String {
        if (raw.isEmpty()) return ""
        val sb = StringBuilder(raw.length)
        var pendingSpace = false
        for (i in 0 until raw.length) {
            val ch = raw[i].lowercaseChar()
            if ((ch in 'a'..'z') || (ch in '0'..'9')) {
                if (pendingSpace && sb.isNotEmpty()) {
                    sb.append(' ')
                }
                sb.append(ch)
                pendingSpace = false
            } else {
                pendingSpace = true
            }
        }
        return sb.toString()
    }
}
