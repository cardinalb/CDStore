// Copyright 2026 Paul Shaw
// SPDX-License-Identifier: Apache-2.0

package com.cdstore.app.ui.edit

import android.graphics.Bitmap
import android.net.Uri
import androidx.lifecycle.ViewModel
import androidx.lifecycle.ViewModelProvider
import androidx.lifecycle.viewModelScope
import com.cdstore.app.data.local.CdCondition
import com.cdstore.app.data.local.CdEntity
import com.cdstore.app.data.local.CdPhotoEntity
import com.cdstore.app.data.local.TrackEntity
import com.cdstore.app.data.media.MediaCategory
import com.cdstore.app.data.remote.BarcodeUtils
import com.cdstore.app.data.remote.CdLookupDetails
import com.cdstore.app.data.repository.CdRepository
import com.cdstore.app.util.PriceUtils
import com.cdstore.app.util.UrlSafety
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.SharingStarted
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.stateIn
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import java.io.File

/** In-memory form representation of a track row, keyed by a transient [key] for Compose lists. */
data class EditableTrack(
    val key: Long,
    val discNumber: Int,
    val trackNumber: Int,
    val title: String,
    val durationText: String
)

/** In-memory form representation of an attached CD photo/screenshot, keyed by a transient [key]. */
data class EditablePhoto(
    val key: Long,
    val fileName: String,
    val caption: String,
    val addedAtEpochMs: Long
)

/**
 * Complete UI state for [AddEditCdScreen], covering metadata, copy provenance, tracks, photos,
 * live duplicate warnings, dirty tracking ([hasUnsavedChanges]), validation errors, and save output.
 */
data class AddEditCdUiState(
    val cdId: Long = 0L,
    val isEditMode: Boolean = false,
    val isFromLookup: Boolean = false,
    val isLoading: Boolean = true,
    val isSaving: Boolean = false,
    val isImportingPhoto: Boolean = false,
    val musicBrainzReleaseId: String? = null,
    val musicBrainzReleaseGroupId: String? = null,
    val discogsReleaseId: Long? = null,
    val title: String = "",
    val artist: String = "",
    val barcode: String = "",
    val releaseYearText: String = "",
    val releaseDate: String = "",
    val label: String = "",
    val catalogNumber: String = "",
    val country: String = "",
    val format: String = "CD",
    val discCountText: String = "1",
    val genre: String = "",
    val coverArtUrl: String = "",
    val localCoverFileName: String? = null,
    val condition: CdCondition = CdCondition.VERY_GOOD_PLUS,
    val sleeveCondition: CdCondition = CdCondition.UNSPECIFIED,
    val packagingType: String = "",
    val matrixRunout: String = "",
    val ifpiCode: String = "",
    val isRipped: Boolean = false,
    val ripFormat: String = "",
    val rippedDate: String = "",
    val purchasePriceText: String = "",
    val purchaseDate: String = "",
    val purchaseStore: String = "",
    val estimatedValueText: String = "",
    val rating: Int = 0,
    val location: String = "",
    val notes: String = "",
    val tags: List<String> = emptyList(),
    val isWishlist: Boolean = false,
    val loanedTo: String = "",
    val loanedDate: String = "",
    val playCount: Int = 0,
    val lastPlayedEpochMs: Long? = null,
    val addedAtEpochMs: Long = System.currentTimeMillis(),
    val tracks: List<EditableTrack> = emptyList(),
    val photos: List<EditablePhoto> = emptyList(),
    val duplicates: List<CdEntity> = emptyList(),
    val hasUnsavedChanges: Boolean = false,
    val validationError: String? = null,
    val savedCdId: Long? = null
)

/**
 * ViewModel for adding a new CD (manually or from a barcode/search lookup draft) or editing an
 * existing library entry.
 *
 * Key responsibilities & invariants:
 * - **Dirty tracking**: All user-initiated edits flow through [updateForm], which flips
 *   [AddEditCdUiState.hasUnsavedChanges] so the screen's back-navigation discard guard engages.
 * - **Live duplicate detection**: In create modes (never edit mode), title/artist/barcode edits
 *   schedule a 250 ms debounced repository duplicate check.
 * - **Staged media lifecycle**: Newly imported photos and cropped covers are written to app storage
 *   immediately and tracked in [stagedPhotoFiles] / [stagedCoverFiles]. Removing or replacing a
 *   newly staged file deletes it right away without touching already-persisted DB files; saving
 *   prunes any leftover staged files; abandoning the form triggers orphan cleanup in [onCleared].
 */
class AddEditCdViewModel(
    private val repository: CdRepository,
    private val existingCdId: Long?,
    private val initialDraft: CdLookupDetails?,
    private val initialBarcode: String?,
    private val initialWishlist: Boolean
) : ViewModel() {

    private val _uiState = MutableStateFlow(AddEditCdUiState())
    val uiState: StateFlow<AddEditCdUiState> = _uiState.asStateFlow()

    val existingLocations: StateFlow<List<String>> = repository.observeDistinctLocations()
        .stateIn(viewModelScope, SharingStarted.WhileSubscribed(5_000L), emptyList())

    val existingStores: StateFlow<List<String>> = repository.observeDistinctStores()
        .stateIn(viewModelScope, SharingStarted.WhileSubscribed(5_000L), emptyList())

    val existingTags: StateFlow<List<String>> = repository.observeDistinctTags()
        .stateIn(viewModelScope, SharingStarted.WhileSubscribed(5_000L), emptyList())

    private var nextTrackKey = 1L
    private var nextPhotoKey = 1L
    private var duplicateCheckJob: Job? = null

    // Tracks files created during *this* editing session (guarded by synchronized blocks) so
    // discarded or superseded staged media can be deleted without affecting committed DB records.
    private val stagedCoverFiles = LinkedHashSet<String>()
    private val stagedPhotoFiles = LinkedHashSet<String>()
    private var savedSuccessfully = false

    /** Applies a form mutation and marks [AddEditCdUiState.hasUnsavedChanges] as dirty. */
    private inline fun updateForm(crossinline transform: (AddEditCdUiState) -> AddEditCdUiState) {
        _uiState.update { state -> transform(state).copy(hasUnsavedChanges = true) }
    }

    init {
        loadInitialData()
    }

    /**
     * Hydrates the form from one of three entry paths:
     * 1. Editing an existing CD ([existingCdId] > 0) — starts clean (`hasUnsavedChanges = false`).
     * 2. Reviewing a lookup result ([initialDraft] != null) — starts dirty (`hasUnsavedChanges = true`)
     *    because backing out drops fetched metadata not yet committed to Room.
     * 3. Manual entry (optionally pre-filled with a scanned [initialBarcode]) — starts clean.
     */
    private fun loadInitialData() {
        viewModelScope.launch {
            when {
                existingCdId != null && existingCdId > 0L -> {
                    val item = repository.getCdById(existingCdId)
                    if (item != null) {
                        val cd = item.cd
                        _uiState.value = AddEditCdUiState(
                            cdId = cd.id,
                            isEditMode = true,
                            isLoading = false,
                            musicBrainzReleaseId = cd.musicBrainzReleaseId,
                            musicBrainzReleaseGroupId = cd.musicBrainzReleaseGroupId,
                            discogsReleaseId = cd.discogsReleaseId,
                            title = cd.title,
                            artist = cd.artist,
                            barcode = cd.barcode,
                            releaseYearText = cd.releaseYear?.toString().orEmpty(),
                            releaseDate = cd.releaseDate.orEmpty(),
                            label = cd.label.orEmpty(),
                            catalogNumber = cd.catalogNumber.orEmpty(),
                            country = cd.country.orEmpty(),
                            format = cd.format,
                            discCountText = cd.discCount.toString(),
                            genre = cd.genre.orEmpty(),
                            coverArtUrl = cd.coverArtUrl.orEmpty(),
                            localCoverFileName = cd.localCoverFileName,
                            condition = cd.condition,
                            sleeveCondition = cd.sleeveCondition,
                            packagingType = cd.packagingType,
                            matrixRunout = cd.matrixRunout,
                            ifpiCode = cd.ifpiCode,
                            isRipped = cd.isRipped,
                            ripFormat = cd.ripFormat,
                            rippedDate = cd.rippedDate.orEmpty(),
                            purchasePriceText = PriceUtils.formatForInput(cd.purchasePrice),
                            purchaseDate = cd.purchaseDate.orEmpty(),
                            purchaseStore = cd.purchaseStore,
                            estimatedValueText = PriceUtils.formatForInput(cd.estimatedValue),
                            rating = cd.rating,
                            location = cd.location,
                            notes = cd.notes,
                            tags = cd.parsedTags(),
                            isWishlist = cd.isWishlist,
                            loanedTo = cd.loanedTo,
                            loanedDate = cd.loanedDate.orEmpty(),
                            playCount = cd.playCount,
                            lastPlayedEpochMs = cd.lastPlayedEpochMs,
                            addedAtEpochMs = cd.addedAtEpochMs,
                            tracks = item.sortedTracks.map { track ->
                                EditableTrack(
                                    key = nextTrackKey++,
                                    discNumber = track.discNumber,
                                    trackNumber = track.trackNumber,
                                    title = track.title,
                                    durationText = track.durationMs?.let { BarcodeUtils.formatDuration(it) }
                                        ?.takeIf { it != "—" }.orEmpty()
                                )
                            },
                            photos = item.sortedPhotos.map { photo ->
                                EditablePhoto(
                                    key = nextPhotoKey++,
                                    fileName = photo.fileName,
                                    caption = photo.caption,
                                    addedAtEpochMs = photo.addedAtEpochMs
                                )
                            }
                        )
                    } else {
                        _uiState.update { it.copy(isLoading = false) }
                    }
                }
                initialDraft != null -> {
                    val duplicates = repository.findDuplicates(
                        musicBrainzReleaseId = initialDraft.musicBrainzReleaseId,
                        rawBarcode = initialDraft.barcode,
                        title = initialDraft.title,
                        artist = initialDraft.artist
                    )
                    _uiState.value = AddEditCdUiState(
                        isEditMode = false,
                        isFromLookup = true,
                        isLoading = false,
                        musicBrainzReleaseId = initialDraft.musicBrainzReleaseId,
                        musicBrainzReleaseGroupId = initialDraft.musicBrainzReleaseGroupId,
                        discogsReleaseId = initialDraft.discogsReleaseId,
                        title = initialDraft.title,
                        artist = initialDraft.artist,
                        barcode = initialDraft.barcode,
                        releaseYearText = initialDraft.releaseYear?.toString().orEmpty(),
                        releaseDate = initialDraft.releaseDate.orEmpty(),
                        label = initialDraft.label.orEmpty(),
                        catalogNumber = initialDraft.catalogNumber.orEmpty(),
                        country = initialDraft.country.orEmpty(),
                        format = initialDraft.format,
                        discCountText = initialDraft.discCount.toString(),
                        genre = initialDraft.genre.orEmpty(),
                        coverArtUrl = initialDraft.primaryCoverArtUrl.orEmpty(),
                        estimatedValueText = PriceUtils.formatForInput(initialDraft.estimatedValue),
                        condition = CdCondition.VERY_GOOD_PLUS,
                        isWishlist = initialWishlist,
                        tracks = initialDraft.tracks.map { track ->
                            EditableTrack(
                                key = nextTrackKey++,
                                discNumber = track.discNumber,
                                trackNumber = track.trackNumber,
                                title = track.title,
                                durationText = track.durationMs?.let { BarcodeUtils.formatDuration(it) }
                                    ?.takeIf { it != "—" }.orEmpty()
                            )
                        },
                        duplicates = duplicates,
                        hasUnsavedChanges = true
                    )
                }
                else -> {
                    val cleanCode = initialBarcode?.let { BarcodeUtils.sanitize(it) }.orEmpty()
                    val duplicates = if (cleanCode.isNotEmpty()) {
                        repository.findDuplicatesByBarcode(cleanCode)
                    } else {
                        emptyList()
                    }
                    _uiState.value = AddEditCdUiState(
                        isEditMode = false,
                        isLoading = false,
                        barcode = cleanCode,
                        isWishlist = initialWishlist,
                        duplicates = duplicates,
                        hasUnsavedChanges = false
                    )
                }
            }
        }
    }

    fun updateTitle(value: String) {
        updateForm { it.copy(title = value, validationError = null) }
        refreshDuplicates()
    }

    fun updateArtist(value: String) {
        updateForm { it.copy(artist = value, validationError = null) }
        refreshDuplicates()
    }

    fun updateBarcode(value: String) {
        updateForm { it.copy(barcode = value) }
        refreshDuplicates()
    }

    fun updateReleaseYear(value: String) {
        if (value.length <= 4 && value.all { it.isDigit() }) {
            updateForm { it.copy(releaseYearText = value) }
        }
    }

    fun updateReleaseDate(value: String) = updateForm { it.copy(releaseDate = value) }
    fun updateLabel(value: String) = updateForm { it.copy(label = value) }
    fun updateCatalogNumber(value: String) = updateForm { it.copy(catalogNumber = value) }
    fun updateCountry(value: String) = updateForm { it.copy(country = value) }
    fun updateFormat(value: String) = updateForm { it.copy(format = value) }

    fun updateDiscCount(value: String) {
        if (value.length <= 2 && value.all { it.isDigit() }) {
            updateForm { it.copy(discCountText = value) }
        }
    }

    fun updateGenre(value: String) = updateForm { it.copy(genre = value) }
    /**
     * Updates the remote cover URL and clears [AddEditCdUiState.localCoverFileName] so the new
     * remote URL takes precedence over a local cover; deletes any newly staged local cover file.
     */
    fun updateCoverArtUrl(value: String) {
        val previousLocal = _uiState.value.localCoverFileName
        updateForm { it.copy(coverArtUrl = value, localCoverFileName = null) }
        cleanupSupersededStagedCover(previousLocal)
    }

    fun updateCondition(value: CdCondition) = updateForm { it.copy(condition = value) }
    fun updateSleeveCondition(value: CdCondition) = updateForm { it.copy(sleeveCondition = value) }
    fun updatePackagingType(value: String) = updateForm { it.copy(packagingType = value) }
    fun updateMatrixRunout(value: String) = updateForm { it.copy(matrixRunout = value) }
    fun updateIfpiCode(value: String) = updateForm { it.copy(ifpiCode = value) }

    /** Toggles rip status, defaulting [AddEditCdUiState.ripFormat] to `"FLAC"` when enabled and clearing it when disabled. */
    fun updateIsRipped(value: Boolean) = updateForm {
        it.copy(
            isRipped = value,
            ripFormat = if (value && it.ripFormat.isBlank()) "FLAC" else if (!value) "" else it.ripFormat
        )
    }
    fun updateRipFormat(value: String) = updateForm { it.copy(ripFormat = value) }
    fun updateRippedDate(value: String) = updateForm { it.copy(rippedDate = value) }
    fun updatePurchasePrice(value: String) = updateForm {
        it.copy(purchasePriceText = PriceUtils.filterDecimalInput(value))
    }
    fun updatePurchaseDate(value: String) = updateForm { it.copy(purchaseDate = value) }
    fun updatePurchaseStore(value: String) = updateForm { it.copy(purchaseStore = value) }
    fun updateEstimatedValue(value: String) = updateForm {
        it.copy(estimatedValueText = PriceUtils.filterDecimalInput(value))
    }
    fun updateRating(value: Int) = updateForm { it.copy(rating = value.coerceIn(0, 5)) }
    fun updateLocation(value: String) = updateForm { it.copy(location = value) }
    fun updateNotes(value: String) = updateForm { it.copy(notes = value) }
    fun updateIsWishlist(value: Boolean) = updateForm { it.copy(isWishlist = value) }
    fun updateLoanedTo(value: String) = updateForm { it.copy(loanedTo = value) }
    fun updateLoanedDate(value: String) = updateForm { it.copy(loanedDate = value) }

    /** Case-insensitively adds or removes a tag from [AddEditCdUiState.tags]. */
    fun toggleTag(tag: String) {
        val clean = tag.trim()
        if (clean.isEmpty()) return
        updateForm { state ->
            val exists = state.tags.any { it.equals(clean, ignoreCase = true) }
            val updated = if (exists) {
                state.tags.filterNot { it.equals(clean, ignoreCase = true) }
            } else {
                state.tags + clean
            }
            state.copy(tags = updated)
        }
    }

    /**
     * Copies one or more gallery-selected photo [uris] into private app media storage, registering
     * each saved filename in [stagedPhotoFiles] so it can be cleaned up if the form is discarded.
     */
    fun importPhotosFromUris(uris: List<Uri>, defaultCaption: String = "") {
        if (uris.isEmpty()) return
        viewModelScope.launch {
            _uiState.update { it.copy(isImportingPhoto = true) }
            val imported = mutableListOf<EditablePhoto>()
            for (uri in uris) {
                val savedName = repository.mediaStore.importFromUri(uri, MediaCategory.PHOTO)
                if (savedName != null) {
                    synchronized(stagedPhotoFiles) { stagedPhotoFiles.add(savedName) }
                    imported.add(
                        EditablePhoto(
                            key = nextPhotoKey++,
                            fileName = savedName,
                            caption = defaultCaption,
                            addedAtEpochMs = System.currentTimeMillis()
                        )
                    )
                }
            }
            _uiState.update { state ->
                state.copy(
                    isImportingPhoto = false,
                    photos = state.photos + imported,
                    hasUnsavedChanges = state.hasUnsavedChanges || imported.isNotEmpty()
                )
            }
        }
    }

    /**
     * Imports a freshly captured camera image into permanent photo storage and always removes the
     * intermediate [tempFile] once import finishes (or fails).
     */
    fun importCameraCapture(tempFile: File, uri: Uri, defaultCaption: String = "Camera Photo") {
        viewModelScope.launch {
            _uiState.update { it.copy(isImportingPhoto = true) }
            try {
                val savedName = repository.mediaStore.importFromUri(uri, MediaCategory.PHOTO)
                if (savedName != null) {
                    synchronized(stagedPhotoFiles) { stagedPhotoFiles.add(savedName) }
                    val photo = EditablePhoto(
                        key = nextPhotoKey++,
                        fileName = savedName,
                        caption = defaultCaption,
                        addedAtEpochMs = System.currentTimeMillis()
                    )
                    _uiState.update { state ->
                        state.copy(
                            isImportingPhoto = false,
                            photos = state.photos + photo,
                            hasUnsavedChanges = true
                        )
                    }
                } else {
                    _uiState.update { it.copy(isImportingPhoto = false) }
                }
            } finally {
                repository.mediaStore.deleteTempFile(tempFile)
            }
        }
    }

    /** Deletes an unused temporary camera capture file when the user cancels the camera intent. */
    fun cleanupTempCameraCapture(tempFile: File) {
        viewModelScope.launch {
            repository.mediaStore.deleteTempFile(tempFile)
        }
    }

    /**
     * Persists a cropped cover [bitmap] into staged cover storage, recycles the in-memory bitmap
     * in `finally`, updates [AddEditCdUiState.localCoverFileName], and removes any previously
     * staged cover superseded by this crop.
     */
    fun applyCroppedCover(bitmap: Bitmap) {
        viewModelScope.launch {
            val coverName = try {
                repository.mediaStore.saveCroppedCoverBitmap(bitmap)
            } finally {
                if (!bitmap.isRecycled) {
                    bitmap.recycle()
                }
            }
            if (coverName != null) {
                val previousLocal = _uiState.value.localCoverFileName
                synchronized(stagedCoverFiles) { stagedCoverFiles.add(coverName) }
                updateForm { it.copy(localCoverFileName = coverName) }
                if (previousLocal != coverName) {
                    cleanupSupersededStagedCover(previousLocal)
                }
            }
        }
    }

    /**
     * Deletes [fileName] from cover storage *only* if it was staged during this unsaved session,
     * leaving any previously persisted cover file intact in case the user cancels the edit.
     */
    private fun cleanupSupersededStagedCover(fileName: String?) {
        if (fileName.isNullOrBlank()) return
        val wasStaged = synchronized(stagedCoverFiles) { stagedCoverFiles.remove(fileName) }
        if (wasStaged) {
            viewModelScope.launch(Dispatchers.IO) {
                repository.mediaStore.delete(MediaCategory.COVER, fileName)
            }
        }
    }

    fun updatePhotoCaption(key: Long, caption: String) {
        updateForm { state ->
            state.copy(
                photos = state.photos.map { p ->
                    if (p.key == key) p.copy(caption = caption.trim()) else p
                }
            )
        }
    }

    /**
     * Removes a photo from the form. Newly staged files are deleted immediately; already-persisted
     * photos remain on disk until [save] commits so cancelling the edit never causes data loss.
     */
    fun removePhoto(key: Long) {
        val target = _uiState.value.photos.firstOrNull { it.key == key }
        updateForm { state ->
            state.copy(photos = state.photos.filterNot { it.key == key })
        }
        if (target != null) {
            val wasStaged = synchronized(stagedPhotoFiles) { stagedPhotoFiles.remove(target.fileName) }
            if (wasStaged) {
                viewModelScope.launch(Dispatchers.IO) {
                    repository.mediaStore.delete(MediaCategory.PHOTO, target.fileName)
                }
            }
        }
    }

    /** Appends a track to [discNumber], automatically assigning the next sequential track number on that disc. */
    fun addTrack(discNumber: Int, title: String, durationText: String) {
        if (title.isBlank()) return
        val disc = discNumber.coerceAtLeast(1)
        updateForm { state ->
            val nextNum = (state.tracks.filter { it.discNumber == disc }.maxOfOrNull { it.trackNumber } ?: 0) + 1
            val updatedTracks = state.tracks + EditableTrack(
                key = nextTrackKey++,
                discNumber = disc,
                trackNumber = nextNum,
                title = title.trim(),
                durationText = durationText.trim()
            )
            state.copy(tracks = updatedTracks)
        }
    }

    fun updateTrack(key: Long, discNumber: Int, trackNumber: Int, title: String, durationText: String) {
        updateForm { state ->
            state.copy(
                tracks = state.tracks.map { track ->
                    if (track.key == key) {
                        track.copy(
                            discNumber = discNumber.coerceAtLeast(1),
                            trackNumber = trackNumber.coerceAtLeast(1),
                            title = title,
                            durationText = durationText
                        )
                    } else {
                        track
                    }
                }
            )
        }
    }

    fun removeTrack(key: Long) {
        updateForm { state ->
            state.copy(tracks = state.tracks.filterNot { it.key == key })
        }
    }

    /**
     * Runs a 250 ms debounced duplicate check whenever title, artist, or barcode changes in
     * create/review mode. Disabled in edit mode where the record already exists in the library.
     */
    private fun refreshDuplicates() {
        val state = _uiState.value
        if (state.isEditMode) return
        duplicateCheckJob?.cancel()
        duplicateCheckJob = viewModelScope.launch {
            delay(250L)
            val latest = _uiState.value
            val found = repository.findDuplicates(
                musicBrainzReleaseId = latest.musicBrainzReleaseId,
                rawBarcode = latest.barcode,
                title = latest.title,
                artist = latest.artist,
                excludeCdId = latest.cdId.takeIf { it > 0L }
            )
            _uiState.update { it.copy(duplicates = found) }
        }
    }

    /**
     * Validates required fields (title, artist, and optional HTTPS-only cover art URL), normalizes
     * form text into Room entities, persists the CD + tracks + photos via [CdRepository.saveCd],
     * and sweeps any staged media files that were replaced or removed before saving.
     */
    fun save() {
        val state = _uiState.value
        if (state.title.isBlank()) {
            _uiState.update { it.copy(validationError = "Album title is required") }
            return
        }
        if (state.artist.isBlank()) {
            _uiState.update { it.copy(validationError = "Artist name is required") }
            return
        }
        val rawCoverUrl = state.coverArtUrl.trim()
        val safeCoverUrl = if (rawCoverUrl.isEmpty()) {
            null
        } else {
            UrlSafety.sanitizeHttpsUrl(rawCoverUrl) ?: run {
                _uiState.update { it.copy(validationError = "Cover art URL must be a valid https:// link") }
                return
            }
        }

        viewModelScope.launch {
            _uiState.update { it.copy(isSaving = true, validationError = null) }
            val releaseYear = state.releaseYearText.toIntOrNull()
                ?: BarcodeUtils.extractYear(state.releaseDate)
            val entity = CdEntity(
                id = state.cdId,
                barcode = state.barcode.trim(),
                musicBrainzReleaseId = state.musicBrainzReleaseId,
                musicBrainzReleaseGroupId = state.musicBrainzReleaseGroupId,
                discogsReleaseId = state.discogsReleaseId,
                title = state.title.trim(),
                artist = state.artist.trim(),
                releaseYear = releaseYear,
                releaseDate = state.releaseDate.trim().ifBlank { null },
                label = state.label.trim().ifBlank { null },
                catalogNumber = state.catalogNumber.trim().ifBlank { null },
                country = state.country.trim().ifBlank { null },
                format = state.format.trim().ifBlank { "CD" },
                discCount = state.discCountText.toIntOrNull()?.coerceAtLeast(1) ?: 1,
                genre = state.genre.trim().ifBlank { null },
                coverArtUrl = safeCoverUrl,
                localCoverFileName = state.localCoverFileName,
                condition = state.condition,
                sleeveCondition = state.sleeveCondition,
                packagingType = state.packagingType.trim(),
                matrixRunout = state.matrixRunout.trim(),
                ifpiCode = state.ifpiCode.trim(),
                isRipped = state.isRipped,
                ripFormat = if (state.isRipped) state.ripFormat.trim().ifBlank { "FLAC" } else "",
                rippedDate = if (state.isRipped) state.rippedDate.trim().ifBlank { null } else null,
                purchasePrice = PriceUtils.parsePrice(state.purchasePriceText),
                purchaseDate = state.purchaseDate.trim().ifBlank { null },
                purchaseStore = state.purchaseStore.trim(),
                estimatedValue = PriceUtils.parsePrice(state.estimatedValueText),
                rating = state.rating,
                location = state.location.trim(),
                notes = state.notes.trim(),
                tags = state.tags.joinToString(", "),
                isWishlist = state.isWishlist,
                loanedTo = state.loanedTo.trim(),
                loanedDate = if (state.loanedTo.isBlank()) null else state.loanedDate.trim().ifBlank { null },
                playCount = state.playCount,
                lastPlayedEpochMs = state.lastPlayedEpochMs,
                addedAtEpochMs = state.addedAtEpochMs,
                updatedAtEpochMs = System.currentTimeMillis()
            )
            val trackEntities = state.tracks
                .filter { it.title.isNotBlank() }
                .sortedWith(compareBy<EditableTrack> { it.discNumber }.thenBy { it.trackNumber })
                .map {
                    TrackEntity(
                        cdId = state.cdId,
                        discNumber = it.discNumber,
                        trackNumber = it.trackNumber,
                        trackNumberDisplay = it.trackNumber.toString(),
                        title = it.title.trim(),
                        durationMs = BarcodeUtils.parseDurationMs(it.durationText)
                    )
                }
            val photoEntities = state.photos.map {
                CdPhotoEntity(
                    cdId = state.cdId,
                    fileName = it.fileName,
                    caption = it.caption,
                    addedAtEpochMs = it.addedAtEpochMs
                )
            }

            val savedId = repository.saveCd(entity, trackEntities, photoEntities)
            savedSuccessfully = true
            // Sweep any staged files created during this session that were not referenced by the saved record.
            val unusedCovers = synchronized(stagedCoverFiles) {
                val kept = entity.localCoverFileName
                val leftover = stagedCoverFiles.filter { it != kept }
                stagedCoverFiles.clear()
                leftover
            }
            val unusedPhotos = synchronized(stagedPhotoFiles) {
                val kept = photoEntities.mapTo(HashSet()) { it.fileName }
                val leftover = stagedPhotoFiles.filter { it !in kept }
                stagedPhotoFiles.clear()
                leftover
            }
            if (unusedCovers.isNotEmpty() || unusedPhotos.isNotEmpty()) {
                withContext(Dispatchers.IO) {
                    unusedCovers.forEach { repository.mediaStore.delete(MediaCategory.COVER, it) }
                    unusedPhotos.forEach { repository.mediaStore.delete(MediaCategory.PHOTO, it) }
                }
            }
            _uiState.update { it.copy(isSaving = false, hasUnsavedChanges = false, savedCdId = savedId) }
        }
    }

    /**
     * Cleans up any staged cover or photo files left behind when the user abandons the form
     * without saving. Uses a detached [Dispatchers.IO] scope because [viewModelScope] is already
     * cancelled by the time `onCleared` runs.
     */
    override fun onCleared() {
        super.onCleared()
        if (!savedSuccessfully) {
            val coversToClean = synchronized(stagedCoverFiles) {
                stagedCoverFiles.toList().also { stagedCoverFiles.clear() }
            }
            val photosToClean = synchronized(stagedPhotoFiles) {
                stagedPhotoFiles.toList().also { stagedPhotoFiles.clear() }
            }
            if (coversToClean.isNotEmpty() || photosToClean.isNotEmpty()) {
                CoroutineScope(SupervisorJob() + Dispatchers.IO).launch {
                    coversToClean.forEach { repository.mediaStore.delete(MediaCategory.COVER, it) }
                    photosToClean.forEach { repository.mediaStore.delete(MediaCategory.PHOTO, it) }
                }
            }
        }
    }

    companion object {
        /** Quick-pick suggestion tags shown alongside existing user tags in the form. */
        val PRESET_TAGS = listOf(
            "Signed",
            "Box Set",
            "Digipak",
            "Japanese Import",
            "Limited Edition",
            "Promo",
            "Car CDs",
            "Needs New Case"
        )

        val PRESET_STORES = listOf(
            "Local Record Shop",
            "Thrift / Goodwill",
            "Discogs",
            "Gift"
        )

        val PRESET_PACKAGING = listOf(
            "Jewel Case",
            "Digipak",
            "Mini-LP / Obi",
            "Gatefold",
            "Box Set",
            "Slimline"
        )

        val PRESET_RIP_FORMATS = listOf("FLAC", "ALAC", "WAV", "MP3 320", "AAC")

        /** Creates a [ViewModelProvider.Factory] configured for edit, lookup-review, or manual-add mode. */
        fun factory(
            repository: CdRepository,
            existingCdId: Long? = null,
            initialDraft: CdLookupDetails? = null,
            initialBarcode: String? = null,
            initialWishlist: Boolean = false
        ): ViewModelProvider.Factory = object : ViewModelProvider.Factory {
            @Suppress("UNCHECKED_CAST")
            override fun <T : ViewModel> create(modelClass: Class<T>): T {
                return AddEditCdViewModel(
                    repository = repository,
                    existingCdId = existingCdId,
                    initialDraft = initialDraft,
                    initialBarcode = initialBarcode,
                    initialWishlist = initialWishlist
                ) as T
            }
        }
    }
}
