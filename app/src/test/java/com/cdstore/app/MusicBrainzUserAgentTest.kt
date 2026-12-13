// Copyright 2026 Paul Shaw
// SPDX-License-Identifier: Apache-2.0

package com.cdstore.app

import com.cdstore.app.data.remote.MusicBrainzClient
import com.cdstore.app.data.remote.MusicBrainzUserAgent
import kotlinx.coroutines.test.runTest
import okhttp3.Request
import okhttp3.mockwebserver.MockResponse
import okhttp3.mockwebserver.MockWebServer
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test

class MusicBrainzUserAgentTest {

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
    fun `default user agent matches MusicBrainz specification`() {
        assertEquals(
            "CDStore/${BuildConfig.VERSION_NAME} ( ${BuildConfig.MUSICBRAINZ_CONTACT} )",
            MusicBrainzUserAgent.format()
        )
    }

    @Test
    fun `format supports custom email, URL, and sanitizes whitespace or blank input`() {
        assertEquals(
            "CDStore/2.1.0 ( https://example.com )",
            MusicBrainzUserAgent.format(version = "2.1.0", contact = "  https://example.com \n")
        )
        assertEquals(
            "CDStore/1.0.0 ( ${MusicBrainzUserAgent.FALLBACK_CONTACT} )",
            MusicBrainzUserAgent.format(version = "1.0.0", contact = "   ")
        )
    }

    @Test
    fun `shared OkHttpClient and MusicBrainzClient send compliant User-Agent on all requests`() = runTest {
        val expectedUa = MusicBrainzUserAgent.format()
        val okHttp = MusicBrainzClient.defaultOkHttpClient(userAgentProvider = { expectedUa })

        // 1. Direct request via shared client (e.g., Coil Cover Art Archive fetch)
        server.enqueue(MockResponse().setResponseCode(200).setBody("ok"))
        okHttp.newCall(Request.Builder().url(server.url("/cover/front-500")).get().build()).execute().use {
            assertTrue(it.isSuccessful)
        }
        assertEquals(expectedUa, server.takeRequest().getHeader("User-Agent"))

        // 2. MusicBrainz barcode search request
        server.enqueue(MockResponse().setResponseCode(200).setBody("""{"count":0,"releases":[]}"""))
        val client = MusicBrainzClient(
            httpClient = okHttp,
            baseUrl = server.url("/ws/2/").toString(),
            minRequestIntervalMs = 0L,
            userAgentProvider = { expectedUa },
            verifyCoverArtFallback = false
        )
        val searchResult = client.searchByBarcode("074643811220")
        assertTrue(searchResult.isSuccess)
        assertEquals(expectedUa, server.takeRequest().getHeader("User-Agent"))
    }

    @Test
    fun `userAgentHostFilter prevents leaking contact User-Agent to untrusted hosts`() = runTest {
        val secretUa = "CDStore/1.0.0 ( private@example.com )"
        val okHttp = MusicBrainzClient.defaultOkHttpClient(
            userAgentProvider = { secretUa },
            userAgentHostFilter = { host -> host == "musicbrainz.org" }
        )

        server.enqueue(MockResponse().setResponseCode(200).setBody("ok"))
        okHttp.newCall(Request.Builder().url(server.url("/image.jpg")).get().build()).execute().use {
            assertTrue(it.isSuccessful)
        }
        val sentUa = server.takeRequest().getHeader("User-Agent").orEmpty()
        assertTrue("Contact email should not be sent to non-allowlisted host", !sentUa.contains("private@example.com"))
    }
}
