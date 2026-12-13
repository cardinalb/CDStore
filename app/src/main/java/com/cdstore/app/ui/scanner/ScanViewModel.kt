// Copyright 2026 Paul Shaw
// SPDX-License-Identifier: Apache-2.0

package com.cdstore.app.ui.scanner

import androidx.lifecycle.ViewModel
import androidx.lifecycle.ViewModelProvider
import androidx.lifecycle.viewModelScope
import com.cdstore.app.data.local.CdCondition
import com.cdstore.app.data.local.CdEntity
import com.cdstore.app.data.local.PendingScanEntity
import com.cdstore.app.data.remote.BarcodeUtils
import com.cdstore.app.data.remote.CdLookupDetails
import com.cdstore.app.data.remote.ReleaseSearchCandidate
import com.cdstore.app.data.repository.CdRepository
import com.cdstore.app.data.repository.OfflineEnqueueOutcome
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.SharingStarted
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.stateIn
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch

enum class ScanFeedbackKind {
    SUCCESS,
    DUPLICATE,
    ERROR
}

data class ScanFeedbackEvent(
    val id: Int,
    val kind: ScanFeedbackKind
)

sealed interface QuickCheckMatch {
    data class Owned(val cd: CdEntity) : QuickCheckMatch
    data class OnWishlist(val cd: CdEntity) : QuickCheckMatch
}

data class BatchAddedItem(
    val cdId: Long,
    val title: String,
    val artist: String,
    val barcode: String,
    val wasWishlistPromotion: Boolean = false,
    val previousCondition: CdCondition = CdCondition.UNSPECIFIED,
    val previousLocation: String = ""
)

data class BatchReviewItem(
    val barcode: String,
    val reason: String,
    val candidates: List<ReleaseSearchCandidate> = emptyList()
)

sealed interface ScanUiStep {
    data object Scanning : ScanUiStep
    data class LookingUp(val queryLabel: String, val message: String) : ScanUiStep
    data class DuplicateDetected(
        val barcode: String,
        val existingCopies: List<CdEntity>
    ) : ScanUiStep
    data class WishlistMatch(
        val barcode: String,
        val wishlistCopies: List<CdEntity>
    ) : ScanUiStep
    data class MultipleMatches(
        val queryLabel: String,
        val barcodeForSave: String,
        val candidates: List<ReleaseSearchCandidate>,
        val ownedMbids: Set<String>,
        val duplicateCopies: List<CdEntity>
    ) : ScanUiStep
    data class NotFound(val queryLabel: String, val barcodeForManual: String) : ScanUiStep
    data class Error(
        val queryLabel: String,
        val barcodeForManual: String,
        val message: String,
        val catalogNumberForRetry: String = ""
    ) : ScanUiStep
}

data class ScanUiState(
    val step: ScanUiStep = ScanUiStep.Scanning,
    val inputMode: ScannerInputMode = ScannerInputMode.BARCODE,
    val defaultWishlist: Boolean = false,
    val torchEnabled: Boolean = false,
    val isBatchMode: Boolean = false,
    val isOfflineQueueMode: Boolean = false,
    val isSyncingOfflineQueue: Boolean = false,
    val batchDefaultCondition: CdCondition = CdCondition.VERY_GOOD_PLUS,
    val batchDefaultLocation: String = "",
    val batchBusy: Boolean = false,
    val batchStatusBanner: String? = null,
    val lastQuickCheckMatch: QuickCheckMatch? = null,
    val batchAddedItems: List<BatchAddedItem> = emptyList(),
    val batchReviewQueue: List<BatchReviewItem> = emptyList(),
    val feedbackEvent: ScanFeedbackEvent? = null,
    val ocrCandidates: List<String> = emptyList(),
    val resolvedDraft: CdLookupDetails? = null,
    val returnToScannerAfterDraft: Boolean = false
)

class ScanViewModel(
    private val repository: CdRepository,
    initialWishlist: Boolean = false
) : ViewModel() {

    private val _uiState = MutableStateFlow(ScanUiState(defaultWishlist = initialWishlist))
    val uiState: StateFlow<ScanUiState> = _uiState.asStateFlow()

    val existingLocations: StateFlow<List<String>> = repository.observeDistinctLocations()
        .stateIn(viewModelScope, SharingStarted.WhileSubscribed(5_000L), emptyList())

    val pendingScans: StateFlow<List<PendingScanEntity>> = repository.observePendingScans()
        .stateIn(viewModelScope, SharingStarted.WhileSubscribed(5_000L), emptyList())

    private var lastProcessedBarcode: String? = null
    private var lastProcessedTimeMs: Long = 0L
    private var activePendingScanId: Long? = null
    private var activeBatchReviewBarcode: String? = null

    private fun nextFeedback(current: ScanFeedbackEvent?, kind: ScanFeedbackKind): ScanFeedbackEvent =
        ScanFeedbackEvent(id = (current?.id ?: 0) + 1, kind = kind)

    fun toggleTorch() {
        _uiState.update { it.copy(torchEnabled = !it.torchEnabled) }
    }

    fun setInputMode(mode: ScannerInputMode) {
        _uiState.update {
            it.copy(
                inputMode = mode,
                ocrCandidates = if (mode == ScannerInputMode.BARCODE) emptyList() else it.ocrCandidates,
                isBatchMode = if (mode == ScannerInputMode.SPINE_OCR) false else it.isBatchMode,
                isOfflineQueueMode = if (mode == ScannerInputMode.SPINE_OCR) false else it.isOfflineQueueMode,
                lastQuickCheckMatch = null
            )
        }
    }

    fun toggleBatchMode() {
        _uiState.update {
            val nextBatch = !it.isBatchMode
            it.copy(
                isBatchMode = nextBatch,
                isOfflineQueueMode = if (nextBatch) false else it.isOfflineQueueMode,
                inputMode = if (nextBatch) ScannerInputMode.BARCODE else it.inputMode,
                lastQuickCheckMatch = null,
                batchStatusBanner = if (nextBatch) "Batch scan active — scan CDs continuously" else null
            )
        }
    }

    fun toggleOfflineQueueMode() {
        _uiState.update {
            val nextOffline = !it.isOfflineQueueMode
            it.copy(
                isOfflineQueueMode = nextOffline,
                isBatchMode = if (nextOffline) false else it.isBatchMode,
                inputMode = if (nextOffline) ScannerInputMode.BARCODE else it.inputMode,
                lastQuickCheckMatch = null,
                batchStatusBanner = if (nextOffline) {
                    "Offline Queue active — barcodes save locally & resolve when back online"
                } else {
                    null
                }
            )
        }
    }

    fun clearQuickCheckMatch() {
        _uiState.update { it.copy(lastQuickCheckMatch = null) }
    }

    fun queueBarcodeOffline(rawBarcode: String, onQueued: () -> Unit = {}) {
        val cleaned = BarcodeUtils.sanitize(rawBarcode)
        if (cleaned.isEmpty()) return
        viewModelScope.launch {
            val outcome = repository.enqueueOfflineBarcode(
                rawBarcode = cleaned,
                defaultCondition = _uiState.value.batchDefaultCondition,
                defaultLocation = _uiState.value.batchDefaultLocation
            )
            val (banner, quickMatch, feedbackKind) = when (outcome) {
                is OfflineEnqueueOutcome.Queued -> {
                    onQueued()
                    Triple(
                        "Queued offline: ${outcome.barcode} (auto-resolves when online)",
                        null,
                        ScanFeedbackKind.SUCCESS
                    )
                }
                is OfflineEnqueueOutcome.AlreadyQueued -> Triple(
                    "Already in offline queue: ${outcome.barcode}",
                    null,
                    ScanFeedbackKind.DUPLICATE
                )
                is OfflineEnqueueOutcome.AlreadyOwned -> Triple(
                    "Already owned: ${outcome.existing.title}",
                    QuickCheckMatch.Owned(outcome.existing),
                    ScanFeedbackKind.DUPLICATE
                )
                is OfflineEnqueueOutcome.OnWishlist -> Triple(
                    "On your Wishlist: ${outcome.existing.title}!",
                    QuickCheckMatch.OnWishlist(outcome.existing),
                    ScanFeedbackKind.DUPLICATE
                )
            }
            _uiState.update {
                it.copy(
                    step = ScanUiStep.Scanning,
                    batchStatusBanner = banner,
                    lastQuickCheckMatch = quickMatch,
                    feedbackEvent = nextFeedback(it.feedbackEvent, feedbackKind)
                )
            }
        }
    }

    fun resolveOfflineQueueNow() {
        if (_uiState.value.isSyncingOfflineQueue) return
        viewModelScope.launch {
            _uiState.update {
                it.copy(
                    isSyncingOfflineQueue = true,
                    batchStatusBanner = "Resolving queued barcodes..."
                )
            }
            val summary = repository.processOfflineScanQueue { p ->
                _uiState.update { it.copy(batchStatusBanner = p.message) }
            }
            val msg = buildString {
                append("Queue sync done: ${summary.autoAddedCount} added")
                if (summary.needsReviewCount > 0) append(", ${summary.needsReviewCount} to review")
                if (summary.notFoundCount > 0) append(", ${summary.notFoundCount} not found")
                if (summary.failedCount > 0) append(", ${summary.failedCount} still offline")
            }
            _uiState.update {
                it.copy(
                    isSyncingOfflineQueue = false,
                    batchStatusBanner = msg
                )
            }
        }
    }

    /**
     * Opens a queued offline barcode for immediate lookup WITHOUT removing it from the queue yet.
     * It is removed only once the user resolves/saves it or explicitly dismisses it.
     */
    fun openPendingScanForLookup(scan: PendingScanEntity) {
        activePendingScanId = scan.id
        activeBatchReviewBarcode = null
        checkAndLookupBarcode(scan.barcode, bypassDuplicatePause = false)
    }

    fun dismissPendingScan(id: Long) {
        if (activePendingScanId == id) activePendingScanId = null
        viewModelScope.launch { repository.removePendingScan(id) }
    }

    fun updateBatchDefaults(condition: CdCondition, location: String) {
        _uiState.update {
            it.copy(
                batchDefaultCondition = condition,
                batchDefaultLocation = location.trim()
            )
        }
    }

    fun onOcrLinesDetected(rawLines: List<String>) {
        if (_uiState.value.step !is ScanUiStep.Scanning || _uiState.value.inputMode != ScannerInputMode.SPINE_OCR) return
        val extracted = CatalogNumberExtractor.extractCandidates(rawLines)
        if (extracted.isNotEmpty()) {
            _uiState.update { state ->
                val merged = (extracted + state.ocrCandidates).distinct().take(8)
                state.copy(ocrCandidates = merged)
            }
        }
    }

    fun clearOcrCandidates() {
        _uiState.update { it.copy(ocrCandidates = emptyList()) }
    }

    fun lookupCatalogNumber(catNo: String) {
        val clean = catNo.trim()
        if (clean.length < 2) return
        activePendingScanId = null
        activeBatchReviewBarcode = null
        viewModelScope.launch {
            _uiState.update {
                it.copy(
                    step = ScanUiStep.LookingUp(
                        queryLabel = clean,
                        message = "Looking up catalog # \"$clean\"..."
                    )
                )
            }
            val result = repository.lookupByCatalogNumber(clean)
            handleLookupResult(
                result = result,
                queryLabel = "Catalog # $clean",
                barcodeForSave = "",
                catalogNumberForRetry = clean,
                duplicates = emptyList()
            )
        }
    }

    fun onBarcodeScanned(rawBarcode: String): Boolean {
        val state = _uiState.value
        if (state.step !is ScanUiStep.Scanning) return false
        if (state.isBatchMode && state.batchBusy) return false

        val cleaned = BarcodeUtils.sanitize(rawBarcode)
        if (cleaned.length < 6) return false

        val now = System.currentTimeMillis()
        if (cleaned == lastProcessedBarcode && now - lastProcessedTimeMs < 3_000L) {
            return false
        }
        lastProcessedBarcode = cleaned
        lastProcessedTimeMs = now

        when {
            state.isOfflineQueueMode -> queueBarcodeOffline(cleaned)
            state.isBatchMode -> handleBatchBarcode(cleaned)
            else -> {
                _uiState.update { it.copy(feedbackEvent = nextFeedback(it.feedbackEvent, ScanFeedbackKind.SUCCESS)) }
                checkAndLookupBarcode(cleaned, bypassDuplicatePause = false)
            }
        }
        return true
    }

    fun onManualBarcodeSubmitted(rawBarcode: String) {
        val cleaned = BarcodeUtils.sanitize(rawBarcode)
        if (cleaned.isEmpty()) return
        when {
            _uiState.value.isOfflineQueueMode -> queueBarcodeOffline(cleaned)
            _uiState.value.isBatchMode -> handleBatchBarcode(cleaned)
            else -> checkAndLookupBarcode(cleaned, bypassDuplicatePause = false)
        }
    }

    fun proceedWithLookupDespiteDuplicate(barcode: String) {
        checkAndLookupBarcode(barcode, bypassDuplicatePause = true)
    }

    fun moveWishlistItemToCollection(
        cdId: Long,
        condition: CdCondition,
        purchasePrice: Double?,
        location: String
    ) {
        val pendingIdToClear = activePendingScanId
        activePendingScanId = null
        viewModelScope.launch {
            repository.moveWishlistToCollection(
                id = cdId,
                condition = condition,
                purchasePrice = purchasePrice,
                purchaseDate = null,
                location = location
            )
            if (pendingIdToClear != null) {
                repository.removePendingScan(pendingIdToClear)
            }
            _uiState.update { it.copy(lastQuickCheckMatch = null) }
            resumeScanning()
        }
    }

    /**
     * Safely undoes the last batch action: reverts wishlist promotions back to Wishlist
     * instead of permanently deleting pre-existing wishlist CDs.
     */
    fun undoLastBatchAdd() {
        val last = _uiState.value.batchAddedItems.firstOrNull() ?: return
        viewModelScope.launch {
            if (last.wasWishlistPromotion) {
                repository.revertWishlistPromotion(
                    id = last.cdId,
                    previousCondition = last.previousCondition,
                    previousLocation = last.previousLocation
                )
            } else {
                repository.deleteCd(last.cdId)
            }
            _uiState.update { state ->
                state.copy(
                    batchAddedItems = state.batchAddedItems.drop(1),
                    batchStatusBanner = if (last.wasWishlistPromotion) {
                        "Returned to Wishlist: ${last.title}"
                    } else {
                        "Undid: ${last.title}"
                    }
                )
            }
        }
    }

    /**
     * Opens a queued batch review item WITHOUT removing it from the review queue yet,
     * so backing out or encountering a network hiccup never loses it.
     */
    fun openBatchReviewItem(item: BatchReviewItem) {
        activeBatchReviewBarcode = item.barcode
        activePendingScanId = null
        _uiState.update { state ->
            val nextStep = if (item.candidates.isNotEmpty()) {
                ScanUiStep.MultipleMatches(
                    queryLabel = item.barcode,
                    barcodeForSave = item.barcode,
                    candidates = item.candidates,
                    ownedMbids = emptySet(),
                    duplicateCopies = emptyList()
                )
            } else {
                ScanUiStep.NotFound(queryLabel = item.barcode, barcodeForManual = item.barcode)
            }
            state.copy(step = nextStep)
        }
    }

    fun dismissBatchReviewItem(barcode: String) {
        if (activeBatchReviewBarcode == barcode) activeBatchReviewBarcode = null
        _uiState.update { state ->
            state.copy(batchReviewQueue = state.batchReviewQueue.filterNot { it.barcode == barcode })
        }
    }

    fun selectCandidate(candidate: ReleaseSearchCandidate, scannedBarcode: String) {
        viewModelScope.launch {
            _uiState.update {
                it.copy(
                    step = ScanUiStep.LookingUp(
                        queryLabel = scannedBarcode.ifBlank { candidate.title },
                        message = "Loading tracklist & artwork for \"${candidate.title}\"..."
                    )
                )
            }
            val result = repository.fetchCandidateDetails(
                candidate = candidate,
                fallbackBarcode = scannedBarcode
            )
            result.fold(
                onSuccess = { details ->
                    val shouldReturnToScanner = activeBatchReviewBarcode != null ||
                        activePendingScanId != null ||
                        _uiState.value.isBatchMode
                    _uiState.update {
                        it.copy(
                            resolvedDraft = details,
                            returnToScannerAfterDraft = shouldReturnToScanner
                        )
                    }
                },
                onFailure = { err ->
                    _uiState.update {
                        it.copy(
                            feedbackEvent = nextFeedback(it.feedbackEvent, ScanFeedbackKind.ERROR),
                            step = ScanUiStep.Error(
                                queryLabel = scannedBarcode,
                                barcodeForManual = scannedBarcode,
                                message = err.localizedMessage ?: "Failed to load release details"
                            )
                        )
                    }
                }
            )
        }
    }

    fun consumeResolvedDraft() {
        val pendingId = activePendingScanId
        val reviewBarcode = activeBatchReviewBarcode
        activePendingScanId = null
        activeBatchReviewBarcode = null
        if (pendingId != null) {
            viewModelScope.launch { repository.removePendingScan(pendingId) }
        }
        _uiState.update { state ->
            state.copy(
                resolvedDraft = null,
                returnToScannerAfterDraft = false,
                step = ScanUiStep.Scanning,
                batchReviewQueue = if (reviewBarcode != null) {
                    state.batchReviewQueue.filterNot { it.barcode == reviewBarcode }
                } else {
                    state.batchReviewQueue
                }
            )
        }
    }

    fun resumeScanning() {
        lastProcessedBarcode = null
        activePendingScanId = null
        activeBatchReviewBarcode = null
        _uiState.update { it.copy(step = ScanUiStep.Scanning, resolvedDraft = null, returnToScannerAfterDraft = false) }
    }

    fun onCameraError(message: String) {
        if (_uiState.value.step is ScanUiStep.Scanning) {
            _uiState.update {
                it.copy(
                    feedbackEvent = nextFeedback(it.feedbackEvent, ScanFeedbackKind.ERROR),
                    step = ScanUiStep.Error(queryLabel = "", barcodeForManual = "", message = message)
                )
            }
        }
    }

    private fun handleBatchBarcode(barcode: String) {
        viewModelScope.launch {
            _uiState.update {
                it.copy(batchBusy = true, batchStatusBanner = "Looking up $barcode...", lastQuickCheckMatch = null)
            }
            val matches = repository.findDuplicatesByBarcode(barcode)
            val owned = matches.filter { !it.isWishlist }
            if (owned.isNotEmpty()) {
                val existing = owned.first()
                _uiState.update {
                    it.copy(
                        batchBusy = false,
                        lastQuickCheckMatch = QuickCheckMatch.Owned(existing),
                        feedbackEvent = nextFeedback(it.feedbackEvent, ScanFeedbackKind.DUPLICATE),
                        batchStatusBanner = "Already owned: ${existing.title} (${existing.artist})"
                    )
                }
                return@launch
            }
            val wishlist = matches.filter { it.isWishlist }
            if (wishlist.isNotEmpty() && !_uiState.value.defaultWishlist) {
                val wish = wishlist.first()
                val prevCondition = wish.condition
                val prevLocation = wish.location
                repository.moveWishlistToCollection(
                    id = wish.id,
                    condition = _uiState.value.batchDefaultCondition,
                    purchasePrice = wish.purchasePrice,
                    purchaseDate = null,
                    location = _uiState.value.batchDefaultLocation
                )
                _uiState.update { state ->
                    state.copy(
                        batchBusy = false,
                        batchAddedItems = listOf(
                            BatchAddedItem(
                                cdId = wish.id,
                                title = wish.title,
                                artist = wish.artist,
                                barcode = barcode,
                                wasWishlistPromotion = true,
                                previousCondition = prevCondition,
                                previousLocation = prevLocation
                            )
                        ) + state.batchAddedItems,
                        feedbackEvent = nextFeedback(state.feedbackEvent, ScanFeedbackKind.SUCCESS),
                        batchStatusBanner = "Moved from Wishlist: ${wish.title}"
                    )
                }
                return@launch
            }

            val searchResult = repository.lookupByBarcode(barcode)
            searchResult.fold(
                onSuccess = { candidates ->
                    when {
                        candidates.isEmpty() -> {
                            _uiState.update { state ->
                                state.copy(
                                    batchBusy = false,
                                    feedbackEvent = nextFeedback(state.feedbackEvent, ScanFeedbackKind.ERROR),
                                    batchReviewQueue = state.batchReviewQueue + BatchReviewItem(
                                        barcode = barcode,
                                        reason = "Not found in catalog"
                                    ),
                                    batchStatusBanner = "Not found — added $barcode to review queue"
                                )
                            }
                        }
                        candidates.size == 1 -> {
                            val detailsResult = repository.fetchCandidateDetails(candidates.first(), barcode)
                            detailsResult.fold(
                                onSuccess = { details ->
                                    val savedId = repository.saveLookupDraftQuickly(
                                        details = details,
                                        condition = _uiState.value.batchDefaultCondition,
                                        location = _uiState.value.batchDefaultLocation,
                                        isWishlist = _uiState.value.defaultWishlist
                                    )
                                    _uiState.update { state ->
                                        state.copy(
                                            batchBusy = false,
                                            batchAddedItems = listOf(
                                                BatchAddedItem(savedId, details.title, details.artist, barcode)
                                            ) + state.batchAddedItems,
                                            feedbackEvent = nextFeedback(state.feedbackEvent, ScanFeedbackKind.SUCCESS),
                                            batchStatusBanner = "Added: ${details.title} — ${details.artist}"
                                        )
                                    }
                                },
                                onFailure = {
                                    _uiState.update { state ->
                                        state.copy(
                                            batchBusy = false,
                                            feedbackEvent = nextFeedback(state.feedbackEvent, ScanFeedbackKind.ERROR),
                                            batchReviewQueue = state.batchReviewQueue + BatchReviewItem(
                                                barcode = barcode,
                                                reason = "Retry lookup",
                                                candidates = candidates
                                            ),
                                            batchStatusBanner = "Network hiccup — queued $barcode"
                                        )
                                    }
                                }
                            )
                        }
                        else -> {
                            _uiState.update { state ->
                                state.copy(
                                    batchBusy = false,
                                    feedbackEvent = nextFeedback(state.feedbackEvent, ScanFeedbackKind.DUPLICATE),
                                    batchReviewQueue = state.batchReviewQueue + BatchReviewItem(
                                        barcode = barcode,
                                        reason = "${candidates.size} editions matched",
                                        candidates = candidates
                                    ),
                                    batchStatusBanner = "${candidates.size} editions for $barcode — added to review queue"
                                )
                            }
                        }
                    }
                },
                onFailure = { _ ->
                    repository.enqueueOfflineBarcode(
                        rawBarcode = barcode,
                        defaultCondition = _uiState.value.batchDefaultCondition,
                        defaultLocation = _uiState.value.batchDefaultLocation
                    )
                    _uiState.update { state ->
                        state.copy(
                            batchBusy = false,
                            feedbackEvent = nextFeedback(state.feedbackEvent, ScanFeedbackKind.SUCCESS),
                            batchStatusBanner = "Offline — saved $barcode to offline sync queue"
                        )
                    }
                }
            )
        }
    }

    private fun checkAndLookupBarcode(barcode: String, bypassDuplicatePause: Boolean) {
        viewModelScope.launch {
            val matches = repository.findDuplicatesByBarcode(barcode)
            val owned = matches.filter { !it.isWishlist }
            val wishlist = matches.filter { it.isWishlist }

            if (!bypassDuplicatePause) {
                if (owned.isNotEmpty()) {
                    _uiState.update {
                        it.copy(
                            feedbackEvent = nextFeedback(it.feedbackEvent, ScanFeedbackKind.DUPLICATE),
                            step = ScanUiStep.DuplicateDetected(
                                barcode = barcode,
                                existingCopies = owned
                            )
                        )
                    }
                    return@launch
                }
                if (wishlist.isNotEmpty()) {
                    _uiState.update {
                        it.copy(
                            feedbackEvent = nextFeedback(it.feedbackEvent, ScanFeedbackKind.DUPLICATE),
                            step = ScanUiStep.WishlistMatch(
                                barcode = barcode,
                                wishlistCopies = wishlist
                            )
                        )
                    }
                    return@launch
                }
            }

            _uiState.update {
                it.copy(
                    step = ScanUiStep.LookingUp(
                        queryLabel = barcode,
                        message = "Looking up barcode $barcode..."
                    )
                )
            }

            val searchResult = repository.lookupByBarcode(barcode)
            handleLookupResult(
                result = searchResult,
                queryLabel = barcode,
                barcodeForSave = barcode,
                catalogNumberForRetry = "",
                duplicates = owned
            )
        }
    }

    private suspend fun handleLookupResult(
        result: Result<List<ReleaseSearchCandidate>>,
        queryLabel: String,
        barcodeForSave: String,
        catalogNumberForRetry: String,
        duplicates: List<CdEntity>
    ) {
        result.fold(
            onSuccess = { candidates ->
                when {
                    candidates.isEmpty() -> {
                        _uiState.update {
                            it.copy(
                                feedbackEvent = nextFeedback(it.feedbackEvent, ScanFeedbackKind.ERROR),
                                step = ScanUiStep.NotFound(queryLabel, barcodeForSave)
                            )
                        }
                    }
                    candidates.size == 1 -> {
                        selectCandidate(candidates.first(), barcodeForSave)
                    }
                    else -> {
                        val ownedMbids = repository.findOwnedMusicBrainzIds(candidates.map { it.mbid })
                        _uiState.update {
                            it.copy(
                                step = ScanUiStep.MultipleMatches(
                                    queryLabel = queryLabel,
                                    barcodeForSave = barcodeForSave,
                                    candidates = candidates,
                                    ownedMbids = ownedMbids,
                                    duplicateCopies = duplicates
                                )
                            )
                        }
                    }
                }
            },
            onFailure = { err ->
                _uiState.update {
                    it.copy(
                        feedbackEvent = nextFeedback(it.feedbackEvent, ScanFeedbackKind.ERROR),
                        step = ScanUiStep.Error(
                            queryLabel = queryLabel,
                            barcodeForManual = barcodeForSave,
                            catalogNumberForRetry = catalogNumberForRetry,
                            message = err.localizedMessage ?: "Unable to contact catalog service. Check your internet connection."
                        )
                    )
                }
            }
        )
    }

    companion object {
        fun factory(
            repository: CdRepository,
            initialWishlist: Boolean = false
        ): ViewModelProvider.Factory =
            object : ViewModelProvider.Factory {
                @Suppress("UNCHECKED_CAST")
                override fun <T : ViewModel> create(modelClass: Class<T>): T {
                    return ScanViewModel(repository, initialWishlist) as T
                }
            }
    }
}
