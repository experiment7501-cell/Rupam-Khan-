package com.jarvis.assistant.vision

import android.content.Context
import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.graphics.ImageFormat
import android.graphics.Matrix
import android.graphics.Rect
import android.graphics.YuvImage
import android.util.Base64
import androidx.camera.core.Camera
import androidx.camera.core.CameraSelector
import androidx.camera.core.FocusMeteringAction
import androidx.camera.core.ImageAnalysis
import androidx.camera.core.ImageCapture
import androidx.camera.core.ImageCaptureException
import androidx.camera.core.ImageProxy
import androidx.camera.core.Preview
import androidx.camera.core.resolutionselector.AspectRatioStrategy
import androidx.camera.core.resolutionselector.ResolutionSelector
import androidx.camera.lifecycle.ProcessCameraProvider
import androidx.camera.view.PreviewView
import androidx.core.content.ContextCompat
import androidx.lifecycle.LifecycleOwner
import com.jarvis.assistant.privacy.PrivacyShieldAction
import com.jarvis.assistant.privacy.PrivacyShieldFirewall
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.launch
import java.io.ByteArrayOutputStream
import java.util.concurrent.Executors
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicBoolean
import java.util.concurrent.atomic.AtomicLong

/**
 * Zero-leak CameraX Live Vision Controller:
 * - Binds `Preview`, `ImageAnalysis` (`STRATEGY_KEEP_ONLY_LATEST`), and `ImageCapture` cleanly
 * - Throttles JPEG frame emission to ~1 FPS (1000ms) resized to max 768px (70% JPEG) off the main thread
 * - Always calls `imageProxy.close()` inside `finally`
 * - Supports front/back lens flip, tap-to-focus, pinch-to-zoom, torch delegation, and snapshot capture
 */
class CameraVisionController(private val appContext: Context) {

    private val analysisExecutor = Executors.newSingleThreadExecutor()
    private val encodeScope = CoroutineScope(SupervisorJob() + Dispatchers.Default)
    private val torchController = HardwareTorchController.getInstance(appContext)

    private val lastFrameSentMs = AtomicLong(0L)
    private val isEncodingFrame = AtomicBoolean(false)
    private val frameIntervalMs = AtomicLong(DEFAULT_FRAME_INTERVAL_MS)

    private val _isUsingFrontCamera = MutableStateFlow(false)
    val isUsingFrontCamera: StateFlow<Boolean> = _isUsingFrontCamera.asStateFlow()

    private val _zoomRatio = MutableStateFlow(1f)
    val zoomRatio: StateFlow<Float> = _zoomRatio.asStateFlow()

    private val _isBound = MutableStateFlow(false)
    val isBound: StateFlow<Boolean> = _isBound.asStateFlow()

    private val _framesStreamed = MutableStateFlow(0L)
    val framesStreamed: StateFlow<Long> = _framesStreamed.asStateFlow()

    fun setFrameIntervalMs(intervalMs: Long) {
        frameIntervalMs.set(intervalMs.coerceIn(MIN_FRAME_INTERVAL_MS, MAX_FRAME_INTERVAL_MS))
    }

    fun getFrameIntervalMs(): Long = frameIntervalMs.get()

    @Volatile
    private var cameraProvider: ProcessCameraProvider? = null

    @Volatile
    private var boundCamera: Camera? = null

    @Volatile
    private var imageCapture: ImageCapture? = null

    @Volatile
    private var latestPreviewView: PreviewView? = null

    @Volatile
    private var onFrameBase64: ((String) -> Unit)? = null

    @Volatile
    private var lastUnavailableLens: Boolean? = null

    fun bind(
        lifecycleOwner: LifecycleOwner,
        previewView: PreviewView,
        useFrontCamera: Boolean = _isUsingFrontCamera.value,
        onJpegFrame: (String) -> Unit
    ) {
        latestPreviewView = previewView
        onFrameBase64 = onJpegFrame
        _isUsingFrontCamera.value = useFrontCamera

        val future = ProcessCameraProvider.getInstance(appContext)
        future.addListener({
            try {
                val provider = future.get()
                cameraProvider = provider
                provider.unbindAll()

                val selector = if (useFrontCamera) {
                    CameraSelector.DEFAULT_FRONT_CAMERA
                } else {
                    CameraSelector.DEFAULT_BACK_CAMERA
                }

                if (!provider.hasCamera(selector)) {
                    lastUnavailableLens = useFrontCamera
                    _isBound.value = false
                    return@addListener
                }

                val ratio4by3Selector = ResolutionSelector.Builder()
                    .setAspectRatioStrategy(AspectRatioStrategy.RATIO_4_3_FALLBACK_AUTO_STRATEGY)
                    .build()

                val preview = Preview.Builder()
                    .setResolutionSelector(ratio4by3Selector)
                    .build()
                    .also {
                        it.surfaceProvider = previewView.surfaceProvider
                    }

                val capture = ImageCapture.Builder()
                    .setCaptureMode(ImageCapture.CAPTURE_MODE_MINIMIZE_LATENCY)
                    .setResolutionSelector(ratio4by3Selector)
                    .build()
                imageCapture = capture

                val analysis = ImageAnalysis.Builder()
                    .setBackpressureStrategy(ImageAnalysis.STRATEGY_KEEP_ONLY_LATEST)
                    .setResolutionSelector(ratio4by3Selector)
                    .build()
                    .also { analyzer ->
                        analyzer.setAnalyzer(analysisExecutor) { imageProxy ->
                            processAnalysisFrame(imageProxy)
                        }
                    }

                val camera = provider.bindToLifecycle(
                    lifecycleOwner,
                    selector,
                    preview,
                    capture,
                    analysis
                )
                boundCamera = camera
                lastUnavailableLens = null
                _zoomRatio.value = 1f
                _isBound.value = true
                VisionFrameArbitrator.setCameraIntervalListener { interval ->
                    setFrameIntervalMs(interval)
                }
                torchController.attachCameraXControl(if (useFrontCamera) null else camera.cameraControl)
            } catch (_: Exception) {
                lastUnavailableLens = useFrontCamera
                _isBound.value = false
            }
        }, ContextCompat.getMainExecutor(appContext))
    }

    fun bindIfNeeded(
        lifecycleOwner: LifecycleOwner,
        previewView: PreviewView,
        useFrontCamera: Boolean,
        onJpegFrame: (String) -> Unit
    ) {
        if (lastUnavailableLens == useFrontCamera && !_isBound.value) return
        if (_isUsingFrontCamera.value != useFrontCamera || !_isBound.value) {
            bind(
                lifecycleOwner = lifecycleOwner,
                previewView = previewView,
                useFrontCamera = useFrontCamera,
                onJpegFrame = onJpegFrame
            )
        }
    }

    fun unbind() {
        VisionFrameArbitrator.setCameraIntervalListener(null)
        torchController.attachCameraXControl(null)
        runCatching { cameraProvider?.unbindAll() }
        PrivacyShieldFirewall.releaseOcrEngine()
        boundCamera = null
        imageCapture = null
        lastUnavailableLens = null
        _isBound.value = false
    }

    fun applyPinchZoom(scaleFactor: Float) {
        val cam = boundCamera ?: return
        val zoomState = cam.cameraInfo.zoomState.value ?: return
        val next = (_zoomRatio.value * scaleFactor)
            .coerceIn(zoomState.minZoomRatio, zoomState.maxZoomRatio.coerceAtMost(6f))
        _zoomRatio.value = next
        cam.cameraControl.setZoomRatio(next)
    }

    fun tapToFocus(x: Float, y: Float) {
        val cam = boundCamera ?: return
        val preview = latestPreviewView ?: return
        runCatching {
            val point = preview.meteringPointFactory.createPoint(x, y)
            val action = FocusMeteringAction.Builder(point)
                .setAutoCancelDuration(3, TimeUnit.SECONDS)
                .build()
            cam.cameraControl.startFocusAndMetering(action)
        }
    }

    fun captureSnapshotBase64(onResult: (String?) -> Unit) {
        val capture = imageCapture
        if (capture == null) {
            onResult(null)
            return
        }
        capture.takePicture(
            analysisExecutor,
            object : ImageCapture.OnImageCapturedCallback() {
                override fun onCaptureSuccess(image: ImageProxy) {
                    try {
                        val b64 = imageProxyToResizedJpegBase64(image, maxDim = 1024, quality = 82)
                        onResult(b64)
                    } catch (_: Exception) {
                        onResult(null)
                    } finally {
                        image.close()
                    }
                }

                override fun onError(exception: ImageCaptureException) {
                    onResult(null)
                }
            }
        )
    }

    private fun processAnalysisFrame(imageProxy: ImageProxy) {
        if (VisionFrameArbitrator.isCameraPausedForAutomation()) {
            imageProxy.close()
            return
        }
        val now = System.currentTimeMillis()
        if (now - lastFrameSentMs.get() < frameIntervalMs.get() || !isEncodingFrame.compareAndSet(false, true)) {
            imageProxy.close()
            return
        }
        lastFrameSentMs.set(now)

        // Synchronously copy & downscale ImageProxy into an owned Bitmap BEFORE closing imageProxy
        // (zero closed-MediaImage crashes and zero CameraX pipeline stall after 3-4 frames).
        val rotationDegrees = imageProxy.imageInfo.rotationDegrees
        val ownedBitmap: Bitmap? = try {
            imageProxyToDownscaledBitmap(imageProxy, maxDim = 768)
        } catch (_: Exception) {
            null
        } finally {
            imageProxy.close()
        }

        if (ownedBitmap == null) {
            isEncodingFrame.set(false)
            return
        }

        encodeScope.launch {
            var redactedToRecycle: Bitmap? = null
            try {
                val inspection = PrivacyShieldFirewall.inspectAndSanitizeFrame(
                    bitmap = ownedBitmap,
                    regions = emptyList(),
                    rotationDegrees = rotationDegrees,
                    highRiskContextActive = false
                )
                if (inspection.action == PrivacyShieldAction.HARD_DROP_FRAME ||
                    inspection.action == PrivacyShieldAction.BLOCK_PRE_CAPTURE ||
                    inspection.action == PrivacyShieldAction.PAUSED_BY_USER
                ) {
                    return@launch
                }
                val bitmapToSend = inspection.redactedBitmap ?: ownedBitmap
                if (bitmapToSend !== ownedBitmap) {
                    redactedToRecycle = bitmapToSend
                }
                val upright = if (rotationDegrees != 0) {
                    rotateAndDownscale(bitmapToSend, rotationDegrees, 768)
                } else {
                    bitmapToSend
                }
                val out = ByteArrayOutputStream(32 * 1024)
                upright.compress(Bitmap.CompressFormat.JPEG, 70, out)
                if (upright !== bitmapToSend && upright !== ownedBitmap) {
                    upright.recycle()
                }
                val b64 = Base64.encodeToString(out.toByteArray(), Base64.NO_WRAP)
                if (b64.isNotBlank()) {
                    _framesStreamed.value = _framesStreamed.value + 1L
                    onFrameBase64?.invoke(b64)
                }
            } catch (_: Exception) {
            } finally {
                redactedToRecycle?.takeIf { !it.isRecycled }?.recycle()
                if (!ownedBitmap.isRecycled) ownedBitmap.recycle()
                isEncodingFrame.set(false)
            }
        }
    }

    private fun imageProxyToDownscaledBitmap(image: ImageProxy, maxDim: Int): Bitmap? {
        val rawBitmap = if (image.format == ImageFormat.JPEG) {
            val buf = image.planes[0].buffer
            val bytes = ByteArray(buf.remaining())
            buf.get(bytes)
            BitmapFactory.decodeByteArray(bytes, 0, bytes.size)
        } else {
            yuv420ToBitmap(image)
        } ?: return null
        val longest = maxOf(rawBitmap.width, rawBitmap.height)
        if (longest <= maxDim) return rawBitmap
        val scaled = rotateAndDownscale(rawBitmap, rotationDegrees = 0, maxDim = maxDim)
        if (scaled !== rawBitmap) rawBitmap.recycle()
        return scaled
    }

    private fun imageProxyToResizedJpegBase64(
        image: ImageProxy,
        maxDim: Int,
        quality: Int
    ): String? {
        val rawBitmap = imageProxyToDownscaledBitmap(image, maxDim) ?: return null
        val rotationDegrees = image.imageInfo.rotationDegrees
        val inspection = PrivacyShieldFirewall.inspectAndSanitizeFrame(
            bitmap = rawBitmap,
            regions = emptyList(),
            rotationDegrees = rotationDegrees,
            highRiskContextActive = false
        )
        if (inspection.action == PrivacyShieldAction.HARD_DROP_FRAME ||
            inspection.action == PrivacyShieldAction.BLOCK_PRE_CAPTURE ||
            inspection.action == PrivacyShieldAction.PAUSED_BY_USER
        ) {
            rawBitmap.recycle()
            return null
        }
        val toRotate = inspection.redactedBitmap ?: rawBitmap
        val rotated = rotateAndDownscale(toRotate, rotationDegrees, maxDim)
        if (toRotate !== rawBitmap && !toRotate.isRecycled) toRotate.recycle()
        if (rotated !== rawBitmap && !rawBitmap.isRecycled) rawBitmap.recycle()

        val out = ByteArrayOutputStream(32 * 1024)
        rotated.compress(Bitmap.CompressFormat.JPEG, quality, out)
        rotated.recycle()
        return Base64.encodeToString(out.toByteArray(), Base64.NO_WRAP)
    }

    private fun yuv420ToBitmap(image: ImageProxy): Bitmap? {
        val planes = image.planes
        if (planes.size < 3) return null
        val yBuffer = planes[0].buffer
        val uBuffer = planes[1].buffer
        val vBuffer = planes[2].buffer
        val ySize = yBuffer.remaining()
        val uSize = uBuffer.remaining()
        val vSize = vBuffer.remaining()

        val nv21 = ByteArray(ySize + uSize + vSize)
        yBuffer.get(nv21, 0, ySize)
        vBuffer.get(nv21, ySize, vSize)
        uBuffer.get(nv21, ySize + vSize, uSize)

        val yuvImage = YuvImage(nv21, ImageFormat.NV21, image.width, image.height, null)
        val out = ByteArrayOutputStream()
        yuvImage.compressToJpeg(Rect(0, 0, image.width, image.height), 80, out)
        val jpegBytes = out.toByteArray()
        return BitmapFactory.decodeByteArray(jpegBytes, 0, jpegBytes.size)
    }

    private fun rotateAndDownscale(src: Bitmap, rotationDegrees: Int, maxDim: Int): Bitmap {
        val w = src.width
        val h = src.height
        val longest = maxOf(w, h)
        val scale = if (longest > maxDim) maxDim.toFloat() / longest.toFloat() else 1f
        val matrix = Matrix().apply {
            if (scale < 1f) postScale(scale, scale)
            if (rotationDegrees != 0) postRotate(rotationDegrees.toFloat())
        }
        return Bitmap.createBitmap(src, 0, 0, w, h, matrix, true)
    }

    companion object {
        const val DEFAULT_FRAME_INTERVAL_MS = 1000L
        const val MIN_FRAME_INTERVAL_MS = 500L
        const val MAX_FRAME_INTERVAL_MS = 4000L
    }
}
