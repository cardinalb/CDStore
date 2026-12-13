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

/**
 * ViewModel for [LibraryHealthScreen].
 *
 * Streams a reactive [LibraryHealthReport] computed off the main thread by [LibraryHealthEngine],
 * and exposes cancellable foreground metadata enrichment along with duplicate merge, loan return,
 * and bulk shelf-assignment actions.
 */
class LibraryHealthViewModel(
    private val repository: CdRepository,
    private val appPreferences: AppPreferences
) : ViewModel() {

    /**
     * Live catalog audit report recomputed on [Dispatchers.Default] whenever the collection changes,
     * keeping duplicate normalization and loan-date parsing off the UI thread.
     */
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

    /**
     * Runs foreground batch lookup for missing covers, genres, and tracklists (without refreshing
     * market valuations). Each CD is persisted incrementally, so cancellation preserves work done so far.
     */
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
                // Report graceful cancellation to the user rather than treating it as a network error
                _statusMessage.value = "Auto-fill cancelled. Already-fetched items were saved."
            } catch (e: Exception) {
                _statusMessage.value = "Refresh failed: ${e.localizedMessage ?: "network error"}"
            } finally {
                _isEnriching.value = false
                enrichJob = null
            }
        }
    }

    /** Cancels an active foreground [autoFillMissingMetadata] run; already-saved CDs remain intact. */
    fun cancelAutoFill() {
        enrichJob?.cancel()
        enrichJob = null
    }

    /** Consolidates [duplicateIds] into [primaryId], combining play history, tags, notes, and photos. */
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

    /** Clears borrower metadata on an overdue loaned CD. */
    fun markLoanReturned(cdId: Long) {
        viewModelScope.launch {
            repository.updateLoan(cdId, "", null)
            _statusMessage.value = "Marked CD loan as returned."
        }
    }

    /** Applies a trimmed shelf/location label to all specified CDs currently missing a location. */
    fun assignShelfToMissing(cdIds: List<Long>, location: String) {
        val clean = location.trim()
        if (cdIds.isEmpty() || clean.isEmpty()) return
        viewModelScope.launch {
            repository.bulkUpdateLocation(cdIds, clean)
            _statusMessage.value = "Assigned ${cdIds.size} CD(s) to \"$clean\"."
        }
    }

    /** Displays a transient status banner message (e.g., after scheduling WorkManager enrichment). */
    fun showStatus(message: String) {
        _statusMessage.value = message
    }

    /** Dismisses the current status banner message. */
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
