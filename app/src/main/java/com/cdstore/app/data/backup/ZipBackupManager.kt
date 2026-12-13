// Copyright 2026 Paul Shaw
// SPDX-License-Identifier: Apache-2.0

package com.cdstore.app.data.backup

import com.cdstore.app.data.local.CdWithTracks
import com.cdstore.app.data.local.PlayHistoryEntity
import com.cdstore.app.data.local.PortfolioSnapshotEntity
import com.cdstore.app.data.media.FileMediaStorage
import com.cdstore.app.data.media.MediaCategory
import com.cdstore.app.data.media.MediaStorage
import java.io.ByteArrayOutputStream
import java.io.File
import java.io.FilterInputStream
import java.io.IOException
import java.io.InputStream
import java.io.OutputStream
import java.nio.file.Files
import java.util.zip.CRC32
import java.util.zip.ZipEntry
import java.util.zip.ZipInputStream
import java.util.zip.ZipOutputStream

data class ZipExportSummary(
    val cdCount: Int,
    val coversBundledCount: Int,
    val photosBundledCount: Int
)

data class ZipReadResult(
    val parsedBackup: ParsedBackupResult,
    val restoredImagesCount: Int
)

object ZipBackupManager {

    const val BACKUP_JSON_ENTRY = "cdstore-backup.json"
    const val BACKUP_CSV_ENTRY = "cdstore-collection.csv"
    const val COVERS_PREFIX = "images/covers/"
    const val PHOTOS_PREFIX = "images/photos/"

    private const val MAX_ZIP_ENTRIES = 10_000
    private const val MAX_METADATA_BYTES = 25L * 1024L * 1024L
    private const val MAX_IMAGE_ENTRY_BYTES = 15L * 1024L * 1024L
    private const val MAX_TOTAL_UNCOMPRESSED_BYTES = 512L * 1024L * 1024L

    fun writeZipBackup(
        items: List<CdWithTracks>,
        mediaStorage: MediaStorage,
        outputStream: OutputStream,
        playHistoryByCdId: Map<Long, List<PlayHistoryEntity>> = emptyMap(),
        portfolioSnapshots: List<PortfolioSnapshotEntity> = emptyList()
    ): ZipExportSummary {
        val jsonContent = CollectionBackupManager.exportToJson(
            items = items,
            playHistoryByCdId = playHistoryByCdId,
            portfolioSnapshots = portfolioSnapshots
        )
        val csvContent = CollectionBackupManager.exportToCsv(items)

        var coversBundled = 0
        var photosBundled = 0
        val writtenEntries = HashSet<String>()
        val crc = CRC32()

        ZipOutputStream(outputStream.buffered()).use { zip ->
            writeDeflatedBytesEntry(zip, BACKUP_JSON_ENTRY, jsonContent.toByteArray(Charsets.UTF_8), writtenEntries)
            writeDeflatedBytesEntry(zip, BACKUP_CSV_ENTRY, csvContent.toByteArray(Charsets.UTF_8), writtenEntries)

            for (item in items) {
                val coverFile = item.cd.localCoverFileName
                if (!coverFile.isNullOrBlank()) {
                    val safeName = FileMediaStorage.sanitizeFileName(coverFile)
                    val entryPath = "$COVERS_PREFIX$safeName"
                    if (entryPath !in writtenEntries) {
                        val bytes = mediaStorage.readBytes(MediaCategory.COVER, safeName)
                        if (bytes != null) {
                            writeStoredBytesEntry(zip, entryPath, bytes, writtenEntries, crc)
                            coversBundled++
                        }
                    }
                }

                for (photo in item.photos) {
                    val safeName = FileMediaStorage.sanitizeFileName(photo.fileName)
                    val entryPath = "$PHOTOS_PREFIX$safeName"
                    if (entryPath !in writtenEntries) {
                        val bytes = mediaStorage.readBytes(MediaCategory.PHOTO, safeName)
                        if (bytes != null) {
                            writeStoredBytesEntry(zip, entryPath, bytes, writtenEntries, crc)
                            photosBundled++
                        }
                    }
                }
            }
        }

        return ZipExportSummary(
            cdCount = items.size,
            coversBundledCount = coversBundled,
            photosBundledCount = photosBundled
        )
    }

    fun readZipBackup(
        inputStream: InputStream,
        mediaStorage: MediaStorage
    ): ZipReadResult = readZipBackup(
        inputStream = inputStream,
        mediaStorage = mediaStorage,
        maxEntries = MAX_ZIP_ENTRIES,
        maxMetadataBytes = MAX_METADATA_BYTES,
        maxImageEntryBytes = MAX_IMAGE_ENTRY_BYTES,
        maxTotalUncompressedBytes = MAX_TOTAL_UNCOMPRESSED_BYTES
    )

    internal fun readZipBackup(
        inputStream: InputStream,
        mediaStorage: MediaStorage,
        maxEntries: Int,
        maxMetadataBytes: Long,
        maxImageEntryBytes: Long,
        maxTotalUncompressedBytes: Long
    ): ZipReadResult {
        var jsonText: String? = null
        var csvText: String? = null
        var entryCount = 0
        var totalBytesExtracted = 0L

        // Stage extracted images in an isolated temp directory first so corrupt/invalid ZIPs
        // or unreferenced media never clobber or pollute live app storage.
        val stagingRoot: File = Files.createTempDirectory("cdstore_zip_stage_").toFile()
        val stagedCovers = LinkedHashMap<String, File>()
        val stagedPhotos = LinkedHashMap<String, File>()

        try {
            val coversStageDir = File(stagingRoot, "covers").apply { mkdirs() }
            val photosStageDir = File(stagingRoot, "photos").apply { mkdirs() }

            ZipInputStream(inputStream.buffered()).use { zip ->
                var entry = zip.nextEntry
                while (entry != null) {
                    entryCount++
                    if (entryCount > maxEntries) {
                        throw IllegalArgumentException("Backup ZIP contains too many entries (limit: $maxEntries)")
                    }
                    if (!entry.isDirectory) {
                        val name = entry.name.replace('\\', '/').trimStart('/')
                        val remainingTotal = maxTotalUncompressedBytes - totalBytesExtracted
                        when {
                            name == BACKUP_JSON_ENTRY || name.endsWith("/$BACKUP_JSON_ENTRY") -> {
                                val bytes = readEntryBytesBounded(
                                    zip = zip,
                                    maxEntryBytes = minOf(maxMetadataBytes, remainingTotal),
                                    label = BACKUP_JSON_ENTRY
                                )
                                totalBytesExtracted += bytes.size
                                jsonText = bytes.toString(Charsets.UTF_8)
                                csvText = null
                            }
                            (name == BACKUP_CSV_ENTRY || name.endsWith("/$BACKUP_CSV_ENTRY")) && jsonText == null -> {
                                val bytes = readEntryBytesBounded(
                                    zip = zip,
                                    maxEntryBytes = minOf(maxMetadataBytes, remainingTotal),
                                    label = BACKUP_CSV_ENTRY
                                )
                                totalBytesExtracted += bytes.size
                                csvText = bytes.toString(Charsets.UTF_8)
                            }
                            name.startsWith(COVERS_PREFIX) -> {
                                val fileName = name.removePrefix(COVERS_PREFIX)
                                if (isSafeSingleFileName(fileName)) {
                                    val safeName = FileMediaStorage.sanitizeFileName(fileName)
                                    val target = File(coversStageDir, safeName)
                                    val copied = streamEntryToFileBounded(
                                        zip = zip,
                                        target = target,
                                        maxBytes = minOf(maxImageEntryBytes, remainingTotal)
                                    )
                                    if (copied > 0L) {
                                        totalBytesExtracted += copied
                                        stagedCovers[safeName] = target
                                    }
                                }
                            }
                            name.startsWith(PHOTOS_PREFIX) -> {
                                val fileName = name.removePrefix(PHOTOS_PREFIX)
                                if (isSafeSingleFileName(fileName)) {
                                    val safeName = FileMediaStorage.sanitizeFileName(fileName)
                                    val target = File(photosStageDir, safeName)
                                    val copied = streamEntryToFileBounded(
                                        zip = zip,
                                        target = target,
                                        maxBytes = minOf(maxImageEntryBytes, remainingTotal)
                                    )
                                    if (copied > 0L) {
                                        totalBytesExtracted += copied
                                        stagedPhotos[safeName] = target
                                    }
                                }
                            }
                        }
                    }
                    zip.closeEntry()
                    entry = zip.nextEntry
                }
            }

            // Parse & validate metadata BEFORE committing staged images to live storage
            val parsed = when {
                jsonText != null -> CollectionBackupManager.parseJson(jsonText!!)
                csvText != null -> CollectionBackupManager.parseCsv(csvText!!)
                else -> throw IllegalArgumentException(
                    "Backup ZIP does not contain $BACKUP_JSON_ENTRY or $BACKUP_CSV_ENTRY"
                )
            }

            val referencedCovers = parsed.items.mapNotNull { item ->
                item.cd.localCoverFileName?.takeIf(String::isNotBlank)?.let { FileMediaStorage.sanitizeFileName(it) }
            }.toHashSet()
            val referencedPhotos = parsed.items.flatMap { item ->
                item.photos.map { FileMediaStorage.sanitizeFileName(it.fileName) }
            }.toHashSet()

            var restoredImages = 0
            for ((safeName, stagedFile) in stagedCovers) {
                if (referencedCovers.isEmpty() || safeName in referencedCovers) {
                    if (!mediaStorage.exists(MediaCategory.COVER, safeName)) {
                        stagedFile.inputStream().buffered().use { input ->
                            mediaStorage.writeStream(MediaCategory.COVER, safeName, input)
                        }
                        restoredImages++
                    }
                }
            }
            for ((safeName, stagedFile) in stagedPhotos) {
                if (referencedPhotos.isEmpty() || safeName in referencedPhotos) {
                    if (!mediaStorage.exists(MediaCategory.PHOTO, safeName)) {
                        stagedFile.inputStream().buffered().use { input ->
                            mediaStorage.writeStream(MediaCategory.PHOTO, safeName, input)
                        }
                        restoredImages++
                    }
                }
            }

            return ZipReadResult(
                parsedBackup = parsed,
                restoredImagesCount = restoredImages
            )
        } finally {
            stagingRoot.deleteRecursively()
        }
    }

    private fun isSafeSingleFileName(fileName: String): Boolean {
        return fileName.isNotBlank() &&
            !fileName.contains('/') &&
            !fileName.contains('\\') &&
            fileName != "." &&
            fileName != ".."
    }

    private fun readEntryBytesBounded(
        zip: ZipInputStream,
        maxEntryBytes: Long,
        label: String
    ): ByteArray {
        val out = ByteArrayOutputStream()
        val buffer = ByteArray(8192)
        var total = 0L
        while (true) {
            val n = zip.read(buffer)
            if (n < 0) break
            total += n
            if (total > maxEntryBytes) {
                throw IllegalArgumentException("Backup entry '$label' exceeds maximum allowed size")
            }
            out.write(buffer, 0, n)
        }
        return out.toByteArray()
    }

    private fun streamEntryToFileBounded(
        zip: ZipInputStream,
        target: File,
        maxBytes: Long
    ): Long {
        val bounded = BoundedNonClosingInputStream(zip, maxBytes)
        return try {
            target.outputStream().buffered().use { output ->
                bounded.copyTo(output, bufferSize = 8192)
            }
            if (bounded.bytesRead == 0L) {
                target.delete()
                0L
            } else {
                bounded.bytesRead
            }
        } catch (e: SizeLimitExceededException) {
            target.delete()
            throw IllegalArgumentException("Backup ZIP exceeds maximum allowed uncompressed size", e)
        }
    }

    private class SizeLimitExceededException : IOException("ZIP entry exceeded size limit")

    private class BoundedNonClosingInputStream(
        input: InputStream,
        private val maxBytes: Long
    ) : FilterInputStream(input) {
        var bytesRead: Long = 0L
            private set

        override fun read(): Int {
            val b = super.read()
            if (b != -1) {
                bytesRead++
                if (bytesRead > maxBytes) throw SizeLimitExceededException()
            }
            return b
        }

        override fun read(b: ByteArray, off: Int, len: Int): Int {
            val n = super.read(b, off, len)
            if (n > 0) {
                bytesRead += n
                if (bytesRead > maxBytes) throw SizeLimitExceededException()
            }
            return n
        }

        override fun close() {
            // Do not close the underlying ZipInputStream
        }
    }

    private fun writeDeflatedBytesEntry(
        zip: ZipOutputStream,
        entryName: String,
        bytes: ByteArray,
        written: MutableSet<String>
    ) {
        if (!written.add(entryName)) return
        zip.putNextEntry(ZipEntry(entryName))
        zip.write(bytes)
        zip.closeEntry()
    }

    private fun writeStoredBytesEntry(
        zip: ZipOutputStream,
        entryName: String,
        bytes: ByteArray,
        written: MutableSet<String>,
        crc: CRC32
    ) {
        if (!written.add(entryName)) return
        crc.reset()
        crc.update(bytes)
        val entry = ZipEntry(entryName).apply {
            method = ZipEntry.STORED
            size = bytes.size.toLong()
            compressedSize = bytes.size.toLong()
            this.crc = crc.value
        }
        zip.putNextEntry(entry)
        zip.write(bytes)
        zip.closeEntry()
    }
}
