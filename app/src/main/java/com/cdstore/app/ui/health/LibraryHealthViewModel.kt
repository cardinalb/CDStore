// Copyright 2026 Paul Shaw
// SPDX-License-Identifier: Apache-2.0

package com.cdstore.app.ui.health

import androidx.lifecycle.ViewModel
import androidx.lifecycle.ViewModelProvider
import androidx.lifecycle.viewModelScope
import com.cdstore.app.data.local.AppPreferences
import com.cdstore.app.data.repository.CdRepository
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.SharingStarted
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.flowOn
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.flow.stateIn
import kotlinx.coroutines.launch

class LibraryHealthViewModel(
    private val repository: CdRepository,
    private val appPreferences: AppPreferences
) : ViewModel() {

    val report: StateFlow<LibraryHealthReport> = repository.observeAllSummaries()
        .map { summaries ->
            LibraryHealthEngine.analyze(
                summaries = summaries,
                overdueLoanDays = appPreferences.getLoanReminderDays()
            )
        }
        .flowOn(Dispatchers.Default)
        .stateIn(
            scope = viewModelScope,
            started = SharingStarted.WhileSubscribed(5_000L),
            initialValue = LibraryHealthReport()
        )

    val existingLocations: StateFlow<List<String>> = repository.observeDistinctLocations()
        .stateIn(viewModelScope, SharingStarted.WhileSubscribed(5_000L), emptyList())

    private val _isEnriching = MutableStateFlow(false)
    val isEnriching: StateFlow<Boolean> = _isEnriching.asStateFlow()

    private val _statusMessage = MutableStateFlow<String?>(null)
    val statusMessage: StateFlow<String?> = _statusMessage.asStateFlow()

    private var enrichJob: Job? = null

    fun autoFillMissingMetadata() {
        if (_isEnriching.value) return
        enrichJob = viewModelScope.launch {
            _isEnriching.value = true
            _statusMessage.value = "Looking up missing covers, genres & tracklists..."
            try {
                val summary = repository.batchRefreshMetadataAndValues(
                    refreshMetadata = true,
                    refreshValues = false,
                    onProgress = { p -> _statusMessage.value = p.message }
                )
                _statusMessage.value = "Updated ${summary.metadataUpdatedCount} CD(s), added ${summary.tracksAddedCount} tracklist(s), cached ${summary.coversCachedCount} cover(s)."
            } catch (_: CancellationException) {
                _statusMessage.value = "Auto-fill cancelled. Already-fetched items were saved."
            } catch (e: Exception) {
                _statusMessage.value = "Refresh failed: ${e.localizedMessage ?: "network error"}"
            } finally {
                _isEnriching.value = false
                enrichJob = null
            }
        }
    }

    fun cancelAutoFill() {
        enrichJob?.cancel()
        enrichJob = null
    }

    fun mergeDuplicateGroup(primaryId: Long, duplicateIds: List<Long>) {
        viewModelScope.launch {
            try {
                val result = repository.mergeDuplicateCds(primaryId, duplicateIds)
                _statusMessage.value = buildString {
                    append("Merged ${result.mergedCount} duplicate copy(s) into primary CD.")
                    if (result.photosCombined > 0) {
                        append(" Combined ${result.photosCombined} photo(s).")
                    }
                }
            } catch (e: Exception) {
                _statusMessage.value = "Merge failed: ${e.localizedMessage ?: "unknown error"}"
            }
        }
    }

    fun markLoanReturned(cdId: Long) {
        viewModelScope.launch {
            repository.updateLoan(cdId, "", null)
            _statusMessage.value = "Marked CD loan as returned."
        }
    }

    fun assignShelfToMissing(cdIds: List<Long>, location: String) {
        val clean = location.trim()
        if (cdIds.isEmpty() || clean.isEmpty()) return
        viewModelScope.launch {
            repository.bulkUpdateLocation(cdIds, clean)
            _statusMessage.value = "Assigned ${cdIds.size} CD(s) to \"$clean\"."
        }
    }

    fun showStatus(message: String) {
        _statusMessage.value = message
    }

    fun clearStatus() {
        _statusMessage.value = null
    }

    companion object {
        fun factory(
            repository: CdRepository,
            appPreferences: AppPreferences
        ): ViewModelProvider.Factory = object : ViewModelProvider.Factory {
            @Suppress("UNCHECKED_CAST")
            override fun <T : ViewModel> create(modelClass: Class<T>): T {
                return LibraryHealthViewModel(repository, appPreferences) as T
            }
        }
    }
}
