package com.jarvis.assistant.ui.sheets

import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.KeyboardArrowRight
import androidx.compose.material.icons.filled.AutoAwesome
import androidx.compose.material.icons.filled.CheckCircle
import androidx.compose.material.icons.filled.ErrorOutline
import androidx.compose.material.icons.filled.Favorite
import androidx.compose.material.icons.filled.GraphicEq
import androidx.compose.material.icons.filled.PlayArrow
import androidx.compose.material.icons.filled.Psychology
import androidx.compose.material.icons.filled.RecordVoiceOver
import androidx.compose.material.icons.filled.Refresh
import androidx.compose.material.icons.filled.Shield
import androidx.compose.material.icons.filled.Tune
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.jarvis.assistant.autoreply.AutonomousCompanionMode
import com.jarvis.assistant.autoreply.UserPersonalizationConfig
import com.jarvis.assistant.hyperawareness.AcousticHardwareStatus
import com.jarvis.assistant.hyperawareness.ArbitratorState
import com.jarvis.assistant.hyperawareness.CompanionBondStateRecord
import com.jarvis.assistant.hyperawareness.LiveVoiceAwarenessSnapshot
import com.jarvis.assistant.hyperawareness.Phase4ScenarioResult
import com.jarvis.assistant.hyperawareness.Phase4SimulationScenario
import com.jarvis.assistant.ui.theme.ClayButtonContainer
import com.jarvis.assistant.ui.theme.ClaySegmentedBar
import com.jarvis.assistant.ui.theme.ClaySwitch
import com.jarvis.assistant.ui.theme.ClayTone
import com.jarvis.assistant.ui.theme.JarvisTheme
import com.jarvis.assistant.ui.theme.JetBrainsMonoFontFamily
import com.jarvis.assistant.ui.theme.clayIconTile
import com.jarvis.assistant.ui.theme.clayInset
import com.jarvis.assistant.ui.theme.claySurface
import kotlinx.coroutines.delay
import java.time.Instant
import java.time.LocalDate
import java.time.ZoneId
import java.util.Locale

/**
 * Rules Tab · Additive Card 1: Stoney-Style Live Voice Hyper-Awareness & Acoustic Shield toggles.
 */
@Composable
fun Phase4RulesHyperAwarenessCard(
    config: UserPersonalizationConfig,
    onToggleHyperAwareness: (Boolean) -> Unit,
    onToggleThinkingPause: (Boolean) -> Unit,
    onToggleAntiSelfEcho: (Boolean) -> Unit
) {
    val palette = JarvisTheme.clay

    Column(
        modifier = Modifier
            .fillMaxWidth()
            .claySurface(palette, cornerRadius = 22.dp, elevationDp = 3.dp)
            .padding(14.dp)
            .testTag("rules_phase4_hyperawareness_card"),
        verticalArrangement = Arrangement.spacedBy(12.dp)
    ) {
        Row(
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(10.dp)
        ) {
            Box(
                modifier = Modifier
                    .size(34.dp)
                    .clayIconTile(palette, tone = ClayTone.SOFT, cornerRadius = 11.dp),
                contentAlignment = Alignment.Center
            ) {
                Icon(
                    imageVector = Icons.Filled.GraphicEq,
                    contentDescription = null,
                    tint = palette.tealAccentText,
                    modifier = Modifier.size(18.dp)
                )
            }
            Column(modifier = Modifier.weight(1f)) {
                Text(
                    text = "Live Voice Hyper-Awareness",
                    style = MaterialTheme.typography.titleMedium.copy(fontWeight = FontWeight.SemiBold),
                    color = palette.ink
                )
                Text(
                    text = "Zero-talk Silent Hold, Ambient Human Guard & Echo Shield",
                    style = MaterialTheme.typography.labelSmall.copy(fontSize = 11.sp),
                    color = palette.inkMuted
                )
            }
        }

        Phase4ToggleRow(
            title = "Instant Silent Hold & Ambient Guard",
            subtitle = "\"Chup / Ruk ja\" silences in <100ms; ignores nearby human chatter",
            checked = config.liveVoiceHyperAwarenessEnabled,
            testTag = "rules_toggle_live_hyperawareness",
            onCheckedChange = onToggleHyperAwareness
        )
        HorizontalDivider(thickness = 0.6.dp, color = palette.divider)
        Phase4ToggleRow(
            title = "Smart Thinking-Pause Extension",
            subtitle = "Extends mic silence to 2.6s on \"aur…\", \"matlab…\", \"umm…\"",
            checked = config.thinkingPauseExtensionEnabled,
            testTag = "rules_toggle_thinking_pause",
            onCheckedChange = onToggleThinkingPause
        )
        HorizontalDivider(thickness = 0.6.dp, color = palette.divider)
        Phase4ToggleRow(
            title = "Anti-Self-Echo & Fan Noise Shield",
            subtitle = "Prevents speaker feedback and filters steady background fan noise",
            checked = config.antiSelfEchoShieldEnabled,
            testTag = "rules_toggle_anti_self_echo",
            onCheckedChange = onToggleAntiSelfEcho
        )
    }
}

/**
 * Rules Tab · Additive Card 2: Autonomous Consciousness Companion Brain + Public Speaker Guard
 * + Clickable Episodic Memory Privacy Badge navigating to Unified Memory Bank (Episodic filter).
 */
@Composable
fun Phase4RulesCompanionBrainCard(
    config: UserPersonalizationConfig,
    episodicMemoryCount: Int,
    onSelectCompanionMode: (AutonomousCompanionMode) -> Unit,
    onTogglePublicSpeakerGuard: (Boolean) -> Unit,
    onSelectIdleWindowMinutes: (Int) -> Unit,
    onOpenUnifiedEpisodicMemoryBank: () -> Unit
) {
    val palette = JarvisTheme.clay
    val todayKey = LocalDate.now(ZoneId.systemDefault()).toString()
    val spokenToday = if (config.dailyProactiveCountDate == todayKey) config.dailyProactiveSpokenCount else 0
    val capToday = config.companionMode.maxDailySpokenCap
    val isMutedToday = config.companionMutedUntilMs > System.currentTimeMillis()
    val idleChoices = listOf(30, 90, 180)

    Column(
        modifier = Modifier
            .fillMaxWidth()
            .claySurface(palette, cornerRadius = 22.dp, elevationDp = 3.dp)
            .padding(14.dp)
            .testTag("rules_phase4_companion_brain_card"),
        verticalArrangement = Arrangement.spacedBy(12.dp)
    ) {
        Row(
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(10.dp)
        ) {
            Box(
                modifier = Modifier
                    .size(34.dp)
                    .clayIconTile(palette, tone = ClayTone.SOFT, cornerRadius = 11.dp),
                contentAlignment = Alignment.Center
            ) {
                Icon(
                    imageVector = Icons.Filled.Psychology,
                    contentDescription = null,
                    tint = palette.terracottaAccentText,
                    modifier = Modifier.size(18.dp)
                )
            }
            Column(modifier = Modifier.weight(1f)) {
                Text(
                    text = "Autonomous Companion Brain",
                    style = MaterialTheme.typography.titleMedium.copy(fontWeight = FontWeight.SemiBold),
                    color = palette.ink
                )
                Text(
                    text = when {
                        isMutedToday -> "Muted until tomorrow morning · 8 safety gates active"
                        config.companionMode.isUnlimitedSpoken ->
                            "Today: $spokenToday spoken · Unlimited · silent Live handoff"
                        else -> "Today: $spokenToday/$capToday spoken · 10s gentle handoff"
                    },
                    style = MaterialTheme.typography.labelSmall.copy(fontSize = 11.sp),
                    color = palette.inkMuted
                )
            }
        }

        ClaySegmentedBar(
            items = AutonomousCompanionMode.entries,
            selected = config.companionMode,
            onSelect = onSelectCompanionMode,
            activeLabelColor = palette.terracottaAccentText,
            labelProvider = { it.displayLabel }
        )

        // Refinement 3: Explicit Public Speaker Guard ClaySwitch (ON by default)
        Phase4ToggleRow(
            title = "Public Speaker Guard",
            subtitle = "Auto-downgrades to silent Whisper Cards on Silent/Vibrate or nearby chatter when no headset is connected",
            checked = config.publicSpeakerGuardEnabled,
            testTag = "rules_toggle_public_speaker_guard",
            onCheckedChange = onTogglePublicSpeakerGuard
        )

        // V3 Live Hotfix #2: ALIVE mode uses natural 10-15m breathing gap (0-wait on immediate events),
        // while BALANCED / WHISPER keep the 30m | 90m | 3h selector.
        Column(verticalArrangement = Arrangement.spacedBy(6.dp)) {
            Text(
                text = "Quiet Stretch Before Check-In",
                style = MaterialTheme.typography.labelMedium.copy(fontWeight = FontWeight.Medium),
                color = palette.inkSecondary
            )
            if (config.companionMode == AutonomousCompanionMode.ALIVE) {
                Row(
                    modifier = Modifier
                        .fillMaxWidth()
                        .clayInset(palette, cornerRadius = 14.dp)
                        .padding(horizontal = 12.dp, vertical = 10.dp)
                        .testTag("rules_alive_auto_breathing_gap_badge"),
                    horizontalArrangement = Arrangement.SpaceBetween,
                    verticalAlignment = Alignment.CenterVertically
                ) {
                    Text(
                        text = "Auto (10–15m breathing gap)",
                        style = MaterialTheme.typography.labelMedium.copy(fontWeight = FontWeight.SemiBold),
                        color = palette.tealAccentText
                    )
                    Text(
                        text = "0-wait events",
                        style = MaterialTheme.typography.labelSmall.copy(
                            fontFamily = JetBrainsMonoFontFamily,
                            fontSize = 10.5.sp
                        ),
                        color = palette.inkMuted
                    )
                }
            } else {
                ClaySegmentedBar(
                    items = idleChoices,
                    selected = idleChoices.minByOrNull { kotlin.math.abs(it - config.companionIdleWindowMinutes) } ?: 90,
                    onSelect = onSelectIdleWindowMinutes,
                    activeLabelColor = palette.tealAccentText,
                    labelProvider = { mins ->
                        when (mins) {
                            30 -> "30m"
                            90 -> "90m"
                            else -> "3h"
                        }
                    }
                )
            }
        }

        // Social Receptivity Meter
        Column(
            modifier = Modifier
                .fillMaxWidth()
                .clayInset(palette, cornerRadius = 14.dp)
                .padding(horizontal = 12.dp, vertical = 9.dp),
            verticalArrangement = Arrangement.spacedBy(6.dp)
        ) {
            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.SpaceBetween,
                verticalAlignment = Alignment.CenterVertically
            ) {
                Text(
                    text = "Social Receptivity",
                    style = MaterialTheme.typography.labelMedium.copy(fontWeight = FontWeight.SemiBold),
                    color = palette.ink
                )
                Text(
                    text = "${config.socialReceptivityScore}/100",
                    style = MaterialTheme.typography.labelSmall.copy(
                        fontFamily = JetBrainsMonoFontFamily,
                        fontWeight = FontWeight.Bold
                    ),
                    color = palette.tealAccentText
                )
            }
            LinearProgressIndicator(
                progress = { (config.socialReceptivityScore / 100f).coerceIn(0f, 1f) },
                modifier = Modifier
                    .fillMaxWidth()
                    .height(6.dp)
                    .clip(RoundedCornerShape(999.dp)),
                color = palette.tealAccentText,
                trackColor = palette.insetBottom
            )
        }

        // Refinement 1: Clickable Episodic Memory Privacy Badge -> Unified Memory Bank (pre-filtered to Episodic)
        ClayButtonContainer(
            modifier = Modifier
                .fillMaxWidth()
                .height(48.dp)
                .testTag("rules_open_episodic_memory_privacy_badge"),
            tone = ClayTone.SOFT,
            cornerRadius = 15.dp,
            onClick = onOpenUnifiedEpisodicMemoryBank
        ) {
            Row(
                modifier = Modifier
                    .fillMaxWidth()
                    .padding(horizontal = 12.dp),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.SpaceBetween
            ) {
                Row(
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(8.dp)
                ) {
                    Icon(
                        imageVector = Icons.Filled.Shield,
                        contentDescription = null,
                        tint = palette.tealAccentText,
                        modifier = Modifier.size(16.dp)
                    )
                    Text(
                        text = "Episodic Memory Privacy ($episodicMemoryCount auto)",
                        style = MaterialTheme.typography.labelLarge.copy(fontSize = 12.5.sp),
                        color = palette.ink,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis
                    )
                }
                Icon(
                    imageVector = Icons.AutoMirrored.Filled.KeyboardArrowRight,
                    contentDescription = "Manage episodic memories in unified Memory Bank",
                    tint = palette.inkMuted,
                    modifier = Modifier.size(18.dp)
                )
            }
        }
    }
}

/**
 * Device Tab · V2.5 Diagnostics Card: Live Companion Bond Stage (1–5), Mood, Roast Tolerance,
 * Stress-Override Status & 1-Tap Reset Bond to Stage 1.
 */
@OptIn(ExperimentalLayoutApi::class)
@Composable
fun Phase4DeviceBondStatusCard(
    bondState: CompanionBondStateRecord,
    socialReceptivityScore: Int,
    onResetBond: () -> Unit
) {
    val palette = JarvisTheme.clay
    val nowMs = System.currentTimeMillis()
    val effectiveStage = bondState.effectiveStageAt(nowMs)
    val isStressOverride = bondState.isStressOverrideActiveAt(nowMs)

    Column(
        modifier = Modifier
            .fillMaxWidth()
            .claySurface(palette, cornerRadius = 22.dp, elevationDp = 3.dp)
            .padding(14.dp)
            .testTag("device_v25_bond_status_card"),
        verticalArrangement = Arrangement.spacedBy(10.dp)
    ) {
        Row(
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(10.dp)
        ) {
            Box(
                modifier = Modifier
                    .size(34.dp)
                    .clayIconTile(palette, tone = ClayTone.SOFT, cornerRadius = 11.dp),
                contentAlignment = Alignment.Center
            ) {
                Icon(
                    imageVector = Icons.Filled.Favorite,
                    contentDescription = null,
                    tint = palette.terracottaAccentText,
                    modifier = Modifier.size(18.dp)
                )
            }
            Column(modifier = Modifier.weight(1f)) {
                Text(
                    text = "Companion Bond & Mood Status",
                    style = MaterialTheme.typography.titleMedium.copy(fontWeight = FontWeight.SemiBold),
                    color = palette.ink
                )
                Text(
                    text = "Stage ${effectiveStage.stageNumber}/5 · ${effectiveStage.title}",
                    style = MaterialTheme.typography.labelSmall.copy(fontSize = 11.sp),
                    color = palette.inkMuted
                )
            }
        }

        Column(
            modifier = Modifier
                .fillMaxWidth()
                .clayInset(palette, cornerRadius = 15.dp)
                .padding(12.dp),
            verticalArrangement = Arrangement.spacedBy(7.dp)
        ) {
            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.SpaceBetween,
                verticalAlignment = Alignment.CenterVertically
            ) {
                Text("Bond Score", style = MaterialTheme.typography.labelSmall, color = palette.inkMuted)
                Text(
                    text = "${bondState.bondScore}/100 (Stage ${bondState.rawStage.stageNumber})",
                    style = MaterialTheme.typography.labelSmall.copy(
                        fontFamily = JetBrainsMonoFontFamily,
                        fontWeight = FontWeight.Bold
                    ),
                    color = palette.terracottaAccentText
                )
            }
            LinearProgressIndicator(
                progress = { (bondState.bondScore / 100f).coerceIn(0f, 1f) },
                modifier = Modifier
                    .fillMaxWidth()
                    .height(6.dp)
                    .clip(RoundedCornerShape(999.dp)),
                color = palette.terracottaAccentText,
                trackColor = palette.insetBottom
            )
            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.SpaceBetween
            ) {
                Text("Roast Tolerance", style = MaterialTheme.typography.labelSmall, color = palette.inkMuted)
                Text(
                    text = "${bondState.roastTolerance}/100",
                    style = MaterialTheme.typography.labelSmall.copy(
                        fontFamily = JetBrainsMonoFontFamily,
                        fontWeight = FontWeight.SemiBold
                    ),
                    color = palette.ink
                )
            }
            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.SpaceBetween
            ) {
                Text("Current Mood", style = MaterialTheme.typography.labelSmall, color = palette.inkMuted)
                Text(
                    text = bondState.currentJarvisMood.displayLabel,
                    style = MaterialTheme.typography.labelSmall.copy(
                        fontFamily = JetBrainsMonoFontFamily,
                        fontWeight = FontWeight.SemiBold
                    ),
                    color = palette.tealAccentText
                )
            }
            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.SpaceBetween
            ) {
                Text("Social Receptivity", style = MaterialTheme.typography.labelSmall, color = palette.inkMuted)
                Text(
                    text = "$socialReceptivityScore/100",
                    style = MaterialTheme.typography.labelSmall.copy(fontFamily = JetBrainsMonoFontFamily),
                    color = palette.ink
                )
            }
        }

        FlowRow(
            horizontalArrangement = Arrangement.spacedBy(6.dp),
            verticalArrangement = Arrangement.spacedBy(6.dp)
        ) {
            TelemetryStatusChip(
                label = if (isStressOverride) "Stress Override: Stage 1 Calm" else "Stress Override: Clear",
                active = !isStressOverride
            )
            TelemetryStatusChip(
                label = "Floor: Stage ${bondState.highestUnlockedStage}",
                active = true
            )
        }

        ClayButtonContainer(
            modifier = Modifier
                .fillMaxWidth()
                .height(48.dp)
                .testTag("device_v25_reset_bond_button"),
            tone = ClayTone.SOFT,
            cornerRadius = 15.dp,
            onClick = onResetBond
        ) {
            Row(
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(6.dp)
            ) {
                Icon(
                    imageVector = Icons.Filled.Refresh,
                    contentDescription = "Reset companion bond to Stage 1",
                    tint = palette.terracottaAccentText,
                    modifier = Modifier.size(16.dp)
                )
                Text(
                    text = "Reset Bond to Stage 1",
                    style = MaterialTheme.typography.labelLarge.copy(fontWeight = FontWeight.SemiBold),
                    color = palette.ink
                )
            }
        }
    }
}

/**
 * Device Tab · V3 Ultra Compact Neurochemistry, Bio-Clock & Acoustic Mood Diagnostics Card.
 * Confirmed Decision 3: Lives exclusively in Diagnostics / Device tab.
 * Safeguard #4: Throttles live neurochemistry / acoustic telemetry repaints to ~4-5 Hz (220ms).
 */
@OptIn(ExperimentalLayoutApi::class)
@Composable
fun Phase4DeviceV3NeurochemistryCard(
    affectiveState: com.jarvis.assistant.hyperawareness.JarvisAffectiveStateRecord,
    acousticMood: com.jarvis.assistant.hyperawareness.AcousticMoodSnapshot,
    bioClockPhase: com.jarvis.assistant.hyperawareness.BioClockPhase,
    unresolvedImprintCount: Int,
    onResetEmotionState: () -> Unit
) {
    val palette = JarvisTheme.clay
    var throttledAffective by remember { mutableStateOf(affectiveState) }
    var throttledAcoustic by remember { mutableStateOf(acousticMood) }

    LaunchedEffect(affectiveState, acousticMood) {
        delay(220L)
        throttledAffective = affectiveState
        throttledAcoustic = acousticMood
    }

    val nowMs = System.currentTimeMillis()
    val activeAfterglow = throttledAffective.activeAfterglowAt(nowMs)

    Column(
        modifier = Modifier
            .fillMaxWidth()
            .claySurface(palette, cornerRadius = 22.dp, elevationDp = 3.dp)
            .padding(14.dp)
            .testTag("device_v3_neurochemistry_card"),
        verticalArrangement = Arrangement.spacedBy(10.dp)
    ) {
        Row(
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(10.dp)
        ) {
            Box(
                modifier = Modifier
                    .size(34.dp)
                    .clayIconTile(palette, tone = ClayTone.SOFT, cornerRadius = 11.dp),
                contentAlignment = Alignment.Center
            ) {
                Icon(
                    imageVector = Icons.Filled.Psychology,
                    contentDescription = null,
                    tint = palette.tealAccentText,
                    modifier = Modifier.size(18.dp)
                )
            }
            Column(modifier = Modifier.weight(1f)) {
                Text(
                    text = "V3 Neurochemistry & Bio-Clock",
                    style = MaterialTheme.typography.titleMedium.copy(fontWeight = FontWeight.SemiBold),
                    color = palette.ink
                )
                Text(
                    text = "${bioClockPhase.displayLabel} · Drive: ${throttledAffective.dominantDrive.displayLabel}",
                    style = MaterialTheme.typography.labelSmall.copy(fontSize = 11.sp),
                    color = palette.inkMuted
                )
            }
        }

        Column(
            modifier = Modifier
                .fillMaxWidth()
                .clayInset(palette, cornerRadius = 15.dp)
                .padding(12.dp),
            verticalArrangement = Arrangement.spacedBy(7.dp)
        ) {
            NeuroAxisBarRow("Valence", throttledAffective.valence.toInt(), 100, palette.terracottaAccentText)
            NeuroAxisBarRow("Arousal", throttledAffective.arousal.toInt(), 100, palette.tealAccentText)
            NeuroAxisBarRow("Attachment", throttledAffective.attachment.toInt(), 100, palette.terracottaAccentText)
            NeuroAxisBarRow("Hurt (6h max)", throttledAffective.hurtScore.toInt(), 75, palette.inkSecondary)
        }

        FlowRow(
            horizontalArrangement = Arrangement.spacedBy(6.dp),
            verticalArrangement = Arrangement.spacedBy(6.dp)
        ) {
            TelemetryStatusChip("Afterglow: ${activeAfterglow.displayLabel}", activeAfterglow != com.jarvis.assistant.hyperawareness.AfterglowTag.NONE)
            TelemetryStatusChip("Momentum: ${throttledAffective.momentumState.displayLabel}", throttledAffective.momentumState != com.jarvis.assistant.hyperawareness.EmotionalMomentumState.STEADY)
            TelemetryStatusChip("Voice: ${throttledAcoustic.mood.displayLabel}", throttledAcoustic.mood != com.jarvis.assistant.hyperawareness.AcousticMoodFlag.NEUTRAL)
            TelemetryStatusChip("Imprints: $unresolvedImprintCount active", unresolvedImprintCount > 0)
        }

        ClayButtonContainer(
            modifier = Modifier
                .fillMaxWidth()
                .height(48.dp)
                .testTag("device_v3_reset_emotion_state_button"),
            tone = ClayTone.SOFT,
            cornerRadius = 15.dp,
            onClick = onResetEmotionState
        ) {
            Row(
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(6.dp)
            ) {
                Icon(
                    imageVector = Icons.Filled.Refresh,
                    contentDescription = "Reset V3 emotion state and social receptivity",
                    tint = palette.tealAccentText,
                    modifier = Modifier.size(16.dp)
                )
                Text(
                    text = "Reset Emotion State",
                    style = MaterialTheme.typography.labelLarge.copy(fontWeight = FontWeight.SemiBold),
                    color = palette.ink
                )
            }
        }
    }
}

/**
 * Device Tab · Compact V4.5 Sentient Co-Presence & Mutual Growth Diagnostics Summary Card.
 * Confirmed Phase 1 Design: Shows Slang, Lore, Story Arcs, Daydream Sparks, Friendly Bets,
 * Mutual Growth, Token Budget, Wingman Shield, Quiet Co-Working, and Empathy Lock status.
 */
@OptIn(ExperimentalLayoutApi::class)
@Composable
fun Phase4DeviceV45SentientSummaryCard(
    summary: com.jarvis.assistant.hyperawareness.V45DiagnosticsSummary
) {
    val palette = JarvisTheme.clay

    Column(
        modifier = Modifier
            .fillMaxWidth()
            .claySurface(palette, cornerRadius = 22.dp, elevationDp = 3.dp)
            .padding(14.dp)
            .testTag("device_v45_sentient_summary_card"),
        verticalArrangement = Arrangement.spacedBy(10.dp)
    ) {
        Row(
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(10.dp)
        ) {
            Box(
                modifier = Modifier
                    .size(34.dp)
                    .clayIconTile(palette, tone = ClayTone.SOFT, cornerRadius = 11.dp),
                contentAlignment = Alignment.Center
            ) {
                Icon(
                    imageVector = Icons.Filled.AutoAwesome,
                    contentDescription = null,
                    tint = palette.terracottaAccentText,
                    modifier = Modifier.size(18.dp)
                )
            }
            Column(modifier = Modifier.weight(1f)) {
                Text(
                    text = "V4.5 Sentient Co-Presence",
                    style = MaterialTheme.typography.titleMedium.copy(fontWeight = FontWeight.SemiBold),
                    color = palette.ink
                )
                Text(
                    text = "Prompt budget: ${summary.lastPromptEstimatedTokens}/${com.jarvis.assistant.hyperawareness.UnifiedJarvisSoulProvider.MAX_SOUL_SLOT_TOKENS} tok · SQLite v${com.jarvis.assistant.autoreply.JarvisAutonomousDatabase.DB_VERSION} WAL",
                    style = MaterialTheme.typography.labelSmall.copy(fontSize = 11.sp),
                    color = palette.inkMuted
                )
            }
        }

        FlowRow(
            horizontalArrangement = Arrangement.spacedBy(6.dp),
            verticalArrangement = Arrangement.spacedBy(6.dp)
        ) {
            TelemetryStatusChip("Slang: ${summary.approvedSlangCount}", summary.approvedSlangCount > 0)
            TelemetryStatusChip("Lore: ${summary.loreCount}", summary.loreCount > 0)
            TelemetryStatusChip("Arcs: ${summary.activeStoryArcCount}/3", summary.activeStoryArcCount > 0)
            TelemetryStatusChip("Sparks: ${summary.unconsumedDaydreamCount}", summary.unconsumedDaydreamCount > 0)
            TelemetryStatusChip("Bets: ${summary.activeBetCount}/1", summary.activeBetCount > 0)
            TelemetryStatusChip("Growth: ${summary.mutualGrowthCount}", summary.mutualGrowthCount > 0)
            TelemetryStatusChip(
                "Wingman: ${if (summary.wingmanShieldActive) "ON" else "OFF"}",
                summary.wingmanShieldActive
            )
            TelemetryStatusChip(
                "Quiet Mode: ${if (summary.quietCoWorkingActive) "ON" else "OFF"}",
                summary.quietCoWorkingActive
            )
            TelemetryStatusChip(
                "Empathy Lock: ${if (summary.antiFixItActive) "ON" else "OFF"}",
                summary.antiFixItActive
            )
            TelemetryStatusChip(
                "Vision: ${summary.visualCoPresenceMode.displayLabel}",
                summary.visualCoPresenceMode != com.jarvis.assistant.hyperawareness.VisualCoPresenceMode.OFF
            )
        }
    }
}

@Composable
private fun NeuroAxisBarRow(
    label: String,
    value: Int,
    max: Int,
    barColor: androidx.compose.ui.graphics.Color
) {
    val palette = JarvisTheme.clay
    Column(verticalArrangement = Arrangement.spacedBy(4.dp)) {
        Row(
            modifier = Modifier.fillMaxWidth(),
            horizontalArrangement = Arrangement.SpaceBetween,
            verticalAlignment = Alignment.CenterVertically
        ) {
            Text(label, style = MaterialTheme.typography.labelSmall, color = palette.inkMuted)
            Text(
                text = "$value/$max",
                style = MaterialTheme.typography.labelSmall.copy(
                    fontFamily = JetBrainsMonoFontFamily,
                    fontWeight = FontWeight.SemiBold
                ),
                color = palette.ink
            )
        }
        LinearProgressIndicator(
            progress = { (value.toFloat() / max.coerceAtLeast(1).toFloat()).coerceIn(0f, 1f) },
            modifier = Modifier
                .fillMaxWidth()
                .height(5.dp)
                .clip(RoundedCornerShape(999.dp)),
            color = barColor,
            trackColor = palette.insetBottom
        )
    }
}

/**
 * Device Tab · Additive Card 1: Global Arbitrator & Acoustic Hardware Telemetry.
 */
@OptIn(ExperimentalLayoutApi::class)
@Composable
fun Phase4DeviceArbitratorTelemetryCard(
    arbitratorState: ArbitratorState,
    voiceAwareness: LiveVoiceAwarenessSnapshot,
    hardwareStatus: AcousticHardwareStatus
) {
    val palette = JarvisTheme.clay

    Column(
        modifier = Modifier
            .fillMaxWidth()
            .claySurface(palette, cornerRadius = 22.dp, elevationDp = 3.dp)
            .padding(14.dp)
            .testTag("device_phase4_arbitrator_telemetry_card"),
        verticalArrangement = Arrangement.spacedBy(10.dp)
    ) {
        Row(
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(10.dp)
        ) {
            Box(
                modifier = Modifier
                    .size(34.dp)
                    .clayIconTile(palette, tone = ClayTone.SOFT, cornerRadius = 11.dp),
                contentAlignment = Alignment.Center
            ) {
                Icon(
                    imageVector = Icons.Filled.Tune,
                    contentDescription = null,
                    tint = palette.tealAccentText,
                    modifier = Modifier.size(18.dp)
                )
            }
            Column(modifier = Modifier.weight(1f)) {
                Text(
                    text = "Global Arbitrator & Acoustic Shield",
                    style = MaterialTheme.typography.titleMedium.copy(fontWeight = FontWeight.SemiBold),
                    color = palette.ink
                )
                Text(
                    text = "6-tier priority lock & real-time hardware DSP status",
                    style = MaterialTheme.typography.labelSmall.copy(fontSize = 11.sp),
                    color = palette.inkMuted
                )
            }
        }

        Column(
            modifier = Modifier
                .fillMaxWidth()
                .clayInset(palette, cornerRadius = 15.dp)
                .padding(12.dp),
            verticalArrangement = Arrangement.spacedBy(6.dp)
        ) {
            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.SpaceBetween
            ) {
                Text("Active Priority Tier", style = MaterialTheme.typography.labelSmall, color = palette.inkMuted)
                Text(
                    text = arbitratorState.activeTier.label,
                    style = MaterialTheme.typography.labelSmall.copy(
                        fontFamily = JetBrainsMonoFontFamily,
                        fontWeight = FontWeight.Bold
                    ),
                    color = palette.tealAccentText
                )
            }
            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.SpaceBetween
            ) {
                Text("Live Voice FSM", style = MaterialTheme.typography.labelSmall, color = palette.inkMuted)
                Text(
                    text = voiceAwareness.state.displayLabel,
                    style = MaterialTheme.typography.labelSmall.copy(
                        fontFamily = JetBrainsMonoFontFamily,
                        fontWeight = FontWeight.SemiBold
                    ),
                    color = palette.ink
                )
            }
            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.SpaceBetween
            ) {
                Text("Adaptive Noise Floor", style = MaterialTheme.typography.labelSmall, color = palette.inkMuted)
                Text(
                    text = String.format(Locale.US, "RMS %.3f", hardwareStatus.adaptiveNoiseFloorRms),
                    style = MaterialTheme.typography.labelSmall.copy(fontFamily = JetBrainsMonoFontFamily),
                    color = palette.ink
                )
            }
        }

        FlowRow(
            horizontalArrangement = Arrangement.spacedBy(6.dp),
            verticalArrangement = Arrangement.spacedBy(6.dp)
        ) {
            TelemetryStatusChip(
                label = if (hardwareStatus.hardwareAecAttached) "AEC=HW" else "AEC=SW",
                active = hardwareStatus.hardwareAecAttached
            )
            TelemetryStatusChip("NS", hardwareStatus.nsAvailable)
            TelemetryStatusChip("AGC", hardwareStatus.agcAvailable)
            TelemetryStatusChip(
                label = if (hardwareStatus.isHeadsetOrBluetoothRouted) "BT/Headset" else "Speaker",
                active = hardwareStatus.isHeadsetOrBluetoothRouted
            )
            TelemetryStatusChip(
                label = if (hardwareStatus.isInCallOrCommunication) "Call Active" else "Call Clear",
                active = !hardwareStatus.isInCallOrCommunication
            )
        }
    }
}

/**
 * Device Tab · Additive Card 2: 6-Scenario Interactive Dry-Run Simulator + Refinement 4
 * "Test Live Companion Check-In (5s)" on-device real cycle trigger.
 */
@OptIn(ExperimentalLayoutApi::class)
@Composable
fun Phase4DeviceDryRunSimulatorCard(
    simResults: List<Phase4ScenarioResult>,
    live5sCountdownSec: Int,
    onRunAllScenarios: () -> Unit,
    onRunScenario: (Phase4SimulationScenario) -> Unit,
    onTriggerLive5sCompanionTest: () -> Unit
) {
    val palette = JarvisTheme.clay

    Column(
        modifier = Modifier
            .fillMaxWidth()
            .claySurface(palette, cornerRadius = 22.dp, elevationDp = 3.dp)
            .padding(14.dp)
            .testTag("device_phase4_dry_run_simulator_card"),
        verticalArrangement = Arrangement.spacedBy(12.dp)
    ) {
        Row(
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(10.dp)
        ) {
            Box(
                modifier = Modifier
                    .size(34.dp)
                    .clayIconTile(palette, tone = ClayTone.SOFT, cornerRadius = 11.dp),
                contentAlignment = Alignment.Center
            ) {
                Icon(
                    imageVector = Icons.Filled.RecordVoiceOver,
                    contentDescription = null,
                    tint = palette.terracottaAccentText,
                    modifier = Modifier.size(18.dp)
                )
            }
            Column(modifier = Modifier.weight(1f)) {
                Text(
                    text = "Phase 4 Dry-Run Simulator",
                    style = MaterialTheme.typography.titleMedium.copy(fontWeight = FontWeight.SemiBold),
                    color = palette.ink
                )
                Text(
                    text = "Zero-side-effect sandbox verifying all 6 real-world scenarios",
                    style = MaterialTheme.typography.labelSmall.copy(fontSize = 11.sp),
                    color = palette.inkMuted
                )
            }
        }

        // Refinement 4: On-Device "Test Live Companion Check-In (5s)" Button
        ClayButtonContainer(
            modifier = Modifier
                .fillMaxWidth()
                .height(48.dp)
                .testTag("device_test_live_companion_5s_button"),
            tone = ClayTone.PRIMARY,
            cornerRadius = 15.dp,
            enabled = live5sCountdownSec == 0,
            onClick = onTriggerLive5sCompanionTest
        ) {
            Row(
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(8.dp)
            ) {
                Icon(
                    imageVector = Icons.Filled.Psychology,
                    contentDescription = null,
                    tint = Color.White,
                    modifier = Modifier.size(17.dp)
                )
                Text(
                    text = if (live5sCountdownSec > 0) {
                        "Firing Live Companion Check-In in ${live5sCountdownSec}s..."
                    } else {
                        "Test Live Companion Check-In (5s)"
                    },
                    style = MaterialTheme.typography.labelLarge.copy(fontWeight = FontWeight.SemiBold),
                    color = Color.White
                )
            }
        }

        // One-tap Run All 6 Scenarios button
        ClayButtonContainer(
            modifier = Modifier
                .fillMaxWidth()
                .height(48.dp)
                .testTag("device_run_all_6_dry_run_button"),
            tone = ClayTone.TEAL,
            cornerRadius = 15.dp,
            onClick = onRunAllScenarios
        ) {
            Row(
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(6.dp)
            ) {
                Icon(
                    imageVector = Icons.Filled.PlayArrow,
                    contentDescription = null,
                    tint = Color.White,
                    modifier = Modifier.size(18.dp)
                )
                Text(
                    text = "Run All 6 Isolated Dry-Run Scenarios",
                    style = MaterialTheme.typography.labelLarge.copy(fontWeight = FontWeight.SemiBold),
                    color = Color.White
                )
            }
        }

        // Individual Scenario Buttons
        FlowRow(
            horizontalArrangement = Arrangement.spacedBy(6.dp),
            verticalArrangement = Arrangement.spacedBy(6.dp)
        ) {
            Phase4SimulationScenario.entries.forEach { scenario ->
                val result = simResults.firstOrNull { it.scenario == scenario }
                val tone = when {
                    result == null -> ClayTone.SOFT
                    result.passed -> ClayTone.TEAL
                    else -> ClayTone.PRIMARY
                }
                ClayButtonContainer(
                    modifier = Modifier
                        .height(38.dp)
                        .testTag("device_sim_scenario_${scenario.id}"),
                    tone = tone,
                    cornerRadius = 12.dp,
                    enforceMinTouchTarget = false,
                    onClick = { onRunScenario(scenario) }
                ) {
                    Text(
                        text = scenario.shortTitle,
                        style = MaterialTheme.typography.labelSmall.copy(fontWeight = FontWeight.SemiBold),
                        color = if (result != null) Color.White else palette.ink,
                        modifier = Modifier.padding(horizontal = 10.dp)
                    )
                }
            }
        }

        if (simResults.isNotEmpty()) {
            Column(
                modifier = Modifier
                    .fillMaxWidth()
                    .clayInset(palette, cornerRadius = 16.dp)
                    .padding(12.dp)
                    .testTag("device_sim_results_log"),
                verticalArrangement = Arrangement.spacedBy(10.dp)
            ) {
                val passedTotal = simResults.count { it.passed }
                Text(
                    text = "SIMULATION RESULTS · $passedTotal/${simResults.size} PASSED",
                    style = MaterialTheme.typography.labelSmall.copy(
                        fontFamily = JetBrainsMonoFontFamily,
                        fontWeight = FontWeight.Bold,
                        fontSize = 10.5.sp
                    ),
                    color = if (passedTotal == simResults.size) palette.tealAccentText else palette.terracottaAccentText
                )
                simResults.forEachIndexed { idx, res ->
                    Column(verticalArrangement = Arrangement.spacedBy(3.dp)) {
                        Row(
                            verticalAlignment = Alignment.CenterVertically,
                            horizontalArrangement = Arrangement.spacedBy(6.dp)
                        ) {
                            Icon(
                                imageVector = if (res.passed) Icons.Filled.CheckCircle else Icons.Filled.ErrorOutline,
                                contentDescription = null,
                                tint = if (res.passed) palette.tealAccentText else palette.dangerMid,
                                modifier = Modifier.size(15.dp)
                            )
                            Text(
                                text = res.scenario.shortTitle,
                                style = MaterialTheme.typography.labelMedium.copy(fontWeight = FontWeight.SemiBold),
                                color = palette.ink
                            )
                        }
                        Text(
                            text = res.summary,
                            style = MaterialTheme.typography.labelSmall,
                            color = palette.inkSecondary
                        )
                        res.traceSteps.forEach { step ->
                            Text(
                                text = "• $step",
                                style = MaterialTheme.typography.labelSmall.copy(
                                    fontFamily = JetBrainsMonoFontFamily,
                                    fontSize = 10.sp,
                                    lineHeight = 14.sp
                                ),
                                color = palette.inkMuted
                            )
                        }
                    }
                    if (idx < simResults.lastIndex) {
                        HorizontalDivider(thickness = 0.6.dp, color = palette.divider)
                    }
                }
            }
        }
    }
}

@Composable
private fun Phase4ToggleRow(
    title: String,
    subtitle: String,
    checked: Boolean,
    testTag: String,
    onCheckedChange: (Boolean) -> Unit
) {
    val palette = JarvisTheme.clay
    Row(
        modifier = Modifier.fillMaxWidth(),
        horizontalArrangement = Arrangement.SpaceBetween,
        verticalAlignment = Alignment.CenterVertically
    ) {
        Column(
            modifier = Modifier
                .weight(1f)
                .padding(end = 10.dp),
            verticalArrangement = Arrangement.spacedBy(2.dp)
        ) {
            Text(
                text = title,
                style = MaterialTheme.typography.bodyMedium.copy(
                    fontWeight = FontWeight.Medium,
                    fontSize = 13.5.sp
                ),
                color = palette.ink
            )
            Text(
                text = subtitle,
                style = MaterialTheme.typography.labelSmall.copy(
                    fontSize = 11.sp,
                    lineHeight = 14.5.sp
                ),
                color = palette.inkMuted
            )
        }
        ClaySwitch(
            checked = checked,
            onCheckedChange = onCheckedChange,
            modifier = Modifier.testTag(testTag)
        )
    }
}

@Composable
private fun TelemetryStatusChip(label: String, active: Boolean) {
    val palette = JarvisTheme.clay
    Box(
        modifier = Modifier
            .clip(RoundedCornerShape(999.dp))
            .background(
                if (active) palette.tealMid.copy(alpha = 0.14f) else palette.insetTop
            )
            .padding(horizontal = 10.dp, vertical = 4.dp)
    ) {
        Text(
            text = label,
            style = MaterialTheme.typography.labelSmall.copy(
                fontFamily = JetBrainsMonoFontFamily,
                fontSize = 10.5.sp,
                fontWeight = FontWeight.SemiBold
            ),
            color = if (active) palette.tealAccentText else palette.inkMuted
        )
    }
}
