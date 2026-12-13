// Copyright 2026 Paul Shaw
// SPDX-License-Identifier: Apache-2.0

package com.cdstore.app.ui.collection

import androidx.activity.compose.BackHandler
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.ExperimentalFoundationApi
import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.combinedClickable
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
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.LazyRow
import androidx.compose.foundation.lazy.grid.GridCells
import androidx.compose.foundation.lazy.grid.GridItemSpan
import androidx.compose.foundation.lazy.grid.LazyVerticalGrid
import androidx.compose.foundation.lazy.grid.items
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.DriveFileMove
import androidx.compose.material.icons.automirrored.filled.Label
import androidx.compose.material.icons.automirrored.filled.ViewList
import androidx.compose.material.icons.filled.Add
import androidx.compose.material.icons.filled.Album
import androidx.compose.material.icons.filled.BarChart
import androidx.compose.material.icons.filled.Casino
import androidx.compose.material.icons.filled.CheckCircle
import androidx.compose.material.icons.filled.Close
import androidx.compose.material.icons.filled.Delete
import androidx.compose.material.icons.filled.FilterList
import androidx.compose.material.icons.filled.GridView
import androidx.compose.material.icons.filled.HealthAndSafety
import androidx.compose.material.icons.filled.ImportExport
import androidx.compose.material.icons.filled.Info
import androidx.compose.material.icons.filled.LocationOn
import androidx.compose.material.icons.filled.MoreVert
import androidx.compose.material.icons.filled.PersonOutline
import androidx.compose.material.icons.filled.QrCodeScanner
import androidx.compose.material.icons.filled.Search
import androidx.compose.material.icons.filled.SelectAll
import androidx.compose.material.icons.filled.Settings
import androidx.compose.material.icons.filled.SwapHoriz
import androidx.compose.material.icons.filled.TravelExplore
import androidx.compose.material3.Badge
import androidx.compose.material3.BadgedBox
import androidx.compose.material3.Button
import androidx.compose.material3.Card
import androidx.compose.material3.CardDefaults
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.DropdownMenu
import androidx.compose.material3.DropdownMenuItem
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.ExtendedFloatingActionButton
import androidx.compose.material3.FilterChip
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.InputChip
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.PrimaryTabRow
import androidx.compose.material3.Scaffold
import androidx.compose.material3.SmallFloatingActionButton
import androidx.compose.material3.SnackbarDuration
import androidx.compose.material3.SnackbarHost
import androidx.compose.material3.SnackbarHostState
import androidx.compose.material3.SnackbarResult
import androidx.compose.material3.Surface
import androidx.compose.material3.Tab
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.material3.TopAppBar
import androidx.compose.material3.TopAppBarDefaults
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.saveable.listSaver
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.cdstore.app.R
import com.cdstore.app.data.local.CdSummary
import com.cdstore.app.data.media.CdMediaStore
import com.cdstore.app.data.media.MediaCategory
import com.cdstore.app.ui.components.AlbumCoverImage
import com.cdstore.app.ui.components.ConditionBadge
import com.cdstore.app.ui.components.StarRatingBar
import com.cdstore.app.ui.theme.LocalAppCurrency
import com.cdstore.app.util.AppInfo
import com.cdstore.app.util.PriceUtils
import kotlinx.coroutines.launch

/**
 * Primary home screen displaying the user's owned CD collection and wishlist.
 *
 * Features live debounced search (including FTS4 track-title matching), quick filter & grouping chips,
 * standard/compact list and adaptive grid layouts, collapsible group headers, an A–Z fast scroller,
 * contextual multi-select batch actions, an undo-delete snackbar, and the "Spin a Random CD" picker.
 *
 * @param triggerRandomPicker One-shot external trigger (e.g. from an app shortcut) to spin a random CD
 * once initial library loading finishes; acknowledged via [onRandomPickerHandled].
 */
@OptIn(ExperimentalMaterial3Api::class, ExperimentalFoundationApi::class, ExperimentalLayoutApi::class)
@Composable
fun CollectionScreen(
    viewModel: CollectionViewModel,
    mediaStore: CdMediaStore,
    compactList: Boolean = false,
    onToggleCompactList: (Boolean) -> Unit = {},
    triggerRandomPicker: Boolean = false,
    onRandomPickerHandled: () -> Unit = {},
    onOpenScanner: (Boolean) -> Unit,
    onOpenCatalogSearch: (Boolean) -> Unit,
    onAddManual: (Boolean) -> Unit,
    onOpenCdDetail: (Long) -> Unit,
    onOpenStats: () -> Unit,
    onOpenLibraryHealth: () -> Unit = {},
    onOpenBackup: () -> Unit,
    onOpenSettings: () -> Unit = {},
    onOpenAbout: () -> Unit = {}
) {
    val uiState by viewModel.uiState.collectAsStateWithLifecycle()
    val searchQuery by viewModel.searchQuery.collectAsStateWithLifecycle()
    val isGridView by viewModel.isGridView.collectAsStateWithLifecycle()
    val randomPick by viewModel.randomPick.collectAsStateWithLifecycle()
    val randomMode by viewModel.randomMode.collectAsStateWithLifecycle()
    val selectedIds by viewModel.selectedIds.collectAsStateWithLifecycle()
    val pendingUndoDelete by viewModel.pendingUndoDelete.collectAsStateWithLifecycle()
    val isSelectionMode = selectedIds.isNotEmpty()

    var showSearchBar by rememberSaveable { mutableStateOf(false) }
    var showOverflowMenu by remember { mutableStateOf(false) }
    var showFilterSheet by remember { mutableStateOf(false) }
    var showRandomDialog by remember { mutableStateOf(false) }
    var showBulkLocationDialog by remember { mutableStateOf(false) }
    var showBulkTagDialog by remember { mutableStateOf(false) }
    var showBulkConditionRipDialog by remember { mutableStateOf(false) }
    var showBulkDeleteDialog by remember { mutableStateOf(false) }
    // Saved as List<String> via listSaver because Set<String> is not natively Bundle-saveable.
    var collapsedGroupKeys by rememberSaveable(
        stateSaver = listSaver(
            save = { it.toList() },
            restore = { it.toSet() }
        )
    ) { mutableStateOf(emptySet<String>()) }

    val listState = rememberLazyListState()
    val snackbarHostState = remember { SnackbarHostState() }
    val scope = rememberCoroutineScope()
    val undoLabel = stringResource(R.string.action_undo)

    // Stable item callbacks prevent all visible rows/tiles from recomposing when entering or
    // exiting multi-select mode, reading the latest selection flag on click instead of capturing it.
    val currentSelectionMode by rememberUpdatedState(isSelectionMode)
    val currentOnOpenCdDetail by rememberUpdatedState(onOpenCdDetail)
    val onCdItemClick: (Long) -> Unit = remember(viewModel) {
        { cdId ->
            if (currentSelectionMode) {
                viewModel.toggleSelection(cdId)
            } else {
                currentOnOpenCdDetail(cdId)
            }
        }
    }
    val onCdItemLongClick: (Long) -> Unit = remember(viewModel) {
        { cdId -> viewModel.toggleSelection(cdId) }
    }

    // --- Screen Effects & Back Handling ---

    // Intercept system back press to exit multi-select first, then dismiss/clear search before exiting.
    BackHandler(enabled = isSelectionMode || showSearchBar || searchQuery.isNotEmpty()) {
        when {
            isSelectionMode -> viewModel.clearSelection()
            else -> {
                showSearchBar = false
                viewModel.updateQuery("")
            }
        }
    }

    // Present an undo snackbar whenever a single or bulk delete is staged in the repository.
    // Dismissing without tapping Undo commits cleanup of any orphaned local media files.
    LaunchedEffect(pendingUndoDelete) {
        val snapshot = pendingUndoDelete ?: return@LaunchedEffect
        val result = snackbarHostState.showSnackbar(
            message = snapshot.displaySummary,
            actionLabel = undoLabel,
            withDismissAction = true,
            duration = SnackbarDuration.Long
        )
        if (result == SnackbarResult.ActionPerformed) {
            viewModel.undoDelete()
        } else {
            viewModel.dismissUndoDelete()
        }
    }

    // Defer external random-picker triggers until Room finishes initial emission so ownedCount is accurate.
    LaunchedEffect(triggerRandomPicker, uiState.isLoading) {
        if (triggerRandomPicker && !uiState.isLoading) {
            onRandomPickerHandled()
            if (uiState.ownedCount > 0) {
                viewModel.spinRandomCd()
                showRandomDialog = true
            }
        }
    }

    Scaffold(
        snackbarHost = { SnackbarHost(snackbarHostState) },
        topBar = {
            // --- Top App Bar (Contextual Multi-Select vs. Standard) ---
            if (isSelectionMode) {
                TopAppBar(
                    title = { Text("${selectedIds.size} selected", fontWeight = FontWeight.Bold) },
                    navigationIcon = {
                        IconButton(onClick = viewModel::clearSelection) {
                            Icon(Icons.Filled.Close, contentDescription = "Cancel selection")
                        }
                    },
                    colors = TopAppBarDefaults.topAppBarColors(
                        containerColor = MaterialTheme.colorScheme.secondaryContainer
                    ),
                    actions = {
                        IconButton(onClick = viewModel::selectAllVisible) {
                            Icon(Icons.Filled.SelectAll, contentDescription = "Select all")
                        }
                        IconButton(onClick = {
                            viewModel.bulkSetWishlist(!uiState.filter.showWishlist)
                        }) {
                            Icon(
                                imageVector = Icons.Filled.SwapHoriz,
                                contentDescription = if (uiState.filter.showWishlist) {
                                    "Move selected to collection"
                                } else {
                                    "Move selected to wishlist"
                                }
                            )
                        }
                        IconButton(onClick = { showBulkLocationDialog = true }) {
                            Icon(Icons.AutoMirrored.Filled.DriveFileMove, contentDescription = "Move shelf")
                        }
                        IconButton(onClick = { showBulkTagDialog = true }) {
                            Icon(Icons.AutoMirrored.Filled.Label, contentDescription = "Add tag")
                        }
                        IconButton(onClick = { showBulkConditionRipDialog = true }) {
                            Icon(Icons.Filled.Album, contentDescription = "Set grade or ripped status")
                        }
                        IconButton(onClick = { showBulkDeleteDialog = true }) {
                            Icon(Icons.Filled.Delete, contentDescription = "Delete selected")
                        }
                    }
                )
            } else {
                TopAppBar(
                    title = {
                        Row(
                            verticalAlignment = Alignment.CenterVertically,
                            horizontalArrangement = Arrangement.spacedBy(10.dp),
                            modifier = Modifier
                                .clip(RoundedCornerShape(10.dp))
                                .clickable(onClickLabel = "About CDStore", onClick = onOpenAbout)
                                .padding(horizontal = 4.dp, vertical = 2.dp)
                        ) {
                            Image(
                                painter = painterResource(id = R.drawable.ic_cdstore_logo),
                                contentDescription = "CDStore logo",
                                modifier = Modifier
                                    .size(30.dp)
                                    .clip(RoundedCornerShape(8.dp))
                            )
                            Column {
                                Text(
                                    text = "CDStore",
                                    style = MaterialTheme.typography.titleMedium,
                                    fontWeight = FontWeight.Bold,
                                    maxLines = 1
                                )
                                Text(
                                    text = AppInfo.shortVersionLabel(),
                                    style = MaterialTheme.typography.labelSmall,
                                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                                    maxLines = 1
                                )
                            }
                        }
                    },
                    colors = TopAppBarDefaults.topAppBarColors(
                        containerColor = MaterialTheme.colorScheme.surface
                    ),
                    actions = {
                        IconButton(onClick = {
                            showSearchBar = !showSearchBar
                            if (!showSearchBar) viewModel.updateQuery("")
                        }) {
                            Icon(
                                imageVector = if (showSearchBar) Icons.Filled.Close else Icons.Filled.Search,
                                contentDescription = stringResource(R.string.cd_search_collection)
                            )
                        }
                        if (uiState.ownedCount > 0) {
                            IconButton(onClick = {
                                viewModel.spinRandomCd()
                                showRandomDialog = true
                            }) {
                                Icon(
                                    imageVector = Icons.Filled.Casino,
                                    contentDescription = stringResource(R.string.cd_random_pick)
                                )
                            }
                        }
                        IconButton(onClick = onOpenStats) {
                            Icon(
                                imageVector = Icons.Filled.BarChart,
                                contentDescription = stringResource(R.string.cd_collection_stats)
                            )
                        }
                        IconButton(onClick = { showFilterSheet = true }) {
                            BadgedBox(
                                badge = {
                                    if (uiState.filter.activeFilterCount > 0) {
                                        Badge { Text(uiState.filter.activeFilterCount.toString()) }
                                    }
                                }
                            ) {
                                Icon(
                                    imageVector = Icons.Filled.FilterList,
                                    contentDescription = stringResource(R.string.cd_sort_filter)
                                )
                            }
                        }
                        Box {
                            IconButton(onClick = { showOverflowMenu = true }) {
                                Icon(
                                    imageVector = Icons.Filled.MoreVert,
                                    contentDescription = "More options"
                                )
                            }
                            DropdownMenu(
                                expanded = showOverflowMenu,
                                onDismissRequest = { showOverflowMenu = false }
                            ) {
                                DropdownMenuItem(
                                    text = { Text(stringResource(R.string.title_backup)) },
                                    leadingIcon = { Icon(Icons.Filled.ImportExport, contentDescription = null) },
                                    onClick = {
                                        showOverflowMenu = false
                                        onOpenBackup()
                                    }
                                )
                                DropdownMenuItem(
                                    text = { Text(stringResource(R.string.title_health)) },
                                    leadingIcon = { Icon(Icons.Filled.HealthAndSafety, contentDescription = null) },
                                    onClick = {
                                        showOverflowMenu = false
                                        onOpenLibraryHealth()
                                    }
                                )
                                DropdownMenuItem(
                                    text = { Text(stringResource(R.string.title_settings)) },
                                    leadingIcon = { Icon(Icons.Filled.Settings, contentDescription = null) },
                                    onClick = {
                                        showOverflowMenu = false
                                        onOpenSettings()
                                    }
                                )
                                DropdownMenuItem(
                                    text = { Text(stringResource(R.string.title_about)) },
                                    leadingIcon = { Icon(Icons.Filled.Info, contentDescription = null) },
                                    onClick = {
                                        showOverflowMenu = false
                                        onOpenAbout()
                                    }
                                )
                            }
                        }
                    }
                )
            }
        },
        floatingActionButton = {
            // --- Floating Action Buttons (Scan, Catalog Search, Manual Add) ---
            // Hide add FABs during multi-select so batch actions remain the primary focus.
            if (!isSelectionMode) {
                Column(
                    horizontalAlignment = Alignment.End,
                    verticalArrangement = Arrangement.spacedBy(12.dp)
                ) {
                    Row(
                        horizontalArrangement = Arrangement.spacedBy(8.dp),
                        verticalAlignment = Alignment.CenterVertically
                    ) {
                        SmallFloatingActionButton(
                            onClick = { onOpenCatalogSearch(uiState.filter.showWishlist) },
                            containerColor = MaterialTheme.colorScheme.secondaryContainer,
                            contentColor = MaterialTheme.colorScheme.onSecondaryContainer
                        ) {
                            Icon(
                                imageVector = Icons.Filled.TravelExplore,
                                contentDescription = "Search catalog by title or artist"
                            )
                        }
                        SmallFloatingActionButton(
                            onClick = { onAddManual(uiState.filter.showWishlist) },
                            containerColor = MaterialTheme.colorScheme.surfaceVariant,
                            contentColor = MaterialTheme.colorScheme.onSurfaceVariant
                        ) {
                            Icon(
                                imageVector = Icons.Filled.Add,
                                contentDescription = "Add CD manually"
                            )
                        }
                    }
                    ExtendedFloatingActionButton(
                        onClick = { onOpenScanner(uiState.filter.showWishlist) },
                        icon = { Icon(Icons.Filled.QrCodeScanner, contentDescription = null) },
                        text = { Text("Scan CD") }
                    )
                }
            }
        }
    ) { innerPadding ->
        Column(
            modifier = Modifier
                .fillMaxSize()
                .padding(innerPadding)
        ) {
            // --- Tabs, Search Bar & Quick Filter Chips ---
            // Collection vs. Wishlist Tabs
            val selectedTabIndex = if (uiState.filter.showWishlist) 1 else 0
            PrimaryTabRow(selectedTabIndex = selectedTabIndex) {
                Tab(
                    selected = selectedTabIndex == 0,
                    onClick = { viewModel.setShowWishlist(false) },
                    text = { Text("Collection (${uiState.ownedCount})") }
                )
                Tab(
                    selected = selectedTabIndex == 1,
                    onClick = { viewModel.setShowWishlist(true) },
                    text = { Text("Wishlist (${uiState.wishlistCount})") }
                )
            }

            if (showSearchBar || searchQuery.isNotEmpty()) {
                OutlinedTextField(
                    value = searchQuery,
                    onValueChange = viewModel::updateQuery,
                    modifier = Modifier
                        .fillMaxWidth()
                        .padding(horizontal = 16.dp, vertical = 8.dp),
                    placeholder = { Text("Search title, artist, barcode, tag, store, track...") },
                    singleLine = true,
                    leadingIcon = { Icon(Icons.Filled.Search, contentDescription = null) },
                    trailingIcon = {
                        if (searchQuery.isNotEmpty()) {
                            IconButton(onClick = { viewModel.updateQuery("") }) {
                                Icon(Icons.Filled.Close, contentDescription = "Clear search")
                            }
                        }
                    },
                    shape = RoundedCornerShape(14.dp)
                )
            }

            val activeTabTotal = if (uiState.filter.showWishlist) uiState.wishlistCount else uiState.ownedCount
            if (activeTabTotal > 0) {
                CollectionSummaryStrip(
                    isWishlistTab = uiState.filter.showWishlist,
                    totalInTab = activeTabTotal,
                    showingCds = uiState.items.size,
                    uniqueArtists = uiState.uniqueArtistsCount,
                    totalDiscs = uiState.totalDiscs,
                    totalSpent = uiState.totalSpent,
                    sortLabel = uiState.filter.sortOption.label,
                    isGridView = isGridView,
                    hasActiveFilters = uiState.filter.activeFilterCount > 0,
                    onToggleViewMode = viewModel::toggleViewMode,
                    onClearFilters = viewModel::clearFilters
                )
                if (!uiState.filter.showWishlist) {
                    LazyRow(
                        contentPadding = PaddingValues(horizontal = 16.dp),
                        horizontalArrangement = Arrangement.spacedBy(8.dp),
                        modifier = Modifier.padding(bottom = 4.dp)
                    ) {
                        uiState.filter.selectedArtist?.let { artist ->
                            item {
                                InputChip(
                                    selected = true,
                                    onClick = { viewModel.updateArtistFilter(null) },
                                    label = { Text("Artist: $artist") },
                                    trailingIcon = { Icon(Icons.Filled.Close, null, modifier = Modifier.size(16.dp)) }
                                )
                            }
                        }
                        uiState.filter.selectedDecade?.let { decade ->
                            item {
                                InputChip(
                                    selected = true,
                                    onClick = { viewModel.updateDecadeFilter(null) },
                                    label = { Text("${decade}s") },
                                    trailingIcon = { Icon(Icons.Filled.Close, null, modifier = Modifier.size(16.dp)) }
                                )
                            }
                        }
                        if (uiState.filter.rippedOnly) {
                            item {
                                InputChip(
                                    selected = true,
                                    onClick = { viewModel.updateRippedOnly(false) },
                                    label = { Text("Ripped") },
                                    trailingIcon = { Icon(Icons.Filled.Close, null, modifier = Modifier.size(16.dp)) }
                                )
                            }
                        }
                        item {
                            FilterChip(
                                selected = uiState.filter.unrippedOnly,
                                onClick = { viewModel.updateUnrippedOnly(!uiState.filter.unrippedOnly) },
                                label = { Text("Unripped") }
                            )
                        }
                        item {
                            FilterChip(
                                selected = uiState.filter.loanedOutOnly,
                                onClick = { viewModel.updateLoanedOutOnly(!uiState.filter.loanedOutOnly) },
                                label = { Text("Loaned Out") }
                            )
                        }
                        item {
                            FilterChip(
                                selected = uiState.filter.minRating >= 4,
                                onClick = {
                                    viewModel.updateMinRating(if (uiState.filter.minRating >= 4) 0 else 4)
                                },
                                label = { Text("4★+") }
                            )
                        }
                        item {
                            FilterChip(
                                selected = uiState.filter.groupMode == GroupMode.ARTIST,
                                onClick = {
                                    viewModel.updateGroupMode(
                                        if (uiState.filter.groupMode == GroupMode.ARTIST) GroupMode.NONE else GroupMode.ARTIST
                                    )
                                },
                                label = { Text("By Artist") }
                            )
                        }
                        item {
                            FilterChip(
                                selected = uiState.filter.groupMode == GroupMode.LOCATION,
                                onClick = {
                                    viewModel.updateGroupMode(
                                        if (uiState.filter.groupMode == GroupMode.LOCATION) GroupMode.NONE else GroupMode.LOCATION
                                    )
                                },
                                label = { Text("By Shelf") }
                            )
                        }
                    }
                }
            }

            // --- Collection Content (Loading, Empty, Grid View, or List View + A-Z Scroller) ---
            when {
                uiState.isLoading -> {
                    Box(modifier = Modifier.fillMaxSize(), contentAlignment = Alignment.Center) {
                        CircularProgressIndicator()
                    }
                }
                activeTabTotal == 0 -> {
                    EmptyCollectionState(
                        isWishlist = uiState.filter.showWishlist,
                        onScan = { onOpenScanner(uiState.filter.showWishlist) },
                        onSearchCatalog = { onOpenCatalogSearch(uiState.filter.showWishlist) },
                        onAddManual = { onAddManual(uiState.filter.showWishlist) }
                    )
                }
                uiState.items.isEmpty() -> {
                    NoFilterMatchesState(
                        onClearAll = {
                            viewModel.updateQuery("")
                            viewModel.clearFilters()
                        }
                    )
                }
                isGridView -> {
                    val isGroupedGrid = uiState.filter.groupMode != GroupMode.NONE && uiState.groupedSections.isNotEmpty()
                    LazyVerticalGrid(
                        columns = GridCells.Adaptive(minSize = 156.dp),
                        contentPadding = PaddingValues(
                            start = 16.dp,
                            end = 16.dp,
                            top = 8.dp,
                            bottom = 140.dp
                        ),
                        horizontalArrangement = Arrangement.spacedBy(12.dp),
                        verticalArrangement = Arrangement.spacedBy(12.dp),
                        modifier = Modifier.fillMaxSize()
                    ) {
                        if (isGroupedGrid) {
                            uiState.groupedSections.forEach { section ->
                                val isCollapsed = section.key in collapsedGroupKeys
                                item(
                                    key = "ghdr_${section.key}",
                                    contentType = "group_header",
                                    span = { GridItemSpan(maxLineSpan) }
                                ) {
                                    GroupSectionHeader(
                                        title = section.title,
                                        count = section.items.size,
                                        isCollapsed = isCollapsed,
                                        onToggle = {
                                            collapsedGroupKeys = if (isCollapsed) {
                                                collapsedGroupKeys - section.key
                                            } else {
                                                collapsedGroupKeys + section.key
                                            }
                                        }
                                    )
                                }
                                if (!isCollapsed) {
                                    items(
                                        items = section.items,
                                        key = { it.cd.id },
                                        contentType = { "cd_grid" }
                                    ) { item ->
                                        val selected = item.cd.id in selectedIds
                                        CdGridCard(
                                            item = item,
                                            mediaStore = mediaStore,
                                            isSelected = selected,
                                            onClick = onCdItemClick,
                                            onLongClick = onCdItemLongClick
                                        )
                                    }
                                }
                            }
                        } else {
                            items(
                                items = uiState.items,
                                key = { it.cd.id },
                                contentType = { "cd_grid" }
                            ) { item ->
                                val selected = item.cd.id in selectedIds
                                CdGridCard(
                                    item = item,
                                    mediaStore = mediaStore,
                                    isSelected = selected,
                                    onClick = onCdItemClick,
                                    onLongClick = onCdItemLongClick
                                )
                            }
                        }
                    }
                }
                else -> {
                    val isGrouped = uiState.filter.groupMode != GroupMode.NONE && uiState.groupedSections.isNotEmpty()
                    // Only show the A-Z jump rail when there are enough items (>= 8) and the visible
                    // ordering is alphabetical (grouped by artist, or flat sorted by artist/title).
                    val showAlphaRail = uiState.items.size >= 8 && (
                        uiState.filter.groupMode == GroupMode.ARTIST ||
                            (!isGrouped && (
                                uiState.filter.sortOption == SortOption.ARTIST_ASC ||
                                    uiState.filter.sortOption == SortOption.TITLE_ASC
                                ))
                        )

                    // Maps each index bucket ('A'..'Z' or '#', article-stripped) to its exact flat
                    // LazyColumn item index. In artist-grouped mode we must count each section header
                    // plus its child rows only when expanded so scrollToItem lands accurately even
                    // when earlier groups are collapsed.
                    val letterIndexMap = remember(
                        uiState.items,
                        uiState.groupedSections,
                        uiState.filter.groupMode,
                        uiState.filter.sortOption,
                        collapsedGroupKeys
                    ) {
                        val map = LinkedHashMap<Char, Int>()
                        if (isGrouped && uiState.filter.groupMode == GroupMode.ARTIST) {
                            var lazyIdx = 0
                            for (section in uiState.groupedSections) {
                                val letter = indexLetterFor(section.title)
                                map.putIfAbsent(letter, lazyIdx)
                                lazyIdx++ // header item
                                if (section.key !in collapsedGroupKeys) {
                                    lazyIdx += section.items.size
                                }
                            }
                        } else if (!isGrouped) {
                            uiState.items.forEachIndexed { idx, summary ->
                                val raw = if (uiState.filter.sortOption == SortOption.TITLE_ASC) {
                                    summary.cd.title
                                } else {
                                    summary.cd.artist
                                }
                                map.putIfAbsent(indexLetterFor(raw), idx)
                            }
                        }
                        map
                    }

                    Box(modifier = Modifier.fillMaxSize()) {
                        LazyColumn(
                            state = listState,
                            contentPadding = PaddingValues(
                                start = 16.dp,
                                // Reserve trailing space for the 32dp A-Z rail when active.
                                end = if (showAlphaRail) 34.dp else 16.dp,
                                top = 8.dp,
                                bottom = 140.dp
                            ),
                            verticalArrangement = Arrangement.spacedBy(if (compactList) 6.dp else 10.dp),
                            modifier = Modifier.fillMaxSize()
                        ) {
                            val rowContentType = if (compactList) "cd_compact" else "cd_card"
                            if (isGrouped) {
                                uiState.groupedSections.forEach { section ->
                                    val isCollapsed = section.key in collapsedGroupKeys
                                    item(
                                        key = "hdr_${section.key}",
                                        contentType = "group_header"
                                    ) {
                                        GroupSectionHeader(
                                            title = section.title,
                                            count = section.items.size,
                                            isCollapsed = isCollapsed,
                                            onToggle = {
                                                collapsedGroupKeys = if (isCollapsed) {
                                                    collapsedGroupKeys - section.key
                                                } else {
                                                    collapsedGroupKeys + section.key
                                                }
                                            }
                                        )
                                    }
                                    if (!isCollapsed) {
                                        items(
                                            items = section.items,
                                            key = { it.cd.id },
                                            contentType = { rowContentType }
                                        ) { item ->
                                            val selected = item.cd.id in selectedIds
                                            if (compactList) {
                                                CdCompactListCard(
                                                    item = item,
                                                    mediaStore = mediaStore,
                                                    isSelected = selected,
                                                    onClick = onCdItemClick,
                                                    onLongClick = onCdItemLongClick
                                                )
                                            } else {
                                                CdListCard(
                                                    item = item,
                                                    mediaStore = mediaStore,
                                                    isSelected = selected,
                                                    onClick = onCdItemClick,
                                                    onLongClick = onCdItemLongClick
                                                )
                                            }
                                        }
                                    }
                                }
                            } else {
                                items(
                                    items = uiState.items,
                                    key = { it.cd.id },
                                    contentType = { rowContentType }
                                ) { item ->
                                    val selected = item.cd.id in selectedIds
                                    if (compactList) {
                                        CdCompactListCard(
                                            item = item,
                                            mediaStore = mediaStore,
                                            isSelected = selected,
                                            onClick = onCdItemClick,
                                            onLongClick = onCdItemLongClick
                                        )
                                    } else {
                                        CdListCard(
                                            item = item,
                                            mediaStore = mediaStore,
                                            isSelected = selected,
                                            onClick = onCdItemClick,
                                            onLongClick = onCdItemLongClick
                                        )
                                    }
                                }
                            }
                        }

                        if (showAlphaRail && letterIndexMap.isNotEmpty()) {
                            AlphabetFastScroller(
                                availableLetters = letterIndexMap.keys.toList(),
                                onSelectLetter = { letter ->
                                    val targetIndex = letterIndexMap[letter] ?: return@AlphabetFastScroller
                                    scope.launch { listState.scrollToItem(targetIndex) }
                                },
                                modifier = Modifier
                                    .align(Alignment.CenterEnd)
                                    .fillMaxHeight()
                                    .padding(end = 2.dp, top = 8.dp, bottom = 100.dp)
                            )
                        }
                    }
                }
            }
        }
    }

    // --- Modal Sheets & Dialogs ---

    if (showFilterSheet) {
        FilterAndSortBottomSheet(
            uiState = uiState,
            compactList = compactList,
            onToggleCompactList = onToggleCompactList,
            onDismiss = { showFilterSheet = false },
            onSelectSort = viewModel::updateSort,
            onSelectGroupMode = viewModel::updateGroupMode,
            onSelectCondition = viewModel::updateConditionFilter,
            onSelectLocation = viewModel::updateLocationFilter,
            onSelectGenre = viewModel::updateGenreFilter,
            onSelectTag = viewModel::updateTagFilter,
            onToggleLoanedOnly = viewModel::updateLoanedOutOnly,
            onToggleUnrippedOnly = viewModel::updateUnrippedOnly,
            onSelectMinRating = viewModel::updateMinRating,
            onClearFilters = viewModel::clearFilters,
            onOpenLibraryHealth = {
                showFilterSheet = false
                onOpenLibraryHealth()
            },
            onOpenSettings = {
                showFilterSheet = false
                onOpenSettings()
            }
        )
    }

    if (showBulkLocationDialog) {
        BulkLocationDialog(
            selectedCount = selectedIds.size,
            availableLocations = uiState.availableLocations,
            onConfirm = { newLoc ->
                viewModel.bulkMoveToLocation(newLoc)
                showBulkLocationDialog = false
            },
            onDismiss = { showBulkLocationDialog = false }
        )
    }

    if (showBulkTagDialog) {
        BulkTagDialog(
            selectedCount = selectedIds.size,
            availableTags = uiState.availableTags,
            onConfirm = { newTag ->
                viewModel.bulkAddTag(newTag)
                showBulkTagDialog = false
            },
            onDismiss = { showBulkTagDialog = false }
        )
    }

    if (showBulkConditionRipDialog) {
        BulkConditionRipDialog(
            selectedCount = selectedIds.size,
            onApplyCondition = { cond ->
                viewModel.bulkUpdateCondition(cond)
                showBulkConditionRipDialog = false
            },
            onMarkRipped = { ripped, fmt ->
                viewModel.bulkMarkRipped(ripped, fmt)
                showBulkConditionRipDialog = false
            },
            onDismiss = { showBulkConditionRipDialog = false }
        )
    }

    if (showBulkDeleteDialog) {
        BulkDeleteConfirmDialog(
            selectedCount = selectedIds.size,
            onConfirm = {
                viewModel.bulkDeleteSelected()
                showBulkDeleteDialog = false
            },
            onDismiss = { showBulkDeleteDialog = false }
        )
    }

    if (showRandomDialog) {
        RandomCdDialog(
            picked = randomPick,
            mode = randomMode,
            mediaStore = mediaStore,
            onModeSelected = { viewModel.spinRandomCd(it) },
            onSpinAgain = { viewModel.spinRandomCd(randomMode) },
            onMarkPlayed = { cdId ->
                viewModel.markRandomPickPlayed(cdId)
                showRandomDialog = false
                viewModel.dismissRandomPick()
            },
            onOpenCd = { cdId ->
                showRandomDialog = false
                viewModel.dismissRandomPick()
                onOpenCdDetail(cdId)
            },
            onDismiss = {
                showRandomDialog = false
                viewModel.dismissRandomPick()
            }
        )
    }
}

// --- Summary Strip & CD Card Components ---

/**
 * Compact header bar beneath the tabs showing live collection KPIs (or filtered count),
 * the active sort label, a quick Reset button when filters are active, and the list/grid toggle.
 */
@Composable
private fun CollectionSummaryStrip(
    isWishlistTab: Boolean,
    totalInTab: Int,
    showingCds: Int,
    uniqueArtists: Int,
    totalDiscs: Int,
    totalSpent: Double?,
    sortLabel: String,
    isGridView: Boolean,
    hasActiveFilters: Boolean,
    onToggleViewMode: () -> Unit,
    onClearFilters: () -> Unit
) {
    val currency = LocalAppCurrency.current
    Row(
        modifier = Modifier
            .fillMaxWidth()
            .padding(start = 16.dp, end = 8.dp, top = 4.dp, bottom = 2.dp),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.SpaceBetween
    ) {
        val countText = when {
            showingCds != totalInTab -> "Showing $showingCds of $totalInTab CDs"
            isWishlistTab -> "$totalInTab CD${if (totalInTab == 1) "" else "s"} on your wishlist"
            else -> {
                val cdWord = if (totalInTab == 1) "CD" else "CDs"
                val artistWord = if (uniqueArtists == 1) "artist" else "artists"
                val spendPart = totalSpent?.let { " • ${PriceUtils.formatCurrency(it, currency)} paid" }.orEmpty()
                "$totalInTab $cdWord • $uniqueArtists $artistWord • $totalDiscs discs$spendPart"
            }
        }
        Column(modifier = Modifier.weight(1f)) {
            Text(
                text = countText,
                style = MaterialTheme.typography.labelLarge,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis
            )
            Text(
                text = "Sorted by $sortLabel",
                style = MaterialTheme.typography.labelSmall,
                color = MaterialTheme.colorScheme.outline
            )
        }
        if (hasActiveFilters) {
            TextButton(onClick = onClearFilters) {
                Text("Reset")
            }
        }
        IconButton(onClick = onToggleViewMode) {
            Icon(
                imageVector = if (isGridView) Icons.AutoMirrored.Filled.ViewList else Icons.Filled.GridView,
                contentDescription = "Toggle list or grid view"
            )
        }
    }
}

/**
 * High-density single-row CD card used when Compact List mode is enabled.
 * Supports tap-to-open (or toggle selection) and long-press multi-select via `combinedClickable`.
 */
@OptIn(ExperimentalFoundationApi::class)
@Composable
private fun CdCompactListCard(
    item: CdSummary,
    mediaStore: CdMediaStore,
    isSelected: Boolean = false,
    onClick: (Long) -> Unit,
    onLongClick: (Long) -> Unit = {}
) {
    val cd = item.cd
    val currency = LocalAppCurrency.current
    val localCover = remember(cd.localCoverFileName) {
        cd.localCoverFileName?.let { mediaStore.resolveDisplayFile(MediaCategory.COVER, it) }
    }
    val sub = remember(cd.artist, cd.releaseYear, cd.loanedTo, cd.location) {
        buildList {
            add(cd.artist)
            cd.releaseYear?.let { add(it.toString()) }
            if (cd.isLoanedOut) add("Loaned: ${cd.loanedTo}")
            else if (cd.location.isNotBlank()) add(cd.location)
        }.joinToString(" • ")
    }
    Card(
        modifier = Modifier
            .fillMaxWidth()
            .combinedClickable(
                onClick = { onClick(cd.id) },
                onLongClick = { onLongClick(cd.id) }
            ),
        shape = RoundedCornerShape(10.dp),
        border = if (isSelected) BorderStroke(2.dp, MaterialTheme.colorScheme.primary) else null,
        colors = CardDefaults.cardColors(
            containerColor = if (isSelected) {
                MaterialTheme.colorScheme.primaryContainer.copy(alpha = 0.55f)
            } else {
                MaterialTheme.colorScheme.surfaceVariant.copy(alpha = 0.38f)
            }
        )
    ) {
        Row(
            modifier = Modifier
                .fillMaxWidth()
                .padding(horizontal = 10.dp, vertical = 7.dp),
            verticalAlignment = Alignment.CenterVertically
        ) {
            AlbumCoverImage(
                coverArtUrl = cd.coverArtUrl,
                localCoverFile = localCover,
                contentDescription = cd.title,
                modifier = Modifier.size(44.dp),
                cornerRadius = 7.dp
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
                    text = sub,
                    style = MaterialTheme.typography.labelSmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis
                )
            }
            Spacer(modifier = Modifier.width(8.dp))
            Column(
                horizontalAlignment = Alignment.End,
                verticalArrangement = Arrangement.spacedBy(2.dp)
            ) {
                ConditionBadge(condition = cd.condition)
                if (cd.purchasePrice != null) {
                    Text(
                        text = PriceUtils.formatCurrency(cd.purchasePrice, currency),
                        style = MaterialTheme.typography.labelSmall,
                        fontWeight = FontWeight.SemiBold,
                        color = MaterialTheme.colorScheme.secondary
                    )
                }
            }
        }
    }
}

/**
 * Standard collection list card displaying cover art, title/artist, pressing subtitle, condition &
 * rip badges, star rating, price paid, shelf/loan badge, and up to 3 preview tags.
 */
@OptIn(ExperimentalFoundationApi::class)
@Composable
private fun CdListCard(
    item: CdSummary,
    mediaStore: CdMediaStore,
    isSelected: Boolean = false,
    onClick: (Long) -> Unit,
    onLongClick: (Long) -> Unit = {}
) {
    val cd = item.cd
    val currency = LocalAppCurrency.current
    val localCover = remember(cd.localCoverFileName) {
        cd.localCoverFileName?.let { mediaStore.resolveDisplayFile(MediaCategory.COVER, it) }
    }
    val subtitle = remember(cd.releaseYear, cd.format, item.trackCount) {
        buildList {
            cd.releaseYear?.let { add(it.toString()) }
            if (cd.format.isNotBlank()) add(cd.format)
            if (item.trackCount > 0) add("${item.trackCount} tracks")
        }.joinToString(" • ")
    }
    val tagsLine = remember(cd.tags) {
        val tags = cd.parsedTags()
        if (tags.isEmpty()) "" else tags.take(3).joinToString("  •  ") { "#$it" }
    }
    Card(
        modifier = Modifier
            .fillMaxWidth()
            .combinedClickable(
                onClick = { onClick(cd.id) },
                onLongClick = { onLongClick(cd.id) }
            ),
        shape = RoundedCornerShape(14.dp),
        border = if (isSelected) BorderStroke(2.dp, MaterialTheme.colorScheme.primary) else null,
        colors = CardDefaults.cardColors(
            containerColor = if (isSelected) {
                MaterialTheme.colorScheme.primaryContainer.copy(alpha = 0.55f)
            } else {
                MaterialTheme.colorScheme.surfaceVariant.copy(alpha = 0.42f)
            }
        )
    ) {
        Row(
            modifier = Modifier
                .fillMaxWidth()
                .padding(12.dp),
            verticalAlignment = Alignment.CenterVertically
        ) {
            AlbumCoverImage(
                coverArtUrl = cd.coverArtUrl,
                localCoverFile = localCover,
                contentDescription = cd.title,
                modifier = Modifier.size(68.dp),
                cornerRadius = 10.dp
            )
            Spacer(modifier = Modifier.width(12.dp))
            Column(modifier = Modifier.weight(1f)) {
                Text(
                    text = cd.title,
                    style = MaterialTheme.typography.titleMedium,
                    fontWeight = FontWeight.SemiBold,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis
                )
                Text(
                    text = cd.artist,
                    style = MaterialTheme.typography.bodyMedium,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis
                )
                Spacer(modifier = Modifier.height(4.dp))
                Row(
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(8.dp)
                ) {
                    if (subtitle.isNotEmpty()) {
                        Text(
                            text = subtitle,
                            style = MaterialTheme.typography.labelSmall,
                            color = MaterialTheme.colorScheme.outline,
                            maxLines = 1,
                            overflow = TextOverflow.Ellipsis,
                            modifier = Modifier.weight(1f, fill = false)
                        )
                    }
                    ConditionBadge(condition = cd.condition)
                    if (cd.isRipped) {
                        Surface(
                            shape = RoundedCornerShape(6.dp),
                            color = MaterialTheme.colorScheme.primaryContainer
                        ) {
                            Text(
                                text = cd.ripFormat.ifBlank { "Ripped" },
                                style = MaterialTheme.typography.labelSmall,
                                fontWeight = FontWeight.SemiBold,
                                color = MaterialTheme.colorScheme.onPrimaryContainer,
                                modifier = Modifier.padding(horizontal = 5.dp, vertical = 1.dp)
                            )
                        }
                    }
                }
                if (cd.rating > 0 || cd.location.isNotBlank() || cd.purchasePrice != null || cd.isLoanedOut) {
                    Spacer(modifier = Modifier.height(4.dp))
                    Row(
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.spacedBy(8.dp)
                    ) {
                        if (cd.rating > 0) {
                            StarRatingBar(rating = cd.rating, starSize = 15.dp)
                        }
                        if (cd.purchasePrice != null) {
                            Text(
                                text = PriceUtils.formatCurrency(cd.purchasePrice, currency),
                                style = MaterialTheme.typography.labelSmall,
                                fontWeight = FontWeight.SemiBold,
                                color = MaterialTheme.colorScheme.secondary
                            )
                        }
                        if (cd.isLoanedOut) {
                            Surface(
                                shape = RoundedCornerShape(6.dp),
                                color = MaterialTheme.colorScheme.tertiaryContainer
                            ) {
                                Row(
                                    modifier = Modifier.padding(horizontal = 6.dp, vertical = 1.dp),
                                    verticalAlignment = Alignment.CenterVertically
                                ) {
                                    Icon(
                                        imageVector = Icons.Filled.PersonOutline,
                                        contentDescription = null,
                                        tint = MaterialTheme.colorScheme.onTertiaryContainer,
                                        modifier = Modifier.size(12.dp)
                                    )
                                    Spacer(modifier = Modifier.width(2.dp))
                                    Text(
                                        text = "Loaned: ${cd.loanedTo}",
                                        style = MaterialTheme.typography.labelSmall,
                                        color = MaterialTheme.colorScheme.onTertiaryContainer,
                                        maxLines = 1,
                                        overflow = TextOverflow.Ellipsis
                                    )
                                }
                            }
                        } else if (cd.location.isNotBlank()) {
                            Row(verticalAlignment = Alignment.CenterVertically) {
                                Icon(
                                    imageVector = Icons.Filled.LocationOn,
                                    contentDescription = null,
                                    tint = MaterialTheme.colorScheme.primary,
                                    modifier = Modifier.size(13.dp)
                                )
                                Spacer(modifier = Modifier.width(2.dp))
                                Text(
                                    text = cd.location,
                                    style = MaterialTheme.typography.labelSmall,
                                    color = MaterialTheme.colorScheme.primary,
                                    maxLines = 1,
                                    overflow = TextOverflow.Ellipsis
                                )
                            }
                        }
                    }
                }
                if (tagsLine.isNotEmpty()) {
                    Spacer(modifier = Modifier.height(4.dp))
                    Text(
                        text = tagsLine,
                        style = MaterialTheme.typography.labelSmall,
                        color = MaterialTheme.colorScheme.outline,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis
                    )
                }
            }
        }
    }
}

/**
 * Cover-forward tile card rendered inside the adaptive [LazyVerticalGrid] layout.
 * Highlights selected state with a primary border and tinted container during multi-select.
 */
@OptIn(ExperimentalFoundationApi::class)
@Composable
private fun CdGridCard(
    item: CdSummary,
    mediaStore: CdMediaStore,
    isSelected: Boolean = false,
    onClick: (Long) -> Unit,
    onLongClick: (Long) -> Unit = {}
) {
    val cd = item.cd
    val localCover = remember(cd.localCoverFileName) {
        cd.localCoverFileName?.let { mediaStore.resolveDisplayFile(MediaCategory.COVER, it) }
    }
    Card(
        modifier = Modifier
            .fillMaxWidth()
            .combinedClickable(
                onClick = { onClick(cd.id) },
                onLongClick = { onLongClick(cd.id) }
            ),
        shape = RoundedCornerShape(14.dp),
        border = if (isSelected) BorderStroke(2.dp, MaterialTheme.colorScheme.primary) else null,
        colors = CardDefaults.cardColors(
            containerColor = if (isSelected) {
                MaterialTheme.colorScheme.primaryContainer.copy(alpha = 0.55f)
            } else {
                MaterialTheme.colorScheme.surfaceVariant.copy(alpha = 0.42f)
            }
        )
    ) {
        Column(modifier = Modifier.padding(10.dp)) {
            AlbumCoverImage(
                coverArtUrl = cd.coverArtUrl,
                localCoverFile = localCover,
                contentDescription = cd.title,
                modifier = Modifier.fillMaxWidth(),
                cornerRadius = 10.dp
            )
            Spacer(modifier = Modifier.height(8.dp))
            Text(
                text = cd.title,
                style = MaterialTheme.typography.titleSmall,
                fontWeight = FontWeight.SemiBold,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis
            )
            Text(
                text = cd.artist,
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis
            )
            Spacer(modifier = Modifier.height(4.dp))
            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.SpaceBetween,
                verticalAlignment = Alignment.CenterVertically
            ) {
                Text(
                    text = if (cd.isLoanedOut) "Loaned" else cd.releaseYear?.toString().orEmpty(),
                    style = MaterialTheme.typography.labelSmall,
                    color = if (cd.isLoanedOut) MaterialTheme.colorScheme.tertiary else MaterialTheme.colorScheme.outline
                )
                if (cd.rating > 0) {
                    StarRatingBar(rating = cd.rating, starSize = 13.dp)
                } else {
                    ConditionBadge(condition = cd.condition)
                }
            }
        }
    }
}

// --- Empty & No-Match States ---

/** Onboarding placeholder shown when the active Collection or Wishlist tab has zero CDs. */
@Composable
private fun EmptyCollectionState(
    isWishlist: Boolean,
    onScan: () -> Unit,
    onSearchCatalog: () -> Unit,
    onAddManual: () -> Unit
) {
    Column(
        modifier = Modifier
            .fillMaxSize()
            .padding(32.dp),
        horizontalAlignment = Alignment.CenterHorizontally,
        verticalArrangement = Arrangement.Center
    ) {
        Image(
            painter = painterResource(id = R.drawable.ic_cdstore_logo),
            contentDescription = "CDStore logo",
            modifier = Modifier
                .size(112.dp)
                .clip(RoundedCornerShape(26.dp))
        )
        Spacer(modifier = Modifier.height(16.dp))
        Text(
            text = if (isWishlist) "Your wishlist is empty" else "Your CD collection is empty",
            style = MaterialTheme.typography.headlineSmall,
            fontWeight = FontWeight.Bold,
            textAlign = TextAlign.Center
        )
        Spacer(modifier = Modifier.height(8.dp))
        Text(
            text = if (isWishlist) {
                "Add CDs you want to hunt for at record shops. When you scan one in a store, CDStore will alert you it's on your wishlist!"
            } else {
                "Scan a CD barcode (or spine catalog #) to look up album art, pressing details, and full tracklists via MusicBrainz & Discogs."
            },
            style = MaterialTheme.typography.bodyMedium,
            color = MaterialTheme.colorScheme.onSurfaceVariant,
            textAlign = TextAlign.Center
        )
        Spacer(modifier = Modifier.height(24.dp))
        Button(
            onClick = onScan,
            modifier = Modifier.fillMaxWidth()
        ) {
            Icon(Icons.Filled.QrCodeScanner, contentDescription = null)
            Spacer(modifier = Modifier.width(8.dp))
            Text("Scan a Barcode")
        }
        Spacer(modifier = Modifier.height(10.dp))
        Row(
            modifier = Modifier.fillMaxWidth(),
            horizontalArrangement = Arrangement.spacedBy(10.dp)
        ) {
            OutlinedButton(
                onClick = onSearchCatalog,
                modifier = Modifier.weight(1f)
            ) {
                Icon(Icons.Filled.TravelExplore, contentDescription = null, modifier = Modifier.size(18.dp))
                Spacer(modifier = Modifier.width(6.dp))
                Text("Search")
            }
            OutlinedButton(
                onClick = onAddManual,
                modifier = Modifier.weight(1f)
            ) {
                Icon(Icons.Filled.Add, contentDescription = null, modifier = Modifier.size(18.dp))
                Spacer(modifier = Modifier.width(6.dp))
                Text("Add Manual")
            }
        }
    }
}

/** Recovery state shown when the tab contains CDs but none match the active search or filters. */
@Composable
private fun NoFilterMatchesState(
    onClearAll: () -> Unit
) {
    Column(
        modifier = Modifier
            .fillMaxSize()
            .padding(32.dp),
        horizontalAlignment = Alignment.CenterHorizontally,
        verticalArrangement = Arrangement.Center
    ) {
        Text(
            text = "No CDs match your search or filters",
            style = MaterialTheme.typography.titleMedium,
            fontWeight = FontWeight.SemiBold,
            textAlign = TextAlign.Center
        )
        Spacer(modifier = Modifier.height(12.dp))
        OutlinedButton(onClick = onClearAll) {
            Text("Clear search & filters")
        }
    }
}
