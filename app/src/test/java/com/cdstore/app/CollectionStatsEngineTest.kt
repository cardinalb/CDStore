// Copyright 2026 Paul Shaw
// SPDX-License-Identifier: Apache-2.0

package com.cdstore.app

import com.cdstore.app.data.local.CdCondition
import com.cdstore.app.data.local.CdEntity
import com.cdstore.app.data.local.CdWithTracks
import com.cdstore.app.ui.stats.CollectionStatsEngine
import com.cdstore.app.ui.stats.RandomPickMode
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Test
import kotlin.random.Random

class CollectionStatsEngineTest {

    private val items = listOf(
        CdWithTracks(
            cd = CdEntity(
                id = 1L,
                title = "OK Computer",
                artist = "Radiohead",
                releaseYear = 1997,
                discCount = 1,
                genre = "Alternative Rock, Art Rock",
                condition = CdCondition.NEAR_MINT,
                purchasePrice = 12.00,
                estimatedValue = 20.00,
                rating = 5,
                location = "Shelf A",
                tags = "Signed, Digipak",
                playCount = 4
            ),
            tracks = emptyList()
        ),
        CdWithTracks(
            cd = CdEntity(
                id = 2L,
                title = "Kid A",
                artist = "Radiohead",
                releaseYear = 2000,
                discCount = 1,
                genre = "Electronic, Art Rock",
                condition = CdCondition.MINT,
                purchasePrice = 10.00,
                estimatedValue = 18.00,
                rating = 4,
                location = "Shelf A",
                tags = "Digipak",
                loanedTo = "Alex",
                playCount = 0
            ),
            tracks = emptyList()
        ),
        CdWithTracks(
            cd = CdEntity(
                id = 3L,
                title = "In Rainbows",
                artist = "Radiohead",
                releaseYear = 2007,
                isWishlist = true,
                purchasePrice = 15.00
            ),
            tracks = emptyList()
        )
    )

    @Test
    fun `compute aggregates owned metrics separately from wishlist`() {
        val stats = CollectionStatsEngine.compute(items)
        assertEquals(2, stats.ownedCount)
        assertEquals(1, stats.wishlistCount)
        assertEquals(1, stats.uniqueArtists)
        assertEquals(1, stats.loanedOutCount)
        assertEquals(4, stats.totalPlays)
        assertEquals(22.00, stats.totalSpent!!, 0.001)
        assertEquals(11.00, stats.averagePrice!!, 0.001)
        assertEquals(38.00, stats.totalEstimatedValue!!, 0.001)
        assertEquals(16.00, stats.estimatedProfitLoss!!, 0.001)
        assertEquals("1990s", stats.byDecade.first().label)
        assertEquals("Digipak", stats.topTags.first().label)
        assertEquals(2, stats.topTags.first().count)
        assertEquals(1, stats.mostPlayed.size)
        assertEquals("OK Computer", stats.mostPlayed.first().cd.title)
    }

    @Test
    fun `pickRandomCd honors unplayed and not-loaned filters`() {
        val unplayed = CollectionStatsEngine.pickRandomCd(items, RandomPickMode.UNPLAYED, random = Random(1))
        assertNotNull(unplayed)
        assertEquals("Kid A", unplayed!!.cd.title)

        val onShelf = CollectionStatsEngine.pickRandomCd(items, RandomPickMode.NOT_LOANED, random = Random(1))
        assertNotNull(onShelf)
        assertEquals("OK Computer", onShelf!!.cd.title)
    }

    @Test
    fun `computeFromCds produces identical aggregates to compute`() {
        val fromTracks = CollectionStatsEngine.compute(items)
        val fromEntities = CollectionStatsEngine.computeFromCds(items.map { it.cd })
        assertEquals(fromTracks, fromEntities)
    }
}
