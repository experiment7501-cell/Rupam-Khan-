package com.jarvis.assistant.reminders

import android.content.Context
import android.util.Log
import com.jarvis.assistant.autoreply.CallerIntelligencePipeline
import com.jarvis.assistant.autoreply.UserConfigRepository
import com.jarvis.assistant.data.AssistantLanguage
import com.jarvis.assistant.data.JarvisSettingsStore
import com.jarvis.assistant.data.JarvisVaultDatabase
import com.jarvis.assistant.data.ReminderItem
import com.jarvis.assistant.data.ReminderPriority
import com.jarvis.assistant.data.ReminderSpokenMode
import com.jarvis.assistant.voice.AssistantPersonality
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.launch
import java.io.File
import java.io.FileOutputStream
import java.security.MessageDigest

/**
 * Abstraction for synthesizing JARVIS Original Voice WAV audio bytes so unit tests
 * can exercise Tier-1/Tier-2/Tier-3 spoken fallback cleanly without real network calls.
 */
interface ReminderVoiceSynthesizer {
    fun synthesizeWavSync(
        context: Context,
        script: String,
        languageCode: String,
        timeoutMs: Int
    ): ByteArray?
}

object GeminiOriginalVoiceSynthesizer : ReminderVoiceSynthesizer {
    override fun synthesizeWavSync(
        context: Context,
        script: String,
        languageCode: String,
        timeoutMs: Int
    ): ByteArray? {
        return CallerIntelligencePipeline.synthesizeOriginalVoiceWavSync(
            text = script,
            languageCode = languageCode,
            context = context,
            readTimeoutMs = timeoutMs
        )
    }
}

/**
 * Manages pre-synthesized JARVIS Original Voice WAV clips cached in app-private storage:
 * `filesDir/reminder_voice_cache/rem_<safeId>_<hash12>.wav`
 *
 * Guarantees:
 * - Instant zero-latency, offline-resilient playback when reminders fire in the background.
 * - Automatic cache invalidation when title, notes, language, priority, or user address changes.
 * - Strict integrity check (> 1024 bytes) with corrupt file auto-removal.
 * - Automatic orphan cleanup on delete / completion / boot maintenance.
 */
object ReminderVoiceCacheManager {

    private const val TAG = "ReminderVoiceCache"
    const val CACHE_DIR_NAME = "reminder_voice_cache"
    const val MIN_VALID_WAV_BYTES = 1024L
    const val DEFAULT_PREFETCH_TIMEOUT_MS = 12_000
    const val LIVE_FALLBACK_TIMEOUT_MS = 9_000

    private val ioScope = CoroutineScope(SupervisorJob() + Dispatchers.IO)

    @Volatile
    var synthesizerOverrideForTesting: ReminderVoiceSynthesizer? = null

    data class VoiceCacheResult(
        val file: File,
        val contentHash: String,
        val fromExistingCache: Boolean
    )

    private fun activeSynthesizer(): ReminderVoiceSynthesizer =
        synthesizerOverrideForTesting ?: GeminiOriginalVoiceSynthesizer

    fun cacheDir(context: Context): File {
        return File(context.applicationContext.filesDir, CACHE_DIR_NAME).apply {
            if (!exists()) mkdirs()
        }
    }

    fun buildSpokenScript(
        reminder: ReminderItem,
        language: AssistantLanguage,
        userTitle: String
    ): String {
        val cleanTitle = reminder.title.replace(Regex("\\s+"), " ").trim()
        val cleanNote = reminder.notes
            .replace(Regex("\\s+"), " ")
            .trim()
            .take(120)
        val cleanUser = userTitle.trim().ifEmpty { "Sir" }
        val isUrgent = reminder.priority == ReminderPriority.URGENT
        val noteSuffix = if (cleanNote.isNotEmpty()) ". $cleanNote" else ""

        return when (language) {
            AssistantLanguage.HINGLISH -> {
                if (isUrgent) {
                    "$cleanUser, urgent reminder hai: $cleanTitle$noteSuffix."
                } else {
                    "$cleanUser, reminder hai: $cleanTitle$noteSuffix."
                }
            }
            AssistantLanguage.BENGLISH -> {
                if (isUrgent) {
                    "$cleanUser, urgent reminder achhe: $cleanTitle$noteSuffix."
                } else {
                    "$cleanUser, ekta reminder achhe: $cleanTitle$noteSuffix."
                }
            }
            AssistantLanguage.ENGLISH -> {
                if (isUrgent) {
                    "$cleanUser, urgent reminder: $cleanTitle$noteSuffix."
                } else {
                    "$cleanUser, here is your reminder: $cleanTitle$noteSuffix."
                }
            }
        }.replace("..", ".")
    }

    fun computeContentHash(
        reminder: ReminderItem,
        language: AssistantLanguage,
        userTitle: String,
        voiceName: String = AssistantPersonality.LIVE_VOICE_NAME
    ): String {
        val script = buildSpokenScript(reminder, language, userTitle)
        val payload = "${script}|${language.wireValue}|${voiceName}|${reminder.priority.wireValue}"
        val digest = MessageDigest.getInstance("SHA-256").digest(payload.toByteArray(Charsets.UTF_8))
        return digest.joinToString("") { "%02x".format(it) }
    }

    fun resolveLanguage(context: Context): AssistantLanguage {
        return runCatching { JarvisSettingsStore.getInstance(context).current.language }
            .getOrDefault(AssistantLanguage.HINGLISH)
    }

    fun resolveUserTitle(context: Context): String {
        return runCatching { UserConfigRepository.getInstance(context).currentConfig.formattedUserTitle }
            .getOrDefault("Sir")
            .ifBlank { "Sir" }
    }

    fun expectedCacheFile(context: Context, reminderId: String, contentHash: String): File {
        val safeId = sanitizeId(reminderId)
        val shortHash = contentHash.take(12).ifEmpty { "000000000000" }
        return File(cacheDir(context), "rem_${safeId}_${shortHash}.wav")
    }

    fun isValidCachedWav(file: File?): Boolean {
        if (file == null || !file.exists() || !file.isFile) return false
        if (file.length() <= MIN_VALID_WAV_BYTES) {
            runCatching { file.delete() }
            return false
        }
        return true
    }

    /**
     * Checks whether a valid, up-to-date cached WAV exists for [reminder].
     * If a corrupt/truncated file (<= 1024 bytes) is detected, deletes it and returns null.
     */
    fun getValidCachedFile(
        context: Context,
        reminder: ReminderItem,
        language: AssistantLanguage = resolveLanguage(context),
        userTitle: String = resolveUserTitle(context)
    ): File? {
        val expectedHash = computeContentHash(reminder, language, userTitle)
        // Prefer explicit path if hash matches
        if (reminder.voiceCachePath.isNotBlank() && reminder.voiceCacheHash == expectedHash) {
            val f = File(reminder.voiceCachePath)
            if (isValidCachedWav(f)) return f
        }
        // Fallback check deterministic filename
        val candidate = expectedCacheFile(context, reminder.id, expectedHash)
        if (isValidCachedWav(candidate)) return candidate
        return null
    }

    /**
     * Synchronously synthesizes JARVIS Original Voice WAV for [reminder], writes it atomically,
     * updates the vault DB cache metadata, and deletes stale hash files for this reminder ID.
     */
    fun synthesizeAndCacheSync(
        context: Context,
        reminder: ReminderItem,
        timeoutMs: Int = DEFAULT_PREFETCH_TIMEOUT_MS,
        language: AssistantLanguage = resolveLanguage(context),
        userTitle: String = resolveUserTitle(context)
    ): VoiceCacheResult? {
        if (reminder.spokenMode == ReminderSpokenMode.NOTIFICATION_ONLY) return null
        if (reminder.title.isBlank()) return null

        val contentHash = computeContentHash(reminder, language, userTitle)
        val targetFile = expectedCacheFile(context, reminder.id, contentHash)

        if (isValidCachedWav(targetFile)) {
            if (reminder.voiceCachePath != targetFile.absolutePath || reminder.voiceCacheHash != contentHash) {
                runCatching {
                    JarvisVaultDatabase.getInstance(context)
                        .updateReminderVoiceCache(reminder.id, targetFile.absolutePath, contentHash)
                }
            }
            return VoiceCacheResult(targetFile, contentHash, fromExistingCache = true)
        }

        val script = buildSpokenScript(reminder, language, userTitle)
        val appCtx = context.applicationContext
        var wavBytes: ByteArray? = null
        for (attempt in 0..1) {
            wavBytes = runCatching {
                activeSynthesizer().synthesizeWavSync(
                    context = appCtx,
                    script = script,
                    languageCode = language.wireValue,
                    timeoutMs = timeoutMs
                )
            }.onFailure { err ->
                Log.w(TAG, "Original voice synthesis attempt #${attempt + 1} failed for ${reminder.id}: ${err.message}")
            }.getOrNull()

            if (wavBytes != null && wavBytes.size.toLong() > MIN_VALID_WAV_BYTES) {
                break
            }
            val canRetry = attempt == 0 && (
                synthesizerOverrideForTesting != null ||
                    CallerIntelligencePipeline.isNetworkAvailable(appCtx)
                )
            if (canRetry) {
                runCatching { Thread.sleep(250L) }
            } else {
                break
            }
        }

        if (wavBytes == null || wavBytes.size.toLong() <= MIN_VALID_WAV_BYTES) {
            return null
        }

        return try {
            val dir = cacheDir(context)
            val tmpFile = File(dir, "${targetFile.name}.tmp")
            FileOutputStream(tmpFile).use { fos ->
                fos.write(wavBytes)
                fos.flush()
                runCatching { fos.fd.sync() }
            }
            if (targetFile.exists()) {
                targetFile.delete()
            }
            val renamed = tmpFile.renameTo(targetFile)
            if (!renamed) {
                tmpFile.copyTo(targetFile, overwrite = true)
                tmpFile.delete()
            }
            if (!isValidCachedWav(targetFile)) {
                return null
            }
            // Remove older hash variants for this reminder ID
            deleteOldVariantsForReminder(context, reminder.id, keepFileName = targetFile.name)

            runCatching {
                JarvisVaultDatabase.getInstance(context)
                    .updateReminderVoiceCache(reminder.id, targetFile.absolutePath, contentHash)
            }
            VoiceCacheResult(targetFile, contentHash, fromExistingCache = false)
        } catch (e: Exception) {
            Log.w(TAG, "Failed writing reminder WAV cache for ${reminder.id}: ${e.message}")
            null
        }
    }

    /**
     * Triggers non-blocking pre-synthesis immediately and schedules a network-constrained
     * WorkManager backfill if the immediate attempt cannot complete (e.g., offline).
     */
    fun preSynthesizeOrEnqueueBackfill(context: Context, reminder: ReminderItem) {
        val appCtx = context.applicationContext
        if (reminder.completed || reminder.isPaused || reminder.spokenMode == ReminderSpokenMode.NOTIFICATION_ONLY) {
            return
        }
        ioScope.launch {
            val result = synthesizeAndCacheSync(appCtx, reminder, DEFAULT_PREFETCH_TIMEOUT_MS)
            if (result == null) {
                ReminderVoicePrefetchWorker.enqueueSingle(appCtx, reminder.id)
            }
        }
    }

    fun deleteCacheForReminder(context: Context, reminderId: String) {
        if (reminderId.isBlank()) return
        val prefix = "rem_${sanitizeId(reminderId)}_"
        runCatching {
            cacheDir(context).listFiles()?.forEach { file ->
                if (file.name.startsWith(prefix)) {
                    file.delete()
                }
            }
        }
    }

    fun clearAllCache(context: Context) {
        runCatching {
            val dir = File(context.applicationContext.filesDir, CACHE_DIR_NAME)
            if (dir.exists()) {
                dir.listFiles()?.forEach { runCatching { it.delete() } }
            }
        }
    }

    fun pruneOrphanedCacheFiles(context: Context, activeReminderIds: Set<String>): Int {
        val allowedPrefixes = activeReminderIds.map { "rem_${sanitizeId(it)}_" }.toSet()
        var deleted = 0
        runCatching {
            cacheDir(context).listFiles()?.forEach { file ->
                val isTmp = file.name.endsWith(".tmp")
                val matchesActive = allowedPrefixes.any { file.name.startsWith(it) }
                if (isTmp || !matchesActive || file.length() <= MIN_VALID_WAV_BYTES) {
                    if (file.delete()) deleted++
                }
            }
        }
        return deleted
    }

    private fun deleteOldVariantsForReminder(context: Context, reminderId: String, keepFileName: String) {
        val prefix = "rem_${sanitizeId(reminderId)}_"
        runCatching {
            cacheDir(context).listFiles()?.forEach { file ->
                if (file.name.startsWith(prefix) && file.name != keepFileName) {
                    file.delete()
                }
            }
        }
    }

    private fun sanitizeId(raw: String): String {
        return raw.replace(Regex("[^a-zA-Z0-9_-]"), "_").take(48).ifEmpty { "id" }
    }
}
