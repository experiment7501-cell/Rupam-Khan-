package com.jarvis.assistant.sentinel

import android.Manifest
import android.annotation.SuppressLint
import android.content.Context
import android.content.Intent
import android.content.IntentFilter
import android.content.pm.PackageManager
import android.graphics.ImageFormat
import android.graphics.Rect
import android.graphics.YuvImage
import android.hardware.camera2.CameraAccessException
import android.hardware.camera2.CameraCaptureSession
import android.hardware.camera2.CameraCharacteristics
import android.hardware.camera2.CameraDevice
import android.hardware.camera2.CameraManager
import android.hardware.camera2.CaptureRequest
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

    private val istZone = ZoneId.of("Asia/Kolkata")
    private val isoFormatter = DateTimeFormatter.ISO_OFFSET_DATE_TIME

    @Volatile
    var backgroundCameraCaptureOverrideForTesting: ((Context) -> List<IntruderFrameCandidate>)? = null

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
     * Evaluates up to 3 candidate frames and selects the sharpest frame, prioritizing frames
     * with a detected face when present.
     */
    fun selectSharpestFrame(candidates: List<IntruderFrameCandidate>): Pair<IntruderFrameCandidate, Double>? {
        if (candidates.isEmpty()) return null
        val scored = candidates.take(BURST_FRAME_LIMIT).map { frame ->
            frame to computeLaplacianSharpnessVariance(frame.lumaPixels, frame.width, frame.height)
        }
        val withFace = scored.filter { it.first.faceDetected }
        val pool = if (withFace.isNotEmpty()) withFace else scored
        return pool.maxByOrNull { it.second }
    }

    /**
     * Safely captures up to 3 front-camera burst frames in the background and encrypts the sharpest
     * frame as `.jenc`. Strictly catches SecurityException, CameraAccessException, missing front
     * camera, or Android OEM background-camera denial so lock-screen events NEVER crash the app.
     */
    @SuppressLint("MissingPermission")
    fun captureFrontCameraBurstsAndEncryptSafely(
        context: Context,
        triggerMode: SentinelGuardMode = SentinelGuardMode.INTRUDER_SELFIE,
        nowMs: Long = System.currentTimeMillis()
    ): IntruderEvidenceRecord? {
        val appContext = context.applicationContext
        val batteryPct = readCurrentBatteryPercent(appContext)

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

        try {
            val cameraManager = appContext.getSystemService(CameraManager::class.java) ?: return null
            val frontCameraId = cameraManager.cameraIdList.firstOrNull { id ->
                runCatching {
                    val chars = cameraManager.getCameraCharacteristics(id)
                    chars.get(CameraCharacteristics.LENS_FACING) == CameraCharacteristics.LENS_FACING_FRONT
                }.getOrDefault(false)
            } ?: return null

            handlerThread = HandlerThread("jarvis_intruder_cam").apply { start() }
            val handler = Handler(handlerThread.looper)

            val width = 640
            val height = 480
            val reader = ImageReader.newInstance(width, height, ImageFormat.YUV_420_888, BURST_FRAME_LIMIT + 1)
            imageReader = reader

            reader.setOnImageAvailableListener({ r ->
                var image: android.media.Image? = null
                try {
                    image = r.acquireLatestImage() ?: return@setOnImageAvailableListener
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
                                        faceDetected = false
                                    )
                                )
                                if (capturedFrames.size >= BURST_FRAME_LIMIT) {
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
                                            val requestBuilder = camera.createCaptureRequest(CameraDevice.TEMPLATE_STILL_CAPTURE).apply {
                                                addTarget(reader.surface)
                                                set(CaptureRequest.CONTROL_MODE, CaptureRequest.CONTROL_MODE_AUTO)
                                            }
                                            val burst = List(BURST_FRAME_LIMIT) { requestBuilder.build() }
                                            session.captureBurst(burst, null, handler)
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
    }

    fun captureAndEncryptEvidence(
        context: Context,
        candidates: List<IntruderFrameCandidate>,
        triggerMode: SentinelGuardMode,
        batteryPercent: Int = -1,
        nowMs: Long = System.currentTimeMillis()
    ): IntruderEvidenceRecord? {
        val best = selectSharpestFrame(candidates) ?: return null
        val (selectedFrame, sharpness) = best
        if (selectedFrame.jpegBytes.isEmpty()) return null

        val dir = ensurePrivateVaultDirectory(context)
        val id = "intruder_${nowMs}_${UUID.randomUUID().toString().take(8)}"
        val outFile = File(dir, "$id.jenc")

        val encryptedPayload = encryptBytesAes256Gcm(context, selectedFrame.jpegBytes, id.toByteArray(Charsets.UTF_8))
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
