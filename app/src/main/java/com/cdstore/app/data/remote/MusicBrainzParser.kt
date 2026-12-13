// Copyright 2026 Paul Shaw
// SPDX-License-Identifier: Apache-2.0

package com.cdstore.app.data.remote

import kotlinx.serialization.decodeFromString
import kotlinx.serialization.json.Json

/**
 * Stateless parser that decodes MusicBrainz `ws/2` JSON payloads into domain
 * models ([ReleaseSearchCandidate] and [CdLookupDetails]).
 */
object MusicBrainzParser {

    /**
     * Shared lenient JSON decoder reused for both MusicBrainz and Cover Art Archive
     * responses (`coerceInputValues` maps explicit JSON `null` fields to Kotlin defaults).
     */
    val json = Json {
        ignoreUnknownKeys = true
        isLenient = true
        coerceInputValues = true
    }

    /**
     * Decodes a MusicBrainz release search response and sorts candidates for a CD
     * catalog: CD formats first, then highest Lucene relevance [ReleaseSearchCandidate.score],
     * then `"Official"` releases, then earliest release year.
     */
    fun parseSearchResponse(body: String): List<ReleaseSearchCandidate> {
        val response = json.decodeFromString<MbReleaseSearchResponse>(body)
        return response.releases
            .map { mapSearchItem(it) }
            .sortedWith(
                compareByDescending<ReleaseSearchCandidate> { it.format.contains("CD", ignoreCase = true) }
                    .thenByDescending { it.score }
                    .thenByDescending { it.status.equals("Official", ignoreCase = true) }
                    .thenBy { it.releaseYear ?: Int.MAX_VALUE }
            )
    }

    /**
     * Decodes a full MusicBrainz release detail JSON payload.
     *
     * @param fallbackBarcode Used when the matched MusicBrainz release omits a barcode.
     */
    fun parseReleaseDetail(body: String, fallbackBarcode: String = ""): CdLookupDetails {
        val detail = json.decodeFromString<MbReleaseDetail>(body)
        return mapReleaseDetail(detail, fallbackBarcode)
    }

    /** Maps a single search hit; speculatively builds the CAA `front-250` thumbnail URL. */
    internal fun mapSearchItem(item: MbReleaseSearchItem): ReleaseSearchCandidate {
        val firstLabel = item.labelInfo.firstOrNull { !it.label?.name.isNullOrBlank() || !it.catalogNumber.isNullOrBlank() }
        val formats = item.media.mapNotNull { it.format?.takeIf(String::isNotBlank) }
        val discCount = item.media.size.coerceAtLeast(1)
        val computedTracks = item.trackCount ?: item.media.sumOf { it.trackCount ?: 0 }

        return ReleaseSearchCandidate(
            mbid = item.id,
            releaseGroupId = item.releaseGroup?.id?.takeIf(String::isNotBlank),
            title = item.title.ifBlank { "Untitled Release" },
            artist = formatArtistCredits(item.artistCredit),
            releaseDate = item.date?.takeIf(String::isNotBlank),
            releaseYear = BarcodeUtils.extractYear(item.date),
            country = item.country?.takeIf(String::isNotBlank),
            label = firstLabel?.label?.name?.takeIf(String::isNotBlank),
            catalogNumber = firstLabel?.catalogNumber?.takeIf(String::isNotBlank),
            barcode = item.barcode?.takeIf(String::isNotBlank),
            format = summarizeFormats(formats),
            discCount = discCount,
            trackCount = computedTracks,
            status = item.status?.takeIf(String::isNotBlank),
            score = item.score,
            // Search responses omit cover-art-archive flags, so build the CAA thumbnail URL optimistically
            coverArtThumbnailUrl = "https://coverartarchive.org/release/${item.id}/front-250"
        )
    }

    /**
     * Converts a decoded [MbReleaseDetail] into [CdLookupDetails], flattening multi-disc
     * tracklists, merging release + release-group genre votes, and computing primary vs.
     * release-group fallback cover art URLs.
     */
    internal fun mapReleaseDetail(detail: MbReleaseDetail, fallbackBarcode: String): CdLookupDetails {
        val firstLabel = detail.labelInfo.firstOrNull { !it.label?.name.isNullOrBlank() || !it.catalogNumber.isNullOrBlank() }
        val formats = detail.media.mapNotNull { it.format?.takeIf(String::isNotBlank) }
        val discCount = detail.media.size.coerceAtLeast(1)

        val tracks = detail.media.sortedBy { it.position }.flatMap { medium ->
            val discNum = medium.position.coerceAtLeast(1)
            medium.tracks.sortedBy { it.position }.mapIndexed { index, track ->
                val number = if (track.position > 0) track.position else index + 1
                val display = track.number?.takeIf(String::isNotBlank) ?: number.toString()
                // Fall back to the underlying recording when track-level title or duration is omitted
                val title = track.title.ifBlank { track.recording?.title.orEmpty() }.ifBlank { "Track $number" }
                val lengthMs = track.length ?: track.recording?.length
                TrackDraft(
                    discNumber = discNum,
                    trackNumber = number,
                    trackNumberDisplay = display,
                    title = title,
                    durationMs = lengthMs
                )
            }
        }

        // Merge release and release-group genres case-insensitively, ranking by combined vote count
        val combinedGenres = (detail.genres + detail.releaseGroup?.genres.orEmpty())
            .filter { it.name.isNotBlank() }
            .groupBy { it.name.lowercase() }
            .map { (_, entries) ->
                entries.first().name to entries.sumOf { it.count }
            }
            .sortedByDescending { it.second }
            .take(3)
            .map { (name, _) -> toTitleCase(name) }
            .joinToString(", ")
            .takeIf { it.isNotBlank() }

        val rgId = detail.releaseGroup?.id?.takeIf(String::isNotBlank)
        // Only advertise a release-level cover when MusicBrainz confirms front art exists on CAA
        val releaseCover = if (detail.coverArtArchive?.front == true) {
            "https://coverartarchive.org/release/${detail.id}/front-500"
        } else {
            null
        }
        val groupCover = rgId?.let { "https://coverartarchive.org/release-group/$it/front-500" }

        return CdLookupDetails(
            musicBrainzReleaseId = detail.id,
            musicBrainzReleaseGroupId = rgId,
            title = detail.title.ifBlank { "Untitled Release" },
            artist = formatArtistCredits(detail.artistCredit),
            barcode = detail.barcode?.takeIf(String::isNotBlank) ?: fallbackBarcode,
            releaseDate = detail.date?.takeIf(String::isNotBlank),
            releaseYear = BarcodeUtils.extractYear(detail.date),
            country = detail.country?.takeIf(String::isNotBlank),
            label = firstLabel?.label?.name?.takeIf(String::isNotBlank),
            catalogNumber = firstLabel?.catalogNumber?.takeIf(String::isNotBlank),
            format = summarizeFormats(formats),
            discCount = discCount,
            genre = combinedGenres,
            primaryCoverArtUrl = releaseCover,
            fallbackCoverArtUrl = groupCover,
            tracks = tracks
        )
    }

    /**
     * Reconstructs the display artist credit string using each entry's credited name
     * (falling back to canonical artist name) concatenated with its [MbArtistCredit.joinphrase].
     */
    internal fun formatArtistCredits(credits: List<MbArtistCredit>): String {
        if (credits.isEmpty()) return "Unknown Artist"
        val sb = StringBuilder()
        for (credit in credits) {
            val name = credit.name?.takeIf(String::isNotBlank)
                ?: credit.artist?.name?.takeIf(String::isNotBlank)
                ?: continue
            sb.append(name)
            if (!credit.joinphrase.isNullOrEmpty()) {
                sb.append(credit.joinphrase)
            }
        }
        return sb.toString().trim().ifBlank { "Unknown Artist" }
    }

    /**
     * Collapses repeated medium formats in encounter order (e.g. `["CD", "CD", "DVD"]` -> `"2×CD + DVD"`),
     * defaulting to `"CD"` when MusicBrainz omits format info.
     */
    internal fun summarizeFormats(formats: List<String>): String {
        if (formats.isEmpty()) return "CD"
        val counts = LinkedHashMap<String, Int>()
        for (fmt in formats) {
            counts[fmt] = (counts[fmt] ?: 0) + 1
        }
        return counts.entries.joinToString(" + ") { (fmt, count) ->
            if (count > 1) "${count}×$fmt" else fmt
        }
    }

    /** Title-cases space- and hyphen-delimited genre tags (e.g. `"post-punk"` -> `"Post-Punk"`). */
    private fun toTitleCase(input: String): String {
        return input.split(" ").joinToString(" ") { word ->
            word.split("-").joinToString("-") { part ->
                part.replaceFirstChar { ch -> if (ch.isLowerCase()) ch.titlecase() else ch.toString() }
            }
        }
    }
}
