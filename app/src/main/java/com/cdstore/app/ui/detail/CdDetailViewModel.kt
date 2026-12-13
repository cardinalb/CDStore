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

/**
 * ViewModel backing [CdDetailScreen] for a single CD identified by [cdId].
 *
 * Exposes live Room streams for the CD record (with tracks and photos), play history, and existing
 * shelf/tag autocomplete suggestions, alongside inline mutation actions, Cover Art Archive artwork
 * enrichment, Discogs collection push and market-value refresh, and "Now Spinning" share card export.
 *
 * All Room-backed [StateFlow]s use [SharingStarted.WhileSubscribed] with a 5-second timeout so
 * upstream queries stay warm across configuration changes without leaking after navigation away.
 */
class CdDetailViewModel(
    private val repository: CdRepository,
    private val cdId: Long
) : ViewModel() {

    // Tracks whether the first emission from Room has arrived so the UI distinguishes
    // "still loading" from "CD was deleted / not found".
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

    // One-shot flag telling the screen to pop back after an undoable delete completes.
    private val _deleted = MutableStateFlow(false)
    val deleted: StateFlow<Boolean> = _deleted.asStateFlow()

    // In-flight guards for async network / image-generation actions.
    private val _isRefreshingValue = MutableStateFlow(false)
    val isRefreshingValue: StateFlow<Boolean> = _isRefreshingValue.asStateFlow()

    private val _isFetchingExtraArt = MutableStateFlow(false)
    val isFetchingExtraArt: StateFlow<Boolean> = _isFetchingExtraArt.asStateFlow()

    private val _isPushingToDiscogs = MutableStateFlow(false)
    val isPushingToDiscogs: StateFlow<Boolean> = _isPushingToDiscogs.asStateFlow()

    private val _isGeneratingCard = MutableStateFlow(false)
    val isGeneratingCard: StateFlow<Boolean> = _isGeneratingCard.asStateFlow()

    // One-shot FileProvider URI emitted when a "Now Spinning" PNG is ready to share.
    private val _pendingShareCardUri = MutableStateFlow<Uri?>(null)
    val pendingShareCardUri: StateFlow<Uri?> = _pendingShareCardUri.asStateFlow()

    private val _statusBanner = MutableStateFlow<String?>(null)
    val statusBanner: StateFlow<String?> = _statusBanner.asStateFlow()

    /** Dismisses the currently displayed transient status message / snackbar banner. */
    fun clearStatusBanner() {
        _statusBanner.value = null
    }

    /** Persists a 0–5 star rating update directly to the database. */
    fun updateRating(rating: Int) {
        viewModelScope.launch { repository.updateRating(cdId, rating) }
    }

    /** Persists the disc/media Goldmine condition grade. */
    fun updateCondition(condition: CdCondition) {
        viewModelScope.launch { repository.updateCondition(cdId, condition) }
    }

    /** Persists the jewel case / sleeve / booklet condition grade. */
    fun updateSleeveCondition(condition: CdCondition) {
        viewModelScope.launch { repository.updateSleeveCondition(cdId, condition) }
    }

    /** Updates digital rip status, format, and optional ISO date, posting a confirmation banner. */
    fun updateRipStatus(isRipped: Boolean, ripFormat: String, rippedDate: String? = null) {
        viewModelScope.launch {
            repository.updateRipStatus(cdId, isRipped, ripFormat, rippedDate)
            _statusBanner.value = if (isRipped) "Marked as ripped ($ripFormat)." else "Cleared rip status."
        }
    }

    /**
     * Fetches secondary artwork (back cover, disc face, booklet scans) from Cover Art Archive
     * using this release's MusicBrainz ID and attaches any new images to the CD's photo gallery.
     *
     * No-ops if no MusicBrainz Release ID is present or if a fetch is already in flight.
     */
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

    /** Updates the recorded purchase price, or clears it when [purchasePrice] is `null`. */
    fun updatePurchasePrice(purchasePrice: Double?) {
        viewModelScope.launch { repository.updatePurchasePrice(cdId, purchasePrice) }
    }

    /** Updates the optional ISO purchase date and store/source string. */
    fun updatePurchaseDetails(purchaseDate: String?, purchaseStore: String) {
        viewModelScope.launch { repository.updatePurchaseDetails(cdId, purchaseDate, purchaseStore) }
    }

    /** Manually sets or clears (`null`) the estimated market value. */
    fun updateEstimatedValue(value: Double?) {
        viewModelScope.launch { repository.updateEstimatedValue(cdId, value) }
    }

    /** Updates the physical shelf/storage location and posts a status confirmation banner. */
    fun updateLocation(location: String) {
        viewModelScope.launch {
            repository.updateLocation(cdId, location)
            val clean = location.trim()
            _statusBanner.value = if (clean.isEmpty()) "Cleared shelf location." else "Shelf set to \"$clean\"."
        }
    }

    /** Replaces the CD's tag list and posts a status confirmation banner. */
    fun updateTags(tags: List<String>) {
        viewModelScope.launch {
            repository.updateTags(cdId, tags)
            _statusBanner.value = "Updated tags."
        }
    }

    /** Records a borrower and optional ISO loan date, or clears loan state when [loanedTo] is blank. */
    fun updateLoan(loanedTo: String, loanedDate: String?) {
        viewModelScope.launch { repository.updateLoan(cdId, loanedTo, loanedDate) }
    }

    /** Increments play count, updates last-played timestamp, and appends a play-history log row. */
    fun recordPlay(note: String = "") {
        viewModelScope.launch {
            repository.recordPlay(cdId, note)
            _statusBanner.value = if (note.isNotBlank()) "Recorded play ($note)!" else "Recorded play!"
        }
    }

    /** Deletes a single play-history log entry and reconciles the CD's play count / last-played metadata. */
    fun deletePlayHistoryEntry(entryId: Long) {
        viewModelScope.launch {
            repository.deletePlayHistoryEntry(entryId, cdId)
            _statusBanner.value = "Removed play log entry."
        }
    }

    /**
     * Pushes this CD to the user's authenticated Discogs collection folder.
     *
     * Guarded against duplicate concurrent taps via [_isPushingToDiscogs]; reports the resulting
     * Discogs release ID or failure reason through [statusBanner].
     */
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

    /**
     * Renders a shareable "Now Spinning" PNG image card and emits its content [Uri] to
     * [pendingShareCardUri] for the screen to launch an Android share sheet.
     */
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

    /** Clears [pendingShareCardUri] after the UI launches the share intent to prevent re-triggering on recomposition. */
    fun consumePendingShareCard() {
        _pendingShareCardUri.value = null
    }

    /** Promotes a wishlist entry to an owned copy with initial condition, price, and shelf location. */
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

    /**
     * Queries Discogs marketplace statistics for this pressing and updates the local estimated value.
     *
     * If Discogs returns a price in a different currency than the user's configured app currency,
     * the repository leaves the stored estimate unchanged and this method surfaces a currency-mismatch
     * hint in [statusBanner] instead of mixing currencies.
     */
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

    /**
     * Stages an undoable deletion via [CdRepository.deleteCdForUndo] and sets [deleted] so the
     * detail screen navigates back to the collection where the Undo snackbar is hosted.
     */
    fun deleteCd() {
        viewModelScope.launch {
            repository.deleteCdForUndo(cdId)
            _deleted.value = true
        }
    }

    companion object {
        /** Creates a [ViewModelProvider.Factory] scoped to a specific [cdId]. */
        fun factory(repository: CdRepository, cdId: Long): ViewModelProvider.Factory =
            object : ViewModelProvider.Factory {
                @Suppress("UNCHECKED_CAST")
                override fun <T : ViewModel> create(modelClass: Class<T>): T {
                    return CdDetailViewModel(repository, cdId) as T
                }
            }
    }
}
