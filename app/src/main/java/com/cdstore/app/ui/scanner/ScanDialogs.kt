// Copyright 2026 Paul Shaw
// SPDX-License-Identifier: Apache-2.0

package com.cdstore.app.ui.scanner

import androidx.compose.foundation.Canvas
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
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
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.KeyboardActions
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.CheckCircle
import androidx.compose.material.icons.filled.QrCodeScanner
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Button
import androidx.compose.material3.Card
import androidx.compose.material3.CardDefaults
import androidx.compose.material3.FilterChip
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.SuggestionChip
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.CornerRadius
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.ImeAction
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import com.cdstore.app.data.local.CdCondition
import com.cdstore.app.data.remote.LookupSource
import com.cdstore.app.data.remote.ReleaseSearchCandidate
import com.cdstore.app.ui.components.AlbumCoverImage

// --- Viewfinder & Permission Fallback ---

/**
 * Semi-transparent framing overlay drawn above the live camera preview.
 *
 * Uses a wide, shallow reticle in Spine OCR mode (matching the OCR ROI band) and a taller
 * rectangle in barcode mode, positioned slightly above vertical center so it stays clear of
 * the bottom status/controls card.
 */
@Composable
internal fun ScannerViewfinderOverlay(
    isOcrMode: Boolean,
    modifier: Modifier = Modifier
) {
    Canvas(modifier = modifier) {
        val boxWidth = (size.width * if (isOcrMode) 0.86f else 0.78f)
            .coerceAtMost(size.height * if (isOcrMode) 1.6f else 1.25f)
        val maxBoxHeight = size.height * if (isOcrMode) 0.24f else 0.42f
        val boxHeight = minOf(boxWidth * if (isOcrMode) 0.28f else 0.56f, maxBoxHeight)
        val left = (size.width - boxWidth) / 2f
        // Shift slightly upward (dividing by 2.25 instead of 2) to leave room for the bottom card
        val top = ((size.height - boxHeight) / 2.25f)
            .coerceIn(size.height * 0.14f, (size.height - boxHeight).coerceAtLeast(0f))

        // Draw four scrim rectangles around the cutout to avoid needing offscreen blend-mode compositing
        val scrim = Color.Black.copy(alpha = 0.45f)
        drawRect(color = scrim, topLeft = Offset.Zero, size = Size(size.width, top))
        drawRect(
            color = scrim,
            topLeft = Offset(0f, top + boxHeight),
            size = Size(size.width, size.height - (top + boxHeight))
        )
        drawRect(color = scrim, topLeft = Offset(0f, top), size = Size(left, boxHeight))
        drawRect(
            color = scrim,
            topLeft = Offset(left + boxWidth, top),
            size = Size(size.width - (left + boxWidth), boxHeight)
        )

        drawRoundRect(
            color = Color.White,
            topLeft = Offset(left, top),
            size = Size(boxWidth, boxHeight),
            cornerRadius = CornerRadius(24f, 24f),
            style = Stroke(width = 5f)
        )

        // Center alignment laser: amber for Spine OCR, cyan for Barcode scanning
        drawLine(
            color = if (isOcrMode) Color(0xFFF59E0B).copy(alpha = 0.85f) else Color(0xFF38BDF8).copy(alpha = 0.85f),
            start = Offset(left + 20f, top + boxHeight / 2f),
            end = Offset(left + boxWidth - 20f, top + boxHeight / 2f),
            strokeWidth = 4f
        )
    }
}

/**
 * Fallback view shown when camera permission has not been granted, still letting users type
 * codes manually or jump straight to text-based catalog search.
 */
@Composable
internal fun CameraPermissionPrompt(
    onRequestPermission: () -> Unit,
    onTypeBarcode: () -> Unit,
    onSearchCatalog: () -> Unit
) {
    Column(
        modifier = Modifier
            .fillMaxSize()
            .padding(28.dp),
        horizontalAlignment = Alignment.CenterHorizontally,
        verticalArrangement = Arrangement.Center
    ) {
        Icon(
            imageVector = Icons.Filled.QrCodeScanner,
            contentDescription = null,
            tint = MaterialTheme.colorScheme.primary,
            modifier = Modifier.size(68.dp)
        )
        Spacer(modifier = Modifier.height(16.dp))
        Text(
            text = "Camera Permission Needed",
            style = MaterialTheme.typography.titleLarge,
            fontWeight = FontWeight.Bold,
            textAlign = TextAlign.Center
        )
        Spacer(modifier = Modifier.height(8.dp))
        Text(
            text = "Allow camera access to scan CD barcodes or spine catalog numbers, or type a code below.",
            style = MaterialTheme.typography.bodyMedium,
            color = MaterialTheme.colorScheme.onSurfaceVariant,
            textAlign = TextAlign.Center
        )
        Spacer(modifier = Modifier.height(20.dp))
        Button(
            onClick = onRequestPermission,
            modifier = Modifier.fillMaxWidth()
        ) {
            Text("Grant Camera Permission")
        }
        Spacer(modifier = Modifier.height(10.dp))
        OutlinedButton(
            onClick = onTypeBarcode,
            modifier = Modifier.fillMaxWidth()
        ) {
            Text("Type Barcode Manually")
        }
        Spacer(modifier = Modifier.height(8.dp))
        TextButton(onClick = onSearchCatalog) {
            Text("Search by Title & Artist")
        }
    }
}

// --- Release Edition Selection Card ---

/**
 * Displays a single MusicBrainz or Discogs release candidate when a barcode, catalog number,
 * or text search returns multiple editions. Shows an "Owned" badge if already in the library
 * and includes required attribution for Discogs-sourced entries.
 */
@Composable
fun ReleaseCandidateCard(
    candidate: ReleaseSearchCandidate,
    isAlreadyOwned: Boolean,
    onClick: () -> Unit
) {
    Card(
        modifier = Modifier
            .fillMaxWidth()
            .clickable(onClick = onClick),
        shape = RoundedCornerShape(14.dp),
        colors = CardDefaults.cardColors(
            containerColor = MaterialTheme.colorScheme.surfaceVariant.copy(alpha = 0.45f)
        )
    ) {
        Row(
            modifier = Modifier
                .fillMaxWidth()
                .padding(12.dp),
            verticalAlignment = Alignment.CenterVertically
        ) {
            AlbumCoverImage(
                coverArtUrl = candidate.coverArtThumbnailUrl,
                contentDescription = candidate.title,
                modifier = Modifier.size(64.dp),
                cornerRadius = 8.dp
            )
            Spacer(modifier = Modifier.width(12.dp))
            Column(modifier = Modifier.weight(1f)) {
                Row(
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(6.dp)
                ) {
                    Text(
                        text = candidate.title,
                        style = MaterialTheme.typography.titleSmall,
                        fontWeight = FontWeight.SemiBold,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis,
                        modifier = Modifier.weight(1f, fill = false)
                    )
                    if (candidate.source == LookupSource.DISCOGS) {
                        Surface(
                            shape = RoundedCornerShape(6.dp),
                            color = MaterialTheme.colorScheme.secondaryContainer
                        ) {
                            Text(
                                text = "Discogs",
                                style = MaterialTheme.typography.labelSmall,
                                color = MaterialTheme.colorScheme.onSecondaryContainer,
                                modifier = Modifier.padding(horizontal = 5.dp, vertical = 1.dp)
                            )
                        }
                    }
                    if (isAlreadyOwned) {
                        Surface(
                            shape = RoundedCornerShape(6.dp),
                            color = MaterialTheme.colorScheme.tertiaryContainer
                        ) {
                            Row(
                                modifier = Modifier.padding(horizontal = 6.dp, vertical = 2.dp),
                                verticalAlignment = Alignment.CenterVertically
                            ) {
                                Icon(
                                    imageVector = Icons.Filled.CheckCircle,
                                    contentDescription = null,
                                    tint = MaterialTheme.colorScheme.onTertiaryContainer,
                                    modifier = Modifier.size(12.dp)
                                )
                                Spacer(modifier = Modifier.width(3.dp))
                                Text(
                                    text = "Owned",
                                    style = MaterialTheme.typography.labelSmall,
                                    color = MaterialTheme.colorScheme.onTertiaryContainer
                                )
                            }
                        }
                    }
                }
                Text(
                    text = candidate.artist,
                    style = MaterialTheme.typography.bodyMedium,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis
                )
                val line1 = buildList {
                    candidate.releaseDate?.let { add(it) }
                    candidate.country?.let { add(it) }
                    add(candidate.format)
                    if (candidate.trackCount > 0) add("${candidate.trackCount} tracks")
                }.joinToString(" • ")
                if (line1.isNotEmpty()) {
                    Text(
                        text = line1,
                        style = MaterialTheme.typography.labelSmall,
                        color = MaterialTheme.colorScheme.outline,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis
                    )
                }
                val labelLine = buildList {
                    candidate.label?.let { add(it) }
                    candidate.catalogNumber?.let { add(it) }
                }.joinToString(" • ")
                if (labelLine.isNotEmpty()) {
                    Text(
                        text = labelLine,
                        style = MaterialTheme.typography.labelSmall,
                        color = MaterialTheme.colorScheme.primary,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis
                    )
                }
                if (candidate.source == LookupSource.DISCOGS) {
                    Text(
                        text = "Data provided by Discogs",
                        style = MaterialTheme.typography.labelSmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant
                    )
                }
            }
        }
    }
}

// --- Scanner Input & Batch Defaults Dialogs ---

/**
 * Dialog for manually typing a UPC/EAN barcode or CD spine catalog number, adjusting the
 * soft keyboard type (`Number` vs `Text`) and helper copy to match the active scanner mode.
 */
@Composable
internal fun ManualCodeDialog(
    isCatalogMode: Boolean,
    onDismiss: () -> Unit,
    onSubmit: (String) -> Unit
) {
    var value by remember { mutableStateOf("") }

    AlertDialog(
        onDismissRequest = onDismiss,
        title = { Text(if (isCatalogMode) "Enter Catalog Number" else "Enter Barcode") },
        text = {
            Column {
                Text(
                    text = if (isCatalogMode) {
                        "Type the label catalog # printed on the CD spine (e.g., EK 38112 or CDV 2821)."
                    } else {
                        "Type the UPC or EAN digits printed below the barcode on the CD case."
                    },
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant
                )
                Spacer(modifier = Modifier.height(12.dp))
                OutlinedTextField(
                    value = value,
                    onValueChange = { value = it },
                    label = { Text(if (isCatalogMode) "Catalog Number" else "UPC / EAN Barcode") },
                    singleLine = true,
                    keyboardOptions = KeyboardOptions(
                        keyboardType = if (isCatalogMode) KeyboardType.Text else KeyboardType.Number,
                        imeAction = ImeAction.Search
                    ),
                    keyboardActions = KeyboardActions(
                        onSearch = { if (value.isNotBlank()) onSubmit(value) }
                    ),
                    modifier = Modifier.fillMaxWidth()
                )
            }
        },
        confirmButton = {
            Button(
                onClick = { onSubmit(value) },
                enabled = value.isNotBlank()
            ) {
                Text("Look Up")
            }
        },
        dismissButton = {
            TextButton(onClick = onDismiss) {
                Text("Cancel")
            }
        }
    )
}

/**
 * Dialog for configuring the default shelf location and disc condition automatically applied
 * to every CD saved during Batch Scan or resolved from the Offline Store Queue.
 */
@OptIn(ExperimentalLayoutApi::class)
@Composable
internal fun BatchDefaultsDialog(
    initialCondition: CdCondition,
    initialLocation: String,
    existingLocations: List<String>,
    onDismiss: () -> Unit,
    onSave: (CdCondition, String) -> Unit
) {
    var cond by remember { mutableStateOf(initialCondition) }
    var loc by remember { mutableStateOf(initialLocation) }

    AlertDialog(
        onDismissRequest = onDismiss,
        title = { Text("Batch Scan Defaults") },
        text = {
            Column(verticalArrangement = Arrangement.spacedBy(10.dp)) {
                Text(
                    text = "Applied automatically to every CD saved during Batch Scan.",
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant
                )
                OutlinedTextField(
                    value = loc,
                    onValueChange = { loc = it },
                    label = { Text("Default Shelf / Location") },
                    singleLine = true,
                    modifier = Modifier.fillMaxWidth()
                )
                if (existingLocations.isNotEmpty()) {
                    FlowRow(horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                        existingLocations.take(6).forEach { existing ->
                            SuggestionChip(
                                onClick = { loc = existing },
                                label = { Text(existing) }
                            )
                        }
                    }
                }
                Text("Default Condition", style = MaterialTheme.typography.labelLarge)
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
            Button(onClick = { onSave(cond, loc) }) {
                Text("Apply")
            }
        },
        dismissButton = {
            TextButton(onClick = onDismiss) {
                Text("Cancel")
            }
        }
    )
}
