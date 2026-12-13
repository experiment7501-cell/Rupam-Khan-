package com.jarvis.assistant.hyperawareness

import android.content.Context
import com.jarvis.assistant.autoreply.AutonomousCompanionMode
import com.jarvis.assistant.autoreply.AvailabilityStatus
import com.jarvis.assistant.autoreply.CommitmentReminderStatus
import com.jarvis.assistant.autoreply.CommitmentTimingType
import com.jarvis.assistant.autoreply.PendingFollowUp
import com.jarvis.assistant.autoreply.SensorContextSnapshot
import com.jarvis.assistant.autoreply.SensorEnvironmentState
import com.jarvis.assistant.autoreply.UserPersonalizationConfig
import java.util.Locale

enum class Phase4SimulationScenario(
    val id: Int,
    val shortTitle: String,
    val description: String
) {
    INSTANT_SILENT_HOLD(
        1,
        "1 · Instant \"Chup\" Hold",
        "Verifies <100ms zero-talk Silent Hold + TTS flush + EFFECT_TICK + wake resume."
    ),
    AMBIENT_HUMAN_GUARD(
        2,
        "2 · Shop / Family Guard",
        "Verifies ambient human talk drops API calls & blocks Episodic memory writes."
    ),
    SELF_ECHO_AND_FAN_NOISE(
        3,
        "3 · Echo Tail & Fan VAD",
        "Verifies 350ms TTS echo lockout, Levenshtein match, fan drop, & 2.6s thinking pause."
    ),
    GSM_CALL_PREEMPTION(
        4,
        "4 · Call P1 Preemption",
        "Verifies GSM/VoIP call preempts Companion P6 & suspends/recovers voice cleanly."
    ),
    PUBLIC_SPEAKER_GUARD(
        5,
        "5 · Public Speaker Guard",
        "Verifies lockscreen privacy defer & silent-mode Whisper Card downgrade."
    ),
    GAMING_BRIEFING_DEDUP(
        6,
        "6 · Briefing + De-Dup",
        "Verifies Gaming->Available 3-4 bullet digest & 20m Companion suppression."
    )
}

data class Phase4ScenarioResult(
    val scenario: Phase4SimulationScenario,
    val passed: Boolean,
    val summary: String,
    val traceSteps: List<String>
)

/**
 * Isolated, Zero-Side-Effect 6-Scenario Interactive Dry-Run Simulator (Part F · Device Tab).
 *
 * Strictly NEVER writes to user SQLite memories, never sends external messages, never mutates
 * DataStore preferences, and restores in-memory FSM/Arbitrator state cleanly in `finally`.
 */
object Phase4DryRunSimulator {

    fun runAllScenarios(context: Context): List<Phase4ScenarioResult> {
        return Phase4SimulationScenario.entries.map { runScenario(context, it) }
    }

    fun runScenario(context: Context, scenario: Phase4SimulationScenario): Phase4ScenarioResult {
        return when (scenario) {
            Phase4SimulationScenario.INSTANT_SILENT_HOLD -> runScenario1SilentHold()
            Phase4SimulationScenario.AMBIENT_HUMAN_GUARD -> runScenario2AmbientHumanGuard()
            Phase4SimulationScenario.SELF_ECHO_AND_FAN_NOISE -> runScenario3EchoAndFanVad()
            Phase4SimulationScenario.GSM_CALL_PREEMPTION -> runScenario4CallPreemption()
            Phase4SimulationScenario.PUBLIC_SPEAKER_GUARD -> runScenario5PublicSpeakerGuard(context)
            Phase4SimulationScenario.GAMING_BRIEFING_DEDUP -> runScenario6BriefingAndDedup()
        }
    }

    private fun runScenario1SilentHold(): Phase4ScenarioResult {
        val steps = mutableListOf<String>()
        val prevState = ConversationalHyperAwarenessEngine.currentState
        return try {
            ConversationalHyperAwarenessEngine.resetToActiveDialogue("sim_start")
            val t0 = System.nanoTime()
            val d1 = ConversationalHyperAwarenessEngine.onIncomingSpeech("Chup ho ja")
            val elapsedMs = (System.nanoTime() - t0) / 1_000_000.0
            steps.add("Input \"Chup ho ja\" -> state=${d1.stateAfter.badgeLabel}, flushTTS=${d1.shouldFlushTtsAndCancelJobImmediately}, tickHaptic=${d1.shouldEmitSubtleTickHaptic}, forwardLLM=${d1.shouldForwardToLlm} (${String.format(Locale.US, "%.2f", elapsedMs)}ms)")

            val d2 = ConversationalHyperAwarenessEngine.onIncomingSpeech("Aaj mausam kaisa hai")
            steps.add("Follow-up chatter during hold -> state=${d2.stateAfter.badgeLabel}, forwardLLM=${d2.shouldForwardToLlm} (0 API calls)")

            val d3 = ConversationalHyperAwarenessEngine.onIncomingSpeech("Jarvis ab batao")
            steps.add("Wake cue \"Jarvis ab batao\" -> state=${d3.stateAfter.badgeLabel}, forwardLLM=${d3.shouldForwardToLlm}")

            val ok = d1.stateAfter == LiveVoiceAwarenessState.SILENT_HOLD &&
                d1.shouldFlushTtsAndCancelJobImmediately &&
                d1.shouldEmitSubtleTickHaptic &&
                !d1.shouldForwardToLlm &&
                elapsedMs < 100.0 &&
                !d2.shouldForwardToLlm &&
                d3.stateAfter == LiveVoiceAwarenessState.ACTIVE_DIALOGUE &&
                d3.shouldForwardToLlm

            Phase4ScenarioResult(
                scenario = Phase4SimulationScenario.INSTANT_SILENT_HOLD,
                passed = ok,
                summary = if (ok) "Instant <100ms zero-talk hold & wake resume verified." else "Silent Hold transition check failed.",
                traceSteps = steps
            )
        } finally {
            restoreVoiceState(prevState)
        }
    }

    private fun runScenario2AmbientHumanGuard(): Phase4ScenarioResult {
        val steps = mutableListOf<String>()
        val prevState = ConversationalHyperAwarenessEngine.currentState
        return try {
            ConversationalHyperAwarenessEngine.resetToActiveDialogue("sim_start")
            val d1 = ConversationalHyperAwarenessEngine.onIncomingSpeech(
                transcript = "Bhaiya ye kitne ka hai?",
                inputRms = 0.25f,
                savedContactFirstNames = setOf("rahul", "priya")
            )
            val canSaveAmbient = ConversationalHyperAwarenessEngine.canPersistToEpisodicMemory("Bhaiya ye kitne ka hai?")
            val canSaveExplicit = ConversationalHyperAwarenessEngine.canPersistToEpisodicMemory("Jarvis yaad rakhna milk lena hai")
            steps.add("Shop phrase -> state=${d1.stateAfter.badgeLabel}, forwardLLM=${d1.shouldForwardToLlm}")
            steps.add("Episodic memory save check -> ambientAllowed=$canSaveAmbient, explicitRememberAllowed=$canSaveExplicit")

            val stage2Strip = DirectedSpeechGate.parseAndStripLlmResponse("[SILENT_HUMAN_TALK] ignore")
            steps.add("Stage 2 tag strip -> tag=${stage2Strip.tag}, cleaned=\"${stage2Strip.cleanedText}\", shouldSpeak=${stage2Strip.shouldSpeak}")

            val ok = d1.stateAfter == LiveVoiceAwarenessState.AMBIENT_HUMAN_CONVERSATION_GUARD &&
                !d1.shouldForwardToLlm &&
                !canSaveAmbient &&
                canSaveExplicit &&
                !stage2Strip.shouldSpeak &&
                stage2Strip.cleanedText.isBlank()

            Phase4ScenarioResult(
                scenario = Phase4SimulationScenario.AMBIENT_HUMAN_GUARD,
                passed = ok,
                summary = if (ok) "Ambient human talk silenced & zero episodic leak confirmed." else "Ambient Human Guard failed.",
                traceSteps = steps
            )
        } finally {
            restoreVoiceState(prevState)
        }
    }

    private fun runScenario3EchoAndFanVad(): Phase4ScenarioResult {
        val steps = mutableListOf<String>()
        return try {
            val baseNow = 1_760_000_000_000L
            VoiceHardwareResilienceManager.onTtsStarted("Welcome back Sir, everything is ready.")
            VoiceHardwareResilienceManager.onTtsFinished()
            val tailBlocked = VoiceHardwareResilienceManager.evaluateEchoShield(
                candidateTranscript = "everything is ready",
                inputRms = 0.28f,
                isHeadsetRouted = false,
                shieldEnabled = true,
                currentMs = System.currentTimeMillis() + 120L
            )
            steps.add("Post-TTS 120ms echo check -> blocked=${tailBlocked.isSelfEchoBlocked} (${tailBlocked.reason})")

            val simBlocked = VoiceHardwareResilienceManager.evaluateEchoShield(
                candidateTranscript = "Welcome back Sir everything is ready",
                inputRms = 0.45f,
                isHeadsetRouted = true,
                shieldEnabled = true,
                currentMs = System.currentTimeMillis() + 1_200L
            )
            steps.add("Levenshtein/token overlap echo -> blocked=${simBlocked.isSelfEchoBlocked} (score=${String.format(Locale.US, "%.2f", simBlocked.similarityScore)})")

            val fanVad = VoiceHardwareResilienceManager.evaluateLocalVad(speechRms = 0.05f, speechDurationMs = 200L)
            val realVoiceVad = VoiceHardwareResilienceManager.evaluateLocalVad(speechRms = 0.45f, speechDurationMs = 950L)
            steps.add("Local VAD -> fan/click200ms=${fanVad.shouldProcessSpeech}, humanVoice950ms=${realVoiceVad.shouldProcessSpeech}")

            val fillerTimeout = VoiceHardwareResilienceManager.computeEndpointSilenceTimeoutMs("Kal subah mujhe aur")
            val normalTimeout = VoiceHardwareResilienceManager.computeEndpointSilenceTimeoutMs("Set alarm for 7 am")
            steps.add("Thinking-pause endpointing -> filler=${fillerTimeout}ms, normal=${normalTimeout}ms (now=$baseNow)")

            val ok = tailBlocked.isSelfEchoBlocked &&
                simBlocked.isSelfEchoBlocked &&
                !fanVad.shouldProcessSpeech &&
                realVoiceVad.shouldProcessSpeech &&
                fillerTimeout == VoiceHardwareResilienceManager.EXTENDED_THINKING_PAUSE_MS &&
                normalTimeout == VoiceHardwareResilienceManager.BASE_ENDPOINT_SILENCE_MS

            Phase4ScenarioResult(
                scenario = Phase4SimulationScenario.SELF_ECHO_AND_FAN_NOISE,
                passed = ok,
                summary = if (ok) "Echo tail, similarity shield, fan VAD, & 2.6s thinking pause verified." else "Acoustic shield check failed.",
                traceSteps = steps
            )
        } finally {
            VoiceHardwareResilienceManager.onTtsFinished()
        }
    }

    private fun runScenario4CallPreemption(): Phase4ScenarioResult {
        val steps = mutableListOf<String>()
        val prevVoice = ConversationalHyperAwarenessEngine.currentState
        return try {
            ConversationalHyperAwarenessEngine.resetToActiveDialogue("sim_call_start")
            val p6 = JarvisGlobalArbitrator.requestExecutionSync(
                tier = ArbitratorPriorityTier.P6_AUTONOMOUS_COMPANION,
                ownerTag = "sim_companion"
            )
            steps.add("Companion P6 lease -> granted=${p6.granted}")

            val p1 = JarvisGlobalArbitrator.requestExecutionSync(
                tier = ArbitratorPriorityTier.P1_EMERGENCY_OR_CALL,
                ownerTag = "sim_gsm_call",
                detail = "Incoming GSM Call"
            )
            ConversationalHyperAwarenessEngine.suspendForHardwareOrCall("sim_gsm_call")
            steps.add("GSM Call P1 -> granted=${p1.granted}, preempted=${p1.preemptedOwner}, voiceFSM=${ConversationalHyperAwarenessEngine.currentState.badgeLabel}")

            val p5Blocked = JarvisGlobalArbitrator.requestExecutionSync(
                tier = ArbitratorPriorityTier.P5_AUTOREPLY_AND_BRIEFING,
                ownerTag = "sim_briefing"
            )
            val p5SilentBg = JarvisGlobalArbitrator.requestExecutionSync(
                tier = ArbitratorPriorityTier.P5_AUTOREPLY_AND_BRIEFING,
                ownerTag = "sim_remote_input",
                isSilentBackgroundAutoReply = true
            )
            steps.add("During call -> spokenBriefingGranted=${p5Blocked.granted}, silentRemoteInputAllowed=${p5SilentBg.granted}")

            JarvisGlobalArbitrator.release(ArbitratorPriorityTier.P1_EMERGENCY_OR_CALL, "sim_gsm_call")
            ConversationalHyperAwarenessEngine.resumeFromHardwareOrCall("sim_call_ended")
            steps.add("Call ended -> recovered voiceFSM=${ConversationalHyperAwarenessEngine.currentState.badgeLabel}")

            val ok = p6.granted &&
                p1.granted &&
                p1.preemptedOwner == "sim_companion" &&
                !p5Blocked.granted &&
                p5SilentBg.granted &&
                ConversationalHyperAwarenessEngine.currentState == LiveVoiceAwarenessState.ACTIVE_DIALOGUE

            Phase4ScenarioResult(
                scenario = Phase4SimulationScenario.GSM_CALL_PREEMPTION,
                passed = ok,
                summary = if (ok) "P1 Call preemption, silent RemoteInput exemption, & recovery verified." else "Call preemption check failed.",
                traceSteps = steps
            )
        } finally {
            JarvisGlobalArbitrator.release(ArbitratorPriorityTier.P1_EMERGENCY_OR_CALL, "sim_gsm_call")
            JarvisGlobalArbitrator.release(ArbitratorPriorityTier.P6_AUTONOMOUS_COMPANION, "sim_companion")
            restoreVoiceState(prevVoice)
        }
    }

    private fun runScenario5PublicSpeakerGuard(context: Context): Phase4ScenarioResult {
        val steps = mutableListOf<String>()
        val memoryRepo = UnifiedMemoryRepository.getInstance(context.applicationContext)
        val simNow = System.currentTimeMillis()
        val cfg = UserPersonalizationConfig(
            companionMode = AutonomousCompanionMode.ALIVE,
            publicSpeakerGuardEnabled = true,
            hideReplyTextOnLockscreen = true,
            quietHoursEnabled = false
        )

        val lockedNoHeadset = ProactivePresenceEngine.evaluate8Gates(
            config = cfg,
            evalCtx = ProactiveEvaluationContext(
                nowMs = simNow,
                minutesSinceLastUserTalk = 120,
                contextTrigger = CompanionContextTrigger.EXITED_GAMING_OR_MEDIA,
                isScreenOn = true,
                isDeviceLocked = true,
                isPrivateHeadsetConnected = false,
                sensorSnapshot = SensorContextSnapshot(environmentState = SensorEnvironmentState.VISIBLE_OPEN_ENVIRONMENT)
            ),
            memoryRepo = memoryRepo
        )
        steps.add("Locked + HideReply + No Headset -> mode=${lockedNoHeadset.deliveryMode} (${lockedNoHeadset.reason})")

        val silentPublic = ProactivePresenceEngine.evaluate8Gates(
            config = cfg,
            evalCtx = ProactiveEvaluationContext(
                nowMs = simNow,
                minutesSinceLastUserTalk = 120,
                contextTrigger = CompanionContextTrigger.EXITED_GAMING_OR_MEDIA,
                isScreenOn = true,
                isDeviceLocked = false,
                isDeviceSilentOrVibrate = true,
                isPrivateHeadsetConnected = false,
                sensorSnapshot = SensorContextSnapshot(environmentState = SensorEnvironmentState.VISIBLE_OPEN_ENVIRONMENT)
            ),
            memoryRepo = memoryRepo
        )
        steps.add("Silent Ringer + Public Speaker Guard ON -> mode=${silentPublic.deliveryMode} (${silentPublic.reason})")

        val ok = lockedNoHeadset.deliveryMode == CompanionDeliveryMode.DEFER &&
            silentPublic.deliveryMode == CompanionDeliveryMode.WHISPER_CARD_ONLY

        return Phase4ScenarioResult(
            scenario = Phase4SimulationScenario.PUBLIC_SPEAKER_GUARD,
            passed = ok,
            summary = if (ok) "Public Speaker Guard & lockscreen privacy zero-leak verified." else "Public Speaker Guard check failed.",
            traceSteps = steps
        )
    }

    private fun runScenario6BriefingAndDedup(): Phase4ScenarioResult {
        val steps = mutableListOf<String>()
        val simNow = System.currentTimeMillis()
        val prevBriefTs = JarvisGlobalArbitrator.state.value.lastBriefingDeliveredAtMs
        return try {
            val sampleFollowUps = listOf(
                PendingFollowUp(
                    id = "sim_fu_1",
                    senderName = "Rahul",
                    senderKey = "rahul",
                    appPackage = "com.whatsapp",
                    appLabel = "WhatsApp",
                    summary = "Call back about weekend cricket plan",
                    sourceOrigin = "incoming",
                    dueHint = "5:00 PM",
                    timingType = CommitmentTimingType.TIMED,
                    triggerAtMillis = simNow - 900_000L,
                    reminderStatus = CommitmentReminderStatus.OVERDUE,
                    createdAtMs = simNow - 3_600_000L
                )
            )
            val digest = ProactiveBriefingManager.synthesizeDigest(
                userTitle = "Sir",
                triggerLabel = "Back from ${AvailabilityStatus.GAMING.displayLabel}",
                autoSentCount = 3,
                draftPendingCount = 1,
                sendersByApp = mapOf("WhatsApp" to listOf("Rahul", "Priya")),
                unbriefedIds = emptyList(),
                followUps = sampleFollowUps,
                memorySpark = null,
                nowMs = simNow,
                isSimulated = true
            )
            steps.add("Gaming->Available digest -> bullets=${digest?.bullets?.size ?: 0}, script=\"${digest?.spokenScript?.take(64)}...\"")

            JarvisGlobalArbitrator.markProactiveBriefingDelivered(simNow)
            val (compAllowed, compReason) = JarvisGlobalArbitrator.isClearForCompanion(simNow + 5 * 60_000L)
            steps.add("Companion P6 check 5m after briefing -> allowed=$compAllowed ($compReason)")

            val (compLaterAllowed, _) = JarvisGlobalArbitrator.isClearForCompanion(simNow + 25 * 60_000L)
            steps.add("Companion P6 check 25m after briefing -> allowed=$compLaterAllowed")

            val ok = digest != null &&
                digest.bullets.size in 3..4 &&
                !compAllowed &&
                compReason == "recent_proactive_briefing_dedup" &&
                compLaterAllowed

            Phase4ScenarioResult(
                scenario = Phase4SimulationScenario.GAMING_BRIEFING_DEDUP,
                passed = ok,
                summary = if (ok) "3-bullet Briefing Digest & 20m Companion de-dup verified." else "Briefing de-dup check failed.",
                traceSteps = steps
            )
        } finally {
            JarvisGlobalArbitrator.markProactiveBriefingDelivered(prevBriefTs)
        }
    }

    private fun restoreVoiceState(prevState: LiveVoiceAwarenessState) {
        when (prevState) {
            LiveVoiceAwarenessState.ACTIVE_DIALOGUE -> ConversationalHyperAwarenessEngine.resetToActiveDialogue("sim_restore")
            LiveVoiceAwarenessState.SILENT_HOLD -> ConversationalHyperAwarenessEngine.onIncomingSpeech("chup ho ja")
            LiveVoiceAwarenessState.AMBIENT_HUMAN_CONVERSATION_GUARD -> {
                ConversationalHyperAwarenessEngine.resetToActiveDialogue("sim_restore")
                ConversationalHyperAwarenessEngine.onIncomingSpeech("Bhaiya ye kitne ka hai?")
            }
            LiveVoiceAwarenessState.SUSPENDED_HARDWARE_OR_CALL ->
                ConversationalHyperAwarenessEngine.suspendForHardwareOrCall("sim_restore")
        }
    }
}
