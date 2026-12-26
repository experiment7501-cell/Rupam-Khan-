package com.jarvis.assistant.memory

import android.content.Context
import android.content.pm.PackageManager
import android.os.Build
import androidx.annotation.Keep
import com.jarvis.assistant.diagnostics.FlightDomain
import com.jarvis.assistant.diagnostics.FlightSeverity
import com.jarvis.assistant.diagnostics.JovinFlightRecorder
import com.jarvis.assistant.diagnostics.LogRedactor
import org.json.JSONArray
import org.json.JSONObject
import java.io.File
import java.io.FileOutputStream
import java.nio.charset.StandardCharsets
import java.nio.file.Files
import java.nio.file.StandardCopyOption
import java.util.Locale
import java.util.UUID
import java.util.concurrent.Executors

/**
 * Semantic, coordinate-free procedural hint learned ONLY from verified Before/After screen
 * state transitions across ANY installed Android app.
 */
@Keep
data class ProceduralHint(
    val id: String,
    val packageName: String,
    val packageVersionCode: Long,
    val intentCategory: String,
    val screenContextSignature: String,
    val targetSemanticHint: String,
    val actionType: String,
    val successCount: Int = 1,
    val failCount: Int = 0,
    val lastUsedAtMs: Long = 0L
)

/**
 * Absolute privacy firewall shared by [ProceduralMemoryStore] and [SessionNotetaker].
 * Rejects FLAG_SECURE screens, password nodes, sensitive financial/credential screens,
 * and any string containing secrets matched by [LogRedactor].
 */
object ProceduralMemoryPrivacyFirewall {
    private val SENSITIVE_CONTEXT_REGEX = Regex(
        "\\b(?:upi|mpin|otp|one[-\\s]?time\\s+password|cvv|cvc|pin\\s*code|enter\\s+pin|card\\s+number|net\\s*banking|bank\\s+account|password|passcode|passwd|login|sign\\s*in|authenticate|biometric|payment|checkout|pay\\s+now|send\\s+money|transfer\\s+money|seed\\s+phrase|private\\s+key|bearer)\\b",
        RegexOption.IGNORE_CASE
    )
    private val LONG_DIGIT_SECRET_REGEX = Regex("\\b\\d{4,}\\b")
    private val SENSITIVE_PACKAGE_HINTS = listOf(
        "bank", "paisa", "paytm", "phonepe", "upi", "bhim", "wallet",
        "bitwarden", "keepass", "onepassword", "1password", "lastpass",
        "authenticator", "authy", "broker", "trading", "stock", "demat"
    )

    @JvmStatic
    fun isSensitivePackage(packageName: String): Boolean {
        val pkg = packageName.trim().lowercase(Locale.ROOT)
        if (pkg.isEmpty()) return false
        return SENSITIVE_PACKAGE_HINTS.any { pkg.contains(it) }
    }

    @JvmStatic
    fun containsSensitiveText(raw: String): Boolean {
        if (raw.isBlank()) return false
        if (SENSITIVE_CONTEXT_REGEX.containsMatchIn(raw)) return true
        if (LONG_DIGIT_SECRET_REGEX.containsMatchIn(raw)) return true
        val redacted = LogRedactor.redact(raw)
        return redacted != raw
    }

    @JvmStatic
    fun isBlockedForRecording(
        packageName: String,
        isFlagSecure: Boolean = false,
        isPasswordNode: Boolean = false,
        screenContextText: String = "",
        candidateValue: String = ""
    ): Boolean {
        if (isFlagSecure || isPasswordNode) return true
        if (isSensitivePackage(packageName)) return true
        if (containsSensitiveText(screenContextText)) return true
        if (containsSensitiveText(candidateValue)) return true
        return false
    }
}

/**
 * Thread-safe, crash-resilient, auto-healing on-device procedural hint store.
 *
 * Guarantees:
 * - Stored strictly under `context.noBackupFilesDir/memory/procedural_memory.json`
 *   (never migrated stale across devices by Auto Backup).
 * - All in-memory reads/writes guarded by [lock]; immutable snapshot taken BEFORE background
 *   atomic `.tmp` + `fd.sync()` + rename serialization.
 * - Corrupt JSON self-recovers cleanly (deletes file, logs `PROC_MEM_RECOVERED`, continues empty).
 * - Resource caps: max [MAX_ENTRIES] (500) LRU entries and max [MAX_DISK_BYTES] (256 KB).
 * - Positive-only writes: records ONLY when `verifiedSuccess == true`.
 * - Auto-healing invalidation on version mismatch (when BOTH saved and current version > 0L),
 *   `failCount >= 2`, or idle age `> 45 days`.
 */
class ProceduralMemoryStore(
    private val storageFile: File?,
    private val packageVersionProvider: (String) -> Long = { UNKNOWN_VERSION_CODE },
    private val clockMs: () -> Long = { System.currentTimeMillis() },
    private val writeAsync: Boolean = true
) {
    private val lock = Any()
    private val ioExecutor = Executors.newSingleThreadExecutor { runnable ->
        Thread(runnable, "JovinProcMemIO").apply {
            isDaemon = true
            priority = Thread.MIN_PRIORITY
        }
    }
    private val hints = object : LinkedHashMap<String, ProceduralHint>(32, 0.75f, true) {
        override fun removeEldestEntry(eldest: MutableMap.MutableEntry<String, ProceduralHint>?): Boolean {
            return size > MAX_ENTRIES
        }
    }

    @Volatile
    private var loadedFromDisk = false

    private fun ensureLoadedLocked() {
        if (loadedFromDisk) return
        loadedFromDisk = true
        loadFromDiskLocked()
    }

    /**
     * Positive-only write API. Saves or increments a semantic UI hint ONLY when
     * `verifiedSuccess == true` and all privacy firewall checks pass.
     */
    fun recordVerifiedHint(
        packageName: String,
        intentCategory: String,
        screenContextSignature: String,
        targetSemanticHint: String,
        actionType: String,
        verifiedSuccess: Boolean,
        isFlagSecure: Boolean = false,
        isPasswordNode: Boolean = false,
        screenContextText: String = "",
        packageVersionCode: Long? = null,
        nowMs: Long = clockMs()
    ): ProceduralHint? {
        if (!verifiedSuccess) return null
        val pkg = packageName.trim().lowercase(Locale.ROOT)
        val intent = intentCategory.trim().lowercase(Locale.ROOT).take(64)
        val sig = screenContextSignature.trim().take(64)
        val semantic = targetSemanticHint.trim().take(120)
        val action = actionType.trim().lowercase(Locale.ROOT).take(32)
        if (pkg.isEmpty() || intent.isEmpty() || semantic.isEmpty() || action.isEmpty()) return null
        if (looksLikeRawCoordinate(semantic)) return null

        if (ProceduralMemoryPrivacyFirewall.isBlockedForRecording(
                packageName = pkg,
                isFlagSecure = isFlagSecure,
                isPasswordNode = isPasswordNode,
                screenContextText = screenContextText,
                candidateValue = semantic
            )
        ) {
            return null
        }

        val resolvedVersion = packageVersionCode ?: runCatching { packageVersionProvider(pkg) }.getOrDefault(UNKNOWN_VERSION_CODE)
        val key = buildKey(pkg, intent, sig, semantic, action)
        val saved: ProceduralHint
        val snapshot: List<ProceduralHint>
        synchronized(lock) {
            ensureLoadedLocked()
            val existing = hints[key]
            saved = if (existing != null) {
                existing.copy(
                    packageVersionCode = if (resolvedVersion > 0L) resolvedVersion else existing.packageVersionCode,
                    successCount = existing.successCount + 1,
                    failCount = 0,
                    lastUsedAtMs = nowMs
                )
            } else {
                ProceduralHint(
                    id = UUID.randomUUID().toString(),
                    packageName = pkg,
                    packageVersionCode = resolvedVersion,
                    intentCategory = intent,
                    screenContextSignature = sig,
                    targetSemanticHint = semantic,
                    actionType = action,
                    successCount = 1,
                    failCount = 0,
                    lastUsedAtMs = nowMs
                )
            }
            hints[key] = saved
            purgeExpiredLocked(nowMs, invalidateVersions = false)
            snapshot = hints.values.toList()
        }

        persistSnapshot(snapshot)
        JovinFlightRecorder.record(
            domain = FlightDomain.AGENT_BRAIN,
            severity = FlightSeverity.INFO,
            event = "PROC_MEM_SAVED",
            message = "Saved verified hint pkg=$pkg intent=$intent action=$action",
            meta = mapOf("pkg" to pkg.take(40), "success_count" to saved.successCount.toString())
        )
        return saved
    }

    /**
     * Looks up valid procedural hints for the LIVE foreground package ONLY.
     * Enforces foreground package drift guard, version mismatch invalidation (only when both
     * versions are > 0L), failCount decay (>= 2), and 45-day idle expiration.
     */
    fun lookupHintsForForeground(
        liveForegroundPackage: String,
        intentCategory: String = "",
        screenContextSignature: String = "",
        nowMs: Long = clockMs()
    ): List<ProceduralHint> {
        val fgPkg = liveForegroundPackage.trim().lowercase(Locale.ROOT)
        if (fgPkg.isEmpty()) return emptyList()
        val intentFilter = intentCategory.trim().lowercase(Locale.ROOT)
        val sigFilter = screenContextSignature.trim()

        val matches = mutableListOf<ProceduralHint>()
        val invalidated = mutableListOf<String>()
        var dirty = false
        var snapshot: List<ProceduralHint>? = null
        val currentVersion = runCatching { packageVersionProvider(fgPkg) }.getOrDefault(UNKNOWN_VERSION_CODE)

        synchronized(lock) {
            ensureLoadedLocked()
            val iter = hints.entries.iterator()
            while (iter.hasNext()) {
                val entry = iter.next()
                val hint = entry.value
                val ageMs = nowMs - hint.lastUsedAtMs
                val expired = hint.failCount >= MAX_FAIL_COUNT || ageMs > MAX_IDLE_AGE_MS
                val versionMismatch = hint.packageName == fgPkg &&
                    hint.packageVersionCode > 0L &&
                    currentVersion > 0L &&
                    hint.packageVersionCode != currentVersion

                if (expired || versionMismatch) {
                    iter.remove()
                    dirty = true
                    invalidated.add(
                        when {
                            versionMismatch -> "version_bump:${hint.packageName}:${hint.packageVersionCode}->$currentVersion"
                            hint.failCount >= MAX_FAIL_COUNT -> "fail_count:${hint.packageName}"
                            else -> "idle_decay:${hint.packageName}"
                        }
                    )
                    continue
                }
                if (hint.packageName != fgPkg) continue
                if (intentFilter.isNotEmpty() && hint.intentCategory != intentFilter) continue
                if (sigFilter.isNotEmpty() && hint.screenContextSignature.isNotEmpty() && hint.screenContextSignature != sigFilter) continue
                matches.add(hint)
            }
            if (dirty) {
                snapshot = hints.values.toList()
            }
        }

        if (invalidated.isNotEmpty()) {
            JovinFlightRecorder.record(
                domain = FlightDomain.AGENT_BRAIN,
                severity = FlightSeverity.INFO,
                event = "PROC_MEM_INVALIDATED",
                message = "Purged ${invalidated.size} stale procedural hint(s)",
                meta = mapOf("reason" to invalidated.first().take(64), "count" to invalidated.size.toString())
            )
        }
        snapshot?.let { persistSnapshot(it) }

        val ranked = matches.sortedWith(
            compareByDescending<ProceduralHint> { it.successCount }
                .thenByDescending { it.lastUsedAtMs }
        )
        if (ranked.isNotEmpty()) {
            JovinFlightRecorder.record(
                domain = FlightDomain.AGENT_BRAIN,
                severity = FlightSeverity.DEBUG,
                event = "PROC_MEM_HIT",
                message = "Matched ${ranked.size} hint(s) for $fgPkg",
                meta = mapOf("pkg" to fgPkg.take(40), "hits" to ranked.size.toString())
            )
        }
        return ranked
    }

    /** Records a hint miss when the hinted semantic node is absent on the live screen. Auto-purges at failCount >= 2. */
    fun recordHintMiss(hintId: String, nowMs: Long = clockMs()): Boolean {
        if (hintId.isBlank()) return false
        var purged = false
        var changed = false
        var snapshot: List<ProceduralHint>? = null
        synchronized(lock) {
            ensureLoadedLocked()
            val entry = hints.entries.firstOrNull { it.value.id == hintId } ?: return false
            val cur = entry.value
            val nextFail = cur.failCount + 1
            changed = true
            if (nextFail >= MAX_FAIL_COUNT) {
                hints.remove(entry.key)
                purged = true
            } else {
                hints[entry.key] = cur.copy(failCount = nextFail, lastUsedAtMs = nowMs)
            }
            snapshot = hints.values.toList()
        }
        if (changed) {
            snapshot?.let { persistSnapshot(it) }
            if (purged) {
                JovinFlightRecorder.record(
                    domain = FlightDomain.AGENT_BRAIN,
                    severity = FlightSeverity.INFO,
                    event = "PROC_MEM_INVALIDATED",
                    message = "Purged procedural hint after reaching failCount=$MAX_FAIL_COUNT",
                    meta = mapOf("hint_id" to hintId.take(12))
                )
            }
        }
        return purged
    }

    /** Returns count of currently valid in-memory hints (lazy-loading from disk once if needed). */
    fun count(): Int = synchronized(lock) {
        ensureLoadedLocked()
        hints.size
    }

    /** Snapshot copy for diagnostics or inspection. */
    fun snapshotAll(): List<ProceduralHint> = synchronized(lock) {
        ensureLoadedLocked()
        hints.values.toList()
    }

    /** Evicts warm RAM cache on Android `TRIM_MEMORY_BACKGROUND` while preserving disk file. */
    fun evictWarmCache() {
        synchronized(lock) {
            hints.clear()
            loadedFromDisk = false
        }
    }

    /** Deletes all learned hints from both RAM and disk (user Privacy/Settings action). */
    fun clearAll(): Int {
        val removed: Int
        synchronized(lock) {
            ensureLoadedLocked()
            removed = hints.size
            hints.clear()
            loadedFromDisk = true
        }
        val task = Runnable {
            runCatching {
                storageFile?.let { f ->
                    if (f.exists()) f.delete()
                    val tmp = File(f.parentFile, "${f.name}.tmp")
                    if (tmp.exists()) tmp.delete()
                }
            }
        }
        if (writeAsync) {
            runCatching { ioExecutor.execute(task) }
        } else {
            task.run()
        }
        JovinFlightRecorder.record(
            domain = FlightDomain.AGENT_BRAIN,
            severity = FlightSeverity.INFO,
            event = "PROC_MEM_INVALIDATED",
            message = "User cleared all learned procedural hints ($removed removed)",
            meta = mapOf("reason" to "user_clear", "count" to removed.toString())
        )
        return removed
    }

    /** Flushes pending background disk writes synchronously (used by tests / trim shutdown). */
    fun flushSync() {
        runCatching { ioExecutor.submit {}.get() }
    }

    private fun purgeExpiredLocked(nowMs: Long, invalidateVersions: Boolean) {
        val iter = hints.entries.iterator()
        while (iter.hasNext()) {
            val h = iter.next().value
            val tooOld = (nowMs - h.lastUsedAtMs) > MAX_IDLE_AGE_MS
            val failedOut = h.failCount >= MAX_FAIL_COUNT
            val versionMismatch = if (invalidateVersions) {
                val curVer = runCatching { packageVersionProvider(h.packageName) }.getOrDefault(UNKNOWN_VERSION_CODE)
                h.packageVersionCode > 0L && curVer > 0L && h.packageVersionCode != curVer
            } else {
                false
            }
            if (tooOld || failedOut || versionMismatch) {
                iter.remove()
            }
        }
    }

    private fun loadFromDiskLocked() {
        val file = storageFile ?: return
        if (!file.exists() || !file.isFile) return
        try {
            if (file.length() > MAX_DISK_BYTES * 2L) {
                throw IllegalStateException("Oversized procedural memory file (${file.length()} bytes)")
            }
            val rawText = file.readText(StandardCharsets.UTF_8)
            if (rawText.isBlank()) {
                throw IllegalStateException("Empty/truncated procedural memory file")
            }
            val arr = JSONArray(rawText)
            val now = clockMs()
            for (i in 0 until arr.length()) {
                val obj = arr.optJSONObject(i) ?: continue
                val id = obj.optString("id", "").trim()
                val pkg = obj.optString("packageName", "").trim().lowercase(Locale.ROOT)
                val intent = obj.optString("intentCategory", "").trim().lowercase(Locale.ROOT)
                val sig = obj.optString("screenContextSignature", "").trim()
                val target = obj.optString("targetSemanticHint", "").trim()
                val action = obj.optString("actionType", "").trim().lowercase(Locale.ROOT)
                val ver = obj.optLong("packageVersionCode", UNKNOWN_VERSION_CODE)
                val succ = obj.optInt("successCount", 0)
                val fail = obj.optInt("failCount", 0)
                val lastUsed = obj.optLong("lastUsedAtMs", 0L)
                if (id.isEmpty() || pkg.isEmpty() || target.isEmpty() || succ <= 0) continue
                if (fail >= MAX_FAIL_COUNT || (lastUsed > 0L && (now - lastUsed) > MAX_IDLE_AGE_MS)) continue
                if (ProceduralMemoryPrivacyFirewall.isBlockedForRecording(pkg, candidateValue = target)) continue
                val key = buildKey(pkg, intent, sig, target, action)
                hints[key] = ProceduralHint(
                    id = id,
                    packageName = pkg,
                    packageVersionCode = ver,
                    intentCategory = intent,
                    screenContextSignature = sig,
                    targetSemanticHint = target,
                    actionType = action,
                    successCount = succ,
                    failCount = fail,
                    lastUsedAtMs = lastUsed
                )
            }
        } catch (err: Throwable) {
            hints.clear()
            runCatching { file.delete() }
            JovinFlightRecorder.record(
                domain = FlightDomain.AGENT_BRAIN,
                severity = FlightSeverity.WARN,
                event = "PROC_MEM_RECOVERED",
                message = "Recovered from corrupt procedural_memory.json (${err.javaClass.simpleName})",
                meta = mapOf("file" to file.name)
            )
        }
    }

    private fun persistSnapshot(snapshot: List<ProceduralHint>) {
        val file = storageFile ?: return
        val writeTask = Runnable {
            writeAtomically(file, snapshot)
        }
        if (writeAsync) {
            runCatching { ioExecutor.execute(writeTask) }
        } else {
            writeTask.run()
        }
    }

    private fun writeAtomically(file: File, snapshot: List<ProceduralHint>) {
        runCatching {
            val parent = file.parentFile
            if (parent != null && !parent.exists()) {
                parent.mkdirs()
            }
            val capped = trimToLimits(snapshot)
            val bytes = encodeJson(capped).toByteArray(StandardCharsets.UTF_8)
            val tmpFile = File(parent ?: file.parentFile, "${file.name}.tmp")
            FileOutputStream(tmpFile, false).use { fos ->
                fos.write(bytes)
                fos.flush()
                runCatching { fos.fd.sync() }
            }
            val moved = runCatching {
                if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
                    Files.move(
                        tmpFile.toPath(),
                        file.toPath(),
                        StandardCopyOption.REPLACE_EXISTING,
                        StandardCopyOption.ATOMIC_MOVE
                    )
                    true
                } else {
                    if (file.exists()) file.delete()
                    tmpFile.renameTo(file)
                }
            }.getOrElse {
                runCatching {
                    if (file.exists()) file.delete()
                    tmpFile.renameTo(file)
                }.getOrDefault(false)
            }
            if (!moved && tmpFile.exists()) {
                runCatching {
                    tmpFile.copyTo(file, overwrite = true)
                    tmpFile.delete()
                }
            }
        }
    }

    private fun trimToLimits(snapshot: List<ProceduralHint>): List<ProceduralHint> {
        val sortedByRecency = snapshot.sortedBy { it.lastUsedAtMs }.toMutableList()
        while (sortedByRecency.size > MAX_ENTRIES) {
            sortedByRecency.removeAt(0)
        }
        while (sortedByRecency.isNotEmpty()) {
            val encodedBytes = encodeJson(sortedByRecency).toByteArray(StandardCharsets.UTF_8).size
            if (encodedBytes <= MAX_DISK_BYTES) break
            sortedByRecency.removeAt(0)
        }
        return sortedByRecency
    }

    private fun encodeJson(items: List<ProceduralHint>): String {
        val arr = JSONArray()
        for (h in items) {
            arr.put(
                JSONObject()
                    .put("id", h.id)
                    .put("packageName", h.packageName)
                    .put("packageVersionCode", h.packageVersionCode)
                    .put("intentCategory", h.intentCategory)
                    .put("screenContextSignature", h.screenContextSignature)
                    .put("targetSemanticHint", h.targetSemanticHint)
                    .put("actionType", h.actionType)
                    .put("successCount", h.successCount)
                    .put("failCount", h.failCount)
                    .put("lastUsedAtMs", h.lastUsedAtMs)
            )
        }
        return arr.toString()
    }

    private fun buildKey(pkg: String, intent: String, sig: String, semantic: String, action: String): String =
        "$pkg|$intent|$sig|$semantic|$action"

    private fun looksLikeRawCoordinate(semantic: String): Boolean =
        RAW_COORDINATE_REGEX.matches(semantic.trim())

    companion object {
        const val MEMORY_DIR_NAME = "memory"
        const val FILE_NAME = "procedural_memory.json"
        const val MAX_ENTRIES = 500
        const val MAX_DISK_BYTES = 256 * 1024
        const val MAX_FAIL_COUNT = 2
        const val MAX_IDLE_AGE_DAYS = 45L
        const val MAX_IDLE_AGE_MS = MAX_IDLE_AGE_DAYS * 24L * 60L * 60L * 1000L
        const val UNKNOWN_VERSION_CODE = -1L

        private val RAW_COORDINATE_REGEX = Regex("^@?\\(?\\d{1,5}\\s*,\\s*\\d{1,5}\\)?$")

        @Volatile
        private var instance: ProceduralMemoryStore? = null

        @JvmStatic
        fun resolveDefaultFile(context: Context): File {
            val baseDir = runCatching { context.noBackupFilesDir }.getOrNull() ?: context.filesDir
            return File(File(baseDir, MEMORY_DIR_NAME), FILE_NAME)
        }

        /**
         * API 33+ and package-visibility safe version code query.
         * Returns [UNKNOWN_VERSION_CODE] (`-1L`) on NameNotFoundException or restriction
         * so valid learned hints are NEVER falsely wiped.
         */
        @JvmStatic
        fun queryPackageVersionCode(context: Context, packageName: String): Long {
            val clean = packageName.trim()
            if (clean.isEmpty()) return UNKNOWN_VERSION_CODE
            return runCatching {
                val pm = context.packageManager
                val pkgInfo = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
                    pm.getPackageInfo(clean, PackageManager.PackageInfoFlags.of(0))
                } else {
                    @Suppress("DEPRECATION")
                    pm.getPackageInfo(clean, 0)
                }
                if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.P) {
                    pkgInfo.longVersionCode
                } else {
                    @Suppress("DEPRECATION")
                    pkgInfo.versionCode.toLong()
                }
            }.getOrDefault(UNKNOWN_VERSION_CODE)
        }

        @JvmStatic
        fun getInstance(context: Context): ProceduralMemoryStore {
            val appCtx = context.applicationContext ?: context
            return instance ?: synchronized(this) {
                instance ?: ProceduralMemoryStore(
                    storageFile = resolveDefaultFile(appCtx),
                    packageVersionProvider = { pkg -> queryPackageVersionCode(appCtx, pkg) }
                ).also { instance = it }
            }
        }

        @JvmStatic
        fun evictGlobalWarmCache() {
            instance?.evictWarmCache()
        }

        @JvmStatic
        fun currentGlobalCount(): Int = instance?.count() ?: 0

        @JvmStatic
        fun resetForTesting() {
            instance = null
        }
    }
}
