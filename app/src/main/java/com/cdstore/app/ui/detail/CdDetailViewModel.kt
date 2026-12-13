// Copyright 2026 Paul Shaw
// SPDX-License-Identifier: Apache-2.0

package com.cdstore.app.ui.detail

import android.net.Uri
import androidx.lifecycle.ViewModel
import androidx.lifecycle.ViewModelProvider
import androidx.lifecycle.viewModelScope
import com.cdstore.app.data.local.CdCondition
import com.cdstore.app.data.local.CdWithTracks
import com.cdstore.app.data.local.PlayHistoryEntity
import com.cdstore.app.data.repository.CdRepository
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.SharingStarted
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.onEach
import kotlinx.coroutines.flow.stateIn
import kotlinx.coroutines.launch

class CdDetailViewModel(
    private val repository: CdRepository,
    private val cdId: Long
) : ViewModel() {

    private val _isLoaded = MutableStateFlow(false)
    val isLoaded: StateFlow<Boolean> = _isLoaded.asStateFlow()

    val cdWithTracks: StateFlow<CdWithTracks?> = repository.observeCdById(cdId)
        .onEach { _isLoaded.value = true }
        .stateIn(
            scope = viewModelScope,
            started = SharingStarted.WhileSubscribed(5_000L),
            initialValue = null
        )

    val existingLocations: StateFlow<List<String>> = repository.observeDistinctLocations()
        .stateIn(viewModelScope, SharingStarted.WhileSubscribed(5_000L), emptyList())

    val existingTags: StateFlow<List<String>> = repository.observeDistinctTags()
        .stateIn(viewModelScope, SharingStarted.WhileSubscribed(5_000L), emptyList())

    val playHistory: StateFlow<List<PlayHistoryEntity>> = repository.observePlayHistoryForCd(cdId)
        .stateIn(
            scope = viewModelScope,
            started = SharingStarted.WhileSubscribed(5_000L),
            initialValue = emptyList()
        )

    private val _deleted = MutableStateFlow(false)
    val deleted: StateFlow<Boolean> = _deleted.asStateFlow()

    private val _isRefreshingValue = MutableStateFlow(false)
    val isRefreshingValue: StateFlow<Boolean> = _isRefreshingValue.asStateFlow()

    private val _isFetchingExtraArt = MutableStateFlow(false)
    val isFetchingExtraArt: StateFlow<Boolean> = _isFetchingExtraArt.asStateFlow()

    private val _isPushingToDiscogs = MutableStateFlow(false)
    val isPushingToDiscogs: StateFlow<Boolean> = _isPushingToDiscogs.asStateFlow()

    private val _isGeneratingCard = MutableStateFlow(false)
    val isGeneratingCard: StateFlow<Boolean> = _isGeneratingCard.asStateFlow()

    private val _pendingShareCardUri = MutableStateFlow<Uri?>(null)
    val pendingShareCardUri: StateFlow<Uri?> = _pendingShareCardUri.asStateFlow()

    private val _statusBanner = MutableStateFlow<String?>(null)
    val statusBanner: StateFlow<String?> = _statusBanner.asStateFlow()

    fun clearStatusBanner() {
        _statusBanner.value = null
    }

    fun updateRating(rating: Int) {
        viewModelScope.launch { repository.updateRating(cdId, rating) }
    }

    fun updateCondition(condition: CdCondition) {
        viewModelScope.launch { repository.updateCondition(cdId, condition) }
    }

    fun updateSleeveCondition(condition: CdCondition) {
        viewModelScope.launch { repository.updateSleeveCondition(cdId, condition) }
    }

    fun updateRipStatus(isRipped: Boolean, ripFormat: String, rippedDate: String? = null) {
        viewModelScope.launch {
            repository.updateRipStatus(cdId, isRipped, ripFormat, rippedDate)
            _statusBanner.value = if (isRipped) "Marked as ripped ($ripFormat)." else "Cleared rip status."
        }
    }

    fun fetchExtraCoverArt() {
        val mbid = cdWithTracks.value?.cd?.musicBrainzReleaseId?.takeIf(String::isNotBlank) ?: return
        if (_isFetchingExtraArt.value) return
        viewModelScope.launch {
            _isFetchingExtraArt.value = true
            _statusBanner.value = null
            val result = repository.fetchAndAttachExtraArtwork(cdId, mbid)
            _isFetchingExtraArt.value = false
            result.fold(
                onSuccess = { count ->
                    _statusBanner.value = if (count > 0) {
                        "Downloaded $count extra artwork image(s) from Cover Art Archive."
                    } else {
                        "No back cover or disc artwork found on Cover Art Archive for this pressing."
                    }
                },
                onFailure = { err ->
                    _statusBanner.value = err.localizedMessage ?: "Failed to fetch extra artwork"
                }
            )
        }
    }

    fun updatePurchasePrice(purchasePrice: Double?) {
        viewModelScope.launch { repository.updatePurchasePrice(cdId, purchasePrice) }
    }

    fun updatePurchaseDetails(purchaseDate: String?, purchaseStore: String) {
        viewModelScope.launch { repository.updatePurchaseDetails(cdId, purchaseDate, purchaseStore) }
    }

    fun updateEstimatedValue(value: Double?) {
        viewModelScope.launch { repository.updateEstimatedValue(cdId, value) }
    }

    fun updateLocation(location: String) {
        viewModelScope.launch {
            repository.updateLocation(cdId, location)
            val clean = location.trim()
            _statusBanner.value = if (clean.isEmpty()) "Cleared shelf location." else "Shelf set to \"$clean\"."
        }
    }

    fun updateTags(tags: List<String>) {
        viewModelScope.launch {
            repository.updateTags(cdId, tags)
            _statusBanner.value = "Updated tags."
        }
    }

    fun updateLoan(loanedTo: String, loanedDate: String?) {
        viewModelScope.launch { repository.updateLoan(cdId, loanedTo, loanedDate) }
    }

    fun recordPlay(note: String = "") {
        viewModelScope.launch {
            repository.recordPlay(cdId, note)
            _statusBanner.value = if (note.isNotBlank()) "Recorded play ($note)!" else "Recorded play!"
        }
    }

    fun deletePlayHistoryEntry(entryId: Long) {
        viewModelScope.launch {
            repository.deletePlayHistoryEntry(entryId, cdId)
            _statusBanner.value = "Removed play log entry."
        }
    }

    fun pushToDiscogsCollection() {
        val cd = cdWithTracks.value?.cd ?: return
        if (_isPushingToDiscogs.value) return
        viewModelScope.launch {
            _isPushingToDiscogs.value = true
            _statusBanner.value = null
            val result = repository.pushCdToDiscogsCollection(cd)
            _isPushingToDiscogs.value = false
            result.fold(
                onSuccess = { releaseId ->
                    _statusBanner.value = "Added to your Discogs collection (Release #$releaseId)."
                },
                onFailure = { err ->
                    _statusBanner.value = err.localizedMessage ?: "Failed to push to Discogs"
                }
            )
        }
    }

    fun generateNowSpinningCard() {
        if (_isGeneratingCard.value) return
        viewModelScope.launch {
            _isGeneratingCard.value = true
            _statusBanner.value = null
            try {
                val uri = repository.createShareableNowSpinningCard(cdId)
                _pendingShareCardUri.value = uri
            } catch (e: Exception) {
                _statusBanner.value = "Could not build share card: ${e.localizedMessage ?: "error"}"
            } finally {
                _isGeneratingCard.value = false
            }
        }
    }

    fun consumePendingShareCard() {
        _pendingShareCardUri.value = null
    }

    fun moveWishlistToCollection(
        condition: CdCondition,
        purchasePrice: Double?,
        location: String
    ) {
        viewModelScope.launch {
            repository.moveWishlistToCollection(
                id = cdId,
                condition = condition,
                purchasePrice = purchasePrice,
                purchaseDate = null,
                location = location
            )
            _statusBanner.value = "Moved to your collection!"
        }
    }

    fun refreshDiscogsMarketValue() {
        val cd = cdWithTracks.value?.cd ?: return
        viewModelScope.launch {
            _isRefreshingValue.value = true
            _statusBanner.value = null
            val result = repository.refreshDiscogsEstimatedValue(cd)
            _isRefreshingValue.value = false
            result.fold(
                onSuccess = { est ->
                    _statusBanner.value = when {
                        est == null -> "No Discogs market pricing available for this release."
                        est.currencyMismatch -> "Discogs returned ${est.estimatedValue} ${est.currencyCode}, which does not match your app currency. Align your Discogs marketplace currency or app currency in Settings."
                        else -> "Updated market estimate from Discogs (${est.currencyCode})."
                    }
                },
                onFailure = { err ->
                    _statusBanner.value = err.localizedMessage ?: "Failed to fetch Discogs value"
                }
            )
        }
    }

    fun deleteCd() {
        viewModelScope.launch {
            repository.deleteCdForUndo(cdId)
            _deleted.value = true
        }
    }

    companion object {
        fun factory(repository: CdRepository, cdId: Long): ViewModelProvider.Factory =
            object : ViewModelProvider.Factory {
                @Suppress("UNCHECKED_CAST")
                override fun <T : ViewModel> create(modelClass: Class<T>): T {
                    return CdDetailViewModel(repository, cdId) as T
                }
            }
    }
}
