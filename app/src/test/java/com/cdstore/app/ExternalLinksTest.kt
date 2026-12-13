// Copyright 2026 Paul Shaw
// SPDX-License-Identifier: Apache-2.0

package com.cdstore.app

import com.cdstore.app.data.local.CdEntity
import com.cdstore.app.util.ExternalLinks
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class ExternalLinksTest {

    @Test
    fun `buildLinksForCd uses direct MusicBrainz and Discogs IDs when present`() {
        val cd = CdEntity(
            title = "Thriller",
            artist = "Michael Jackson",
            musicBrainzReleaseId = "mbid-123",
            discogsReleaseId = 999888L
        )
        val links = ExternalLinks.buildLinksForCd(cd).associateBy { it.label }
        assertEquals("https://musicbrainz.org/release/mbid-123", links["MusicBrainz"]?.url)
        assertEquals("https://www.discogs.com/release/999888", links["Discogs"]?.url)
        assertTrue(links["Spotify"]?.url.orEmpty().contains("open.spotify.com/search"))
        assertTrue(links["YT Music"]?.url.orEmpty().contains("music.youtube.com/search"))
        assertTrue(links["Wikipedia"]?.url.orEmpty().contains("wikipedia.org"))
    }
}
