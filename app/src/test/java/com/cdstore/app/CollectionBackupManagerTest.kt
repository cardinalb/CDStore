// Copyright 2026 Paul Shaw
// SPDX-License-Identifier: Apache-2.0

package com.cdstore.app

import com.cdstore.app.data.backup.CollectionBackupManager
import com.cdstore.app.data.local.CdCondition
import com.cdstore.app.data.local.CdEntity
import com.cdstore.app.data.local.CdPhotoEntity
import com.cdstore.app.data.local.CdWithTracks
import com.cdstore.app.data.local.PlayHistoryEntity
import com.cdstore.app.data.local.PortfolioSnapshotEntity
import com.cdstore.app.data.local.TrackEntity
import org.junit.Assert.assertEquals
import org.junit.Test

class CollectionBackupManagerTest {

    private fun sampleCollection(): List<CdWithTracks> {
        val cd1 = CdEntity(
            id = 1L,
            barcode = "074643811220",
            normalizedBarcode = "74643811220",
            musicBrainzReleaseId = "mbid-thriller",
            title = "Thriller",
            artist = "Michael Jackson",
            releaseYear = 1982,
            releaseDate = "1982-11-30",
            label = "Epic",
            catalogNumber = "EK 38112",
            country = "US",
            format = "CD",
            discCount = 1,
            genre = "Pop, Funk",
            coverArtUrl = "https://coverartarchive.org/release/mbid-thriller/front-500",
            localCoverFileName = "cover_thriller.jpg",
            condition = CdCondition.NEAR_MINT,
            sleeveCondition = CdCondition.VERY_GOOD_PLUS,
            packagingType = "Jewel Case",
            matrixRunout = "DIDP-020022 11A3",
            ifpiCode = "IFPI L327 / 5012",
            isRipped = true,
            ripFormat = "FLAC 16-bit",
            rippedDate = "2026-11-20",
            purchasePrice = 14.99,
            purchaseDate = "2026-05-01",
            purchaseStore = "Amoeba Music",
            estimatedValue = 29.50,
            tags = "Signed, Japanese Import",
            loanedTo = "Sam",
            loanedDate = "2026-11-15",
            playCount = 7,
            discogsReleaseId = 554433L,
            rating = 5,
            location = "Living Room, Shelf A",
            notes = "Original \"first press\"\nWith booklet",
            addedAtEpochMs = 1_700_000_000_000L
        )
        val tracks1 = listOf(
            TrackEntity(cdId = 1L, discNumber = 1, trackNumber = 1, title = "Wanna Be Startin' Somethin'", durationMs = 363_000L),
            TrackEntity(cdId = 1L, discNumber = 1, trackNumber = 4, title = "Thriller", durationMs = 357_000L)
        )
        val photos1 = listOf(
            CdPhotoEntity(cdId = 1L, fileName = "photo_booklet.jpg", caption = "Booklet Photo")
        )
        return listOf(CdWithTracks(cd1, tracks1, photos1))
    }

    @Test
    fun `json export and import round-trip preserves all metadata and tracks`() {
        val original = sampleCollection()
        val json = CollectionBackupManager.exportToJson(original, nowMs = 1_700_000_000_000L)

        val parsed = CollectionBackupManager.parseJson(json)
        assertEquals(0, parsed.failedRows)
        assertEquals(1, parsed.items.size)

        val restored = parsed.items.first()
        assertEquals("Thriller", restored.cd.title)
        assertEquals("Michael Jackson", restored.cd.artist)
        assertEquals("074643811220", restored.cd.barcode)
        assertEquals("74643811220", restored.cd.normalizedBarcode)
        assertEquals(CdCondition.NEAR_MINT, restored.cd.condition)
        assertEquals(CdCondition.VERY_GOOD_PLUS, restored.cd.sleeveCondition)
        assertEquals("Jewel Case", restored.cd.packagingType)
        assertEquals("DIDP-020022 11A3", restored.cd.matrixRunout)
        assertEquals("IFPI L327 / 5012", restored.cd.ifpiCode)
        assertEquals(true, restored.cd.isRipped)
        assertEquals("FLAC 16-bit", restored.cd.ripFormat)
        assertEquals("2026-11-20", restored.cd.rippedDate)
        assertEquals(14.99, restored.cd.purchasePrice!!, 0.001)
        assertEquals("2026-05-01", restored.cd.purchaseDate)
        assertEquals("Amoeba Music", restored.cd.purchaseStore)
        assertEquals(29.50, restored.cd.estimatedValue!!, 0.001)
        assertEquals(listOf("Signed", "Japanese Import"), restored.cd.parsedTags())
        assertEquals("Sam", restored.cd.loanedTo)
        assertEquals(7, restored.cd.playCount)
        assertEquals(554433L, restored.cd.discogsReleaseId)
        assertEquals(5, restored.cd.rating)
        assertEquals("Living Room, Shelf A", restored.cd.location)
        assertEquals("Original \"first press\"\nWith booklet", restored.cd.notes)
        assertEquals(2, restored.tracks.size)
        assertEquals(363_000L, restored.tracks[0].durationMs)
        assertEquals("cover_thriller.jpg", restored.cd.localCoverFileName)
        assertEquals(1, restored.photos.size)
        assertEquals("Booklet Photo", restored.photos[0].caption)
    }

    @Test
    fun `csv export and import round-trip handles commas, quotes, newlines, and tracks`() {
        val original = sampleCollection()
        val csv = CollectionBackupManager.exportToCsv(original)

        val parsed = CollectionBackupManager.parseCsv(csv)
        assertEquals(0, parsed.failedRows)
        assertEquals(1, parsed.items.size)

        val restored = parsed.items.first()
        assertEquals("Thriller", restored.cd.title)
        assertEquals("Michael Jackson", restored.cd.artist)
        assertEquals("Living Room, Shelf A", restored.cd.location)
        assertEquals("Original \"first press\"\nWith booklet", restored.cd.notes)
        assertEquals(CdCondition.NEAR_MINT, restored.cd.condition)
        assertEquals(CdCondition.VERY_GOOD_PLUS, restored.cd.sleeveCondition)
        assertEquals("Jewel Case", restored.cd.packagingType)
        assertEquals("DIDP-020022 11A3", restored.cd.matrixRunout)
        assertEquals("IFPI L327 / 5012", restored.cd.ifpiCode)
        assertEquals(true, restored.cd.isRipped)
        assertEquals("FLAC 16-bit", restored.cd.ripFormat)
        assertEquals("2026-11-20", restored.cd.rippedDate)
        assertEquals(14.99, restored.cd.purchasePrice!!, 0.001)
        assertEquals("2026-05-01", restored.cd.purchaseDate)
        assertEquals("Amoeba Music", restored.cd.purchaseStore)
        assertEquals(29.50, restored.cd.estimatedValue!!, 0.001)
        assertEquals(listOf("Signed", "Japanese Import"), restored.cd.parsedTags())
        assertEquals("Sam", restored.cd.loanedTo)
        assertEquals(7, restored.cd.playCount)
        assertEquals(554433L, restored.cd.discogsReleaseId)
        assertEquals(5, restored.cd.rating)
        assertEquals(2, restored.tracks.size)
        assertEquals("Wanna Be Startin' Somethin'", restored.tracks[0].title)
        assertEquals(363_000L, restored.tracks[0].durationMs)
        assertEquals(4, restored.tracks[1].trackNumber)
    }

    @Test
    fun `v3 json backup without v4 collector fields parses cleanly with safe defaults`() {
        val legacyV3Json = """
            {
              "schemaVersion": 3,
              "exportedAtEpochMs": 1700000000000,
              "cds": [
                {
                  "title": "Blue",
                  "artist": "Joni Mitchell",
                  "condition": "VERY_GOOD_PLUS"
                }
              ]
            }
        """.trimIndent()

        val parsed = CollectionBackupManager.parseJson(legacyV3Json)
        assertEquals(0, parsed.failedRows)
        assertEquals(1, parsed.items.size)
        val cd = parsed.items.first().cd
        assertEquals("Blue", cd.title)
        assertEquals(CdCondition.VERY_GOOD_PLUS, cd.condition)
        assertEquals(CdCondition.UNSPECIFIED, cd.sleeveCondition)
        assertEquals("", cd.packagingType)
        assertEquals("", cd.matrixRunout)
        assertEquals("", cd.ifpiCode)
        assertEquals(false, cd.isRipped)
        assertEquals("", cd.ripFormat)
        assertEquals(null, cd.rippedDate)
    }

    @Test
    fun `v5 json backup round-trip preserves play history and portfolio snapshots`() {
        val original = sampleCollection()
        val historyByCd = mapOf(
            1L to listOf(
                PlayHistoryEntity(id = 10L, cdId = 1L, playedAtEpochMs = 1_700_000_100_000L, note = "Vinyl room"),
                PlayHistoryEntity(id = 11L, cdId = 1L, playedAtEpochMs = 1_700_000_200_000L, note = "")
            )
        )
        val snapshots = listOf(
            PortfolioSnapshotEntity(
                id = 1L,
                recordedAtEpochMs = 1_700_000_500_000L,
                ownedCount = 1,
                totalSpent = 14.99,
                totalEstimatedValue = 29.50
            )
        )

        val json = CollectionBackupManager.exportToJson(
            items = original,
            nowMs = 1_700_000_999_000L,
            playHistoryByCdId = historyByCd,
            portfolioSnapshots = snapshots
        )
        val parsed = CollectionBackupManager.parseJson(json)
        assertEquals(1, parsed.items.size)
        val restoredHistory = parsed.playHistoryByItemIndex[0].orEmpty()
        assertEquals(2, restoredHistory.size)
        assertEquals(1_700_000_100_000L, restoredHistory[0].playedAtEpochMs)
        assertEquals("Vinyl room", restoredHistory[0].note)
        assertEquals(1, parsed.portfolioSnapshots.size)
        assertEquals(29.50, parsed.portfolioSnapshots[0].totalEstimatedValue, 0.001)
    }
}
