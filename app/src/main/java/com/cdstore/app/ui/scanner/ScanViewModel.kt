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

/**
 * Outcome category driving haptic and optional audio beep feedback after a scan action.
 */
enum class ScanFeedbackKind {
    SUCCESS,
    DUPLICATE,
    ERROR
}

/**
 * One-shot feedback signal emitted by [ScanViewModel].
 *
 * The monotonically increasing [id] ensures consecutive events with the same [kind] still
 * retrigger Compose `LaunchedEffect(feedbackEvent?.id)` handlers.
 */
data class ScanFeedbackEvent(
    val id: Int,
    val kind: ScanFeedbackKind
)

/**
 * Compact inline banner state shown during Batch or Offline Store Mode when a scanned
 * barcode matches a CD already in the collection or on the wishlist.
 */
sealed interface QuickCheckMatch {
    data class Owned(val cd: CdEntity) : QuickCheckMatch
    data class OnWishlist(val cd: CdEntity) : QuickCheckMatch
}

/**
 * LIFO history entry for a CD auto-saved or promoted during Batch Shelf Scan.
 *
 * Records [wasWishlistPromotion] plus the original condition and shelf location so
 * [ScanViewModel.undoLastBatchAdd] safely reverts a wishlist promotion instead of deleting
 * the pre-existing wishlist record.
 */
data class BatchAddedItem(
    val cdId: Long,
    val title: String,
    val artist: String,
    val barcode: String,
    val wasWishlistPromotion: Boolean = false,
    val previousCondition: CdCondition = CdCondition.UNSPECIFIED,
    val previousLocation: String = ""
)

/**
 * Barcode deferred from Batch Shelf Scan for manual resolution (multiple catalog editions,
 * not found, or retryable lookup failure).
 */
data class BatchReviewItem(
    val barcode: String,
    val reason: String,
    val candidates: List<ReleaseSearchCandidate> = emptyList()
)

/**
 * Exclusive foreground step rendered by [ScanScreen].
 */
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

/**
 * Immutable UI state snapshot owned by [ScanViewModel].
 *
 * @property resolvedDraft One-shot lookup draft ready to hand off to the Add/Edit CD screen.
 * @property returnToScannerAfterDraft When `true`, saving the draft returns to the scanner
 * (used when resolving items from Batch Mode or the Offline Queue).
 */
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

/**
 * Coordinates all camera scanning workflows: single barcode lookup, continuous Batch Shelf Scan
 * (with review queue and safe undo), Offline Store Queue persistence/sync, and Spine OCR
 * catalog-number extraction and lookup.
 */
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

    // 3-second debounce state preventing repeated camera frames of the same barcode from firing duplicate work
    private var lastProcessedBarcode: String? = null
    private var lastProcessedTimeMs: Long = 0L

    // Track in-flight queue items so they are only removed once resolved/saved, never on back-out or error
    private var activePendingScanId: Long? = null
    private var activeBatchReviewBarcode: String? = null

    private fun nextFeedback(current: ScanFeedbackEvent?, kind: ScanFeedbackKind): ScanFeedbackEvent =
        ScanFeedbackEvent(id = (current?.id ?: 0) + 1, kind = kind)

    /** Toggles the camera flashlight overlay state. */
    fun toggleTorch() {
        _uiState.update { it.copy(torchEnabled = !it.torchEnabled) }
    }

    /**
     * Switches between Barcode and Spine OCR recognition.
     * Entering Spine OCR disables Batch and Offline Queue modes, which operate strictly on barcodes.
     */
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

    /** Toggles continuous Batch Shelf Scan mode (mutually exclusive with Offline Queue and Spine OCR). */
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

    /** Toggles Offline Store Queue mode (mutually exclusive with Batch Mode and Spine OCR). */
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

    /**
     * Persists [rawBarcode] into the local offline queue using current batch defaults, after
     * checking for already-owned, wishlist, or already-queued matches.
     *
     * @param onQueued Invoked only when a new pending row was inserted (e.g., to schedule WorkManager sync).
     */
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

    /**
     * Immediately attempts to resolve all queued offline barcodes in the foreground,
     * streaming progress updates into [ScanUiState.batchStatusBanner].
     */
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

    /** Extracts plausible catalog numbers from an OCR frame and prepends up to 8 unique chips. */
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

    /** Queries MusicBrainz/Discogs by a spine label catalog number (from OCR chip or manual entry). */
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

    /**
     * Entry point for camera-detected barcodes.
     *
     * Rejects scans while another step or batch lookup is active, ignores codes shorter than
     * 6 digits, and debounces identical consecutive reads for 3 seconds before routing to
     * Offline Queue, Batch Scan, or single-CD lookup.
     *
     * @return `true` if the barcode was accepted for processing; `false` if ignored/debounced.
     */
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

    /** Routes a manually typed barcode through the active scanner workflow without camera debouncing. */
    fun onManualBarcodeSubmitted(rawBarcode: String) {
        val cleaned = BarcodeUtils.sanitize(rawBarcode)
        if (cleaned.isEmpty()) return
        when {
            _uiState.value.isOfflineQueueMode -> queueBarcodeOffline(cleaned)
            _uiState.value.isBatchMode -> handleBatchBarcode(cleaned)
            else -> checkAndLookupBarcode(cleaned, bypassDuplicatePause = false)
        }
    }

    /** Continues remote catalog lookup after the user chooses to add another copy of an owned barcode. */
    fun proceedWithLookupDespiteDuplicate(barcode: String) {
        checkAndLookupBarcode(barcode, bypassDuplicatePause = true)
    }

    /**
     * Promotes a matched wishlist entry into the owned collection and clears any active
     * offline-queue row that triggered the match.
     */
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

    /**
     * Fetches full release metadata (tracklist, cover art, label/catalog info) for the chosen
     * [candidate] and publishes it to [ScanUiState.resolvedDraft] for navigation to Add/Edit CD.
     */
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
                    // Return to scanner after saving when working through Batch or Offline queues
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

    /**
     * Acknowledges navigation for [ScanUiState.resolvedDraft], resets to [ScanUiStep.Scanning],
     * and finally removes any tracked offline-queue or batch-review entry now that it succeeded.
     */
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

    /** Resets back to the live viewfinder and clears debounce/queue tracking without deleting queued items. */
    fun resumeScanning() {
        lastProcessedBarcode = null
        activePendingScanId = null
        activeBatchReviewBarcode = null
        _uiState.update { it.copy(step = ScanUiStep.Scanning, resolvedDraft = null, returnToScannerAfterDraft = false) }
    }

    /** Surfaces CameraX binding failures when the user is on the live scanning step. */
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

    /**
     * Continuous Batch Shelf Scan pipeline for a single [barcode]:
     * 1. Flags already-owned copies inline without interrupting camera flow.
     * 2. Auto-promotes matching wishlist items (recording prior fields for safe Undo).
     * 3. Auto-saves unambiguous single remote matches using batch defaults.
     * 4. Defers ambiguous/unmatched/partial-error barcodes to [ScanUiState.batchReviewQueue].
     * 5. Falls back to the persistent Offline Queue when the catalog search fails due to connectivity.
     */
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
                // Snapshot pre-promotion condition/location so Undo restores the original wishlist state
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
                                    // Preserve the already-resolved candidate list so the user can retry later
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
                    // Network outage during Batch Scan: persist to Offline Queue so scanning continues uninterrupted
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

    /**
     * Standard single-CD barcode check and lookup. Pauses on owned duplicates or wishlist
     * matches unless [bypassDuplicatePause] is `true`.
     */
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

    /**
     * Maps a remote catalog search [result] to the appropriate UI step: auto-selects a single
     * match, tags already-owned MusicBrainz IDs on multi-match lists, or surfaces NotFound/Error.
     */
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
