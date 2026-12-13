// Copyright 2026 Paul Shaw
// SPDX-License-Identifier: Apache-2.0

package com.cdstore.app.ui.scanner

import android.annotation.SuppressLint
import android.util.Log
import android.util.Size
import android.view.MotionEvent
import android.view.ScaleGestureDetector
import androidx.annotation.OptIn
import androidx.camera.core.Camera
import androidx.camera.core.CameraSelector
import androidx.camera.core.ExperimentalGetImage
import androidx.camera.core.FocusMeteringAction
import androidx.camera.core.ImageAnalysis
import androidx.camera.core.Preview
import androidx.camera.core.resolutionselector.ResolutionSelector
import androidx.camera.core.resolutionselector.ResolutionStrategy
import androidx.camera.lifecycle.ProcessCameraProvider
import androidx.camera.view.PreviewView
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableFloatStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.compose.ui.viewinterop.AndroidView
import androidx.core.content.ContextCompat
import androidx.lifecycle.compose.LocalLifecycleOwner
import com.google.mlkit.vision.barcode.BarcodeScannerOptions
import com.google.mlkit.vision.barcode.BarcodeScanning
import com.google.mlkit.vision.barcode.common.Barcode
import com.google.mlkit.vision.common.InputImage
import com.google.mlkit.vision.text.TextRecognition
import com.google.mlkit.vision.text.TextRecognizer
import com.google.mlkit.vision.text.latin.TextRecognizerOptions
import java.util.Locale
import java.util.concurrent.Executors
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicBoolean
import java.util.concurrent.atomic.AtomicLong
import java.util.concurrent.atomic.AtomicReference

/**
 * Active camera recognition mode for [CameraBarcodeScanner].
 */
enum class ScannerInputMode(val label: String) {
    BARCODE("Barcode"),
    SPINE_OCR("Spine OCR")
}

/**
 * Full-screen CameraX preview paired with throttled ML Kit barcode and Latin OCR analysis.
 *
 * Supports pinch-to-zoom, tap-to-focus/metering (3-second auto-cancel), flashlight toggling,
 * and a floating zoom-ratio pill. Camera frames are analyzed on a dedicated single-thread
 * executor; ML Kit clients are closed on that same executor during disposal so native resources
 * are never released while a frame is mid-inference.
 */
@SuppressLint("ClickableViewAccessibility")
@OptIn(ExperimentalGetImage::class)
@Composable
fun CameraBarcodeScanner(
    mode: ScannerInputMode,
    isScanningActive: Boolean,
    torchEnabled: Boolean,
    onBarcodeDetected: (String) -> Unit,
    onOcrLinesDetected: (List<String>) -> Unit,
    onCameraError: (String) -> Unit,
    modifier: Modifier = Modifier
) {
    val lifecycleOwner = LocalLifecycleOwner.current

    // Capture latest Compose inputs for the long-lived CameraX analyzer lambda created once in AndroidView.factory
    val currentMode by rememberUpdatedState(mode)
    val currentScanningActive by rememberUpdatedState(isScanningActive)
    val currentOnBarcodeDetected by rememberUpdatedState(onBarcodeDetected)
    val currentOnOcrLinesDetected by rememberUpdatedState(onOcrLinesDetected)
    val currentOnCameraError by rememberUpdatedState(onCameraError)

    var boundCamera by remember { mutableStateOf<Camera?>(null) }
    var currentZoomRatio by remember { mutableFloatStateOf(1f) }
    // Atomics coordinate lifecycle/throttling safely between the main thread and cameraExecutor
    val cameraProviderRef = remember { AtomicReference<ProcessCameraProvider?>(null) }
    val isDisposed = remember { AtomicBoolean(false) }
    val lastBarcodeTimestampMs = remember { AtomicLong(0L) }
    val lastOcrTimestampMs = remember { AtomicLong(0L) }

    // Single-threaded executor serializes frame analysis and final ML Kit client close() calls
    val cameraExecutor = remember { Executors.newSingleThreadExecutor() }
    // Restrict to 1D retail/catalog barcode formats used on CD packaging for faster, cleaner reads
    val barcodeScanner = remember {
        val options = BarcodeScannerOptions.Builder()
            .setBarcodeFormats(
                Barcode.FORMAT_EAN_13,
                Barcode.FORMAT_EAN_8,
                Barcode.FORMAT_UPC_A,
                Barcode.FORMAT_UPC_E,
                Barcode.FORMAT_CODE_128,
                Barcode.FORMAT_CODE_39
            )
            .build()
        BarcodeScanning.getClient(options)
    }
    // Lazily initialize ML Kit Latin OCR only when the user actually enters Spine OCR mode
    val textRecognizerRef = remember { AtomicReference<TextRecognizer?>(null) }

    /** Double-checked lazy accessor for the ML Kit Latin text recognizer. */
    fun getOrCreateTextRecognizer(): TextRecognizer {
        return textRecognizerRef.get() ?: synchronized(textRecognizerRef) {
            textRecognizerRef.get() ?: TextRecognition.getClient(TextRecognizerOptions.DEFAULT_OPTIONS)
                .also { textRecognizerRef.set(it) }
        }
    }

    // Re-apply flashlight state whenever the user toggles torch or after camera binding completes
    LaunchedEffect(torchEnabled, boundCamera) {
        try {
            boundCamera?.cameraControl?.enableTorch(torchEnabled)
        } catch (e: Exception) {
            Log.w("CameraBarcodeScanner", "Unable to toggle torch", e)
        }
    }

    // Tear down CameraX bindings immediately, then close ML Kit clients on cameraExecutor before shutdown
    DisposableEffect(Unit) {
        onDispose {
            // Flag first so any in-flight camera binding or analyzer callback exits early
            isDisposed.set(true)
            try {
                boundCamera?.cameraControl?.enableTorch(false)
            } catch (_: Exception) {
            }
            try {
                cameraProviderRef.getAndSet(null)?.unbindAll()
            } catch (_: Exception) {
            }
            // Enqueue close() behind any currently running frame analysis before shutting down
            cameraExecutor.execute {
                try {
                    barcodeScanner.close()
                } catch (_: Exception) {
                }
                try {
                    textRecognizerRef.getAndSet(null)?.close()
                } catch (_: Exception) {
                }
            }
            cameraExecutor.shutdown()
        }
    }

    Box(modifier = modifier) {
        AndroidView(
            modifier = Modifier.fillMaxSize(),
            factory = { ctx ->
                val previewView = PreviewView(ctx).apply {
                    implementationMode = PreviewView.ImplementationMode.PERFORMANCE
                    scaleType = PreviewView.ScaleType.FILL_CENTER
                }

                // Pinch-to-zoom clamped to the active camera's supported hardware zoom range
                val scaleGestureDetector = ScaleGestureDetector(
                    ctx,
                    object : ScaleGestureDetector.SimpleOnScaleGestureListener() {
                        override fun onScale(detector: ScaleGestureDetector): Boolean {
                            val camera = boundCamera ?: return false
                            val zoomState = camera.cameraInfo.zoomState.value ?: return false
                            val nextZoom = (zoomState.zoomRatio * detector.scaleFactor)
                                .coerceIn(zoomState.minZoomRatio, zoomState.maxZoomRatio)
                            camera.cameraControl.setZoomRatio(nextZoom)
                            currentZoomRatio = nextZoom
                            return true
                        }
                    }
                )

                // Handle pinch-to-zoom first; treat standalone taps as touch-to-focus & exposure metering
                previewView.setOnTouchListener { view, event ->
                    scaleGestureDetector.onTouchEvent(event)
                    if (!scaleGestureDetector.isInProgress && event.action == MotionEvent.ACTION_UP) {
                        val camera = boundCamera
                        if (camera != null) {
                            try {
                                val point = previewView.meteringPointFactory.createPoint(event.x, event.y)
                                val action = FocusMeteringAction.Builder(point, FocusMeteringAction.FLAG_AF or FocusMeteringAction.FLAG_AE)
                                    .setAutoCancelDuration(3, TimeUnit.SECONDS)
                                    .build()
                                camera.cameraControl.startFocusAndMetering(action)
                            } catch (_: Exception) {
                            }
                        }
                        view.performClick()
                    }
                    true
                }

                val cameraProviderFuture = ProcessCameraProvider.getInstance(ctx)
                cameraProviderFuture.addListener({
                    // Guard against the Composable leaving composition before the camera future completes
                    if (isDisposed.get()) return@addListener
                    try {
                        val cameraProvider = cameraProviderFuture.get()
                        cameraProviderRef.set(cameraProvider)
                        val preview = Preview.Builder().build().also {
                            it.surfaceProvider = previewView.surfaceProvider
                        }

                        // 720p balances sharp small-print barcode/spine legibility with fast ML Kit latency
                        val resolutionSelector = ResolutionSelector.Builder()
                            .setResolutionStrategy(
                                ResolutionStrategy(
                                    Size(1280, 720),
                                    ResolutionStrategy.FALLBACK_RULE_CLOSEST_HIGHER_THEN_LOWER
                                )
                            )
                            .build()

                        // KEEP_ONLY_LATEST drops stale frames while ML Kit is busy instead of building latency
                        val imageAnalysis = ImageAnalysis.Builder()
                            .setResolutionSelector(resolutionSelector)
                            .setBackpressureStrategy(ImageAnalysis.STRATEGY_KEEP_ONLY_LATEST)
                            .build()

                        imageAnalysis.setAnalyzer(cameraExecutor) { imageProxy ->
                            // Every exit path must close imageProxy or CameraX stalls future frame delivery
                            if (isDisposed.get() || !currentScanningActive) {
                                imageProxy.close()
                                return@setAnalyzer
                            }
                            val mediaImage = imageProxy.image
                            if (mediaImage == null) {
                                imageProxy.close()
                                return@setAnalyzer
                            }

                            val now = System.currentTimeMillis()
                            if (currentMode == ScannerInputMode.BARCODE) {
                                // Throttle barcode inference to ~8 fps (120 ms) to keep battery/CPU usage modest
                                val prev = lastBarcodeTimestampMs.get()
                                if (now - prev < 120L) {
                                    imageProxy.close()
                                    return@setAnalyzer
                                }
                                lastBarcodeTimestampMs.set(now)
                                val inputImage = InputImage.fromMediaImage(
                                    mediaImage,
                                    imageProxy.imageInfo.rotationDegrees
                                )
                                try {
                                    barcodeScanner.process(inputImage)
                                        .addOnSuccessListener { barcodes ->
                                            val rawValue = barcodes
                                                .firstOrNull { !it.rawValue.isNullOrBlank() }
                                                ?.rawValue
                                            if (!rawValue.isNullOrBlank() && currentScanningActive && !isDisposed.get()) {
                                                currentOnBarcodeDetected(rawValue)
                                            }
                                        }
                                        .addOnCompleteListener {
                                            imageProxy.close()
                                        }
                                } catch (_: Exception) {
                                    imageProxy.close()
                                }
                            } else {
                                // Spine OCR is heavier than 1D barcode decoding; throttle to 650 ms between frames
                                val prev = lastOcrTimestampMs.get()
                                if (now - prev < 650L) {
                                    imageProxy.close()
                                    return@setAnalyzer
                                }
                                lastOcrTimestampMs.set(now)
                                // ML Kit returns line bounding boxes in upright (post-rotation) coordinates
                                val rotation = imageProxy.imageInfo.rotationDegrees
                                val uprightWidth = if (rotation == 90 || rotation == 270) imageProxy.height else imageProxy.width
                                val uprightHeight = if (rotation == 90 || rotation == 270) imageProxy.width else imageProxy.height
                                // Restrict OCR matches to the central horizontal band matching the spine viewfinder
                                val roiLeft = (uprightWidth * 0.05f).toInt()
                                val roiRight = (uprightWidth * 0.95f).toInt()
                                val roiTop = (uprightHeight * 0.24f).toInt()
                                val roiBottom = (uprightHeight * 0.64f).toInt()

                                val inputImage = InputImage.fromMediaImage(
                                    mediaImage,
                                    rotation
                                )
                                try {
                                    getOrCreateTextRecognizer().process(inputImage)
                                        .addOnSuccessListener { visionText ->
                                            val lines = visionText.textBlocks.flatMap { block ->
                                                block.lines.filter { line ->
                                                    val box = line.boundingBox
                                                    if (box == null || uprightWidth <= 0 || uprightHeight <= 0) {
                                                        true
                                                    } else {
                                                        val cx = box.centerX()
                                                        val cy = box.centerY()
                                                        cx in roiLeft..roiRight && cy in roiTop..roiBottom
                                                    }
                                                }.map { it.text }
                                            }
                                            if (lines.isNotEmpty() && currentScanningActive && !isDisposed.get()) {
                                                currentOnOcrLinesDetected(lines)
                                            }
                                        }
                                        .addOnCompleteListener {
                                            imageProxy.close()
                                        }
                                } catch (_: Exception) {
                                    imageProxy.close()
                                }
                            }
                        }

                        // Prefer rear camera; fall back to front camera for emulators or single-camera tablets
                        val cameraSelector = if (cameraProvider.hasCamera(CameraSelector.DEFAULT_BACK_CAMERA)) {
                            CameraSelector.DEFAULT_BACK_CAMERA
                        } else {
                            CameraSelector.DEFAULT_FRONT_CAMERA
                        }

                        cameraProvider.unbindAll()
                        boundCamera = cameraProvider.bindToLifecycle(
                            lifecycleOwner,
                            cameraSelector,
                            preview,
                            imageAnalysis
                        )
                    } catch (e: Exception) {
                        Log.e("CameraBarcodeScanner", "Camera binding failed", e)
                        currentOnCameraError(e.localizedMessage ?: "Failed to start camera")
                    }
                }, ContextCompat.getMainExecutor(ctx))

                previewView
            }
        )

        // Show zoom indicator only once visibly zoomed past 1.0x to avoid jitter at rest
        if (currentZoomRatio > 1.05f) {
            Surface(
                shape = RoundedCornerShape(12.dp),
                color = Color.Black.copy(alpha = 0.6f),
                modifier = Modifier
                    .align(Alignment.TopEnd)
                    .padding(top = 68.dp, end = 16.dp)
            ) {
                Text(
                    text = String.format(Locale.US, "%.1f×", currentZoomRatio),
                    color = Color.White,
                    fontSize = 12.sp,
                    modifier = Modifier.padding(horizontal = 8.dp, vertical = 4.dp)
                )
            }
        }
    }
}
