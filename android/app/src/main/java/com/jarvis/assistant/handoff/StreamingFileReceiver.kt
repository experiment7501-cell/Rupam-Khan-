package com.jarvis.assistant.handoff

import android.content.ContentValues
import android.content.Context
import android.os.Build
import android.os.Environment
import android.provider.MediaStore
import android.util.Base64
import com.jarvis.assistant.hyperawareness.JarvisPipelineDiagnostics
import java.io.File
import java.io.FileInputStream
import java.io.FileOutputStream
import java.security.MessageDigest
import java.util.Locale
import java.util.concurrent.ConcurrentHashMap

/**
 * Security-hardened streaming OOM-safe file receiver for PC -> Phone handoff transfers.
 *
 * Guarantees:
 * - Strict executable blocklist (`.exe/.msi/.bat/.cmd/.ps1/.vbs/.js/.apk/.dex/.sh/.dll/.scr/.com`)
 * - Strict safe extension allowlist matching PC `handoff_engine.py`
 * - Max `2` concurrent transfers
 * - Max `256KB` raw chunk (`<= 350KB` Base64 text)
 * - Actual cumulative written bytes cap `<= 25MB` (never trusts declared `total_bytes` alone!)
 * - Anti-`../` filename sanitization + incremental SHA-256 verification
 * - Closes FD + deletes temp file + emits `INVALID_CHUNK` ACK on bad Base64, out-of-order chunk,
 *   size overflow, or SHA-256 mismatch
 * - Orphan cleanup on disconnect or `> 60s` inactivity
 * - Saves app-private AND exports to public `Downloads` via API 29+ `MediaStore.Downloads`
 *   (zero broad storage permissions required!).
 */
class StreamingFileReceiver(
    private val context: Context,
    private val baseDirOverride: File? = null,
    private val ackEmitter: (handoffId: String, transferId: String, status: String, reason: String) -> Unit = { _, _, _, _ -> },
    private val exportPublicDownloads: Boolean = true,
    private val clockMs: () -> Long = { System.currentTimeMillis() }
) {
    companion object {
        const val MAX_CONCURRENT_TRANSFERS = 2
        const val MAX_RAW_CHUNK_BYTES = 256 * 1024
        const val MAX_BASE64_CHUNK_CHARS = 350 * 1024
        const val MAX_TOTAL_BYTES = 25L * 1024L * 1024L
        const val ORPHAN_TIMEOUT_MS = 60_000L

        val BLOCKED_EXTENSIONS: Set<String> = setOf(
            "exe", "msi", "bat", "cmd", "ps1", "vbs", "js", "apk", "dex", "sh", "dll", "scr", "com"
        )

        val ALLOWED_EXTENSIONS: Set<String> = setOf(
            "pdf", "pptx", "xlsx", "docx", "txt", "md", "csv", "json", "py", "kt",
            "png", "jpg", "jpeg", "webp", "mp3", "mp4", "zip"
        )

        fun sanitizeFilename(raw: String): String {
            val base = raw.replace('\\', '/').substringAfterLast('/').trim()
            val cleaned = base.replace(Regex("[^A-Za-z0-9._\\- ]+"), "_")
                .replace("..", "_")
                .trim(' ', '.')
            return cleaned.ifBlank { "handoff_file.bin" }.take(120)
        }

        fun extensionOf(filename: String): String =
            filename.substringAfterLast('.', "").lowercase(Locale.ROOT)
    }

    private class ActiveTransfer(
        val header: HandoffFileHeader,
        val tempFile: File,
        val output: FileOutputStream,
        val digest: MessageDigest,
        var nextChunkIndex: Int = 0,
        var writtenBytes: Long = 0L,
        var lastActivityMs: Long = 0L
    )

    private val lock = Any()
    private val active = ConcurrentHashMap<String, ActiveTransfer>()

    private fun downloadDir(): File {
        val dir = baseDirOverride ?: File(context.applicationContext.filesDir, "handoff_downloads")
        if (!dir.exists()) dir.mkdirs()
        return dir
    }

    fun activeTransferCount(): Int = active.size

    fun beginTransfer(header: HandoffFileHeader): Pair<Boolean, String> {
        pruneOrphans()
        val safeName = sanitizeFilename(header.filename)
        val ext = extensionOf(safeName)
        if (ext in BLOCKED_EXTENSIONS) {
            ackEmitter(header.handoffId, header.transferId, "error", "BLOCKED_EXTENSION")
            return false to "BLOCKED_EXTENSION"
        }
        if (ext !in ALLOWED_EXTENSIONS) {
            ackEmitter(header.handoffId, header.transferId, "error", "UNSUPPORTED_EXTENSION")
            return false to "UNSUPPORTED_EXTENSION"
        }
        if (header.totalBytes <= 0L || header.totalBytes > MAX_TOTAL_BYTES) {
            ackEmitter(header.handoffId, header.transferId, "error", "FILE_TOO_LARGE")
            return false to "FILE_TOO_LARGE"
        }
        if (header.totalChunks <= 0) {
            ackEmitter(header.handoffId, header.transferId, "error", "INVALID_CHUNK")
            return false to "INVALID_CHUNK"
        }

        synchronized(lock) {
            if (active.containsKey(header.transferId)) {
                return true to "DUPLICATE_HEADER"
            }
            if (active.size >= MAX_CONCURRENT_TRANSFERS) {
                ackEmitter(header.handoffId, header.transferId, "error", "TOO_MANY_TRANSFERS")
                return false to "TOO_MANY_TRANSFERS"
            }
            val safeTransferId = header.transferId.replace(Regex("[^A-Za-z0-9_-]"), "_")
            val tmpFile = File(downloadDir(), ".part_${safeTransferId}_${safeName}.tmp")
            return try {
                val fos = FileOutputStream(tmpFile, false)
                val now = clockMs()
                active[header.transferId] = ActiveTransfer(
                    header = header.copy(filename = safeName),
                    tempFile = tmpFile,
                    output = fos,
                    digest = MessageDigest.getInstance("SHA-256"),
                    nextChunkIndex = 0,
                    writtenBytes = 0L,
                    lastActivityMs = now
                )
                true to "ACCEPTED"
            } catch (e: Exception) {
                runCatching { tmpFile.delete() }
                JarvisPipelineDiagnostics.recordError("StreamingFileReceiver", "Failed opening temp file", e)
                ackEmitter(header.handoffId, header.transferId, "error", "TEMP_FILE_OPEN_FAILED")
                false to "TEMP_FILE_OPEN_FAILED"
            }
        }
    }

    /**
     * Appends one sequential Base64 chunk. Returns the completed [ReceivedHandoffFile] on the
     * final verified chunk, or null while still receiving / after rejecting an invalid chunk.
     */
    fun acceptChunk(
        handoffId: String,
        transferId: String,
        chunkIndex: Int,
        totalChunks: Int,
        dataB64: String
    ): ReceivedHandoffFile? {
        pruneOrphans()
        val state = active[transferId] ?: run {
            ackEmitter(handoffId, transferId, "error", "UNKNOWN_TRANSFER")
            return null
        }

        if (dataB64.length > MAX_BASE64_CHUNK_CHARS) {
            abortTransfer(transferId, "INVALID_CHUNK")
            return null
        }
        val decoded: ByteArray = try {
            decodeBase64Strict(dataB64)
        } catch (_: Exception) {
            abortTransfer(transferId, "INVALID_CHUNK")
            return null
        }
        if (decoded.size > MAX_RAW_CHUNK_BYTES) {
            abortTransfer(transferId, "INVALID_CHUNK")
            return null
        }

        synchronized(lock) {
            val cur = active[transferId] ?: return null
            if (chunkIndex != cur.nextChunkIndex || totalChunks != cur.header.totalChunks) {
                abortTransferLocked(transferId, cur, "INVALID_CHUNK")
                return null
            }
            val nextWritten = cur.writtenBytes + decoded.size.toLong()
            if (nextWritten > MAX_TOTAL_BYTES) {
                abortTransferLocked(transferId, cur, "FILE_TOO_LARGE")
                return null
            }
            try {
                cur.output.write(decoded)
                cur.digest.update(decoded)
                cur.writtenBytes = nextWritten
                cur.nextChunkIndex += 1
                cur.lastActivityMs = clockMs()
            } catch (e: Exception) {
                JarvisPipelineDiagnostics.recordError("StreamingFileReceiver", "Chunk write failed", e)
                abortTransferLocked(transferId, cur, "WRITE_ERROR")
                return null
            }

            if (cur.nextChunkIndex < cur.header.totalChunks) {
                return null
            }

            // Final chunk — close FD, verify exact SHA-256, promote atomically!
            active.remove(transferId)
            runCatching { cur.output.flush() }
            runCatching { cur.output.close() }

            val computedSha = cur.digest.digest().joinToString("") { "%02x".format(it) }
            val expectedSha = cur.header.expectedSha256.trim().lowercase(Locale.ROOT)
            if (expectedSha.isNotEmpty() && computedSha != expectedSha) {
                runCatching { cur.tempFile.delete() }
                ackEmitter(cur.header.handoffId, transferId, "error", "SHA256_MISMATCH")
                return null
            }

            val destFile = resolveUniqueDestination(cur.header.filename)
            val moved = cur.tempFile.renameTo(destFile) || run {
                val copied = runCatching {
                    cur.tempFile.copyTo(destFile, overwrite = true)
                    cur.tempFile.delete()
                }.isSuccess
                copied
            }
            if (!moved || !destFile.exists()) {
                runCatching { cur.tempFile.delete() }
                ackEmitter(cur.header.handoffId, transferId, "error", "FINALIZE_FAILED")
                return null
            }

            val publicUri = if (exportPublicDownloads) {
                exportToPublicDownloads(destFile, cur.header.filename, cur.header.mimeType)
            } else null

            JarvisPipelineDiagnostics.updateLastTurn {
                it.copy(handoffFilesSha256Verified = it.handoffFilesSha256Verified + 1L)
            }
            ackEmitter(cur.header.handoffId, transferId, "ok", "")

            return ReceivedHandoffFile(
                handoffId = cur.header.handoffId,
                transferId = transferId,
                filename = destFile.name,
                mimeType = cur.header.mimeType,
                totalBytes = cur.writtenBytes,
                sha256 = computedSha,
                appPrivatePath = destFile.absolutePath,
                publicDownloadsUri = publicUri
            )
        }
    }

    private fun resolveUniqueDestination(safeName: String): File {
        val dir = downloadDir()
        var candidate = File(dir, safeName)
        if (!candidate.exists()) return candidate
        val stem = safeName.substringBeforeLast('.', safeName)
        val ext = extensionOf(safeName)
        for (i in 1..99) {
            val numbered = if (ext.isNotEmpty()) "${stem}_$i.$ext" else "${stem}_$i"
            candidate = File(dir, numbered)
            if (!candidate.exists()) return candidate
        }
        return File(dir, "${System.currentTimeMillis()}_$safeName")
    }

    private fun exportToPublicDownloads(source: File, filename: String, mimeType: String): String? {
        if (Build.VERSION.SDK_INT < Build.VERSION_CODES.Q) return null
        return runCatching {
            val resolver = context.applicationContext.contentResolver
            val values = ContentValues().apply {
                put(MediaStore.Downloads.DISPLAY_NAME, filename)
                put(MediaStore.Downloads.MIME_TYPE, mimeType.ifBlank { "application/octet-stream" })
                put(MediaStore.Downloads.RELATIVE_PATH, Environment.DIRECTORY_DOWNLOADS + "/JARVIS")
                put(MediaStore.Downloads.IS_PENDING, 1)
            }
            val uri = resolver.insert(MediaStore.Downloads.EXTERNAL_CONTENT_URI, values) ?: return null
            try {
                resolver.openOutputStream(uri)?.use { out ->
                    FileInputStream(source).use { input ->
                        input.copyTo(out, bufferSize = 32 * 1024)
                    }
                } ?: run {
                    resolver.delete(uri, null, null)
                    return null
                }
                val finish = ContentValues().apply { put(MediaStore.Downloads.IS_PENDING, 0) }
                resolver.update(uri, finish, null, null)
                uri.toString()
            } catch (e: Exception) {
                runCatching { resolver.delete(uri, null, null) }
                throw e
            }
        }.onFailure { err ->
            JarvisPipelineDiagnostics.recordError("StreamingFileReceiver", "MediaStore Downloads export skipped", err)
        }.getOrNull()
    }

    private fun abortTransfer(transferId: String, reason: String) {
        synchronized(lock) {
            val cur = active[transferId] ?: return
            abortTransferLocked(transferId, cur, reason)
        }
    }

    private fun abortTransferLocked(transferId: String, cur: ActiveTransfer, reason: String) {
        active.remove(transferId)
        runCatching { cur.output.close() }
        runCatching { cur.tempFile.delete() }
        ackEmitter(cur.header.handoffId, transferId, "error", reason)
    }

    fun pruneOrphans(nowMs: Long = clockMs()): Int {
        var cleaned = 0
        synchronized(lock) {
            val expired = active.entries.filter { (nowMs - it.value.lastActivityMs) > ORPHAN_TIMEOUT_MS }.map { it.key }
            for (tid in expired) {
                val cur = active[tid] ?: continue
                abortTransferLocked(tid, cur, "TRANSFER_TIMEOUT")
                cleaned++
            }
        }
        return cleaned
    }

    fun cancelAllOnDisconnect(): Int {
        var cleaned = 0
        synchronized(lock) {
            val keys = active.keys.toList()
            for (tid in keys) {
                val cur = active[tid] ?: continue
                abortTransferLocked(tid, cur, "TUNNEL_DISCONNECTED")
                cleaned++
            }
        }
        return cleaned
    }

    private fun decodeBase64Strict(input: String): ByteArray {
        val compact = input.replace("\n", "").replace("\r", "")
        if (compact.isEmpty()) return ByteArray(0)
        // Strict Base64 character validation before decoding (catches JVM vs Android Base64 leniency)
        if (!Regex("^[A-Za-z0-9+/]*={0,2}$").matches(compact) || compact.length % 4 != 0) {
            throw IllegalArgumentException("Malformed Base64")
        }
        return runCatching {
            Base64.decode(compact, Base64.DEFAULT)
        }.getOrElse {
            java.util.Base64.getDecoder().decode(compact)
        }
    }
}
