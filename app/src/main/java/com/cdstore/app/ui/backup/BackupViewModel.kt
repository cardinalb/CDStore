// Copyright 2026 Paul Shaw
// SPDX-License-Identifier: Apache-2.0

package com.cdstore.app.ui.backup

import android.net.Uri
import androidx.lifecycle.ViewModel
import androidx.lifecycle.ViewModelProvider
import androidx.lifecycle.viewModelScope
import com.cdstore.app.data.backup.DriveSyncProgress
import com.cdstore.app.data.backup.ImportResult
import com.cdstore.app.data.backup.RestoreMode
import com.cdstore.app.data.repository.CdRepository
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.SharingStarted
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.flow.stateIn
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import java.io.InputStream
import java.io.OutputStream

data class BackupStats(
    val cdCount: Int = 0,
    val coversCount: Int = 0,
    val photosCount: Int = 0
)

data class BackupUiState(
    val isBusy: Boolean = false,
    val canCancelEnrichment: Boolean = false,
    val progressMessage: String? = null,
    val progressFraction: Float? = null,
    val skipDuplicatesOnImport: Boolean = true,
    val restoreMode: RestoreMode = RestoreMode.MERGE_EXISTING,
    val statusMessage: String? = null,
    val isError: Boolean = false,
    val showDriveSetupHint: Boolean = false,
    val pendingShareZipUri: Uri? = null,
    val pendingSharePdfUri: Uri? = null,
    val lastImportResult: ImportResult? = null
)

class BackupViewModel(
    private val repository: CdRepository
) : ViewModel() {

    private val _uiState = MutableStateFlow(BackupUiState())
    val uiState: StateFlow<BackupUiState> = _uiState.asStateFlow()

    private var enrichmentJob: Job? = null

    val stats: StateFlow<BackupStats> = repository.observeBackupCounts()
        .map { row ->
            BackupStats(
                cdCount = row.cdCount,
                coversCount = row.coversCount,
                photosCount = row.photosCount
            )
        }
        .stateIn(viewModelScope, SharingStarted.WhileSubscribed(5_000L), BackupStats())

    fun setSkipDuplicates(enabled: Boolean) {
        _uiState.update {
            it.copy(
                skipDuplicatesOnImport = enabled,
                restoreMode = if (enabled) RestoreMode.SKIP_DUPLICATES else RestoreMode.IMPORT_ALL
            )
        }
    }

    fun setRestoreMode(mode: RestoreMode) {
        _uiState.update {
            it.copy(
                restoreMode = mode,
                skipDuplicatesOnImport = mode != RestoreMode.IMPORT_ALL
            )
        }
    }

    fun showError(message: String, showDriveSetupHint: Boolean = false) {
        _uiState.update {
            it.copy(
                isBusy = false,
                canCancelEnrichment = false,
                progressMessage = null,
                progressFraction = null,
                statusMessage = message,
                isError = true,
                showDriveSetupHint = showDriveSetupHint
            )
        }
    }

    fun showInfo(message: String) {
        _uiState.update {
            it.copy(
                isBusy = false,
                canCancelEnrichment = false,
                progressMessage = null,
                progressFraction = null,
                statusMessage = message,
                isError = false,
                showDriveSetupHint = false
            )
        }
    }

    fun cancelBatchEnrichment() {
        enrichmentJob?.cancel()
        enrichmentJob = null
    }

    fun consumePendingShareZip() {
        _uiState.update { it.copy(pendingShareZipUri = null) }
    }

    fun consumePendingSharePdf() {
        _uiState.update { it.copy(pendingSharePdfUri = null) }
    }

    fun exportPdfCatalog(openOutputStream: () -> OutputStream) {
        viewModelScope.launch {
            _uiState.update {
                it.copy(
                    isBusy = true,
                    progressMessage = "Generating printable PDF report...",
                    progressFraction = null,
                    statusMessage = null,
                    isError = false
                )
            }
            try {
                val count = withContext(Dispatchers.IO) {
                    openOutputStream().use { out ->
                        repository.exportCatalogPdfToStream(out) { progress ->
                            updateProgress(progress)
                        }
                    }
                }
                _uiState.update {
                    it.copy(
                        isBusy = false,
                        progressMessage = null,
                        progressFraction = null,
                        statusMessage = "Exported printable PDF catalog with $count owned CD(s).",
                        isError = false
                    )
                }
            } catch (e: Exception) {
                showError("PDF export failed: ${e.localizedMessage ?: "Unable to write PDF"}")
            }
        }
    }

    fun prepareShareablePdf(fileName: String) {
        viewModelScope.launch {
            _uiState.update {
                it.copy(
                    isBusy = true,
                    progressMessage = "Generating printable PDF report...",
                    progressFraction = null,
                    statusMessage = null,
                    isError = false
                )
            }
            try {
                val (uri, count) = repository.createShareablePdfReport(fileName) { progress ->
                    updateProgress(progress)
                }
                _uiState.update {
                    it.copy(
                        isBusy = false,
                        progressMessage = null,
                        progressFraction = null,
                        pendingSharePdfUri = uri,
                        statusMessage = "PDF report ready ($count CDs).",
                        isError = false
                    )
                }
            } catch (e: Exception) {
                showError("PDF report failed: ${e.localizedMessage ?: "Unknown error"}")
            }
        }
    }

    fun uploadToGoogleDrive(accessToken: String) {
        viewModelScope.launch {
            _uiState.update {
                it.copy(
                    isBusy = true,
                    progressMessage = "Connecting to Google Drive...",
                    progressFraction = null,
                    statusMessage = null,
                    isError = false,
                    showDriveSetupHint = false
                )
            }
            try {
                val summary = repository.uploadAllToGoogleDrive(accessToken) { progress ->
                    updateProgress(progress)
                }
                val imgDetail = buildString {
                    append("${summary.uploadedImagesCount} image(s) uploaded")
                    if (summary.skippedExistingImagesCount > 0) {
                        append(", ${summary.skippedExistingImagesCount} already backed up")
                    }
                }
                _uiState.update {
                    it.copy(
                        isBusy = false,
                        progressMessage = null,
                        progressFraction = null,
                        statusMessage = "Uploaded ${summary.cdCount} CD(s) ($imgDetail) to Google Drive folder \"${summary.folderName}\".",
                        isError = false
                    )
                }
            } catch (e: Exception) {
                showError("Google Drive upload failed: ${e.localizedMessage ?: "Unknown error"}")
            }
        }
    }

    fun restoreFromGoogleDrive(accessToken: String) {
        viewModelScope.launch {
            _uiState.update {
                it.copy(
                    isBusy = true,
                    progressMessage = "Connecting to Google Drive...",
                    progressFraction = null,
                    statusMessage = null,
                    isError = false,
                    showDriveSetupHint = false
                )
            }
            try {
                val result = repository.restoreFromGoogleDrive(
                    accessToken = accessToken,
                    restoreMode = _uiState.value.restoreMode
                ) { progress ->
                    updateProgress(progress)
                }
                _uiState.update {
                    it.copy(
                        isBusy = false,
                        progressMessage = null,
                        progressFraction = null,
                        lastImportResult = result,
                        statusMessage = formatImportMessage(result),
                        isError = false
                    )
                }
            } catch (e: Exception) {
                showError("Google Drive restore failed: ${e.localizedMessage ?: "Unknown error"}")
            }
        }
    }

    fun exportFullZip(openOutputStream: () -> OutputStream) {
        viewModelScope.launch {
            _uiState.update {
                it.copy(
                    isBusy = true,
                    progressMessage = "Preparing full backup archive...",
                    progressFraction = null,
                    statusMessage = null,
                    isError = false
                )
            }
            try {
                val summary = withContext(Dispatchers.IO) {
                    openOutputStream().use { out ->
                        repository.exportFullZipToStream(out) { progress ->
                            updateProgress(progress)
                        }
                    }
                }
                val totalImages = summary.coversBundledCount + summary.photosBundledCount
                _uiState.update {
                    it.copy(
                        isBusy = false,
                        progressMessage = null,
                        progressFraction = null,
                        statusMessage = "Saved full ZIP backup: ${summary.cdCount} CD(s), ${summary.coversBundledCount} cover(s), and ${summary.photosBundledCount} photo/screenshot(s) ($totalImages images total).",
                        isError = false
                    )
                }
            } catch (e: Exception) {
                showError("ZIP export failed: ${e.localizedMessage ?: "Unable to write file"}")
            }
        }
    }

    fun prepareShareableZip(fileName: String) {
        viewModelScope.launch {
            _uiState.update {
                it.copy(
                    isBusy = true,
                    progressMessage = "Building ZIP archive for Google Drive...",
                    progressFraction = null,
                    statusMessage = null,
                    isError = false
                )
            }
            try {
                val (uri, summary) = repository.createShareableZipBackup(fileName) { progress ->
                    updateProgress(progress)
                }
                _uiState.update {
                    it.copy(
                        isBusy = false,
                        progressMessage = null,
                        progressFraction = null,
                        pendingShareZipUri = uri,
                        statusMessage = "Ready to upload: ${summary.cdCount} CD(s), ${summary.coversBundledCount} cover(s), and ${summary.photosBundledCount} photo/screenshot(s).",
                        isError = false
                    )
                }
            } catch (e: Exception) {
                showError("Failed to prepare ZIP backup: ${e.localizedMessage ?: "Unknown error"}")
            }
        }
    }

    fun importFullZip(openInputStream: () -> InputStream) {
        viewModelScope.launch {
            _uiState.update {
                it.copy(
                    isBusy = true,
                    progressMessage = "Extracting ZIP backup & images...",
                    progressFraction = null,
                    statusMessage = null,
                    isError = false
                )
            }
            try {
                val result = withContext(Dispatchers.IO) {
                    openInputStream().use { input ->
                        repository.importFullZipFromStream(
                            inputStream = input,
                            restoreMode = _uiState.value.restoreMode
                        )
                    }
                }
                _uiState.update {
                    it.copy(
                        isBusy = false,
                        progressMessage = null,
                        progressFraction = null,
                        lastImportResult = result,
                        statusMessage = formatImportMessage(result),
                        isError = false
                    )
                }
            } catch (e: Exception) {
                showError("ZIP restore failed: ${e.localizedMessage ?: "Invalid backup archive"}")
            }
        }
    }

    fun importFromDiscogs(usernameOverride: String, includeWantlist: Boolean) {
        viewModelScope.launch {
            _uiState.update {
                it.copy(
                    isBusy = true,
                    progressMessage = "Connecting to Discogs...",
                    progressFraction = null,
                    statusMessage = null,
                    isError = false
                )
            }
            val result = repository.importFromDiscogsAccount(
                usernameOverride = usernameOverride.trim().ifBlank { null },
                includeWantlist = includeWantlist,
                restoreMode = _uiState.value.restoreMode,
                onProgress = { p -> updateProgress(p) }
            )
            result.fold(
                onSuccess = { importResult ->
                    _uiState.update {
                        it.copy(
                            isBusy = false,
                            progressMessage = null,
                            progressFraction = null,
                            lastImportResult = importResult,
                            statusMessage = "Discogs sync: ${formatImportMessage(importResult)}",
                            isError = false
                        )
                    }
                },
                onFailure = { err ->
                    showError("Discogs import failed: ${err.localizedMessage ?: "Unknown error"}")
                }
            )
        }
    }

    fun runBatchEnrichment(refreshMetadata: Boolean, refreshValues: Boolean) {
        enrichmentJob?.cancel()
        enrichmentJob = viewModelScope.launch {
            _uiState.update {
                it.copy(
                    isBusy = true,
                    canCancelEnrichment = true,
                    progressMessage = "Starting library refresh...",
                    progressFraction = null,
                    statusMessage = null,
                    isError = false
                )
            }
            try {
                val summary = repository.batchRefreshMetadataAndValues(
                    refreshMetadata = refreshMetadata,
                    refreshValues = refreshValues,
                    onProgress = { p -> updateProgress(p) }
                )
                _uiState.update {
                    it.copy(
                        isBusy = false,
                        canCancelEnrichment = false,
                        progressMessage = null,
                        progressFraction = null,
                        statusMessage = "Refresh complete: ${summary.metadataUpdatedCount} metadata, ${summary.tracksAddedCount} tracklist(s), ${summary.coversCachedCount} cover(s), ${summary.valuesUpdatedCount} value estimate(s) updated.",
                        isError = false
                    )
                }
            } catch (_: CancellationException) {
                showInfo("Batch refresh cancelled. Any CDs already processed were saved.")
            } catch (e: Exception) {
                showError("Batch refresh failed: ${e.localizedMessage ?: "Network error"}")
            } finally {
                enrichmentJob = null
            }
        }
    }

    fun exportJson(writeText: suspend (String) -> Unit) {
        runAction("Exported JSON backup successfully.") {
            val json = withContext(Dispatchers.IO) { repository.exportJson() }
            withContext(Dispatchers.IO) { writeText(json) }
        }
    }

    fun exportCsv(writeText: suspend (String) -> Unit) {
        runAction("Exported CSV spreadsheet successfully.") {
            val csv = withContext(Dispatchers.IO) { repository.exportCsv() }
            withContext(Dispatchers.IO) { writeText(csv) }
        }
    }

    fun importJson(readText: suspend () -> String) {
        viewModelScope.launch {
            _uiState.update { it.copy(isBusy = true, statusMessage = null, isError = false) }
            try {
                val content = withContext(Dispatchers.IO) { readText() }
                val result = withContext(Dispatchers.IO) {
                    repository.importJson(content, restoreMode = _uiState.value.restoreMode)
                }
                _uiState.update {
                    it.copy(
                        isBusy = false,
                        lastImportResult = result,
                        statusMessage = formatImportMessage(result),
                        isError = false
                    )
                }
            } catch (e: Exception) {
                showError("JSON import failed: ${e.localizedMessage ?: "Invalid file"}")
            }
        }
    }

    fun importCsv(readText: suspend () -> String) {
        viewModelScope.launch {
            _uiState.update { it.copy(isBusy = true, statusMessage = null, isError = false) }
            try {
                val content = withContext(Dispatchers.IO) { readText() }
                val result = withContext(Dispatchers.IO) {
                    repository.importCsv(content, restoreMode = _uiState.value.restoreMode)
                }
                _uiState.update {
                    it.copy(
                        isBusy = false,
                        lastImportResult = result,
                        statusMessage = formatImportMessage(result),
                        isError = false
                    )
                }
            } catch (e: Exception) {
                showError("CSV import failed: ${e.localizedMessage ?: "Invalid file"}")
            }
        }
    }

    private fun updateProgress(progress: DriveSyncProgress) {
        val fraction = if (progress.totalSteps > 0) {
            (progress.completedSteps.toFloat() / progress.totalSteps.toFloat()).coerceIn(0f, 1f)
        } else {
            null
        }
        _uiState.update {
            it.copy(
                progressMessage = progress.message,
                progressFraction = fraction
            )
        }
    }

    private fun runAction(successMessage: String, block: suspend () -> Unit) {
        viewModelScope.launch {
            _uiState.update { it.copy(isBusy = true, statusMessage = null, isError = false) }
            try {
                block()
                _uiState.update {
                    it.copy(isBusy = false, statusMessage = successMessage, isError = false)
                }
            } catch (e: Exception) {
                showError(e.localizedMessage ?: "Operation failed")
            }
        }
    }

    private fun formatImportMessage(result: ImportResult): String {
        return buildString {
            append("Imported ${result.importedCount} CD(s).")
            if (result.updatedCount > 0) {
                append(" Merged ${result.updatedCount} existing.")
            }
            if (result.restoredImagesCount > 0) {
                append(" Restored ${result.restoredImagesCount} image(s).")
            }
            if (result.skippedDuplicatesCount > 0) {
                append(" Skipped ${result.skippedDuplicatesCount} duplicate(s).")
            }
            if (result.failedRowsCount > 0) {
                append(" Ignored ${result.failedRowsCount} incomplete row(s).")
            }
        }
    }

    companion object {
        fun factory(repository: CdRepository): ViewModelProvider.Factory =
            object : ViewModelProvider.Factory {
                @Suppress("UNCHECKED_CAST")
                override fun <T : ViewModel> create(modelClass: Class<T>): T {
                    return BackupViewModel(repository) as T
                }
            }
    }
}
