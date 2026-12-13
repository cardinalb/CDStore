// Copyright 2026 Paul Shaw
// SPDX-License-Identifier: Apache-2.0

package com.cdstore.app.data.remote

import kotlinx.serialization.decodeFromString
import kotlinx.serialization.json.Json

object MusicBrainzParser {

    val json = Json {
        ignoreUnknownKeys = true
        isLenient = true
        coerceInputValues = true
    }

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

    fun parseReleaseDetail(body: String, fallbackBarcode: String = ""): CdLookupDetails {
        val detail = json.decodeFromString<MbReleaseDetail>(body)
        return mapReleaseDetail(detail, fallbackBarcode)
    }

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
            coverArtThumbnailUrl = "https://coverartarchive.org/release/${item.id}/front-250"
        )
    }

    internal fun mapReleaseDetail(detail: MbReleaseDetail, fallbackBarcode: String): CdLookupDetails {
        val firstLabel = detail.labelInfo.firstOrNull { !it.label?.name.isNullOrBlank() || !it.catalogNumber.isNullOrBlank() }
        val formats = detail.media.mapNotNull { it.format?.takeIf(String::isNotBlank) }
        val discCount = detail.media.size.coerceAtLeast(1)

        val tracks = detail.media.sortedBy { it.position }.flatMap { medium ->
            val discNum = medium.position.coerceAtLeast(1)
            medium.tracks.sortedBy { it.position }.mapIndexed { index, track ->
                val number = if (track.position > 0) track.position else index + 1
                val display = track.number?.takeIf(String::isNotBlank) ?: number.toString()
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

    private fun toTitleCase(input: String): String {
        return input.split(" ").joinToString(" ") { word ->
            word.split("-").joinToString("-") { part ->
                part.replaceFirstChar { ch -> if (ch.isLowerCase()) ch.titlecase() else ch.toString() }
            }
        }
    }
}
