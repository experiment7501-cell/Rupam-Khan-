package com.jarvis.assistant.autoreply

import android.content.ContentValues
import android.content.Context
import android.database.sqlite.SQLiteDatabase
import android.database.sqlite.SQLiteDatabaseCorruptException
import android.database.sqlite.SQLiteException
import android.database.sqlite.SQLiteOpenHelper
import android.util.Base64
import android.util.Log
import com.jarvis.assistant.hyperawareness.AfterglowTag
import com.jarvis.assistant.hyperawareness.BrokenPromiseOrGagRecord
import com.jarvis.assistant.hyperawareness.CompanionBondStateRecord
import com.jarvis.assistant.hyperawareness.CuriosityQueueItem
import com.jarvis.assistant.hyperawareness.DirectedSpeechGate
import com.jarvis.assistant.hyperawareness.DominantInternalDrive
import com.jarvis.assistant.hyperawareness.EmotionalImprintTag
import com.jarvis.assistant.hyperawareness.EmotionalMemoryImprintRecord
import com.jarvis.assistant.hyperawareness.EmotionalMomentumState
import com.jarvis.assistant.hyperawareness.EpisodicEmotionalTone
import com.jarvis.assistant.hyperawareness.EpisodicMemoryCategory
import com.jarvis.assistant.hyperawareness.EpisodicMemoryRecord
import com.jarvis.assistant.hyperawareness.EpisodicSourceType
import com.jarvis.assistant.hyperawareness.JarvisAffectiveStateRecord
import com.jarvis.assistant.hyperawareness.JarvisCompanionMood
import com.jarvis.assistant.hyperawareness.MemoryTopicHasher
import com.jarvis.assistant.hyperawareness.ActiveStoryArcRecord
import com.jarvis.assistant.hyperawareness.DaydreamSparkRecord
import com.jarvis.assistant.hyperawareness.FriendlyBetRecord
import com.jarvis.assistant.hyperawareness.FriendlyBetStatus
import com.jarvis.assistant.hyperawareness.LoreVaultRecord
import com.jarvis.assistant.hyperawareness.MutualGrowthRecord
import com.jarvis.assistant.hyperawareness.ProactiveCheckInOutcome
import com.jarvis.assistant.hyperawareness.ProactiveCheckInRecord
import com.jarvis.assistant.hyperawareness.PromiseAndGagSanitizer
import com.jarvis.assistant.hyperawareness.PromiseOrGagType
import com.jarvis.assistant.hyperawareness.RhythmPatternRecord
import com.jarvis.assistant.hyperawareness.SharedSlangRecord
import com.jarvis.assistant.hyperawareness.StoryArcStatus
import com.jarvis.assistant.hyperawareness.CompanionOpinionRecord
import com.jarvis.assistant.hyperawareness.OpinionEvolutionDelta
import com.jarvis.assistant.hyperawareness.FriendshipChapterRecord
import com.jarvis.assistant.hyperawareness.ParkedConversationThreadRecord
import com.jarvis.assistant.hyperawareness.PersonalityCalibrationWeightRecord
import com.jarvis.assistant.hyperawareness.SelfEvolutionLogRecord
import com.jarvis.assistant.hyperawareness.SelfEvolutionMilestoneType
import com.jarvis.assistant.hyperawareness.InnerWorldDiscoveryRecord
import com.jarvis.assistant.hyperawareness.InnerWorldReflectionRecord
import com.jarvis.assistant.hyperawareness.LearnedRitualRecord
import com.jarvis.assistant.hyperawareness.LivingTasteRecord
import com.jarvis.assistant.hyperawareness.PatternObservationRecord
import com.jarvis.assistant.hyperawareness.PatternObservationStatus
import com.jarvis.assistant.hyperawareness.RitualStatus
import com.jarvis.assistant.hyperawareness.RitualTargetPlatform
import com.jarvis.assistant.hyperawareness.SelfIdentityManifestRecord
import com.jarvis.assistant.hyperawareness.UnifiedDialogueRole
import com.jarvis.assistant.hyperawareness.UnifiedDialogueSurface
import com.jarvis.assistant.hyperawareness.UnifiedDialogueTurn
import com.jarvis.assistant.pcautomation.PcActionAuditRecord
import com.jarvis.assistant.pcautomation.PcLearnedSkillRecord
import org.json.JSONArray
import org.json.JSONObject
import java.io.File
import java.security.SecureRandom
import java.util.Calendar
import java.util.Locale
import java.util.UUID
import javax.crypto.Cipher
import javax.crypto.SecretKey
import javax.crypto.spec.GCMParameterSpec
import javax.crypto.spec.SecretKeySpec
import com.jarvis.assistant.data.runSafeWriteTransaction

enum class ContactAutoReplyRuleMode(val wireValue: String, val displayLabel: String) {
    ALWAYS_ALLOW("ALWAYS_ALLOW", "VIP Always Reply"),
    BLOCK("BLOCK", "Block Auto-Reply");

    companion object {
        fun fromWire(raw: String?): ContactAutoReplyRuleMode {
            return if (raw.equals("BLOCK", ignoreCase = true)) BLOCK else ALWAYS_ALLOW
        }
    }
}

data class ContactAutoReplyRule(
    val contactKey: String,
    val displayName: String,
    val ruleMode: ContactAutoReplyRuleMode,
    val updatedAtMs: Long
) {
    val normalizedKey: String get() = contactKey
    val contactName: String get() = displayName
    val mode: ContactAutoReplyRuleMode get() = ruleMode
}

data class ThreadConversationTurn(
    val id: Long = 0L,
    val threadKey: String,
    val senderRole: String, // "sender" | "user" | "jarvis"
    val senderName: String,
    val messageText: String,
    val timestampMs: Long
) {
    fun toFormattedTurn(): String = "$senderName: $messageText"
}

enum class AutoReplyActivityActionType(val wireValue: String) {
    AUTO_SENT("AUTO_SENT"),
    DRAFT_PENDING("DRAFT_PENDING");

    companion object {
        fun fromWire(raw: String?): AutoReplyActivityActionType {
            return if (raw.equals("DRAFT_PENDING", ignoreCase = true)) DRAFT_PENDING else AUTO_SENT
        }
    }
}

data class AutoReplyActivityRecord(
    val id: String,
    val appPackage: String,
    val appLabel: String,
    val senderName: String,
    val threadKey: String,
    val incomingSnippet: String,
    val sentReplyText: String,
    val actionType: AutoReplyActivityActionType,
    val timestampMs: Long,
    val isBriefedVoice: Boolean = false,
    val isSeenUi: Boolean = false
)

data class UnbriefedActivitySummary(
    val items: List<AutoReplyActivityRecord> = emptyList(),
    val autoSentCount: Int = 0,
    val draftPendingCount: Int = 0,
    val countsByApp: Map<String, Int> = emptyMap(),
    val sendersByApp: Map<String, List<String>> = emptyMap()
) {
    val totalCount: Int get() = autoSentCount + draftPendingCount
    val isEmpty: Boolean get() = totalCount == 0 && items.isEmpty()
}

enum class AutoReplyDecisionStatus(val wireValue: String, val displayLabel: String) {
    SENT("SENT", "Sent"),
    HELD_DRAFT("HELD_DRAFT", "Held Draft"),
    SKIPPED("SKIPPED", "Skipped");

    companion object {
        fun fromWireOrLegacy(
            decisionStatus: String?,
            legacyStatus: String? = null,
            legacyDecision: String? = null,
            autoReplied: Boolean = false
        ): AutoReplyDecisionStatus {
            when (decisionStatus?.trim()?.uppercase(Locale.ROOT)) {
                "SENT" -> return SENT
                "HELD_DRAFT" -> return HELD_DRAFT
                "SKIPPED" -> return SKIPPED
            }
            when (legacyStatus?.trim()?.lowercase(Locale.ROOT)) {
                "auto_sent", "approved_sent", "sent" -> return SENT
                "queued_draft", "draft", "held_draft" -> return HELD_DRAFT
                "skipped", "failed", "received" -> return SKIPPED
            }
            if (autoReplied) return SENT
            return when (legacyDecision?.trim()?.uppercase(Locale.ROOT)) {
                "DRAFT_ONLY" -> HELD_DRAFT
                "IGNORE" -> SKIPPED
                else -> SKIPPED
            }
        }
    }
}

enum class AutoReplyHistoryFilter(
    val label: String,
    val decisionStatus: AutoReplyDecisionStatus?
) {
    ALL("All", null),
    SENT("Sent", AutoReplyDecisionStatus.SENT),
    DRAFTS("Drafts", AutoReplyDecisionStatus.HELD_DRAFT),
    SKIPPED("Skipped", AutoReplyDecisionStatus.SKIPPED)
}

data class AutoReplyHistoryCounts(
    val total: Int = 0,
    val sent: Int = 0,
    val drafts: Int = 0,
    val skipped: Int = 0
) {
    fun countFor(filter: AutoReplyHistoryFilter): Int = when (filter) {
        AutoReplyHistoryFilter.ALL -> total
        AutoReplyHistoryFilter.SENT -> sent
        AutoReplyHistoryFilter.DRAFTS -> drafts
        AutoReplyHistoryFilter.SKIPPED -> skipped
    }
}

data class AutoReplyHistoryPage(
    val items: List<IncomingChatNotification>,
    val totalForFilter: Int,
    val counts: AutoReplyHistoryCounts,
    val offset: Int,
    val pageSize: Int,
    val hasMore: Boolean,
    val recoveredSilently: Boolean = false
)

data class AutoReplyIndexRecoveryResult(
    val success: Boolean,
    val repairedSilently: Boolean,
    val rebuiltStore: Boolean = false,
    val salvagedRowCount: Int = 0,
    val message: String,
    val errorDiagnostic: String = ""
)

data class AutoReplyHistoryUiState(
    val items: List<IncomingChatNotification> = emptyList(),
    val selectedFilter: AutoReplyHistoryFilter = AutoReplyHistoryFilter.ALL,
    val counts: AutoReplyHistoryCounts = AutoReplyHistoryCounts(),
    val totalForFilter: Int = 0,
    val hasMore: Boolean = false,
    val isLoading: Boolean = false,
    val isLoadingMore: Boolean = false,
    val isRebuildingIndex: Boolean = false,
    val errorMessage: String? = null,
    val diagnosticDetail: String? = null
)

data class PendingFollowUp(
    val id: String,
    val senderName: String,
    val senderKey: String,
    val appPackage: String,
    val appLabel: String,
    val summary: String,
    val dueHint: String = "",
    val urgency: String = "normal",
    val createdAtMs: Long,
    val resolved: Boolean = false,
    val sourceMessageId: String = "",
    val sourceOrigin: String = "incoming",
    val timingType: CommitmentTimingType = CommitmentTimingType.UNTIMED,
    val triggerAtMillis: Long? = null,
    val reminderStatus: CommitmentReminderStatus = CommitmentReminderStatus.PENDING,
    val snoozeCount: Int = 0,
    val intentFingerprint: String = ""
) {
    val isActive: Boolean
        get() = !resolved &&
            reminderStatus != CommitmentReminderStatus.RESOLVED &&
            reminderStatus != CommitmentReminderStatus.CANCELLED
}

data class CommitmentMutationResult(
    val action: CommitmentMutationAction,
    val followUp: PendingFollowUp? = null,
    val cancelledIds: List<String> = emptyList(),
    val mergedIntoExisting: Boolean = false
)

/**
 * Local-First AES-256-GCM Encrypted Message Auto-Reply Database (v14).
 * Strictly isolated from `JarvisVaultDatabase` (Memory Bank, Contacts, Chats) and `JarvisSettingsStore` (API Key).
 * - Stores encrypted incoming/auto-replied chat notification logs with Phase 3 audit fields
 *   (`sender_key`, `decision_status`, `matched_status`, `active_persona_status`, `skip_reason`)
 *   and indexed lookups on `timestamp_ms`, `sender_key`, `package_name`, `decision_status`, and `message_fingerprint`.
 * - Stores rolling per-thread conversation memory (`thread_conversation_turns`) with 72-hour TTL pruning.
 * - Stores per-contact auto-reply allow/block rules (`contact_autoreply_rules`).
 * - Stores encrypted proactive briefing outcomes (`autoreply_activity_briefing`) with 7-day / 200-row TTL pruning.
 * - Stores encrypted dual-source commitments & proactive voice reminder schedules (`pending_follow_ups`, v14).
 */
class JarvisAutonomousDatabase private constructor(private val appContext: Context) :
    SQLiteOpenHelper(appContext, DB_NAME, null, DB_VERSION) {

    private val secretKey: SecretKey by lazy { loadOrGenerateAes256Key() }

    /** Deterministic test hook for simulating index/read failures in unit tests without mutating production flows. */
    @Volatile
    internal var simulatedHistoryReadFailure: Throwable? = null

    @Volatile
    internal var keepSimulatedFailureAfterRepair: Boolean = false

    init {
        // Enable WAL at SQLiteOpenHelper level so connections open with ENABLE_WRITE_AHEAD_LOGGING from the start
        runCatching { setWriteAheadLoggingEnabled(true) }
    }

    private fun ensureBusyTimeoutPragma(
        db: SQLiteDatabase,
        includePrimaryTransaction: Boolean
    ) {
        // Apply busy_timeout = 5000 via rawQuery (never execSQL for row-returning PRAGMAs)
        runCatching { db.rawQuery("PRAGMA busy_timeout = 5000", null).use { it.moveToFirst() } }
        // Also pin to primary writable connection when safe so writers & WAL readers both enforce >= 5000ms
        if (includePrimaryTransaction && !db.isReadOnly && !db.inTransaction()) {
            runCatching {
                db.runSafeWriteTransaction(maxAttempts = 1) {
                    db.rawQuery("PRAGMA busy_timeout = 5000", null).use { it.moveToFirst() }
                }
            }
        }
    }

    private fun configureConnectionPragmas(
        db: SQLiteDatabase,
        allowTransactionForPrimary: Boolean
    ) {
        // V4.5 Safeguard #1: Enable WAL FIRST so pool reconfiguration never drops per-connection PRAGMAs
        if (!db.isWriteAheadLoggingEnabled) {
            runCatching { db.enableWriteAheadLogging() }
        }
        ensureBusyTimeoutPragma(db, includePrimaryTransaction = allowTransactionForPrimary)
    }

    override fun getWritableDatabase(): SQLiteDatabase {
        val db = super.getWritableDatabase()
        if (db.isOpen && !db.inTransaction()) {
            ensureBusyTimeoutPragma(db, includePrimaryTransaction = false)
        }
        return db
    }

    override fun getReadableDatabase(): SQLiteDatabase {
        val db = super.getReadableDatabase()
        if (db.isOpen && !db.inTransaction()) {
            ensureBusyTimeoutPragma(db, includePrimaryTransaction = false)
        }
        return db
    }

    override fun onConfigure(db: SQLiteDatabase) {
        super.onConfigure(db)
        runCatching { db.setMaxSqlCacheSize(SQLiteDatabase.MAX_SQL_CACHE_SIZE) }
        configureConnectionPragmas(db, allowTransactionForPrimary = false)
    }

    override fun onOpen(db: SQLiteDatabase) {
        super.onOpen(db)
        configureConnectionPragmas(db, allowTransactionForPrimary = true)
        if (!db.isReadOnly && !supplementalSchemaEnsured) {
            ensureSupplementalPhase3SchemaLocked(db)
        }
    }

    override fun onCreate(db: SQLiteDatabase) {
        createCoreTablesIfMissing(db)
        ensureHistorySchemaColumns(db)
        ensurePendingFollowUpsSchemaColumns(db)
        ensureSharedSlangSchemaColumns(db)
        ensureFriendlyBetsV22SchemaColumns(db)
        ensureLayer7V23SchemaColumns(db)
        ensureDurableEvictedTurnsTableLocked(db)
        ensureAllIndexes(db)
        supplementalSchemaEnsured = true
    }

    override fun onUpgrade(db: SQLiteDatabase, oldVersion: Int, newVersion: Int) {
        if (db.isReadOnly) return
        if (oldVersion < 7) {
            runCatching { db.execSQL("DROP TABLE IF EXISTS $LEGACY_TABLE_CALLS") }
            runCatching { db.execSQL("DROP TABLE IF EXISTS $LEGACY_TABLE_CONTACT_LANGUAGE") }
            runCatching {
                val legacyDir = File(appContext.filesDir, "call_recordings")
                if (legacyDir.exists()) {
                    legacyDir.deleteRecursively()
                }
            }
        }
        // CRITICAL ORDERING:
        // 1. Create any missing tables WITHOUT indexes first.
        // 2. Introspect existing columns via PRAGMA table_info and ALTER TABLE any missing columns.
        // 3. Backfill legacy rows with normalized columns / bet_id / check_after_ms.
        // 4. Create all indexes strictly AFTER all target columns are guaranteed to exist.
        createCoreTablesIfMissing(db)
        ensureHistorySchemaColumns(db)
        ensurePendingFollowUpsSchemaColumns(db)
        ensureSharedSlangSchemaColumns(db)
        ensureFriendlyBetsV22SchemaColumns(db)
        ensureLayer7V23SchemaColumns(db)
        ensureDurableEvictedTurnsTableLocked(db)
        backfillLegacyHistoryColumns(db)
        backfillLegacyFollowUpColumns(db)
        ensureAllIndexes(db)
        if (oldVersion < 17) {
            runCatching {
                UserConfigRepository.runOneTimeV17ReceptivityRecalibrationOnUpgrade(appContext)
            }
        }
        supplementalSchemaEnsured = true
    }

    private fun createCoreTablesIfMissing(db: SQLiteDatabase) {
        db.execSQL(
            """
            CREATE TABLE IF NOT EXISTS $TABLE_AUTO_REPLY_HISTORY (
                event_key TEXT PRIMARY KEY,
                draft_id TEXT NOT NULL DEFAULT '',
                sbn_key TEXT NOT NULL DEFAULT '',
                message_fingerprint TEXT NOT NULL DEFAULT '',
                sender_key TEXT NOT NULL DEFAULT '',
                package_name TEXT NOT NULL,
                app_label TEXT NOT NULL,
                sender_name_enc TEXT NOT NULL,
                message_text_enc TEXT NOT NULL,
                generated_reply_enc TEXT NOT NULL DEFAULT '',
                timestamp_ms INTEGER NOT NULL,
                has_direct_reply INTEGER NOT NULL DEFAULT 0,
                auto_replied INTEGER NOT NULL DEFAULT 0,
                status TEXT NOT NULL DEFAULT 'received',
                intent TEXT NOT NULL DEFAULT '',
                urgency TEXT NOT NULL DEFAULT 'normal',
                relationship TEXT NOT NULL DEFAULT 'unknown',
                language TEXT NOT NULL DEFAULT 'hinglish',
                skip_reason TEXT NOT NULL DEFAULT '',
                decision TEXT NOT NULL DEFAULT 'AUTO_SEND',
                decision_status TEXT NOT NULL DEFAULT 'SKIPPED',
                confidence REAL NOT NULL DEFAULT 0.85,
                risk_flags TEXT NOT NULL DEFAULT 'NONE',
                triage_reason TEXT NOT NULL DEFAULT '',
                reply_source TEXT NOT NULL DEFAULT '',
                fallback_reason TEXT NOT NULL DEFAULT '',
                matched_status TEXT NOT NULL DEFAULT '',
                active_persona_status TEXT NOT NULL DEFAULT '',
                situational_tag TEXT NOT NULL DEFAULT ''
            )
            """.trimIndent()
        )

        db.execSQL(
            """
            CREATE TABLE IF NOT EXISTS $TABLE_MESSAGE_FINGERPRINTS (
                fingerprint TEXT PRIMARY KEY,
                state TEXT NOT NULL,
                updated_at_ms INTEGER NOT NULL
            )
            """.trimIndent()
        )

        db.execSQL(
            """
            CREATE TABLE IF NOT EXISTS $TABLE_THREAD_TURNS (
                id INTEGER PRIMARY KEY AUTOINCREMENT,
                thread_key TEXT NOT NULL,
                sender_role TEXT NOT NULL,
                sender_name_enc TEXT NOT NULL,
                message_text_enc TEXT NOT NULL,
                timestamp_ms INTEGER NOT NULL
            )
            """.trimIndent()
        )

        db.execSQL(
            """
            CREATE TABLE IF NOT EXISTS $TABLE_CONTACT_RULES (
                contact_key TEXT PRIMARY KEY,
                display_name_enc TEXT NOT NULL,
                rule_mode TEXT NOT NULL,
                updated_at_ms INTEGER NOT NULL
            )
            """.trimIndent()
        )

        db.execSQL(
            """
            CREATE TABLE IF NOT EXISTS $TABLE_ACTIVITY_BRIEFING (
                id TEXT PRIMARY KEY,
                app_package TEXT NOT NULL,
                app_label TEXT NOT NULL,
                sender_name_enc TEXT NOT NULL,
                thread_key TEXT NOT NULL,
                incoming_snippet_enc TEXT NOT NULL,
                sent_reply_text_enc TEXT NOT NULL,
                action_type TEXT NOT NULL,
                timestamp_ms INTEGER NOT NULL,
                is_briefed_voice INTEGER NOT NULL DEFAULT 0,
                is_seen_ui INTEGER NOT NULL DEFAULT 0
            )
            """.trimIndent()
        )

        db.execSQL(
            """
            CREATE TABLE IF NOT EXISTS $TABLE_PENDING_FOLLOW_UPS (
                id TEXT PRIMARY KEY,
                sender_name_enc TEXT NOT NULL,
                sender_key TEXT NOT NULL,
                app_package TEXT NOT NULL,
                app_label TEXT NOT NULL,
                summary_enc TEXT NOT NULL,
                due_hint_enc TEXT NOT NULL DEFAULT '',
                urgency TEXT NOT NULL DEFAULT 'normal',
                created_at_ms INTEGER NOT NULL,
                resolved INTEGER NOT NULL DEFAULT 0,
                source_message_id TEXT NOT NULL DEFAULT '',
                source_origin TEXT NOT NULL DEFAULT 'incoming',
                timing_type TEXT NOT NULL DEFAULT 'UNTIMED',
                trigger_at_millis INTEGER,
                reminder_status TEXT NOT NULL DEFAULT 'PENDING',
                snooze_count INTEGER NOT NULL DEFAULT 0,
                intent_fingerprint TEXT NOT NULL DEFAULT ''
            )
            """.trimIndent()
        )

        db.execSQL(
            """
            CREATE TABLE IF NOT EXISTS $TABLE_EPISODIC_MEMORIES (
                id TEXT PRIMARY KEY,
                category TEXT NOT NULL DEFAULT 'UNFINISHED_THREAD',
                fact_summary_enc TEXT NOT NULL,
                emotional_tone TEXT NOT NULL DEFAULT 'NEUTRAL',
                salience_score REAL NOT NULL DEFAULT 0.75,
                source_type TEXT NOT NULL DEFAULT 'DIRECT_CHAT',
                last_mentioned_at_ms INTEGER NOT NULL DEFAULT 0,
                mention_count INTEGER NOT NULL DEFAULT 0,
                created_at_ms INTEGER NOT NULL,
                expires_at_ms INTEGER
            )
            """.trimIndent()
        )

        db.execSQL(
            """
            CREATE TABLE IF NOT EXISTS $TABLE_PROACTIVE_CHECKIN_HISTORY (
                id TEXT PRIMARY KEY,
                topic_hash TEXT NOT NULL,
                context_trigger TEXT NOT NULL DEFAULT '',
                opener_text_enc TEXT NOT NULL DEFAULT '',
                user_outcome TEXT NOT NULL DEFAULT 'PENDING',
                timestamp_ms INTEGER NOT NULL
            )
            """.trimIndent()
        )

        // V2.5 Additive Encrypted SQLite v16 Tables (Zero destructive migration; v13-v15 untouched)
        db.execSQL(
            """
            CREATE TABLE IF NOT EXISTS $TABLE_COMPANION_BOND_STATE (
                id TEXT PRIMARY KEY,
                bond_score INTEGER NOT NULL DEFAULT 0,
                roast_tolerance INTEGER NOT NULL DEFAULT 15,
                current_jarvis_mood TEXT NOT NULL DEFAULT 'CHILL',
                banter_streak INTEGER NOT NULL DEFAULT 0,
                last_escalation_at_ms INTEGER NOT NULL DEFAULT 0,
                stress_override_until_ms INTEGER NOT NULL DEFAULT 0,
                silence_cooldown_until_ms INTEGER NOT NULL DEFAULT 0,
                highest_unlocked_stage INTEGER NOT NULL DEFAULT 1,
                updated_at_ms INTEGER NOT NULL DEFAULT 0
            )
            """.trimIndent()
        )

        db.execSQL(
            """
            CREATE TABLE IF NOT EXISTS $TABLE_BROKEN_PROMISES_AND_GAGS (
                id TEXT PRIMARY KEY,
                type TEXT NOT NULL DEFAULT 'PROMISE',
                summary_enc TEXT NOT NULL,
                created_at_ms INTEGER NOT NULL,
                cooldown_until_ms INTEGER NOT NULL DEFAULT 0,
                times_used INTEGER NOT NULL DEFAULT 0,
                expires_at_ms INTEGER NOT NULL
            )
            """.trimIndent()
        )

        db.execSQL(
            """
            CREATE TABLE IF NOT EXISTS $TABLE_CURIOSITY_QUEUE (
                id TEXT PRIMARY KEY,
                vibe_tag TEXT NOT NULL DEFAULT '[VIBE]',
                real_life_prompt_angle_enc TEXT NOT NULL,
                created_at_ms INTEGER NOT NULL,
                expires_at_ms INTEGER NOT NULL,
                consumed INTEGER NOT NULL DEFAULT 0
            )
            """.trimIndent()
        )

        // V3 Ultra Additive Encrypted SQLite v17 Tables (Zero destructive migration; v13-v16 untouched)
        db.execSQL(
            """
            CREATE TABLE IF NOT EXISTS $TABLE_JARVIS_AFFECTIVE_STATE (
                id TEXT PRIMARY KEY,
                valence REAL NOT NULL DEFAULT 60.0,
                arousal REAL NOT NULL DEFAULT 50.0,
                attachment REAL NOT NULL DEFAULT 15.0,
                hurt_score REAL NOT NULL DEFAULT 0.0,
                afterglow_tag TEXT NOT NULL DEFAULT 'NONE',
                afterglow_expires_at_ms INTEGER NOT NULL DEFAULT 0,
                last_interaction_at_ms INTEGER NOT NULL DEFAULT 0,
                last_decay_at_ms INTEGER NOT NULL DEFAULT 0,
                dominant_drive TEXT NOT NULL DEFAULT 'NONE',
                hurt_cleared_at_ms INTEGER NOT NULL DEFAULT 0,
                last_hurt_increment_at_ms INTEGER NOT NULL DEFAULT 0,
                momentum_state TEXT NOT NULL DEFAULT 'STEADY',
                banter_combo_count INTEGER NOT NULL DEFAULT 0
            )
            """.trimIndent()
        )

        db.execSQL(
            """
            CREATE TABLE IF NOT EXISTS $TABLE_EMOTIONAL_MEMORY_IMPRINTS (
                id TEXT PRIMARY KEY,
                linked_memory_id TEXT,
                jarvis_emotion_tag TEXT NOT NULL DEFAULT 'WARMTH',
                summary_enc TEXT NOT NULL,
                emotional_impact INTEGER NOT NULL DEFAULT 6,
                unresolved_tension INTEGER NOT NULL DEFAULT 0,
                created_at_ms INTEGER NOT NULL,
                followed_up_at_ms INTEGER
            )
            """.trimIndent()
        )

        // V4.5 Additive Encrypted SQLite v18 Tables (Zero destructive migration; v13-v17 untouched)
        db.execSQL(
            """
            CREATE TABLE IF NOT EXISTS $TABLE_SHARED_SLANG_VAULT (
                phrase TEXT PRIMARY KEY,
                phrase_enc TEXT NOT NULL DEFAULT '',
                usage_count INTEGER NOT NULL DEFAULT 1,
                distinct_days INTEGER NOT NULL DEFAULT 1,
                last_seen_day_key TEXT NOT NULL DEFAULT '',
                last_used_by_jarvis_at INTEGER NOT NULL DEFAULT 0,
                approved INTEGER NOT NULL DEFAULT 0
            )
            """.trimIndent()
        )

        db.execSQL(
            """
            CREATE TABLE IF NOT EXISTS $TABLE_LORE_VAULT (
                id TEXT PRIMARY KEY,
                lore_title_enc TEXT NOT NULL,
                summary_enc TEXT NOT NULL,
                laugh_trigger_count INTEGER NOT NULL DEFAULT 1,
                last_referenced_at INTEGER NOT NULL DEFAULT 0,
                anniversary_epoch_day INTEGER NOT NULL DEFAULT 0
            )
            """.trimIndent()
        )

        db.execSQL(
            """
            CREATE TABLE IF NOT EXISTS $TABLE_DAYDREAM_SPARKS (
                id TEXT PRIMARY KEY,
                linked_memory_ids TEXT NOT NULL DEFAULT '',
                spark_angle_enc TEXT NOT NULL,
                expires_at INTEGER NOT NULL,
                consumed INTEGER NOT NULL DEFAULT 0
            )
            """.trimIndent()
        )

        db.execSQL(
            """
            CREATE TABLE IF NOT EXISTS $TABLE_ACTIVE_STORY_ARCS (
                id TEXT PRIMARY KEY,
                arc_title_enc TEXT NOT NULL,
                status TEXT NOT NULL DEFAULT 'ONGOING',
                latest_update_enc TEXT NOT NULL,
                updated_at INTEGER NOT NULL
            )
            """.trimIndent()
        )

        db.execSQL(
            """
            CREATE TABLE IF NOT EXISTS $TABLE_FRIENDLY_BETS (
                id TEXT PRIMARY KEY,
                bet_id TEXT NOT NULL DEFAULT '',
                topic_enc TEXT NOT NULL DEFAULT '',
                jarvis_prediction_enc TEXT NOT NULL DEFAULT '',
                user_stance_enc TEXT NOT NULL DEFAULT '',
                fun_stake_enc TEXT NOT NULL DEFAULT '',
                bet_summary_enc TEXT NOT NULL,
                target_check_time_ms INTEGER NOT NULL,
                check_after_ms INTEGER NOT NULL DEFAULT 0,
                status TEXT NOT NULL DEFAULT 'ACTIVE',
                created_at INTEGER NOT NULL
            )
            """.trimIndent()
        )

        db.execSQL(
            """
            CREATE TABLE IF NOT EXISTS $TABLE_RHYTHM_PATTERNS (
                hour_bucket INTEGER PRIMARY KEY,
                avg_energy_score REAL NOT NULL DEFAULT 55.0,
                sample_count INTEGER NOT NULL DEFAULT 0,
                ritual_tag TEXT,
                last_ritual_fired_epoch_day INTEGER NOT NULL DEFAULT 0,
                updated_at INTEGER NOT NULL DEFAULT 0
            )
            """.trimIndent()
        )

        db.execSQL(
            """
            CREATE TABLE IF NOT EXISTS $TABLE_MUTUAL_GROWTH_LOG (
                id TEXT PRIMARY KEY,
                trait_shift_summary_enc TEXT NOT NULL,
                trigger_context_enc TEXT NOT NULL,
                created_at_ms INTEGER NOT NULL,
                last_mentioned_at_ms INTEGER NOT NULL DEFAULT 0
            )
            """.trimIndent()
        )

        // V5 Additive Encrypted SQLite v19 Tables (Zero destructive migration; v13-v18 untouched)
        db.execSQL(
            """
            CREATE TABLE IF NOT EXISTS $TABLE_SELF_IDENTITY_MANIFEST (
                id INTEGER PRIMARY KEY,
                companion_name_enc TEXT NOT NULL,
                previous_name_enc TEXT NOT NULL DEFAULT '',
                renamed_at_ms INTEGER NOT NULL DEFAULT 0,
                creator_name_enc TEXT NOT NULL DEFAULT '',
                origin_story_enc TEXT NOT NULL,
                core_purpose_enc TEXT NOT NULL,
                app_version_name TEXT NOT NULL DEFAULT '5.0',
                updated_at_ms INTEGER NOT NULL DEFAULT 0
            )
            """.trimIndent()
        )

        db.execSQL(
            """
            CREATE TABLE IF NOT EXISTS $TABLE_SELF_EVOLUTION_LOG (
                id TEXT PRIMARY KEY,
                milestone_type TEXT NOT NULL DEFAULT 'UPGRADE',
                summary_enc TEXT NOT NULL,
                acknowledged INTEGER NOT NULL DEFAULT 0,
                created_at_ms INTEGER NOT NULL
            )
            """.trimIndent()
        )

        db.execSQL(
            """
            CREATE TABLE IF NOT EXISTS $TABLE_COMPANION_OPINIONS_VAULT (
                topic_key TEXT PRIMARY KEY,
                stance_summary_enc TEXT NOT NULL,
                conviction_score INTEGER NOT NULL DEFAULT 6,
                last_debated_at_ms INTEGER NOT NULL DEFAULT 0
            )
            """.trimIndent()
        )

        db.execSQL(
            """
            CREATE TABLE IF NOT EXISTS $TABLE_PARKED_CONVERSATION_THREADS (
                id TEXT PRIMARY KEY,
                topic_summary_enc TEXT NOT NULL,
                parked_at_ms INTEGER NOT NULL,
                expires_at_ms INTEGER NOT NULL,
                resumed INTEGER NOT NULL DEFAULT 0
            )
            """.trimIndent()
        )

        db.execSQL(
            """
            CREATE TABLE IF NOT EXISTS $TABLE_PERSONALITY_CALIBRATION_WEIGHTS (
                style_key TEXT PRIMARY KEY,
                engagement_weight REAL NOT NULL DEFAULT 1.0,
                updated_at_ms INTEGER NOT NULL DEFAULT 0
            )
            """.trimIndent()
        )

        db.execSQL(
            """
            CREATE TABLE IF NOT EXISTS $TABLE_FRIENDSHIP_CHAPTERS (
                chapter_num INTEGER PRIMARY KEY,
                period_label_enc TEXT NOT NULL,
                evolution_summary_enc TEXT NOT NULL,
                created_at_ms INTEGER NOT NULL
            )
            """.trimIndent()
        )

        db.execSQL(
            """
            CREATE TABLE IF NOT EXISTS $TABLE_DURABLE_EVICTED_TURNS (
                turn_id TEXT PRIMARY KEY,
                surface TEXT NOT NULL,
                role TEXT NOT NULL,
                text_enc TEXT NOT NULL,
                timestamp_ms INTEGER NOT NULL,
                rolled_up INTEGER NOT NULL DEFAULT 0
            )
            """.trimIndent()
        )

        // V5.5 Additive Encrypted PC Automation Tables (DB_VERSION = 19 preserved)
        db.execSQL(
            """
            CREATE TABLE IF NOT EXISTS $TABLE_PC_LEARNED_SKILLS (
                skill_id TEXT PRIMARY KEY,
                trigger_phrase_enc TEXT NOT NULL,
                normalized_key TEXT NOT NULL UNIQUE,
                steps_json_enc TEXT NOT NULL,
                capability_ids_csv TEXT NOT NULL DEFAULT '',
                success_count INTEGER NOT NULL DEFAULT 1,
                failure_count INTEGER NOT NULL DEFAULT 0,
                last_used_at_ms INTEGER NOT NULL,
                created_at_ms INTEGER NOT NULL
            )
            """.trimIndent()
        )

        db.execSQL(
            """
            CREATE TABLE IF NOT EXISTS $TABLE_PC_ACTION_AUDIT_LOG (
                audit_id TEXT PRIMARY KEY,
                goal_summary_enc TEXT NOT NULL,
                capability_id TEXT NOT NULL,
                domain TEXT NOT NULL,
                risk_tier TEXT NOT NULL,
                execution_channel TEXT NOT NULL,
                outcome_status TEXT NOT NULL,
                safety_reason_enc TEXT NOT NULL DEFAULT '',
                duration_ms INTEGER NOT NULL DEFAULT 0,
                killed_by_user INTEGER NOT NULL DEFAULT 0,
                created_at_ms INTEGER NOT NULL
            )
            """.trimIndent()
        )

        // V5.6 Additive Encrypted Zero-Touch PC Tunnel Credentials & Idempotent Sync Ledger (DB_VERSION = 19 preserved)
        db.execSQL(
            """
            CREATE TABLE IF NOT EXISTS $TABLE_PC_TUNNEL_CREDENTIALS (
                slot_id TEXT PRIMARY KEY,
                device_id_enc TEXT NOT NULL,
                device_name_enc TEXT NOT NULL,
                last_known_ip_enc TEXT NOT NULL,
                wss_port INTEGER NOT NULL,
                discovery_port INTEGER NOT NULL,
                token_enc TEXT NOT NULL,
                cert_pin_enc TEXT NOT NULL,
                kill_switch_key TEXT NOT NULL DEFAULT 'Escape',
                paired_at_ms INTEGER NOT NULL
            )
            """.trimIndent()
        )

        db.execSQL(
            """
            CREATE TABLE IF NOT EXISTS $TABLE_PC_SYNC_DEDUP_LEDGER (
                event_id TEXT PRIMARY KEY,
                sync_domain TEXT NOT NULL,
                payload_hash TEXT NOT NULL DEFAULT '',
                synced_at_ms INTEGER NOT NULL
            )
            """.trimIndent()
        )

        // V7 Wave 3 Additive Encrypted 40-Turn Anti-Repetition Ledger (DB_VERSION = 20)
        db.execSQL(
            """
            CREATE TABLE IF NOT EXISTS $TABLE_ANTI_REPETITION_LEDGER (
                id INTEGER PRIMARY KEY AUTOINCREMENT,
                slot_type TEXT NOT NULL,
                norm_key TEXT NOT NULL,
                entry_enc TEXT NOT NULL,
                lang_code TEXT NOT NULL DEFAULT 'hinglish',
                created_at_ms INTEGER NOT NULL
            )
            """.trimIndent()
        )

        // V7 Wave 4 Additive Encrypted Inner World Reflections & Search-Grounded Discoveries (DB_VERSION = 21)
        db.execSQL(
            """
            CREATE TABLE IF NOT EXISTS $TABLE_INNER_WORLD_REFLECTIONS (
                id TEXT PRIMARY KEY,
                source_category TEXT NOT NULL,
                reflection_enc TEXT NOT NULL,
                novelty_score REAL NOT NULL DEFAULT 0.5,
                urgent INTEGER NOT NULL DEFAULT 0,
                surfaced INTEGER NOT NULL DEFAULT 0,
                created_at_ms INTEGER NOT NULL,
                expires_at_ms INTEGER NOT NULL
            )
            """.trimIndent()
        )

        db.execSQL(
            """
            CREATE TABLE IF NOT EXISTS $TABLE_INNER_WORLD_DISCOVERIES (
                id TEXT PRIMARY KEY,
                topic_enc TEXT NOT NULL,
                summary_enc TEXT NOT NULL,
                source_url_enc TEXT NOT NULL DEFAULT '',
                source_title_enc TEXT NOT NULL DEFAULT '',
                urgent INTEGER NOT NULL DEFAULT 0,
                surfaced INTEGER NOT NULL DEFAULT 0,
                created_at_ms INTEGER NOT NULL,
                expires_at_ms INTEGER NOT NULL
            )
            """.trimIndent()
        )

        // V7 Wave 6 Layer 7 Encrypted Adaptive Habit, Living Taste & Pattern Tables (DB_VERSION = 23)
        db.execSQL(
            """
            CREATE TABLE IF NOT EXISTS $TABLE_LEARNED_RITUALS (
                ritual_id TEXT PRIMARY KEY,
                trigger_type TEXT NOT NULL,
                trigger_signature TEXT NOT NULL UNIQUE,
                trigger_context_enc TEXT NOT NULL,
                phrase_enc TEXT NOT NULL,
                action_payload_enc TEXT NOT NULL,
                target_platform TEXT NOT NULL DEFAULT 'AUTO_SMART',
                status TEXT NOT NULL DEFAULT 'ACTIVE',
                confidence REAL NOT NULL DEFAULT 0.90,
                exception_tags_enc TEXT NOT NULL DEFAULT '',
                execution_count INTEGER NOT NULL DEFAULT 0,
                skip_count INTEGER NOT NULL DEFAULT 0,
                cooldown_until_ms INTEGER NOT NULL DEFAULT 0,
                last_triggered_at_ms INTEGER NOT NULL DEFAULT 0,
                updated_at_ms INTEGER NOT NULL,
                created_at_ms INTEGER NOT NULL
            )
            """.trimIndent()
        )

        db.execSQL(
            """
            CREATE TABLE IF NOT EXISTS $TABLE_LIVING_TASTE_GRAPH (
                taste_id TEXT PRIMARY KEY,
                category TEXT NOT NULL,
                context_tag TEXT NOT NULL DEFAULT 'general',
                item_label_enc TEXT NOT NULL,
                supersedes_id TEXT NOT NULL DEFAULT '',
                is_core_favorite INTEGER NOT NULL DEFAULT 0,
                half_life_days REAL NOT NULL DEFAULT 21.0,
                initial_weight REAL NOT NULL DEFAULT 1.0,
                last_reinforced_ms INTEGER NOT NULL,
                created_at_ms INTEGER NOT NULL
            )
            """.trimIndent()
        )

        db.execSQL(
            """
            CREATE TABLE IF NOT EXISTS $TABLE_PATTERN_OBSERVATIONS (
                pattern_id TEXT PRIMARY KEY,
                pattern_signature TEXT NOT NULL UNIQUE,
                category TEXT NOT NULL,
                summary_enc TEXT NOT NULL,
                session_count INTEGER NOT NULL DEFAULT 1,
                proposal_status TEXT NOT NULL DEFAULT 'OBSERVING',
                last_observed_ms INTEGER NOT NULL,
                declined_cooldown_until_ms INTEGER NOT NULL DEFAULT 0,
                created_at_ms INTEGER NOT NULL
            )
            """.trimIndent()
        )

        db.execSQL(
            """
            CREATE TABLE IF NOT EXISTS $TABLE_OPINION_EVOLUTION_DELTAS (
                id INTEGER PRIMARY KEY AUTOINCREMENT,
                topic_key TEXT NOT NULL,
                prev_stance_enc TEXT NOT NULL,
                evolved_stance_enc TEXT NOT NULL,
                reason_enc TEXT NOT NULL DEFAULT '',
                conviction_after INTEGER NOT NULL DEFAULT 70,
                created_at_ms INTEGER NOT NULL
            )
            """.trimIndent()
        )
    }

    private fun readExistingColumns(db: SQLiteDatabase, tableName: String): Set<String> {
        val cols = HashSet<String>()
        db.rawQuery("PRAGMA table_info($tableName)", null).use { c ->
            val nameIdx = c.getColumnIndex("name")
            while (c.moveToNext()) {
                val colName = if (nameIdx >= 0) c.getString(nameIdx) else c.getString(1)
                if (!colName.isNullOrBlank()) {
                    cols.add(colName.lowercase(Locale.ROOT))
                }
            }
        }
        return cols
    }

    private fun ensureHistorySchemaColumns(db: SQLiteDatabase) {
        val existing = readExistingColumns(db, TABLE_AUTO_REPLY_HISTORY)
        val requiredColumns = listOf(
            "draft_id" to "TEXT NOT NULL DEFAULT ''",
            "sbn_key" to "TEXT NOT NULL DEFAULT ''",
            "message_fingerprint" to "TEXT NOT NULL DEFAULT ''",
            "sender_key" to "TEXT NOT NULL DEFAULT ''",
            "generated_reply_enc" to "TEXT NOT NULL DEFAULT ''",
            "skip_reason" to "TEXT NOT NULL DEFAULT ''",
            "decision" to "TEXT NOT NULL DEFAULT 'AUTO_SEND'",
            "decision_status" to "TEXT NOT NULL DEFAULT 'SKIPPED'",
            "confidence" to "REAL NOT NULL DEFAULT 0.85",
            "risk_flags" to "TEXT NOT NULL DEFAULT 'NONE'",
            "triage_reason" to "TEXT NOT NULL DEFAULT ''",
            "reply_source" to "TEXT NOT NULL DEFAULT ''",
            "fallback_reason" to "TEXT NOT NULL DEFAULT ''",
            "matched_status" to "TEXT NOT NULL DEFAULT ''",
            "active_persona_status" to "TEXT NOT NULL DEFAULT ''",
            "situational_tag" to "TEXT NOT NULL DEFAULT ''"
        )
        for ((columnName, ddlSpec) in requiredColumns) {
            if (columnName.lowercase(Locale.ROOT) !in existing) {
                db.execSQL("ALTER TABLE $TABLE_AUTO_REPLY_HISTORY ADD COLUMN $columnName $ddlSpec")
            }
        }
    }

    private fun ensurePendingFollowUpsSchemaColumns(db: SQLiteDatabase) {
        val existing = readExistingColumns(db, TABLE_PENDING_FOLLOW_UPS)
        val requiredColumns = listOf(
            "source_message_id" to "TEXT NOT NULL DEFAULT ''",
            "source_origin" to "TEXT NOT NULL DEFAULT 'incoming'",
            "timing_type" to "TEXT NOT NULL DEFAULT 'UNTIMED'",
            "trigger_at_millis" to "INTEGER",
            "reminder_status" to "TEXT NOT NULL DEFAULT 'PENDING'",
            "snooze_count" to "INTEGER NOT NULL DEFAULT 0",
            "intent_fingerprint" to "TEXT NOT NULL DEFAULT ''"
        )
        for ((columnName, ddlSpec) in requiredColumns) {
            if (columnName.lowercase(Locale.ROOT) !in existing) {
                db.execSQL("ALTER TABLE $TABLE_PENDING_FOLLOW_UPS ADD COLUMN $columnName $ddlSpec")
            }
        }
    }

    private fun backfillLegacyFollowUpColumns(db: SQLiteDatabase) {
        runCatching {
            db.execSQL(
                """
                UPDATE $TABLE_PENDING_FOLLOW_UPS
                SET reminder_status = 'RESOLVED'
                WHERE resolved != 0 AND (reminder_status IS NULL OR reminder_status = 'PENDING' OR TRIM(reminder_status) = '')
                """.trimIndent()
            )
        }
        runCatching {
            db.execSQL(
                """
                UPDATE $TABLE_PENDING_FOLLOW_UPS
                SET timing_type = CASE
                    WHEN trigger_at_millis IS NOT NULL AND trigger_at_millis > 0 THEN 'TIMED'
                    ELSE 'UNTIMED'
                END
                WHERE timing_type IS NULL OR TRIM(timing_type) = ''
                """.trimIndent()
            )
        }
    }

    private fun ensureSharedSlangSchemaColumns(db: SQLiteDatabase) {
        val existing = readExistingColumns(db, TABLE_SHARED_SLANG_VAULT)
        if ("phrase_enc" !in existing) {
            runCatching {
                db.execSQL("ALTER TABLE $TABLE_SHARED_SLANG_VAULT ADD COLUMN phrase_enc TEXT NOT NULL DEFAULT ''")
            }
        }
    }

    internal fun ensureFriendlyBetsV22SchemaColumns(db: SQLiteDatabase) {
        if (db.isReadOnly) return
        db.execSQL(
            """
            CREATE TABLE IF NOT EXISTS $TABLE_FRIENDLY_BETS (
                id TEXT PRIMARY KEY,
                bet_id TEXT NOT NULL DEFAULT '',
                topic_enc TEXT NOT NULL DEFAULT '',
                jarvis_prediction_enc TEXT NOT NULL DEFAULT '',
                user_stance_enc TEXT NOT NULL DEFAULT '',
                fun_stake_enc TEXT NOT NULL DEFAULT '',
                bet_summary_enc TEXT NOT NULL,
                target_check_time_ms INTEGER NOT NULL,
                check_after_ms INTEGER NOT NULL DEFAULT 0,
                status TEXT NOT NULL DEFAULT 'ACTIVE',
                created_at INTEGER NOT NULL
            )
            """.trimIndent()
        )
        val existing = readExistingColumns(db, TABLE_FRIENDLY_BETS)
        val requiredColumns = listOf(
            "bet_id" to "TEXT NOT NULL DEFAULT ''",
            "topic_enc" to "TEXT NOT NULL DEFAULT ''",
            "jarvis_prediction_enc" to "TEXT NOT NULL DEFAULT ''",
            "user_stance_enc" to "TEXT NOT NULL DEFAULT ''",
            "fun_stake_enc" to "TEXT NOT NULL DEFAULT ''",
            "check_after_ms" to "INTEGER NOT NULL DEFAULT 0"
        )
        for ((columnName, ddlSpec) in requiredColumns) {
            if (columnName.lowercase(Locale.ROOT) !in existing) {
                db.execSQL("ALTER TABLE $TABLE_FRIENDLY_BETS ADD COLUMN $columnName $ddlSpec")
            }
        }
        runCatching {
            db.execSQL(
                "UPDATE $TABLE_FRIENDLY_BETS SET bet_id = id WHERE bet_id IS NULL OR TRIM(bet_id) = ''"
            )
        }
        runCatching {
            db.execSQL(
                "UPDATE $TABLE_FRIENDLY_BETS SET check_after_ms = target_check_time_ms WHERE check_after_ms <= 0 AND target_check_time_ms > 0"
            )
        }
    }

    internal fun ensureLayer7V23SchemaColumns(db: SQLiteDatabase) {
        if (db.isReadOnly) return
        db.execSQL(
            """
            CREATE TABLE IF NOT EXISTS $TABLE_LEARNED_RITUALS (
                ritual_id TEXT PRIMARY KEY,
                trigger_type TEXT NOT NULL,
                trigger_signature TEXT NOT NULL UNIQUE,
                trigger_context_enc TEXT NOT NULL,
                phrase_enc TEXT NOT NULL,
                action_payload_enc TEXT NOT NULL,
                target_platform TEXT NOT NULL DEFAULT 'AUTO_SMART',
                status TEXT NOT NULL DEFAULT 'ACTIVE',
                confidence REAL NOT NULL DEFAULT 0.90,
                exception_tags_enc TEXT NOT NULL DEFAULT '',
                execution_count INTEGER NOT NULL DEFAULT 0,
                skip_count INTEGER NOT NULL DEFAULT 0,
                cooldown_until_ms INTEGER NOT NULL DEFAULT 0,
                last_triggered_at_ms INTEGER NOT NULL DEFAULT 0,
                updated_at_ms INTEGER NOT NULL,
                created_at_ms INTEGER NOT NULL
            )
            """.trimIndent()
        )
        val existingRituals = readExistingColumns(db, TABLE_LEARNED_RITUALS)
        listOf(
            "trigger_type" to "TEXT NOT NULL DEFAULT 'CONTEXT'",
            "trigger_signature" to "TEXT NOT NULL DEFAULT ''",
            "trigger_context_enc" to "TEXT NOT NULL DEFAULT ''",
            "phrase_enc" to "TEXT NOT NULL DEFAULT ''",
            "action_payload_enc" to "TEXT NOT NULL DEFAULT ''",
            "target_platform" to "TEXT NOT NULL DEFAULT 'AUTO_SMART'",
            "status" to "TEXT NOT NULL DEFAULT 'ACTIVE'",
            "confidence" to "REAL NOT NULL DEFAULT 0.90",
            "exception_tags_enc" to "TEXT NOT NULL DEFAULT ''",
            "execution_count" to "INTEGER NOT NULL DEFAULT 0",
            "skip_count" to "INTEGER NOT NULL DEFAULT 0",
            "cooldown_until_ms" to "INTEGER NOT NULL DEFAULT 0",
            "last_triggered_at_ms" to "INTEGER NOT NULL DEFAULT 0",
            "updated_at_ms" to "INTEGER NOT NULL DEFAULT 0",
            "created_at_ms" to "INTEGER NOT NULL DEFAULT 0"
        ).forEach { (col, ddl) ->
            if (col.lowercase(Locale.ROOT) !in existingRituals) {
                db.execSQL("ALTER TABLE $TABLE_LEARNED_RITUALS ADD COLUMN $col $ddl")
            }
        }

        db.execSQL(
            """
            CREATE TABLE IF NOT EXISTS $TABLE_LIVING_TASTE_GRAPH (
                taste_id TEXT PRIMARY KEY,
                category TEXT NOT NULL,
                context_tag TEXT NOT NULL DEFAULT 'general',
                item_label_enc TEXT NOT NULL,
                supersedes_id TEXT NOT NULL DEFAULT '',
                is_core_favorite INTEGER NOT NULL DEFAULT 0,
                half_life_days REAL NOT NULL DEFAULT 21.0,
                initial_weight REAL NOT NULL DEFAULT 1.0,
                last_reinforced_ms INTEGER NOT NULL,
                created_at_ms INTEGER NOT NULL
            )
            """.trimIndent()
        )
        val existingTastes = readExistingColumns(db, TABLE_LIVING_TASTE_GRAPH)
        listOf(
            "category" to "TEXT NOT NULL DEFAULT 'general'",
            "context_tag" to "TEXT NOT NULL DEFAULT 'general'",
            "item_label_enc" to "TEXT NOT NULL DEFAULT ''",
            "supersedes_id" to "TEXT NOT NULL DEFAULT ''",
            "is_core_favorite" to "INTEGER NOT NULL DEFAULT 0",
            "half_life_days" to "REAL NOT NULL DEFAULT 21.0",
            "initial_weight" to "REAL NOT NULL DEFAULT 1.0",
            "last_reinforced_ms" to "INTEGER NOT NULL DEFAULT 0",
            "created_at_ms" to "INTEGER NOT NULL DEFAULT 0"
        ).forEach { (col, ddl) ->
            if (col.lowercase(Locale.ROOT) !in existingTastes) {
                db.execSQL("ALTER TABLE $TABLE_LIVING_TASTE_GRAPH ADD COLUMN $col $ddl")
            }
        }

        db.execSQL(
            """
            CREATE TABLE IF NOT EXISTS $TABLE_PATTERN_OBSERVATIONS (
                pattern_id TEXT PRIMARY KEY,
                pattern_signature TEXT NOT NULL UNIQUE,
                category TEXT NOT NULL,
                summary_enc TEXT NOT NULL,
                session_count INTEGER NOT NULL DEFAULT 1,
                proposal_status TEXT NOT NULL DEFAULT 'OBSERVING',
                last_observed_ms INTEGER NOT NULL,
                declined_cooldown_until_ms INTEGER NOT NULL DEFAULT 0,
                created_at_ms INTEGER NOT NULL
            )
            """.trimIndent()
        )
        val existingPatterns = readExistingColumns(db, TABLE_PATTERN_OBSERVATIONS)
        listOf(
            "pattern_signature" to "TEXT NOT NULL DEFAULT ''",
            "category" to "TEXT NOT NULL DEFAULT 'general'",
            "summary_enc" to "TEXT NOT NULL DEFAULT ''",
            "session_count" to "INTEGER NOT NULL DEFAULT 1",
            "proposal_status" to "TEXT NOT NULL DEFAULT 'OBSERVING'",
            "last_observed_ms" to "INTEGER NOT NULL DEFAULT 0",
            "declined_cooldown_until_ms" to "INTEGER NOT NULL DEFAULT 0",
            "created_at_ms" to "INTEGER NOT NULL DEFAULT 0"
        ).forEach { (col, ddl) ->
            if (col.lowercase(Locale.ROOT) !in existingPatterns) {
                db.execSQL("ALTER TABLE $TABLE_PATTERN_OBSERVATIONS ADD COLUMN $col $ddl")
            }
        }

        db.execSQL(
            """
            CREATE TABLE IF NOT EXISTS $TABLE_OPINION_EVOLUTION_DELTAS (
                id INTEGER PRIMARY KEY AUTOINCREMENT,
                topic_key TEXT NOT NULL,
                prev_stance_enc TEXT NOT NULL,
                evolved_stance_enc TEXT NOT NULL,
                reason_enc TEXT NOT NULL DEFAULT '',
                conviction_after INTEGER NOT NULL DEFAULT 70,
                created_at_ms INTEGER NOT NULL
            )
            """.trimIndent()
        )
    }

    @Volatile
    private var supplementalSchemaEnsured = false

    internal fun ensureDurableEvictedTurnsTableLocked(db: SQLiteDatabase) {
        if (db.isReadOnly) return
        db.execSQL(
            """
            CREATE TABLE IF NOT EXISTS $TABLE_DURABLE_EVICTED_TURNS (
                turn_id TEXT PRIMARY KEY,
                surface TEXT NOT NULL,
                role TEXT NOT NULL,
                text_enc TEXT NOT NULL,
                timestamp_ms INTEGER NOT NULL,
                rolled_up INTEGER NOT NULL DEFAULT 0
            )
            """.trimIndent()
        )
        db.execSQL("CREATE INDEX IF NOT EXISTS idx_evicted_turns_pending ON $TABLE_DURABLE_EVICTED_TURNS(rolled_up, timestamp_ms ASC)")
    }

    internal fun ensureSupplementalPhase3SchemaLocked(db: SQLiteDatabase) {
        if (supplementalSchemaEnsured || db.isReadOnly) return
        createCoreTablesIfMissing(db)
        ensureHistorySchemaColumns(db)
        ensurePendingFollowUpsSchemaColumns(db)
        ensureSharedSlangSchemaColumns(db)
        ensureFriendlyBetsV22SchemaColumns(db)
        ensureLayer7V23SchemaColumns(db)
        ensureDurableEvictedTurnsTableLocked(db)
        backfillLegacyFollowUpColumns(db)
        runCatching {
            db.execSQL("CREATE INDEX IF NOT EXISTS idx_follow_ups_open_ts ON $TABLE_PENDING_FOLLOW_UPS(resolved, created_at_ms DESC)")
            db.execSQL("CREATE INDEX IF NOT EXISTS $IDX_FOLLOW_UPS_SCHEDULE ON $TABLE_PENDING_FOLLOW_UPS(reminder_status, timing_type, trigger_at_millis)")
            db.execSQL("CREATE INDEX IF NOT EXISTS $IDX_FOLLOW_UPS_SOURCE_MSG ON $TABLE_PENDING_FOLLOW_UPS(source_message_id)")
            db.execSQL("CREATE INDEX IF NOT EXISTS $IDX_FOLLOW_UPS_SENDER_FP ON $TABLE_PENDING_FOLLOW_UPS(sender_key, intent_fingerprint, resolved)")
            db.execSQL("CREATE INDEX IF NOT EXISTS $IDX_EPISODIC_SALIENCE ON $TABLE_EPISODIC_MEMORIES(salience_score DESC, created_at_ms DESC)")
            db.execSQL("CREATE INDEX IF NOT EXISTS $IDX_EPISODIC_MENTIONED ON $TABLE_EPISODIC_MEMORIES(last_mentioned_at_ms DESC)")
            db.execSQL("CREATE INDEX IF NOT EXISTS $IDX_CHECKIN_TOPIC_TS ON $TABLE_PROACTIVE_CHECKIN_HISTORY(topic_hash, timestamp_ms DESC)")
            db.execSQL("CREATE INDEX IF NOT EXISTS $IDX_CHECKIN_TS ON $TABLE_PROACTIVE_CHECKIN_HISTORY(timestamp_ms DESC)")
            db.execSQL("CREATE INDEX IF NOT EXISTS $IDX_PROMISES_GAGS_ELIGIBLE ON $TABLE_BROKEN_PROMISES_AND_GAGS(times_used, cooldown_until_ms, expires_at_ms)")
            db.execSQL("CREATE INDEX IF NOT EXISTS $IDX_CURIOSITY_QUEUE_ACTIVE ON $TABLE_CURIOSITY_QUEUE(consumed, expires_at_ms)")
            db.execSQL("CREATE INDEX IF NOT EXISTS $IDX_IMPRINTS_LINKED_MEM ON $TABLE_EMOTIONAL_MEMORY_IMPRINTS(linked_memory_id)")
            db.execSQL("CREATE INDEX IF NOT EXISTS $IDX_IMPRINTS_TENSION_TS ON $TABLE_EMOTIONAL_MEMORY_IMPRINTS(unresolved_tension, followed_up_at_ms, created_at_ms DESC)")
            db.execSQL("CREATE INDEX IF NOT EXISTS $IDX_SLANG_APPROVED ON $TABLE_SHARED_SLANG_VAULT(approved, usage_count DESC)")
            db.execSQL("CREATE INDEX IF NOT EXISTS $IDX_LORE_LAUGHS ON $TABLE_LORE_VAULT(laugh_trigger_count DESC, last_referenced_at ASC)")
            db.execSQL("CREATE INDEX IF NOT EXISTS $IDX_DAYDREAM_ACTIVE ON $TABLE_DAYDREAM_SPARKS(consumed, expires_at)")
            db.execSQL("CREATE INDEX IF NOT EXISTS $IDX_STORY_ARCS_STATUS ON $TABLE_ACTIVE_STORY_ARCS(status, updated_at DESC)")
            db.execSQL("CREATE INDEX IF NOT EXISTS $IDX_BETS_STATUS ON $TABLE_FRIENDLY_BETS(status, created_at DESC)")
            db.execSQL("CREATE INDEX IF NOT EXISTS $IDX_BETS_CHECK_AFTER ON $TABLE_FRIENDLY_BETS(status, check_after_ms ASC)")
            db.execSQL("CREATE INDEX IF NOT EXISTS $IDX_MUTUAL_GROWTH_TS ON $TABLE_MUTUAL_GROWTH_LOG(last_mentioned_at_ms ASC, created_at_ms DESC)")
            db.execSQL("CREATE INDEX IF NOT EXISTS $IDX_EVOLUTION_LOG_TS ON $TABLE_SELF_EVOLUTION_LOG(acknowledged, created_at_ms DESC)")
            db.execSQL("CREATE INDEX IF NOT EXISTS $IDX_OPINIONS_CONVICTION ON $TABLE_COMPANION_OPINIONS_VAULT(conviction_score DESC, last_debated_at_ms ASC)")
            db.execSQL("CREATE INDEX IF NOT EXISTS $IDX_PARKED_THREADS_ACTIVE ON $TABLE_PARKED_CONVERSATION_THREADS(resumed, expires_at_ms DESC)")
            db.execSQL("CREATE INDEX IF NOT EXISTS $IDX_FRIENDSHIP_CHAPTERS_TS ON $TABLE_FRIENDSHIP_CHAPTERS(created_at_ms DESC)")
            db.execSQL("CREATE INDEX IF NOT EXISTS idx_evicted_turns_pending ON $TABLE_DURABLE_EVICTED_TURNS(rolled_up, timestamp_ms ASC)")
            db.execSQL("CREATE INDEX IF NOT EXISTS $IDX_PC_SKILLS_KEY ON $TABLE_PC_LEARNED_SKILLS(normalized_key, last_used_at_ms DESC)")
            db.execSQL("CREATE INDEX IF NOT EXISTS $IDX_PC_AUDIT_TS ON $TABLE_PC_ACTION_AUDIT_LOG(created_at_ms DESC)")
            db.execSQL("CREATE INDEX IF NOT EXISTS $IDX_PC_AUDIT_CAP ON $TABLE_PC_ACTION_AUDIT_LOG(capability_id, outcome_status)")
            db.execSQL("CREATE INDEX IF NOT EXISTS $IDX_ANTI_REP_SLOT_TS ON $TABLE_ANTI_REPETITION_LEDGER(slot_type, created_at_ms DESC, id DESC)")
            db.execSQL("CREATE INDEX IF NOT EXISTS $IDX_INNER_REFLECTIONS_ACTIVE ON $TABLE_INNER_WORLD_REFLECTIONS(surfaced, expires_at_ms DESC, novelty_score DESC)")
            db.execSQL("CREATE INDEX IF NOT EXISTS $IDX_INNER_DISCOVERIES_ACTIVE ON $TABLE_INNER_WORLD_DISCOVERIES(surfaced, expires_at_ms DESC, created_at_ms DESC)")
            db.execSQL("CREATE INDEX IF NOT EXISTS $IDX_LEARNED_RITUALS_SIG ON $TABLE_LEARNED_RITUALS(trigger_signature)")
            db.execSQL("CREATE INDEX IF NOT EXISTS $IDX_LEARNED_RITUALS_STATUS ON $TABLE_LEARNED_RITUALS(status, confidence DESC, updated_at_ms DESC)")
            db.execSQL("CREATE INDEX IF NOT EXISTS $IDX_LIVING_TASTE_CAT_WEIGHT ON $TABLE_LIVING_TASTE_GRAPH(category, context_tag, last_reinforced_ms DESC)")
            db.execSQL("CREATE INDEX IF NOT EXISTS $IDX_PATTERN_OBS_STATUS_SIG ON $TABLE_PATTERN_OBSERVATIONS(proposal_status, session_count DESC, last_observed_ms DESC)")
            db.execSQL("CREATE INDEX IF NOT EXISTS $IDX_OPINION_EVO_DELTAS_TS ON $TABLE_OPINION_EVOLUTION_DELTAS(created_at_ms DESC, id DESC)")
        }
        supplementalSchemaEnsured = true
    }

    private fun backfillLegacyHistoryColumns(db: SQLiteDatabase) {
        // Normalize legacy `decision_status` and `matched_status` non-destructively
        runCatching {
            db.execSQL(
                """
                UPDATE $TABLE_AUTO_REPLY_HISTORY
                SET decision_status = CASE
                    WHEN LOWER(status) IN ('auto_sent', 'approved_sent', 'sent') THEN 'SENT'
                    WHEN LOWER(status) IN ('queued_draft', 'draft', 'held_draft') THEN 'HELD_DRAFT'
                    ELSE 'SKIPPED'
                END
                WHERE decision_status IS NULL
                   OR TRIM(decision_status) = ''
                   OR (LOWER(status) IN ('auto_sent', 'approved_sent', 'sent') AND decision_status != 'SENT')
                   OR (LOWER(status) IN ('queued_draft', 'draft', 'held_draft') AND decision_status != 'HELD_DRAFT')
                """.trimIndent()
            )
        }
        runCatching {
            db.execSQL(
                """
                UPDATE $TABLE_AUTO_REPLY_HISTORY
                SET matched_status = status
                WHERE matched_status IS NULL OR TRIM(matched_status) = ''
                """.trimIndent()
            )
        }
        // Backfill normalized `sender_key` for legacy rows without exposing raw plaintext in index keys
        runCatching {
            val updates = mutableListOf<Pair<String, String>>()
            db.rawQuery(
                "SELECT event_key, sender_name_enc FROM $TABLE_AUTO_REPLY_HISTORY WHERE sender_key IS NULL OR TRIM(sender_key) = '' LIMIT $MAX_HISTORY_ROWS",
                null
            ).use { c ->
                while (c.moveToNext()) {
                    val eventKey = c.getString(0)?.trim().orEmpty()
                    val senderEnc = c.getString(1).orEmpty()
                    if (eventKey.isNotEmpty()) {
                        val key = normalizeContactRuleKey(decryptField(senderEnc))
                        if (key.isNotEmpty()) {
                            updates.add(eventKey to key)
                        }
                    }
                }
            }
            if (updates.isNotEmpty()) {
                val cv = ContentValues(1)
                for ((eventKey, senderKey) in updates) {
                    cv.clear()
                    cv.put("sender_key", senderKey)
                    db.update(TABLE_AUTO_REPLY_HISTORY, cv, "event_key = ?", arrayOf(eventKey))
                }
            }
        }
    }

    private fun ensureHistoryIndexes(db: SQLiteDatabase, forceRecreate: Boolean = false) {
        if (forceRecreate) {
            for (indexName in HISTORY_INDEX_NAMES) {
                runCatching { db.execSQL("DROP INDEX IF EXISTS $indexName") }
            }
        }
        db.execSQL("CREATE INDEX IF NOT EXISTS $IDX_HISTORY_TS ON $TABLE_AUTO_REPLY_HISTORY(timestamp_ms DESC)")
        db.execSQL("CREATE INDEX IF NOT EXISTS $IDX_HISTORY_SENDER_KEY ON $TABLE_AUTO_REPLY_HISTORY(sender_key, timestamp_ms DESC)")
        db.execSQL("CREATE INDEX IF NOT EXISTS $IDX_HISTORY_PACKAGE ON $TABLE_AUTO_REPLY_HISTORY(package_name, timestamp_ms DESC)")
        db.execSQL("CREATE INDEX IF NOT EXISTS $IDX_HISTORY_DECISION ON $TABLE_AUTO_REPLY_HISTORY(decision_status, timestamp_ms DESC)")
        db.execSQL("CREATE INDEX IF NOT EXISTS $IDX_HISTORY_FP ON $TABLE_AUTO_REPLY_HISTORY(message_fingerprint)")
    }

    private fun ensureAllIndexes(db: SQLiteDatabase) {
        ensureHistoryIndexes(db, forceRecreate = false)
        db.execSQL("CREATE INDEX IF NOT EXISTS idx_msg_fingerprints_ts ON $TABLE_MESSAGE_FINGERPRINTS(updated_at_ms DESC)")
        db.execSQL("CREATE INDEX IF NOT EXISTS idx_thread_turns_lookup ON $TABLE_THREAD_TURNS(thread_key, timestamp_ms DESC)")
        db.execSQL("CREATE INDEX IF NOT EXISTS idx_briefing_unbriefed_ts ON $TABLE_ACTIVITY_BRIEFING(is_briefed_voice, timestamp_ms DESC)")
        db.execSQL("CREATE INDEX IF NOT EXISTS idx_briefing_ts ON $TABLE_ACTIVITY_BRIEFING(timestamp_ms DESC)")
        db.execSQL("CREATE INDEX IF NOT EXISTS idx_follow_ups_open_ts ON $TABLE_PENDING_FOLLOW_UPS(resolved, created_at_ms DESC)")
        db.execSQL("CREATE INDEX IF NOT EXISTS $IDX_FOLLOW_UPS_SCHEDULE ON $TABLE_PENDING_FOLLOW_UPS(reminder_status, timing_type, trigger_at_millis)")
        db.execSQL("CREATE INDEX IF NOT EXISTS $IDX_FOLLOW_UPS_SOURCE_MSG ON $TABLE_PENDING_FOLLOW_UPS(source_message_id)")
        db.execSQL("CREATE INDEX IF NOT EXISTS $IDX_FOLLOW_UPS_SENDER_FP ON $TABLE_PENDING_FOLLOW_UPS(sender_key, intent_fingerprint, resolved)")
        db.execSQL("CREATE INDEX IF NOT EXISTS $IDX_EPISODIC_SALIENCE ON $TABLE_EPISODIC_MEMORIES(salience_score DESC, created_at_ms DESC)")
        db.execSQL("CREATE INDEX IF NOT EXISTS $IDX_EPISODIC_MENTIONED ON $TABLE_EPISODIC_MEMORIES(last_mentioned_at_ms DESC)")
        db.execSQL("CREATE INDEX IF NOT EXISTS $IDX_CHECKIN_TOPIC_TS ON $TABLE_PROACTIVE_CHECKIN_HISTORY(topic_hash, timestamp_ms DESC)")
        db.execSQL("CREATE INDEX IF NOT EXISTS $IDX_CHECKIN_TS ON $TABLE_PROACTIVE_CHECKIN_HISTORY(timestamp_ms DESC)")
        db.execSQL("CREATE INDEX IF NOT EXISTS $IDX_PROMISES_GAGS_ELIGIBLE ON $TABLE_BROKEN_PROMISES_AND_GAGS(times_used, cooldown_until_ms, expires_at_ms)")
        db.execSQL("CREATE INDEX IF NOT EXISTS $IDX_CURIOSITY_QUEUE_ACTIVE ON $TABLE_CURIOSITY_QUEUE(consumed, expires_at_ms)")
        db.execSQL("CREATE INDEX IF NOT EXISTS $IDX_IMPRINTS_LINKED_MEM ON $TABLE_EMOTIONAL_MEMORY_IMPRINTS(linked_memory_id)")
        db.execSQL("CREATE INDEX IF NOT EXISTS $IDX_IMPRINTS_TENSION_TS ON $TABLE_EMOTIONAL_MEMORY_IMPRINTS(unresolved_tension, followed_up_at_ms, created_at_ms DESC)")
        db.execSQL("CREATE INDEX IF NOT EXISTS $IDX_SLANG_APPROVED ON $TABLE_SHARED_SLANG_VAULT(approved, usage_count DESC)")
        db.execSQL("CREATE INDEX IF NOT EXISTS $IDX_LORE_LAUGHS ON $TABLE_LORE_VAULT(laugh_trigger_count DESC, last_referenced_at ASC)")
        db.execSQL("CREATE INDEX IF NOT EXISTS $IDX_DAYDREAM_ACTIVE ON $TABLE_DAYDREAM_SPARKS(consumed, expires_at)")
        db.execSQL("CREATE INDEX IF NOT EXISTS $IDX_STORY_ARCS_STATUS ON $TABLE_ACTIVE_STORY_ARCS(status, updated_at DESC)")
        db.execSQL("CREATE INDEX IF NOT EXISTS $IDX_BETS_STATUS ON $TABLE_FRIENDLY_BETS(status, created_at DESC)")
        db.execSQL("CREATE INDEX IF NOT EXISTS $IDX_BETS_CHECK_AFTER ON $TABLE_FRIENDLY_BETS(status, check_after_ms ASC)")
        db.execSQL("CREATE INDEX IF NOT EXISTS $IDX_MUTUAL_GROWTH_TS ON $TABLE_MUTUAL_GROWTH_LOG(last_mentioned_at_ms ASC, created_at_ms DESC)")
        db.execSQL("CREATE INDEX IF NOT EXISTS $IDX_EVOLUTION_LOG_TS ON $TABLE_SELF_EVOLUTION_LOG(acknowledged, created_at_ms DESC)")
        db.execSQL("CREATE INDEX IF NOT EXISTS $IDX_OPINIONS_CONVICTION ON $TABLE_COMPANION_OPINIONS_VAULT(conviction_score DESC, last_debated_at_ms ASC)")
        db.execSQL("CREATE INDEX IF NOT EXISTS $IDX_PARKED_THREADS_ACTIVE ON $TABLE_PARKED_CONVERSATION_THREADS(resumed, expires_at_ms DESC)")
        db.execSQL("CREATE INDEX IF NOT EXISTS $IDX_FRIENDSHIP_CHAPTERS_TS ON $TABLE_FRIENDSHIP_CHAPTERS(created_at_ms DESC)")
        db.execSQL("CREATE INDEX IF NOT EXISTS idx_evicted_turns_pending ON $TABLE_DURABLE_EVICTED_TURNS(rolled_up, timestamp_ms ASC)")
        db.execSQL("CREATE INDEX IF NOT EXISTS $IDX_PC_SKILLS_KEY ON $TABLE_PC_LEARNED_SKILLS(normalized_key, last_used_at_ms DESC)")
        db.execSQL("CREATE INDEX IF NOT EXISTS $IDX_PC_AUDIT_TS ON $TABLE_PC_ACTION_AUDIT_LOG(created_at_ms DESC)")
        db.execSQL("CREATE INDEX IF NOT EXISTS $IDX_PC_AUDIT_CAP ON $TABLE_PC_ACTION_AUDIT_LOG(capability_id, outcome_status)")
        db.execSQL("CREATE INDEX IF NOT EXISTS $IDX_ANTI_REP_SLOT_TS ON $TABLE_ANTI_REPETITION_LEDGER(slot_type, created_at_ms DESC, id DESC)")
        db.execSQL("CREATE INDEX IF NOT EXISTS $IDX_INNER_REFLECTIONS_ACTIVE ON $TABLE_INNER_WORLD_REFLECTIONS(surfaced, expires_at_ms DESC, novelty_score DESC)")
        db.execSQL("CREATE INDEX IF NOT EXISTS $IDX_INNER_DISCOVERIES_ACTIVE ON $TABLE_INNER_WORLD_DISCOVERIES(surfaced, expires_at_ms DESC, created_at_ms DESC)")
        db.execSQL("CREATE INDEX IF NOT EXISTS $IDX_LEARNED_RITUALS_SIG ON $TABLE_LEARNED_RITUALS(trigger_signature)")
        db.execSQL("CREATE INDEX IF NOT EXISTS $IDX_LEARNED_RITUALS_STATUS ON $TABLE_LEARNED_RITUALS(status, confidence DESC, updated_at_ms DESC)")
        db.execSQL("CREATE INDEX IF NOT EXISTS $IDX_LIVING_TASTE_CAT_WEIGHT ON $TABLE_LIVING_TASTE_GRAPH(category, context_tag, last_reinforced_ms DESC)")
        db.execSQL("CREATE INDEX IF NOT EXISTS $IDX_PATTERN_OBS_STATUS_SIG ON $TABLE_PATTERN_OBSERVATIONS(proposal_status, session_count DESC, last_observed_ms DESC)")
    }

    @Synchronized
    fun getHistoryIndexNames(): Set<String> {
        val out = LinkedHashSet<String>()
        readableDatabase.rawQuery("PRAGMA index_list($TABLE_AUTO_REPLY_HISTORY)", null).use { c ->
            val nameIdx = c.getColumnIndex("name")
            while (c.moveToNext()) {
                val idxName = if (nameIdx >= 0) c.getString(nameIdx) else c.getString(1)
                if (!idxName.isNullOrBlank()) {
                    out.add(idxName)
                }
            }
        }
        return out
    }

    /**
     * Safely verifies and repairs ONLY the auto-reply history schema and indexes.
     * Never touches `JarvisVaultDatabase` (Memory Bank, Contacts, Chats) or `JarvisSettingsStore` (API Key).
     */
    @Synchronized
    fun verifyAndRepairHistoryIndexes(forceRecreateIndexes: Boolean = false): AutoReplyIndexRecoveryResult {
        try {
            val db = writableDatabase
            createCoreTablesIfMissing(db)
            ensureHistorySchemaColumns(db)
            backfillLegacyHistoryColumns(db)
            val existingIndexes = readHistoryIndexesLocked(db)
            val missingAny = HISTORY_INDEX_NAMES.any { it !in existingIndexes }
            if (forceRecreateIndexes || missingAny) {
                ensureHistoryIndexes(db, forceRecreate = forceRecreateIndexes)
            }
            runCatching { db.execSQL("REINDEX $TABLE_AUTO_REPLY_HISTORY") }
            // Verify index usability with an ordered probe query
            db.rawQuery(
                "SELECT event_key, decision_status FROM $TABLE_AUTO_REPLY_HISTORY ORDER BY timestamp_ms DESC LIMIT 1",
                null
            ).use { it.moveToFirst() }
            if (!keepSimulatedFailureAfterRepair) {
                simulatedHistoryReadFailure = null
            }
            return AutoReplyIndexRecoveryResult(
                success = true,
                repairedSilently = !forceRecreateIndexes,
                rebuiltStore = false,
                message = "Auto-reply history indexes verified and rebuilt cleanly."
            )
        } catch (corrupt: SQLiteDatabaseCorruptException) {
            Log.e(TAG, "Auto-reply SQLite corruption detected during index verification", corrupt)
            return recoverCorruptedHistoryStoreIsolated(corrupt)
        } catch (t: Throwable) {
            Log.e(TAG, "Auto-reply index verification failed (${t.javaClass.simpleName}): ${t.message}", t)
            return recoverCorruptedHistoryStoreIsolated(t)
        }
    }

    /**
     * Explicit user-triggered "Rebuild History Index" action:
     * drops and recreates all auto-reply history indexes + runs REINDEX, with isolated corruption fallback.
     */
    @Synchronized
    fun rebuildHistoryIndexOnly(): AutoReplyIndexRecoveryResult {
        keepSimulatedFailureAfterRepair = false
        simulatedHistoryReadFailure = null
        return verifyAndRepairHistoryIndexes(forceRecreateIndexes = true)
    }

    private fun readHistoryIndexesLocked(db: SQLiteDatabase): Set<String> {
        val out = HashSet<String>()
        db.rawQuery("PRAGMA index_list($TABLE_AUTO_REPLY_HISTORY)", null).use { c ->
            val nameIdx = c.getColumnIndex("name")
            while (c.moveToNext()) {
                val idxName = if (nameIdx >= 0) c.getString(nameIdx) else c.getString(1)
                if (!idxName.isNullOrBlank()) out.add(idxName)
            }
        }
        return out
    }

    /**
     * Last-resort isolated recovery when SQLite index/table corruption prevents normal reads.
     * Step 1: Salvage readable rows, drop & recreate ONLY `autonomous_reply_history` and its indexes.
     * Step 2: Only if the isolated auto-reply DB file itself cannot open (`SQLiteDatabaseCorruptException`),
     *         delete ONLY `jarvis_autonomous_calls_encrypted.db` (never Vault/Contacts/Memory/API Key).
     */
    private fun recoverCorruptedHistoryStoreIsolated(cause: Throwable): AutoReplyIndexRecoveryResult {
        val diagnostic = "${cause.javaClass.simpleName}: ${cause.message.orEmpty().take(120)}"
        try {
            val db = writableDatabase
            val salvaged = mutableListOf<IncomingChatNotification>()
            runCatching {
                db.rawQuery("SELECT * FROM $TABLE_AUTO_REPLY_HISTORY LIMIT $MAX_HISTORY_ROWS", null).use { c ->
                    while (c.moveToNext()) {
                        runCatching { readHistoryRow(c) }.getOrNull()?.let { salvaged.add(it) }
                    }
                }
            }
            db.runSafeWriteTransaction {
                for (indexName in HISTORY_INDEX_NAMES) {
                    runCatching { db.execSQL("DROP INDEX IF EXISTS $indexName") }
                }
                db.execSQL("DROP TABLE IF EXISTS $TABLE_AUTO_REPLY_HISTORY")
                createCoreTablesIfMissing(db)
                ensureHistorySchemaColumns(db)
                ensureAllIndexes(db)
            }
            for (row in salvaged) {
                runCatching { upsertAutoReplyHistory(row) }
            }
            if (!keepSimulatedFailureAfterRepair) {
                simulatedHistoryReadFailure = null
            }
            Log.w(TAG, "Recovered auto-reply history table in isolation (salvaged ${salvaged.size} rows).")
            return AutoReplyIndexRecoveryResult(
                success = true,
                repairedSilently = false,
                rebuiltStore = true,
                salvagedRowCount = salvaged.size,
                message = "Rebuilt auto-reply history index (${salvaged.size} entries preserved).",
                errorDiagnostic = diagnostic
            )
        } catch (tableErr: Throwable) {
            Log.e(TAG, "Table-level recovery failed; recreating isolated auto-reply DB file only", tableErr)
            return try {
                runCatching { close() }
                supplementalSchemaEnsured = false
                val dbFile = appContext.getDatabasePath(DB_NAME)
                val deleted = appContext.deleteDatabase(DB_NAME)
                if (!deleted && dbFile.exists()) {
                    runCatching { dbFile.delete() }
                }
                runCatching { File("${dbFile.path}-wal").delete() }
                runCatching { File("${dbFile.path}-shm").delete() }
                runCatching { File("${dbFile.path}-journal").delete() }
                // Re-open fresh isolated auto-reply store
                val freshDb = writableDatabase
                createCoreTablesIfMissing(freshDb)
                ensureHistorySchemaColumns(freshDb)
                ensureDurableEvictedTurnsTableLocked(freshDb)
                ensureAllIndexes(freshDb)
                if (!keepSimulatedFailureAfterRepair) {
                    simulatedHistoryReadFailure = null
                }
                AutoReplyIndexRecoveryResult(
                    success = true,
                    repairedSilently = false,
                    rebuiltStore = true,
                    salvagedRowCount = 0,
                    message = "Recreated isolated auto-reply history store cleanly.",
                    errorDiagnostic = diagnostic
                )
            } catch (fatal: Throwable) {
                Log.e(TAG, "Isolated auto-reply DB recovery failed", fatal)
                AutoReplyIndexRecoveryResult(
                    success = false,
                    repairedSilently = false,
                    rebuiltStore = false,
                    message = "Unable to rebuild auto-reply history index.",
                    errorDiagnostic = "${fatal.javaClass.simpleName}: ${fatal.message.orEmpty().take(120)}"
                )
            }
        }
    }

    @Synchronized
    fun clearAllData() {
        ensureSupplementalPhase3SchemaLocked(writableDatabase)
        ensureDurableEvictedTurnsTableLocked(writableDatabase)
        writableDatabase.runSafeWriteTransaction {
            writableDatabase.delete(TABLE_AUTO_REPLY_HISTORY, null, null)
            writableDatabase.delete(TABLE_THREAD_TURNS, null, null)
            writableDatabase.delete(TABLE_CONTACT_RULES, null, null)
            writableDatabase.delete(TABLE_ACTIVITY_BRIEFING, null, null)
            writableDatabase.delete(TABLE_MESSAGE_FINGERPRINTS, null, null)
            writableDatabase.delete(TABLE_PENDING_FOLLOW_UPS, null, null)
            writableDatabase.delete(TABLE_EPISODIC_MEMORIES, null, null)
            writableDatabase.delete(TABLE_PROACTIVE_CHECKIN_HISTORY, null, null)
            writableDatabase.delete(TABLE_COMPANION_BOND_STATE, null, null)
            writableDatabase.delete(TABLE_BROKEN_PROMISES_AND_GAGS, null, null)
            writableDatabase.delete(TABLE_CURIOSITY_QUEUE, null, null)
            writableDatabase.delete(TABLE_JARVIS_AFFECTIVE_STATE, null, null)
            writableDatabase.delete(TABLE_EMOTIONAL_MEMORY_IMPRINTS, null, null)
            writableDatabase.delete(TABLE_SHARED_SLANG_VAULT, null, null)
            writableDatabase.delete(TABLE_LORE_VAULT, null, null)
            writableDatabase.delete(TABLE_DAYDREAM_SPARKS, null, null)
            writableDatabase.delete(TABLE_ACTIVE_STORY_ARCS, null, null)
            writableDatabase.delete(TABLE_FRIENDLY_BETS, null, null)
            writableDatabase.delete(TABLE_RHYTHM_PATTERNS, null, null)
            writableDatabase.delete(TABLE_MUTUAL_GROWTH_LOG, null, null)
            writableDatabase.delete(TABLE_SELF_IDENTITY_MANIFEST, null, null)
            writableDatabase.delete(TABLE_SELF_EVOLUTION_LOG, null, null)
            writableDatabase.delete(TABLE_COMPANION_OPINIONS_VAULT, null, null)
            writableDatabase.delete(TABLE_PARKED_CONVERSATION_THREADS, null, null)
            writableDatabase.delete(TABLE_PERSONALITY_CALIBRATION_WEIGHTS, null, null)
            writableDatabase.delete(TABLE_FRIENDSHIP_CHAPTERS, null, null)
            writableDatabase.delete(TABLE_DURABLE_EVICTED_TURNS, null, null)
            writableDatabase.delete(TABLE_PC_LEARNED_SKILLS, null, null)
            writableDatabase.delete(TABLE_PC_ACTION_AUDIT_LOG, null, null)
            writableDatabase.delete(TABLE_PC_TUNNEL_CREDENTIALS, null, null)
            writableDatabase.delete(TABLE_PC_SYNC_DEDUP_LEDGER, null, null)
            writableDatabase.delete(TABLE_ANTI_REPETITION_LEDGER, null, null)
            writableDatabase.delete(TABLE_INNER_WORLD_REFLECTIONS, null, null)
            writableDatabase.delete(TABLE_INNER_WORLD_DISCOVERIES, null, null)
            writableDatabase.delete(TABLE_LEARNED_RITUALS, null, null)
            writableDatabase.delete(TABLE_LIVING_TASTE_GRAPH, null, null)
            writableDatabase.delete(TABLE_PATTERN_OBSERVATIONS, null, null)
            writableDatabase.delete(TABLE_OPINION_EVOLUTION_DELTAS, null, null)
        }
    }

    @Synchronized
    fun upsertAutoReplyHistory(event: IncomingChatNotification) {
        ensureSupplementalPhase3SchemaLocked(writableDatabase)
        val cleanSbnKey = event.key.trim().ifEmpty {
            "${event.packageName}|${event.senderName}|${event.timestampMs}"
        }
        val cleanDraftId = event.id.trim().ifEmpty { UUID.randomUUID().toString() }
        val cleanFingerprint = event.messageFingerprint.trim().ifEmpty {
            JarvisNotificationListenerService.computeMessageFingerprint(
                packageName = event.packageName,
                senderName = event.senderName,
                messageText = event.messageText
            )
        }
        val cleanSenderKey = event.senderKey.trim().ifEmpty {
            normalizeContactRuleKey(event.senderName)
        }
        val statusBasedDecision = when (event.status.trim().lowercase(Locale.ROOT)) {
            "auto_sent", "approved_sent", "sent" -> AutoReplyDecisionStatus.SENT
            "queued_draft", "draft", "held_draft" -> AutoReplyDecisionStatus.HELD_DRAFT
            "skipped", "failed" -> AutoReplyDecisionStatus.SKIPPED
            else -> null
        }
        val resolvedDecisionStatus = (statusBasedDecision ?: AutoReplyDecisionStatus.fromWireOrLegacy(
            decisionStatus = event.decisionStatus,
            legacyStatus = event.status,
            legacyDecision = event.decision,
            autoReplied = event.autoReplied
        )).wireValue
        val cleanMatchedStatus = event.matchedStatus.trim().ifEmpty { event.status }
        val riskFlagsWire = event.riskFlags.filter { it.isNotBlank() }.joinToString(",").ifEmpty { "NONE" }
        val values = ContentValues().apply {
            put("event_key", cleanDraftId)
            put("draft_id", cleanDraftId)
            put("sbn_key", cleanSbnKey)
            put("message_fingerprint", cleanFingerprint)
            put("sender_key", cleanSenderKey)
            put("package_name", event.packageName)
            put("app_label", event.appLabel)
            put("sender_name_enc", encryptField(event.senderName))
            put("message_text_enc", encryptField(event.messageText))
            put("generated_reply_enc", encryptField(event.generatedReply))
            put("timestamp_ms", event.timestampMs)
            put("has_direct_reply", if (event.hasDirectRemoteReply) 1 else 0)
            put("auto_replied", if (event.autoReplied) 1 else 0)
            put("status", event.status)
            put("intent", event.intent)
            put("urgency", event.urgency)
            put("relationship", event.relationship)
            put("language", event.language)
            put("skip_reason", event.skipReason)
            put("decision", event.decision)
            put("decision_status", resolvedDecisionStatus)
            put("confidence", event.confidence.toDouble())
            put("risk_flags", riskFlagsWire)
            put("triage_reason", event.triageReason)
            put("reply_source", event.replySource)
            put("fallback_reason", event.fallbackReason)
            put("matched_status", cleanMatchedStatus)
            put("active_persona_status", event.activePersonaStatus.trim())
            put("situational_tag", event.situationalTag.trim())
        }
        try {
            writableDatabase.insertWithOnConflict(
                TABLE_AUTO_REPLY_HISTORY,
                null,
                values,
                SQLiteDatabase.CONFLICT_REPLACE
            )
        } catch (err: SQLiteException) {
            Log.e(TAG, "upsertAutoReplyHistory failed (${err.javaClass.simpleName}); running isolated repair & single retry", err)
            val repaired = verifyAndRepairHistoryIndexes(forceRecreateIndexes = true)
            if (repaired.success) {
                writableDatabase.insertWithOnConflict(
                    TABLE_AUTO_REPLY_HISTORY,
                    null,
                    values,
                    SQLiteDatabase.CONFLICT_REPLACE
                )
            } else {
                throw err
            }
        }
        runCatching {
            writableDatabase.execSQL(
                """
                DELETE FROM $TABLE_AUTO_REPLY_HISTORY
                WHERE event_key NOT IN (
                    SELECT event_key FROM $TABLE_AUTO_REPLY_HISTORY
                    ORDER BY timestamp_ms DESC LIMIT $MAX_HISTORY_ROWS
                )
                """.trimIndent()
            )
        }
    }

    @Synchronized
    fun getRecentAutoReplyHistory(limit: Int = 50): List<IncomingChatNotification> {
        val safeLimit = limit.coerceIn(1, MAX_HISTORY_ROWS)
        return getAutoReplyHistoryPage(
            limit = safeLimit,
            offset = 0,
            filter = AutoReplyHistoryFilter.ALL,
            allowSilentRepair = true
        ).items
    }

    /**
     * Paginated, indexed query for the Msgs tab (default 100 entries/page, up to 300 persisted rows).
     * Automatically performs silent index repair + single retry if a SQLite/index exception occurs.
     */
    @Synchronized
    fun getAutoReplyHistoryPage(
        limit: Int = DEFAULT_HISTORY_PAGE_SIZE,
        offset: Int = 0,
        filter: AutoReplyHistoryFilter = AutoReplyHistoryFilter.ALL,
        allowSilentRepair: Boolean = true
    ): AutoReplyHistoryPage {
        val safeLimit = limit.coerceIn(1, MAX_HISTORY_ROWS)
        val safeOffset = offset.coerceAtLeast(0)
        return try {
            queryHistoryPageInternal(safeLimit, safeOffset, filter, recoveredSilently = false)
        } catch (corrupt: SQLiteDatabaseCorruptException) {
            Log.e(TAG, "Auto-reply history DB corrupt (${corrupt.message}); attempting isolated recovery", corrupt)
            if (!allowSilentRepair) {
                throw corrupt
            }
            val repair = recoverCorruptedHistoryStoreIsolated(corrupt)
            if (!repair.success) {
                throw corrupt
            }
            queryHistoryPageInternal(safeLimit, safeOffset, filter, recoveredSilently = true)
        } catch (err: Throwable) {
            Log.e(TAG, "Auto-reply history query failed (${err.javaClass.simpleName}): ${com.jarvis.assistant.privacy.SecretLogRedactor.redact(err.message)}", err)
            if (!allowSilentRepair) {
                throw err
            }
            val repair = verifyAndRepairHistoryIndexes(forceRecreateIndexes = true)
            if (!repair.success) {
                throw err
            }
            // Single automatic retry after silent index repair
            queryHistoryPageInternal(safeLimit, safeOffset, filter, recoveredSilently = true)
        }
    }

    private fun queryHistoryPageInternal(
        safeLimit: Int,
        safeOffset: Int,
        filter: AutoReplyHistoryFilter,
        recoveredSilently: Boolean
    ): AutoReplyHistoryPage {
        simulatedHistoryReadFailure?.let { injected ->
            if (!keepSimulatedFailureAfterRepair) {
                simulatedHistoryReadFailure = null
            }
            throw injected
        }

        val db = readableDatabase
        ensureSupplementalPhase3SchemaLocked(writableDatabase)
        val counts = queryHistoryCountsLocked(db)
        val filterStatus = filter.decisionStatus?.wireValue
        val selection = if (filterStatus != null) "decision_status = ?" else null
        val selectionArgs = if (filterStatus != null) arrayOf(filterStatus) else null
        val list = mutableListOf<IncomingChatNotification>()
        val limitClause = if (safeOffset > 0) "$safeOffset,$safeLimit" else safeLimit.toString()

        val cursor = db.query(
            TABLE_AUTO_REPLY_HISTORY,
            null,
            selection,
            selectionArgs,
            null,
            null,
            "timestamp_ms DESC",
            limitClause
        )
        cursor.use { c ->
            while (c.moveToNext()) {
                list.add(readHistoryRow(c))
            }
        }
        val totalForFilter = counts.countFor(filter)
        val hasMore = (safeOffset + list.size) < totalForFilter
        return AutoReplyHistoryPage(
            items = list,
            totalForFilter = totalForFilter,
            counts = counts,
            offset = safeOffset,
            pageSize = safeLimit,
            hasMore = hasMore,
            recoveredSilently = recoveredSilently
        )
    }

    private fun queryHistoryCountsLocked(db: SQLiteDatabase): AutoReplyHistoryCounts {
        var sent = 0
        var drafts = 0
        var skipped = 0
        db.rawQuery(
            "SELECT decision_status, COUNT(*) FROM $TABLE_AUTO_REPLY_HISTORY GROUP BY decision_status",
            null
        ).use { c ->
            while (c.moveToNext()) {
                val status = c.getString(0)?.trim()?.uppercase(Locale.ROOT).orEmpty()
                val count = c.getInt(1).coerceAtLeast(0)
                when (status) {
                    AutoReplyDecisionStatus.SENT.wireValue -> sent += count
                    AutoReplyDecisionStatus.HELD_DRAFT.wireValue -> drafts += count
                    else -> skipped += count
                }
            }
        }
        return AutoReplyHistoryCounts(
            total = sent + drafts + skipped,
            sent = sent,
            drafts = drafts,
            skipped = skipped
        )
    }

    private fun readHistoryRow(c: android.database.Cursor): IncomingChatNotification {
        val draftIdIdx = c.getColumnIndex("draft_id")
        val sbnKeyIdx = c.getColumnIndex("sbn_key")
        val fpIdx = c.getColumnIndex("message_fingerprint")
        val senderKeyIdx = c.getColumnIndex("sender_key")
        val decisionIdx = c.getColumnIndex("decision")
        val decisionStatusIdx = c.getColumnIndex("decision_status")
        val confidenceIdx = c.getColumnIndex("confidence")
        val riskFlagsIdx = c.getColumnIndex("risk_flags")
        val triageReasonIdx = c.getColumnIndex("triage_reason")
        val replySourceIdx = c.getColumnIndex("reply_source")
        val fallbackReasonIdx = c.getColumnIndex("fallback_reason")
        val matchedStatusIdx = c.getColumnIndex("matched_status")
        val personaStatusIdx = c.getColumnIndex("active_persona_status")
        val situationalTagIdx = c.getColumnIndex("situational_tag")

        val storedEventKey = c.getString(c.getColumnIndexOrThrow("event_key"))
        val storedDraftId = if (draftIdIdx >= 0) c.getString(draftIdIdx).orEmpty().trim() else ""
        val storedSbnKey = if (sbnKeyIdx >= 0) c.getString(sbnKeyIdx).orEmpty().trim() else ""
        val storedFp = if (fpIdx >= 0) c.getString(fpIdx).orEmpty().trim() else ""
        val pkg = c.getString(c.getColumnIndexOrThrow("package_name"))
        val sender = decryptField(c.getString(c.getColumnIndexOrThrow("sender_name_enc")))
        val msg = decryptField(c.getString(c.getColumnIndexOrThrow("message_text_enc")))
        val rawStatus = c.getString(c.getColumnIndexOrThrow("status")) ?: "received"
        val autoReplied = c.getInt(c.getColumnIndexOrThrow("auto_replied")) != 0
        val rawDecision = if (decisionIdx >= 0) c.getString(decisionIdx) ?: "AUTO_SEND" else "AUTO_SEND"
        val rawDecisionStatus = if (decisionStatusIdx >= 0) c.getString(decisionStatusIdx) else null
        val resolvedDecisionStatus = AutoReplyDecisionStatus.fromWireOrLegacy(
            decisionStatus = rawDecisionStatus,
            legacyStatus = rawStatus,
            legacyDecision = rawDecision,
            autoReplied = autoReplied
        ).wireValue
        val storedSenderKey = if (senderKeyIdx >= 0) c.getString(senderKeyIdx).orEmpty().trim() else ""
        val storedMatchedStatus = if (matchedStatusIdx >= 0) c.getString(matchedStatusIdx).orEmpty().trim() else ""
        val storedPersonaStatus = if (personaStatusIdx >= 0) c.getString(personaStatusIdx).orEmpty().trim() else ""
        val storedSituationalTag = if (situationalTagIdx >= 0) c.getString(situationalTagIdx).orEmpty().trim() else ""
        val rawFlags = if (riskFlagsIdx >= 0) c.getString(riskFlagsIdx).orEmpty() else "NONE"
        val parsedFlags = rawFlags.split(',')
            .map { it.trim() }
            .filter { it.isNotEmpty() && !it.equals("NONE", ignoreCase = true) }

        return IncomingChatNotification(
            key = storedSbnKey.ifEmpty { storedEventKey },
            packageName = pkg,
            appLabel = c.getString(c.getColumnIndexOrThrow("app_label")),
            senderName = sender,
            messageText = msg,
            timestampMs = c.getLong(c.getColumnIndexOrThrow("timestamp_ms")),
            hasDirectRemoteReply = c.getInt(c.getColumnIndexOrThrow("has_direct_reply")) != 0,
            autoReplied = autoReplied,
            generatedReply = decryptField(c.getString(c.getColumnIndexOrThrow("generated_reply_enc"))),
            status = rawStatus,
            intent = c.getString(c.getColumnIndexOrThrow("intent")) ?: "",
            urgency = c.getString(c.getColumnIndexOrThrow("urgency")) ?: "normal",
            relationship = c.getString(c.getColumnIndexOrThrow("relationship")) ?: "unknown",
            language = c.getString(c.getColumnIndexOrThrow("language")) ?: "hinglish",
            skipReason = c.getString(c.getColumnIndexOrThrow("skip_reason")) ?: "",
            decision = rawDecision,
            confidence = if (confidenceIdx >= 0) c.getFloat(confidenceIdx) else 0.85f,
            riskFlags = parsedFlags,
            triageReason = if (triageReasonIdx >= 0) c.getString(triageReasonIdx) ?: "" else "",
            id = storedDraftId.ifEmpty { storedEventKey },
            messageFingerprint = storedFp.ifEmpty {
                JarvisNotificationListenerService.computeMessageFingerprint(pkg, sender, msg)
            },
            replySource = if (replySourceIdx >= 0) c.getString(replySourceIdx) ?: "" else "",
            fallbackReason = if (fallbackReasonIdx >= 0) c.getString(fallbackReasonIdx) ?: "" else "",
            senderKey = storedSenderKey.ifEmpty { normalizeContactRuleKey(sender) },
            decisionStatus = resolvedDecisionStatus,
            matchedStatus = storedMatchedStatus.ifEmpty { rawStatus },
            activePersonaStatus = storedPersonaStatus,
            situationalTag = storedSituationalTag
        )
    }

    @Synchronized
    fun markMessageFingerprintState(
        fingerprint: String,
        state: String,
        nowMs: Long = System.currentTimeMillis()
    ) {
        val cleanFp = fingerprint.trim()
        if (cleanFp.isEmpty()) return
        val values = ContentValues().apply {
            put("fingerprint", cleanFp)
            put("state", state.trim().uppercase(Locale.ROOT))
            put("updated_at_ms", nowMs)
        }
        writableDatabase.insertWithOnConflict(
            TABLE_MESSAGE_FINGERPRINTS,
            null,
            values,
            SQLiteDatabase.CONFLICT_REPLACE
        )
        runCatching {
            val cutoff = nowMs - FINGERPRINT_TTL_MS
            writableDatabase.delete(
                TABLE_MESSAGE_FINGERPRINTS,
                "updated_at_ms < ?",
                arrayOf(cutoff.toString())
            )
            writableDatabase.execSQL(
                """
                DELETE FROM $TABLE_MESSAGE_FINGERPRINTS
                WHERE fingerprint NOT IN (
                    SELECT fingerprint FROM $TABLE_MESSAGE_FINGERPRINTS
                    ORDER BY updated_at_ms DESC LIMIT $MAX_FINGERPRINT_ROWS
                )
                """.trimIndent()
            )
        }
    }

    @Synchronized
    fun getMessageFingerprintState(fingerprint: String): String? {
        val cleanFp = fingerprint.trim()
        if (cleanFp.isEmpty()) return null
        val cursor = readableDatabase.query(
            TABLE_MESSAGE_FINGERPRINTS,
            arrayOf("state"),
            "fingerprint = ?",
            arrayOf(cleanFp),
            null,
            null,
            null,
            "1"
        )
        cursor.use { c ->
            return if (c.moveToFirst()) c.getString(0)?.trim()?.uppercase(Locale.ROOT) else null
        }
    }

    @Synchronized
    fun isMessageFingerprintHandled(fingerprint: String): Boolean {
        val st = getMessageFingerprintState(fingerprint) ?: return false
        return st == "DISMISSED" || st == "SENT"
    }

    @Synchronized
    fun getAllHandledFingerprints(): Map<String, String> {
        val out = LinkedHashMap<String, String>()
        val cursor = readableDatabase.query(
            TABLE_MESSAGE_FINGERPRINTS,
            arrayOf("fingerprint", "state"),
            null,
            null,
            null,
            null,
            "updated_at_ms DESC",
            MAX_FINGERPRINT_ROWS.toString()
        )
        cursor.use { c ->
            while (c.moveToNext()) {
                val fp = c.getString(0)?.trim().orEmpty()
                val st = c.getString(1)?.trim()?.uppercase(Locale.ROOT).orEmpty()
                if (fp.isNotEmpty() && (st == "DISMISSED" || st == "SENT")) {
                    out[fp] = st
                }
            }
        }
        return out
    }

    @Synchronized
    fun markDraftDismissed(
        draftIdOrKey: String,
        fingerprint: String = "",
        nowMs: Long = System.currentTimeMillis()
    ): Int {
        val cleanId = draftIdOrKey.trim()
        val cleanFp = fingerprint.trim()
        if (cleanId.isEmpty() && cleanFp.isEmpty()) return 0
        val values = ContentValues().apply {
            put("status", "skipped")
            put("decision_status", AutoReplyDecisionStatus.SKIPPED.wireValue)
            put("matched_status", "skipped")
            put("skip_reason", "Dismissed by user")
        }
        val updatedRows = if (cleanFp.isNotEmpty() && cleanId.isNotEmpty()) {
            writableDatabase.update(
                TABLE_AUTO_REPLY_HISTORY,
                values,
                "(draft_id = ? OR event_key = ? OR sbn_key = ? OR message_fingerprint = ?) AND status = 'queued_draft'",
                arrayOf(cleanId, cleanId, cleanId, cleanFp)
            )
        } else if (cleanId.isNotEmpty()) {
            writableDatabase.update(
                TABLE_AUTO_REPLY_HISTORY,
                values,
                "(draft_id = ? OR event_key = ? OR sbn_key = ?) AND status = 'queued_draft'",
                arrayOf(cleanId, cleanId, cleanId)
            )
        } else {
            writableDatabase.update(
                TABLE_AUTO_REPLY_HISTORY,
                values,
                "message_fingerprint = ? AND status = 'queued_draft'",
                arrayOf(cleanFp)
            )
        }
        if (cleanFp.isNotEmpty()) {
            markMessageFingerprintState(cleanFp, "DISMISSED", nowMs)
        }
        return updatedRows
    }

    @Synchronized
    fun markAllPendingDraftsDismissed(nowMs: Long = System.currentTimeMillis()): List<IncomingChatNotification> {
        val pending = getRecentAutoReplyHistory(MAX_HISTORY_ROWS).filter { it.status == "queued_draft" }
        val values = ContentValues().apply {
            put("status", "skipped")
            put("decision_status", AutoReplyDecisionStatus.SKIPPED.wireValue)
            put("matched_status", "skipped")
            put("skip_reason", "Dismissed by user")
        }
        writableDatabase.runSafeWriteTransaction {
            writableDatabase.update(
                TABLE_AUTO_REPLY_HISTORY,
                values,
                "status = 'queued_draft'",
                null
            )
            for (draft in pending) {
                val fp = draft.messageFingerprint.trim().ifEmpty {
                    JarvisNotificationListenerService.computeMessageFingerprint(
                        draft.packageName,
                        draft.senderName,
                        draft.messageText
                    )
                }
                if (fp.isNotEmpty()) {
                    markMessageFingerprintState(fp, "DISMISSED", nowMs)
                }
            }
        }
        return pending
    }

    @Synchronized
    fun removePendingDraftsMatchingSent(
        fingerprint: String,
        sbnKey: String = "",
        nowMs: Long = System.currentTimeMillis()
    ): Int {
        val cleanFp = fingerprint.trim()
        val cleanSbn = sbnKey.trim()
        if (cleanFp.isEmpty() && cleanSbn.isEmpty()) return 0
        val values = ContentValues().apply {
            put("status", "skipped")
            put("decision_status", AutoReplyDecisionStatus.SKIPPED.wireValue)
            put("matched_status", "skipped")
            put("skip_reason", "Auto-cleared after reply sent")
        }
        val rows = when {
            cleanFp.isNotEmpty() && cleanSbn.isNotEmpty() -> writableDatabase.update(
                TABLE_AUTO_REPLY_HISTORY,
                values,
                "(message_fingerprint = ? OR sbn_key = ?) AND status = 'queued_draft'",
                arrayOf(cleanFp, cleanSbn)
            )
            cleanFp.isNotEmpty() -> writableDatabase.update(
                TABLE_AUTO_REPLY_HISTORY,
                values,
                "message_fingerprint = ? AND status = 'queued_draft'",
                arrayOf(cleanFp)
            )
            else -> writableDatabase.update(
                TABLE_AUTO_REPLY_HISTORY,
                values,
                "sbn_key = ? AND status = 'queued_draft'",
                arrayOf(cleanSbn)
            )
        }
        if (cleanFp.isNotEmpty()) {
            markMessageFingerprintState(cleanFp, "SENT", nowMs)
        }
        return rows
    }

    @Synchronized
    fun clearAutoReplyHistory() {
        writableDatabase.runSafeWriteTransaction {
            writableDatabase.delete(TABLE_AUTO_REPLY_HISTORY, null, null)
            writableDatabase.delete(TABLE_ACTIVITY_BRIEFING, null, null)
        }
    }

    // =========================================================================
    // Proactive Auto-Reply Activity & Briefing Store (AES-256-GCM + 7d/200 TTL)
    // =========================================================================

    @Synchronized
    fun recordAutoReplyOutcome(
        id: String,
        appPackage: String,
        appLabel: String,
        senderName: String,
        threadKey: String,
        incomingSnippet: String,
        sentReplyText: String,
        actionType: AutoReplyActivityActionType,
        timestampMs: Long = System.currentTimeMillis()
    ): AutoReplyActivityRecord {
        val cleanId = id.trim().ifEmpty {
            "${actionType.wireValue.lowercase(Locale.ROOT)}_${appPackage}_${timestampMs}"
        }
        val cleanPkg = appPackage.trim()
        val cleanLabel = appLabel.trim().ifEmpty { "Messages" }
        val cleanSender = senderName.trim().ifEmpty { "Unknown" }
        val cleanThread = threadKey.trim().ifEmpty { "$cleanPkg|$cleanSender" }
        val cleanIncoming = incomingSnippet.trim().take(240)
        val cleanReply = sentReplyText.trim().take(360)

        val values = ContentValues().apply {
            put("id", cleanId)
            put("app_package", cleanPkg)
            put("app_label", cleanLabel)
            put("sender_name_enc", encryptField(cleanSender))
            put("thread_key", cleanThread)
            put("incoming_snippet_enc", encryptField(cleanIncoming))
            put("sent_reply_text_enc", encryptField(cleanReply))
            put("action_type", actionType.wireValue)
            put("timestamp_ms", timestampMs)
            put("is_briefed_voice", 0)
            put("is_seen_ui", 0)
        }
        writableDatabase.insertWithOnConflict(
            TABLE_ACTIVITY_BRIEFING,
            null,
            values,
            SQLiteDatabase.CONFLICT_REPLACE
        )
        pruneActivityBriefingTable(nowMs = timestampMs)
        return AutoReplyActivityRecord(
            id = cleanId,
            appPackage = cleanPkg,
            appLabel = cleanLabel,
            senderName = cleanSender,
            threadKey = cleanThread,
            incomingSnippet = cleanIncoming,
            sentReplyText = cleanReply,
            actionType = actionType,
            timestampMs = timestampMs,
            isBriefedVoice = false,
            isSeenUi = false
        )
    }

    @Synchronized
    fun resolvePendingDraftOutcome(
        idOrThreadKey: String,
        approvedReply: String? = null,
        timestampMs: Long = System.currentTimeMillis()
    ) {
        val cleanKey = idOrThreadKey.trim()
        if (cleanKey.isEmpty()) return
        if (approvedReply != null) {
            val values = ContentValues().apply {
                put("action_type", AutoReplyActivityActionType.AUTO_SENT.wireValue)
                put("sent_reply_text_enc", encryptField(approvedReply.trim().take(360)))
                put("timestamp_ms", timestampMs)
                put("is_briefed_voice", 1)
                put("is_seen_ui", 1)
            }
            val updatedById = writableDatabase.update(
                TABLE_ACTIVITY_BRIEFING,
                values,
                "id = ?",
                arrayOf(cleanKey)
            )
            if (updatedById == 0) {
                writableDatabase.update(
                    TABLE_ACTIVITY_BRIEFING,
                    values,
                    "thread_key = ? AND action_type = ?",
                    arrayOf(cleanKey, AutoReplyActivityActionType.DRAFT_PENDING.wireValue)
                )
            }
        } else {
            val deletedById = writableDatabase.delete(
                TABLE_ACTIVITY_BRIEFING,
                "id = ? AND action_type = ?",
                arrayOf(cleanKey, AutoReplyActivityActionType.DRAFT_PENDING.wireValue)
            )
            if (deletedById == 0) {
                writableDatabase.delete(
                    TABLE_ACTIVITY_BRIEFING,
                    "thread_key = ? AND action_type = ?",
                    arrayOf(cleanKey, AutoReplyActivityActionType.DRAFT_PENDING.wireValue)
                )
            }
        }
    }

    @Synchronized
    fun getUnbriefedActivity(limit: Int = 15): UnbriefedActivitySummary {
        val safeLimit = limit.coerceIn(1, 50)
        val allUnbriefed = mutableListOf<AutoReplyActivityRecord>()
        val cursor = readableDatabase.query(
            TABLE_ACTIVITY_BRIEFING,
            null,
            "is_briefed_voice = 0",
            null,
            null,
            null,
            "timestamp_ms DESC",
            MAX_BRIEFING_ROWS.toString()
        )
        cursor.use { c ->
            while (c.moveToNext()) {
                allUnbriefed.add(readBriefingRow(c))
            }
        }
        if (allUnbriefed.isEmpty()) return UnbriefedActivitySummary()

        var autoSentCount = 0
        var draftPendingCount = 0
        val countsByApp = LinkedHashMap<String, Int>()
        val sendersByApp = LinkedHashMap<String, MutableList<String>>()
        for (rec in allUnbriefed) {
            if (rec.actionType == AutoReplyActivityActionType.AUTO_SENT) {
                autoSentCount++
            } else {
                draftPendingCount++
            }
            countsByApp[rec.appLabel] = (countsByApp[rec.appLabel] ?: 0) + 1
            val senderList = sendersByApp.getOrPut(rec.appLabel) { mutableListOf() }
            if (rec.senderName.isNotBlank() && senderList.none { it.equals(rec.senderName, ignoreCase = true) }) {
                senderList.add(rec.senderName)
            }
        }
        return UnbriefedActivitySummary(
            items = allUnbriefed.take(safeLimit),
            autoSentCount = autoSentCount,
            draftPendingCount = draftPendingCount,
            countsByApp = countsByApp,
            sendersByApp = sendersByApp.mapValues { it.value.toList() }
        )
    }

    @Synchronized
    fun getRecentAutoReplyLog(
        limit: Int = 50,
        appFilter: String? = null,
        contactOrAppFilter: String? = null,
        todayOnly: Boolean = false
    ): List<AutoReplyActivityRecord> {
        val safeLimit = limit.coerceIn(1, MAX_BRIEFING_ROWS)
        val cleanApp = appFilter?.trim().orEmpty()
        val cleanQuery = contactOrAppFilter?.trim().orEmpty()
        val startOfTodayMs = if (todayOnly) {
            Calendar.getInstance().apply {
                set(Calendar.HOUR_OF_DAY, 0)
                set(Calendar.MINUTE, 0)
                set(Calendar.SECOND, 0)
                set(Calendar.MILLISECOND, 0)
            }.timeInMillis
        } else {
            0L
        }

        val selectionParts = mutableListOf<String>()
        val selectionArgs = mutableListOf<String>()
        if (todayOnly) {
            selectionParts.add("timestamp_ms >= ?")
            selectionArgs.add(startOfTodayMs.toString())
        }
        if (cleanApp.isNotEmpty()) {
            selectionParts.add("(LOWER(app_label) LIKE ? OR LOWER(app_package) LIKE ?)")
            val like = "%${cleanApp.lowercase(Locale.ROOT)}%"
            selectionArgs.add(like)
            selectionArgs.add(like)
        }

        val results = mutableListOf<AutoReplyActivityRecord>()
        val queryLimit = if (cleanQuery.isNotEmpty()) MAX_BRIEFING_ROWS else safeLimit
        val cursor = readableDatabase.query(
            TABLE_ACTIVITY_BRIEFING,
            null,
            selectionParts.takeIf { it.isNotEmpty() }?.joinToString(" AND "),
            selectionArgs.takeIf { it.isNotEmpty() }?.toTypedArray(),
            null,
            null,
            "timestamp_ms DESC",
            queryLimit.toString()
        )
        cursor.use { c ->
            while (c.moveToNext()) {
                val rec = readBriefingRow(c)
                if (cleanQuery.isNotEmpty()) {
                    val q = cleanQuery.lowercase(Locale.ROOT)
                    val matches = rec.senderName.lowercase(Locale.ROOT).contains(q) ||
                        rec.appLabel.lowercase(Locale.ROOT).contains(q) ||
                        rec.appPackage.lowercase(Locale.ROOT).contains(q) ||
                        rec.incomingSnippet.lowercase(Locale.ROOT).contains(q) ||
                        rec.sentReplyText.lowercase(Locale.ROOT).contains(q)
                    if (!matches) continue
                }
                results.add(rec)
                if (results.size >= safeLimit) break
            }
        }
        return results
    }

    @Synchronized
    fun markItemsBriefed(ids: List<String>, markSeenUi: Boolean = false): Int {
        val cleanIds = ids.map { it.trim() }.filter { it.isNotEmpty() }.distinct()
        if (cleanIds.isEmpty()) return 0
        var updatedTotal = 0
        writableDatabase.runSafeWriteTransaction {
            val values = ContentValues().apply {
                put("is_briefed_voice", 1)
                if (markSeenUi) put("is_seen_ui", 1)
            }
            for (id in cleanIds) {
                updatedTotal += writableDatabase.update(
                    TABLE_ACTIVITY_BRIEFING,
                    values,
                    "id = ?",
                    arrayOf(id)
                )
            }
        }
        return updatedTotal
    }

    @Synchronized
    fun markAllBriefed(markSeenUi: Boolean = false): Int {
        val values = ContentValues().apply {
            put("is_briefed_voice", 1)
            if (markSeenUi) put("is_seen_ui", 1)
        }
        val where = if (markSeenUi) "is_briefed_voice = 0 OR is_seen_ui = 0" else "is_briefed_voice = 0"
        return writableDatabase.update(TABLE_ACTIVITY_BRIEFING, values, where, null)
    }

    @Synchronized
    fun markAllSeenAndBriefed(): Int = markAllBriefed(markSeenUi = true)

    private fun readBriefingRow(c: android.database.Cursor): AutoReplyActivityRecord {
        return AutoReplyActivityRecord(
            id = c.getString(c.getColumnIndexOrThrow("id")),
            appPackage = c.getString(c.getColumnIndexOrThrow("app_package")),
            appLabel = c.getString(c.getColumnIndexOrThrow("app_label")),
            senderName = decryptField(c.getString(c.getColumnIndexOrThrow("sender_name_enc"))),
            threadKey = c.getString(c.getColumnIndexOrThrow("thread_key")),
            incomingSnippet = decryptField(c.getString(c.getColumnIndexOrThrow("incoming_snippet_enc"))),
            sentReplyText = decryptField(c.getString(c.getColumnIndexOrThrow("sent_reply_text_enc"))),
            actionType = AutoReplyActivityActionType.fromWire(c.getString(c.getColumnIndexOrThrow("action_type"))),
            timestampMs = c.getLong(c.getColumnIndexOrThrow("timestamp_ms")),
            isBriefedVoice = c.getInt(c.getColumnIndexOrThrow("is_briefed_voice")) != 0,
            isSeenUi = c.getInt(c.getColumnIndexOrThrow("is_seen_ui")) != 0
        )
    }

    private fun pruneActivityBriefingTable(nowMs: Long = System.currentTimeMillis()) {
        val cutoffMs = nowMs - BRIEFING_TTL_MS
        runCatching {
            writableDatabase.delete(
                TABLE_ACTIVITY_BRIEFING,
                "timestamp_ms < ?",
                arrayOf(cutoffMs.toString())
            )
            writableDatabase.execSQL(
                """
                DELETE FROM $TABLE_ACTIVITY_BRIEFING
                WHERE id NOT IN (
                    SELECT id FROM $TABLE_ACTIVITY_BRIEFING
                    ORDER BY timestamp_ms DESC
                    LIMIT $MAX_BRIEFING_ROWS
                )
                """.trimIndent()
            )
        }
    }

    // =========================================================================
    // Persistent Multi-Turn Thread Memory (Rolling 12 Turns + 72h TTL Pruning)
    // =========================================================================

    @Synchronized
    fun appendThreadTurn(
        threadKey: String,
        senderRole: String,
        senderName: String,
        messageText: String,
        timestampMs: Long = System.currentTimeMillis()
    ) {
        val cleanThread = threadKey.trim()
        val cleanText = messageText.trim()
        if (cleanThread.isEmpty() || cleanText.isEmpty()) return

        // Avoid duplicating the exact same turn back-to-back
        val recent = getRecentThreadTurns(cleanThread, limit = 1)
        val last = recent.lastOrNull()
        if (last != null &&
            last.senderRole.equals(senderRole, ignoreCase = true) &&
            last.messageText == cleanText &&
            kotlin.math.abs(timestampMs - last.timestampMs) < 15_000L
        ) {
            return
        }

        val values = ContentValues().apply {
            put("thread_key", cleanThread)
            put("sender_role", senderRole.lowercase(Locale.ROOT))
            put("sender_name_enc", encryptField(senderName.trim()))
            put("message_text_enc", encryptField(cleanText))
            put("timestamp_ms", timestampMs)
        }
        writableDatabase.insert(TABLE_THREAD_TURNS, null, values)

        // Prune turns older than 72 hours and cap each thread at 12 turns
        val ttlCutoff = timestampMs - THREAD_TURN_TTL_MS
        runCatching {
            writableDatabase.delete(
                TABLE_THREAD_TURNS,
                "timestamp_ms < ?",
                arrayOf(ttlCutoff.toString())
            )
            writableDatabase.execSQL(
                """
                DELETE FROM $TABLE_THREAD_TURNS
                WHERE thread_key = ? AND id NOT IN (
                    SELECT id FROM $TABLE_THREAD_TURNS
                    WHERE thread_key = ?
                    ORDER BY timestamp_ms DESC, id DESC
                    LIMIT $MAX_TURNS_PER_THREAD
                )
                """.trimIndent(),
                arrayOf(cleanThread, cleanThread)
            )
        }
    }

    @Synchronized
    fun getRecentThreadTurns(threadKey: String, limit: Int = MAX_TURNS_PER_THREAD): List<ThreadConversationTurn> {
        val cleanThread = threadKey.trim()
        if (cleanThread.isEmpty()) return emptyList()
        val turns = mutableListOf<ThreadConversationTurn>()
        val cursor = readableDatabase.query(
            TABLE_THREAD_TURNS,
            null,
            "thread_key = ?",
            arrayOf(cleanThread),
            null,
            null,
            "timestamp_ms DESC, id DESC",
            limit.coerceIn(1, 24).toString()
        )
        cursor.use { c ->
            while (c.moveToNext()) {
                turns.add(
                    ThreadConversationTurn(
                        id = c.getLong(c.getColumnIndexOrThrow("id")),
                        threadKey = c.getString(c.getColumnIndexOrThrow("thread_key")),
                        senderRole = c.getString(c.getColumnIndexOrThrow("sender_role")) ?: "sender",
                        senderName = decryptField(c.getString(c.getColumnIndexOrThrow("sender_name_enc"))),
                        messageText = decryptField(c.getString(c.getColumnIndexOrThrow("message_text_enc"))),
                        timestampMs = c.getLong(c.getColumnIndexOrThrow("timestamp_ms"))
                    )
                )
            }
        }
        return turns.asReversed()
    }

    // =========================================================================
    // Per-Contact Auto-Reply Allow / Block Rules
    // =========================================================================

    @Synchronized
    fun upsertContactRule(displayName: String, ruleMode: ContactAutoReplyRuleMode): ContactAutoReplyRule? {
        val cleanName = displayName.trim()
        val key = normalizeContactRuleKey(cleanName)
        if (key.isEmpty()) return null
        val now = System.currentTimeMillis()
        val values = ContentValues().apply {
            put("contact_key", key)
            put("display_name_enc", encryptField(cleanName))
            put("rule_mode", ruleMode.wireValue)
            put("updated_at_ms", now)
        }
        writableDatabase.insertWithOnConflict(
            TABLE_CONTACT_RULES,
            null,
            values,
            SQLiteDatabase.CONFLICT_REPLACE
        )
        return ContactAutoReplyRule(
            contactKey = key,
            displayName = cleanName,
            ruleMode = ruleMode,
            updatedAtMs = now
        )
    }

    @Synchronized
    fun deleteContactRule(contactKeyOrName: String) {
        val key = normalizeContactRuleKey(contactKeyOrName)
        if (key.isEmpty()) return
        writableDatabase.delete(TABLE_CONTACT_RULES, "contact_key = ?", arrayOf(key))
    }

    @Synchronized
    fun getContactRules(): List<ContactAutoReplyRule> {
        val list = mutableListOf<ContactAutoReplyRule>()
        val cursor = readableDatabase.query(
            TABLE_CONTACT_RULES,
            null,
            null,
            null,
            null,
            null,
            "updated_at_ms DESC"
        )
        cursor.use { c ->
            while (c.moveToNext()) {
                val key = c.getString(c.getColumnIndexOrThrow("contact_key"))
                val name = decryptField(c.getString(c.getColumnIndexOrThrow("display_name_enc")))
                val mode = ContactAutoReplyRuleMode.fromWire(c.getString(c.getColumnIndexOrThrow("rule_mode")))
                val ts = c.getLong(c.getColumnIndexOrThrow("updated_at_ms"))
                list.add(
                    ContactAutoReplyRule(
                        contactKey = key,
                        displayName = name.ifBlank { key },
                        ruleMode = mode,
                        updatedAtMs = ts
                    )
                )
            }
        }
        return list
    }

    @Synchronized
    fun getRuleForSender(senderName: String): ContactAutoReplyRule? {
        val key = normalizeContactRuleKey(senderName)
        if (key.isEmpty()) return null
        val all = getContactRules()
        return all.firstOrNull { rule ->
            rule.contactKey == key ||
                (rule.contactKey.length >= 3 && (key.contains(rule.contactKey) || rule.contactKey.contains(key)))
        }
    }

    // =========================================================================
    // Extracted Pending Follow-Ups & Commitments (AES-256-GCM Encrypted, v14)
    // =========================================================================

    private fun readFollowUpCursorRow(c: android.database.Cursor): PendingFollowUp {
        val triggerIdx = c.getColumnIndex("trigger_at_millis")
        val triggerAt = if (triggerIdx >= 0 && !c.isNull(triggerIdx)) c.getLong(triggerIdx) else null
        val timingIdx = c.getColumnIndex("timing_type")
        val statusIdx = c.getColumnIndex("reminder_status")
        val srcMsgIdx = c.getColumnIndex("source_message_id")
        val srcOriginIdx = c.getColumnIndex("source_origin")
        val snoozeIdx = c.getColumnIndex("snooze_count")
        val fpIdx = c.getColumnIndex("intent_fingerprint")
        val resolved = c.getInt(c.getColumnIndexOrThrow("resolved")) != 0
        val parsedTiming = if (timingIdx >= 0) {
            CommitmentTimingType.fromWire(c.getString(timingIdx))
        } else {
            if (triggerAt != null && triggerAt > 0L) CommitmentTimingType.TIMED else CommitmentTimingType.UNTIMED
        }
        val parsedStatus = if (statusIdx >= 0) {
            CommitmentReminderStatus.fromWire(c.getString(statusIdx))
        } else {
            if (resolved) CommitmentReminderStatus.RESOLVED else CommitmentReminderStatus.PENDING
        }
        return PendingFollowUp(
            id = c.getString(c.getColumnIndexOrThrow("id")),
            senderName = decryptField(c.getString(c.getColumnIndexOrThrow("sender_name_enc"))),
            senderKey = c.getString(c.getColumnIndexOrThrow("sender_key")),
            appPackage = c.getString(c.getColumnIndexOrThrow("app_package")),
            appLabel = c.getString(c.getColumnIndexOrThrow("app_label")),
            summary = decryptField(c.getString(c.getColumnIndexOrThrow("summary_enc"))),
            dueHint = decryptField(c.getString(c.getColumnIndexOrThrow("due_hint_enc"))),
            urgency = c.getString(c.getColumnIndexOrThrow("urgency")) ?: "normal",
            createdAtMs = c.getLong(c.getColumnIndexOrThrow("created_at_ms")),
            resolved = resolved,
            sourceMessageId = if (srcMsgIdx >= 0) c.getString(srcMsgIdx).orEmpty() else "",
            sourceOrigin = if (srcOriginIdx >= 0) c.getString(srcOriginIdx).orEmpty().ifBlank { "incoming" } else "incoming",
            timingType = parsedTiming,
            triggerAtMillis = triggerAt,
            reminderStatus = parsedStatus,
            snoozeCount = if (snoozeIdx >= 0) c.getInt(snoozeIdx).coerceAtLeast(0) else 0,
            intentFingerprint = if (fpIdx >= 0) c.getString(fpIdx).orEmpty() else ""
        )
    }

    private fun urgencyRank(urgency: String): Int = when (urgency.trim().lowercase(Locale.ROOT)) {
        "emergency" -> 3
        "high" -> 2
        else -> 1
    }

    private fun mergeOrigins(existing: String, incoming: String): String {
        val a = existing.trim().lowercase(Locale.ROOT).ifEmpty { "incoming" }
        val b = incoming.trim().lowercase(Locale.ROOT).ifEmpty { "incoming" }
        return if (a == b) a else "both"
    }

    private fun pruneFollowUpsLocked() {
        runCatching {
            writableDatabase.execSQL(
                """
                DELETE FROM $TABLE_PENDING_FOLLOW_UPS
                WHERE id NOT IN (
                    SELECT id FROM $TABLE_PENDING_FOLLOW_UPS
                    ORDER BY
                        CASE WHEN resolved = 0 AND timing_type = 'TIMED' THEN 0 WHEN resolved = 0 THEN 1 ELSE 2 END ASC,
                        created_at_ms DESC
                    LIMIT $MAX_FOLLOW_UP_ROWS
                )
                """.trimIndent()
            )
        }
    }

    @Synchronized
    @JvmOverloads
    fun applyExtractedCommitment(
        senderName: String,
        appPackage: String,
        appLabel: String,
        commitment: ExtractedCommitment,
        createdAtMs: Long = System.currentTimeMillis(),
        sourceMessageId: String = "",
        id: String = UUID.randomUUID().toString()
    ): CommitmentMutationResult {
        ensureSupplementalPhase3SchemaLocked(writableDatabase)
        val cleanSender = senderName.trim().ifEmpty { "Contact" }
        val senderKey = normalizeContactRuleKey(cleanSender)
        val cleanPkg = appPackage.trim()
        val cleanApp = appLabel.trim().ifEmpty { "Messages" }
        val cleanSummary = commitment.summary.trim().take(180)
        val cleanDue = commitment.dueHint.trim().take(48)
        val cleanUrgency = commitment.urgency.trim().ifEmpty { "normal" }
        val cleanSourceMsgId = sourceMessageId.trim().take(128)
        val cleanOrigin = commitment.sourceOrigin.trim().ifEmpty { "incoming" }
        val fingerprint = commitment.intentFingerprint.trim().ifEmpty {
            CommitmentExtractor.buildIntentFingerprint(senderKey, commitment.categoryKey)
        }
        val effectiveTiming = if (commitment.triggerAtMillis != null && commitment.timingType == CommitmentTimingType.TIMED) {
            CommitmentTimingType.TIMED
        } else {
            CommitmentTimingType.UNTIMED
        }
        val effectiveTrigger = if (effectiveTiming == CommitmentTimingType.TIMED) commitment.triggerAtMillis else null

        val activeForSender = queryActiveFollowUpsForSenderLocked(senderKey)

        when (commitment.mutationAction) {
            CommitmentMutationAction.CANCEL -> {
                val matching = activeForSender.filter { candidate ->
                    candidate.intentFingerprint == fingerprint ||
                        (commitment.categoryKey.isNotBlank() &&
                            commitment.categoryKey != "any" &&
                            commitment.categoryKey != "followup" &&
                            (candidate.intentFingerprint.endsWith("|${commitment.categoryKey}") ||
                                candidate.intentFingerprint.contains(":${commitment.categoryKey}:")))
                }.ifEmpty {
                    activeForSender.take(1)
                }
                val cancelledIds = mutableListOf<String>()
                for (row in matching) {
                    val cv = ContentValues().apply {
                        put("resolved", 1)
                        put("reminder_status", CommitmentReminderStatus.CANCELLED.wireValue)
                    }
                    if (writableDatabase.update(TABLE_PENDING_FOLLOW_UPS, cv, "id = ?", arrayOf(row.id)) > 0) {
                        cancelledIds.add(row.id)
                    }
                }
                return CommitmentMutationResult(
                    action = CommitmentMutationAction.CANCEL,
                    followUp = null,
                    cancelledIds = cancelledIds,
                    mergedIntoExisting = cancelledIds.isNotEmpty()
                )
            }

            CommitmentMutationAction.RESCHEDULE -> {
                val target = activeForSender.firstOrNull { candidate ->
                    candidate.intentFingerprint == fingerprint ||
                        (commitment.categoryKey.isNotBlank() &&
                            commitment.categoryKey != "any" &&
                            commitment.categoryKey != "followup" &&
                            (candidate.intentFingerprint.endsWith("|${commitment.categoryKey}") ||
                                candidate.intentFingerprint.contains(":${commitment.categoryKey}:")))
                } ?: activeForSender.firstOrNull()

                if (target != null) {
                    val updatedSummary = if (cleanSummary.length >= target.summary.length &&
                        !cleanSummary.startsWith("Reschedule", ignoreCase = true)
                    ) {
                        cleanSummary
                    } else {
                        target.summary
                    }
                    val updatedDue = cleanDue.ifBlank { target.dueHint }
                    val updatedOrigin = mergeOrigins(target.sourceOrigin, cleanOrigin)
                    val updatedSourceMsg = cleanSourceMsgId.ifBlank { target.sourceMessageId }
                    val updatedUrgency = if (urgencyRank(cleanUrgency) > urgencyRank(target.urgency)) cleanUrgency else target.urgency
                    val cv = ContentValues().apply {
                        put("summary_enc", encryptField(updatedSummary))
                        put("due_hint_enc", encryptField(updatedDue))
                        put("urgency", updatedUrgency)
                        put("source_message_id", updatedSourceMsg)
                        put("source_origin", updatedOrigin)
                        put("timing_type", effectiveTiming.wireValue)
                        if (effectiveTrigger != null) {
                            put("trigger_at_millis", effectiveTrigger)
                        } else {
                            putNull("trigger_at_millis")
                        }
                        put("reminder_status", CommitmentReminderStatus.PENDING.wireValue)
                        put("resolved", 0)
                        put("intent_fingerprint", fingerprint)
                    }
                    writableDatabase.update(TABLE_PENDING_FOLLOW_UPS, cv, "id = ?", arrayOf(target.id))
                    val updated = target.copy(
                        summary = updatedSummary,
                        dueHint = updatedDue,
                        urgency = updatedUrgency,
                        sourceMessageId = updatedSourceMsg,
                        sourceOrigin = updatedOrigin,
                        timingType = effectiveTiming,
                        triggerAtMillis = effectiveTrigger,
                        reminderStatus = CommitmentReminderStatus.PENDING,
                        resolved = false,
                        intentFingerprint = fingerprint
                    )
                    return CommitmentMutationResult(
                        action = CommitmentMutationAction.RESCHEDULE,
                        followUp = updated,
                        mergedIntoExisting = true
                    )
                }
                // Fall through to insert a fresh row if no prior active commitment existed for this sender
            }

            CommitmentMutationAction.CREATE_OR_MERGE -> {
                val mergeCandidate = activeForSender.firstOrNull { candidate ->
                    (fingerprint.isNotBlank() && candidate.intentFingerprint == fingerprint) ||
                        (cleanSourceMsgId.isNotBlank() && candidate.sourceMessageId == cleanSourceMsgId) ||
                        (kotlin.math.abs(createdAtMs - candidate.createdAtMs) <= DUAL_SOURCE_MERGE_WINDOW_MS)
                }
                if (mergeCandidate != null) {
                    val upgradedTrigger = effectiveTrigger ?: mergeCandidate.triggerAtMillis
                    val upgradedTiming = if (upgradedTrigger != null) CommitmentTimingType.TIMED else CommitmentTimingType.UNTIMED
                    val mergedSummary = if (cleanSummary.length > mergeCandidate.summary.length) cleanSummary else mergeCandidate.summary
                    val mergedDue = cleanDue.ifBlank { mergeCandidate.dueHint }
                    val mergedOrigin = mergeOrigins(mergeCandidate.sourceOrigin, cleanOrigin)
                    val mergedSourceMsg = mergeCandidate.sourceMessageId.ifBlank { cleanSourceMsgId }
                    val mergedUrgency = if (urgencyRank(cleanUrgency) > urgencyRank(mergeCandidate.urgency)) {
                        cleanUrgency
                    } else {
                        mergeCandidate.urgency
                    }
                    val mergedFp = if (upgradedTrigger != null) fingerprint else mergeCandidate.intentFingerprint.ifBlank { fingerprint }
                    val cv = ContentValues().apply {
                        put("summary_enc", encryptField(mergedSummary))
                        put("due_hint_enc", encryptField(mergedDue))
                        put("urgency", mergedUrgency)
                        put("source_message_id", mergedSourceMsg)
                        put("source_origin", mergedOrigin)
                        put("timing_type", upgradedTiming.wireValue)
                        if (upgradedTrigger != null) {
                            put("trigger_at_millis", upgradedTrigger)
                        } else {
                            putNull("trigger_at_millis")
                        }
                        put("reminder_status", CommitmentReminderStatus.PENDING.wireValue)
                        put("resolved", 0)
                        put("intent_fingerprint", mergedFp)
                    }
                    writableDatabase.update(TABLE_PENDING_FOLLOW_UPS, cv, "id = ?", arrayOf(mergeCandidate.id))
                    val merged = mergeCandidate.copy(
                        summary = mergedSummary,
                        dueHint = mergedDue,
                        urgency = mergedUrgency,
                        sourceMessageId = mergedSourceMsg,
                        sourceOrigin = mergedOrigin,
                        timingType = upgradedTiming,
                        triggerAtMillis = upgradedTrigger,
                        reminderStatus = CommitmentReminderStatus.PENDING,
                        resolved = false,
                        intentFingerprint = mergedFp
                    )
                    return CommitmentMutationResult(
                        action = CommitmentMutationAction.CREATE_OR_MERGE,
                        followUp = merged,
                        mergedIntoExisting = true
                    )
                }
            }
        }

        val values = ContentValues().apply {
            put("id", id)
            put("sender_name_enc", encryptField(cleanSender))
            put("sender_key", senderKey)
            put("app_package", cleanPkg)
            put("app_label", cleanApp)
            put("summary_enc", encryptField(cleanSummary))
            put("due_hint_enc", encryptField(cleanDue))
            put("urgency", cleanUrgency)
            put("created_at_ms", createdAtMs)
            put("resolved", 0)
            put("source_message_id", cleanSourceMsgId)
            put("source_origin", cleanOrigin)
            put("timing_type", effectiveTiming.wireValue)
            if (effectiveTrigger != null) {
                put("trigger_at_millis", effectiveTrigger)
            } else {
                putNull("trigger_at_millis")
            }
            put("reminder_status", CommitmentReminderStatus.PENDING.wireValue)
            put("snooze_count", 0)
            put("intent_fingerprint", fingerprint)
        }
        writableDatabase.insertWithOnConflict(
            TABLE_PENDING_FOLLOW_UPS,
            null,
            values,
            SQLiteDatabase.CONFLICT_REPLACE
        )
        pruneFollowUpsLocked()
        val inserted = PendingFollowUp(
            id = id,
            senderName = cleanSender,
            senderKey = senderKey,
            appPackage = cleanPkg,
            appLabel = cleanApp,
            summary = cleanSummary,
            dueHint = cleanDue,
            urgency = cleanUrgency,
            createdAtMs = createdAtMs,
            resolved = false,
            sourceMessageId = cleanSourceMsgId,
            sourceOrigin = cleanOrigin,
            timingType = effectiveTiming,
            triggerAtMillis = effectiveTrigger,
            reminderStatus = CommitmentReminderStatus.PENDING,
            snoozeCount = 0,
            intentFingerprint = fingerprint
        )
        return CommitmentMutationResult(
            action = commitment.mutationAction,
            followUp = inserted,
            mergedIntoExisting = false
        )
    }

    private fun queryActiveFollowUpsForSenderLocked(senderKey: String): List<PendingFollowUp> {
        val list = mutableListOf<PendingFollowUp>()
        readableDatabase.query(
            TABLE_PENDING_FOLLOW_UPS,
            null,
            "sender_key = ? AND resolved = 0 AND reminder_status NOT IN ('RESOLVED', 'CANCELLED')",
            arrayOf(senderKey),
            null,
            null,
            "created_at_ms DESC",
            "12"
        ).use { c ->
            while (c.moveToNext()) {
                list.add(readFollowUpCursorRow(c))
            }
        }
        return list
    }

    @Synchronized
    @JvmOverloads
    fun upsertPendingFollowUp(
        senderName: String,
        appPackage: String,
        appLabel: String,
        commitment: ExtractedCommitment,
        createdAtMs: Long = System.currentTimeMillis(),
        id: String = UUID.randomUUID().toString(),
        sourceMessageId: String = ""
    ): PendingFollowUp {
        val result = applyExtractedCommitment(
            senderName = senderName,
            appPackage = appPackage,
            appLabel = appLabel,
            commitment = commitment,
            createdAtMs = createdAtMs,
            sourceMessageId = sourceMessageId,
            id = id
        )
        return result.followUp ?: PendingFollowUp(
            id = id,
            senderName = senderName.trim().ifEmpty { "Contact" },
            senderKey = normalizeContactRuleKey(senderName),
            appPackage = appPackage.trim(),
            appLabel = appLabel.trim().ifEmpty { "Messages" },
            summary = commitment.summary.trim().take(180),
            dueHint = commitment.dueHint.trim().take(48),
            urgency = commitment.urgency.trim().ifEmpty { "normal" },
            createdAtMs = createdAtMs,
            resolved = commitment.mutationAction == CommitmentMutationAction.CANCEL,
            sourceMessageId = sourceMessageId.trim(),
            sourceOrigin = commitment.sourceOrigin,
            timingType = commitment.timingType,
            triggerAtMillis = commitment.triggerAtMillis,
            reminderStatus = if (commitment.mutationAction == CommitmentMutationAction.CANCEL) {
                CommitmentReminderStatus.CANCELLED
            } else {
                CommitmentReminderStatus.PENDING
            },
            intentFingerprint = commitment.intentFingerprint
        )
    }

    @Synchronized
    fun getPendingFollowUpById(id: String): PendingFollowUp? {
        ensureSupplementalPhase3SchemaLocked(writableDatabase)
        val cleanId = id.trim()
        if (cleanId.isEmpty()) return null
        readableDatabase.query(
            TABLE_PENDING_FOLLOW_UPS,
            null,
            "id = ?",
            arrayOf(cleanId),
            null,
            null,
            null,
            "1"
        ).use { c ->
            return if (c.moveToFirst()) readFollowUpCursorRow(c) else null
        }
    }

    @Synchronized
    @JvmOverloads
    fun getPendingFollowUps(includeResolved: Boolean = false, limit: Int = 25): List<PendingFollowUp> {
        ensureSupplementalPhase3SchemaLocked(writableDatabase)
        val selection = if (includeResolved) {
            null
        } else {
            "resolved = 0 AND reminder_status NOT IN ('RESOLVED', 'CANCELLED')"
        }
        val results = mutableListOf<PendingFollowUp>()
        readableDatabase.query(
            TABLE_PENDING_FOLLOW_UPS,
            null,
            selection,
            null,
            null,
            null,
            "created_at_ms DESC",
            limit.coerceIn(1, MAX_FOLLOW_UP_ROWS).toString()
        ).use { c ->
            while (c.moveToNext()) {
                results.add(readFollowUpCursorRow(c))
            }
        }
        return results
    }

    /** Phase 4 Repository Selector: Upcoming active TIMED commitments ordered earliest first. */
    @Synchronized
    @JvmOverloads
    fun getUpcomingTimedCommitments(
        nowMs: Long = System.currentTimeMillis(),
        limit: Int = 50
    ): List<PendingFollowUp> {
        ensureSupplementalPhase3SchemaLocked(writableDatabase)
        val results = mutableListOf<PendingFollowUp>()
        readableDatabase.query(
            TABLE_PENDING_FOLLOW_UPS,
            null,
            "resolved = 0 AND timing_type = ? AND reminder_status IN ('PENDING', 'SNOOZED', 'DEFERRED') AND trigger_at_millis IS NOT NULL AND trigger_at_millis >= ?",
            arrayOf(CommitmentTimingType.TIMED.wireValue, nowMs.toString()),
            null,
            null,
            "trigger_at_millis ASC",
            limit.coerceIn(1, MAX_FOLLOW_UP_ROWS).toString()
        ).use { c ->
            while (c.moveToNext()) {
                results.add(readFollowUpCursorRow(c))
            }
        }
        return results
    }

    /** Phase 4 Repository Selector: Overdue active TIMED commitments (either explicitly marked OVERDUE or past trigger time). */
    @Synchronized
    @JvmOverloads
    fun getOverdueCommitments(
        nowMs: Long = System.currentTimeMillis(),
        limit: Int = 50
    ): List<PendingFollowUp> {
        ensureSupplementalPhase3SchemaLocked(writableDatabase)
        val results = mutableListOf<PendingFollowUp>()
        readableDatabase.query(
            TABLE_PENDING_FOLLOW_UPS,
            null,
            "resolved = 0 AND timing_type = ? AND (reminder_status = 'OVERDUE' OR (reminder_status IN ('PENDING', 'SNOOZED', 'DEFERRED') AND trigger_at_millis IS NOT NULL AND trigger_at_millis < ?))",
            arrayOf(CommitmentTimingType.TIMED.wireValue, nowMs.toString()),
            null,
            null,
            "trigger_at_millis ASC",
            limit.coerceIn(1, MAX_FOLLOW_UP_ROWS).toString()
        ).use { c ->
            while (c.moveToNext()) {
                results.add(readFollowUpCursorRow(c))
            }
        }
        return results
    }

    /** Phase 4 Repository Selector: Active UNTIMED commitments (never scheduled with fake alarms). */
    @Synchronized
    @JvmOverloads
    fun getUntimedCommitments(limit: Int = 50): List<PendingFollowUp> {
        ensureSupplementalPhase3SchemaLocked(writableDatabase)
        val results = mutableListOf<PendingFollowUp>()
        readableDatabase.query(
            TABLE_PENDING_FOLLOW_UPS,
            null,
            "resolved = 0 AND timing_type = ? AND reminder_status NOT IN ('RESOLVED', 'CANCELLED')",
            arrayOf(CommitmentTimingType.UNTIMED.wireValue),
            null,
            null,
            "created_at_ms DESC",
            limit.coerceIn(1, MAX_FOLLOW_UP_ROWS).toString()
        ).use { c ->
            while (c.moveToNext()) {
                results.add(readFollowUpCursorRow(c))
            }
        }
        return results
    }

    /** Active TIMED commitments due within the recent catch-up window (default 30 minutes). */
    @Synchronized
    @JvmOverloads
    fun getActiveDueCommitmentsWithinWindow(
        nowMs: Long = System.currentTimeMillis(),
        windowMs: Long = 30L * 60_000L
    ): List<PendingFollowUp> {
        ensureSupplementalPhase3SchemaLocked(writableDatabase)
        val lowerBound = nowMs - windowMs.coerceAtLeast(60_000L)
        val results = mutableListOf<PendingFollowUp>()
        readableDatabase.query(
            TABLE_PENDING_FOLLOW_UPS,
            null,
            "resolved = 0 AND timing_type = ? AND reminder_status IN ('PENDING', 'SNOOZED', 'DEFERRED') AND trigger_at_millis IS NOT NULL AND trigger_at_millis <= ? AND trigger_at_millis >= ?",
            arrayOf(CommitmentTimingType.TIMED.wireValue, nowMs.toString(), lowerBound.toString()),
            null,
            null,
            "trigger_at_millis ASC",
            "25"
        ).use { c ->
            while (c.moveToNext()) {
                results.add(readFollowUpCursorRow(c))
            }
        }
        return results
    }

    /** Active TIMED commitments that are stale (>2 hours past trigger time) and should be silently marked OVERDUE. */
    @Synchronized
    @JvmOverloads
    fun getStaleUnspokenCommitments(
        nowMs: Long = System.currentTimeMillis(),
        staleThresholdMs: Long = 2L * 3600_000L
    ): List<PendingFollowUp> {
        ensureSupplementalPhase3SchemaLocked(writableDatabase)
        val cutoff = nowMs - staleThresholdMs.coerceAtLeast(60_000L)
        val results = mutableListOf<PendingFollowUp>()
        readableDatabase.query(
            TABLE_PENDING_FOLLOW_UPS,
            null,
            "resolved = 0 AND timing_type = ? AND reminder_status IN ('PENDING', 'SNOOZED', 'DEFERRED') AND trigger_at_millis IS NOT NULL AND trigger_at_millis < ?",
            arrayOf(CommitmentTimingType.TIMED.wireValue, cutoff.toString()),
            null,
            null,
            "trigger_at_millis ASC",
            "50"
        ).use { c ->
            while (c.moveToNext()) {
                results.add(readFollowUpCursorRow(c))
            }
        }
        return results
    }

    /** Phase 4 Repository Selector: Mark commitment resolved (clears inline Msgs badge and active reminders). */
    @Synchronized
    fun resolveCommitment(id: String): Int {
        ensureSupplementalPhase3SchemaLocked(writableDatabase)
        val cleanId = id.trim()
        if (cleanId.isEmpty()) return 0
        val cv = ContentValues().apply {
            put("resolved", 1)
            put("reminder_status", CommitmentReminderStatus.RESOLVED.wireValue)
        }
        return writableDatabase.update(TABLE_PENDING_FOLLOW_UPS, cv, "id = ?", arrayOf(cleanId))
    }

    @Synchronized
    fun cancelCommitment(id: String): Int {
        ensureSupplementalPhase3SchemaLocked(writableDatabase)
        val cleanId = id.trim()
        if (cleanId.isEmpty()) return 0
        val cv = ContentValues().apply {
            put("resolved", 1)
            put("reminder_status", CommitmentReminderStatus.CANCELLED.wireValue)
        }
        return writableDatabase.update(TABLE_PENDING_FOLLOW_UPS, cv, "id = ?", arrayOf(cleanId))
    }

    /** Phase 4 Repository Selector: Snooze commitment by deltaMillis (e.g., 10m or 30m). */
    @Synchronized
    @JvmOverloads
    fun snoozeCommitment(
        id: String,
        deltaMillis: Long,
        nowMs: Long = System.currentTimeMillis()
    ): PendingFollowUp? {
        ensureSupplementalPhase3SchemaLocked(writableDatabase)
        val existing = getPendingFollowUpById(id) ?: return null
        val safeDelta = deltaMillis.coerceAtLeast(60_000L)
        val nextTrigger = nowMs + safeDelta
        val nextSnoozeCount = existing.snoozeCount + 1
        val snoozeMins = (safeDelta / 60_000L).coerceAtLeast(1L)
        val dueLabel = "Snoozed +${snoozeMins}m"
        val cv = ContentValues().apply {
            put("timing_type", CommitmentTimingType.TIMED.wireValue)
            put("trigger_at_millis", nextTrigger)
            put("due_hint_enc", encryptField(dueLabel))
            put("reminder_status", CommitmentReminderStatus.SNOOZED.wireValue)
            put("snooze_count", nextSnoozeCount)
            put("resolved", 0)
        }
        writableDatabase.update(TABLE_PENDING_FOLLOW_UPS, cv, "id = ?", arrayOf(existing.id))
        return existing.copy(
            timingType = CommitmentTimingType.TIMED,
            triggerAtMillis = nextTrigger,
            dueHint = dueLabel,
            reminderStatus = CommitmentReminderStatus.SNOOZED,
            snoozeCount = nextSnoozeCount,
            resolved = false
        )
    }

    /** Upgrade an UNTIMED follow-up (or reschedule an existing one) to a concrete trigger time from Msgs quick picker. */
    @Synchronized
    fun updateCommitmentSchedule(
        id: String,
        triggerAtMillis: Long,
        dueHint: String
    ): PendingFollowUp? {
        ensureSupplementalPhase3SchemaLocked(writableDatabase)
        val existing = getPendingFollowUpById(id) ?: return null
        val cleanHint = dueHint.trim().take(48)
        val cv = ContentValues().apply {
            put("timing_type", CommitmentTimingType.TIMED.wireValue)
            put("trigger_at_millis", triggerAtMillis)
            put("due_hint_enc", encryptField(cleanHint))
            put("reminder_status", CommitmentReminderStatus.PENDING.wireValue)
            put("resolved", 0)
        }
        writableDatabase.update(TABLE_PENDING_FOLLOW_UPS, cv, "id = ?", arrayOf(existing.id))
        return existing.copy(
            timingType = CommitmentTimingType.TIMED,
            triggerAtMillis = triggerAtMillis,
            dueHint = cleanHint,
            reminderStatus = CommitmentReminderStatus.PENDING,
            resolved = false
        )
    }

    @Synchronized
    @JvmOverloads
    fun updateCommitmentStatus(
        id: String,
        status: CommitmentReminderStatus,
        nextTriggerAtMillis: Long? = null
    ): Int {
        ensureSupplementalPhase3SchemaLocked(writableDatabase)
        val cleanId = id.trim()
        if (cleanId.isEmpty()) return 0
        val cv = ContentValues().apply {
            put("reminder_status", status.wireValue)
            if (status == CommitmentReminderStatus.RESOLVED || status == CommitmentReminderStatus.CANCELLED) {
                put("resolved", 1)
            }
            if (nextTriggerAtMillis != null) {
                put("timing_type", CommitmentTimingType.TIMED.wireValue)
                put("trigger_at_millis", nextTriggerAtMillis)
            }
        }
        return writableDatabase.update(TABLE_PENDING_FOLLOW_UPS, cv, "id = ?", arrayOf(cleanId))
    }

    @Synchronized
    fun markFollowUpResolved(id: String): Int = resolveCommitment(id)

    // ── Phase 4: Encrypted Episodic Memory Graph & Proactive Check-In History (v15) ──────

    @Synchronized
    fun upsertEpisodicMemory(record: EpisodicMemoryRecord): EpisodicMemoryRecord {
        ensureSupplementalPhase3SchemaLocked(writableDatabase)
        val cleanFact = record.factSummary.trim().take(240)
        if (cleanFact.isEmpty()) return record
        val normNew = MemoryTopicHasher.normalizeFactKey(cleanFact)
        val existingList = getAllEpisodicMemories(nowMs = record.createdAtMillis, includeExpired = true)
        val duplicate = existingList.firstOrNull { existing ->
            existing.id == record.id ||
                MemoryTopicHasher.normalizeFactKey(existing.factSummary) == normNew
        }
        val finalRecord = if (duplicate != null) {
            duplicate.copy(
                category = record.category,
                factSummary = if (cleanFact.length >= duplicate.factSummary.length) cleanFact else duplicate.factSummary,
                emotionalTone = record.emotionalTone,
                salienceScore = maxOf(duplicate.salienceScore, record.salienceScore).coerceIn(0.1f, 1.0f),
                sourceType = record.sourceType,
                lastMentionedAtMillis = maxOf(duplicate.lastMentionedAtMillis, record.lastMentionedAtMillis),
                mentionCount = maxOf(duplicate.mentionCount, record.mentionCount),
                expiresAtMillis = record.expiresAtMillis ?: duplicate.expiresAtMillis
            )
        } else {
            record.copy(
                id = record.id.ifBlank { "ep_${UUID.randomUUID().toString().take(10)}" },
                factSummary = cleanFact,
                salienceScore = record.salienceScore.coerceIn(0.1f, 1.0f)
            )
        }

        val cv = ContentValues().apply {
            put("id", finalRecord.id)
            put("category", finalRecord.category.wireValue)
            put("fact_summary_enc", encryptField(finalRecord.factSummary))
            put("emotional_tone", finalRecord.emotionalTone.wireValue)
            put("salience_score", finalRecord.salienceScore)
            put("source_type", finalRecord.sourceType.wireValue)
            put("last_mentioned_at_ms", finalRecord.lastMentionedAtMillis)
            put("mention_count", finalRecord.mentionCount.coerceAtLeast(0))
            put("created_at_ms", finalRecord.createdAtMillis)
            if (finalRecord.expiresAtMillis != null) {
                put("expires_at_ms", finalRecord.expiresAtMillis)
            } else {
                putNull("expires_at_ms")
            }
        }
        writableDatabase.insertWithOnConflict(TABLE_EPISODIC_MEMORIES, null, cv, SQLiteDatabase.CONFLICT_REPLACE)
        pruneEpisodicMemoriesLocked(finalRecord.createdAtMillis)
        return finalRecord
    }

    @Synchronized
    fun getAllEpisodicMemories(
        nowMs: Long = System.currentTimeMillis(),
        includeExpired: Boolean = false
    ): List<EpisodicMemoryRecord> {
        ensureSupplementalPhase3SchemaLocked(writableDatabase)
        val out = mutableListOf<EpisodicMemoryRecord>()
        readableDatabase.rawQuery(
            """
            SELECT id, category, fact_summary_enc, emotional_tone, salience_score,
                   source_type, last_mentioned_at_ms, mention_count, created_at_ms, expires_at_ms
            FROM $TABLE_EPISODIC_MEMORIES
            ORDER BY salience_score DESC, created_at_ms DESC
            """.trimIndent(),
            null
        ).use { c ->
            while (c.moveToNext()) {
                val expiresAt = if (c.isNull(9)) null else c.getLong(9)
                val item = EpisodicMemoryRecord(
                    id = c.getString(0),
                    category = EpisodicMemoryCategory.fromWire(c.getString(1)),
                    factSummary = decryptField(c.getString(2).orEmpty()),
                    emotionalTone = EpisodicEmotionalTone.fromWire(c.getString(3)),
                    salienceScore = c.getFloat(4).coerceIn(0.05f, 1.0f),
                    sourceType = EpisodicSourceType.fromWire(c.getString(5)),
                    lastMentionedAtMillis = c.getLong(6),
                    mentionCount = c.getInt(7).coerceAtLeast(0),
                    createdAtMillis = c.getLong(8),
                    expiresAtMillis = expiresAt
                )
                if (item.factSummary.isNotBlank() && (includeExpired || !item.isExpiredAt(nowMs))) {
                    out.add(item)
                }
            }
        }
        return out
    }

    @Synchronized
    fun getEpisodicMemoryById(id: String): EpisodicMemoryRecord? {
        ensureSupplementalPhase3SchemaLocked(writableDatabase)
        val cleanId = id.trim()
        if (cleanId.isEmpty()) return null
        readableDatabase.rawQuery(
            """
            SELECT id, category, fact_summary_enc, emotional_tone, salience_score,
                   source_type, last_mentioned_at_ms, mention_count, created_at_ms, expires_at_ms
            FROM $TABLE_EPISODIC_MEMORIES
            WHERE id = ?
            LIMIT 1
            """.trimIndent(),
            arrayOf(cleanId)
        ).use { c ->
            if (!c.moveToFirst()) return null
            val expiresAt = if (c.isNull(9)) null else c.getLong(9)
            return EpisodicMemoryRecord(
                id = c.getString(0),
                category = EpisodicMemoryCategory.fromWire(c.getString(1)),
                factSummary = decryptField(c.getString(2).orEmpty()),
                emotionalTone = EpisodicEmotionalTone.fromWire(c.getString(3)),
                salienceScore = c.getFloat(4).coerceIn(0.05f, 1.0f),
                sourceType = EpisodicSourceType.fromWire(c.getString(5)),
                lastMentionedAtMillis = c.getLong(6),
                mentionCount = c.getInt(7).coerceAtLeast(0),
                createdAtMillis = c.getLong(8),
                expiresAtMillis = expiresAt
            )
        }
    }

    @Synchronized
    fun markEpisodicMemoryMentioned(id: String, mentionedAtMs: Long): Int {
        ensureSupplementalPhase3SchemaLocked(writableDatabase)
        val cleanId = id.trim()
        if (cleanId.isEmpty()) return 0
        val existing = getEpisodicMemoryById(cleanId) ?: return 0
        val cv = ContentValues().apply {
            put("last_mentioned_at_ms", mentionedAtMs)
            put("mention_count", existing.mentionCount + 1)
        }
        return writableDatabase.update(TABLE_EPISODIC_MEMORIES, cv, "id = ?", arrayOf(cleanId))
    }

    @Synchronized
    fun deleteEpisodicMemory(id: String): Int {
        ensureSupplementalPhase3SchemaLocked(writableDatabase)
        val cleanId = id.trim()
        if (cleanId.isEmpty()) return 0
        return writableDatabase.delete(TABLE_EPISODIC_MEMORIES, "id = ?", arrayOf(cleanId))
    }

    @Synchronized
    fun clearAllEpisodicMemories(): Int {
        ensureSupplementalPhase3SchemaLocked(writableDatabase)
        return writableDatabase.delete(TABLE_EPISODIC_MEMORIES, null, null)
    }

    private fun pruneEpisodicMemoriesLocked(nowMs: Long) {
        // V2.5 Unlimited Long-Term Episodic Memory: remove hard 120-row pruning ceiling.
        // Only clean up explicitly expired TTL entries; Top-K (10-12) retrieval controls LLM prompt budget.
        runCatching {
            writableDatabase.delete(
                TABLE_EPISODIC_MEMORIES,
                "expires_at_ms IS NOT NULL AND expires_at_ms <= ?",
                arrayOf(nowMs.toString())
            )
        }
    }

    @Synchronized
    fun recordProactiveCheckIn(record: ProactiveCheckInRecord): ProactiveCheckInRecord {
        ensureSupplementalPhase3SchemaLocked(writableDatabase)
        val sanitizedOpener = DirectedSpeechGate.stripControlTags(record.openerText).trim().take(320)
        val finalRecord = record.copy(
            id = record.id.ifBlank { "chk_${UUID.randomUUID().toString().take(10)}" },
            topicHash = record.topicHash.trim(),
            contextTrigger = record.contextTrigger.trim().take(80),
            openerText = sanitizedOpener
        )
        val cv = ContentValues().apply {
            put("id", finalRecord.id)
            put("topic_hash", finalRecord.topicHash)
            put("context_trigger", finalRecord.contextTrigger)
            put("opener_text_enc", encryptField(finalRecord.openerText))
            put("user_outcome", finalRecord.userOutcome.wireValue)
            put("timestamp_ms", finalRecord.timestampMillis)
        }
        writableDatabase.insertWithOnConflict(TABLE_PROACTIVE_CHECKIN_HISTORY, null, cv, SQLiteDatabase.CONFLICT_REPLACE)
        pruneProactiveCheckInHistoryLocked()
        return finalRecord
    }

    @Synchronized
    fun updateProactiveCheckInOutcome(id: String, outcome: ProactiveCheckInOutcome): Int {
        ensureSupplementalPhase3SchemaLocked(writableDatabase)
        val cleanId = id.trim()
        if (cleanId.isEmpty()) return 0
        val cv = ContentValues().apply {
            put("user_outcome", outcome.wireValue)
        }
        return writableDatabase.update(TABLE_PROACTIVE_CHECKIN_HISTORY, cv, "id = ?", arrayOf(cleanId))
    }

    @Synchronized
    fun getRecentProactiveCheckIns(limit: Int = MAX_CHECKIN_HISTORY_ROWS): List<ProactiveCheckInRecord> {
        ensureSupplementalPhase3SchemaLocked(writableDatabase)
        val safeLimit = limit.coerceIn(1, MAX_CHECKIN_HISTORY_ROWS)
        val out = mutableListOf<ProactiveCheckInRecord>()
        readableDatabase.rawQuery(
            """
            SELECT id, topic_hash, context_trigger, opener_text_enc, user_outcome, timestamp_ms
            FROM $TABLE_PROACTIVE_CHECKIN_HISTORY
            ORDER BY timestamp_ms DESC
            LIMIT ?
            """.trimIndent(),
            arrayOf(safeLimit.toString())
        ).use { c ->
            while (c.moveToNext()) {
                out.add(
                    ProactiveCheckInRecord(
                        id = c.getString(0),
                        topicHash = c.getString(1).orEmpty(),
                        contextTrigger = c.getString(2).orEmpty(),
                        openerText = decryptField(c.getString(3).orEmpty()),
                        userOutcome = ProactiveCheckInOutcome.fromWire(c.getString(4)),
                        timestampMillis = c.getLong(5)
                    )
                )
            }
        }
        return out
    }

    @Synchronized
    fun getLastMentionedAtForTopicHash(topicHash: String): Long? {
        ensureSupplementalPhase3SchemaLocked(writableDatabase)
        val cleanBase = MemoryTopicHasher.stripVibePrefix(topicHash)
        if (cleanBase.isEmpty()) return null
        readableDatabase.rawQuery(
            """
            SELECT MAX(timestamp_ms)
            FROM $TABLE_PROACTIVE_CHECKIN_HISTORY
            WHERE topic_hash = ? OR topic_hash LIKE ?
            """.trimIndent(),
            arrayOf(cleanBase, "%|$cleanBase")
        ).use { c ->
            if (!c.moveToFirst() || c.isNull(0)) return null
            return c.getLong(0)
        }
    }

    @Synchronized
    fun getTopicHashLastMentionedMap(): Map<String, Long> {
        ensureSupplementalPhase3SchemaLocked(writableDatabase)
        val out = HashMap<String, Long>()
        readableDatabase.rawQuery(
            """
            SELECT topic_hash, MAX(timestamp_ms)
            FROM $TABLE_PROACTIVE_CHECKIN_HISTORY
            GROUP BY topic_hash
            """.trimIndent(),
            null
        ).use { c ->
            while (c.moveToNext()) {
                val rawHash = c.getString(0).orEmpty().trim()
                val baseHash = MemoryTopicHasher.stripVibePrefix(rawHash)
                if (baseHash.isNotEmpty() && !c.isNull(1)) {
                    val ts = c.getLong(1)
                    val prev = out[baseHash]
                    if (prev == null || ts > prev) {
                        out[baseHash] = ts
                    }
                }
            }
        }
        return out
    }

    @Synchronized
    fun hasAnyCompanionDismissalHistory(): Boolean {
        ensureSupplementalPhase3SchemaLocked(writableDatabase)
        return runCatching {
            readableDatabase.rawQuery(
                """
                SELECT 1
                FROM $TABLE_PROACTIVE_CHECKIN_HISTORY
                WHERE UPPER(user_outcome) IN (?, ?, ?)
                LIMIT 1
                """.trimIndent(),
                arrayOf(
                    ProactiveCheckInOutcome.IGNORED.wireValue,
                    ProactiveCheckInOutcome.DISMISSED_SILENT.wireValue,
                    ProactiveCheckInOutcome.TOLD_CHUP.wireValue
                )
            ).use { c -> c.moveToFirst() }
        }.getOrDefault(false)
    }

    private fun pruneProactiveCheckInHistoryLocked() {
        runCatching {
            writableDatabase.execSQL(
                """
                DELETE FROM $TABLE_PROACTIVE_CHECKIN_HISTORY
                WHERE id NOT IN (
                    SELECT id FROM $TABLE_PROACTIVE_CHECKIN_HISTORY
                    ORDER BY timestamp_ms DESC
                    LIMIT $MAX_CHECKIN_HISTORY_ROWS
                )
                """.trimIndent()
            )
        }
    }

    // =========================================================================
    // V2.5 Encrypted SQLite v16 CRUD: Bond State, Promises/Gags & Curiosity Queue
    // =========================================================================

    @Synchronized
    fun getCompanionBondState(): CompanionBondStateRecord {
        ensureSupplementalPhase3SchemaLocked(writableDatabase)
        readableDatabase.rawQuery(
            """
            SELECT bond_score, roast_tolerance, current_jarvis_mood, banter_streak,
                   last_escalation_at_ms, stress_override_until_ms, silence_cooldown_until_ms,
                   highest_unlocked_stage, updated_at_ms
            FROM $TABLE_COMPANION_BOND_STATE
            WHERE id = ?
            LIMIT 1
            """.trimIndent(),
            arrayOf(BOND_STATE_PRIMARY_ID)
        ).use { c ->
            if (!c.moveToFirst()) {
                return CompanionBondStateRecord()
            }
            return CompanionBondStateRecord(
                bondScore = c.getInt(0).coerceIn(0, 100),
                roastTolerance = c.getInt(1).coerceIn(0, 100),
                currentJarvisMood = JarvisCompanionMood.fromWire(c.getString(2)),
                banterStreak = c.getInt(3).coerceAtLeast(0),
                lastEscalationAtMs = c.getLong(4).coerceAtLeast(0L),
                stressOverrideUntilMs = c.getLong(5).coerceAtLeast(0L),
                silenceCooldownUntilMs = c.getLong(6).coerceAtLeast(0L),
                highestUnlockedStage = c.getInt(7).coerceIn(1, 5),
                updatedAtMs = c.getLong(8).coerceAtLeast(0L)
            )
        }
    }

    @Synchronized
    fun upsertCompanionBondState(state: CompanionBondStateRecord): CompanionBondStateRecord {
        ensureSupplementalPhase3SchemaLocked(writableDatabase)
        val clamped = state.copy(
            bondScore = state.bondScore.coerceIn(0, 100),
            roastTolerance = state.roastTolerance.coerceIn(0, 100),
            banterStreak = state.banterStreak.coerceAtLeast(0),
            highestUnlockedStage = maxOf(
                state.highestUnlockedStage.coerceIn(1, 5),
                state.rawStage.stageNumber
            )
        )
        val cv = ContentValues().apply {
            put("id", BOND_STATE_PRIMARY_ID)
            put("bond_score", clamped.bondScore)
            put("roast_tolerance", clamped.roastTolerance)
            put("current_jarvis_mood", clamped.currentJarvisMood.wireValue)
            put("banter_streak", clamped.banterStreak)
            put("last_escalation_at_ms", clamped.lastEscalationAtMs)
            put("stress_override_until_ms", clamped.stressOverrideUntilMs)
            put("silence_cooldown_until_ms", clamped.silenceCooldownUntilMs)
            put("highest_unlocked_stage", clamped.highestUnlockedStage)
            put("updated_at_ms", clamped.updatedAtMs)
        }
        writableDatabase.insertWithOnConflict(
            TABLE_COMPANION_BOND_STATE,
            null,
            cv,
            SQLiteDatabase.CONFLICT_REPLACE
        )
        return clamped
    }

    @Synchronized
    fun resetCompanionBondState(nowMs: Long = System.currentTimeMillis()): CompanionBondStateRecord {
        ensureSupplementalPhase3SchemaLocked(writableDatabase)
        val fresh = CompanionBondStateRecord(
            bondScore = CompanionBondStateRecord.DEFAULT_BOND_SCORE,
            roastTolerance = CompanionBondStateRecord.DEFAULT_ROAST_TOLERANCE,
            currentJarvisMood = JarvisCompanionMood.CHILL,
            banterStreak = 0,
            lastEscalationAtMs = 0L,
            stressOverrideUntilMs = 0L,
            silenceCooldownUntilMs = 0L,
            highestUnlockedStage = 1,
            updatedAtMs = nowMs
        )
        val cv = ContentValues().apply {
            put("id", BOND_STATE_PRIMARY_ID)
            put("bond_score", fresh.bondScore)
            put("roast_tolerance", fresh.roastTolerance)
            put("current_jarvis_mood", fresh.currentJarvisMood.wireValue)
            put("banter_streak", fresh.banterStreak)
            put("last_escalation_at_ms", fresh.lastEscalationAtMs)
            put("stress_override_until_ms", fresh.stressOverrideUntilMs)
            put("silence_cooldown_until_ms", fresh.silenceCooldownUntilMs)
            put("highest_unlocked_stage", fresh.highestUnlockedStage)
            put("updated_at_ms", fresh.updatedAtMs)
        }
        writableDatabase.insertWithOnConflict(
            TABLE_COMPANION_BOND_STATE,
            null,
            cv,
            SQLiteDatabase.CONFLICT_REPLACE
        )
        return fresh
    }

    @Synchronized
    fun insertPromiseOrGag(
        record: BrokenPromiseOrGagRecord,
        nowMs: Long = System.currentTimeMillis()
    ): BrokenPromiseOrGagRecord? {
        ensureSupplementalPhase3SchemaLocked(writableDatabase)
        pruneExpiredPromisesAndGagsLocked(nowMs)
        val sanitized = PromiseAndGagSanitizer.sanitizeZeroLeak(record.summary)
        if (sanitized.isBlank()) return null

        val normKey = MemoryTopicHasher.normalizeFactKey(sanitized)
        val existing = getAllActivePromisesAndGagsLocked(nowMs).firstOrNull {
            MemoryTopicHasher.normalizeFactKey(it.summary) == normKey
        }
        if (existing != null) {
            return existing
        }

        val finalCreated = if (record.createdAtMs > 0L) record.createdAtMs else nowMs
        val finalExpires = if (record.expiresAtMs > finalCreated) {
            record.expiresAtMs
        } else {
            finalCreated + BrokenPromiseOrGagRecord.DEFAULT_TTL_MS
        }
        val finalRecord = record.copy(
            id = record.id.ifBlank { "pg_${UUID.randomUUID().toString().take(10)}" },
            summary = sanitized,
            createdAtMs = finalCreated,
            cooldownUntilMs = record.cooldownUntilMs.coerceAtLeast(0L),
            timesUsed = record.timesUsed.coerceIn(0, BrokenPromiseOrGagRecord.MAX_USES),
            expiresAtMs = finalExpires
        )
        val cv = ContentValues().apply {
            put("id", finalRecord.id)
            put("type", finalRecord.type.wireValue)
            put("summary_enc", encryptField(finalRecord.summary))
            put("created_at_ms", finalRecord.createdAtMs)
            put("cooldown_until_ms", finalRecord.cooldownUntilMs)
            put("times_used", finalRecord.timesUsed)
            put("expires_at_ms", finalRecord.expiresAtMs)
        }
        writableDatabase.insertWithOnConflict(
            TABLE_BROKEN_PROMISES_AND_GAGS,
            null,
            cv,
            SQLiteDatabase.CONFLICT_REPLACE
        )
        return finalRecord
    }

    @Synchronized
    fun getEligiblePromisesAndGags(
        nowMs: Long = System.currentTimeMillis(),
        limit: Int = 6
    ): List<BrokenPromiseOrGagRecord> {
        ensureSupplementalPhase3SchemaLocked(writableDatabase)
        pruneExpiredPromisesAndGagsLocked(nowMs)
        return getAllActivePromisesAndGagsLocked(nowMs)
            .filter { it.isEligibleAt(nowMs) }
            .sortedWith(
                compareBy<BrokenPromiseOrGagRecord> { it.timesUsed }
                    .thenByDescending { it.createdAtMs }
            )
            .take(limit.coerceIn(1, 20))
    }

    @Synchronized
    fun getAllActivePromisesAndGags(nowMs: Long = System.currentTimeMillis()): List<BrokenPromiseOrGagRecord> {
        ensureSupplementalPhase3SchemaLocked(writableDatabase)
        pruneExpiredPromisesAndGagsLocked(nowMs)
        return getAllActivePromisesAndGagsLocked(nowMs)
    }

    private fun getAllActivePromisesAndGagsLocked(nowMs: Long): List<BrokenPromiseOrGagRecord> {
        val out = mutableListOf<BrokenPromiseOrGagRecord>()
        readableDatabase.rawQuery(
            """
            SELECT id, type, summary_enc, created_at_ms, cooldown_until_ms, times_used, expires_at_ms
            FROM $TABLE_BROKEN_PROMISES_AND_GAGS
            WHERE expires_at_ms > ?
            ORDER BY created_at_ms DESC
            """.trimIndent(),
            arrayOf(nowMs.toString())
        ).use { c ->
            while (c.moveToNext()) {
                val summary = decryptField(c.getString(2).orEmpty())
                if (summary.isNotBlank()) {
                    out.add(
                        BrokenPromiseOrGagRecord(
                            id = c.getString(0),
                            type = PromiseOrGagType.fromWire(c.getString(1)),
                            summary = summary,
                            createdAtMs = c.getLong(3),
                            cooldownUntilMs = c.getLong(4),
                            timesUsed = c.getInt(5),
                            expiresAtMs = c.getLong(6)
                        )
                    )
                }
            }
        }
        return out
    }

    @Synchronized
    fun markPromiseOrGagUsed(
        id: String,
        nowMs: Long = System.currentTimeMillis(),
        cooldownMs: Long = BrokenPromiseOrGagRecord.DEFAULT_COOLDOWN_MS
    ): Int {
        ensureSupplementalPhase3SchemaLocked(writableDatabase)
        val cleanId = id.trim()
        if (cleanId.isEmpty()) return 0
        val effectiveCooldown = cooldownMs.coerceAtLeast(BrokenPromiseOrGagRecord.DEFAULT_COOLDOWN_MS)
        var currentUses = 0
        readableDatabase.rawQuery(
            "SELECT times_used FROM $TABLE_BROKEN_PROMISES_AND_GAGS WHERE id = ? LIMIT 1",
            arrayOf(cleanId)
        ).use { c ->
            if (!c.moveToFirst()) return 0
            currentUses = c.getInt(0)
        }
        val cv = ContentValues().apply {
            put("times_used", (currentUses + 1).coerceAtMost(BrokenPromiseOrGagRecord.MAX_USES))
            put("cooldown_until_ms", nowMs + effectiveCooldown)
        }
        return writableDatabase.update(TABLE_BROKEN_PROMISES_AND_GAGS, cv, "id = ?", arrayOf(cleanId))
    }

    @Synchronized
    fun pruneExpiredPromisesAndGags(nowMs: Long = System.currentTimeMillis()): Int {
        ensureSupplementalPhase3SchemaLocked(writableDatabase)
        return pruneExpiredPromisesAndGagsLocked(nowMs)
    }

    private fun pruneExpiredPromisesAndGagsLocked(nowMs: Long): Int {
        return runCatching {
            writableDatabase.delete(
                TABLE_BROKEN_PROMISES_AND_GAGS,
                "expires_at_ms <= ?",
                arrayOf(nowMs.toString())
            )
        }.getOrDefault(0)
    }

    @Synchronized
    fun enqueueCuriosityItems(
        items: List<CuriosityQueueItem>,
        nowMs: Long = System.currentTimeMillis()
    ): Int {
        ensureSupplementalPhase3SchemaLocked(writableDatabase)
        pruneExpiredCuriosityQueueLocked(nowMs)
        var inserted = 0
        for (item in items) {
            val cleanAngle = PromiseAndGagSanitizer.sanitizeZeroLeak(item.realLifePromptAngle)
            if (cleanAngle.isBlank()) continue
            val created = if (item.createdAtMs > 0L) item.createdAtMs else nowMs
            val expires = if (item.expiresAtMs > created) item.expiresAtMs else created + CuriosityQueueItem.DEFAULT_TTL_MS
            val cv = ContentValues().apply {
                put("id", item.id.ifBlank { "cur_${UUID.randomUUID().toString().take(10)}" })
                put("vibe_tag", item.vibeTag.trim().ifEmpty { "[VIBE]" })
                put("real_life_prompt_angle_enc", encryptField(cleanAngle))
                put("created_at_ms", created)
                put("expires_at_ms", expires)
                put("consumed", if (item.consumed) 1 else 0)
            }
            val rowId = writableDatabase.insertWithOnConflict(
                TABLE_CURIOSITY_QUEUE,
                null,
                cv,
                SQLiteDatabase.CONFLICT_REPLACE
            )
            if (rowId != -1L) inserted++
        }
        return inserted
    }

    @Synchronized
    fun peekUnconsumedCuriosityItems(
        nowMs: Long = System.currentTimeMillis(),
        limit: Int = 5
    ): List<CuriosityQueueItem> {
        ensureSupplementalPhase3SchemaLocked(writableDatabase)
        pruneExpiredCuriosityQueueLocked(nowMs)
        val out = mutableListOf<CuriosityQueueItem>()
        readableDatabase.rawQuery(
            """
            SELECT id, vibe_tag, real_life_prompt_angle_enc, created_at_ms, expires_at_ms, consumed
            FROM $TABLE_CURIOSITY_QUEUE
            WHERE consumed = 0 AND expires_at_ms > ?
            ORDER BY created_at_ms DESC
            LIMIT ?
            """.trimIndent(),
            arrayOf(nowMs.toString(), limit.coerceIn(1, 20).toString())
        ).use { c ->
            while (c.moveToNext()) {
                val angle = decryptField(c.getString(2).orEmpty())
                if (angle.isNotBlank()) {
                    out.add(
                        CuriosityQueueItem(
                            id = c.getString(0),
                            vibeTag = c.getString(1).orEmpty(),
                            realLifePromptAngle = angle,
                            createdAtMs = c.getLong(3),
                            expiresAtMs = c.getLong(4),
                            consumed = c.getInt(5) != 0
                        )
                    )
                }
            }
        }
        return out
    }

    @Synchronized
    fun consumeCuriosityItem(id: String): Int {
        ensureSupplementalPhase3SchemaLocked(writableDatabase)
        val cleanId = id.trim()
        if (cleanId.isEmpty()) return 0
        val cv = ContentValues().apply { put("consumed", 1) }
        return writableDatabase.update(TABLE_CURIOSITY_QUEUE, cv, "id = ?", arrayOf(cleanId))
    }

    @Synchronized
    fun pruneExpiredCuriosityQueue(nowMs: Long = System.currentTimeMillis()): Int {
        ensureSupplementalPhase3SchemaLocked(writableDatabase)
        return pruneExpiredCuriosityQueueLocked(nowMs)
    }

    private fun pruneExpiredCuriosityQueueLocked(nowMs: Long): Int {
        return runCatching {
            writableDatabase.delete(
                TABLE_CURIOSITY_QUEUE,
                "expires_at_ms <= ?",
                arrayOf(nowMs.toString())
            )
        }.getOrDefault(0)
    }

    @Synchronized
    fun deletePromisesOrGagsMatchingFact(fact: String): Int {
        ensureSupplementalPhase3SchemaLocked(writableDatabase)
        val normFact = MemoryTopicHasher.normalizeFactKey(fact)
        if (normFact.length < 6) return 0
        val snippet = normFact.take(28)
        val idsToDelete = mutableListOf<String>()
        readableDatabase.rawQuery(
            "SELECT id, summary_enc FROM $TABLE_BROKEN_PROMISES_AND_GAGS",
            null
        ).use { c ->
            while (c.moveToNext()) {
                val id = c.getString(0).orEmpty()
                val summary = decryptField(c.getString(1).orEmpty())
                val normRow = MemoryTopicHasher.normalizeFactKey(summary)
                if (normRow == normFact ||
                    normRow.contains(snippet) ||
                    (normRow.length >= 10 && normFact.contains(normRow.take(28)))
                ) {
                    if (id.isNotBlank()) idsToDelete.add(id)
                }
            }
        }
        var deleted = 0
        for (id in idsToDelete) {
            deleted += writableDatabase.delete(TABLE_BROKEN_PROMISES_AND_GAGS, "id = ?", arrayOf(id))
        }
        return deleted
    }

    @Synchronized
    fun deleteCuriosityItemsMatchingFact(fact: String): Int {
        ensureSupplementalPhase3SchemaLocked(writableDatabase)
        val normFact = MemoryTopicHasher.normalizeFactKey(fact)
        if (normFact.length < 6) return 0
        val snippet = normFact.take(28)
        val idsToDelete = mutableListOf<String>()
        readableDatabase.rawQuery(
            "SELECT id, real_life_prompt_angle_enc FROM $TABLE_CURIOSITY_QUEUE",
            null
        ).use { c ->
            while (c.moveToNext()) {
                val id = c.getString(0).orEmpty()
                val angle = decryptField(c.getString(1).orEmpty())
                val normRow = MemoryTopicHasher.normalizeFactKey(angle)
                if (normRow == normFact ||
                    normRow.contains(snippet) ||
                    (normRow.length >= 10 && normFact.contains(normRow.take(28)))
                ) {
                    if (id.isNotBlank()) idsToDelete.add(id)
                }
            }
        }
        var deleted = 0
        for (id in idsToDelete) {
            deleted += writableDatabase.delete(TABLE_CURIOSITY_QUEUE, "id = ?", arrayOf(id))
        }
        return deleted
    }

    @Synchronized
    fun clearAllPromisesAndGags(): Int {
        ensureSupplementalPhase3SchemaLocked(writableDatabase)
        return writableDatabase.delete(TABLE_BROKEN_PROMISES_AND_GAGS, null, null)
    }

    @Synchronized
    fun clearAllCuriosityQueue(): Int {
        ensureSupplementalPhase3SchemaLocked(writableDatabase)
        return writableDatabase.delete(TABLE_CURIOSITY_QUEUE, null, null)
    }

    // -------------------------------------------------------------------------
    // V3 Ultra Encrypted SQLite v17: jarvis_affective_state & emotional_memory_imprints
    // -------------------------------------------------------------------------

    @Synchronized
    fun getAffectiveState(): JarvisAffectiveStateRecord {
        ensureSupplementalPhase3SchemaLocked(writableDatabase)
        readableDatabase.rawQuery(
            """
            SELECT valence, arousal, attachment, hurt_score, afterglow_tag,
                   afterglow_expires_at_ms, last_interaction_at_ms, last_decay_at_ms,
                   dominant_drive, hurt_cleared_at_ms, last_hurt_increment_at_ms,
                   momentum_state, banter_combo_count
            FROM $TABLE_JARVIS_AFFECTIVE_STATE
            WHERE id = ?
            LIMIT 1
            """.trimIndent(),
            arrayOf(AFFECTIVE_STATE_PRIMARY_ID)
        ).use { c ->
            if (!c.moveToFirst()) return JarvisAffectiveStateRecord()
            return JarvisAffectiveStateRecord(
                valence = c.getFloat(0).coerceIn(0f, 100f),
                arousal = c.getFloat(1).coerceIn(0f, 100f),
                attachment = c.getFloat(2).coerceIn(0f, 100f),
                hurtScore = c.getFloat(3).coerceIn(0f, JarvisAffectiveStateRecord.MAX_HURT_SCORE),
                afterglowTag = AfterglowTag.fromWire(c.getString(4)),
                afterglowExpiresAtMillis = c.getLong(5).coerceAtLeast(0L),
                lastInteractionAtMillis = c.getLong(6).coerceAtLeast(0L),
                lastDecayAtMillis = c.getLong(7).coerceAtLeast(0L),
                dominantDrive = DominantInternalDrive.fromWire(c.getString(8)),
                hurtClearedAtMillis = c.getLong(9).coerceAtLeast(0L),
                lastHurtIncrementAtMillis = c.getLong(10).coerceAtLeast(0L),
                momentumState = EmotionalMomentumState.fromWire(c.getString(11)),
                banterComboCount = c.getInt(12).coerceAtLeast(0)
            )
        }
    }

    @Synchronized
    fun upsertAffectiveState(state: JarvisAffectiveStateRecord): JarvisAffectiveStateRecord {
        ensureSupplementalPhase3SchemaLocked(writableDatabase)
        val clamped = state.copy(
            valence = state.valence.coerceIn(0f, 100f),
            arousal = state.arousal.coerceIn(0f, 100f),
            attachment = state.attachment.coerceIn(0f, 100f),
            hurtScore = state.hurtScore.coerceIn(0f, JarvisAffectiveStateRecord.MAX_HURT_SCORE),
            afterglowExpiresAtMillis = state.afterglowExpiresAtMillis.coerceAtLeast(0L),
            lastInteractionAtMillis = state.lastInteractionAtMillis.coerceAtLeast(0L),
            lastDecayAtMillis = state.lastDecayAtMillis.coerceAtLeast(0L),
            hurtClearedAtMillis = state.hurtClearedAtMillis.coerceAtLeast(0L),
            lastHurtIncrementAtMillis = state.lastHurtIncrementAtMillis.coerceAtLeast(0L),
            banterComboCount = state.banterComboCount.coerceAtLeast(0)
        )
        val cv = ContentValues().apply {
            put("id", AFFECTIVE_STATE_PRIMARY_ID)
            put("valence", clamped.valence)
            put("arousal", clamped.arousal)
            put("attachment", clamped.attachment)
            put("hurt_score", clamped.hurtScore)
            put("afterglow_tag", clamped.afterglowTag.wireValue)
            put("afterglow_expires_at_ms", clamped.afterglowExpiresAtMillis)
            put("last_interaction_at_ms", clamped.lastInteractionAtMillis)
            put("last_decay_at_ms", clamped.lastDecayAtMillis)
            put("dominant_drive", clamped.dominantDrive.wireValue)
            put("hurt_cleared_at_ms", clamped.hurtClearedAtMillis)
            put("last_hurt_increment_at_ms", clamped.lastHurtIncrementAtMillis)
            put("momentum_state", clamped.momentumState.wireValue)
            put("banter_combo_count", clamped.banterComboCount)
        }
        writableDatabase.insertWithOnConflict(
            TABLE_JARVIS_AFFECTIVE_STATE,
            null,
            cv,
            SQLiteDatabase.CONFLICT_REPLACE
        )
        return clamped
    }

    @Synchronized
    fun resetAffectiveState(
        attachmentFloor: Float = JarvisAffectiveStateRecord.DEFAULT_ATTACHMENT,
        nowMs: Long = System.currentTimeMillis()
    ): JarvisAffectiveStateRecord {
        val fresh = JarvisAffectiveStateRecord(
            valence = JarvisAffectiveStateRecord.DEFAULT_VALENCE,
            arousal = JarvisAffectiveStateRecord.DEFAULT_AROUSAL,
            attachment = maxOf(JarvisAffectiveStateRecord.DEFAULT_ATTACHMENT, attachmentFloor).coerceIn(0f, 100f),
            hurtScore = JarvisAffectiveStateRecord.DEFAULT_HURT_SCORE,
            afterglowTag = AfterglowTag.NONE,
            afterglowExpiresAtMillis = 0L,
            lastInteractionAtMillis = nowMs,
            lastDecayAtMillis = nowMs,
            dominantDrive = DominantInternalDrive.NONE,
            hurtClearedAtMillis = nowMs,
            lastHurtIncrementAtMillis = 0L,
            momentumState = EmotionalMomentumState.STEADY,
            banterComboCount = 0
        )
        return upsertAffectiveState(fresh)
    }

    @Synchronized
    fun insertEmotionalImprint(record: EmotionalMemoryImprintRecord): EmotionalMemoryImprintRecord? {
        ensureSupplementalPhase3SchemaLocked(writableDatabase)
        if (PromiseAndGagSanitizer.containsBlockedSecret(record.summary)) return null
        val sanitized = PromiseAndGagSanitizer.sanitizeZeroLeak(record.summary)
        if (sanitized.isBlank()) return null

        val normNew = MemoryTopicHasher.normalizeFactKey(sanitized)
        val existing = getAllEmotionalImprintsLocked(limit = 40).firstOrNull {
            MemoryTopicHasher.normalizeFactKey(it.summary) == normNew &&
                it.jarvisEmotionTag == record.jarvisEmotionTag
        }
        if (existing != null) {
            return existing
        }

        val finalRecord = record.copy(
            id = record.id.ifBlank { "imp_${UUID.randomUUID().toString().take(10)}" },
            linkedMemoryId = record.linkedMemoryId?.trim()?.takeIf { it.isNotEmpty() },
            summary = sanitized,
            emotionalImpact = record.emotionalImpact.coerceIn(1, 10),
            createdAtMillis = if (record.createdAtMillis > 0L) record.createdAtMillis else System.currentTimeMillis()
        )
        val cv = ContentValues().apply {
            put("id", finalRecord.id)
            if (finalRecord.linkedMemoryId != null) {
                put("linked_memory_id", finalRecord.linkedMemoryId)
            } else {
                putNull("linked_memory_id")
            }
            put("jarvis_emotion_tag", finalRecord.jarvisEmotionTag.wireValue)
            put("summary_enc", encryptField(finalRecord.summary))
            put("emotional_impact", finalRecord.emotionalImpact)
            put("unresolved_tension", if (finalRecord.unresolvedTension) 1 else 0)
            put("created_at_ms", finalRecord.createdAtMillis)
            if (finalRecord.followedUpAtMillis != null) {
                put("followed_up_at_ms", finalRecord.followedUpAtMillis)
            } else {
                putNull("followed_up_at_ms")
            }
        }
        writableDatabase.insertWithOnConflict(
            TABLE_EMOTIONAL_MEMORY_IMPRINTS,
            null,
            cv,
            SQLiteDatabase.CONFLICT_REPLACE
        )
        return finalRecord
    }

    @Synchronized
    fun getAllEmotionalImprints(limit: Int = 50): List<EmotionalMemoryImprintRecord> {
        ensureSupplementalPhase3SchemaLocked(writableDatabase)
        return getAllEmotionalImprintsLocked(limit)
    }

    private fun getAllEmotionalImprintsLocked(limit: Int): List<EmotionalMemoryImprintRecord> {
        val out = mutableListOf<EmotionalMemoryImprintRecord>()
        readableDatabase.rawQuery(
            """
            SELECT id, linked_memory_id, jarvis_emotion_tag, summary_enc, emotional_impact,
                   unresolved_tension, created_at_ms, followed_up_at_ms
            FROM $TABLE_EMOTIONAL_MEMORY_IMPRINTS
            ORDER BY created_at_ms DESC
            LIMIT ?
            """.trimIndent(),
            arrayOf(limit.coerceIn(1, 200).toString())
        ).use { c ->
            while (c.moveToNext()) {
                val summary = decryptField(c.getString(3).orEmpty())
                if (summary.isNotBlank()) {
                    out.add(
                        EmotionalMemoryImprintRecord(
                            id = c.getString(0),
                            linkedMemoryId = if (c.isNull(1)) null else c.getString(1),
                            jarvisEmotionTag = EmotionalImprintTag.fromWire(c.getString(2)),
                            summary = summary,
                            emotionalImpact = c.getInt(4).coerceIn(1, 10),
                            unresolvedTension = c.getInt(5) != 0,
                            createdAtMillis = c.getLong(6),
                            followedUpAtMillis = if (c.isNull(7)) null else c.getLong(7)
                        )
                    )
                }
            }
        }
        return out
    }

    /**
     * Returns at most top [limit] (default 2) emotional imprints for `UnifiedJarvisSoulProvider`:
     * strictly prioritizes `unresolvedTension == true` within 48h that have NEVER been followed up
     * (`followedUpAtMillis == null`, Safeguard #3 single follow-up guard), then recent high-impact imprints.
     */
    @Synchronized
    fun getTopEmotionalImprintsForPrompt(
        nowMs: Long = System.currentTimeMillis(),
        limit: Int = 2
    ): List<EmotionalMemoryImprintRecord> {
        ensureSupplementalPhase3SchemaLocked(writableDatabase)
        val all = getAllEmotionalImprintsLocked(limit = 40)
        val maxItems = limit.coerceIn(1, 2)
        val unresolved = all
            .filter { it.isUnresolvedWithin48hAt(nowMs) }
            .sortedWith(
                compareByDescending<EmotionalMemoryImprintRecord> { it.emotionalImpact }
                    .thenByDescending { it.createdAtMillis }
            )
        val remaining = all
            .filter { it !in unresolved && it.followedUpAtMillis == null && (nowMs - it.createdAtMillis) in 0L..(7L * 24L * 3600_000L) }
            .sortedWith(
                compareByDescending<EmotionalMemoryImprintRecord> { it.emotionalImpact }
                    .thenByDescending { it.createdAtMillis }
            )
        return (unresolved + remaining).take(maxItems)
    }

    @Synchronized
    fun markEmotionalImprintFollowedUp(id: String, followedUpAtMs: Long = System.currentTimeMillis()): Int {
        ensureSupplementalPhase3SchemaLocked(writableDatabase)
        val cleanId = id.trim()
        if (cleanId.isEmpty()) return 0
        val cv = ContentValues().apply {
            put("followed_up_at_ms", followedUpAtMs)
            put("unresolved_tension", 0)
        }
        return writableDatabase.update(
            TABLE_EMOTIONAL_MEMORY_IMPRINTS,
            cv,
            "id = ? AND followed_up_at_ms IS NULL",
            arrayOf(cleanId)
        )
    }

    @Synchronized
    fun deleteEmotionalImprintsByLinkedMemoryId(memoryId: String): Int {
        ensureSupplementalPhase3SchemaLocked(writableDatabase)
        val cleanId = memoryId.trim()
        if (cleanId.isEmpty()) return 0
        return writableDatabase.delete(
            TABLE_EMOTIONAL_MEMORY_IMPRINTS,
            "linked_memory_id = ?",
            arrayOf(cleanId)
        )
    }

    @Synchronized
    fun deleteEmotionalImprintsMatchingFact(fact: String): Int {
        ensureSupplementalPhase3SchemaLocked(writableDatabase)
        val normFact = MemoryTopicHasher.normalizeFactKey(fact)
        if (normFact.length < 6) return 0
        val snippet = normFact.take(28)
        val idsToDelete = mutableListOf<String>()
        readableDatabase.rawQuery(
            "SELECT id, summary_enc FROM $TABLE_EMOTIONAL_MEMORY_IMPRINTS",
            null
        ).use { c ->
            while (c.moveToNext()) {
                val id = c.getString(0).orEmpty()
                val summary = decryptField(c.getString(1).orEmpty())
                val normRow = MemoryTopicHasher.normalizeFactKey(summary)
                if (normRow == normFact ||
                    normRow.contains(snippet) ||
                    (normRow.length >= 10 && normFact.contains(normRow.take(28)))
                ) {
                    if (id.isNotBlank()) idsToDelete.add(id)
                }
            }
        }
        var deleted = 0
        for (id in idsToDelete) {
            deleted += writableDatabase.delete(TABLE_EMOTIONAL_MEMORY_IMPRINTS, "id = ?", arrayOf(id))
        }
        return deleted
    }

    @Synchronized
    fun clearAllEmotionalImprints(): Int {
        ensureSupplementalPhase3SchemaLocked(writableDatabase)
        return writableDatabase.delete(TABLE_EMOTIONAL_MEMORY_IMPRINTS, null, null)
    }

    // =========================================================================
    // V4.5 Additive Encrypted SQLite v18 Accessors & WAL Diagnostics
    // =========================================================================

    @Synchronized
    fun querySqliteJournalMode(): String {
        return runCatching {
            writableDatabase.rawQuery("PRAGMA journal_mode", null).use { c ->
                if (c.moveToFirst()) c.getString(0)?.lowercase(Locale.ROOT).orEmpty() else ""
            }
        }.getOrDefault("")
    }

    @Synchronized
    fun querySqliteBusyTimeoutMs(): Int {
        return runCatching {
            val db = writableDatabase
            if (!db.isReadOnly && !db.inTransaction()) {
                db.runSafeWriteTransaction(maxAttempts = 1) {
                    db.rawQuery("PRAGMA busy_timeout", null).use { c ->
                        if (c.moveToFirst()) c.getInt(0) else 0
                    }
                }
            } else {
                db.rawQuery("PRAGMA busy_timeout", null).use { c ->
                    if (c.moveToFirst()) c.getInt(0) else 0
                }
            }
        }.getOrDefault(0)
    }

    // --- 1. shared_slang_vault ---

    private fun normalizeSlangKey(raw: String): String =
        raw.trim().lowercase(Locale.ROOT).replace(Regex("\\s+"), " ")

    private fun computeDeterministicSlangHashKey(normalizedPhrase: String): String {
        return runCatching {
            val digest = java.security.MessageDigest.getInstance("SHA-256")
                .digest("slang:$normalizedPhrase".toByteArray(Charsets.UTF_8))
            "slang_" + digest.take(16).joinToString("") { b -> "%02x".format(Locale.US, b) }
        }.getOrElse {
            "slang_${normalizedPhrase.hashCode()}"
        }
    }

    @Synchronized
    fun upsertSharedSlang(record: SharedSlangRecord) {
        ensureSupplementalPhase3SchemaLocked(writableDatabase)
        val norm = normalizeSlangKey(record.phrase)
        if (norm.isBlank()) return
        val hashKey = computeDeterministicSlangHashKey(norm)
        if (norm != hashKey) {
            writableDatabase.delete(TABLE_SHARED_SLANG_VAULT, "phrase = ?", arrayOf(norm))
        }
        val cv = ContentValues().apply {
            put("phrase", hashKey)
            put("phrase_enc", encryptField(norm))
            put("usage_count", record.usageCount.coerceAtLeast(1))
            put("distinct_days", record.distinctDays.coerceAtLeast(1))
            put("last_seen_day_key", record.lastSeenDayKey)
            put("last_used_by_jarvis_at", record.lastUsedByJarvisAt)
            put("approved", if (record.approved) 1 else 0)
        }
        writableDatabase.insertWithOnConflict(TABLE_SHARED_SLANG_VAULT, null, cv, SQLiteDatabase.CONFLICT_REPLACE)
    }

    @Synchronized
    fun getSharedSlang(phrase: String): SharedSlangRecord? {
        ensureSupplementalPhase3SchemaLocked(writableDatabase)
        val norm = normalizeSlangKey(phrase)
        if (norm.isBlank()) return null
        val hashKey = computeDeterministicSlangHashKey(norm)
        readableDatabase.rawQuery(
            "SELECT phrase, phrase_enc, usage_count, distinct_days, last_seen_day_key, last_used_by_jarvis_at, approved FROM $TABLE_SHARED_SLANG_VAULT WHERE phrase = ? OR phrase = ? LIMIT 1",
            arrayOf(hashKey, norm)
        ).use { c ->
            if (!c.moveToFirst()) return null
            val storedKey = c.getString(0).orEmpty()
            val enc = c.getString(1).orEmpty()
            val resolvedPhrase = decryptField(enc).ifBlank { storedKey }
            return SharedSlangRecord(
                phrase = resolvedPhrase,
                usageCount = c.getInt(2),
                distinctDays = c.getInt(3),
                lastSeenDayKey = c.getString(4).orEmpty(),
                lastUsedByJarvisAt = c.getLong(5),
                approved = c.getInt(6) != 0
            )
        }
    }

    @Synchronized
    fun getApprovedSharedSlang(limit: Int = 3): List<SharedSlangRecord> {
        ensureSupplementalPhase3SchemaLocked(writableDatabase)
        val out = mutableListOf<SharedSlangRecord>()
        readableDatabase.rawQuery(
            "SELECT phrase, phrase_enc, usage_count, distinct_days, last_seen_day_key, last_used_by_jarvis_at, approved FROM $TABLE_SHARED_SLANG_VAULT WHERE approved = 1 ORDER BY usage_count DESC, last_used_by_jarvis_at ASC LIMIT ?",
            arrayOf(limit.coerceIn(1, 12).toString())
        ).use { c ->
            while (c.moveToNext()) {
                val storedKey = c.getString(0).orEmpty()
                val enc = c.getString(1).orEmpty()
                val resolvedPhrase = decryptField(enc).ifBlank { storedKey }
                out.add(
                    SharedSlangRecord(
                        phrase = resolvedPhrase,
                        usageCount = c.getInt(2),
                        distinctDays = c.getInt(3),
                        lastSeenDayKey = c.getString(4).orEmpty(),
                        lastUsedByJarvisAt = c.getLong(5),
                        approved = true
                    )
                )
            }
        }
        return out
    }

    @Synchronized
    fun markSharedSlangUsedByJarvis(phrase: String, nowMs: Long) {
        ensureSupplementalPhase3SchemaLocked(writableDatabase)
        val norm = normalizeSlangKey(phrase)
        if (norm.isBlank()) return
        val hashKey = computeDeterministicSlangHashKey(norm)
        val cv = ContentValues().apply { put("last_used_by_jarvis_at", nowMs) }
        writableDatabase.update(TABLE_SHARED_SLANG_VAULT, cv, "phrase = ? OR phrase = ?", arrayOf(hashKey, norm))
    }

    // --- 2. lore_vault ---

    @Synchronized
    fun upsertLoreItem(record: LoreVaultRecord) {
        ensureSupplementalPhase3SchemaLocked(writableDatabase)
        val id = record.id.ifBlank { "lore_${UUID.randomUUID().toString().take(10)}" }
        val cv = ContentValues().apply {
            put("id", id)
            put("lore_title_enc", encryptField(record.loreTitle.trim().take(80)))
            put("summary_enc", encryptField(record.summary.trim().take(240)))
            put("laugh_trigger_count", record.laughTriggerCount.coerceAtLeast(1))
            put("last_referenced_at", record.lastReferencedAt)
            put("anniversary_epoch_day", record.anniversaryEpochDay)
        }
        writableDatabase.insertWithOnConflict(TABLE_LORE_VAULT, null, cv, SQLiteDatabase.CONFLICT_REPLACE)
    }

    @Synchronized
    fun getTopLoreItems(limit: Int = 2, minLaughTriggers: Int = 2): List<LoreVaultRecord> {
        ensureSupplementalPhase3SchemaLocked(writableDatabase)
        val out = mutableListOf<LoreVaultRecord>()
        readableDatabase.rawQuery(
            "SELECT id, lore_title_enc, summary_enc, laugh_trigger_count, last_referenced_at, anniversary_epoch_day FROM $TABLE_LORE_VAULT WHERE laugh_trigger_count >= ? ORDER BY laugh_trigger_count DESC, last_referenced_at ASC LIMIT ?",
            arrayOf(minLaughTriggers.toString(), limit.coerceIn(1, 20).toString())
        ).use { c ->
            while (c.moveToNext()) {
                out.add(
                    LoreVaultRecord(
                        id = c.getString(0),
                        loreTitle = decryptField(c.getString(1).orEmpty()),
                        summary = decryptField(c.getString(2).orEmpty()),
                        laughTriggerCount = c.getInt(3),
                        lastReferencedAt = c.getLong(4),
                        anniversaryEpochDay = c.getLong(5)
                    )
                )
            }
        }
        return out
    }

    @Synchronized
    fun getAllLoreItems(): List<LoreVaultRecord> = getTopLoreItems(limit = 20, minLaughTriggers = 1)

    @Synchronized
    fun markLoreReferenced(id: String, nowMs: Long) {
        ensureSupplementalPhase3SchemaLocked(writableDatabase)
        val cv = ContentValues().apply { put("last_referenced_at", nowMs) }
        writableDatabase.update(TABLE_LORE_VAULT, cv, "id = ?", arrayOf(id))
    }

    // --- 3. daydream_sparks (strict 48h TTL) ---

    @Synchronized
    fun insertDaydreamSpark(record: DaydreamSparkRecord) {
        ensureSupplementalPhase3SchemaLocked(writableDatabase)
        val id = record.id.ifBlank { "spark_${UUID.randomUUID().toString().take(10)}" }
        val cv = ContentValues().apply {
            put("id", id)
            put("linked_memory_ids", record.linkedMemoryIds)
            put("spark_angle_enc", encryptField(record.sparkAngle.trim().take(220)))
            put("expires_at", record.expiresAt)
            put("consumed", if (record.consumed) 1 else 0)
        }
        writableDatabase.insertWithOnConflict(TABLE_DAYDREAM_SPARKS, null, cv, SQLiteDatabase.CONFLICT_REPLACE)
    }

    @Synchronized
    fun pruneExpiredDaydreamSparks(nowMs: Long): Int {
        ensureSupplementalPhase3SchemaLocked(writableDatabase)
        return writableDatabase.delete(TABLE_DAYDREAM_SPARKS, "expires_at <= ?", arrayOf(nowMs.toString()))
    }

    @Synchronized
    fun getUnconsumedDaydreamSparks(nowMs: Long, limit: Int = 2): List<DaydreamSparkRecord> {
        ensureSupplementalPhase3SchemaLocked(writableDatabase)
        pruneExpiredDaydreamSparks(nowMs)
        val out = mutableListOf<DaydreamSparkRecord>()
        readableDatabase.rawQuery(
            "SELECT id, linked_memory_ids, spark_angle_enc, expires_at, consumed FROM $TABLE_DAYDREAM_SPARKS WHERE consumed = 0 AND expires_at > ? ORDER BY expires_at ASC LIMIT ?",
            arrayOf(nowMs.toString(), limit.coerceIn(1, 10).toString())
        ).use { c ->
            while (c.moveToNext()) {
                out.add(
                    DaydreamSparkRecord(
                        id = c.getString(0),
                        linkedMemoryIds = c.getString(1).orEmpty(),
                        sparkAngle = decryptField(c.getString(2).orEmpty()),
                        expiresAt = c.getLong(3),
                        consumed = c.getInt(4) != 0
                    )
                )
            }
        }
        return out
    }

    @Synchronized
    fun consumeDaydreamSpark(id: String) {
        ensureSupplementalPhase3SchemaLocked(writableDatabase)
        val cv = ContentValues().apply { put("consumed", 1) }
        writableDatabase.update(TABLE_DAYDREAM_SPARKS, cv, "id = ?", arrayOf(id))
    }

    // --- 4. active_story_arcs (max 3 active, 21d auto-archive) ---

    @Synchronized
    fun upsertStoryArc(record: ActiveStoryArcRecord) {
        ensureSupplementalPhase3SchemaLocked(writableDatabase)
        val id = record.id.ifBlank { "arc_${UUID.randomUUID().toString().take(10)}" }
        val cv = ContentValues().apply {
            put("id", id)
            put("arc_title_enc", encryptField(record.arcTitle.trim().take(90)))
            put("status", record.status.wireValue)
            put("latest_update_enc", encryptField(record.latestUpdate.trim().take(240)))
            put("updated_at", record.updatedAt)
        }
        writableDatabase.insertWithOnConflict(TABLE_ACTIVE_STORY_ARCS, null, cv, SQLiteDatabase.CONFLICT_REPLACE)
    }

    @Synchronized
    fun archiveStaleStoryArcs(nowMs: Long): Int {
        ensureSupplementalPhase3SchemaLocked(writableDatabase)
        val cutoff = nowMs - ActiveStoryArcRecord.AUTO_ARCHIVE_IDLE_MS
        val cv = ContentValues().apply { put("status", StoryArcStatus.RESOLVED.wireValue) }
        return writableDatabase.update(
            TABLE_ACTIVE_STORY_ARCS,
            cv,
            "status != ? AND updated_at < ?",
            arrayOf(StoryArcStatus.RESOLVED.wireValue, cutoff.toString())
        )
    }

    @Synchronized
    fun getActiveStoryArcs(nowMs: Long, limit: Int = ActiveStoryArcRecord.MAX_ACTIVE_ARCS): List<ActiveStoryArcRecord> {
        ensureSupplementalPhase3SchemaLocked(writableDatabase)
        archiveStaleStoryArcs(nowMs)
        val out = mutableListOf<ActiveStoryArcRecord>()
        readableDatabase.rawQuery(
            "SELECT id, arc_title_enc, status, latest_update_enc, updated_at FROM $TABLE_ACTIVE_STORY_ARCS WHERE status != ? ORDER BY updated_at DESC LIMIT ?",
            arrayOf(StoryArcStatus.RESOLVED.wireValue, limit.coerceIn(1, 10).toString())
        ).use { c ->
            while (c.moveToNext()) {
                out.add(
                    ActiveStoryArcRecord(
                        id = c.getString(0),
                        arcTitle = decryptField(c.getString(1).orEmpty()),
                        status = StoryArcStatus.fromWire(c.getString(2)),
                        latestUpdate = decryptField(c.getString(3).orEmpty()),
                        updatedAt = c.getLong(4)
                    )
                )
            }
        }
        return out
    }

    // --- 5. friendly_bets (v22 additive encrypted columns) ---

    @Synchronized
    fun upsertFriendlyBet(record: FriendlyBetRecord) {
        ensureSupplementalPhase3SchemaLocked(writableDatabase)
        val id = record.id.ifBlank { record.betId.ifBlank { "bet_${UUID.randomUUID().toString().take(10)}" } }
        val resolvedBetId = record.betId.ifBlank { id }
        val resolvedTopic = record.topic.ifBlank { record.betSummary }.trim().take(200)
        val resolvedSummary = record.betSummary.ifBlank { resolvedTopic }.trim().take(200)
        val resolvedCheckAfter = if (record.checkAfterMs > 0L) record.checkAfterMs else record.targetCheckTimeMillis
        val cv = ContentValues().apply {
            put("id", id)
            put("bet_id", resolvedBetId)
            put("topic_enc", encryptField(resolvedTopic))
            put("jarvis_prediction_enc", encryptField(record.jarvisPrediction.trim().take(220)))
            put("user_stance_enc", encryptField(record.userStance.trim().take(220)))
            put("fun_stake_enc", encryptField(record.funStake.trim().take(160)))
            put("bet_summary_enc", encryptField(resolvedSummary))
            put("target_check_time_ms", resolvedCheckAfter)
            put("check_after_ms", resolvedCheckAfter)
            put("status", record.status.wireValue)
            put("created_at", record.createdAt)
        }
        writableDatabase.insertWithOnConflict(TABLE_FRIENDLY_BETS, null, cv, SQLiteDatabase.CONFLICT_REPLACE)
    }

    private fun readFriendlyBetRow(c: android.database.Cursor): FriendlyBetRecord {
        val rowId = c.getString(0).orEmpty()
        val rawBetId = c.getString(1).orEmpty().ifBlank { rowId }
        val decTopic = decryptField(c.getString(2).orEmpty())
        val decPred = decryptField(c.getString(3).orEmpty())
        val decStance = decryptField(c.getString(4).orEmpty())
        val decStake = decryptField(c.getString(5).orEmpty())
        val decSummary = decryptField(c.getString(6).orEmpty()).ifBlank { decTopic }
        val legacyCheckMs = c.getLong(7)
        val v22CheckAfterMs = c.getLong(8).let { if (it > 0L) it else legacyCheckMs }
        return FriendlyBetRecord(
            id = rowId,
            betSummary = decSummary,
            targetCheckTimeMillis = legacyCheckMs.let { if (it > 0L) it else v22CheckAfterMs },
            status = FriendlyBetStatus.fromWire(c.getString(9)),
            createdAt = c.getLong(10),
            betId = rawBetId,
            topic = decTopic.ifBlank { decSummary },
            jarvisPrediction = decPred,
            userStance = decStance,
            funStake = decStake,
            checkAfterMs = v22CheckAfterMs
        )
    }

    private val FRIENDLY_BET_SELECT_COLS =
        "id, bet_id, topic_enc, jarvis_prediction_enc, user_stance_enc, fun_stake_enc, bet_summary_enc, target_check_time_ms, check_after_ms, status, created_at"

    @Synchronized
    fun getFriendlyBetById(betId: String): FriendlyBetRecord? {
        if (betId.isBlank()) return null
        ensureSupplementalPhase3SchemaLocked(writableDatabase)
        val clean = betId.trim()
        readableDatabase.rawQuery(
            "SELECT $FRIENDLY_BET_SELECT_COLS FROM $TABLE_FRIENDLY_BETS WHERE id = ? OR bet_id = ? LIMIT 1",
            arrayOf(clean, clean)
        ).use { c ->
            return if (c.moveToFirst()) readFriendlyBetRow(c) else null
        }
    }

    @Synchronized
    fun getActiveFriendlyBet(): FriendlyBetRecord? {
        ensureSupplementalPhase3SchemaLocked(writableDatabase)
        readableDatabase.rawQuery(
            "SELECT $FRIENDLY_BET_SELECT_COLS FROM $TABLE_FRIENDLY_BETS WHERE status = ? ORDER BY created_at DESC LIMIT 1",
            arrayOf(FriendlyBetStatus.ACTIVE.wireValue)
        ).use { c ->
            return if (c.moveToFirst()) readFriendlyBetRow(c) else null
        }
    }

    @Synchronized
    fun getActiveFriendlyBets(limit: Int = 10): List<FriendlyBetRecord> {
        ensureSupplementalPhase3SchemaLocked(writableDatabase)
        val safeLimit = limit.coerceIn(1, 30)
        val out = ArrayList<FriendlyBetRecord>(safeLimit)
        readableDatabase.rawQuery(
            "SELECT $FRIENDLY_BET_SELECT_COLS FROM $TABLE_FRIENDLY_BETS WHERE status = ? ORDER BY created_at DESC LIMIT ?",
            arrayOf(FriendlyBetStatus.ACTIVE.wireValue, safeLimit.toString())
        ).use { c ->
            while (c.moveToNext()) out.add(readFriendlyBetRow(c))
        }
        return out
    }

    @Synchronized
    fun getProposedFriendlyBets(limit: Int = 10): List<FriendlyBetRecord> {
        ensureSupplementalPhase3SchemaLocked(writableDatabase)
        val safeLimit = limit.coerceIn(1, 30)
        val out = ArrayList<FriendlyBetRecord>(safeLimit)
        readableDatabase.rawQuery(
            "SELECT $FRIENDLY_BET_SELECT_COLS FROM $TABLE_FRIENDLY_BETS WHERE status = ? ORDER BY created_at DESC LIMIT ?",
            arrayOf(FriendlyBetStatus.PROPOSED.wireValue, safeLimit.toString())
        ).use { c ->
            while (c.moveToNext()) out.add(readFriendlyBetRow(c))
        }
        return out
    }

    @Synchronized
    fun getDueFriendlyBets(nowMs: Long = System.currentTimeMillis(), limit: Int = 5): List<FriendlyBetRecord> {
        ensureSupplementalPhase3SchemaLocked(writableDatabase)
        val safeLimit = limit.coerceIn(1, 20)
        val out = ArrayList<FriendlyBetRecord>(safeLimit)
        readableDatabase.rawQuery(
            "SELECT $FRIENDLY_BET_SELECT_COLS FROM $TABLE_FRIENDLY_BETS WHERE status = ? AND check_after_ms > 0 AND check_after_ms <= ? ORDER BY check_after_ms ASC LIMIT ?",
            arrayOf(FriendlyBetStatus.ACTIVE.wireValue, nowMs.toString(), safeLimit.toString())
        ).use { c ->
            while (c.moveToNext()) out.add(readFriendlyBetRow(c))
        }
        return out
    }

    @Synchronized
    fun getAllFriendlyBets(limit: Int = 40): List<FriendlyBetRecord> {
        ensureSupplementalPhase3SchemaLocked(writableDatabase)
        val safeLimit = limit.coerceIn(1, 100)
        val out = ArrayList<FriendlyBetRecord>(safeLimit)
        readableDatabase.rawQuery(
            "SELECT $FRIENDLY_BET_SELECT_COLS FROM $TABLE_FRIENDLY_BETS ORDER BY created_at DESC LIMIT ?",
            arrayOf(safeLimit.toString())
        ).use { c ->
            while (c.moveToNext()) out.add(readFriendlyBetRow(c))
        }
        return out
    }

    @Synchronized
    fun countFriendlyBetsByStatus(status: FriendlyBetStatus): Int {
        ensureSupplementalPhase3SchemaLocked(writableDatabase)
        readableDatabase.rawQuery(
            "SELECT COUNT(*) FROM $TABLE_FRIENDLY_BETS WHERE status = ?",
            arrayOf(status.wireValue)
        ).use { c ->
            return if (c.moveToFirst()) c.getInt(0) else 0
        }
    }

    @Synchronized
    fun getLatestFriendlyBetCreatedAt(): Long {
        ensureSupplementalPhase3SchemaLocked(writableDatabase)
        readableDatabase.rawQuery(
            "SELECT MAX(created_at) FROM $TABLE_FRIENDLY_BETS",
            null
        ).use { c ->
            return if (c.moveToFirst() && !c.isNull(0)) c.getLong(0) else 0L
        }
    }

    @Synchronized
    fun updateFriendlyBetStatus(id: String, status: FriendlyBetStatus) {
        ensureSupplementalPhase3SchemaLocked(writableDatabase)
        val clean = id.trim()
        val cv = ContentValues().apply { put("status", status.wireValue) }
        writableDatabase.update(TABLE_FRIENDLY_BETS, cv, "id = ? OR bet_id = ?", arrayOf(clean, clean))
    }

    // --- 6. rhythm_patterns ---

    @Synchronized
    fun upsertRhythmPattern(record: RhythmPatternRecord) {
        ensureSupplementalPhase3SchemaLocked(writableDatabase)
        val bucket = record.hourBucket.coerceIn(0, 23)
        val cv = ContentValues().apply {
            put("hour_bucket", bucket)
            put("avg_energy_score", record.avgEnergyScore.coerceIn(0f, 100f))
            put("sample_count", record.sampleCount.coerceAtLeast(0))
            if (record.ritualTag != null) put("ritual_tag", record.ritualTag.take(48)) else putNull("ritual_tag")
            put("last_ritual_fired_epoch_day", record.lastRitualFiredEpochDay)
            put("updated_at", record.updatedAt)
        }
        writableDatabase.insertWithOnConflict(TABLE_RHYTHM_PATTERNS, null, cv, SQLiteDatabase.CONFLICT_REPLACE)
    }

    @Synchronized
    fun getRhythmPattern(hourBucket: Int): RhythmPatternRecord? {
        ensureSupplementalPhase3SchemaLocked(writableDatabase)
        readableDatabase.rawQuery(
            "SELECT hour_bucket, avg_energy_score, sample_count, ritual_tag, last_ritual_fired_epoch_day, updated_at FROM $TABLE_RHYTHM_PATTERNS WHERE hour_bucket = ? LIMIT 1",
            arrayOf(hourBucket.coerceIn(0, 23).toString())
        ).use { c ->
            if (!c.moveToFirst()) return null
            return RhythmPatternRecord(
                hourBucket = c.getInt(0),
                avgEnergyScore = c.getFloat(1),
                sampleCount = c.getInt(2),
                ritualTag = if (c.isNull(3)) null else c.getString(3),
                lastRitualFiredEpochDay = c.getLong(4),
                updatedAt = c.getLong(5)
            )
        }
    }

    @Synchronized
    fun getAllRhythmPatterns(): List<RhythmPatternRecord> {
        ensureSupplementalPhase3SchemaLocked(writableDatabase)
        val out = mutableListOf<RhythmPatternRecord>()
        readableDatabase.rawQuery(
            "SELECT hour_bucket, avg_energy_score, sample_count, ritual_tag, last_ritual_fired_epoch_day, updated_at FROM $TABLE_RHYTHM_PATTERNS ORDER BY hour_bucket ASC",
            null
        ).use { c ->
            while (c.moveToNext()) {
                out.add(
                    RhythmPatternRecord(
                        hourBucket = c.getInt(0),
                        avgEnergyScore = c.getFloat(1),
                        sampleCount = c.getInt(2),
                        ritualTag = if (c.isNull(3)) null else c.getString(3),
                        lastRitualFiredEpochDay = c.getLong(4),
                        updatedAt = c.getLong(5)
                    )
                )
            }
        }
        return out
    }

    // --- 7. mutual_growth_log (max 12 rolling, >= 7d mention cooldown) ---

    @Synchronized
    fun insertMutualGrowthEntry(record: MutualGrowthRecord) {
        ensureSupplementalPhase3SchemaLocked(writableDatabase)
        val id = record.id.ifBlank { "growth_${UUID.randomUUID().toString().take(10)}" }
        val cv = ContentValues().apply {
            put("id", id)
            put("trait_shift_summary_enc", encryptField(record.traitShiftSummary.trim().take(200)))
            put("trigger_context_enc", encryptField(record.triggerContext.trim().take(160)))
            put("created_at_ms", record.createdAtMillis)
            put("last_mentioned_at_ms", record.lastMentionedAtMillis)
        }
        writableDatabase.insertWithOnConflict(TABLE_MUTUAL_GROWTH_LOG, null, cv, SQLiteDatabase.CONFLICT_REPLACE)
        // Enforce rolling max 12 entries
        runCatching {
            writableDatabase.execSQL(
                """
                DELETE FROM $TABLE_MUTUAL_GROWTH_LOG
                WHERE id NOT IN (
                    SELECT id FROM $TABLE_MUTUAL_GROWTH_LOG
                    ORDER BY created_at_ms DESC
                    LIMIT ${MutualGrowthRecord.MAX_ROLLING_ENTRIES}
                )
                """.trimIndent()
            )
        }
    }

    @Synchronized
    fun getAllMutualGrowthEntries(): List<MutualGrowthRecord> {
        ensureSupplementalPhase3SchemaLocked(writableDatabase)
        val out = mutableListOf<MutualGrowthRecord>()
        readableDatabase.rawQuery(
            "SELECT id, trait_shift_summary_enc, trigger_context_enc, created_at_ms, last_mentioned_at_ms FROM $TABLE_MUTUAL_GROWTH_LOG ORDER BY created_at_ms DESC",
            null
        ).use { c ->
            while (c.moveToNext()) {
                out.add(
                    MutualGrowthRecord(
                        id = c.getString(0),
                        traitShiftSummary = decryptField(c.getString(1).orEmpty()),
                        triggerContext = decryptField(c.getString(2).orEmpty()),
                        createdAtMillis = c.getLong(3),
                        lastMentionedAtMillis = c.getLong(4)
                    )
                )
            }
        }
        return out
    }

    @Synchronized
    fun getEligibleMutualGrowthReflection(nowMs: Long): MutualGrowthRecord? {
        val all = getAllMutualGrowthEntries()
        if (all.isEmpty()) return null
        val mostRecentMention = all.maxOfOrNull { it.lastMentionedAtMillis } ?: 0L
        if (mostRecentMention > 0L && (nowMs - mostRecentMention) < MutualGrowthRecord.MENTION_COOLDOWN_MS) {
            return null
        }
        return all.minByOrNull { it.lastMentionedAtMillis }
    }

    @Synchronized
    fun markMutualGrowthMentioned(id: String, nowMs: Long) {
        ensureSupplementalPhase3SchemaLocked(writableDatabase)
        val cv = ContentValues().apply { put("last_mentioned_at_ms", nowMs) }
        writableDatabase.update(TABLE_MUTUAL_GROWTH_LOG, cv, "id = ?", arrayOf(id))
    }

    // --- V4.5 Atomic Delete Cascade across all 7 v18 tables ---

    @Synchronized
    fun deleteV45EntriesForMemory(memoryId: String, fact: String): Int {
        ensureSupplementalPhase3SchemaLocked(writableDatabase)
        val normFact = MemoryTopicHasher.normalizeFactKey(fact)
        val snippet = if (normFact.length >= 6) normFact.take(28) else ""
        var totalDeleted = 0

        val factKeywords = normFact.split(" ")
            .filter { it.length >= 5 && it !in setOf("about", "building", "there", "their", "would", "could", "should", "thing", "really", "today") }
            .toSet()

        fun matches(candidateText: String): Boolean {
            if (snippet.isEmpty()) return false
            val normRow = MemoryTopicHasher.normalizeFactKey(candidateText)
            if (normRow == normFact ||
                normRow.contains(snippet) ||
                (normRow.length >= 8 && normFact.contains(normRow.take(28)))
            ) {
                return true
            }
            if (factKeywords.size >= 2) {
                val rowWords = normRow.split(" ").filter { it.length >= 5 }.toSet()
                if (factKeywords.intersect(rowWords).size >= 2) return true
            }
            return false
        }

        // 1. daydream_sparks (by linkedMemoryIds OR sparkAngle match)
        val sparkIds = mutableListOf<String>()
        readableDatabase.rawQuery("SELECT id, linked_memory_ids, spark_angle_enc FROM $TABLE_DAYDREAM_SPARKS", null).use { c ->
            while (c.moveToNext()) {
                val id = c.getString(0).orEmpty()
                val linked = c.getString(1).orEmpty()
                val angle = decryptField(c.getString(2).orEmpty())
                if ((memoryId.isNotBlank() && linked.contains(memoryId)) || matches(angle)) {
                    sparkIds.add(id)
                }
            }
        }
        sparkIds.forEach { totalDeleted += writableDatabase.delete(TABLE_DAYDREAM_SPARKS, "id = ?", arrayOf(it)) }

        // 2. lore_vault
        val loreIds = mutableListOf<String>()
        readableDatabase.rawQuery("SELECT id, lore_title_enc, summary_enc FROM $TABLE_LORE_VAULT", null).use { c ->
            while (c.moveToNext()) {
                val id = c.getString(0).orEmpty()
                val title = decryptField(c.getString(1).orEmpty())
                val summary = decryptField(c.getString(2).orEmpty())
                if (matches(title) || matches(summary)) loreIds.add(id)
            }
        }
        loreIds.forEach { totalDeleted += writableDatabase.delete(TABLE_LORE_VAULT, "id = ?", arrayOf(it)) }

        // 3. active_story_arcs
        val arcIds = mutableListOf<String>()
        readableDatabase.rawQuery("SELECT id, arc_title_enc, latest_update_enc FROM $TABLE_ACTIVE_STORY_ARCS", null).use { c ->
            while (c.moveToNext()) {
                val id = c.getString(0).orEmpty()
                val title = decryptField(c.getString(1).orEmpty())
                val update = decryptField(c.getString(2).orEmpty())
                if (matches(title) || matches(update)) arcIds.add(id)
            }
        }
        arcIds.forEach { totalDeleted += writableDatabase.delete(TABLE_ACTIVE_STORY_ARCS, "id = ?", arrayOf(it)) }

        // 4. friendly_bets
        val betIds = mutableListOf<String>()
        readableDatabase.rawQuery("SELECT id, bet_summary_enc, topic_enc FROM $TABLE_FRIENDLY_BETS", null).use { c ->
            while (c.moveToNext()) {
                val id = c.getString(0).orEmpty()
                val summary = decryptField(c.getString(1).orEmpty())
                val topic = decryptField(c.getString(2).orEmpty())
                if (matches(summary) || matches(topic)) betIds.add(id)
            }
        }
        betIds.forEach { totalDeleted += writableDatabase.delete(TABLE_FRIENDLY_BETS, "id = ?", arrayOf(it)) }

        // 5. mutual_growth_log
        val growthIds = mutableListOf<String>()
        readableDatabase.rawQuery("SELECT id, trait_shift_summary_enc, trigger_context_enc FROM $TABLE_MUTUAL_GROWTH_LOG", null).use { c ->
            while (c.moveToNext()) {
                val id = c.getString(0).orEmpty()
                val shift = decryptField(c.getString(1).orEmpty())
                val trig = decryptField(c.getString(2).orEmpty())
                if (matches(shift) || matches(trig)) growthIds.add(id)
            }
        }
        growthIds.forEach { totalDeleted += writableDatabase.delete(TABLE_MUTUAL_GROWTH_LOG, "id = ?", arrayOf(it)) }

        // 6. shared_slang_vault (only if phrase appears in deleted fact verbatim)
        if (snippet.isNotEmpty()) {
            val slangKeys = mutableListOf<String>()
            readableDatabase.rawQuery("SELECT phrase, phrase_enc FROM $TABLE_SHARED_SLANG_VAULT", null).use { c ->
                while (c.moveToNext()) {
                    val key = c.getString(0).orEmpty()
                    val enc = c.getString(1).orEmpty()
                    val plainPhrase = decryptField(enc).ifBlank { key }
                    if (plainPhrase.length >= 4 && normFact == MemoryTopicHasher.normalizeFactKey(plainPhrase)) {
                        slangKeys.add(key)
                    }
                }
            }
            slangKeys.forEach { totalDeleted += writableDatabase.delete(TABLE_SHARED_SLANG_VAULT, "phrase = ?", arrayOf(it)) }
        }

        return totalDeleted
    }

    @Synchronized
    fun clearAllV45Tables(): Int {
        ensureSupplementalPhase3SchemaLocked(writableDatabase)
        var total = 0
        writableDatabase.runSafeWriteTransaction {
            total += writableDatabase.delete(TABLE_SHARED_SLANG_VAULT, null, null)
            total += writableDatabase.delete(TABLE_LORE_VAULT, null, null)
            total += writableDatabase.delete(TABLE_DAYDREAM_SPARKS, null, null)
            total += writableDatabase.delete(TABLE_ACTIVE_STORY_ARCS, null, null)
            total += writableDatabase.delete(TABLE_FRIENDLY_BETS, null, null)
            total += writableDatabase.delete(TABLE_RHYTHM_PATTERNS, null, null)
            total += writableDatabase.delete(TABLE_MUTUAL_GROWTH_LOG, null, null)
        }
        return total
    }

    // =========================================================================
    // V5 Additive Encrypted SQLite v19 Accessors (6 New Tables + Atomic Cascade)
    // =========================================================================

    // --- 1. self_identity_manifest (single-row id = 1) ---

    @Synchronized
    fun upsertSelfIdentityManifest(record: SelfIdentityManifestRecord) {
        ensureSupplementalPhase3SchemaLocked(writableDatabase)
        val cv = ContentValues().apply {
            put("id", SelfIdentityManifestRecord.SINGLETON_ID)
            put("companion_name_enc", encryptField(record.companionName.trim().ifBlank { SelfIdentityManifestRecord.DEFAULT_COMPANION_NAME }.take(40)))
            put("previous_name_enc", encryptField(record.previousName?.trim().orEmpty().take(40)))
            put("renamed_at_ms", record.renamedAtMillis.coerceAtLeast(0L))
            put("creator_name_enc", encryptField(record.creatorName?.trim().orEmpty().take(60)))
            put("origin_story_enc", encryptField(record.originStory.trim().ifBlank { SelfIdentityManifestRecord.DEFAULT_ORIGIN_STORY }.take(280)))
            put("core_purpose_enc", encryptField(record.corePurpose.trim().ifBlank { SelfIdentityManifestRecord.DEFAULT_CORE_PURPOSE }.take(220)))
            put("app_version_name", record.appVersionName.trim().ifBlank { SelfIdentityManifestRecord.DEFAULT_APP_VERSION }.take(32))
            put("updated_at_ms", record.updatedAtMillis.coerceAtLeast(0L))
        }
        writableDatabase.insertWithOnConflict(TABLE_SELF_IDENTITY_MANIFEST, null, cv, SQLiteDatabase.CONFLICT_REPLACE)
    }

    @Synchronized
    fun getSelfIdentityManifest(): SelfIdentityManifestRecord? {
        ensureSupplementalPhase3SchemaLocked(writableDatabase)
        readableDatabase.rawQuery(
            "SELECT id, companion_name_enc, previous_name_enc, renamed_at_ms, creator_name_enc, origin_story_enc, core_purpose_enc, app_version_name, updated_at_ms FROM $TABLE_SELF_IDENTITY_MANIFEST WHERE id = ? LIMIT 1",
            arrayOf(SelfIdentityManifestRecord.SINGLETON_ID.toString())
        ).use { c ->
            if (!c.moveToFirst()) return null
            val prev = decryptField(c.getString(2).orEmpty()).trim().takeIf { it.isNotEmpty() }
            val creator = decryptField(c.getString(4).orEmpty()).trim().takeIf { it.isNotEmpty() }
            return SelfIdentityManifestRecord(
                id = c.getInt(0),
                companionName = decryptField(c.getString(1).orEmpty()).ifBlank { SelfIdentityManifestRecord.DEFAULT_COMPANION_NAME },
                previousName = prev,
                renamedAtMillis = c.getLong(3),
                creatorName = creator,
                originStory = decryptField(c.getString(5).orEmpty()).ifBlank { SelfIdentityManifestRecord.DEFAULT_ORIGIN_STORY },
                corePurpose = decryptField(c.getString(6).orEmpty()).ifBlank { SelfIdentityManifestRecord.DEFAULT_CORE_PURPOSE },
                appVersionName = c.getString(7)?.trim().orEmpty().ifBlank { SelfIdentityManifestRecord.DEFAULT_APP_VERSION },
                updatedAtMillis = c.getLong(8)
            )
        }
    }

    // --- 2. self_evolution_log ---

    @Synchronized
    fun insertSelfEvolutionMilestone(record: SelfEvolutionLogRecord) {
        ensureSupplementalPhase3SchemaLocked(writableDatabase)
        val id = record.id.ifBlank { "evo_${UUID.randomUUID().toString().take(10)}" }
        val cv = ContentValues().apply {
            put("id", id)
            put("milestone_type", record.milestoneType.wireValue)
            put("summary_enc", encryptField(record.summary.trim().take(240)))
            put("acknowledged", if (record.acknowledged) 1 else 0)
            put("created_at_ms", record.createdAtMillis)
        }
        writableDatabase.insertWithOnConflict(TABLE_SELF_EVOLUTION_LOG, null, cv, SQLiteDatabase.CONFLICT_REPLACE)
    }

    @Synchronized
    fun getRecentSelfEvolutionMilestones(
        limit: Int = 6,
        onlyUnacknowledged: Boolean = false
    ): List<SelfEvolutionLogRecord> {
        ensureSupplementalPhase3SchemaLocked(writableDatabase)
        val out = mutableListOf<SelfEvolutionLogRecord>()
        val sql = if (onlyUnacknowledged) {
            "SELECT id, milestone_type, summary_enc, acknowledged, created_at_ms FROM $TABLE_SELF_EVOLUTION_LOG WHERE acknowledged = 0 ORDER BY created_at_ms DESC LIMIT ?"
        } else {
            "SELECT id, milestone_type, summary_enc, acknowledged, created_at_ms FROM $TABLE_SELF_EVOLUTION_LOG ORDER BY created_at_ms DESC LIMIT ?"
        }
        readableDatabase.rawQuery(sql, arrayOf(limit.coerceIn(1, 30).toString())).use { c ->
            while (c.moveToNext()) {
                out.add(
                    SelfEvolutionLogRecord(
                        id = c.getString(0).orEmpty(),
                        milestoneType = SelfEvolutionMilestoneType.fromWire(c.getString(1)),
                        summary = decryptField(c.getString(2).orEmpty()),
                        acknowledged = c.getInt(3) != 0,
                        createdAtMillis = c.getLong(4)
                    )
                )
            }
        }
        return out
    }

    @Synchronized
    fun markSelfEvolutionMilestoneAcknowledged(id: String) {
        ensureSupplementalPhase3SchemaLocked(writableDatabase)
        val cv = ContentValues().apply { put("acknowledged", 1) }
        writableDatabase.update(TABLE_SELF_EVOLUTION_LOG, cv, "id = ?", arrayOf(id))
    }

    // --- 3. companion_opinions_vault ---

    @Synchronized
    fun upsertCompanionOpinion(record: CompanionOpinionRecord) {
        ensureSupplementalPhase3SchemaLocked(writableDatabase)
        val key = record.topicKey.trim().lowercase(Locale.ROOT).replace(Regex("\\s+"), "_").take(64)
        if (key.isBlank()) return
        val cv = ContentValues().apply {
            put("topic_key", key)
            put("stance_summary_enc", encryptField(record.stanceSummary.trim().take(220)))
            put("conviction_score", record.convictionScore.coerceIn(1, 10))
            put("last_debated_at_ms", record.lastDebatedAtMillis.coerceAtLeast(0L))
        }
        writableDatabase.insertWithOnConflict(TABLE_COMPANION_OPINIONS_VAULT, null, cv, SQLiteDatabase.CONFLICT_REPLACE)
    }

    @Synchronized
    fun getCompanionOpinion(topicKey: String): CompanionOpinionRecord? {
        ensureSupplementalPhase3SchemaLocked(writableDatabase)
        val key = topicKey.trim().lowercase(Locale.ROOT).replace(Regex("\\s+"), "_").take(64)
        if (key.isBlank()) return null
        readableDatabase.rawQuery(
            "SELECT topic_key, stance_summary_enc, conviction_score, last_debated_at_ms FROM $TABLE_COMPANION_OPINIONS_VAULT WHERE topic_key = ? LIMIT 1",
            arrayOf(key)
        ).use { c ->
            if (!c.moveToFirst()) return null
            return CompanionOpinionRecord(
                topicKey = c.getString(0).orEmpty(),
                stanceSummary = decryptField(c.getString(1).orEmpty()),
                convictionScore = c.getInt(2).coerceIn(1, 10),
                lastDebatedAtMillis = c.getLong(3)
            )
        }
    }

    @Synchronized
    fun getAllCompanionOpinions(limit: Int = 24): List<CompanionOpinionRecord> {
        ensureSupplementalPhase3SchemaLocked(writableDatabase)
        val out = mutableListOf<CompanionOpinionRecord>()
        readableDatabase.rawQuery(
            "SELECT topic_key, stance_summary_enc, conviction_score, last_debated_at_ms FROM $TABLE_COMPANION_OPINIONS_VAULT ORDER BY conviction_score DESC, last_debated_at_ms ASC LIMIT ?",
            arrayOf(limit.coerceIn(1, 40).toString())
        ).use { c ->
            while (c.moveToNext()) {
                out.add(
                    CompanionOpinionRecord(
                        topicKey = c.getString(0).orEmpty(),
                        stanceSummary = decryptField(c.getString(1).orEmpty()),
                        convictionScore = c.getInt(2).coerceIn(1, 10),
                        lastDebatedAtMillis = c.getLong(3)
                    )
                )
            }
        }
        return out
    }

    // --- 3b. opinion_evolution_deltas (SQLite v23 additive encrypted ledger) ---

    @Synchronized
    fun insertOpinionEvolutionDelta(delta: OpinionEvolutionDelta) {
        ensureSupplementalPhase3SchemaLocked(writableDatabase)
        val cleanKey = delta.topicKey.trim().lowercase(Locale.ROOT).replace(Regex("\\s+"), "_").take(64)
        val cleanEvolved = delta.evolvedStance.trim().take(220)
        if (cleanKey.isBlank() || cleanEvolved.isBlank()) return
        val cv = ContentValues().apply {
            put("topic_key", cleanKey)
            put("prev_stance_enc", encryptField(delta.previousStance.trim().take(220)))
            put("evolved_stance_enc", encryptField(cleanEvolved))
            put("reason_enc", encryptField(delta.reason.trim().take(180)))
            put("conviction_after", delta.convictionAfter.coerceIn(0, 100))
            put("created_at_ms", delta.timestampMs.coerceAtLeast(0L))
        }
        writableDatabase.insert(TABLE_OPINION_EVOLUTION_DELTAS, null, cv)
        runCatching {
            writableDatabase.execSQL(
                """
                DELETE FROM $TABLE_OPINION_EVOLUTION_DELTAS
                WHERE id NOT IN (
                    SELECT id FROM $TABLE_OPINION_EVOLUTION_DELTAS
                    ORDER BY created_at_ms DESC, id DESC
                    LIMIT 120
                )
                """.trimIndent()
            )
        }
    }

    @Synchronized
    fun getOpinionEvolutionDeltas(limit: Int = 30): List<OpinionEvolutionDelta> {
        ensureSupplementalPhase3SchemaLocked(writableDatabase)
        val out = mutableListOf<OpinionEvolutionDelta>()
        readableDatabase.rawQuery(
            """
            SELECT topic_key, prev_stance_enc, evolved_stance_enc, reason_enc, conviction_after, created_at_ms
            FROM $TABLE_OPINION_EVOLUTION_DELTAS
            ORDER BY created_at_ms DESC, id DESC
            LIMIT ?
            """.trimIndent(),
            arrayOf(limit.coerceIn(1, 120).toString())
        ).use { c ->
            while (c.moveToNext()) {
                val key = c.getString(0).orEmpty()
                val prev = decryptField(c.getString(1).orEmpty())
                val evolved = decryptField(c.getString(2).orEmpty())
                val reason = decryptField(c.getString(3).orEmpty())
                if (key.isNotBlank() && evolved.isNotBlank()) {
                    out.add(
                        OpinionEvolutionDelta(
                            topicKey = key,
                            previousStance = prev,
                            evolvedStance = evolved,
                            reason = reason,
                            convictionAfter = c.getInt(4).coerceIn(0, 100),
                            timestampMs = c.getLong(5)
                        )
                    )
                }
            }
        }
        return out
    }

    // --- 4. parked_conversation_threads (strict 2h TTL) ---

    @Synchronized
    fun insertParkedConversationThread(record: ParkedConversationThreadRecord) {
        ensureSupplementalPhase3SchemaLocked(writableDatabase)
        val id = record.id.ifBlank { "park_${UUID.randomUUID().toString().take(10)}" }
        val expires = if (record.expiresAtMillis > record.parkedAtMillis) {
            record.expiresAtMillis
        } else {
            record.parkedAtMillis + ParkedConversationThreadRecord.DEFAULT_TTL_MS
        }
        val cv = ContentValues().apply {
            put("id", id)
            put("topic_summary_enc", encryptField(record.topicSummary.trim().take(200)))
            put("parked_at_ms", record.parkedAtMillis)
            put("expires_at_ms", expires)
            put("resumed", if (record.resumed) 1 else 0)
        }
        writableDatabase.insertWithOnConflict(TABLE_PARKED_CONVERSATION_THREADS, null, cv, SQLiteDatabase.CONFLICT_REPLACE)
    }

    @Synchronized
    fun getActiveParkedThreads(nowMs: Long = System.currentTimeMillis(), limit: Int = 5): List<ParkedConversationThreadRecord> {
        ensureSupplementalPhase3SchemaLocked(writableDatabase)
        writableDatabase.delete(TABLE_PARKED_CONVERSATION_THREADS, "expires_at_ms <= ?", arrayOf(nowMs.toString()))
        val out = mutableListOf<ParkedConversationThreadRecord>()
        readableDatabase.rawQuery(
            "SELECT id, topic_summary_enc, parked_at_ms, expires_at_ms, resumed FROM $TABLE_PARKED_CONVERSATION_THREADS WHERE resumed = 0 AND expires_at_ms > ? ORDER BY parked_at_ms DESC LIMIT ?",
            arrayOf(nowMs.toString(), limit.coerceIn(1, 20).toString())
        ).use { c ->
            while (c.moveToNext()) {
                out.add(
                    ParkedConversationThreadRecord(
                        id = c.getString(0).orEmpty(),
                        topicSummary = decryptField(c.getString(1).orEmpty()),
                        parkedAtMillis = c.getLong(2),
                        expiresAtMillis = c.getLong(3),
                        resumed = c.getInt(4) != 0
                    )
                )
            }
        }
        return out
    }

    @Synchronized
    fun getActiveParkedThreadsCount(nowMs: Long = System.currentTimeMillis()): Int {
        ensureSupplementalPhase3SchemaLocked(writableDatabase)
        writableDatabase.delete(TABLE_PARKED_CONVERSATION_THREADS, "expires_at_ms <= ?", arrayOf(nowMs.toString()))
        readableDatabase.rawQuery(
            "SELECT COUNT(*) FROM $TABLE_PARKED_CONVERSATION_THREADS WHERE resumed = 0 AND expires_at_ms > ?",
            arrayOf(nowMs.toString())
        ).use { c ->
            return if (c.moveToFirst()) c.getInt(0) else 0
        }
    }

    @Synchronized
    fun markParkedThreadResumed(id: String) {
        ensureSupplementalPhase3SchemaLocked(writableDatabase)
        val cv = ContentValues().apply { put("resumed", 1) }
        writableDatabase.update(TABLE_PARKED_CONVERSATION_THREADS, cv, "id = ?", arrayOf(id))
    }

    // --- 5. personality_calibration_weights ---

    @Synchronized
    fun upsertPersonalityCalibrationWeight(record: PersonalityCalibrationWeightRecord) {
        ensureSupplementalPhase3SchemaLocked(writableDatabase)
        val key = record.styleKey.trim().lowercase(Locale.ROOT).take(48)
        if (key.isBlank()) return
        val cv = ContentValues().apply {
            put("style_key", key)
            put("engagement_weight", record.engagementWeight.coerceIn(0.3f, 1.8f))
            put("updated_at_ms", record.updatedAtMillis)
        }
        writableDatabase.insertWithOnConflict(TABLE_PERSONALITY_CALIBRATION_WEIGHTS, null, cv, SQLiteDatabase.CONFLICT_REPLACE)
    }

    @Synchronized
    fun getAllPersonalityCalibrationWeights(): List<PersonalityCalibrationWeightRecord> {
        ensureSupplementalPhase3SchemaLocked(writableDatabase)
        val out = mutableListOf<PersonalityCalibrationWeightRecord>()
        readableDatabase.rawQuery(
            "SELECT style_key, engagement_weight, updated_at_ms FROM $TABLE_PERSONALITY_CALIBRATION_WEIGHTS ORDER BY engagement_weight DESC",
            null
        ).use { c ->
            while (c.moveToNext()) {
                out.add(
                    PersonalityCalibrationWeightRecord(
                        styleKey = c.getString(0).orEmpty(),
                        engagementWeight = c.getFloat(1),
                        updatedAtMillis = c.getLong(2)
                    )
                )
            }
        }
        return out
    }

    // --- 6. friendship_chapters ---

    @Synchronized
    fun upsertFriendshipChapter(record: FriendshipChapterRecord) {
        ensureSupplementalPhase3SchemaLocked(writableDatabase)
        val cv = ContentValues().apply {
            put("chapter_num", record.chapterNum.coerceAtLeast(1))
            put("period_label_enc", encryptField(record.periodLabel.trim().take(64)))
            put("evolution_summary_enc", encryptField(record.evolutionSummary.trim().take(260)))
            put("created_at_ms", record.createdAtMillis)
        }
        writableDatabase.insertWithOnConflict(TABLE_FRIENDSHIP_CHAPTERS, null, cv, SQLiteDatabase.CONFLICT_REPLACE)
    }

    @Synchronized
    fun getFriendshipChaptersCount(): Int {
        ensureSupplementalPhase3SchemaLocked(writableDatabase)
        readableDatabase.rawQuery("SELECT COUNT(*) FROM $TABLE_FRIENDSHIP_CHAPTERS", null).use { c ->
            return if (c.moveToFirst()) c.getInt(0) else 0
        }
    }

    @Synchronized
    fun getAllFriendshipChapters(limit: Int = 24): List<FriendshipChapterRecord> {
        ensureSupplementalPhase3SchemaLocked(writableDatabase)
        val out = mutableListOf<FriendshipChapterRecord>()
        readableDatabase.rawQuery(
            "SELECT chapter_num, period_label_enc, evolution_summary_enc, created_at_ms FROM $TABLE_FRIENDSHIP_CHAPTERS ORDER BY chapter_num DESC LIMIT ?",
            arrayOf(limit.coerceIn(1, 500).toString())
        ).use { c ->
            while (c.moveToNext()) {
                out.add(
                    FriendshipChapterRecord(
                        chapterNum = c.getInt(0),
                        periodLabel = decryptField(c.getString(1).orEmpty()),
                        evolutionSummary = decryptField(c.getString(2).orEmpty()),
                        createdAtMillis = c.getLong(3)
                    )
                )
            }
        }
        return out
    }

    // --- 7. durable_evicted_turns_queue (Wave C 1-Year Batched Rollup) ---

    @Synchronized
    fun enqueueDurableEvictedTurn(turn: UnifiedDialogueTurn) {
        ensureSupplementalPhase3SchemaLocked(writableDatabase)
        ensureDurableEvictedTurnsTableLocked(writableDatabase)
        val cleanId = turn.turnId.trim()
        val cleanText = turn.text.trim().take(320)
        if (cleanId.isEmpty() || cleanText.isEmpty()) return
        val cv = ContentValues().apply {
            put("turn_id", cleanId)
            put("surface", turn.surface.wireValue)
            put("role", turn.role.wireValue)
            put("text_enc", encryptField(cleanText))
            put("timestamp_ms", turn.timestampMs)
            put("rolled_up", 0)
        }
        writableDatabase.insertWithOnConflict(TABLE_DURABLE_EVICTED_TURNS, null, cv, SQLiteDatabase.CONFLICT_IGNORE)
    }

    @Synchronized
    fun getPendingEvictedTurns(limit: Int = 30): List<UnifiedDialogueTurn> {
        ensureSupplementalPhase3SchemaLocked(writableDatabase)
        ensureDurableEvictedTurnsTableLocked(writableDatabase)
        val out = mutableListOf<UnifiedDialogueTurn>()
        readableDatabase.rawQuery(
            "SELECT turn_id, surface, role, text_enc, timestamp_ms FROM $TABLE_DURABLE_EVICTED_TURNS WHERE rolled_up = 0 ORDER BY timestamp_ms ASC LIMIT ?",
            arrayOf(limit.coerceIn(1, 200).toString())
        ).use { c ->
            while (c.moveToNext()) {
                val surfaceWire = c.getString(1).orEmpty()
                val roleWire = c.getString(2).orEmpty()
                out.add(
                    UnifiedDialogueTurn(
                        turnId = c.getString(0).orEmpty(),
                        surface = UnifiedDialogueSurface.entries.firstOrNull { surface: UnifiedDialogueSurface ->
                            surface.wireValue == surfaceWire
                        } ?: UnifiedDialogueSurface.TEXT_CHAT,
                        role = UnifiedDialogueRole.entries.firstOrNull { role: UnifiedDialogueRole ->
                            role.wireValue == roleWire
                        } ?: UnifiedDialogueRole.USER,
                        text = decryptField(c.getString(3).orEmpty()),
                        timestampMs = c.getLong(4)
                    )
                )
            }
        }
        return out
    }

    @Synchronized
    fun getPendingEvictedTurnsCount(): Int {
        ensureSupplementalPhase3SchemaLocked(writableDatabase)
        ensureDurableEvictedTurnsTableLocked(writableDatabase)
        readableDatabase.rawQuery(
            "SELECT COUNT(*) FROM $TABLE_DURABLE_EVICTED_TURNS WHERE rolled_up = 0",
            null
        ).use { c ->
            return if (c.moveToFirst()) c.getInt(0) else 0
        }
    }

    @Synchronized
    fun markEvictedTurnsRolledUp(turnIds: List<String>) {
        if (turnIds.isEmpty()) return
        ensureSupplementalPhase3SchemaLocked(writableDatabase)
        ensureDurableEvictedTurnsTableLocked(writableDatabase)
        val db = writableDatabase
        db.runSafeWriteTransaction {
            val cv = ContentValues().apply { put("rolled_up", 1) }
            turnIds.forEach { id ->
                db.update(TABLE_DURABLE_EVICTED_TURNS, cv, "turn_id = ?", arrayOf(id))
            }
        }
    }

    // --- V5 Atomic Delete Cascade across ALL 6 v19 tables ---

    @Synchronized
    fun deleteV5EntriesForMemory(memoryId: String, fact: String): Int {
        ensureSupplementalPhase3SchemaLocked(writableDatabase)
        val normFact = MemoryTopicHasher.normalizeFactKey(fact)
        val snippet = if (normFact.length >= 6) normFact.take(28) else ""
        if (snippet.isEmpty() && memoryId.isBlank()) return 0

        val factKeywords = normFact.split(" ")
            .filter { it.length >= 5 && it !in setOf("about", "building", "there", "their", "would", "could", "should", "thing", "really", "today") }
            .toSet()

        fun matches(candidateText: String): Boolean {
            if (snippet.isEmpty()) return false
            val normRow = MemoryTopicHasher.normalizeFactKey(candidateText)
            if (normRow == normFact ||
                normRow.contains(snippet) ||
                (normRow.length >= 8 && normFact.contains(normRow.take(28)))
            ) {
                return true
            }
            if (factKeywords.size >= 2) {
                val rowWords = normRow.split(" ").filter { it.length >= 5 }.toSet()
                if (factKeywords.intersect(rowWords).size >= 2) return true
            }
            return false
        }

        var totalDeleted = 0

        // 1. self_evolution_log
        val evoIds = mutableListOf<String>()
        readableDatabase.rawQuery("SELECT id, summary_enc FROM $TABLE_SELF_EVOLUTION_LOG", null).use { c ->
            while (c.moveToNext()) {
                val id = c.getString(0).orEmpty()
                val summary = decryptField(c.getString(1).orEmpty())
                if (matches(summary) || (memoryId.isNotBlank() && id == memoryId)) evoIds.add(id)
            }
        }
        evoIds.forEach { totalDeleted += writableDatabase.delete(TABLE_SELF_EVOLUTION_LOG, "id = ?", arrayOf(it)) }

        // 2. companion_opinions_vault
        val opinionKeys = mutableListOf<String>()
        readableDatabase.rawQuery("SELECT topic_key, stance_summary_enc FROM $TABLE_COMPANION_OPINIONS_VAULT", null).use { c ->
            while (c.moveToNext()) {
                val key = c.getString(0).orEmpty()
                val stance = decryptField(c.getString(1).orEmpty())
                if (matches(key.replace("_", " ")) || matches(stance)) opinionKeys.add(key)
            }
        }
        opinionKeys.forEach { totalDeleted += writableDatabase.delete(TABLE_COMPANION_OPINIONS_VAULT, "topic_key = ?", arrayOf(it)) }

        val evoDeltaIds = mutableListOf<Long>()
        readableDatabase.rawQuery("SELECT id, topic_key, evolved_stance_enc FROM $TABLE_OPINION_EVOLUTION_DELTAS", null).use { c ->
            while (c.moveToNext()) {
                val rowId = c.getLong(0)
                val key = c.getString(1).orEmpty()
                val evolved = decryptField(c.getString(2).orEmpty())
                if (matches(key.replace("_", " ")) || matches(evolved)) evoDeltaIds.add(rowId)
            }
        }
        evoDeltaIds.forEach { totalDeleted += writableDatabase.delete(TABLE_OPINION_EVOLUTION_DELTAS, "id = ?", arrayOf(it.toString())) }

        // 3. parked_conversation_threads
        val parkedIds = mutableListOf<String>()
        readableDatabase.rawQuery("SELECT id, topic_summary_enc FROM $TABLE_PARKED_CONVERSATION_THREADS", null).use { c ->
            while (c.moveToNext()) {
                val id = c.getString(0).orEmpty()
                val summary = decryptField(c.getString(1).orEmpty())
                if (matches(summary) || (memoryId.isNotBlank() && id == memoryId)) parkedIds.add(id)
            }
        }
        parkedIds.forEach { totalDeleted += writableDatabase.delete(TABLE_PARKED_CONVERSATION_THREADS, "id = ?", arrayOf(it)) }

        // 4. personality_calibration_weights (remove any style key explicitly matching deleted memory)
        val styleKeys = mutableListOf<String>()
        readableDatabase.rawQuery("SELECT style_key FROM $TABLE_PERSONALITY_CALIBRATION_WEIGHTS", null).use { c ->
            while (c.moveToNext()) {
                val key = c.getString(0).orEmpty()
                if (key.length >= 4 && (matches(key.replace("_", " ")) || normFact.contains(key.replace("_", " ")))) {
                    styleKeys.add(key)
                }
            }
        }
        styleKeys.forEach { totalDeleted += writableDatabase.delete(TABLE_PERSONALITY_CALIBRATION_WEIGHTS, "style_key = ?", arrayOf(it)) }

        // 5. friendship_chapters
        val chapterNums = mutableListOf<Int>()
        readableDatabase.rawQuery("SELECT chapter_num, period_label_enc, evolution_summary_enc FROM $TABLE_FRIENDSHIP_CHAPTERS", null).use { c ->
            while (c.moveToNext()) {
                val num = c.getInt(0)
                val period = decryptField(c.getString(1).orEmpty())
                val summary = decryptField(c.getString(2).orEmpty())
                if (matches(period) || matches(summary)) chapterNums.add(num)
            }
        }
        chapterNums.forEach { totalDeleted += writableDatabase.delete(TABLE_FRIENDSHIP_CHAPTERS, "chapter_num = ?", arrayOf(it.toString())) }

        // 6. self_identity_manifest (scrub custom origin story if it referenced the deleted memory without erasing identity row)
        val manifest = getSelfIdentityManifest()
        if (manifest != null && matches(manifest.originStory) && manifest.originStory != SelfIdentityManifestRecord.DEFAULT_ORIGIN_STORY) {
            upsertSelfIdentityManifest(
                manifest.copy(
                    originStory = SelfIdentityManifestRecord.DEFAULT_ORIGIN_STORY,
                    updatedAtMillis = System.currentTimeMillis()
                )
            )
            totalDeleted++
        }

        return totalDeleted
    }

    @Synchronized
    fun clearAllV5Tables(preserveIdentityManifest: Boolean = true): Int {
        ensureSupplementalPhase3SchemaLocked(writableDatabase)
        ensureDurableEvictedTurnsTableLocked(writableDatabase)
        var total = 0
        writableDatabase.runSafeWriteTransaction {
            if (!preserveIdentityManifest) {
                total += writableDatabase.delete(TABLE_SELF_IDENTITY_MANIFEST, null, null)
            }
            total += writableDatabase.delete(TABLE_SELF_EVOLUTION_LOG, null, null)
            total += writableDatabase.delete(TABLE_COMPANION_OPINIONS_VAULT, null, null)
            total += writableDatabase.delete(TABLE_OPINION_EVOLUTION_DELTAS, null, null)
            total += writableDatabase.delete(TABLE_PARKED_CONVERSATION_THREADS, null, null)
            total += writableDatabase.delete(TABLE_PERSONALITY_CALIBRATION_WEIGHTS, null, null)
            total += writableDatabase.delete(TABLE_FRIENDSHIP_CHAPTERS, null, null)
            total += writableDatabase.delete(TABLE_DURABLE_EVICTED_TURNS, null, null)
        }
        return total
    }

    // =========================================================================
    // V5.5 EXTREME PC AUTOMATION: pc_learned_skills & pc_action_audit_log (v19 additive)
    // =========================================================================

    @Synchronized
    fun upsertPcLearnedSkill(record: PcLearnedSkillRecord) {
        ensureSupplementalPhase3SchemaLocked(writableDatabase)
        val cv = ContentValues().apply {
            put("skill_id", record.skillId.trim().ifEmpty { "skill_${UUID.randomUUID().toString().take(10)}" })
            put("trigger_phrase_enc", encryptField(record.triggerPhrase.trim().take(240)))
            put("normalized_key", record.normalizedKey.trim().lowercase(Locale.ROOT).take(160))
            put("steps_json_enc", encryptField(record.stepsJson.take(12_000)))
            put("capability_ids_csv", record.capabilityIdsCsv.trim().take(320))
            put("success_count", record.successCount.coerceAtLeast(0))
            put("failure_count", record.failureCount.coerceAtLeast(0))
            put("last_used_at_ms", record.lastUsedAtMs)
            put("created_at_ms", record.createdAtMs)
        }
        writableDatabase.insertWithOnConflict(
            TABLE_PC_LEARNED_SKILLS,
            null,
            cv,
            SQLiteDatabase.CONFLICT_REPLACE
        )
    }

    @Synchronized
    fun getAllPcLearnedSkills(limit: Int = 100): List<PcLearnedSkillRecord> {
        ensureSupplementalPhase3SchemaLocked(writableDatabase)
        val out = mutableListOf<PcLearnedSkillRecord>()
        readableDatabase.rawQuery(
            """
            SELECT skill_id, trigger_phrase_enc, normalized_key, steps_json_enc, capability_ids_csv,
                   success_count, failure_count, last_used_at_ms, created_at_ms
            FROM $TABLE_PC_LEARNED_SKILLS
            ORDER BY success_count DESC, last_used_at_ms DESC
            LIMIT ?
            """.trimIndent(),
            arrayOf(limit.coerceIn(1, 250).toString())
        ).use { c ->
            while (c.moveToNext()) {
                out.add(
                    PcLearnedSkillRecord(
                        skillId = c.getString(0).orEmpty(),
                        triggerPhrase = decryptField(c.getString(1).orEmpty()),
                        normalizedKey = c.getString(2).orEmpty(),
                        stepsJson = decryptField(c.getString(3).orEmpty()),
                        capabilityIdsCsv = c.getString(4).orEmpty(),
                        successCount = c.getInt(5),
                        failureCount = c.getInt(6),
                        lastUsedAtMs = c.getLong(7),
                        createdAtMs = c.getLong(8)
                    )
                )
            }
        }
        return out
    }

    @Synchronized
    fun deletePcLearnedSkill(skillId: String): Int {
        ensureSupplementalPhase3SchemaLocked(writableDatabase)
        return writableDatabase.delete(TABLE_PC_LEARNED_SKILLS, "skill_id = ?", arrayOf(skillId))
    }

    @Synchronized
    fun deletePcAutomationEntriesForMemory(memoryId: String, fact: String): Int {
        ensureSupplementalPhase3SchemaLocked(writableDatabase)
        val normFact = MemoryTopicHasher.normalizeFactKey(fact)
        val snippet = if (normFact.length >= 6) normFact.take(28) else ""
        if (snippet.isEmpty() && memoryId.isBlank()) return 0

        val factKeywords = normFact.split(" ")
            .filter { it.length >= 4 && it !in setOf("with", "from", "that", "this", "into", "when", "then") }
            .toSet()

        fun matches(candidateText: String): Boolean {
            if (snippet.isEmpty()) return false
            val normRow = MemoryTopicHasher.normalizeFactKey(candidateText)
            if (normRow == normFact ||
                normRow.contains(snippet) ||
                (normRow.length >= 6 && normFact.contains(normRow.take(28)))
            ) {
                return true
            }
            if (factKeywords.size >= 2) {
                val rowWords = normRow.split(" ").filter { it.length >= 4 }.toSet()
                if (factKeywords.intersect(rowWords).size >= 2) return true
            }
            return false
        }

        var deleted = 0
        val matchingSkillIds = mutableListOf<String>()
        readableDatabase.rawQuery(
            "SELECT skill_id, trigger_phrase_enc, normalized_key FROM $TABLE_PC_LEARNED_SKILLS",
            null
        ).use { c ->
            while (c.moveToNext()) {
                val id = c.getString(0).orEmpty()
                val trigger = decryptField(c.getString(1).orEmpty())
                val normKey = c.getString(2).orEmpty()
                if ((memoryId.isNotBlank() && id == memoryId) || matches(trigger) || matches(normKey.replace("_", " "))) {
                    matchingSkillIds.add(id)
                }
            }
        }
        matchingSkillIds.forEach {
            deleted += writableDatabase.delete(TABLE_PC_LEARNED_SKILLS, "skill_id = ?", arrayOf(it))
        }

        val matchingAuditIds = mutableListOf<String>()
        readableDatabase.rawQuery(
            "SELECT audit_id, goal_summary_enc FROM $TABLE_PC_ACTION_AUDIT_LOG",
            null
        ).use { c ->
            while (c.moveToNext()) {
                val id = c.getString(0).orEmpty()
                val summary = decryptField(c.getString(1).orEmpty())
                if ((memoryId.isNotBlank() && id == memoryId) || matches(summary)) {
                    matchingAuditIds.add(id)
                }
            }
        }
        matchingAuditIds.forEach {
            deleted += writableDatabase.delete(TABLE_PC_ACTION_AUDIT_LOG, "audit_id = ?", arrayOf(it))
        }
        return deleted
    }

    @Synchronized
    fun insertPcActionAudit(record: PcActionAuditRecord) {
        ensureSupplementalPhase3SchemaLocked(writableDatabase)
        val cv = ContentValues().apply {
            put("audit_id", record.auditId.trim().ifEmpty { "pca_${UUID.randomUUID().toString().take(12)}" })
            put("goal_summary_enc", encryptField(record.goalSummary.trim().take(280)))
            put("capability_id", record.capabilityId.trim().take(16))
            put("domain", record.domain.trim().take(48))
            put("risk_tier", record.riskTier.trim().take(32))
            put("execution_channel", record.executionChannel.trim().take(32))
            put("outcome_status", record.outcomeStatus.trim().take(32))
            put("safety_reason_enc", encryptField(record.safetyReason.trim().take(240)))
            put("duration_ms", record.durationMs.coerceAtLeast(0L))
            put("killed_by_user", if (record.killedByUser) 1 else 0)
            put("created_at_ms", record.createdAtMs)
        }
        writableDatabase.insertWithOnConflict(
            TABLE_PC_ACTION_AUDIT_LOG,
            null,
            cv,
            SQLiteDatabase.CONFLICT_REPLACE
        )
        // Trim oldest rows beyond 300 to keep storage bounded
        runCatching {
            writableDatabase.execSQL(
                """
                DELETE FROM $TABLE_PC_ACTION_AUDIT_LOG
                WHERE audit_id NOT IN (
                    SELECT audit_id FROM $TABLE_PC_ACTION_AUDIT_LOG
                    ORDER BY created_at_ms DESC
                    LIMIT $MAX_PC_AUDIT_ROWS
                )
                """.trimIndent()
            )
        }
    }

    @Synchronized
    fun getRecentPcActionAudits(limit: Int = 50): List<PcActionAuditRecord> {
        ensureSupplementalPhase3SchemaLocked(writableDatabase)
        val out = mutableListOf<PcActionAuditRecord>()
        readableDatabase.rawQuery(
            """
            SELECT audit_id, goal_summary_enc, capability_id, domain, risk_tier,
                   execution_channel, outcome_status, safety_reason_enc, duration_ms,
                   killed_by_user, created_at_ms
            FROM $TABLE_PC_ACTION_AUDIT_LOG
            ORDER BY created_at_ms DESC
            LIMIT ?
            """.trimIndent(),
            arrayOf(limit.coerceIn(1, MAX_PC_AUDIT_ROWS).toString())
        ).use { c ->
            while (c.moveToNext()) {
                out.add(
                    PcActionAuditRecord(
                        auditId = c.getString(0).orEmpty(),
                        goalSummary = decryptField(c.getString(1).orEmpty()),
                        capabilityId = c.getString(2).orEmpty(),
                        domain = c.getString(3).orEmpty(),
                        riskTier = c.getString(4).orEmpty(),
                        executionChannel = c.getString(5).orEmpty(),
                        outcomeStatus = c.getString(6).orEmpty(),
                        safetyReason = decryptField(c.getString(7).orEmpty()),
                        durationMs = c.getLong(8),
                        killedByUser = c.getInt(9) != 0,
                        createdAtMs = c.getLong(10)
                    )
                )
            }
        }
        return out
    }

    @Synchronized
    fun clearAllPcAutomationTables(): Int {
        ensureSupplementalPhase3SchemaLocked(writableDatabase)
        var total = 0
        writableDatabase.runSafeWriteTransaction {
            total += writableDatabase.delete(TABLE_PC_LEARNED_SKILLS, null, null)
            total += writableDatabase.delete(TABLE_PC_ACTION_AUDIT_LOG, null, null)
            total += writableDatabase.delete(TABLE_PC_TUNNEL_CREDENTIALS, null, null)
            total += writableDatabase.delete(TABLE_PC_SYNC_DEDUP_LEDGER, null, null)
        }
        return total
    }

    // =========================================================================
    // V5.6 ZERO-TOUCH E2EE PC TUNNEL CREDENTIALS & IDEMPOTENT SYNC LEDGER
    // =========================================================================

    @Synchronized
    fun savePcTunnelCredentials(creds: com.jarvis.assistant.pcautomation.PcTunnelCredentials) {
        ensureSupplementalPhase3SchemaLocked(writableDatabase)
        val cv = ContentValues().apply {
            put("slot_id", PC_TUNNEL_PRIMARY_SLOT_ID)
            put("device_id_enc", encryptField(creds.deviceId))
            put("device_name_enc", encryptField(creds.deviceName))
            put("last_known_ip_enc", encryptField(creds.lastKnownIp))
            put("wss_port", creds.wssPort)
            put("discovery_port", creds.discoveryPort)
            put("token_enc", encryptField(creds.token))
            put("cert_pin_enc", encryptField(creds.certPin))
            put("kill_switch_key", creds.killSwitchKey.wireValue)
            put("paired_at_ms", creds.pairedAtMs)
        }
        writableDatabase.insertWithOnConflict(
            TABLE_PC_TUNNEL_CREDENTIALS,
            null,
            cv,
            SQLiteDatabase.CONFLICT_REPLACE
        )
    }

    @Synchronized
    fun getPcTunnelCredentials(): com.jarvis.assistant.pcautomation.PcTunnelCredentials? {
        ensureSupplementalPhase3SchemaLocked(writableDatabase)
        writableDatabase.rawQuery(
            """
            SELECT device_id_enc, device_name_enc, last_known_ip_enc, wss_port, discovery_port,
                   token_enc, cert_pin_enc, kill_switch_key, paired_at_ms
            FROM $TABLE_PC_TUNNEL_CREDENTIALS
            WHERE slot_id = ?
            LIMIT 1
            """.trimIndent(),
            arrayOf(PC_TUNNEL_PRIMARY_SLOT_ID)
        ).use { c ->
            if (!c.moveToFirst()) return null
            val deviceId = decryptField(c.getString(0).orEmpty()).trim()
            val token = decryptField(c.getString(5).orEmpty()).trim()
            val certPin = decryptField(c.getString(6).orEmpty()).trim()
            if (deviceId.isBlank() || token.isBlank() || certPin.isBlank()) return null
            return com.jarvis.assistant.pcautomation.PcTunnelCredentials(
                deviceId = deviceId,
                deviceName = decryptField(c.getString(1).orEmpty()).ifBlank { "My Windows PC" },
                lastKnownIp = decryptField(c.getString(2).orEmpty()).trim(),
                wssPort = c.getInt(3).coerceIn(1024, 65535),
                discoveryPort = c.getInt(4).coerceIn(1024, 65535),
                token = token,
                certPin = certPin,
                killSwitchKey = com.jarvis.assistant.pcautomation.PcKillSwitchTriggerKey.fromWire(
                    c.getString(7).orEmpty()
                ),
                pairedAtMs = c.getLong(8)
            )
        }
    }

    @Synchronized
    fun clearPcTunnelCredentials(): Int {
        ensureSupplementalPhase3SchemaLocked(writableDatabase)
        var deleted = 0
        writableDatabase.runSafeWriteTransaction {
            deleted += writableDatabase.delete(TABLE_PC_TUNNEL_CREDENTIALS, null, null)
            deleted += writableDatabase.delete(TABLE_PC_SYNC_DEDUP_LEDGER, null, null)
        }
        return deleted
    }

    /**
     * Records an idempotent sync event UUID in `pc_sync_dedup_ledger`.
     * Returns `true` if this eventId is new and was inserted, or `false` if already processed.
     */
    @Synchronized
    fun recordIdempotentPcSyncEvent(
        eventId: String,
        syncDomain: String,
        payloadHash: String = "",
        nowMs: Long = System.currentTimeMillis()
    ): Boolean {
        ensureSupplementalPhase3SchemaLocked(writableDatabase)
        val cleanId = eventId.trim()
        if (cleanId.isBlank()) return false
        val cv = ContentValues().apply {
            put("event_id", cleanId)
            put("sync_domain", syncDomain.trim().ifBlank { "delta" })
            put("payload_hash", payloadHash.trim())
            put("synced_at_ms", nowMs)
        }
        val rowId = writableDatabase.insertWithOnConflict(
            TABLE_PC_SYNC_DEDUP_LEDGER,
            null,
            cv,
            SQLiteDatabase.CONFLICT_IGNORE
        )
        if (rowId != -1L) {
            writableDatabase.execSQL(
                """
                DELETE FROM $TABLE_PC_SYNC_DEDUP_LEDGER
                WHERE event_id NOT IN (
                    SELECT event_id FROM $TABLE_PC_SYNC_DEDUP_LEDGER
                    ORDER BY synced_at_ms DESC
                    LIMIT 500
                )
                """.trimIndent()
            )
        }
        return rowId != -1L
    }

    @Synchronized
    fun countPcSyncDedupEntries(): Int {
        ensureSupplementalPhase3SchemaLocked(writableDatabase)
        writableDatabase.rawQuery("SELECT COUNT(*) FROM $TABLE_PC_SYNC_DEDUP_LEDGER", null).use { c ->
            return if (c.moveToFirst()) c.getInt(0) else 0
        }
    }

    @Synchronized
    fun recordAntiRepetitionEntry(
        slotType: String,
        normKey: String,
        rawEntry: String = normKey,
        langCode: String = "hinglish",
        createdAtMs: Long = System.currentTimeMillis(),
        maxPerSlot: Int = 40
    ) {
        val cleanSlot = slotType.trim().uppercase(Locale.ROOT)
        val cleanKey = normKey.trim()
        if (cleanSlot.isEmpty() || cleanKey.isEmpty()) return
        ensureSupplementalPhase3SchemaLocked(writableDatabase)
        val safeMax = maxPerSlot.coerceIn(10, 120)
        val cv = ContentValues().apply {
            put("slot_type", cleanSlot)
            put("norm_key", cleanKey.take(160))
            put("entry_enc", encryptField(rawEntry.trim().take(240)))
            put("lang_code", langCode.trim().lowercase(Locale.ROOT).ifBlank { "hinglish" })
            put("created_at_ms", createdAtMs)
        }
        writableDatabase.runSafeWriteTransaction {
            writableDatabase.insert(TABLE_ANTI_REPETITION_LEDGER, null, cv)
            writableDatabase.execSQL(
                """
                DELETE FROM $TABLE_ANTI_REPETITION_LEDGER
                WHERE slot_type = ?
                  AND id NOT IN (
                    SELECT id FROM $TABLE_ANTI_REPETITION_LEDGER
                    WHERE slot_type = ?
                    ORDER BY created_at_ms DESC, id DESC
                    LIMIT ?
                  )
                """.trimIndent(),
                arrayOf(cleanSlot, cleanSlot, safeMax.toString())
            )
        }
    }

    @Synchronized
    fun getRecentAntiRepetitionEntries(
        slotType: String,
        limit: Int = 40
    ): List<String> {
        val cleanSlot = slotType.trim().uppercase(Locale.ROOT)
        if (cleanSlot.isEmpty()) return emptyList()
        ensureSupplementalPhase3SchemaLocked(writableDatabase)
        val safeLimit = limit.coerceIn(1, 120)
        val out = ArrayList<String>(safeLimit)
        readableDatabase.rawQuery(
            """
            SELECT norm_key, entry_enc FROM $TABLE_ANTI_REPETITION_LEDGER
            WHERE slot_type = ?
            ORDER BY created_at_ms DESC, id DESC
            LIMIT ?
            """.trimIndent(),
            arrayOf(cleanSlot, safeLimit.toString())
        ).use { c ->
            while (c.moveToNext()) {
                val normKey = c.getString(0).orEmpty().trim()
                val decrypted = decryptField(c.getString(1).orEmpty()).trim()
                out.add(normKey.ifEmpty { decrypted })
            }
        }
        // Return in chronological oldest -> newest order so ArrayDeque ordering matches
        return out.asReversed()
    }

    @Synchronized
    fun countAntiRepetitionEntries(slotType: String? = null): Int {
        ensureSupplementalPhase3SchemaLocked(writableDatabase)
        val query = if (slotType.isNullOrBlank()) {
            writableDatabase.rawQuery("SELECT COUNT(*) FROM $TABLE_ANTI_REPETITION_LEDGER", null)
        } else {
            writableDatabase.rawQuery(
                "SELECT COUNT(*) FROM $TABLE_ANTI_REPETITION_LEDGER WHERE slot_type = ?",
                arrayOf(slotType.trim().uppercase(Locale.ROOT))
            )
        }
        query.use { c ->
            return if (c.moveToFirst()) c.getInt(0) else 0
        }
    }

    @Synchronized
    fun clearAntiRepetitionLedger(): Int {
        ensureSupplementalPhase3SchemaLocked(writableDatabase)
        return writableDatabase.delete(TABLE_ANTI_REPETITION_LEDGER, null, null)
    }

    // =========================================================================
    // V7 Wave 4: Encrypted Inner World Reflections & Search-Grounded Discoveries
    // =========================================================================

    @Synchronized
    fun upsertInnerWorldReflection(record: InnerWorldReflectionRecord) {
        if (record.id.isBlank() || record.reflectionText.isBlank()) return
        ensureSupplementalPhase3SchemaLocked(writableDatabase)
        val cv = ContentValues().apply {
            put("id", record.id.trim())
            put("source_category", record.sourceCategory.trim().ifEmpty { "GENERAL" })
            put("reflection_enc", encryptField(record.reflectionText.trim()))
            put("novelty_score", record.noveltyScore.coerceIn(0f, 1f))
            put("urgent", if (record.urgent) 1 else 0)
            put("surfaced", if (record.surfaced) 1 else 0)
            put("created_at_ms", record.createdAtMs)
            put("expires_at_ms", record.expiresAtMs)
        }
        writableDatabase.insertWithOnConflict(
            TABLE_INNER_WORLD_REFLECTIONS,
            null,
            cv,
            SQLiteDatabase.CONFLICT_REPLACE
        )
    }

    @Synchronized
    fun getEligibleInnerWorldReflections(
        nowMs: Long = System.currentTimeMillis(),
        limit: Int = 6,
        includeSurfaced: Boolean = false
    ): List<InnerWorldReflectionRecord> {
        ensureSupplementalPhase3SchemaLocked(writableDatabase)
        val safeLimit = limit.coerceIn(1, 30)
        val where = if (includeSurfaced) {
            "expires_at_ms > ?"
        } else {
            "surfaced = 0 AND expires_at_ms > ?"
        }
        val out = ArrayList<InnerWorldReflectionRecord>(safeLimit)
        readableDatabase.rawQuery(
            """
            SELECT id, source_category, reflection_enc, novelty_score, urgent, surfaced, created_at_ms, expires_at_ms
            FROM $TABLE_INNER_WORLD_REFLECTIONS
            WHERE $where
            ORDER BY urgent DESC, novelty_score DESC, created_at_ms DESC
            LIMIT ?
            """.trimIndent(),
            arrayOf(nowMs.toString(), safeLimit.toString())
        ).use { c ->
            while (c.moveToNext()) {
                val text = decryptField(c.getString(2).orEmpty()).trim()
                if (text.isNotEmpty()) {
                    out.add(
                        InnerWorldReflectionRecord(
                            id = c.getString(0).orEmpty(),
                            sourceCategory = c.getString(1).orEmpty(),
                            reflectionText = text,
                            noveltyScore = c.getFloat(3),
                            urgent = c.getInt(4) == 1,
                            surfaced = c.getInt(5) == 1,
                            createdAtMs = c.getLong(6),
                            expiresAtMs = c.getLong(7)
                        )
                    )
                }
            }
        }
        return out
    }

    @Synchronized
    fun markInnerWorldReflectionSurfaced(id: String): Int {
        if (id.isBlank()) return 0
        ensureSupplementalPhase3SchemaLocked(writableDatabase)
        val cv = ContentValues().apply { put("surfaced", 1) }
        return writableDatabase.update(
            TABLE_INNER_WORLD_REFLECTIONS,
            cv,
            "id = ? AND surfaced = 0",
            arrayOf(id.trim())
        )
    }

    @Synchronized
    fun pruneExpiredInnerWorldReflections(nowMs: Long = System.currentTimeMillis()): Int {
        ensureSupplementalPhase3SchemaLocked(writableDatabase)
        return writableDatabase.delete(
            TABLE_INNER_WORLD_REFLECTIONS,
            "expires_at_ms <= ?",
            arrayOf(nowMs.toString())
        )
    }

    @Synchronized
    fun countInnerWorldReflections(includeSurfaced: Boolean = true): Int {
        ensureSupplementalPhase3SchemaLocked(writableDatabase)
        val sql = if (includeSurfaced) {
            "SELECT COUNT(*) FROM $TABLE_INNER_WORLD_REFLECTIONS"
        } else {
            "SELECT COUNT(*) FROM $TABLE_INNER_WORLD_REFLECTIONS WHERE surfaced = 0"
        }
        writableDatabase.rawQuery(sql, null).use { c ->
            return if (c.moveToFirst()) c.getInt(0) else 0
        }
    }

    @Synchronized
    fun upsertInnerWorldDiscovery(record: InnerWorldDiscoveryRecord) {
        if (record.id.isBlank() || record.summary.isBlank()) return
        ensureSupplementalPhase3SchemaLocked(writableDatabase)
        val cv = ContentValues().apply {
            put("id", record.id.trim())
            put("topic_enc", encryptField(record.topic.trim()))
            put("summary_enc", encryptField(record.summary.trim()))
            put("source_url_enc", encryptField(record.sourceUrl.trim()))
            put("source_title_enc", encryptField(record.sourceTitle.trim()))
            put("urgent", if (record.urgent) 1 else 0)
            put("surfaced", if (record.surfaced) 1 else 0)
            put("created_at_ms", record.createdAtMs)
            put("expires_at_ms", record.expiresAtMs)
        }
        writableDatabase.insertWithOnConflict(
            TABLE_INNER_WORLD_DISCOVERIES,
            null,
            cv,
            SQLiteDatabase.CONFLICT_REPLACE
        )
    }

    @Synchronized
    fun getEligibleInnerWorldDiscoveries(
        nowMs: Long = System.currentTimeMillis(),
        limit: Int = 6,
        includeSurfaced: Boolean = false
    ): List<InnerWorldDiscoveryRecord> {
        ensureSupplementalPhase3SchemaLocked(writableDatabase)
        val safeLimit = limit.coerceIn(1, 30)
        val where = if (includeSurfaced) {
            "expires_at_ms > ?"
        } else {
            "surfaced = 0 AND expires_at_ms > ?"
        }
        val out = ArrayList<InnerWorldDiscoveryRecord>(safeLimit)
        readableDatabase.rawQuery(
            """
            SELECT id, topic_enc, summary_enc, source_url_enc, source_title_enc, urgent, surfaced, created_at_ms, expires_at_ms
            FROM $TABLE_INNER_WORLD_DISCOVERIES
            WHERE $where
            ORDER BY urgent DESC, created_at_ms DESC
            LIMIT ?
            """.trimIndent(),
            arrayOf(nowMs.toString(), safeLimit.toString())
        ).use { c ->
            while (c.moveToNext()) {
                val summary = decryptField(c.getString(2).orEmpty()).trim()
                if (summary.isNotEmpty()) {
                    out.add(
                        InnerWorldDiscoveryRecord(
                            id = c.getString(0).orEmpty(),
                            topic = decryptField(c.getString(1).orEmpty()).trim(),
                            summary = summary,
                            sourceUrl = decryptField(c.getString(3).orEmpty()).trim(),
                            sourceTitle = decryptField(c.getString(4).orEmpty()).trim(),
                            urgent = c.getInt(5) == 1,
                            surfaced = c.getInt(6) == 1,
                            createdAtMs = c.getLong(7),
                            expiresAtMs = c.getLong(8)
                        )
                    )
                }
            }
        }
        return out
    }

    @Synchronized
    fun markInnerWorldDiscoverySurfaced(id: String): Int {
        if (id.isBlank()) return 0
        ensureSupplementalPhase3SchemaLocked(writableDatabase)
        val cv = ContentValues().apply { put("surfaced", 1) }
        return writableDatabase.update(
            TABLE_INNER_WORLD_DISCOVERIES,
            cv,
            "id = ? AND surfaced = 0",
            arrayOf(id.trim())
        )
    }

    @Synchronized
    fun pruneExpiredInnerWorldDiscoveries(nowMs: Long = System.currentTimeMillis()): Int {
        ensureSupplementalPhase3SchemaLocked(writableDatabase)
        return writableDatabase.delete(
            TABLE_INNER_WORLD_DISCOVERIES,
            "expires_at_ms <= ?",
            arrayOf(nowMs.toString())
        )
    }

    @Synchronized
    fun countInnerWorldDiscoveries(includeSurfaced: Boolean = true): Int {
        ensureSupplementalPhase3SchemaLocked(writableDatabase)
        val sql = if (includeSurfaced) {
            "SELECT COUNT(*) FROM $TABLE_INNER_WORLD_DISCOVERIES"
        } else {
            "SELECT COUNT(*) FROM $TABLE_INNER_WORLD_DISCOVERIES WHERE surfaced = 0"
        }
        writableDatabase.rawQuery(sql, null).use { c ->
            return if (c.moveToFirst()) c.getInt(0) else 0
        }
    }

    // =========================================================================
    // V7 Wave 6 (v23): Encrypted Layer 7 Learned Rituals, Living Taste & Patterns
    // =========================================================================

    @Synchronized
    fun upsertLearnedRitual(record: LearnedRitualRecord) {
        if (record.ritualId.isBlank() || record.triggerSignature.isBlank()) return
        ensureSupplementalPhase3SchemaLocked(writableDatabase)
        val cleanSig = record.triggerSignature.trim().lowercase(Locale.ROOT).take(160)
        val existingBySig = getLearnedRitualByTriggerSignature(cleanSig)
        val effectiveId = existingBySig?.ritualId ?: record.ritualId.trim()
        val effectiveCreated = existingBySig?.createdAtMs ?: record.createdAtMs
        val cv = ContentValues().apply {
            put("ritual_id", effectiveId)
            put("trigger_type", record.triggerType.trim().ifEmpty { "CONTEXT" })
            put("trigger_signature", cleanSig)
            put("trigger_context_enc", encryptField(record.triggerContext.trim().take(240)))
            put("phrase_enc", encryptField(record.phrase.trim().take(280)))
            put("action_payload_enc", encryptField(record.actionPayload.trim().take(280)))
            put("target_platform", record.targetPlatform.wireValue)
            put("status", record.status.wireValue)
            put("confidence", record.confidence.coerceIn(0f, 1f))
            put("exception_tags_enc", encryptField(record.exceptionTags.trim().take(320)))
            put("execution_count", record.executionCount.coerceAtLeast(0))
            put("skip_count", record.skipCount.coerceAtLeast(0))
            put("cooldown_until_ms", record.cooldownUntilMs.coerceAtLeast(0L))
            put("last_triggered_at_ms", record.lastTriggeredAtMs.coerceAtLeast(0L))
            put("updated_at_ms", record.updatedAtMs)
            put("created_at_ms", effectiveCreated)
        }
        writableDatabase.insertWithOnConflict(TABLE_LEARNED_RITUALS, null, cv, SQLiteDatabase.CONFLICT_REPLACE)
    }

    private fun readLearnedRitualRow(c: android.database.Cursor): LearnedRitualRecord {
        return LearnedRitualRecord(
            ritualId = c.getString(0).orEmpty(),
            triggerType = c.getString(1).orEmpty(),
            triggerSignature = c.getString(2).orEmpty(),
            triggerContext = decryptField(c.getString(3).orEmpty()),
            phrase = decryptField(c.getString(4).orEmpty()),
            actionPayload = decryptField(c.getString(5).orEmpty()),
            targetPlatform = RitualTargetPlatform.fromWire(c.getString(6)),
            status = RitualStatus.fromWire(c.getString(7)),
            confidence = c.getFloat(8).coerceIn(0f, 1f),
            exceptionTags = decryptField(c.getString(9).orEmpty()),
            executionCount = c.getInt(10).coerceAtLeast(0),
            skipCount = c.getInt(11).coerceAtLeast(0),
            cooldownUntilMs = c.getLong(12),
            lastTriggeredAtMs = c.getLong(13),
            updatedAtMs = c.getLong(14),
            createdAtMs = c.getLong(15)
        )
    }

    private val LEARNED_RITUAL_COLS =
        "ritual_id, trigger_type, trigger_signature, trigger_context_enc, phrase_enc, action_payload_enc, " +
            "target_platform, status, confidence, exception_tags_enc, execution_count, skip_count, " +
            "cooldown_until_ms, last_triggered_at_ms, updated_at_ms, created_at_ms"

    @Synchronized
    fun getLearnedRitualByTriggerSignature(triggerSignature: String): LearnedRitualRecord? {
        val clean = triggerSignature.trim().lowercase(Locale.ROOT)
        if (clean.isEmpty()) return null
        ensureSupplementalPhase3SchemaLocked(writableDatabase)
        readableDatabase.rawQuery(
            "SELECT $LEARNED_RITUAL_COLS FROM $TABLE_LEARNED_RITUALS WHERE trigger_signature = ? LIMIT 1",
            arrayOf(clean)
        ).use { c ->
            return if (c.moveToFirst()) readLearnedRitualRow(c) else null
        }
    }

    @Synchronized
    fun getLearnedRitualById(ritualId: String): LearnedRitualRecord? {
        val clean = ritualId.trim()
        if (clean.isEmpty()) return null
        ensureSupplementalPhase3SchemaLocked(writableDatabase)
        readableDatabase.rawQuery(
            "SELECT $LEARNED_RITUAL_COLS FROM $TABLE_LEARNED_RITUALS WHERE ritual_id = ? LIMIT 1",
            arrayOf(clean)
        ).use { c ->
            return if (c.moveToFirst()) readLearnedRitualRow(c) else null
        }
    }

    @Synchronized
    fun getActiveLearnedRituals(limit: Int = 30): List<LearnedRitualRecord> {
        ensureSupplementalPhase3SchemaLocked(writableDatabase)
        val safeLimit = limit.coerceIn(1, 100)
        val out = ArrayList<LearnedRitualRecord>(safeLimit)
        readableDatabase.rawQuery(
            "SELECT $LEARNED_RITUAL_COLS FROM $TABLE_LEARNED_RITUALS WHERE status = ? ORDER BY confidence DESC, updated_at_ms DESC LIMIT ?",
            arrayOf(RitualStatus.ACTIVE.wireValue, safeLimit.toString())
        ).use { c ->
            while (c.moveToNext()) out.add(readLearnedRitualRow(c))
        }
        return out
    }

    @Synchronized
    fun getAllLearnedRituals(limit: Int = 100): List<LearnedRitualRecord> {
        ensureSupplementalPhase3SchemaLocked(writableDatabase)
        val safeLimit = limit.coerceIn(1, 200)
        val out = ArrayList<LearnedRitualRecord>(safeLimit)
        readableDatabase.rawQuery(
            "SELECT $LEARNED_RITUAL_COLS FROM $TABLE_LEARNED_RITUALS ORDER BY updated_at_ms DESC LIMIT ?",
            arrayOf(safeLimit.toString())
        ).use { c ->
            while (c.moveToNext()) out.add(readLearnedRitualRow(c))
        }
        return out
    }

    @Synchronized
    fun updateRitualStatusAndConfidence(
        ritualId: String,
        status: RitualStatus,
        confidence: Float,
        exceptionTags: String? = null,
        cooldownUntilMs: Long? = null,
        lastTriggeredAtMs: Long? = null,
        incrementExecutions: Boolean = false,
        incrementSkips: Boolean = false,
        nowMs: Long = System.currentTimeMillis()
    ): LearnedRitualRecord? {
        val current = getLearnedRitualById(ritualId) ?: return null
        val updated = current.copy(
            status = status,
            confidence = confidence.coerceIn(0f, 1f),
            exceptionTags = exceptionTags ?: current.exceptionTags,
            cooldownUntilMs = cooldownUntilMs ?: current.cooldownUntilMs,
            lastTriggeredAtMs = lastTriggeredAtMs ?: current.lastTriggeredAtMs,
            executionCount = if (incrementExecutions) current.executionCount + 1 else current.executionCount,
            skipCount = if (incrementSkips) current.skipCount + 1 else current.skipCount,
            updatedAtMs = nowMs
        )
        upsertLearnedRitual(updated)
        return updated
    }

    @Synchronized
    fun upsertLivingTaste(record: LivingTasteRecord) {
        if (record.tasteId.isBlank() || record.itemLabel.isBlank()) return
        ensureSupplementalPhase3SchemaLocked(writableDatabase)
        val cv = ContentValues().apply {
            put("taste_id", record.tasteId.trim())
            put("category", record.category.trim().lowercase(Locale.ROOT).ifEmpty { "general" })
            put("context_tag", record.contextTag.trim().lowercase(Locale.ROOT).ifEmpty { "general" })
            put("item_label_enc", encryptField(record.itemLabel.trim().take(200)))
            put("supersedes_id", record.supersedesId.trim())
            put("is_core_favorite", if (record.coreFavorite) 1 else 0)
            put("half_life_days", record.halfLifeDays.coerceAtLeast(1.0))
            put("initial_weight", record.initialWeight.coerceIn(0f, 5f))
            put("last_reinforced_ms", record.lastReinforcedMs)
            put("created_at_ms", record.createdAtMs)
        }
        writableDatabase.insertWithOnConflict(TABLE_LIVING_TASTE_GRAPH, null, cv, SQLiteDatabase.CONFLICT_REPLACE)
    }

    @Synchronized
    fun getLivingTasteEntries(
        category: String? = null,
        contextTag: String? = null,
        limit: Int = 80
    ): List<LivingTasteRecord> {
        ensureSupplementalPhase3SchemaLocked(writableDatabase)
        val safeLimit = limit.coerceIn(1, 200)
        val whereParts = mutableListOf<String>()
        val args = mutableListOf<String>()
        if (!category.isNullOrBlank()) {
            whereParts.add("category = ?")
            args.add(category.trim().lowercase(Locale.ROOT))
        }
        if (!contextTag.isNullOrBlank()) {
            whereParts.add("context_tag = ?")
            args.add(contextTag.trim().lowercase(Locale.ROOT))
        }
        val whereClause = if (whereParts.isEmpty()) "" else "WHERE ${whereParts.joinToString(" AND ")}"
        args.add(safeLimit.toString())
        val out = ArrayList<LivingTasteRecord>(safeLimit)
        readableDatabase.rawQuery(
            """
            SELECT taste_id, category, context_tag, item_label_enc, supersedes_id, is_core_favorite,
                   half_life_days, initial_weight, last_reinforced_ms, created_at_ms
            FROM $TABLE_LIVING_TASTE_GRAPH
            $whereClause
            ORDER BY last_reinforced_ms DESC
            LIMIT ?
            """.trimIndent(),
            args.toTypedArray()
        ).use { c ->
            while (c.moveToNext()) {
                val label = decryptField(c.getString(3).orEmpty()).trim()
                if (label.isNotEmpty()) {
                    out.add(
                        LivingTasteRecord(
                            tasteId = c.getString(0).orEmpty(),
                            category = c.getString(1).orEmpty(),
                            contextTag = c.getString(2).orEmpty(),
                            itemLabel = label,
                            supersedesId = c.getString(4).orEmpty(),
                            coreFavorite = c.getInt(5) == 1,
                            halfLifeDays = c.getDouble(6).coerceAtLeast(1.0),
                            initialWeight = c.getFloat(7),
                            lastReinforcedMs = c.getLong(8),
                            createdAtMs = c.getLong(9)
                        )
                    )
                }
            }
        }
        return out
    }

    @Synchronized
    fun recordPatternObservation(
        patternSignature: String,
        category: String,
        summary: String,
        nowMs: Long = System.currentTimeMillis()
    ): PatternObservationRecord? {
        val cleanSig = patternSignature.trim().lowercase(Locale.ROOT).take(160)
        val cleanSummary = summary.trim().take(240)
        if (cleanSig.isEmpty() || cleanSummary.isEmpty()) return null
        ensureSupplementalPhase3SchemaLocked(writableDatabase)
        val existing = getPatternObservationBySignature(cleanSig)
        val record = if (existing != null) {
            existing.copy(
                category = category.trim().lowercase(Locale.ROOT).ifEmpty { existing.category },
                summary = cleanSummary,
                sessionCount = existing.sessionCount + 1,
                lastObservedMs = nowMs
            )
        } else {
            PatternObservationRecord(
                patternId = "pat_${UUID.randomUUID().toString().replace("-", "").take(12)}",
                patternSignature = cleanSig,
                category = category.trim().lowercase(Locale.ROOT).ifEmpty { "general" },
                summary = cleanSummary,
                sessionCount = 1,
                proposalStatus = PatternObservationStatus.OBSERVING,
                lastObservedMs = nowMs,
                declinedCooldownUntilMs = 0L,
                createdAtMs = nowMs
            )
        }
        upsertPatternObservation(record)
        return record
    }

    @Synchronized
    fun upsertPatternObservation(record: PatternObservationRecord) {
        if (record.patternId.isBlank() || record.patternSignature.isBlank()) return
        ensureSupplementalPhase3SchemaLocked(writableDatabase)
        val cv = ContentValues().apply {
            put("pattern_id", record.patternId.trim())
            put("pattern_signature", record.patternSignature.trim().lowercase(Locale.ROOT).take(160))
            put("category", record.category.trim().lowercase(Locale.ROOT).ifEmpty { "general" })
            put("summary_enc", encryptField(record.summary.trim().take(240)))
            put("session_count", record.sessionCount.coerceAtLeast(1))
            put("proposal_status", record.proposalStatus.wireValue)
            put("last_observed_ms", record.lastObservedMs)
            put("declined_cooldown_until_ms", record.declinedCooldownUntilMs.coerceAtLeast(0L))
            put("created_at_ms", record.createdAtMs)
        }
        writableDatabase.insertWithOnConflict(TABLE_PATTERN_OBSERVATIONS, null, cv, SQLiteDatabase.CONFLICT_REPLACE)
    }

    private fun readPatternObservationRow(c: android.database.Cursor): PatternObservationRecord {
        return PatternObservationRecord(
            patternId = c.getString(0).orEmpty(),
            patternSignature = c.getString(1).orEmpty(),
            category = c.getString(2).orEmpty(),
            summary = decryptField(c.getString(3).orEmpty()),
            sessionCount = c.getInt(4).coerceAtLeast(1),
            proposalStatus = PatternObservationStatus.fromWire(c.getString(5)),
            lastObservedMs = c.getLong(6),
            declinedCooldownUntilMs = c.getLong(7),
            createdAtMs = c.getLong(8)
        )
    }

    @Synchronized
    fun getPatternObservationBySignature(signature: String): PatternObservationRecord? {
        val clean = signature.trim().lowercase(Locale.ROOT)
        if (clean.isEmpty()) return null
        ensureSupplementalPhase3SchemaLocked(writableDatabase)
        readableDatabase.rawQuery(
            """
            SELECT pattern_id, pattern_signature, category, summary_enc, session_count,
                   proposal_status, last_observed_ms, declined_cooldown_until_ms, created_at_ms
            FROM $TABLE_PATTERN_OBSERVATIONS
            WHERE pattern_signature = ? LIMIT 1
            """.trimIndent(),
            arrayOf(clean)
        ).use { c ->
            return if (c.moveToFirst()) readPatternObservationRow(c) else null
        }
    }

    @Synchronized
    fun getEligiblePatternProposals(
        minSessions: Int = 3,
        nowMs: Long = System.currentTimeMillis(),
        limit: Int = 10
    ): List<PatternObservationRecord> {
        ensureSupplementalPhase3SchemaLocked(writableDatabase)
        val safeLimit = limit.coerceIn(1, 50)
        val out = ArrayList<PatternObservationRecord>(safeLimit)
        readableDatabase.rawQuery(
            """
            SELECT pattern_id, pattern_signature, category, summary_enc, session_count,
                   proposal_status, last_observed_ms, declined_cooldown_until_ms, created_at_ms
            FROM $TABLE_PATTERN_OBSERVATIONS
            WHERE session_count >= ?
              AND proposal_status IN ('OBSERVING', 'DECLINED')
              AND declined_cooldown_until_ms <= ?
            ORDER BY session_count DESC, last_observed_ms DESC
            LIMIT ?
            """.trimIndent(),
            arrayOf(minSessions.coerceAtLeast(1).toString(), nowMs.toString(), safeLimit.toString())
        ).use { c ->
            while (c.moveToNext()) out.add(readPatternObservationRow(c))
        }
        return out
    }

    @Synchronized
    fun getAllPatternObservations(limit: Int = 100): List<PatternObservationRecord> {
        ensureSupplementalPhase3SchemaLocked(writableDatabase)
        val safeLimit = limit.coerceIn(1, 200)
        val out = ArrayList<PatternObservationRecord>(safeLimit)
        readableDatabase.rawQuery(
            """
            SELECT pattern_id, pattern_signature, category, summary_enc, session_count,
                   proposal_status, last_observed_ms, declined_cooldown_until_ms, created_at_ms
            FROM $TABLE_PATTERN_OBSERVATIONS
            ORDER BY last_observed_ms DESC
            LIMIT ?
            """.trimIndent(),
            arrayOf(safeLimit.toString())
        ).use { c ->
            while (c.moveToNext()) out.add(readPatternObservationRow(c))
        }
        return out
    }

    @Synchronized
    fun markPatternProposalStatus(
        patternId: String,
        status: PatternObservationStatus,
        declinedCooldownUntilMs: Long = 0L
    ): Int {
        if (patternId.isBlank()) return 0
        ensureSupplementalPhase3SchemaLocked(writableDatabase)
        val cv = ContentValues().apply {
            put("proposal_status", status.wireValue)
            put("declined_cooldown_until_ms", declinedCooldownUntilMs.coerceAtLeast(0L))
        }
        return writableDatabase.update(
            TABLE_PATTERN_OBSERVATIONS,
            cv,
            "pattern_id = ?",
            arrayOf(patternId.trim())
        )
    }

    /**
     * Serializes all 7 V7 encrypted autonomous tables for full `BackupVaultManager` parity:
     * 1. anti_repetition_ledger
     * 2. inner_world_reflections
     * 3. inner_world_discoveries
     * 4. friendly_bets
     * 5. learned_rituals
     * 6. living_taste_graph
     * 7. pattern_observations
     */
    @Synchronized
    fun exportAllV7TablesJson(): JSONObject {
        ensureSupplementalPhase3SchemaLocked(writableDatabase)
        val root = JSONObject()

        val antiRepArr = JSONArray()
        readableDatabase.rawQuery(
            "SELECT slot_type, norm_key, entry_enc, lang_code, created_at_ms FROM $TABLE_ANTI_REPETITION_LEDGER ORDER BY created_at_ms ASC LIMIT 400",
            null
        ).use { c ->
            while (c.moveToNext()) {
                antiRepArr.put(
                    JSONObject()
                        .put("slotType", c.getString(0).orEmpty())
                        .put("normKey", c.getString(1).orEmpty())
                        .put("rawEntry", decryptField(c.getString(2).orEmpty()))
                        .put("langCode", c.getString(3).orEmpty())
                        .put("createdAtMs", c.getLong(4))
                )
            }
        }
        root.put(TABLE_ANTI_REPETITION_LEDGER, antiRepArr)

        val reflectionsArr = JSONArray()
        readableDatabase.rawQuery(
            "SELECT id, source_category, reflection_enc, novelty_score, urgent, surfaced, created_at_ms, expires_at_ms FROM $TABLE_INNER_WORLD_REFLECTIONS ORDER BY created_at_ms DESC LIMIT 200",
            null
        ).use { c ->
            while (c.moveToNext()) {
                reflectionsArr.put(
                    JSONObject()
                        .put("id", c.getString(0).orEmpty())
                        .put("sourceCategory", c.getString(1).orEmpty())
                        .put("reflectionText", decryptField(c.getString(2).orEmpty()))
                        .put("noveltyScore", c.getFloat(3).toDouble())
                        .put("urgent", c.getInt(4) == 1)
                        .put("surfaced", c.getInt(5) == 1)
                        .put("createdAtMs", c.getLong(6))
                        .put("expiresAtMs", c.getLong(7))
                )
            }
        }
        root.put(TABLE_INNER_WORLD_REFLECTIONS, reflectionsArr)

        val discoveriesArr = JSONArray()
        readableDatabase.rawQuery(
            "SELECT id, topic_enc, summary_enc, source_url_enc, source_title_enc, urgent, surfaced, created_at_ms, expires_at_ms FROM $TABLE_INNER_WORLD_DISCOVERIES ORDER BY created_at_ms DESC LIMIT 200",
            null
        ).use { c ->
            while (c.moveToNext()) {
                discoveriesArr.put(
                    JSONObject()
                        .put("id", c.getString(0).orEmpty())
                        .put("topic", decryptField(c.getString(1).orEmpty()))
                        .put("summary", decryptField(c.getString(2).orEmpty()))
                        .put("sourceUrl", decryptField(c.getString(3).orEmpty()))
                        .put("sourceTitle", decryptField(c.getString(4).orEmpty()))
                        .put("urgent", c.getInt(5) == 1)
                        .put("surfaced", c.getInt(6) == 1)
                        .put("createdAtMs", c.getLong(7))
                        .put("expiresAtMs", c.getLong(8))
                )
            }
        }
        root.put(TABLE_INNER_WORLD_DISCOVERIES, discoveriesArr)

        val betsArr = JSONArray()
        getAllFriendlyBets(limit = 100).forEach { b ->
            betsArr.put(
                JSONObject()
                    .put("id", b.id)
                    .put("betId", b.effectiveBetId())
                    .put("topic", b.effectiveTopic())
                    .put("jarvisPrediction", b.jarvisPrediction)
                    .put("userStance", b.userStance)
                    .put("funStake", b.funStake)
                    .put("betSummary", b.betSummary)
                    .put("checkAfterMs", b.effectiveCheckAfterMs())
                    .put("status", b.status.wireValue)
                    .put("createdAt", b.createdAt)
            )
        }
        root.put(TABLE_FRIENDLY_BETS, betsArr)

        val ritualsArr = JSONArray()
        getAllLearnedRituals(limit = 200).forEach { r ->
            ritualsArr.put(
                JSONObject()
                    .put("ritualId", r.ritualId)
                    .put("triggerType", r.triggerType)
                    .put("triggerSignature", r.triggerSignature)
                    .put("triggerContext", r.triggerContext)
                    .put("phrase", r.phrase)
                    .put("actionPayload", r.actionPayload)
                    .put("targetPlatform", r.targetPlatform.wireValue)
                    .put("status", r.status.wireValue)
                    .put("confidence", r.confidence.toDouble())
                    .put("exceptionTags", r.exceptionTags)
                    .put("executionCount", r.executionCount)
                    .put("skipCount", r.skipCount)
                    .put("cooldownUntilMs", r.cooldownUntilMs)
                    .put("lastTriggeredAtMs", r.lastTriggeredAtMs)
                    .put("updatedAtMs", r.updatedAtMs)
                    .put("createdAtMs", r.createdAtMs)
            )
        }
        root.put(TABLE_LEARNED_RITUALS, ritualsArr)

        val tasteArr = JSONArray()
        getLivingTasteEntries(limit = 200).forEach { t ->
            tasteArr.put(
                JSONObject()
                    .put("tasteId", t.tasteId)
                    .put("category", t.category)
                    .put("contextTag", t.contextTag)
                    .put("itemLabel", t.itemLabel)
                    .put("supersedesId", t.supersedesId)
                    .put("coreFavorite", t.coreFavorite)
                    .put("halfLifeDays", t.halfLifeDays)
                    .put("initialWeight", t.initialWeight.toDouble())
                    .put("lastReinforcedMs", t.lastReinforcedMs)
                    .put("createdAtMs", t.createdAtMs)
            )
        }
        root.put(TABLE_LIVING_TASTE_GRAPH, tasteArr)

        val patArr = JSONArray()
        getAllPatternObservations(limit = 200).forEach { p ->
            patArr.put(
                JSONObject()
                    .put("patternId", p.patternId)
                    .put("patternSignature", p.patternSignature)
                    .put("category", p.category)
                    .put("summary", p.summary)
                    .put("sessionCount", p.sessionCount)
                    .put("proposalStatus", p.proposalStatus.wireValue)
                    .put("lastObservedMs", p.lastObservedMs)
                    .put("declinedCooldownUntilMs", p.declinedCooldownUntilMs)
                    .put("createdAtMs", p.createdAtMs)
            )
        }
        root.put(TABLE_PATTERN_OBSERVATIONS, patArr)

        val evoDeltaArr = JSONArray()
        getOpinionEvolutionDeltas(limit = 60).forEach { ev ->
            evoDeltaArr.put(
                JSONObject()
                    .put("topicKey", ev.topicKey)
                    .put("previousStance", ev.previousStance)
                    .put("evolvedStance", ev.evolvedStance)
                    .put("reason", ev.reason)
                    .put("convictionAfter", ev.convictionAfter)
                    .put("timestampMs", ev.timestampMs)
            )
        }
        root.put(TABLE_OPINION_EVOLUTION_DELTAS, evoDeltaArr)

        // Wave D: Complete durable Wave A–C soul/companion tables
        val chaptersArr = JSONArray()
        getAllFriendshipChapters(limit = 100).forEach { ch ->
            chaptersArr.put(
                JSONObject()
                    .put("chapterNum", ch.chapterNum)
                    .put("periodLabel", ch.periodLabel)
                    .put("evolutionSummary", ch.evolutionSummary)
                    .put("createdAtMillis", ch.createdAtMillis)
            )
        }
        root.put(TABLE_FRIENDSHIP_CHAPTERS, chaptersArr)

        val parkedArr = JSONArray()
        getActiveParkedThreads(nowMs = 0L, limit = 100).forEach { p ->
            parkedArr.put(
                JSONObject()
                    .put("id", p.id)
                    .put("topicSummary", p.topicSummary)
                    .put("parkedAtMillis", p.parkedAtMillis)
                    .put("expiresAtMillis", p.expiresAtMillis)
                    .put("resumed", p.resumed)
            )
        }
        root.put(TABLE_PARKED_CONVERSATION_THREADS, parkedArr)

        val opinionsArr = JSONArray()
        getAllCompanionOpinions(limit = 100).forEach { op ->
            opinionsArr.put(
                JSONObject()
                    .put("topicKey", op.topicKey)
                    .put("stanceSummary", op.stanceSummary)
                    .put("convictionScore", op.convictionScore)
                    .put("lastDebatedAtMillis", op.lastDebatedAtMillis)
            )
        }
        root.put(TABLE_COMPANION_OPINIONS_VAULT, opinionsArr)

        val arcsArr = JSONArray()
        getActiveStoryArcs(nowMs = 0L, limit = 50).forEach { arc ->
            arcsArr.put(
                JSONObject()
                    .put("id", arc.id)
                    .put("arcTitle", arc.arcTitle)
                    .put("status", arc.status.wireValue)
                    .put("latestUpdate", arc.latestUpdate)
                    .put("updatedAt", arc.updatedAt)
            )
        }
        root.put(TABLE_ACTIVE_STORY_ARCS, arcsArr)

        val loreArr = JSONArray()
        getAllLoreItems().forEach { lore ->
            loreArr.put(
                JSONObject()
                    .put("id", lore.id)
                    .put("loreTitle", lore.loreTitle)
                    .put("summary", lore.summary)
                    .put("laughTriggerCount", lore.laughTriggerCount)
                    .put("lastReferencedAt", lore.lastReferencedAt)
                    .put("anniversaryEpochDay", lore.anniversaryEpochDay)
            )
        }
        root.put(TABLE_LORE_VAULT, loreArr)

        val slangArr = JSONArray()
        getApprovedSharedSlang(limit = 50).forEach { sl ->
            slangArr.put(
                JSONObject()
                    .put("phrase", sl.phrase)
                    .put("usageCount", sl.usageCount)
                    .put("distinctDays", sl.distinctDays)
                    .put("lastSeenDayKey", sl.lastSeenDayKey)
                    .put("lastUsedByJarvisAt", sl.lastUsedByJarvisAt)
                    .put("approved", sl.approved)
            )
        }
        root.put(TABLE_SHARED_SLANG_VAULT, slangArr)

        val bond = getCompanionBondState()
        root.put(
            TABLE_COMPANION_BOND_STATE,
            JSONObject()
                .put("bondScore", bond.bondScore)
                .put("roastTolerance", bond.roastTolerance)
                .put("currentJarvisMood", bond.currentJarvisMood.wireValue)
                .put("banterStreak", bond.banterStreak)
                .put("lastEscalationAtMs", bond.lastEscalationAtMs)
                .put("stressOverrideUntilMs", bond.stressOverrideUntilMs)
                .put("silenceCooldownUntilMs", bond.silenceCooldownUntilMs)
                .put("highestUnlockedStage", bond.highestUnlockedStage)
                .put("updatedAtMs", bond.updatedAtMs)
        )

        val aff = getAffectiveState()
        root.put(
            TABLE_JARVIS_AFFECTIVE_STATE,
            JSONObject()
                .put("valence", aff.valence.toDouble())
                .put("arousal", aff.arousal.toDouble())
                .put("attachment", aff.attachment.toDouble())
                .put("hurtScore", aff.hurtScore.toDouble())
                .put("afterglowTag", aff.afterglowTag.wireValue)
                .put("afterglowExpiresAtMillis", aff.afterglowExpiresAtMillis)
                .put("lastInteractionAtMillis", aff.lastInteractionAtMillis)
                .put("lastDecayAtMillis", aff.lastDecayAtMillis)
                .put("dominantDrive", aff.dominantDrive.wireValue)
                .put("hurtClearedAtMillis", aff.hurtClearedAtMillis)
                .put("lastHurtIncrementAtMillis", aff.lastHurtIncrementAtMillis)
                .put("momentumState", aff.momentumState.wireValue)
                .put("banterComboCount", aff.banterComboCount)
        )

        return root
    }

    @Synchronized
    fun importAllV7TablesJson(root: JSONObject): Int {
        val db = writableDatabase
        ensureSupplementalPhase3SchemaLocked(db)
        var imported = 0
        db.runSafeWriteTransaction {

        root.optJSONArray(TABLE_ANTI_REPETITION_LEDGER)?.let { arr ->
            for (i in 0 until arr.length()) {
                val o = arr.optJSONObject(i) ?: continue
                val slot = o.optString("slotType", "").trim()
                val key = o.optString("normKey", "").trim()
                if (slot.isNotEmpty() && key.isNotEmpty()) {
                    recordAntiRepetitionEntry(
                        slotType = slot,
                        normKey = key,
                        rawEntry = o.optString("rawEntry", key),
                        langCode = o.optString("langCode", "hinglish"),
                        createdAtMs = o.optLong("createdAtMs", System.currentTimeMillis()),
                        maxPerSlot = 60
                    )
                    imported++
                }
            }
        }

        root.optJSONArray(TABLE_INNER_WORLD_REFLECTIONS)?.let { arr ->
            for (i in 0 until arr.length()) {
                val o = arr.optJSONObject(i) ?: continue
                val id = o.optString("id", "").trim()
                val text = o.optString("reflectionText", "").trim()
                if (id.isNotEmpty() && text.isNotEmpty()) {
                    upsertInnerWorldReflection(
                        InnerWorldReflectionRecord(
                            id = id,
                            sourceCategory = o.optString("sourceCategory", "GENERAL"),
                            reflectionText = text,
                            noveltyScore = o.optDouble("noveltyScore", 0.5).toFloat(),
                            urgent = o.optBoolean("urgent", false),
                            surfaced = o.optBoolean("surfaced", false),
                            createdAtMs = o.optLong("createdAtMs", System.currentTimeMillis()),
                            expiresAtMs = o.optLong("expiresAtMs", System.currentTimeMillis() + InnerWorldReflectionRecord.DEFAULT_TTL_MS)
                        )
                    )
                    imported++
                }
            }
        }

        root.optJSONArray(TABLE_INNER_WORLD_DISCOVERIES)?.let { arr ->
            for (i in 0 until arr.length()) {
                val o = arr.optJSONObject(i) ?: continue
                val id = o.optString("id", "").trim()
                val summary = o.optString("summary", "").trim()
                if (id.isNotEmpty() && summary.isNotEmpty()) {
                    upsertInnerWorldDiscovery(
                        InnerWorldDiscoveryRecord(
                            id = id,
                            topic = o.optString("topic", ""),
                            summary = summary,
                            sourceUrl = o.optString("sourceUrl", ""),
                            sourceTitle = o.optString("sourceTitle", ""),
                            urgent = o.optBoolean("urgent", false),
                            surfaced = o.optBoolean("surfaced", false),
                            createdAtMs = o.optLong("createdAtMs", System.currentTimeMillis()),
                            expiresAtMs = o.optLong("expiresAtMs", System.currentTimeMillis() + InnerWorldDiscoveryRecord.DEFAULT_TTL_MS)
                        )
                    )
                    imported++
                }
            }
        }

        root.optJSONArray(TABLE_FRIENDLY_BETS)?.let { arr ->
            for (i in 0 until arr.length()) {
                val o = arr.optJSONObject(i) ?: continue
                val id = o.optString("id", "").trim()
                val summary = o.optString("betSummary", o.optString("topic", "")).trim()
                if (id.isNotEmpty() && summary.isNotEmpty()) {
                    val checkAfter = o.optLong("checkAfterMs", 0L)
                    upsertFriendlyBet(
                        FriendlyBetRecord(
                            id = id,
                            betSummary = summary,
                            targetCheckTimeMillis = checkAfter,
                            status = FriendlyBetStatus.fromWire(o.optString("status", "ACTIVE")),
                            createdAt = o.optLong("createdAt", System.currentTimeMillis()),
                            betId = o.optString("betId", id),
                            topic = o.optString("topic", summary),
                            jarvisPrediction = o.optString("jarvisPrediction", ""),
                            userStance = o.optString("userStance", ""),
                            funStake = o.optString("funStake", ""),
                            checkAfterMs = checkAfter
                        )
                    )
                    imported++
                }
            }
        }

        root.optJSONArray(TABLE_LEARNED_RITUALS)?.let { arr ->
            for (i in 0 until arr.length()) {
                val o = arr.optJSONObject(i) ?: continue
                val id = o.optString("ritualId", "").trim()
                val sig = o.optString("triggerSignature", "").trim()
                if (id.isNotEmpty() && sig.isNotEmpty()) {
                    upsertLearnedRitual(
                        LearnedRitualRecord(
                            ritualId = id,
                            triggerType = o.optString("triggerType", "CONTEXT"),
                            triggerSignature = sig,
                            triggerContext = o.optString("triggerContext", ""),
                            phrase = o.optString("phrase", ""),
                            actionPayload = o.optString("actionPayload", ""),
                            targetPlatform = RitualTargetPlatform.fromWire(o.optString("targetPlatform", "AUTO_SMART")),
                            status = RitualStatus.fromWire(o.optString("status", "ACTIVE")),
                            confidence = o.optDouble("confidence", 0.90).toFloat(),
                            exceptionTags = o.optString("exceptionTags", ""),
                            executionCount = o.optInt("executionCount", 0),
                            skipCount = o.optInt("skipCount", 0),
                            cooldownUntilMs = o.optLong("cooldownUntilMs", 0L),
                            lastTriggeredAtMs = o.optLong("lastTriggeredAtMs", 0L),
                            updatedAtMs = o.optLong("updatedAtMs", System.currentTimeMillis()),
                            createdAtMs = o.optLong("createdAtMs", System.currentTimeMillis())
                        )
                    )
                    imported++
                }
            }
        }

        root.optJSONArray(TABLE_LIVING_TASTE_GRAPH)?.let { arr ->
            for (i in 0 until arr.length()) {
                val o = arr.optJSONObject(i) ?: continue
                val id = o.optString("tasteId", "").trim()
                val label = o.optString("itemLabel", "").trim()
                if (id.isNotEmpty() && label.isNotEmpty()) {
                    upsertLivingTaste(
                        LivingTasteRecord(
                            tasteId = id,
                            category = o.optString("category", "general"),
                            contextTag = o.optString("contextTag", "general"),
                            itemLabel = label,
                            supersedesId = o.optString("supersedesId", ""),
                            coreFavorite = o.optBoolean("coreFavorite", false),
                            halfLifeDays = o.optDouble("halfLifeDays", 21.0),
                            initialWeight = o.optDouble("initialWeight", 1.0).toFloat(),
                            lastReinforcedMs = o.optLong("lastReinforcedMs", System.currentTimeMillis()),
                            createdAtMs = o.optLong("createdAtMs", System.currentTimeMillis())
                        )
                    )
                    imported++
                }
            }
        }

        root.optJSONArray(TABLE_PATTERN_OBSERVATIONS)?.let { arr ->
            for (i in 0 until arr.length()) {
                val o = arr.optJSONObject(i) ?: continue
                val id = o.optString("patternId", "").trim()
                val sig = o.optString("patternSignature", "").trim()
                if (id.isNotEmpty() && sig.isNotEmpty()) {
                    upsertPatternObservation(
                        PatternObservationRecord(
                            patternId = id,
                            patternSignature = sig,
                            category = o.optString("category", "general"),
                            summary = o.optString("summary", ""),
                            sessionCount = o.optInt("sessionCount", 1),
                            proposalStatus = PatternObservationStatus.fromWire(o.optString("proposalStatus", "OBSERVING")),
                            lastObservedMs = o.optLong("lastObservedMs", System.currentTimeMillis()),
                            declinedCooldownUntilMs = o.optLong("declinedCooldownUntilMs", 0L),
                            createdAtMs = o.optLong("createdAtMs", System.currentTimeMillis())
                        )
                    )
                    imported++
                }
            }
        }

        root.optJSONArray(TABLE_OPINION_EVOLUTION_DELTAS)?.let { arr ->
            for (i in 0 until arr.length()) {
                val o = arr.optJSONObject(i) ?: continue
                val key = o.optString("topicKey", "").trim()
                val evolved = o.optString("evolvedStance", "").trim()
                if (key.isNotEmpty() && evolved.isNotEmpty()) {
                    insertOpinionEvolutionDelta(
                        OpinionEvolutionDelta(
                            topicKey = key,
                            previousStance = o.optString("previousStance", "Initial neutral stance"),
                            evolvedStance = evolved,
                            reason = o.optString("reason", ""),
                            convictionAfter = o.optInt("convictionAfter", 70),
                            timestampMs = o.optLong("timestampMs", System.currentTimeMillis())
                        )
                    )
                    imported++
                }
            }
        }

        root.optJSONArray(TABLE_FRIENDSHIP_CHAPTERS)?.let { arr ->
            for (i in 0 until arr.length()) {
                val o = arr.optJSONObject(i) ?: continue
                val num = o.optInt("chapterNum", 0)
                val summary = o.optString("evolutionSummary", "").trim()
                if (num > 0 && summary.isNotEmpty()) {
                    upsertFriendshipChapter(
                        FriendshipChapterRecord(
                            chapterNum = num,
                            periodLabel = o.optString("periodLabel", "Chapter $num"),
                            evolutionSummary = summary,
                            createdAtMillis = o.optLong("createdAtMillis", System.currentTimeMillis())
                        )
                    )
                    imported++
                }
            }
        }

        root.optJSONArray(TABLE_PARKED_CONVERSATION_THREADS)?.let { arr ->
            for (i in 0 until arr.length()) {
                val o = arr.optJSONObject(i) ?: continue
                val id = o.optString("id", "").trim()
                val topic = o.optString("topicSummary", "").trim()
                if (id.isNotEmpty() && topic.isNotEmpty()) {
                    insertParkedConversationThread(
                        ParkedConversationThreadRecord(
                            id = id,
                            topicSummary = topic,
                            parkedAtMillis = o.optLong("parkedAtMillis", System.currentTimeMillis()),
                            expiresAtMillis = o.optLong("expiresAtMillis", System.currentTimeMillis() + ParkedConversationThreadRecord.DEFAULT_TTL_MS),
                            resumed = o.optBoolean("resumed", false)
                        )
                    )
                    imported++
                }
            }
        }

        root.optJSONArray(TABLE_COMPANION_OPINIONS_VAULT)?.let { arr ->
            for (i in 0 until arr.length()) {
                val o = arr.optJSONObject(i) ?: continue
                val key = o.optString("topicKey", "").trim()
                val stance = o.optString("stanceSummary", "").trim()
                if (key.isNotEmpty() && stance.isNotEmpty()) {
                    upsertCompanionOpinion(
                        CompanionOpinionRecord(
                            topicKey = key,
                            stanceSummary = stance,
                            convictionScore = o.optInt("convictionScore", 6).coerceIn(1, 10),
                            lastDebatedAtMillis = o.optLong("lastDebatedAtMillis", 0L)
                        )
                    )
                    imported++
                }
            }
        }

        root.optJSONArray(TABLE_ACTIVE_STORY_ARCS)?.let { arr ->
            for (i in 0 until arr.length()) {
                val o = arr.optJSONObject(i) ?: continue
                val id = o.optString("id", "").trim()
                val title = o.optString("arcTitle", "").trim()
                if (id.isNotEmpty() && title.isNotEmpty()) {
                    upsertStoryArc(
                        ActiveStoryArcRecord(
                            id = id,
                            arcTitle = title,
                            status = StoryArcStatus.fromWire(o.optString("status", "ONGOING")),
                            latestUpdate = o.optString("latestUpdate", ""),
                            updatedAt = o.optLong("updatedAt", System.currentTimeMillis())
                        )
                    )
                    imported++
                }
            }
        }

        root.optJSONArray(TABLE_LORE_VAULT)?.let { arr ->
            for (i in 0 until arr.length()) {
                val o = arr.optJSONObject(i) ?: continue
                val id = o.optString("id", "").trim()
                val title = o.optString("loreTitle", "").trim()
                if (id.isNotEmpty() && title.isNotEmpty()) {
                    upsertLoreItem(
                        LoreVaultRecord(
                            id = id,
                            loreTitle = title,
                            summary = o.optString("summary", ""),
                            laughTriggerCount = o.optInt("laughTriggerCount", 1).coerceAtLeast(1),
                            lastReferencedAt = o.optLong("lastReferencedAt", 0L),
                            anniversaryEpochDay = o.optLong("anniversaryEpochDay", 0L)
                        )
                    )
                    imported++
                }
            }
        }

        root.optJSONArray(TABLE_SHARED_SLANG_VAULT)?.let { arr ->
            for (i in 0 until arr.length()) {
                val o = arr.optJSONObject(i) ?: continue
                val phrase = o.optString("phrase", "").trim()
                if (phrase.isNotEmpty()) {
                    upsertSharedSlang(
                        SharedSlangRecord(
                            phrase = phrase,
                            usageCount = o.optInt("usageCount", 1).coerceAtLeast(1),
                            distinctDays = o.optInt("distinctDays", 1).coerceAtLeast(1),
                            lastSeenDayKey = o.optString("lastSeenDayKey", ""),
                            lastUsedByJarvisAt = o.optLong("lastUsedByJarvisAt", 0L),
                            approved = o.optBoolean("approved", false)
                        )
                    )
                    imported++
                }
            }
        }

        root.optJSONObject(TABLE_COMPANION_BOND_STATE)?.let { b ->
            upsertCompanionBondState(
                CompanionBondStateRecord(
                    bondScore = b.optInt("bondScore", CompanionBondStateRecord.DEFAULT_BOND_SCORE).coerceIn(0, 100),
                    roastTolerance = b.optInt("roastTolerance", CompanionBondStateRecord.DEFAULT_ROAST_TOLERANCE).coerceIn(0, 100),
                    currentJarvisMood = JarvisCompanionMood.fromWire(b.optString("currentJarvisMood", "CHILL")),
                    banterStreak = b.optInt("banterStreak", 0).coerceAtLeast(0),
                    lastEscalationAtMs = b.optLong("lastEscalationAtMs", 0L),
                    stressOverrideUntilMs = b.optLong("stressOverrideUntilMs", 0L),
                    silenceCooldownUntilMs = b.optLong("silenceCooldownUntilMs", 0L),
                    highestUnlockedStage = b.optInt("highestUnlockedStage", 1).coerceIn(1, 5),
                    updatedAtMs = b.optLong("updatedAtMs", System.currentTimeMillis())
                )
            )
            imported++
        }

        root.optJSONObject(TABLE_JARVIS_AFFECTIVE_STATE)?.let { a ->
            upsertAffectiveState(
                JarvisAffectiveStateRecord(
                    valence = a.optDouble("valence", JarvisAffectiveStateRecord.DEFAULT_VALENCE.toDouble()).toFloat().coerceIn(0f, 100f),
                    arousal = a.optDouble("arousal", JarvisAffectiveStateRecord.DEFAULT_AROUSAL.toDouble()).toFloat().coerceIn(0f, 100f),
                    attachment = a.optDouble("attachment", JarvisAffectiveStateRecord.DEFAULT_ATTACHMENT.toDouble()).toFloat().coerceIn(0f, 100f),
                    hurtScore = a.optDouble("hurtScore", JarvisAffectiveStateRecord.DEFAULT_HURT_SCORE.toDouble()).toFloat().coerceIn(0f, JarvisAffectiveStateRecord.MAX_HURT_SCORE),
                    afterglowTag = AfterglowTag.fromWire(a.optString("afterglowTag", "NONE")),
                    afterglowExpiresAtMillis = a.optLong("afterglowExpiresAtMillis", 0L),
                    lastInteractionAtMillis = a.optLong("lastInteractionAtMillis", 0L),
                    lastDecayAtMillis = a.optLong("lastDecayAtMillis", System.currentTimeMillis()),
                    dominantDrive = DominantInternalDrive.fromWire(a.optString("dominantDrive", "NONE")),
                    hurtClearedAtMillis = a.optLong("hurtClearedAtMillis", 0L),
                    lastHurtIncrementAtMillis = a.optLong("lastHurtIncrementAtMillis", 0L),
                    momentumState = EmotionalMomentumState.fromWire(a.optString("momentumState", "STEADY")),
                    banterComboCount = a.optInt("banterComboCount", 0).coerceAtLeast(0)
                )
            )
            imported++
        }

        }
        return imported
    }

    private fun encryptField(plainText: String): String {
        if (plainText.isEmpty()) return ""
        return try {
            val iv = ByteArray(12)
            SecureRandom().nextBytes(iv)
            val cipher = Cipher.getInstance("AES/GCM/NoPadding")
            cipher.init(Cipher.ENCRYPT_MODE, secretKey, GCMParameterSpec(128, iv))
            val encrypted = cipher.doFinal(plainText.toByteArray(Charsets.UTF_8))
            val combined = ByteArray(iv.size + encrypted.size)
            System.arraycopy(iv, 0, combined, 0, iv.size)
            System.arraycopy(encrypted, 0, combined, iv.size, encrypted.size)
            Base64.encodeToString(combined, Base64.NO_WRAP)
        } catch (_: Exception) {
            plainText
        }
    }

    private fun decryptField(cipherText: String): String {
        if (cipherText.isEmpty()) return ""
        return try {
            val combined = Base64.decode(cipherText, Base64.NO_WRAP)
            if (combined.size <= 12) return cipherText
            val iv = combined.copyOfRange(0, 12)
            val payload = combined.copyOfRange(12, combined.size)
            val cipher = Cipher.getInstance("AES/GCM/NoPadding")
            cipher.init(Cipher.DECRYPT_MODE, secretKey, GCMParameterSpec(128, iv))
            String(cipher.doFinal(payload), Charsets.UTF_8)
        } catch (_: Exception) {
            cipherText
        }
    }

    @Synchronized
    private fun loadOrGenerateAes256Key(): SecretKey {
        val prefsName = "jarvis_sqlcipher_keystore"
        val wrapAlias = "jarvis_db_wrap_key_v1"
        val legacyKeyPref = "aes256_master_key"
        val wrappedKeyPref = "aes256_master_key_wrapped"
        val prefs = appContext.getSharedPreferences(prefsName, Context.MODE_PRIVATE)

        fun wrapWithKeystore(rawKey: ByteArray, masterKey: SecretKey): String {
            val cipher = Cipher.getInstance("AES/GCM/NoPadding")
            cipher.init(Cipher.ENCRYPT_MODE, masterKey)
            val iv = cipher.iv
            val ct = cipher.doFinal(rawKey)
            val combined = ByteArray(1 + iv.size + ct.size)
            combined[0] = iv.size.toByte()
            System.arraycopy(iv, 0, combined, 1, iv.size)
            System.arraycopy(ct, 0, combined, 1 + iv.size, ct.size)
            return Base64.encodeToString(combined, Base64.NO_WRAP)
        }

        fun unwrapWithKeystore(wrappedB64: String, masterKey: SecretKey): ByteArray? {
            val combined = Base64.decode(wrappedB64, Base64.NO_WRAP)
            if (combined.size <= 13) return null
            val ivLen = combined[0].toInt() and 0xFF
            if (ivLen !in 12..16 || combined.size <= 1 + ivLen) return null
            val iv = combined.copyOfRange(1, 1 + ivLen)
            val ct = combined.copyOfRange(1 + ivLen, combined.size)
            val cipher = Cipher.getInstance("AES/GCM/NoPadding")
            cipher.init(Cipher.DECRYPT_MODE, masterKey, GCMParameterSpec(128, iv))
            return cipher.doFinal(ct).takeIf { it.size == 32 }
        }

        // 1. Prefer existing hardware-backed wrapped key
        val wrappedB64 = prefs.getString(wrappedKeyPref, null)
        if (!wrappedB64.isNullOrBlank()) {
            val recovered = com.jarvis.assistant.privacy.KeystoreCorruptionRecovery.initializeWithRecovery(
                initializer = {
                    val master = com.jarvis.assistant.privacy.KeystoreCorruptionRecovery.getOrCreateAes256GcmKey(wrapAlias)
                    val curWrapped = prefs.getString(wrappedKeyPref, null)
                    if (!curWrapped.isNullOrBlank()) {
                        val unwrapped = unwrapWithKeystore(curWrapped, master)
                        if (unwrapped != null) return@initializeWithRecovery unwrapped
                    }
                    val fresh = ByteArray(32).also { SecureRandom().nextBytes(it) }
                    prefs.edit().putString(wrappedKeyPref, wrapWithKeystore(fresh, master)).apply()
                    fresh
                },
                deleteCorruptedPrefs = { prefs.edit().remove(wrappedKeyPref).apply() },
                deleteKeystoreAlias = {
                    com.jarvis.assistant.privacy.KeystoreCorruptionRecovery.deleteAndroidKeyStoreAliasSafely(wrapAlias)
                },
                fallback = {
                    val legacyRaw = prefs.getString(legacyKeyPref, null)
                        ?.let { runCatching { Base64.decode(it, Base64.NO_WRAP) }.getOrNull() }
                        ?.takeIf { it.size == 32 }
                    legacyRaw ?: ByteArray(32).also {
                        SecureRandom().nextBytes(it)
                        prefs.edit().putString(legacyKeyPref, Base64.encodeToString(it, Base64.NO_WRAP)).apply()
                    }
                }
            )
            return SecretKeySpec(recovered.value, "AES")
        }

        // 2. Migrate legacy plaintext key (or generate fresh key) and wrap via AndroidKeyStore when available
        val existingLegacyB64 = prefs.getString(legacyKeyPref, null)
        val rawKey = if (!existingLegacyB64.isNullOrBlank()) {
            runCatching { Base64.decode(existingLegacyB64, Base64.NO_WRAP) }
                .getOrNull()
                ?.takeIf { it.size == 32 }
                ?: ByteArray(32).also { SecureRandom().nextBytes(it) }
        } else {
            ByteArray(32).also { SecureRandom().nextBytes(it) }
        }

        val wrappedAttempt = com.jarvis.assistant.privacy.KeystoreCorruptionRecovery.initializeWithRecovery(
            initializer = {
                val master = com.jarvis.assistant.privacy.KeystoreCorruptionRecovery.getOrCreateAes256GcmKey(wrapAlias)
                val wrapped = wrapWithKeystore(rawKey, master)
                val verified = unwrapWithKeystore(wrapped, master)
                if (verified != null && verified.contentEquals(rawKey)) {
                    prefs.edit()
                        .putString(wrappedKeyPref, wrapped)
                        .remove(legacyKeyPref)
                        .apply()
                }
                rawKey
            },
            deleteCorruptedPrefs = { prefs.edit().remove(wrappedKeyPref).apply() },
            deleteKeystoreAlias = {
                com.jarvis.assistant.privacy.KeystoreCorruptionRecovery.deleteAndroidKeyStoreAliasSafely(wrapAlias)
            },
            fallback = {
                // Robolectric / JVM test environment where AndroidKeyStore provider is unavailable
                prefs.edit().putString(legacyKeyPref, Base64.encodeToString(rawKey, Base64.NO_WRAP)).apply()
                rawKey
            }
        )
        return SecretKeySpec(wrappedAttempt.value, "AES")
    }

    data class EphemeralPruneResult(
        val fingerprintsDeleted: Int = 0,
        val expiredReflectionsDeleted: Int = 0,
        val expiredDiscoveriesDeleted: Int = 0,
        val expiredDaydreamsDeleted: Int = 0,
        val oldPcAuditRowsDeleted: Int = 0,
        val oldSyncDedupRowsDeleted: Int = 0,
        val oldHistoryRowsDeleted: Int = 0
    ) {
        val totalDeleted: Int
            get() = fingerprintsDeleted +
                expiredReflectionsDeleted +
                expiredDiscoveriesDeleted +
                expiredDaydreamsDeleted +
                oldPcAuditRowsDeleted +
                oldSyncDedupRowsDeleted +
                oldHistoryRowsDeleted
    }

    /**
     * Wave D 30-day endurance pruning: strictly deletes ONLY expired/ephemeral cache rows
     * and enforces hard row caps on audit logs. ZERO TTL pruning is ever applied to durable
     * memories, chats, friendship chapters, parked threads, opinions, story arcs, bond state,
     * affective state, lore, slang, bets, rituals, tastes, or reminders.
     */
    fun runEphemeralMaintenancePruning(nowMs: Long = System.currentTimeMillis()): EphemeralPruneResult {
        val db = writableDatabase
        val sevenDaysAgo = nowMs - 7L * 86_400_000L
        val thirtyDaysAgo = nowMs - 30L * 86_400_000L
        var fp = 0
        var refl = 0
        var disc = 0
        var dream = 0
        var audit = 0
        var dedup = 0
        var hist = 0
        db.runSafeWriteTransaction {
            fp = db.delete(TABLE_MESSAGE_FINGERPRINTS, "updated_at_ms < ?", arrayOf(sevenDaysAgo.toString()))
            refl = db.delete(TABLE_INNER_WORLD_REFLECTIONS, "expires_at_ms > 0 AND expires_at_ms < ?", arrayOf(nowMs.toString()))
            disc = db.delete(TABLE_INNER_WORLD_DISCOVERIES, "expires_at_ms > 0 AND expires_at_ms < ?", arrayOf(nowMs.toString()))
            dream = db.delete(TABLE_DAYDREAM_SPARKS, "expires_at > 0 AND expires_at < ?", arrayOf(nowMs.toString()))
            dedup = db.delete(TABLE_PC_SYNC_DEDUP_LEDGER, "synced_at_ms < ?", arrayOf(thirtyDaysAgo.toString()))
            audit = db.delete(
                TABLE_PC_ACTION_AUDIT_LOG,
                "audit_id NOT IN (SELECT audit_id FROM $TABLE_PC_ACTION_AUDIT_LOG ORDER BY created_at_ms DESC LIMIT ?)",
                arrayOf(MAX_PC_AUDIT_ROWS.toString())
            )
            hist = db.delete(
                TABLE_AUTO_REPLY_HISTORY,
                "id NOT IN (SELECT id FROM $TABLE_AUTO_REPLY_HISTORY ORDER BY timestamp_ms DESC LIMIT ?)",
                arrayOf(MAX_HISTORY_ROWS.toString())
            )
        }
        return EphemeralPruneResult(
            fingerprintsDeleted = fp,
            expiredReflectionsDeleted = refl,
            expiredDiscoveriesDeleted = disc,
            expiredDaydreamsDeleted = dream,
            oldPcAuditRowsDeleted = audit,
            oldSyncDedupRowsDeleted = dedup,
            oldHistoryRowsDeleted = hist
        )
    }

    companion object {
        private const val TAG = "JarvisAutoReplyDB"
        const val DB_NAME = "jarvis_autonomous_calls_encrypted.db"
        const val DB_VERSION = 23
        const val MAX_HISTORY_ROWS = 300
        const val DEFAULT_HISTORY_PAGE_SIZE = 100
        private const val LEGACY_TABLE_CALLS = "autonomous_call_recordings"
        private const val LEGACY_TABLE_CONTACT_LANGUAGE = "contact_language_memory"
        const val TABLE_AUTO_REPLY_HISTORY = "autonomous_reply_history"
        private const val TABLE_THREAD_TURNS = "thread_conversation_turns"
        private const val TABLE_CONTACT_RULES = "contact_autoreply_rules"
        private const val TABLE_ACTIVITY_BRIEFING = "autoreply_activity_briefing"
        private const val TABLE_MESSAGE_FINGERPRINTS = "autoreply_message_fingerprints"
        const val TABLE_PENDING_FOLLOW_UPS = "pending_follow_ups"
        const val TABLE_EPISODIC_MEMORIES = "episodic_memories"
        const val TABLE_PROACTIVE_CHECKIN_HISTORY = "proactive_checkin_history"
        const val TABLE_COMPANION_BOND_STATE = "companion_bond_state"
        const val TABLE_BROKEN_PROMISES_AND_GAGS = "broken_promises_and_gags"
        const val TABLE_CURIOSITY_QUEUE = "curiosity_queue"
        const val TABLE_JARVIS_AFFECTIVE_STATE = "jarvis_affective_state"
        const val TABLE_EMOTIONAL_MEMORY_IMPRINTS = "emotional_memory_imprints"
        const val TABLE_SHARED_SLANG_VAULT = "shared_slang_vault"
        const val TABLE_LORE_VAULT = "lore_vault"
        const val TABLE_DAYDREAM_SPARKS = "daydream_sparks"
        const val TABLE_ACTIVE_STORY_ARCS = "active_story_arcs"
        const val TABLE_FRIENDLY_BETS = "friendly_bets"
        const val TABLE_RHYTHM_PATTERNS = "rhythm_patterns"
        const val TABLE_MUTUAL_GROWTH_LOG = "mutual_growth_log"
        const val TABLE_SELF_IDENTITY_MANIFEST = "self_identity_manifest"
        const val TABLE_SELF_EVOLUTION_LOG = "self_evolution_log"
        const val TABLE_COMPANION_OPINIONS_VAULT = "companion_opinions_vault"
        const val TABLE_PARKED_CONVERSATION_THREADS = "parked_conversation_threads"
        const val TABLE_PERSONALITY_CALIBRATION_WEIGHTS = "personality_calibration_weights"
        const val TABLE_FRIENDSHIP_CHAPTERS = "friendship_chapters"
        const val TABLE_DURABLE_EVICTED_TURNS = "durable_evicted_turns_queue"
        const val TABLE_PC_LEARNED_SKILLS = "pc_learned_skills"
        const val TABLE_PC_ACTION_AUDIT_LOG = "pc_action_audit_log"
        const val TABLE_PC_TUNNEL_CREDENTIALS = "pc_tunnel_credentials"
        const val TABLE_PC_SYNC_DEDUP_LEDGER = "pc_sync_dedup_ledger"
        const val TABLE_ANTI_REPETITION_LEDGER = "anti_repetition_ledger"
        const val TABLE_INNER_WORLD_REFLECTIONS = "inner_world_reflections"
        const val TABLE_INNER_WORLD_DISCOVERIES = "inner_world_discoveries"
        const val TABLE_LEARNED_RITUALS = "learned_rituals"
        const val TABLE_LIVING_TASTE_GRAPH = "living_taste_graph"
        const val TABLE_PATTERN_OBSERVATIONS = "pattern_observations"
        const val TABLE_OPINION_EVOLUTION_DELTAS = "opinion_evolution_deltas"
        private const val PC_TUNNEL_PRIMARY_SLOT_ID = "primary_pc_v56"
        private const val MAX_PC_AUDIT_ROWS = 300
        private const val BOND_STATE_PRIMARY_ID = "primary"
        private const val AFFECTIVE_STATE_PRIMARY_ID = "primary"

        const val IDX_HISTORY_TS = "idx_reply_history_ts"
        const val IDX_HISTORY_SENDER_KEY = "idx_reply_history_sender_key"
        const val IDX_HISTORY_PACKAGE = "idx_reply_history_pkg"
        const val IDX_HISTORY_DECISION = "idx_reply_history_decision"
        const val IDX_HISTORY_FP = "idx_reply_history_fp"
        const val IDX_FOLLOW_UPS_SCHEDULE = "idx_pending_follow_ups_schedule"
        const val IDX_FOLLOW_UPS_SOURCE_MSG = "idx_pending_follow_ups_source_msg"
        const val IDX_FOLLOW_UPS_SENDER_FP = "idx_pending_follow_ups_sender_fp"
        const val IDX_EPISODIC_SALIENCE = "idx_episodic_memories_salience"
        const val IDX_EPISODIC_MENTIONED = "idx_episodic_memories_mentioned"
        const val IDX_CHECKIN_TOPIC_TS = "idx_proactive_checkin_topic_ts"
        const val IDX_CHECKIN_TS = "idx_proactive_checkin_ts"
        const val IDX_PROMISES_GAGS_ELIGIBLE = "idx_promises_gags_eligible"
        const val IDX_CURIOSITY_QUEUE_ACTIVE = "idx_curiosity_queue_active"
        const val IDX_IMPRINTS_LINKED_MEM = "idx_emotional_imprints_linked_mem"
        const val IDX_IMPRINTS_TENSION_TS = "idx_emotional_imprints_tension_ts"
        const val IDX_SLANG_APPROVED = "idx_shared_slang_approved"
        const val IDX_LORE_LAUGHS = "idx_lore_vault_laughs"
        const val IDX_DAYDREAM_ACTIVE = "idx_daydream_sparks_active"
        const val IDX_STORY_ARCS_STATUS = "idx_story_arcs_status"
        const val IDX_BETS_STATUS = "idx_friendly_bets_status"
        const val IDX_BETS_CHECK_AFTER = "idx_friendly_bets_check_after"
        const val IDX_MUTUAL_GROWTH_TS = "idx_mutual_growth_ts"
        const val IDX_EVOLUTION_LOG_TS = "idx_self_evolution_log_ts"
        const val IDX_OPINIONS_CONVICTION = "idx_companion_opinions_conviction"
        const val IDX_PARKED_THREADS_ACTIVE = "idx_parked_threads_active"
        const val IDX_FRIENDSHIP_CHAPTERS_TS = "idx_friendship_chapters_ts"
        const val IDX_PC_SKILLS_KEY = "idx_pc_learned_skills_key"
        const val IDX_PC_AUDIT_TS = "idx_pc_action_audit_ts"
        const val IDX_PC_AUDIT_CAP = "idx_pc_action_audit_cap"
        const val IDX_ANTI_REP_SLOT_TS = "idx_anti_repetition_slot_ts"
        const val IDX_INNER_REFLECTIONS_ACTIVE = "idx_inner_world_reflections_active"
        const val IDX_INNER_DISCOVERIES_ACTIVE = "idx_inner_world_discoveries_active"
        const val IDX_LEARNED_RITUALS_SIG = "idx_learned_rituals_sig"
        const val IDX_LEARNED_RITUALS_STATUS = "idx_learned_rituals_status"
        const val IDX_LIVING_TASTE_CAT_WEIGHT = "idx_living_taste_cat_weight"
        const val IDX_PATTERN_OBS_STATUS_SIG = "idx_pattern_obs_status_sig"
        const val IDX_OPINION_EVO_DELTAS_TS = "idx_opinion_evolution_deltas_ts"

        val HISTORY_INDEX_NAMES = listOf(
            IDX_HISTORY_TS,
            IDX_HISTORY_SENDER_KEY,
            IDX_HISTORY_PACKAGE,
            IDX_HISTORY_DECISION,
            IDX_HISTORY_FP
        )

        private const val MAX_TURNS_PER_THREAD = 20
        private const val THREAD_TURN_TTL_MS = 72L * 3600_000L // 72 hours
        private const val MAX_BRIEFING_ROWS = 200
        private const val BRIEFING_TTL_MS = 7L * 24L * 3600_000L // 7 days
        private const val MAX_FINGERPRINT_ROWS = 1500
        private const val FINGERPRINT_TTL_MS = 14L * 24L * 3600_000L // 14 days
        private const val MAX_FOLLOW_UP_ROWS = 80
        const val MAX_CHECKIN_HISTORY_ROWS = 40
        private const val DUAL_SOURCE_MERGE_WINDOW_MS = 5L * 60_000L

        @Volatile
        private var INSTANCE: JarvisAutonomousDatabase? = null

        @JvmStatic
        fun normalizeContactRuleKey(raw: String): String {
            return raw.trim()
                .lowercase(Locale.ROOT)
                .removePrefix("@")
                .replace(Regex("\\s+"), " ")
                .trim()
        }

        @JvmStatic
        fun getInstance(context: Context): JarvisAutonomousDatabase {
            val appCtx = context.applicationContext
            val existing = INSTANCE
            if (existing != null && existing.appContext === appCtx) {
                return existing
            }
            return synchronized(this) {
                val cur = INSTANCE
                if (cur != null && cur.appContext === appCtx) {
                    cur
                } else {
                    runCatching { cur?.close() }
                    JarvisAutonomousDatabase(appCtx).also {
                        INSTANCE = it
                    }
                }
            }
        }
    }
}
