package com.jarvis.assistant.pcautomation

import android.Manifest
import android.content.pm.PackageManager
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.camera.core.CameraSelector
import androidx.camera.core.ImageAnalysis
import androidx.camera.core.ImageProxy
import androidx.camera.core.Preview
import androidx.camera.lifecycle.ProcessCameraProvider
import androidx.camera.view.PreviewView
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Close
import androidx.compose.material.icons.filled.QrCodeScanner
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.dp
import androidx.compose.ui.viewinterop.AndroidView
import androidx.core.content.ContextCompat
import androidx.lifecycle.compose.LocalLifecycleOwner
import com.google.zxing.BarcodeFormat
import com.google.zxing.BinaryBitmap
import com.google.zxing.DecodeHintType
import com.google.zxing.MultiFormatReader
import com.google.zxing.PlanarYUVLuminanceSource
import com.google.zxing.common.HybridBinarizer
import com.jarvis.assistant.ui.theme.ClayButtonContainer
import com.jarvis.assistant.ui.theme.ClayTone
import com.jarvis.assistant.ui.theme.JarvisTheme
import com.jarvis.assistant.ui.theme.claySurface
import java.nio.ByteBuffer
import java.util.concurrent.Executors
import java.util.concurrent.atomic.AtomicBoolean

/**
 * Offline ZXing QR decoder tuned specifically for dark PowerShell terminals (white-on-black ASCII QR):
 * - Extracts tightly packed Y-plane luminance handling `YUV_420_888` where `rowStride != width`
 * - Enables `DecodeHintType.TRY_HARDER = true` AND `DecodeHintType.ALSO_INVERTED = true`
 */
object PcQrFrameDecoder {

    private fun createReader(): MultiFormatReader = MultiFormatReader().apply {
        setHints(
            mapOf(
                DecodeHintType.POSSIBLE_FORMATS to listOf(BarcodeFormat.QR_CODE),
                DecodeHintType.TRY_HARDER to true,
                DecodeHintType.ALSO_INVERTED to true
            )
        )
    }

    /**
     * Copies Y-plane bytes from a `YUV_420_888` buffer handling `rowStride != width` cleanly.
     */
    fun extractTightYPlane(
        yBuffer: ByteBuffer,
        width: Int,
        height: Int,
        rowStride: Int,
        pixelStride: Int = 1
    ): ByteArray {
        val dup = yBuffer.duplicate().apply { rewind() }
        val out = ByteArray(width * height)
        if (rowStride == width && pixelStride == 1 && dup.remaining() >= out.size) {
            dup.get(out)
            return out
        }
        val rowBuf = ByteArray(rowStride.coerceAtLeast(width))
        for (row in 0 until height) {
            val rowOffset = row * rowStride
            if (rowOffset >= dup.limit()) break
            dup.position(rowOffset)
            val toRead = minOf(rowBuf.size, dup.remaining())
            dup.get(rowBuf, 0, toRead)
            val dstOffset = row * width
            if (pixelStride == 1) {
                System.arraycopy(rowBuf, 0, out, dstOffset, minOf(width, toRead))
            } else {
                for (col in 0 until width) {
                    val srcIdx = col * pixelStride
                    if (srcIdx < toRead) {
                        out[dstOffset + col] = rowBuf[srcIdx]
                    }
                }
            }
        }
        return out
    }

    fun decodeLuminanceQr(yBytes: ByteArray, width: Int, height: Int): String? {
        if (width <= 0 || height <= 0 || yBytes.size < width * height) return null
        val reader = createReader()
        val source = PlanarYUVLuminanceSource(
            yBytes,
            width,
            height,
            0,
            0,
            width,
            height,
            false
        )
        return runCatching {
            reader.decodeWithState(BinaryBitmap(HybridBinarizer(source))).text
        }.getOrNull()
    }

    fun decodeImageProxy(image: ImageProxy): String? {
        val plane = image.planes.firstOrNull() ?: return null
        val yBytes = extractTightYPlane(
            yBuffer = plane.buffer,
            width = image.width,
            height = image.height,
            rowStride = plane.rowStride,
            pixelStride = plane.pixelStride
        )
        return decodeLuminanceQr(yBytes, image.width, image.height)
    }
}

/**
 * On-demand Warm Clay CameraX + ZXing QR Scanner Sheet for `jarvis-pair://v1?...` PC pairing.
 */
@Composable
fun PcQrCodeScannerSheet(
    onQrScanned: (String) -> Unit,
    onDismiss: () -> Unit
) {
    val palette = JarvisTheme.clay
    val context = LocalContext.current
    val lifecycleOwner = LocalLifecycleOwner.current

    var hasCameraPermission by remember {
        mutableStateOf(
            ContextCompat.checkSelfPermission(context, Manifest.permission.CAMERA) ==
                PackageManager.PERMISSION_GRANTED
        )
    }
    var scanHint by remember {
        mutableStateOf("Point at the QR code shown in Windows PowerShell.")
    }
    val handledOnce = remember { AtomicBoolean(false) }

    val permissionLauncher = rememberLauncherForActivityResult(
        ActivityResultContracts.RequestPermission()
    ) { granted ->
        hasCameraPermission = granted
        if (!granted) {
            scanHint = "Camera permission denied. Use 'Paste URL & Token' instead."
        }
    }

    LaunchedEffect(Unit) {
        if (!hasCameraPermission) {
            permissionLauncher.launch(Manifest.permission.CAMERA)
        }
    }

    Column(
        modifier = Modifier
            .fillMaxWidth()
            .navigationBarsPadding()
            .padding(16.dp)
            .claySurface(palette, cornerRadius = 24.dp)
            .padding(16.dp)
            .testTag("pc_qr_scanner_sheet"),
        verticalArrangement = Arrangement.spacedBy(12.dp)
    ) {
        Row(
            modifier = Modifier.fillMaxWidth(),
            horizontalArrangement = Arrangement.SpaceBetween,
            verticalAlignment = Alignment.CenterVertically
        ) {
            Row(
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(8.dp)
            ) {
                Icon(
                    imageVector = Icons.Filled.QrCodeScanner,
                    contentDescription = "Scan PC QR Code",
                    tint = palette.terracottaAccentText
                )
                Text(
                    text = "Scan PC Pairing QR",
                    style = MaterialTheme.typography.titleMedium.copy(fontWeight = FontWeight.Bold),
                    color = palette.ink
                )
            }
            ClayButtonContainer(
                onClick = onDismiss,
                tone = ClayTone.SOFT,
                cornerRadius = 12.dp,
                modifier = Modifier.testTag("pc_qr_scanner_close_button")
            ) {
                Icon(
                    imageVector = Icons.Filled.Close,
                    contentDescription = "Close scanner",
                    tint = palette.ink,
                    modifier = Modifier.size(18.dp)
                )
            }
        }

        if (hasCameraPermission) {
            val analyzerExecutor = remember { Executors.newSingleThreadExecutor() }
            DisposableEffect(Unit) {
                onDispose { analyzerExecutor.shutdown() }
            }

            Box(
                modifier = Modifier
                    .fillMaxWidth()
                    .height(260.dp)
                    .clip(RoundedCornerShape(18.dp))
                    .background(Color.Black)
                    .border(2.dp, palette.terracottaMid, RoundedCornerShape(18.dp)),
                contentAlignment = Alignment.Center
            ) {
                AndroidView(
                    modifier = Modifier.fillMaxSize(),
                    factory = { ctx ->
                        val previewView = PreviewView(ctx)
                        val cameraProviderFuture = ProcessCameraProvider.getInstance(ctx)
                        cameraProviderFuture.addListener(
                            {
                                runCatching {
                                    val cameraProvider = cameraProviderFuture.get()
                                    val preview = Preview.Builder().build().also {
                                        it.setSurfaceProvider(previewView.surfaceProvider)
                                    }
                                    val analysis = ImageAnalysis.Builder()
                                        .setBackpressureStrategy(ImageAnalysis.STRATEGY_KEEP_ONLY_LATEST)
                                        .build()
                                        .also { ia ->
                                            ia.setAnalyzer(analyzerExecutor) { imageProxy ->
                                                try {
                                                    val decoded = PcQrFrameDecoder.decodeImageProxy(imageProxy)
                                                    if (!decoded.isNullOrBlank() &&
                                                        decoded.startsWith("jarvis-pair://", ignoreCase = true) &&
                                                        handledOnce.compareAndSet(false, true)
                                                    ) {
                                                        previewView.post { onQrScanned(decoded) }
                                                    }
                                                } finally {
                                                    imageProxy.close()
                                                }
                                            }
                                        }
                                    cameraProvider.unbindAll()
                                    cameraProvider.bindToLifecycle(
                                        lifecycleOwner,
                                        CameraSelector.DEFAULT_BACK_CAMERA,
                                        preview,
                                        analysis
                                    )
                                }
                            },
                            ContextCompat.getMainExecutor(ctx)
                        )
                        previewView
                    }
                )
            }
        } else {
            Box(
                modifier = Modifier
                    .fillMaxWidth()
                    .height(140.dp)
                    .clip(RoundedCornerShape(16.dp))
                    .background(palette.insetTop)
                    .padding(16.dp),
                contentAlignment = Alignment.Center
            ) {
                Column(
                    horizontalAlignment = Alignment.CenterHorizontally,
                    verticalArrangement = Arrangement.spacedBy(8.dp)
                ) {
                    Text(
                        text = scanHint,
                        style = MaterialTheme.typography.bodySmall,
                        color = palette.inkSecondary,
                        textAlign = TextAlign.Center
                    )
                    ClayButtonContainer(
                        onClick = { permissionLauncher.launch(Manifest.permission.CAMERA) },
                        tone = ClayTone.PRIMARY,
                        cornerRadius = 14.dp
                    ) {
                        Text(
                            text = "Grant Camera Permission",
                            style = MaterialTheme.typography.labelLarge,
                            color = Color.White,
                            modifier = Modifier.padding(horizontal = 12.dp, vertical = 4.dp)
                        )
                    }
                }
            }
        }

        Text(
            text = "Works offline with dark PowerShell ASCII QR codes (inverted contrast supported).",
            style = MaterialTheme.typography.bodySmall,
            color = palette.inkMuted,
            textAlign = TextAlign.Center,
            modifier = Modifier.fillMaxWidth()
        )
        Spacer(modifier = Modifier.height(2.dp))
    }
}
