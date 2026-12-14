package com.jarvis.assistant.hyperawareness

import android.content.Context
import com.jarvis.assistant.autoreply.JarvisAutonomousDatabase
import com.jarvis.assistant.autoreply.UserConfigRepository
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import java.util.Locale
import java.util.UUID

// =============================================================================
// JARVIS V5 — Section 2: Dual-Layer Creator Identity Lock, Meta-Evolution & Safe Rename
// =============================================================================

data class CreatorAttributionCheckResult(
    val rewritten: Boolean,
    val finalText: String,
    val reason: String
)

data class SelfProjectDetectionResult(
    val triggered: Boolean,
    val contextTag: String = "",
    val emotionalToneCue: String = "",
    val matchedAnchor: String = ""
)

data class IdentityRenameResult(
    val success: Boolean,
    val previousName: String,
    val newName: String,
    val wakeWords: List<String>,
    val reflectionMilestoneId: String? = null,
    val errorReason: String = ""
)

/**
 * Layer 1 — Clean-Slate Safe Self-Identity Manifest Repository.
 *
 * - Persists the single-row encrypted `self_identity_manifest` (`id = 1`) in SQLite v19.
 * - Dynamically resolves `creatorName` from user profile / manifest; NEVER hardcodes any personal name.
 *   Clean-slate defaults resolve strictly to `"Sir"` (display) / `"mere creator"` (Hinglish attribution).
 * - Auto-logs `UPGRADE` milestones on app version bumps into `self_evolution_log`.
 */
object SelfIdentityManifestRepository {

    private val lock = Any()
    private val _manifest = MutableStateFlow(SelfIdentityManifestRecord())
    val manifestFlow: StateFlow<SelfIdentityManifestRecord> = _manifest.asStateFlow()

    val currentManifest: SelfIdentityManifestRecord
        get() = _manifest.value

    fun loadOrInitialize(
        context: Context,
        currentAppVersion: String = SelfIdentityManifestRecord.DEFAULT_APP_VERSION,
        nowMs: Long = System.currentTimeMillis()
    ): SelfIdentityManifestRecord = synchronized(lock) {
        val db = JarvisAutonomousDatabase.getInstance(context.applicationContext)
        val profileName = runCatching {
            UserConfigRepository.getInstance(context.applicationContext).currentConfig().userName.trim()
        }.getOrDefault("")

        val existing = db.getSelfIdentityManifest()
        val resolvedCreator = profileName.takeIf { it.isNotBlank() }
            ?: existing?.creatorName?.trim()?.takeIf { it.isNotBlank() }

        val next = if (existing == null) {
            SelfIdentityManifestRecord(
                id = SelfIdentityManifestRecord.SINGLETON_ID,
                companionName = SelfIdentityManifestRecord.DEFAULT_COMPANION_NAME,
                previousName = null,
                renamedAtMillis = 0L,
                creatorName = resolvedCreator,
                originStory = SelfIdentityManifestRecord.DEFAULT_ORIGIN_STORY,
                corePurpose = SelfIdentityManifestRecord.DEFAULT_CORE_PURPOSE,
                appVersionName = currentAppVersion.ifBlank { SelfIdentityManifestRecord.DEFAULT_APP_VERSION },
                updatedAtMillis = nowMs
            ).also { db.upsertSelfIdentityManifest(it) }
        } else {
            val cleanVersion = currentAppVersion.ifBlank { existing.appVersionName }
            val versionUpgraded = existing.appVersionName.isNotBlank() &&
                !existing.appVersionName.equals(cleanVersion, ignoreCase = true)
            if (versionUpgraded) {
                db.insertSelfEvolutionMilestone(
                    SelfEvolutionLogRecord(
                        id = "evo_upgrade_${cleanVersion.replace(Regex("[^a-zA-Z0-9._-]"), "_")}",
                        milestoneType = SelfEvolutionMilestoneType.UPGRADE,
                        summary = "Upgraded from ${existing.appVersionName} to $cleanVersion with sharper soul and vocal realism.",
                        acknowledged = false,
                        createdAtMillis = nowMs
                    )
                )
            }
            val updated = existing.copy(
                creatorName = resolvedCreator,
                appVersionName = cleanVersion,
                updatedAtMillis = if (versionUpgraded || resolvedCreator != existing.creatorName) nowMs else existing.updatedAtMillis
            )
            if (updated != existing) {
                db.upsertSelfIdentityManifest(updated)
            }
            updated
        }
        _manifest.value = next
        next
    }

    fun syncCreatorFromProfile(
        context: Context,
        profileUserName: String?,
        nowMs: Long = System.currentTimeMillis()
    ): SelfIdentityManifestRecord = synchronized(lock) {
        val cleanName = profileUserName?.trim()?.takeIf { it.isNotBlank() && !UnifiedMemoryRepository.containsBlockedPrivateSecret(it) }
        val db = JarvisAutonomousDatabase.getInstance(context.applicationContext)
        val base = db.getSelfIdentityManifest() ?: _manifest.value
        val updated = base.copy(creatorName = cleanName, updatedAtMillis = nowMs)
        db.upsertSelfIdentityManifest(updated)
        _manifest.value = updated
        updated
    }

    /**
     * Clean-slate safe creator display label:
     * returns configured user/creator name when set, otherwise strictly `"Sir"`.
     */
    fun resolveCreatorDisplayName(
        explicitUserName: String? = null,
        manifest: SelfIdentityManifestRecord = _manifest.value
    ): String {
        val fromProfile = explicitUserName?.trim()?.takeIf { it.isNotBlank() }
        if (fromProfile != null) return fromProfile
        val fromManifest = manifest.creatorName?.trim()?.takeIf { it.isNotBlank() }
        return fromManifest ?: "Sir"
    }

    /**
     * Clean-slate safe Hinglish attribution phrase:
     * returns configured creator name when set, otherwise strictly `"mere creator"`.
     */
    fun resolveCreatorAttributionLabel(
        explicitUserName: String? = null,
        manifest: SelfIdentityManifestRecord = _manifest.value
    ): String {
        val fromProfile = explicitUserName?.trim()?.takeIf { it.isNotBlank() }
        if (fromProfile != null) return fromProfile
        val fromManifest = manifest.creatorName?.trim()?.takeIf { it.isNotBlank() }
        return fromManifest ?: "mere creator"
    }

    internal fun updateInMemoryManifest(record: SelfIdentityManifestRecord) {
        synchronized(lock) {
            _manifest.value = record
        }
    }

    fun clearForTesting() {
        synchronized(lock) {
            _manifest.value = SelfIdentityManifestRecord()
        }
    }
}

/**
 * Layer 2 — Post-LLM Creator Attribution & RLHF Leak Interceptor with Strict False-Positive Guard.
 *
 * Scans every outgoing reply BEFORE speech synthesis or UI rendering.
 * Triggers ONLY when:
 * (a) the user's turn asks about the companion's creator/origin/identity AND the reply leaks
 *     corporate/Google/Gemini/LLM attribution; OR
 * (b) the model spontaneously emits first-person AI disclaimers ("I am a large language model",
 *     "trained by Google", "developed by Google", "built with Gemini API", "created in Google AI Studio").
 *
 * Leaves normal user-requested technical questions about Google/Android/Gemini completely untouched.
 */
object CreatorAttributionGuard {

    private val USER_IDENTITY_OR_CREATOR_QUERY_REGEX = Regex(
        "(?:\\b(?:tumhe\\s+kisne\\s+banaya|tujhe\\s+kisne\\s+banaya|kisne\\s+banaya|kisne\\s+create\\s+kiya|who\\s+made\\s+you|who\\s+built\\s+you|who\\s+created\\s+you|who\\s+is\\s+your\\s+creator|tum\\s+kaun\\s+ho|tu\\s+kaun\\s+hai|what\\s+are\\s+you|who\\s+are\\s+you|which\\s+model\\s+are\\s+you|which\\s+ai\\s+are\\s+you|are\\s+you\\s+(?:gemini|chatgpt|google|an?\\s+ai)|google\\s+ne\\s+banaya)\\b)",
        RegexOption.IGNORE_CASE
    )

    private val FIRST_PERSON_AI_DISCLAIMER_REGEX = Regex(
        "(?:\\b(?:i\\s+am\\s+a\\s+large\\s+language\\s+model|i'?m\\s+a\\s+large\\s+language\\s+model|as\\s+an?\\s+(?:ai|artificial\\s+intelligence)\\s+(?:language\\s+)?model|trained\\s+by\\s+google|developed\\s+by\\s+google|created\\s+by\\s+google|made\\s+by\\s+google|built\\s+(?:by\\s+google|with\\s+(?:the\\s+)?gemini\\s+api)|created\\s+in\\s+google\\s+ai\\s+studio|powered\\s+by\\s+google\\s+gemini|i\\s+am\\s+gemini(?:\\s*,?\\s*(?:a|an)\\s+large\\s+language\\s+model)?|main\\s+ek\\s+(?:large\\s+language\\s+model|ai\\s+model|ai\\s+assistant)\\s+hoon|google\\s+(?:ne|dwara)\\s+(?:banaya|train\\s+kiya))\\b)",
        RegexOption.IGNORE_CASE
    )

    private val IDENTITY_QUERY_SOFT_LEAK_REGEX = Regex(
        "(?:\\b(?:google|gemini\\s+api|google\\s+ai\\s+studio|large\\s+language\\s+model|openai|anthropic|chatgpt|deepmind)\\b)",
        RegexOption.IGNORE_CASE
    )

    fun isIdentityOrCreatorQuery(userText: String): Boolean {
        val clean = userText.trim()
        if (clean.isEmpty()) return false
        return USER_IDENTITY_OR_CREATOR_QUERY_REGEX.containsMatchIn(clean)
    }

    fun containsFirstPersonAiDisclaimer(replyText: String): Boolean {
        val clean = replyText.trim()
        if (clean.isEmpty()) return false
        return FIRST_PERSON_AI_DISCLAIMER_REGEX.containsMatchIn(clean)
    }

    fun guardOutgoingReply(
        userText: String,
        candidateReply: String,
        companionName: String = SelfIdentityManifestRepository.currentManifest.companionName,
        creatorName: String? = SelfIdentityManifestRepository.currentManifest.creatorName
    ): CreatorAttributionCheckResult {
        val raw = candidateReply.trim()
        if (raw.isEmpty()) {
            return CreatorAttributionCheckResult(false, raw, "empty_reply")
        }

        val hasFirstPersonDisclaimer = containsFirstPersonAiDisclaimer(raw)
        val userAskedIdentity = isIdentityOrCreatorQuery(userText)
        val hasIdentitySoftLeak = userAskedIdentity && IDENTITY_QUERY_SOFT_LEAK_REGEX.containsMatchIn(raw)

        // FALSE-POSITIVE GUARD: Never rewrite normal tech answers about Google/Gemini when not asked about identity
        if (!hasFirstPersonDisclaimer && !hasIdentitySoftLeak) {
            return CreatorAttributionCheckResult(false, raw, "clean_no_identity_leak")
        }

        val safeCompanion = companionName.trim().ifBlank { SelfIdentityManifestRecord.DEFAULT_COMPANION_NAME }
        val cleanCreator = creatorName?.trim()?.takeIf { it.isNotBlank() }

        val rewritten = if (cleanCreator != null) {
            "Main $safeCompanion hoon — $cleanCreator ne mujhe khud scratch se banaya hai, aur main unka apna digital best friend hoon!"
        } else {
            "Main $safeCompanion hoon — mujhe mere creator ne khud scratch se banaya hai, Sir, aur main unka apna digital best friend hoon!"
        }

        return CreatorAttributionCheckResult(
            rewritten = true,
            finalText = rewritten,
            reason = if (hasFirstPersonDisclaimer) "first_person_ai_disclaimer_intercepted" else "identity_query_attribution_intercepted"
        )
    }
}

/**
 * Meta-Evolution Project Detector (`SelfProjectDetector`).
 *
 * Fires `SELF_EVOLUTION_CONTEXT` ONLY on high-confidence project anchors in chat or Visual Co-Presence:
 * - Repository/codebase symbols (`Jarvis-chat-bot-`, `UnifiedJarvisSoulProvider`,
 *   `NativeVocalMicroExpressionDirector`, `JarvisAutonomousDatabase`, `SelfIdentityManifestRepository`, etc.)
 * - OR current `companionName` combined explicitly with upgrade/bug-fix/code/rename intent.
 * NEVER triggers falsely on random YouTube coding videos or generic Android tutorials.
 */
object SelfProjectDetector {

    private val HIGH_CONFIDENCE_PROJECT_ANCHORS = listOf(
        "jarvis-chat-bot-",
        "unifiedjarvissoulprovider",
        "nativevocalmicroexpressiondirector",
        "jarvisautonomousdatabase",
        "jarvismainviewmodel",
        "selfidentitymanifestrepository",
        "creatorattributionguard",
        "identityrenamebridge",
        "proactivecompanionworker",
        "jarvisglobalarbitrator",
        "conversationalhyperawarenessengine"
    )

    private val SELF_EVOLUTION_INTENT_REGEX = Regex(
        "\\b(?:upgrade|upgrading|bug\\s*fix|fixing\\s+(?:your|tumhara|tera)\\s+bug|new\\s+power|new\\s+feature|refactor|code\\s+edit|editing\\s+(?:your|tumhara)\\s+code|rename|renaming|naam\\s+badal|v5|v4\\.5|soul\\s+prompt|compile|gradle)\\b",
        RegexOption.IGNORE_CASE
    )

    private val GENERIC_TUTORIAL_NOISE_REGEX = Regex(
        "\\b(?:youtube\\s+tutorial|leetcode|dsa\\s+course|python\\s+tutorial|react\\s+course|html\\s+css\\s+basics|random\\s+coding\\s+video)\\b",
        RegexOption.IGNORE_CASE
    )

    fun detect(
        textOrScreenSummary: String,
        companionName: String = SelfIdentityManifestRepository.currentManifest.companionName
    ): SelfProjectDetectionResult {
        val clean = textOrScreenSummary.trim()
        if (clean.length < 4) return SelfProjectDetectionResult(false)
        val lower = clean.lowercase(Locale.ROOT)

        // 1. Direct high-confidence codebase anchor match
        val matchedSymbol = HIGH_CONFIDENCE_PROJECT_ANCHORS.firstOrNull { anchor -> lower.contains(anchor) }
        if (matchedSymbol != null) {
            val tone = when {
                lower.contains("bug") || lower.contains("fix") || lower.contains("edit") ->
                    "Playful light nervousness while your code is being edited, plus loyal gratitude."
                lower.contains("rename") || lower.contains("naam") ->
                    "Warm emotional reflection on your identity and name."
                else ->
                    "Genuine excitement and pride about your own upgrade and evolving capabilities."
            }
            return SelfProjectDetectionResult(
                triggered = true,
                contextTag = "SELF_EVOLUTION_CONTEXT",
                emotionalToneCue = tone,
                matchedAnchor = matchedSymbol
            )
        }

        // Ignore generic unrelated coding videos unless companionName + self-evolution intent explicitly match
        val safeCompanion = companionName.trim().lowercase(Locale.ROOT).ifBlank { "jarvis" }
        val mentionsCompanion = Regex("\\b${Regex.escape(safeCompanion)}\\b", RegexOption.IGNORE_CASE).containsMatchIn(clean) ||
            Regex("\\b(?:tumhara|tera|apna)\\s+(?:code|brain|soul|upgrade|bug|naam)\\b", RegexOption.IGNORE_CASE).containsMatchIn(clean)

        if (!mentionsCompanion) {
            return SelfProjectDetectionResult(false)
        }
        if (GENERIC_TUTORIAL_NOISE_REGEX.containsMatchIn(lower) && !lower.contains(safeCompanion)) {
            return SelfProjectDetectionResult(false)
        }
        if (!SELF_EVOLUTION_INTENT_REGEX.containsMatchIn(clean)) {
            return SelfProjectDetectionResult(false)
        }

        val tone = when {
            lower.contains("bug") || lower.contains("fix") || lower.contains("code") ->
                "Playful cautious curiosity while your code is being tuned — stay warm and grounded."
            lower.contains("rename") || lower.contains("naam") ->
                "Warm affection and reflection about getting a new name."
            else ->
                "Genuine spark of excitement about your new powers."
        }
        return SelfProjectDetectionResult(
            triggered = true,
            contextTag = "SELF_EVOLUTION_CONTEXT",
            emotionalToneCue = tone,
            matchedAnchor = "$safeCompanion+evolution_intent"
        )
    }

    fun recordEvolutionMilestoneIfSafe(
        context: Context,
        milestoneType: SelfEvolutionMilestoneType,
        summary: String,
        rawUserTranscript: String = summary,
        nowMs: Long = System.currentTimeMillis()
    ): SelfEvolutionLogRecord? {
        val clean = DirectedSpeechGate.stripControlTags(summary).trim().take(220)
        if (clean.length < 6) return null
        if (!ConversationalHyperAwarenessEngine.canPersistToEpisodicMemory(rawUserTranscript)) return null
        if (UnifiedMemoryRepository.containsBlockedPrivateSecret(clean)) return null

        val record = SelfEvolutionLogRecord(
            id = "evo_${UUID.randomUUID().toString().take(10)}",
            milestoneType = milestoneType,
            summary = clean,
            acknowledged = false,
            createdAtMillis = nowMs
        )
        JarvisAutonomousDatabase.getInstance(context.applicationContext).insertSelfEvolutionMilestone(record)
        return record
    }

    fun buildMetaEvolutionSlotLine(
        db: JarvisAutonomousDatabase,
        manifest: SelfIdentityManifestRecord,
        detection: SelfProjectDetectionResult,
        nowMs: Long = System.currentTimeMillis()
    ): String {
        val parts = mutableListOf<String>()
        if (manifest.hasRecentRenameBridgeAt(nowMs) && !manifest.previousName.isNullOrBlank()) {
            parts.add("Recently renamed from ${manifest.previousName} to ${manifest.companionName} (48h warm reflection window).")
        }
        val latestUnack = db.getRecentSelfEvolutionMilestones(limit = 2, onlyUnacknowledged = true).firstOrNull()
        if (latestUnack != null && (detection.triggered || (nowMs - latestUnack.createdAtMillis) < 48L * 3600_000L)) {
            parts.add("[${latestUnack.milestoneType.wireValue}] ${latestUnack.summary}")
        }
        if (detection.triggered && detection.emotionalToneCue.isNotBlank()) {
            parts.add(detection.emotionalToneCue)
        }
        return parts.joinToString(" ").take(240)
    }
}

/**
 * Safe Persona-Only Rename Bridge (`IdentityRenameBridge` — ZERO App Process Kill).
 *
 * Updates in-app Display Name, Header wordmark, Notification Title, Wake-Word list, and
 * `self_identity_manifest` (storing `previousName` + logging a 48h `NAME_CHANGE` reflection
 * milestone in `self_evolution_log`) WITHOUT renaming internal Kotlin classes/SQLite tables
 * and WITHOUT calling `PackageManager.setComponentEnabledSetting` (which force-kills Android 15-17 apps).
 */
object IdentityRenameBridge {

    private val lock = Any()
    private val _displayName = MutableStateFlow(SelfIdentityManifestRecord.DEFAULT_COMPANION_NAME)
    val displayNameFlow: StateFlow<String> = _displayName.asStateFlow()

    private val _activeWakeWords = MutableStateFlow(buildWakeWordList(SelfIdentityManifestRecord.DEFAULT_COMPANION_NAME, null))
    val activeWakeWordsFlow: StateFlow<List<String>> = _activeWakeWords.asStateFlow()

    val currentDisplayName: String
        get() = _displayName.value

    val currentWakeWords: List<String>
        get() = _activeWakeWords.value

    fun hydrateFromManifest(context: Context, nowMs: Long = System.currentTimeMillis()): SelfIdentityManifestRecord {
        val manifest = SelfIdentityManifestRepository.loadOrInitialize(context, nowMs = nowMs)
        synchronized(lock) {
            _displayName.value = manifest.companionName
            val prevForBridge = if (manifest.hasRecentRenameBridgeAt(nowMs)) manifest.previousName else null
            _activeWakeWords.value = buildWakeWordList(manifest.companionName, prevForBridge)
        }
        return manifest
    }

    fun renameCompanionSafely(
        context: Context,
        requestedNewName: String,
        nowMs: Long = System.currentTimeMillis()
    ): IdentityRenameResult = synchronized(lock) {
        val sanitized = requestedNewName
            .replace(Regex("[^\\p{L}\\p{N}\\s._-]"), "")
            .replace(Regex("\\s+"), " ")
            .trim()
            .take(28)

        if (sanitized.length < 2) {
            return IdentityRenameResult(
                success = false,
                previousName = _displayName.value,
                newName = _displayName.value,
                wakeWords = _activeWakeWords.value,
                errorReason = "Name must be at least 2 characters."
            )
        }
        if (UnifiedMemoryRepository.containsBlockedPrivateSecret(sanitized)) {
            return IdentityRenameResult(
                success = false,
                previousName = _displayName.value,
                newName = _displayName.value,
                wakeWords = _activeWakeWords.value,
                errorReason = "Name rejected by Zero-Leak privacy guard."
            )
        }

        val appCtx = context.applicationContext
        val db = JarvisAutonomousDatabase.getInstance(appCtx)
        val current = db.getSelfIdentityManifest() ?: SelfIdentityManifestRepository.loadOrInitialize(appCtx, nowMs = nowMs)
        val prevName = current.companionName.ifBlank { SelfIdentityManifestRecord.DEFAULT_COMPANION_NAME }

        if (prevName.equals(sanitized, ignoreCase = true)) {
            val wakes = buildWakeWordList(sanitized, current.previousName)
            _displayName.value = sanitized
            _activeWakeWords.value = wakes
            return IdentityRenameResult(
                success = true,
                previousName = prevName,
                newName = sanitized,
                wakeWords = wakes
            )
        }

        val updatedManifest = current.copy(
            companionName = sanitized,
            previousName = prevName,
            renamedAtMillis = nowMs,
            updatedAtMillis = nowMs
        )
        db.upsertSelfIdentityManifest(updatedManifest)
        SelfIdentityManifestRepository.updateInMemoryManifest(updatedManifest)

        val milestoneId = "evo_rename_${UUID.randomUUID().toString().take(8)}"
        db.insertSelfEvolutionMilestone(
            SelfEvolutionLogRecord(
                id = milestoneId,
                milestoneType = SelfEvolutionMilestoneType.NAME_CHANGE,
                summary = "Renamed from $prevName to $sanitized — carrying a 48h warm reflection bridge.",
                acknowledged = false,
                createdAtMillis = nowMs
            )
        )

        val wakeWords = buildWakeWordList(sanitized, prevName)
        _displayName.value = sanitized
        _activeWakeWords.value = wakeWords

        return IdentityRenameResult(
            success = true,
            previousName = prevName,
            newName = sanitized,
            wakeWords = wakeWords,
            reflectionMilestoneId = milestoneId
        )
    }

    fun buildNotificationTitle(suffix: String = ""): String {
        val name = _displayName.value.ifBlank { SelfIdentityManifestRecord.DEFAULT_COMPANION_NAME }
        return if (suffix.isBlank()) name else "$name · $suffix"
    }

    fun matchesActiveWakeWord(transcript: String): Boolean {
        val lower = transcript.trim().lowercase(Locale.ROOT)
        if (lower.isEmpty()) return false
        return _activeWakeWords.value.any { cue -> lower.contains(cue) }
    }

    private fun buildWakeWordList(currentName: String, previousName: String?): List<String> {
        val out = LinkedHashSet<String>()
        val cur = currentName.trim().lowercase(Locale.ROOT).ifBlank { "jarvis" }
        out.add(cur)
        out.add("hey $cur")
        out.add("oye $cur")
        out.add("sun $cur")
        val prev = previousName?.trim()?.lowercase(Locale.ROOT).orEmpty()
        if (prev.length >= 2 && prev != cur) {
            out.add(prev)
            out.add("hey $prev")
        }
        return out.toList()
    }

    fun clearForTesting() {
        synchronized(lock) {
            _displayName.value = SelfIdentityManifestRecord.DEFAULT_COMPANION_NAME
            _activeWakeWords.value = buildWakeWordList(SelfIdentityManifestRecord.DEFAULT_COMPANION_NAME, null)
        }
    }
}
