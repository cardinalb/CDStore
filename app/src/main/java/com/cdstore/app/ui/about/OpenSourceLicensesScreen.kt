// Copyright 2026 Paul Shaw
// SPDX-License-Identifier: Apache-2.0

package com.cdstore.app.ui.about

import android.content.ActivityNotFoundException
import android.content.ClipData
import android.content.ClipboardManager
import android.content.Intent
import android.net.Uri
import androidx.compose.foundation.clickable
import androidx.compose.foundation.horizontalScroll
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
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.ArrowBack
import androidx.compose.material.icons.automirrored.filled.OpenInNew
import androidx.compose.material.icons.filled.Clear
import androidx.compose.material.icons.filled.ContentCopy
import androidx.compose.material.icons.filled.Search
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Card
import androidx.compose.material3.CardDefaults
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.FilterChip
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Scaffold
import androidx.compose.material3.SnackbarHost
import androidx.compose.material3.SnackbarHostState
import androidx.compose.material3.Surface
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
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import com.cdstore.app.R
import com.cdstore.app.util.UrlSafety
import kotlinx.coroutines.launch

/**
 * Searchable, category-filterable viewer for CDStore's own license, third-party open-source
 * dependency notices, proprietary Google SDK terms, and notices bundled inside Google AARs.
 *
 * Uses two-stage lazy asset loading via [OpenSourceLicensesRepository]: the lightweight metadata
 * index loads on screen entry, while the larger deduplicated license text pool is loaded on demand
 * the first time the user opens an entry's detail dialog.
 */
@OptIn(ExperimentalMaterial3Api::class, ExperimentalLayoutApi::class)
@Composable
fun OpenSourceLicensesScreen(
    onNavigateBack: () -> Unit
) {
    // --- State, Lazy Asset Loading & Filtering ---

    val context = LocalContext.current
    val scope = rememberCoroutineScope()
    val snackbarHostState = remember { SnackbarHostState() }

    var entries by remember { mutableStateOf<List<LicenseNoticeEntry>>(emptyList()) }
    var isLoadingIndex by remember { mutableStateOf(true) }
    var loadError by remember { mutableStateOf<String?>(null) }

    var searchQuery by remember { mutableStateOf("") }
    var selectedCategory by remember { mutableStateOf(LicenseCategory.ALL) }

    var selectedEntry by remember { mutableStateOf<LicenseNoticeEntry?>(null) }
    var textsCache by remember { mutableStateOf<Map<String, String>?>(null) }
    var isLoadingTexts by remember { mutableStateOf(false) }

    // Stage 1: Load the compact notices index once when the screen enters composition.
    LaunchedEffect(Unit) {
        try {
            entries = OpenSourceLicensesRepository.loadIndex(context)
        } catch (e: Exception) {
            loadError = e.localizedMessage ?: "Failed to load license notices."
        } finally {
            isLoadingIndex = false
        }
    }

    // Stage 2: Defer loading and parsing the full license text pool until an entry is opened.
    LaunchedEffect(selectedEntry) {
        if (selectedEntry != null && textsCache == null && !isLoadingTexts) {
            isLoadingTexts = true
            try {
                textsCache = OpenSourceLicensesRepository.loadTexts(context)
            } catch (_: Exception) {
                // Cache an empty map on failure so reopening dialogs does not retry indefinitely.
                textsCache = emptyMap()
            } finally {
                isLoadingTexts = false
            }
        }
    }

    val categoryCounts = remember(entries) {
        LicenseCategory.entries.associateWith { cat ->
            if (cat.key == null) entries.size else entries.count { it.category == cat.key }
        }
    }

    val filteredEntries = remember(entries, searchQuery, selectedCategory) {
        OpenSourceLicensesRepository.filterEntries(entries, searchQuery, selectedCategory)
    }

    // Enforce HTTPS-only external links from POM metadata and guard against missing browsers.
    fun openSafeLink(rawUrl: String) {
        val safeUrl = UrlSafety.sanitizeHttpsUrl(rawUrl) ?: return
        try {
            context.startActivity(Intent(Intent.ACTION_VIEW, Uri.parse(safeUrl)))
        } catch (_: ActivityNotFoundException) {
            scope.launch {
                snackbarHostState.showSnackbar("No browser app found to open link.")
            }
        }
    }

    // --- Screen Layout (Search Bar, Category Chips & Notice List) ---

    Scaffold(
        snackbarHost = { SnackbarHost(snackbarHostState) },
        topBar = {
            TopAppBar(
                title = { Text(stringResource(R.string.title_licenses)) },
                navigationIcon = {
                    IconButton(onClick = onNavigateBack) {
                        Icon(
                            Icons.AutoMirrored.Filled.ArrowBack,
                            contentDescription = stringResource(R.string.cd_navigate_back)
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
            when {
                isLoadingIndex -> {
                    Box(
                        modifier = Modifier.fillMaxSize(),
                        contentAlignment = Alignment.Center
                    ) {
                        CircularProgressIndicator()
                    }
                }

                loadError != null -> {
                    Box(
                        modifier = Modifier
                            .fillMaxSize()
                            .padding(24.dp),
                        contentAlignment = Alignment.Center
                    ) {
                        Text(
                            text = loadError ?: "Unable to load notices.",
                            style = MaterialTheme.typography.bodyMedium,
                            color = MaterialTheme.colorScheme.error
                        )
                    }
                }

                else -> {
                    Column(
                        modifier = Modifier
                            .widthIn(max = 760.dp)
                            .fillMaxSize()
                    ) {
                        Column(
                            modifier = Modifier
                                .fillMaxWidth()
                                .padding(horizontal = 16.dp, vertical = 8.dp),
                            verticalArrangement = Arrangement.spacedBy(10.dp)
                        ) {
                            Text(
                                text = "CDStore source code is licensed under Apache 2.0. Compiled APKs also bundle open-source libraries and proprietary Google SDKs (ML Kit & Play Services Auth) under their respective terms.",
                                style = MaterialTheme.typography.bodySmall,
                                color = MaterialTheme.colorScheme.onSurfaceVariant
                            )

                            OutlinedTextField(
                                value = searchQuery,
                                onValueChange = { searchQuery = it },
                                placeholder = { Text("Search libraries or licenses...") },
                                singleLine = true,
                                leadingIcon = {
                                    Icon(Icons.Filled.Search, contentDescription = null)
                                },
                                trailingIcon = {
                                    if (searchQuery.isNotEmpty()) {
                                        IconButton(onClick = { searchQuery = "" }) {
                                            Icon(Icons.Filled.Clear, contentDescription = "Clear search")
                                        }
                                    }
                                },
                                modifier = Modifier.fillMaxWidth()
                            )

                            Row(
                                modifier = Modifier
                                    .fillMaxWidth()
                                    .horizontalScroll(rememberScrollState()),
                                horizontalArrangement = Arrangement.spacedBy(8.dp)
                            ) {
                                LicenseCategory.entries.forEach { cat ->
                                    val count = categoryCounts[cat] ?: 0
                                    FilterChip(
                                        selected = selectedCategory == cat,
                                        onClick = { selectedCategory = cat },
                                        label = { Text("${cat.label} ($count)") }
                                    )
                                }
                            }
                        }

                        HorizontalDivider()

                        LazyColumn(
                            modifier = Modifier.fillMaxSize(),
                            contentPadding = PaddingValues(16.dp),
                            verticalArrangement = Arrangement.spacedBy(10.dp)
                        ) {
                            if (filteredEntries.isEmpty()) {
                                item {
                                    Text(
                                        text = "No matching license notices.",
                                        style = MaterialTheme.typography.bodyMedium,
                                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                                        modifier = Modifier.padding(vertical = 24.dp)
                                    )
                                }
                            } else {
                                items(filteredEntries, key = { it.id }) { entry ->
                                    LicenseEntryCard(
                                        entry = entry,
                                        onClick = { selectedEntry = entry }
                                    )
                                }
                            }
                        }
                    }
                }
            }
        }
    }

    // --- Full License Text Dialog ---

    val activeEntry = selectedEntry
    if (activeEntry != null) {
        val safeUrl = activeEntry.url?.let { UrlSafety.sanitizeHttpsUrl(it) }
        val resolvedText = remember(activeEntry, textsCache) {
            textsCache?.let { OpenSourceLicensesRepository.resolveFullText(activeEntry, it) }
        }
        AlertDialog(
            onDismissRequest = { selectedEntry = null },
            title = {
                Column(verticalArrangement = Arrangement.spacedBy(4.dp)) {
                    Text(
                        text = activeEntry.name,
                        style = MaterialTheme.typography.titleMedium,
                        fontWeight = FontWeight.Bold
                    )
                    val subtitle = listOfNotNull(
                        activeEntry.coordinates?.takeIf { it.isNotBlank() && it != activeEntry.name },
                        activeEntry.version?.takeIf { it.isNotBlank() }?.let { "v$it" }
                    ).joinToString(" • ")
                    if (subtitle.isNotEmpty()) {
                        Text(
                            text = subtitle,
                            style = MaterialTheme.typography.labelMedium,
                            fontFamily = FontFamily.Monospace,
                            color = MaterialTheme.colorScheme.onSurfaceVariant
                        )
                    }
                }
            },
            text = {
                Column(
                    modifier = Modifier.fillMaxWidth(),
                    verticalArrangement = Arrangement.spacedBy(10.dp)
                ) {
                    if (activeEntry.licenses.isNotEmpty()) {
                        FlowRow(
                            horizontalArrangement = Arrangement.spacedBy(6.dp),
                            verticalArrangement = Arrangement.spacedBy(6.dp)
                        ) {
                            activeEntry.licenses.forEach { lic ->
                                LicenseBadge(
                                    label = lic,
                                    isProprietary = activeEntry.category == LicenseCategory.PROPRIETARY_SDK.key
                                )
                            }
                        }
                    }
                    if (safeUrl != null) {
                        OutlinedButton(
                            onClick = { openSafeLink(safeUrl) },
                            contentPadding = PaddingValues(horizontal = 12.dp, vertical = 6.dp)
                        ) {
                            Icon(
                                imageVector = Icons.AutoMirrored.Filled.OpenInNew,
                                contentDescription = null,
                                modifier = Modifier.size(16.dp)
                            )
                            Spacer(modifier = Modifier.width(6.dp))
                            Text("View License URL", style = MaterialTheme.typography.labelMedium)
                        }
                    }
                    Surface(
                        shape = RoundedCornerShape(10.dp),
                        color = MaterialTheme.colorScheme.surfaceVariant.copy(alpha = 0.5f),
                        modifier = Modifier
                            .fillMaxWidth()
                            .heightIn(min = 120.dp, max = 380.dp)
                    ) {
                        if (isLoadingTexts || resolvedText == null) {
                            Box(
                                modifier = Modifier.fillMaxSize(),
                                contentAlignment = Alignment.Center
                            ) {
                                CircularProgressIndicator(modifier = Modifier.size(24.dp), strokeWidth = 2.dp)
                            }
                        } else {
                            Column(
                                modifier = Modifier
                                    .verticalScroll(rememberScrollState())
                                    .padding(12.dp)
                            ) {
                                Text(
                                    text = resolvedText,
                                    style = MaterialTheme.typography.bodySmall,
                                    fontFamily = FontFamily.Monospace
                                )
                            }
                        }
                    }
                }
            },
            dismissButton = {
                if (resolvedText != null) {
                    TextButton(
                        onClick = {
                            val clipboard = context.getSystemService(ClipboardManager::class.java)
                            clipboard?.setPrimaryClip(ClipData.newPlainText(activeEntry.name, resolvedText))
                            scope.launch {
                                snackbarHostState.showSnackbar("License text copied")
                            }
                        }
                    ) {
                        Icon(
                            imageVector = Icons.Filled.ContentCopy,
                            contentDescription = null,
                            modifier = Modifier.size(16.dp)
                        )
                        Spacer(modifier = Modifier.width(6.dp))
                        Text("Copy")
                    }
                }
            },
            confirmButton = {
                TextButton(onClick = { selectedEntry = null }) {
                    Text("Close")
                }
            }
        )
    }
}

// --- List Item & Badge Components ---

/**
 * Summary card for a single [LicenseNoticeEntry]. Proprietary Google SDK entries use a distinct
 * tertiary container tint so non-Apache dependencies stand out from open-source libraries.
 */
@OptIn(ExperimentalLayoutApi::class)
@Composable
private fun LicenseEntryCard(
    entry: LicenseNoticeEntry,
    onClick: () -> Unit
) {
    val isProprietary = entry.category == LicenseCategory.PROPRIETARY_SDK.key
    Card(
        modifier = Modifier
            .fillMaxWidth()
            .clip(RoundedCornerShape(14.dp))
            .clickable(onClick = onClick),
        shape = RoundedCornerShape(14.dp),
        colors = CardDefaults.cardColors(
            containerColor = if (isProprietary) {
                MaterialTheme.colorScheme.tertiaryContainer.copy(alpha = 0.35f)
            } else {
                MaterialTheme.colorScheme.surfaceVariant.copy(alpha = 0.4f)
            }
        )
    ) {
        Column(
            modifier = Modifier
                .fillMaxWidth()
                .padding(14.dp),
            verticalArrangement = Arrangement.spacedBy(6.dp)
        ) {
            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.SpaceBetween,
                verticalAlignment = Alignment.CenterVertically
            ) {
                Text(
                    text = entry.name,
                    style = MaterialTheme.typography.titleSmall,
                    fontWeight = FontWeight.SemiBold,
                    maxLines = 2,
                    overflow = TextOverflow.Ellipsis,
                    modifier = Modifier.weight(1f)
                )
                if (!entry.version.isNullOrBlank()) {
                    Spacer(modifier = Modifier.width(8.dp))
                    Text(
                        text = "v${entry.version}",
                        style = MaterialTheme.typography.labelSmall,
                        fontFamily = FontFamily.Monospace,
                        color = MaterialTheme.colorScheme.onSurfaceVariant
                    )
                }
            }

            if (!entry.coordinates.isNullOrBlank() && entry.coordinates != entry.name) {
                Text(
                    text = entry.coordinates,
                    style = MaterialTheme.typography.bodySmall,
                    fontFamily = FontFamily.Monospace,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis
                )
            }

            if (entry.licenses.isNotEmpty()) {
                FlowRow(
                    horizontalArrangement = Arrangement.spacedBy(6.dp),
                    verticalArrangement = Arrangement.spacedBy(6.dp)
                ) {
                    entry.licenses.forEach { license ->
                        LicenseBadge(label = license, isProprietary = isProprietary)
                    }
                }
            }
        }
    }
}

/** Compact license label pill styled differently for proprietary SDKs vs open-source terms. */
@Composable
private fun LicenseBadge(
    label: String,
    isProprietary: Boolean
) {
    Surface(
        shape = RoundedCornerShape(8.dp),
        color = if (isProprietary) {
            MaterialTheme.colorScheme.tertiaryContainer
        } else {
            MaterialTheme.colorScheme.secondaryContainer
        }
    ) {
        Text(
            text = label,
            style = MaterialTheme.typography.labelSmall,
            color = if (isProprietary) {
                MaterialTheme.colorScheme.onTertiaryContainer
            } else {
                MaterialTheme.colorScheme.onSecondaryContainer
            },
            modifier = Modifier.padding(horizontal = 8.dp, vertical = 3.dp)
        )
    }
}
