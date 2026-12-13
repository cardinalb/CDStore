// Copyright 2026 Paul Shaw
// SPDX-License-Identifier: Apache-2.0

package com.cdstore.app

import com.cdstore.app.data.backup.CollectionBackupManager
import com.cdstore.app.data.backup.GoogleDriveSyncClient
import com.cdstore.app.data.local.CdEntity
import com.cdstore.app.data.local.CdPhotoEntity
import com.cdstore.app.data.local.CdWithTracks
import com.cdstore.app.data.local.TrackEntity
import com.cdstore.app.data.media.FileMediaStorage
import com.cdstore.app.data.media.MediaCategory
import kotlinx.coroutines.test.runTest
import okhttp3.OkHttpClient
import okhttp3.mockwebserver.Dispatcher
import okhttp3.mockwebserver.MockResponse
import okhttp3.mockwebserver.MockWebServer
import okhttp3.mockwebserver.RecordedRequest
import okio.Buffer
import org.junit.After
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import java.util.Collections

class GoogleDriveSyncClientTest {

    @get:Rule
    val tempFolder = TemporaryFolder()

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
    fun `uploadBackup creates folders, skips existing images, and uploads new images and data`() = runTest {
        val media = FileMediaStorage(tempFolder.newFolder("upload_media"))
        media.writeBytes(MediaCategory.COVER, "cover_existing.jpg", byteArrayOf(1, 2, 3))
        media.writeBytes(MediaCategory.PHOTO, "photo_new.jpg", byteArrayOf(4, 5, 6, 7))

        val item = CdWithTracks(
            cd = CdEntity(
                id = 1L,
                title = "Discovery",
                artist = "Daft Punk",
                localCoverFileName = "cover_existing.jpg"
            ),
            tracks = listOf(TrackEntity(cdId = 1L, trackNumber = 1, title = "One More Time")),
            photos = listOf(CdPhotoEntity(cdId = 1L, fileName = "photo_new.jpg", caption = "Booklet"))
        )

        val uploadedPaths = Collections.synchronizedList(mutableListOf<Pair<String, String>>())
        val authHeaders = Collections.synchronizedList(mutableListOf<String?>())

        server.dispatcher = object : Dispatcher() {
            override fun dispatch(request: RecordedRequest): MockResponse {
                authHeaders.add(request.getHeader("Authorization"))
                val path = request.path.orEmpty()
                val q = request.requestUrl?.queryParameter("q").orEmpty()
                return when {
                    request.method == "GET" && q.contains("name = 'CDStore Backup'") ->
                        MockResponse().setBody("""{"files":[{"id":"folder_root","name":"CDStore Backup"}]}""")
                    request.method == "GET" && q.contains("name = 'images'") ->
                        MockResponse().setBody("""{"files":[{"id":"folder_images","name":"images"}]}""")
                    request.method == "GET" && q.contains("name = 'covers'") ->
                        MockResponse().setBody("""{"files":[{"id":"folder_covers","name":"covers"}]}""")
                    request.method == "GET" && q.contains("name = 'photos'") ->
                        MockResponse().setBody("""{"files":[]}""")
                    request.method == "POST" && path.startsWith("/drive/v3/files") ->
                        MockResponse().setBody("""{"id":"folder_photos","name":"photos"}""")
                    request.method == "GET" && q.contains("'folder_root' in parents") ->
                        MockResponse().setBody("""{"files":[{"id":"existing_json_id","name":"cdstore-backup.json"}]}""")
                    request.method == "GET" && q.contains("'folder_covers' in parents") ->
                        MockResponse().setBody("""{"files":[{"id":"drive_cover_1","name":"cover_existing.jpg"}]}""")
                    request.method == "GET" && q.contains("'folder_photos' in parents") ->
                        MockResponse().setBody("""{"files":[]}""")
                    path.startsWith("/upload/drive/v3/files") -> {
                        uploadedPaths.add(request.method.orEmpty() to path)
                        MockResponse().setBody("""{"id":"uploaded_id","name":"file"}""")
                    }
                    else -> MockResponse().setResponseCode(404)
                }
            }
        }

        val client = GoogleDriveSyncClient(
            httpClient = OkHttpClient(),
            apiBaseUrl = server.url("/drive/v3/").toString(),
            uploadBaseUrl = server.url("/upload/drive/v3/").toString()
        )

        val summary = client.uploadBackup("test-token-123", listOf(item), media)

        assertEquals(1, summary.cdCount)
        assertEquals(1, summary.uploadedImagesCount)
        assertEquals(1, summary.skippedExistingImagesCount)
        assertTrue(authHeaders.all { it == "Bearer test-token-123" })
        // Expect: POST photo_new.jpg, PATCH existing cdstore-backup.json, POST cdstore-collection.csv
        assertEquals(3, uploadedPaths.size)
        assertTrue(uploadedPaths.any { it.first == "PATCH" && it.second.contains("existing_json_id") })
    }

    @Test
    fun `downloadBackup restores collection JSON, cover art, and photos from Google Drive`() = runTest {
        val coverBytes = byteArrayOf(11, 22, 33)
        val photoBytes = byteArrayOf(44, 55, 66, 77)
        val backupJson = CollectionBackupManager.exportToJson(
            listOf(
                CdWithTracks(
                    cd = CdEntity(
                        id = 1L,
                        title = "Random Access Memories",
                        artist = "Daft Punk",
                        localCoverFileName = "cover_ram.jpg"
                    ),
                    tracks = listOf(TrackEntity(cdId = 1L, trackNumber = 1, title = "Give Life Back to Music")),
                    photos = listOf(CdPhotoEntity(cdId = 1L, fileName = "photo_ram_shot.jpg", caption = "Screenshot"))
                )
            )
        )

        server.dispatcher = object : Dispatcher() {
            override fun dispatch(request: RecordedRequest): MockResponse {
                val path = request.path.orEmpty()
                return when {
                    path.contains("CDStore") ->
                        MockResponse().setBody("""{"files":[{"id":"f_root","name":"CDStore Backup"}]}""")
                    path.contains("f_root") && path.contains("images") ->
                        MockResponse().setBody("""{"files":[{"id":"f_imgs","name":"images"}]}""")
                    path.contains("f_imgs") && path.contains("covers") ->
                        MockResponse().setBody("""{"files":[{"id":"f_cov","name":"covers"}]}""")
                    path.contains("f_imgs") && path.contains("photos") ->
                        MockResponse().setBody("""{"files":[{"id":"f_pho","name":"photos"}]}""")
                    path.contains("f_root") ->
                        MockResponse().setBody("""{"files":[{"id":"id_json","name":"cdstore-backup.json"}]}""")
                    path.contains("f_cov") ->
                        MockResponse().setBody("""{"files":[{"id":"id_cover","name":"cover_ram.jpg"}]}""")
                    path.contains("f_pho") ->
                        MockResponse().setBody("""{"files":[{"id":"id_photo","name":"photo_ram_shot.jpg"}]}""")
                    path.startsWith("/drive/v3/files/id_json") ->
                        MockResponse().setBody(backupJson)
                    path.startsWith("/drive/v3/files/id_cover") ->
                        MockResponse().setBody(Buffer().write(coverBytes))
                    path.startsWith("/drive/v3/files/id_photo") ->
                        MockResponse().setBody(Buffer().write(photoBytes))
                    else -> MockResponse().setResponseCode(404)
                }
            }
        }

        val media = FileMediaStorage(tempFolder.newFolder("restore_media"))
        val client = GoogleDriveSyncClient(
            httpClient = OkHttpClient(),
            apiBaseUrl = server.url("/drive/v3/").toString(),
            uploadBaseUrl = server.url("/upload/drive/v3/").toString()
        )

        val result = client.downloadBackup("token-abc", media)
        assertEquals(2, result.downloadedImagesCount)
        assertEquals(1, result.parsedBackup.items.size)
        assertEquals("Random Access Memories", result.parsedBackup.items.first().cd.title)
        assertArrayEquals(coverBytes, media.readBytes(MediaCategory.COVER, "cover_ram.jpg"))
        assertArrayEquals(photoBytes, media.readBytes(MediaCategory.PHOTO, "photo_ram_shot.jpg"))
    }
}
