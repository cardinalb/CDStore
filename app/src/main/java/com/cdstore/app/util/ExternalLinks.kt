// Copyright 2026 Paul Shaw
// SPDX-License-Identifier: Apache-2.0

package com.cdstore.app.util

import com.cdstore.app.data.local.CdEntity
import java.net.URLEncoder

/** A labeled outbound HTTPS link shown on the CD detail screen (e.g., Discogs, Spotify). */
data class ExternalLinkItem(
    val label: String,
    val url: String
)

/**
 * Generates outbound catalog, streaming, and encyclopedia URLs for a given [CdEntity],
 * preferring direct release pages when validated external IDs are available.
 */
object ExternalLinks {

    // Restricts interpolated MusicBrainz IDs to UUID/identifier characters so untrusted or
    // imported values cannot inject path traversal (`..`), query params, or URL fragments.
    private val SAFE_MBID_REGEX = Regex("^[a-zA-Z0-9-]+$")

    /**
     * Builds the ordered list of external lookup links for [cd]:
     * - **MusicBrainz**: direct release URL if `musicBrainzReleaseId` passes [SAFE_MBID_REGEX],
     *   otherwise an artist + title release search.
     * - **Discogs**: direct release URL if `discogsReleaseId > 0`, else barcode search when a
     *   barcode is present, otherwise an artist + title search.
     * - **Spotify / YT Music / Wikipedia**: UTF-8 URL-encoded search queries.
     */
    fun buildLinksForCd(cd: CdEntity): List<ExternalLinkItem> {
        val query = encode("${cd.artist} ${cd.title}".trim())
        val rawMbid = cd.musicBrainzReleaseId?.trim()
        val musicBrainzUrl = if (!rawMbid.isNullOrEmpty() && SAFE_MBID_REGEX.matches(rawMbid)) {
            "https://musicbrainz.org/release/$rawMbid"
        } else {
            "https://musicbrainz.org/search?query=$query&type=release"
        }

        val discogsUrl = when {
            cd.discogsReleaseId != null && cd.discogsReleaseId > 0L ->
                "https://www.discogs.com/release/${cd.discogsReleaseId}"
            cd.barcode.isNotBlank() ->
                "https://www.discogs.com/search/?q=${encode(cd.barcode)}&type=release"
            else ->
                "https://www.discogs.com/search/?q=$query&type=release"
        }

        val spotifyUrl = "https://open.spotify.com/search/$query"
        val ytMusicUrl = "https://music.youtube.com/search?q=$query"
        val wikiUrl = "https://en.wikipedia.org/w/index.php?search=${encode("${cd.title} ${cd.artist} album")}"

        return listOf(
            ExternalLinkItem("MusicBrainz", musicBrainzUrl),
            ExternalLinkItem("Discogs", discogsUrl),
            ExternalLinkItem("Spotify", spotifyUrl),
            ExternalLinkItem("YT Music", ytMusicUrl),
            ExternalLinkItem("Wikipedia", wikiUrl)
        )
    }

    private fun encode(value: String): String = URLEncoder.encode(value, "UTF-8")
}
