// Copyright 2026 Paul Shaw
// SPDX-License-Identifier: Apache-2.0

package com.cdstore.app.data.remote

import kotlinx.serialization.SerialName
import kotlinx.serialization.Serializable

// --- Raw MusicBrainz ws/2 JSON DTOs ---

/** Top-level response envelope from `GET /ws/2/release?query=...`. */
@Serializable
data class MbReleaseSearchResponse(
    val count: Int = 0,
    val offset: Int = 0,
    val releases: List<MbReleaseSearchItem> = emptyList()
)

/**
 * Single release summary returned by a MusicBrainz Lucene search.
 * [score] is the Lucene relevance score (0–100); [media] contains format/count
 * summaries only (individual tracks require a release detail request).
 */
@Serializable
data class MbReleaseSearchItem(
    val id: String,
    val score: Int = 0,
    val title: String = "",
    val status: String? = null,
    val date: String? = null,
    val country: String? = null,
    val barcode: String? = null,
    @SerialName("artist-credit")
    val artistCredit: List<MbArtistCredit> = emptyList(),
    @SerialName("release-group")
    val releaseGroup: MbReleaseGroup? = null,
    @SerialName("label-info")
    val labelInfo: List<MbLabelInfo> = emptyList(),
    @SerialName("track-count")
    val trackCount: Int? = null,
    val media: List<MbMediaSummary> = emptyList()
)

/**
 * Full release payload from `GET /ws/2/release/{mbid}` with `inc=artists+recordings+labels+release-groups+genres`.
 * Includes per-disc tracklists, community genres, and Cover Art Archive presence flags.
 */
@Serializable
data class MbReleaseDetail(
    val id: String,
    val title: String = "",
    val status: String? = null,
    val date: String? = null,
    val country: String? = null,
    val barcode: String? = null,
    @SerialName("artist-credit")
    val artistCredit: List<MbArtistCredit> = emptyList(),
    @SerialName("release-group")
    val releaseGroup: MbReleaseGroup? = null,
    @SerialName("label-info")
    val labelInfo: List<MbLabelInfo> = emptyList(),
    val media: List<MbMediaDetail> = emptyList(),
    val genres: List<MbGenre> = emptyList(),
    @SerialName("cover-art-archive")
    val coverArtArchive: MbCoverArtArchive? = null
)

/**
 * One credited artist entry plus its trailing [joinphrase] (e.g. `" & "`, `" feat. "`),
 * concatenated in order to reproduce the sleeve's exact artist credit string.
 */
@Serializable
data class MbArtistCredit(
    val name: String? = null,
    val joinphrase: String? = null,
    val artist: MbArtist? = null
)

/** Canonical MusicBrainz artist reference nested inside [MbArtistCredit]. */
@Serializable
data class MbArtist(
    val id: String = "",
    val name: String = "",
    @SerialName("sort-name")
    val sortName: String? = null
)

/**
 * Logical album grouping across pressings/editions; supplies fallback genres and
 * Cover Art Archive fallback artwork when a specific pressing lacks its own cover.
 */
@Serializable
data class MbReleaseGroup(
    val id: String = "",
    val title: String? = null,
    @SerialName("primary-type")
    val primaryType: String? = null,
    val genres: List<MbGenre> = emptyList()
)

/** Record label and catalog number pair associated with a release pressing. */
@Serializable
data class MbLabelInfo(
    @SerialName("catalog-number")
    val catalogNumber: String? = null,
    val label: MbLabel? = null
)

/** Record label entity nested inside [MbLabelInfo]. */
@Serializable
data class MbLabel(
    val id: String = "",
    val name: String = ""
)

/** Lightweight per-disc summary returned in search results (no tracklist). */
@Serializable
data class MbMediaSummary(
    val format: String? = null,
    @SerialName("disc-count")
    val discCount: Int? = null,
    @SerialName("track-count")
    val trackCount: Int? = null
)

/** Detailed per-disc entry in [MbReleaseDetail]; [position] is the 1-based disc number. */
@Serializable
data class MbMediaDetail(
    val position: Int = 1,
    val title: String? = null,
    val format: String? = null,
    @SerialName("track-count")
    val trackCount: Int? = null,
    val tracks: List<MbTrack> = emptyList()
)

/**
 * Single track on a medium. [position] is the 1-based numeric sequence, [number] is
 * the printed label (which may be alphanumeric such as `"A1"`), and [length] is in
 * milliseconds (falling back to [MbRecording.length] when omitted).
 */
@Serializable
data class MbTrack(
    val id: String = "",
    val position: Int = 0,
    val number: String? = null,
    val title: String = "",
    val length: Long? = null,
    val recording: MbRecording? = null
)

/** Underlying studio/live recording referenced by [MbTrack]; used as fallback for title and duration. */
@Serializable
data class MbRecording(
    val id: String = "",
    val title: String? = null,
    val length: Long? = null
)

/** Community-tagged genre entry; [count] represents vote weight used to pick top genres. */
@Serializable
data class MbGenre(
    val id: String = "",
    val name: String = "",
    val count: Int = 0
)

/** Presence flags reported by MusicBrainz for Cover Art Archive images on this release. */
@Serializable
data class MbCoverArtArchive(
    val artwork: Boolean = false,
    val front: Boolean = false,
    val back: Boolean = false,
    val count: Int = 0
)

// --- Domain models returned to UI & Repository ---

/** Remote metadata provider that supplied a search result. */
enum class LookupSource {
    MUSICBRAINZ,
    DISCOGS
}

/**
 * Provider-agnostic release candidate displayed in lookup search results.
 *
 * Shared between MusicBrainz and Discogs: Discogs candidates populate [discogsReleaseId]
 * and assign a synthetic `"discogs:<id>"` key to [mbid] so list diffing works uniformly.
 */
data class ReleaseSearchCandidate(
    val mbid: String,
    val releaseGroupId: String?,
    val title: String,
    val artist: String,
    val releaseDate: String?,
    val releaseYear: Int?,
    val country: String?,
    val label: String?,
    val catalogNumber: String?,
    val barcode: String?,
    val format: String,
    val discCount: Int,
    val trackCount: Int,
    val status: String?,
    val score: Int,
    val coverArtThumbnailUrl: String,
    val source: LookupSource = LookupSource.MUSICBRAINZ,
    val discogsReleaseId: Long? = null
)

/**
 * Normalized, serializable track entry used in lookup previews, manual editing,
 * and persistence. [durationMs] is in milliseconds; [trackNumberDisplay] preserves
 * printed numbering (e.g. `"1-01"` or `"A1"`).
 */
@Serializable
data class TrackDraft(
    val discNumber: Int = 1,
    val trackNumber: Int,
    val trackNumberDisplay: String = trackNumber.toString(),
    val title: String,
    val durationMs: Long? = null
)

/**
 * Normalized release details returned by [MusicBrainzClient.getReleaseDetails] or
 * [DiscogsClient.getReleaseDetails] to populate the add/edit CD flow.
 *
 * [primaryCoverArtUrl] holds release-specific artwork when available; [fallbackCoverArtUrl]
 * holds a release-group fallback URL that may require verification before display.
 */
@Serializable
data class CdLookupDetails(
    val musicBrainzReleaseId: String? = null,
    val musicBrainzReleaseGroupId: String? = null,
    val discogsReleaseId: Long? = null,
    val title: String,
    val artist: String,
    val barcode: String,
    val releaseDate: String?,
    val releaseYear: Int?,
    val country: String?,
    val label: String?,
    val catalogNumber: String?,
    val format: String,
    val discCount: Int,
    val genre: String?,
    val primaryCoverArtUrl: String?,
    val fallbackCoverArtUrl: String?,
    val estimatedValue: Double? = null,
    val tracks: List<TrackDraft>
)
