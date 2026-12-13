// Copyright 2026 Paul Shaw
// SPDX-License-Identifier: Apache-2.0

package com.cdstore.app.ui.stats

import android.net.Uri
import androidx.lifecycle.ViewModel
import androidx.lifecycle.ViewModelProvider
import androidx.lifecycle.viewModelScope
import com.cdstore.app.data.backup.CollageMode
import com.cdstore.app.data.local.PortfolioSnapshotEntity
import com.cdstore.app.data.repository.CdRepository
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.SharingStarted
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.flowOn
import kotlinx.coroutines.flow.stateIn
import kotlinx.coroutines.launch

/**
 * State holder for [StatsScreen].
 *
 * Combines lightweight CD entity rows with recent play history off the main thread to produce
 * [stats], exposes chronological portfolio snapshots for the value history chart, and coordinates
 * asynchronous 3×3 album cover collage rendering.
 */
class StatsViewModel(
    private val repository: CdRepository
) : ViewModel() {

    // Uses observeAllCdsOnly() (no track joins) combined with play history on Dispatchers.Default,
    // kept hot for 5s so brief config changes don't restart Room aggregation.
    val stats: StateFlow<CollectionStats> = combine(
        repository.observeAllCdsOnly(),
        repository.observeRecentPlayHistory()
    ) { cds, playHistory ->
        val base = CollectionStatsEngine.computeFromCds(cds)
        CollectionStatsEngine.enrichWithPlayHistory(base, playHistory)
    }
        .flowOn(Dispatchers.Default)
        .stateIn(
            scope = viewModelScope,
            started = SharingStarted.WhileSubscribed(5_000L),
            initialValue = CollectionStats()
        )

    /** Chronological portfolio spend & estimated-value snapshots rendered by the value history chart. */
    val valueHistory: StateFlow<List<PortfolioSnapshotEntity>> = repository.observePortfolioSnapshots()
        .stateIn(
            scope = viewModelScope,
            started = SharingStarted.WhileSubscribed(5_000L),
            initialValue = emptyList()
        )

    private val _isGeneratingCollage = MutableStateFlow(false)
    val isGeneratingCollage: StateFlow<Boolean> = _isGeneratingCollage.asStateFlow()

    private val _pendingCollageUri = MutableStateFlow<Uri?>(null)
    /** One-shot FileProvider URI for the generated 3×3 PNG collage, consumed via [consumePendingCollage]. */
    val pendingCollageUri: StateFlow<Uri?> = _pendingCollageUri.asStateFlow()

    private val _statusBanner = MutableStateFlow<String?>(null)
    val statusBanner: StateFlow<String?> = _statusBanner.asStateFlow()

    init {
        // Opportunistically capture a portfolio valuation snapshot when opening Stats if totals changed.
        viewModelScope.launch {
            repository.recordPortfolioSnapshotIfChanged()
        }
    }

    /**
     * Renders a shareable 3×3 PNG album cover collage for [mode] and emits its URI to [pendingCollageUri].
     * Ignores overlapping invocations while a render is already in progress.
     */
    fun generateCollage(mode: CollageMode) {
        if (_isGeneratingCollage.value) return
        viewModelScope.launch {
            _isGeneratingCollage.value = true
            _statusBanner.value = null
            try {
                val (uri, count) = repository.createShareableCollage(mode)
                _pendingCollageUri.value = uri
                _statusBanner.value = "Generated 3×3 collage ($count CDs)."
            } catch (e: Exception) {
                _statusBanner.value = "Could not create collage: ${e.localizedMessage ?: "unknown error"}"
            } finally {
                _isGeneratingCollage.value = false
            }
        }
    }

    /** Clears [pendingCollageUri] after [StatsScreen] launches the Android share chooser. */
    fun consumePendingCollage() {
        _pendingCollageUri.value = null
    }

    fun clearStatusBanner() {
        _statusBanner.value = null
    }

    companion object {
        /** Creates a [ViewModelProvider.Factory] injecting [repository]. */
        fun factory(repository: CdRepository): ViewModelProvider.Factory =
            object : ViewModelProvider.Factory {
                @Suppress("UNCHECKED_CAST")
                override fun <T : ViewModel> create(modelClass: Class<T>): T {
                    return StatsViewModel(repository) as T
                }
            }
    }
}
