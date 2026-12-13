// Copyright 2026 Paul Shaw
// SPDX-License-Identifier: Apache-2.0

package com.cdstore.app.data.media

import android.content.Context
import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.graphics.Matrix
import android.net.Uri
import androidx.core.content.FileProvider
import androidx.exifinterface.media.ExifInterface
import com.cdstore.app.BuildConfig
import com.cdstore.app.data.remote.executeCancellable
import com.cdstore.app.data.repository.MediaStoreGateway
import com.cdstore.app.util.UrlSafety
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import okhttp3.HttpUrl.Companion.toHttpUrlOrNull
import okhttp3.OkHttpClient
import okhttp3.Request
import java.io.ByteArrayOutputStream
import java.io.File
import java.io.InputStream
import java.util.UUID

/**
 * Manages app-private album covers, user-attached CD photos, temporary camera/export targets,
 * and disposable cache directories.
 *
 * Persistent media lives under `context.filesDir/cd_media/{covers,photos}` via [FileMediaStorage]
 * (with filename sanitization and canonical-path traversal checks). Ephemeral captures and share
 * exports live under `context.cacheDir/{camera,exports}` and are exposed to external apps via
 * [FileProvider].
 *
 * Image pipeline guarantees:
 * - Two-pass subsampled `BitmapFactory` decoding (`inJustDecodeBounds` -> power-of-2 `inSampleSize`)
 *   to avoid heap/OOM spikes on high-resolution camera and gallery images.
 * - Automatic EXIF orientation normalization (rotations and flips) plus explicit bitmap recycling.
 * - Strict SSRF/HTTPS validation on remote image downloads both before requests and after HTTP
 *   redirects, bounded download size (`10 MiB`), and passthrough storage for compact upright JPEGs.
 */
class CdMediaStore(
    private val context: Context,
    private val httpClient: OkHttpClient,
    private val userAgentProvider: () -> String
) : FileMediaStorage(File(context.filesDir, "cd_media")), MediaStoreGateway {

    /** Authority registered in `AndroidManifest.xml` for sharing temporary camera/export files. */
    val fileProviderAuthority: String
        get() = "${BuildConfig.APPLICATION_ID}.fileprovider"

    // --- Local Image Import & Copying ---

    /**
     * Imports a photo or screenshot from a gallery/picker/camera [uri], applies EXIF rotation,
     * downscales large images via streaming two-pass decode (avoiding full raw ByteArray heap
     * spikes), and saves as a JPEG in app-private storage.
     *
     * @return The stored sanitized filename within [category], or `null` if decoding fails.
     */
    override suspend fun importFromUri(
        uri: Uri,
        category: MediaCategory
    ): String? = withContext(Dispatchers.IO) {
        try {
            val resolver = context.contentResolver
            val maxDim = maxDimensionFor(category)
            val prefix = if (category == MediaCategory.COVER) "cover" else "photo"
            val fileName = "${prefix}_${UUID.randomUUID().toString().replace("-", "").take(16)}.jpg"

            // Pass 1: inspect pixel dimensions without allocating a full Bitmap in memory.
            val bounds = BitmapFactory.Options().apply { inJustDecodeBounds = true }
            resolver.openInputStream(uri)?.use { stream ->
                BitmapFactory.decodeStream(stream, null, bounds)
            } ?: return@withContext null

            if (bounds.outWidth <= 0 || bounds.outHeight <= 0) {
                return@withContext null
            }

            // Re-open the ContentResolver stream because InputStreams from providers are single-pass.
            val orientation = try {
                resolver.openInputStream(uri)?.use { exifStream ->
                    ExifInterface(exifStream).getAttributeInt(
                        ExifInterface.TAG_ORIENTATION,
                        ExifInterface.ORIENTATION_NORMAL
                    )
                } ?: ExifInterface.ORIENTATION_NORMAL
            } catch (_: Exception) {
                ExifInterface.ORIENTATION_NORMAL
            }

            // Target 2x maxDim for power-of-2 subsampling so scaleDownIfNeeded retains sharpness.
            val sampleSize = computeInSampleSize(bounds.outWidth, bounds.outHeight, maxDim * 2)
            val decoded = resolver.openInputStream(uri)?.use { decodeStream ->
                BitmapFactory.decodeStream(
                    decodeStream,
                    null,
                    BitmapFactory.Options().apply {
                        inSampleSize = sampleSize
                        // Output is an opaque JPEG; RGB_565 halves peak bitmap RAM on high-MP photos.
                        inPreferredConfig = Bitmap.Config.RGB_565
                    }
                )
            } ?: return@withContext null

            compressAndSaveBitmap(decoded, orientation, maxDim, category, fileName)
        } catch (_: Exception) {
            null
        }
    }

    /**
     * Copies an existing attached photo into the covers folder so it can be used as main cover art
     * independently of the original photo's lifecycle.
     */
    suspend fun copyPhotoAsCover(photoFileName: String): String? = withContext(Dispatchers.IO) {
        val sourceFile = resolveFile(MediaCategory.PHOTO, photoFileName)
        if (!sourceFile.exists() || !sourceFile.isFile) return@withContext null
        val fileName = "cover_${UUID.randomUUID().toString().replace("-", "").take(16)}.jpg"
        sourceFile.inputStream().buffered().use { input ->
            writeStream(MediaCategory.COVER, fileName, input)
        }
    }

    // --- Remote Image Downloads ---

    /**
     * Downloads a remote album cover URL (e.g., Cover Art Archive) into local storage
     * so it is available offline and included in Google Drive / ZIP backups.
     * Avoids redundant JPEG decode/re-encode when the downloaded cover is already a compact JPEG.
     */
    override suspend fun downloadCoverArt(url: String): String? =
        downloadRemoteImage(url = url, category = MediaCategory.COVER)

    /** Downloads a remote image URL into the local attached-photos folder (`cd_media/photos/`). */
    override suspend fun downloadImageAsPhoto(url: String): String? =
        downloadRemoteImage(url = url, category = MediaCategory.PHOTO)

    /**
     * Fetches, validates, optionally normalizes, and stores a remote image under [category].
     *
     * Enforces public-HTTPS URL validation before the request and again after any HTTP redirects,
     * scopes the contact-bearing User-Agent to allowed metadata hosts, caps downloaded payload
     * bytes, and preserves coroutine cancellation.
     */
    private suspend fun downloadRemoteImage(url: String, category: MediaCategory): String? =
        withContext(Dispatchers.IO) {
            val safeUrl = UrlSafety.sanitizeHttpsUrl(url) ?: return@withContext null
            val parsedUrl = safeUrl.toHttpUrlOrNull() ?: return@withContext null
            try {
                // Only send the full contact User-Agent to trusted metadata APIs/CDNs.
                val userAgent = if (UrlSafety.isAllowedUserAgentHost(parsedUrl.host)) {
                    userAgentProvider()
                } else {
                    "CDStore/${BuildConfig.VERSION_NAME}"
                }
                val request = Request.Builder()
                    .url(parsedUrl)
                    .get()
                    .header("User-Agent", userAgent)
                    .build()
                httpClient.newCall(request).executeCancellable { response ->
                    if (!response.isSuccessful) return@executeCancellable null
                    // Verify post-redirect destination is still a safe public HTTPS URL
                    if (!UrlSafety.isSafePublicHttpsUrl(response.request.url)) return@executeCancellable null
                    val body = response.body ?: return@executeCancellable null
                    // Fast-reject oversized responses via Content-Length, then enforce hard byte cap during read.
                    val declaredLength = body.contentLength()
                    if (declaredLength > MAX_COVER_DOWNLOAD_BYTES) return@executeCancellable null

                    val bytes = readStreamBounded(body.byteStream(), MAX_COVER_DOWNLOAD_BYTES)
                        ?: return@executeCancellable null
                    if (bytes.isEmpty()) return@executeCancellable null

                    val prefix = if (category == MediaCategory.COVER) "cover" else "photo"
                    val fileName = "${prefix}_${UUID.randomUUID().toString().replace("-", "").take(16)}.jpg"
                    val maxDim = maxDimensionFor(category)
                    val bounds = BitmapFactory.Options().apply { inJustDecodeBounds = true }
                    BitmapFactory.decodeByteArray(bytes, 0, bytes.size, bounds)
                    if (bounds.outWidth <= 0 || bounds.outHeight <= 0) return@executeCancellable null

                    // Skip lossy decode/re-encode when the source is already a small, upright JPEG.
                    val orientation = readExifOrientation(bytes)
                    val isAlreadyCompactJpeg = bounds.outMimeType.equals("image/jpeg", ignoreCase = true) &&
                        bounds.outWidth in 1..maxDim &&
                        bounds.outHeight in 1..maxDim &&
                        bytes.size <= MAX_PASSTHROUGH_COVER_BYTES &&
                        (orientation == ExifInterface.ORIENTATION_NORMAL || orientation == ExifInterface.ORIENTATION_UNDEFINED)

                    if (isAlreadyCompactJpeg) {
                        writeBytes(category, fileName, bytes)
                    } else {
                        normalizeAndSaveImage(bytes, bounds, orientation, maxDim, category, fileName)
                            ?: return@executeCancellable null
                    }
                }
            } catch (ce: CancellationException) {
                // Never swallow coroutine cancellation as a download failure.
                throw ce
            } catch (_: Exception) {
                null
            }
        }

    /**
     * Reads [input] into memory up to [maxBytes], returning `null` if the stream exceeds the cap
     * (protecting against chunked or spoofed responses without a reliable `Content-Length`).
     */
    private fun readStreamBounded(input: InputStream, maxBytes: Int): ByteArray? {
        val out = ByteArrayOutputStream()
        val buffer = ByteArray(8192)
        var total = 0
        while (true) {
            val n = input.read(buffer)
            if (n < 0) break
            total += n
            if (total > maxBytes) return null
            out.write(buffer, 0, n)
        }
        return out.toByteArray()
    }

    // --- Temporary Camera, Export & Cache Management ---

    /**
     * Creates a timestamped JPEG target under `cacheDir/camera/` and its [FileProvider] content
     * [Uri] for camera intents, pruning stale orphaned captures older than 1 hour.
     */
    fun createTempCameraCaptureTarget(): Pair<File, Uri> {
        val dir = File(context.cacheDir, "camera").apply { mkdirs() }
        // Prune orphaned camera captures older than 1 hour
        val cutoffMs = System.currentTimeMillis() - STALE_CAMERA_CACHE_MS
        dir.listFiles()?.forEach { existing ->
            if (existing.lastModified() < cutoffMs) {
                existing.delete()
            }
        }
        val file = File(dir, "capture_${System.currentTimeMillis()}.jpg")
        val uri = FileProvider.getUriForFile(context, fileProviderAuthority, file)
        return file to uri
    }

    /** Deletes a temporary camera/export file on the IO dispatcher if it exists. */
    override suspend fun deleteTempFile(file: File?) = withContext(Dispatchers.IO) {
        if (file != null && file.exists()) {
            file.delete()
        }
    }

    /** Creates a shareable temporary ZIP target in `cacheDir/exports/` (clearing prior ZIP exports). */
    override fun createTempZipExportTarget(fileName: String): Pair<File, Uri> {
        return createTempExportTarget(fileName, "zip")
    }

    /** Creates a shareable temporary PDF target in `cacheDir/exports/` (clearing prior PDF exports). */
    override fun createTempPdfExportTarget(fileName: String): Pair<File, Uri> {
        return createTempExportTarget(fileName, "pdf")
    }

    /** Creates a shareable temporary PNG collage target in `cacheDir/exports/` (clearing prior PNG exports). */
    override fun createTempCollageExportTarget(fileName: String): Pair<File, Uri> {
        return createTempExportTarget(fileName, "png")
    }

    /**
     * Computes total bytes across disposable cache subdirectories (`image_cache`, `mb_http_cache`,
     * `exports`, `camera`). Excludes persistent covers and photos stored in `filesDir/cd_media`.
     */
    override fun cacheUsageBytes(): Long {
        val dirs = listOf("image_cache", "mb_http_cache", "exports", "camera")
        return dirs.sumOf { dirSizeBytes(File(context.cacheDir, it)) }
    }

    /**
     * Recursively clears disposable app caches (`image_cache`, `mb_http_cache`, `exports`, `camera`)
     * in a single filesystem walk without touching persistent covers/photos, returning approximate
     * bytes freed.
     */
    override fun clearAppCaches(): Long {
        val dirs = listOf("image_cache", "mb_http_cache", "exports", "camera")
        var freed = 0L
        for (name in dirs) {
            val dir = File(context.cacheDir, name)
            if (dir.exists()) {
                freed += deleteRecursivelyCountingBytes(dir)
            }
        }
        return freed
    }

    private fun deleteRecursivelyCountingBytes(file: File): Long {
        if (!file.exists()) return 0L
        if (file.isFile) {
            val len = file.length()
            file.delete()
            return len
        }
        var total = 0L
        file.listFiles()?.forEach { child ->
            total += deleteRecursivelyCountingBytes(child)
        }
        file.delete()
        return total
    }

    private fun dirSizeBytes(file: File): Long {
        if (!file.exists()) return 0L
        if (file.isFile) return file.length()
        return file.listFiles()?.sumOf { dirSizeBytes(it) } ?: 0L
    }

    /**
     * Prepares a sanitized export target inside `cacheDir/exports/` and removes previous files
     * with the same [extension] so temporary exports do not accumulate unboundedly.
     */
    private fun createTempExportTarget(fileName: String, extension: String): Pair<File, Uri> {
        val dir = File(context.cacheDir, "exports").apply { mkdirs() }
        dir.listFiles()?.filter { it.extension.equals(extension, ignoreCase = true) }?.forEach { it.delete() }
        val file = File(dir, sanitizeFileName(fileName))
        val uri = FileProvider.getUriForFile(context, fileProviderAuthority, file)
        return file to uri
    }

    // --- Cropping, Cover Resolution & Bitmap Pipeline ---

    /**
     * Loads a decodable, EXIF-upright [Bitmap] (subsampled safely to [CROP_DECODE_MAX_DIM_PX] for
     * interactive UI cropping) from either [sourceFile] or [sourceUri] using streaming/file
     * decoding rather than buffering the entire source image in RAM.
     */
    suspend fun loadBitmapForCropping(sourceFile: File? = null, sourceUri: Uri? = null): Bitmap? =
        withContext(Dispatchers.IO) {
            try {
                when {
                    sourceFile != null && sourceFile.exists() -> {
                        val bounds = BitmapFactory.Options().apply { inJustDecodeBounds = true }
                        BitmapFactory.decodeFile(sourceFile.absolutePath, bounds)
                        if (bounds.outWidth <= 0 || bounds.outHeight <= 0) return@withContext null

                        val sampleSize = computeInSampleSize(bounds.outWidth, bounds.outHeight, CROP_DECODE_MAX_DIM_PX)
                        val decoded = BitmapFactory.decodeFile(
                            sourceFile.absolutePath,
                            BitmapFactory.Options().apply { inSampleSize = sampleSize }
                        ) ?: return@withContext null

                        val orientation = try {
                            ExifInterface(sourceFile.absolutePath).getAttributeInt(
                                ExifInterface.TAG_ORIENTATION,
                                ExifInterface.ORIENTATION_NORMAL
                            )
                        } catch (_: Exception) {
                            ExifInterface.ORIENTATION_NORMAL
                        }
                        applyExifOrientationAndRecycle(orientation, decoded)
                    }
                    sourceUri != null -> {
                        val resolver = context.contentResolver
                        val bounds = BitmapFactory.Options().apply { inJustDecodeBounds = true }
                        resolver.openInputStream(sourceUri)?.use { stream ->
                            BitmapFactory.decodeStream(stream, null, bounds)
                        } ?: return@withContext null
                        if (bounds.outWidth <= 0 || bounds.outHeight <= 0) return@withContext null

                        val orientation = try {
                            resolver.openInputStream(sourceUri)?.use { exifStream ->
                                ExifInterface(exifStream).getAttributeInt(
                                    ExifInterface.TAG_ORIENTATION,
                                    ExifInterface.ORIENTATION_NORMAL
                                )
                            } ?: ExifInterface.ORIENTATION_NORMAL
                        } catch (_: Exception) {
                            ExifInterface.ORIENTATION_NORMAL
                        }

                        val sampleSize = computeInSampleSize(bounds.outWidth, bounds.outHeight, CROP_DECODE_MAX_DIM_PX)
                        val decoded = resolver.openInputStream(sourceUri)?.use { decodeStream ->
                            BitmapFactory.decodeStream(
                                decodeStream,
                                null,
                                BitmapFactory.Options().apply { inSampleSize = sampleSize }
                            )
                        } ?: return@withContext null
                        applyExifOrientationAndRecycle(orientation, decoded)
                    }
                    else -> null
                }
            } catch (_: Exception) {
                null
            }
        }

    /**
     * Saves a user-cropped square [Bitmap] directly as a local cover art JPEG (scaling down to
     * [MAX_COVER_DIMENSION_PX] if needed). Does not recycle the caller-owned [bitmap].
     */
    override suspend fun saveCroppedCoverBitmap(bitmap: Bitmap): String? = withContext(Dispatchers.IO) {
        try {
            val scaled = scaleDownIfNeeded(bitmap, MAX_COVER_DIMENSION_PX)
            val fileName = "cover_${UUID.randomUUID().toString().replace("-", "").take(16)}.jpg"
            val safeName = sanitizeFileName(fileName)
            val target = File(ensureCategoryDir(MediaCategory.COVER), safeName)
            target.outputStream().buffered().use { out ->
                scaled.compress(Bitmap.CompressFormat.JPEG, JPEG_QUALITY, out)
            }
            // Only recycle the intermediate copy; the caller still owns the input bitmap.
            if (scaled !== bitmap) scaled.recycle()
            safeName
        } catch (_: Exception) {
            null
        }
    }

    /**
     * Resolves the best Coil model for an album cover: prefers the locally cached [File] when
     * present on disk, falling back to the sanitized remote HTTPS URL. Should only be called from
     * a background thread when verifying disk existence.
     */
    fun resolveCoverModel(localCoverFileName: String?, remoteCoverArtUrl: String?): Any? {
        if (!localCoverFileName.isNullOrBlank() && exists(MediaCategory.COVER, localCoverFileName)) {
            return resolveFile(MediaCategory.COVER, localCoverFileName)
        }
        return UrlSafety.sanitizeHttpsUrl(remoteCoverArtUrl)
    }

    /**
     * Applies EXIF orientation, scales to [maxDimension], compresses as JPEG into [category], and
     * recycles all intermediate bitmaps including [decoded].
     */
    private fun compressAndSaveBitmap(
        decoded: Bitmap,
        orientation: Int,
        maxDimension: Int,
        category: MediaCategory,
        fileName: String
    ): String {
        val oriented = applyExifOrientation(orientation, decoded)
        val scaled = scaleDownIfNeeded(oriented, maxDimension)
        val safeName = sanitizeFileName(fileName)
        val target = File(ensureCategoryDir(category), safeName)
        try {
            target.outputStream().buffered().use { out ->
                scaled.compress(Bitmap.CompressFormat.JPEG, JPEG_QUALITY, out)
            }
        } finally {
            // Identity checks avoid double-recycling when orientation or scaling was a no-op.
            if (scaled !== oriented) scaled.recycle()
            if (oriented !== decoded) oriented.recycle()
            decoded.recycle()
        }
        return safeName
    }

    /**
     * Subsamples, EXIF-orients, downscales to [maxDimension], and streams JPEG directly to disk
     * under [category]/[fileName] (avoiding an extra `ByteArrayOutputStream` copy in RAM).
     */
    private fun normalizeAndSaveImage(
        rawBytes: ByteArray,
        bounds: BitmapFactory.Options,
        orientation: Int,
        maxDimension: Int,
        category: MediaCategory,
        fileName: String
    ): String? {
        if (bounds.outWidth <= 0 || bounds.outHeight <= 0) return null
        val sampleSize = computeInSampleSize(bounds.outWidth, bounds.outHeight, maxDimension * 2)
        val decodeOptions = BitmapFactory.Options().apply {
            inSampleSize = sampleSize
            // Target format is opaque JPEG; RGB_565 halves temporary bitmap allocation.
            inPreferredConfig = Bitmap.Config.RGB_565
        }
        val decoded = BitmapFactory.decodeByteArray(rawBytes, 0, rawBytes.size, decodeOptions)
            ?: return null
        return compressAndSaveBitmap(decoded, orientation, maxDimension, category, fileName)
    }

    private fun readExifOrientation(rawBytes: ByteArray): Int = try {
        ExifInterface(rawBytes.inputStream()).getAttributeInt(
            ExifInterface.TAG_ORIENTATION,
            ExifInterface.ORIENTATION_NORMAL
        )
    } catch (_: Exception) {
        ExifInterface.ORIENTATION_NORMAL
    }

    private fun applyExifOrientationAndRecycle(orientation: Int, bitmap: Bitmap): Bitmap {
        val oriented = applyExifOrientation(orientation, bitmap)
        if (oriented !== bitmap) {
            bitmap.recycle()
        }
        return oriented
    }

    /**
     * Transforms [bitmap] according to its EXIF orientation tag, returning the original instance
     * unchanged when already upright or if matrix allocation fails.
     */
    private fun applyExifOrientation(orientation: Int, bitmap: Bitmap): Bitmap {
        val matrix = Matrix()
        when (orientation) {
            ExifInterface.ORIENTATION_ROTATE_90 -> matrix.postRotate(90f)
            ExifInterface.ORIENTATION_ROTATE_180 -> matrix.postRotate(180f)
            ExifInterface.ORIENTATION_ROTATE_270 -> matrix.postRotate(270f)
            ExifInterface.ORIENTATION_FLIP_HORIZONTAL -> matrix.preScale(-1f, 1f)
            ExifInterface.ORIENTATION_FLIP_VERTICAL -> matrix.preScale(1f, -1f)
            else -> return bitmap
        }
        return try {
            Bitmap.createBitmap(bitmap, 0, 0, bitmap.width, bitmap.height, matrix, true)
        } catch (_: Exception) {
            bitmap
        }
    }

    /** Computes the smallest power-of-2 `BitmapFactory` `inSampleSize` bringing both axes <= [maxDim]. */
    private fun computeInSampleSize(width: Int, height: Int, maxDim: Int): Int {
        var sampleSize = 1
        while (width / sampleSize > maxDim || height / sampleSize > maxDim) {
            sampleSize *= 2
        }
        return sampleSize
    }

    private fun maxDimensionFor(category: MediaCategory): Int = when (category) {
        MediaCategory.COVER -> MAX_COVER_DIMENSION_PX
        MediaCategory.PHOTO -> MAX_PHOTO_DIMENSION_PX
    }

    /** Proportionally scales [bitmap] so its longest edge is at most [maxDim] pixels. */
    private fun scaleDownIfNeeded(bitmap: Bitmap, maxDim: Int): Bitmap {
        val width = bitmap.width
        val height = bitmap.height
        if (width <= maxDim && height <= maxDim) return bitmap
        val ratio = maxDim.toFloat() / maxOf(width, height).toFloat()
        val targetWidth = (width * ratio).toInt().coerceAtLeast(1)
        val targetHeight = (height * ratio).toInt().coerceAtLeast(1)
        return Bitmap.createScaledBitmap(bitmap, targetWidth, targetHeight, true)
    }

    companion object {
        private const val MAX_PHOTO_DIMENSION_PX = 1920
        private const val MAX_COVER_DIMENSION_PX = 1000
        private const val CROP_DECODE_MAX_DIM_PX = 1600
        private const val MAX_COVER_DOWNLOAD_BYTES = 10 * 1024 * 1024
        private const val MAX_PASSTHROUGH_COVER_BYTES = 350 * 1024
        private const val STALE_CAMERA_CACHE_MS = 60L * 60L * 1000L
        private const val JPEG_QUALITY = 88
    }
}
