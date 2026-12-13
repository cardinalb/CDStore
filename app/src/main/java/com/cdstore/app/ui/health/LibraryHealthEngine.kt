// Copyright 2026 Paul Shaw
// SPDX-License-Identifier: Apache-2.0

package com.cdstore.app.ui.health

import com.cdstore.app.data.local.CdSummary
import com.cdstore.app.util.DateUtils
import java.time.LocalDate
import java.time.temporal.ChronoUnit

data class DuplicateAlbumGroup(
    val reason: String,
    val label: String,
    val copies: List<CdSummary>
)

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
    val totalIssuesCount: Int
        get() = duplicateGroups.size +
            missingCovers.size +
            missingTracklists.size +
            missingPrices.size +
            missingLocations.size +
            overdueLoans.size
}

object LibraryHealthEngine {

    fun analyze(
        summaries: List<CdSummary>,
        overdueLoanDays: Int = 30,
        today: LocalDate = LocalDate.now()
    ): LibraryHealthReport {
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

        // Deduplicate overlapping duplicate groups by member ID set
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

    private fun normalizeForDup(raw: String): String {
        return raw.trim().lowercase().replace(NON_ALNUM_REGEX, " ").replace(MULTI_SPACE_REGEX, " ").trim()
    }

    private val NON_ALNUM_REGEX = Regex("[^a-z0-9]+")
    private val MULTI_SPACE_REGEX = Regex("\\s+")
}
