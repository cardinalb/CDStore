// Copyright 2026 Paul Shaw
// SPDX-License-Identifier: Apache-2.0

package com.cdstore.app.data.media

import java.io.File
import java.io.InputStream

/**
 * Subdirectories under the app's media root separating album covers from user-attached photos.
 *
 * @property folderName Relative directory name beneath `filesDir/cd_media/`.
 */
enum class MediaCategory(val folderName: String) {
    PHOTO("photos"),
    COVER("covers")
}

/**
 * Abstraction for reading, writing, enumerating, and deleting local media files scoped by
 * [MediaCategory]. Implemented by [FileMediaStorage] (and extended by [CdMediaStore]) so backup,
 * restore, and orphan-cleanup logic can also be exercised with unit-test directories.
 */
interface MediaStorage {
    /**
     * Resolves a validated child [File] inside the directory for [category] with canonical symlink
     * verification (suitable for background I/O operations).
     */
    fun resolveFile(category: MediaCategory, fileName: String): File

    /**
     * Lightweight, syscall-free path resolution for UI display (e.g., passing a [File] to Coil on
     * the Main thread). Sanitizes [fileName] to a single basename so it cannot escape [category]
     * without invoking blocking `realpath()`/`canonicalFile` disk syscalls during scrolling.
     */
    fun resolveDisplayFile(category: MediaCategory, fileName: String): File =
        resolveFile(category, fileName)

    /**
     * Optional directory on the same filesystem as live media storage where multi-file restores
     * (such as ZIP imports) can stage extracted files before committing them via [moveFileInto].
     */
    fun stagingBaseDir(): File? = null

    /**
     * Moves [sourceFile] into [category] under a sanitized [fileName], preferring an O(1) atomic
     * rename when both paths live on the same filesystem and falling back to streaming copy.
     */
    fun moveFileInto(category: MediaCategory, fileName: String, sourceFile: File): String {
        return sourceFile.inputStream().buffered().use { input ->
            writeStream(category, fileName, input)
        }
    }

    /** Returns `true` if [fileName] exists in [category] as a non-empty regular file. */
    fun exists(category: MediaCategory, fileName: String): Boolean

    /** Returns the set of filenames currently stored in [category] (used for orphan cleanup). */
    fun listFileNames(category: MediaCategory): Set<String>

    /** Reads all bytes of [fileName] in [category], or `null` if blank or missing. */
    fun readBytes(category: MediaCategory, fileName: String): ByteArray?

    /** Writes [bytes] under a sanitized filename in [category] and returns the stored filename. */
    fun writeBytes(category: MediaCategory, fileName: String, bytes: ByteArray): String

    /** Streams [input] into a sanitized file in [category] and returns the stored filename. */
    fun writeStream(category: MediaCategory, fileName: String, input: InputStream): String

    /** Deletes [fileName] from [category] if present; silently ignores blank or missing names. */
    fun delete(category: MediaCategory, fileName: String)
}

/**
 * File-backed [MediaStorage] storing images under `<mediaRootDir>/photos` and
 * `<mediaRootDir>/covers` with strict filename sanitization and path-canonicalization guards.
 *
 * Every path operation passes through [sanitizeFileName] and [safeChildFile] so untrusted
 * filenames (for example, from restored ZIP backups or imported metadata) cannot escape the
 * category directory via `..`, path separators, or symlinks.
 */
open class FileMediaStorage(
    private val mediaRootDir: File
) : MediaStorage {

    private val photosDir = File(mediaRootDir, MediaCategory.PHOTO.folderName)
    private val coversDir = File(mediaRootDir, MediaCategory.COVER.folderName)

    // Cache canonical directory paths lazily so safeChildFile avoids re-canonicalizing the parent
    // directory on every I/O call.
    private val canonicalPhotosDir: File by lazy { photosDir.canonicalFile }
    private val canonicalCoversDir: File by lazy { coversDir.canonicalFile }

    /** Returns the directory corresponding to [category] without creating it on disk. */
    protected fun categoryDir(category: MediaCategory): File = when (category) {
        MediaCategory.PHOTO -> photosDir
        MediaCategory.COVER -> coversDir
    }

    private fun canonicalCategoryDir(category: MediaCategory): File = when (category) {
        MediaCategory.PHOTO -> canonicalPhotosDir
        MediaCategory.COVER -> canonicalCoversDir
    }

    /** Returns the directory for [category], creating parent directories if needed. */
    protected fun ensureCategoryDir(category: MediaCategory): File {
        val dir = categoryDir(category)
        if (!dir.exists()) {
            dir.mkdirs()
        }
        return dir
    }

    /**
     * Resolves a direct child of [dir] after sanitizing [fileName] and verifying via
     * [File.getCanonicalFile] that the resolved target cannot escape [canonicalDir].
     *
     * @throws SecurityException if canonical path resolution escapes [canonicalDir].
     */
    private fun safeChildFile(dir: File, canonicalDir: File, fileName: String): File {
        val safeName = sanitizeFileName(fileName)
        val target = File(dir, safeName)
        // Verify canonical parent equality to block path traversal and symlink escapes.
        val canonicalTarget = target.canonicalFile
        if (canonicalTarget.parentFile != canonicalDir) {
            throw SecurityException("Invalid media file path: $fileName")
        }
        return target
    }

    override fun resolveFile(category: MediaCategory, fileName: String): File {
        return safeChildFile(categoryDir(category), canonicalCategoryDir(category), fileName)
    }

    override fun resolveDisplayFile(category: MediaCategory, fileName: String): File {
        val dir = categoryDir(category)
        val safeName = sanitizeFileName(fileName)
        val target = File(dir, safeName)
        // Lexical containment check requires zero filesystem syscalls while preserving path-traversal safety.
        val normalizedParent = target.toPath().normalize().parent
        val normalizedDir = dir.toPath().normalize()
        if (normalizedParent != normalizedDir) {
            throw SecurityException("Invalid media file path: $fileName")
        }
        return target
    }

    override fun stagingBaseDir(): File {
        if (!mediaRootDir.exists()) {
            mediaRootDir.mkdirs()
        }
        return mediaRootDir
    }

    override fun moveFileInto(category: MediaCategory, fileName: String, sourceFile: File): String {
        val safeName = sanitizeFileName(fileName)
        val dir = ensureCategoryDir(category)
        val target = safeChildFile(dir, canonicalCategoryDir(category), safeName)
        if (target.exists()) {
            target.delete()
        }
        // Fast path: O(1) atomic rename when staging and live storage share the same filesystem.
        if (sourceFile.renameTo(target)) {
            return safeName
        }
        return sourceFile.inputStream().buffered().use { input ->
            target.outputStream().buffered().use { out ->
                input.copyTo(out)
            }
            safeName
        }
    }

    override fun exists(category: MediaCategory, fileName: String): Boolean {
        if (fileName.isBlank()) return false
        val file = resolveFile(category, fileName)
        // Treat zero-byte files (e.g., interrupted writes) as absent so callers can re-download.
        return file.exists() && file.isFile && file.length() > 0L
    }

    override fun listFileNames(category: MediaCategory): Set<String> {
        val dir = categoryDir(category)
        val names = dir.list() ?: return emptySet()
        return names.toHashSet()
    }

    override fun readBytes(category: MediaCategory, fileName: String): ByteArray? {
        if (fileName.isBlank()) return null
        val file = resolveFile(category, fileName)
        return if (file.exists() && file.isFile) file.readBytes() else null
    }

    override fun writeBytes(category: MediaCategory, fileName: String, bytes: ByteArray): String {
        val safeName = sanitizeFileName(fileName)
        val target = safeChildFile(ensureCategoryDir(category), canonicalCategoryDir(category), safeName)
        target.writeBytes(bytes)
        return safeName
    }

    override fun writeStream(category: MediaCategory, fileName: String, input: InputStream): String {
        val safeName = sanitizeFileName(fileName)
        val target = safeChildFile(ensureCategoryDir(category), canonicalCategoryDir(category), safeName)
        target.outputStream().buffered().use { out ->
            input.copyTo(out)
        }
        return safeName
    }

    override fun delete(category: MediaCategory, fileName: String) {
        if (fileName.isBlank()) return
        val file = resolveFile(category, fileName)
        if (file.exists()) {
            file.delete()
        }
    }

    companion object {
        private val INVALID_FILENAME_REGEX = Regex("[^a-zA-Z0-9._-]")

        /**
         * Strips any POSIX/Windows path segments, replaces disallowed characters with `_`, and
         * substitutes a timestamped `.jpg` fallback if the result is blank or dot-only (`.` / `..`).
         */
        fun sanitizeFileName(raw: String): String {
            val base = raw.substringAfterLast('/').substringAfterLast('\\').trim()
            val cleaned = base.replace(INVALID_FILENAME_REGEX, "_")
            if (cleaned.isBlank() || cleaned == "." || cleaned == ".." || cleaned.all { it == '.' }) {
                return "img_${System.currentTimeMillis()}.jpg"
            }
            return cleaned
        }
    }
}
