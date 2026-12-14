package com.jarvis.assistant.ui.sheets

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Close
import androidx.compose.material.icons.filled.DeveloperMode
import androidx.compose.material.icons.filled.NotificationsActive
import androidx.compose.material.icons.filled.Schedule
import androidx.compose.material.icons.filled.Security
import androidx.compose.material.icons.filled.Sensors
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.jarvis.assistant.autoreply.AutonomousCompanionMode
import com.jarvis.assistant.autoreply.DeviceSensorContextSampler
import com.jarvis.assistant.autoreply.JarvisAutonomousDatabase
import com.jarvis.assistant.autoreply.MediaReelsHandlingMode
import com.jarvis.assistant.autoreply.UserConfigRepository
import com.jarvis.assistant.autoreply.UserPersonalizationConfig
import com.jarvis.assistant.hyperawareness.AcousticHardwareStatus
import com.jarvis.assistant.hyperawareness.AcousticMoodSnapshot
import com.jarvis.assistant.hyperawareness.ArbitratorState
import com.jarvis.assistant.hyperawareness.BioClockSimulatedPreset
import com.jarvis.assistant.hyperawareness.CompanionBondStateRecord
import com.jarvis.assistant.hyperawareness.JarvisAffectiveStateRecord
import com.jarvis.assistant.hyperawareness.LiveVoiceAwarenessSnapshot
import com.jarvis.assistant.hyperawareness.Phase4ScenarioResult
import com.jarvis.assistant.hyperawareness.Phase4SimulationScenario
import com.jarvis.assistant.hyperawareness.QuietCoWorkingMode
import com.jarvis.assistant.hyperawareness.SocialContextShield
import com.jarvis.assistant.hyperawareness.V45DiagnosticsSummary
import com.jarvis.assistant.hyperawareness.V5DiagnosticsSummary
import com.jarvis.assistant.ui.theme.BricolageFontFamily
import com.jarvis.assistant.ui.theme.ClayButtonContainer
import com.jarvis.assistant.ui.theme.ClaySectionLabel
import com.jarvis.assistant.ui.theme.ClaySegmentedBar
import com.jarvis.assistant.ui.theme.ClaySwitch
import com.jarvis.assistant.ui.theme.ClayTone
import com.jarvis.assistant.ui.theme.JarvisTheme
import com.jarvis.assistant.ui.theme.JetBrainsMonoFontFamily
import com.jarvis.assistant.ui.theme.clayIconTile
import com.jarvis.assistant.ui.theme.clayInset
import com.jarvis.assistant.ui.theme.claySurface
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

/**
 * JARVIS V5 — 5-Tap Hidden Developer Vault (Warm Terracotta / Ivory / Deep Teal Living Clay UI).
 *
 * Unlocked exclusively by 5 rapid taps on the Home JARVIS logo header and auto-relocks on app restart.
 * Consolidates all engineering controls cleanly away from consumer screens:
 * (a) Engine Shields
 * (b) Live Telemetry (V3 Neurochemistry, V4.5 Co-Presence, V5 Living Soul, Arbitrator, Hardware)
 * (c) Test Lab (24h Bio-Clock Time-Phase Simulator, Reset Emotion/Bond, 5s Reminder/Check-In, 6/6 Dry-Run)
 */
@OptIn(ExperimentalLayoutApi::class)
@Composable
fun DeveloperVaultSheet(
    config: UserPersonalizationConfig,
    bondState: CompanionBondStateRecord,
    affectiveState: JarvisAffectiveStateRecord,
    acousticMood: AcousticMoodSnapshot,
    unresolvedImprintCount: Int,
    arbitratorState: ArbitratorState,
    voiceAwareness: LiveVoiceAwarenessSnapshot,
    acousticHardwareStatus: AcousticHardwareStatus,
    v5Summary: V5DiagnosticsSummary,
    simulatedBioClockPreset: BioClockSimulatedPreset,
    phase4SimResults: List<Phase4ScenarioResult>,
    live5sTestCountdownSec: Int,
    onDismiss: () -> Unit,
    onUpdatePhase4Settings: (
        companionMode: AutonomousCompanionMode?,
        publicSpeakerGuardEnabled: Boolean?,
        companionIdleWindowMinutes: Int?,
        liveVoiceHyperAwarenessEnabled: Boolean?,
        thinkingPauseExtensionEnabled: Boolean?,
        antiSelfEchoShieldEnabled: Boolean?
    ) -> Unit = { _, _, _, _, _, _ -> },
    onSelectBioClockPreset: (BioClockSimulatedPreset) -> Unit = {},
    onResetEmotionState: () -> Unit = {},
    onResetCompanionBond: () -> Unit = {},
    onTriggerTest5sReminder: () -> Unit = {},
    onRunPhase4DryRunScenario: (Phase4SimulationScenario) -> Unit = {},
    onRunAllPhase4DryRunScenarios: () -> Unit = {},
    onTriggerLive5sCompanionTest: () -> Unit = {}
) {
    val palette = JarvisTheme.clay
    val context = LocalContext.current
    val coroutineScope = rememberCoroutineScope()

    val sensorCaps = remember(context) {
        runCatching { DeviceSensorContextSampler.inspectHardwareCapabilities(context.applicationContext) }
            .getOrNull()
    }
    var v45Summary by remember { mutableStateOf(V45DiagnosticsSummary()) }
    LaunchedEffect(config.socialReceptivityScore, bondState.bondScore, affectiveState.valence) {
        v45Summary = withContext(Dispatchers.IO) {
            val now = System.currentTimeMillis()
            runCatching {
                val db = JarvisAutonomousDatabase.getInstance(context.applicationContext)
                V45DiagnosticsSummary(
                    approvedSlangCount = runCatching { db.getApprovedSharedSlang(limit = 20).size }.getOrDefault(0),
                    loreCount = runCatching { db.getAllLoreItems().size }.getOrDefault(0),
                    activeStoryArcCount = runCatching { db.getActiveStoryArcs(now).size }.getOrDefault(0),
                    unconsumedDaydreamCount = runCatching { db.getUnconsumedDaydreamSparks(now, limit = 20).size }.getOrDefault(0),
                    activeBetCount = runCatching { if (db.getActiveFriendlyBet() != null) 1 else 0 }.getOrDefault(0),
                    rhythmBucketCount = runCatching { db.getAllRhythmPatterns().size }.getOrDefault(0),
                    mutualGrowthCount = runCatching { db.getAllMutualGrowthEntries().size }.getOrDefault(0),
                    lastPromptEstimatedTokens = com.jarvis.assistant.hyperawareness.UnifiedJarvisSoulProvider.lastComposedContextTokens,
                    wingmanShieldActive = SocialContextShield.isActive(now),
                    quietCoWorkingActive = QuietCoWorkingMode.isActive,
                    visualCoPresenceMode = com.jarvis.assistant.hyperawareness.VisualCoPresenceEngine.currentState.mode,
                    antiFixItActive = com.jarvis.assistant.hyperawareness.EmpathyListeningLock.currentState.antiFixItMode,
                    lateNightCallActive = com.jarvis.assistant.hyperawareness.LateNightCallPacer.isLateNightWindow(now),
                    subtextContradictionActive = com.jarvis.assistant.hyperawareness.SubtextContradictionEngine.lastAssessment.contradictionDetected
                )
            }.getOrDefault(V45DiagnosticsSummary())
        }
    }

    LazyColumn(
        modifier = Modifier
            .fillMaxWidth()
            .navigationBarsPadding()
            .testTag("developer_vault_sheet"),
        contentPadding = PaddingValues(horizontal = 16.dp, vertical = 12.dp),
        verticalArrangement = Arrangement.spacedBy(14.dp)
    ) {
        // Header
        item(key = "dev_vault_header") {
            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.SpaceBetween,
                verticalAlignment = Alignment.CenterVertically
            ) {
                Row(
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(10.dp),
                    modifier = Modifier.weight(1f)
                ) {
                    Box(
                        modifier = Modifier
                            .size(40.dp)
                            .clayIconTile(palette, tone = ClayTone.PRIMARY, cornerRadius = 13.dp),
                        contentAlignment = Alignment.Center
                    ) {
                        Icon(
                            imageVector = Icons.Filled.DeveloperMode,
                            contentDescription = "Developer Vault",
                            tint = Color.White,
                            modifier = Modifier.size(20.dp)
                        )
                    }
                    Column {
                        Text(
                            text = "Developer Vault",
                            style = MaterialTheme.typography.titleLarge.copy(
                                fontFamily = BricolageFontFamily,
                                fontWeight = FontWeight.Bold
                            ),
                            color = palette.ink
                        )
                        Text(
                            text = "Session unlocked · Auto-relocks on app restart",
                            style = MaterialTheme.typography.labelSmall,
                            color = palette.terracottaAccentText
                        )
                    }
                }
                ClayButtonContainer(
                    modifier = Modifier
                        .size(40.dp)
                        .testTag("developer_vault_close_button"),
                    tone = ClayTone.SOFT,
                    cornerRadius = 12.dp,
                    enforceMinTouchTarget = false,
                    onClick = onDismiss
                ) {
                    Icon(
                        imageVector = Icons.Filled.Close,
                        contentDescription = "Close Developer Vault",
                        tint = palette.ink,
                        modifier = Modifier.size(18.dp)
                    )
                }
            }
        }

        // =====================================================================
        // (c) TEST LAB — Top for fast testing + 24h Bio-Clock Time-Phase Simulator
        // =====================================================================
        item(key = "dev_vault_test_lab_label") {
            ClaySectionLabel(text = "TEST LAB · 24H BIO-CLOCK SIMULATOR")
        }

        item(key = "dev_vault_bioclock_simulator_card") {
            Column(
                modifier = Modifier
                    .fillMaxWidth()
                    .claySurface(palette, cornerRadius = 22.dp, elevationDp = 4.dp)
                    .padding(14.dp)
                    .testTag("dev_vault_bioclock_simulator_card"),
                verticalArrangement = Arrangement.spacedBy(10.dp)
            ) {
                Row(
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(8.dp)
                ) {
                    Icon(
                        imageVector = Icons.Filled.Schedule,
                        contentDescription = null,
                        tint = palette.tealAccentText,
                        modifier = Modifier.size(18.dp)
                    )
                    Column(modifier = Modifier.weight(1f)) {
                        Text(
                            text = "24h Bio-Clock Time-Phase Simulator",
                            style = MaterialTheme.typography.titleMedium.copy(fontWeight = FontWeight.SemiBold),
                            color = palette.ink
                        )
                        val simStatus = if (simulatedBioClockPreset == BioClockSimulatedPreset.REAL_CLOCK_AUTO) {
                            "Using live system clock · Test any time-of-day vocal phase safely"
                        } else {
                            val mins = (v5Summary.simulatedBioClockRemainingSec / 60L).coerceAtLeast(0L)
                            val secs = (v5Summary.simulatedBioClockRemainingSec % 60L).coerceAtLeast(0L)
                            "Active: ${simulatedBioClockPreset.chipLabel} · Auto-reverts in ${mins}m ${secs}s"
                        }
                        Text(
                            text = simStatus,
                            style = MaterialTheme.typography.labelSmall,
                            color = if (simulatedBioClockPreset == BioClockSimulatedPreset.REAL_CLOCK_AUTO) {
                                palette.inkMuted
                            } else {
                                palette.terracottaAccentText
                            }
                        )
                    }
                }

                FlowRow(
                    horizontalArrangement = Arrangement.spacedBy(8.dp),
                    verticalArrangement = Arrangement.spacedBy(8.dp)
                ) {
                    BioClockSimulatedPreset.entries.forEach { preset ->
                        val active = simulatedBioClockPreset == preset
                        ClayButtonContainer(
                            modifier = Modifier
                                .height(36.dp)
                                .testTag("dev_vault_bioclock_chip_${preset.wireValue}"),
                            tone = if (active) ClayTone.PRIMARY else ClayTone.SOFT,
                            cornerRadius = 11.dp,
                            enforceMinTouchTarget = false,
                            onClick = { onSelectBioClockPreset(preset) }
                        ) {
                            Text(
                                text = preset.chipLabel,
                                style = MaterialTheme.typography.labelSmall.copy(fontWeight = FontWeight.SemiBold),
                                color = if (active) Color.White else palette.ink,
                                modifier = Modifier.padding(horizontal = 10.dp)
                            )
                        }
                    }
                }

                HorizontalDivider(thickness = 0.6.dp, color = palette.divider)

                Row(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.spacedBy(8.dp)
                ) {
                    ClayButtonContainer(
                        modifier = Modifier
                            .weight(1f)
                            .height(42.dp)
                            .testTag("dev_vault_test_reminder_button"),
                        tone = ClayTone.TEAL,
                        cornerRadius = 12.dp,
                        enforceMinTouchTarget = false,
                        onClick = onTriggerTest5sReminder
                    ) {
                        Row(
                            verticalAlignment = Alignment.CenterVertically,
                            horizontalArrangement = Arrangement.spacedBy(6.dp)
                        ) {
                            Icon(Icons.Filled.NotificationsActive, null, tint = Color.White, modifier = Modifier.size(15.dp))
                            Text(
                                text = "5s Test Reminder",
                                style = MaterialTheme.typography.labelMedium.copy(fontWeight = FontWeight.SemiBold),
                                color = Color.White
                            )
                        }
                    }
                    ClayButtonContainer(
                        modifier = Modifier
                            .weight(1f)
                            .height(42.dp)
                            .testTag("dev_vault_reset_emotion_button"),
                        tone = ClayTone.SOFT,
                        cornerRadius = 12.dp,
                        enforceMinTouchTarget = false,
                        onClick = onResetEmotionState
                    ) {
                        Text(
                            text = "Reset Emotion (70)",
                            style = MaterialTheme.typography.labelMedium.copy(fontWeight = FontWeight.SemiBold),
                            color = palette.ink
                        )
                    }
                }
            }
        }

        item(key = "dev_vault_dry_run_card") {
            Phase4DeviceDryRunSimulatorCard(
                simResults = phase4SimResults,
                live5sCountdownSec = live5sTestCountdownSec,
                onRunAllScenarios = onRunAllPhase4DryRunScenarios,
                onRunScenario = onRunPhase4DryRunScenario,
                onTriggerLive5sCompanionTest = onTriggerLive5sCompanionTest
            )
        }

        // =====================================================================
        // (b) LIVE TELEMETRY
        // =====================================================================
        item(key = "dev_vault_telemetry_label") {
            ClaySectionLabel(text = "LIVE TELEMETRY · V5 LIVING SOUL")
        }

        item(key = "dev_vault_v5_telemetry_card") {
            Column(
                modifier = Modifier
                    .fillMaxWidth()
                    .claySurface(palette, cornerRadius = 22.dp, elevationDp = 3.dp)
                    .padding(14.dp)
                    .testTag("dev_vault_v5_telemetry_card"),
                verticalArrangement = Arrangement.spacedBy(8.dp)
            ) {
                Text(
                    text = "V5 Living Soul & Vocal Director",
                    style = MaterialTheme.typography.titleMedium.copy(fontWeight = FontWeight.SemiBold),
                    color = palette.ink
                )
                Column(
                    modifier = Modifier
                        .fillMaxWidth()
                        .clayInset(palette, cornerRadius = 14.dp)
                        .padding(10.dp),
                    verticalArrangement = Arrangement.spacedBy(4.dp)
                ) {
                    val prevTag = v5Summary.previousName?.let { " (prev: $it)" }.orEmpty()
                    DevTelemetryLine("Identity", "${v5Summary.companionName}$prevTag · v${v5Summary.manifestVersion}")
                    DevTelemetryLine("Creator Lock", v5Summary.creatorDisplayLabel)
                    DevTelemetryLine("Last Vocal Cue", v5Summary.lastVocalExpressionWire)
                    DevTelemetryLine("Slot Budget", "${v5Summary.lastV5SlotTokens} / 1450 tokens")
                    DevTelemetryLine("Ambient Anchor", v5Summary.ambientAnchorLabel)
                    DevTelemetryLine(
                        "Living Vaults",
                        "Evo=${v5Summary.evolutionLogCount} · Opinions=${v5Summary.opinionsCount} · Parked=${v5Summary.activeParkedThreadsCount} · Chapters=${v5Summary.friendshipChaptersCount} · Ring=${v5Summary.recentOpeningsCount}/15"
                    )
                }
            }
        }

        item(key = "dev_vault_bond_card") {
            Phase4DeviceBondStatusCard(
                bondState = bondState,
                socialReceptivityScore = config.socialReceptivityScore,
                onResetBond = onResetCompanionBond
            )
        }

        item(key = "dev_vault_v3_neuro_card") {
            Phase4DeviceV3NeurochemistryCard(
                affectiveState = affectiveState,
                acousticMood = acousticMood,
                bioClockPhase = com.jarvis.assistant.hyperawareness.JarvisBioClock.currentPhase(),
                unresolvedImprintCount = unresolvedImprintCount,
                onResetEmotionState = onResetEmotionState
            )
        }

        item(key = "dev_vault_v45_summary_card") {
            Phase4DeviceV45SentientSummaryCard(summary = v45Summary)
        }

        item(key = "dev_vault_arbitrator_card") {
            Phase4DeviceArbitratorTelemetryCard(
                arbitratorState = arbitratorState,
                voiceAwareness = voiceAwareness,
                hardwareStatus = acousticHardwareStatus
            )
        }

        item(key = "comm_sensor_fusion_device_card") {
            Column(
                modifier = Modifier
                    .fillMaxWidth()
                    .claySurface(palette, cornerRadius = 22.dp, elevationDp = 3.dp)
                    .padding(14.dp)
                    .testTag("comm_sensor_fusion_device_card"),
                verticalArrangement = Arrangement.spacedBy(6.dp)
            ) {
                Row(
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(8.dp)
                ) {
                    Icon(Icons.Filled.Sensors, null, tint = palette.tealAccentText, modifier = Modifier.size(18.dp))
                    Text(
                        text = "Sensor-Fused Context Hardware",
                        style = MaterialTheme.typography.titleSmall.copy(fontWeight = FontWeight.SemiBold),
                        color = palette.ink
                    )
                }
                Text(
                    text = "${sensorCaps?.activeSensorCount ?: 0}/5 on-device sensors ready · Transient burst sampling only (zero continuous polling)",
                    style = MaterialTheme.typography.bodySmall,
                    color = palette.inkMuted
                )
            }
        }

        item(key = "comm_proactive_alarm_device_card") {
            Column(
                modifier = Modifier
                    .fillMaxWidth()
                    .claySurface(palette, cornerRadius = 22.dp, elevationDp = 3.dp)
                    .padding(14.dp)
                    .testTag("comm_proactive_alarm_device_card"),
                verticalArrangement = Arrangement.spacedBy(6.dp)
            ) {
                Row(
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(8.dp)
                ) {
                    Icon(Icons.Filled.Security, null, tint = palette.terracottaAccentText, modifier = Modifier.size(18.dp))
                    Text(
                        text = "Proactive Voice Alarm & Doze Engine",
                        style = MaterialTheme.typography.titleSmall.copy(fontWeight = FontWeight.SemiBold),
                        color = palette.ink
                    )
                }
                Text(
                    text = "Exact alarm scheduling active · Reliable on-time delivery even in deep sleep",
                    style = MaterialTheme.typography.bodySmall,
                    color = palette.inkMuted
                )
            }
        }

        // =====================================================================
        // (a) ENGINE SHIELDS
        // =====================================================================
        item(key = "dev_vault_shields_label") {
            ClaySectionLabel(text = "ENGINE SHIELDS")
        }

        item(key = "dev_vault_live_hyperawareness_card") {
            Phase4RulesHyperAwarenessCard(
                config = config,
                onToggleHyperAwareness = { enabled ->
                    onUpdatePhase4Settings(null, null, null, enabled, null, null)
                },
                onToggleThinkingPause = { enabled ->
                    onUpdatePhase4Settings(null, null, null, null, enabled, null)
                },
                onToggleAntiSelfEcho = { enabled ->
                    onUpdatePhase4Settings(null, null, null, null, null, enabled)
                }
            )
        }

        item(key = "dev_vault_sensor_reels_shield_card") {
            Column(
                modifier = Modifier
                    .fillMaxWidth()
                    .claySurface(palette, cornerRadius = 22.dp, elevationDp = 3.dp)
                    .padding(14.dp),
                verticalArrangement = Arrangement.spacedBy(10.dp)
            ) {
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.SpaceBetween,
                    verticalAlignment = Alignment.CenterVertically
                ) {
                    Column(modifier = Modifier.weight(1f).padding(end = 10.dp)) {
                        Text(
                            text = "Sensor-Fused Context Shield",
                            style = MaterialTheme.typography.titleSmall.copy(fontWeight = FontWeight.SemiBold),
                            color = palette.ink
                        )
                        Text(
                            text = "Pocket, motion & call awareness on incoming messages",
                            style = MaterialTheme.typography.bodySmall,
                            color = palette.inkMuted
                        )
                    }
                    ClaySwitch(
                        checked = config.sensorFusedAwarenessEnabled,
                        modifier = Modifier.testTag("dev_vault_sensor_fused_switch"),
                        onCheckedChange = { enabled ->
                            coroutineScope.launch {
                                UserConfigRepository.getInstance(context.applicationContext)
                                    .updateAutoReplySettings(sensorFusedAwarenessEnabled = enabled)
                            }
                        }
                    )
                }

                HorizontalDivider(thickness = 0.6.dp, color = palette.divider)

                Row(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.SpaceBetween,
                    verticalAlignment = Alignment.CenterVertically
                ) {
                    Column(modifier = Modifier.weight(1f).padding(end = 10.dp)) {
                        Text(
                            text = "Public Speaker Guard",
                            style = MaterialTheme.typography.titleSmall.copy(fontWeight = FontWeight.SemiBold),
                            color = palette.ink
                        )
                        Text(
                            text = "Downgrades speaker check-ins to silent Whisper Card in public",
                            style = MaterialTheme.typography.bodySmall,
                            color = palette.inkMuted
                        )
                    }
                    ClaySwitch(
                        checked = config.publicSpeakerGuardEnabled,
                        modifier = Modifier.testTag("dev_vault_public_speaker_guard_switch"),
                        onCheckedChange = { enabled ->
                            onUpdatePhase4Settings(null, enabled, null, null, null, null)
                        }
                    )
                }

                HorizontalDivider(thickness = 0.6.dp, color = palette.divider)

                Text(
                    text = "Reels & Media Ack Shield",
                    style = MaterialTheme.typography.labelMedium.copy(fontWeight = FontWeight.SemiBold),
                    color = palette.ink
                )
                ClaySegmentedBar(
                    items = MediaReelsHandlingMode.entries,
                    selected = config.mediaReelsHandlingMode,
                    modifier = Modifier.testTag("dev_vault_reels_bar"),
                    onSelect = { mode ->
                        coroutineScope.launch {
                            UserConfigRepository.getInstance(context.applicationContext)
                                .updateAutoReplySettings(mediaReelsHandlingMode = mode)
                        }
                    },
                    activeLabelColor = palette.tealAccentText,
                    labelProvider = { it.displayLabel }
                )

                Text(
                    text = "Anti-Chatbot Cap: max ${config.maxTurnsPerSenderWindow} replies per ${config.turnCapWindowMinutes}m · Quiet Stretch: ${config.companionIdleWindowMinutes}m",
                    style = MaterialTheme.typography.labelSmall,
                    color = palette.inkMuted
                )
            }
        }
    }
}

@Composable
private fun DevTelemetryLine(label: String, value: String) {
    val palette = JarvisTheme.clay
    Row(
        modifier = Modifier.fillMaxWidth(),
        horizontalArrangement = Arrangement.SpaceBetween,
        verticalAlignment = Alignment.Top
    ) {
        Text(
            text = label,
            style = MaterialTheme.typography.labelSmall.copy(fontWeight = FontWeight.SemiBold),
            color = palette.inkMuted,
            modifier = Modifier.padding(end = 10.dp)
        )
        Text(
            text = value,
            style = MaterialTheme.typography.labelSmall.copy(
                fontFamily = JetBrainsMonoFontFamily,
                fontSize = 11.sp
            ),
            color = palette.ink
        )
    }
}
