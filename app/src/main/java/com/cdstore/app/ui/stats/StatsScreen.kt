// Copyright 2026 Paul Shaw
// SPDX-License-Identifier: Apache-2.0

package com.cdstore.app.ui.stats

import android.content.ActivityNotFoundException
import android.content.Intent
import androidx.compose.foundation.background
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
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.ArrowBack
import androidx.compose.material.icons.automirrored.filled.FactCheck
import androidx.compose.material.icons.filled.GridOn
import androidx.compose.material3.Card
import androidx.compose.material3.CardDefaults
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.Scaffold
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.material3.TopAppBar
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.remember
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.drawWithCache
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Path
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.cdstore.app.R
import com.cdstore.app.data.backup.CollageMode
import com.cdstore.app.data.local.CdCondition
import com.cdstore.app.data.local.PortfolioSnapshotEntity
import com.cdstore.app.data.media.CdMediaStore
import com.cdstore.app.data.media.MediaCategory
import com.cdstore.app.ui.components.AlbumCoverImage
import com.cdstore.app.ui.theme.LocalAppCurrency
import com.cdstore.app.util.PriceUtils
import java.time.Instant
import java.time.ZoneId
import java.time.format.DateTimeFormatter

/**
 * Typed filter actions emitted when the user taps a KPI tile or breakdown bar on [StatsScreen]
 * to jump back to [com.cdstore.app.ui.collection.CollectionScreen] pre-filtered to that facet.
 */
sealed interface StatsDrillDown {
    data object Wishlist : StatsDrillDown
    data object LoanedOut : StatsDrillDown
    data object Ripped : StatsDrillDown
    data class Artist(val artist: String) : StatsDrillDown
    data class Genre(val genre: String) : StatsDrillDown
    data class Location(val location: String) : StatsDrillDown
    data class Condition(val condition: CdCondition) : StatsDrillDown
    data class Tag(val tag: String) : StatsDrillDown
    data class Decade(val decadeStart: Int) : StatsDrillDown
}

/**
 * Collection analytics dashboard displaying library KPIs, a shareable 3×3 album cover collage
 * generator, spend vs. estimated value summary, historical value chart, tappable drill-down
 * breakdown bar charts, and the top-5 most played CDs.
 */
@OptIn(ExperimentalMaterial3Api::class, ExperimentalLayoutApi::class)
@Composable
fun StatsScreen(
    viewModel: StatsViewModel,
    mediaStore: CdMediaStore,
    onNavigateBack: () -> Unit,
    onOpenCdDetail: (Long) -> Unit,
    onOpenLibraryHealth: () -> Unit = {},
    onDrillDown: (StatsDrillDown) -> Unit = {}
) {
    val stats by viewModel.stats.collectAsStateWithLifecycle()
    val valueHistory by viewModel.valueHistory.collectAsStateWithLifecycle()
    val isGeneratingCollage by viewModel.isGeneratingCollage.collectAsStateWithLifecycle()
    val pendingCollageUri by viewModel.pendingCollageUri.collectAsStateWithLifecycle()
    val statusBanner by viewModel.statusBanner.collectAsStateWithLifecycle()
    val context = LocalContext.current
    val currency = LocalAppCurrency.current

    // --- Collage Share Side Effect ---

    // Consume the one-shot FileProvider URI before launching the Android share sheet so
    // configuration changes or returning from the chooser never re-open the share dialog.
    LaunchedEffect(pendingCollageUri) {
        val uri = pendingCollageUri ?: return@LaunchedEffect
        viewModel.consumePendingCollage()
        val intent = Intent(Intent.ACTION_SEND).apply {
            type = "image/png"
            putExtra(Intent.EXTRA_STREAM, uri)
            putExtra(Intent.EXTRA_SUBJECT, "My CDStore 3×3 Collage")
            addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION)
        }
        try {
            context.startActivity(Intent.createChooser(intent, "Share 3×3 CD Collage"))
        } catch (_: ActivityNotFoundException) {
            // Gracefully ignore devices/emulators with no image share targets installed.
        }
    }

    Scaffold(
        topBar = {
            TopAppBar(
                title = { Text(stringResource(R.string.title_stats)) },
                navigationIcon = {
                    IconButton(onClick = onNavigateBack) {
                        Icon(
                            Icons.AutoMirrored.Filled.ArrowBack,
                            contentDescription = stringResource(R.string.cd_navigate_back)
                        )
                    }
                },
                actions = {
                    IconButton(onClick = onOpenLibraryHealth) {
                        Icon(
                            Icons.AutoMirrored.Filled.FactCheck,
                            contentDescription = stringResource(R.string.title_health)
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
                    .widthIn(max = 840.dp)
                    .fillMaxWidth()
                    .verticalScroll(rememberScrollState())
                    .padding(16.dp),
                verticalArrangement = Arrangement.spacedBy(16.dp)
            ) {
            // --- Empty State ---
            if (stats.ownedCount == 0 && stats.wishlistCount == 0) {
                Card(
                    modifier = Modifier.fillMaxWidth(),
                    shape = RoundedCornerShape(16.dp),
                    colors = CardDefaults.cardColors(
                        containerColor = MaterialTheme.colorScheme.surfaceVariant.copy(alpha = 0.45f)
                    )
                ) {
                    Column(
                        modifier = Modifier
                            .fillMaxWidth()
                            .padding(24.dp),
                        horizontalAlignment = Alignment.CenterHorizontally,
                        verticalArrangement = Arrangement.spacedBy(8.dp)
                    ) {
                        Text(
                            text = "No collection stats yet",
                            style = MaterialTheme.typography.titleMedium,
                            fontWeight = FontWeight.Bold
                        )
                        Text(
                            text = "Scan or add a few CDs to see listening streaks, value history, top artists, genres, and shelf breakdowns.",
                            style = MaterialTheme.typography.bodySmall,
                            color = MaterialTheme.colorScheme.onSurfaceVariant
                        )
                    }
                }
                return@Column
            }

            // --- KPI Summary Rows ---
            // KPI Row 1
            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.spacedBy(10.dp)
            ) {
                KpiCard("Owned CDs", stats.ownedCount.toString(), Modifier.weight(1f))
                KpiCard("Total Discs", stats.totalDiscs.toString(), Modifier.weight(1f))
                KpiCard("Artists", stats.uniqueArtists.toString(), Modifier.weight(1f))
            }

            // KPI Row 2
            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.spacedBy(10.dp)
            ) {
                KpiCard(
                    label = "Wishlist",
                    value = stats.wishlistCount.toString(),
                    modifier = Modifier.weight(1f),
                    onClick = if (stats.wishlistCount > 0) {
                        { onDrillDown(StatsDrillDown.Wishlist) }
                    } else null
                )
                KpiCard(
                    label = "Loaned Out",
                    value = stats.loanedOutCount.toString(),
                    modifier = Modifier.weight(1f),
                    onClick = if (stats.loanedOutCount > 0) {
                        { onDrillDown(StatsDrillDown.LoanedOut) }
                    } else null
                )
                KpiCard("Total Plays", stats.totalPlays.toString(), Modifier.weight(1f))
            }

            // KPI Row 3 (Rip progress & listening activity)
            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.spacedBy(10.dp)
            ) {
                KpiCard(
                    label = "Ripped",
                    value = "${stats.rippedCount}/${stats.ownedCount}",
                    modifier = Modifier.weight(1f),
                    onClick = if (stats.rippedCount > 0) {
                        { onDrillDown(StatsDrillDown.Ripped) }
                    } else null
                )
                KpiCard("Month Plays", stats.playsThisMonth.toString(), Modifier.weight(1f))
                KpiCard("Streak", "${stats.listeningStreakDays}d", Modifier.weight(1f))
            }

            // --- Shareable 3×3 Album Cover Collage Card ---
            if (stats.ownedCount > 0) {
                Card(
                    modifier = Modifier.fillMaxWidth(),
                    shape = RoundedCornerShape(16.dp),
                    colors = CardDefaults.cardColors(
                        containerColor = MaterialTheme.colorScheme.secondaryContainer.copy(alpha = 0.35f)
                    )
                ) {
                    Column(
                        modifier = Modifier.padding(16.dp),
                        verticalArrangement = Arrangement.spacedBy(8.dp)
                    ) {
                        Row(verticalAlignment = Alignment.CenterVertically) {
                            Icon(Icons.Filled.GridOn, contentDescription = null, modifier = Modifier.size(18.dp))
                            Spacer(modifier = Modifier.width(8.dp))
                            Text(
                                text = "Share 3×3 Album Cover Collage",
                                style = MaterialTheme.typography.titleMedium,
                                fontWeight = FontWeight.Bold
                            )
                        }
                        Text(
                            text = "Generates a high-resolution PNG grid from your album covers to share.",
                            style = MaterialTheme.typography.bodySmall,
                            color = MaterialTheme.colorScheme.onSurfaceVariant
                        )
                        if (isGeneratingCollage) {
                            LinearProgressIndicator(modifier = Modifier.fillMaxWidth())
                        }
                        FlowRow(
                            horizontalArrangement = Arrangement.spacedBy(8.dp),
                            verticalArrangement = Arrangement.spacedBy(4.dp)
                        ) {
                            CollageMode.entries.forEach { mode ->
                                OutlinedButton(
                                    onClick = { viewModel.generateCollage(mode) },
                                    enabled = !isGeneratingCollage
                                ) {
                                    Text(mode.label)
                                }
                            }
                        }
                        if (!statusBanner.isNullOrBlank()) {
                            Row(
                                modifier = Modifier.fillMaxWidth(),
                                horizontalArrangement = Arrangement.SpaceBetween,
                                verticalAlignment = Alignment.CenterVertically
                            ) {
                                Text(
                                    text = statusBanner.orEmpty(),
                                    style = MaterialTheme.typography.labelSmall,
                                    color = MaterialTheme.colorScheme.primary,
                                    modifier = Modifier.weight(1f)
                                )
                                TextButton(onClick = viewModel::clearStatusBanner) { Text("OK") }
                            }
                        }
                    }
                }
            }

            // --- Financial Summary & Portfolio Value History ---
            if (stats.totalSpent != null || stats.totalEstimatedValue != null) {
                Card(
                    modifier = Modifier.fillMaxWidth(),
                    shape = RoundedCornerShape(16.dp),
                    colors = CardDefaults.cardColors(
                        containerColor = MaterialTheme.colorScheme.primaryContainer.copy(alpha = 0.42f)
                    )
                ) {
                    Column(
                        modifier = Modifier.padding(16.dp),
                        verticalArrangement = Arrangement.spacedBy(8.dp)
                    ) {
                        Text(
                            text = "Spend & Collection Value",
                            style = MaterialTheme.typography.titleMedium,
                            fontWeight = FontWeight.Bold
                        )
                        stats.totalSpent?.let { spent ->
                            MetricRow(
                                label = "Total Paid (${stats.pricedCdsCount} CDs priced)",
                                value = PriceUtils.formatCurrency(spent, currency)
                            )
                        }
                        stats.averagePrice?.let { avg ->
                            MetricRow(
                                label = "Average Price Paid",
                                value = PriceUtils.formatCurrency(avg, currency)
                            )
                        }
                        stats.totalEstimatedValue?.let { est ->
                            MetricRow(
                                label = "Estimated Market Value (${stats.valuedCdsCount} CDs)",
                                value = PriceUtils.formatCurrency(est, currency)
                            )
                        }
                        stats.estimatedProfitLoss?.let { delta ->
                            val sign = if (delta >= 0) "+" else "-"
                            MetricRow(
                                label = "Estimated vs. Paid",
                                value = "$sign${PriceUtils.formatCurrency(kotlin.math.abs(delta), currency)}"
                            )
                        }
                    }
                }
            }

            // Require at least 2 recorded portfolio snapshots to plot a meaningful trend line.
            if (valueHistory.size >= 2) {
                ValueHistoryChartCard(snapshots = valueHistory)
            }

            // --- Listening & Collection Breakdown Charts ---
            if (stats.monthlyPlays.any { it.count > 0 }) {
                BarChartCard("Monthly Listening Activity", stats.monthlyPlays)
            }

            if (stats.byDecade.isNotEmpty()) {
                BarChartCard(
                    title = "Albums by Decade",
                    bars = stats.byDecade,
                    onBarClick = { bar ->
                        // Parse display labels like "1990s" back into integer decade start (1990).
                        bar.label.removeSuffix("s").toIntOrNull()?.let { decade ->
                            onDrillDown(StatsDrillDown.Decade(decade))
                        }
                    }
                )
            }
            if (stats.topArtists.isNotEmpty()) {
                BarChartCard(
                    title = "Top Artists",
                    bars = stats.topArtists,
                    onBarClick = { bar -> onDrillDown(StatsDrillDown.Artist(bar.label)) }
                )
            }
            if (stats.topGenres.isNotEmpty()) {
                BarChartCard(
                    title = "Top Genres",
                    bars = stats.topGenres,
                    onBarClick = { bar -> onDrillDown(StatsDrillDown.Genre(bar.label)) }
                )
            }
            if (stats.byCondition.isNotEmpty()) {
                BarChartCard(
                    title = "Condition Breakdown",
                    bars = stats.byCondition,
                    onBarClick = { bar ->
                        val parsed = CdCondition.fromString(bar.label)
                        if (parsed != CdCondition.UNSPECIFIED) {
                            onDrillDown(StatsDrillDown.Condition(parsed))
                        }
                    }
                )
            }
            if (stats.byLocation.isNotEmpty()) {
                BarChartCard(
                    title = "CDs by Shelf / Location",
                    bars = stats.byLocation,
                    onBarClick = { bar -> onDrillDown(StatsDrillDown.Location(bar.label)) }
                )
            }
            if (stats.topTags.isNotEmpty()) {
                BarChartCard(
                    title = "Top Tags",
                    bars = stats.topTags,
                    onBarClick = { bar -> onDrillDown(StatsDrillDown.Tag(bar.label.removePrefix("#"))) }
                )
            }

            // --- Most Played CDs ---
            if (stats.mostPlayed.isNotEmpty()) {
                Card(
                    modifier = Modifier.fillMaxWidth(),
                    shape = RoundedCornerShape(16.dp),
                    colors = CardDefaults.cardColors(
                        containerColor = MaterialTheme.colorScheme.surfaceVariant.copy(alpha = 0.4f)
                    )
                ) {
                    Column(
                        modifier = Modifier.padding(16.dp),
                        verticalArrangement = Arrangement.spacedBy(10.dp)
                    ) {
                        Text(
                            text = "Most Played CDs",
                            style = MaterialTheme.typography.titleMedium,
                            fontWeight = FontWeight.Bold
                        )
                        stats.mostPlayed.forEach { item ->
                            val cd = item.cd
                            val cover = remember(cd.localCoverFileName) {
                                cd.localCoverFileName?.let { mediaStore.resolveDisplayFile(MediaCategory.COVER, it) }
                            }
                            Row(
                                modifier = Modifier
                                    .fillMaxWidth()
                                    .clickable { onOpenCdDetail(cd.id) },
                                verticalAlignment = Alignment.CenterVertically
                            ) {
                                AlbumCoverImage(
                                    coverArtUrl = cd.coverArtUrl,
                                    localCoverFile = cover,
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
                                        text = cd.artist,
                                        style = MaterialTheme.typography.bodySmall,
                                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                                        maxLines = 1,
                                        overflow = TextOverflow.Ellipsis
                                    )
                                }
                                Text(
                                    text = "${cd.playCount}×",
                                    style = MaterialTheme.typography.titleSmall,
                                    fontWeight = FontWeight.Bold,
                                    color = MaterialTheme.colorScheme.primary
                                )
                            }
                        }
                    }
                }
            }

            Spacer(modifier = Modifier.height(16.dp))
        }
        }
    }
}

// --- KPI & Metric Row Components ---

/** Summary metric tile; becomes a clickable drill-down card when [onClick] is supplied. */
@Composable
private fun KpiCard(
    label: String,
    value: String,
    modifier: Modifier = Modifier,
    onClick: (() -> Unit)? = null
) {
    val colors = CardDefaults.cardColors(
        containerColor = MaterialTheme.colorScheme.surfaceVariant.copy(alpha = 0.45f)
    )
    if (onClick != null) {
        Card(
            onClick = onClick,
            modifier = modifier,
            shape = RoundedCornerShape(14.dp),
            colors = colors
        ) {
            KpiCardContent(label = label, value = value)
        }
    } else {
        Card(
            modifier = modifier,
            shape = RoundedCornerShape(14.dp),
            colors = colors
        ) {
            KpiCardContent(label = label, value = value)
        }
    }
}

@Composable
private fun KpiCardContent(label: String, value: String) {
    Column(
        modifier = Modifier
            .fillMaxWidth()
            .padding(12.dp),
        horizontalAlignment = Alignment.CenterHorizontally
    ) {
        Text(
            text = value,
            style = MaterialTheme.typography.headlineSmall,
            fontWeight = FontWeight.Bold,
            color = MaterialTheme.colorScheme.primary
        )
        Text(
            text = label,
            style = MaterialTheme.typography.labelSmall,
            color = MaterialTheme.colorScheme.onSurfaceVariant,
            maxLines = 1,
            overflow = TextOverflow.Ellipsis
        )
    }
}

/** Key-value row used inside the Spend & Collection Value summary card. */
@Composable
private fun MetricRow(label: String, value: String) {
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
            style = MaterialTheme.typography.bodyMedium,
            fontWeight = FontWeight.Bold
        )
    }
}

// --- Horizontal Bar Chart Card ---

/**
 * Card rendering a list of proportional horizontal [StatBar] rows.
 * When [onBarClick] is non-null, displays a "Tap to filter" hint and turns each bar row into an
 * accessible drill-down trigger.
 */
@Composable
private fun BarChartCard(
    title: String,
    bars: List<StatBar>,
    onBarClick: ((StatBar) -> Unit)? = null
) {
    val maxCount = remember(bars) {
        (bars.maxOfOrNull { it.count } ?: 1).coerceAtLeast(1)
    }
    Card(
        modifier = Modifier.fillMaxWidth(),
        shape = RoundedCornerShape(16.dp),
        colors = CardDefaults.cardColors(
            containerColor = MaterialTheme.colorScheme.surfaceVariant.copy(alpha = 0.4f)
        )
    ) {
        Column(
            modifier = Modifier.padding(16.dp),
            verticalArrangement = Arrangement.spacedBy(10.dp)
        ) {
            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.SpaceBetween,
                verticalAlignment = Alignment.CenterVertically
            ) {
                Text(
                    text = title,
                    style = MaterialTheme.typography.titleMedium,
                    fontWeight = FontWeight.Bold
                )
                if (onBarClick != null) {
                    Text(
                        text = "Tap to filter",
                        style = MaterialTheme.typography.labelSmall,
                        color = MaterialTheme.colorScheme.outline
                    )
                }
            }
            bars.forEach { bar ->
                // Floor bar width at 5% so small non-zero buckets remain visually legible.
                val fraction = (bar.count.toFloat() / maxCount.toFloat()).coerceIn(0.05f, 1f)
                val rowModifier = if (onBarClick != null) {
                    Modifier
                        .fillMaxWidth()
                        .clip(RoundedCornerShape(6.dp))
                        .clickable(onClickLabel = "Filter by ${bar.label}") { onBarClick(bar) }
                        .padding(vertical = 2.dp)
                        .semantics(mergeDescendants = true) {
                            contentDescription = "${bar.label}: ${bar.count}. Tap to filter collection."
                        }
                } else {
                    Modifier.semantics(mergeDescendants = true) {
                        contentDescription = "${bar.label}: ${bar.count}"
                    }
                }
                Column(
                    modifier = rowModifier,
                    verticalArrangement = Arrangement.spacedBy(3.dp)
                ) {
                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        horizontalArrangement = Arrangement.SpaceBetween
                    ) {
                        Text(
                            text = bar.label,
                            style = MaterialTheme.typography.bodySmall,
                            maxLines = 1,
                            overflow = TextOverflow.Ellipsis,
                            modifier = Modifier.weight(1f)
                        )
                        Spacer(modifier = Modifier.width(8.dp))
                        Text(
                            text = bar.count.toString(),
                            style = MaterialTheme.typography.labelMedium,
                            fontWeight = FontWeight.SemiBold,
                            color = MaterialTheme.colorScheme.primary
                        )
                    }
                    Box(
                        modifier = Modifier
                            .fillMaxWidth()
                            .height(8.dp)
                            .clip(RoundedCornerShape(4.dp))
                            .background(MaterialTheme.colorScheme.surfaceVariant)
                    ) {
                        Box(
                            modifier = Modifier
                                .fillMaxWidth(fraction)
                                .height(8.dp)
                                .clip(RoundedCornerShape(4.dp))
                                .background(MaterialTheme.colorScheme.primary)
                        )
                    }
                }
            }
        }
    }
}

// --- Portfolio Value History Line Chart ---

/**
 * Dual-series line chart plotting historical portfolio snapshots (`totalEstimatedValue` vs. `totalSpent`)
 * on a shared Y-axis scale. Expects [snapshots] to be chronologically ordered with at least 2 entries.
 */
@Composable
private fun ValueHistoryChartCard(snapshots: List<PortfolioSnapshotEntity>) {
    val currency = LocalAppCurrency.current
    val lineColor = MaterialTheme.colorScheme.primary
    val spendColor = MaterialTheme.colorScheme.secondary
    val gridColor = MaterialTheme.colorScheme.outlineVariant
    val dateFmt = remember {
        DateTimeFormatter.ofPattern("MMM d").withZone(ZoneId.systemDefault())
    }
    val latest = snapshots.last()
    val first = snapshots.first()

    Card(
        modifier = Modifier.fillMaxWidth(),
        shape = RoundedCornerShape(16.dp),
        colors = CardDefaults.cardColors(
            containerColor = MaterialTheme.colorScheme.surfaceVariant.copy(alpha = 0.4f)
        )
    ) {
        Column(
            modifier = Modifier.padding(16.dp),
            verticalArrangement = Arrangement.spacedBy(8.dp)
        ) {
            Text(
                text = "Collection Value History",
                style = MaterialTheme.typography.titleMedium,
                fontWeight = FontWeight.Bold
            )
            val (minVal, maxVal) = remember(snapshots) {
                val max = snapshots.maxOf { maxOf(it.totalEstimatedValue, it.totalSpent) }.coerceAtLeast(1.0)
                val min = snapshots.minOf { minOf(it.totalEstimatedValue, it.totalSpent) }.coerceAtLeast(0.0)
                min to max
            }
            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.spacedBy(16.dp),
                verticalAlignment = Alignment.CenterVertically
            ) {
                Row(
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(6.dp)
                ) {
                    Box(
                        modifier = Modifier
                            .size(width = 14.dp, height = 4.dp)
                            .clip(RoundedCornerShape(2.dp))
                            .background(lineColor)
                    )
                    Text(
                        text = "Est. Value (${PriceUtils.formatCurrency(latest.totalEstimatedValue, currency)})",
                        style = MaterialTheme.typography.labelSmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant
                    )
                }
                Row(
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(6.dp)
                ) {
                    Box(
                        modifier = Modifier
                            .size(width = 14.dp, height = 4.dp)
                            .clip(RoundedCornerShape(2.dp))
                            .background(spendColor)
                    )
                    Text(
                        text = "Paid (${PriceUtils.formatCurrency(latest.totalSpent, currency)})",
                        style = MaterialTheme.typography.labelSmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant
                    )
                }
            }
            val chartA11y = "Portfolio value chart with ${snapshots.size} snapshots. " +
                "Latest estimated value ${PriceUtils.formatCurrency(latest.totalEstimatedValue, currency)}, " +
                "total paid ${PriceUtils.formatCurrency(latest.totalSpent, currency)}."
            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.spacedBy(8.dp),
                verticalAlignment = Alignment.CenterVertically
            ) {
                Column(
                    modifier = Modifier.height(120.dp),
                    verticalArrangement = Arrangement.SpaceBetween
                ) {
                    Text(
                        text = PriceUtils.formatCurrency(maxVal, currency),
                        style = MaterialTheme.typography.labelSmall,
                        color = MaterialTheme.colorScheme.outline
                    )
                    Text(
                        text = PriceUtils.formatCurrency(minVal, currency),
                        style = MaterialTheme.typography.labelSmall,
                        color = MaterialTheme.colorScheme.outline
                    )
                }
                // Cache Path and Stroke objects across redraws; rebuild only when snapshots or bounds change.
                Box(
                    modifier = Modifier
                        .weight(1f)
                        .height(120.dp)
                        .semantics { contentDescription = chartA11y }
                        .drawWithCache {
                            // Guard against zero range when all snapshots have identical spend and value.
                            val range = (maxVal - minVal).coerceAtLeast(1.0)
                            val spentStroke = Stroke(width = 4f, cap = StrokeCap.Round)
                            val valueStroke = Stroke(width = 5f, cap = StrokeCap.Round)

                            // Projects snapshot indices linearly across X and values onto Y with 8px vertical
                            // insets so round stroke caps do not clip at the top or bottom canvas edges.
                            fun buildPath(selector: (PortfolioSnapshotEntity) -> Double): Path {
                                val path = Path()
                                snapshots.forEachIndexed { idx, snap ->
                                    val x = if (snapshots.size == 1) {
                                        size.width / 2f
                                    } else {
                                        size.width * (idx.toFloat() / (snapshots.size - 1).toFloat())
                                    }
                                    val norm = ((selector(snap) - minVal) / range).toFloat().coerceIn(0f, 1f)
                                    val y = size.height - (norm * (size.height - 16f) + 8f)
                                    if (idx == 0) path.moveTo(x, y) else path.lineTo(x, y)
                                }
                                return path
                            }

                            val spentPath = buildPath { it.totalSpent }
                            val valuePath = buildPath { it.totalEstimatedValue }

                            onDrawBehind {
                                // Horizontal guide lines (top, middle, bottom)
                                for (i in 0..2) {
                                    val y = size.height * (i / 2f)
                                    drawLine(gridColor, Offset(0f, y), Offset(size.width, y), strokeWidth = 1f)
                                }
                                // Draw spend line first so the thicker estimated-value line remains foregrounded on overlap.
                                drawPath(spentPath, color = spendColor, style = spentStroke)
                                drawPath(valuePath, color = lineColor, style = valueStroke)
                            }
                        }
                )
            }
            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.SpaceBetween
            ) {
                Text(
                    text = dateFmt.format(Instant.ofEpochMilli(first.recordedAtEpochMs)),
                    style = MaterialTheme.typography.labelSmall,
                    color = MaterialTheme.colorScheme.outline
                )
                Text(
                    text = "${snapshots.size} snapshots",
                    style = MaterialTheme.typography.labelSmall,
                    color = MaterialTheme.colorScheme.outline
                )
                Text(
                    text = dateFmt.format(Instant.ofEpochMilli(latest.recordedAtEpochMs)),
                    style = MaterialTheme.typography.labelSmall,
                    color = MaterialTheme.colorScheme.outline
                )
            }
        }
    }
}
