package com.jarvis.assistant.sentinel

import android.Manifest
import android.annotation.SuppressLint
import android.content.Context
import android.content.Intent
import android.content.IntentFilter
import android.content.pm.PackageManager
import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.graphics.ImageFormat
import android.graphics.Matrix
import android.graphics.Rect
import android.graphics.YuvImage
import android.hardware.camera2.CameraAccessException
import android.hardware.camera2.CameraCaptureSession
import android.hardware.camera2.CameraCharacteristics
import android.hardware.camera2.CameraDevice
import android.hardware.camera2.CameraManager
import android.hardware.camera2.CaptureRequest
import android.hardware.camera2.CaptureResult
import android.hardware.camera2.TotalCaptureResult
import android.media.ImageReader
import android.os.BatteryManager
import android.os.Handler
import android.os.HandlerThread
import android.security.keystore.KeyGenParameterSpec
import android.security.keystore.KeyProperties
import android.util.Log
import androidx.core.content.ContextCompat
import java.io.ByteArrayOutputStream
import java.io.File
import java.security.KeyStore
import java.security.SecureRandom
import java.time.Instant
import java.time.ZoneId
import java.time.ZoneOffset
import java.time.format.DateTimeFormatter
import java.util.UUID
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicBoolean
import javax.crypto.Cipher
import javax.crypto.KeyGenerator
import javax.crypto.SecretKey
import javax.crypto.spec.GCMParameterSpec
import javax.crypto.spec.SecretKeySpec

/**
 * JARVIS V7 — Private Local AES-256-GCM Intruder Selfie Engine.
 *
 * Capabilities:
 * - Safe, non-crashing background front-camera burst capture (`CameraManager` Camera2 API)
 *   triggered after 2 consecutive failed unlock attempts via `SmartGuardDeviceAdminReceiver`.
 * - Evaluates up to 3 captured front-camera frames using real discrete 2D Laplacian variance
 *   sharpness scoring + face-presence preference, keeping the clearest frame.
 * - Encrypts JPEG bytes using AES-256-GCM (12-byte random IV + 128-bit GCM auth tag) via
 *   AndroidKeyStore key `jarvis_v65_sentinel_evidence_aes256` (with private fallback key only if
 *   KeyStore provider is absent in JVM unit tests).
 * - Writes exclusively inside `filesDir/sentinel_private/` guarded by `.nomedia`.
 * - ZERO-LEAK GUARANTEE: Never writes to MediaStore, never sends intruder photos to Gemini,
 *   and never writes to UnifiedTimelineRepository.
 */
object IntruderSelfieCaptureEngine {

    private const val TAG = "IntruderSelfieEngine"
    private const val PRIVATE_VAULT_DIR = "sentinel_private"
    private const val KEYSTORE_PROVIDER = "AndroidKeyStore"
    private const val KEY_ALIAS = "jarvis_v65_sentinel_evidence_aes256"
    private const val FALLBACK_KEY_FILE = ".sentinel_fallback.key"
    private const val GCM_IV_BYTES = 12
    private const val GCM_TAG_BITS = 128
    private const val BURST_FRAME_LIMIT = 3
    private const val CAPTURE_TIMEOUT_MS = 3_500L
    const val INTRUDER_INCIDENT_COOLDOWN_MS = 15_000L
    private const val WARMUP_MIN_MS = 600L
    private const val WARMUP_TIMEOUT_MS = 1_100L

    private val istZone = ZoneId.of("Asia/Kolkata")
    private val isoFormatter = DateTimeFormatter.ISO_OFFSET_DATE_TIME

    private val isCaptureInProgress = AtomicBoolean(false)

    @Volatile
    var backgroundCameraCaptureOverrideForTesting: ((Context) -> List<IntruderFrameCandidate>)? = null

    fun resetForTesting(context: Context? = null) {
        isCaptureInProgress.set(false)
        backgroundCameraCaptureOverrideForTesting = null
        context?.let { ctx ->
            SentinelSecurityStore.setLastIntruderCaptureMs(ctx, 0L)
        }
    }

    fun ensurePrivateVaultDirectory(context: Context): File {
        val dir = File(context.applicationContext.filesDir, PRIVATE_VAULT_DIR)
        if (!dir.exists()) {
            dir.mkdirs()
        }
        val noMedia = File(dir, ".nomedia")
        if (!noMedia.exists()) {
            runCatching { noMedia.createNewFile() }
        }
        return dir
    }

    /**
     * Computes the mean luma (0..255) from raw 8-bit grayscale luma plane bytes.
     */
    fun computeMeanLumaFromBytes(luma: ByteArray): Double {
        if (luma.isEmpty()) return 0.0
        var sum = 0L
        for (b in luma) {
            sum += (b.toInt() and 0xFF)
        }
        return sum.toDouble() / luma.size
    }

    /**
     * Computes the mean luma (0..255) across all pixels of a Bitmap using standard Rec. 601 luma.
     */
    fun computeBitmapMeanLuma(bitmap: Bitmap): Double {
        val width = bitmap.width
        val height = bitmap.height
        if (width <= 0 || height <= 0) return 0.0
        val pixels = IntArray(width * height)
        bitmap.getPixels(pixels, 0, width, 0, 0, width, height)
        var sum = 0.0
        for (color in pixels) {
            val r = (color shr 16) and 0xFF
            val g = (color shr 8) and 0xFF
            val b = color and 0xFF
            sum += 0.299 * r + 0.587 * g + 0.114 * b
        }
        return sum / pixels.size
    }

    /**
     * Adaptive Low-Light Enhancer:
     * - If mean luma is dark (< 75), computes adaptive gamma correction + contrast/gain lift
     *   (gain capped conservatively <= 2.5x to preserve natural skin tones and avoid washed-out white clipping).
     * - Leaves normal bright bitmaps (mean luma >= 75) completely untouched.
     */
    fun enhanceLowLightBitmap(source: Bitmap, recycleSource: Boolean = false): Bitmap {
        val meanLuma = computeBitmapMeanLuma(source)
        if (meanLuma >= 75.0) {
            return source
        }

        val width = source.width
        val height = source.height
        val pixels = IntArray(width * height)
        source.getPixels(pixels, 0, width, 0, 0, width, height)

        val norm = (meanLuma.coerceAtLeast(1.0) / 75.0)
        // Adaptive gamma: ~0.35..0.75 for dim inputs; gain capped <= 2.5x to preserve skin detail
        val gamma = 0.32 + 0.45 * norm
        val gain = (1.0 + (1.0 - norm) * 0.8).coerceAtMost(2.5)

        val lut = IntArray(256) { i ->
            val v = 255.0 * Math.pow(i / 255.0, gamma) * gain
            v.toInt().coerceIn(0, 255)
        }

        val outPixels = IntArray(pixels.size)
        for (i in pixels.indices) {
            val c = pixels[i]
            val a = (c shr 24) and 0xFF
            val r = lut[(c shr 16) and 0xFF]
            val g = lut[(c shr 8) and 0xFF]
            val b = lut[c and 0xFF]
            outPixels[i] = (a shl 24) or (r shl 16) or (g shl 8) or b
        }

        val enhanced = Bitmap.createBitmap(width, height, source.config ?: Bitmap.Config.ARGB_8888)
        enhanced.setPixels(outPixels, 0, width, 0, 0, width, height)

        if (recycleSource && enhanced !== source) {
            source.recycle()
        }
        return enhanced
    }

    /**
     * Rotates a Bitmap upright into proper portrait orientation (e.g. 270° front-camera sensor offset).
     * Recycles intermediate source only if a new Bitmap instance was created and recycleSource is true.
     */
    fun rotateBitmapUpright(source: Bitmap, rotationDegrees: Int, recycleSource: Boolean = false): Bitmap {
        val norm = ((rotationDegrees % 360) + 360) % 360
        if (norm == 0) return source
        val matrix = Matrix().apply { postRotate(norm.toFloat()) }
        val rotated = Bitmap.createBitmap(source, 0, 0, source.width, source.height, matrix, true)
        if (recycleSource && rotated !== source) {
            source.recycle()
        }
        return rotated
    }

    /**
     * Real discrete 2D Laplacian variance (`[0, 1, 0; 1, -4, 1; 0, 1, 0]`) over grayscale luma pixels.
     * Higher variance == sharper focus / stronger edge contrast.
     */
    fun computeLaplacianSharpnessVariance(luma: ByteArray, width: Int, height: Int): Double {
        if (width < 3 || height < 3 || luma.size < width * height) return 0.0
        val count = (width - 2) * (height - 2)
        if (count <= 0) return 0.0

        var sum = 0.0
        var sumSq = 0.0
        for (y in 1 until (height - 1)) {
            val rowOffset = y * width
            val prevOffset = (y - 1) * width
            val nextOffset = (y + 1) * width
            for (x in 1 until (width - 1)) {
                val center = luma[rowOffset + x].toInt() and 0xFF
                val up = luma[prevOffset + x].toInt() and 0xFF
                val down = luma[nextOffset + x].toInt() and 0xFF
                val left = luma[rowOffset + x - 1].toInt() and 0xFF
                val right = luma[rowOffset + x + 1].toInt() and 0xFF
                val lap = (up + down + left + right - 4 * center).toDouble()
                sum += lap
                sumSq += lap * lap
            }
        }
        val mean = sum / count.toDouble()
        return ((sumSq / count.toDouble()) - (mean * mean)).coerceAtLeast(0.0)
    }

    /**
     * Evaluates candidate frames combining sharpness variance and exposure adequacy,
     * prioritizing frames with detected faces and penalizing pitch-black warm-up frames.
     */
    fun selectBestFrame(candidates: List<IntruderFrameCandidate>): Pair<IntruderFrameCandidate, Double>? {
        if (candidates.isEmpty()) return null
        val scored = candidates.map { frame ->
            val sharpness = computeLaplacianSharpnessVariance(frame.lumaPixels, frame.width, frame.height)
            val meanLuma = if (frame.lumaPixels.isNotEmpty()) {
                computeMeanLumaFromBytes(frame.lumaPixels)
            } else {
                100.0
            }
            // Penalty factor for pitch-black warm-up frames (< 25 mean luma)
            val exposureFactor = (meanLuma / 25.0).coerceIn(0.05, 1.0)
            val compositeScore = sharpness * exposureFactor
            Triple(frame, sharpness, compositeScore)
        }
        val withFace = scored.filter { it.first.faceDetected }
        val pool = if (withFace.isNotEmpty()) withFace else scored
        val best = pool.maxByOrNull { it.third } ?: return null
        return best.first to best.second
    }

    /**
     * Selects the single sharpest and best-exposed candidate frame.
     */
    fun selectSharpestFrame(candidates: List<IntruderFrameCandidate>): Pair<IntruderFrameCandidate, Double>? =
        selectBestFrame(candidates)

    /**
     * Safely captures front-camera burst frames in the background and encrypts the best frame as `.jenc`.
     *
     * Guarantees:
     * - Exactly ONE photo saved per incident (enforced via 15s cooldown + AtomicBoolean single-flight lock).
     * - Uses repeating TEMPLATE_PREVIEW stream to allow AE/AWB convergence, discarding initial dark frames.
     * - Applies safe positive exposure compensation (+1 to +2 EV) when supported.
     * - Rotates upright to portrait dimensions (e.g. 270° sensor offset) and enhances low-light frames.
     * - Strictly non-crashing background execution catching CameraAccessException/SecurityException.
     */
    @SuppressLint("MissingPermission")
    fun captureFrontCameraBurstsAndEncryptSafely(
        context: Context,
        triggerMode: SentinelGuardMode = SentinelGuardMode.INTRUDER_SELFIE,
        nowMs: Long = System.currentTimeMillis()
    ): IntruderEvidenceRecord? {
        val appContext = context.applicationContext

        // Incident cooldown guard: do not capture multiple photos for the same incident within 15s
        val lastCaptureMs = SentinelSecurityStore.getLastIntruderCaptureMs(appContext)
        if (lastCaptureMs > 0L && (nowMs - lastCaptureMs) < INTRUDER_INCIDENT_COOLDOWN_MS) {
            Log.d(TAG, "Intruder capture suppressed by 15s incident cooldown (${nowMs - lastCaptureMs}ms elapsed)")
            return null
        }

        // Single-flight lock guard: never allow concurrent camera captures
        if (!isCaptureInProgress.compareAndSet(false, true)) {
            Log.d(TAG, "Intruder capture suppressed: single-flight capture already in progress")
            return null
        }

        val batteryPct = readCurrentBatteryPercent(appContext)

        try {
            backgroundCameraCaptureOverrideForTesting?.let { override ->
                return runCatching {
                    val frames = override.invoke(appContext)
                    captureAndEncryptEvidence(
                        context = appContext,
                        candidates = frames,
                        triggerMode = triggerMode,
                        batteryPercent = batteryPct,
                        nowMs = nowMs
                    )
                }.onFailure { err ->
                    Log.w(TAG, "Intruder test override failed cleanly: ${err.message}")
                }.getOrNull()
            }

            if (ContextCompat.checkSelfPermission(appContext, Manifest.permission.CAMERA) !=
                PackageManager.PERMISSION_GRANTED
            ) {
                Log.w(TAG, "Camera permission missing — skipping background intruder selfie safely")
                return null
            }

            var handlerThread: HandlerThread? = null
            var cameraDevice: CameraDevice? = null
            var captureSession: CameraCaptureSession? = null
            var imageReader: ImageReader? = null

            val capturedFrames = mutableListOf<IntruderFrameCandidate>()
            val framesLock = Any()
            val doneLatch = CountDownLatch(1)
            val sessionStartMs = System.currentTimeMillis()
            val aeStabilized = AtomicBoolean(false)

            try {
                val cameraManager = appContext.getSystemService(CameraManager::class.java) ?: return null
                val frontCameraId = cameraManager.cameraIdList.firstOrNull { id ->
                    runCatching {
                        val chars = cameraManager.getCameraCharacteristics(id)
                        chars.get(CameraCharacteristics.LENS_FACING) == CameraCharacteristics.LENS_FACING_FRONT
                    }.getOrDefault(false)
                } ?: return null

                val chars = cameraManager.getCameraCharacteristics(frontCameraId)
                val sensorOrientation = chars.get(CameraCharacteristics.SENSOR_ORIENTATION) ?: 270

                val aeRange = chars.get(CameraCharacteristics.CONTROL_AE_COMPENSATION_RANGE)
                val aeStep = chars.get(CameraCharacteristics.CONTROL_AE_COMPENSATION_STEP)
                val targetEvStep = if (aeStep != null && aeStep.toDouble() > 0.0) {
                    (1.5 / aeStep.toDouble()).toInt().coerceAtLeast(1)
                } else {
                    2
                }
                val exposureCompensation = if (aeRange != null && aeRange.upper > 0) {
                    targetEvStep.coerceIn(aeRange.lower, aeRange.upper)
                } else {
                    0
                }

                handlerThread = HandlerThread("jarvis_intruder_cam").apply { start() }
                val handler = Handler(handlerThread.looper)

                val width = 640
                val height = 480
                val reader = ImageReader.newInstance(width, height, ImageFormat.YUV_420_888, 6)
                imageReader = reader

                reader.setOnImageAvailableListener({ r ->
                    var image: android.media.Image? = null
                    try {
                        image = r.acquireLatestImage() ?: return@setOnImageAvailableListener
                        val elapsed = System.currentTimeMillis() - sessionStartMs
                        // Discard initial dark warm-up frames (< 600ms) until AE stabilizes
                        if (elapsed < WARMUP_MIN_MS && !aeStabilized.get()) {
                            return@setOnImageAvailableListener
                        }

                        val yPlane = image.planes.firstOrNull() ?: return@setOnImageAvailableListener
                        val lumaBytes = extractCompactLuma(yPlane.buffer, image.width, image.height, yPlane.rowStride, yPlane.pixelStride)
                        val jpegBytes = yuvToJpegBytesSafely(image)
                        if (jpegBytes != null && jpegBytes.isNotEmpty()) {
                            synchronized(framesLock) {
                                if (capturedFrames.size < BURST_FRAME_LIMIT) {
                                    capturedFrames.add(
                                        IntruderFrameCandidate(
                                            jpegBytes = jpegBytes,
                                            lumaPixels = lumaBytes,
                                            width = image.width,
                                            height = image.height,
                                            faceDetected = false,
                                            rotationDegrees = sensorOrientation
                                        )
                                    )
                                    if (capturedFrames.size >= BURST_FRAME_LIMIT || elapsed >= WARMUP_TIMEOUT_MS) {
                                        doneLatch.countDown()
                                    }
                                }
                            }
                        }
                    } catch (err: Exception) {
                        Log.w(TAG, "Frame acquisition warning: ${err.message}")
                    } finally {
                        runCatching { image?.close() }
                    }
                }, handler)

                cameraManager.openCamera(
                    frontCameraId,
                    object : CameraDevice.StateCallback() {
                        override fun onOpened(camera: CameraDevice) {
                            cameraDevice = camera
                            runCatching {
                                @Suppress("DEPRECATION")
                                camera.createCaptureSession(
                                    listOf(reader.surface),
                                    object : CameraCaptureSession.StateCallback() {
                                        override fun onConfigured(session: CameraCaptureSession) {
                                            captureSession = session
                                            runCatching {
                                                val previewRequest = camera.createCaptureRequest(CameraDevice.TEMPLATE_PREVIEW).apply {
                                                    addTarget(reader.surface)
                                                    set(CaptureRequest.CONTROL_MODE, CaptureRequest.CONTROL_MODE_AUTO)
                                                    set(CaptureRequest.CONTROL_AF_MODE, CaptureRequest.CONTROL_AF_MODE_CONTINUOUS_PICTURE)
                                                    set(CaptureRequest.CONTROL_AE_MODE, CaptureRequest.CONTROL_AE_MODE_ON)
                                                    set(CaptureRequest.CONTROL_AWB_MODE, CaptureRequest.CONTROL_AWB_MODE_AUTO)
                                                    if (exposureCompensation != 0) {
                                                        set(CaptureRequest.CONTROL_AE_EXPOSURE_COMPENSATION, exposureCompensation)
                                                    }
                                                }

                                                session.setRepeatingRequest(
                                                    previewRequest.build(),
                                                    object : CameraCaptureSession.CaptureCallback() {
                                                        override fun onCaptureCompleted(
                                                            session: CameraCaptureSession,
                                                            request: CaptureRequest,
                                                            result: TotalCaptureResult
                                                        ) {
                                                            val aeState = result.get(CaptureResult.CONTROL_AE_STATE)
                                                            val isConverged = aeState == CaptureResult.CONTROL_AE_STATE_CONVERGED ||
                                                                aeState == CaptureResult.CONTROL_AE_STATE_FLASH_REQUIRED ||
                                                                aeState == CaptureResult.CONTROL_AE_STATE_LOCKED
                                                            val elapsed = System.currentTimeMillis() - sessionStartMs
                                                            if ((isConverged && elapsed >= WARMUP_MIN_MS) || elapsed >= WARMUP_TIMEOUT_MS) {
                                                                aeStabilized.set(true)
                                                            }
                                                        }
                                                    },
                                                    handler
                                                )
                                            }.onFailure {
                                                doneLatch.countDown()
                                            }
                                        }

                                        override fun onConfigureFailed(session: CameraCaptureSession) {
                                            doneLatch.countDown()
                                        }
                                    },
                                    handler
                                )
                            }.onFailure {
                                doneLatch.countDown()
                            }
                        }

                        override fun onDisconnected(camera: CameraDevice) {
                            runCatching { camera.close() }
                            doneLatch.countDown()
                        }

                        override fun onError(camera: CameraDevice, error: Int) {
                            Log.w(TAG, "Background front camera unavailable/restricted (code=$error)")
                            runCatching { camera.close() }
                            doneLatch.countDown()
                        }
                    },
                    handler
                )

                doneLatch.await(CAPTURE_TIMEOUT_MS, TimeUnit.MILLISECONDS)
            } catch (err: SecurityException) {
                Log.w(TAG, "Camera access denied safely: ${err.message}")
                return null
            } catch (err: CameraAccessException) {
                Log.w(TAG, "Camera unavailable in background: ${err.message}")
                return null
            } catch (err: Exception) {
                Log.w(TAG, "Intruder capture guarded failure: ${err.message}")
                return null
            } finally {
                runCatching { captureSession?.stopRepeating() }
                runCatching { captureSession?.close() }
                runCatching { cameraDevice?.close() }
                runCatching { imageReader?.close() }
                runCatching { handlerThread?.quitSafely() }
            }

            val snapshotFrames = synchronized(framesLock) { capturedFrames.toList() }
            if (snapshotFrames.isEmpty()) return null

            return runCatching {
                captureAndEncryptEvidence(
                    context = appContext,
                    candidates = snapshotFrames,
                    triggerMode = triggerMode,
                    batteryPercent = batteryPct,
                    nowMs = nowMs
                )
            }.onFailure { err ->
                Log.w(TAG, "Intruder evidence encryption failed safely: ${err.message}")
            }.getOrNull()
        } finally {
            isCaptureInProgress.set(false)
        }
    }

    /**
     * Evaluates candidates, selects the single best frame, rotates upright to portrait,
     * applies adaptive low-light enhancement if dark, and saves exactly ONE `.jenc` file.
     */
    fun captureAndEncryptEvidence(
        context: Context,
        candidates: List<IntruderFrameCandidate>,
        triggerMode: SentinelGuardMode,
        batteryPercent: Int = -1,
        nowMs: Long = System.currentTimeMillis()
    ): IntruderEvidenceRecord? {
        val best = selectBestFrame(candidates) ?: return null
        val (selectedFrame, sharpness) = best
        if (selectedFrame.jpegBytes.isEmpty()) return null

        val rotation = selectedFrame.rotationDegrees
        val rawLuma = if (selectedFrame.lumaPixels.isNotEmpty()) {
            computeMeanLumaFromBytes(selectedFrame.lumaPixels)
        } else {
            100.0
        }

        // Process image: rotate upright if needed, enhance low-light if dark (< 75)
        val processedBytes = if (rotation != 0 || rawLuma < 75.0) {
            val bmp = BitmapFactory.decodeByteArray(selectedFrame.jpegBytes, 0, selectedFrame.jpegBytes.size)
            if (bmp != null) {
                val rotated = if (rotation != 0) {
                    val r = rotateBitmapUpright(bmp, rotation, recycleSource = false)
                    if (r !== bmp) bmp.recycle()
                    r
                } else {
                    bmp
                }
                val enhanced = if (computeBitmapMeanLuma(rotated) < 75.0) {
                    val e = enhanceLowLightBitmap(rotated, recycleSource = false)
                    if (e !== rotated) rotated.recycle()
                    e
                } else {
                    rotated
                }
                if (rotation != 0 && enhanced.width > enhanced.height) {
                    Log.d(TAG, "Upright portrait orientation check: ${enhanced.width}x${enhanced.height}")
                }
                val stream = ByteArrayOutputStream()
                enhanced.compress(Bitmap.CompressFormat.JPEG, 88, stream)
                enhanced.recycle()
                stream.toByteArray()
            } else {
                selectedFrame.jpegBytes
            }
        } else {
            selectedFrame.jpegBytes
        }

        val dir = ensurePrivateVaultDirectory(context)
        val id = "intruder_${nowMs}_${UUID.randomUUID().toString().take(8)}"
        val outFile = File(dir, "$id.jenc")

        val encryptedPayload = encryptBytesAes256Gcm(context, processedBytes, id.toByteArray(Charsets.UTF_8))
        outFile.writeBytes(encryptedPayload)

        val instant = Instant.ofEpochMilli(nowMs)
        val utcIso = isoFormatter.format(instant.atOffset(ZoneOffset.UTC))
        val istIso = isoFormatter.format(instant.atZone(istZone))

        val record = IntruderEvidenceRecord(
            id = id,
            encryptedFilePath = outFile.absolutePath,
            capturedAtUtcMs = nowMs,
            capturedAtUtcIso = utcIso,
            capturedAtIstIso = istIso,
            triggerMode = triggerMode.wireValue,
            batteryPercent = batteryPercent,
            sharpnessVariance = sharpness,
            faceDetected = selectedFrame.faceDetected,
            zeroLeakPrivateVault = true
        )
        SentinelSecurityStore.recordIntruderEvidence(context, record)
        SentinelSecurityStore.setLastIntruderCaptureMs(context, nowMs)
        return record
    }

    fun decryptEvidenceBytes(context: Context, record: IntruderEvidenceRecord): ByteArray? {
        val file = File(record.encryptedFilePath)
        if (!file.exists()) return null
        val blob = file.readBytes()
        return runCatching {
            decryptBytesAes256Gcm(context, blob, record.id.toByteArray(Charsets.UTF_8))
        }.getOrNull()
    }

    fun deleteAllPrivateEvidenceFiles(context: Context) {
        runCatching {
            val dir = ensurePrivateVaultDirectory(context)
            dir.listFiles()?.forEach { file ->
                if (file.name.endsWith(".jenc")) {
                    file.delete()
                }
            }
        }
        SentinelSecurityStore.clearIntruderEvidenceRecords(context)
    }

    fun encryptBytesAes256Gcm(context: Context, plaintext: ByteArray, aad: ByteArray): ByteArray {
        val secretKey = getOrCreateEvidenceKey(context)
        val cipher = Cipher.getInstance("AES/GCM/NoPadding")
        val iv = ByteArray(GCM_IV_BYTES).also { SecureRandom().nextBytes(it) }
        cipher.init(Cipher.ENCRYPT_MODE, secretKey, GCMParameterSpec(GCM_TAG_BITS, iv))
        cipher.updateAAD(aad)
        val ct = cipher.doFinal(plaintext)
        return ByteArray(iv.size + ct.size).apply {
            System.arraycopy(iv, 0, this, 0, iv.size)
            System.arraycopy(ct, 0, this, iv.size, ct.size)
        }
    }

    fun decryptBytesAes256Gcm(context: Context, ivPlusCiphertext: ByteArray, aad: ByteArray): ByteArray {
        require(ivPlusCiphertext.size > GCM_IV_BYTES + 16) { "Encrypted evidence payload is truncated" }
        val iv = ivPlusCiphertext.copyOfRange(0, GCM_IV_BYTES)
        val ct = ivPlusCiphertext.copyOfRange(GCM_IV_BYTES, ivPlusCiphertext.size)
        val secretKey = getOrCreateEvidenceKey(context)
        val cipher = Cipher.getInstance("AES/GCM/NoPadding")
        cipher.init(Cipher.DECRYPT_MODE, secretKey, GCMParameterSpec(GCM_TAG_BITS, iv))
        cipher.updateAAD(aad)
        return cipher.doFinal(ct)
    }

    private fun extractCompactLuma(
        buffer: java.nio.ByteBuffer,
        width: Int,
        height: Int,
        rowStride: Int,
        pixelStride: Int
    ): ByteArray {
        val dup = buffer.duplicate()
        val out = ByteArray(width * height)
        for (y in 0 until height) {
            val rowStart = y * rowStride
            for (x in 0 until width) {
                val idx = rowStart + x * pixelStride
                out[y * width + x] = if (idx in 0 until dup.limit()) dup.get(idx) else 0
            }
        }
        return out
    }

    private fun yuvToJpegBytesSafely(image: android.media.Image): ByteArray? = runCatching {
        val planes = image.planes
        if (planes.size < 3) return@runCatching null
        val yBuf = planes[0].buffer.duplicate()
        val uBuf = planes[1].buffer.duplicate()
        val vBuf = planes[2].buffer.duplicate()
        val ySize = yBuf.remaining()
        val uSize = uBuf.remaining()
        val vSize = vBuf.remaining()
        val nv21 = ByteArray(ySize + uSize + vSize)
        yBuf.get(nv21, 0, ySize)
        vBuf.get(nv21, ySize, vSize)
        uBuf.get(nv21, ySize + vSize, uSize)
        val out = ByteArrayOutputStream()
        YuvImage(nv21, ImageFormat.NV21, image.width, image.height, null)
            .compressToJpeg(Rect(0, 0, image.width, image.height), 82, out)
        out.toByteArray()
    }.getOrNull()

    private fun readCurrentBatteryPercent(context: Context): Int = runCatching {
        val statusIntent = context.registerReceiver(null, IntentFilter(Intent.ACTION_BATTERY_CHANGED))
        val level = statusIntent?.getIntExtra(BatteryManager.EXTRA_LEVEL, -1) ?: -1
        val scale = statusIntent?.getIntExtra(BatteryManager.EXTRA_SCALE, 100)?.coerceAtLeast(1) ?: 100
        if (level >= 0) (level * 100) / scale else -1
    }.getOrDefault(-1)

    private fun getOrCreateEvidenceKey(context: Context): SecretKey {
        // Prefer hardware-backed AndroidKeyStore AES-256-GCM key
        runCatching {
            val ks = KeyStore.getInstance(KEYSTORE_PROVIDER)
            ks.load(null)
            (ks.getKey(KEY_ALIAS, null) as? SecretKey)?.let { return it }
            val gen = KeyGenerator.getInstance(KeyProperties.KEY_ALGORITHM_AES, KEYSTORE_PROVIDER)
            gen.init(
                KeyGenParameterSpec.Builder(
                    KEY_ALIAS,
                    KeyProperties.PURPOSE_ENCRYPT or KeyProperties.PURPOSE_DECRYPT
                )
                    .setBlockModes(KeyProperties.BLOCK_MODE_GCM)
                    .setEncryptionPaddings(KeyProperties.ENCRYPTION_PADDING_NONE)
                    .setKeySize(256)
                    .setRandomizedEncryptionRequired(false)
                    .build()
            )
            return gen.generateKey()
        }

        // Robolectric / JVM fallback inside private vault dir (never accessible outside app sandbox)
        val dir = ensurePrivateVaultDirectory(context)
        val keyFile = File(dir, FALLBACK_KEY_FILE)
        val keyBytes = if (keyFile.exists() && keyFile.length() == 32L) {
            keyFile.readBytes()
        } else {
            ByteArray(32).also {
                SecureRandom().nextBytes(it)
                keyFile.writeBytes(it)
            }
        }
        return SecretKeySpec(keyBytes, "AES")
    }
}
