// Copyright 2026 Paul Shaw
// SPDX-License-Identifier: Apache-2.0

package com.cdstore.app

import com.cdstore.app.data.local.CdCondition
import com.cdstore.app.data.local.CdEntity
import com.cdstore.app.data.local.CdSummary
import com.cdstore.app.data.local.CdWithTracks
import com.cdstore.app.data.local.TrackEntity
import com.cdstore.app.ui.collection.CollectionFilterEngine
import com.cdstore.app.ui.collection.CollectionFilterState
import com.cdstore.app.ui.collection.SortOption
import org.junit.Assert.assertEquals
import org.junit.Test

class CollectionFilterEngineTest {

    private val items = listOf(
        CdWithTracks(
            cd = CdEntity(
                id = 1L,
                title = "OK Computer",
                artist = "Radiohead",
                barcode = "724385522925",
                releaseYear = 1997,
                genre = "Alternative Rock",
                condition = CdCondition.MINT,
                purchasePrice = 18.50,
                rating = 5,
                location = "Shelf A",
                addedAtEpochMs = 100L
            ),
            tracks = listOf(
                TrackEntity(cdId = 1L, trackNumber = 1, title = "Airbag"),
                TrackEntity(cdId = 1L, trackNumber = 2, title = "Paranoid Android")
            )
        ),
        CdWithTracks(
            cd = CdEntity(
                id = 2L,
                title = "Kind of Blue",
                artist = "Miles Davis",
                barcode = "074646493526",
                releaseYear = 1959,
                genre = "Jazz",
                condition = CdCondition.VERY_GOOD,
                purchasePrice = 9.99,
                rating = 4,
                location = "Shelf B",
                addedAtEpochMs = 200L
            ),
            tracks = listOf(
                TrackEntity(cdId = 2L, trackNumber = 1, title = "So What")
            )
        )
    )

    @Test
    fun `search matches track titles as well as album fields`() {
        val result = CollectionFilterEngine.apply(
            items,
            CollectionFilterState(query = "Paranoid Android")
        )
        assertEquals(1, result.size)
        assertEquals("OK Computer", result.first().cd.title)
    }

    @Test
    fun `filters by condition, location, genre, and minRating`() {
        val result = CollectionFilterEngine.apply(
            items,
            CollectionFilterState(
                selectedCondition = CdCondition.VERY_GOOD,
                selectedLocation = "Shelf B",
                selectedGenre = "Jazz",
                minRating = 4
            )
        )
        assertEquals(1, result.size)
        assertEquals("Kind of Blue", result.first().cd.title)
    }

    @Test
    fun `sorts by artist, year, and rating`() {
        val byArtist = CollectionFilterEngine.apply(
            items,
            CollectionFilterState(sortOption = SortOption.ARTIST_ASC)
        )
        assertEquals("Miles Davis", byArtist.first().cd.artist)

        val byRating = CollectionFilterEngine.apply(
            items,
            CollectionFilterState(sortOption = SortOption.RATING_DESC)
        )
        assertEquals("Radiohead", byRating.first().cd.artist)

        val byYearAsc = CollectionFilterEngine.apply(
            items,
            CollectionFilterState(sortOption = SortOption.YEAR_ASC)
        )
        assertEquals(1959, byYearAsc.first().cd.releaseYear)

        val byPriceDesc = CollectionFilterEngine.apply(
            items,
            CollectionFilterState(sortOption = SortOption.PRICE_DESC)
        )
        assertEquals("OK Computer", byPriceDesc.first().cd.title)

        val byPriceAsc = CollectionFilterEngine.apply(
            items,
            CollectionFilterState(sortOption = SortOption.PRICE_ASC)
        )
        assertEquals("Kind of Blue", byPriceAsc.first().cd.title)
    }

    @Test
    fun `applySummaries matches track hits and tag filters accurately`() {
        val summaries = listOf(
            CdSummary(
                cd = items[0].cd.copy(tags = "Signed, Japanese Import"),
                trackCount = 2
            ),
            CdSummary(
                cd = items[1].cd.copy(tags = "Jazz Classic"),
                trackCount = 1
            )
        )

        val trackHit = CollectionFilterEngine.applySummaries(
            items = summaries,
            filter = CollectionFilterState(query = "Paranoid Android"),
            matchingTrackCdIds = setOf(1L)
        )
        assertEquals(1, trackHit.size)
        assertEquals("OK Computer", trackHit.first().cd.title)

        val tagHit = CollectionFilterEngine.applySummaries(
            items = summaries,
            filter = CollectionFilterState(selectedTag = "japanese import")
        )
        assertEquals(1, tagHit.size)
        assertEquals("OK Computer", tagHit.first().cd.title)
    }

    @Test
    fun `genre filter matches exact CSV tokens and sorting ignores leading articles`() {
        val cds = listOf(
            CdWithTracks(CdEntity(id = 10L, title = "The Bends", artist = "The Beatles", genre = "Pop, Rock"), emptyList()),
            CdWithTracks(CdEntity(id = 11L, title = "A Rush of Blood", artist = "Coldplay", genre = "Synth-Pop, K-Pop"), emptyList()),
            CdWithTracks(CdEntity(id = 12L, title = "An Album", artist = "Adele", genre = "Soul"), emptyList())
        )

        val popOnly = CollectionFilterEngine.apply(cds, CollectionFilterState(selectedGenre = "Pop"))
        assertEquals(1, popOnly.size)
        assertEquals("The Beatles", popOnly.first().cd.artist)

        val sortedByArtist = CollectionFilterEngine.apply(cds, CollectionFilterState(sortOption = SortOption.ARTIST_ASC))
        assertEquals(listOf("Adele", "The Beatles", "Coldplay"), sortedByArtist.map { it.cd.artist })

        val sortedByTitle = CollectionFilterEngine.apply(cds, CollectionFilterState(sortOption = SortOption.TITLE_ASC))
        assertEquals(listOf("An Album", "The Bends", "A Rush of Blood"), sortedByTitle.map { it.cd.title })
    }
}
