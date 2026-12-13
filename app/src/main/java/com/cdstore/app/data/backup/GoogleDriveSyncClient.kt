// Copyright 2026 Paul Shaw
// SPDX-License-Identifier: Apache-2.0

package com.cdstore.app.data.backup

import com.cdstore.app.data.local.CdWithTracks
import com.cdstore.app.data.local.PlayHistoryEntity
import com.cdstore.app.data.local.PortfolioSnapshotEntity
import com.cdstore.app.data.media.FileMediaStorage
import com.cdstore.app.data.media.MediaCategory
import com.cdstore.app.data.media.MediaStorage
import com.cdstore.app.data.remote.executeCancellable
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.async
import kotlinx.coroutines.awaitAll
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.delay
import kotlinx.coroutines.sync.Semaphore
import kotlinx.coroutines.sync.withPermit
import kotlinx.coroutines.withContext
import kotlinx.serialization.Serializable
import kotlinx.serialization.decodeFromString
import kotlinx.serialization.encodeToString
import kotlinx.serialization.json.Json
import okhttp3.HttpUrl.Companion.toHttpUrl
import okhttp3.MediaType.Companion.toMediaType
import okhttp3.MultipartBody
import okhttp3.OkHttpClient
import okhttp3.Request
import okhttp3.RequestBody.Companion.toRequestBody
import java.io.ByteArrayOutputStream
import java.io.IOException
import java.io.InputStream
import java.util.concurrent.atomic.AtomicInteger

data class DriveSyncProgress(
    val completedSteps: Int,
    val totalSteps: Int,
    val message: String
)

data class DriveUploadSummary(
    val cdCount: Int,
    val uploadedImagesCount: Int,
    val skippedExistingImagesCount: Int,
    val folderName: String = GoogleDriveSyncClient.BACKUP_FOLDER_NAME
)

data class DriveDownloadResult(
    val parsedBackup: ParsedBackupResult,
    val downloadedImagesCount: Int
)

class EmptyBackupOverwriteException(message: String) : IOException(message)

@Serializable
private data class DriveFileItem(
    val id: String = "",
    val name: String = "",
    val mimeType: String? = null
)

@Serializable
private data class DriveFileListResponse(
    val files: List<DriveFileItem> = emptyList(),
    val nextPageToken: String? = null
)

@Serializable
private data class DriveCreateMetadata(
    val name: String,
    val mimeType: String? = null,
    val parents: List<String>? = null
)

@Serializable
private data class DriveUpdateMetadata(
    val name: String,
    val mimeType: String? = null
)

class GoogleDriveSyncClient(
    private val httpClient: OkHttpClient,
    private val apiBaseUrl: String = DEFAULT_API_BASE_URL,
    private val uploadBaseUrl: String = DEFAULT_UPLOAD_BASE_URL
) {
    private val json = Json {
        ignoreUnknownKeys = true
        encodeDefaults = false
    }

    suspend fun uploadBackup(
        accessToken: String,
        items: List<CdWithTracks>,
        mediaStorage: MediaStorage,
        playHistoryByCdId: Map<Long, List<PlayHistoryEntity>> = emptyMap(),
        portfolioSnapshots: List<PortfolioSnapshotEntity> = emptyList(),
        allowOverwriteWithEmpty: Boolean = false,
        onProgress: (DriveSyncProgress) -> Unit = {}
    ): DriveUploadSummary = withContext(Dispatchers.IO) {
        onProgress(DriveSyncProgress(0, 1, "Preparing Google Drive folder..."))

        val rootFolderId = findOrCreateFolder(accessToken, BACKUP_FOLDER_NAME, parentId = null)
        val existingRootFiles = listFilesInFolder(accessToken, rootFolderId)
            .distinctBy { it.name }
            .associateBy { it.name }

        // Prevent a fresh/empty install from accidentally clobbering an existing cloud backup
        if (items.isEmpty() && !allowOverwriteWithEmpty &&
            (ZipBackupManager.BACKUP_JSON_ENTRY in existingRootFiles ||
                ZipBackupManager.BACKUP_CSV_ENTRY in existingRootFiles)
        ) {
            throw EmptyBackupOverwriteException(
                "Your local collection is empty, but a Google Drive backup already exists. Restore from Drive first so your cloud backup is not overwritten."
            )
        }

        val imagesFolderId = findOrCreateFolder(accessToken, IMAGES_FOLDER_NAME, parentId = rootFolderId)
        val (coversFolderId, photosFolderId) = coroutineScope {
            val coversDeferred = async { findOrCreateFolder(accessToken, COVERS_FOLDER_NAME, parentId = imagesFolderId) }
            val photosDeferred = async { findOrCreateFolder(accessToken, PHOTOS_FOLDER_NAME, parentId = imagesFolderId) }
            coversDeferred.await() to photosDeferred.await()
        }

        val (existingCovers, existingPhotos) = coroutineScope {
            val coversDeferred = async {
                listFilesInFolder(accessToken, coversFolderId).distinctBy { it.name }.associateBy { it.name }
            }
            val photosDeferred = async {
                listFilesInFolder(accessToken, photosFolderId).distinctBy { it.name }.associateBy { it.name }
            }
            coversDeferred.await() to photosDeferred.await()
        }

        val coversToCheck = items.mapNotNull { item ->
            item.cd.localCoverFileName?.takeIf(String::isNotBlank)?.let { FileMediaStorage.sanitizeFileName(it) }
        }.distinct()

        val photosToCheck = items.flatMap { item ->
            item.photos.map { FileMediaStorage.sanitizeFileName(it.fileName) }
        }.distinct()

        val newCovers = ArrayList<String>()
        val newPhotos = ArrayList<String>()
        var skippedImages = 0

        for (coverName in coversToCheck) {
            if (coverName in existingCovers) skippedImages++ else newCovers.add(coverName)
        }
        for (photoName in photosToCheck) {
            if (photoName in existingPhotos) skippedImages++ else newPhotos.add(photoName)
        }

        val totalSteps = newCovers.size + newPhotos.size + 2
        val completed = AtomicInteger(0)
        val uploadedImages = AtomicInteger(0)
        val semaphore = Semaphore(TRANSFER_CONCURRENCY)

        coroutineScope {
            val coverJobs = newCovers.map { coverName ->
                async {
                    semaphore.withPermit {
                        val bytes = mediaStorage.readBytes(MediaCategory.COVER, coverName)
                        if (bytes != null) {
                            val currentUploaded = uploadedImages.incrementAndGet()
                            onProgress(
                                DriveSyncProgress(
                                    completed.get(),
                                    totalSteps,
                                    "Uploading cover art ($currentUploaded)..."
                                )
                            )
                            uploadOrUpdateFile(
                                accessToken = accessToken,
                                existingFileId = null,
                                fileName = coverName,
                                mimeType = "image/jpeg",
                                parentFolderId = coversFolderId,
                                contentBytes = bytes
                            )
                        }
                        completed.incrementAndGet()
                    }
                }
            }
            val photoJobs = newPhotos.map { photoName ->
                async {
                    semaphore.withPermit {
                        val bytes = mediaStorage.readBytes(MediaCategory.PHOTO, photoName)
                        if (bytes != null) {
                            val currentUploaded = uploadedImages.incrementAndGet()
                            onProgress(
                                DriveSyncProgress(
                                    completed.get(),
                                    totalSteps,
                                    "Uploading CD photo / screenshot ($currentUploaded)..."
                                )
                            )
                            uploadOrUpdateFile(
                                accessToken = accessToken,
                                existingFileId = null,
                                fileName = photoName,
                                mimeType = "image/jpeg",
                                parentFolderId = photosFolderId,
                                contentBytes = bytes
                            )
                        }
                        completed.incrementAndGet()
                    }
                }
            }
            (coverJobs + photoJobs).awaitAll()
        }

        onProgress(DriveSyncProgress(completed.get(), totalSteps, "Uploading collection JSON & CSV backup..."))
        coroutineScope {
            val jsonJob = async {
                val jsonBytes = CollectionBackupManager.exportToJson(
                    items = items,
                    playHistoryByCdId = playHistoryByCdId,
                    portfolioSnapshots = portfolioSnapshots
                ).toByteArray(Charsets.UTF_8)
                uploadOrUpdateFile(
                    accessToken = accessToken,
                    existingFileId = existingRootFiles[ZipBackupManager.BACKUP_JSON_ENTRY]?.id,
                    fileName = ZipBackupManager.BACKUP_JSON_ENTRY,
                    mimeType = "application/json",
                    parentFolderId = rootFolderId,
                    contentBytes = jsonBytes
                )
                completed.incrementAndGet()
            }
            val csvJob = async {
                val csvBytes = CollectionBackupManager.exportToCsv(items).toByteArray(Charsets.UTF_8)
                uploadOrUpdateFile(
                    accessToken = accessToken,
                    existingFileId = existingRootFiles[ZipBackupManager.BACKUP_CSV_ENTRY]?.id,
                    fileName = ZipBackupManager.BACKUP_CSV_ENTRY,
                    mimeType = "text/csv",
                    parentFolderId = rootFolderId,
                    contentBytes = csvBytes
                )
                completed.incrementAndGet()
            }
            jsonJob.await()
            csvJob.await()
        }
        onProgress(DriveSyncProgress(completed.get(), totalSteps, "Google Drive backup complete!"))

        DriveUploadSummary(
            cdCount = items.size,
            uploadedImagesCount = uploadedImages.get(),
            skippedExistingImagesCount = skippedImages,
            folderName = BACKUP_FOLDER_NAME
        )
    }

    suspend fun downloadBackup(
        accessToken: String,
        mediaStorage: MediaStorage,
        onProgress: (DriveSyncProgress) -> Unit = {}
    ): DriveDownloadResult = withContext(Dispatchers.IO) {
        onProgress(DriveSyncProgress(0, 1, "Finding $BACKUP_FOLDER_NAME in Google Drive..."))

        val rootFolderId = findFolder(accessToken, BACKUP_FOLDER_NAME, parentId = null)
            ?: throw IOException("No '$BACKUP_FOLDER_NAME' folder found in your Google Drive yet.")

        val rootFiles = listFilesInFolder(accessToken, rootFolderId)
            .distinctBy { it.name }
            .associateBy { it.name }
        val jsonFile = rootFiles[ZipBackupManager.BACKUP_JSON_ENTRY]
        val csvFile = rootFiles[ZipBackupManager.BACKUP_CSV_ENTRY]

        val parsed = when {
            jsonFile != null -> {
                onProgress(DriveSyncProgress(0, 1, "Downloading collection backup JSON..."))
                val text = downloadFileBytes(accessToken, jsonFile.id).toString(Charsets.UTF_8)
                CollectionBackupManager.parseJson(text)
            }
            csvFile != null -> {
                onProgress(DriveSyncProgress(0, 1, "Downloading collection backup CSV..."))
                val text = downloadFileBytes(accessToken, csvFile.id).toString(Charsets.UTF_8)
                CollectionBackupManager.parseCsv(text)
            }
            else -> throw IOException("No backup file found inside '$BACKUP_FOLDER_NAME'.")
        }

        val imagesFolderId = findFolder(accessToken, IMAGES_FOLDER_NAME, parentId = rootFolderId)
        val (driveCovers, drivePhotos) = if (imagesFolderId != null) {
            coroutineScope {
                val coversDeferred = async {
                    val folderId = findFolder(accessToken, COVERS_FOLDER_NAME, parentId = imagesFolderId)
                    folderId?.let { listFilesInFolder(accessToken, it).distinctBy { f -> f.name }.associateBy { f -> f.name } }.orEmpty()
                }
                val photosDeferred = async {
                    val folderId = findFolder(accessToken, PHOTOS_FOLDER_NAME, parentId = imagesFolderId)
                    folderId?.let { listFilesInFolder(accessToken, it).distinctBy { f -> f.name }.associateBy { f -> f.name } }.orEmpty()
                }
                coversDeferred.await() to photosDeferred.await()
            }
        } else {
            emptyMap<String, DriveFileItem>() to emptyMap()
        }

        val localCovers = mediaStorage.listFileNames(MediaCategory.COVER)
        val localPhotos = mediaStorage.listFileNames(MediaCategory.PHOTO)

        val neededCovers = parsed.items.mapNotNull { item ->
            item.cd.localCoverFileName?.takeIf(String::isNotBlank)?.let { FileMediaStorage.sanitizeFileName(it) }
        }.distinct().filter { it in driveCovers && it !in localCovers }

        val neededPhotos = parsed.items.flatMap { item ->
            item.photos.map { FileMediaStorage.sanitizeFileName(it.fileName) }
        }.distinct().filter { it in drivePhotos && it !in localPhotos }

        val totalImages = neededCovers.size + neededPhotos.size
        val downloaded = AtomicInteger(0)
        val semaphore = Semaphore(TRANSFER_CONCURRENCY)

        coroutineScope {
            val coverJobs = neededCovers.map { coverName ->
                async {
                    semaphore.withPermit {
                        val fileId = driveCovers[coverName]?.id ?: return@withPermit
                        val bytes = downloadFileBytes(accessToken, fileId)
                        if (bytes.isNotEmpty()) {
                            mediaStorage.writeBytes(MediaCategory.COVER, coverName, bytes)
                            val count = downloaded.incrementAndGet()
                            onProgress(
                                DriveSyncProgress(
                                    count,
                                    totalImages.coerceAtLeast(1),
                                    "Downloading cover art ($count/$totalImages)..."
                                )
                            )
                        }
                    }
                }
            }
            val photoJobs = neededPhotos.map { photoName ->
                async {
                    semaphore.withPermit {
                        val fileId = drivePhotos[photoName]?.id ?: return@withPermit
                        val bytes = downloadFileBytes(accessToken, fileId)
                        if (bytes.isNotEmpty()) {
                            mediaStorage.writeBytes(MediaCategory.PHOTO, photoName, bytes)
                            val count = downloaded.incrementAndGet()
                            onProgress(
                                DriveSyncProgress(
                                    count,
                                    totalImages.coerceAtLeast(1),
                                    "Downloading CD photo / screenshot ($count/$totalImages)..."
                                )
                            )
                        }
                    }
                }
            }
            (coverJobs + photoJobs).awaitAll()
        }

        DriveDownloadResult(
            parsedBackup = parsed,
            downloadedImagesCount = downloaded.get()
        )
    }

    private suspend fun findOrCreateFolder(accessToken: String, name: String, parentId: String?): String {
        return findFolder(accessToken, name, parentId) ?: createFolder(accessToken, name, parentId)
    }

    private fun escapeDriveQueryValue(value: String): String {
        return value.replace("\\", "\\\\").replace("'", "\\'")
    }

    private suspend fun findFolder(accessToken: String, name: String, parentId: String?): String? {
        val escapedName = escapeDriveQueryValue(name)
        val parentClause = if (parentId != null) {
            " and '${escapeDriveQueryValue(parentId)}' in parents"
        } else {
            " and 'root' in parents"
        }
        val query = "mimeType = '$FOLDER_MIME_TYPE' and name = '$escapedName' and trashed = false$parentClause"

        val url = apiBaseUrl.toHttpUrl().newBuilder()
            .addPathSegment("files")
            .addQueryParameter("q", query)
            .addQueryParameter("fields", "files(id,name,mimeType)")
            .addQueryParameter("spaces", "drive")
            .addQueryParameter("pageSize", "10")
            .build()

        val request = Request.Builder()
            .url(url)
            .get()
            .header("Authorization", "Bearer $accessToken")
            .build()

        val body = executeDriveStringWithRetry(request, "search Google Drive folder")
        val list = json.decodeFromString<DriveFileListResponse>(body)
        return list.files.firstOrNull()?.id?.takeIf(String::isNotBlank)
    }

    private suspend fun createFolder(accessToken: String, name: String, parentId: String?): String {
        val metadata = DriveCreateMetadata(
            name = name,
            mimeType = FOLDER_MIME_TYPE,
            parents = parentId?.let { listOf(it) }
        )
        val body = json.encodeToString(metadata)
            .toRequestBody("application/json; charset=utf-8".toMediaType())

        val url = apiBaseUrl.toHttpUrl().newBuilder()
            .addPathSegment("files")
            .addQueryParameter("fields", "id,name")
            .build()

        val request = Request.Builder()
            .url(url)
            .post(body)
            .header("Authorization", "Bearer $accessToken")
            .build()

        val respBody = executeDriveStringWithRetry(request, "create Google Drive folder '$name'")
        return json.decodeFromString<DriveFileItem>(respBody).id
    }

    private suspend fun listFilesInFolder(accessToken: String, folderId: String): List<DriveFileItem> {
        val results = mutableListOf<DriveFileItem>()
        var pageToken: String? = null
        do {
            val escapedFolderId = escapeDriveQueryValue(folderId)
            val urlBuilder = apiBaseUrl.toHttpUrl().newBuilder()
                .addPathSegment("files")
                .addQueryParameter("q", "'$escapedFolderId' in parents and trashed = false")
                .addQueryParameter("fields", "nextPageToken,files(id,name,mimeType)")
                .addQueryParameter("spaces", "drive")
                .addQueryParameter("pageSize", "1000")
            if (!pageToken.isNullOrBlank()) {
                urlBuilder.addQueryParameter("pageToken", pageToken)
            }

            val request = Request.Builder()
                .url(urlBuilder.build())
                .get()
                .header("Authorization", "Bearer $accessToken")
                .build()

            val respBody = executeDriveStringWithRetry(request, "list Google Drive files")
            val parsed = json.decodeFromString<DriveFileListResponse>(respBody)
            results.addAll(parsed.files)
            pageToken = parsed.nextPageToken
        } while (!pageToken.isNullOrBlank())
        return results
    }

    private suspend fun uploadOrUpdateFile(
        accessToken: String,
        existingFileId: String?,
        fileName: String,
        mimeType: String,
        parentFolderId: String,
        contentBytes: ByteArray
    ): String {
        val metadataJson = if (existingFileId == null) {
            json.encodeToString(
                DriveCreateMetadata(name = fileName, mimeType = mimeType, parents = listOf(parentFolderId))
            )
        } else {
            json.encodeToString(
                DriveUpdateMetadata(name = fileName, mimeType = mimeType)
            )
        }
        val metadataPart = metadataJson
            .toRequestBody("application/json; charset=UTF-8".toMediaType())
        val contentPart = contentBytes.toRequestBody(mimeType.toMediaType())

        val multipartBody = MultipartBody.Builder()
            .setType("multipart/related".toMediaType())
            .addPart(metadataPart)
            .addPart(contentPart)
            .build()

        val urlBuilder = uploadBaseUrl.toHttpUrl().newBuilder()
            .addPathSegment("files")
        if (existingFileId != null) {
            urlBuilder.addPathSegment(existingFileId)
        }
        val url = urlBuilder
            .addQueryParameter("uploadType", "multipart")
            .addQueryParameter("fields", "id,name")
            .build()

        val requestBuilder = Request.Builder()
            .url(url)
            .header("Authorization", "Bearer $accessToken")
        val request = if (existingFileId != null) {
            requestBuilder.patch(multipartBody).build()
        } else {
            requestBuilder.post(multipartBody).build()
        }

        val respBody = executeDriveStringWithRetry(request, "upload '$fileName' to Google Drive")
        return json.decodeFromString<DriveFileItem>(respBody).id
    }

    private suspend fun downloadFileBytes(accessToken: String, fileId: String): ByteArray {
        val url = apiBaseUrl.toHttpUrl().newBuilder()
            .addPathSegment("files")
            .addPathSegment(fileId)
            .addQueryParameter("alt", "media")
            .build()

        val request = Request.Builder()
            .url(url)
            .get()
            .header("Authorization", "Bearer $accessToken")
            .build()

        return executeDriveWithRetry(request, "download file") { response ->
            val body = response.body ?: return@executeDriveWithRetry ByteArray(0)
            val declaredLength = body.contentLength()
            if (declaredLength > MAX_DRIVE_DOWNLOAD_BYTES) {
                throw NonRetryableDriveException("Google Drive file exceeds maximum allowed download size (25 MB).")
            }
            readStreamBounded(body.byteStream(), MAX_DRIVE_DOWNLOAD_BYTES)
        }
    }

    private suspend fun executeDriveStringWithRetry(request: Request, action: String): String {
        return executeDriveWithRetry(request, action) { response ->
            response.body?.string().orEmpty()
        }
    }

    private class NonRetryableDriveException(message: String) : IOException(message)

    private suspend fun <T> executeDriveWithRetry(
        request: Request,
        action: String,
        reader: (okhttp3.Response) -> T
    ): T {
        var attempt = 0
        var lastException: Exception? = null
        while (attempt < MAX_ATTEMPTS) {
            attempt++
            try {
                val outcome = httpClient.newCall(request).executeCancellable { response ->
                    when {
                        response.isSuccessful -> DriveAttemptOutcome.Success(reader(response))
                        response.code == 429 || response.code in 500..599 -> {
                            val retryAfterSec = response.header("Retry-After")?.trim()?.toLongOrNull()
                            val backoffMs = if (retryAfterSec != null) {
                                (retryAfterSec * 1_000L).coerceIn(500L, 10_000L)
                            } else {
                                (600L * attempt).coerceAtMost(4_000L)
                            }
                            DriveAttemptOutcome.Retry(
                                exception = IOException(formatHttpError(response.code, response.body?.string(), action)),
                                backoffMs = backoffMs
                            )
                        }
                        else -> {
                            throw NonRetryableDriveException(
                                formatHttpError(response.code, response.body?.string(), action)
                            )
                        }
                    }
                }
                when (outcome) {
                    is DriveAttemptOutcome.Success -> return outcome.value
                    is DriveAttemptOutcome.Retry -> {
                        lastException = outcome.exception
                        if (attempt < MAX_ATTEMPTS) delay(outcome.backoffMs)
                    }
                }
            } catch (ce: CancellationException) {
                throw ce
            } catch (e: NonRetryableDriveException) {
                throw e
            } catch (e: IOException) {
                lastException = e
                if (attempt < MAX_ATTEMPTS) {
                    delay((500L * attempt).coerceAtMost(3_000L))
                } else {
                    throw e
                }
            }
        }
        throw lastException ?: IOException("Failed to $action")
    }

    private sealed interface DriveAttemptOutcome<out T> {
        data class Success<T>(val value: T) : DriveAttemptOutcome<T>
        data class Retry(val exception: IOException, val backoffMs: Long) : DriveAttemptOutcome<Nothing>
    }

    private fun readStreamBounded(input: InputStream, maxBytes: Int): ByteArray {
        val out = ByteArrayOutputStream()
        val buffer = ByteArray(8192)
        var total = 0
        while (true) {
            val n = input.read(buffer)
            if (n < 0) break
            total += n
            if (total > maxBytes) {
                throw NonRetryableDriveException("Google Drive file exceeds maximum allowed download size (25 MB).")
            }
            out.write(buffer, 0, n)
        }
        return out.toByteArray()
    }

    private fun formatHttpError(code: Int, body: String?, action: String): String {
        return when (code) {
            401 -> "Google Drive authorization expired (HTTP 401). Please tap Sync again to re-authorize."
            403 -> "Google Drive access denied (HTTP 403). Make sure the Google Drive API is enabled for this app."
            404 -> "Google Drive resource not found while trying to $action (HTTP 404)."
            429 -> "Google Drive rate limit reached (HTTP 429). Please wait a moment and try again."
            else -> {
                val snippet = body?.trim()?.take(180).orEmpty()
                if (snippet.isNotBlank()) "Failed to $action (HTTP $code): $snippet"
                else "Failed to $action (HTTP $code)"
            }
        }
    }

    companion object {
        const val DRIVE_FILE_SCOPE = "https://www.googleapis.com/auth/drive.file"
        const val DEFAULT_API_BASE_URL = "https://www.googleapis.com/drive/v3/"
        const val DEFAULT_UPLOAD_BASE_URL = "https://www.googleapis.com/upload/drive/v3/"
        const val BACKUP_FOLDER_NAME = "CDStore Backup"
        const val IMAGES_FOLDER_NAME = "images"
        const val COVERS_FOLDER_NAME = "covers"
        const val PHOTOS_FOLDER_NAME = "photos"
        private const val FOLDER_MIME_TYPE = "application/vnd.google-apps.folder"
        private const val TRANSFER_CONCURRENCY = 4
        private const val MAX_ATTEMPTS = 3
        private const val MAX_DRIVE_DOWNLOAD_BYTES = 25 * 1024 * 1024
    }
}
