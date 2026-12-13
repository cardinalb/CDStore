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

class StatsViewModel(
    private val repository: CdRepository
) : ViewModel() {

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

    val valueHistory: StateFlow<List<PortfolioSnapshotEntity>> = repository.observePortfolioSnapshots()
        .stateIn(
            scope = viewModelScope,
            started = SharingStarted.WhileSubscribed(5_000L),
            initialValue = emptyList()
        )

    private val _isGeneratingCollage = MutableStateFlow(false)
    val isGeneratingCollage: StateFlow<Boolean> = _isGeneratingCollage.asStateFlow()

    private val _pendingCollageUri = MutableStateFlow<Uri?>(null)
    val pendingCollageUri: StateFlow<Uri?> = _pendingCollageUri.asStateFlow()

    private val _statusBanner = MutableStateFlow<String?>(null)
    val statusBanner: StateFlow<String?> = _statusBanner.asStateFlow()

    init {
        viewModelScope.launch {
            repository.recordPortfolioSnapshotIfChanged()
        }
    }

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

    fun consumePendingCollage() {
        _pendingCollageUri.value = null
    }

    fun clearStatusBanner() {
        _statusBanner.value = null
    }

    companion object {
        fun factory(repository: CdRepository): ViewModelProvider.Factory =
            object : ViewModelProvider.Factory {
                @Suppress("UNCHECKED_CAST")
                override fun <T : ViewModel> create(modelClass: Class<T>): T {
                    return StatsViewModel(repository) as T
                }
            }
    }
}
