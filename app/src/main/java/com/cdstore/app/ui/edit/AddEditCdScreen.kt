// Copyright 2026 Paul Shaw
// SPDX-License-Identifier: Apache-2.0

package com.cdstore.app.ui.edit

import android.Manifest
import android.content.pm.PackageManager
import android.graphics.Bitmap
import android.net.Uri
import androidx.activity.compose.BackHandler
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.PickVisualMediaRequest
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.LazyRow
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.lazy.itemsIndexed
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.ArrowBack
import androidx.compose.material.icons.filled.Add
import androidx.compose.material.icons.filled.AddAPhoto
import androidx.compose.material.icons.filled.Check
import androidx.compose.material.icons.filled.Crop
import androidx.compose.material.icons.filled.DeleteOutline
import androidx.compose.material.icons.filled.Edit
import androidx.compose.material.icons.filled.PhotoLibrary
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Button
import androidx.compose.material3.Card
import androidx.compose.material3.CardDefaults
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.FilterChip
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Scaffold
import androidx.compose.material3.SuggestionChip
import androidx.compose.material3.Surface
import androidx.compose.material3.Switch
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.material3.TopAppBar
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.RectangleShape
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.core.content.ContextCompat
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import coil.compose.AsyncImage
import com.cdstore.app.data.local.AppCurrency
import com.cdstore.app.data.local.CdCondition
import com.cdstore.app.data.media.CdMediaStore
import com.cdstore.app.data.media.MediaCategory
import com.cdstore.app.ui.components.AlbumCoverImage
import com.cdstore.app.ui.components.CoverCropDialog
import com.cdstore.app.ui.components.DuplicateWarningCard
import com.cdstore.app.ui.components.FullScreenImageDialog
import com.cdstore.app.ui.components.IsoDateTextField
import com.cdstore.app.ui.components.StarRatingBar
import com.cdstore.app.ui.theme.LocalAppCurrency
import com.cdstore.app.util.PriceUtils
import kotlinx.coroutines.launch
import java.io.File
import java.time.LocalDate

/**
 * Multi-mode form screen for adding a new CD manually, reviewing a barcode/search lookup draft,
 * or editing an existing library entry.
 *
 * Handles gallery photo imports (up to 10 items), camera capture with runtime `CAMERA` permission
 * and temp-file cleanup, interactive square cover cropping via [CoverCropDialog], live duplicate
 * warnings (in create/review modes), inline tracklist/photo-caption dialogs, and a back-navigation
 * discard guard whenever [AddEditCdUiState.hasUnsavedChanges] is true.
 */
@OptIn(ExperimentalMaterial3Api::class, ExperimentalLayoutApi::class)
@Composable
fun AddEditCdScreen(
    viewModel: AddEditCdViewModel,
    mediaStore: CdMediaStore,
    onNavigateBack: () -> Unit,
    onSaved: (Long) -> Unit,
    onOpenExistingCd: (Long) -> Unit
) {
    val uiState by viewModel.uiState.collectAsStateWithLifecycle()
    val existingLocations by viewModel.existingLocations.collectAsStateWithLifecycle()
    val existingStores by viewModel.existingStores.collectAsStateWithLifecycle()
    val existingTags by viewModel.existingTags.collectAsStateWithLifecycle()
    val context = LocalContext.current
    val scope = rememberCoroutineScope()
    val currency = LocalAppCurrency.current

    var showAddTrackDialog by remember { mutableStateOf(false) }
    var editingTrack by remember { mutableStateOf<EditableTrack?>(null) }
    var editingPhotoCaption by remember { mutableStateOf<EditablePhoto?>(null) }
    var previewPhoto by remember { mutableStateOf<Pair<File, String>?>(null) }
    var pendingCameraCapture by remember { mutableStateOf<Pair<File, Uri>?>(null) }
    var cropSourceBitmap by remember { mutableStateOf<Bitmap?>(null) }

    // --- Activity Result Launchers & Media Capture ---

    // Photo Picker launcher for attaching up to 10 gallery photos; files are staged in the ViewModel.
    val pickPhotosLauncher = rememberLauncherForActivityResult(
        contract = ActivityResultContracts.PickMultipleVisualMedia(maxItems = 10)
    ) { uris ->
        if (uris.isNotEmpty()) {
            viewModel.importPhotosFromUris(uris)
        }
    }

    // Single-image picker feeding directly into the square cover cropper.
    val pickCoverForCropLauncher = rememberLauncherForActivityResult(
        contract = ActivityResultContracts.PickVisualMedia()
    ) { uri ->
        if (uri != null) {
            scope.launch {
                cropSourceBitmap = mediaStore.loadBitmapForCropping(sourceUri = uri)
            }
        }
    }

    // Camera capture launcher: imports on success, or deletes the unused temp FileProvider file on cancel.
    val takePictureLauncher = rememberLauncherForActivityResult(
        contract = ActivityResultContracts.TakePicture()
    ) { success ->
        val capture = pendingCameraCapture
        pendingCameraCapture = null
        if (capture != null) {
            if (success) {
                viewModel.importCameraCapture(capture.first, capture.second, defaultCaption = "Camera Photo")
            } else {
                viewModel.cleanupTempCameraCapture(capture.first)
            }
        }
    }

    val cameraPermissionLauncher = rememberLauncherForActivityResult(
        contract = ActivityResultContracts.RequestPermission()
    ) { granted ->
        if (granted) {
            val target = mediaStore.createTempCameraCaptureTarget()
            pendingCameraCapture = target
            takePictureLauncher.launch(target.second)
        }
    }

    fun launchCameraPhoto() {
        val granted = ContextCompat.checkSelfPermission(context, Manifest.permission.CAMERA) ==
            PackageManager.PERMISSION_GRANTED
        if (granted) {
            val target = mediaStore.createTempCameraCaptureTarget()
            pendingCameraCapture = target
            takePictureLauncher.launch(target.second)
        } else {
            cameraPermissionLauncher.launch(Manifest.permission.CAMERA)
        }
    }

    // --- Unsaved-Changes Discard Guard ---

    var showDiscardDialog by remember { mutableStateOf(false) }

    // Shared guard for both the top-bar Up button and system Back gesture; disabled while a save is in flight.
    val handleNavigateBack: () -> Unit = {
        if (uiState.hasUnsavedChanges && !uiState.isSaving) {
            showDiscardDialog = true
        } else {
            onNavigateBack()
        }
    }

    BackHandler(enabled = uiState.hasUnsavedChanges && !uiState.isSaving) {
        showDiscardDialog = true
    }

    LaunchedEffect(uiState.savedCdId) {
        val savedId = uiState.savedCdId ?: return@LaunchedEffect
        onSaved(savedId)
    }

    val screenTitle = when {
        uiState.isEditMode -> "Edit CD"
        uiState.isFromLookup -> "Review & Save CD"
        else -> "Add CD Manually"
    }

    // --- Form Layout ---

    Scaffold(
        topBar = {
            TopAppBar(
                title = { Text(screenTitle) },
                navigationIcon = {
                    IconButton(onClick = handleNavigateBack) {
                        Icon(Icons.AutoMirrored.Filled.ArrowBack, contentDescription = "Back")
                    }
                },
                actions = {
                    TextButton(
                        onClick = viewModel::save,
                        enabled = !uiState.isSaving && !uiState.isLoading
                    ) {
                        Icon(Icons.Filled.Check, contentDescription = null, modifier = Modifier.size(18.dp))
                        Spacer(modifier = Modifier.width(4.dp))
                        Text("Save", fontWeight = FontWeight.Bold)
                    }
                }
            )
        }
    ) { innerPadding ->
        if (uiState.isLoading) {
            Box(
                modifier = Modifier
                    .fillMaxSize()
                    .padding(innerPadding),
                contentAlignment = Alignment.Center
            ) {
                CircularProgressIndicator()
            }
            return@Scaffold
        }

        val listState = rememberLazyListState()
        // Scroll to the top whenever validation fails so the error message and required fields are in view.
        LaunchedEffect(uiState.validationError) {
            if (uiState.validationError != null) {
                listState.animateScrollToItem(0)
            }
        }
        val localCoverResolver: (String) -> File? = remember(mediaStore) {
            { fileName -> mediaStore.resolveDisplayFile(MediaCategory.COVER, fileName) }
        }
        val localCoverFile = remember(uiState.localCoverFileName) {
            uiState.localCoverFileName?.let { mediaStore.resolveDisplayFile(MediaCategory.COVER, it) }
        }
        val sortedTracks = remember(uiState.tracks) {
            uiState.tracks.sortedWith(
                compareBy<EditableTrack> { it.discNumber }.thenBy { it.trackNumber }
            )
        }
        val multiDisc = remember(sortedTracks) {
            sortedTracks.map { it.discNumber }.distinct().size > 1
        }
        val trackCardColor = MaterialTheme.colorScheme.surfaceVariant.copy(alpha = 0.35f)

        Box(
            modifier = Modifier
                .fillMaxSize()
                .padding(innerPadding),
            contentAlignment = Alignment.TopCenter
        ) {
            // LazyColumn + parameter-scoped section composables avoid recomposing off-screen cards,
            // chip FlowRows, and large multi-disc tracklists on every form keystroke.
            LazyColumn(
                state = listState,
                modifier = Modifier
                    .widthIn(max = 760.dp)
                    .fillMaxWidth()
                    .fillMaxHeight(),
                contentPadding = PaddingValues(start = 16.dp, end = 16.dp, top = 12.dp, bottom = 36.dp)
            ) {
                if (uiState.duplicates.isNotEmpty() && !uiState.isEditMode) {
                    item(key = "duplicates_warning", contentType = "warning") {
                        DuplicateWarningCard(
                            duplicates = uiState.duplicates,
                            onOpenExisting = onOpenExistingCd,
                            localCoverResolver = localCoverResolver,
                            modifier = Modifier.padding(bottom = 16.dp)
                        )
                    }
                }

                if (uiState.validationError != null) {
                    item(key = "validation_error", contentType = "error") {
                        Text(
                            text = uiState.validationError.orEmpty(),
                            color = MaterialTheme.colorScheme.error,
                            style = MaterialTheme.typography.bodyMedium,
                            fontWeight = FontWeight.Medium,
                            modifier = Modifier.padding(bottom = 16.dp)
                        )
                    }
                }

                // --- Cover Art & Primary Metadata ---
                item(key = "primary_metadata", contentType = "primary_metadata") {
                    PrimaryMetadataSection(
                        title = uiState.title,
                        artist = uiState.artist,
                        coverArtUrl = uiState.coverArtUrl,
                        localCoverFile = localCoverFile,
                        hasValidationError = uiState.validationError != null,
                        onTitleChange = viewModel::updateTitle,
                        onArtistChange = viewModel::updateArtist,
                        onPickCoverForCrop = {
                            pickCoverForCropLauncher.launch(
                                PickVisualMediaRequest(ActivityResultContracts.PickVisualMedia.ImageOnly)
                            )
                        },
                        modifier = Modifier.padding(bottom = 16.dp)
                    )
                }

                // --- Wishlist Toggle ---
                item(key = "wishlist_toggle", contentType = "wishlist_toggle") {
                    WishlistToggleCard(
                        isWishlist = uiState.isWishlist,
                        onWishlistChange = viewModel::updateIsWishlist,
                        modifier = Modifier.padding(bottom = 16.dp)
                    )
                }

                // --- Photos & Screenshots ---
                item(key = "photos_section", contentType = "photos_section") {
                    PhotosSectionCard(
                        photos = uiState.photos,
                        isImportingPhoto = uiState.isImportingPhoto,
                        mediaStore = mediaStore,
                        onPickGallery = {
                            pickPhotosLauncher.launch(
                                PickVisualMediaRequest(ActivityResultContracts.PickVisualMedia.ImageOnly)
                            )
                        },
                        onLaunchCamera = ::launchCameraPhoto,
                        onPreviewPhoto = { file, caption -> previewPhoto = file to caption },
                        onEditCaption = { photo -> editingPhotoCaption = photo },
                        onCropFromPhoto = { photoFile ->
                            scope.launch {
                                cropSourceBitmap = mediaStore.loadBitmapForCropping(sourceFile = photoFile)
                            }
                        },
                        onRemovePhoto = viewModel::removePhoto,
                        modifier = Modifier.padding(bottom = 16.dp)
                    )
                }

                // --- My Copy ---
                item(key = "my_copy_section", contentType = "my_copy_section") {
                    MyCopySectionCard(
                        rating = uiState.rating,
                        condition = uiState.condition,
                        sleeveCondition = uiState.sleeveCondition,
                        isRipped = uiState.isRipped,
                        ripFormat = uiState.ripFormat,
                        rippedDate = uiState.rippedDate,
                        purchasePriceText = uiState.purchasePriceText,
                        estimatedValueText = uiState.estimatedValueText,
                        purchaseDate = uiState.purchaseDate,
                        purchaseStore = uiState.purchaseStore,
                        location = uiState.location,
                        tags = uiState.tags,
                        loanedTo = uiState.loanedTo,
                        loanedDate = uiState.loanedDate,
                        notes = uiState.notes,
                        existingStores = existingStores,
                        existingLocations = existingLocations,
                        existingTags = existingTags,
                        currency = currency,
                        onRatingChange = viewModel::updateRating,
                        onConditionChange = viewModel::updateCondition,
                        onSleeveConditionChange = viewModel::updateSleeveCondition,
                        onIsRippedChange = viewModel::updateIsRipped,
                        onRipFormatChange = viewModel::updateRipFormat,
                        onRippedDateChange = viewModel::updateRippedDate,
                        onPurchasePriceChange = viewModel::updatePurchasePrice,
                        onEstimatedValueChange = viewModel::updateEstimatedValue,
                        onPurchaseDateChange = viewModel::updatePurchaseDate,
                        onPurchaseStoreChange = viewModel::updatePurchaseStore,
                        onLocationChange = viewModel::updateLocation,
                        onToggleTag = viewModel::toggleTag,
                        onLoanedToChange = viewModel::updateLoanedTo,
                        onLoanedDateChange = viewModel::updateLoanedDate,
                        onNotesChange = viewModel::updateNotes,
                        modifier = Modifier.padding(bottom = 16.dp)
                    )
                }

                // --- Release & Pressing Info ---
                item(key = "release_pressing_section", contentType = "release_pressing_section") {
                    ReleasePressingSectionCard(
                        barcode = uiState.barcode,
                        releaseYearText = uiState.releaseYearText,
                        format = uiState.format,
                        discCountText = uiState.discCountText,
                        genre = uiState.genre,
                        label = uiState.label,
                        country = uiState.country,
                        catalogNumber = uiState.catalogNumber,
                        releaseDate = uiState.releaseDate,
                        packagingType = uiState.packagingType,
                        matrixRunout = uiState.matrixRunout,
                        ifpiCode = uiState.ifpiCode,
                        coverArtUrl = uiState.coverArtUrl,
                        onBarcodeChange = viewModel::updateBarcode,
                        onReleaseYearChange = viewModel::updateReleaseYear,
                        onFormatChange = viewModel::updateFormat,
                        onDiscCountChange = viewModel::updateDiscCount,
                        onGenreChange = viewModel::updateGenre,
                        onLabelChange = viewModel::updateLabel,
                        onCountryChange = viewModel::updateCountry,
                        onCatalogNumberChange = viewModel::updateCatalogNumber,
                        onReleaseDateChange = viewModel::updateReleaseDate,
                        onPackagingTypeChange = viewModel::updatePackagingType,
                        onMatrixRunoutChange = viewModel::updateMatrixRunout,
                        onIfpiCodeChange = viewModel::updateIfpiCode,
                        onCoverArtUrlChange = viewModel::updateCoverArtUrl,
                        modifier = Modifier.padding(bottom = 16.dp)
                    )
                }

                // --- Tracklist Editor (Lazily Composed Rows) ---
                item(key = "tracklist_header", contentType = "tracklist_header") {
                    Surface(
                        modifier = Modifier.fillMaxWidth(),
                        shape = RoundedCornerShape(topStart = 16.dp, topEnd = 16.dp),
                        color = trackCardColor
                    ) {
                        Column(
                            modifier = Modifier.padding(
                                start = 16.dp,
                                end = 16.dp,
                                top = 16.dp,
                                bottom = if (sortedTracks.isEmpty()) 4.dp else 8.dp
                            )
                        ) {
                            Text(
                                text = "Tracklist (${uiState.tracks.size})",
                                style = MaterialTheme.typography.titleMedium,
                                fontWeight = FontWeight.Bold
                            )
                            if (sortedTracks.isEmpty()) {
                                Spacer(modifier = Modifier.height(12.dp))
                                Text(
                                    text = "No tracks listed yet.",
                                    style = MaterialTheme.typography.bodySmall,
                                    color = MaterialTheme.colorScheme.onSurfaceVariant
                                )
                            }
                        }
                    }
                }

                if (sortedTracks.isNotEmpty()) {
                    itemsIndexed(
                        items = sortedTracks,
                        key = { _, track -> "edit_track_${track.key}" },
                        contentType = { _, _ -> "edit_track_row" }
                    ) { idx, track ->
                        Surface(
                            modifier = Modifier.fillMaxWidth(),
                            shape = RectangleShape,
                            color = trackCardColor
                        ) {
                            Column(modifier = Modifier.padding(horizontal = 16.dp)) {
                                Row(
                                    modifier = Modifier
                                        .fillMaxWidth()
                                        .padding(vertical = 4.dp),
                                    verticalAlignment = Alignment.CenterVertically
                                ) {
                                    val numberPrefix = if (multiDisc) {
                                        "${track.discNumber}.${track.trackNumber}"
                                    } else {
                                        "${track.trackNumber}."
                                    }
                                    Text(
                                        text = numberPrefix,
                                        style = MaterialTheme.typography.labelMedium,
                                        color = MaterialTheme.colorScheme.outline,
                                        modifier = Modifier.width(34.dp)
                                    )
                                    Text(
                                        text = track.title,
                                        style = MaterialTheme.typography.bodyMedium,
                                        maxLines = 1,
                                        overflow = TextOverflow.Ellipsis,
                                        modifier = Modifier.weight(1f)
                                    )
                                    if (track.durationText.isNotBlank()) {
                                        Text(
                                            text = track.durationText,
                                            style = MaterialTheme.typography.labelSmall,
                                            color = MaterialTheme.colorScheme.outline,
                                            modifier = Modifier.padding(horizontal = 6.dp)
                                        )
                                    }
                                    IconButton(
                                        onClick = { editingTrack = track },
                                        modifier = Modifier.size(32.dp)
                                    ) {
                                        Icon(
                                            Icons.Filled.Edit,
                                            contentDescription = "Edit track",
                                            modifier = Modifier.size(16.dp)
                                        )
                                    }
                                    IconButton(
                                        onClick = { viewModel.removeTrack(track.key) },
                                        modifier = Modifier.size(32.dp)
                                    ) {
                                        Icon(
                                            Icons.Filled.DeleteOutline,
                                            contentDescription = "Remove track",
                                            modifier = Modifier.size(16.dp)
                                        )
                                    }
                                }
                                if (idx < sortedTracks.lastIndex) {
                                    HorizontalDivider(color = MaterialTheme.colorScheme.outlineVariant.copy(alpha = 0.5f))
                                }
                            }
                        }
                    }
                }

                item(key = "tracklist_footer", contentType = "tracklist_footer") {
                    Surface(
                        modifier = Modifier
                            .fillMaxWidth()
                            .padding(bottom = 16.dp),
                        shape = RoundedCornerShape(bottomStart = 16.dp, bottomEnd = 16.dp),
                        color = trackCardColor
                    ) {
                        Box(
                            modifier = Modifier.padding(
                                start = 16.dp,
                                end = 16.dp,
                                top = 10.dp,
                                bottom = 16.dp
                            )
                        ) {
                            OutlinedButton(
                                onClick = { showAddTrackDialog = true },
                                modifier = Modifier.fillMaxWidth()
                            ) {
                                Icon(Icons.Filled.Add, contentDescription = null, modifier = Modifier.size(18.dp))
                                Spacer(modifier = Modifier.width(6.dp))
                                Text("Add Track")
                            }
                        }
                    }
                }

                item(key = "save_button", contentType = "save_button") {
                    Button(
                        onClick = viewModel::save,
                        enabled = !uiState.isSaving,
                        modifier = Modifier.fillMaxWidth()
                    ) {
                        Text(
                            when {
                                uiState.isEditMode -> "Save Changes"
                                uiState.isWishlist -> "Add to Wishlist"
                                else -> "Add to My Collection"
                            }
                        )
                    }
                }
            }
        }
    }

    // --- Dialogs & Crop Overlay ---

    cropSourceBitmap?.let { bitmap ->
        CoverCropDialog(
            sourceBitmap = bitmap,
            onConfirmCrop = { cropped ->
                viewModel.applyCroppedCover(cropped)
                cropSourceBitmap = null
            },
            onDismiss = { cropSourceBitmap = null }
        )
    }

    if (showDiscardDialog) {
        AlertDialog(
            onDismissRequest = { showDiscardDialog = false },
            title = { Text("Discard unsaved changes?") },
            text = { Text("You have unsaved edits. Leaving now will discard your changes and remove any newly staged photos.") },
            confirmButton = {
                TextButton(
                    onClick = {
                        showDiscardDialog = false
                        onNavigateBack()
                    }
                ) {
                    Text("Discard")
                }
            },
            dismissButton = {
                TextButton(onClick = { showDiscardDialog = false }) {
                    Text("Keep Editing")
                }
            }
        )
    }

    if (showAddTrackDialog) {
        val defaultDisc = uiState.tracks.maxOfOrNull { it.discNumber } ?: 1
        TrackEditorDialog(
            dialogTitle = "Add Track",
            initialDisc = defaultDisc,
            initialTrackNum = (uiState.tracks.filter { it.discNumber == defaultDisc }.maxOfOrNull { it.trackNumber } ?: 0) + 1,
            initialTitle = "",
            initialDuration = "",
            showTrackNumberField = false,
            onDismiss = { showAddTrackDialog = false },
            onConfirm = { disc, _, title, duration ->
                viewModel.addTrack(disc, title, duration)
                showAddTrackDialog = false
            }
        )
    }

    editingTrack?.let { current ->
        TrackEditorDialog(
            dialogTitle = "Edit Track",
            initialDisc = current.discNumber,
            initialTrackNum = current.trackNumber,
            initialTitle = current.title,
            initialDuration = current.durationText,
            showTrackNumberField = true,
            onDismiss = { editingTrack = null },
            onConfirm = { disc, num, title, duration ->
                viewModel.updateTrack(current.key, disc, num, title, duration)
                editingTrack = null
            }
        )
    }

    editingPhotoCaption?.let { photo ->
        var caption by remember(photo.key) { mutableStateOf(photo.caption) }
        AlertDialog(
            onDismissRequest = { editingPhotoCaption = null },
            title = { Text("Photo / Screenshot Label") },
            text = {
                OutlinedTextField(
                    value = caption,
                    onValueChange = { caption = it },
                    label = { Text("Caption (e.g. Front Cover, Booklet, Screenshot)") },
                    singleLine = true,
                    modifier = Modifier.fillMaxWidth()
                )
            },
            confirmButton = {
                Button(onClick = {
                    viewModel.updatePhotoCaption(photo.key, caption)
                    editingPhotoCaption = null
                }) {
                    Text("Save")
                }
            },
            dismissButton = {
                TextButton(onClick = { editingPhotoCaption = null }) {
                    Text("Cancel")
                }
            }
        )
    }

    previewPhoto?.let { (file, caption) ->
        FullScreenImageDialog(
            imageModel = file,
            caption = caption,
            onDismiss = { previewPhoto = null }
        )
    }
}

// --- Scoped Form Sections ---

/** Primary cover art cropper paired with required album title and artist fields. */
@Composable
private fun PrimaryMetadataSection(
    title: String,
    artist: String,
    coverArtUrl: String,
    localCoverFile: File?,
    hasValidationError: Boolean,
    onTitleChange: (String) -> Unit,
    onArtistChange: (String) -> Unit,
    onPickCoverForCrop: () -> Unit,
    modifier: Modifier = Modifier
) {
    Row(
        modifier = modifier.fillMaxWidth(),
        horizontalArrangement = Arrangement.spacedBy(14.dp),
        verticalAlignment = Alignment.Top
    ) {
        Column(horizontalAlignment = Alignment.CenterHorizontally) {
            AlbumCoverImage(
                coverArtUrl = coverArtUrl.ifBlank { null },
                localCoverFile = localCoverFile,
                contentDescription = title.ifBlank { "Album cover" },
                modifier = Modifier
                    .size(104.dp)
                    .clickable(onClick = onPickCoverForCrop),
                cornerRadius = 12.dp
            )
            TextButton(onClick = onPickCoverForCrop) {
                Icon(Icons.Filled.Crop, contentDescription = null, modifier = Modifier.size(14.dp))
                Spacer(modifier = Modifier.width(3.dp))
                Text("Crop Cover", style = MaterialTheme.typography.labelSmall)
            }
        }
        Column(
            modifier = Modifier.weight(1f),
            verticalArrangement = Arrangement.spacedBy(8.dp)
        ) {
            OutlinedTextField(
                value = title,
                onValueChange = onTitleChange,
                label = { Text("Album Title *") },
                isError = hasValidationError && title.isBlank(),
                singleLine = true,
                modifier = Modifier.fillMaxWidth()
            )
            OutlinedTextField(
                value = artist,
                onValueChange = onArtistChange,
                label = { Text("Artist *") },
                isError = hasValidationError && artist.isBlank(),
                singleLine = true,
                modifier = Modifier.fillMaxWidth()
            )
        }
    }
}

/** Toggle card switching between an owned collection entry and a wishlist target. */
@Composable
private fun WishlistToggleCard(
    isWishlist: Boolean,
    onWishlistChange: (Boolean) -> Unit,
    modifier: Modifier = Modifier
) {
    Card(
        modifier = modifier.fillMaxWidth(),
        shape = RoundedCornerShape(14.dp),
        colors = CardDefaults.cardColors(
            containerColor = MaterialTheme.colorScheme.secondaryContainer.copy(alpha = 0.35f)
        )
    ) {
        Row(
            modifier = Modifier
                .fillMaxWidth()
                .padding(horizontal = 16.dp, vertical = 10.dp),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.SpaceBetween
        ) {
            Column(modifier = Modifier.weight(1f)) {
                Text(
                    text = "Save to Wishlist (Want to Buy)",
                    style = MaterialTheme.typography.bodyMedium,
                    fontWeight = FontWeight.SemiBold
                )
                Text(
                    text = "Track CDs you're hunting for instead of owned copies",
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant
                )
            }
            Switch(
                checked = isWishlist,
                onCheckedChange = onWishlistChange
            )
        }
    }
}

/** Gallery and camera photo attachment strip with captioning and square cover crop triggers. */
@Composable
private fun PhotosSectionCard(
    photos: List<EditablePhoto>,
    isImportingPhoto: Boolean,
    mediaStore: CdMediaStore,
    onPickGallery: () -> Unit,
    onLaunchCamera: () -> Unit,
    onPreviewPhoto: (File, String) -> Unit,
    onEditCaption: (EditablePhoto) -> Unit,
    onCropFromPhoto: (File) -> Unit,
    onRemovePhoto: (Long) -> Unit,
    modifier: Modifier = Modifier
) {
    SectionCard(title = "Photos & Screenshots (${photos.size})", modifier = modifier) {
        Text(
            text = "Attach photos of your CD cover, booklet, disc, or screenshots. Tap 'Crop Cover' on any photo to frame a square cover.",
            style = MaterialTheme.typography.bodySmall,
            color = MaterialTheme.colorScheme.onSurfaceVariant
        )
        Spacer(modifier = Modifier.height(10.dp))
        Row(
            modifier = Modifier.fillMaxWidth(),
            horizontalArrangement = Arrangement.spacedBy(10.dp)
        ) {
            OutlinedButton(
                onClick = onPickGallery,
                enabled = !isImportingPhoto,
                modifier = Modifier.weight(1f)
            ) {
                Icon(Icons.Filled.PhotoLibrary, contentDescription = null, modifier = Modifier.size(18.dp))
                Spacer(modifier = Modifier.width(6.dp))
                Text("Gallery")
            }
            OutlinedButton(
                onClick = onLaunchCamera,
                enabled = !isImportingPhoto,
                modifier = Modifier.weight(1f)
            ) {
                Icon(Icons.Filled.AddAPhoto, contentDescription = null, modifier = Modifier.size(18.dp))
                Spacer(modifier = Modifier.width(6.dp))
                Text("Camera")
            }
        }

        if (isImportingPhoto) {
            Spacer(modifier = Modifier.height(8.dp))
            LinearProgressIndicator(modifier = Modifier.fillMaxWidth())
        }

        if (photos.isNotEmpty()) {
            Spacer(modifier = Modifier.height(12.dp))
            LazyRow(horizontalArrangement = Arrangement.spacedBy(10.dp)) {
                items(photos, key = { it.key }) { photo ->
                    val photoFile = remember(photo.fileName) {
                        mediaStore.resolveDisplayFile(MediaCategory.PHOTO, photo.fileName)
                    }
                    Card(
                        shape = RoundedCornerShape(12.dp),
                        colors = CardDefaults.cardColors(
                            containerColor = MaterialTheme.colorScheme.surface
                        ),
                        modifier = Modifier.width(142.dp)
                    ) {
                        Column(modifier = Modifier.padding(6.dp)) {
                            AsyncImage(
                                model = photoFile,
                                contentDescription = photo.caption.ifBlank { "CD photo" },
                                contentScale = ContentScale.Crop,
                                modifier = Modifier
                                    .fillMaxWidth()
                                    .height(104.dp)
                                    .clip(RoundedCornerShape(8.dp))
                                    .clickable { onPreviewPhoto(photoFile, photo.caption) }
                            )
                            Spacer(modifier = Modifier.height(4.dp))
                            Text(
                                text = photo.caption.ifBlank { "Tap to label" },
                                style = MaterialTheme.typography.labelSmall,
                                color = if (photo.caption.isBlank()) {
                                    MaterialTheme.colorScheme.outline
                                } else {
                                    MaterialTheme.colorScheme.onSurface
                                },
                                maxLines = 1,
                                overflow = TextOverflow.Ellipsis,
                                modifier = Modifier
                                    .fillMaxWidth()
                                    .clickable { onEditCaption(photo) }
                                    .padding(horizontal = 2.dp)
                            )
                            Row(
                                modifier = Modifier.fillMaxWidth(),
                                horizontalArrangement = Arrangement.SpaceBetween,
                                verticalAlignment = Alignment.CenterVertically
                            ) {
                                TextButton(
                                    onClick = { onCropFromPhoto(photoFile) },
                                    modifier = Modifier.height(30.dp)
                                ) {
                                    Text("Crop Cover", style = MaterialTheme.typography.labelSmall)
                                }
                                IconButton(
                                    onClick = { onRemovePhoto(photo.key) },
                                    modifier = Modifier.size(28.dp)
                                ) {
                                    Icon(
                                        Icons.Filled.DeleteOutline,
                                        contentDescription = "Remove photo",
                                        modifier = Modifier.size(16.dp)
                                    )
                                }
                            }
                        }
                    }
                }
            }
        }
    }
}

/** Personal copy metadata card (rating, condition grades, rip status, pricing, tags, loan, and notes). */
@OptIn(ExperimentalLayoutApi::class)
@Composable
private fun MyCopySectionCard(
    rating: Int,
    condition: CdCondition,
    sleeveCondition: CdCondition,
    isRipped: Boolean,
    ripFormat: String,
    rippedDate: String,
    purchasePriceText: String,
    estimatedValueText: String,
    purchaseDate: String,
    purchaseStore: String,
    location: String,
    tags: List<String>,
    loanedTo: String,
    loanedDate: String,
    notes: String,
    existingStores: List<String>,
    existingLocations: List<String>,
    existingTags: List<String>,
    currency: AppCurrency,
    onRatingChange: (Int) -> Unit,
    onConditionChange: (CdCondition) -> Unit,
    onSleeveConditionChange: (CdCondition) -> Unit,
    onIsRippedChange: (Boolean) -> Unit,
    onRipFormatChange: (String) -> Unit,
    onRippedDateChange: (String) -> Unit,
    onPurchasePriceChange: (String) -> Unit,
    onEstimatedValueChange: (String) -> Unit,
    onPurchaseDateChange: (String) -> Unit,
    onPurchaseStoreChange: (String) -> Unit,
    onLocationChange: (String) -> Unit,
    onToggleTag: (String) -> Unit,
    onLoanedToChange: (String) -> Unit,
    onLoanedDateChange: (String) -> Unit,
    onNotesChange: (String) -> Unit,
    modifier: Modifier = Modifier
) {
    SectionCard(title = "My Copy", modifier = modifier) {
        Text(
            text = "Rating",
            style = MaterialTheme.typography.labelLarge,
            color = MaterialTheme.colorScheme.onSurfaceVariant
        )
        Spacer(modifier = Modifier.height(6.dp))
        Row(
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(12.dp)
        ) {
            StarRatingBar(
                rating = rating,
                starSize = 32.dp,
                onRatingChanged = onRatingChange
            )
            Text(
                text = if (rating == 0) "Unrated" else "$rating / 5",
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant
            )
        }

        Spacer(modifier = Modifier.height(14.dp))
        ConditionChipRow(
            label = "Disc / Media Condition",
            selected = condition,
            onSelect = onConditionChange
        )

        Spacer(modifier = Modifier.height(12.dp))
        ConditionChipRow(
            label = "Case / Booklet Condition",
            selected = sleeveCondition,
            onSelect = onSleeveConditionChange
        )

        Spacer(modifier = Modifier.height(12.dp))
        Row(
            modifier = Modifier.fillMaxWidth(),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.SpaceBetween
        ) {
            Column(modifier = Modifier.weight(1f)) {
                Text(
                    text = "Ripped to Digital Library",
                    style = MaterialTheme.typography.bodyMedium,
                    fontWeight = FontWeight.Medium
                )
                Text(
                    text = "Track lossless FLAC/ALAC or MP3 rips",
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant
                )
            }
            Switch(
                checked = isRipped,
                onCheckedChange = onIsRippedChange
            )
        }
        if (isRipped) {
            Spacer(modifier = Modifier.height(6.dp))
            FlowRow(
                horizontalArrangement = Arrangement.spacedBy(6.dp),
                verticalArrangement = Arrangement.spacedBy(4.dp)
            ) {
                AddEditCdViewModel.PRESET_RIP_FORMATS.forEach { fmt ->
                    FilterChip(
                        selected = ripFormat.equals(fmt, ignoreCase = true),
                        onClick = { onRipFormatChange(fmt) },
                        label = { Text(fmt) }
                    )
                }
            }
            Spacer(modifier = Modifier.height(6.dp))
            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.spacedBy(10.dp),
                verticalAlignment = Alignment.CenterVertically
            ) {
                OutlinedTextField(
                    value = ripFormat,
                    onValueChange = onRipFormatChange,
                    label = { Text("Rip Format") },
                    singleLine = true,
                    modifier = Modifier.weight(1f)
                )
                IsoDateTextField(
                    value = rippedDate,
                    onValueChange = onRippedDateChange,
                    label = "Rip Date",
                    modifier = Modifier.weight(1f)
                )
                TextButton(onClick = { onRippedDateChange(LocalDate.now().toString()) }) {
                    Text("Today")
                }
            }
        }

        Spacer(modifier = Modifier.height(12.dp))
        Row(
            modifier = Modifier.fillMaxWidth(),
            horizontalArrangement = Arrangement.spacedBy(10.dp)
        ) {
            OutlinedTextField(
                value = purchasePriceText,
                onValueChange = onPurchasePriceChange,
                label = { Text("Price Paid") },
                prefix = { Text(PriceUtils.currencySymbol(currency)) },
                placeholder = { Text("0.00") },
                singleLine = true,
                keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Decimal),
                modifier = Modifier.weight(1f)
            )
            OutlinedTextField(
                value = estimatedValueText,
                onValueChange = onEstimatedValueChange,
                label = { Text("Est. Value") },
                prefix = { Text(PriceUtils.currencySymbol(currency)) },
                placeholder = { Text("0.00") },
                singleLine = true,
                keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Decimal),
                modifier = Modifier.weight(1f)
            )
        }

        Spacer(modifier = Modifier.height(10.dp))
        Row(
            modifier = Modifier.fillMaxWidth(),
            horizontalArrangement = Arrangement.spacedBy(10.dp),
            verticalAlignment = Alignment.CenterVertically
        ) {
            IsoDateTextField(
                value = purchaseDate,
                onValueChange = onPurchaseDateChange,
                label = "Purchase Date",
                modifier = Modifier.weight(1f)
            )
            TextButton(onClick = { onPurchaseDateChange(LocalDate.now().toString()) }) {
                Text("Today")
            }
        }

        Spacer(modifier = Modifier.height(10.dp))
        OutlinedTextField(
            value = purchaseStore,
            onValueChange = onPurchaseStoreChange,
            label = { Text("Where Bought / Source") },
            placeholder = { Text("Record shop, Goodwill, Discogs, Gift...") },
            singleLine = true,
            modifier = Modifier.fillMaxWidth()
        )
        StoreSuggestionChips(
            existingStores = existingStores,
            onSelectStore = onPurchaseStoreChange
        )

        Spacer(modifier = Modifier.height(12.dp))
        OutlinedTextField(
            value = location,
            onValueChange = onLocationChange,
            label = { Text("Shelf / Storage Location") },
            placeholder = { Text("e.g., Living Room Shelf A") },
            singleLine = true,
            modifier = Modifier.fillMaxWidth()
        )
        if (existingLocations.isNotEmpty()) {
            LocationSuggestionChips(
                existingLocations = existingLocations,
                onSelectLocation = onLocationChange
            )
        }

        // Custom tags isolate their own local text-input state so typing doesn't recompose sibling fields.
        Spacer(modifier = Modifier.height(14.dp))
        CustomTagsSection(
            selectedTags = tags,
            existingTags = existingTags,
            onToggleTag = onToggleTag
        )

        // Loan tracker fields
        Spacer(modifier = Modifier.height(12.dp))
        Row(
            modifier = Modifier.fillMaxWidth(),
            horizontalArrangement = Arrangement.spacedBy(10.dp)
        ) {
            OutlinedTextField(
                value = loanedTo,
                onValueChange = onLoanedToChange,
                label = { Text("Loaned To") },
                placeholder = { Text("Friend's name") },
                singleLine = true,
                modifier = Modifier.weight(1.2f)
            )
            IsoDateTextField(
                value = loanedDate,
                onValueChange = onLoanedDateChange,
                label = "Loan Date",
                modifier = Modifier.weight(1f)
            )
        }

        Spacer(modifier = Modifier.height(10.dp))
        OutlinedTextField(
            value = notes,
            onValueChange = onNotesChange,
            label = { Text("Personal Notes") },
            placeholder = { Text("Signed copy, Japanese obi strip, scratched case, gift from...") },
            minLines = 2,
            maxLines = 5,
            modifier = Modifier.fillMaxWidth()
        )
    }
}

/** Isolated Goldmine condition grade chip selector so unrelated text edits skip chip recomposition. */
@OptIn(ExperimentalLayoutApi::class)
@Composable
private fun ConditionChipRow(
    label: String,
    selected: CdCondition,
    onSelect: (CdCondition) -> Unit
) {
    Text(
        text = "$label — ${selected.displayLabel}",
        style = MaterialTheme.typography.labelLarge,
        color = MaterialTheme.colorScheme.onSurfaceVariant
    )
    Spacer(modifier = Modifier.height(6.dp))
    FlowRow(
        horizontalArrangement = Arrangement.spacedBy(6.dp),
        verticalArrangement = Arrangement.spacedBy(4.dp)
    ) {
        CdCondition.entries.forEach { cond ->
            FilterChip(
                selected = selected == cond,
                onClick = { onSelect(cond) },
                label = {
                    Text(if (cond == CdCondition.UNSPECIFIED) "None" else cond.shortLabel)
                }
            )
        }
    }
}

/** Isolated store suggestion chip strip keyed only to [existingStores]. */
@OptIn(ExperimentalLayoutApi::class)
@Composable
private fun StoreSuggestionChips(
    existingStores: List<String>,
    onSelectStore: (String) -> Unit
) {
    val storeSuggestions = remember(existingStores) {
        (existingStores + AddEditCdViewModel.PRESET_STORES).distinctBy { it.lowercase() }.take(6)
    }
    Spacer(modifier = Modifier.height(4.dp))
    FlowRow(
        horizontalArrangement = Arrangement.spacedBy(6.dp),
        verticalArrangement = Arrangement.spacedBy(2.dp)
    ) {
        storeSuggestions.forEach { store ->
            SuggestionChip(
                onClick = { onSelectStore(store) },
                label = { Text(store) }
            )
        }
    }
}

/** Isolated shelf-location suggestion chip strip keyed only to [existingLocations]. */
@OptIn(ExperimentalLayoutApi::class)
@Composable
private fun LocationSuggestionChips(
    existingLocations: List<String>,
    onSelectLocation: (String) -> Unit
) {
    Spacer(modifier = Modifier.height(6.dp))
    FlowRow(
        horizontalArrangement = Arrangement.spacedBy(6.dp),
        verticalArrangement = Arrangement.spacedBy(2.dp)
    ) {
        existingLocations.take(8).forEach { loc ->
            SuggestionChip(
                onClick = { onSelectLocation(loc) },
                label = { Text(loc) }
            )
        }
    }
}

/** Tag chip picker and free-text tag adder owning its own local draft input state. */
@OptIn(ExperimentalLayoutApi::class)
@Composable
private fun CustomTagsSection(
    selectedTags: List<String>,
    existingTags: List<String>,
    onToggleTag: (String) -> Unit
) {
    var customTagInput by remember { mutableStateOf("") }
    Text(
        text = "Custom Tags",
        style = MaterialTheme.typography.labelLarge,
        color = MaterialTheme.colorScheme.onSurfaceVariant
    )
    Spacer(modifier = Modifier.height(6.dp))
    val allSuggestedTags = remember(selectedTags, existingTags) {
        (selectedTags + existingTags + AddEditCdViewModel.PRESET_TAGS)
            .distinctBy { it.lowercase() }
    }
    FlowRow(
        horizontalArrangement = Arrangement.spacedBy(6.dp),
        verticalArrangement = Arrangement.spacedBy(4.dp)
    ) {
        allSuggestedTags.forEach { tag ->
            val selected = selectedTags.any { it.equals(tag, ignoreCase = true) }
            FilterChip(
                selected = selected,
                onClick = { onToggleTag(tag) },
                label = { Text("#$tag") }
            )
        }
    }
    Spacer(modifier = Modifier.height(6.dp))
    Row(
        modifier = Modifier.fillMaxWidth(),
        horizontalArrangement = Arrangement.spacedBy(8.dp),
        verticalAlignment = Alignment.CenterVertically
    ) {
        OutlinedTextField(
            value = customTagInput,
            onValueChange = { customTagInput = it },
            label = { Text("Add custom tag") },
            singleLine = true,
            modifier = Modifier.weight(1f)
        )
        OutlinedButton(
            onClick = {
                if (customTagInput.isNotBlank()) {
                    onToggleTag(customTagInput)
                    customTagInput = ""
                }
            }
        ) {
            Text("Add")
        }
    }
}

/** Discogs/MusicBrainz release pressing details card isolated from personal-copy form edits. */
@OptIn(ExperimentalLayoutApi::class)
@Composable
private fun ReleasePressingSectionCard(
    barcode: String,
    releaseYearText: String,
    format: String,
    discCountText: String,
    genre: String,
    label: String,
    country: String,
    catalogNumber: String,
    releaseDate: String,
    packagingType: String,
    matrixRunout: String,
    ifpiCode: String,
    coverArtUrl: String,
    onBarcodeChange: (String) -> Unit,
    onReleaseYearChange: (String) -> Unit,
    onFormatChange: (String) -> Unit,
    onDiscCountChange: (String) -> Unit,
    onGenreChange: (String) -> Unit,
    onLabelChange: (String) -> Unit,
    onCountryChange: (String) -> Unit,
    onCatalogNumberChange: (String) -> Unit,
    onReleaseDateChange: (String) -> Unit,
    onPackagingTypeChange: (String) -> Unit,
    onMatrixRunoutChange: (String) -> Unit,
    onIfpiCodeChange: (String) -> Unit,
    onCoverArtUrlChange: (String) -> Unit,
    modifier: Modifier = Modifier
) {
    SectionCard(title = "Release & Pressing Info", modifier = modifier) {
        OutlinedTextField(
            value = barcode,
            onValueChange = onBarcodeChange,
            label = { Text("Barcode (UPC / EAN)") },
            singleLine = true,
            keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Number),
            modifier = Modifier.fillMaxWidth()
        )
        Spacer(modifier = Modifier.height(10.dp))
        Row(
            modifier = Modifier.fillMaxWidth(),
            horizontalArrangement = Arrangement.spacedBy(10.dp)
        ) {
            OutlinedTextField(
                value = releaseYearText,
                onValueChange = onReleaseYearChange,
                label = { Text("Year") },
                singleLine = true,
                keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Number),
                modifier = Modifier.weight(1f)
            )
            OutlinedTextField(
                value = format,
                onValueChange = onFormatChange,
                label = { Text("Format") },
                singleLine = true,
                modifier = Modifier.weight(1.2f)
            )
            OutlinedTextField(
                value = discCountText,
                onValueChange = onDiscCountChange,
                label = { Text("Discs") },
                singleLine = true,
                keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Number),
                modifier = Modifier.weight(0.8f)
            )
        }
        Spacer(modifier = Modifier.height(10.dp))
        OutlinedTextField(
            value = genre,
            onValueChange = onGenreChange,
            label = { Text("Genre") },
            singleLine = true,
            modifier = Modifier.fillMaxWidth()
        )
        Spacer(modifier = Modifier.height(10.dp))
        Row(
            modifier = Modifier.fillMaxWidth(),
            horizontalArrangement = Arrangement.spacedBy(10.dp)
        ) {
            OutlinedTextField(
                value = label,
                onValueChange = onLabelChange,
                label = { Text("Record Label") },
                singleLine = true,
                modifier = Modifier.weight(1.3f)
            )
            OutlinedTextField(
                value = country,
                onValueChange = onCountryChange,
                label = { Text("Country") },
                singleLine = true,
                modifier = Modifier.weight(0.7f)
            )
        }
        Spacer(modifier = Modifier.height(10.dp))
        Row(
            modifier = Modifier.fillMaxWidth(),
            horizontalArrangement = Arrangement.spacedBy(10.dp)
        ) {
            OutlinedTextField(
                value = catalogNumber,
                onValueChange = onCatalogNumberChange,
                label = { Text("Catalog #") },
                singleLine = true,
                modifier = Modifier.weight(1f)
            )
            OutlinedTextField(
                value = releaseDate,
                onValueChange = onReleaseDateChange,
                label = { Text("Release Date") },
                placeholder = { Text("YYYY-MM-DD") },
                singleLine = true,
                modifier = Modifier.weight(1f)
            )
        }
        Spacer(modifier = Modifier.height(10.dp))
        OutlinedTextField(
            value = packagingType,
            onValueChange = onPackagingTypeChange,
            label = { Text("Packaging Type") },
            placeholder = { Text("Jewel Case, Digipak, Mini-LP / Obi...") },
            singleLine = true,
            modifier = Modifier.fillMaxWidth()
        )
        Spacer(modifier = Modifier.height(4.dp))
        PackagingPresetChips(onSelectPackaging = onPackagingTypeChange)
        Spacer(modifier = Modifier.height(10.dp))
        Row(
            modifier = Modifier.fillMaxWidth(),
            horizontalArrangement = Arrangement.spacedBy(10.dp)
        ) {
            OutlinedTextField(
                value = matrixRunout,
                onValueChange = onMatrixRunoutChange,
                label = { Text("Matrix / Runout") },
                singleLine = true,
                modifier = Modifier.weight(1.3f)
            )
            OutlinedTextField(
                value = ifpiCode,
                onValueChange = onIfpiCodeChange,
                label = { Text("IFPI SID") },
                singleLine = true,
                modifier = Modifier.weight(0.9f)
            )
        }
        Spacer(modifier = Modifier.height(10.dp))
        OutlinedTextField(
            value = coverArtUrl,
            onValueChange = onCoverArtUrlChange,
            label = { Text("Cover Art Image URL") },
            singleLine = true,
            modifier = Modifier.fillMaxWidth()
        )
    }
}

/** Static packaging preset suggestion strip kept separate from text field recompositions. */
@OptIn(ExperimentalLayoutApi::class)
@Composable
private fun PackagingPresetChips(onSelectPackaging: (String) -> Unit) {
    FlowRow(
        horizontalArrangement = Arrangement.spacedBy(6.dp),
        verticalArrangement = Arrangement.spacedBy(2.dp)
    ) {
        AddEditCdViewModel.PRESET_PACKAGING.forEach { pkg ->
            SuggestionChip(
                onClick = { onSelectPackaging(pkg) },
                label = { Text(pkg) }
            )
        }
    }
}

// --- Reusable Form Components ---

/** Rounded tinted container card grouping related sections of the Add/Edit CD form. */
@Composable
private fun SectionCard(
    title: String,
    modifier: Modifier = Modifier,
    content: @Composable () -> Unit
) {
    Card(
        modifier = modifier.fillMaxWidth(),
        shape = RoundedCornerShape(16.dp),
        colors = CardDefaults.cardColors(
            containerColor = MaterialTheme.colorScheme.surfaceVariant.copy(alpha = 0.35f)
        )
    ) {
        Column(modifier = Modifier.padding(16.dp)) {
            Text(
                text = title,
                style = MaterialTheme.typography.titleMedium,
                fontWeight = FontWeight.Bold
            )
            Spacer(modifier = Modifier.height(12.dp))
            content()
        }
    }
}

/**
 * Dialog for adding a new track or editing an existing track's disc number, track number,
 * duration (`mm:ss`), and title.
 *
 * @param showTrackNumberField When `false` (add mode), the track number field is omitted and
 * [AddEditCdViewModel.addTrack] automatically appends to the selected disc.
 */
@Composable
private fun TrackEditorDialog(
    dialogTitle: String,
    initialDisc: Int,
    initialTrackNum: Int,
    initialTitle: String,
    initialDuration: String,
    showTrackNumberField: Boolean,
    onDismiss: () -> Unit,
    onConfirm: (disc: Int, trackNum: Int, title: String, duration: String) -> Unit
) {
    var discText by remember { mutableStateOf(initialDisc.toString()) }
    var trackNumText by remember { mutableStateOf(initialTrackNum.toString()) }
    var title by remember { mutableStateOf(initialTitle) }
    var duration by remember { mutableStateOf(initialDuration) }

    AlertDialog(
        onDismissRequest = onDismiss,
        title = { Text(dialogTitle) },
        text = {
            Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    OutlinedTextField(
                        value = discText,
                        onValueChange = { if (it.all(Char::isDigit)) discText = it },
                        label = { Text("Disc") },
                        singleLine = true,
                        keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Number),
                        modifier = Modifier.weight(1f)
                    )
                    if (showTrackNumberField) {
                        OutlinedTextField(
                            value = trackNumText,
                            onValueChange = { if (it.all(Char::isDigit)) trackNumText = it },
                            label = { Text("Track #") },
                            singleLine = true,
                            keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Number),
                            modifier = Modifier.weight(1f)
                        )
                    }
                    OutlinedTextField(
                        value = duration,
                        onValueChange = { duration = it },
                        label = { Text("Length") },
                        placeholder = { Text("3:45") },
                        singleLine = true,
                        modifier = Modifier.weight(1.2f)
                    )
                }
                OutlinedTextField(
                    value = title,
                    onValueChange = { title = it },
                    label = { Text("Track Title") },
                    singleLine = true,
                    modifier = Modifier.fillMaxWidth()
                )
            }
        },
        confirmButton = {
            Button(
                onClick = {
                    onConfirm(
                        discText.toIntOrNull()?.coerceAtLeast(1) ?: 1,
                        trackNumText.toIntOrNull()?.coerceAtLeast(1) ?: initialTrackNum,
                        title.trim(),
                        duration.trim()
                    )
                },
                enabled = title.isNotBlank()
            ) {
                Text("Save")
            }
        },
        dismissButton = {
            TextButton(onClick = onDismiss) {
                Text("Cancel")
            }
        }
    )
}
