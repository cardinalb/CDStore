// Copyright 2026 Paul Shaw
// SPDX-License-Identifier: Apache-2.0

package com.cdstore.app

import com.cdstore.app.data.backup.ZipBackupManager
import com.cdstore.app.data.local.CdCondition
import com.cdstore.app.data.local.CdEntity
import com.cdstore.app.data.local.CdPhotoEntity
import com.cdstore.app.data.local.CdWithTracks
import com.cdstore.app.data.local.TrackEntity
import com.cdstore.app.data.media.FileMediaStorage
import com.cdstore.app.data.media.MediaCategory
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import java.io.ByteArrayInputStream
import java.io.ByteArrayOutputStream
import java.util.zip.ZipEntry
import java.util.zip.ZipInputStream

class ZipBackupManagerTest {

    @get:Rule
    val tempFolder = TemporaryFolder()

    @Test
    fun `writeZipBackup and readZipBackup preserve metadata, tracks, cover art, and photos`() {
        val sourceMedia = FileMediaStorage(tempFolder.newFolder("source_media"))
        val coverBytes = byteArrayOf(0xFF.toByte(), 0xD8.toByte(), 1, 2, 3, 4, 5)
        val photo1Bytes = byteArrayOf(10, 20, 30, 40, 50)
        val photo2Bytes = byteArrayOf(99, 98, 97, 96)

        sourceMedia.writeBytes(MediaCategory.COVER, "cover_album1.jpg", coverBytes)
        sourceMedia.writeBytes(MediaCategory.PHOTO, "photo_front.jpg", photo1Bytes)
        sourceMedia.writeBytes(MediaCategory.PHOTO, "photo_screenshot.jpg", photo2Bytes)

        val item = CdWithTracks(
            cd = CdEntity(
                id = 1L,
                barcode = "724384260927",
                normalizedBarcode = "724384260927",
                title = "Homework",
                artist = "Daft Punk",
                releaseYear = 1997,
                localCoverFileName = "cover_album1.jpg",
                condition = CdCondition.NEAR_MINT,
                rating = 5,
                location = "Studio Rack"
            ),
            tracks = listOf(
                TrackEntity(cdId = 1L, trackNumber = 1, title = "Daftendirekt", durationMs = 164_000L)
            ),
            photos = listOf(
                CdPhotoEntity(cdId = 1L, fileName = "photo_front.jpg", caption = "Case Front"),
                CdPhotoEntity(cdId = 1L, fileName = "photo_screenshot.jpg", caption = "Discogs Screenshot")
            )
        )

        val zipOut = ByteArrayOutputStream()
        val exportSummary = ZipBackupManager.writeZipBackup(listOf(item), sourceMedia, zipOut)
        assertEquals(1, exportSummary.cdCount)
        assertEquals(1, exportSummary.coversBundledCount)
        assertEquals(2, exportSummary.photosBundledCount)

        // Verify images are stored uncompressed (STORED) while text metadata is DEFLATED
        val entryMethods = mutableMapOf<String, Int>()
        ZipInputStream(ByteArrayInputStream(zipOut.toByteArray())).use { zis ->
            var entry = zis.nextEntry
            while (entry != null) {
                entryMethods[entry.name] = entry.method
                zis.closeEntry()
                entry = zis.nextEntry
            }
        }
        assertEquals(ZipEntry.DEFLATED, entryMethods[ZipBackupManager.BACKUP_JSON_ENTRY])
        assertEquals(ZipEntry.DEFLATED, entryMethods[ZipBackupManager.BACKUP_CSV_ENTRY])
        assertEquals(ZipEntry.STORED, entryMethods["${ZipBackupManager.COVERS_PREFIX}cover_album1.jpg"])
        assertEquals(ZipEntry.STORED, entryMethods["${ZipBackupManager.PHOTOS_PREFIX}photo_front.jpg"])

        val restoredMedia = FileMediaStorage(tempFolder.newFolder("restored_media"))
        val readResult = ZipBackupManager.readZipBackup(
            ByteArrayInputStream(zipOut.toByteArray()),
            restoredMedia
        )

        assertEquals(3, readResult.restoredImagesCount)
        assertEquals(1, readResult.parsedBackup.items.size)
        val restored = readResult.parsedBackup.items.first()
        assertEquals("Homework", restored.cd.title)
        assertEquals("cover_album1.jpg", restored.cd.localCoverFileName)
        assertEquals(2, restored.photos.size)
        assertEquals("Discogs Screenshot", restored.photos[1].caption)

        assertTrue(restoredMedia.exists(MediaCategory.COVER, "cover_album1.jpg"))
        assertArrayEquals(coverBytes, restoredMedia.readBytes(MediaCategory.COVER, "cover_album1.jpg"))
        assertArrayEquals(photo1Bytes, restoredMedia.readBytes(MediaCategory.PHOTO, "photo_front.jpg"))
        assertArrayEquals(photo2Bytes, restoredMedia.readBytes(MediaCategory.PHOTO, "photo_screenshot.jpg"))
    }
}
