// Copyright 2026 Paul Shaw
// SPDX-License-Identifier: Apache-2.0

package com.cdstore.app.util

import com.cdstore.app.data.local.CdEntity
import java.net.URLEncoder

data class ExternalLinkItem(
    val label: String,
    val url: String
)

object ExternalLinks {

    private val SAFE_MBID_REGEX = Regex("^[a-zA-Z0-9-]+$")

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
