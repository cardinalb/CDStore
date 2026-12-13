// Copyright 2026 Paul Shaw
// SPDX-License-Identifier: Apache-2.0

package com.cdstore.app.ui.scanner

import android.Manifest
import android.content.pm.PackageManager
import android.media.AudioManager
import android.media.ToneGenerator
import androidx.activity.compose.BackHandler
import androidx.activity.compose.rememberLauncherForActivityResult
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
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.ArrowBack
import androidx.compose.material.icons.automirrored.filled.Undo
import androidx.compose.material.icons.automirrored.filled.VolumeOff
import androidx.compose.material.icons.automirrored.filled.VolumeUp
import androidx.compose.material.icons.filled.Add
import androidx.compose.material.icons.filled.BookmarkAdded
import androidx.compose.material.icons.filled.CheckCircle
import androidx.compose.material.icons.filled.CloudOff
import androidx.compose.material.icons.filled.Close
import androidx.compose.material.icons.filled.DocumentScanner
import androidx.compose.material.icons.filled.DynamicFeed
import androidx.compose.material.icons.filled.FlashOff
import androidx.compose.material.icons.filled.FlashOn
import androidx.compose.material.icons.filled.Keyboard
import androidx.compose.material.icons.filled.QrCodeScanner
import androidx.compose.material.icons.filled.Refresh
import androidx.compose.material.icons.filled.TravelExplore
import androidx.compose.material.icons.filled.Tune
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Button
import androidx.compose.material3.Card
import androidx.compose.material3.CardDefaults
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.FilterChip
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.ModalBottomSheet
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Scaffold
import androidx.compose.material3.SuggestionChip
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.material3.TopAppBar
import androidx.compose.material3.rememberModalBottomSheetState
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.hapticfeedback.HapticFeedbackType
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalHapticFeedback
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.core.content.ContextCompat
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.cdstore.app.data.backup.OfflineQueueSyncWorker
import com.cdstore.app.data.local.AppPreferences
import com.cdstore.app.data.local.CdCondition
import com.cdstore.app.data.local.CdEntity
import com.cdstore.app.data.media.CdMediaStore
import com.cdstore.app.data.media.MediaCategory
import com.cdstore.app.data.remote.CdLookupDetails
import com.cdstore.app.ui.components.DuplicateWarningCard
import com.cdstore.app.ui.theme.LocalAppCurrency
import com.cdstore.app.util.PriceUtils

/**
 * Multi-mode CD scanner screen supporting single barcode lookup, continuous Batch Shelf Scan
 * (with review queue & undo), Offline Store Mode queueing, and Spine Catalog-Number OCR.
 *
 * Hosts [CameraBarcodeScanner] alongside mode-aware overlays, haptic/audio scan feedback,
 * WorkManager offline sync scheduling, duplicate/wishlist resolution views, and review sheets.
 */
@OptIn(ExperimentalMaterial3Api::class, ExperimentalLayoutApi::class)
@Composable
fun ScanScreen(
    viewModel: ScanViewModel,
    mediaStore: CdMediaStore? = null,
    appPreferences: AppPreferences? = null,
    onNavigateBack: () -> Unit,
    onDraftReady: (CdLookupDetails, Boolean) -> Unit,
    onOpenExistingCd: (Long) -> Unit,
    onAddManualWithBarcode: (String) -> Unit,
    onOpenCatalogSearch: () -> Unit
) {
    val uiState by viewModel.uiState.collectAsStateWithLifecycle()
    val existingLocations by viewModel.existingLocations.collectAsStateWithLifecycle()
    val pendingScans by viewModel.pendingScans.collectAsStateWithLifecycle()
    val context = LocalContext.current
    val haptic = LocalHapticFeedback.current
    val currency = LocalAppCurrency.current

    var hasCameraPermission by remember {
        mutableStateOf(
            ContextCompat.checkSelfPermission(context, Manifest.permission.CAMERA) ==
                PackageManager.PERMISSION_GRANTED
        )
    }
    var scanBeepEnabled by remember { mutableStateOf(appPreferences?.isScanBeepEnabled() ?: true) }
    var showManualDialog by remember { mutableStateOf(false) }
    var showBatchDefaultsDialog by remember { mutableStateOf(false) }
    var showBatchQueueSheet by remember { mutableStateOf(false) }
    var showOfflineQueueSheet by remember { mutableStateOf(false) }
    var wishlistToMove by remember { mutableStateOf<CdEntity?>(null) }

    // --- Lifecycle, Permissions & Feedback Effects ---

    // Allocate ToneGenerator lazily only while scan audio feedback is enabled, releasing the
    // native audio track immediately when muted or leaving the screen. Guard creation because
    // some headless/emulator audio configs reject stream init.
    val toneGenerator = remember(scanBeepEnabled) {
        if (scanBeepEnabled) {
            try {
                ToneGenerator(AudioManager.STREAM_NOTIFICATION, 60)
            } catch (_: Exception) {
                null
            }
        } else {
            null
        }
    }
    DisposableEffect(toneGenerator) {
        onDispose {
            try {
                toneGenerator?.release()
            } catch (_: Exception) {
            }
        }
    }

    // Intercept system back on secondary steps (duplicate, multiple matches, error) to return to camera
    BackHandler(enabled = uiState.step !is ScanUiStep.Scanning) {
        viewModel.resumeScanning()
    }

    // Ensure background WorkManager sync is scheduled whenever pending offline barcodes exist
    LaunchedEffect(pendingScans.size) {
        if (pendingScans.any { it.status == com.cdstore.app.data.local.PendingScanEntity.STATUS_PENDING }) {
            OfflineQueueSyncWorker.scheduleWhenConnected(context)
        }
    }

    // Trigger distinct haptic + optional audio tones for each monotonically numbered feedback event
    LaunchedEffect(uiState.feedbackEvent?.id) {
        val event = uiState.feedbackEvent ?: return@LaunchedEffect
        when (event.kind) {
            ScanFeedbackKind.SUCCESS -> {
                haptic.performHapticFeedback(HapticFeedbackType.LongPress)
                if (scanBeepEnabled) {
                    try {
                        toneGenerator?.startTone(ToneGenerator.TONE_PROP_BEEP, 90)
                    } catch (_: Exception) {
                    }
                }
            }
            ScanFeedbackKind.DUPLICATE -> {
                haptic.performHapticFeedback(HapticFeedbackType.TextHandleMove)
                if (scanBeepEnabled) {
                    try {
                        toneGenerator?.startTone(ToneGenerator.TONE_PROP_BEEP2, 130)
                    } catch (_: Exception) {
                    }
                }
            }
            ScanFeedbackKind.ERROR -> {
                haptic.performHapticFeedback(HapticFeedbackType.LongPress)
                if (scanBeepEnabled) {
                    try {
                        toneGenerator?.startTone(ToneGenerator.TONE_PROP_NACK, 160)
                    } catch (_: Exception) {
                    }
                }
            }
        }
    }

    val permissionLauncher = rememberLauncherForActivityResult(
        contract = ActivityResultContracts.RequestPermission()
    ) { granted ->
        hasCameraPermission = granted
    }

    LaunchedEffect(Unit) {
        if (!hasCameraPermission) {
            permissionLauncher.launch(Manifest.permission.CAMERA)
        }
    }

    // Consume one-shot draft resolution before invoking navigation so config changes don't re-navigate
    LaunchedEffect(uiState.resolvedDraft) {
        val draft = uiState.resolvedDraft ?: return@LaunchedEffect
        val returnToScanner = uiState.returnToScannerAfterDraft
        viewModel.consumeResolvedDraft()
        onDraftReady(draft, returnToScanner)
    }

    val localCoverResolver: ((String) -> java.io.File?)? = remember(mediaStore) {
        mediaStore?.let { store -> { fileName -> store.resolveDisplayFile(MediaCategory.COVER, fileName) } }
    }

    // --- Top App Bar & Main Step Router ---

    Scaffold(
        topBar = {
            TopAppBar(
                title = {
                    Text(
                        when {
                            uiState.isOfflineQueueMode -> "Offline Store Queue"
                            uiState.isBatchMode -> "Batch Shelf Scan"
                            uiState.inputMode == ScannerInputMode.SPINE_OCR -> "Spine / Cat# OCR"
                            else -> "Scan CD Barcode"
                        }
                    )
                },
                navigationIcon = {
                    IconButton(onClick = {
                        if (uiState.step !is ScanUiStep.Scanning) {
                            viewModel.resumeScanning()
                        } else {
                            onNavigateBack()
                        }
                    }) {
                        Icon(Icons.AutoMirrored.Filled.ArrowBack, contentDescription = "Back")
                    }
                },
                actions = {
                    IconButton(onClick = {
                        val next = !scanBeepEnabled
                        scanBeepEnabled = next
                        appPreferences?.setScanBeepEnabled(next)
                    }) {
                        Icon(
                            imageVector = if (scanBeepEnabled) {
                                Icons.AutoMirrored.Filled.VolumeUp
                            } else {
                                Icons.AutoMirrored.Filled.VolumeOff
                            },
                            contentDescription = if (scanBeepEnabled) "Mute scan beep" else "Enable scan beep"
                        )
                    }
                    if (hasCameraPermission && uiState.step is ScanUiStep.Scanning) {
                        IconButton(onClick = viewModel::toggleTorch) {
                            Icon(
                                imageVector = if (uiState.torchEnabled) Icons.Filled.FlashOn else Icons.Filled.FlashOff,
                                contentDescription = "Toggle flashlight"
                            )
                        }
                    }
                    IconButton(onClick = { showManualDialog = true }) {
                        Icon(
                            imageVector = Icons.Filled.Keyboard,
                            contentDescription = "Enter code manually"
                        )
                    }
                }
            )
        }
    ) { innerPadding ->
        Box(
            modifier = Modifier
                .fillMaxSize()
                .padding(innerPadding)
        ) {
            when (val step = uiState.step) {
                // --- Live Camera Viewfinder & Mode Overlays ---
                is ScanUiStep.Scanning -> {
                    if (hasCameraPermission) {
                        // Pause ML Kit frame processing while any modal sheet/dialog or batch lookup is active
                        val isCameraAnalysisActive = !showManualDialog &&
                            !showBatchDefaultsDialog &&
                            !showBatchQueueSheet &&
                            !showOfflineQueueSheet &&
                            !uiState.batchBusy
                        Box(modifier = Modifier.fillMaxSize()) {
                            CameraBarcodeScanner(
                                mode = uiState.inputMode,
                                isScanningActive = isCameraAnalysisActive,
                                torchEnabled = uiState.torchEnabled,
                                onBarcodeDetected = { code ->
                                    viewModel.onBarcodeScanned(code)
                                },
                                onOcrLinesDetected = viewModel::onOcrLinesDetected,
                                onCameraError = viewModel::onCameraError,
                                modifier = Modifier.fillMaxSize()
                            )
                            ScannerViewfinderOverlay(
                                isOcrMode = uiState.inputMode == ScannerInputMode.SPINE_OCR,
                                modifier = Modifier.fillMaxSize()
                            )

                            // Top Mode Selector Bar (Barcode / Spine OCR / Batch Mode)
                            Surface(
                                modifier = Modifier
                                    .align(Alignment.TopCenter)
                                    .padding(horizontal = 12.dp, vertical = 10.dp),
                                shape = RoundedCornerShape(16.dp),
                                color = MaterialTheme.colorScheme.surface.copy(alpha = 0.90f),
                                tonalElevation = 4.dp
                            ) {
                                FlowRow(
                                    modifier = Modifier.padding(horizontal = 8.dp, vertical = 2.dp),
                                    horizontalArrangement = Arrangement.spacedBy(6.dp),
                                    verticalArrangement = Arrangement.spacedBy(0.dp)
                                ) {
                                    FilterChip(
                                        selected = uiState.inputMode == ScannerInputMode.BARCODE &&
                                            !uiState.isBatchMode &&
                                            !uiState.isOfflineQueueMode,
                                        onClick = {
                                            if (uiState.isBatchMode) viewModel.toggleBatchMode()
                                            if (uiState.isOfflineQueueMode) viewModel.toggleOfflineQueueMode()
                                            viewModel.setInputMode(ScannerInputMode.BARCODE)
                                        },
                                        leadingIcon = {
                                            Icon(Icons.Filled.QrCodeScanner, null, modifier = Modifier.size(15.dp))
                                        },
                                        label = { Text("Barcode") }
                                    )
                                    FilterChip(
                                        selected = uiState.isBatchMode,
                                        onClick = { viewModel.toggleBatchMode() },
                                        leadingIcon = {
                                            Icon(Icons.Filled.DynamicFeed, null, modifier = Modifier.size(15.dp))
                                        },
                                        label = { Text("Batch") }
                                    )
                                    FilterChip(
                                        selected = uiState.isOfflineQueueMode,
                                        onClick = { viewModel.toggleOfflineQueueMode() },
                                        leadingIcon = {
                                            Icon(Icons.Filled.CloudOff, null, modifier = Modifier.size(15.dp))
                                        },
                                        label = { Text("Offline") }
                                    )
                                    FilterChip(
                                        selected = uiState.inputMode == ScannerInputMode.SPINE_OCR,
                                        onClick = { viewModel.setInputMode(ScannerInputMode.SPINE_OCR) },
                                        leadingIcon = {
                                            Icon(Icons.Filled.DocumentScanner, null, modifier = Modifier.size(15.dp))
                                        },
                                        label = { Text("OCR") }
                                    )
                                }
                            }

                            // Bottom Overlay Card
                            Surface(
                                modifier = Modifier
                                    .align(Alignment.BottomCenter)
                                    .fillMaxWidth()
                                    .padding(14.dp),
                                shape = RoundedCornerShape(16.dp),
                                color = MaterialTheme.colorScheme.surface.copy(alpha = 0.94f),
                                tonalElevation = 6.dp
                            ) {
                                Column(
                                    modifier = Modifier.padding(14.dp),
                                    horizontalAlignment = Alignment.CenterHorizontally
                                ) {
                                    uiState.lastQuickCheckMatch?.let { match ->
                                        QuickCheckStatusBanner(
                                            match = match,
                                            onOpenExisting = onOpenExistingCd,
                                            onMoveWishlist = { wish -> wishlistToMove = wish },
                                            onDismiss = viewModel::clearQuickCheckMatch
                                        )
                                        Spacer(modifier = Modifier.height(8.dp))
                                    }
                                    when {
                                        uiState.isOfflineQueueMode -> {
                                            if (uiState.isSyncingOfflineQueue) {
                                                LinearProgressIndicator(modifier = Modifier.fillMaxWidth())
                                                Spacer(modifier = Modifier.height(6.dp))
                                            }
                                            Text(
                                                text = uiState.batchStatusBanner
                                                    ?: "Store Mode — scan barcodes with no signal; they auto-resolve once connected",
                                                style = MaterialTheme.typography.bodyMedium,
                                                fontWeight = FontWeight.Medium,
                                                textAlign = TextAlign.Center
                                            )
                                            Spacer(modifier = Modifier.height(8.dp))
                                            Row(
                                                modifier = Modifier.fillMaxWidth(),
                                                horizontalArrangement = Arrangement.spacedBy(8.dp)
                                            ) {
                                                OutlinedButton(
                                                    onClick = { showBatchDefaultsDialog = true },
                                                    modifier = Modifier.weight(1f)
                                                ) {
                                                    Icon(Icons.Filled.Tune, null, modifier = Modifier.size(16.dp))
                                                    Spacer(modifier = Modifier.width(4.dp))
                                                    Text("Defaults")
                                                }
                                                Button(
                                                    onClick = { showOfflineQueueSheet = true },
                                                    enabled = pendingScans.isNotEmpty(),
                                                    modifier = Modifier.weight(1f)
                                                ) {
                                                    Text("Queue (${pendingScans.size})")
                                                }
                                            }
                                        }

                                        uiState.isBatchMode -> {
                                            if (uiState.batchBusy) {
                                                LinearProgressIndicator(modifier = Modifier.fillMaxWidth())
                                                Spacer(modifier = Modifier.height(6.dp))
                                            }
                                            Text(
                                                text = uiState.batchStatusBanner
                                                    ?: "Scan CDs one after another — single matches save automatically",
                                                style = MaterialTheme.typography.bodyMedium,
                                                fontWeight = FontWeight.Medium,
                                                textAlign = TextAlign.Center
                                            )
                                            Spacer(modifier = Modifier.height(6.dp))
                                            val defaultSummary = buildList {
                                                add("Cond: ${uiState.batchDefaultCondition.shortLabel}")
                                                if (uiState.batchDefaultLocation.isNotBlank()) {
                                                    add("Shelf: ${uiState.batchDefaultLocation}")
                                                }
                                            }.joinToString(" • ")
                                            Row(
                                                modifier = Modifier.fillMaxWidth(),
                                                horizontalArrangement = Arrangement.SpaceBetween,
                                                verticalAlignment = Alignment.CenterVertically
                                            ) {
                                                TextButton(onClick = { showBatchDefaultsDialog = true }) {
                                                    Icon(Icons.Filled.Tune, null, modifier = Modifier.size(16.dp))
                                                    Spacer(modifier = Modifier.width(4.dp))
                                                    Text(defaultSummary, style = MaterialTheme.typography.labelMedium)
                                                }
                                                if (uiState.batchAddedItems.isNotEmpty()) {
                                                    TextButton(onClick = viewModel::undoLastBatchAdd) {
                                                        Icon(Icons.AutoMirrored.Filled.Undo, null, modifier = Modifier.size(16.dp))
                                                        Spacer(modifier = Modifier.width(4.dp))
                                                        Text("Undo (${uiState.batchAddedItems.size})")
                                                    }
                                                }
                                            }
                                            if (uiState.batchReviewQueue.isNotEmpty()) {
                                                Button(
                                                    onClick = { showBatchQueueSheet = true },
                                                    modifier = Modifier.fillMaxWidth()
                                                ) {
                                                    Text("Review Queue (${uiState.batchReviewQueue.size})")
                                                }
                                            }
                                        }

                                        uiState.inputMode == ScannerInputMode.SPINE_OCR -> {
                                            Text(
                                                text = if (uiState.ocrCandidates.isEmpty()) {
                                                    "Hold steady over the CD spine catalog # (e.g., EK 38112, CDV 2821)"
                                                } else {
                                                    "Tap a detected catalog # to look it up:"
                                                },
                                                style = MaterialTheme.typography.bodySmall,
                                                textAlign = TextAlign.Center
                                            )
                                            if (uiState.ocrCandidates.isNotEmpty()) {
                                                Spacer(modifier = Modifier.height(8.dp))
                                                FlowRow(
                                                    horizontalArrangement = Arrangement.spacedBy(6.dp),
                                                    verticalArrangement = Arrangement.spacedBy(4.dp)
                                                ) {
                                                    uiState.ocrCandidates.forEach { code ->
                                                        SuggestionChip(
                                                            onClick = { viewModel.lookupCatalogNumber(code) },
                                                            label = { Text(code, fontWeight = FontWeight.SemiBold) }
                                                        )
                                                    }
                                                }
                                            }
                                            Spacer(modifier = Modifier.height(8.dp))
                                            Row(
                                                modifier = Modifier.fillMaxWidth(),
                                                horizontalArrangement = Arrangement.spacedBy(8.dp)
                                            ) {
                                                OutlinedButton(
                                                    onClick = { showManualDialog = true },
                                                    modifier = Modifier.weight(1f)
                                                ) {
                                                    Text("Type Cat #")
                                                }
                                                if (uiState.ocrCandidates.isNotEmpty()) {
                                                    OutlinedButton(
                                                        onClick = viewModel::clearOcrCandidates,
                                                        modifier = Modifier.weight(1f)
                                                    ) {
                                                        Text("Clear")
                                                    }
                                                }
                                            }
                                        }

                                        else -> {
                                            Text(
                                                text = "Point your camera at the barcode on the back of the CD case",
                                                style = MaterialTheme.typography.bodyMedium,
                                                textAlign = TextAlign.Center
                                            )
                                            Spacer(modifier = Modifier.height(10.dp))
                                            Row(
                                                modifier = Modifier.fillMaxWidth(),
                                                horizontalArrangement = Arrangement.spacedBy(8.dp)
                                            ) {
                                                OutlinedButton(
                                                    onClick = { showManualDialog = true },
                                                    modifier = Modifier.weight(1f)
                                                ) {
                                                    Icon(Icons.Filled.Keyboard, contentDescription = null, modifier = Modifier.size(18.dp))
                                                    Spacer(modifier = Modifier.width(6.dp))
                                                    Text("Type Code")
                                                }
                                                OutlinedButton(
                                                    onClick = onOpenCatalogSearch,
                                                    modifier = Modifier.weight(1f)
                                                ) {
                                                    Icon(Icons.Filled.TravelExplore, contentDescription = null, modifier = Modifier.size(18.dp))
                                                    Spacer(modifier = Modifier.width(6.dp))
                                                    Text("Search")
                                                }
                                            }
                                            if (pendingScans.isNotEmpty()) {
                                                Spacer(modifier = Modifier.height(8.dp))
                                                TextButton(
                                                    onClick = { showOfflineQueueSheet = true },
                                                    modifier = Modifier.fillMaxWidth()
                                                ) {
                                                    Icon(Icons.Filled.CloudOff, contentDescription = null, modifier = Modifier.size(16.dp))
                                                    Spacer(modifier = Modifier.width(6.dp))
                                                    Text("Offline Queue (${pendingScans.size} pending)")
                                                }
                                            }
                                        }
                                    }
                                }
                            }
                        }
                    } else {
                        CameraPermissionPrompt(
                            onRequestPermission = {
                                permissionLauncher.launch(Manifest.permission.CAMERA)
                            },
                            onTypeBarcode = { showManualDialog = true },
                            onSearchCatalog = onOpenCatalogSearch
                        )
                    }
                }

                // --- Lookup, Duplicate & Wishlist Resolution Steps ---
                is ScanUiStep.LookingUp -> {
                    Column(
                        modifier = Modifier
                            .fillMaxSize()
                            .padding(32.dp),
                        horizontalAlignment = Alignment.CenterHorizontally,
                        verticalArrangement = Arrangement.Center
                    ) {
                        CircularProgressIndicator()
                        Spacer(modifier = Modifier.height(20.dp))
                        Text(
                            text = step.message,
                            style = MaterialTheme.typography.titleMedium,
                            textAlign = TextAlign.Center
                        )
                        Spacer(modifier = Modifier.height(16.dp))
                        TextButton(onClick = viewModel::resumeScanning) {
                            Text("Cancel")
                        }
                    }
                }

                is ScanUiStep.DuplicateDetected -> {
                    Column(
                        modifier = Modifier
                            .fillMaxSize()
                            .padding(20.dp),
                        verticalArrangement = Arrangement.Center
                    ) {
                        Text(
                            text = "Scanned barcode: ${step.barcode}",
                            style = MaterialTheme.typography.labelLarge,
                            color = MaterialTheme.colorScheme.onSurfaceVariant
                        )
                        Spacer(modifier = Modifier.height(12.dp))
                        DuplicateWarningCard(
                            duplicates = step.existingCopies,
                            onOpenExisting = onOpenExistingCd,
                            localCoverResolver = localCoverResolver
                        )
                        Spacer(modifier = Modifier.height(20.dp))
                        Button(
                            onClick = viewModel::resumeScanning,
                            modifier = Modifier.fillMaxWidth()
                        ) {
                            Icon(Icons.Filled.QrCodeScanner, contentDescription = null)
                            Spacer(modifier = Modifier.width(8.dp))
                            Text("Scan Another CD")
                        }
                        Spacer(modifier = Modifier.height(10.dp))
                        OutlinedButton(
                            onClick = { viewModel.proceedWithLookupDespiteDuplicate(step.barcode) },
                            modifier = Modifier.fillMaxWidth()
                        ) {
                            Text("Look Up & Add Another Copy Anyway")
                        }
                    }
                }

                is ScanUiStep.WishlistMatch -> {
                    val wish = step.wishlistCopies.first()
                    Column(
                        modifier = Modifier
                            .fillMaxSize()
                            .padding(24.dp),
                        horizontalAlignment = Alignment.CenterHorizontally,
                        verticalArrangement = Arrangement.Center
                    ) {
                        Card(
                            modifier = Modifier.fillMaxWidth(),
                            colors = CardDefaults.cardColors(
                                containerColor = MaterialTheme.colorScheme.secondaryContainer
                            )
                        ) {
                            Column(
                                modifier = Modifier.padding(16.dp),
                                horizontalAlignment = Alignment.CenterHorizontally
                            ) {
                                Icon(
                                    imageVector = Icons.Filled.BookmarkAdded,
                                    contentDescription = null,
                                    tint = MaterialTheme.colorScheme.onSecondaryContainer,
                                    modifier = Modifier.size(40.dp)
                                )
                                Spacer(modifier = Modifier.height(8.dp))
                                Text(
                                    text = "On Your Wishlist!",
                                    style = MaterialTheme.typography.titleLarge,
                                    fontWeight = FontWeight.Bold,
                                    color = MaterialTheme.colorScheme.onSecondaryContainer
                                )
                                Spacer(modifier = Modifier.height(6.dp))
                                Text(
                                    text = "${wish.title} — ${wish.artist}",
                                    style = MaterialTheme.typography.titleMedium,
                                    textAlign = TextAlign.Center,
                                    color = MaterialTheme.colorScheme.onSecondaryContainer
                                )
                                if (wish.notes.isNotBlank()) {
                                    Spacer(modifier = Modifier.height(4.dp))
                                    Text(
                                        text = wish.notes,
                                        style = MaterialTheme.typography.bodySmall,
                                        textAlign = TextAlign.Center,
                                        color = MaterialTheme.colorScheme.onSecondaryContainer.copy(alpha = 0.85f)
                                    )
                                }
                            }
                        }
                        Spacer(modifier = Modifier.height(20.dp))
                        Button(
                            onClick = { wishlistToMove = wish },
                            modifier = Modifier.fillMaxWidth()
                        ) {
                            Text("Bought It! Move to Collection")
                        }
                        Spacer(modifier = Modifier.height(10.dp))
                        OutlinedButton(
                            onClick = { onOpenExistingCd(wish.id) },
                            modifier = Modifier.fillMaxWidth()
                        ) {
                            Text("View Wishlist Entry")
                        }
                        Spacer(modifier = Modifier.height(8.dp))
                        TextButton(onClick = viewModel::resumeScanning) {
                            Text("Scan Another CD")
                        }
                    }
                }

                // --- Edition Selection, Not Found & Error Steps ---
                is ScanUiStep.MultipleMatches -> {
                    Column(modifier = Modifier.fillMaxSize()) {
                        Column(modifier = Modifier.padding(horizontal = 16.dp, vertical = 10.dp)) {
                            Text(
                                text = "Select Your CD Edition",
                                style = MaterialTheme.typography.titleMedium,
                                fontWeight = FontWeight.Bold
                            )
                            Text(
                                text = "${step.candidates.size} releases matched ${step.queryLabel}",
                                style = MaterialTheme.typography.bodySmall,
                                color = MaterialTheme.colorScheme.onSurfaceVariant
                            )
                            if (step.duplicateCopies.isNotEmpty()) {
                                Spacer(modifier = Modifier.height(8.dp))
                                DuplicateWarningCard(
                                    duplicates = step.duplicateCopies,
                                    onOpenExisting = onOpenExistingCd,
                                    localCoverResolver = localCoverResolver
                                )
                            }
                        }

                        LazyColumn(
                            modifier = Modifier.weight(1f),
                            contentPadding = PaddingValues(horizontal = 16.dp, vertical = 8.dp),
                            verticalArrangement = Arrangement.spacedBy(10.dp)
                        ) {
                            items(step.candidates, key = { it.mbid }) { candidate ->
                                ReleaseCandidateCard(
                                    candidate = candidate,
                                    isAlreadyOwned = candidate.mbid in step.ownedMbids,
                                    onClick = { viewModel.selectCandidate(candidate, step.barcodeForSave) }
                                )
                            }
                        }

                        Row(
                            modifier = Modifier
                                .fillMaxWidth()
                                .padding(16.dp),
                            horizontalArrangement = Arrangement.spacedBy(10.dp)
                        ) {
                            OutlinedButton(
                                onClick = viewModel::resumeScanning,
                                modifier = Modifier.weight(1f)
                            ) {
                                Text("Scan Again")
                            }
                            OutlinedButton(
                                onClick = { onAddManualWithBarcode(step.barcodeForSave) },
                                modifier = Modifier.weight(1f)
                            ) {
                                Text("Add Manually")
                            }
                        }
                    }
                }

                is ScanUiStep.NotFound -> {
                    Column(
                        modifier = Modifier
                            .fillMaxSize()
                            .padding(28.dp),
                        horizontalAlignment = Alignment.CenterHorizontally,
                        verticalArrangement = Arrangement.Center
                    ) {
                        Text(
                            text = "No Release Found",
                            style = MaterialTheme.typography.headlineSmall,
                            fontWeight = FontWeight.Bold
                        )
                        Spacer(modifier = Modifier.height(8.dp))
                        Text(
                            text = "${step.queryLabel} was not found. Try Spine OCR, search by title & artist, or enter the CD details manually.",
                            style = MaterialTheme.typography.bodyMedium,
                            color = MaterialTheme.colorScheme.onSurfaceVariant,
                            textAlign = TextAlign.Center
                        )
                        Spacer(modifier = Modifier.height(24.dp))
                        Button(
                            onClick = onOpenCatalogSearch,
                            modifier = Modifier.fillMaxWidth()
                        ) {
                            Icon(Icons.Filled.TravelExplore, contentDescription = null)
                            Spacer(modifier = Modifier.width(8.dp))
                            Text("Search by Title & Artist")
                        }
                        Spacer(modifier = Modifier.height(10.dp))
                        OutlinedButton(
                            onClick = { onAddManualWithBarcode(step.barcodeForManual) },
                            modifier = Modifier.fillMaxWidth()
                        ) {
                            Icon(Icons.Filled.Add, contentDescription = null)
                            Spacer(modifier = Modifier.width(8.dp))
                            Text("Add Manually")
                        }
                        Spacer(modifier = Modifier.height(10.dp))
                        TextButton(onClick = viewModel::resumeScanning) {
                            Icon(Icons.Filled.Refresh, contentDescription = null)
                            Spacer(modifier = Modifier.width(6.dp))
                            Text("Scan Again")
                        }
                    }
                }

                is ScanUiStep.Error -> {
                    Column(
                        modifier = Modifier
                            .fillMaxSize()
                            .padding(28.dp),
                        horizontalAlignment = Alignment.CenterHorizontally,
                        verticalArrangement = Arrangement.Center
                    ) {
                        Text(
                            text = "Lookup Error",
                            style = MaterialTheme.typography.headlineSmall,
                            fontWeight = FontWeight.Bold
                        )
                        Spacer(modifier = Modifier.height(8.dp))
                        Text(
                            text = step.message,
                            style = MaterialTheme.typography.bodyMedium,
                            color = MaterialTheme.colorScheme.onSurfaceVariant,
                            textAlign = TextAlign.Center
                        )
                        Spacer(modifier = Modifier.height(24.dp))
                        if (step.barcodeForManual.isNotBlank()) {
                            Button(
                                onClick = { viewModel.onManualBarcodeSubmitted(step.barcodeForManual) },
                                modifier = Modifier.fillMaxWidth()
                            ) {
                                Text("Retry Lookup (${step.barcodeForManual})")
                            }
                            Spacer(modifier = Modifier.height(10.dp))
                            OutlinedButton(
                                onClick = {
                                    viewModel.queueBarcodeOffline(step.barcodeForManual) {
                                        OfflineQueueSyncWorker.scheduleWhenConnected(context)
                                    }
                                },
                                modifier = Modifier.fillMaxWidth()
                            ) {
                                Icon(Icons.Filled.CloudOff, contentDescription = null, modifier = Modifier.size(18.dp))
                                Spacer(modifier = Modifier.width(8.dp))
                                Text("Save to Offline Queue")
                            }
                            Spacer(modifier = Modifier.height(10.dp))
                            OutlinedButton(
                                onClick = { onAddManualWithBarcode(step.barcodeForManual) },
                                modifier = Modifier.fillMaxWidth()
                            ) {
                                Text("Add Manually Instead")
                            }
                            Spacer(modifier = Modifier.height(10.dp))
                        } else if (step.catalogNumberForRetry.isNotBlank()) {
                            Button(
                                onClick = { viewModel.lookupCatalogNumber(step.catalogNumberForRetry) },
                                modifier = Modifier.fillMaxWidth()
                            ) {
                                Text("Retry Catalog # (${step.catalogNumberForRetry})")
                            }
                            Spacer(modifier = Modifier.height(10.dp))
                            OutlinedButton(
                                onClick = onOpenCatalogSearch,
                                modifier = Modifier.fillMaxWidth()
                            ) {
                                Text("Search by Title & Artist")
                            }
                            Spacer(modifier = Modifier.height(10.dp))
                        }
                        TextButton(onClick = viewModel::resumeScanning) {
                            Text("Back to Scanner")
                        }
                    }
                }
            }
        }
    }

    // --- Dialogs & Review / Offline Queue Sheets ---

    if (showManualDialog) {
        ManualCodeDialog(
            isCatalogMode = uiState.inputMode == ScannerInputMode.SPINE_OCR,
            onDismiss = { showManualDialog = false },
            onSubmit = { entered ->
                showManualDialog = false
                if (uiState.inputMode == ScannerInputMode.SPINE_OCR) {
                    viewModel.lookupCatalogNumber(entered)
                } else {
                    viewModel.onManualBarcodeSubmitted(entered)
                }
            }
        )
    }

    if (showBatchDefaultsDialog) {
        BatchDefaultsDialog(
            initialCondition = uiState.batchDefaultCondition,
            initialLocation = uiState.batchDefaultLocation,
            existingLocations = existingLocations,
            onDismiss = { showBatchDefaultsDialog = false },
            onSave = { cond, loc ->
                viewModel.updateBatchDefaults(cond, loc)
                showBatchDefaultsDialog = false
            }
        )
    }

    if (showBatchQueueSheet) {
        val sheetState = rememberModalBottomSheetState(skipPartiallyExpanded = true)
        ModalBottomSheet(
            onDismissRequest = { showBatchQueueSheet = false },
            sheetState = sheetState
        ) {
            Column(
                modifier = Modifier
                    .fillMaxWidth()
                    .padding(horizontal = 20.dp, vertical = 8.dp)
            ) {
                Text(
                    text = "Batch Review Queue (${uiState.batchReviewQueue.size})",
                    style = MaterialTheme.typography.titleLarge,
                    fontWeight = FontWeight.Bold
                )
                Spacer(modifier = Modifier.height(12.dp))
                LazyColumn(
                    modifier = Modifier
                        .fillMaxWidth()
                        .heightIn(max = 420.dp),
                    verticalArrangement = Arrangement.spacedBy(8.dp)
                ) {
                    items(uiState.batchReviewQueue, key = { it.barcode }) { qItem ->
                        Card(
                            modifier = Modifier
                                .fillMaxWidth()
                                .clickable {
                                    showBatchQueueSheet = false
                                    viewModel.openBatchReviewItem(qItem)
                                }
                        ) {
                            Row(
                                modifier = Modifier
                                    .fillMaxWidth()
                                    .padding(12.dp),
                                verticalAlignment = Alignment.CenterVertically
                            ) {
                                Column(modifier = Modifier.weight(1f)) {
                                    Text(qItem.barcode, fontWeight = FontWeight.SemiBold)
                                    Text(
                                        qItem.reason,
                                        style = MaterialTheme.typography.bodySmall,
                                        color = MaterialTheme.colorScheme.onSurfaceVariant
                                    )
                                }
                                IconButton(onClick = { viewModel.dismissBatchReviewItem(qItem.barcode) }) {
                                    Icon(Icons.Filled.Close, contentDescription = "Dismiss")
                                }
                            }
                        }
                    }
                }
                Spacer(modifier = Modifier.height(24.dp))
            }
        }
    }

    if (showOfflineQueueSheet) {
        val sheetState = rememberModalBottomSheetState(skipPartiallyExpanded = true)
        ModalBottomSheet(
            onDismissRequest = { showOfflineQueueSheet = false },
            sheetState = sheetState
        ) {
            Column(
                modifier = Modifier
                    .fillMaxWidth()
                    .padding(horizontal = 20.dp, vertical = 8.dp)
            ) {
                Text(
                    text = "Offline Barcode Queue (${pendingScans.size})",
                    style = MaterialTheme.typography.titleLarge,
                    fontWeight = FontWeight.Bold
                )
                Spacer(modifier = Modifier.height(6.dp))
                Text(
                    text = "Queued barcodes auto-resolve when online. Tap any item to look it up immediately.",
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant
                )
                Spacer(modifier = Modifier.height(10.dp))
                if (pendingScans.isNotEmpty()) {
                    Button(
                        onClick = { viewModel.resolveOfflineQueueNow() },
                        enabled = !uiState.isSyncingOfflineQueue,
                        modifier = Modifier.fillMaxWidth()
                    ) {
                        Text(if (uiState.isSyncingOfflineQueue) "Resolving..." else "Resolve Queue Now")
                    }
                    Spacer(modifier = Modifier.height(10.dp))
                }
                LazyColumn(
                    modifier = Modifier
                        .fillMaxWidth()
                        .heightIn(max = 420.dp),
                    verticalArrangement = Arrangement.spacedBy(8.dp)
                ) {
                    items(pendingScans, key = { it.id }) { scan ->
                        Card(
                            modifier = Modifier
                                .fillMaxWidth()
                                .clickable {
                                    showOfflineQueueSheet = false
                                    viewModel.openPendingScanForLookup(scan)
                                }
                        ) {
                            Row(
                                modifier = Modifier
                                    .fillMaxWidth()
                                    .padding(12.dp),
                                verticalAlignment = Alignment.CenterVertically
                            ) {
                                Column(modifier = Modifier.weight(1f)) {
                                    Text(scan.barcode, fontWeight = FontWeight.SemiBold)
                                    Text(
                                        text = scan.lastError ?: "Waiting for connection (${scan.status})",
                                        style = MaterialTheme.typography.bodySmall,
                                        color = MaterialTheme.colorScheme.onSurfaceVariant
                                    )
                                }
                                IconButton(onClick = { viewModel.dismissPendingScan(scan.id) }) {
                                    Icon(Icons.Filled.Close, contentDescription = "Remove from queue")
                                }
                            }
                        }
                    }
                }
                Spacer(modifier = Modifier.height(24.dp))
            }
        }
    }

    // Modal confirmation for promoting a wishlist match directly into the owned collection
    wishlistToMove?.let { wish ->
        var priceText by remember(wish.id) { mutableStateOf(PriceUtils.formatForInput(wish.purchasePrice)) }
        var locText by remember(wish.id) { mutableStateOf(wish.location) }
        var cond by remember(wish.id) {
            mutableStateOf(
                // Default unspecified wishlist grades to VG+ so the user can confirm with one tap
                if (wish.condition == CdCondition.UNSPECIFIED) CdCondition.VERY_GOOD_PLUS else wish.condition
            )
        }
        AlertDialog(
            onDismissRequest = { wishlistToMove = null },
            title = { Text("Move to Collection") },
            text = {
                Column(verticalArrangement = Arrangement.spacedBy(10.dp)) {
                    Text(
                        text = "${wish.title} — ${wish.artist}",
                        style = MaterialTheme.typography.bodyMedium,
                        fontWeight = FontWeight.SemiBold
                    )
                    OutlinedTextField(
                        value = priceText,
                        onValueChange = { priceText = PriceUtils.filterDecimalInput(it) },
                        label = { Text("Price Paid") },
                        prefix = { Text(PriceUtils.currencySymbol(currency)) },
                        singleLine = true,
                        keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Decimal),
                        modifier = Modifier.fillMaxWidth()
                    )
                    OutlinedTextField(
                        value = locText,
                        onValueChange = { locText = it },
                        label = { Text("Shelf / Location") },
                        singleLine = true,
                        modifier = Modifier.fillMaxWidth()
                    )
                    FlowRow(horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                        CdCondition.entries.filter { it != CdCondition.UNSPECIFIED }.forEach { option ->
                            FilterChip(
                                selected = cond == option,
                                onClick = { cond = option },
                                label = { Text(option.shortLabel) }
                            )
                        }
                    }
                }
            },
            confirmButton = {
                Button(onClick = {
                    viewModel.moveWishlistItemToCollection(
                        cdId = wish.id,
                        condition = cond,
                        purchasePrice = PriceUtils.parsePrice(priceText),
                        location = locText
                    )
                    wishlistToMove = null
                }) {
                    Text("Move to Collection")
                }
            },
            dismissButton = {
                TextButton(onClick = { wishlistToMove = null }) {
                    Text("Cancel")
                }
            }
        )
    }
}

// --- Inline Quick-Check Banner ---

/**
 * Compact status card embedded inside the scanner's bottom overlay during Batch or Offline
 * Queue scanning when a barcode matches an already-owned CD or wishlist item.
 */
@Composable
private fun QuickCheckStatusBanner(
    match: QuickCheckMatch,
    onOpenExisting: (Long) -> Unit,
    onMoveWishlist: (CdEntity) -> Unit,
    onDismiss: () -> Unit
) {
    val isWishlist = match is QuickCheckMatch.OnWishlist
    val cd = when (match) {
        is QuickCheckMatch.Owned -> match.cd
        is QuickCheckMatch.OnWishlist -> match.cd
    }
    val container = if (isWishlist) {
        MaterialTheme.colorScheme.secondaryContainer
    } else {
        MaterialTheme.colorScheme.tertiaryContainer
    }
    val content = if (isWishlist) {
        MaterialTheme.colorScheme.onSecondaryContainer
    } else {
        MaterialTheme.colorScheme.onTertiaryContainer
    }

    Card(
        modifier = Modifier.fillMaxWidth(),
        shape = RoundedCornerShape(12.dp),
        colors = CardDefaults.cardColors(containerColor = container)
    ) {
        Row(
            modifier = Modifier
                .fillMaxWidth()
                .padding(horizontal = 12.dp, vertical = 10.dp),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(8.dp)
        ) {
            Icon(
                imageVector = if (isWishlist) Icons.Filled.BookmarkAdded else Icons.Filled.CheckCircle,
                contentDescription = null,
                tint = content,
                modifier = Modifier.size(22.dp)
            )
            Column(modifier = Modifier.weight(1f)) {
                Text(
                    text = if (isWishlist) "On Your Wishlist!" else "Already Owned",
                    style = MaterialTheme.typography.labelMedium,
                    fontWeight = FontWeight.Bold,
                    color = content
                )
                Text(
                    text = "${cd.title} — ${cd.artist}",
                    style = MaterialTheme.typography.bodySmall,
                    fontWeight = FontWeight.SemiBold,
                    color = content,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis
                )
                val meta = buildList {
                    if (cd.location.isNotBlank()) add("Shelf: ${cd.location}")
                    if (cd.condition != CdCondition.UNSPECIFIED) add(cd.condition.shortLabel)
                    if (isWishlist && cd.notes.isNotBlank()) add(cd.notes.take(40))
                }.joinToString(" • ")
                if (meta.isNotEmpty()) {
                    Text(
                        text = meta,
                        style = MaterialTheme.typography.labelSmall,
                        color = content.copy(alpha = 0.85f),
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis
                    )
                }
            }
            if (isWishlist) {
                TextButton(onClick = { onMoveWishlist(cd) }) {
                    Text("Bought!", color = content, fontWeight = FontWeight.Bold)
                }
            } else {
                TextButton(onClick = { onOpenExisting(cd.id) }) {
                    Text("View", color = content, fontWeight = FontWeight.Bold)
                }
            }
            IconButton(onClick = onDismiss, modifier = Modifier.size(32.dp)) {
                Icon(
                    imageVector = Icons.Filled.Close,
                    contentDescription = "Dismiss match",
                    tint = content,
                    modifier = Modifier.size(16.dp)
                )
            }
        }
    }
}
