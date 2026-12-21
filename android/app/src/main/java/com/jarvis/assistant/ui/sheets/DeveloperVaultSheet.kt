package com.jarvis.assistant.ui.sheets

import androidx.compose.animation.AnimatedVisibility
import androidx.compose.foundation.clickable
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
import androidx.compose.foundation.background
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.BasicTextField
import androidx.compose.material.icons.filled.Close
import androidx.compose.material.icons.filled.DeleteForever
import androidx.compose.material.icons.filled.DeveloperMode
import androidx.compose.material.icons.filled.ExpandLess
import androidx.compose.material.icons.filled.ExpandMore
import androidx.compose.material.icons.filled.NotificationsActive
import androidx.compose.material.icons.filled.Refresh
import androidx.compose.material.icons.filled.Schedule
import androidx.compose.material.icons.filled.Security
import androidx.compose.material.icons.filled.Sensors
import androidx.compose.material.icons.filled.Tune
import androidx.compose.material3.minimumInteractiveComponentSize
import androidx.compose.ui.graphics.SolidColor
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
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
import com.jarvis.assistant.hyperawareness.LastTurnPipelineSnapshot
import com.jarvis.assistant.hyperawareness.LiveVoiceAwarenessSnapshot
import com.jarvis.assistant.hyperawareness.Phase4ScenarioResult
import com.jarvis.assistant.hyperawareness.Phase4SimulationScenario
import com.jarvis.assistant.hyperawareness.PipelineDiagnosticError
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
    lastTurnDiagnostics: LastTurnPipelineSnapshot = LastTurnPipelineSnapshot(),
    diagnosticErrors: List<PipelineDiagnosticError> = emptyList(),
    episodicMemoryCount: Int = 0,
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
    onTriggerLive5sCompanionTest: () -> Unit = {},
    onOpenUnifiedEpisodicMemoryBank: () -> Unit = {},
    onExecuteFreshStartWipe: () -> Unit = {},
    resolvedModelsState: com.jarvis.assistant.voice.ResolvedModelsSnapshot =
        com.jarvis.assistant.voice.ResolvedModelsSnapshot(),
    modelRuntimeState: com.jarvis.assistant.voice.ModelRuntimeState =
        com.jarvis.assistant.voice.ModelRuntimeState(),
    onSaveModelOverrides: (liveModel: String, chatModel: String) -> Unit = { _, _ -> },
    onRefreshResolvedModels: () -> Unit = {},
    pcAutomationLabSnapshot: com.jarvis.assistant.pcautomation.PcAutomationLabSnapshot =
        com.jarvis.assistant.pcautomation.PcAutomationLabSnapshot(
            totalCapabilities = com.jarvis.assistant.pcautomation.PcCapabilityRegistry.allCapabilities.size,
            tierACount = com.jarvis.assistant.pcautomation.PcCapabilityRegistry.countByTier(
                com.jarvis.assistant.pcautomation.PcRiskTier.TIER_A_AUTO
            ),
            tierBCount = com.jarvis.assistant.pcautomation.PcCapabilityRegistry.countByTier(
                com.jarvis.assistant.pcautomation.PcRiskTier.TIER_B_VOICE_CONFIRM
            ),
            tierCCount = com.jarvis.assistant.pcautomation.PcCapabilityRegistry.countByTier(
                com.jarvis.assistant.pcautomation.PcRiskTier.TIER_C_BLOCK
            )
        ),
    onTogglePcKillSwitch: (engage: Boolean) -> Unit = {},
    onClearPcAutomationAudits: () -> Unit = {},
    zeroTouchTunnelSnapshot: com.jarvis.assistant.pcautomation.ZeroTouchTunnelSnapshot =
        com.jarvis.assistant.pcautomation.ZeroTouchTunnelSnapshot(),
    pcDaemonInstallerBaseUrl: String =
        com.jarvis.assistant.data.JarvisSettings.DEFAULT_PC_DAEMON_INSTALLER_BASE_URL,
    onForceSyncPcTunnel: () -> Unit = {},
    onUpdatePcKillSwitchKey: (com.jarvis.assistant.pcautomation.PcKillSwitchTriggerKey) -> Unit = {},
    onSavePcDaemonInstallerBaseUrl: (String) -> Unit = {},
    onResetPcPairing: () -> Unit = {},
    onOpenUnrestrictedBatterySettings: () -> Unit = {}
) {
    val palette = JarvisTheme.clay
    val context = LocalContext.current
    val coroutineScope = rememberCoroutineScope()
    var showFreshStartWipeConfirm by remember { mutableStateOf(false) }
    var installerBaseUrlDraft by remember(pcDaemonInstallerBaseUrl) { mutableStateOf(pcDaemonInstallerBaseUrl) }
    var v75HealthRows by remember { mutableStateOf<List<com.jarvis.assistant.sky.HealthCheckRow>>(emptyList()) }
    var v75HealthRunning by remember { mutableStateOf(false) }

    if (showFreshStartWipeConfirm) {
        AlertDialog(
            onDismissRequest = { showFreshStartWipeConfirm = false },
            title = {
                Text(
                    text = "Complete Fresh-Start Wipe?",
                    style = MaterialTheme.typography.titleMedium.copy(fontWeight = FontWeight.Bold),
                    color = palette.ink
                )
            },
            text = {
                Text(
                    text = "This permanently erases all chats, memories, imprints, bond progress, lore, and caches, resetting JARVIS cleanly to Day 0 (Bond 0 · Stage 1 · Valence 60 · Attachment 15).",
                    style = MaterialTheme.typography.bodySmall,
                    color = palette.inkMuted
                )
            },
            confirmButton = {
                TextButton(
                    modifier = Modifier.testTag("dev_vault_confirm_wipe_button"),
                    onClick = {
                        showFreshStartWipeConfirm = false
                        onExecuteFreshStartWipe()
                    }
                ) {
                    Text("Wipe to Day 0", color = palette.terracottaAccentText, fontWeight = FontWeight.Bold)
                }
            },
            dismissButton = {
                TextButton(onClick = { showFreshStartWipeConfirm = false }) {
                    Text("Cancel", color = palette.inkMuted)
                }
            }
        )
    }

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

                ClayButtonContainer(
                    modifier = Modifier
                        .fillMaxWidth()
                        .height(44.dp)
                        .testTag("dev_vault_fresh_start_wipe_button"),
                    tone = ClayTone.PRIMARY,
                    cornerRadius = 13.dp,
                    enforceMinTouchTarget = false,
                    onClick = { showFreshStartWipeConfirm = true }
                ) {
                    Row(
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.spacedBy(6.dp)
                    ) {
                        Icon(Icons.Filled.DeleteForever, null, tint = Color.White, modifier = Modifier.size(16.dp))
                        Text(
                            text = "Complete Fresh-Start Wipe (Reset Everything to Day 0)",
                            style = MaterialTheme.typography.labelMedium.copy(fontWeight = FontWeight.SemiBold),
                            color = Color.White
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
        // V5.5 PC AUTOMATION AUDIT TRAIL & KILL-SWITCH LAB
        // =====================================================================
        item(key = "dev_vault_pc_automation_lab_card") {
            Column(
                modifier = Modifier
                    .fillMaxWidth()
                    .claySurface(palette, cornerRadius = 22.dp, elevationDp = 4.dp)
                    .padding(14.dp)
                    .testTag("dev_vault_pc_automation_lab_card"),
                verticalArrangement = Arrangement.spacedBy(10.dp)
            ) {
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.SpaceBetween,
                    verticalAlignment = Alignment.CenterVertically
                ) {
                    Row(
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.spacedBy(8.dp),
                        modifier = Modifier.weight(1f)
                    ) {
                        Icon(
                            imageVector = Icons.Filled.Security,
                            contentDescription = null,
                            tint = if (pcAutomationLabSnapshot.killSwitchEngaged) {
                                palette.terracottaAccentText
                            } else {
                                palette.tealAccentText
                            },
                            modifier = Modifier.size(18.dp)
                        )
                        Column {
                            Text(
                                text = "V${com.jarvis.assistant.BuildConfig.VERSION_NAME} Zero-Touch PC Tunnel & Auto-Sync Lab",
                                style = MaterialTheme.typography.titleMedium.copy(fontWeight = FontWeight.SemiBold),
                                color = palette.ink
                            )
                            Text(
                                text = "${pcAutomationLabSnapshot.totalCapabilities} Capabilities · TLS 1.3 SPKI Pinned WSS · Direct Local LAN",
                                style = MaterialTheme.typography.labelSmall,
                                color = palette.inkMuted
                            )
                        }
                    }
                }

                Column(
                    modifier = Modifier
                        .fillMaxWidth()
                        .clayInset(palette, cornerRadius = 14.dp)
                        .padding(10.dp),
                    verticalArrangement = Arrangement.spacedBy(4.dp)
                ) {
                    DevTelemetryLine(
                        "Tunnel State",
                        "${zeroTouchTunnelSnapshot.state.name} · ${zeroTouchTunnelSnapshot.activeDiscoveryLayer.name}"
                    )
                    DevTelemetryLine(
                        "Resolved LAN",
                        if (zeroTouchTunnelSnapshot.resolvedIp.isNotBlank()) {
                            "${zeroTouchTunnelSnapshot.resolvedIp}:${zeroTouchTunnelSnapshot.wssPort} (${if (zeroTouchTunnelSnapshot.rttLatencyMs >= 0) "${zeroTouchTunnelSnapshot.rttLatencyMs}ms" else "--"})"
                        } else {
                            "Unpaired / Standby"
                        }
                    )
                    DevTelemetryLine(
                        "SPKI Cert Pin",
                        zeroTouchTunnelSnapshot.certPinPreview.ifBlank { "Not paired" }
                    )
                    DevTelemetryLine(
                        "BG Guardian",
                        "NetCB=${if (zeroTouchTunnelSnapshot.networkCallbackRegistered) "ON" else "OFF"} · Boot=${if (zeroTouchTunnelSnapshot.bootReceiverArmed) "ON" else "OFF"} · Batt=${if (zeroTouchTunnelSnapshot.batteryUnrestricted) "UNRESTRICTED" else "OPTIMIZED"}"
                    )
                    DevTelemetryLine(
                        "Auto-Sync",
                        "${zeroTouchTunnelSnapshot.syncedSkillsCount} skills · ${zeroTouchTunnelSnapshot.pendingQueueCount} queued"
                    )
                    DevTelemetryLine(
                        "Kill-Switch",
                        if (pcAutomationLabSnapshot.killSwitchEngaged) {
                            "ENGAGED (${zeroTouchTunnelSnapshot.killSwitchTriggerKey.displayLabel})"
                        } else {
                            "ARMED (${zeroTouchTunnelSnapshot.killSwitchTriggerKey.displayLabel} · Corner<=6px · Tug>120px)"
                        }
                    )
                    zeroTouchTunnelSnapshot.lastKillSwitchEvent?.let { ksEv ->
                        DevTelemetryLine(
                            "Last Kill Event",
                            "${ksEv.reason} · ${ksEv.detail.take(44)}"
                        )
                    }
                    DevTelemetryLine(
                        "Registry Tiers",
                        "A=${pcAutomationLabSnapshot.tierACount} · B=${pcAutomationLabSnapshot.tierBCount} · C=${pcAutomationLabSnapshot.tierCCount}"
                    )
                    DevTelemetryLine(
                        "Desktop Lease",
                        pcAutomationLabSnapshot.activeLeaseHolder ?: "Idle (no active owner)"
                    )
                    pcAutomationLabSnapshot.pendingConfirmation?.let { pending ->
                        DevTelemetryLine(
                            "Pending Tier-B",
                            "${pending.capabilityId} (${pending.codeName}) · 45s token active"
                        )
                    }
                }

                // Single-Key PC Kill-Switch Trigger Selector (Esc x2 / Pause x2 / Insert x2 / F12 x2)
                Column(verticalArrangement = Arrangement.spacedBy(6.dp)) {
                    Text(
                        text = "PC Hardware Kill-Switch Key (Double-Tap <= 350ms)",
                        style = MaterialTheme.typography.labelSmall.copy(fontWeight = FontWeight.SemiBold),
                        color = palette.inkSecondary
                    )
                    FlowRow(
                        horizontalArrangement = Arrangement.spacedBy(6.dp),
                        verticalArrangement = Arrangement.spacedBy(6.dp)
                    ) {
                        com.jarvis.assistant.pcautomation.PcKillSwitchTriggerKey.entries.forEach { keyOpt ->
                            val selected = zeroTouchTunnelSnapshot.killSwitchTriggerKey == keyOpt
                            ClayButtonContainer(
                                modifier = Modifier
                                    .height(34.dp)
                                    .testTag("dev_vault_pc_ks_key_${keyOpt.wireValue.lowercase()}"),
                                tone = if (selected) ClayTone.TEAL else ClayTone.SOFT,
                                cornerRadius = 10.dp,
                                enforceMinTouchTarget = false,
                                onClick = { onUpdatePcKillSwitchKey(keyOpt) }
                            ) {
                                Text(
                                    text = keyOpt.displayLabel,
                                    style = MaterialTheme.typography.labelSmall.copy(fontWeight = FontWeight.SemiBold),
                                    color = if (selected) Color.White else palette.ink,
                                    modifier = Modifier.padding(horizontal = 10.dp)
                                )
                            }
                        }
                    }
                }

                Row(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.spacedBy(8.dp)
                ) {
                    ClayButtonContainer(
                        modifier = Modifier
                            .weight(1f)
                            .height(42.dp)
                            .testTag("dev_vault_pc_force_sync_button"),
                        tone = ClayTone.TEAL,
                        cornerRadius = 12.dp,
                        enforceMinTouchTarget = false,
                        onClick = onForceSyncPcTunnel
                    ) {
                        Text(
                            text = "Force Sync Now",
                            style = MaterialTheme.typography.labelMedium.copy(fontWeight = FontWeight.SemiBold),
                            color = Color.White
                        )
                    }
                    ClayButtonContainer(
                        modifier = Modifier
                            .weight(1f)
                            .height(42.dp)
                            .testTag("dev_vault_pc_battery_button"),
                        tone = ClayTone.SOFT,
                        cornerRadius = 12.dp,
                        enforceMinTouchTarget = false,
                        onClick = onOpenUnrestrictedBatterySettings
                    ) {
                        Text(
                            text = "Unrestricted Batt",
                            style = MaterialTheme.typography.labelMedium.copy(fontWeight = FontWeight.SemiBold),
                            color = palette.ink
                        )
                    }
                }

                Row(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.spacedBy(8.dp)
                ) {
                    ClayButtonContainer(
                        modifier = Modifier
                            .weight(1f)
                            .height(44.dp)
                            .testTag("dev_vault_pc_kill_switch_button"),
                        tone = if (pcAutomationLabSnapshot.killSwitchEngaged) ClayTone.TEAL else ClayTone.PRIMARY,
                        cornerRadius = 12.dp,
                        enforceMinTouchTarget = false,
                        onClick = { onTogglePcKillSwitch(!pcAutomationLabSnapshot.killSwitchEngaged) }
                    ) {
                        Text(
                            text = if (pcAutomationLabSnapshot.killSwitchEngaged) {
                                "Release Kill-Switch"
                            } else {
                                "PC Emergency Kill"
                            },
                            style = MaterialTheme.typography.labelMedium.copy(fontWeight = FontWeight.Bold),
                            color = Color.White
                        )
                    }
                    ClayButtonContainer(
                        modifier = Modifier
                            .weight(1f)
                            .height(44.dp)
                            .testTag("dev_vault_pc_clear_audit_button"),
                        tone = ClayTone.SOFT,
                        cornerRadius = 12.dp,
                        enforceMinTouchTarget = false,
                        onClick = onClearPcAutomationAudits
                    ) {
                        Text(
                            text = "Clear PC Audits",
                            style = MaterialTheme.typography.labelMedium.copy(fontWeight = FontWeight.SemiBold),
                            color = palette.ink
                        )
                    }
                }

                // Editable PowerShell 1-Command Installer Base URL + Reset Pairing
                Column(verticalArrangement = Arrangement.spacedBy(6.dp)) {
                    Text(
                        text = "PowerShell Installer Base URL (HTTPS)",
                        style = MaterialTheme.typography.labelSmall.copy(fontWeight = FontWeight.SemiBold),
                        color = palette.inkSecondary
                    )
                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        horizontalArrangement = Arrangement.spacedBy(8.dp),
                        verticalAlignment = Alignment.CenterVertically
                    ) {
                        com.jarvis.assistant.ui.theme.ClayTextField(
                            value = installerBaseUrlDraft,
                            onValueChange = { installerBaseUrlDraft = it },
                            placeholder = com.jarvis.assistant.data.JarvisSettings.DEFAULT_PC_DAEMON_INSTALLER_BASE_URL,
                            monospace = true,
                            inputTestTag = "dev_vault_pc_installer_url_input",
                            modifier = Modifier.weight(1f)
                        )
                        ClayButtonContainer(
                            modifier = Modifier
                                .height(42.dp)
                                .testTag("dev_vault_pc_installer_url_save"),
                            tone = ClayTone.SOFT,
                            cornerRadius = 12.dp,
                            enforceMinTouchTarget = false,
                            onClick = { onSavePcDaemonInstallerBaseUrl(installerBaseUrlDraft) }
                        ) {
                            Text(
                                text = "Save",
                                style = MaterialTheme.typography.labelMedium,
                                color = palette.ink,
                                modifier = Modifier.padding(horizontal = 10.dp)
                            )
                        }
                    }
                    ClayButtonContainer(
                        modifier = Modifier
                            .fillMaxWidth()
                            .height(40.dp)
                            .testTag("dev_vault_pc_reset_pair_button"),
                        tone = ClayTone.SOFT,
                        cornerRadius = 12.dp,
                        enforceMinTouchTarget = false,
                        onClick = onResetPcPairing
                    ) {
                        Text(
                            text = "Regenerate / Reset PC Pairing",
                            style = MaterialTheme.typography.labelMedium.copy(fontWeight = FontWeight.SemiBold),
                            color = palette.terracottaAccentText
                        )
                    }
                }

                if (pcAutomationLabSnapshot.recentAuditLogs.isNotEmpty()) {
                    Column(
                        modifier = Modifier
                            .fillMaxWidth()
                            .clayInset(palette, cornerRadius = 12.dp)
                            .padding(10.dp),
                        verticalArrangement = Arrangement.spacedBy(3.dp)
                    ) {
                        Text(
                            text = "Recent PC Automation Audit Trail",
                            style = MaterialTheme.typography.labelSmall.copy(fontWeight = FontWeight.Bold),
                            color = palette.tealAccentText
                        )
                        pcAutomationLabSnapshot.recentAuditLogs.take(5).forEach { row ->
                            Text(
                                text = "[${row.capabilityId}] ${row.outcomeStatus} · ${row.goalSummary.take(54)}",
                                style = MaterialTheme.typography.labelSmall.copy(
                                    fontFamily = JetBrainsMonoFontFamily,
                                    fontSize = 10.sp
                                ),
                                color = palette.ink
                            )
                        }
                    }
                }
            }
        }

        // =====================================================================
        // (b) LIVE TELEMETRY
        // =====================================================================
        item(key = "dev_vault_telemetry_label") {
            ClaySectionLabel(text = "LIVE TELEMETRY · V${com.jarvis.assistant.BuildConfig.VERSION_NAME} LIVING SOUL")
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
                    text = "V${com.jarvis.assistant.BuildConfig.VERSION_NAME} Living Soul & Vocal Director",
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

        item(key = "dev_vault_model_resolver_card") {
            var liveOverrideInput by remember(resolvedModelsState.manualLiveOverride) {
                mutableStateOf(resolvedModelsState.manualLiveOverride)
            }
            var chatOverrideInput by remember(resolvedModelsState.manualChatOverride) {
                mutableStateOf(resolvedModelsState.manualChatOverride)
            }
            var expandLiveModels by remember { mutableStateOf(false) }
            var expandChatModels by remember { mutableStateOf(false) }
            var expandBgModels by remember { mutableStateOf(false) }

            val liveViews = remember(modelRuntimeState.liveLane, resolvedModelsState) {
                if (modelRuntimeState.liveLane.models.isNotEmpty()) {
                    modelRuntimeState.liveLane.models
                } else {
                    val activeShort = com.jarvis.assistant.voice.GeminiModelResolver
                        .normalizeShortModelId(resolvedModelsState.activeLiveModel)
                    val defaultShort = com.jarvis.assistant.voice.GeminiModelResolver.normalizeShortModelId(
                        resolvedModelsState.liveCandidates.firstOrNull { !it.isManualOverride }?.modelId
                            ?: resolvedModelsState.activeLiveModel
                    )
                    resolvedModelsState.liveCandidates.map { cand ->
                        val short = com.jarvis.assistant.voice.GeminiModelResolver.normalizeShortModelId(cand.modelId)
                        com.jarvis.assistant.voice.DiscoveredModelHealthView(
                            modelId = short,
                            displayName = short,
                            discoveredApiVersions = cand.discoveredApiVersions,
                            supportedMethods = setOf("bidiGenerateContent"),
                            isDefaultModel = short.equals(defaultShort, ignoreCase = true),
                            isActiveModel = short.equals(activeShort, ignoreCase = true),
                            isManualOverride = cand.isManualOverride
                        )
                    }
                }
            }
            val chatViews = remember(modelRuntimeState.chatLane, resolvedModelsState) {
                if (modelRuntimeState.chatLane.models.isNotEmpty()) {
                    modelRuntimeState.chatLane.models
                } else {
                    val activeShort = resolvedModelsState.activeChatModel
                    val defaultShort = resolvedModelsState.chatCandidates.firstOrNull() ?: activeShort
                    resolvedModelsState.chatCandidates.map { short ->
                        com.jarvis.assistant.voice.DiscoveredModelHealthView(
                            modelId = short,
                            displayName = short,
                            discoveredApiVersions = setOf(com.jarvis.assistant.voice.GeminiLiveClient.LIVE_API_VERSION_COMPAT),
                            supportedMethods = setOf("generateContent"),
                            isDefaultModel = short.equals(defaultShort, ignoreCase = true),
                            isActiveModel = short.equals(activeShort, ignoreCase = true),
                            isManualOverride = resolvedModelsState.manualChatOverride.isNotBlank() &&
                                short.equals(resolvedModelsState.manualChatOverride, ignoreCase = true)
                        )
                    }
                }
            }
            val bgViews = remember(modelRuntimeState.backgroundLane, resolvedModelsState) {
                if (modelRuntimeState.backgroundLane.models.isNotEmpty()) {
                    modelRuntimeState.backgroundLane.models
                } else {
                    val activeShort = resolvedModelsState.activeBackgroundModel
                    val defaultShort = resolvedModelsState.backgroundCandidates.firstOrNull() ?: activeShort
                    resolvedModelsState.backgroundCandidates.map { short ->
                        com.jarvis.assistant.voice.DiscoveredModelHealthView(
                            modelId = short,
                            displayName = short,
                            discoveredApiVersions = setOf(com.jarvis.assistant.voice.GeminiLiveClient.LIVE_API_VERSION_COMPAT),
                            supportedMethods = setOf("generateContent"),
                            isDefaultModel = short.equals(defaultShort, ignoreCase = true),
                            isActiveModel = short.equals(activeShort, ignoreCase = true)
                        )
                    }
                }
            }
            val isEffectiveUnconfigured =
                resolvedModelsState.effectiveStatus == com.jarvis.assistant.voice.ModelResolverStatus.UNCONFIGURED &&
                    modelRuntimeState.status == com.jarvis.assistant.voice.ModelResolverStatus.UNCONFIGURED

            Column(
                modifier = Modifier
                    .fillMaxWidth()
                    .claySurface(palette, cornerRadius = 22.dp, elevationDp = 3.dp)
                    .padding(14.dp)
                    .testTag("dev_vault_model_resolver_card"),
                verticalArrangement = Arrangement.spacedBy(10.dp)
            ) {
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.SpaceBetween,
                    verticalAlignment = Alignment.CenterVertically
                ) {
                    Row(
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.spacedBy(8.dp),
                        modifier = Modifier.weight(1f)
                    ) {
                        Icon(
                            imageVector = Icons.Filled.Tune,
                            contentDescription = null,
                            tint = palette.tealAccentText,
                            modifier = Modifier.size(18.dp)
                        )
                        Column {
                            Text(
                                text = "Gemini Model Resolver & Overrides",
                                style = MaterialTheme.typography.titleMedium.copy(fontWeight = FontWeight.SemiBold),
                                color = palette.ink
                            )
                            val liveCount = liveViews.size
                            val chatCount = chatViews.size
                            val bgCount = bgViews.size
                            val resolverSubtitle = when {
                                isEffectiveUnconfigured ->
                                    "Unconfigured (add API key) · 0 Live · 0 Chat"
                                resolvedModelsState.resolvedFromListModels || modelRuntimeState.resolvedFromListModels ->
                                    "ListModels active ($liveCount Live · $chatCount Chat · $bgCount Bg)"
                                else ->
                                    "Local fallback active ($liveCount Live · $chatCount Chat · $bgCount Bg) · refreshes automatically on 404/1008"
                            }
                            Text(
                                text = resolverSubtitle,
                                style = MaterialTheme.typography.labelSmall,
                                color = palette.inkMuted
                            )
                        }
                    }
                    ClayButtonContainer(
                        modifier = Modifier
                            .minimumInteractiveComponentSize()
                            .height(36.dp)
                            .testTag("dev_vault_refresh_models_button"),
                        tone = ClayTone.SOFT,
                        cornerRadius = 10.dp,
                        enforceMinTouchTarget = false,
                        onClick = onRefreshResolvedModels
                    ) {
                        Row(
                            modifier = Modifier.padding(horizontal = 10.dp),
                            verticalAlignment = Alignment.CenterVertically,
                            horizontalArrangement = Arrangement.spacedBy(4.dp)
                        ) {
                            Icon(Icons.Filled.Refresh, null, tint = palette.tealAccentText, modifier = Modifier.size(14.dp))
                            Text(
                                text = "Refresh",
                                style = MaterialTheme.typography.labelSmall.copy(fontWeight = FontWeight.SemiBold),
                                color = palette.ink
                            )
                        }
                    }
                }

                Column(
                    modifier = Modifier
                        .fillMaxWidth()
                        .clayInset(palette, cornerRadius = 14.dp)
                        .padding(10.dp),
                    verticalArrangement = Arrangement.spacedBy(4.dp)
                ) {
                    val activeLiveDisplay = resolvedModelsState.activeLiveModel.ifBlank {
                        modelRuntimeState.liveLane.activeModelId.let {
                            if (it.isBlank()) "" else "models/$it"
                        }
                    }
                    val activeChatDisplay = resolvedModelsState.activeChatModel.ifBlank {
                        modelRuntimeState.chatLane.activeModelId
                    }
                    val activeBgDisplay = resolvedModelsState.activeBackgroundModel.ifBlank {
                        modelRuntimeState.backgroundLane.activeModelId
                    }
                    DevTelemetryLine(
                        "Resolved Live",
                        if (activeLiveDisplay.isBlank()) {
                            "None (unconfigured)"
                        } else {
                            "$activeLiveDisplay (${resolvedModelsState.activeLiveApiVersion})"
                        }
                    )
                    DevTelemetryLine(
                        "Resolved Chat",
                        activeChatDisplay.ifBlank { "None (unconfigured)" }
                    )
                    if (activeBgDisplay.isNotBlank()) {
                        DevTelemetryLine("Resolved Background", activeBgDisplay)
                    }
                    modelRuntimeState.lastFailoverEvent?.let { failover ->
                        DevTelemetryLine(
                            "Last Failover",
                            "${failover.lane.wireValue} HTTP ${failover.reasonCode}: ${failover.fromModel} -> ${failover.toModel}"
                        )
                    }
                }

                ExpandableModelLaneSection(
                    title = "Live Models (${liveViews.size})",
                    toggleTag = "dev_vault_live_models_toggle",
                    listTag = "dev_vault_live_models_list",
                    expanded = expandLiveModels,
                    onToggle = { expandLiveModels = !expandLiveModels },
                    models = liveViews,
                    emptyText = "Connect or add API key to inspect live voice models."
                )

                ExpandableModelLaneSection(
                    title = "Chat Models (${chatViews.size})",
                    toggleTag = "dev_vault_chat_models_toggle",
                    listTag = "dev_vault_chat_models_list",
                    expanded = expandChatModels,
                    onToggle = { expandChatModels = !expandChatModels },
                    models = chatViews,
                    emptyText = "Connect or add API key to inspect chat models."
                )

                ExpandableModelLaneSection(
                    title = "Background Utility (${bgViews.size})",
                    toggleTag = "dev_vault_bg_models_toggle",
                    listTag = "dev_vault_bg_models_list",
                    expanded = expandBgModels,
                    onToggle = { expandBgModels = !expandBgModels },
                    models = bgViews,
                    emptyText = "Connect or add API key to inspect background utility models."
                )

                Column(verticalArrangement = Arrangement.spacedBy(6.dp)) {
                    Text(
                        text = "Manual Live Model Override (optional · auto-falls back on 1008)",
                        style = MaterialTheme.typography.labelSmall,
                        color = palette.inkMuted
                    )
                    Box(
                        modifier = Modifier
                            .fillMaxWidth()
                            .clayInset(palette, cornerRadius = 12.dp)
                            .padding(horizontal = 12.dp, vertical = 10.dp)
                    ) {
                        if (liveOverrideInput.isEmpty()) {
                            Text(
                                text = "Optional custom Live model ID (blank = auto)",
                                style = MaterialTheme.typography.bodySmall.copy(fontFamily = JetBrainsMonoFontFamily),
                                color = palette.inkMuted.copy(alpha = 0.65f)
                            )
                        }
                        BasicTextField(
                            value = liveOverrideInput,
                            onValueChange = { liveOverrideInput = it },
                            singleLine = true,
                            textStyle = MaterialTheme.typography.bodySmall.copy(
                                fontFamily = JetBrainsMonoFontFamily,
                                color = palette.ink
                            ),
                            cursorBrush = SolidColor(palette.emeraldCaret),
                            modifier = Modifier
                                .fillMaxWidth()
                                .testTag("dev_vault_live_model_override_input")
                        )
                    }

                    Text(
                        text = "Manual Chat Model Override (optional · auto-falls back on 404)",
                        style = MaterialTheme.typography.labelSmall,
                        color = palette.inkMuted
                    )
                    Box(
                        modifier = Modifier
                            .fillMaxWidth()
                            .clayInset(palette, cornerRadius = 12.dp)
                            .padding(horizontal = 12.dp, vertical = 10.dp)
                    ) {
                        if (chatOverrideInput.isEmpty()) {
                            Text(
                                text = "Optional custom Chat model ID (blank = auto)",
                                style = MaterialTheme.typography.bodySmall.copy(fontFamily = JetBrainsMonoFontFamily),
                                color = palette.inkMuted.copy(alpha = 0.65f)
                            )
                        }
                        BasicTextField(
                            value = chatOverrideInput,
                            onValueChange = { chatOverrideInput = it },
                            singleLine = true,
                            textStyle = MaterialTheme.typography.bodySmall.copy(
                                fontFamily = JetBrainsMonoFontFamily,
                                color = palette.ink
                            ),
                            cursorBrush = SolidColor(palette.emeraldCaret),
                            modifier = Modifier
                                .fillMaxWidth()
                                .testTag("dev_vault_chat_model_override_input")
                        )
                    }
                }

                Row(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.spacedBy(8.dp)
                ) {
                    ClayButtonContainer(
                        modifier = Modifier
                            .weight(1f)
                            .height(42.dp)
                            .testTag("dev_vault_apply_model_overrides_button"),
                        tone = ClayTone.TEAL,
                        cornerRadius = 12.dp,
                        enforceMinTouchTarget = false,
                        onClick = { onSaveModelOverrides(liveOverrideInput, chatOverrideInput) }
                    ) {
                        Text(
                            text = "Apply Overrides",
                            style = MaterialTheme.typography.labelMedium.copy(fontWeight = FontWeight.SemiBold),
                            color = Color.White
                        )
                    }
                    ClayButtonContainer(
                        modifier = Modifier
                            .weight(1f)
                            .height(42.dp)
                            .testTag("dev_vault_clear_model_overrides_button"),
                        tone = ClayTone.SOFT,
                        cornerRadius = 12.dp,
                        enforceMinTouchTarget = false,
                        onClick = {
                            liveOverrideInput = ""
                            chatOverrideInput = ""
                            onSaveModelOverrides("", "")
                        }
                    ) {
                        Text(
                            text = "Clear Overrides",
                            style = MaterialTheme.typography.labelMedium.copy(fontWeight = FontWeight.SemiBold),
                            color = palette.ink
                        )
                    }
                }
            }
        }

        item(key = "dev_vault_last_turn_diagnostics_card") {
            Column(
                modifier = Modifier
                    .fillMaxWidth()
                    .claySurface(palette, cornerRadius = 22.dp, elevationDp = 3.dp)
                    .padding(14.dp)
                    .testTag("dev_vault_last_turn_diagnostics_card"),
                verticalArrangement = Arrangement.spacedBy(8.dp)
            ) {
                Text(
                    text = "Last-Turn Live Pipeline Diagnostics",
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
                    DevTelemetryLine("Surface / Stage", "${lastTurnDiagnostics.surface} · Bond=${lastTurnDiagnostics.bondScore} (Stage ${lastTurnDiagnostics.bondStageNumber})")
                    DevTelemetryLine(
                        "4-Axis Neuro",
                        "V=${lastTurnDiagnostics.valence.toInt()} A=${lastTurnDiagnostics.arousal.toInt()} Att=${lastTurnDiagnostics.attachment.toInt()} H=${lastTurnDiagnostics.hurtScore.toInt()}"
                    )
                    DevTelemetryLine("Drive / Clock", "${lastTurnDiagnostics.dominantDrive} · ${lastTurnDiagnostics.bioClockPhase}")
                    DevTelemetryLine("Vocal Engine", "${lastTurnDiagnostics.vocalExpressionWire} (${lastTurnDiagnostics.voiceName})")
                    if (lastTurnDiagnostics.vocalCueSummary.isNotBlank()) {
                        DevTelemetryLine("Voice Cue", lastTurnDiagnostics.vocalCueSummary)
                    }
                    if (lastTurnDiagnostics.liveMidCallWhisperPreview.isNotBlank()) {
                        DevTelemetryLine("Live Whisper", lastTurnDiagnostics.liveMidCallWhisperPreview)
                    }
                    DevTelemetryLine(
                        "Live API",
                        "${lastTurnDiagnostics.liveApiVersion} · Affective=${if (lastTurnDiagnostics.liveAffectiveDialogActive) "ON" else "OFF"}"
                    )
                    DevTelemetryLine(
                        "Live Model",
                        resolvedModelsState.activeLiveModel.ifBlank { lastTurnDiagnostics.liveModelId }
                            .ifBlank { "None (unconfigured)" }
                    )
                    DevTelemetryLine(
                        "Chat Model",
                        buildString {
                            append(
                                lastTurnDiagnostics.chatModelId.ifBlank { resolvedModelsState.activeChatModel }
                                    .ifBlank { "None (unconfigured)" }
                            )
                            if (lastTurnDiagnostics.chatHttpStatus > 0) {
                                append(" · HTTP ${lastTurnDiagnostics.chatHttpStatus}")
                            }
                        }
                    )
                    DevTelemetryLine(
                        "Audio / AEC",
                        "${lastTurnDiagnostics.audioOutputRoute} · AEC=${if (lastTurnDiagnostics.hardwareAecAttached) "HW" else "SW"} · Lockout=${lastTurnDiagnostics.postSpeechEchoLockoutMs}ms · Underruns=${lastTurnDiagnostics.underrunCount}"
                    )
                    DevTelemetryLine(
                        "Barge-In",
                        "Count=${lastTurnDiagnostics.bargeInCount} · Flush=${lastTurnDiagnostics.lastBargeInLatencyMs}ms"
                    )
                    DevTelemetryLine(
                        "VAD / End",
                        "Pauses=${lastTurnDiagnostics.vadPauseDetectedCount} · StreamEnd=${lastTurnDiagnostics.audioStreamEndSentCount}"
                    )
                    DevTelemetryLine(
                        "Audio Epoch",
                        "Flush=${lastTurnDiagnostics.turnEpochFlushCount} · StaleDrop=${lastTurnDiagnostics.stalePcmDroppedCount} · SelfBlocked=${lastTurnDiagnostics.selfBargeInBlockedCount} · Duck=${if (lastTurnDiagnostics.speechGatedDuckActive) "ON" else "OFF"}"
                    )
                    DevTelemetryLine(
                        "Whispers",
                        "Delivered=${lastTurnDiagnostics.whisperDeliveredCount} · Rejected=${lastTurnDiagnostics.whisperRejectedCount}"
                    )
                    DevTelemetryLine(
                        "Live Parity",
                        "Lang=${lastTurnDiagnostics.liveLanguageSwitchCount} · Neuro=${lastTurnDiagnostics.liveNeuroTurnUpdates} · L7=${lastTurnDiagnostics.layer7OnlineExtractionCalls} · Mem=${lastTurnDiagnostics.liveMemoryLearnedCount} · Vault=${lastTurnDiagnostics.liveVaultSyncCount}"
                    )
                    val wave6TickDisplay = formatWave6TickLabel(lastTurnDiagnostics.wave6SchedulerLastTickMs)
                    DevTelemetryLine(
                        "Wave 6",
                        "$wave6TickDisplay · ShieldBlocks=${lastTurnDiagnostics.wave6ShieldBlockCount}"
                    )
                    DevTelemetryLine(
                        "YouTube Engine",
                        "Play=${lastTurnDiagnostics.ytAndroidPlays} · A11y=${lastTurnDiagnostics.ytAndroidA11yFallbacks} · AdSkip=${lastTurnDiagnostics.ytAndroidAdSkips}/${lastTurnDiagnostics.ytAndroidAutoAdSkips} · SkipVid=${lastTurnDiagnostics.ytAndroidVideoSkipsNextPrev} · Guard=${lastTurnDiagnostics.ytAndroidCountdownGuards} · Seek=${lastTurnDiagnostics.ytAndroidMediaSessionSeeks}/${lastTurnDiagnostics.ytAndroidWebControlSeeks}/${lastTurnDiagnostics.ytAndroidGestureSeeks} · State=${lastTurnDiagnostics.ytAndroidStateExtractions}"
                    )
                    var ytAutoAdSkipEnabled by remember(context) {
                        mutableStateOf(com.jarvis.assistant.youtube.YouTubeSmartPreferences.isAutoAdSkipEnabled(context))
                    }
                    Row(
                        modifier = Modifier
                            .fillMaxWidth()
                            .padding(top = 4.dp)
                            .testTag("dev_vault_yt_auto_ad_skip_row"),
                        horizontalArrangement = Arrangement.SpaceBetween,
                        verticalAlignment = Alignment.CenterVertically
                    ) {
                        Column(modifier = Modifier.weight(1f)) {
                            Text(
                                text = "YouTube Auto-Ad-Skip",
                                style = MaterialTheme.typography.labelMedium.copy(fontWeight = FontWeight.SemiBold),
                                color = palette.ink
                            )
                            Text(
                                text = if (ytAutoAdSkipEnabled) "ON · Instant live A11y skip (YouTube/Chrome/Brave)" else "OFF · Manual skip only",
                                style = MaterialTheme.typography.labelSmall,
                                color = palette.inkMuted
                            )
                        }
                        ClaySwitch(
                            checked = ytAutoAdSkipEnabled,
                            onCheckedChange = { enabled ->
                                ytAutoAdSkipEnabled = enabled
                                com.jarvis.assistant.youtube.YouTubeSmartPreferences.setAutoAdSkipEnabled(context, enabled)
                            },
                            modifier = Modifier.testTag("dev_vault_yt_auto_ad_skip_switch")
                        )
                    }
                    var hwCallAecEnabled by remember(context) {
                        mutableStateOf(com.jarvis.assistant.voice.NativeAudioEngine.isHardwareCallAecModeEnabled(context))
                    }
                    Row(
                        modifier = Modifier
                            .fillMaxWidth()
                            .padding(top = 4.dp)
                            .testTag("dev_vault_hw_call_aec_row"),
                        horizontalArrangement = Arrangement.SpaceBetween,
                        verticalAlignment = Alignment.CenterVertically
                    ) {
                        Column(modifier = Modifier.weight(1f)) {
                            Text(
                                text = "Hardware Call-AEC Mode (Lab)",
                                style = MaterialTheme.typography.labelMedium.copy(fontWeight = FontWeight.SemiBold),
                                color = palette.ink
                            )
                            Text(
                                text = if (hwCallAecEnabled) "ON · MODE_IN_COMMUNICATION (may lower volume)" else "OFF · Default loud stereo MODE_NORMAL + USAGE_MEDIA",
                                style = MaterialTheme.typography.labelSmall,
                                color = palette.inkMuted
                            )
                        }
                        ClaySwitch(
                            checked = hwCallAecEnabled,
                            onCheckedChange = { enabled ->
                                hwCallAecEnabled = enabled
                                com.jarvis.assistant.voice.NativeAudioEngine.setHardwareCallAecModeEnabled(context, enabled)
                            },
                            modifier = Modifier.testTag("dev_vault_hw_call_aec_switch")
                        )
                    }
                    DevTelemetryLine(
                        "Wave 4.5 Voice",
                        "CtrlStrip=${lastTurnDiagnostics.liveControlTokensStripped} · PoisonHeal=${lastTurnDiagnostics.livePoisonedSessionRecoveries} · Noise=${lastTurnDiagnostics.liveForeignNoiseFiltered} · FocusGrace=${lastTurnDiagnostics.audioFocusBackgroundGraceFallbacks} · TrackRebuild=${lastTurnDiagnostics.audioTrackAutoRebuilds} · SilentHeal=${lastTurnDiagnostics.liveSilentTurnRecoveries}"
                    )
                    DevTelemetryLine(
                        "Wave 4.5 Agent",
                        "Scroll=${lastTurnDiagnostics.androidGestureScrolls} · Gestures=${lastTurnDiagnostics.androidUniversalGestures} · VisionSoM=${lastTurnDiagnostics.androidVisionSomFallbacks} · Verify=${lastTurnDiagnostics.androidPostActionVerifications} · Retries=${lastTurnDiagnostics.androidZeroLieRetries} · Find=${lastTurnDiagnostics.androidScrollAndFindRuns} · Goals=${lastTurnDiagnostics.androidAutonomousGoalsRun} · TierC=${lastTurnDiagnostics.androidTierCConfirmBlocks}"
                    )
                    DevTelemetryLine(
                        "Wave 5 Sync",
                        "Inbound=${lastTurnDiagnostics.oneSoulInboundPcMerges} · AutoPush=${lastTurnDiagnostics.oneSoulConnectAutoPushes} · EchoSkip=${lastTurnDiagnostics.oneSoulEchoLoopsPrevented} · Outbox=${lastTurnDiagnostics.oneSoulOutboxFlushes} · PcRoute=${lastTurnDiagnostics.ritualArbitratorPcRoutes} · PhoneFallback=${lastTurnDiagnostics.ritualArbitratorPhoneFallbacks} · Friction=${lastTurnDiagnostics.ritualPcFrictionSkips} · Patterns=${lastTurnDiagnostics.pcPatternProposalsQueued}"
                    )
                    DevTelemetryLine(
                        "Wave 5 Handoff",
                        "Rx=${lastTurnDiagnostics.handoffTeleportsReceived} · Tx=${lastTurnDiagnostics.handoffTeleportsSent} · Sha256=${lastTurnDiagnostics.handoffFilesSha256Verified} · WatchAnnounce=${lastTurnDiagnostics.taskWatcherAnnouncements} · WatchShield=${lastTurnDiagnostics.taskWatcherShieldBlocks} · MicOpen=${lastTurnDiagnostics.proactiveAutoMicOpens} · MicExt=${lastTurnDiagnostics.proactiveAutoMicSpeechExtensions} · XDevCancel=${lastTurnDiagnostics.approvalCrossDeviceCancels}"
                    )
                    val wave6DiagStrip = com.jarvis.assistant.sky.SkyDiagnosticsSnapshot(
                        uiaReady = true,
                        dpiMode = "V2",
                        voiceOwner = lastTurnDiagnostics.voiceEndpointOwner,
                        keySyncStatus = lastTurnDiagnostics.apiKeySyncStatus,
                        lastFlushMs = lastTurnDiagnostics.lastBargeInLocalFlushMs,
                        lastTtftMs = lastTurnDiagnostics.lastTurnTtftMs,
                        contextCompressionActive = lastTurnDiagnostics.contextCompressionActive,
                        pcVoiceReady = lastTurnDiagnostics.pcVoiceReady
                    ).toCompactStripText()
                    DevTelemetryLine("Wave 6 Sky", wave6DiagStrip)
                    DevTelemetryLine(
                        "Guards",
                        "Subtext=${lastTurnDiagnostics.subtextFlag} · AntiFixIt=${lastTurnDiagnostics.antiFixItActive} · Wingman=${lastTurnDiagnostics.wingmanShieldActive} · Vision=${lastTurnDiagnostics.visualCoPresenceActive} · OcrSkip=${lastTurnDiagnostics.ocrTimeoutSkippedCount}"
                    )
                    DevTelemetryLine(
                        "Key / Reset",
                        "Key=${lastTurnDiagnostics.apiKeyMaskedTail.ifBlank { "unset" }} · Sync=${lastTurnDiagnostics.apiKeySyncStatus} · CooldownsClearedAt=${lastTurnDiagnostics.cooldownsClearedAtMs}"
                    )
                    DevTelemetryLine("Soul Tokens", "${lastTurnDiagnostics.soulPromptTokens} / 1450")
                    val autoMicDiag = com.jarvis.assistant.voice.ProactiveFollowUpMicController.currentAutoMicDiagnosticState()
                    val fgDiag = if (com.jarvis.assistant.hyperawareness.BackgroundSurvivalLocks.isAppCurrentlyInForeground()) "FG" else "BG"
                    DevTelemetryLine("Survival / Mic", "$autoMicDiag · App=$fgDiag")
                }

                if (diagnosticErrors.isNotEmpty()) {
                    Column(
                        modifier = Modifier
                            .fillMaxWidth()
                            .clayInset(palette, cornerRadius = 12.dp)
                            .padding(10.dp)
                            .testTag("dev_vault_error_ring_card"),
                        verticalArrangement = Arrangement.spacedBy(3.dp)
                    ) {
                        Text(
                            text = "Recent Pipeline Alerts (${diagnosticErrors.size})",
                            style = MaterialTheme.typography.labelSmall.copy(fontWeight = FontWeight.Bold),
                            color = palette.terracottaAccentText
                        )
                        diagnosticErrors.take(5).forEach { err ->
                            Text(
                                text = "[${err.component}] ${err.message}",
                                style = MaterialTheme.typography.labelSmall.copy(
                                    fontFamily = JetBrainsMonoFontFamily,
                                    fontSize = 10.sp
                                ),
                                color = palette.ink
                            )
                        }
                    }
                }
            }
        }

        item(key = "dev_vault_v75_health_check_card") {
            Column(
                modifier = Modifier
                    .fillMaxWidth()
                    .claySurface(palette, cornerRadius = 22.dp, elevationDp = 3.dp)
                    .padding(14.dp)
                    .testTag("dev_vault_v75_health_check_card"),
                verticalArrangement = Arrangement.spacedBy(10.dp)
            ) {
                Text(
                    text = "V7.5 Sky-Mode 7-Subsystem Health Check",
                    style = MaterialTheme.typography.titleMedium.copy(fontWeight = FontWeight.SemiBold),
                    color = palette.ink
                )
                ClayButtonContainer(
                    modifier = Modifier
                        .fillMaxWidth()
                        .height(42.dp)
                        .testTag("run_v75_health_check_button"),
                    tone = ClayTone.TEAL,
                    cornerRadius = 12.dp,
                    enforceMinTouchTarget = false,
                    onClick = {
                        if (!v75HealthRunning) {
                            v75HealthRunning = true
                            coroutineScope.launch(Dispatchers.IO) {
                                val runner = com.jarvis.assistant.sky.V75HealthCheckRunner {
                                    val diag = com.jarvis.assistant.hyperawareness.JarvisPipelineDiagnostics.lastTurnSnapshot.value
                                    val a11ySvc = com.jarvis.assistant.JarvisAccessibilityService.getInstance()
                                    val tunnelSnap = com.jarvis.assistant.pcautomation.ZeroTouchPcTunnel.getInstance(context).snapshot.value
                                    com.jarvis.assistant.sky.HealthCheckProbeSnapshot(
                                        micAudioReady = true,
                                        hardwareAecAttached = diag.hardwareAecAttached,
                                        accessibilityEnabled = a11ySvc != null,
                                        canPerformGestures = a11ySvc != null,
                                        canTakeScreenshot = a11ySvc != null,
                                        pcTunnelConnected = tunnelSnap.isConnected,
                                        pcSupportsPush = tunnelSnap.isConnected,
                                        keySyncFingerprint = diag.apiKeySyncFingerprint,
                                        keySyncStatus = diag.apiKeySyncStatus,
                                        voiceOwner = diag.voiceEndpointOwner,
                                        pcVoiceReady = diag.pcVoiceReady,
                                        memoryHygieneHealthy = isMemoryHygieneHealthy(diagnosticErrors),
                                        youtubeRouterReady = true,
                                        adaptiveEchoShieldReady = true
                                    )
                                }
                                val rows = runner.runAll()
                                withContext(Dispatchers.Main) {
                                    v75HealthRows = rows
                                    v75HealthRunning = false
                                }
                            }
                        }
                    }
                ) {
                    Text(
                        text = if (v75HealthRunning) "Running V7.5 Health Check..." else "Run Full V7.5 Health Check",
                        style = MaterialTheme.typography.labelMedium.copy(fontWeight = FontWeight.Bold),
                        color = Color.White
                    )
                }
                if (v75HealthRows.isNotEmpty()) {
                    Column(
                        modifier = Modifier
                            .fillMaxWidth()
                            .clayInset(palette, cornerRadius = 10.dp)
                            .padding(8.dp)
                            .testTag("v75_health_check_results"),
                        verticalArrangement = Arrangement.spacedBy(3.dp)
                    ) {
                        v75HealthRows.forEach { row ->
                            val badgeColor = when (row.status) {
                                com.jarvis.assistant.sky.HealthCheckStatus.GREEN -> palette.tealAccentText
                                com.jarvis.assistant.sky.HealthCheckStatus.WARN -> palette.inkSecondary
                                com.jarvis.assistant.sky.HealthCheckStatus.FAIL -> palette.terracottaAccentText
                            }
                            Text(
                                text = "[${row.status.name}] ${row.title}: ${row.detail}",
                                style = MaterialTheme.typography.labelSmall.copy(
                                    fontFamily = JetBrainsMonoFontFamily,
                                    fontSize = 10.sp
                                ),
                                color = badgeColor
                            )
                        }
                    }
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

        item(key = "dev_vault_companion_brain_card") {
            Phase4RulesCompanionBrainCard(
                config = config,
                episodicMemoryCount = episodicMemoryCount,
                onSelectCompanionMode = { mode ->
                    onUpdatePhase4Settings(mode, null, null, null, null, null)
                },
                onTogglePublicSpeakerGuard = { enabled ->
                    onUpdatePhase4Settings(null, enabled, null, null, null, null)
                },
                onSelectIdleWindowMinutes = { mins ->
                    onUpdatePhase4Settings(null, null, mins, null, null, null)
                },
                onOpenUnifiedEpisodicMemoryBank = onOpenUnifiedEpisodicMemoryBank
            )
        }

        item(key = "comm_debounce_pacing_card") {
            Column(
                modifier = Modifier
                    .fillMaxWidth()
                    .claySurface(palette, cornerRadius = 22.dp, elevationDp = 3.dp)
                    .padding(14.dp)
                    .testTag("comm_debounce_pacing_card"),
                verticalArrangement = Arrangement.spacedBy(10.dp)
            ) {
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.SpaceBetween,
                    verticalAlignment = Alignment.CenterVertically
                ) {
                    Column(modifier = Modifier.weight(1f).padding(end = 12.dp)) {
                        Text(
                            text = "Burst Coalescing & Natural Delay",
                            style = MaterialTheme.typography.titleMedium.copy(fontWeight = FontWeight.SemiBold),
                            color = palette.ink
                        )
                        Text(
                            text = "Merges rapid multi-message bursts into one smart reply",
                            style = MaterialTheme.typography.bodySmall,
                            color = palette.inkMuted
                        )
                    }
                    Box(
                        modifier = Modifier
                            .clip(RoundedCornerShape(999.dp))
                            .background(palette.tealMid.copy(alpha = 0.14f))
                            .padding(horizontal = 10.dp, vertical = 4.dp)
                    ) {
                        Text(
                            text = "${config.burstDebounceSeconds}s window",
                            style = MaterialTheme.typography.labelSmall.copy(
                                fontFamily = JetBrainsMonoFontFamily,
                                fontWeight = FontWeight.SemiBold
                            ),
                            color = palette.tealAccentText
                        )
                    }
                }

                Row(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.spacedBy(6.dp)
                ) {
                    listOf(2, 4, 5, 8, 12).forEach { seconds ->
                        val selected = config.burstDebounceSeconds == seconds
                        ClayButtonContainer(
                            modifier = Modifier
                                .weight(1f)
                                .height(34.dp),
                            tone = if (selected) ClayTone.TEAL else ClayTone.SOFT,
                            cornerRadius = 11.dp,
                            enforceMinTouchTarget = false,
                            onClick = {
                                coroutineScope.launch {
                                    UserConfigRepository.getInstance(context.applicationContext)
                                        .updateAutoReplySettings(burstDebounceSeconds = seconds)
                                }
                            }
                        ) {
                            Text(
                                text = "${seconds}s",
                                style = MaterialTheme.typography.labelSmall.copy(
                                    fontFamily = JetBrainsMonoFontFamily,
                                    fontWeight = FontWeight.SemiBold
                                ),
                                color = if (selected) Color.White else palette.ink
                            )
                        }
                    }
                }

                HorizontalDivider(thickness = 0.75.dp, color = palette.divider)

                Row(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.SpaceBetween,
                    verticalAlignment = Alignment.CenterVertically
                ) {
                    Column(modifier = Modifier.weight(1f).padding(end = 12.dp)) {
                        Text(
                            text = "Human-Paced Typing Delay (1.5–4s)",
                            style = MaterialTheme.typography.titleSmall.copy(fontWeight = FontWeight.SemiBold),
                            color = palette.ink
                        )
                        Text(
                            text = "Scales reply pacing by message length so replies never feel robotic",
                            style = MaterialTheme.typography.bodySmall,
                            color = palette.inkMuted
                        )
                    }
                    ClaySwitch(
                        checked = config.naturalDelayEnabled,
                        onCheckedChange = { enabled ->
                            coroutineScope.launch {
                                UserConfigRepository.getInstance(context.applicationContext)
                                    .updateAutoReplySettings(naturalDelayEnabled = enabled)
                            }
                        }
                    )
                }
            }
        }

        item(key = "comm_hyper_awareness_card") {
            Column(
                modifier = Modifier
                    .fillMaxWidth()
                    .claySurface(palette, cornerRadius = 22.dp, elevationDp = 3.dp)
                    .padding(14.dp)
                    .testTag("comm_hyper_awareness_card"),
                verticalArrangement = Arrangement.spacedBy(10.dp)
            ) {
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.SpaceBetween,
                    verticalAlignment = Alignment.CenterVertically
                ) {
                    Column(modifier = Modifier.weight(1f).padding(end = 10.dp)) {
                        Text(
                            text = "Sensor-Fused Hyper-Awareness",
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
                        modifier = Modifier.testTag("comm_sensor_fused_awareness_switch"),
                        onCheckedChange = { enabled ->
                            coroutineScope.launch {
                                UserConfigRepository.getInstance(context.applicationContext)
                                    .updateAutoReplySettings(sensorFusedAwarenessEnabled = enabled)
                            }
                        }
                    )
                }

                HorizontalDivider(thickness = 0.6.dp, color = palette.divider)

                Text(
                    text = "Instagram Reels & Media Shares",
                    style = MaterialTheme.typography.labelMedium.copy(fontWeight = FontWeight.SemiBold),
                    color = palette.ink
                )
                ClaySegmentedBar(
                    items = MediaReelsHandlingMode.entries,
                    selected = config.mediaReelsHandlingMode,
                    modifier = Modifier.testTag("comm_media_reels_handling_bar"),
                    onSelect = { mode ->
                        coroutineScope.launch {
                            UserConfigRepository.getInstance(context.applicationContext)
                                .updateAutoReplySettings(mediaReelsHandlingMode = mode)
                        }
                    },
                    activeLabelColor = palette.tealAccentText,
                    labelProvider = { it.displayLabel }
                )

                Row(
                    modifier = Modifier
                        .fillMaxWidth()
                        .clayInset(palette, cornerRadius = 12.dp)
                        .padding(horizontal = 12.dp, vertical = 8.dp),
                    horizontalArrangement = Arrangement.SpaceBetween,
                    verticalAlignment = Alignment.CenterVertically
                ) {
                    Column(modifier = Modifier.weight(1f).padding(end = 8.dp)) {
                        Text(
                            text = "Anti-Chatbot Cap: ${config.maxTurnsPerSenderWindow} replies / ${config.turnCapWindowMinutes}m",
                            style = MaterialTheme.typography.labelSmall.copy(
                                fontFamily = JetBrainsMonoFontFamily,
                                fontSize = 10.5.sp,
                                fontWeight = FontWeight.SemiBold
                            ),
                            color = palette.ink
                        )
                        Text(
                            text = "Uniform for VIP & standard · 1-Time Boundary & Zero-Leak ON",
                            style = MaterialTheme.typography.labelSmall.copy(fontSize = 10.sp),
                            color = palette.inkMuted
                        )
                    }
                    Row(
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.spacedBy(6.dp)
                    ) {
                        ClayButtonContainer(
                            modifier = Modifier
                                .size(28.dp)
                                .testTag("comm_turn_cap_minus"),
                            tone = ClayTone.SOFT,
                            cornerRadius = 8.dp,
                            enforceMinTouchTarget = false,
                            onClick = {
                                val next = (config.maxTurnsPerSenderWindow - 1).coerceIn(1, 8)
                                coroutineScope.launch {
                                    UserConfigRepository.getInstance(context.applicationContext)
                                        .updateAutoReplySettings(maxTurnsPerSenderWindow = next)
                                }
                            }
                        ) {
                            Text("-", style = MaterialTheme.typography.labelMedium, color = palette.ink)
                        }
                        Text(
                            text = "${config.maxTurnsPerSenderWindow}",
                            style = MaterialTheme.typography.labelMedium.copy(
                                fontFamily = JetBrainsMonoFontFamily,
                                fontWeight = FontWeight.Bold
                            ),
                            color = palette.tealAccentText
                        )
                        ClayButtonContainer(
                            modifier = Modifier
                                .size(28.dp)
                                .testTag("comm_turn_cap_plus"),
                            tone = ClayTone.SOFT,
                            cornerRadius = 8.dp,
                            enforceMinTouchTarget = false,
                            onClick = {
                                val next = (config.maxTurnsPerSenderWindow + 1).coerceIn(1, 8)
                                coroutineScope.launch {
                                    UserConfigRepository.getInstance(context.applicationContext)
                                        .updateAutoReplySettings(maxTurnsPerSenderWindow = next)
                                }
                            }
                        ) {
                            Text("+", style = MaterialTheme.typography.labelMedium, color = palette.ink)
                        }
                    }
                }
            }
        }
    }
}

@OptIn(ExperimentalLayoutApi::class)
@Composable
private fun ExpandableModelLaneSection(
    title: String,
    toggleTag: String,
    listTag: String,
    expanded: Boolean,
    onToggle: () -> Unit,
    models: List<com.jarvis.assistant.voice.DiscoveredModelHealthView>,
    emptyText: String
) {
    val palette = JarvisTheme.clay
    Column(
        modifier = Modifier
            .fillMaxWidth()
            .clayInset(palette, cornerRadius = 14.dp)
            .padding(horizontal = 10.dp, vertical = 6.dp),
        verticalArrangement = Arrangement.spacedBy(6.dp)
    ) {
        Row(
            modifier = Modifier
                .fillMaxWidth()
                .minimumInteractiveComponentSize()
                .clip(RoundedCornerShape(10.dp))
                .clickable(onClick = onToggle)
                .padding(horizontal = 4.dp, vertical = 6.dp)
                .testTag(toggleTag),
            horizontalArrangement = Arrangement.SpaceBetween,
            verticalAlignment = Alignment.CenterVertically
        ) {
            Text(
                text = title,
                style = MaterialTheme.typography.labelMedium.copy(fontWeight = FontWeight.SemiBold),
                color = palette.ink
            )
            Icon(
                imageVector = if (expanded) Icons.Filled.ExpandLess else Icons.Filled.ExpandMore,
                contentDescription = if (expanded) "Collapse $title" else "Expand $title",
                tint = palette.inkMuted,
                modifier = Modifier.size(18.dp)
            )
        }
        AnimatedVisibility(visible = expanded) {
            Column(
                modifier = Modifier
                    .fillMaxWidth()
                    .testTag(listTag),
                verticalArrangement = Arrangement.spacedBy(6.dp)
            ) {
                if (models.isEmpty()) {
                    Text(
                        text = emptyText,
                        style = MaterialTheme.typography.labelSmall,
                        color = palette.inkMuted,
                        modifier = Modifier.padding(horizontal = 4.dp, vertical = 2.dp)
                    )
                } else {
                    models.forEach { item ->
                        Column(
                            modifier = Modifier
                                .fillMaxWidth()
                                .background(palette.softTop.copy(alpha = 0.7f), RoundedCornerShape(10.dp))
                                .padding(horizontal = 8.dp, vertical = 6.dp),
                            verticalArrangement = Arrangement.spacedBy(4.dp)
                        ) {
                            Text(
                                text = item.modelId,
                                style = MaterialTheme.typography.labelSmall.copy(
                                    fontFamily = JetBrainsMonoFontFamily,
                                    fontWeight = FontWeight.SemiBold,
                                    fontSize = 11.sp
                                ),
                                color = palette.ink
                            )
                            FlowRow(
                                horizontalArrangement = Arrangement.spacedBy(6.dp),
                                verticalArrangement = Arrangement.spacedBy(4.dp)
                            ) {
                                if (item.isDefaultModel) {
                                    ModelBadgeChip(
                                        label = "DEFAULT",
                                        containerColor = palette.tealMid.copy(alpha = 0.16f),
                                        textColor = palette.tealAccentText
                                    )
                                }
                                if (item.isActiveModel) {
                                    ModelBadgeChip(
                                        label = "ACTIVE",
                                        containerColor = palette.successSurface,
                                        textColor = palette.successInk
                                    )
                                }
                                if (item.isManualOverride) {
                                    ModelBadgeChip(
                                        label = "OVERRIDE",
                                        containerColor = palette.terracottaMid.copy(alpha = 0.18f),
                                        textColor = palette.terracottaAccentText
                                    )
                                }
                                if (item.healthStatus != com.jarvis.assistant.voice.ModelHealthStatus.HEALTHY) {
                                    val cooldownSec = (item.cooldownRemainingMs / 1000L).coerceAtLeast(0L)
                                    val statusText = if (cooldownSec > 0L) {
                                        "${item.healthStatus.badgeLabel} · ${cooldownSec}s"
                                    } else {
                                        item.healthStatus.badgeLabel
                                    }
                                    ModelBadgeChip(
                                        label = statusText,
                                        containerColor = palette.warningSurface,
                                        textColor = palette.warningInk
                                    )
                                }
                            }
                            if (item.discoveredApiVersions.isNotEmpty() || item.supportedMethods.isNotEmpty()) {
                                Text(
                                    text = "${item.discoveredApiVersions.joinToString("/")} · ${item.supportedMethods.joinToString(", ")}",
                                    style = MaterialTheme.typography.labelSmall.copy(fontSize = 10.sp),
                                    color = palette.inkMuted
                                )
                            }
                        }
                    }
                }
            }
        }
    }
}

@Composable
private fun ModelBadgeChip(
    label: String,
    containerColor: Color,
    textColor: Color
) {
    Box(
        modifier = Modifier
            .background(containerColor, RoundedCornerShape(6.dp))
            .padding(horizontal = 6.dp, vertical = 2.dp)
    ) {
        Text(
            text = label,
            style = MaterialTheme.typography.labelSmall.copy(
                fontFamily = JetBrainsMonoFontFamily,
                fontWeight = FontWeight.Bold,
                fontSize = 9.5.sp
            ),
            color = textColor
        )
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
            textAlign = TextAlign.End,
            color = palette.ink,
            modifier = Modifier.weight(1f, fill = false)
        )
    }
}

internal fun formatWave6TickLabel(rawTickMs: Long, nowMs: Long = System.currentTimeMillis()): String {
    if (rawTickMs <= 0L) return "Tick=Never"
    if (rawTickMs < 10_000L) return "Tick=${rawTickMs}ms"
    val ageSec = ((nowMs - rawTickMs).coerceAtLeast(0L)) / 1000L
    return when {
        ageSec < 60L -> "LastTick=${ageSec}s ago"
        ageSec < 3_600L -> "LastTick=${ageSec / 60L}m ago"
        else -> "LastTick=${ageSec / 3_600L}h ago"
    }
}

internal fun isMemoryHygieneHealthy(
    errors: List<com.jarvis.assistant.hyperawareness.PipelineDiagnosticError>
): Boolean {
    return errors.none { err ->
        val comp = err.component.lowercase(java.util.Locale.ROOT)
        comp.contains("memory") ||
            comp.contains("sqlite") ||
            comp.contains("vault") ||
            comp.contains("hygiene") ||
            comp.contains("autonomousdb") ||
            comp.contains("backup") ||
            comp.contains("timeline")
    }
}

