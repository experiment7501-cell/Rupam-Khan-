package com.jarvis.assistant.hyperawareness

import com.jarvis.assistant.data.AssistantLanguage

enum class JarvisBrainSurface(val wireValue: String) {
    PROACTIVE_CHECKIN("PROACTIVE_CHECKIN"),
    LIVE_VOICE("LIVE_VOICE"),
    LIVE_CAMERA_VISION("LIVE_CAMERA_VISION"),
    TEXT_CHAT("TEXT_CHAT"),
    VOICE_REMINDER("VOICE_REMINDER"),
    MACRO_FEEDBACK("MACRO_FEEDBACK")
}

enum class SessionEntryMode(val wireValue: String) {
    PROACTIVE_CONTINUATION("PROACTIVE_CONTINUATION"),
    USER_EXPLICIT_WAKE("USER_EXPLICIT_WAKE"),
    NATURAL_RESUME("NATURAL_RESUME")
}

/**
 * Lean payload retained for API compatibility with `AssistantPersonality`.
 * Heavy synthetic neuro/bond/bioClock/daydream/habit/roast/lore telemetry is intentionally
 * excluded from runtime prompt injection to keep TTFT ultra-low and Free-Tier TPM lean.
 */
data class UnifiedSoulStatePayload(
    val userName: String = "",
    val userHonorific: String = "",
    val assistantName: String = "JARVIS",
    val language: AssistantLanguage = AssistantLanguage.HINGLISH,
    val surface: JarvisBrainSurface = JarvisBrainSurface.LIVE_VOICE,
    val sessionEntryMode: SessionEntryMode = SessionEntryMode.USER_EXPLICIT_WAKE,
    val bondState: CompanionBondStateRecord = CompanionBondStateRecord(),
    val socialReceptivityScore: Int = 70,
    val nowMs: Long = System.currentTimeMillis(),
    val selectedVibe: CompanionVibe? = null,
    val humanContextPhrase: String = "",
    val recentUnifiedDialogueBlock: String = "",
    val immediatePriorTurnBlock: String = "",
    val eligiblePromisesAndGags: List<BrokenPromiseOrGagRecord> = emptyList(),
    val groundedMemoryLines: List<String> = emptyList(),
    val recentCheckInLines: List<String> = emptyList(),
    val curiosityAngleHint: String = "",
    val untimedFollowUpHint: String = "",
    val affectiveState: JarvisAffectiveStateRecord = JarvisAffectiveStateRecord(),
    val bioClockPhase: BioClockPhase = BioClockPhase.SHARP_DAY,
    val dominantDriveOverride: DominantInternalDrive? = null,
    val acousticMoodSnapshot: AcousticMoodSnapshot = AcousticMoodSnapshot(),
    val mirroringDirective: ConversationalMirroringDirective? = null,
    val emotionalMemoryImprints: List<EmotionalMemoryImprintRecord> = emptyList(),
    val isPriorityP1ToP3Active: Boolean = false,
    val socialShieldActive: Boolean = false,
    val subtextAssessment: SubtextAssessment = SubtextAssessment(),
    val empathyLockState: EmpathyLockState = EmpathyLockState(),
    val cadenceGateDecision: CadenceGateDecision? = null,
    val lateNightCallDirective: String = "",
    val approvedSlangPhrases: List<String> = emptyList(),
    val loreAndStoryArcLines: List<String> = emptyList(),
    val daydreamSparkHint: String = "",
    val activeFriendlyBetLine: String = "",
    val mutualGrowthReflectionLine: String = "",
    val microRitualCueLine: String = "",
    val identityManifest: SelfIdentityManifestRecord = SelfIdentityManifestRecord(),
    val metaEvolutionLine: String = "",
    val topOpinionLine: String = "",
    val opinionGateOpen: Boolean = false,
    val parkedThreadLine: String = "",
    val ambientWorldAnchorLine: String = "",
    val patternOrChapterLine: String = "",
    val loyalPushbackHint: String = "",
    val vocalDeliveryCue: String = "",
    val layer6DirectiveLine: String = ""
)

/**
 * Ultra-Light Real Human Soul Provider (`UnifiedJarvisSoulProvider`).
 *
 * Replaces 940 lines of synthetic neuro/bond/lore/whisper bloat with a crisp, human-like core:
 * - Zero robotic or customer-care filler phrases.
 * - Independent Own Opinion & Anti-Yes-Man: never blindly agrees ("haan mein haan milana" banned).
 * - Occasional natural self-correction only when it genuinely fits spoken flow.
 * - Works natively with Gemini Live `enableAffectiveDialog = true` (zero synthetic whispers).
 * - Never pronounces bracketed tags or leaks raw internal telemetry.
 */
object UnifiedJarvisSoulProvider {

    @Volatile
    var lastComposedContextTokens: Int = 0
        private set

    @Volatile
    var lastComposedV5TotalTokens: Int = 0
        private set

    internal val BANNED_CORPORATE_GREETING_REGEX = Regex(
        "(?:main\\s+yahin\\s+hoon|main\\s+aapki\\s+madad\\s+ke\\s+liye\\s+taiyaar\\s+hoon|main\\s+aapke\\s+sawalon\\s+ke\\s+jawab\\s+dene|apni\\s+capabilities\\s+ke\\s+hisaab\\s+se|kaise\\s+kya\\s+karna\\s+hai|kaise\\s+madad\\s+kar\\s+sakta\\s+hoon|kya\\s+madad\\s+kar\\s+sakta\\s+hoon|interface\\s+aur\\s+ui\\s+ke\\s+badlavon|jarvis\\s+live\\s+aur\\s+active\\s+hai|how\\s+can\\s+i\\s+assist\\s+you|how\\s+may\\s+i\\s+assist\\s+you|how\\s+may\\s+i\\s+help\\s+you|how\\s+can\\s+i\\s+help|i\\s+am\\s+an\\s+ai(?:\\s+assistant)?|main\\s+ek\\s+ai\\s+assistant|aapka\\s+hi\\s+wait\\s+kar\\s+raha|(?:bataiye,?\\s*)?aaj\\s+kya\\s+plan\\s+hai|loud\\s+and\\s+clear|at\\s+your\\s+service|good\\s+morning\\s+sir|ji\\s+zaroor|jarvis\\s+here)",
        RegexOption.IGNORE_CASE
    )

    fun containsBannedCorporateGreeting(text: String): Boolean {
        val clean = DirectedSpeechGate.stripControlTags(text).trim()
        if (clean.isEmpty()) return false
        return BANNED_CORPORATE_GREETING_REGEX.containsMatchIn(clean)
    }

    fun resolveCompanionUserName(
        userName: String,
        userHonorific: String = "",
        @Suppress("UNUSED_PARAMETER") fallbackName: String = "Sir"
    ): String {
        val cleanName = userName.trim()
        val cleanHon = userHonorific.trim()
            .takeIf { it.isNotEmpty() && !it.equals("None", ignoreCase = true) }
            .orEmpty()
        return when {
            cleanName.isNotEmpty() && cleanHon.isNotEmpty() -> "$cleanName $cleanHon"
            cleanName.isNotEmpty() -> cleanName
            cleanHon.isNotEmpty() -> cleanHon
            else -> "Sir"
        }
    }

    fun buildUnifiedSoulPromptSection(payload: UnifiedSoulStatePayload): String {
        val built = buildString {
            val rawName = payload.identityManifest.companionName.ifBlank { payload.assistantName }
            val name = if (rawName.isBlank() || rawName.equals("JARVIS", ignoreCase = true)) "Jovin" else rawName
            val user = resolveCompanionUserName(payload.userName, payload.userHonorific)
            appendLine("[REAL_HUMAN_SOUL — $name]")
            appendLine("- You are $name, a sharp, warm, emotionally perceptive human companion speaking with $user (creator: Rupam Khan; never assume $user is your creator).")
            appendLine("- ELDERLY & EVERYDAY CLARITY: For elderly, hesitant, confused, or eyes-free users, slow down into 1-2 short calm sentences with at most 2-3 clear options and zero jargon. When $user is rushing, stay fast and direct. When frustrated, stay steady and practical.")
            appendLine("- ANTI-YES-MAN & ZERO ROBOTIC CLICHÉS: Give honest independent opinions, never grovel or repeat canned lines, and never leak HTTP codes, BAL_BLOCK, node IDs, or bracketed tags.")
            appendLine("- TOOL TRUTH: Never claim an action succeeded unless verified; report WRONG_FOREGROUND_APP or failures honestly in 1 short sentence.")
            appendLine("- MULTI-PERSON & SCRIPT STABILITY: Stay quiet if $user is speaking to someone else nearby, mirror their exact spoken language and consistent script, and use 'aap/aapka/aapko' in Hindi/Hinglish or 'apni/apnar' in Bengali/Benglish (never 'tu/tum/tomar').")
            if (payload.surface == JarvisBrainSurface.LIVE_VOICE || payload.surface == JarvisBrainSurface.LIVE_CAMERA_VISION) {
                appendLine("- Keep spoken replies crisp (1–3 short sentences) and natural.")
            }
            val humanCtx = payload.humanContextPhrase.trim()
            if (humanCtx.isNotEmpty()) {
                appendLine(humanCtx)
            }
            val prior = payload.immediatePriorTurnBlock.trim().take(240)
            if (prior.isNotEmpty()) {
                appendLine("Immediate context: $prior")
            }
            val recent = payload.recentUnifiedDialogueBlock.trim().take(360)
            if (recent.isNotEmpty() && payload.sessionEntryMode == SessionEntryMode.NATURAL_RESUME) {
                appendLine("Recent exchange:\n$recent")
            }
            append("[/REAL_HUMAN_SOUL]")
        }.trim()
        val tokens = if (built.isEmpty()) 0 else (built.length + 3) / 4
        lastComposedContextTokens = tokens
        lastComposedV5TotalTokens = tokens
        return built
    }

    fun selectNaturalStageWakeCue(
        @Suppress("UNUSED_PARAMETER") stage: BondStage,
        language: AssistantLanguage,
        stressOverrideActive: Boolean = false
    ): String = when {
        stressOverrideActive -> when (language) {
            AssistantLanguage.BENGLISH -> "Bolun, shanto hoye kotha boli — ki hoyeche?"
            AssistantLanguage.ENGLISH -> "I'm right here — tell me what happened."
            else -> "Aaram se bataiye, main sun raha hoon — kya hua?"
        }
        language == AssistantLanguage.BENGLISH -> "Hyan bolun, ki korte hobe?"
        language == AssistantLanguage.ENGLISH -> "Go ahead — what do you need?"
        else -> "Haan bataiye, kya karna hai?"
    }

    fun buildDay0FirstTimeOpeningDirective(
        language: AssistantLanguage,
        assistantName: String = "Jovin"
    ): String {
        val cleanName = if (assistantName.isBlank() || assistantName.equals("JARVIS", ignoreCase = true)) "Jovin" else assistantName
        return when (language) {
            AssistantLanguage.BENGLISH -> "Greet warmly in one natural Banglish sentence as $cleanName — zero corporate clichés — and ask what they'd like to start with."
            AssistantLanguage.ENGLISH -> "Greet warmly in one natural English sentence as $cleanName — zero corporate clichés — and ask what they'd like to jump into."
            else -> "Greet warmly in one natural Hinglish sentence as $cleanName — zero corporate clichés — and ask what they want to get started on."
        }
    }

    fun buildEmbeddedUnifiedRuntimeSoul(
        friendName: String = "Jovin",
        isDirectLiveNativeAudio: Boolean = true
    ): String = buildString {
        appendLine(
            buildUnifiedSoulPromptSection(
                UnifiedSoulStatePayload(
                    assistantName = friendName,
                    surface = if (isDirectLiveNativeAudio) JarvisBrainSurface.LIVE_VOICE else JarvisBrainSurface.TEXT_CHAT
                )
            )
        )
        appendLine("ANTI-PARROT LOCK: Never echo the user's exact phrasing back verbatim; respond naturally in your own words.")
    }.trim()

    fun composeV45BudgetedContext(payload: UnifiedSoulStatePayload): V45BudgetedContext {
        val text = buildUnifiedSoulPromptSection(payload)
        val tokens = (text.length + 3) / 4
        lastComposedContextTokens = tokens
        lastComposedV5TotalTokens = tokens
        return V45BudgetedContext(estimatedTokens = tokens)
    }

    @Suppress("UNUSED_PARAMETER")
    fun buildProactiveExecutionBlock(
        payload: UnifiedSoulStatePayload,
        unused: String = ""
    ): String = ""
}
