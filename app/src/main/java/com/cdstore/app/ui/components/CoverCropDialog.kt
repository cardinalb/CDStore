// Copyright 2026 Paul Shaw
// SPDX-License-Identifier: Apache-2.0

package com.cdstore.app.ui.components

import android.graphics.Bitmap
import android.graphics.Canvas
import android.graphics.Matrix
import android.graphics.Paint
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.gestures.detectTransformGestures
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
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.RotateRight
import androidx.compose.material.icons.filled.Refresh
import androidx.compose.material.icons.filled.ZoomIn
import androidx.compose.material.icons.filled.ZoomOut
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Button
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableFloatStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.clipToBounds
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.layout.onSizeChanged
import androidx.compose.ui.unit.IntSize
import androidx.compose.ui.unit.dp
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import java.util.concurrent.atomic.AtomicBoolean

/**
 * Interactive square (`1:1`) album cover cropper dialog supporting pinch-to-zoom (`1x..5x`),
 * drag-to-pan, 90° clockwise rotation, and a rule-of-thirds framing grid.
 *
 * On confirmation, renders the framed square offscreen at `1000 × 1000` pixels on
 * [Dispatchers.Default] and delivers the resulting bitmap to [onConfirmCrop]. Any intermediate
 * rotated bitmap created by this dialog is safely recycled on disposal—or deferred until an
 * in-flight background crop completes—without ever recycling the caller-owned [sourceBitmap].
 */
@Composable
fun CoverCropDialog(
    sourceBitmap: Bitmap,
    onConfirmCrop: (Bitmap) -> Unit,
    onDismiss: () -> Unit
) {
    var rotationDegrees by remember { mutableFloatStateOf(0f) }
    var zoom by remember { mutableFloatStateOf(1f) }
    var offset by remember { mutableStateOf(Offset.Zero) }
    var viewportSize by remember { mutableStateOf(IntSize(1, 1)) }
    var isCropping by remember { mutableStateOf(false) }
    val scope = rememberCoroutineScope()

    // Reuse sourceBitmap at 0° to avoid an unnecessary copy; allocate a rotated copy for 90°/180°/270°.
    val rotatedBitmap = remember(sourceBitmap, rotationDegrees) {
        if (rotationDegrees % 360f == 0f) {
            sourceBitmap
        } else {
            val matrix = Matrix().apply { postRotate(rotationDegrees) }
            Bitmap.createBitmap(sourceBitmap, 0, 0, sourceBitmap.width, sourceBitmap.height, matrix, true)
        }
    }
    // Coordinate safe bitmap recycling between DisposableEffect (Main thread) and renderCroppedSquare
    // (Dispatchers.Default) so rotating or dismissing mid-crop never recycles a bitmap still being drawn.
    val croppingInFlight = remember(rotatedBitmap) { AtomicBoolean(false) }
    val pendingRecycle = remember(rotatedBitmap) { AtomicBoolean(false) }

    DisposableEffect(rotatedBitmap) {
        onDispose {
            if (rotatedBitmap !== sourceBitmap) {
                if (croppingInFlight.get()) {
                    pendingRecycle.set(true)
                } else if (!rotatedBitmap.isRecycled) {
                    rotatedBitmap.recycle()
                }
            }
        }
    }

    val previewImageBitmap = remember(rotatedBitmap) { rotatedBitmap.asImageBitmap() }

    AlertDialog(
        onDismissRequest = { if (!isCropping) onDismiss() },
        title = { Text("Crop Square Cover") },
        text = {
            Column(horizontalAlignment = Alignment.CenterHorizontally) {
                Text(
                    text = "Pinch to zoom and drag to frame the square CD cover.",
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant
                )
                Spacer(modifier = Modifier.height(10.dp))

                Box(
                    modifier = Modifier
                        .fillMaxWidth()
                        .aspectRatio(1f)
                        .clip(RoundedCornerShape(12.dp))
                        .background(Color.Black)
                        .clipToBounds()
                        .onSizeChanged { viewportSize = it }
                        .pointerInput(rotatedBitmap) {
                            detectTransformGestures { _, pan, gestureZoom, _ ->
                                val newZoom = (zoom * gestureZoom).coerceIn(1f, 5f)
                                // Allow panning across the zoomed overflow plus 40% extra slack so
                                // off-center or rectangular source photos can still be framed cleanly.
                                val maxPanX = viewportSize.width * (newZoom - 1f) / 2f + viewportSize.width * 0.4f
                                val maxPanY = viewportSize.height * (newZoom - 1f) / 2f + viewportSize.height * 0.4f
                                zoom = newZoom
                                offset = Offset(
                                    x = (offset.x + pan.x).coerceIn(-maxPanX, maxPanX),
                                    y = (offset.y + pan.y).coerceIn(-maxPanY, maxPanY)
                                )
                            }
                        },
                    contentAlignment = Alignment.Center
                ) {
                    Image(
                        bitmap = previewImageBitmap,
                        contentDescription = "Cover preview",
                        contentScale = ContentScale.Crop,
                        modifier = Modifier
                            .fillMaxSize()
                            .graphicsLayer {
                                scaleX = zoom
                                scaleY = zoom
                                translationX = offset.x
                                translationY = offset.y
                            }
                    )
                    // 3x3 crop rule-of-thirds overlay
                    Canvas(modifier = Modifier.fillMaxSize()) {
                        val lineColor = Color.White.copy(alpha = 0.45f)
                        val thirdW = size.width / 3f
                        val thirdH = size.height / 3f
                        drawLine(lineColor, Offset(thirdW, 0f), Offset(thirdW, size.height), strokeWidth = 1.5f)
                        drawLine(lineColor, Offset(thirdW * 2f, 0f), Offset(thirdW * 2f, size.height), strokeWidth = 1.5f)
                        drawLine(lineColor, Offset(0f, thirdH), Offset(size.width, thirdH), strokeWidth = 1.5f)
                        drawLine(lineColor, Offset(0f, thirdH * 2f), Offset(size.width, thirdH * 2f), strokeWidth = 1.5f)
                    }
                }

                Spacer(modifier = Modifier.height(8.dp))
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.SpaceEvenly,
                    verticalAlignment = Alignment.CenterVertically
                ) {
                    IconButton(onClick = { zoom = (zoom - 0.3f).coerceAtLeast(1f) }) {
                        Icon(Icons.Filled.ZoomOut, contentDescription = "Zoom out")
                    }
                    IconButton(onClick = { zoom = (zoom + 0.3f).coerceAtMost(5f) }) {
                        Icon(Icons.Filled.ZoomIn, contentDescription = "Zoom in")
                    }
                    IconButton(onClick = {
                        rotationDegrees = (rotationDegrees + 90f) % 360f
                        offset = Offset.Zero
                    }) {
                        Icon(Icons.AutoMirrored.Filled.RotateRight, contentDescription = "Rotate 90 degrees")
                    }
                    IconButton(onClick = {
                        zoom = 1f
                        offset = Offset.Zero
                    }) {
                        Icon(Icons.Filled.Refresh, contentDescription = "Reset crop")
                    }
                }
            }
        },
        confirmButton = {
            Button(
                enabled = !isCropping,
                onClick = {
                    if (isCropping) return@Button
                    isCropping = true
                    // Snapshot gesture state and bitmap handles on the Main thread before dispatching work.
                    val snapshotBitmap = rotatedBitmap
                    val inFlightFlag = croppingInFlight
                    val deferRecycleFlag = pendingRecycle
                    val vw = viewportSize.width.coerceAtLeast(1)
                    val vh = viewportSize.height.coerceAtLeast(1)
                    val currentZoom = zoom
                    val currentOffset = offset
                    inFlightFlag.set(true)
                    scope.launch {
                        val cropped = try {
                            withContext(Dispatchers.Default) {
                                renderCroppedSquare(
                                    bitmap = snapshotBitmap,
                                    viewportWidth = vw,
                                    viewportHeight = vh,
                                    zoom = currentZoom,
                                    offset = currentOffset,
                                    outputSize = 1000
                                )
                            }
                        } finally {
                            inFlightFlag.set(false)
                            // Recycle now if DisposableEffect deferred recycling while the crop was running.
                            if (deferRecycleFlag.get() && snapshotBitmap !== sourceBitmap && !snapshotBitmap.isRecycled) {
                                snapshotBitmap.recycle()
                            }
                        }
                        isCropping = false
                        onConfirmCrop(cropped)
                    }
                }
            ) {
                Text(if (isCropping) "Cropping..." else "Use Cover")
            }
        },
        dismissButton = {
            TextButton(onClick = onDismiss, enabled = !isCropping) {
                Text("Cancel")
            }
        }
    )
}

/**
 * Renders the exact framed region shown in the square Compose preview into an [outputSize] ×
 * [outputSize] `ARGB_8888` bitmap.
 *
 * Reproduces the preview's `ContentScale.Crop` + `graphicsLayer(scale, translation)` transform in
 * output pixel coordinates by scaling the viewport-space transform uniformly by `outputSize / viewportWidth`.
 * Any area panned beyond the source image bounds is filled with solid black.
 */
private fun renderCroppedSquare(
    bitmap: Bitmap,
    viewportWidth: Int,
    viewportHeight: Int,
    zoom: Float,
    offset: Offset,
    outputSize: Int
): Bitmap {
    val result = Bitmap.createBitmap(outputSize, outputSize, Bitmap.Config.ARGB_8888)
    val canvas = Canvas(result)
    canvas.drawColor(android.graphics.Color.BLACK)

    val vw = viewportWidth.toFloat()
    val vh = viewportHeight.toFloat()
    val bw = bitmap.width.toFloat()
    val bh = bitmap.height.toFloat()

    // Base ContentScale.Crop scale fills the square viewport; totalScale adds user zoom,
    // and outputRatio maps viewport pixels onto the target output bitmap dimensions.
    val baseScale = maxOf(vw / bw, vh / bh)
    val totalScale = baseScale * zoom
    val outputRatio = outputSize.toFloat() / vw

    // Transform order:
    // 1. Center source bitmap on the origin so scaling pivots around its center (matching graphicsLayer).
    // 2. Scale from source pixels -> viewport pixels -> output bitmap pixels.
    // 3. Move to output center and apply user pan scaled from viewport space to output space.
    val matrix = Matrix().apply {
        postTranslate(-bw / 2f, -bh / 2f)
        postScale(totalScale * outputRatio, totalScale * outputRatio)
        postTranslate(
            outputSize / 2f + offset.x * outputRatio,
            outputSize / 2f + offset.y * outputRatio
        )
    }

    val paint = Paint(Paint.ANTI_ALIAS_FLAG or Paint.FILTER_BITMAP_FLAG)
    canvas.drawBitmap(bitmap, matrix, paint)
    return result
}
