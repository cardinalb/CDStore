// Copyright 2026 Paul Shaw
// SPDX-License-Identifier: Apache-2.0

package com.cdstore.app.ui.detail

import android.content.ActivityNotFoundException
import android.content.Intent
import android.net.Uri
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
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.ArrowBack
import androidx.compose.material.icons.automirrored.filled.Label
import androidx.compose.material.icons.automirrored.filled.NoteAdd
import androidx.compose.material.icons.automirrored.filled.OpenInNew
import androidx.compose.material.icons.automirrored.filled.TrendingUp
import androidx.compose.material.icons.filled.Album
import androidx.compose.material.icons.filled.AttachMoney
import androidx.compose.material.icons.filled.BookmarkAdded
import androidx.compose.material.icons.filled.CloudUpload
import androidx.compose.material.icons.filled.Collections
import androidx.compose.material.icons.filled.CurrencyPound
import androidx.compose.material.icons.filled.CurrencyYen
import androidx.compose.material.icons.filled.Delete
import androidx.compose.material.icons.filled.DeleteOutline
import androidx.compose.material.icons.filled.Edit
import androidx.compose.material.icons.filled.Euro
import androidx.compose.material.icons.filled.Image
import androidx.compose.material.icons.filled.LocationOn
import androidx.compose.material.icons.filled.PersonOutline
import androidx.compose.material.icons.filled.PlayArrow
import androidx.compose.material.icons.filled.Refresh
import androidx.compose.material.icons.filled.Share
import androidx.compose.material.icons.filled.Storefront
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.AssistChip
import androidx.compose.material3.Button
import androidx.compose.material3.Card
import androidx.compose.material3.CardDefaults
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Scaffold
import androidx.compose.material3.SnackbarHost
import androidx.compose.material3.SnackbarHostState
import androidx.compose.material3.SuggestionChip
import androidx.compose.material3.Surface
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
import androidx.compose.ui.draw.clip
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import coil.compose.AsyncImage
import com.cdstore.app.data.local.AppCurrency
import com.cdstore.app.data.local.CdCondition
import com.cdstore.app.data.local.CdWithTracks
import com.cdstore.app.data.media.CdMediaStore
import com.cdstore.app.data.media.MediaCategory
import com.cdstore.app.data.remote.BarcodeUtils
import com.cdstore.app.ui.components.AlbumCoverImage
import com.cdstore.app.ui.components.FullScreenImageDialog
import com.cdstore.app.ui.components.StarRatingBar
import com.cdstore.app.ui.theme.LocalAppCurrency
import com.cdstore.app.util.ExternalLinks
import com.cdstore.app.util.PriceUtils
import com.cdstore.app.util.UrlSafety
import java.io.File
import java.time.Instant
import java.time.LocalDate
import java.time.ZoneId
import java.time.format.DateTimeFormatter

/**
 * Full-screen detail view for a single CD in the user's collection or wishlist.
 *
 * Supports direct inline editing of personal copy fields (star rating, disc & case condition,
 * digital rip status, price paid, purchase provenance, estimated value, shelf location, tags,
 * and borrower loan status), play-history logging/deletion, Discogs market-value refresh and
 * collection push, Cover Art Archive extra-artwork downloads, plain-text / "Now Spinning" PNG
 * sharing, and pinch-zoomable full-screen artwork inspection.
 */
@OptIn(ExperimentalMaterial3Api::class, ExperimentalLayoutApi::class)
@Composable
fun CdDetailScreen(
    viewModel: CdDetailViewModel,
    mediaStore: CdMediaStore,
    onNavigateBack: () -> Unit,
    onEditCd: (Long) -> Unit
) {
    val item by viewModel.cdWithTracks.collectAsStateWithLifecycle()
    val isLoaded by viewModel.isLoaded.collectAsStateWithLifecycle()
    val existingLocations by viewModel.existingLocations.collectAsStateWithLifecycle()
    val existingTags by viewModel.existingTags.collectAsStateWithLifecycle()
    val playHistory by viewModel.playHistory.collectAsStateWithLifecycle()
    val deleted by viewModel.deleted.collectAsStateWithLifecycle()
    val isRefreshingValue by viewModel.isRefreshingValue.collectAsStateWithLifecycle()
    val isFetchingExtraArt by viewModel.isFetchingExtraArt.collectAsStateWithLifecycle()
    val isPushingToDiscogs by viewModel.isPushingToDiscogs.collectAsStateWithLifecycle()
    val isGeneratingCard by viewModel.isGeneratingCard.collectAsStateWithLifecycle()
    val pendingShareCardUri by viewModel.pendingShareCardUri.collectAsStateWithLifecycle()
    val statusBanner by viewModel.statusBanner.collectAsStateWithLifecycle()
    val context = LocalContext.current
    val currency = LocalAppCurrency.current
    val snackbarHostState = remember { SnackbarHostState() }
    val currencyIcon = when (currency) {
        AppCurrency.GBP -> Icons.Filled.CurrencyPound
        AppCurrency.EUR -> Icons.Filled.Euro
        AppCurrency.JPY -> Icons.Filled.CurrencyYen
        else -> Icons.Filled.AttachMoney
    }

    var showDeleteDialog by remember { mutableStateOf(false) }
    var showConditionDialog by remember { mutableStateOf(false) }
    var showSleeveConditionDialog by remember { mutableStateOf(false) }
    var showRipDialog by remember { mutableStateOf(false) }
    var showPriceDialog by remember { mutableStateOf(false) }
    var showProvenanceDialog by remember { mutableStateOf(false) }
    var showValueDialog by remember { mutableStateOf(false) }
    var showLoanDialog by remember { mutableStateOf(false) }
    var showLocationDialog by remember { mutableStateOf(false) }
    var showTagsDialog by remember { mutableStateOf(false) }
    var showMoveWishlistDialog by remember { mutableStateOf(false) }
    var showLogPlayNoteDialog by remember { mutableStateOf(false) }
    var previewImage by remember { mutableStateOf<Pair<Any, String>?>(null) }

    // --- One-Shot Side Effects ---

    LaunchedEffect(statusBanner) {
        val msg = statusBanner ?: return@LaunchedEffect
        snackbarHostState.showSnackbar(msg)
        viewModel.clearStatusBanner()
    }

    LaunchedEffect(deleted) {
        if (deleted) onNavigateBack()
    }

    // Consume the one-shot URI before launching the chooser so configuration changes don't re-open it.
    LaunchedEffect(pendingShareCardUri) {
        val uri = pendingShareCardUri ?: return@LaunchedEffect
        viewModel.consumePendingShareCard()
        val intent = Intent(Intent.ACTION_SEND).apply {
            type = "image/png"
            putExtra(Intent.EXTRA_STREAM, uri)
            putExtra(Intent.EXTRA_SUBJECT, "Now Spinning: ${item?.cd?.title.orEmpty()}")
            addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION)
        }
        try {
            context.startActivity(Intent.createChooser(intent, "Share Now Spinning Card"))
        } catch (_: ActivityNotFoundException) {
        }
    }

    // --- Top Bar & Empty / Loading State ---

    Scaffold(
        snackbarHost = { SnackbarHost(snackbarHostState) },
        topBar = {
            TopAppBar(
                title = {
                    Text(
                        text = item?.cd?.title.orEmpty(),
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis
                    )
                },
                navigationIcon = {
                    IconButton(onClick = onNavigateBack) {
                        Icon(Icons.AutoMirrored.Filled.ArrowBack, contentDescription = "Back")
                    }
                },
                actions = {
                    item?.let { current ->
                        IconButton(onClick = {
                            val shareText = buildShareText(current)
                            val intent = Intent(Intent.ACTION_SEND).apply {
                                type = "text/plain"
                                putExtra(Intent.EXTRA_SUBJECT, "${current.cd.artist} — ${current.cd.title}")
                                putExtra(Intent.EXTRA_TEXT, shareText)
                            }
                            try {
                                context.startActivity(Intent.createChooser(intent, "Share CD details"))
                            } catch (_: ActivityNotFoundException) {
                            }
                        }) {
                            Icon(Icons.Filled.Share, contentDescription = "Share CD")
                        }
                        IconButton(onClick = { onEditCd(current.cd.id) }) {
                            Icon(Icons.Filled.Edit, contentDescription = "Edit CD")
                        }
                        IconButton(onClick = { showDeleteDialog = true }) {
                            Icon(Icons.Filled.Delete, contentDescription = "Delete CD")
                        }
                    }
                }
            )
        }
    ) { innerPadding ->
        val current = item
        if (current == null) {
            Box(
                modifier = Modifier
                    .fillMaxSize()
                    .padding(innerPadding),
                contentAlignment = Alignment.Center
            ) {
                // Distinguish initial Room load from a genuinely missing/deleted record.
                if (!isLoaded) {
                    CircularProgressIndicator()
                } else {
                    Column(
                        horizontalAlignment = Alignment.CenterHorizontally,
                        verticalArrangement = Arrangement.spacedBy(12.dp),
                        modifier = Modifier.padding(24.dp)
                    ) {
                        Text(
                            text = "CD not found",
                            style = MaterialTheme.typography.titleLarge,
                            fontWeight = FontWeight.Bold
                        )
                        Text(
                            text = "This CD may have been deleted or merged into another entry.",
                            style = MaterialTheme.typography.bodyMedium,
                            color = MaterialTheme.colorScheme.onSurfaceVariant
                        )
                        Button(onClick = onNavigateBack) {
                            Text("Back to Collection")
                        }
                    }
                }
            }
            return@Scaffold
        }

        val cd = current.cd
        val sortedTracks = remember(current.tracks) { current.sortedTracks }
        val sortedPhotos = remember(current.photos) { current.sortedPhotos }
        val tracksByDisc = remember(sortedTracks) {
            sortedTracks.groupBy { it.discNumber }.entries.sortedBy { it.key }
        }
        val localCover = remember(cd.localCoverFileName) {
            cd.localCoverFileName?.let { mediaStore.resolveDisplayFile(MediaCategory.COVER, it) }
        }
        val totalRuntime = remember(current.tracks) {
            BarcodeUtils.formatDuration(current.totalDurationMs)
        }
        val parsedTags = remember(cd.tags) { cd.parsedTags() }
        val dateFormatter = remember {
            DateTimeFormatter.ofPattern("MMM d, yyyy").withZone(ZoneId.systemDefault())
        }
        val addedDate = remember(cd.addedAtEpochMs) {
            dateFormatter.format(Instant.ofEpochMilli(cd.addedAtEpochMs))
        }
        val lastPlayedText = remember(cd.lastPlayedEpochMs) {
            cd.lastPlayedEpochMs?.let { dateFormatter.format(Instant.ofEpochMilli(it)) }
        }

        Box(
            modifier = Modifier
                .fillMaxSize()
                .padding(innerPadding),
            contentAlignment = Alignment.TopCenter
        ) {
            Column(
                modifier = Modifier
                    .widthIn(max = 840.dp)
                    .fillMaxWidth()
                    .verticalScroll(rememberScrollState())
                    .padding(horizontal = 16.dp, vertical = 12.dp),
                verticalArrangement = Arrangement.spacedBy(16.dp)
            ) {
            // --- Status & Wishlist Banners ---

            if (!statusBanner.isNullOrBlank()) {
                Card(
                    modifier = Modifier.fillMaxWidth(),
                    colors = CardDefaults.cardColors(
                        containerColor = MaterialTheme.colorScheme.primaryContainer
                    )
                ) {
                    Row(
                        modifier = Modifier
                            .fillMaxWidth()
                            .padding(horizontal = 14.dp, vertical = 10.dp),
                        horizontalArrangement = Arrangement.SpaceBetween,
                        verticalAlignment = Alignment.CenterVertically
                    ) {
                        Text(
                            text = statusBanner.orEmpty(),
                            style = MaterialTheme.typography.bodySmall,
                            color = MaterialTheme.colorScheme.onPrimaryContainer,
                            modifier = Modifier.weight(1f)
                        )
                        TextButton(onClick = viewModel::clearStatusBanner) {
                            Text("OK")
                        }
                    }
                }
            }

            // Wishlist Banner
            if (cd.isWishlist) {
                Card(
                    modifier = Modifier.fillMaxWidth(),
                    colors = CardDefaults.cardColors(
                        containerColor = MaterialTheme.colorScheme.secondaryContainer
                    )
                ) {
                    Row(
                        modifier = Modifier
                            .fillMaxWidth()
                            .padding(14.dp),
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.SpaceBetween
                    ) {
                        Row(
                            verticalAlignment = Alignment.CenterVertically,
                            modifier = Modifier.weight(1f)
                        ) {
                            Icon(
                                imageVector = Icons.Filled.BookmarkAdded,
                                contentDescription = null,
                                tint = MaterialTheme.colorScheme.onSecondaryContainer
                            )
                            Spacer(modifier = Modifier.width(8.dp))
                            Text(
                                text = "On Your Wishlist",
                                style = MaterialTheme.typography.titleSmall,
                                fontWeight = FontWeight.Bold,
                                color = MaterialTheme.colorScheme.onSecondaryContainer
                            )
                        }
                        Button(onClick = { showMoveWishlistDialog = true }) {
                            Text("Bought It!")
                        }
                    }
                }
            }

            // --- Hero Cover & Header ---
            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.spacedBy(16.dp),
                verticalAlignment = Alignment.Top
            ) {
                // Prefer the cropped/local cover file for zoom preview, falling back to a validated HTTPS URL.
                val coverPreviewModel: Any? = remember(localCover, cd.coverArtUrl) {
                    localCover?.takeIf { it.exists() } ?: UrlSafety.sanitizeHttpsUrl(cd.coverArtUrl)
                }
                AlbumCoverImage(
                    coverArtUrl = cd.coverArtUrl,
                    localCoverFile = localCover,
                    contentDescription = cd.title,
                    modifier = Modifier
                        .size(132.dp)
                        .clip(RoundedCornerShape(14.dp))
                        .clickable(
                            enabled = coverPreviewModel != null,
                            onClickLabel = "Zoom album cover"
                        ) {
                            coverPreviewModel?.let { previewImage = it to "${cd.title} — ${cd.artist}" }
                        },
                    cornerRadius = 14.dp
                )
                Column(modifier = Modifier.weight(1f)) {
                    Text(
                        text = cd.title,
                        style = MaterialTheme.typography.headlineSmall,
                        fontWeight = FontWeight.Bold
                    )
                    Spacer(modifier = Modifier.height(4.dp))
                    Text(
                        text = cd.artist,
                        style = MaterialTheme.typography.titleMedium,
                        color = MaterialTheme.colorScheme.primary
                    )
                    Spacer(modifier = Modifier.height(8.dp))
                    val summaryLine = buildList {
                        cd.releaseYear?.let { add(it.toString()) }
                        if (cd.format.isNotBlank()) add(cd.format)
                        cd.country?.let { add(it) }
                    }.joinToString(" • ")
                    if (summaryLine.isNotEmpty()) {
                        Text(
                            text = summaryLine,
                            style = MaterialTheme.typography.bodySmall,
                            color = MaterialTheme.colorScheme.onSurfaceVariant
                        )
                    }
                    if (!cd.genre.isNullOrBlank()) {
                        Spacer(modifier = Modifier.height(4.dp))
                        Text(
                            text = cd.genre,
                            style = MaterialTheme.typography.labelMedium,
                            color = MaterialTheme.colorScheme.secondary
                        )
                    }
                }
            }

            // --- My Copy Card (Inline Copy, Value, Play History & Loan Editing) ---
            Card(
                modifier = Modifier.fillMaxWidth(),
                shape = RoundedCornerShape(16.dp),
                colors = CardDefaults.cardColors(
                    containerColor = MaterialTheme.colorScheme.surfaceVariant.copy(alpha = 0.4f)
                )
            ) {
                Column(modifier = Modifier.padding(16.dp), verticalArrangement = Arrangement.spacedBy(10.dp)) {
                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        horizontalArrangement = Arrangement.SpaceBetween,
                        verticalAlignment = Alignment.CenterVertically
                    ) {
                        Text(
                            text = "My Copy",
                            style = MaterialTheme.typography.titleMedium,
                            fontWeight = FontWeight.Bold
                        )
                        Text(
                            text = "Added $addedDate",
                            style = MaterialTheme.typography.labelSmall,
                            color = MaterialTheme.colorScheme.outline
                        )
                    }

                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        horizontalArrangement = Arrangement.SpaceBetween,
                        verticalAlignment = Alignment.CenterVertically
                    ) {
                        StarRatingBar(
                            rating = cd.rating,
                            starSize = 28.dp,
                            onRatingChanged = viewModel::updateRating
                        )
                        Surface(
                            shape = RoundedCornerShape(8.dp),
                            color = MaterialTheme.colorScheme.secondaryContainer,
                            modifier = Modifier.clickable { showConditionDialog = true }
                        ) {
                            Row(
                                modifier = Modifier.padding(horizontal = 10.dp, vertical = 5.dp),
                                verticalAlignment = Alignment.CenterVertically,
                                horizontalArrangement = Arrangement.spacedBy(4.dp)
                            ) {
                                Text(
                                    text = if (cd.condition == CdCondition.UNSPECIFIED) {
                                        "Disc Grade"
                                    } else {
                                        "Disc: ${cd.condition.shortLabel}"
                                    },
                                    style = MaterialTheme.typography.labelMedium,
                                    color = MaterialTheme.colorScheme.onSecondaryContainer
                                )
                                Icon(
                                    imageVector = Icons.Filled.Edit,
                                    contentDescription = "Change disc condition",
                                    tint = MaterialTheme.colorScheme.onSecondaryContainer,
                                    modifier = Modifier.size(14.dp)
                                )
                            }
                        }
                    }

                    // Case / Booklet Grade & Digital Rip Row
                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        horizontalArrangement = Arrangement.spacedBy(8.dp),
                        verticalAlignment = Alignment.CenterVertically
                    ) {
                        Surface(
                            shape = RoundedCornerShape(8.dp),
                            color = MaterialTheme.colorScheme.surfaceVariant,
                            modifier = Modifier.clickable { showSleeveConditionDialog = true }
                        ) {
                            Row(
                                modifier = Modifier.padding(horizontal = 10.dp, vertical = 5.dp),
                                verticalAlignment = Alignment.CenterVertically,
                                horizontalArrangement = Arrangement.spacedBy(4.dp)
                            ) {
                                Text(
                                    text = if (cd.sleeveCondition == CdCondition.UNSPECIFIED) {
                                        "Case/Booklet Grade"
                                    } else {
                                        "Case: ${cd.sleeveCondition.shortLabel}"
                                    },
                                    style = MaterialTheme.typography.labelSmall,
                                    color = MaterialTheme.colorScheme.onSurfaceVariant
                                )
                                Icon(
                                    imageVector = Icons.Filled.Edit,
                                    contentDescription = "Change case condition",
                                    tint = MaterialTheme.colorScheme.outline,
                                    modifier = Modifier.size(12.dp)
                                )
                            }
                        }
                        if (!cd.isWishlist) {
                            Surface(
                                shape = RoundedCornerShape(8.dp),
                                color = if (cd.isRipped) {
                                    MaterialTheme.colorScheme.primaryContainer
                                } else {
                                    MaterialTheme.colorScheme.surfaceVariant
                                },
                                modifier = Modifier.clickable { showRipDialog = true }
                            ) {
                                Row(
                                    modifier = Modifier.padding(horizontal = 10.dp, vertical = 5.dp),
                                    verticalAlignment = Alignment.CenterVertically,
                                    horizontalArrangement = Arrangement.spacedBy(4.dp)
                                ) {
                                    Icon(
                                        imageVector = Icons.Filled.Album,
                                        contentDescription = null,
                                        tint = if (cd.isRipped) {
                                            MaterialTheme.colorScheme.onPrimaryContainer
                                        } else {
                                            MaterialTheme.colorScheme.outline
                                        },
                                        modifier = Modifier.size(13.dp)
                                    )
                                    Text(
                                        text = if (cd.isRipped) {
                                            val fmt = cd.ripFormat.ifBlank { "Ripped" }
                                            val datePart = cd.rippedDate?.let { " ($it)" }.orEmpty()
                                            "Ripped: $fmt$datePart"
                                        } else {
                                            "Not Ripped"
                                        },
                                        style = MaterialTheme.typography.labelSmall,
                                        color = if (cd.isRipped) {
                                            MaterialTheme.colorScheme.onPrimaryContainer
                                        } else {
                                            MaterialTheme.colorScheme.onSurfaceVariant
                                        }
                                    )
                                }
                            }
                        }
                    }

                    // Price Paid row
                    Row(
                        modifier = Modifier
                            .fillMaxWidth()
                            .clip(RoundedCornerShape(8.dp))
                            .clickable { showPriceDialog = true }
                            .padding(vertical = 2.dp),
                        horizontalArrangement = Arrangement.SpaceBetween,
                        verticalAlignment = Alignment.CenterVertically
                    ) {
                        Row(verticalAlignment = Alignment.CenterVertically) {
                            Icon(
                                imageVector = currencyIcon,
                                contentDescription = null,
                                tint = MaterialTheme.colorScheme.primary,
                                modifier = Modifier.size(18.dp)
                            )
                            Spacer(modifier = Modifier.width(6.dp))
                            Text(
                                text = if (cd.purchasePrice != null) {
                                    "Paid ${PriceUtils.formatCurrency(cd.purchasePrice, currency)}"
                                } else {
                                    "Add price paid"
                                },
                                style = MaterialTheme.typography.bodyMedium,
                                fontWeight = if (cd.purchasePrice != null) FontWeight.Medium else FontWeight.Normal,
                                color = if (cd.purchasePrice != null) {
                                    MaterialTheme.colorScheme.onSurface
                                } else {
                                    MaterialTheme.colorScheme.onSurfaceVariant
                                }
                            )
                        }
                        Icon(
                            imageVector = Icons.Filled.Edit,
                            contentDescription = "Edit price paid",
                            tint = MaterialTheme.colorScheme.outline,
                            modifier = Modifier.size(16.dp)
                        )
                    }

                    // Purchase Date & Store row
                    Row(
                        modifier = Modifier
                            .fillMaxWidth()
                            .clip(RoundedCornerShape(8.dp))
                            .clickable { showProvenanceDialog = true }
                            .padding(vertical = 2.dp),
                        horizontalArrangement = Arrangement.SpaceBetween,
                        verticalAlignment = Alignment.CenterVertically
                    ) {
                        Row(verticalAlignment = Alignment.CenterVertically, modifier = Modifier.weight(1f)) {
                            Icon(
                                imageVector = Icons.Filled.Storefront,
                                contentDescription = null,
                                tint = MaterialTheme.colorScheme.primary,
                                modifier = Modifier.size(18.dp)
                            )
                            Spacer(modifier = Modifier.width(6.dp))
                            val provenanceText = buildList {
                                if (cd.purchaseStore.isNotBlank()) add(cd.purchaseStore)
                                if (!cd.purchaseDate.isNullOrBlank()) add(cd.purchaseDate)
                            }.joinToString(" • ")
                            Text(
                                text = provenanceText.ifBlank { "Add store & purchase date" },
                                style = MaterialTheme.typography.bodyMedium,
                                color = if (provenanceText.isNotBlank()) {
                                    MaterialTheme.colorScheme.onSurface
                                } else {
                                    MaterialTheme.colorScheme.onSurfaceVariant
                                }
                            )
                        }
                        Icon(
                            imageVector = Icons.Filled.Edit,
                            contentDescription = "Edit purchase details",
                            tint = MaterialTheme.colorScheme.outline,
                            modifier = Modifier.size(16.dp)
                        )
                    }

                    // Estimated Value + Discogs Refresh row
                    Row(
                        modifier = Modifier
                            .fillMaxWidth()
                            .clip(RoundedCornerShape(8.dp))
                            .clickable { showValueDialog = true }
                            .padding(vertical = 2.dp),
                        horizontalArrangement = Arrangement.SpaceBetween,
                        verticalAlignment = Alignment.CenterVertically
                    ) {
                        Row(verticalAlignment = Alignment.CenterVertically, modifier = Modifier.weight(1f)) {
                            Icon(
                                imageVector = Icons.AutoMirrored.Filled.TrendingUp,
                                contentDescription = null,
                                tint = MaterialTheme.colorScheme.secondary,
                                modifier = Modifier.size(18.dp)
                            )
                            Spacer(modifier = Modifier.width(6.dp))
                            Text(
                                text = if (cd.estimatedValue != null) {
                                    "Est. Value ${PriceUtils.formatCurrency(cd.estimatedValue, currency)}"
                                } else {
                                    "Add or fetch market value"
                                },
                                style = MaterialTheme.typography.bodyMedium,
                                color = if (cd.estimatedValue != null) {
                                    MaterialTheme.colorScheme.onSurface
                                } else {
                                    MaterialTheme.colorScheme.onSurfaceVariant
                                }
                            )
                        }
                        if (isRefreshingValue) {
                            CircularProgressIndicator(modifier = Modifier.size(18.dp), strokeWidth = 2.dp)
                        } else {
                            IconButton(
                                onClick = viewModel::refreshDiscogsMarketValue,
                                modifier = Modifier.size(28.dp)
                            ) {
                                Icon(
                                    imageVector = Icons.Filled.Refresh,
                                    contentDescription = "Fetch Discogs market value",
                                    tint = MaterialTheme.colorScheme.primary,
                                    modifier = Modifier.size(18.dp)
                                )
                            }
                        }
                    }
                    // Required Discogs API attribution whenever Discogs-linked or market-valued data is shown.
                    if (cd.discogsReleaseId != null || cd.estimatedValue != null) {
                        Text(
                            text = "Data provided by Discogs",
                            style = MaterialTheme.typography.labelSmall,
                            color = MaterialTheme.colorScheme.onSurfaceVariant
                        )
                    }

                    // Play Counter, Share Card, Discogs Push & Recent Play History (owned copies only)
                    if (!cd.isWishlist) {
                        HorizontalDivider(color = MaterialTheme.colorScheme.outlineVariant.copy(alpha = 0.5f))
                        Row(
                            modifier = Modifier.fillMaxWidth(),
                            horizontalArrangement = Arrangement.SpaceBetween,
                            verticalAlignment = Alignment.CenterVertically
                        ) {
                            Column(modifier = Modifier.weight(1f)) {
                                Text(
                                    text = "Played ${cd.playCount} ${if (cd.playCount == 1) "time" else "times"}",
                                    style = MaterialTheme.typography.bodyMedium,
                                    fontWeight = FontWeight.Medium
                                )
                                if (lastPlayedText != null) {
                                    Text(
                                        text = "Last played $lastPlayedText",
                                        style = MaterialTheme.typography.labelSmall,
                                        color = MaterialTheme.colorScheme.outline
                                    )
                                }
                            }
                            Row(horizontalArrangement = Arrangement.spacedBy(6.dp), verticalAlignment = Alignment.CenterVertically) {
                                OutlinedButton(onClick = { viewModel.recordPlay() }) {
                                    Icon(Icons.Filled.PlayArrow, contentDescription = null, modifier = Modifier.size(16.dp))
                                    Spacer(modifier = Modifier.width(4.dp))
                                    Text("Played!")
                                }
                                IconButton(
                                    onClick = { showLogPlayNoteDialog = true },
                                    modifier = Modifier.size(36.dp)
                                ) {
                                    Icon(
                                        imageVector = Icons.AutoMirrored.Filled.NoteAdd,
                                        contentDescription = "Log play with listening note",
                                        tint = MaterialTheme.colorScheme.primary
                                    )
                                }
                            }
                        }
                        Row(
                            modifier = Modifier.fillMaxWidth(),
                            horizontalArrangement = Arrangement.spacedBy(8.dp)
                        ) {
                            OutlinedButton(
                                onClick = viewModel::generateNowSpinningCard,
                                enabled = !isGeneratingCard,
                                modifier = Modifier.weight(1f)
                            ) {
                                Icon(Icons.Filled.Image, contentDescription = null, modifier = Modifier.size(16.dp))
                                Spacer(modifier = Modifier.width(6.dp))
                                Text(if (isGeneratingCard) "Building..." else "Share Card", maxLines = 1)
                            }
                            OutlinedButton(
                                onClick = viewModel::pushToDiscogsCollection,
                                enabled = !isPushingToDiscogs,
                                modifier = Modifier.weight(1f)
                            ) {
                                Icon(Icons.Filled.CloudUpload, contentDescription = null, modifier = Modifier.size(16.dp))
                                Spacer(modifier = Modifier.width(6.dp))
                                Text(if (isPushingToDiscogs) "Pushing..." else "Push Discogs", maxLines = 1)
                            }
                        }
                        if (playHistory.isNotEmpty()) {
                            Column(verticalArrangement = Arrangement.spacedBy(2.dp)) {
                                Text(
                                    text = "Recent Play History",
                                    style = MaterialTheme.typography.labelMedium,
                                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                                    fontWeight = FontWeight.SemiBold
                                )
                                // Cap inline history to the 5 most recent spins to keep the card compact.
                                playHistory.take(5).forEach { entry ->
                                    val dateText = dateFormatter.format(Instant.ofEpochMilli(entry.playedAtEpochMs))
                                    Row(
                                        modifier = Modifier.fillMaxWidth(),
                                        verticalAlignment = Alignment.CenterVertically,
                                        horizontalArrangement = Arrangement.SpaceBetween
                                    ) {
                                        Text(
                                            text = if (entry.note.isNotBlank()) "$dateText — ${entry.note}" else dateText,
                                            style = MaterialTheme.typography.labelSmall,
                                            color = MaterialTheme.colorScheme.onSurfaceVariant,
                                            maxLines = 1,
                                            overflow = TextOverflow.Ellipsis,
                                            modifier = Modifier.weight(1f)
                                        )
                                        IconButton(
                                            onClick = { viewModel.deletePlayHistoryEntry(entry.id) },
                                            modifier = Modifier.size(28.dp)
                                        ) {
                                            Icon(
                                                imageVector = Icons.Filled.DeleteOutline,
                                                contentDescription = "Remove play log from $dateText",
                                                tint = MaterialTheme.colorScheme.outline,
                                                modifier = Modifier.size(16.dp)
                                            )
                                        }
                                    }
                                }
                            }
                        }

                        // Loan Tracker row
                        Row(
                            modifier = Modifier
                                .fillMaxWidth()
                                .clip(RoundedCornerShape(8.dp))
                                .clickable { showLoanDialog = true }
                                .padding(vertical = 2.dp),
                            horizontalArrangement = Arrangement.SpaceBetween,
                            verticalAlignment = Alignment.CenterVertically
                        ) {
                            Row(verticalAlignment = Alignment.CenterVertically, modifier = Modifier.weight(1f)) {
                                Icon(
                                    imageVector = Icons.Filled.PersonOutline,
                                    contentDescription = null,
                                    tint = if (cd.isLoanedOut) MaterialTheme.colorScheme.tertiary else MaterialTheme.colorScheme.outline,
                                    modifier = Modifier.size(18.dp)
                                )
                                Spacer(modifier = Modifier.width(6.dp))
                                Text(
                                    text = if (cd.isLoanedOut) {
                                        val datePart = cd.loanedDate?.let { " ($it)" }.orEmpty()
                                        "Loaned to ${cd.loanedTo}$datePart"
                                    } else {
                                        "Loan CD to a friend"
                                    },
                                    style = MaterialTheme.typography.bodyMedium,
                                    fontWeight = if (cd.isLoanedOut) FontWeight.SemiBold else FontWeight.Normal,
                                    color = if (cd.isLoanedOut) MaterialTheme.colorScheme.tertiary else MaterialTheme.colorScheme.onSurfaceVariant
                                )
                            }
                            if (cd.isLoanedOut) {
                                TextButton(onClick = { viewModel.updateLoan("", null) }) {
                                    Text("Returned")
                                }
                            }
                        }
                    }

                    Row(
                        modifier = Modifier
                            .fillMaxWidth()
                            .clip(RoundedCornerShape(8.dp))
                            .clickable(onClickLabel = "Edit shelf location") { showLocationDialog = true }
                            .padding(vertical = 4.dp),
                        verticalAlignment = Alignment.CenterVertically
                    ) {
                        Icon(
                            imageVector = Icons.Filled.LocationOn,
                            contentDescription = null,
                            tint = if (cd.location.isNotBlank()) MaterialTheme.colorScheme.primary else MaterialTheme.colorScheme.outline,
                            modifier = Modifier.size(18.dp)
                        )
                        Spacer(modifier = Modifier.width(6.dp))
                        Text(
                            text = cd.location.ifBlank { "Assign shelf / location" },
                            style = MaterialTheme.typography.bodyMedium,
                            fontWeight = if (cd.location.isNotBlank()) FontWeight.Medium else FontWeight.Normal,
                            color = if (cd.location.isNotBlank()) {
                                MaterialTheme.colorScheme.onSurface
                            } else {
                                MaterialTheme.colorScheme.onSurfaceVariant
                            }
                        )
                    }

                    Row(
                        modifier = Modifier
                            .fillMaxWidth()
                            .clip(RoundedCornerShape(8.dp))
                            .clickable(onClickLabel = "Edit tags") { showTagsDialog = true }
                            .padding(vertical = 4.dp),
                        verticalAlignment = Alignment.CenterVertically
                    ) {
                        Icon(
                            imageVector = Icons.AutoMirrored.Filled.Label,
                            contentDescription = null,
                            tint = if (parsedTags.isNotEmpty()) MaterialTheme.colorScheme.primary else MaterialTheme.colorScheme.outline,
                            modifier = Modifier.size(18.dp)
                        )
                        Spacer(modifier = Modifier.width(6.dp))
                        if (parsedTags.isEmpty()) {
                            Text(
                                text = "Add tags",
                                style = MaterialTheme.typography.bodyMedium,
                                color = MaterialTheme.colorScheme.onSurfaceVariant
                            )
                        } else {
                            FlowRow(
                                horizontalArrangement = Arrangement.spacedBy(6.dp),
                                verticalArrangement = Arrangement.spacedBy(4.dp)
                            ) {
                                parsedTags.forEach { tag ->
                                    Surface(
                                        shape = RoundedCornerShape(8.dp),
                                        color = MaterialTheme.colorScheme.primaryContainer.copy(alpha = 0.7f)
                                    ) {
                                        Text(
                                            text = "#$tag",
                                            style = MaterialTheme.typography.labelSmall,
                                            color = MaterialTheme.colorScheme.onPrimaryContainer,
                                            modifier = Modifier.padding(horizontal = 8.dp, vertical = 3.dp)
                                        )
                                    }
                                }
                            }
                        }
                    }

                    if (cd.notes.isNotBlank()) {
                        HorizontalDivider(color = MaterialTheme.colorScheme.outlineVariant.copy(alpha = 0.5f))
                        Text(
                            text = cd.notes,
                            style = MaterialTheme.typography.bodyMedium,
                            color = MaterialTheme.colorScheme.onSurfaceVariant
                        )
                    }
                }
            }

            // --- External Links Card ---
            val links = remember(cd.id, cd.title, cd.artist, cd.musicBrainzReleaseId, cd.discogsReleaseId, cd.barcode) {
                ExternalLinks.buildLinksForCd(cd)
            }
            Card(
                modifier = Modifier.fillMaxWidth(),
                shape = RoundedCornerShape(16.dp),
                colors = CardDefaults.cardColors(
                    containerColor = MaterialTheme.colorScheme.surfaceVariant.copy(alpha = 0.35f)
                )
            ) {
                Column(modifier = Modifier.padding(16.dp)) {
                    Text(
                        text = "Explore Online",
                        style = MaterialTheme.typography.titleMedium,
                        fontWeight = FontWeight.Bold
                    )
                    Spacer(modifier = Modifier.height(8.dp))
                    FlowRow(
                        horizontalArrangement = Arrangement.spacedBy(8.dp),
                        verticalArrangement = Arrangement.spacedBy(4.dp)
                    ) {
                        links.forEach { link ->
                            AssistChip(
                                onClick = {
                                    // Re-validate HTTPS scheme before handing any URL to an external browser intent.
                                    val safeUrl = UrlSafety.sanitizeHttpsUrl(link.url) ?: return@AssistChip
                                    try {
                                        context.startActivity(Intent(Intent.ACTION_VIEW, Uri.parse(safeUrl)))
                                    } catch (_: ActivityNotFoundException) {
                                    }
                                },
                                label = { Text(link.label) },
                                trailingIcon = {
                                    Icon(
                                        imageVector = Icons.AutoMirrored.Filled.OpenInNew,
                                        contentDescription = null,
                                        modifier = Modifier.size(14.dp)
                                    )
                                }
                            )
                        }
                    }
                }
            }

            // --- Pressing Details Card ---
            val detailsRows = buildList {
                if (cd.barcode.isNotBlank()) add("Barcode" to cd.barcode)
                if (!cd.label.isNullOrBlank()) add("Label" to cd.label)
                if (!cd.catalogNumber.isNullOrBlank()) add("Catalog #" to cd.catalogNumber)
                if (!cd.releaseDate.isNullOrBlank()) add("Release Date" to cd.releaseDate)
                if (!cd.country.isNullOrBlank()) add("Country" to cd.country)
                if (cd.packagingType.isNotBlank()) add("Packaging" to cd.packagingType)
                if (cd.matrixRunout.isNotBlank()) add("Matrix / Runout" to cd.matrixRunout)
                if (cd.ifpiCode.isNotBlank()) add("IFPI SID" to cd.ifpiCode)
                add("Discs" to cd.discCount.toString())
            }
            if (detailsRows.isNotEmpty()) {
                Card(
                    modifier = Modifier.fillMaxWidth(),
                    shape = RoundedCornerShape(16.dp),
                    colors = CardDefaults.cardColors(
                        containerColor = MaterialTheme.colorScheme.surfaceVariant.copy(alpha = 0.35f)
                    )
                ) {
                    Column(
                        modifier = Modifier.padding(16.dp),
                        verticalArrangement = Arrangement.spacedBy(6.dp)
                    ) {
                        Text(
                            text = "Pressing Details",
                            style = MaterialTheme.typography.titleMedium,
                            fontWeight = FontWeight.Bold
                        )
                        Spacer(modifier = Modifier.height(2.dp))
                        detailsRows.forEach { (label, value) ->
                            Row(
                                modifier = Modifier.fillMaxWidth(),
                                horizontalArrangement = Arrangement.SpaceBetween
                            ) {
                                Text(
                                    text = label,
                                    style = MaterialTheme.typography.bodySmall,
                                    color = MaterialTheme.colorScheme.onSurfaceVariant
                                )
                                Text(
                                    text = value,
                                    style = MaterialTheme.typography.bodySmall,
                                    fontWeight = FontWeight.Medium
                                )
                            }
                        }
                    }
                }
            }

            // --- Photos & Artwork Gallery ---
            if (sortedPhotos.isNotEmpty() || !cd.musicBrainzReleaseId.isNullOrBlank()) {
                Card(
                    modifier = Modifier.fillMaxWidth(),
                    shape = RoundedCornerShape(16.dp),
                    colors = CardDefaults.cardColors(
                        containerColor = MaterialTheme.colorScheme.surfaceVariant.copy(alpha = 0.35f)
                    )
                ) {
                    Column(modifier = Modifier.padding(16.dp)) {
                        Row(
                            modifier = Modifier.fillMaxWidth(),
                            horizontalArrangement = Arrangement.SpaceBetween,
                            verticalAlignment = Alignment.CenterVertically
                        ) {
                            Text(
                                text = "Photos & Artwork (${sortedPhotos.size})",
                                style = MaterialTheme.typography.titleMedium,
                                fontWeight = FontWeight.Bold
                            )
                            Row(verticalAlignment = Alignment.CenterVertically) {
                                if (!cd.musicBrainzReleaseId.isNullOrBlank()) {
                                    if (isFetchingExtraArt) {
                                        CircularProgressIndicator(
                                            modifier = Modifier
                                                .padding(horizontal = 8.dp)
                                                .size(16.dp),
                                            strokeWidth = 2.dp
                                        )
                                    } else {
                                        TextButton(onClick = viewModel::fetchExtraCoverArt) {
                                            Icon(Icons.Filled.Collections, contentDescription = null, modifier = Modifier.size(16.dp))
                                            Spacer(modifier = Modifier.width(4.dp))
                                            Text("Back/Disc Art")
                                        }
                                    }
                                }
                                TextButton(onClick = { onEditCd(cd.id) }) {
                                    Text("Manage")
                                }
                            }
                        }
                        if (sortedPhotos.isNotEmpty()) {
                            Spacer(modifier = Modifier.height(8.dp))
                            LazyRow(horizontalArrangement = Arrangement.spacedBy(10.dp)) {
                                items(sortedPhotos, key = { it.id }) { photo ->
                                    val file = remember(photo.fileName) {
                                        mediaStore.resolveDisplayFile(MediaCategory.PHOTO, photo.fileName)
                                    }
                                    Column(
                                        modifier = Modifier
                                            .width(120.dp)
                                            .clickable { previewImage = file to photo.caption }
                                    ) {
                                        AsyncImage(
                                            model = file,
                                            contentDescription = photo.caption.ifBlank { "CD photo" },
                                            contentScale = ContentScale.Crop,
                                            modifier = Modifier
                                                .size(120.dp)
                                                .clip(RoundedCornerShape(10.dp))
                                        )
                                        if (photo.caption.isNotBlank()) {
                                            Spacer(modifier = Modifier.height(4.dp))
                                            Text(
                                                text = photo.caption,
                                                style = MaterialTheme.typography.labelSmall,
                                                color = MaterialTheme.colorScheme.onSurfaceVariant,
                                                maxLines = 1,
                                                overflow = TextOverflow.Ellipsis
                                            )
                                        }
                                    }
                                }
                            }
                        } else {
                            Text(
                                text = "Tap 'Back/Disc Art' to fetch back cover, disc face, or booklet scans from Cover Art Archive.",
                                style = MaterialTheme.typography.bodySmall,
                                color = MaterialTheme.colorScheme.onSurfaceVariant
                            )
                        }
                    }
                }
            }

            // --- Tracklist Card ---
            if (sortedTracks.isNotEmpty()) {
                Card(
                    modifier = Modifier.fillMaxWidth(),
                    shape = RoundedCornerShape(16.dp),
                    colors = CardDefaults.cardColors(
                        containerColor = MaterialTheme.colorScheme.surfaceVariant.copy(alpha = 0.35f)
                    )
                ) {
                    Column(modifier = Modifier.padding(16.dp)) {
                        Row(
                            modifier = Modifier.fillMaxWidth(),
                            horizontalArrangement = Arrangement.SpaceBetween,
                            verticalAlignment = Alignment.CenterVertically
                        ) {
                            Text(
                                text = "Tracklist (${sortedTracks.size})",
                                style = MaterialTheme.typography.titleMedium,
                                fontWeight = FontWeight.Bold
                            )
                            if (totalRuntime != "—") {
                                Text(
                                    text = totalRuntime,
                                    style = MaterialTheme.typography.labelMedium,
                                    color = MaterialTheme.colorScheme.outline
                                )
                            }
                        }
                        Spacer(modifier = Modifier.height(10.dp))

                        tracksByDisc.forEach { (discNum, discTracks) ->
                            if (tracksByDisc.size > 1) {
                                Text(
                                    text = "Disc $discNum",
                                    style = MaterialTheme.typography.labelLarge,
                                    fontWeight = FontWeight.SemiBold,
                                    color = MaterialTheme.colorScheme.primary,
                                    modifier = Modifier.padding(top = 6.dp, bottom = 4.dp)
                                )
                            }
                            discTracks.forEachIndexed { idx, track ->
                                Row(
                                    modifier = Modifier
                                        .fillMaxWidth()
                                        .padding(vertical = 6.dp),
                                    verticalAlignment = Alignment.CenterVertically
                                ) {
                                    Text(
                                        text = track.trackNumberDisplay,
                                        style = MaterialTheme.typography.labelMedium,
                                        color = MaterialTheme.colorScheme.outline,
                                        modifier = Modifier.width(30.dp)
                                    )
                                    Text(
                                        text = track.title,
                                        style = MaterialTheme.typography.bodyMedium,
                                        modifier = Modifier.weight(1f)
                                    )
                                    val len = BarcodeUtils.formatDuration(track.durationMs)
                                    if (len != "—") {
                                        Spacer(modifier = Modifier.width(8.dp))
                                        Text(
                                            text = len,
                                            style = MaterialTheme.typography.labelSmall,
                                            color = MaterialTheme.colorScheme.outline
                                        )
                                    }
                                }
                                if (idx < discTracks.lastIndex) {
                                    HorizontalDivider(color = MaterialTheme.colorScheme.outlineVariant.copy(alpha = 0.4f))
                                }
                            }
                        }
                    }
                }
            }

            Spacer(modifier = Modifier.height(24.dp))
        }
        }
    }

    // --- Inline Editing Dialogs & Full-Screen Artwork Viewer ---

    if (showDeleteDialog) {
        DeleteCdDialog(
            title = item?.cd?.title.orEmpty(),
            onConfirm = {
                showDeleteDialog = false
                viewModel.deleteCd()
            },
            onDismiss = { showDeleteDialog = false }
        )
    }

    if (showConditionDialog && item != null) {
        ConditionPickerDialog(
            title = "CD Condition",
            currentCondition = item!!.cd.condition,
            onSelect = { cond ->
                viewModel.updateCondition(cond)
                showConditionDialog = false
            },
            onDismiss = { showConditionDialog = false }
        )
    }

    if (showSleeveConditionDialog && item != null) {
        ConditionPickerDialog(
            title = "Case / Booklet Condition",
            currentCondition = item!!.cd.sleeveCondition,
            onSelect = { cond ->
                viewModel.updateSleeveCondition(cond)
                showSleeveConditionDialog = false
            },
            onDismiss = { showSleeveConditionDialog = false }
        )
    }

    if (showRipDialog && item != null) {
        RipStatusDialog(
            cd = item!!.cd,
            onSave = { ripped, fmt, date ->
                viewModel.updateRipStatus(isRipped = ripped, ripFormat = fmt, rippedDate = date)
                showRipDialog = false
            },
            onDismiss = { showRipDialog = false }
        )
    }

    if (showPriceDialog && item != null) {
        AmountInputDialog(
            title = "Price Paid",
            fieldLabel = "Amount paid",
            initialAmount = item!!.cd.purchasePrice,
            currency = currency,
            onSave = { price ->
                viewModel.updatePurchasePrice(price)
                showPriceDialog = false
            },
            onDismiss = { showPriceDialog = false }
        )
    }

    if (showProvenanceDialog && item != null) {
        PurchaseDetailsDialog(
            initialStore = item!!.cd.purchaseStore,
            initialDate = item!!.cd.purchaseDate,
            onSave = { date, store ->
                viewModel.updatePurchaseDetails(date, store)
                showProvenanceDialog = false
            },
            onDismiss = { showProvenanceDialog = false }
        )
    }

    if (showValueDialog && item != null) {
        AmountInputDialog(
            title = "Estimated Market Value",
            fieldLabel = "Estimated value",
            initialAmount = item!!.cd.estimatedValue,
            currency = currency,
            onSave = { value ->
                viewModel.updateEstimatedValue(value)
                showValueDialog = false
            },
            onDismiss = { showValueDialog = false }
        )
    }

    if (showLoanDialog && item != null) {
        LoanCdDialog(
            cd = item!!.cd,
            onSave = { borrower, date ->
                viewModel.updateLoan(borrower, date)
                showLoanDialog = false
            },
            onDismiss = { showLoanDialog = false }
        )
    }

    if (showMoveWishlistDialog && item != null) {
        MoveWishlistDialog(
            cd = item!!.cd,
            currency = currency,
            onConfirm = { cond, price, loc ->
                viewModel.moveWishlistToCollection(
                    condition = cond,
                    purchasePrice = price,
                    location = loc
                )
                showMoveWishlistDialog = false
            },
            onDismiss = { showMoveWishlistDialog = false }
        )
    }

    if (showLocationDialog && item != null) {
        var locInput by remember(item!!.cd.id, item!!.cd.location) { mutableStateOf(item!!.cd.location) }
        AlertDialog(
            onDismissRequest = { showLocationDialog = false },
            title = { Text("Shelf / Location") },
            text = {
                Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                    OutlinedTextField(
                        value = locInput,
                        onValueChange = { locInput = it },
                        label = { Text("Shelf / Box / Room") },
                        singleLine = true,
                        modifier = Modifier.fillMaxWidth()
                    )
                    if (existingLocations.isNotEmpty()) {
                        FlowRow(horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                            existingLocations.take(6).forEach { loc ->
                                SuggestionChip(
                                    onClick = { locInput = loc },
                                    label = { Text(loc) }
                                )
                            }
                        }
                    }
                }
            },
            confirmButton = {
                Button(onClick = {
                    viewModel.updateLocation(locInput)
                    showLocationDialog = false
                }) {
                    Text("Save")
                }
            },
            dismissButton = {
                TextButton(onClick = { showLocationDialog = false }) {
                    Text("Cancel")
                }
            }
        )
    }

    if (showTagsDialog && item != null) {
        var tagsInput by remember(item!!.cd.id, item!!.cd.tags) { mutableStateOf(item!!.cd.tags) }
        AlertDialog(
            onDismissRequest = { showTagsDialog = false },
            title = { Text("Edit Tags") },
            text = {
                Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                    OutlinedTextField(
                        value = tagsInput,
                        onValueChange = { tagsInput = it },
                        label = { Text("Comma-separated tags") },
                        placeholder = { Text("Signed, First Press, Remaster") },
                        singleLine = false,
                        maxLines = 3,
                        modifier = Modifier.fillMaxWidth()
                    )
                    if (existingTags.isNotEmpty()) {
                        FlowRow(horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                            existingTags.take(8).forEach { existingTag ->
                                SuggestionChip(
                                    onClick = {
                                        val currentList = tagsInput.split(",")
                                            .map { it.trim() }
                                            .filter { it.isNotEmpty() }
                                        if (currentList.none { it.equals(existingTag, ignoreCase = true) }) {
                                            tagsInput = (currentList + existingTag).joinToString(", ")
                                        }
                                    },
                                    label = { Text("#$existingTag") }
                                )
                            }
                        }
                    }
                }
            },
            confirmButton = {
                Button(onClick = {
                    val updated = tagsInput.split(",").map { it.trim() }.filter { it.isNotEmpty() }
                    viewModel.updateTags(updated)
                    showTagsDialog = false
                }) {
                    Text("Save")
                }
            },
            dismissButton = {
                TextButton(onClick = { showTagsDialog = false }) {
                    Text("Cancel")
                }
            }
        )
    }

    if (showLogPlayNoteDialog) {
        LogPlayNoteDialog(
            onConfirm = { note ->
                viewModel.recordPlay(note)
                showLogPlayNoteDialog = false
            },
            onDismiss = { showLogPlayNoteDialog = false }
        )
    }

    previewImage?.let { (model, caption) ->
        FullScreenImageDialog(
            imageModel = model,
            caption = caption,
            onDismiss = { previewImage = null }
        )
    }
}

// --- Share Formatting Helper ---

/**
 * Formats a human-readable plain-text summary of [item] (artist, title, year, barcode, label,
 * shelf location, and numbered tracklist) suitable for Android's `ACTION_SEND` share sheet.
 */
private fun buildShareText(item: CdWithTracks): String {
    val cd = item.cd
    return buildString {
        append("${cd.artist} — ${cd.title}")
        cd.releaseYear?.let { append(" ($it)") }
        appendLine()
        if (cd.barcode.isNotBlank()) appendLine("Barcode: ${cd.barcode}")
        if (!cd.label.isNullOrBlank()) {
            val cat = cd.catalogNumber?.let { " ($it)" }.orEmpty()
            appendLine("Label: ${cd.label}$cat")
        }
        if (cd.location.isNotBlank()) appendLine("Shelf: ${cd.location}")
        val tracks = item.sortedTracks
        if (tracks.isNotEmpty()) {
            appendLine()
            appendLine("Tracks:")
            tracks.forEach { track ->
                val dur = track.durationMs?.let { " (${BarcodeUtils.formatDuration(it)})" }.orEmpty()
                appendLine("${track.trackNumberDisplay}. ${track.title}$dur")
            }
        }
    }.trim()
}
