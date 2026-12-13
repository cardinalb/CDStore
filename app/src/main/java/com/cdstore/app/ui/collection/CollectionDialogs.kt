// Copyright 2026 Paul Shaw
// SPDX-License-Identifier: Apache-2.0

package com.cdstore.app.ui.collection

import androidx.compose.foundation.clickable
import androidx.compose.foundation.gestures.detectTapGestures
import androidx.compose.foundation.gestures.detectVerticalDragGestures
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.FactCheck
import androidx.compose.material.icons.filled.Casino
import androidx.compose.material.icons.filled.ExpandLess
import androidx.compose.material.icons.filled.ExpandMore
import androidx.compose.material.icons.filled.PlayArrow
import androidx.compose.material.icons.filled.Settings
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Button
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.FilterChip
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.ModalBottomSheet
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.SuggestionChip
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.material3.rememberModalBottomSheetState
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.layout.onSizeChanged
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.role
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.cdstore.app.data.local.CdCondition
import com.cdstore.app.data.local.CdEntity
import com.cdstore.app.data.media.CdMediaStore
import com.cdstore.app.data.media.MediaCategory
import com.cdstore.app.ui.components.AlbumCoverImage
import com.cdstore.app.ui.edit.AddEditCdViewModel
import com.cdstore.app.ui.stats.RandomPickMode

// --- Multi-Select Bulk Action Dialogs ---

/**
 * Dialog for assigning (or clearing) the shelf/location on all currently multi-selected CDs.
 * Submitting a blank field is intentionally allowed so users can clear shelf assignments in bulk.
 */
@OptIn(ExperimentalLayoutApi::class)
@Composable
internal fun BulkLocationDialog(
    selectedCount: Int,
    availableLocations: List<String>,
    onConfirm: (String) -> Unit,
    onDismiss: () -> Unit
) {
    var newLoc by remember { mutableStateOf("") }
    AlertDialog(
        onDismissRequest = onDismiss,
        title = { Text("Move $selectedCount CD(s) to Shelf") },
        text = {
            Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                OutlinedTextField(
                    value = newLoc,
                    onValueChange = { newLoc = it },
                    label = { Text("Shelf / Location") },
                    singleLine = true,
                    modifier = Modifier.fillMaxWidth()
                )
                if (availableLocations.isNotEmpty()) {
                    FlowRow(horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                        availableLocations.take(8).forEach { loc ->
                            SuggestionChip(
                                onClick = { newLoc = loc },
                                label = { Text(loc) }
                            )
                        }
                    }
                }
            }
        },
        confirmButton = {
            Button(onClick = { onConfirm(newLoc) }) { Text("Move") }
        },
        dismissButton = {
            TextButton(onClick = onDismiss) { Text("Cancel") }
        }
    )
}

/**
 * Dialog for appending a single tag to all currently multi-selected CDs.
 * Combines existing library tags with [AddEditCdViewModel.PRESET_TAGS] (case-insensitively deduplicated)
 * into quick-pick suggestion chips.
 */
@OptIn(ExperimentalLayoutApi::class)
@Composable
internal fun BulkTagDialog(
    selectedCount: Int,
    availableTags: List<String>,
    onConfirm: (String) -> Unit,
    onDismiss: () -> Unit
) {
    var newTag by remember { mutableStateOf("") }
    val suggestions = remember(availableTags) {
        (availableTags + AddEditCdViewModel.PRESET_TAGS).distinctBy { it.lowercase() }.take(8)
    }
    AlertDialog(
        onDismissRequest = onDismiss,
        title = { Text("Add Tag to $selectedCount CD(s)") },
        text = {
            Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                OutlinedTextField(
                    value = newTag,
                    onValueChange = { newTag = it },
                    label = { Text("Tag name") },
                    singleLine = true,
                    modifier = Modifier.fillMaxWidth()
                )
                FlowRow(horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                    suggestions.forEach { tag ->
                        SuggestionChip(
                            onClick = { newTag = tag },
                            label = { Text("#$tag") }
                        )
                    }
                }
            }
        },
        confirmButton = {
            Button(
                onClick = { onConfirm(newTag) },
                enabled = newTag.isNotBlank()
            ) { Text("Add Tag") }
        },
        dismissButton = {
            TextButton(onClick = onDismiss) { Text("Cancel") }
        }
    )
}

/**
 * Combined batch dialog for updating either disc condition grade or digital rip status/format
 * across multi-selected CDs. Each section applies immediately via its own callback.
 */
@OptIn(ExperimentalLayoutApi::class)
@Composable
internal fun BulkConditionRipDialog(
    selectedCount: Int,
    onApplyCondition: (CdCondition) -> Unit,
    onMarkRipped: (Boolean, String) -> Unit,
    onDismiss: () -> Unit
) {
    var chosenCond by remember { mutableStateOf<CdCondition?>(null) }
    var chosenRipFormat by remember { mutableStateOf("FLAC") }
    AlertDialog(
        onDismissRequest = onDismiss,
        title = { Text("Update $selectedCount CD(s)") },
        text = {
            Column(verticalArrangement = Arrangement.spacedBy(10.dp)) {
                Text("Set Disc Condition", style = MaterialTheme.typography.labelLarge)
                FlowRow(horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                    CdCondition.entries.filter { it != CdCondition.UNSPECIFIED }.forEach { cond ->
                        FilterChip(
                            selected = chosenCond == cond,
                            onClick = { chosenCond = cond },
                            label = { Text(cond.shortLabel) }
                        )
                    }
                }
                if (chosenCond != null) {
                    Button(
                        onClick = { onApplyCondition(chosenCond!!) },
                        modifier = Modifier.fillMaxWidth()
                    ) {
                        Text("Apply Condition (${chosenCond!!.shortLabel})")
                    }
                }
                HorizontalDivider()
                Text("Digital Rip Status", style = MaterialTheme.typography.labelLarge)
                FlowRow(horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                    listOf("FLAC", "ALAC", "WAV", "MP3 320").forEach { fmt ->
                        FilterChip(
                            selected = chosenRipFormat == fmt,
                            onClick = { chosenRipFormat = fmt },
                            label = { Text(fmt) }
                        )
                    }
                }
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.spacedBy(8.dp)
                ) {
                    Button(
                        onClick = { onMarkRipped(true, chosenRipFormat) },
                        modifier = Modifier.weight(1f)
                    ) { Text("Mark Ripped") }
                    OutlinedButton(
                        onClick = { onMarkRipped(false, "") },
                        modifier = Modifier.weight(1f)
                    ) { Text("Unripped") }
                }
            }
        },
        confirmButton = {
            TextButton(onClick = onDismiss) { Text("Close") }
        }
    )
}

/**
 * Confirmation dialog preceding a multi-select delete. Actual deletion is staged in the repository's
 * undo buffer so the user can restore the deleted CDs from the snackbar.
 */
@Composable
internal fun BulkDeleteConfirmDialog(
    selectedCount: Int,
    onConfirm: () -> Unit,
    onDismiss: () -> Unit
) {
    AlertDialog(
        onDismissRequest = onDismiss,
        title = { Text("Delete $selectedCount CD(s)?") },
        text = { Text("You can undo this action immediately from the snackbar after deleting.") },
        confirmButton = {
            TextButton(
                onClick = onConfirm,
                colors = ButtonDefaults.textButtonColors(contentColor = MaterialTheme.colorScheme.error)
            ) { Text("Delete") }
        },
        dismissButton = {
            TextButton(onClick = onDismiss) { Text("Cancel") }
        }
    )
}

// --- Random CD Picker Dialog ---

/**
 * "Spin a Random CD" dialog allowing the user to pick an owned CD according to a [RandomPickMode]
 * (e.g., Any, Unplayed/Least Played, Not Played 6+ Months, 4★+ Favorites, or On Shelf),
 * re-spin, log a play, or jump straight to its detail screen.
 */
@OptIn(ExperimentalLayoutApi::class)
@Composable
internal fun RandomCdDialog(
    picked: CdEntity?,
    mode: RandomPickMode,
    mediaStore: CdMediaStore,
    onModeSelected: (RandomPickMode) -> Unit,
    onSpinAgain: () -> Unit,
    onMarkPlayed: (Long) -> Unit,
    onOpenCd: (Long) -> Unit,
    onDismiss: () -> Unit
) {
    AlertDialog(
        onDismissRequest = onDismiss,
        title = { Text("Spin a Random CD") },
        text = {
            Column(
                horizontalAlignment = Alignment.CenterHorizontally,
                verticalArrangement = Arrangement.spacedBy(12.dp)
            ) {
                FlowRow(
                    horizontalArrangement = Arrangement.spacedBy(6.dp),
                    verticalArrangement = Arrangement.spacedBy(2.dp)
                ) {
                    RandomPickMode.entries.forEach { option ->
                        FilterChip(
                            selected = mode == option,
                            onClick = { onModeSelected(option) },
                            label = { Text(option.label, style = MaterialTheme.typography.labelSmall) }
                        )
                    }
                }
                if (picked != null) {
                    val cd = picked
                    val localCover = remember(cd.localCoverFileName) {
                        cd.localCoverFileName?.let { mediaStore.resolveDisplayFile(MediaCategory.COVER, it) }
                    }
                    AlbumCoverImage(
                        coverArtUrl = cd.coverArtUrl,
                        localCoverFile = localCover,
                        contentDescription = cd.title,
                        modifier = Modifier.size(148.dp),
                        cornerRadius = 14.dp
                    )
                    Text(
                        text = cd.title,
                        style = MaterialTheme.typography.titleMedium,
                        fontWeight = FontWeight.Bold,
                        textAlign = TextAlign.Center
                    )
                    Text(
                        text = cd.artist,
                        style = MaterialTheme.typography.bodyMedium,
                        color = MaterialTheme.colorScheme.primary,
                        textAlign = TextAlign.Center
                    )
                    val meta = buildList {
                        cd.releaseYear?.let { add(it.toString()) }
                        if (cd.location.isNotBlank()) add("Shelf: ${cd.location}")
                        add("Played ${cd.playCount}×")
                    }.joinToString(" • ")
                    Text(
                        text = meta,
                        style = MaterialTheme.typography.labelSmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                        textAlign = TextAlign.Center
                    )
                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        horizontalArrangement = Arrangement.spacedBy(8.dp)
                    ) {
                        OutlinedButton(
                            onClick = onSpinAgain,
                            modifier = Modifier.weight(1f)
                        ) {
                            Icon(Icons.Filled.Casino, contentDescription = null, modifier = Modifier.size(16.dp))
                            Spacer(modifier = Modifier.width(4.dp))
                            Text("Spin Again")
                        }
                        Button(
                            onClick = { onMarkPlayed(cd.id) },
                            modifier = Modifier.weight(1f)
                        ) {
                            Icon(Icons.Filled.PlayArrow, contentDescription = null, modifier = Modifier.size(16.dp))
                            Spacer(modifier = Modifier.width(4.dp))
                            Text("Played!")
                        }
                    }
                } else {
                    Text(
                        text = "Add some CDs to your collection first!",
                        style = MaterialTheme.typography.bodyMedium,
                        textAlign = TextAlign.Center
                    )
                }
            }
        },
        confirmButton = {
            if (picked != null) {
                TextButton(onClick = { onOpenCd(picked.id) }) {
                    Text("Open Details")
                }
            }
        },
        dismissButton = {
            TextButton(onClick = onDismiss) {
                Text("Close")
            }
        }
    )
}

// --- Filter & Sort Bottom Sheet ---

/**
 * Full-height modal bottom sheet hosting collection sort options, display/quick filter toggles,
 * list grouping modes, minimum star rating, condition grade, tag, shelf location, and genre filters,
 * plus shortcuts to Library Health Audit and Settings.
 */
@OptIn(ExperimentalMaterial3Api::class, ExperimentalLayoutApi::class)
@Composable
internal fun FilterAndSortBottomSheet(
    uiState: CollectionUiState,
    compactList: Boolean,
    onToggleCompactList: (Boolean) -> Unit,
    onDismiss: () -> Unit,
    onSelectSort: (SortOption) -> Unit,
    onSelectGroupMode: (GroupMode) -> Unit,
    onSelectCondition: (CdCondition?) -> Unit,
    onSelectLocation: (String?) -> Unit,
    onSelectGenre: (String?) -> Unit,
    onSelectTag: (String?) -> Unit,
    onToggleLoanedOnly: (Boolean) -> Unit,
    onToggleUnrippedOnly: (Boolean) -> Unit,
    onSelectMinRating: (Int) -> Unit,
    onClearFilters: () -> Unit,
    onOpenLibraryHealth: () -> Unit,
    onOpenSettings: () -> Unit
) {
    val sheetState = rememberModalBottomSheetState(skipPartiallyExpanded = true)
    ModalBottomSheet(
        onDismissRequest = onDismiss,
        sheetState = sheetState
    ) {
        Column(
            modifier = Modifier
                .fillMaxWidth()
                .verticalScroll(rememberScrollState())
                .padding(horizontal = 20.dp, vertical = 8.dp)
        ) {
            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.SpaceBetween,
                verticalAlignment = Alignment.CenterVertically
            ) {
                Text(
                    text = "Sort & Filter",
                    style = MaterialTheme.typography.titleLarge,
                    fontWeight = FontWeight.Bold
                )
                if (uiState.filter.activeFilterCount > 0) {
                    TextButton(onClick = onClearFilters) {
                        Text("Reset")
                    }
                }
            }

            Spacer(modifier = Modifier.height(12.dp))
            Text("Sort By", style = MaterialTheme.typography.titleSmall, fontWeight = FontWeight.SemiBold)
            Spacer(modifier = Modifier.height(8.dp))
            FlowRow(
                horizontalArrangement = Arrangement.spacedBy(8.dp),
                verticalArrangement = Arrangement.spacedBy(4.dp)
            ) {
                SortOption.entries.forEach { option ->
                    FilterChip(
                        selected = uiState.filter.sortOption == option,
                        onClick = { onSelectSort(option) },
                        label = { Text(option.label) }
                    )
                }
            }

            Spacer(modifier = Modifier.height(16.dp))
            HorizontalDivider()
            Spacer(modifier = Modifier.height(16.dp))

            Text("Quick Filters & Display", style = MaterialTheme.typography.titleSmall, fontWeight = FontWeight.SemiBold)
            Spacer(modifier = Modifier.height(8.dp))
            FlowRow(
                horizontalArrangement = Arrangement.spacedBy(8.dp),
                verticalArrangement = Arrangement.spacedBy(4.dp)
            ) {
                FilterChip(
                    selected = uiState.filter.loanedOutOnly,
                    onClick = { onToggleLoanedOnly(!uiState.filter.loanedOutOnly) },
                    label = { Text("Loaned Out Only") }
                )
                FilterChip(
                    selected = uiState.filter.unrippedOnly,
                    onClick = { onToggleUnrippedOnly(!uiState.filter.unrippedOnly) },
                    label = { Text("Unripped Only") }
                )
                FilterChip(
                    selected = compactList,
                    onClick = { onToggleCompactList(!compactList) },
                    label = { Text("Compact List") }
                )
            }

            Spacer(modifier = Modifier.height(16.dp))
            Text("Group List By", style = MaterialTheme.typography.titleSmall, fontWeight = FontWeight.SemiBold)
            Spacer(modifier = Modifier.height(8.dp))
            FlowRow(
                horizontalArrangement = Arrangement.spacedBy(8.dp),
                verticalArrangement = Arrangement.spacedBy(4.dp)
            ) {
                GroupMode.entries.forEach { mode ->
                    FilterChip(
                        selected = uiState.filter.groupMode == mode,
                        onClick = { onSelectGroupMode(mode) },
                        label = { Text(mode.label) }
                    )
                }
            }

            Spacer(modifier = Modifier.height(16.dp))
            Text("Minimum Rating", style = MaterialTheme.typography.titleSmall, fontWeight = FontWeight.SemiBold)
            Spacer(modifier = Modifier.height(8.dp))
            FlowRow(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                listOf(0, 3, 4, 5).forEach { stars ->
                    FilterChip(
                        selected = uiState.filter.minRating == stars,
                        onClick = { onSelectMinRating(stars) },
                        label = { Text(if (stars == 0) "Any" else "$stars★+") }
                    )
                }
            }

            Spacer(modifier = Modifier.height(16.dp))
            Text("Condition", style = MaterialTheme.typography.titleSmall, fontWeight = FontWeight.SemiBold)
            Spacer(modifier = Modifier.height(8.dp))
            FlowRow(
                horizontalArrangement = Arrangement.spacedBy(8.dp),
                verticalArrangement = Arrangement.spacedBy(4.dp)
            ) {
                FilterChip(
                    selected = uiState.filter.selectedCondition == null,
                    onClick = { onSelectCondition(null) },
                    label = { Text("Any") }
                )
                CdCondition.entries
                    .filter { it != CdCondition.UNSPECIFIED }
                    .forEach { condition ->
                        FilterChip(
                            selected = uiState.filter.selectedCondition == condition,
                            onClick = {
                                onSelectCondition(
                                    if (uiState.filter.selectedCondition == condition) null else condition
                                )
                            },
                            label = { Text(condition.shortLabel) }
                        )
                    }
            }

            if (uiState.availableTags.isNotEmpty()) {
                Spacer(modifier = Modifier.height(16.dp))
                Text("Tags", style = MaterialTheme.typography.titleSmall, fontWeight = FontWeight.SemiBold)
                Spacer(modifier = Modifier.height(8.dp))
                FlowRow(
                    horizontalArrangement = Arrangement.spacedBy(8.dp),
                    verticalArrangement = Arrangement.spacedBy(4.dp)
                ) {
                    FilterChip(
                        selected = uiState.filter.selectedTag == null,
                        onClick = { onSelectTag(null) },
                        label = { Text("All") }
                    )
                    uiState.availableTags.forEach { tag ->
                        FilterChip(
                            selected = uiState.filter.selectedTag == tag,
                            onClick = {
                                onSelectTag(if (uiState.filter.selectedTag == tag) null else tag)
                            },
                            label = { Text("#$tag") }
                        )
                    }
                }
            }

            if (uiState.availableLocations.isNotEmpty()) {
                Spacer(modifier = Modifier.height(16.dp))
                Text("Shelf / Location", style = MaterialTheme.typography.titleSmall, fontWeight = FontWeight.SemiBold)
                Spacer(modifier = Modifier.height(8.dp))
                FlowRow(
                    horizontalArrangement = Arrangement.spacedBy(8.dp),
                    verticalArrangement = Arrangement.spacedBy(4.dp)
                ) {
                    FilterChip(
                        selected = uiState.filter.selectedLocation == null,
                        onClick = { onSelectLocation(null) },
                        label = { Text("All") }
                    )
                    uiState.availableLocations.forEach { loc ->
                        FilterChip(
                            selected = uiState.filter.selectedLocation == loc,
                            onClick = {
                                onSelectLocation(if (uiState.filter.selectedLocation == loc) null else loc)
                            },
                            label = { Text(loc) }
                        )
                    }
                }
            }

            if (uiState.availableGenres.isNotEmpty()) {
                Spacer(modifier = Modifier.height(16.dp))
                Text("Genre", style = MaterialTheme.typography.titleSmall, fontWeight = FontWeight.SemiBold)
                Spacer(modifier = Modifier.height(8.dp))
                FlowRow(
                    horizontalArrangement = Arrangement.spacedBy(8.dp),
                    verticalArrangement = Arrangement.spacedBy(4.dp)
                ) {
                    FilterChip(
                        selected = uiState.filter.selectedGenre == null,
                        onClick = { onSelectGenre(null) },
                        label = { Text("All") }
                    )
                    uiState.availableGenres.forEach { genre ->
                        FilterChip(
                            selected = uiState.filter.selectedGenre == genre,
                            onClick = {
                                onSelectGenre(if (uiState.filter.selectedGenre == genre) null else genre)
                            },
                            label = { Text(genre) }
                        )
                    }
                }
            }

            Spacer(modifier = Modifier.height(16.dp))
            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.spacedBy(8.dp)
            ) {
                OutlinedButton(
                    onClick = onOpenLibraryHealth,
                    modifier = Modifier.weight(1f)
                ) {
                    Icon(Icons.AutoMirrored.Filled.FactCheck, contentDescription = null, modifier = Modifier.size(18.dp))
                    Spacer(modifier = Modifier.width(6.dp))
                    Text("Health Audit", maxLines = 1, overflow = TextOverflow.Ellipsis)
                }
                OutlinedButton(
                    onClick = onOpenSettings,
                    modifier = Modifier.weight(1f)
                ) {
                    Icon(Icons.Filled.Settings, contentDescription = null, modifier = Modifier.size(18.dp))
                    Spacer(modifier = Modifier.width(6.dp))
                    Text("Settings", maxLines = 1, overflow = TextOverflow.Ellipsis)
                }
            }

            Spacer(modifier = Modifier.height(12.dp))
            Button(
                onClick = onDismiss,
                modifier = Modifier.fillMaxWidth()
            ) {
                Text("Done")
            }
            Spacer(modifier = Modifier.height(24.dp))
        }
    }
}

// --- Grouped List Header & A-Z Fast Scroller ---

/**
 * Collapsible section header banner rendered above each group in grouped list and grid layouts.
 */
@Composable
internal fun GroupSectionHeader(
    title: String,
    count: Int,
    isCollapsed: Boolean,
    onToggle: () -> Unit
) {
    Surface(
        modifier = Modifier
            .fillMaxWidth()
            .padding(top = 6.dp)
            .semantics {
                role = Role.Button
                contentDescription = "$title, $count CDs, ${if (isCollapsed) "collapsed" else "expanded"}"
            }
            .clickable(onClick = onToggle),
        shape = RoundedCornerShape(10.dp),
        color = MaterialTheme.colorScheme.secondaryContainer.copy(alpha = 0.6f)
    ) {
        Row(
            modifier = Modifier
                .fillMaxWidth()
                .padding(horizontal = 12.dp, vertical = 10.dp),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.SpaceBetween
        ) {
            Text(
                text = "$title ($count)",
                style = MaterialTheme.typography.titleSmall,
                fontWeight = FontWeight.Bold,
                color = MaterialTheme.colorScheme.onSecondaryContainer,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis,
                modifier = Modifier.weight(1f)
            )
            Icon(
                imageVector = if (isCollapsed) Icons.Filled.ExpandMore else Icons.Filled.ExpandLess,
                contentDescription = if (isCollapsed) "Expand section" else "Collapse section",
                tint = MaterialTheme.colorScheme.onSecondaryContainer
            )
        }
    }
}

/**
 * Vertical A–Z / `#` fast-scroll index rail docked to the trailing edge of alphabetically sorted
 * or artist-grouped lists. Supports both single taps and continuous vertical dragging with a
 * floating letter indicator bubble.
 *
 * @param availableLetters Distinct ordered bucket characters present in the current list.
 * @param onSelectLetter Invoked whenever the user taps or drags onto a new bucket character.
 */
@Composable
internal fun AlphabetFastScroller(
    availableLetters: List<Char>,
    onSelectLetter: (Char) -> Unit,
    modifier: Modifier = Modifier
) {
    if (availableLetters.isEmpty()) return
    // Initialize to 1px (updated via onSizeChanged) to avoid division-by-zero before first measure.
    var railHeightPx by remember { mutableStateOf(1) }
    var activeLetter by remember { mutableStateOf<Char?>(null) }

    // Maps vertical touch coordinate along the rail to the corresponding letter bucket;
    // clamping at 0.999f prevents exact bottom-edge touches from overflowing lastIndex.
    fun letterForY(y: Float): Char {
        val fraction = (y / railHeightPx.toFloat()).coerceIn(0f, 0.999f)
        val idx = (fraction * availableLetters.size).toInt().coerceIn(0, availableLetters.lastIndex)
        return availableLetters[idx]
    }

    Row(
        modifier = modifier.semantics {
            contentDescription = "Alphabet quick-jump index from ${availableLetters.first()} to ${availableLetters.last()}"
        },
        verticalAlignment = Alignment.CenterVertically
    ) {
        activeLetter?.let { letter ->
            Surface(
                shape = CircleShape,
                color = MaterialTheme.colorScheme.primary,
                modifier = Modifier
                    .padding(end = 8.dp)
                    .size(44.dp)
            ) {
                Box(contentAlignment = Alignment.Center) {
                    Text(
                        text = letter.toString(),
                        color = MaterialTheme.colorScheme.onPrimary,
                        style = MaterialTheme.typography.titleMedium,
                        fontWeight = FontWeight.Bold
                    )
                }
            }
        }
        Column(
            modifier = Modifier
                .width(32.dp)
                .fillMaxHeight()
                .onSizeChanged { railHeightPx = it.height.coerceAtLeast(1) }
                .pointerInput(availableLetters) {
                    detectTapGestures { offset ->
                        val ch = letterForY(offset.y)
                        onSelectLetter(ch)
                    }
                }
                .pointerInput(availableLetters) {
                    detectVerticalDragGestures(
                        onDragEnd = { activeLetter = null },
                        onDragCancel = { activeLetter = null }
                    ) { change, _ ->
                        change.consume()
                        val ch = letterForY(change.position.y)
                        // Only trigger a scroll jump when crossing into a different letter bucket.
                        if (activeLetter != ch) {
                            activeLetter = ch
                            onSelectLetter(ch)
                        }
                    }
                },
            horizontalAlignment = Alignment.CenterHorizontally,
            verticalArrangement = Arrangement.SpaceEvenly
        ) {
            availableLetters.forEach { ch ->
                Text(
                    text = ch.toString(),
                    fontSize = 11.sp,
                    lineHeight = 12.sp,
                    fontWeight = if (activeLetter == ch) FontWeight.ExtraBold else FontWeight.SemiBold,
                    color = if (activeLetter == ch) MaterialTheme.colorScheme.primary else MaterialTheme.colorScheme.outline,
                    modifier = Modifier.semantics { contentDescription = "Jump to letter $ch" }
                )
            }
        }
    }
}

/**
 * Computes the A–Z fast-scroller bucket for [raw] after stripping leading English articles
 * ("The ", "A ", "An ") so index buckets match [CollectionFilterEngine] alphabetical sorting.
 * Non-ASCII-letter prefixes (digits, punctuation, blank strings) group under `'#'`.
 */
internal fun indexLetterFor(raw: String): Char {
    val key = CollectionFilterEngine.sortKeyIgnoringArticles(raw)
    val first = key.firstOrNull()?.uppercaseChar() ?: return '#'
    return if (first in 'A'..'Z') first else '#'
}
