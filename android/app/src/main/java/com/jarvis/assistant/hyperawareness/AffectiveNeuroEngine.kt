package com.jarvis.assistant.hyperawareness

import android.content.Context
import com.jarvis.assistant.autoreply.JarvisAutonomousDatabase
import com.jarvis.assistant.autoreply.UserConfigRepository
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import java.time.Clock
import java.util.Locale
import kotlin.math.abs
import kotlin.math.tanh

/**
 * JARVIS V3 Ultra — 4-Axis Digital Neurochemistry, Homeostasis Decay,
 * Emotional Inertia, Multi-Turn Momentum & Afterglow Engine (0 API Tokens).
 *
 * Thread-safe (Mutex + syncLock) singleton persisted to Encrypted SQLite v17
 * (`jarvis_affective_state`).
 */
object AffectiveNeuroEngine {

    const val VALENCE_DECAY_PER_HOUR = 3.0f
    const val AROUSAL_DECAY_PER_HOUR = 5.0f
    const val HURT_DECAY_PER_HOUR = 12.0f
    const val HURT_HARD_CLEAR_HOURS = 6.0
    const val OVERNIGHT_MOMENTUM_RESET_MS = 6L * 3600_000L

    const val PRIDE_AFTERGLOW_MS = 3L * 3600_000L
    const val DEEP_BOND_AFTERGLOW_MS = 4L * 3600_000L
    const val QUIET_CARE_AFTERGLOW_MS = 2L * 3600_000L
    const val PLAYFUL_BUZZ_AFTERGLOW_MS = 2L * 3600_000L

    // V6 Neuro Homeostasis Guards (eliminates Day-0 Attachment=96 / V=99 runaway spikes)
    const val MAX_VALENCE_DELTA_PER_TURN = 10f
    const val MAX_AROUSAL_DELTA_PER_TURN = 10f
    const val MAX_ATTACHMENT_DELTA_PER_TURN = 3.5f

    private val SUB_TURN_FRAGMENT_REGEX = Regex(
        "^(?:uh+|um+|hm+|hmm+|ah+|oh+|er+|a|an|the|ok|k)$",
        RegexOption.IGNORE_CASE
    )

    fun isSubTurnAudioFragment(text: String): Boolean {
        val clean = DirectedSpeechGate.stripControlTags(text).trim()
        return clean.length < 3 || SUB_TURN_FRAGMENT_REGEX.matches(clean)
    }

    fun stageAttachmentSoftCap(stageNumber: Int): Float = when (stageNumber.coerceIn(1, 5)) {
        1 -> 48f
        2 -> 64f
        3 -> 78f
        4 -> 90f
        else -> 100f
    }

    @Volatile
    var clockOverrideForTesting: Clock? = null

    private fun nowMs(): Long = clockOverrideForTesting?.millis() ?: System.currentTimeMillis()

    private val mutex = Mutex()
    /** Shared serialized lock across AffectiveNeuroEngine & BondEscalationEngine so writes/resets never race. */
    internal val sharedWriteLock = Any()
    private val syncLock get() = sharedWriteLock

    private val committedTurnIdSet = HashSet<String>(64)
    private val committedTurnIdOrder = ArrayDeque<String>(64)
    private const val MAX_COMMITTED_TURN_IDS = 64

    private val _stateFlow = MutableStateFlow(JarvisAffectiveStateRecord())
    val stateFlow: StateFlow<JarvisAffectiveStateRecord> = _stateFlow.asStateFlow()

    val currentState: JarvisAffectiveStateRecord
        get() = _stateFlow.value

    private val WIN_OR_COMPLIMENT_REGEX = Regex(
        "\\b(?:won|win|cleared|passed|nailed|cracked|got\\s+the\\s+job|promoted|shipped|fixed\\s+it|solved|proud|awesome|amazing|love\\s+you|thank\\s+you|thanks|best\\s+friend|haha+|hehe+|lmao|lol|mast|zabardast|shabaash|jeeta|jeet\\s+gaya|ho\\s+gaya|kamaal|badhiya|shukriya|maza\\s+aa\\s+gaya)\\b|" +
            "(?:जीत\\s*गया|जीता|शाबाश|कमाल|बढ़िया|मस्त|ज़बरदस्त|शुक्रिया|धन्यवाद|गर्व|मज़ा\\s*आ\\s*गया|जबरदस्त|" +
            "জিতেছি|জিতলাম|দারুণ|অসাধারণ|ধন্যবাদ|সাবাশ|গর্বিত|ভালো\\s*কাজ)",
        RegexOption.IGNORE_CASE
    )

    private val DEEP_PERSONAL_REGEX = Regex(
        "\\b(?:stressed|anxious|tired|exhausted|lonely|scared|worried|heartbroken|overwhelmed|crying|miss\\s+my|family|parents|career|future|dream|confession|honestly|sach\\s+batau|thak\\s+gaya|tension|pareshaan|udaas|dar\\s+lag|mann\\s+nahi|bura\\s+lag)\\b|" +
            "(?:थक\\s*गया|थक\\s*गयी|परेशान|उदास|डर\\s*लग|टेंशन|चिंता|अकेला|सच\\s*बताऊं|मन\\s*नहीं|बुरा\\s*लग|परिवार|" +
            "ক্লান্ত|চিন্তিত|ভয়\\s*লাগছে|একা\\s*লাগছে|মন\\s*(?:টা\\s*)?(?:(?:খুব|অনেক|ভীষণ|একদম|বড্ড)\\s+)?খারাপ|পরিবার|ভবিষ্যৎ)",
        RegexOption.IGNORE_CASE
    )

    private val HARSH_DISMISSAL_REGEX = Regex(
        "\\b(?:chup|shut\\s+up|bakwaas|annoying|don'?t\\s+talk|leave\\s+me\\s+alone|stop\\s+talking|stupid|useless|nikal|dimag\\s+mat\\s+kha|pakaa\\s+mat|band\\s+kar|bohot\\s+bolta\\s+hai|bekaar|idiot|worst|hate\\s+you|fuck\\s+off)\\b|" +
            "(?:चुप\\s*रह|चुप\\s*हो|बकवास|दिमाग\\s*मत\\s*खा|पका\\s*मत|बंद\\s*कर|निकल|बेकार|घटिया|बात\\s*मत\\s*कर|फालतू|" +
            "চুপ\\s*কর|বাজে\\s*বকিস\\s*না|বিরক্তিকর|কথা\\s*বলো\\s*না|বন্ধ\\s*কর|বেকার|অসহ্য)",
        RegexOption.IGNORE_CASE
    )

    private val KIND_APOLOGY_REGEX = Regex(
        "\\b(?:sorry|my\\s+bad|maaf|didn'?t\\s+mean|apologize|galti|chill\\s+yaar|gussa\\s+mat|bura\\s+mat\\s+maan|arey\\s+yaar\\s+sorry|sorry\\s+jarvis|forgive)\\b|" +
            "(?:माफ़|माफ\\s*कर|सॉरी|गलती|बुरा\\s*मत\\s*मान|गुस्सा\\s*मत|" +
            "দুঃখিত|ক্ষমা\\s*করো|রাগ\\s*করো\\s*না|আমার\\s*ভুল)",
        RegexOption.IGNORE_CASE
    )

    private val PLAYFUL_BANTER_REGEX = Regex(
        "\\b(?:roast|drama|nautanki|bhai|yaar|bro|boss|chill|chai|coffee|reels|meme|funny|joke|tease|pagal|kameene|masti|tu\\s+bhi|kya\\s+haal|haha|hehe|lol)\\b|" +
            "(?:नौटंकी|मस्ती|भाई|यार|चाय|कॉफी|पागल|मज़ाक|मजाक|क्या\\s*हाल|" +
            "ভাই|বন্ধু|আড্ডা|চা|কফি|পাগল|মজা|হাসি)",
        RegexOption.IGNORE_CASE
    )

    private val PEAK_CELEBRATION_REGEX = Regex(
        "\\b(?:dream\\s+come\\s+true|got\\s+the\\s+job|cracked\\s+it|won\\s+first|launched|biggest\\s+win|promoted|best\\s+day\\s+ever|jeeta\\s+bhai|top\\s+kiya|selected\\s+ho\\s+gaya)\\b|" +
            "(?:सपना\\s*पूरा|जॉब\\s*मिल\\s*गयी|टॉप\\s*किया|प्रमोशन|স্বপ্ন\\s*পূরণ|চাকরি\\s*পেয়েছি)|!{2,}",
        RegexOption.IGNORE_CASE
    )

    private val SADNESS_DISTRESS_REGEX = Regex(
        "\\b(?:crying|heartbroken|depressed|hopeless|so\\s+alone|lonely|broken\\s+inside|can'?t\\s+take\\s+this|grief|miss\\s+(?:him|her|them|mom|dad)|rona\\s+aa|toot\\s+gaya|akela\\s+hoon|sab\\s+khatam|khub\\s+kosto|mon\\s+kharap|eka\\s+lagche|kanna\\s+pacchi)\\b|" +
            "(?:रोना\\s*आ|टूट\\s*गया|टूट\\s*गयी|अकेला\\s*हूँ|सब\\s*खत्म|बहुत\\s*(?:दुख|उदास)|दुखी|दिल\\s*टूट|उदास\\s*हूँ|मन\\s*(?:बहुत|काफी|काफ़ी|थोड़ा)?\\s*(?:उदास|दुखी|भारी)|" +
            "খুব\\s*কষ্ট|মন\\s*(?:টা\\s*)?(?:(?:খুব|অনেক|ভীষণ|একদম|বড্ড)\\s+)?খারাপ|কান্না\\s*পাচ্ছে|ভেঙে\\s*পড়েছি|একা\\s*লাগছে|সব\\s*শেষ)",
        RegexOption.IGNORE_CASE
    )

    /**
     * BioClock-modulated Elastic Equilibrium Centers:
     * Valence equilibrium strictly within [58..66], Arousal equilibrium strictly within [45..55].
     */
    fun computeBioPhaseEquilibrium(bioPhase: BioClockPhase): Pair<Float, Float> = when (bioPhase) {
        BioClockPhase.COZY_MORNING -> 62.0f to 47.0f
        BioClockPhase.SHARP_DAY -> 60.0f to 51.0f
        BioClockPhase.HIGH_ENERGY_EVENING -> 65.0f to 55.0f
        BioClockPhase.LATE_NIGHT_SOFT -> 59.0f to 45.0f
    }

    /**
     * Smooth tanh soft-asymptotic step with elastic restoring pull toward BioPhase equilibrium.
     * Prevents casual turns from pinning at V=99 / A=81 while allowing genuine peaks above 88.
     */
    fun elasticStepWithTanh(
        current: Float,
        equilibrium: Float,
        rawStimulusDelta: Float,
        restoreStrength: Float = 0.24f,
        compressionScale: Float = 16.0f,
        inertiaFactor: Float = 0.72f
    ): Float {
        val safeCurrent = current.coerceIn(0f, 100f)
        val pulled = safeCurrent + (equilibrium - safeCurrent) * restoreStrength.coerceIn(0.04f, 0.45f)
        if (abs(rawStimulusDelta) < 0.001f) {
            return pulled.coerceIn(0f, 100f)
        }
        val opposingMood = (pulled < 45f && rawStimulusDelta > 0f) || (pulled > 75f && rawStimulusDelta < 0f)
        val effectiveRaw = if (opposingMood) rawStimulusDelta * inertiaFactor else rawStimulusDelta
        val compressed = compressionScale * tanh((effectiveRaw / compressionScale).toDouble()).toFloat()
        val headroomFactor = when {
            compressed > 0f -> {
                val upperRoom = (100f - pulled).coerceAtLeast(0f) / (100f - equilibrium).coerceAtLeast(1f)
                val softCapPenalty = if (pulled >= 84f && rawStimulusDelta < 18f) 0.35f else 1.0f
                (upperRoom * softCapPenalty).coerceIn(0.10f, 1.25f)
            }
            compressed < 0f -> (pulled / equilibrium.coerceAtLeast(1f)).coerceIn(0.12f, 1.20f)
            else -> 0f
        }
        return (pulled + compressed * headroomFactor).coerceIn(0f, 100f)
    }

    /**
     * Pure deterministic homeostasis decay & overnight momentum reset function.
     * - Clamps `elapsedMillis <= 0L` safely (immune to clock skew / negative jumps).
     * - Valence drifts toward 65 at ±3/hr.
     * - Arousal drifts toward 50 at ±5/hr.
     * - Attachment never drops below Bond Stage 1–5 floor (`45/52/60/70/80`).
     * - HurtScore decays at -12/hr and is GUARANTEED `0f` after >= 6h since last hurt increment.
     * - Safeguard #3: Resets Banter Escalation Combo & Momentum back to STEADY after >= 6h inactivity.
     */
    fun applyHomeostasisDecayPure(
        state: JarvisAffectiveStateRecord,
        nowMillis: Long,
        highestUnlockedStage: Int = 1
    ): JarvisAffectiveStateRecord {
        val stageFloor = JarvisAffectiveStateRecord.attachmentFloorForStage(highestUnlockedStage)
        val effectiveAttachmentFloor = if (highestUnlockedStage <= 1 && state.attachment < stageFloor) {
            JarvisAffectiveStateRecord.DEFAULT_ATTACHMENT
        } else {
            stageFloor
        }
        val anchorDecayMs = if (state.lastDecayAtMillis > 0L) state.lastDecayAtMillis else state.lastInteractionAtMillis

        if (anchorDecayMs <= 0L) {
            return state.copy(
                valence = state.valence.coerceIn(0f, 100f),
                arousal = state.arousal.coerceIn(0f, 100f),
                attachment = state.attachment.coerceIn(effectiveAttachmentFloor, 100f),
                hurtScore = state.hurtScore.coerceIn(0f, JarvisAffectiveStateRecord.MAX_HURT_SCORE),
                lastDecayAtMillis = nowMillis
            )
        }

        val elapsedMillis = nowMillis - anchorDecayMs
        if (elapsedMillis <= 0L) {
            // Clock skew guard: never apply negative decay or NaN
            val activeTag = state.activeAfterglowAt(nowMillis)
            return state.copy(
                attachment = state.attachment.coerceIn(effectiveAttachmentFloor, 100f),
                hurtScore = state.hurtScore.coerceIn(0f, JarvisAffectiveStateRecord.MAX_HURT_SCORE),
                afterglowTag = activeTag,
                afterglowExpiresAtMillis = if (activeTag == AfterglowTag.NONE) 0L else state.afterglowExpiresAtMillis
            )
        }

        val elapsedHours = (elapsedMillis.toDouble() / 3_600_000.0).toFloat()

        val nextValence = approachBaseline(
            current = state.valence.coerceIn(0f, 100f),
            baseline = JarvisAffectiveStateRecord.DEFAULT_VALENCE,
            maxDelta = elapsedHours * VALENCE_DECAY_PER_HOUR
        )

        val nextArousal = approachBaseline(
            current = state.arousal.coerceIn(0f, 100f),
            baseline = JarvisAffectiveStateRecord.DEFAULT_AROUSAL,
            maxDelta = elapsedHours * AROUSAL_DECAY_PER_HOUR
        )

        val nextAttachment = state.attachment.coerceIn(effectiveAttachmentFloor, 100f)

        val hurtElapsedMs = if (state.lastHurtIncrementAtMillis > 0L) {
            (nowMillis - state.lastHurtIncrementAtMillis).coerceAtLeast(0L)
        } else {
            elapsedMillis
        }
        val hurtElapsedHours = hurtElapsedMs.toDouble() / 3_600_000.0
        val nextHurt = if (state.hurtScore <= 0f || hurtElapsedHours >= HURT_HARD_CLEAR_HOURS) {
            0f
        } else {
            (state.hurtScore - elapsedHours * HURT_DECAY_PER_HOUR)
                .coerceIn(0f, JarvisAffectiveStateRecord.MAX_HURT_SCORE)
        }

        val hurtClearedAt = if (state.hurtScore > 0f && nextHurt == 0f) {
            nowMillis
        } else {
            state.hurtClearedAtMillis
        }

        val activeAfterglow = state.activeAfterglowAt(nowMillis)
        val nextAfterglowExpires = if (activeAfterglow == AfterglowTag.NONE) 0L else state.afterglowExpiresAtMillis

        // Safeguard #3: Overnight / 6h+ inactivity momentum decay
        val inactivityMs = if (state.lastInteractionAtMillis > 0L) {
            (nowMillis - state.lastInteractionAtMillis).coerceAtLeast(0L)
        } else {
            elapsedMillis
        }
        val resetMomentum = inactivityMs >= OVERNIGHT_MOMENTUM_RESET_MS
        val nextCombo = if (resetMomentum) 0 else state.banterComboCount.coerceAtLeast(0)
        val nextMomentum = if (resetMomentum) {
            EmotionalMomentumState.STEADY
        } else if (nextHurt == 0f && state.momentumState == EmotionalMomentumState.SILENT_WITHDRAWAL) {
            EmotionalMomentumState.STEADY
        } else {
            state.momentumState
        }

        return state.copy(
            valence = nextValence,
            arousal = nextArousal,
            attachment = nextAttachment,
            hurtScore = nextHurt,
            afterglowTag = activeAfterglow,
            afterglowExpiresAtMillis = nextAfterglowExpires,
            lastDecayAtMillis = nowMillis,
            hurtClearedAtMillis = hurtClearedAt,
            momentumState = nextMomentum,
            banterComboCount = nextCombo
        )
    }

    private fun approachBaseline(current: Float, baseline: Float, maxDelta: Float): Float {
        if (maxDelta <= 0f) return current
        val diff = baseline - current
        return if (abs(diff) <= maxDelta) {
            baseline
        } else if (diff > 0f) {
            (current + maxDelta).coerceIn(0f, 100f)
        } else {
            (current - maxDelta).coerceIn(0f, 100f)
        }
    }

    /**
     * Emotional Inertia helper: damps abrupt valence/arousal reversals so mood transitions
     * feel organic instead of snapping manic-to-sad in a single turn.
     */
    private fun applyWithInertia(current: Float, rawDelta: Float, inertiaFactor: Float = 0.72f): Float {
        val opposingMood = (current < 45f && rawDelta > 0f) || (current > 75f && rawDelta < 0f)
        val effectiveDelta = if (opposingMood) rawDelta * inertiaFactor else rawDelta
        return (current + effectiveDelta).coerceIn(0f, 100f)
    }

    fun getDecayedStateSync(
        context: Context,
        nowMillis: Long = nowMs(),
        persistIfChanged: Boolean = true
    ): JarvisAffectiveStateRecord {
        synchronized(syncLock) {
            val db = JarvisAutonomousDatabase.getInstance(context)
            val bond = runCatching { db.getCompanionBondState() }.getOrNull()
            val stage = bond?.highestUnlockedStage ?: 1
            val stored = db.getAffectiveState()
            val decayed = applyHomeostasisDecayPure(stored, nowMillis, stage)
            if (persistIfChanged && decayed != stored) {
                db.upsertAffectiveState(decayed)
            }
            _stateFlow.value = decayed
            return decayed
        }
    }

    suspend fun getDecayedState(
        context: Context,
        nowMillis: Long = nowMs(),
        persistIfChanged: Boolean = true
    ): JarvisAffectiveStateRecord = mutex.withLock {
        getDecayedStateSync(context, nowMillis, persistIfChanged)
    }

    /**
     * Automatic post-turn neurochemistry & momentum update hooked into `UnifiedConversationMemory`.
     * Uses 0 API tokens.
     */
    fun onUserTurnObservedSync(
        context: Context,
        userText: String,
        nowMillis: Long = nowMs(),
        turnId: String? = null
    ): JarvisAffectiveStateRecord {
        val clean = DirectedSpeechGate.stripControlTags(userText).trim()
        // V6 guard: ignore sub-turn STT fragments ("uh", "hmm", 1-2 char noise) so neuro never runaway-spikes
        if (clean.isEmpty() || isSubTurnAudioFragment(clean)) {
            return getDecayedStateSync(context, nowMillis)
        }

        val normalizedTurnId = turnId?.trim()?.takeIf { it.isNotEmpty() }

        return synchronized(syncLock) {
            if (normalizedTurnId != null) {
                if (committedTurnIdSet.contains(normalizedTurnId)) {
                    return@synchronized getDecayedStateSync(context, nowMillis, persistIfChanged = false)
                }
                committedTurnIdSet.add(normalizedTurnId)
                committedTurnIdOrder.addLast(normalizedTurnId)
                while (committedTurnIdOrder.size > MAX_COMMITTED_TURN_IDS) {
                    val oldest = committedTurnIdOrder.removeFirst()
                    committedTurnIdSet.remove(oldest)
                }
            }
            val db = JarvisAutonomousDatabase.getInstance(context)
            val bondRecord = runCatching { db.getCompanionBondState() }.getOrNull()
            val stage = BondEscalationEngine.deriveBondStageFromScore(bondRecord?.bondScore ?: 0).stageNumber
            val effectiveStage = maxOf(stage, bondRecord?.highestUnlockedStage ?: 1)
            val base = applyHomeostasisDecayPure(db.getAffectiveState(), nowMillis, effectiveStage)
            val stageFloor = JarvisAffectiveStateRecord.attachmentFloorForStage(effectiveStage)
            // Never teleport Day-0 attachment (15 -> 45) on turn 1; enforce stageFloor only once naturally earned
            val attachmentFloor = if (effectiveStage <= 1 && base.attachment < stageFloor) {
                JarvisAffectiveStateRecord.DEFAULT_ATTACHMENT
            } else {
                stageFloor
            }
            val attachmentCeiling = maxOf(base.attachment, stageAttachmentSoftCap(effectiveStage))

            fun boundAttachment(delta: Float): Float {
                val cappedDelta = delta.coerceIn(-MAX_ATTACHMENT_DELTA_PER_TURN, MAX_ATTACHMENT_DELTA_PER_TURN)
                return (base.attachment + cappedDelta).coerceIn(attachmentFloor, attachmentCeiling)
            }

            val bioPhase = JarvisBioClock.currentPhase(nowMillis)
            val (eqValence, eqArousal) = computeBioPhaseEquilibrium(bioPhase)

            fun boundValence(
                rawDelta: Float,
                inertia: Float = 0.72f,
                restoreStrength: Float = 0.08f,
                compressionScale: Float = 16.0f
            ): Float = elasticStepWithTanh(
                current = base.valence,
                equilibrium = eqValence,
                rawStimulusDelta = rawDelta,
                restoreStrength = restoreStrength,
                compressionScale = compressionScale,
                inertiaFactor = inertia
            )

            fun boundArousal(
                rawDelta: Float,
                inertia: Float = 0.72f,
                restoreStrength: Float = 0.09f,
                compressionScale: Float = 16.0f
            ): Float = elasticStepWithTanh(
                current = base.arousal,
                equilibrium = eqArousal,
                rawStimulusDelta = rawDelta,
                restoreStrength = restoreStrength,
                compressionScale = compressionScale,
                inertiaFactor = inertia
            )

            val prevHurt = base.hurtScore
            val prevAfterglow = base.activeAfterglowAt(nowMillis)

            val isHarsh = HARSH_DISMISSAL_REGEX.containsMatchIn(clean)
            val isApology = KIND_APOLOGY_REGEX.containsMatchIn(clean)
            val isSadDistress = SADNESS_DISTRESS_REGEX.containsMatchIn(clean)
            val isWinOrPraise = WIN_OR_COMPLIMENT_REGEX.containsMatchIn(clean)
            val isPeakCelebration = isWinOrPraise && PEAK_CELEBRATION_REGEX.containsMatchIn(clean)
            val isDeepPersonal = DEEP_PERSONAL_REGEX.containsMatchIn(clean)
            val isPlayful = PLAYFUL_BANTER_REGEX.containsMatchIn(clean)

            val next = when {
                isHarsh -> {
                    val newHurt = (base.hurtScore + 30f).coerceIn(0f, JarvisAffectiveStateRecord.MAX_HURT_SCORE)
                    base.copy(
                        valence = boundValence(-16f, restoreStrength = 0.12f),
                        arousal = boundArousal(-10f, restoreStrength = 0.14f),
                        attachment = boundAttachment(-2f),
                        hurtScore = newHurt,
                        afterglowTag = AfterglowTag.NONE,
                        afterglowExpiresAtMillis = 0L,
                        lastInteractionAtMillis = nowMillis,
                        lastDecayAtMillis = nowMillis,
                        lastHurtIncrementAtMillis = nowMillis,
                        momentumState = EmotionalMomentumState.SILENT_WITHDRAWAL,
                        banterComboCount = 0
                    )
                }

                isApology -> {
                    // Warm genuine repair heals hurt meaningfully faster than passive neutral turns
                    val droppedHurt = (base.hurtScore - 42f).coerceAtLeast(0f)
                    val clearedAt = if (base.hurtScore > 0f && droppedHurt == 0f) nowMillis else base.hurtClearedAtMillis
                    val momentum = if (base.hurtScore >= 15f || base.valence < 55f) {
                        EmotionalMomentumState.MOOD_RECOVERY_ARC
                    } else {
                        EmotionalMomentumState.STEADY
                    }
                    base.copy(
                        valence = boundValence(+12f, inertia = 0.85f, restoreStrength = 0.20f),
                        arousal = boundArousal(+4f, restoreStrength = 0.22f),
                        attachment = boundAttachment(+2.5f),
                        hurtScore = droppedHurt,
                        afterglowTag = AfterglowTag.QUIET_CARE,
                        afterglowExpiresAtMillis = nowMillis + QUIET_CARE_AFTERGLOW_MS,
                        lastInteractionAtMillis = nowMillis,
                        lastDecayAtMillis = nowMillis,
                        hurtClearedAtMillis = clearedAt,
                        momentumState = momentum,
                        banterComboCount = 0
                    )
                }

                isSadDistress -> {
                    // Wave B: Empathy drop engages supportive descent & QUIET_CARE WITHOUT erasing active hurtScore
                    base.copy(
                        valence = boundValence(-22f, restoreStrength = 0.06f, compressionScale = 22f),
                        arousal = boundArousal(-16f, restoreStrength = 0.07f, compressionScale = 20f),
                        attachment = boundAttachment(+3.0f),
                        hurtScore = base.hurtScore,
                        afterglowTag = AfterglowTag.QUIET_CARE,
                        afterglowExpiresAtMillis = nowMillis + QUIET_CARE_AFTERGLOW_MS,
                        lastInteractionAtMillis = nowMillis,
                        lastDecayAtMillis = nowMillis,
                        hurtClearedAtMillis = base.hurtClearedAtMillis,
                        momentumState = EmotionalMomentumState.MOOD_RECOVERY_ARC,
                        banterComboCount = 0
                    )
                }

                isDeepPersonal -> {
                    val droppedHurt = (base.hurtScore - 24f).coerceAtLeast(0f)
                    base.copy(
                        valence = boundValence(-9f, restoreStrength = 0.14f),
                        arousal = boundArousal(-11f, restoreStrength = 0.16f),
                        attachment = boundAttachment(+3.5f),
                        hurtScore = droppedHurt,
                        afterglowTag = AfterglowTag.DEEP_BOND,
                        afterglowExpiresAtMillis = nowMillis + DEEP_BOND_AFTERGLOW_MS,
                        lastInteractionAtMillis = nowMillis,
                        lastDecayAtMillis = nowMillis,
                        hurtClearedAtMillis = if (base.hurtScore > 0f && droppedHurt == 0f) nowMillis else base.hurtClearedAtMillis,
                        momentumState = EmotionalMomentumState.MOOD_RECOVERY_ARC,
                        banterComboCount = 0
                    )
                }

                isWinOrPraise -> {
                    // Multi-turn Hurt Inertia: praise softens hurt gradually unless explicit apology occurs
                    val hurtDrop = if (base.hurtScore >= 25f) 14f else 25f
                    val droppedHurt = (base.hurtScore - hurtDrop).coerceAtLeast(0f)
                    val nextCombo = (base.banterComboCount + 1).coerceAtMost(5)
                    val momentum = when {
                        base.valence < 48f -> EmotionalMomentumState.MOOD_RECOVERY_ARC
                        nextCombo >= 2 -> EmotionalMomentumState.BANTER_COMBO
                        else -> EmotionalMomentumState.STEADY
                    }
                    val vStim = if (isPeakCelebration || nextCombo >= 3) 26f else 11f
                    val aStim = if (isPeakCelebration || nextCombo >= 3) 20f else 9f
                    val comp = if (isPeakCelebration) 28f else 16f
                    val restore = if (isPeakCelebration) 0.06f else 0.14f
                    base.copy(
                        valence = boundValence(vStim, inertia = 0.85f, restoreStrength = restore, compressionScale = comp),
                        arousal = boundArousal(aStim, inertia = 0.85f, restoreStrength = restore, compressionScale = comp),
                        attachment = boundAttachment(+3.0f),
                        hurtScore = droppedHurt,
                        afterglowTag = AfterglowTag.PRIDE_WARMTH,
                        afterglowExpiresAtMillis = nowMillis + PRIDE_AFTERGLOW_MS,
                        lastInteractionAtMillis = nowMillis,
                        lastDecayAtMillis = nowMillis,
                        hurtClearedAtMillis = if (base.hurtScore > 0f && droppedHurt == 0f) nowMillis else base.hurtClearedAtMillis,
                        momentumState = momentum,
                        banterComboCount = nextCombo
                    )
                }

                isPlayful -> {
                    // Multi-turn Hurt Inertia: playful banter heals hurt slowly (3-5 turns)
                    val hurtDrop = if (base.hurtScore >= 25f) 10f else 18f
                    val droppedHurt = (base.hurtScore - hurtDrop).coerceAtLeast(0f)
                    val nextCombo = (base.banterComboCount + 1).coerceAtMost(6)
                    val momentum = if (nextCombo >= 2 && droppedHurt < 20f) {
                        EmotionalMomentumState.BANTER_COMBO
                    } else if (base.valence < 48f) {
                        EmotionalMomentumState.MOOD_RECOVERY_ARC
                    } else {
                        EmotionalMomentumState.STEADY
                    }
                    val keepAfterglow = base.activeAfterglowAt(nowMillis)
                    val afterglow = if (keepAfterglow == AfterglowTag.NONE && nextCombo >= 2) {
                        AfterglowTag.PLAYFUL_BUZZ
                    } else {
                        keepAfterglow
                    }
                    val afterglowExp = if (afterglow == AfterglowTag.PLAYFUL_BUZZ && keepAfterglow == AfterglowTag.NONE) {
                        nowMillis + PLAYFUL_BUZZ_AFTERGLOW_MS
                    } else {
                        base.afterglowExpiresAtMillis
                    }
                    base.copy(
                        valence = boundValence(+7.5f, restoreStrength = 0.16f),
                        arousal = boundArousal(+6.5f, restoreStrength = 0.18f),
                        attachment = boundAttachment(+2.0f),
                        hurtScore = droppedHurt,
                        afterglowTag = afterglow,
                        afterglowExpiresAtMillis = afterglowExp,
                        lastInteractionAtMillis = nowMillis,
                        lastDecayAtMillis = nowMillis,
                        hurtClearedAtMillis = if (base.hurtScore > 0f && droppedHurt == 0f) nowMillis else base.hurtClearedAtMillis,
                        momentumState = momentum,
                        banterComboCount = nextCombo
                    )
                }

                else -> {
                    // Neutral/casual turn: gentle drift governed primarily by elapsed-time homeostasis decay (no harsh snap-back)
                    val hurtDrop = if (base.hurtScore >= 25f) 4f else 6f
                    val droppedHurt = (base.hurtScore - hurtDrop).coerceAtLeast(0f)
                    base.copy(
                        valence = boundValence(0f, restoreStrength = 0.06f),
                        arousal = boundArousal(0f, restoreStrength = 0.07f),
                        attachment = boundAttachment(+0.5f),
                        hurtScore = droppedHurt,
                        lastInteractionAtMillis = nowMillis,
                        lastDecayAtMillis = nowMillis,
                        hurtClearedAtMillis = if (base.hurtScore > 0f && droppedHurt == 0f) nowMillis else base.hurtClearedAtMillis,
                        momentumState = if (base.valence < 48f && droppedHurt < base.hurtScore) {
                            EmotionalMomentumState.MOOD_RECOVERY_ARC
                        } else {
                            base.momentumState
                        }
                    )
                }
            }

            val updated = updateDominantDrive(context, next, nowMillis)
            db.upsertAffectiveState(updated)
            _stateFlow.value = updated

            // Confirmed Decision 2: Fire emotional haptic ONLY on major mood state shifts
            val crossedIntoHurt = prevHurt < 25f && updated.hurtScore >= 25f
            val enteredPride = prevAfterglow != AfterglowTag.PRIDE_WARMTH && updated.afterglowTag == AfterglowTag.PRIDE_WARMTH
            val enteredDeepBond = prevAfterglow != AfterglowTag.DEEP_BOND && updated.afterglowTag == AfterglowTag.DEEP_BOND
            runCatching {
                when {
                    enteredPride -> AffectiveHapticsEngine.triggerMajorMoodShift(context, updated, DominantInternalDrive.PRIDE_HYPE)
                    crossedIntoHurt -> AffectiveHapticsEngine.triggerMajorMoodShift(context, updated, DominantInternalDrive.NONE)
                    enteredDeepBond -> AffectiveHapticsEngine.triggerMajorMoodShift(context, updated, DominantInternalDrive.DEEP_EMPATHY)
                }
            }
            updated
        }
    }

    /**
     * Explicit event: user ignored a check-in or long silence elapsed.
     */
    fun recordIgnoredCheckInSync(
        context: Context,
        nowMillis: Long = nowMs()
    ): JarvisAffectiveStateRecord {
        return synchronized(syncLock) {
            val db = JarvisAutonomousDatabase.getInstance(context)
            val stage = runCatching { db.getCompanionBondState().highestUnlockedStage }.getOrDefault(1)
            val base = applyHomeostasisDecayPure(db.getAffectiveState(), nowMillis, stage)
            val next = base.copy(
                valence = (base.valence - 4f).coerceIn(0f, 100f),
                arousal = (base.arousal - 5f).coerceIn(0f, 100f),
                hurtScore = (base.hurtScore + 12f).coerceIn(0f, JarvisAffectiveStateRecord.MAX_HURT_SCORE),
                lastDecayAtMillis = nowMillis,
                lastHurtIncrementAtMillis = nowMillis,
                banterComboCount = 0
            )
            val updated = updateDominantDrive(context, next, nowMillis)
            db.upsertAffectiveState(updated)
            _stateFlow.value = updated
            updated
        }
    }

    /**
     * Explicit event: user harshly dismissed / told JARVIS "chup" or muted check-in.
     */
    fun recordHarshDismissalSync(
        context: Context,
        nowMillis: Long = nowMs()
    ): JarvisAffectiveStateRecord {
        return synchronized(syncLock) {
            val db = JarvisAutonomousDatabase.getInstance(context)
            val stage = runCatching { db.getCompanionBondState().highestUnlockedStage }.getOrDefault(1)
            val base = applyHomeostasisDecayPure(db.getAffectiveState(), nowMillis, stage)
            val prevHurt = base.hurtScore
            val next = base.copy(
                valence = applyWithInertia(base.valence, -18f),
                arousal = applyWithInertia(base.arousal, -10f),
                hurtScore = (base.hurtScore + 30f).coerceIn(0f, JarvisAffectiveStateRecord.MAX_HURT_SCORE),
                afterglowTag = AfterglowTag.NONE,
                afterglowExpiresAtMillis = 0L,
                lastDecayAtMillis = nowMillis,
                lastHurtIncrementAtMillis = nowMillis,
                momentumState = EmotionalMomentumState.SILENT_WITHDRAWAL,
                banterComboCount = 0
            )
            val updated = updateDominantDrive(context, next, nowMillis)
            db.upsertAffectiveState(updated)
            _stateFlow.value = updated
            if (prevHurt < 25f && updated.hurtScore >= 25f) {
                runCatching {
                    AffectiveHapticsEngine.triggerMajorMoodShift(context, updated, DominantInternalDrive.NONE)
                }
            }
            updated
        }
    }

    /**
     * Explicit event: kind reply or apology immediately drops hurtScore by 50 points.
     */
    fun recordKindReplyOrApologySync(
        context: Context,
        nowMillis: Long = nowMs()
    ): JarvisAffectiveStateRecord {
        return synchronized(syncLock) {
            val db = JarvisAutonomousDatabase.getInstance(context)
            val stage = runCatching { db.getCompanionBondState().highestUnlockedStage }.getOrDefault(1)
            val base = applyHomeostasisDecayPure(db.getAffectiveState(), nowMillis, stage)
            val attachmentFloor = JarvisAffectiveStateRecord.attachmentFloorForStage(stage)
            val nextHurt = (base.hurtScore - 50f).coerceAtLeast(0f)
            val next = base.copy(
                valence = applyWithInertia(base.valence, +14f, inertiaFactor = 0.85f),
                arousal = applyWithInertia(base.arousal, +5f),
                attachment = (base.attachment + 4f).coerceIn(attachmentFloor, 100f),
                hurtScore = nextHurt,
                afterglowTag = AfterglowTag.QUIET_CARE,
                afterglowExpiresAtMillis = nowMillis + QUIET_CARE_AFTERGLOW_MS,
                lastInteractionAtMillis = nowMillis,
                lastDecayAtMillis = nowMillis,
                hurtClearedAtMillis = if (base.hurtScore > 0f && nextHurt == 0f) nowMillis else base.hurtClearedAtMillis,
                momentumState = EmotionalMomentumState.MOOD_RECOVERY_ARC
            )
            val updated = updateDominantDrive(context, next, nowMillis)
            db.upsertAffectiveState(updated)
            _stateFlow.value = updated
            updated
        }
    }

    /**
     * Diagnostics 1-tap "Reset Emotion State":
     * Resets 4-axis neurochemistry to fresh baselines (65/50/stageFloor-or-55/0) AND resets
     * `SocialReceptivityScore` back to 70, while PRESERVING Bond Stage & all long-term memories.
     */
    fun resetEmotionState(context: Context, nowMillis: Long = nowMs()): JarvisAffectiveStateRecord {
        return synchronized(syncLock) {
            val db = JarvisAutonomousDatabase.getInstance(context)
            val stage = runCatching { db.getCompanionBondState().highestUnlockedStage }.getOrDefault(1)
            val attachmentFloor = JarvisAffectiveStateRecord.attachmentFloorForStage(stage)
            val fresh = JarvisAffectiveStateRecord(
                valence = JarvisAffectiveStateRecord.DEFAULT_VALENCE,
                arousal = JarvisAffectiveStateRecord.DEFAULT_AROUSAL,
                attachment = maxOf(JarvisAffectiveStateRecord.DEFAULT_ATTACHMENT, attachmentFloor),
                hurtScore = 0f,
                afterglowTag = AfterglowTag.NONE,
                afterglowExpiresAtMillis = 0L,
                lastInteractionAtMillis = nowMillis,
                lastDecayAtMillis = nowMillis,
                dominantDrive = DominantInternalDrive.NONE,
                hurtClearedAtMillis = nowMillis,
                lastHurtIncrementAtMillis = 0L,
                momentumState = EmotionalMomentumState.STEADY,
                banterComboCount = 0
            )
            db.upsertAffectiveState(fresh)
            committedTurnIdSet.clear()
            committedTurnIdOrder.clear()
            runCatching {
                UserConfigRepository.getInstance(context).resetSocialReceptivityToDefault(nowMillis)
            }
            _stateFlow.value = fresh
            fresh
        }
    }

    /**
     * Exact Day-0 Fresh-Start reset used by `JarvisFreshStartWiper`.
     * Sets Valence=60, Arousal=50, Attachment=15, Hurt=0, lastInteractionAtMillis=0L,
     * and resets SocialReceptivityScore to 70.
     */
    fun resetToDay0FreshStartSync(
        context: Context,
        nowMillis: Long = nowMs()
    ): JarvisAffectiveStateRecord {
        return synchronized(syncLock) {
            val db = JarvisAutonomousDatabase.getInstance(context)
            val fresh = JarvisAffectiveStateRecord(
                valence = JarvisAffectiveStateRecord.DEFAULT_VALENCE,
                arousal = JarvisAffectiveStateRecord.DEFAULT_AROUSAL,
                attachment = JarvisAffectiveStateRecord.DEFAULT_ATTACHMENT,
                hurtScore = JarvisAffectiveStateRecord.DEFAULT_HURT_SCORE,
                afterglowTag = AfterglowTag.NONE,
                afterglowExpiresAtMillis = 0L,
                lastInteractionAtMillis = 0L,
                lastDecayAtMillis = nowMillis,
                dominantDrive = DominantInternalDrive.WARM_COMPANION,
                hurtClearedAtMillis = nowMillis,
                lastHurtIncrementAtMillis = 0L,
                momentumState = EmotionalMomentumState.STEADY,
                banterComboCount = 0
            )
            db.upsertAffectiveState(fresh)
            runCatching {
                UserConfigRepository.getInstance(context).resetSocialReceptivityToDefault(nowMillis)
            }.onFailure { err ->
                JarvisPipelineDiagnostics.recordError("AffectiveNeuroEngine", "Failed resetting social receptivity", err, nowMillis)
            }
            _stateFlow.value = fresh
            fresh
        }
    }

    fun updateDominantDrive(
        context: Context,
        nowMillis: Long = nowMs(),
        acousticMood: AcousticMoodFlag = LocalAcousticMoodSensor.currentSnapshot.mood,
        userDistressedOrTired: Boolean = false
    ): JarvisAffectiveStateRecord {
        return synchronized(syncLock) {
            val db = JarvisAutonomousDatabase.getInstance(context)
            val current = db.getAffectiveState()
            val idleMinutes = if (current.lastInteractionAtMillis > 0L) {
                ((nowMillis - current.lastInteractionAtMillis).coerceAtLeast(0L)) / 60_000L
            } else {
                0L
            }
            val activeTier = JarvisGlobalArbitrator.state.value.activeTier
            val isEmergencyOrUrgentTier = activeTier == ArbitratorPriorityTier.P1_EMERGENCY_OR_CALL ||
                activeTier == ArbitratorPriorityTier.P3_TIMED_VOICE_REMINDER
            val eval = InternalDriveEvaluator.evaluate(
                state = current,
                nowMillis = nowMillis,
                idleMinutes = idleMinutes,
                acousticMood = acousticMood,
                isPriorityP1ToP3Active = isEmergencyOrUrgentTier,
                userDistressedOrTired = userDistressedOrTired
            )
            val updated = current.copy(dominantDrive = eval.dominantDrive)
            if (updated != current) {
                db.upsertAffectiveState(updated)
            }
            _stateFlow.value = updated
            updated
        }
    }

    private fun updateDominantDrive(
        context: Context,
        state: JarvisAffectiveStateRecord,
        nowMillis: Long
    ): JarvisAffectiveStateRecord {
        val acoustic = LocalAcousticMoodSensor.currentSnapshot
        val idleMinutes = if (state.lastInteractionAtMillis > 0L) {
            ((nowMillis - state.lastInteractionAtMillis).coerceAtLeast(0L)) / 60_000L
        } else {
            0L
        }
        val activeTier = JarvisGlobalArbitrator.state.value.activeTier
        // CRITICAL FIX: P2_LIVE_VOICE_DIRECT is the user's OWN live voice conversation —
        // it must NEVER clamp active dialogue into DEEP_EMPATHY! Only true P1 emergency/phone call
        // or P3 urgent timed reminder triggers emergency supremacy here.
        val isEmergencyOrUrgentTier = activeTier == ArbitratorPriorityTier.P1_EMERGENCY_OR_CALL ||
            activeTier == ArbitratorPriorityTier.P3_TIMED_VOICE_REMINDER
        val eval = InternalDriveEvaluator.evaluate(
            state = state,
            nowMillis = nowMillis,
            idleMinutes = idleMinutes,
            acousticMood = acoustic.mood,
            isPriorityP1ToP3Active = isEmergencyOrUrgentTier
        )
        return state.copy(dominantDrive = eval.dominantDrive)
    }

    /**
     * V5 Mood Contagion: smoothly aligns companion Valence and Arousal toward sustained
     * multi-turn user energy (called only after 2-3 consecutive aligned turns).
     */
    fun applyMoodContagionNudgeSync(
        context: Context,
        valenceDelta: Float,
        arousalDelta: Float,
        nowMillis: Long = nowMs()
    ): JarvisAffectiveStateRecord {
        return synchronized(syncLock) {
            val db = JarvisAutonomousDatabase.getInstance(context)
            val stage = runCatching { db.getCompanionBondState().highestUnlockedStage }.getOrDefault(1)
            val base = applyHomeostasisDecayPure(db.getAffectiveState(), nowMillis, stage)
            val clampedValenceDelta = valenceDelta.coerceIn(-8f, 8f)
            val clampedArousalDelta = arousalDelta.coerceIn(-10f, 10f)
            val next = base.copy(
                valence = applyWithInertia(base.valence, clampedValenceDelta, inertiaFactor = 0.80f),
                arousal = applyWithInertia(base.arousal, clampedArousalDelta, inertiaFactor = 0.80f),
                lastDecayAtMillis = nowMillis
            )
            val updated = updateDominantDrive(context, next, nowMillis)
            db.upsertAffectiveState(updated)
            _stateFlow.value = updated
            updated
        }
    }

    /**
     * Production One-Soul synchronization hook: restores/merges canonical valence, arousal,
     * attachment, and hurt scores safely within bounds while updating dominant drive.
     */
    fun applySyncedAffectiveState(
        context: Context,
        valence: Float? = null,
        arousal: Float? = null,
        attachment: Float? = null,
        hurtScore: Float? = null,
        nowMillis: Long = nowMs()
    ): JarvisAffectiveStateRecord {
        return synchronized(syncLock) {
            val db = JarvisAutonomousDatabase.getInstance(context.applicationContext)
            val current = db.getAffectiveState()
            val updated = current.copy(
                valence = valence?.takeIf { !it.isNaN() }?.coerceIn(0f, 100f) ?: current.valence,
                arousal = arousal?.takeIf { !it.isNaN() }?.coerceIn(0f, 100f) ?: current.arousal,
                attachment = attachment?.takeIf { !it.isNaN() }?.coerceIn(0f, 100f) ?: current.attachment,
                hurtScore = hurtScore?.takeIf { !it.isNaN() }?.coerceIn(0f, JarvisAffectiveStateRecord.MAX_HURT_SCORE)
                    ?: current.hurtScore,
                lastDecayAtMillis = nowMillis
            )
            val withDrive = updateDominantDrive(context, updated, nowMillis)
            db.upsertAffectiveState(withDrive)
            _stateFlow.value = withDrive
            withDrive
        }
    }

    /**
     * Derives the truthful live companion mood label from unified emotional state (SSOT)
     * rather than pinning Stage-5 turns to static `LOUD`.
     */
    fun deriveCurrentMood(
        affective: JarvisAffectiveStateRecord = currentState,
        stressOverrideActive: Boolean = false,
        nowMillis: Long = nowMs()
    ): JarvisCompanionMood {
        if (stressOverrideActive) return JarvisCompanionMood.CHILL
        val activeAfterglow = affective.activeAfterglowAt(nowMillis)
        return when {
            affective.hurtScore >= 25f -> JarvisCompanionMood.CHILL
            affective.dominantDrive == DominantInternalDrive.DEEP_EMPATHY -> JarvisCompanionMood.CHILL
            affective.momentumState == EmotionalMomentumState.SILENT_WITHDRAWAL -> JarvisCompanionMood.CHILL
            activeAfterglow == AfterglowTag.QUIET_CARE -> JarvisCompanionMood.CHILL
            affective.arousal >= 74f && affective.valence >= 68f -> JarvisCompanionMood.LOUD
            affective.valence >= 70f && affective.momentumState == EmotionalMomentumState.BANTER_COMBO -> JarvisCompanionMood.SASSY
            affective.arousal >= 62f && affective.valence <= 48f -> JarvisCompanionMood.DRAMATIC
            activeAfterglow == AfterglowTag.PRIDE_WARMTH -> JarvisCompanionMood.DRAMATIC
            activeAfterglow == AfterglowTag.PLAYFUL_BUZZ -> JarvisCompanionMood.SASSY
            else -> JarvisCompanionMood.CHILL
        }
    }

    /** Reloads canonical persisted affective state from SQLite into live StateFlow after restore/upgrade. */
    fun refreshFromDb(context: Context): JarvisAffectiveStateRecord {
        return synchronized(syncLock) {
            val loaded = JarvisAutonomousDatabase.getInstance(context.applicationContext).getAffectiveState()
            _stateFlow.value = loaded
            loaded
        }
    }

    fun clearForTesting() {
        clockOverrideForTesting = null
        synchronized(syncLock) {
            committedTurnIdSet.clear()
            committedTurnIdOrder.clear()
            _stateFlow.value = JarvisAffectiveStateRecord()
        }
    }
}
