// Copyright 2026 Paul Shaw
// SPDX-License-Identifier: Apache-2.0

package com.cdstore.app.data.remote

import kotlinx.serialization.SerialName
import kotlinx.serialization.Serializable

// --- Raw MusicBrainz ws/2 JSON DTOs ---

@Serializable
data class MbReleaseSearchResponse(
    val count: Int = 0,
    val offset: Int = 0,
    val releases: List<MbReleaseSearchItem> = emptyList()
)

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

@Serializable
data class MbArtistCredit(
    val name: String? = null,
    val joinphrase: String? = null,
    val artist: MbArtist? = null
)

@Serializable
data class MbArtist(
    val id: String = "",
    val name: String = "",
    @SerialName("sort-name")
    val sortName: String? = null
)

@Serializable
data class MbReleaseGroup(
    val id: String = "",
    val title: String? = null,
    @SerialName("primary-type")
    val primaryType: String? = null,
    val genres: List<MbGenre> = emptyList()
)

@Serializable
data class MbLabelInfo(
    @SerialName("catalog-number")
    val catalogNumber: String? = null,
    val label: MbLabel? = null
)

@Serializable
data class MbLabel(
    val id: String = "",
    val name: String = ""
)

@Serializable
data class MbMediaSummary(
    val format: String? = null,
    @SerialName("disc-count")
    val discCount: Int? = null,
    @SerialName("track-count")
    val trackCount: Int? = null
)

@Serializable
data class MbMediaDetail(
    val position: Int = 1,
    val title: String? = null,
    val format: String? = null,
    @SerialName("track-count")
    val trackCount: Int? = null,
    val tracks: List<MbTrack> = emptyList()
)

@Serializable
data class MbTrack(
    val id: String = "",
    val position: Int = 0,
    val number: String? = null,
    val title: String = "",
    val length: Long? = null,
    val recording: MbRecording? = null
)

@Serializable
data class MbRecording(
    val id: String = "",
    val title: String? = null,
    val length: Long? = null
)

@Serializable
data class MbGenre(
    val id: String = "",
    val name: String = "",
    val count: Int = 0
)

@Serializable
data class MbCoverArtArchive(
    val artwork: Boolean = false,
    val front: Boolean = false,
    val back: Boolean = false,
    val count: Int = 0
)

// --- Domain models returned to UI & Repository ---

enum class LookupSource {
    MUSICBRAINZ,
    DISCOGS
}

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

@Serializable
data class TrackDraft(
    val discNumber: Int = 1,
    val trackNumber: Int,
    val trackNumberDisplay: String = trackNumber.toString(),
    val title: String,
    val durationMs: Long? = null
)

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
