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
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.lazy.LazyRow
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.foundation.verticalScroll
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
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.core.content.ContextCompat
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import coil.compose.AsyncImage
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
    var customTagInput by remember { mutableStateOf("") }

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

        val scrollState = rememberScrollState()
        // Scroll to the top whenever validation fails so the error message and required fields are in view.
        LaunchedEffect(uiState.validationError) {
            if (uiState.validationError != null) {
                scrollState.animateScrollTo(0)
            }
        }
        val localCoverResolver: (String) -> java.io.File? = remember(mediaStore) {
            { fileName -> mediaStore.resolveDisplayFile(MediaCategory.COVER, fileName) }
        }

        Box(
            modifier = Modifier
                .fillMaxSize()
                .padding(innerPadding),
            contentAlignment = Alignment.TopCenter
        ) {
            Column(
                modifier = Modifier
                    .widthIn(max = 760.dp)
                    .fillMaxWidth()
                    .verticalScroll(scrollState)
                    .padding(horizontal = 16.dp, vertical = 12.dp),
                verticalArrangement = Arrangement.spacedBy(16.dp)
            ) {
            if (uiState.duplicates.isNotEmpty() && !uiState.isEditMode) {
                DuplicateWarningCard(
                    duplicates = uiState.duplicates,
                    onOpenExisting = onOpenExistingCd,
                    localCoverResolver = localCoverResolver
                )
            }

            if (uiState.validationError != null) {
                Text(
                    text = uiState.validationError.orEmpty(),
                    color = MaterialTheme.colorScheme.error,
                    style = MaterialTheme.typography.bodyMedium,
                    fontWeight = FontWeight.Medium
                )
            }

            // --- Cover Art & Primary Metadata ---
            // Cover art is tappable to pick and crop a square local cover.
            val localCoverFile = remember(uiState.localCoverFileName) {
                uiState.localCoverFileName?.let { mediaStore.resolveDisplayFile(MediaCategory.COVER, it) }
            }
            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.spacedBy(14.dp),
                verticalAlignment = Alignment.Top
            ) {
                Column(horizontalAlignment = Alignment.CenterHorizontally) {
                    AlbumCoverImage(
                        coverArtUrl = uiState.coverArtUrl.ifBlank { null },
                        localCoverFile = localCoverFile,
                        contentDescription = uiState.title.ifBlank { "Album cover" },
                        modifier = Modifier
                            .size(104.dp)
                            .clickable {
                                pickCoverForCropLauncher.launch(
                                    PickVisualMediaRequest(ActivityResultContracts.PickVisualMedia.ImageOnly)
                                )
                            },
                        cornerRadius = 12.dp
                    )
                    TextButton(
                        onClick = {
                            pickCoverForCropLauncher.launch(
                                PickVisualMediaRequest(ActivityResultContracts.PickVisualMedia.ImageOnly)
                            )
                        }
                    ) {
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
                        value = uiState.title,
                        onValueChange = viewModel::updateTitle,
                        label = { Text("Album Title *") },
                        isError = uiState.validationError != null && uiState.title.isBlank(),
                        singleLine = true,
                        modifier = Modifier.fillMaxWidth()
                    )
                    OutlinedTextField(
                        value = uiState.artist,
                        onValueChange = viewModel::updateArtist,
                        label = { Text("Artist *") },
                        isError = uiState.validationError != null && uiState.artist.isBlank(),
                        singleLine = true,
                        modifier = Modifier.fillMaxWidth()
                    )
                }
            }

            // --- Wishlist Toggle ---
            Card(
                modifier = Modifier.fillMaxWidth(),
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
                        checked = uiState.isWishlist,
                        onCheckedChange = viewModel::updateIsWishlist
                    )
                }
            }

            // --- Photos & Screenshots ---
            SectionCard(title = "Photos & Screenshots (${uiState.photos.size})") {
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
                        onClick = {
                            pickPhotosLauncher.launch(
                                PickVisualMediaRequest(ActivityResultContracts.PickVisualMedia.ImageOnly)
                            )
                        },
                        enabled = !uiState.isImportingPhoto,
                        modifier = Modifier.weight(1f)
                    ) {
                        Icon(Icons.Filled.PhotoLibrary, contentDescription = null, modifier = Modifier.size(18.dp))
                        Spacer(modifier = Modifier.width(6.dp))
                        Text("Gallery")
                    }
                    OutlinedButton(
                        onClick = ::launchCameraPhoto,
                        enabled = !uiState.isImportingPhoto,
                        modifier = Modifier.weight(1f)
                    ) {
                        Icon(Icons.Filled.AddAPhoto, contentDescription = null, modifier = Modifier.size(18.dp))
                        Spacer(modifier = Modifier.width(6.dp))
                        Text("Camera")
                    }
                }

                if (uiState.isImportingPhoto) {
                    Spacer(modifier = Modifier.height(8.dp))
                    LinearProgressIndicator(modifier = Modifier.fillMaxWidth())
                }

                if (uiState.photos.isNotEmpty()) {
                    Spacer(modifier = Modifier.height(12.dp))
                    LazyRow(horizontalArrangement = Arrangement.spacedBy(10.dp)) {
                        items(uiState.photos, key = { it.key }) { photo ->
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
                                            .clickable {
                                                previewPhoto = photoFile to photo.caption
                                            }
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
                                            .clickable { editingPhotoCaption = photo }
                                            .padding(horizontal = 2.dp)
                                    )
                                    Row(
                                        modifier = Modifier.fillMaxWidth(),
                                        horizontalArrangement = Arrangement.SpaceBetween,
                                        verticalAlignment = Alignment.CenterVertically
                                    ) {
                                        TextButton(
                                            onClick = {
                                                scope.launch {
                                                    cropSourceBitmap = mediaStore.loadBitmapForCropping(sourceFile = photoFile)
                                                }
                                            },
                                            modifier = Modifier.height(30.dp)
                                        ) {
                                            Text("Crop Cover", style = MaterialTheme.typography.labelSmall)
                                        }
                                        IconButton(
                                            onClick = { viewModel.removePhoto(photo.key) },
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

            // --- My Copy ---
            // Rating, disc & case conditions, rip status, price/value, provenance, location, tags, loan & notes.
            SectionCard(title = "My Copy") {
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
                        rating = uiState.rating,
                        starSize = 32.dp,
                        onRatingChanged = viewModel::updateRating
                    )
                    Text(
                        text = if (uiState.rating == 0) "Unrated" else "${uiState.rating} / 5",
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant
                    )
                }

                Spacer(modifier = Modifier.height(14.dp))
                Text(
                    text = "Disc / Media Condition — ${uiState.condition.displayLabel}",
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
                            selected = uiState.condition == cond,
                            onClick = { viewModel.updateCondition(cond) },
                            label = {
                                Text(if (cond == CdCondition.UNSPECIFIED) "None" else cond.shortLabel)
                            }
                        )
                    }
                }

                Spacer(modifier = Modifier.height(12.dp))
                Text(
                    text = "Case / Booklet Condition — ${uiState.sleeveCondition.displayLabel}",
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
                            selected = uiState.sleeveCondition == cond,
                            onClick = { viewModel.updateSleeveCondition(cond) },
                            label = {
                                Text(if (cond == CdCondition.UNSPECIFIED) "None" else cond.shortLabel)
                            }
                        )
                    }
                }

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
                        checked = uiState.isRipped,
                        onCheckedChange = viewModel::updateIsRipped
                    )
                }
                if (uiState.isRipped) {
                    Spacer(modifier = Modifier.height(6.dp))
                    FlowRow(
                        horizontalArrangement = Arrangement.spacedBy(6.dp),
                        verticalArrangement = Arrangement.spacedBy(4.dp)
                    ) {
                        AddEditCdViewModel.PRESET_RIP_FORMATS.forEach { fmt ->
                            FilterChip(
                                selected = uiState.ripFormat.equals(fmt, ignoreCase = true),
                                onClick = { viewModel.updateRipFormat(fmt) },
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
                            value = uiState.ripFormat,
                            onValueChange = viewModel::updateRipFormat,
                            label = { Text("Rip Format") },
                            singleLine = true,
                            modifier = Modifier.weight(1f)
                        )
                        IsoDateTextField(
                            value = uiState.rippedDate,
                            onValueChange = viewModel::updateRippedDate,
                            label = "Rip Date",
                            modifier = Modifier.weight(1f)
                        )
                        TextButton(onClick = { viewModel.updateRippedDate(LocalDate.now().toString()) }) {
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
                        value = uiState.purchasePriceText,
                        onValueChange = viewModel::updatePurchasePrice,
                        label = { Text("Price Paid") },
                        prefix = { Text(PriceUtils.currencySymbol(currency)) },
                        placeholder = { Text("0.00") },
                        singleLine = true,
                        keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Decimal),
                        modifier = Modifier.weight(1f)
                    )
                    OutlinedTextField(
                        value = uiState.estimatedValueText,
                        onValueChange = viewModel::updateEstimatedValue,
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
                        value = uiState.purchaseDate,
                        onValueChange = viewModel::updatePurchaseDate,
                        label = "Purchase Date",
                        modifier = Modifier.weight(1f)
                    )
                    TextButton(onClick = { viewModel.updatePurchaseDate(LocalDate.now().toString()) }) {
                        Text("Today")
                    }
                }

                Spacer(modifier = Modifier.height(10.dp))
                OutlinedTextField(
                    value = uiState.purchaseStore,
                    onValueChange = viewModel::updatePurchaseStore,
                    label = { Text("Where Bought / Source") },
                    placeholder = { Text("Record shop, Goodwill, Discogs, Gift...") },
                    singleLine = true,
                    modifier = Modifier.fillMaxWidth()
                )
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
                            onClick = { viewModel.updatePurchaseStore(store) },
                            label = { Text(store) }
                        )
                    }
                }

                Spacer(modifier = Modifier.height(12.dp))
                OutlinedTextField(
                    value = uiState.location,
                    onValueChange = viewModel::updateLocation,
                    label = { Text("Shelf / Storage Location") },
                    placeholder = { Text("e.g., Living Room Shelf A") },
                    singleLine = true,
                    modifier = Modifier.fillMaxWidth()
                )
                if (existingLocations.isNotEmpty()) {
                    Spacer(modifier = Modifier.height(6.dp))
                    FlowRow(
                        horizontalArrangement = Arrangement.spacedBy(6.dp),
                        verticalArrangement = Arrangement.spacedBy(2.dp)
                    ) {
                        existingLocations.take(8).forEach { loc ->
                            SuggestionChip(
                                onClick = { viewModel.updateLocation(loc) },
                                label = { Text(loc) }
                            )
                        }
                    }
                }

                // Custom Tags
                Spacer(modifier = Modifier.height(14.dp))
                Text(
                    text = "Custom Tags",
                    style = MaterialTheme.typography.labelLarge,
                    color = MaterialTheme.colorScheme.onSurfaceVariant
                )
                Spacer(modifier = Modifier.height(6.dp))
                val allSuggestedTags = remember(uiState.tags, existingTags) {
                    (uiState.tags + existingTags + AddEditCdViewModel.PRESET_TAGS)
                        .distinctBy { it.lowercase() }
                }
                FlowRow(
                    horizontalArrangement = Arrangement.spacedBy(6.dp),
                    verticalArrangement = Arrangement.spacedBy(4.dp)
                ) {
                    allSuggestedTags.forEach { tag ->
                        val selected = uiState.tags.any { it.equals(tag, ignoreCase = true) }
                        FilterChip(
                            selected = selected,
                            onClick = { viewModel.toggleTag(tag) },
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
                                viewModel.toggleTag(customTagInput)
                                customTagInput = ""
                            }
                        }
                    ) {
                        Text("Add")
                    }
                }

                // Loan tracker fields
                Spacer(modifier = Modifier.height(12.dp))
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.spacedBy(10.dp)
                ) {
                    OutlinedTextField(
                        value = uiState.loanedTo,
                        onValueChange = viewModel::updateLoanedTo,
                        label = { Text("Loaned To") },
                        placeholder = { Text("Friend's name") },
                        singleLine = true,
                        modifier = Modifier.weight(1.2f)
                    )
                    IsoDateTextField(
                        value = uiState.loanedDate,
                        onValueChange = viewModel::updateLoanedDate,
                        label = "Loan Date",
                        modifier = Modifier.weight(1f)
                    )
                }

                Spacer(modifier = Modifier.height(10.dp))
                OutlinedTextField(
                    value = uiState.notes,
                    onValueChange = viewModel::updateNotes,
                    label = { Text("Personal Notes") },
                    placeholder = { Text("Signed copy, Japanese obi strip, scratched case, gift from...") },
                    minLines = 2,
                    maxLines = 5,
                    modifier = Modifier.fillMaxWidth()
                )
            }

            // --- Release & Pressing Info ---
            SectionCard(title = "Release & Pressing Info") {
                OutlinedTextField(
                    value = uiState.barcode,
                    onValueChange = viewModel::updateBarcode,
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
                        value = uiState.releaseYearText,
                        onValueChange = viewModel::updateReleaseYear,
                        label = { Text("Year") },
                        singleLine = true,
                        keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Number),
                        modifier = Modifier.weight(1f)
                    )
                    OutlinedTextField(
                        value = uiState.format,
                        onValueChange = viewModel::updateFormat,
                        label = { Text("Format") },
                        singleLine = true,
                        modifier = Modifier.weight(1.2f)
                    )
                    OutlinedTextField(
                        value = uiState.discCountText,
                        onValueChange = viewModel::updateDiscCount,
                        label = { Text("Discs") },
                        singleLine = true,
                        keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Number),
                        modifier = Modifier.weight(0.8f)
                    )
                }
                Spacer(modifier = Modifier.height(10.dp))
                OutlinedTextField(
                    value = uiState.genre,
                    onValueChange = viewModel::updateGenre,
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
                        value = uiState.label,
                        onValueChange = viewModel::updateLabel,
                        label = { Text("Record Label") },
                        singleLine = true,
                        modifier = Modifier.weight(1.3f)
                    )
                    OutlinedTextField(
                        value = uiState.country,
                        onValueChange = viewModel::updateCountry,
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
                        value = uiState.catalogNumber,
                        onValueChange = viewModel::updateCatalogNumber,
                        label = { Text("Catalog #") },
                        singleLine = true,
                        modifier = Modifier.weight(1f)
                    )
                    OutlinedTextField(
                        value = uiState.releaseDate,
                        onValueChange = viewModel::updateReleaseDate,
                        label = { Text("Release Date") },
                        placeholder = { Text("YYYY-MM-DD") },
                        singleLine = true,
                        modifier = Modifier.weight(1f)
                    )
                }
                Spacer(modifier = Modifier.height(10.dp))
                OutlinedTextField(
                    value = uiState.packagingType,
                    onValueChange = viewModel::updatePackagingType,
                    label = { Text("Packaging Type") },
                    placeholder = { Text("Jewel Case, Digipak, Mini-LP / Obi...") },
                    singleLine = true,
                    modifier = Modifier.fillMaxWidth()
                )
                Spacer(modifier = Modifier.height(4.dp))
                FlowRow(
                    horizontalArrangement = Arrangement.spacedBy(6.dp),
                    verticalArrangement = Arrangement.spacedBy(2.dp)
                ) {
                    AddEditCdViewModel.PRESET_PACKAGING.forEach { pkg ->
                        SuggestionChip(
                            onClick = { viewModel.updatePackagingType(pkg) },
                            label = { Text(pkg) }
                        )
                    }
                }
                Spacer(modifier = Modifier.height(10.dp))
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.spacedBy(10.dp)
                ) {
                    OutlinedTextField(
                        value = uiState.matrixRunout,
                        onValueChange = viewModel::updateMatrixRunout,
                        label = { Text("Matrix / Runout") },
                        singleLine = true,
                        modifier = Modifier.weight(1.3f)
                    )
                    OutlinedTextField(
                        value = uiState.ifpiCode,
                        onValueChange = viewModel::updateIfpiCode,
                        label = { Text("IFPI SID") },
                        singleLine = true,
                        modifier = Modifier.weight(0.9f)
                    )
                }
                Spacer(modifier = Modifier.height(10.dp))
                OutlinedTextField(
                    value = uiState.coverArtUrl,
                    onValueChange = viewModel::updateCoverArtUrl,
                    label = { Text("Cover Art Image URL") },
                    singleLine = true,
                    modifier = Modifier.fillMaxWidth()
                )
            }

            // --- Tracklist Editor ---
            SectionCard(title = "Tracklist (${uiState.tracks.size})") {
                if (uiState.tracks.isEmpty()) {
                    Text(
                        text = "No tracks listed yet.",
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant
                    )
                } else {
                    val sorted = remember(uiState.tracks) {
                        uiState.tracks.sortedWith(
                            compareBy<EditableTrack> { it.discNumber }.thenBy { it.trackNumber }
                        )
                    }
                    val multiDisc = remember(sorted) {
                        sorted.map { it.discNumber }.distinct().size > 1
                    }
                    sorted.forEachIndexed { idx, track ->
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
                                Icon(Icons.Filled.Edit, contentDescription = "Edit track", modifier = Modifier.size(16.dp))
                            }
                            IconButton(
                                onClick = { viewModel.removeTrack(track.key) },
                                modifier = Modifier.size(32.dp)
                            ) {
                                Icon(Icons.Filled.DeleteOutline, contentDescription = "Remove track", modifier = Modifier.size(16.dp))
                            }
                        }
                        if (idx < sorted.lastIndex) {
                            HorizontalDivider(color = MaterialTheme.colorScheme.outlineVariant.copy(alpha = 0.5f))
                        }
                    }
                }
                Spacer(modifier = Modifier.height(10.dp))
                OutlinedButton(
                    onClick = { showAddTrackDialog = true },
                    modifier = Modifier.fillMaxWidth()
                ) {
                    Icon(Icons.Filled.Add, contentDescription = null, modifier = Modifier.size(18.dp))
                    Spacer(modifier = Modifier.width(6.dp))
                    Text("Add Track")
                }
            }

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

            Spacer(modifier = Modifier.height(24.dp))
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

// --- Reusable Form Components ---

/** Rounded tinted container card grouping related sections of the Add/Edit CD form. */
@Composable
private fun SectionCard(
    title: String,
    content: @Composable () -> Unit
) {
    Card(
        modifier = Modifier.fillMaxWidth(),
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
