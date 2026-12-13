// Copyright 2026 Paul Shaw
// SPDX-License-Identifier: Apache-2.0

package com.cdstore.app.ui.backup

import android.Manifest
import android.app.Activity
import android.content.ActivityNotFoundException
import android.content.Context
import android.content.ContextWrapper
import android.content.Intent
import android.content.pm.PackageManager
import android.net.Uri
import android.os.Build
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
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
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.ArrowBack
import androidx.compose.material.icons.filled.CloudDownload
import androidx.compose.material.icons.filled.CloudUpload
import androidx.compose.material.icons.filled.Download
import androidx.compose.material.icons.filled.FolderZip
import androidx.compose.material.icons.filled.Info
import androidx.compose.material.icons.filled.PictureAsPdf
import androidx.compose.material.icons.filled.Settings
import androidx.compose.material.icons.filled.Share
import androidx.compose.material.icons.filled.Upload
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Button
import androidx.compose.material3.Card
import androidx.compose.material3.CardDefaults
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
import androidx.compose.material3.SnackbarHost
import androidx.compose.material3.SnackbarHostState
import androidx.compose.material3.Switch
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.material3.TopAppBar
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.core.content.ContextCompat
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import androidx.work.WorkInfo
import androidx.work.WorkManager
import com.cdstore.app.BuildConfig
import com.cdstore.app.R
import com.cdstore.app.data.backup.BatchEnrichmentWorker
import com.cdstore.app.data.backup.DriveAuthOutcome
import com.cdstore.app.data.backup.DriveAutoBackupScheduler
import com.cdstore.app.data.backup.GoogleDriveAuthHelper
import com.cdstore.app.data.backup.RestoreMode
import com.cdstore.app.data.local.AppPreferences
import com.cdstore.app.data.local.AutoBackupFrequency
import java.io.ByteArrayOutputStream
import java.io.IOException
import java.time.Instant
import java.time.LocalDate
import java.time.ZoneId
import java.time.format.DateTimeFormatter

/**
 * Tracks which Google Drive sync action initiated an interactive OAuth consent flow so it can
 * automatically resume once [GoogleDriveAuthHelper] returns an access token.
 */
private enum class PendingDriveAction {
    UPLOAD,
    RESTORE
}

/**
 * Central backup, restore, export, and library enrichment screen.
 *
 * Coordinates six workflows:
 * 1. Direct Google Drive API sync (OAuth2 via Play Services) + periodic WorkManager auto-backup.
 * 2. Printable PDF catalog / insurance report (SAF save or FileProvider share/print).
 * 3. Zero-setup full ZIP archive bundling JSON metadata plus covers and photos.
 * 4. Data-only JSON / CSV export and import honoring the selected [RestoreMode].
 * 5. Discogs collection & wantlist import (gated on a configured Keystore token).
 * 6. Foreground (`viewModelScope`) and background (`WorkManager`) metadata & market value refresh.
 */
@OptIn(ExperimentalMaterial3Api::class, ExperimentalLayoutApi::class)
@Composable
fun BackupScreen(
    viewModel: BackupViewModel,
    appPreferences: AppPreferences,
    onNavigateBack: () -> Unit,
    onOpenSettings: () -> Unit = {},
    onOpenAbout: () -> Unit = {}
) {
    // --- State & WorkManager Observation ---

    val uiState by viewModel.uiState.collectAsStateWithLifecycle()
    val stats by viewModel.stats.collectAsStateWithLifecycle()
    val context = LocalContext.current
    val activity = remember(context) { context.findActivity() }

    var pendingDriveAction by remember { mutableStateOf<PendingDriveAction?>(null) }
    var showDriveSetupDialog by remember { mutableStateOf(false) }

    val hasDiscogsToken by appPreferences.hasDiscogsToken.collectAsStateWithLifecycle()
    var discogsUsernameInput by remember { mutableStateOf("") }
    var includeDiscogsWantlist by remember { mutableStateOf(true) }
    val lastEnrichmentStatus by appPreferences.lastEnrichmentStatus.collectAsStateWithLifecycle()

    var autoBackupFreq by remember { mutableStateOf(appPreferences.getAutoBackupFrequency()) }
    var autoBackupWifiOnly by remember { mutableStateOf(appPreferences.isAutoBackupWifiOnly()) }
    val lastAutoBackup by appPreferences.lastAutoBackup.collectAsStateWithLifecycle()
    val lastAutoBackupStatus = lastAutoBackup.status
    val lastAutoBackupTime = remember(lastAutoBackup.epochMs) {
        lastAutoBackup.epochMs?.let { ms ->
            DateTimeFormatter.ofPattern("MMM d, HH:mm")
                .withZone(ZoneId.systemDefault())
                .format(Instant.ofEpochMilli(ms))
        }
    }

    val snackbarHostState = remember { SnackbarHostState() }
    // Observe unique background enrichment work to show live progress and prevent concurrent runs.
    val workInfos by remember(context) {
        WorkManager.getInstance(context.applicationContext)
            .getWorkInfosForUniqueWorkFlow(BatchEnrichmentWorker.UNIQUE_WORK_NAME)
    }.collectAsStateWithLifecycle(initialValue = emptyList())
    val activeBgEnrichment = workInfos.firstOrNull {
        it.state == WorkInfo.State.RUNNING || it.state == WorkInfo.State.ENQUEUED
    }

    // Even if POST_NOTIFICATIONS is denied on Android 13+, still enqueue the worker silently.
    val enrichmentNotifPermissionLauncher = rememberLauncherForActivityResult(
        contract = ActivityResultContracts.RequestPermission()
    ) { _ ->
        BatchEnrichmentWorker.enqueue(context, refreshMetadata = true, refreshValues = true)
        viewModel.showInfo("Scheduled background refresh via WorkManager.")
    }

    LaunchedEffect(uiState.statusMessage) {
        val msg = uiState.statusMessage ?: return@LaunchedEffect
        snackbarHostState.showSnackbar(msg)
    }

    // --- Storage Access Framework (SAF) & Google Drive Auth Helpers ---

    fun writeUriText(uri: Uri, text: String) {
        val out = context.contentResolver.openOutputStream(uri)
            ?: throw IOException("Unable to open destination file for writing")
        out.use { stream ->
            stream.write(text.toByteArray(Charsets.UTF_8))
        }
    }

    fun readUriText(uri: Uri): String {
        val input = context.contentResolver.openInputStream(uri)
            ?: throw IOException("Unable to open selected file")
        // Cap in-memory text imports at 25 MB to guard against OOM on accidentally picked binaries.
        val maxBytes = 25 * 1024 * 1024
        return input.use { stream ->
            val out = ByteArrayOutputStream()
            val buffer = ByteArray(8192)
            var total = 0
            while (true) {
                val n = stream.read(buffer)
                if (n < 0) break
                total += n
                if (total > maxBytes) {
                    throw IOException("Selected backup file is too large (max 25 MB)")
                }
                out.write(buffer, 0, n)
            }
            out.toString(Charsets.UTF_8.name())
        }
    }

    fun executeDriveAction(action: PendingDriveAction, token: String) {
        when (action) {
            PendingDriveAction.UPLOAD -> viewModel.uploadToGoogleDrive(token)
            PendingDriveAction.RESTORE -> viewModel.restoreFromGoogleDrive(token)
        }
    }

    // Handles the interactive Google OAuth consent screen when silent Drive authorization needs user approval.
    val driveAuthLauncher = rememberLauncherForActivityResult(
        contract = ActivityResultContracts.StartIntentSenderForResult()
    ) { result ->
        val action = pendingDriveAction
        pendingDriveAction = null
        if (result.resultCode == Activity.RESULT_OK && activity != null && action != null) {
            when (val outcome = GoogleDriveAuthHelper.extractTokenFromConsentResult(activity, result.data)) {
                is DriveAuthOutcome.TokenReady -> executeDriveAction(action, outcome.accessToken)
                is DriveAuthOutcome.Failed -> viewModel.showError(outcome.message, outcome.isDeveloperConfigError)
                is DriveAuthOutcome.NeedsConsent -> viewModel.showError("Additional consent required.")
            }
        } else {
            viewModel.showError("Google Drive permission was cancelled.")
        }
    }

    // Attempts silent OAuth token retrieval first, falling back to Play Services consent UI if required.
    fun triggerGoogleDriveSync(action: PendingDriveAction) {
        if (activity == null) {
            viewModel.showError("Unable to access Android Activity for Google sign-in.")
            return
        }
        pendingDriveAction = action
        GoogleDriveAuthHelper.requestDriveAuthorization(activity) { outcome ->
            when (outcome) {
                is DriveAuthOutcome.TokenReady -> {
                    pendingDriveAction = null
                    executeDriveAction(action, outcome.accessToken)
                }
                is DriveAuthOutcome.NeedsConsent -> {
                    driveAuthLauncher.launch(outcome.intentSenderRequest)
                }
                is DriveAuthOutcome.Failed -> {
                    pendingDriveAction = null
                    viewModel.showError(outcome.message, outcome.isDeveloperConfigError)
                }
            }
        }
    }

    // --- One-Shot Share Effects & SAF Document Launchers ---

    // Consume the one-shot ZIP URI immediately to avoid re-triggering on rotation; target Google Drive directly when installed.
    LaunchedEffect(uiState.pendingShareZipUri) {
        val zipUri = uiState.pendingShareZipUri ?: return@LaunchedEffect
        viewModel.consumePendingShareZip()
        val shareIntent = Intent(Intent.ACTION_SEND).apply {
            type = "application/zip"
            putExtra(Intent.EXTRA_STREAM, zipUri)
            putExtra(Intent.EXTRA_SUBJECT, "CDStore Full Backup (${LocalDate.now()})")
            addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION)
        }
        val driveIntent = Intent(shareIntent).setPackage("com.google.android.apps.docs")
        val targetIntent = if (driveIntent.resolveActivity(context.packageManager) != null) {
            driveIntent
        } else {
            Intent.createChooser(shareIntent, "Upload CDStore Backup ZIP to Google Drive")
        }
        try {
            context.startActivity(targetIntent)
        } catch (_: ActivityNotFoundException) {
            viewModel.showError("No app available to share or upload ZIP files.")
        }
    }

    // Consume the one-shot PDF URI immediately and hand read permission to the user's chosen share/print target.
    LaunchedEffect(uiState.pendingSharePdfUri) {
        val pdfUri = uiState.pendingSharePdfUri ?: return@LaunchedEffect
        viewModel.consumePendingSharePdf()
        val shareIntent = Intent(Intent.ACTION_SEND).apply {
            type = "application/pdf"
            putExtra(Intent.EXTRA_STREAM, pdfUri)
            putExtra(Intent.EXTRA_SUBJECT, "CDStore Collection & Insurance Report (${LocalDate.now()})")
            addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION)
        }
        try {
            context.startActivity(Intent.createChooser(shareIntent, "Share or Print PDF Catalog"))
        } catch (_: ActivityNotFoundException) {
            viewModel.showError("No app available to view or share PDF files.")
        }
    }

    // Pass lazy stream/text lambdas into BackupViewModel so ContentResolver I/O executes on Dispatchers.IO.
    val createPdfLauncher = rememberLauncherForActivityResult(
        contract = ActivityResultContracts.CreateDocument("application/pdf")
    ) { uri ->
        if (uri != null) {
            viewModel.exportPdfCatalog {
                context.contentResolver.openOutputStream(uri)
                    ?: throw IOException("Unable to open destination PDF for writing")
            }
        }
    }

    val createZipLauncher = rememberLauncherForActivityResult(
        contract = ActivityResultContracts.CreateDocument("application/zip")
    ) { uri ->
        if (uri != null) {
            viewModel.exportFullZip {
                context.contentResolver.openOutputStream(uri)
                    ?: throw IOException("Unable to open destination ZIP for writing")
            }
        }
    }

    val openZipLauncher = rememberLauncherForActivityResult(
        contract = ActivityResultContracts.OpenDocument()
    ) { uri ->
        if (uri != null) {
            viewModel.importFullZip {
                context.contentResolver.openInputStream(uri)
                    ?: throw IOException("Unable to open selected ZIP archive")
            }
        }
    }

    val createJsonLauncher = rememberLauncherForActivityResult(
        contract = ActivityResultContracts.CreateDocument("application/json")
    ) { uri ->
        if (uri != null) {
            viewModel.exportJson { text -> writeUriText(uri, text) }
        }
    }

    val createCsvLauncher = rememberLauncherForActivityResult(
        contract = ActivityResultContracts.CreateDocument("text/csv")
    ) { uri ->
        if (uri != null) {
            viewModel.exportCsv { text -> writeUriText(uri, text) }
        }
    }

    val openJsonLauncher = rememberLauncherForActivityResult(
        contract = ActivityResultContracts.OpenDocument()
    ) { uri ->
        if (uri != null) {
            viewModel.importJson { readUriText(uri) }
        }
    }

    val openCsvLauncher = rememberLauncherForActivityResult(
        contract = ActivityResultContracts.OpenDocument()
    ) { uri ->
        if (uri != null) {
            viewModel.importCsv { readUriText(uri) }
        }
    }

    val today = remember { LocalDate.now().toString() }

    // --- Screen Layout ---

    Scaffold(
        snackbarHost = { SnackbarHost(snackbarHostState) },
        topBar = {
            TopAppBar(
                title = { Text(stringResource(R.string.title_backup)) },
                navigationIcon = {
                    IconButton(onClick = onNavigateBack) {
                        Icon(
                            Icons.AutoMirrored.Filled.ArrowBack,
                            contentDescription = stringResource(R.string.cd_navigate_back)
                        )
                    }
                },
                actions = {
                    IconButton(onClick = onOpenAbout) {
                        Icon(
                            Icons.Filled.Info,
                            contentDescription = stringResource(R.string.title_about)
                        )
                    }
                    IconButton(onClick = onOpenSettings) {
                        Icon(
                            Icons.Filled.Settings,
                            contentDescription = stringResource(R.string.title_settings)
                        )
                    }
                }
            )
        }
    ) { innerPadding ->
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
                    .verticalScroll(rememberScrollState())
                    .padding(16.dp),
                verticalArrangement = Arrangement.spacedBy(16.dp)
            ) {
                // --- Collection Summary, Active Progress & Status Banners ---

                Text(
                    text = "${stats.cdCount} CDs • ${stats.coversCount} album covers • ${stats.photosCount} attached photos/screenshots",
                    style = MaterialTheme.typography.labelLarge,
                    color = MaterialTheme.colorScheme.onSurfaceVariant
                )

                if (uiState.isBusy) {
                    Card(
                        modifier = Modifier.fillMaxWidth(),
                        colors = CardDefaults.cardColors(
                            containerColor = MaterialTheme.colorScheme.secondaryContainer.copy(alpha = 0.6f)
                        )
                    ) {
                        Column(modifier = Modifier.padding(14.dp)) {
                            Row(
                                modifier = Modifier.fillMaxWidth(),
                                verticalAlignment = Alignment.CenterVertically,
                                horizontalArrangement = Arrangement.SpaceBetween
                            ) {
                                Text(
                                    text = uiState.progressMessage ?: "Working...",
                                    style = MaterialTheme.typography.bodyMedium,
                                    fontWeight = FontWeight.Medium,
                                    modifier = Modifier.weight(1f)
                                )
                                if (uiState.canCancelEnrichment) {
                                    TextButton(onClick = viewModel::cancelBatchEnrichment) {
                                        Text("Cancel")
                                    }
                                }
                            }
                            Spacer(modifier = Modifier.height(8.dp))
                            val fraction = uiState.progressFraction
                            if (fraction != null) {
                                LinearProgressIndicator(
                                    progress = { fraction },
                                    modifier = Modifier.fillMaxWidth()
                                )
                            } else {
                                LinearProgressIndicator(modifier = Modifier.fillMaxWidth())
                            }
                        }
                    }
                }

                uiState.statusMessage?.let { msg ->
                    Card(
                        modifier = Modifier.fillMaxWidth(),
                        colors = CardDefaults.cardColors(
                            containerColor = if (uiState.isError) {
                                MaterialTheme.colorScheme.errorContainer
                            } else {
                                MaterialTheme.colorScheme.primaryContainer
                            }
                        )
                    ) {
                        Column(modifier = Modifier.padding(14.dp)) {
                            Text(
                                text = msg,
                                style = MaterialTheme.typography.bodyMedium,
                                color = if (uiState.isError) {
                                    MaterialTheme.colorScheme.onErrorContainer
                                } else {
                                    MaterialTheme.colorScheme.onPrimaryContainer
                                }
                            )
                            if (uiState.showDriveSetupHint) {
                                Spacer(modifier = Modifier.height(6.dp))
                                TextButton(onClick = { showDriveSetupDialog = true }) {
                                    Text("Open Google Cloud Setup Guide")
                                }
                            }
                        }
                    }
                }

                // --- 1. Direct Google Drive Sync & Scheduled Auto-Backup ---
                Card(
                    modifier = Modifier.fillMaxWidth(),
                    shape = RoundedCornerShape(16.dp),
                    colors = CardDefaults.cardColors(
                        containerColor = MaterialTheme.colorScheme.primaryContainer.copy(alpha = 0.35f)
                    )
                ) {
                    Column(modifier = Modifier.padding(16.dp)) {
                        Row(
                            modifier = Modifier.fillMaxWidth(),
                            horizontalArrangement = Arrangement.SpaceBetween,
                            verticalAlignment = Alignment.CenterVertically
                        ) {
                            Text(
                                text = "Google Drive Sync",
                                style = MaterialTheme.typography.titleMedium,
                                fontWeight = FontWeight.Bold
                            )
                            IconButton(
                                onClick = { showDriveSetupDialog = true },
                                modifier = Modifier.size(40.dp)
                            ) {
                                Icon(
                                    imageVector = Icons.Filled.Info,
                                    contentDescription = "Google Drive setup info",
                                    modifier = Modifier.size(20.dp)
                                )
                            }
                        }
                        Text(
                            text = "Sync all CDs, tracks, play history, value snapshots, covers, and photos into My Drive/CDStore Backup.",
                            style = MaterialTheme.typography.bodySmall,
                            color = MaterialTheme.colorScheme.onSurfaceVariant
                        )
                        Spacer(modifier = Modifier.height(12.dp))
                        Button(
                            onClick = { triggerGoogleDriveSync(PendingDriveAction.UPLOAD) },
                            enabled = !uiState.isBusy && stats.cdCount > 0,
                            modifier = Modifier.fillMaxWidth()
                        ) {
                            Icon(Icons.Filled.CloudUpload, contentDescription = null)
                            Spacer(modifier = Modifier.width(8.dp))
                            Text("Upload Everything to Google Drive")
                        }
                        Spacer(modifier = Modifier.height(8.dp))
                        OutlinedButton(
                            onClick = { triggerGoogleDriveSync(PendingDriveAction.RESTORE) },
                            enabled = !uiState.isBusy,
                            modifier = Modifier.fillMaxWidth()
                        ) {
                            Icon(Icons.Filled.CloudDownload, contentDescription = null)
                            Spacer(modifier = Modifier.width(8.dp))
                            Text("Restore Everything from Google Drive")
                        }

                        Spacer(modifier = Modifier.height(14.dp))
                        HorizontalDivider(color = MaterialTheme.colorScheme.outlineVariant.copy(alpha = 0.5f))
                        Spacer(modifier = Modifier.height(12.dp))

                        Text(
                            text = "Scheduled Auto-Backup (WorkManager)",
                            style = MaterialTheme.typography.titleSmall,
                            fontWeight = FontWeight.SemiBold
                        )
                        Spacer(modifier = Modifier.height(6.dp))
                        FlowRow(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                            AutoBackupFrequency.entries.forEach { freq ->
                                FilterChip(
                                    selected = autoBackupFreq == freq,
                                    onClick = {
                                        autoBackupFreq = freq
                                        appPreferences.setAutoBackupFrequency(freq)
                                        DriveAutoBackupScheduler.applySchedule(context, freq, autoBackupWifiOnly)
                                    },
                                    label = { Text(freq.label) }
                                )
                            }
                        }
                        if (autoBackupFreq != AutoBackupFrequency.OFF) {
                            Row(
                                modifier = Modifier.fillMaxWidth(),
                                verticalAlignment = Alignment.CenterVertically,
                                horizontalArrangement = Arrangement.SpaceBetween
                            ) {
                                Text(text = "Wi-Fi only", style = MaterialTheme.typography.bodySmall)
                                Switch(
                                    checked = autoBackupWifiOnly,
                                    onCheckedChange = { wifi ->
                                        autoBackupWifiOnly = wifi
                                        appPreferences.setAutoBackupWifiOnly(wifi)
                                        DriveAutoBackupScheduler.applySchedule(context, autoBackupFreq, wifi)
                                    }
                                )
                            }
                        }
                        if (!lastAutoBackupStatus.isNullOrBlank()) {
                            Text(
                                text = "Last auto-backup${lastAutoBackupTime?.let { " ($it)" }.orEmpty()}: $lastAutoBackupStatus",
                                style = MaterialTheme.typography.labelSmall,
                                color = MaterialTheme.colorScheme.onSurfaceVariant
                            )
                        }
                    }
                }

                // --- 2. Printable PDF Catalog & Insurance Report ---
                Card(
                    modifier = Modifier.fillMaxWidth(),
                    shape = RoundedCornerShape(16.dp),
                    colors = CardDefaults.cardColors(
                        containerColor = MaterialTheme.colorScheme.surfaceVariant.copy(alpha = 0.45f)
                    )
                ) {
                    Column(modifier = Modifier.padding(16.dp)) {
                        Text(
                            text = "Printable PDF Catalog / Insurance Report",
                            style = MaterialTheme.typography.titleMedium,
                            fontWeight = FontWeight.Bold
                        )
                        Spacer(modifier = Modifier.height(6.dp))
                        Text(
                            text = "Generates a paginated PDF in your selected currency with album thumbnails, barcodes, disc/sleeve grades, rip status, and values.",
                            style = MaterialTheme.typography.bodySmall,
                            color = MaterialTheme.colorScheme.onSurfaceVariant
                        )
                        Spacer(modifier = Modifier.height(12.dp))
                        Row(
                            modifier = Modifier.fillMaxWidth(),
                            horizontalArrangement = Arrangement.spacedBy(8.dp)
                        ) {
                            Button(
                                onClick = { createPdfLauncher.launch("cdstore-catalog-$today.pdf") },
                                enabled = !uiState.isBusy && stats.cdCount > 0,
                                modifier = Modifier.weight(1f)
                            ) {
                                Icon(Icons.Filled.PictureAsPdf, contentDescription = null, modifier = Modifier.size(18.dp))
                                Spacer(modifier = Modifier.width(6.dp))
                                Text("Save PDF")
                            }
                            OutlinedButton(
                                onClick = { viewModel.prepareShareablePdf("cdstore-catalog-$today.pdf") },
                                enabled = !uiState.isBusy && stats.cdCount > 0,
                                modifier = Modifier.weight(1f)
                            ) {
                                Icon(Icons.Filled.Share, contentDescription = null, modifier = Modifier.size(18.dp))
                                Spacer(modifier = Modifier.width(6.dp))
                                Text("Share / Print")
                            }
                        }
                    }
                }

                // --- 3. Full Backup ZIP (Zero-Setup Archive) ---
                Card(
                    modifier = Modifier.fillMaxWidth(),
                    shape = RoundedCornerShape(16.dp),
                    colors = CardDefaults.cardColors(
                        containerColor = MaterialTheme.colorScheme.surfaceVariant.copy(alpha = 0.45f)
                    )
                ) {
                    Column(modifier = Modifier.padding(16.dp)) {
                        Text(
                            text = "Full Backup ZIP (Instant — No Setup)",
                            style = MaterialTheme.typography.titleMedium,
                            fontWeight = FontWeight.Bold
                        )
                        Spacer(modifier = Modifier.height(6.dp))
                        Text(
                            text = "Bundles all CD data, tracklists, play history, value snapshots, covers, and photos into one ZIP archive.",
                            style = MaterialTheme.typography.bodySmall,
                            color = MaterialTheme.colorScheme.onSurfaceVariant
                        )
                        Spacer(modifier = Modifier.height(12.dp))
                        Button(
                            onClick = { viewModel.prepareShareableZip("cdstore-full-backup-$today.zip") },
                            enabled = !uiState.isBusy && stats.cdCount > 0,
                            modifier = Modifier.fillMaxWidth()
                        ) {
                            Icon(Icons.Filled.Share, contentDescription = null)
                            Spacer(modifier = Modifier.width(8.dp))
                            Text("Upload Full ZIP via Google Drive App")
                        }
                        Spacer(modifier = Modifier.height(8.dp))
                        OutlinedButton(
                            onClick = { createZipLauncher.launch("cdstore-full-backup-$today.zip") },
                            enabled = !uiState.isBusy && stats.cdCount > 0,
                            modifier = Modifier.fillMaxWidth()
                        ) {
                            Icon(Icons.Filled.FolderZip, contentDescription = null)
                            Spacer(modifier = Modifier.width(8.dp))
                            Text("Save Full ZIP to Drive / Files Picker")
                        }
                        Spacer(modifier = Modifier.height(8.dp))
                        OutlinedButton(
                            // Include "*/*" because some Android file/cloud pickers misreport .zip MIME types.
                            onClick = { openZipLauncher.launch(arrayOf("application/zip", "*/*")) },
                            enabled = !uiState.isBusy,
                            modifier = Modifier.fillMaxWidth()
                        ) {
                            Icon(Icons.Filled.Download, contentDescription = null)
                            Spacer(modifier = Modifier.width(8.dp))
                            Text("Restore Full ZIP Backup")
                        }
                    }
                }

                // --- Import Conflict & Duplicate Resolution Mode ---
                Card(
                    modifier = Modifier.fillMaxWidth(),
                    shape = RoundedCornerShape(16.dp),
                    colors = CardDefaults.cardColors(
                        containerColor = MaterialTheme.colorScheme.surfaceVariant.copy(alpha = 0.35f)
                    )
                ) {
                    Column(modifier = Modifier.padding(16.dp)) {
                        Text(
                            text = "When importing matching CDs",
                            style = MaterialTheme.typography.bodyMedium,
                            fontWeight = FontWeight.Medium
                        )
                        Spacer(modifier = Modifier.height(4.dp))
                        Text(
                            text = uiState.restoreMode.description,
                            style = MaterialTheme.typography.bodySmall,
                            color = MaterialTheme.colorScheme.onSurfaceVariant
                        )
                        Spacer(modifier = Modifier.height(8.dp))
                        FlowRow(
                            horizontalArrangement = Arrangement.spacedBy(8.dp),
                            verticalArrangement = Arrangement.spacedBy(4.dp)
                        ) {
                            RestoreMode.entries.forEach { mode ->
                                FilterChip(
                                    selected = uiState.restoreMode == mode,
                                    onClick = { viewModel.setRestoreMode(mode) },
                                    label = { Text(mode.label) }
                                )
                            }
                        }
                    }
                }

                // --- 4. Data-Only Export & Import (JSON / CSV) ---
                Card(
                    modifier = Modifier.fillMaxWidth(),
                    shape = RoundedCornerShape(16.dp),
                    colors = CardDefaults.cardColors(
                        containerColor = MaterialTheme.colorScheme.surfaceVariant.copy(alpha = 0.35f)
                    )
                ) {
                    Column(modifier = Modifier.padding(16.dp)) {
                        Text(
                            text = "Data-Only Export & Import (JSON / CSV)",
                            style = MaterialTheme.typography.titleMedium,
                            fontWeight = FontWeight.Bold
                        )
                        Spacer(modifier = Modifier.height(10.dp))
                        Row(
                            modifier = Modifier.fillMaxWidth(),
                            horizontalArrangement = Arrangement.spacedBy(8.dp)
                        ) {
                            OutlinedButton(
                                onClick = { createJsonLauncher.launch("cdstore-backup-$today.json") },
                                enabled = !uiState.isBusy && stats.cdCount > 0,
                                modifier = Modifier.weight(1f)
                            ) {
                                Icon(Icons.Filled.Upload, contentDescription = null, modifier = Modifier.size(18.dp))
                                Spacer(modifier = Modifier.width(6.dp))
                                Text("Export JSON")
                            }
                            OutlinedButton(
                                onClick = { createCsvLauncher.launch("cdstore-collection-$today.csv") },
                                enabled = !uiState.isBusy && stats.cdCount > 0,
                                modifier = Modifier.weight(1f)
                            ) {
                                Icon(Icons.Filled.Upload, contentDescription = null, modifier = Modifier.size(18.dp))
                                Spacer(modifier = Modifier.width(6.dp))
                                Text("Export CSV")
                            }
                        }
                        Spacer(modifier = Modifier.height(8.dp))
                        Row(
                            modifier = Modifier.fillMaxWidth(),
                            horizontalArrangement = Arrangement.spacedBy(8.dp)
                        ) {
                            OutlinedButton(
                                // Include text/plain and "*/*" fallbacks for cloud providers that misclassify JSON/CSV.
                                onClick = { openJsonLauncher.launch(arrayOf("application/json", "text/plain", "*/*")) },
                                enabled = !uiState.isBusy,
                                modifier = Modifier.weight(1f)
                            ) {
                                Icon(Icons.Filled.Download, contentDescription = null, modifier = Modifier.size(18.dp))
                                Spacer(modifier = Modifier.width(6.dp))
                                Text("Import JSON")
                            }
                            OutlinedButton(
                                onClick = {
                                    openCsvLauncher.launch(arrayOf("text/csv", "text/comma-separated-values", "text/plain", "*/*"))
                                },
                                enabled = !uiState.isBusy,
                                modifier = Modifier.weight(1f)
                            ) {
                                Icon(Icons.Filled.Download, contentDescription = null, modifier = Modifier.size(18.dp))
                                Spacer(modifier = Modifier.width(6.dp))
                                Text("Import CSV")
                            }
                        }
                    }
                }

                // --- 5. Discogs Collection & Wantlist Import ---
                Card(
                    modifier = Modifier.fillMaxWidth(),
                    shape = RoundedCornerShape(16.dp),
                    colors = CardDefaults.cardColors(
                        containerColor = MaterialTheme.colorScheme.surfaceVariant.copy(alpha = 0.35f)
                    )
                ) {
                    Column(modifier = Modifier.padding(16.dp)) {
                        Text(
                            text = "Import Discogs Collection & Wantlist",
                            style = MaterialTheme.typography.titleMedium,
                            fontWeight = FontWeight.Bold
                        )
                        Spacer(modifier = Modifier.height(6.dp))
                        if (!hasDiscogsToken) {
                            Text(
                                text = "Configure a free Discogs Personal Access Token in Settings to import your Discogs collection and wantlist.",
                                style = MaterialTheme.typography.bodySmall,
                                color = MaterialTheme.colorScheme.onSurfaceVariant
                            )
                            Spacer(modifier = Modifier.height(10.dp))
                            OutlinedButton(
                                onClick = onOpenSettings,
                                modifier = Modifier.fillMaxWidth()
                            ) {
                                Icon(Icons.Filled.Settings, contentDescription = null, modifier = Modifier.size(18.dp))
                                Spacer(modifier = Modifier.width(8.dp))
                                Text("Configure Discogs Token in Settings")
                            }
                        } else {
                            OutlinedTextField(
                                value = discogsUsernameInput,
                                onValueChange = { discogsUsernameInput = it },
                                label = { Text("Discogs Username (optional — auto-detected)") },
                                singleLine = true,
                                modifier = Modifier.fillMaxWidth()
                            )
                            Row(
                                modifier = Modifier.fillMaxWidth(),
                                verticalAlignment = Alignment.CenterVertically,
                                horizontalArrangement = Arrangement.SpaceBetween
                            ) {
                                Text("Also import Discogs Wantlist", style = MaterialTheme.typography.bodySmall)
                                Switch(
                                    checked = includeDiscogsWantlist,
                                    onCheckedChange = { includeDiscogsWantlist = it }
                                )
                            }
                            Button(
                                onClick = {
                                    viewModel.importFromDiscogs(discogsUsernameInput, includeDiscogsWantlist)
                                },
                                enabled = !uiState.isBusy,
                                modifier = Modifier.fillMaxWidth()
                            ) {
                                Icon(Icons.Filled.CloudDownload, contentDescription = null, modifier = Modifier.size(18.dp))
                                Spacer(modifier = Modifier.width(8.dp))
                                Text("Import from Discogs Account")
                            }
                        }
                    }
                }

                // --- 6. Batch Metadata & Market Value Refresh ---
                Card(
                    modifier = Modifier.fillMaxWidth(),
                    shape = RoundedCornerShape(16.dp),
                    colors = CardDefaults.cardColors(
                        containerColor = MaterialTheme.colorScheme.surfaceVariant.copy(alpha = 0.35f)
                    )
                ) {
                    Column(modifier = Modifier.padding(16.dp)) {
                        Text(
                            text = "Batch Metadata & Market Value Refresh",
                            style = MaterialTheme.typography.titleMedium,
                            fontWeight = FontWeight.Bold
                        )
                        Spacer(modifier = Modifier.height(6.dp))
                        Text(
                            text = "Backfill missing covers, genres, and tracklists from MusicBrainz and refresh Discogs market value estimates + portfolio value history.",
                            style = MaterialTheme.typography.bodySmall,
                            color = MaterialTheme.colorScheme.onSurfaceVariant
                        )
                        if (activeBgEnrichment != null) {
                            Spacer(modifier = Modifier.height(10.dp))
                            val bgMsg = activeBgEnrichment.progress
                                .getString(BatchEnrichmentWorker.KEY_PROGRESS_MESSAGE)
                                ?.takeIf { it.isNotBlank() }
                                ?: if (activeBgEnrichment.state == WorkInfo.State.ENQUEUED) {
                                    "Background refresh queued (waiting for network/battery)..."
                                } else {
                                    "Background refresh running..."
                                }
                            val bgDone = activeBgEnrichment.progress.getInt(BatchEnrichmentWorker.KEY_PROGRESS_COMPLETED, 0)
                            val bgTotal = activeBgEnrichment.progress.getInt(BatchEnrichmentWorker.KEY_PROGRESS_TOTAL, 0)
                            Row(
                                modifier = Modifier.fillMaxWidth(),
                                verticalAlignment = Alignment.CenterVertically,
                                horizontalArrangement = Arrangement.SpaceBetween
                            ) {
                                Text(
                                    text = bgMsg,
                                    style = MaterialTheme.typography.bodySmall,
                                    fontWeight = FontWeight.Medium,
                                    modifier = Modifier.weight(1f)
                                )
                                TextButton(onClick = { BatchEnrichmentWorker.cancel(context) }) {
                                    Text("Cancel")
                                }
                            }
                            if (bgTotal > 0) {
                                LinearProgressIndicator(
                                    progress = { (bgDone.toFloat() / bgTotal.toFloat()).coerceIn(0f, 1f) },
                                    modifier = Modifier.fillMaxWidth()
                                )
                            } else {
                                LinearProgressIndicator(modifier = Modifier.fillMaxWidth())
                            }
                        } else if (!lastEnrichmentStatus.isNullOrBlank()) {
                            Spacer(modifier = Modifier.height(6.dp))
                            Text(
                                text = "Last background run: $lastEnrichmentStatus",
                                style = MaterialTheme.typography.labelSmall,
                                color = MaterialTheme.colorScheme.primary
                            )
                        }
                        Spacer(modifier = Modifier.height(10.dp))
                        Row(
                            modifier = Modifier.fillMaxWidth(),
                            horizontalArrangement = Arrangement.spacedBy(8.dp)
                        ) {
                            Button(
                                onClick = { viewModel.runBatchEnrichment(refreshMetadata = true, refreshValues = true) },
                                enabled = !uiState.isBusy && activeBgEnrichment == null && stats.cdCount > 0,
                                modifier = Modifier.weight(1f)
                            ) {
                                Text("Refresh Now")
                            }
                            OutlinedButton(
                                onClick = {
                                    if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU &&
                                        ContextCompat.checkSelfPermission(
                                            context,
                                            Manifest.permission.POST_NOTIFICATIONS
                                        ) != PackageManager.PERMISSION_GRANTED
                                    ) {
                                        enrichmentNotifPermissionLauncher.launch(Manifest.permission.POST_NOTIFICATIONS)
                                    } else {
                                        BatchEnrichmentWorker.enqueue(context, refreshMetadata = true, refreshValues = true)
                                        viewModel.showInfo("Scheduled background refresh via WorkManager.")
                                    }
                                },
                                enabled = !uiState.isBusy && activeBgEnrichment == null && stats.cdCount > 0,
                                modifier = Modifier.weight(1f)
                            ) {
                                Text("Run in Background")
                            }
                        }
                    }
                }

                Spacer(modifier = Modifier.height(16.dp))
            }
        }
    }

    // --- Google Cloud OAuth Setup Guide Dialog ---

    if (showDriveSetupDialog) {
        AlertDialog(
            onDismissRequest = { showDriveSetupDialog = false },
            title = { Text("Direct Google Drive API Setup") },
            text = {
                Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                    Text(
                        text = "To sync folders directly via the Google Drive API with your phone's Google account, Google requires a one-time free OAuth client registration:",
                        style = MaterialTheme.typography.bodySmall
                    )
                    Text(
                        text = "1. Open console.cloud.google.com and create a project.\n" +
                            "2. Enable the Google Drive API.\n" +
                            "3. Configure the OAuth Consent Screen (External -> add your Google account as a Test User).\n" +
                            "4. Under Credentials -> Create OAuth Client ID -> Android:\n" +
                            "   • Package name: ${BuildConfig.APPLICATION_ID}\n" +
                            "   • SHA-1 fingerprint: from your signing keystore (see README.md).\n\n" +
                            "Want to upload right now with zero setup? Use 'Upload Full ZIP via Google Drive App' or 'Save Full ZIP to Drive' instead!",
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant
                    )
                }
            },
            confirmButton = {
                TextButton(onClick = { showDriveSetupDialog = false }) {
                    Text("Got it")
                }
            }
        )
    }
}

/**
 * Unwraps nested [ContextWrapper] layers to locate the host [Activity] required by Google Play
 * Services OAuth authorization APIs.
 */
private tailrec fun Context.findActivity(): Activity? = when (this) {
    is Activity -> this
    is ContextWrapper -> baseContext.findActivity()
    else -> null
}
