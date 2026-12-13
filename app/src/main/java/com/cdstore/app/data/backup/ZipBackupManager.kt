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

/** Summary counters returned after writing a full backup ZIP via [ZipBackupManager.writeZipBackup]. */
data class ZipExportSummary(
    val cdCount: Int,
    val coversBundledCount: Int,
    val photosBundledCount: Int
)

/** Result of reading and staging a full backup ZIP via [ZipBackupManager.readZipBackup]. */
data class ZipReadResult(
    val parsedBackup: ParsedBackupResult,
    val restoredImagesCount: Int
)

/**
 * Reads and writes self-contained CDStore backup ZIP archives bundling collection metadata and
 * local media files:
 * ```
 * cdstore-backup.json       (DEFLATED — primary structured backup)
 * cdstore-collection.csv    (DEFLATED — spreadsheet-friendly mirror & fallback)
 * images/covers/<fileName>  (STORED — already-compressed JPEGs)
 * images/photos/<fileName>  (STORED — already-compressed JPEGs)
 * ```
 *
 * Security & atomicity defenses enforced on import ([readZipBackup]):
 * - **Path traversal (Zip Slip)**: Only flat single-segment filenames under `images/covers/` and
 *   `images/photos/` are accepted ([isSafeSingleFileName]) and sanitized via [FileMediaStorage.sanitizeFileName].
 * - **Zip-bomb / DoS protection**: Enforces hard limits on entry count ([MAX_ZIP_ENTRIES]),
 *   metadata entry size ([MAX_METADATA_BYTES]), per-image size ([MAX_IMAGE_ENTRY_BYTES]), and
 *   cumulative uncompressed bytes ([MAX_TOTAL_UNCOMPRESSED_BYTES]) during streaming decompression,
 *   never trusting untrusted ZIP header `size` fields.
 * - **Two-phase staged restore**: Images are extracted to a temporary directory first and only
 *   copied into live [MediaStorage] after metadata parses cleanly, skipping unreferenced or
 *   already-present files, with guaranteed temp cleanup in `finally`.
 */
object ZipBackupManager {

    const val BACKUP_JSON_ENTRY = "cdstore-backup.json"
    const val BACKUP_CSV_ENTRY = "cdstore-collection.csv"
    const val COVERS_PREFIX = "images/covers/"
    const val PHOTOS_PREFIX = "images/photos/"

    // Hard ceilings against malicious/corrupt archives (zip bombs & runaway entry counts).
    private const val MAX_ZIP_ENTRIES = 10_000
    private const val MAX_METADATA_BYTES = 25L * 1024L * 1024L
    private const val MAX_IMAGE_ENTRY_BYTES = 15L * 1024L * 1024L
    private const val MAX_TOTAL_UNCOMPRESSED_BYTES = 512L * 1024L * 1024L

    // --- Export ---

    /**
     * Writes a complete backup archive containing both JSON and CSV metadata (DEFLATED) plus every
     * unique referenced cover and photo found in [mediaStorage] (STORED uncompressed).
     */
    fun writeZipBackup(
        items: List<CdWithTracks>,
        mediaStorage: MediaStorage,
        outputStream: OutputStream,
        playHistoryByCdId: Map<Long, List<PlayHistoryEntity>> = emptyMap(),
        portfolioSnapshots: List<PortfolioSnapshotEntity> = emptyList()
    ): ZipExportSummary {
        var coversBundled = 0
        var photosBundled = 0
        val writtenEntries = HashSet<String>()
        val crc = CRC32()
        val copyBuffer = ByteArray(STREAM_BUFFER_SIZE)

        ZipOutputStream(outputStream.buffered()).use { zip ->
            // Write JSON first, then generate CSV so both full serialized strings are not held in RAM at once.
            run {
                val jsonBytes = CollectionBackupManager.exportToJson(
                    items = items,
                    playHistoryByCdId = playHistoryByCdId,
                    portfolioSnapshots = portfolioSnapshots
                ).toByteArray(Charsets.UTF_8)
                writeDeflatedBytesEntry(zip, BACKUP_JSON_ENTRY, jsonBytes, writtenEntries)
            }
            run {
                val csvBytes = CollectionBackupManager.exportToCsv(items).toByteArray(Charsets.UTF_8)
                writeDeflatedBytesEntry(zip, BACKUP_CSV_ENTRY, csvBytes, writtenEntries)
            }

            for (item in items) {
                val coverFile = item.cd.localCoverFileName
                if (!coverFile.isNullOrBlank()) {
                    val safeName = FileMediaStorage.sanitizeFileName(coverFile)
                    val entryPath = "$COVERS_PREFIX$safeName"
                    if (entryPath !in writtenEntries &&
                        writeStoredMediaEntry(zip, entryPath, mediaStorage, MediaCategory.COVER, safeName, writtenEntries, crc, copyBuffer)
                    ) {
                        coversBundled++
                    }
                }

                for (photo in item.photos) {
                    val safeName = FileMediaStorage.sanitizeFileName(photo.fileName)
                    val entryPath = "$PHOTOS_PREFIX$safeName"
                    if (entryPath !in writtenEntries &&
                        writeStoredMediaEntry(zip, entryPath, mediaStorage, MediaCategory.PHOTO, safeName, writtenEntries, crc, copyBuffer)
                    ) {
                        photosBundled++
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

    // --- Import & Staged Extraction ---

    /**
     * Extracts and validates a backup ZIP from [inputStream] using the default production size and
     * entry-count limits, committing missing referenced images into [mediaStorage].
     *
     * @throws IllegalArgumentException if the archive violates size/entry limits or lacks both
     *   [BACKUP_JSON_ENTRY] and [BACKUP_CSV_ENTRY].
     */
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

    /** Internal overload accepting explicit zip-bomb thresholds for deterministic unit testing. */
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

        // Stage extracted images in an isolated temp directory (preferring the same filesystem as
        // mediaStorage so committing files can use an O(1) atomic rename instead of copying twice).
        val stagingBase = mediaStorage.stagingBaseDir()
        val stagingRoot: File = if (stagingBase != null && stagingBase.isDirectory) {
            Files.createTempDirectory(stagingBase.toPath(), ".cdstore_zip_stage_").toFile()
        } else {
            Files.createTempDirectory("cdstore_zip_stage_").toFile()
        }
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
                                // JSON is lossless; discard any CSV already read earlier in the archive.
                                csvText = null
                            }
                            // Only buffer CSV as a fallback when JSON hasn't been seen yet.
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
            // Commit only images referenced by the parsed metadata (or all staged images when restoring
            // from a CSV-only fallback that does not carry localCoverFileName / photo records).
            for ((safeName, stagedFile) in stagedCovers) {
                if (referencedCovers.isEmpty() || safeName in referencedCovers) {
                    if (!mediaStorage.exists(MediaCategory.COVER, safeName)) {
                        mediaStorage.moveFileInto(MediaCategory.COVER, safeName, stagedFile)
                        restoredImages++
                    }
                }
            }
            for ((safeName, stagedFile) in stagedPhotos) {
                if (referencedPhotos.isEmpty() || safeName in referencedPhotos) {
                    if (!mediaStorage.exists(MediaCategory.PHOTO, safeName)) {
                        mediaStorage.moveFileInto(MediaCategory.PHOTO, safeName, stagedFile)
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

    // --- Path-Traversal & Bounded Streaming Guards ---

    /** Rejects empty names, directory separators, and `.`/`..` traversal segments inside ZIP entries. */
    private fun isSafeSingleFileName(fileName: String): Boolean {
        return fileName.isNotBlank() &&
            !fileName.contains('/') &&
            !fileName.contains('\\') &&
            fileName != "." &&
            fileName != ".."
    }

    /** Reads the current ZIP entry into a byte array, throwing if actual inflated bytes exceed [maxEntryBytes]. */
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

    /**
     * Streams the current ZIP entry directly to [target] without buffering the full image in RAM,
     * aborting and deleting [target] if actual inflated bytes exceed [maxBytes] or the entry is empty.
     */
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

    /**
     * [FilterInputStream] wrapper over a [ZipInputStream] that enforces a strict inflated byte cap
     * ([maxBytes]) and suppresses [close] so `use { ... }` blocks on individual entries do not
     * prematurely close the outer archive stream.
     */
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

    // --- ZIP Entry Writers ---

    /** Writes a text/metadata entry using standard DEFLATE compression, skipping duplicate paths. */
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

    private const val STREAM_BUFFER_SIZE = 16 * 1024

    /**
     * Streams a media image directly from disk into a `STORED` ZIP entry using a reusable buffer
     * (pass 1 computes CRC32 and exact length; pass 2 streams bytes to [zip]) so large photos never
     * allocate full-file byte arrays on the heap. Falls back to [MediaStorage.readBytes] for
     * non-file-backed test implementations.
     */
    private fun writeStoredMediaEntry(
        zip: ZipOutputStream,
        entryName: String,
        mediaStorage: MediaStorage,
        category: MediaCategory,
        safeName: String,
        written: MutableSet<String>,
        crc: CRC32,
        buffer: ByteArray
    ): Boolean {
        val file = try {
            mediaStorage.resolveFile(category, safeName)
        } catch (_: Exception) {
            null
        }
        if (file != null && file.exists() && file.isFile) {
            if (!written.add(entryName)) return false
            crc.reset()
            var totalSize = 0L
            file.inputStream().use { input ->
                while (true) {
                    val n = input.read(buffer)
                    if (n <= 0) break
                    crc.update(buffer, 0, n)
                    totalSize += n
                }
            }
            val entry = ZipEntry(entryName).apply {
                method = ZipEntry.STORED
                size = totalSize
                compressedSize = totalSize
                this.crc = crc.value
            }
            zip.putNextEntry(entry)
            file.inputStream().use { input ->
                var remaining = totalSize
                while (remaining > 0L) {
                    val toRead = minOf(buffer.size.toLong(), remaining).toInt()
                    val n = input.read(buffer, 0, toRead)
                    if (n <= 0) break
                    zip.write(buffer, 0, n)
                    remaining -= n
                }
            }
            zip.closeEntry()
            return true
        }
        val bytes = mediaStorage.readBytes(category, safeName) ?: return false
        writeStoredBytesEntry(zip, entryName, bytes, written, crc)
        return true
    }

    /**
     * Writes an already-compressed image entry with [ZipEntry.STORED] (no re-compression) to keep
     * ZIP export fast and avoid inflating JPEGs. `STORED` entries require precomputing exact `size`,
     * `compressedSize`, and `crc` before calling [ZipOutputStream.putNextEntry].
     */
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
