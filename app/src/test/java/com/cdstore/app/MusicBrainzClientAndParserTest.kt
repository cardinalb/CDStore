// Copyright 2026 Paul Shaw
// SPDX-License-Identifier: Apache-2.0

package com.cdstore.app

import com.cdstore.app.data.remote.MusicBrainzClient
import com.cdstore.app.data.remote.MusicBrainzParser
import kotlinx.coroutines.test.runTest
import okhttp3.mockwebserver.MockResponse
import okhttp3.mockwebserver.MockWebServer
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test

class MusicBrainzClientAndParserTest {

    private lateinit var server: MockWebServer

    @Before
    fun setUp() {
        server = MockWebServer()
        server.start()
    }

    @After
    fun tearDown() {
        server.shutdown()
    }

    @Test
    fun `parseSearchResponse prefers CD releases and formats multi-artist credits`() {
        val sampleJson = """
            {
              "count": 2,
              "offset": 0,
              "releases": [
                {
                  "id": "vinyl-mbid",
                  "score": 100,
                  "status": "Official",
                  "title": "Homework",
                  "date": "1997-01-20",
                  "country": "FR",
                  "barcode": "724384260927",
                  "artist-credit": [
                    { "name": "Daft Punk", "joinphrase": "" }
                  ],
                  "media": [ { "format": "12\" Vinyl", "track-count": 16 } ]
                },
                {
                  "id": "cd-mbid",
                  "score": 100,
                  "status": "Official",
                  "title": "Homework",
                  "date": "1997-01-20",
                  "country": "EU",
                  "barcode": "724384260927",
                  "artist-credit": [
                    { "name": "Daft Punk", "joinphrase": "" }
                  ],
                  "label-info": [
                    { "catalog-number": "CDV 2821", "label": { "id": "lbl1", "name": "Virgin" } }
                  ],
                  "media": [ { "format": "CD", "track-count": 16 } ]
                }
              ]
            }
        """.trimIndent()

        val results = MusicBrainzParser.parseSearchResponse(sampleJson)
        assertEquals(2, results.size)
        assertEquals("cd-mbid", results.first().mbid)
        assertEquals("Daft Punk", results.first().artist)
        assertEquals("Virgin", results.first().label)
        assertEquals("CDV 2821", results.first().catalogNumber)
        assertEquals(1997, results.first().releaseYear)
    }

    @Test
    fun `parseReleaseDetail parses multi-disc tracks, genres, joinphrases, and cover art`() {
        val detailJson = """
            {
              "id": "rel-123",
              "title": "Mellon Collie and the Infinite Sadness",
              "date": "1995-10-24",
              "country": "US",
              "barcode": "724384086121",
              "artist-credit": [
                { "name": "The Smashing Pumpkins", "joinphrase": " & " },
                { "name": "Guest Orchestra", "joinphrase": "" }
              ],
              "release-group": {
                "id": "rg-999",
                "primary-type": "Album",
                "genres": [
                  { "id": "g1", "name": "alternative rock", "count": 12 },
                  { "id": "g2", "name": "grunge", "count": 4 }
                ]
              },
              "label-info": [
                { "catalog-number": "CDHUTD 30", "label": { "id": "l1", "name": "Virgin" } }
              ],
              "cover-art-archive": {
                "artwork": true,
                "front": true,
                "back": false,
                "count": 1
              },
              "media": [
                {
                  "position": 1,
                  "format": "CD",
                  "tracks": [
                    { "position": 1, "number": "1", "title": "Mellon Collie", "length": 172000 },
                    { "position": 2, "number": "2", "title": "Tonight, Tonight", "recording": { "length": 254000 } }
                  ]
                },
                {
                  "position": 2,
                  "format": "CD",
                  "tracks": [
                    { "position": 1, "number": "1", "title": "Where Boys Fear to Tread", "length": 262000 }
                  ]
                }
              ]
            }
        """.trimIndent()

        val details = MusicBrainzParser.parseReleaseDetail(detailJson)
        assertEquals("The Smashing Pumpkins & Guest Orchestra", details.artist)
        assertEquals("2×CD", details.format)
        assertEquals(2, details.discCount)
        assertEquals("Alternative Rock, Grunge", details.genre)
        assertEquals("https://coverartarchive.org/release/rel-123/front-500", details.primaryCoverArtUrl)
        assertEquals(3, details.tracks.size)
        assertEquals(254_000L, details.tracks[1].durationMs)
        assertEquals(2, details.tracks[2].discNumber)
    }

    @Test
    fun `client sends proper User-Agent, unescaped inc parameter, and retries HTTP 503`() = runTest {
        server.enqueue(MockResponse().setResponseCode(503))
        server.enqueue(
            MockResponse()
                .setResponseCode(200)
                .setBody(
                    """
                    {
                      "id": "abc-123",
                      "title": "Discovery",
                      "artist-credit": [{ "name": "Daft Punk" }],
                      "cover-art-archive": { "front": true },
                      "media": []
                    }
                    """.trimIndent()
                )
        )

        val client = MusicBrainzClient(
            baseUrl = server.url("/ws/2/").toString(),
            minRequestIntervalMs = 0L,
            userAgent = "CDStoreTest/1.0",
            verifyCoverArtFallback = false
        )

        val result = client.getReleaseDetails("abc-123", fallbackBarcode = "724384960629")
        assertTrue(result.isSuccess)
        val details = result.getOrThrow()
        assertEquals("Discovery", details.title)
        assertEquals("724384960629", details.barcode)

        val req1 = server.takeRequest()
        val req2 = server.takeRequest()
        assertEquals("CDStoreTest/1.0", req1.getHeader("User-Agent"))
        assertTrue(req2.path.orEmpty().contains("inc=artists+recordings+labels+release-groups+genres"))
    }

    @Test
    fun `client does not retry HTTP 404 client errors`() = runTest {
        server.enqueue(MockResponse().setResponseCode(404))
        server.enqueue(MockResponse().setResponseCode(200).setBody("""{"id":"should-not-hit"}"""))

        val client = MusicBrainzClient(
            baseUrl = server.url("/ws/2/").toString(),
            minRequestIntervalMs = 0L,
            userAgent = "CDStoreTest/1.0",
            verifyCoverArtFallback = false
        )

        val result = client.getReleaseDetails("missing-id")
        assertTrue(result.isFailure)
        assertEquals(1, server.requestCount)
    }
}
