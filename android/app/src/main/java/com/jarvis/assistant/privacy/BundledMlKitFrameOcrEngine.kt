package com.jarvis.assistant.privacy

import android.graphics.Bitmap
import android.graphics.Rect
import com.google.android.gms.tasks.Tasks
import com.google.mlkit.vision.common.InputImage
import com.google.mlkit.vision.text.TextRecognition
import com.google.mlkit.vision.text.TextRecognizer
import com.google.mlkit.vision.text.latin.TextRecognizerOptions
import java.io.Closeable
import java.util.concurrent.TimeUnit

/**
 * Injectable OCR contract for Live Camera & Screen Vision privacy inspection.
 * Allows deterministic JVM unit testing without loading native `.so` OCR libraries.
 */
interface FrameOcrEngine : Closeable {
    fun extractRegions(bitmap: Bitmap, rotationDegrees: Int = 0): List<ScreenTextRegion>
    override fun close() = Unit
}

/**
 * Production bundled offline ML Kit Latin text recognizer (`16.0.1`, 16KB page-size safe).
 * Always receives an owned `Bitmap` copy via `InputImage.fromBitmap(bitmap, rotationDegrees)`
 * so CameraX `ImageProxy` buffers can be closed safely before async OCR completes.
 */
class BundledMlKitFrameOcrEngine(
    private val timeoutMs: Long = PrivacyShieldFirewall.PRE_SEND_PRIVACY_LATCH_TIMEOUT_MS
) : FrameOcrEngine {

    private val lock = Any()

    @Volatile
    private var recognizer: TextRecognizer? = null

    @Volatile
    private var closed = false

    private fun getOrCreateRecognizer(): TextRecognizer {
        recognizer?.let { return it }
        return synchronized(lock) {
            check(!closed) { "BundledMlKitFrameOcrEngine already closed" }
            recognizer ?: TextRecognition.getClient(TextRecognizerOptions.DEFAULT_OPTIONS).also {
                recognizer = it
            }
        }
    }

    override fun extractRegions(bitmap: Bitmap, rotationDegrees: Int): List<ScreenTextRegion> {
        if (closed || bitmap.isRecycled) return emptyList()
        val normRotation = when (((rotationDegrees % 360) + 360) % 360) {
            90, 180, 270 -> ((rotationDegrees % 360) + 360) % 360
            else -> 0
        }
        val image = InputImage.fromBitmap(bitmap, normRotation)
        val task = getOrCreateRecognizer().process(image)
        val result = Tasks.await(task, timeoutMs.coerceIn(100L, 1_500L), TimeUnit.MILLISECONDS)
        val out = mutableListOf<ScreenTextRegion>()
        for (block in result.textBlocks) {
            val blockBox = block.boundingBox ?: Rect(0, 0, 0, 0)
            if (block.lines.isEmpty()) {
                val txt = block.text.trim()
                if (txt.isNotEmpty()) {
                    out.add(ScreenTextRegion(text = txt, bounds = Rect(blockBox)))
                }
            } else {
                for (line in block.lines) {
                    val txt = line.text.trim()
                    if (txt.isEmpty()) continue
                    val box = line.boundingBox ?: blockBox
                    out.add(ScreenTextRegion(text = txt, bounds = Rect(box)))
                }
            }
        }
        return out
    }

    override fun close() {
        synchronized(lock) {
            closed = true
            runCatching { recognizer?.close() }
            recognizer = null
        }
    }
}
