// Copyright 2026 Paul Shaw
// SPDX-License-Identifier: Apache-2.0

package com.cdstore.app

import com.cdstore.app.data.local.CdCondition
import com.cdstore.app.data.remote.DiscogsClient
import com.cdstore.app.data.remote.LookupSource
import kotlinx.coroutines.test.runTest
import okhttp3.OkHttpClient
import okhttp3.mockwebserver.Dispatcher
import okhttp3.mockwebserver.MockResponse
import okhttp3.mockwebserver.MockWebServer
import okhttp3.mockwebserver.RecordedRequest
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test

class DiscogsClientTest {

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
    fun `searchByBarcode parses Discogs results and sends auth token header`() = runTest {
        server.enqueue(
            MockResponse().setBody(
                """
                {
                  "results": [
                    {
                      "id": 123456,
                      "title": "Daft Punk (2) - Discovery",
                      "year": "2001",
                      "country": "Europe",
                      "catno": "CDV 2940",
                      "label": ["Virgin"],
                      "format": ["CD", "Album"],
                      "barcode": ["724384960629"],
                      "cover_image": "https://img.discogs.com/cover.jpg"
                    }
                  ]
                }
                """.trimIndent()
            )
        )

        val client = DiscogsClient(
            httpClient = OkHttpClient(),
            baseUrl = server.url("/").toString(),
            userAgentProvider = { "CDStore/1.0.0 ( https://cdstore.app )" }
        )

        val result = client.searchByBarcode("724384960629", "my-secret-token")
        assertTrue(result.isSuccess)
        val candidates = result.getOrThrow()
        assertEquals(1, candidates.size)
        assertEquals("Daft Punk", candidates.first().artist)
        assertEquals("Discovery", candidates.first().title)
        assertEquals(LookupSource.DISCOGS, candidates.first().source)
        assertEquals(123456L, candidates.first().discogsReleaseId)

        val req = server.takeRequest()
        assertEquals("Discogs token=my-secret-token", req.getHeader("Authorization"))
        assertEquals("CDStore/1.0.0 ( https://cdstore.app )", req.getHeader("User-Agent"))
    }

    @Test
    fun `getReleaseDetails parses multi-disc tracks and fetches condition-matched price suggestion`() = runTest {
        server.dispatcher = object : Dispatcher() {
            override fun dispatch(request: RecordedRequest): MockResponse {
                return when {
                    request.path?.startsWith("/releases/777") == true -> MockResponse().setBody(
                        """
                        {
                          "id": 777,
                          "title": "Alive 2007",
                          "year": 2007,
                          "country": "EU",
                          "artists": [{ "name": "Daft Punk (2)", "join": "" }],
                          "labels": [{ "name": "Virgin", "catno": "5099950927029" }],
                          "formats": [{ "name": "CD", "qty": "2" }],
                          "genres": ["Electronic"],
                          "styles": ["House", "Electro"],
                          "images": [{ "type": "primary", "uri": "https://img.discogs.com/alive.jpg" }],
                          "tracklist": [
                            { "position": "1-1", "type_": "track", "title": "Robot Rock / Oh Yeah", "duration": "6:28" },
                            { "position": "2-1", "type_": "track", "title": "Human After All / Together", "duration": "9:59" }
                          ],
                          "lowest_price": 12.50
                        }
                        """.trimIndent()
                    )
                    request.path?.startsWith("/marketplace/price_suggestions/777") == true -> MockResponse().setBody(
                        """
                        {
                          "Mint (M)": { "currency": "USD", "value": 34.00 },
                          "Near Mint (NM or M-)": { "currency": "USD", "value": 24.50 },
                          "Very Good Plus (VG+)": { "currency": "USD", "value": 18.75 }
                        }
                        """.trimIndent()
                    )
                    else -> MockResponse().setResponseCode(404)
                }
            }
        }

        val client = DiscogsClient(
            httpClient = OkHttpClient(),
            baseUrl = server.url("/").toString()
        )

        val result = client.getReleaseDetails(
            discogsReleaseId = 777L,
            token = "tok",
            condition = CdCondition.NEAR_MINT
        )
        assertTrue(result.isSuccess)
        val details = result.getOrThrow()
        assertEquals("Daft Punk", details.artist)
        assertEquals("2×CD", details.format)
        assertEquals(2, details.discCount)
        assertEquals(24.50, details.estimatedValue!!, 0.001)
        assertEquals(2, details.tracks.size)
        assertEquals(2, details.tracks[1].discNumber)
        assertEquals(599_000L, details.tracks[1].durationMs)
    }
}
