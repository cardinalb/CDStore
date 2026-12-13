// Copyright 2026 Paul Shaw
// SPDX-License-Identifier: Apache-2.0

package com.cdstore.app

import com.cdstore.app.data.backup.CollageGenerator
import com.cdstore.app.data.backup.CollageMode
import com.cdstore.app.data.local.CdCondition
import com.cdstore.app.data.local.CdEntity
import com.cdstore.app.data.local.CdSummary
import com.cdstore.app.data.local.PlayHistoryEntity
import com.cdstore.app.data.remote.DiscogsClient
import com.cdstore.app.data.remote.MusicBrainzClient
import com.cdstore.app.ui.collection.CollectionFilterEngine
import com.cdstore.app.ui.collection.CollectionFilterState
import com.cdstore.app.ui.collection.GroupMode
import com.cdstore.app.ui.health.LibraryHealthEngine
import com.cdstore.app.ui.stats.CollectionStatsEngine
import com.cdstore.app.ui.stats.RandomPickMode
import kotlinx.coroutines.test.runTest
import okhttp3.OkHttpClient
import okhttp3.mockwebserver.MockResponse
import okhttp3.mockwebserver.MockWebServer
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertTrue
import org.junit.Test
import java.time.LocalDate
import java.time.ZoneOffset
import kotlin.random.Random

class CollectorFeaturesTest {

    @Test
    fun `discogs collection and wantlist import resolves username, folders, grades, and wantlist`() = runTest {
        val server = MockWebServer()
        server.start()
        try {
            // 1. /oauth/identity
            server.enqueue(
                MockResponse().setBody("""{"id": 42, "username": "vinyl_cd_fan"}""")
            )
            // 2. /users/vinyl_cd_fan/collection/folders
            server.enqueue(
                MockResponse().setBody(
                    """
                    {
                      "folders": [
                        {"id": 0, "name": "All"},
                        {"id": 1, "name": "Uncategorized"},
                        {"id": 99, "name": "Shelf B - Jazz"}
                      ]
                    }
                    """.trimIndent()
                )
            )
            // 3. /users/vinyl_cd_fan/collection/folders/0/releases
            server.enqueue(
                MockResponse().setBody(
                    """
                    {
                      "pagination": {"page": 1, "pages": 1, "items": 1},
                      "releases": [
                        {
                          "id": 777001,
                          "folder_id": 99,
                          "rating": 5,
                          "date_added": "2026-01-15T10:00:00Z",
                          "notes": [
                            {"field_id": 1, "value": "Near Mint (NM or M-)"},
                            {"field_id": 2, "value": "Very Good Plus (VG+)"},
                            {"field_id": 3, "value": "Japanese OBI pressing"}
                          ],
                          "basic_information": {
                            "id": 777001,
                            "title": "Kind of Blue",
                            "year": 1959,
                            "cover_image": "https://i.discogs.com/kob.jpg",
                            "artists": [{"name": "Miles Davis (2)", "join": ""}],
                            "labels": [{"name": "Columbia", "catno": "CK 64935"}],
                            "formats": [{"name": "CD", "qty": "1"}],
                            "genres": ["Jazz"],
                            "styles": ["Modal"]
                          }
                        }
                      ]
                    }
                    """.trimIndent()
                )
            )
            // 4. /users/vinyl_cd_fan/wants
            server.enqueue(
                MockResponse().setBody(
                    """
                    {
                      "pagination": {"page": 1, "pages": 1, "items": 1},
                      "wants": [
                        {
                          "id": 888002,
                          "rating": 4,
                          "notes": "Looking for 1st press",
                          "date_added": "2026-02-01T12:00:00Z",
                          "basic_information": {
                            "id": 888002,
                            "title": "A Love Supreme",
                            "year": 1965,
                            "artists": [{"name": "John Coltrane", "join": ""}],
                            "labels": [{"name": "Impulse!", "catno": "GRD-155"}],
                            "formats": [{"name": "CD", "qty": "1"}],
                            "genres": ["Jazz"]
                          }
                        }
                      ]
                    }
                    """.trimIndent()
                )
            )

            val client = DiscogsClient(
                httpClient = OkHttpClient(),
                baseUrl = server.url("/").toString()
            )
            val result = client.fetchUserCollectionAndWantlist(
                token = "test-token",
                includeWantlist = true,
                pageDelayMs = 0L
            )
            assertTrue(result.isSuccess)
            val items = result.getOrThrow()
            assertEquals(2, items.size)

            val owned = items[0].cd
            assertFalse(owned.isWishlist)
            assertEquals(777001L, owned.discogsReleaseId)
            assertEquals("Kind of Blue", owned.title)
            assertEquals("Miles Davis", owned.artist)
            assertEquals("Shelf B - Jazz", owned.location)
            assertEquals(CdCondition.NEAR_MINT, owned.condition)
            assertEquals(CdCondition.VERY_GOOD_PLUS, owned.sleeveCondition)
            assertEquals("Japanese OBI pressing", owned.notes)
            assertEquals("CK 64935", owned.catalogNumber)
            assertEquals(5, owned.rating)

            val wanted = items[1].cd
            assertTrue(wanted.isWishlist)
            assertEquals(888002L, wanted.discogsReleaseId)
            assertEquals("A Love Supreme", wanted.title)
            assertEquals("Looking for 1st press", wanted.notes)
        } finally {
            server.shutdown()
        }
    }

    @Test
    fun `cover art archive parser filters out front, prioritizes back and medium, and upgrades http`() {
        val caaJson = """
            {
              "images": [
                {
                  "front": true,
                  "back": false,
                  "types": ["Front"],
                  "image": "http://coverartarchive.org/release/abc/front.jpg",
                  "thumbnails": {"500": "http://coverartarchive.org/release/abc/front-500.jpg"}
                },
                {
                  "front": false,
                  "back": false,
                  "types": ["Booklet"],
                  "image": "http://coverartarchive.org/release/abc/booklet.jpg",
                  "thumbnails": {"500": "http://coverartarchive.org/release/abc/booklet-500.jpg"}
                },
                {
                  "front": false,
                  "back": true,
                  "types": ["Back"],
                  "image": "http://coverartarchive.org/release/abc/back.jpg",
                  "thumbnails": {"500": "http://coverartarchive.org/release/abc/back-500.jpg"}
                },
                {
                  "front": false,
                  "back": false,
                  "types": ["Medium"],
                  "image": "http://coverartarchive.org/release/abc/disc.jpg",
                  "thumbnails": {"large": "https://coverartarchive.org/release/abc/disc-500.jpg"}
                },
                {
                  "front": false,
                  "back": false,
                  "types": ["Tray"],
                  "image": "http://evil.example.com/tray.jpg",
                  "thumbnails": {}
                }
              ]
            }
        """.trimIndent()

        val client = MusicBrainzClient(httpClient = OkHttpClient(), minRequestIntervalMs = 0L)
        val extras = client.parseExtraCoverArtJson(caaJson, maxImages = 6)

        assertEquals(3, extras.size)
        assertEquals("Back Cover", extras[0].typeLabel)
        assertEquals("https://coverartarchive.org/release/abc/back-500.jpg", extras[0].imageUrl)
        assertEquals("Disc Art", extras[1].typeLabel)
        assertEquals("https://coverartarchive.org/release/abc/disc-500.jpg", extras[1].imageUrl)
        assertEquals("Booklet", extras[2].typeLabel)
        assertEquals("https://coverartarchive.org/release/abc/booklet-500.jpg", extras[2].imageUrl)
    }

    @Test
    fun `filter engine supports unripped filter, pressing identifier search, and grouping`() {
        val cd1 = CdSummary(
            cd = CdEntity(
                id = 1L,
                title = "OK Computer",
                artist = "Radiohead",
                releaseYear = 1997,
                location = "Shelf A",
                packagingType = "Jewel Case",
                matrixRunout = "EMI SWINDON 8552292",
                ifpiCode = "IFPI L042",
                isRipped = true,
                ripFormat = "FLAC"
            ),
            trackCount = 12
        )
        val cd2 = CdSummary(
            cd = CdEntity(
                id = 2L,
                title = "Kid A",
                artist = "Radiohead",
                releaseYear = 2000,
                location = "Shelf B",
                packagingType = "Digipak",
                isRipped = false
            ),
            trackCount = 10
        )
        val cd3 = CdSummary(
            cd = CdEntity(
                id = 3L,
                title = "Dummy",
                artist = "Portishead",
                releaseYear = 1994,
                location = "",
                isRipped = false
            ),
            trackCount = 11
        )
        val all = listOf(cd1, cd2, cd3)

        val unripped = CollectionFilterEngine.applySummaries(
            all,
            CollectionFilterState(unrippedOnly = true)
        )
        assertEquals(setOf(2L, 3L), unripped.map { it.cd.id }.toSet())

        val matrixMatch = CollectionFilterEngine.applySummaries(
            all,
            CollectionFilterState(query = "SWINDON")
        )
        assertEquals(listOf(1L), matrixMatch.map { it.cd.id })

        val ifpiMatch = CollectionFilterEngine.applySummaries(
            all,
            CollectionFilterState(query = "IFPI L042")
        )
        assertEquals(listOf(1L), ifpiMatch.map { it.cd.id })

        val byArtist = CollectionFilterEngine.groupSummaries(all, GroupMode.ARTIST)
        assertEquals(listOf("Portishead", "Radiohead"), byArtist.map { it.title })
        assertEquals(2, byArtist[1].items.size)

        val byShelf = CollectionFilterEngine.groupSummaries(all, GroupMode.LOCATION)
        assertEquals(listOf("Shelf A", "Shelf B", "No Shelf Assigned"), byShelf.map { it.title })

        val byDecade = CollectionFilterEngine.groupSummaries(all, GroupMode.DECADE)
        assertEquals(listOf("1990s", "2000s"), byDecade.map { it.title })
    }

    @Test
    fun `stats engine computes ripped counts, play history streak, monthly plays, and rediscover mode`() {
        val now = LocalDate.of(2026, 12, 13).atTime(12, 0).toInstant(ZoneOffset.UTC).toEpochMilli()
        val dayMs = 24L * 60L * 60L * 1000L
        val recentCd = CdEntity(
            id = 1L,
            title = "Recent Spin",
            artist = "Artist A",
            isRipped = true,
            playCount = 4,
            lastPlayedEpochMs = now - 5 * dayMs
        )
        val oldCd = CdEntity(
            id = 2L,
            title = "Dusty Gem",
            artist = "Artist B",
            isRipped = false,
            playCount = 1,
            lastPlayedEpochMs = now - 250 * dayMs
        )

        val base = CollectionStatsEngine.computeFromCds(listOf(recentCd, oldCd))
        assertEquals(1, base.rippedCount)
        assertEquals(1, base.unrippedCount)

        val history = listOf(
            PlayHistoryEntity(id = 1L, cdId = 1L, playedAtEpochMs = now),
            PlayHistoryEntity(id = 2L, cdId = 1L, playedAtEpochMs = now - dayMs),
            PlayHistoryEntity(id = 3L, cdId = 2L, playedAtEpochMs = now - 2 * dayMs),
            // Gap of 1 day -> streak should be 3
            PlayHistoryEntity(id = 4L, cdId = 1L, playedAtEpochMs = now - 4 * dayMs)
        )
        val enriched = CollectionStatsEngine.enrichWithPlayHistory(
            stats = base,
            history = history,
            nowMs = now,
            zoneId = ZoneOffset.UTC
        )
        assertEquals(4, enriched.playsThisMonth)
        assertEquals(3, enriched.listeningStreakDays)
        assertEquals(6, enriched.monthlyPlays.size)
        assertEquals("Dec 26", enriched.monthlyPlays.last().label)
        assertEquals(4, enriched.monthlyPlays.last().count)

        val rediscovered = CollectionStatsEngine.pickRandomCdEntity(
            allCds = listOf(recentCd, oldCd),
            mode = RandomPickMode.REDISCOVER,
            random = Random(1),
            nowMs = now
        )
        assertNotNull(rediscovered)
        assertEquals(2L, rediscovered?.id)
    }

    @Test
    fun `library health engine flags duplicates, missing metadata, unripped, and overdue loans`() {
        val today = LocalDate.of(2026, 12, 13)
        val summaries = listOf(
            CdSummary(
                cd = CdEntity(
                    id = 1L,
                    title = "Dark Side of the Moon",
                    artist = "Pink Floyd",
                    barcode = "5099902987620",
                    normalizedBarcode = "5099902987620",
                    musicBrainzReleaseId = "mbid-dsotm",
                    localCoverFileName = "cover_1.jpg",
                    purchasePrice = 12.0,
                    location = "Shelf A",
                    isRipped = true,
                    loanedTo = "Alex",
                    loanedDate = "2026-10-01"
                ),
                trackCount = 10
            ),
            CdSummary(
                cd = CdEntity(
                    id = 2L,
                    title = "Dark Side of the Moon",
                    artist = "Pink Floyd",
                    barcode = "5099902987620",
                    normalizedBarcode = "5099902987620",
                    musicBrainzReleaseId = "mbid-dsotm",
                    isRipped = false
                ),
                trackCount = 0
            ),
            CdSummary(
                cd = CdEntity(
                    id = 3L,
                    title = "Wishlist Item",
                    artist = "Someone",
                    isWishlist = true
                ),
                trackCount = 0
            )
        )

        val report = LibraryHealthEngine.analyze(summaries, overdueLoanDays = 30, today = today)
        assertEquals(2, report.ownedCount)
        assertEquals(1, report.duplicateGroups.size)
        assertEquals(1, report.missingCovers.size)
        assertEquals(1, report.missingTracklists.size)
        assertEquals(1, report.missingPrices.size)
        assertEquals(1, report.missingLocations.size)
        assertEquals(1, report.unrippedCds.size)
        assertEquals(1, report.overdueLoans.size)
        assertEquals(1L, report.overdueLoans.first().cd.id)
    }

    @Test
    fun `collage generator selects owned albums ordered by mode`() {
        val cds = listOf(
            CdEntity(id = 1L, title = "A", artist = "X", rating = 3, playCount = 10, addedAtEpochMs = 100L),
            CdEntity(id = 2L, title = "B", artist = "Y", rating = 5, playCount = 2, addedAtEpochMs = 200L),
            CdEntity(id = 3L, title = "C", artist = "Z", rating = 4, playCount = 5, addedAtEpochMs = 300L),
            CdEntity(id = 4L, title = "Wish", artist = "W", rating = 5, playCount = 99, addedAtEpochMs = 400L, isWishlist = true)
        )

        val topRated = CollageGenerator.selectCdsForCollage(cds, CollageMode.TOP_RATED)
        assertEquals(listOf(2L, 3L, 1L), topRated.map { it.id })

        val mostPlayed = CollageGenerator.selectCdsForCollage(cds, CollageMode.MOST_PLAYED)
        assertEquals(listOf(1L, 3L, 2L), mostPlayed.map { it.id })

        val recent = CollageGenerator.selectCdsForCollage(cds, CollageMode.RECENTLY_ADDED)
        assertEquals(listOf(3L, 2L, 1L), recent.map { it.id })
    }
}
