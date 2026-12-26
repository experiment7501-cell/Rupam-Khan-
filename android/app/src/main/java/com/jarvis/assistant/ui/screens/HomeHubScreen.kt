package com.jarvis.assistant.ui.screens

import androidx.compose.animation.AnimatedContent
import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.animateColorAsState
import androidx.compose.animation.core.Animatable
import androidx.compose.animation.core.animateDpAsState
import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.animation.core.tween
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.animation.slideInVertically
import androidx.compose.animation.slideOutVertically
import androidx.compose.animation.togetherWith
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.asPaddingValues
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.navigationBars
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.widthIn
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.KeyboardArrowRight
import androidx.compose.material.icons.filled.Close
import androidx.compose.material.icons.filled.Mic
import androidx.compose.material.icons.filled.Sensors
import androidx.compose.material.icons.outlined.Call
import androidx.compose.material.icons.outlined.ChatBubbleOutline
import androidx.compose.material.icons.outlined.MicOff
import androidx.compose.material.icons.outlined.PhotoCamera
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.material3.minimumInteractiveComponentSize
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.State
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.jarvis.assistant.autoreply.UnbriefedActivitySummary
import com.jarvis.assistant.data.ChatSessionMode
import com.jarvis.assistant.data.ChatSessionRecord
import com.jarvis.assistant.data.CompanionStatus
import com.jarvis.assistant.data.DevicePermissionsHealth
import com.jarvis.assistant.data.JarvisSettings
import com.jarvis.assistant.data.LiveConnectionState
import com.jarvis.assistant.data.LiveSessionUiState
import com.jarvis.assistant.data.MainTab
import com.jarvis.assistant.data.SessionTitleGenerator
import com.jarvis.assistant.hyperawareness.ProactiveBriefingDigest
import com.jarvis.assistant.ui.ActiveModalSheet
import com.jarvis.assistant.ui.components.BootIntroPhase
import com.jarvis.assistant.ui.components.EaseOutExpo
import com.jarvis.assistant.ui.components.JarvisClayOrb
import com.jarvis.assistant.ui.components.V45ActiveCoPresencePillsBar
import com.jarvis.assistant.ui.theme.ClayButtonContainer
import com.jarvis.assistant.ui.theme.ClayTone
import com.jarvis.assistant.ui.theme.HapticStyle
import com.jarvis.assistant.ui.theme.IconReminderBellVector
import com.jarvis.assistant.ui.theme.JarvisHaptics
import com.jarvis.assistant.ui.theme.JarvisTheme
import com.jarvis.assistant.ui.theme.JetBrainsMonoFontFamily
import com.jarvis.assistant.ui.theme.LucideKeyRoundVector
import com.jarvis.assistant.ui.theme.LucideShieldCheckVector
import com.jarvis.assistant.ui.theme.clayIconTile
import com.jarvis.assistant.ui.theme.clayInset
import com.jarvis.assistant.ui.theme.claySurface
import com.jarvis.assistant.ui.theme.clayTactileClickable
import com.jarvis.assistant.vision.ScreenVisionState
import com.jarvis.assistant.voice.SituationalGreetingEngine
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch


@OptIn(ExperimentalLayoutApi::class)
@Composable
fun HomeHubScreen(
    settings: JarvisSettings,
    userName: String,
    permissions: DevicePermissionsHealth,
    liveState: LiveSessionUiState,
    audioLevelState: State<Float>,
    companionStatus: CompanionStatus,
    screenVisionState: ScreenVisionState,
    pendingRemindersCount: Int,
    missedRemindersCount: Int = 0,
    nextReminderLabel: String? = null,
    memoriesCount: Int,
    contactsCount: Int,
    onOrbTap: () -> Unit,
    onToggleAllTimeVoice: () -> Unit,
    onSelectTab: (MainTab) -> Unit,
    onOpenSheet: (ActiveModalSheet) -> Unit,
    onQuickPrompt: (String) -> Unit,
    bootIntroPhase: BootIntroPhase = BootIntroPhase.DONE,
    latestReplySession: ChatSessionRecord? = null,
    onOpenSession: (String) -> Unit = {},
    unbriefedAutoReplySummary: UnbriefedActivitySummary = UnbriefedActivitySummary(),
    onOpenAutoReplyMsgs: () -> Unit = {},
    onToggleLiveMute: () -> Unit = {},
    activeBriefingDigest: ProactiveBriefingDigest? = null,
    onSpeakBriefingAgain: () -> Unit = {},
    onMarkBriefingBriefed: () -> Unit = {},
    affectiveState: com.jarvis.assistant.hyperawareness.JarvisAffectiveStateRecord? = null,
    bondStage: com.jarvis.assistant.hyperawareness.BondStage = com.jarvis.assistant.hyperawareness.BondStage.STAGE_1_CHILL_DOST
) {
    val palette = JarvisTheme.clay
    val context = LocalContext.current

    val isIntroBoot = bootIntroPhase == BootIntroPhase.BOOT
    val isIntroActive = bootIntroPhase.isIntroActive
    val showSecondaryUi = bootIntroPhase.isSecondaryUiVisible

    // Greeting gentle reveal on cold launch (delay 120ms, 420ms, y +8dp -> 0dp)
    val startedInIntro = bootIntroPhase != BootIntroPhase.DONE
    val greetingAlpha = remember { Animatable(if (bootIntroPhase == BootIntroPhase.BOOT) 0f else 1f) }
    val greetingOffsetY = remember { Animatable(if (bootIntroPhase == BootIntroPhase.BOOT) 8f else 0f) }

    LaunchedEffect(bootIntroPhase == BootIntroPhase.BOOT) {
        if (bootIntroPhase == BootIntroPhase.BOOT) {
            greetingAlpha.snapTo(0f)
            greetingOffsetY.snapTo(8f)
            delay(120L)
            launch { greetingAlpha.animateTo(1f, tween(420, easing = EaseOutExpo)) }
            launch { greetingOffsetY.animateTo(0f, tween(420, easing = EaseOutExpo)) }
        } else if (bootIntroPhase == BootIntroPhase.DONE) {
            greetingAlpha.snapTo(1f)
            greetingOffsetY.snapTo(0f)
        }
    }

    // Center-stage vertical offset during Stage 1/2 -> smoothly glides to 0dp in Stage 3
    val focusStageOffsetY by animateDpAsState(
        targetValue = if (showSecondaryUi) 0.dp else 72.dp,
        animationSpec = tween(durationMillis = 520, easing = EaseOutExpo),
        label = "homeFocusStageOffsetY"
    )

    // Stage 3 staggered reveals (top pills, helper caption, action pair, reminders, prompts)
    val topPillsAlpha by animateFloatAsState(
        targetValue = if (showSecondaryUi) 1f else 0f,
        animationSpec = tween(durationMillis = 360, easing = EaseOutExpo),
        label = "topPillsAlpha"
    )
    val topPillsOffsetY by animateFloatAsState(
        targetValue = if (showSecondaryUi) 0f else -10f,
        animationSpec = tween(durationMillis = 360, easing = EaseOutExpo),
        label = "topPillsOffsetY"
    )

    val captionAlpha by animateFloatAsState(
        targetValue = if (showSecondaryUi) 1f else 0f,
        animationSpec = tween(durationMillis = 360, delayMillis = if (showSecondaryUi && startedInIntro) 30 else 0, easing = EaseOutExpo),
        label = "captionAlpha"
    )
    val captionOffsetY by animateFloatAsState(
        targetValue = if (showSecondaryUi) 0f else 10f,
        animationSpec = tween(durationMillis = 360, delayMillis = if (showSecondaryUi && startedInIntro) 30 else 0, easing = EaseOutExpo),
        label = "captionOffsetY"
    )

    val actionPairAlpha by animateFloatAsState(
        targetValue = if (showSecondaryUi) 1f else 0f,
        animationSpec = tween(durationMillis = 400, delayMillis = if (showSecondaryUi && startedInIntro) 70 else 0, easing = EaseOutExpo),
        label = "actionPairAlpha"
    )
    val actionPairOffsetY by animateFloatAsState(
        targetValue = if (showSecondaryUi) 0f else 16f,
        animationSpec = tween(durationMillis = 400, delayMillis = if (showSecondaryUi && startedInIntro) 70 else 0, easing = EaseOutExpo),
        label = "actionPairOffsetY"
    )

    val remindersAlpha by animateFloatAsState(
        targetValue = if (showSecondaryUi) 1f else 0f,
        animationSpec = tween(durationMillis = 400, delayMillis = if (showSecondaryUi && startedInIntro) 120 else 0, easing = EaseOutExpo),
        label = "remindersAlpha"
    )
    val remindersOffsetY by animateFloatAsState(
        targetValue = if (showSecondaryUi) 0f else 16f,
        animationSpec = tween(durationMillis = 400, delayMillis = if (showSecondaryUi && startedInIntro) 120 else 0, easing = EaseOutExpo),
        label = "remindersOffsetY"
    )

    val promptsAlpha by animateFloatAsState(
        targetValue = if (showSecondaryUi) 1f else 0f,
        animationSpec = tween(durationMillis = 420, delayMillis = if (showSecondaryUi && startedInIntro) 170 else 0, easing = EaseOutExpo),
        label = "promptsAlpha"
    )
    val promptsOffsetY by animateFloatAsState(
        targetValue = if (showSecondaryUi) 0f else 16f,
        animationSpec = tween(durationMillis = 420, delayMillis = if (showSecondaryUi && startedInIntro) 170 else 0, easing = EaseOutExpo),
        label = "promptsOffsetY"
    )

    val navBottomPadding = WindowInsets.navigationBars.asPaddingValues().calculateBottomPadding()

    LazyColumn(
        modifier = Modifier
            .fillMaxSize()
            .testTag("home_hub_list"),
        contentPadding = PaddingValues(
            start = 16.dp,
            end = 16.dp,
            top = if (liveState.isActive) 6.dp else 10.dp,
            bottom = 128.dp + navBottomPadding
        ),
        horizontalAlignment = Alignment.CenterHorizontally,
        verticalArrangement = Arrangement.spacedBy(if (liveState.isActive) 10.dp else 12.dp)
    ) {
        // 1. Top Utility Strip (Hidden during Stage 1 & 2, glides down cleanly at Stage 3)
        item(key = "all_time_voice_pill_row") {
            Column(
                modifier = Modifier
                    .fillMaxWidth()
                    .widthIn(max = 448.dp)
                    .graphicsLayer {
                        alpha = topPillsAlpha
                        translationY = topPillsOffsetY.dp.toPx()
                    },
                horizontalAlignment = Alignment.CenterHorizontally,
                verticalArrangement = Arrangement.spacedBy(10.dp)
            ) {
                Row(
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(10.dp)
                ) {
                    val isAllTimeActive = settings.allTimeBgVoice
                    val isLiveMuted = liveState.isActive && liveState.isMuted
                    val isConnectingLive = isAllTimeActive &&
                        (liveState.connectionState == LiveConnectionState.CONNECTING ||
                            liveState.connectionState == LiveConnectionState.RECONNECTING)

                    ClayButtonContainer(
                        modifier = Modifier
                            .heightIn(min = 48.dp)
                            .testTag("home_all_time_voice_button"),
                        tone = when {
                            isLiveMuted -> ClayTone.PRIMARY
                            isAllTimeActive -> ClayTone.TEAL
                            else -> ClayTone.SOFT
                        },
                        cornerRadius = 24.dp,
                        enforceMinTouchTarget = true,
                        enabled = showSecondaryUi,
                        onClick = onToggleAllTimeVoice
                    ) {
                        Row(
                            modifier = Modifier.padding(horizontal = 16.dp),
                            verticalAlignment = Alignment.CenterVertically,
                            horizontalArrangement = Arrangement.spacedBy(8.dp)
                        ) {
                            Icon(
                                imageVector = when {
                                    isConnectingLive -> Icons.Filled.Sensors
                                    isLiveMuted -> Icons.Outlined.MicOff
                                    isAllTimeActive -> Icons.Filled.Mic
                                    else -> Icons.Outlined.MicOff
                                },
                                contentDescription = null,
                                tint = if (isAllTimeActive || isLiveMuted) Color.White else palette.ink,
                                modifier = Modifier.size(16.dp)
                            )
                            Text(
                                text = when {
                                    isConnectingLive -> "Connecting Live Voice..."
                                    isLiveMuted -> "Live Voice Muted"
                                    isAllTimeActive -> "All-Time Voice Active"
                                    else -> "Enable All-Time Voice"
                                },
                                style = MaterialTheme.typography.labelLarge.copy(
                                    fontSize = 13.sp,
                                    fontWeight = FontWeight.SemiBold
                                ),
                                color = if (isAllTimeActive || isLiveMuted) Color.White else palette.ink,
                                maxLines = 1
                            )
                        }
                    }

                    if (liveState.isActive) {
                        ClayButtonContainer(
                            modifier = Modifier
                                .size(48.dp)
                                .testTag("home_live_mute_toggle_button"),
                            tone = if (liveState.isMuted) ClayTone.PRIMARY else ClayTone.SOFT,
                            cornerRadius = 24.dp,
                            enforceMinTouchTarget = true,
                            enabled = showSecondaryUi,
                            onClick = onToggleLiveMute
                        ) {
                            Icon(
                                imageVector = if (liveState.isMuted) Icons.Outlined.MicOff else Icons.Filled.Mic,
                                contentDescription = if (liveState.isMuted) "Unmute microphone" else "Mute microphone",
                                tint = if (liveState.isMuted) Color.White else palette.ink,
                                modifier = Modifier.size(19.dp)
                            )
                        }
                    }
                }

                // Compact Inline Status Pill (API Key missing OR Permissions nudge)
                if (!settings.hasGeminiApiKey) {
                    ClayButtonContainer(
                        modifier = Modifier
                            .height(36.dp)
                            .testTag("setup_api_key_button"),
                        tone = ClayTone.SOFT,
                        cornerRadius = 18.dp,
                        enforceMinTouchTarget = false,
                        enabled = showSecondaryUi,
                        onClick = { onOpenSheet(ActiveModalSheet.SETTINGS) }
                    ) {
                        Row(
                            modifier = Modifier.padding(horizontal = 14.dp),
                            verticalAlignment = Alignment.CenterVertically,
                            horizontalArrangement = Arrangement.spacedBy(7.dp)
                        ) {
                            LucideKeyRoundVector(
                                size = 14.dp,
                                tint = palette.terracottaAccentText
                            )
                            Text(
                                text = "Add API key in Settings",
                                style = MaterialTheme.typography.labelLarge.copy(
                                    fontSize = 12.sp,
                                    fontWeight = FontWeight.Medium
                                ),
                                color = palette.ink,
                                maxLines = 1,
                                overflow = TextOverflow.Ellipsis
                            )
                            Icon(
                                imageVector = Icons.AutoMirrored.Filled.KeyboardArrowRight,
                                contentDescription = null,
                                tint = palette.inkMuted,
                                modifier = Modifier.size(15.dp)
                            )
                        }
                    }
                } else {
                    val homeLifecycleOwner = androidx.lifecycle.compose.LocalLifecycleOwner.current
                    var setupRefreshTick by remember { mutableIntStateOf(0) }
                    DisposableEffect(homeLifecycleOwner) {
                        val obs = androidx.lifecycle.LifecycleEventObserver { _, event ->
                            if (event == androidx.lifecycle.Lifecycle.Event.ON_RESUME) {
                                setupRefreshTick++
                            }
                        }
                        homeLifecycleOwner.lifecycle.addObserver(obs)
                        onDispose { homeLifecycleOwner.lifecycle.removeObserver(obs) }
                    }
                    val assistantRoleLauncher = androidx.activity.compose.rememberLauncherForActivityResult(
                        contract = androidx.activity.result.contract.ActivityResultContracts.StartActivityForResult()
                    ) {
                        setupRefreshTick++
                    }
                    var quickSetupDismissed by remember(context) {
                        mutableStateOf(
                            com.jarvis.assistant.voice.JovinVoiceInteractionService.isQuickSetupDismissed(context)
                        )
                    }
                    val hasMicPermission = remember(context, permissions, setupRefreshTick) {
                        androidx.core.content.ContextCompat.checkSelfPermission(
                            context,
                            android.Manifest.permission.RECORD_AUDIO
                        ) == android.content.pm.PackageManager.PERMISSION_GRANTED
                    }
                    val isDefaultAssistant = remember(context, permissions, setupRefreshTick) {
                        com.jarvis.assistant.voice.JovinVoiceInteractionService.isDefaultAssistant(context)
                    }
                    val batteryUnrestricted = remember(context, permissions, setupRefreshTick) {
                        permissions.batteryOptimizationIgnored || runCatching {
                            val pm = context.getSystemService(android.content.Context.POWER_SERVICE) as? android.os.PowerManager
                            pm?.isIgnoringBatteryOptimizations(context.packageName) == true
                        }.getOrDefault(false)
                    }
                    val a11yReady = remember(context, permissions, setupRefreshTick) {
                        permissions.accessibilityEnabled ||
                            com.jarvis.assistant.JarvisAccessibilityService.isConnected(context)
                    }
                    val setupItems = buildList {
                        if (!hasMicPermission) {
                            add("Microphone" to { onOpenSheet(ActiveModalSheet.SETTINGS) })
                        }
                        if (!a11yReady) {
                            add("Screen Control" to {
                                runCatching {
                                    context.startActivity(
                                        android.content.Intent(android.provider.Settings.ACTION_ACCESSIBILITY_SETTINGS)
                                            .addFlags(android.content.Intent.FLAG_ACTIVITY_NEW_TASK)
                                    )
                                }.onFailure { onOpenSheet(ActiveModalSheet.SETTINGS) }
                                Unit
                            })
                        }
                        if (!isDefaultAssistant) {
                            add("Power-Button Assistant" to {
                                val opened = com.jarvis.assistant.voice.JovinVoiceInteractionService
                                    .openDefaultAssistantSettings(
                                        context = context,
                                        roleRequestLauncher = { roleIntent -> assistantRoleLauncher.launch(roleIntent) }
                                    )
                                if (!opened) onOpenSheet(ActiveModalSheet.SETTINGS)
                            })
                        }
                        if (!batteryUnrestricted) {
                            add("Unrestricted Battery" to {
                                runCatching {
                                    context.startActivity(
                                        android.content.Intent(
                                            android.provider.Settings.ACTION_REQUEST_IGNORE_BATTERY_OPTIMIZATIONS,
                                            android.net.Uri.parse("package:${context.packageName}")
                                        ).addFlags(android.content.Intent.FLAG_ACTIVITY_NEW_TASK)
                                    )
                                }.onFailure { onOpenSheet(ActiveModalSheet.SETTINGS) }
                                Unit
                            })
                        }
                    }
                    if (!quickSetupDismissed && setupItems.isNotEmpty()) {
                        Column(
                            modifier = Modifier
                                .fillMaxWidth()
                                .widthIn(max = 390.dp)
                                .claySurface(palette, cornerRadius = 18.dp, elevationDp = 2.dp)
                                .padding(start = 13.dp, end = 4.dp, top = 4.dp, bottom = 8.dp)
                                .testTag("home_guided_setup_card"),
                            verticalArrangement = Arrangement.spacedBy(2.dp)
                        ) {
                            Row(
                                modifier = Modifier.fillMaxWidth(),
                                verticalAlignment = Alignment.CenterVertically,
                                horizontalArrangement = Arrangement.SpaceBetween
                            ) {
                                Row(
                                    verticalAlignment = Alignment.CenterVertically,
                                    horizontalArrangement = Arrangement.spacedBy(6.dp)
                                ) {
                                    LucideShieldCheckVector(
                                        size = 13.dp,
                                        tint = palette.terracottaAccentText
                                    )
                                    Text(
                                        text = "Quick setup (${setupItems.size} left)",
                                        style = MaterialTheme.typography.labelMedium.copy(
                                            fontSize = 12.sp,
                                            fontWeight = FontWeight.SemiBold
                                        ),
                                        color = palette.ink
                                    )
                                }
                                IconButton(
                                    onClick = {
                                        quickSetupDismissed = true
                                        com.jarvis.assistant.voice.JovinVoiceInteractionService
                                            .setQuickSetupDismissed(context, true)
                                    },
                                    modifier = Modifier
                                        .size(48.dp)
                                        .testTag("home_guided_setup_dismiss_button")
                                ) {
                                    Icon(
                                        imageVector = Icons.Filled.Close,
                                        contentDescription = "Dismiss quick setup",
                                        tint = palette.inkMuted,
                                        modifier = Modifier.size(16.dp)
                                    )
                                }
                            }
                            androidx.compose.foundation.layout.FlowRow(
                                modifier = Modifier.padding(end = 9.dp),
                                horizontalArrangement = Arrangement.spacedBy(6.dp),
                                verticalArrangement = Arrangement.spacedBy(2.dp)
                            ) {
                                setupItems.forEach { (label, action) ->
                                    ClayButtonContainer(
                                        modifier = Modifier
                                            .minimumInteractiveComponentSize()
                                            .height(30.dp),
                                        tone = ClayTone.SOFT,
                                        cornerRadius = 12.dp,
                                        enforceMinTouchTarget = false,
                                        enabled = showSecondaryUi,
                                        onClick = action
                                    ) {
                                        Row(
                                            modifier = Modifier.padding(horizontal = 10.dp),
                                            verticalAlignment = Alignment.CenterVertically,
                                            horizontalArrangement = Arrangement.spacedBy(4.dp)
                                        ) {
                                            Text(
                                                text = label,
                                                style = MaterialTheme.typography.labelSmall.copy(
                                                    fontSize = 11.5.sp,
                                                    fontWeight = FontWeight.Medium
                                                ),
                                                color = palette.terracottaAccentText,
                                                maxLines = 1
                                            )
                                            Icon(
                                                imageVector = Icons.AutoMirrored.Filled.KeyboardArrowRight,
                                                contentDescription = "Enable $label",
                                                tint = palette.terracottaAccentText.copy(alpha = 0.72f),
                                                modifier = Modifier.size(13.dp)
                                            )
                                        }
                                    }
                                }
                            }
                        }
                    }
                }
            }
        }

        // 2. Ultra-Light Local Clock Greeting Header (zero synthetic mood engine / background polling)
        item(key = "greeting_header") {
            val localHour = remember { java.util.Calendar.getInstance().get(java.util.Calendar.HOUR_OF_DAY) }
            val homeHeadline = remember(localHour, userName, settings.language) {
                val trimmedName = userName.trim()
                if (trimmedName.isEmpty()) {
                    "Welcome back"
                } else {
                    val base = when (settings.language) {
                        com.jarvis.assistant.data.AssistantLanguage.ENGLISH -> when (localHour) {
                            in 5..11 -> "Good morning"
                            in 12..16 -> "Good afternoon"
                            in 17..21 -> "Good evening"
                            else -> "Welcome back"
                        }
                        com.jarvis.assistant.data.AssistantLanguage.BENGLISH -> when (localHour) {
                            in 5..11 -> "Suprobhat"
                            in 12..16 -> "Shubho dupur"
                            in 17..21 -> "Shubho shondha"
                            else -> "Ki khobor"
                        }
                        com.jarvis.assistant.data.AssistantLanguage.HINGLISH -> when (localHour) {
                            in 5..11 -> "Good morning"
                            in 12..16 -> "Hello"
                            in 17..21 -> "Good evening"
                            else -> "Welcome back"
                        }
                    }
                    "$base, $trimmedName"
                }
            }
            val homeSubtitle = remember(companionStatus.connected, unbriefedAutoReplySummary.totalCount, nextReminderLabel) {
                when {
                    unbriefedAutoReplySummary.totalCount > 0 ->
                        "${unbriefedAutoReplySummary.totalCount} auto-reply update${if (unbriefedAutoReplySummary.totalCount == 1) "" else "s"} ready"
                    !nextReminderLabel.isNullOrBlank() -> "Next: $nextReminderLabel"
                    companionStatus.connected -> "Phone & PC ready"
                    else -> "Tap the orb to talk"
                }
            }
            LaunchedEffect(settings.languageMode, settings.language) {
                com.jarvis.assistant.hyperawareness.LanguageSoulEngine.configureFromSettings(
                    mode = settings.languageMode,
                    fallbackLanguage = settings.language
                )
            }

            Column(
                modifier = Modifier
                    .fillMaxWidth()
                    .padding(top = 2.dp)
                    .graphicsLayer {
                        alpha = greetingAlpha.value
                        translationY = (focusStageOffsetY + greetingOffsetY.value.dp).toPx()
                    },
                horizontalAlignment = Alignment.CenterHorizontally,
                verticalArrangement = Arrangement.spacedBy(5.dp)
            ) {
                Text(
                    text = homeHeadline,
                    style = MaterialTheme.typography.headlineMedium.copy(
                        fontSize = 26.sp,
                        fontWeight = FontWeight.Bold,
                        letterSpacing = (-0.5).sp
                    ),
                    color = palette.ink,
                    textAlign = TextAlign.Center,
                    modifier = Modifier.testTag("home_greeting_headline")
                )

                val subtitleText = when {
                    isIntroBoot -> "Calibrating voice & memory..."
                    isIntroActive -> homeSubtitle
                    liveState.connectionState.isTerminalError -> {
                        com.jarvis.assistant.data.JarvisWhiteLabelFormatter
                            .sanitizeUserFacingError(liveState.errorMessage)
                            .ifBlank { "Tap Settings to configure API key" }
                    }
                    liveState.connectionState == LiveConnectionState.CONNECTING -> "Connecting background Live Voice..."
                    liveState.connectionState == LiveConnectionState.RECONNECTING -> {
                        "Reconnecting (${liveState.reconnectAttempt.coerceAtLeast(1)}/${liveState.reconnectMaxAttempts})..."
                    }
                    liveState.connectionState == LiveConnectionState.SPEAKING -> "Speaking..."
                    liveState.isActive && liveState.isMuted -> "Live Voice muted — tap orb to unmute"
                    liveState.connectionState == LiveConnectionState.LISTENING -> "Listening to your voice"
                    liveState.connectionState == LiveConnectionState.THINKING -> {
                        liveState.activeToolStatus.ifBlank { "Thinking..." }
                    }
                    else -> homeSubtitle
                }

                val subtitleColor = when {
                    !isIntroActive && liveState.connectionState.isTerminalError -> palette.terracottaAccentText
                    !isIntroActive && (liveState.connectionState == LiveConnectionState.SPEAKING ||
                        liveState.connectionState == LiveConnectionState.THINKING) -> palette.tealAccentText
                    else -> palette.inkMuted
                }

                val introDotColor by animateColorAsState(
                    targetValue = if (isIntroBoot) {
                        Color(0xFFDC5537)
                    } else if (palette.isDark) {
                        Color(0xFF63BEB9)
                    } else {
                        Color(0xFF2C6769)
                    },
                    animationSpec = tween(durationMillis = 280),
                    label = "introStatusDotColor"
                )

                AnimatedContent(
                    targetState = Triple(subtitleText, isIntroActive, isIntroBoot),
                    transitionSpec = {
                        (fadeIn(tween(180, easing = EaseOutExpo)) +
                            slideInVertically(tween(180, easing = EaseOutExpo)) { it / 3 }) togetherWith
                            (fadeOut(tween(140)) + slideOutVertically(tween(140)) { -it / 3 })
                    },
                    label = "homeStatusCrossfade"
                ) { (currentSubtitle, showDot, _) ->
                    Row(
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.spacedBy(7.dp)
                    ) {
                        if (showDot) {
                            Box(
                                modifier = Modifier
                                    .size(6.dp)
                                    .clip(CircleShape)
                                    .background(introDotColor)
                            )
                        }
                        Text(
                            text = currentSubtitle,
                            style = MaterialTheme.typography.bodyMedium.copy(fontSize = 14.5.sp),
                            color = subtitleColor,
                            textAlign = TextAlign.Center,
                            maxLines = 2,
                            overflow = TextOverflow.Ellipsis
                        )
                    }
                }
            }
        }

        // 3. Central 3D Sculpted Clay Orb + Helper Caption
        item(key = "hero_clay_orb") {
            Column(
                modifier = Modifier
                    .fillMaxWidth()
                    .widthIn(max = 448.dp)
                    .padding(vertical = 4.dp),
                horizontalAlignment = Alignment.CenterHorizontally,
                verticalArrangement = Arrangement.spacedBy(16.dp)
            ) {
                V45ActiveCoPresencePillsBar()

                JarvisClayOrb(
                    connectionState = liveState.connectionState,
                    audioLevelState = audioLevelState,
                    onClick = onOrbTap,
                    modifier = Modifier.graphicsLayer {
                        translationY = focusStageOffsetY.toPx()
                    },
                    size = 196.dp,
                    bootIntroPhase = bootIntroPhase,
                    isMuted = liveState.isMuted,
                    affectiveState = affectiveState,
                    bioClockPhase = com.jarvis.assistant.hyperawareness.BioClockPhase.SHARP_DAY,
                    bondStage = bondStage
                )

                Text(
                    text = "Swipe left for keyboard chat, or launch a live session below",
                    style = MaterialTheme.typography.bodySmall.copy(fontSize = 12.5.sp),
                    color = palette.inkMuted,
                    textAlign = TextAlign.Center,
                    modifier = Modifier.graphicsLayer {
                        alpha = captionAlpha
                        translationY = captionOffsetY.dp.toPx()
                    }
                )
            }
        }

        // Purged canned Proactive briefing/whisper cards from Home.

        // 3b. Single Unified Conversation / Live CC Card:
        // Shows real-time streaming Live Voice CC when a live voice turn is actively running,
        // or the most recent conversation turn (Chat / Voice / Call / Camera) when idle — never two separate cards.
        val isLiveCcStreaming = liveState.isActive &&
            (liveState.liveUserTranscript.isNotBlank() || liveState.liveAssistantTranscript.isNotBlank())
        val hasUnifiedCard = showSecondaryUi && (isLiveCcStreaming || latestReplySession != null)

        if (hasUnifiedCard) {
            item(key = "home_latest_reply_card") {
                val modeIcon = when {
                    isLiveCcStreaming && liveState.cameraVisionActive -> Icons.Outlined.PhotoCamera
                    isLiveCcStreaming -> Icons.Filled.Mic
                    latestReplySession != null -> when (latestReplySession.mode) {
                        ChatSessionMode.VOICE -> Icons.Filled.Mic
                        ChatSessionMode.LIVE_CALL -> Icons.Outlined.Call
                        ChatSessionMode.LIVE_VISION -> Icons.Outlined.PhotoCamera
                        ChatSessionMode.CHAT -> Icons.Outlined.ChatBubbleOutline
                    }
                    else -> Icons.Filled.Mic
                }
                val badgeLabel = if (isLiveCcStreaming) "LIVE CONVERSATION" else "LATEST REPLY"
                val badgeTint = if (isLiveCcStreaming) palette.tealAccentText else palette.terracottaAccentText
                val relativeTime = if (isLiveCcStreaming) {
                    "Live now"
                } else {
                    remember(latestReplySession?.updatedAtMs) {
                        latestReplySession?.let {
                            SessionTitleGenerator.formatRelativeTimestamp(it.updatedAtMs)
                        }.orEmpty()
                    }
                }
                val primaryHeading = if (isLiveCcStreaming) {
                    liveState.liveUserTranscript.ifBlank {
                        latestReplySession?.title ?: "Listening..."
                    }
                } else {
                    latestReplySession?.title.orEmpty()
                }
                val secondaryPreview = if (isLiveCcStreaming) {
                    liveState.liveAssistantTranscript.ifBlank {
                        latestReplySession?.lastMessagePreview.orEmpty()
                    }
                } else {
                    latestReplySession?.lastMessagePreview.orEmpty()
                }

                Row(
                    modifier = Modifier
                        .fillMaxWidth()
                        .widthIn(max = 448.dp)
                        .claySurface(palette, cornerRadius = 22.dp)
                        .clip(RoundedCornerShape(22.dp))
                        .testTag("home_latest_reply_card")
                        .clayTactileClickable(cornerRadius = 22.dp) {
                            if (latestReplySession != null) {
                                onOpenSession(latestReplySession.id)
                            } else if (isLiveCcStreaming) {
                                onSelectTab(if (liveState.cameraVisionActive) MainTab.CAMERA else MainTab.CALL)
                            }
                        }
                        .padding(horizontal = 15.dp, vertical = 13.dp),
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(12.dp)
                ) {
                    Box(
                        modifier = Modifier
                            .size(40.dp)
                            .clayIconTile(palette, tone = ClayTone.SOFT, cornerRadius = 13.dp),
                        contentAlignment = Alignment.Center
                    ) {
                        Icon(
                            imageVector = modeIcon,
                            contentDescription = latestReplySession?.mode?.label ?: "Live conversation",
                            tint = badgeTint,
                            modifier = Modifier.size(18.dp)
                        )
                    }
                    Column(
                        modifier = Modifier.weight(1f),
                        verticalArrangement = Arrangement.spacedBy(2.dp)
                    ) {
                        Row(
                            modifier = Modifier.fillMaxWidth(),
                            verticalAlignment = Alignment.CenterVertically,
                            horizontalArrangement = Arrangement.SpaceBetween
                        ) {
                            Text(
                                text = badgeLabel,
                                fontFamily = JetBrainsMonoFontFamily,
                                fontSize = 10.sp,
                                fontWeight = FontWeight.SemiBold,
                                letterSpacing = 0.8.sp,
                                color = badgeTint
                            )
                            if (relativeTime.isNotBlank()) {
                                Text(
                                    text = relativeTime,
                                    fontFamily = JetBrainsMonoFontFamily,
                                    fontSize = 10.sp,
                                    color = if (isLiveCcStreaming) palette.tealAccentText else palette.inkMuted
                                )
                            }
                        }
                        if (primaryHeading.isNotBlank()) {
                            Text(
                                text = primaryHeading,
                                style = MaterialTheme.typography.titleSmall.copy(fontWeight = FontWeight.SemiBold),
                                color = palette.ink,
                                maxLines = 1,
                                overflow = TextOverflow.Ellipsis
                            )
                        }
                        if (secondaryPreview.isNotBlank()) {
                            Text(
                                text = secondaryPreview,
                                style = MaterialTheme.typography.bodySmall,
                                color = palette.inkSecondary,
                                maxLines = if (isLiveCcStreaming) 3 else 2,
                                overflow = TextOverflow.Ellipsis
                            )
                        }
                    }
                    Icon(
                        imageVector = Icons.AutoMirrored.Filled.KeyboardArrowRight,
                        contentDescription = "Continue conversation",
                        tint = palette.inkMuted,
                        modifier = Modifier.size(20.dp)
                    )
                }
            }
        }

        // 4. Primary Action Cards Grid (Voice Call Teal + Live Camera Soft + Reminders Soft)
        item(key = "voice_hub_action_cards") {
            Column(
                modifier = Modifier
                    .fillMaxWidth()
                    .widthIn(max = 448.dp),
                verticalArrangement = Arrangement.spacedBy(12.dp)
            ) {
                Row(
                    modifier = Modifier
                        .fillMaxWidth()
                        .graphicsLayer {
                            alpha = actionPairAlpha
                            translationY = actionPairOffsetY.dp.toPx()
                        },
                    horizontalArrangement = Arrangement.spacedBy(12.dp)
                ) {
                    // Left: Deep Teal Voice Call Card
                    ClayButtonContainer(
                        modifier = Modifier
                            .weight(1f)
                            .height(74.dp)
                            .testTag("home_card_voice_call"),
                        tone = ClayTone.TEAL,
                        cornerRadius = 22.dp,
                        enabled = showSecondaryUi,
                        hapticStyle = HapticStyle.MEDIUM,
                        onClick = { onSelectTab(MainTab.CALL) },
                        contentAlignment = Alignment.CenterStart
                    ) {
                        Row(
                            modifier = Modifier
                                .fillMaxWidth()
                                .padding(horizontal = 13.dp, vertical = 12.dp),
                            verticalAlignment = Alignment.CenterVertically,
                            horizontalArrangement = Arrangement.spacedBy(11.dp)
                        ) {
                            Box(
                                modifier = Modifier
                                    .size(38.dp)
                                    .background(Color.White.copy(alpha = 0.16f), RoundedCornerShape(12.dp)),
                                contentAlignment = Alignment.Center
                            ) {
                                Icon(
                                    imageVector = Icons.Outlined.Call,
                                    contentDescription = "Voice Call",
                                    tint = Color(0xFFFFFDF9),
                                    modifier = Modifier.size(18.dp)
                                )
                            }
                            Column(modifier = Modifier.weight(1f)) {
                                Text(
                                    text = "Voice Call",
                                    style = MaterialTheme.typography.titleMedium.copy(
                                        fontSize = 14.5.sp,
                                        fontWeight = FontWeight.SemiBold
                                    ),
                                    color = Color(0xFFFFFDF9),
                                    maxLines = 1,
                                    overflow = TextOverflow.Ellipsis
                                )
                                Text(
                                    text = if (liveState.isConnected) "Active session" else "Live audio",
                                    style = MaterialTheme.typography.bodySmall.copy(fontSize = 11.5.sp),
                                    color = Color(0xD9FFFDF9),
                                    maxLines = 1,
                                    overflow = TextOverflow.Ellipsis
                                )
                            }
                        }
                    }

                    // Right: Warm Cream Live Camera Card with inset terracotta camera badge
                    ClayButtonContainer(
                        modifier = Modifier
                            .weight(1f)
                            .height(74.dp)
                            .testTag("home_card_live_camera"),
                        tone = ClayTone.SOFT,
                        cornerRadius = 22.dp,
                        enabled = showSecondaryUi,
                        hapticStyle = HapticStyle.MEDIUM,
                        onClick = { onSelectTab(MainTab.CAMERA) },
                        contentAlignment = Alignment.CenterStart
                    ) {
                        Row(
                            modifier = Modifier
                                .fillMaxWidth()
                                .padding(horizontal = 13.dp, vertical = 12.dp),
                            verticalAlignment = Alignment.CenterVertically,
                            horizontalArrangement = Arrangement.spacedBy(11.dp)
                        ) {
                            Box(
                                modifier = Modifier
                                    .size(38.dp)
                                    .clayInset(palette, cornerRadius = 12.dp),
                                contentAlignment = Alignment.Center
                            ) {
                                Icon(
                                    imageVector = Icons.Outlined.PhotoCamera,
                                    contentDescription = "Live Camera",
                                    tint = palette.terracottaAccentText,
                                    modifier = Modifier.size(18.dp)
                                )
                            }
                            Column(modifier = Modifier.weight(1f)) {
                                Text(
                                    text = "Live Camera",
                                    style = MaterialTheme.typography.titleMedium.copy(
                                        fontSize = 14.5.sp,
                                        fontWeight = FontWeight.SemiBold
                                    ),
                                    color = palette.ink,
                                    maxLines = 1,
                                    overflow = TextOverflow.Ellipsis
                                )
                                Text(
                                    text = "Visual assist",
                                    style = MaterialTheme.typography.bodySmall.copy(fontSize = 11.5.sp),
                                    color = palette.inkMuted,
                                    maxLines = 1,
                                    overflow = TextOverflow.Ellipsis
                                )
                            }
                        }
                    }
                }

                // Full-Width Reminders Card with Terracotta Inset Bell Badge (IconReminderBell)
                ClayButtonContainer(
                    modifier = Modifier
                        .fillMaxWidth()
                        .height(72.dp)
                        .graphicsLayer {
                            alpha = remindersAlpha
                            translationY = remindersOffsetY.dp.toPx()
                        }
                        .testTag("home_card_reminders"),
                    tone = ClayTone.SOFT,
                    cornerRadius = 22.dp,
                    enabled = showSecondaryUi,
                    hapticStyle = HapticStyle.MEDIUM,
                    onClick = { onOpenSheet(ActiveModalSheet.REMINDERS) },
                    contentAlignment = Alignment.CenterStart
                ) {
                    Row(
                        modifier = Modifier
                            .fillMaxWidth()
                            .padding(horizontal = 14.dp, vertical = 12.dp),
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.SpaceBetween
                    ) {
                        Row(
                            verticalAlignment = Alignment.CenterVertically,
                            horizontalArrangement = Arrangement.spacedBy(12.dp),
                            modifier = Modifier.weight(1f)
                        ) {
                            Box(
                                modifier = Modifier
                                    .size(38.dp)
                                    .clayInset(palette, cornerRadius = 12.dp),
                                contentAlignment = Alignment.Center
                            ) {
                                IconReminderBellVector(
                                    size = 18.dp,
                                    tint = palette.terracottaAccentText,
                                    modifier = Modifier.semantics { contentDescription = "Reminders" }
                                )
                            }
                            Column(modifier = Modifier.weight(1f)) {
                                Row(
                                    verticalAlignment = Alignment.CenterVertically,
                                    horizontalArrangement = Arrangement.spacedBy(7.dp)
                                ) {
                                    Text(
                                        text = "Reminders",
                                        style = MaterialTheme.typography.titleMedium.copy(
                                            fontSize = 14.5.sp,
                                            fontWeight = FontWeight.SemiBold
                                        ),
                                        color = palette.ink,
                                        maxLines = 1,
                                        overflow = TextOverflow.Ellipsis
                                    )
                                    if (missedRemindersCount > 0) {
                                        Text(
                                            text = "$missedRemindersCount missed",
                                            style = MaterialTheme.typography.labelSmall.copy(
                                                fontFamily = JetBrainsMonoFontFamily,
                                                fontSize = 10.5.sp,
                                                fontWeight = FontWeight.SemiBold
                                            ),
                                            color = palette.terracottaAccentText
                                        )
                                    } else if (pendingRemindersCount > 0) {
                                        Text(
                                            text = "$pendingRemindersCount active",
                                            style = MaterialTheme.typography.labelSmall.copy(
                                                fontFamily = JetBrainsMonoFontFamily,
                                                fontSize = 10.5.sp,
                                                fontWeight = FontWeight.SemiBold
                                            ),
                                            color = palette.tealAccentText
                                        )
                                    }
                                }
                                Text(
                                    text = nextReminderLabel?.takeIf { it.isNotBlank() }
                                        ?: "Scheduled alerts & alarms",
                                    style = MaterialTheme.typography.bodySmall.copy(fontSize = 11.5.sp),
                                    color = palette.inkMuted,
                                    maxLines = 1,
                                    overflow = TextOverflow.Ellipsis
                                )
                            }
                        }

                        Row(
                            verticalAlignment = Alignment.CenterVertically,
                            horizontalArrangement = Arrangement.spacedBy(6.dp)
                        ) {
                            Icon(
                                imageVector = Icons.AutoMirrored.Filled.KeyboardArrowRight,
                                contentDescription = null,
                                tint = palette.inkMuted,
                                modifier = Modifier.size(18.dp)
                            )
                        }
                    }
                }

                // Slim Frosted Liquid-Glass Auto-Reply Briefing Pill (appears only when unbriefed outcomes exist)
                AnimatedVisibility(
                    visible = showSecondaryUi && !unbriefedAutoReplySummary.isEmpty,
                    enter = fadeIn(tween(260, easing = EaseOutExpo)) +
                        slideInVertically(tween(260, easing = EaseOutExpo)) { it / 3 },
                    exit = fadeOut(tween(180)) +
                        slideOutVertically(tween(180)) { -it / 3 }
                ) {
                    val autoSent = unbriefedAutoReplySummary.autoSentCount
                    val drafts = unbriefedAutoReplySummary.draftPendingCount
                    val summaryParts = buildList {
                        if (autoSent > 0) add(if (autoSent == 1) "1 reply sent" else "$autoSent replies sent")
                        if (drafts > 0) add(if (drafts == 1) "1 draft pending" else "$drafts drafts pending")
                    }
                    val pillText = if (summaryParts.isNotEmpty()) {
                        "Auto-Reply: ${summaryParts.joinToString(" · ")}"
                    } else {
                        "Auto-Reply: ${unbriefedAutoReplySummary.totalCount} handled"
                    }
                    val indicatorColor = if (autoSent > 0) palette.tealAccentText else palette.terracottaAccentText

                    Row(
                        modifier = Modifier
                            .fillMaxWidth()
                            .heightIn(min = 48.dp)
                            .claySurface(palette, cornerRadius = 18.dp, elevationDp = 3.dp)
                            .clip(RoundedCornerShape(18.dp))
                            .testTag("home_autoreply_briefing_pill")
                            .clayTactileClickable(
                                enabled = showSecondaryUi,
                                cornerRadius = 18.dp,
                                onClick = onOpenAutoReplyMsgs
                            )
                            .padding(horizontal = 14.dp, vertical = 10.dp),
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.spacedBy(10.dp)
                    ) {
                        Box(
                            modifier = Modifier
                                .size(8.dp)
                                .clip(CircleShape)
                                .background(indicatorColor)
                        )
                        Text(
                            text = pillText,
                            style = MaterialTheme.typography.labelLarge.copy(
                                fontSize = 13.sp,
                                fontWeight = FontWeight.SemiBold
                            ),
                            color = palette.ink,
                            maxLines = 1,
                            overflow = TextOverflow.Ellipsis,
                            modifier = Modifier.weight(1f)
                        )
                        Icon(
                            imageVector = Icons.AutoMirrored.Filled.KeyboardArrowRight,
                            contentDescription = "View Auto-Reply activity log",
                            tint = palette.inkMuted,
                            modifier = Modifier.size(18.dp)
                        )
                    }
                }
            }
        }

        // 5. Clean Footer Link to Full Conversation (3 canned starter shortcut cards removed)
        item(key = "home_open_conversation_footer") {
            Column(
                modifier = Modifier
                    .fillMaxWidth()
                    .widthIn(max = 448.dp)
                    .graphicsLayer {
                        alpha = promptsAlpha
                        translationY = promptsOffsetY.dp.toPx()
                    },
                horizontalAlignment = Alignment.CenterHorizontally,
                verticalArrangement = Arrangement.spacedBy(12.dp)
            ) {
                // Subtle "Open full conversation" link row
                Row(
                    modifier = Modifier
                        .clip(RoundedCornerShape(14.dp))
                        .clayTactileClickable(
                            enabled = showSecondaryUi,
                            cornerRadius = 14.dp,
                            onClick = { onSelectTab(MainTab.CHAT) }
                        )
                        .padding(horizontal = 14.dp, vertical = 6.dp),
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(6.dp)
                ) {
                    Icon(
                        imageVector = Icons.Outlined.ChatBubbleOutline,
                        contentDescription = null,
                        tint = palette.inkMuted,
                        modifier = Modifier.size(14.dp)
                    )
                    Text(
                        text = "Open full conversation",
                        style = MaterialTheme.typography.bodySmall.copy(
                            fontSize = 12.5.sp,
                            fontWeight = FontWeight.Medium
                        ),
                        color = palette.inkMuted
                    )
                    Icon(
                        imageVector = Icons.AutoMirrored.Filled.KeyboardArrowRight,
                        contentDescription = null,
                        tint = palette.inkMuted,
                        modifier = Modifier.size(15.dp)
                    )
                }
                Spacer(
                    modifier = Modifier
                        .height(104.dp)
                        .navigationBarsPadding()
                )
            }
        }
    }
}
