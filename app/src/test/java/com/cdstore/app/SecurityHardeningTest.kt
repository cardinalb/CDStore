// Copyright 2026 Paul Shaw
// SPDX-License-Identifier: Apache-2.0

package com.cdstore.app

import com.cdstore.app.data.backup.CollectionBackupManager
import com.cdstore.app.data.backup.ZipBackupManager
import com.cdstore.app.data.local.CdEntity
import com.cdstore.app.data.local.CdWithTracks
import com.cdstore.app.data.media.FileMediaStorage
import com.cdstore.app.data.remote.MusicBrainzClient
import com.cdstore.app.util.ExternalLinks
import com.cdstore.app.util.UrlSafety
import kotlinx.coroutines.test.runTest
import okhttp3.mockwebserver.MockResponse
import okhttp3.mockwebserver.MockWebServer
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import java.io.ByteArrayInputStream
import java.io.ByteArrayOutputStream
import java.util.zip.ZipEntry
import java.util.zip.ZipOutputStream

class SecurityHardeningTest {

    @get:Rule
    val tempFolder = TemporaryFolder()

    @Test
    fun `UrlSafety accepts public HTTPS URLs and rejects cleartext, local files, credentials, and private hosts`() {
        assertEquals(
            "https://coverartarchive.org/release/abc/front-500",
            UrlSafety.sanitizeHttpsUrl("https://coverartarchive.org/release/abc/front-500")
        )
        assertNull(UrlSafety.sanitizeHttpsUrl("http://coverartarchive.org/release/abc/front-500"))
        assertNull(UrlSafety.sanitizeHttpsUrl("file:///data/data/com.cdstore.app/shared_prefs/cdstore_settings.xml"))
        assertNull(UrlSafety.sanitizeHttpsUrl("content://com.cdstore.app.fileprovider/exports/backup.zip"))
        assertNull(UrlSafety.sanitizeHttpsUrl("javascript:alert(1)"))
        assertNull(UrlSafety.sanitizeHttpsUrl("https://user:pass@example.com/cover.jpg"))
        assertNull(UrlSafety.sanitizeHttpsUrl("https://localhost/cover.jpg"))
        assertNull(UrlSafety.sanitizeHttpsUrl("https://127.0.0.1/cover.jpg"))
        assertNull(UrlSafety.sanitizeHttpsUrl("https://192.168.1.10/cover.jpg"))
        assertNull(UrlSafety.sanitizeHttpsUrl("https://10.0.0.1/cover.jpg"))
        assertNull(UrlSafety.sanitizeHttpsUrl("https://169.254.169.254/latest/meta-data/"))
        assertNull(UrlSafety.sanitizeHttpsUrl("https://[::1]/cover.jpg"))
    }

    @Test
    fun `UrlSafety restricts contact User-Agent strictly to known catalog hosts`() {
        assertTrue(UrlSafety.isAllowedUserAgentHost("musicbrainz.org"))
        assertTrue(UrlSafety.isAllowedUserAgentHost("coverartarchive.org"))
        assertTrue(UrlSafety.isAllowedUserAgentHost("ia800100.us.archive.org"))
        assertTrue(UrlSafety.isAllowedUserAgentHost("api.discogs.com"))

        assertFalse(UrlSafety.isAllowedUserAgentHost("example.com"))
        assertFalse(UrlSafety.isAllowedUserAgentHost("notmusicbrainz.org"))
        assertFalse(UrlSafety.isAllowedUserAgentHost("musicbrainz.org.evil.com"))
        assertFalse(UrlSafety.isAllowedUserAgentHost("www.googleapis.com"))
    }

    @Test
    fun `FileMediaStorage rejects dot filenames and prevents path traversal`() {
        val sanitizedDot = FileMediaStorage.sanitizeFileName(".")
        val sanitizedDotDot = FileMediaStorage.sanitizeFileName("..")
        val sanitizedMultiDot = FileMediaStorage.sanitizeFileName("...")
        assertNotEquals(".", sanitizedDot)
        assertNotEquals("..", sanitizedDotDot)
        assertNotEquals("...", sanitizedMultiDot)
        assertEquals("passwd", FileMediaStorage.sanitizeFileName("../../etc/passwd"))
    }

    @Test
    fun `ZipBackupManager enforces uncompressed size and entry count limits`() {
        val media = FileMediaStorage(tempFolder.newFolder("zip_limits"))
        val oversizedImage = ByteArray(1024) { 0x42 }
        val jsonPayload = """{"schemaVersion":3,"exportedAtEpochMs":1,"cds":[]}""".toByteArray(Charsets.UTF_8)

        val zipBytes = ByteArrayOutputStream().apply {
            ZipOutputStream(this).use { zip ->
                zip.putNextEntry(ZipEntry(ZipBackupManager.BACKUP_JSON_ENTRY))
                zip.write(jsonPayload)
                zip.closeEntry()

                zip.putNextEntry(ZipEntry("${ZipBackupManager.COVERS_PREFIX}big.jpg"))
                zip.write(oversizedImage)
                zip.closeEntry()
            }
        }.toByteArray()

        var threwSizeError = false
        try {
            ZipBackupManager.readZipBackup(
                inputStream = ByteArrayInputStream(zipBytes),
                mediaStorage = media,
                maxEntries = 100,
                maxMetadataBytes = 10_000L,
                maxImageEntryBytes = 256L,
                maxTotalUncompressedBytes = 10_000L
            )
        } catch (_: IllegalArgumentException) {
            threwSizeError = true
        }
        assertTrue("Expected oversized ZIP image entry to be rejected", threwSizeError)

        var threwEntryCountError = false
        try {
            ZipBackupManager.readZipBackup(
                inputStream = ByteArrayInputStream(zipBytes),
                mediaStorage = media,
                maxEntries = 1,
                maxMetadataBytes = 10_000L,
                maxImageEntryBytes = 10_000L,
                maxTotalUncompressedBytes = 10_000L
            )
        } catch (_: IllegalArgumentException) {
            threwEntryCountError = true
        }
        assertTrue("Expected excessive ZIP entry count to be rejected", threwEntryCountError)
    }

    @Test
    fun `CollectionBackupManager neutralizes CSV formula injection and strips non-HTTPS cover URLs`() {
        val maliciousCd = CdEntity(
            title = "=CMD|' /C calc'!A0",
            artist = "+1+1",
            notes = "@SUM(A1:A5)",
            location = "-2+3",
            coverArtUrl = "file:///etc/passwd"
        )
        val csv = CollectionBackupManager.exportToCsv(listOf(CdWithTracks(maliciousCd, emptyList())))
        assertTrue(csv.contains("'=CMD|' /C calc'!A0"))
        assertTrue(csv.contains("'+1+1"))
        assertTrue(csv.contains("'@SUM(A1:A5)"))
        assertTrue(csv.contains("'-2+3"))

        val json = """
            {
              "schemaVersion": 3,
              "exportedAtEpochMs": 1,
              "cds": [
                {
                  "title": "Test",
                  "artist": "Artist",
                  "coverArtUrl": "http://insecure.example.com/cover.jpg"
                },
                {
                  "title": "Test2",
                  "artist": "Artist2",
                  "coverArtUrl": "file:///data/local/secret"
                }
              ]
            }
        """.trimIndent()
        val parsed = CollectionBackupManager.parseJson(json)
        assertEquals(2, parsed.items.size)
        assertNull(parsed.items[0].cd.coverArtUrl)
        assertNull(parsed.items[1].cd.coverArtUrl)
    }

    @Test
    fun `ExternalLinks rejects malformed MusicBrainz release IDs`() {
        val cd = CdEntity(
            title = "Discovery",
            artist = "Daft Punk",
            musicBrainzReleaseId = "../evil?foo=bar#baz"
        )
        val mbUrl = ExternalLinks.buildLinksForCd(cd).first { it.label == "MusicBrainz" }.url
        assertTrue(mbUrl.startsWith("https://musicbrainz.org/search?query="))
    }

    @Test
    fun `MusicBrainzClient escapes backslashes and quotes in Lucene queries`() = runTest {
        val server = MockWebServer()
        server.start()
        try {
            server.enqueue(MockResponse().setBody("""{"count":0,"releases":[]}"""))
            val client = MusicBrainzClient(
                baseUrl = server.url("/ws/2/").toString(),
                minRequestIntervalMs = 0L,
                verifyCoverArtFallback = false
            )
            client.searchByTitleAndArtist(title = """Test\" OR artist:evil""", artist = "")
            val recorded = server.takeRequest()
            val query = recorded.requestUrl?.queryParameter("query").orEmpty()
            assertEquals("""release:"Test\\\" OR artist:evil"""", query)
        } finally {
            server.shutdown()
        }
    }
}
