// Copyright 2026 Paul Shaw
// SPDX-License-Identifier: Apache-2.0

package com.cdstore.app.data.media

import java.io.File
import java.io.InputStream

enum class MediaCategory(val folderName: String) {
    PHOTO("photos"),
    COVER("covers")
}

interface MediaStorage {
    fun resolveFile(category: MediaCategory, fileName: String): File
    fun exists(category: MediaCategory, fileName: String): Boolean
    fun listFileNames(category: MediaCategory): Set<String>
    fun readBytes(category: MediaCategory, fileName: String): ByteArray?
    fun writeBytes(category: MediaCategory, fileName: String, bytes: ByteArray): String
    fun writeStream(category: MediaCategory, fileName: String, input: InputStream): String
    fun delete(category: MediaCategory, fileName: String)
}

open class FileMediaStorage(
    private val mediaRootDir: File
) : MediaStorage {

    private val photosDir = File(mediaRootDir, MediaCategory.PHOTO.folderName)
    private val coversDir = File(mediaRootDir, MediaCategory.COVER.folderName)

    protected fun categoryDir(category: MediaCategory): File = when (category) {
        MediaCategory.PHOTO -> photosDir
        MediaCategory.COVER -> coversDir
    }

    protected fun ensureCategoryDir(category: MediaCategory): File {
        val dir = categoryDir(category)
        if (!dir.exists()) {
            dir.mkdirs()
        }
        return dir
    }

    private fun safeChildFile(dir: File, fileName: String): File {
        val safeName = sanitizeFileName(fileName)
        val target = File(dir, safeName)
        val canonicalDir = dir.canonicalFile
        val canonicalTarget = target.canonicalFile
        if (canonicalTarget.parentFile != canonicalDir) {
            throw SecurityException("Invalid media file path: $fileName")
        }
        return target
    }

    override fun resolveFile(category: MediaCategory, fileName: String): File {
        return safeChildFile(categoryDir(category), fileName)
    }

    override fun exists(category: MediaCategory, fileName: String): Boolean {
        if (fileName.isBlank()) return false
        val file = resolveFile(category, fileName)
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
        val target = safeChildFile(ensureCategoryDir(category), safeName)
        target.writeBytes(bytes)
        return safeName
    }

    override fun writeStream(category: MediaCategory, fileName: String, input: InputStream): String {
        val safeName = sanitizeFileName(fileName)
        val target = safeChildFile(ensureCategoryDir(category), safeName)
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
