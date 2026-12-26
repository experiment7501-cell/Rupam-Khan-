package com.jarvis.assistant.automation

import android.content.ContentValues
import android.content.Context
import android.database.sqlite.SQLiteDatabase
import android.database.sqlite.SQLiteOpenHelper
import androidx.annotation.Keep
import com.jarvis.assistant.data.runSafeWriteTransaction
import org.json.JSONArray
import org.json.JSONObject
import java.util.Locale

@Keep
data class ProceduralMemoryRecord(
    val id: Long = 0L,
    val packageName: String,
    val goalKey: String,
    val stepsJson: String,
    val tierUsed: String = "TIER_1_A11Y",
    val successCount: Int = 0,
    val failureCount: Int = 0,
    val lastVerifiedAtMs: Long = 0L
) {
    fun isHealthy(): Boolean = successCount > 0 && failureCount < MAX_FAILURES_BEFORE_DECAY

    fun decodeSteps(): List<PlannedAgentAction> {
        val out = mutableListOf<PlannedAgentAction>()
        runCatching {
            val arr = JSONArray(stepsJson)
            for (i in 0 until arr.length()) {
                val obj = arr.optJSONObject(i) ?: continue
                val act = obj.optString("action", "").trim()
                if (act.isEmpty()) continue
                out.add(
                    PlannedAgentAction(
                        action = act,
                        targetId = obj.optInt("targetId", 0),
                        targetText = obj.optString("targetText", ""),
                        direction = obj.optString("direction", "down"),
                        xPct = obj.optDouble("xPct", 50.0).toFloat(),
                        yPct = obj.optDouble("yPct", 50.0).toFloat(),
                        text = "", // Never restore secrets/typed text payloads
                        zoomIn = obj.optBoolean("zoomIn", true),
                        rationale = obj.optString("rationale", "")
                    )
                )
            }
        }
        return out
    }

    companion object {
        const val MAX_FAILURES_BEFORE_DECAY = 3
    }
}

interface ProceduralMemoryStore {
    fun saveVerified(packageName: String, goal: String, steps: List<PlannedAgentAction>, tierUsed: String = "TIER_1_A11Y", nowMs: Long = System.currentTimeMillis()): Boolean
    fun lookup(packageName: String, goal: String, preconditionPackageMatches: String? = null): ProceduralMemoryRecord?
    fun recordOutcome(packageName: String, goal: String, success: Boolean, nowMs: Long = System.currentTimeMillis())
    fun invalidate(packageName: String, goal: String): Boolean
}

object ProceduralMemorySanitizer {
    private val SECRET_REGEX = Regex(
        "\\b(?:password|passwd|pin|mpin|otp|cvv|secret|token|api[_-]?key|bearer|passcode)\\b",
        RegexOption.IGNORE_CASE
    )
    private val LONG_DIGIT_REGEX = Regex("\\b\\d{4,}\\b")

    fun normalizeGoalKey(goal: String): String =
        goal.trim()
            .lowercase(Locale.ROOT)
            .replace(Regex("[\"'][^\"']*[\"']"), "<arg>")
            .replace(LONG_DIGIT_REGEX, "<num>")
            .replace(Regex("\\s+"), " ")
            .take(120)

    fun containsSecret(text: String): Boolean =
        SECRET_REGEX.containsMatchIn(text) || LONG_DIGIT_REGEX.containsMatchIn(text)

    fun encodeScrubbedSteps(steps: List<PlannedAgentAction>): String {
        val arr = JSONArray()
        for (st in steps) {
            val safeTarget = if (containsSecret(st.targetText)) "" else st.targetText.take(64)
            arr.put(
                JSONObject()
                    .put("action", st.action)
                    .put("targetId", st.targetId)
                    .put("targetText", safeTarget)
                    .put("direction", st.direction)
                    .put("xPct", st.xPct.toDouble())
                    .put("yPct", st.yPct.toDouble())
                    .put("text", "") // NEVER persist typed payloads or secrets
                    .put("zoomIn", st.zoomIn)
                    .put("rationale", st.rationale.take(64))
            )
        }
        return arr.toString()
    }
}

/**
 * Pure-Kotlin in-memory implementation for deterministic JVM tests.
 */
class InMemoryProceduralMemoryStore : ProceduralMemoryStore {
    private val lock = Any()
    private val rows = LinkedHashMap<String, ProceduralMemoryRecord>()

    private fun key(pkg: String, goal: String): String =
        "${pkg.trim().lowercase(Locale.ROOT)}::${ProceduralMemorySanitizer.normalizeGoalKey(goal)}"

    override fun saveVerified(
        packageName: String,
        goal: String,
        steps: List<PlannedAgentAction>,
        tierUsed: String,
        nowMs: Long
    ): Boolean {
        val cleanPkg = packageName.trim().lowercase(Locale.ROOT)
        val goalKey = ProceduralMemorySanitizer.normalizeGoalKey(goal)
        if (cleanPkg.isEmpty() || goalKey.isEmpty() || steps.isEmpty()) return false
        if (ProceduralMemorySanitizer.containsSecret(goal)) return false
        val encoded = ProceduralMemorySanitizer.encodeScrubbedSteps(steps)
        synchronized(lock) {
            val k = "$cleanPkg::$goalKey"
            val prev = rows[k]
            rows[k] = ProceduralMemoryRecord(
                id = prev?.id ?: (rows.size + 1L),
                packageName = cleanPkg,
                goalKey = goalKey,
                stepsJson = encoded,
                tierUsed = tierUsed,
                successCount = (prev?.successCount ?: 0) + 1,
                failureCount = 0,
                lastVerifiedAtMs = nowMs
            )
        }
        return true
    }

    override fun lookup(packageName: String, goal: String, preconditionPackageMatches: String?): ProceduralMemoryRecord? {
        val cleanPkg = packageName.trim().lowercase(Locale.ROOT)
        if (!preconditionPackageMatches.isNullOrBlank() &&
            !preconditionPackageMatches.equals(cleanPkg, ignoreCase = true)
        ) {
            return null
        }
        val rec = synchronized(lock) { rows[key(cleanPkg, goal)] } ?: return null
        return rec.takeIf { it.isHealthy() }
    }

    override fun recordOutcome(packageName: String, goal: String, success: Boolean, nowMs: Long) {
        synchronized(lock) {
            val k = key(packageName, goal)
            val cur = rows[k] ?: return
            if (success) {
                rows[k] = cur.copy(successCount = cur.successCount + 1, failureCount = 0, lastVerifiedAtMs = nowMs)
            } else {
                val nextFail = cur.failureCount + 1
                if (nextFail >= ProceduralMemoryRecord.MAX_FAILURES_BEFORE_DECAY) {
                    rows.remove(k)
                } else {
                    rows[k] = cur.copy(failureCount = nextFail)
                }
            }
        }
    }

    override fun invalidate(packageName: String, goal: String): Boolean = synchronized(lock) {
        rows.remove(key(packageName, goal)) != null
    }
}

/**
 * Official Android SQLite WAL Procedural Memory Store.
 *
 * CRITICAL ANDROID API RULE:
 * Uses `setWriteAheadLoggingEnabled(true)` and `db.beginTransactionNonExclusive()` /
 * `setTransactionSuccessful()` / `endTransaction()` (via [SqliteWriteTransaction]) —
 * NEVER raw `db.execSQL("BEGIN IMMEDIATE")`, which corrupts Android's SQLiteDatabase tx stack!
 */
class AndroidSqliteProceduralMemoryDb private constructor(context: Context) :
    SQLiteOpenHelper(context.applicationContext, DB_NAME, null, DB_VERSION),
    ProceduralMemoryStore {

    override fun onConfigure(db: SQLiteDatabase) {
        super.onConfigure(db)
        runCatching { setWriteAheadLoggingEnabled(true) }
    }

    override fun onCreate(db: SQLiteDatabase) {
        db.execSQL(
            """
            CREATE TABLE IF NOT EXISTS $TABLE_SKILLS (
                id INTEGER PRIMARY KEY AUTOINCREMENT,
                package_name TEXT NOT NULL,
                goal_key TEXT NOT NULL,
                steps_json TEXT NOT NULL,
                tier_used TEXT NOT NULL,
                success_count INTEGER NOT NULL DEFAULT 1,
                failure_count INTEGER NOT NULL DEFAULT 0,
                last_verified_at_ms INTEGER NOT NULL,
                UNIQUE(package_name, goal_key)
            )
            """.trimIndent()
        )
        db.execSQL(
            "CREATE INDEX IF NOT EXISTS idx_proc_pkg_goal ON $TABLE_SKILLS (package_name, goal_key)"
        )
    }

    override fun onUpgrade(db: SQLiteDatabase, oldVersion: Int, newVersion: Int) {
        onCreate(db)
    }

    override fun saveVerified(
        packageName: String,
        goal: String,
        steps: List<PlannedAgentAction>,
        tierUsed: String,
        nowMs: Long
    ): Boolean {
        val cleanPkg = packageName.trim().lowercase(Locale.ROOT)
        val goalKey = ProceduralMemorySanitizer.normalizeGoalKey(goal)
        if (cleanPkg.isEmpty() || goalKey.isEmpty() || steps.isEmpty()) return false
        if (ProceduralMemorySanitizer.containsSecret(goal)) return false
        val encoded = ProceduralMemorySanitizer.encodeScrubbedSteps(steps)

        return runCatching {
            val db = writableDatabase
            db.runSafeWriteTransaction {
                var prevSuccess = 0
                query(
                    TABLE_SKILLS,
                    arrayOf("success_count"),
                    "package_name = ? AND goal_key = ?",
                    arrayOf(cleanPkg, goalKey),
                    null, null, null
                ).use { c ->
                    if (c.moveToFirst()) prevSuccess = c.getInt(0)
                }
                val values = ContentValues().apply {
                    put("package_name", cleanPkg)
                    put("goal_key", goalKey)
                    put("steps_json", encoded)
                    put("tier_used", tierUsed)
                    put("success_count", prevSuccess + 1)
                    put("failure_count", 0)
                    put("last_verified_at_ms", nowMs)
                }
                insertWithOnConflict(TABLE_SKILLS, null, values, SQLiteDatabase.CONFLICT_REPLACE)
                true
            }
        }.getOrDefault(false)
    }

    override fun lookup(packageName: String, goal: String, preconditionPackageMatches: String?): ProceduralMemoryRecord? {
        val cleanPkg = packageName.trim().lowercase(Locale.ROOT)
        val goalKey = ProceduralMemorySanitizer.normalizeGoalKey(goal)
        if (cleanPkg.isEmpty() || goalKey.isEmpty()) return null
        if (!preconditionPackageMatches.isNullOrBlank() &&
            !preconditionPackageMatches.equals(cleanPkg, ignoreCase = true)
        ) {
            return null
        }
        return runCatching {
            readableDatabase.query(
                TABLE_SKILLS,
                arrayOf("id", "package_name", "goal_key", "steps_json", "tier_used", "success_count", "failure_count", "last_verified_at_ms"),
                "package_name = ? AND goal_key = ?",
                arrayOf(cleanPkg, goalKey),
                null, null, null
            ).use { c ->
                if (!c.moveToFirst()) return@use null
                ProceduralMemoryRecord(
                    id = c.getLong(0),
                    packageName = c.getString(1),
                    goalKey = c.getString(2),
                    stepsJson = c.getString(3),
                    tierUsed = c.getString(4),
                    successCount = c.getInt(5),
                    failureCount = c.getInt(6),
                    lastVerifiedAtMs = c.getLong(7)
                ).takeIf { it.isHealthy() }
            }
        }.getOrNull()
    }

    override fun recordOutcome(packageName: String, goal: String, success: Boolean, nowMs: Long) {
        val cleanPkg = packageName.trim().lowercase(Locale.ROOT)
        val goalKey = ProceduralMemorySanitizer.normalizeGoalKey(goal)
        if (cleanPkg.isEmpty() || goalKey.isEmpty()) return
        runCatching {
            val db = writableDatabase
            db.runSafeWriteTransaction {
                if (success) {
                    execSQL(
                        "UPDATE $TABLE_SKILLS SET success_count = success_count + 1, failure_count = 0, last_verified_at_ms = ? WHERE package_name = ? AND goal_key = ?",
                        arrayOf<Any>(nowMs, cleanPkg, goalKey)
                    )
                } else {
                    execSQL(
                        "UPDATE $TABLE_SKILLS SET failure_count = failure_count + 1 WHERE package_name = ? AND goal_key = ?",
                        arrayOf<Any>(cleanPkg, goalKey)
                    )
                    delete(
                        TABLE_SKILLS,
                        "package_name = ? AND goal_key = ? AND failure_count >= ?",
                        arrayOf(cleanPkg, goalKey, ProceduralMemoryRecord.MAX_FAILURES_BEFORE_DECAY.toString())
                    )
                }
            }
        }
    }

    override fun invalidate(packageName: String, goal: String): Boolean {
        val cleanPkg = packageName.trim().lowercase(Locale.ROOT)
        val goalKey = ProceduralMemorySanitizer.normalizeGoalKey(goal)
        if (cleanPkg.isEmpty() || goalKey.isEmpty()) return false
        return runCatching {
            val db = writableDatabase
            db.runSafeWriteTransaction {
                delete(TABLE_SKILLS, "package_name = ? AND goal_key = ?", arrayOf(cleanPkg, goalKey)) > 0
            }
        }.getOrDefault(false)
    }

    fun count(): Int = runCatching {
        readableDatabase.rawQuery("SELECT COUNT(*) FROM $TABLE_SKILLS", null).use { c ->
            if (c.moveToFirst()) c.getInt(0) else 0
        }
    }.getOrDefault(0)

    companion object {
        const val DB_NAME = "jarvis_procedural_memory.db"
        const val DB_VERSION = 1
        const val TABLE_SKILLS = "procedural_skills"

        @Volatile
        private var instance: AndroidSqliteProceduralMemoryDb? = null

        @JvmStatic
        fun getInstance(context: Context): AndroidSqliteProceduralMemoryDb =
            instance ?: synchronized(this) {
                instance ?: AndroidSqliteProceduralMemoryDb(context.applicationContext).also { instance = it }
            }
    }
}
