// Copyright 2026 Paul Shaw
// SPDX-License-Identifier: Apache-2.0

package com.cdstore.app.ui.health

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
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.LazyRow
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.ArrowBack
import androidx.compose.material.icons.automirrored.filled.MergeType
import androidx.compose.material.icons.filled.AutoFixHigh
import androidx.compose.material.icons.filled.CheckCircle
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Button
import androidx.compose.material3.Card
import androidx.compose.material3.CardDefaults
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.FilterChip
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.RadioButton
import androidx.compose.material3.Scaffold
import androidx.compose.material3.SuggestionChip
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.material3.TopAppBar
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.cdstore.app.R
import com.cdstore.app.data.backup.BatchEnrichmentWorker
import com.cdstore.app.data.local.CdSummary
import com.cdstore.app.data.media.CdMediaStore
import com.cdstore.app.data.media.MediaCategory
import com.cdstore.app.ui.components.AlbumCoverImage

/** Filter tabs partitioning the findings in [LibraryHealthReport]. */
private enum class HealthCategory(val label: String) {
    DUPLICATES("Duplicates"),
    MISSING_COVERS("No Cover"),
    MISSING_TRACKS("No Tracks"),
    MISSING_PRICES("No Price"),
    MISSING_SHELF("No Shelf"),
    OVERDUE_LOANS("Overdue Loans"),
    UNRIPPED("Unripped")
}

/**
 * Library Health & Catalog Audit screen displaying actionable collection hygiene findings
 * produced by [LibraryHealthEngine]: duplicate album clusters, missing covers/tracklists/prices/shelves,
 * overdue loans, and unripped CDs.
 *
 * Offers foreground or WorkManager-backed metadata auto-fill, duplicate merging, one-tap
 * loan returns, and bulk shelf assignment.
 */
@OptIn(ExperimentalMaterial3Api::class, ExperimentalLayoutApi::class)
@Composable
fun LibraryHealthScreen(
    viewModel: LibraryHealthViewModel,
    mediaStore: CdMediaStore,
    onNavigateBack: () -> Unit,
    onOpenCdDetail: (Long) -> Unit
) {
    val report by viewModel.report.collectAsStateWithLifecycle()
    val existingLocations by viewModel.existingLocations.collectAsStateWithLifecycle()
    val isEnriching by viewModel.isEnriching.collectAsStateWithLifecycle()
    val statusMessage by viewModel.statusMessage.collectAsStateWithLifecycle()
    val context = LocalContext.current

    var selectedCategory by rememberSaveable { mutableStateOf(HealthCategory.DUPLICATES) }
    var mergingGroup by remember { mutableStateOf<DuplicateAlbumGroup?>(null) }
    var showBulkShelfDialog by remember { mutableStateOf(false) }

    Scaffold(
        topBar = {
            TopAppBar(
                title = { Text(stringResource(R.string.title_health)) },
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
            // Cap content width on tablets/foldables so cards stay comfortably readable
            LazyColumn(
                modifier = Modifier
                    .widthIn(max = 760.dp)
                    .fillMaxWidth(),
                contentPadding = PaddingValues(16.dp),
                verticalArrangement = Arrangement.spacedBy(12.dp)
            ) {
            // --- Summary & Metadata Enrichment Card ---
            item {
                Card(
                    modifier = Modifier.fillMaxWidth(),
                    shape = RoundedCornerShape(16.dp),
                    colors = CardDefaults.cardColors(
                        containerColor = MaterialTheme.colorScheme.primaryContainer.copy(alpha = 0.45f)
                    )
                ) {
                    Column(modifier = Modifier.padding(16.dp)) {
                        Text(
                            text = if (report.totalIssuesCount == 0) {
                                "Your library looks spotless!"
                            } else {
                                "${report.totalIssuesCount} catalog item(s) could be improved"
                            },
                            style = MaterialTheme.typography.titleMedium,
                            fontWeight = FontWeight.Bold
                        )
                        Spacer(modifier = Modifier.height(4.dp))
                        Text(
                            text = "${report.ownedCount} owned CDs audited • ${report.unrippedCds.size} unripped",
                            style = MaterialTheme.typography.bodySmall,
                            color = MaterialTheme.colorScheme.onSurfaceVariant
                        )
                        if (report.missingCovers.isNotEmpty() || report.missingTracklists.isNotEmpty()) {
                            Spacer(modifier = Modifier.height(10.dp))
                            Row(
                                modifier = Modifier.fillMaxWidth(),
                                horizontalArrangement = Arrangement.spacedBy(8.dp)
                            ) {
                                Button(
                                    onClick = viewModel::autoFillMissingMetadata,
                                    enabled = !isEnriching,
                                    modifier = Modifier.weight(1f)
                                ) {
                                    Icon(Icons.Filled.AutoFixHigh, contentDescription = null, modifier = Modifier.size(18.dp))
                                    Spacer(modifier = Modifier.width(6.dp))
                                    Text("Auto-Fill Now")
                                }
                                // WorkManager path continues safely even if the user navigates away or backgrounds the app
                                OutlinedButton(
                                    onClick = {
                                        BatchEnrichmentWorker.enqueue(
                                            context = context,
                                            refreshMetadata = true,
                                            refreshValues = false
                                        )
                                        viewModel.showStatus("Scheduled background cover & tracklist fill via WorkManager.")
                                    },
                                    enabled = !isEnriching,
                                    modifier = Modifier.weight(1f)
                                ) {
                                    Text("Background")
                                }
                            }
                        }
                        if (isEnriching) {
                            Spacer(modifier = Modifier.height(8.dp))
                            LinearProgressIndicator(modifier = Modifier.fillMaxWidth())
                            Row(
                                modifier = Modifier.fillMaxWidth(),
                                horizontalArrangement = Arrangement.End
                            ) {
                                TextButton(onClick = viewModel::cancelAutoFill) {
                                    Text("Cancel")
                                }
                            }
                        }
                        if (!statusMessage.isNullOrBlank()) {
                            Spacer(modifier = Modifier.height(6.dp))
                            Row(
                                modifier = Modifier.fillMaxWidth(),
                                horizontalArrangement = Arrangement.SpaceBetween,
                                verticalAlignment = Alignment.CenterVertically
                            ) {
                                Text(
                                    text = statusMessage.orEmpty(),
                                    style = MaterialTheme.typography.labelMedium,
                                    modifier = Modifier.weight(1f)
                                )
                                if (!isEnriching) {
                                    TextButton(onClick = viewModel::clearStatus) { Text("OK") }
                                }
                            }
                        }
                    }
                }
            }

            // --- Category Filter Strip ---
            item {
                LazyRow(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    items(HealthCategory.entries) { cat ->
                        val count = when (cat) {
                            HealthCategory.DUPLICATES -> report.duplicateGroups.size
                            HealthCategory.MISSING_COVERS -> report.missingCovers.size
                            HealthCategory.MISSING_TRACKS -> report.missingTracklists.size
                            HealthCategory.MISSING_PRICES -> report.missingPrices.size
                            HealthCategory.MISSING_SHELF -> report.missingLocations.size
                            HealthCategory.OVERDUE_LOANS -> report.overdueLoans.size
                            HealthCategory.UNRIPPED -> report.unrippedCds.size
                        }
                        FilterChip(
                            selected = selectedCategory == cat,
                            onClick = { selectedCategory = cat },
                            label = { Text("${cat.label} ($count)") }
                        )
                    }
                }
            }

            // --- Duplicate Groups & Issue Lists ---
            if (selectedCategory == HealthCategory.DUPLICATES) {
                if (report.duplicateGroups.isEmpty()) {
                    item { HealthyEmptyMessage("No duplicate albums detected across your collection.") }
                } else {
                    items(report.duplicateGroups, key = { it.label + it.copies.first().cd.id }) { group ->
                        Card(
                            modifier = Modifier.fillMaxWidth(),
                            shape = RoundedCornerShape(14.dp),
                            colors = CardDefaults.cardColors(
                                containerColor = MaterialTheme.colorScheme.tertiaryContainer.copy(alpha = 0.45f)
                            )
                        ) {
                            Column(
                                modifier = Modifier.padding(14.dp),
                                verticalArrangement = Arrangement.spacedBy(8.dp)
                            ) {
                                Row(
                                    modifier = Modifier.fillMaxWidth(),
                                    horizontalArrangement = Arrangement.SpaceBetween,
                                    verticalAlignment = Alignment.CenterVertically
                                ) {
                                    Column(modifier = Modifier.weight(1f)) {
                                        Text(
                                            text = group.label,
                                            style = MaterialTheme.typography.titleSmall,
                                            fontWeight = FontWeight.Bold
                                        )
                                        Text(
                                            text = "${group.copies.size} copies • ${group.reason}",
                                            style = MaterialTheme.typography.labelSmall,
                                            color = MaterialTheme.colorScheme.onSurfaceVariant
                                        )
                                    }
                                    OutlinedButton(onClick = { mergingGroup = group }) {
                                        Icon(
                                            Icons.AutoMirrored.Filled.MergeType,
                                            contentDescription = null,
                                            modifier = Modifier.size(16.dp)
                                        )
                                        Spacer(modifier = Modifier.width(4.dp))
                                        Text("Merge")
                                    }
                                }
                                group.copies.forEach { copy ->
                                    HealthCdRow(
                                        summary = copy,
                                        mediaStore = mediaStore,
                                        detailNote = buildList {
                                            copy.cd.releaseYear?.let { add(it.toString()) }
                                            if (copy.cd.location.isNotBlank()) add(copy.cd.location)
                                            if (copy.cd.barcode.isNotBlank()) add(copy.cd.barcode)
                                        }.joinToString(" • "),
                                        onClick = { onOpenCdDetail(copy.cd.id) }
                                    )
                                }
                            }
                        }
                    }
                }
            } else {
                val list = when (selectedCategory) {
                    HealthCategory.MISSING_COVERS -> report.missingCovers
                    HealthCategory.MISSING_TRACKS -> report.missingTracklists
                    HealthCategory.MISSING_PRICES -> report.missingPrices
                    HealthCategory.MISSING_SHELF -> report.missingLocations
                    HealthCategory.OVERDUE_LOANS -> report.overdueLoans
                    HealthCategory.UNRIPPED -> report.unrippedCds
                    HealthCategory.DUPLICATES -> emptyList()
                }
                if (list.isEmpty()) {
                    item { HealthyEmptyMessage("All owned CDs look good for \"${selectedCategory.label}\"!") }
                } else {
                    if (selectedCategory == HealthCategory.MISSING_SHELF) {
                        item {
                            OutlinedButton(
                                onClick = { showBulkShelfDialog = true },
                                modifier = Modifier.fillMaxWidth()
                            ) {
                                Text("Assign Shelf to All ${list.size} CDs")
                            }
                        }
                    }
                    items(list, key = { it.cd.id }) { summary ->
                        val note = when (selectedCategory) {
                            HealthCategory.OVERDUE_LOANS -> "Loaned to ${summary.cd.loanedTo} (${summary.cd.loanedDate.orEmpty()})"
                            HealthCategory.UNRIPPED -> "Not ripped to digital yet"
                            else -> summary.cd.artist
                        }
                        Card(
                            modifier = Modifier.fillMaxWidth(),
                            shape = RoundedCornerShape(12.dp),
                            colors = CardDefaults.cardColors(
                                containerColor = MaterialTheme.colorScheme.surfaceVariant.copy(alpha = 0.42f)
                            )
                        ) {
                            Row(
                                modifier = Modifier
                                    .fillMaxWidth()
                                    .padding(10.dp),
                                verticalAlignment = Alignment.CenterVertically
                            ) {
                                HealthCdRow(
                                    summary = summary,
                                    mediaStore = mediaStore,
                                    detailNote = note,
                                    modifier = Modifier.weight(1f),
                                    onClick = { onOpenCdDetail(summary.cd.id) }
                                )
                                if (selectedCategory == HealthCategory.OVERDUE_LOANS) {
                                    TextButton(onClick = { viewModel.markLoanReturned(summary.cd.id) }) {
                                        Text("Returned")
                                    }
                                }
                            }
                        }
                    }
                }
            }
        }
        }
    }

    // --- Merge & Bulk Shelf Dialogs ---

    mergingGroup?.let { group ->
        MergeDuplicatesDialog(
            group = group,
            onDismiss = { mergingGroup = null },
            onConfirmMerge = { primaryId ->
                val dupIds = group.copies.map { it.cd.id }.filter { it != primaryId }
                viewModel.mergeDuplicateGroup(primaryId, dupIds)
                mergingGroup = null
            }
        )
    }

    if (showBulkShelfDialog) {
        var shelfInput by remember { mutableStateOf("") }
        AlertDialog(
            onDismissRequest = { showBulkShelfDialog = false },
            title = { Text("Assign Shelf to ${report.missingLocations.size} CDs") },
            text = {
                Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                    OutlinedTextField(
                        value = shelfInput,
                        onValueChange = { shelfInput = it },
                        label = { Text("Shelf / Location") },
                        singleLine = true,
                        modifier = Modifier.fillMaxWidth()
                    )
                    if (existingLocations.isNotEmpty()) {
                        FlowRow(horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                            existingLocations.take(6).forEach { loc ->
                                SuggestionChip(
                                    onClick = { shelfInput = loc },
                                    label = { Text(loc) }
                                )
                            }
                        }
                    }
                }
            },
            confirmButton = {
                Button(
                    onClick = {
                        viewModel.assignShelfToMissing(
                            report.missingLocations.map { it.cd.id },
                            shelfInput
                        )
                        showBulkShelfDialog = false
                    },
                    enabled = shelfInput.isNotBlank()
                ) {
                    Text("Assign")
                }
            },
            dismissButton = {
                TextButton(onClick = { showBulkShelfDialog = false }) {
                    Text("Cancel")
                }
            }
        )
    }
}

/**
 * Confirmation dialog for consolidating a [DuplicateAlbumGroup] into a single primary CD.
 *
 * Pre-selects the richest copy by weighting track count, cached local cover, purchase price,
 * shelf location, rating, and play count so users rarely need to hunt for the best target.
 */
@Composable
private fun MergeDuplicatesDialog(
    group: DuplicateAlbumGroup,
    onDismiss: () -> Unit,
    onConfirmMerge: (Long) -> Unit
) {
    // Default to the copy with the richest metadata, local cover art, and play history
    val defaultPrimary = remember(group) {
        group.copies.maxByOrNull { summary ->
            var score = summary.trackCount * 2
            if (!summary.cd.localCoverFileName.isNullOrBlank()) score += 5
            if (summary.cd.purchasePrice != null) score += 3
            if (summary.cd.location.isNotBlank()) score += 2
            if (summary.cd.rating > 0) score += 2
            score + summary.cd.playCount
        }?.cd?.id ?: group.copies.first().cd.id
    }
    var selectedPrimaryId by remember(group) { mutableStateOf(defaultPrimary) }

    AlertDialog(
        onDismissRequest = onDismiss,
        title = { Text("Merge Duplicate Copies") },
        text = {
            Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                Text(
                    text = "Choose which copy to keep as primary. Play counts, play history, tags, notes, photos, and any missing metadata from the other copy(s) will be combined into it.",
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant
                )
                group.copies.forEach { copy ->
                    val cd = copy.cd
                    val subtitle = buildList {
                        cd.releaseYear?.let { add(it.toString()) }
                        if (cd.location.isNotBlank()) add(cd.location)
                        if (copy.trackCount > 0) add("${copy.trackCount} tracks")
                        if (cd.playCount > 0) add("${cd.playCount} plays")
                    }.joinToString(" • ").ifBlank { "Barcode: ${cd.barcode.ifBlank { "none" }}" }

                    Row(
                        modifier = Modifier
                            .fillMaxWidth()
                            .clickable { selectedPrimaryId = cd.id }
                            .padding(vertical = 4.dp),
                        verticalAlignment = Alignment.CenterVertically
                    ) {
                        RadioButton(
                            selected = selectedPrimaryId == cd.id,
                            onClick = { selectedPrimaryId = cd.id }
                        )
                        Spacer(modifier = Modifier.width(6.dp))
                        Column(modifier = Modifier.weight(1f)) {
                            Text(
                                text = cd.title,
                                style = MaterialTheme.typography.bodyMedium,
                                fontWeight = FontWeight.SemiBold,
                                maxLines = 1,
                                overflow = TextOverflow.Ellipsis
                            )
                            Text(
                                text = subtitle,
                                style = MaterialTheme.typography.labelSmall,
                                color = MaterialTheme.colorScheme.onSurfaceVariant
                            )
                        }
                    }
                }
            }
        },
        confirmButton = {
            Button(onClick = { onConfirmMerge(selectedPrimaryId) }) {
                Text("Merge into Selected")
            }
        },
        dismissButton = {
            TextButton(onClick = onDismiss) { Text("Cancel") }
        }
    )
}

// --- Reusable Row & Empty-State Components ---

/** Compact clickable CD row used across duplicate groups and single-issue audit lists. */
@Composable
private fun HealthCdRow(
    summary: CdSummary,
    mediaStore: CdMediaStore,
    detailNote: String,
    modifier: Modifier = Modifier,
    onClick: () -> Unit
) {
    val cd = summary.cd
    val localCover = remember(cd.localCoverFileName) {
        cd.localCoverFileName?.let { mediaStore.resolveDisplayFile(MediaCategory.COVER, it) }
    }
    Row(
        modifier = modifier
            .fillMaxWidth()
            .clickable(onClick = onClick),
        verticalAlignment = Alignment.CenterVertically
    ) {
        AlbumCoverImage(
            coverArtUrl = cd.coverArtUrl,
            localCoverFile = localCover,
            contentDescription = cd.title,
            modifier = Modifier.size(44.dp),
            cornerRadius = 8.dp
        )
        Spacer(modifier = Modifier.width(10.dp))
        Column(modifier = Modifier.weight(1f)) {
            Text(
                text = cd.title,
                style = MaterialTheme.typography.bodyMedium,
                fontWeight = FontWeight.SemiBold,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis
            )
            Text(
                text = detailNote.ifBlank { cd.artist },
                style = MaterialTheme.typography.labelSmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis
            )
        }
    }
}

/** Positive empty-state banner shown when a health category has zero findings. */
@Composable
private fun HealthyEmptyMessage(text: String) {
    Card(
        modifier = Modifier.fillMaxWidth(),
        shape = RoundedCornerShape(14.dp),
        colors = CardDefaults.cardColors(
            containerColor = MaterialTheme.colorScheme.secondaryContainer.copy(alpha = 0.35f)
        )
    ) {
        Row(
            modifier = Modifier.padding(16.dp),
            verticalAlignment = Alignment.CenterVertically
        ) {
            Icon(
                imageVector = Icons.Filled.CheckCircle,
                contentDescription = null,
                tint = MaterialTheme.colorScheme.secondary
            )
            Spacer(modifier = Modifier.width(10.dp))
            Text(text = text, style = MaterialTheme.typography.bodyMedium)
        }
    }
}
