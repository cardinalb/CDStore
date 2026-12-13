// Copyright 2026 Paul Shaw
// SPDX-License-Identifier: Apache-2.0

package com.cdstore.app.ui.components

import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.gestures.detectTapGestures
import androidx.compose.foundation.gestures.rememberTransformableState
import androidx.compose.foundation.gestures.transformable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.aspectRatio
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Album
import androidx.compose.material.icons.filled.CalendarMonth
import androidx.compose.material.icons.filled.Close
import androidx.compose.material.icons.filled.Star
import androidx.compose.material.icons.filled.WarningAmber
import androidx.compose.material.icons.outlined.StarBorder
import androidx.compose.material3.Card
import androidx.compose.material3.CardDefaults
import androidx.compose.material3.DatePicker
import androidx.compose.material3.DatePickerDialog
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.material3.rememberDatePickerState
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableFloatStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.clearAndSetSemantics
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.role
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import androidx.compose.ui.window.Dialog
import androidx.compose.ui.window.DialogProperties
import coil.compose.AsyncImage
import coil.request.ImageRequest
import coil.size.Precision
import com.cdstore.app.data.local.CdCondition
import com.cdstore.app.data.local.CdEntity
import com.cdstore.app.ui.theme.StarAmber
import com.cdstore.app.util.DateUtils
import com.cdstore.app.util.UrlSafety
import java.io.File

// --- Artwork & Full-Screen Zoom Viewer ---

/**
 * Square (`1:1`) album cover thumbnail that prefers [localCoverFile], falls back to an
 * HTTPS-sanitized [coverArtUrl], and displays a vinyl/disc placeholder icon until loaded
 * or if both sources fail.
 *
 * Load error flags are keyed to `(localCoverFile, safeRemoteUrl)` so changing the cover
 * automatically retries loading.
 */
@Composable
fun AlbumCoverImage(
    coverArtUrl: String?,
    contentDescription: String,
    modifier: Modifier = Modifier,
    localCoverFile: File? = null,
    cornerRadius: Dp = 10.dp
) {
    val context = LocalContext.current
    val safeRemoteUrl = remember(coverArtUrl) { UrlSafety.sanitizeHttpsUrl(coverArtUrl) }
    var localLoadFailed by remember(localCoverFile, safeRemoteUrl) { mutableStateOf(false) }
    var remoteLoadFailed by remember(localCoverFile, safeRemoteUrl) { mutableStateOf(false) }

    // Avoid synchronous File.exists() on the Main Thread: let Coil try localCoverFile on IO first,
    // seamlessly falling back to validated HTTPS coverArtUrl if the local file is missing or unreadable.
    val usingLocal = localCoverFile != null && !localLoadFailed
    val imageModel: Any? = when {
        usingLocal -> localCoverFile
        safeRemoteUrl != null && !remoteLoadFailed -> safeRemoteUrl
        else -> null
    }
    // Disable crossfade for already-local files so scrolling lists paint instantaneously, and use
    // Precision.INEXACT so Coil can reuse cached bitmaps across compact, list, and grid sizes.
    val imageRequest = remember(context, imageModel, usingLocal) {
        imageModel?.let { data ->
            ImageRequest.Builder(context)
                .data(data)
                .crossfade(!usingLocal)
                .precision(Precision.INEXACT)
                .build()
        }
    }

    Box(
        modifier = modifier
            .aspectRatio(1f)
            .clip(RoundedCornerShape(cornerRadius))
            .background(MaterialTheme.colorScheme.surfaceVariant),
        contentAlignment = Alignment.Center
    ) {
        // Keep the placeholder behind the opaque AsyncImage instead of toggling state on onSuccess,
        // avoiding an extra recomposition of every visible card while scrolling.
        Icon(
            imageVector = Icons.Filled.Album,
            contentDescription = null,
            tint = MaterialTheme.colorScheme.onSurfaceVariant.copy(alpha = 0.45f),
            modifier = Modifier.fillMaxSize(0.48f)
        )
        if (imageRequest != null) {
            AsyncImage(
                model = imageRequest,
                contentDescription = contentDescription,
                contentScale = ContentScale.Crop,
                onError = {
                    if (usingLocal) {
                        localLoadFailed = true
                    } else {
                        remoteLoadFailed = true
                    }
                },
                modifier = Modifier.fillMaxSize()
            )
        }
    }
}

/**
 * Full-bleed modal artwork viewer (`usePlatformDefaultWidth = false`) with pinch-to-zoom,
 * pan, and double-tap zoom gestures.
 *
 * Gesture invariants:
 * - Scale is clamped to `1x..5x`; panning is enabled only while zoomed (`scale > 1.01f`) and
 *   snaps back to [Offset.Zero] when zoomed all the way out.
 * - Double-tapping toggles between `1x` (resetting pan) and `2.5x`.
 * - Single-tapping dismisses the dialog only when unzoomed (`scale <= 1.05f`) to avoid
 *   accidental closes while inspecting zoomed details.
 *
 * @param fallbackModel Optional secondary image model (e.g., an HTTPS URL) tried automatically
 * by Coil on IO if [imageModel] (e.g., a local cover file) fails to load, avoiding synchronous
 * `File.exists()` checks on the Main thread.
 */
@Composable
fun FullScreenImageDialog(
    imageModel: Any,
    caption: String,
    onDismiss: () -> Unit,
    fallbackModel: Any? = null
) {
    // Reset zoom/pan and fallback state whenever a different image model is opened.
    var scale by remember(imageModel, fallbackModel) { mutableFloatStateOf(1f) }
    var offset by remember(imageModel, fallbackModel) { mutableStateOf(Offset.Zero) }
    var primaryLoadFailed by remember(imageModel, fallbackModel) { mutableStateOf(false) }
    val activeModel = if (primaryLoadFailed && fallbackModel != null) fallbackModel else imageModel
    val transformState = rememberTransformableState { zoomChange, panChange, _ ->
        val nextScale = (scale * zoomChange).coerceIn(1f, 5f)
        scale = nextScale
        offset = if (nextScale > 1.01f) {
            offset + panChange
        } else {
            Offset.Zero
        }
    }

    Dialog(
        onDismissRequest = onDismiss,
        properties = DialogProperties(usePlatformDefaultWidth = false)
    ) {
        Box(
            modifier = Modifier
                .fillMaxSize()
                .background(Color.Black.copy(alpha = 0.94f))
                .pointerInput(Unit) {
                    detectTapGestures(
                        onDoubleTap = {
                            if (scale > 1.1f) {
                                scale = 1f
                                offset = Offset.Zero
                            } else {
                                scale = 2.5f
                            }
                        },
                        onTap = {
                            if (scale <= 1.05f) onDismiss()
                        }
                    )
                }
                .transformable(state = transformState)
        ) {
            AsyncImage(
                model = activeModel,
                contentDescription = caption.ifBlank { "CD photo" },
                contentScale = ContentScale.Fit,
                onError = {
                    if (!primaryLoadFailed && fallbackModel != null) {
                        primaryLoadFailed = true
                    }
                },
                modifier = Modifier
                    .fillMaxSize()
                    .padding(16.dp)
                    .graphicsLayer(
                        scaleX = scale,
                        scaleY = scale,
                        translationX = offset.x,
                        translationY = offset.y
                    )
            )
            IconButton(
                onClick = onDismiss,
                modifier = Modifier
                    .align(Alignment.TopEnd)
                    .padding(16.dp)
            ) {
                Icon(
                    imageVector = Icons.Filled.Close,
                    contentDescription = "Close preview",
                    tint = Color.White
                )
            }
            Surface(
                color = Color.Black.copy(alpha = 0.65f),
                shape = RoundedCornerShape(10.dp),
                modifier = Modifier
                    .align(Alignment.BottomCenter)
                    .padding(24.dp)
            ) {
                val hint = if (scale > 1.05f) {
                    "Double-tap to reset zoom"
                } else {
                    "Pinch or double-tap to zoom"
                }
                Text(
                    text = if (caption.isNotBlank()) "$caption • $hint" else hint,
                    color = Color.White,
                    style = MaterialTheme.typography.bodySmall,
                    modifier = Modifier.padding(horizontal = 14.dp, vertical = 8.dp)
                )
            }
        }
    }
}

// --- Rating & Condition Indicators ---

/**
 * 5-star rating row supporting both read-only display and interactive editing.
 *
 * When [onRatingChanged] is `null`, child icons are merged into a single semantic description
 * for TalkBack; when interactive, each star acts as a button and tapping the currently selected
 * star clears the rating back to `0`.
 */
@Composable
fun StarRatingBar(
    rating: Int,
    modifier: Modifier = Modifier,
    starSize: Dp = 20.dp,
    onRatingChanged: ((Int) -> Unit)? = null
) {
    val rowModifier = if (onRatingChanged == null) {
        modifier.clearAndSetSemantics {
            contentDescription = if (rating > 0) "Rated $rating out of 5 stars" else "Not rated"
        }
    } else {
        modifier
    }
    Row(
        modifier = rowModifier,
        horizontalArrangement = Arrangement.spacedBy(2.dp),
        verticalAlignment = Alignment.CenterVertically
    ) {
        for (i in 1..5) {
            val filled = i <= rating
            val iconModifier = if (onRatingChanged != null) {
                Modifier
                    .size(starSize)
                    .semantics {
                        role = Role.Button
                        contentDescription = if (i == rating) "Clear $i star rating" else "Set rating to $i out of 5 stars"
                    }
                    .clickable {
                        onRatingChanged(if (i == rating) 0 else i)
                    }
            } else {
                Modifier.size(starSize)
            }
            Icon(
                imageVector = if (filled) Icons.Filled.Star else Icons.Outlined.StarBorder,
                contentDescription = null,
                tint = if (filled) StarAmber else MaterialTheme.colorScheme.outline.copy(alpha = 0.6f),
                modifier = iconModifier
            )
        }
    }
}

/**
 * Compact Goldmine condition grade pill displaying [CdCondition.shortLabel].
 * Renders nothing when [condition] is [CdCondition.UNSPECIFIED].
 */
@Composable
fun ConditionBadge(
    condition: CdCondition,
    modifier: Modifier = Modifier
) {
    if (condition == CdCondition.UNSPECIFIED) return
    Surface(
        modifier = modifier,
        shape = RoundedCornerShape(6.dp),
        color = MaterialTheme.colorScheme.secondaryContainer
    ) {
        Text(
            text = condition.shortLabel,
            style = MaterialTheme.typography.labelSmall,
            fontWeight = FontWeight.SemiBold,
            color = MaterialTheme.colorScheme.onSecondaryContainer,
            modifier = Modifier.padding(horizontal = 6.dp, vertical = 2.dp)
        )
    }
}

// --- Duplicate Warning Card ---

/**
 * Highlighted warning card displaying up to 3 existing library copies that match a CD currently
 * being added or scanned, with one-tap navigation to inspect each existing record.
 */
@Composable
fun DuplicateWarningCard(
    duplicates: List<CdEntity>,
    onOpenExisting: (Long) -> Unit,
    modifier: Modifier = Modifier,
    localCoverResolver: ((String) -> File?)? = null
) {
    if (duplicates.isEmpty()) return
    Card(
        modifier = modifier.fillMaxWidth(),
        colors = CardDefaults.cardColors(
            containerColor = MaterialTheme.colorScheme.tertiaryContainer
        )
    ) {
        Column(modifier = Modifier.padding(14.dp)) {
            Row(verticalAlignment = Alignment.CenterVertically) {
                Icon(
                    imageVector = Icons.Filled.WarningAmber,
                    contentDescription = "Duplicate warning",
                    tint = MaterialTheme.colorScheme.onTertiaryContainer
                )
                Spacer(modifier = Modifier.width(8.dp))
                Text(
                    text = if (duplicates.size == 1) {
                        "You already own this CD"
                    } else {
                        "You already own ${duplicates.size} matching copies"
                    },
                    style = MaterialTheme.typography.titleSmall,
                    fontWeight = FontWeight.Bold,
                    color = MaterialTheme.colorScheme.onTertiaryContainer
                )
            }
            Spacer(modifier = Modifier.height(8.dp))
            duplicates.take(3).forEach { existing ->
                Row(
                    modifier = Modifier
                        .fillMaxWidth()
                        .padding(vertical = 4.dp),
                    verticalAlignment = Alignment.CenterVertically
                ) {
                    AlbumCoverImage(
                        coverArtUrl = existing.coverArtUrl,
                        localCoverFile = existing.localCoverFileName?.let { localCoverResolver?.invoke(it) },
                        contentDescription = existing.title,
                        modifier = Modifier.size(40.dp),
                        cornerRadius = 6.dp
                    )
                    Spacer(modifier = Modifier.width(10.dp))
                    Column(modifier = Modifier.weight(1f)) {
                        Text(
                            text = existing.title,
                            style = MaterialTheme.typography.bodyMedium,
                            fontWeight = FontWeight.SemiBold,
                            color = MaterialTheme.colorScheme.onTertiaryContainer,
                            maxLines = 1,
                            overflow = TextOverflow.Ellipsis
                        )
                        val meta = buildList {
                            add(existing.artist)
                            if (existing.location.isNotBlank()) add(existing.location)
                            if (existing.condition != CdCondition.UNSPECIFIED) add(existing.condition.shortLabel)
                        }.joinToString(" • ")
                        Text(
                            text = meta,
                            style = MaterialTheme.typography.bodySmall,
                            color = MaterialTheme.colorScheme.onTertiaryContainer.copy(alpha = 0.85f),
                            maxLines = 1,
                            overflow = TextOverflow.Ellipsis
                        )
                    }
                    TextButton(onClick = { onOpenExisting(existing.id) }) {
                        Text("View")
                    }
                }
            }
        }
    }
}

// --- ISO-8601 Date Inputs ---

/**
 * Material 3 calendar date picker dialog reading and emitting ISO-8601 `YYYY-MM-DD` strings.
 *
 * Converts dates through UTC-midnight epoch milliseconds ([DateUtils.utcMillisFromIsoDate] /
 * [DateUtils.isoDateFromUtcMillis]) as required by Material 3's [DatePicker] to prevent
 * local-timezone day-shift discrepancies.
 */
@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun IsoDatePickerDialog(
    initialDateText: String,
    onDateSelected: (String) -> Unit,
    onDismiss: () -> Unit
) {
    val initialMillis = remember(initialDateText) {
        DateUtils.utcMillisFromIsoDate(initialDateText) ?: System.currentTimeMillis()
    }
    val datePickerState = rememberDatePickerState(initialSelectedDateMillis = initialMillis)
    DatePickerDialog(
        onDismissRequest = onDismiss,
        confirmButton = {
            TextButton(
                onClick = {
                    val millis = datePickerState.selectedDateMillis
                    if (millis != null) {
                        onDateSelected(DateUtils.isoDateFromUtcMillis(millis))
                    }
                    onDismiss()
                }
            ) {
                Text("OK")
            }
        },
        dismissButton = {
            TextButton(onClick = onDismiss) {
                Text("Cancel")
            }
        }
    ) {
        DatePicker(state = datePickerState)
    }
}

/**
 * Outlined text field for `YYYY-MM-DD` ISO dates paired with a trailing calendar icon that opens
 * [IsoDatePickerDialog], while still allowing direct manual keyboard entry.
 */
@Composable
fun IsoDateTextField(
    value: String,
    onValueChange: (String) -> Unit,
    label: String,
    modifier: Modifier = Modifier,
    placeholder: String = "YYYY-MM-DD"
) {
    var showPicker by remember { mutableStateOf(false) }

    OutlinedTextField(
        value = value,
        onValueChange = onValueChange,
        label = { Text(label) },
        placeholder = { Text(placeholder) },
        singleLine = true,
        trailingIcon = {
            IconButton(onClick = { showPicker = true }) {
                Icon(
                    imageVector = Icons.Filled.CalendarMonth,
                    contentDescription = "Pick $label"
                )
            }
        },
        modifier = modifier
    )

    if (showPicker) {
        IsoDatePickerDialog(
            initialDateText = value,
            onDateSelected = onValueChange,
            onDismiss = { showPicker = false }
        )
    }
}
