package com.jarvis.assistant.sentinel

import android.content.Context
import android.security.keystore.KeyGenParameterSpec
import android.security.keystore.KeyProperties
import java.io.File
import java.security.KeyStore
import java.security.SecureRandom
import java.time.Instant
import java.time.ZoneId
import java.time.ZoneOffset
import java.time.format.DateTimeFormatter
import java.util.UUID
import javax.crypto.Cipher
import javax.crypto.KeyGenerator
import javax.crypto.SecretKey
import javax.crypto.spec.GCMParameterSpec
import javax.crypto.spec.SecretKeySpec

/**
 * JARVIS V6.5 Pillar 1 — Private Encrypted Intruder Selfie Engine.
 *
 * Capabilities:
 * - Evaluates 3 captured front-camera frames using real discrete 2D Laplacian variance sharpness
 *   scoring + face-presence preference, keeping the clearest frame.
 * - Encrypts JPEG bytes using AES-256-GCM (12-byte random IV + 128-bit GCM auth tag) via
 *   AndroidKeyStore key (with private fallback key only if KeyStore provider is absent in JVM tests).
 * - Writes exclusively inside `filesDir/sentinel_private/` guarded by `.nomedia`.
 * - ZERO-LEAK GUARANTEE: Never writes to MediaStore, never sends intruder photos to Gemini,
 *   and never writes to UnifiedTimelineRepository.
 */
object IntruderSelfieCaptureEngine {

    private const val PRIVATE_VAULT_DIR = "sentinel_private"
    private const val KEYSTORE_PROVIDER = "AndroidKeyStore"
    private const val KEY_ALIAS = "jarvis_v65_sentinel_evidence_aes256"
    private const val FALLBACK_KEY_FILE = ".sentinel_fallback.key"
    private const val GCM_IV_BYTES = 12
    private const val GCM_TAG_BITS = 128

    private val istZone = ZoneId.of("Asia/Kolkata")
    private val isoFormatter = DateTimeFormatter.ISO_OFFSET_DATE_TIME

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
        val scored = candidates.take(3).map { frame ->
            frame to computeLaplacianSharpnessVariance(frame.lumaPixels, frame.width, frame.height)
        }
        val withFace = scored.filter { it.first.faceDetected }
        val pool = if (withFace.isNotEmpty()) withFace else scored
        return pool.maxByOrNull { it.second }
    }

    fun captureAndEncryptEvidence(
        context: Context,
        candidates: List<IntruderFrameCandidate>,
        triggerMode: SentinelGuardMode,
        latitude: Double? = null,
        longitude: Double? = null,
        locationAccuracyMeters: Float? = null,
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
            latitude = latitude,
            longitude = longitude,
            locationAccuracyMeters = locationAccuracyMeters,
            batteryPercent = batteryPercent,
            sharpnessVariance = sharpness,
            faceDetected = selectedFrame.faceDetected,
            zeroLeakPrivateVault = true
        )
        SentinelSecurityStore.recordIntruderEvidence(context, record)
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
