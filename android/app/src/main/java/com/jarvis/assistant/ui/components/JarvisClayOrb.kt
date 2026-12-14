package com.jarvis.assistant.ui.components

import android.content.Context
import android.graphics.Paint as AndroidPaint
import android.os.PowerManager
import androidx.compose.animation.AnimatedContent
import androidx.compose.animation.animateColorAsState
import androidx.compose.animation.core.Animatable
import androidx.compose.animation.core.FastOutSlowInEasing
import androidx.compose.animation.core.RepeatMode
import androidx.compose.animation.core.Spring
import androidx.compose.animation.core.animateFloat
import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.animation.core.infiniteRepeatable
import androidx.compose.animation.core.rememberInfiniteTransition
import androidx.compose.animation.core.spring
import androidx.compose.animation.core.tween
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.animation.scaleIn
import androidx.compose.animation.scaleOut
import androidx.compose.animation.togetherWith
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.clickable
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.interaction.collectIsPressedAsState
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.outlined.Mic
import androidx.compose.material.icons.outlined.MicOff
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.State
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.geometry.CornerRadius
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.Path
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.graphics.drawscope.clipPath
import androidx.compose.ui.graphics.drawscope.drawIntoCanvas
import androidx.compose.ui.graphics.drawscope.rotate
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.graphics.nativeCanvas
import androidx.compose.ui.graphics.toArgb
import androidx.compose.ui.platform.LocalContext
import androidx.lifecycle.compose.LocalLifecycleOwner
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.LifecycleEventObserver
import com.jarvis.assistant.data.LiveConnectionState
import com.jarvis.assistant.hyperawareness.AfterglowTag
import com.jarvis.assistant.hyperawareness.BioClockPhase
import com.jarvis.assistant.hyperawareness.BondStage
import com.jarvis.assistant.hyperawareness.DominantInternalDrive
import com.jarvis.assistant.hyperawareness.EmotionalMomentumState
import com.jarvis.assistant.hyperawareness.JarvisAffectiveStateRecord
import com.jarvis.assistant.ui.theme.HapticStyle
import com.jarvis.assistant.ui.theme.JarvisHaptics
import com.jarvis.assistant.ui.theme.JarvisMarkIcon
import com.jarvis.assistant.ui.theme.JarvisTheme
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlin.math.PI
import kotlin.math.roundToInt
import kotlin.math.sin

private val orbShadowPaint = AndroidPaint(AndroidPaint.ANTI_ALIAS_FLAG).apply {
    style = AndroidPaint.Style.FILL
}

/**
 * Signature 3D Sculpted Clay Voice Orb matching the original Web app & reference screenshots 1:1:
 * - Cold-launch Boot Intro:
 *   - Stage 1 (BOOT): Cradle springs 0.86->1.0, sphere springs 0.76->1.0, hairline teal calibration
 *     arc sweeps 0..360 deg along inner cradle rim, diagonal specular sheen sweeps across sphere,
 *     core displays concentric white JarvisMarkIcon + "JARVIS".
 *   - Stage 2 (LOCK): Core smoothly morphs to Mic + "Tap to Speak" while 2 staggered coral/terracotta
 *     sonar ripple rings expand outward (1.0x -> 1.55x) and dissolve cleanly into the canvas.
 * - Live States:
 *   - Idle: Terracotta 3D sphere + white Mic + "Tap to Speak"
 *   - Listening: Crimson 3D sphere + teal-rimmed cradle + 5 live RMS white bars + "Listening"
 *   - Connecting / Thinking / Speaking: Deep Teal 3D sphere + 3 pulsing dots / waveform
 *   - Live Voice Call (`equalizerOnlyMode`): Large 228dp sphere with 8 centered white equalizer bars
 */
enum class LivingOrbMoodPreset(val auraColor: Color, val rimGlowColor: Color) {
    BASELINE_TERRACOTTA(Color(0xFFD96A43), Color(0xFFFFE5D4)),
    JOY_PRIDE_AMBER(Color(0xFFF2A93B), Color(0xFFFFF2C2)),
    MILD_HURT_SLATE(Color(0xFF6B7BA4), Color(0xFFD7E0F5)),
    DEEP_EMPATHY_CYAN(Color(0xFF4CA9B0), Color(0xFFD2F5F7)),
    SASSY_CHAOS_CORAL(Color(0xFFE9564E), Color(0xFFFFD6D1)),
    AMBIENT_CALM_TEAL_AMBER(Color(0xFF2F7E82), Color(0xFFF5D5A3))
}

fun resolveLivingOrbMoodPreset(
    affectiveState: JarvisAffectiveStateRecord?,
    bioClockPhase: BioClockPhase = BioClockPhase.SHARP_DAY,
    nowMs: Long = System.currentTimeMillis(),
    ambientCalmAuraActive: Boolean = false
): LivingOrbMoodPreset {
    if (ambientCalmAuraActive) {
        return LivingOrbMoodPreset.AMBIENT_CALM_TEAL_AMBER
    }
    val state = affectiveState ?: return when (bioClockPhase) {
        BioClockPhase.LATE_NIGHT_SOFT -> LivingOrbMoodPreset.DEEP_EMPATHY_CYAN
        else -> LivingOrbMoodPreset.BASELINE_TERRACOTTA
    }
    val afterglow = state.activeAfterglowAt(nowMs)
    return when {
        state.dominantDrive == DominantInternalDrive.DEEP_EMPATHY ||
            afterglow == AfterglowTag.DEEP_BOND ||
            afterglow == AfterglowTag.QUIET_CARE ||
            bioClockPhase == BioClockPhase.LATE_NIGHT_SOFT -> LivingOrbMoodPreset.DEEP_EMPATHY_CYAN

        state.dominantDrive == DominantInternalDrive.PRIDE_HYPE ||
            afterglow == AfterglowTag.PRIDE_WARMTH ||
            state.valence >= 80f -> LivingOrbMoodPreset.JOY_PRIDE_AMBER

        state.hurtScore >= 25f -> LivingOrbMoodPreset.MILD_HURT_SLATE

        state.momentumState == EmotionalMomentumState.BANTER_COMBO ||
            afterglow == AfterglowTag.PLAYFUL_BUZZ ||
            state.arousal >= 74f -> LivingOrbMoodPreset.SASSY_CHAOS_CORAL

        else -> LivingOrbMoodPreset.BASELINE_TERRACOTTA
    }
}

/**
 * Thermal & Battery Guard: pauses ambient Living Orb animations whenever the screen is
 * backgrounded (`Lifecycle.State < STARTED`) or Android Battery Saver is active.
 */
fun shouldAnimateLivingOrb(
    lifecycleAtLeastStarted: Boolean,
    isBatterySaverOn: Boolean
): Boolean = lifecycleAtLeastStarted && !isBatterySaverOn

@Composable
fun JarvisClayOrb(
    connectionState: LiveConnectionState,
    audioLevelState: State<Float>,
    onClick: () -> Unit,
    modifier: Modifier = Modifier,
    size: Dp = 196.dp,
    isCalibratingIntro: Boolean = false,
    bootIntroPhase: BootIntroPhase = if (isCalibratingIntro) BootIntroPhase.BOOT else BootIntroPhase.DONE,
    equalizerOnlyMode: Boolean = false,
    isMuted: Boolean = false,
    affectiveState: JarvisAffectiveStateRecord? = null,
    bioClockPhase: BioClockPhase = BioClockPhase.SHARP_DAY,
    bondStage: BondStage = BondStage.STAGE_1_CHILL_DOST
) {
    val palette = JarvisTheme.clay
    val context = LocalContext.current
    val lifecycleOwner = LocalLifecycleOwner.current
    var isLifecycleStarted by remember {
        mutableStateOf(lifecycleOwner.lifecycle.currentState.isAtLeast(Lifecycle.State.STARTED))
    }
    DisposableEffect(lifecycleOwner) {
        val observer = LifecycleEventObserver { _, _ ->
            isLifecycleStarted = lifecycleOwner.lifecycle.currentState.isAtLeast(Lifecycle.State.STARTED)
        }
        lifecycleOwner.lifecycle.addObserver(observer)
        onDispose { lifecycleOwner.lifecycle.removeObserver(observer) }
    }
    val isBatterySaverOn = remember(context, isLifecycleStarted) {
        runCatching {
            val pm = context.getSystemService(Context.POWER_SERVICE) as? PowerManager
            pm?.isPowerSaveMode == true
        }.getOrDefault(false)
    }
    val animateAmbient = shouldAnimateLivingOrb(isLifecycleStarted, isBatterySaverOn)
    val v45AmbientCalm = com.jarvis.assistant.hyperawareness.AmbientVibeOrchestrator.currentState.calmAuraActive
    val v45QuietCoWorking = com.jarvis.assistant.hyperawareness.QuietCoWorkingMode.isActive
    val livingMoodPreset = remember(affectiveState, bioClockPhase, v45AmbientCalm, v45QuietCoWorking) {
        resolveLivingOrbMoodPreset(
            affectiveState = affectiveState,
            bioClockPhase = bioClockPhase,
            ambientCalmAuraActive = v45AmbientCalm || v45QuietCoWorking
        )
    }
    val animatedEmotionalAura by animateColorAsState(
        targetValue = livingMoodPreset.auraColor,
        animationSpec = tween(durationMillis = 650, easing = FastOutSlowInEasing),
        label = "livingOrbMoodAura"
    )
    val animatedAfterglowRim by animateColorAsState(
        targetValue = livingMoodPreset.rimGlowColor,
        animationSpec = tween(durationMillis = 650, easing = FastOutSlowInEasing),
        label = "livingOrbAfterglowRim"
    )
    val hasActiveAfterglow = remember(affectiveState) {
        affectiveState?.activeAfterglowAt(System.currentTimeMillis()) != AfterglowTag.NONE && affectiveState != null
    }
    val interactionSource = remember { MutableInteractionSource() }
    val isPressed by interactionSource.collectIsPressedAsState()
    var wasPressed by remember { mutableStateOf(false) }

    val isBootCalibrating = bootIntroPhase == BootIntroPhase.BOOT
    val isIntroActive = bootIntroPhase.isIntroActive

    LaunchedEffect(isPressed, isBootCalibrating) {
        if (!isBootCalibrating && isPressed && !wasPressed) {
            JarvisHaptics.perform(context, HapticStyle.PRESS_DOWN)
        }
        wasPressed = isPressed
    }

    val isListening = !isIntroActive && (
        connectionState == LiveConnectionState.LISTENING ||
            connectionState == LiveConnectionState.CONNECTED ||
            connectionState == LiveConnectionState.OFFLINE_FALLBACK
        )
    val isSpeaking = !isIntroActive && connectionState == LiveConnectionState.SPEAKING
    val isThinking = !isIntroActive && (
        connectionState == LiveConnectionState.THINKING ||
            connectionState == LiveConnectionState.CONNECTING ||
            connectionState == LiveConnectionState.RECONNECTING
        )
    val isMutedIdle = !isIntroActive && isMuted && isListening && !isSpeaking && !isThinking

    // Cold-launch entrance & calibration choreography animatables
    val startedInBoot = bootIntroPhase != BootIntroPhase.DONE
    val cradleScale = remember { Animatable(if (bootIntroPhase == BootIntroPhase.BOOT) 0.86f else 1f) }
    val cradleAlpha = remember { Animatable(if (bootIntroPhase == BootIntroPhase.BOOT) 0f else 1f) }
    val sphereIntroScale = remember { Animatable(if (bootIntroPhase == BootIntroPhase.BOOT) 0.76f else 1f) }
    val sphereIntroOffsetY = remember { Animatable(if (bootIntroPhase == BootIntroPhase.BOOT) 4f else 0f) }
    val calibrationSweep = remember { Animatable(0f) }
    val calibrationAlpha = remember { Animatable(if (bootIntroPhase == BootIntroPhase.BOOT) 0.85f else 0f) }
    val specularSweep = remember { Animatable(-1.4f) }
    val specularAlpha = remember { Animatable(0f) }
    val sonarRipple1 = remember { Animatable(0f) }
    val sonarRipple2 = remember { Animatable(0f) }

    // Stage 1: Boot wake-up entrance, teal calibration arc sweep, and diagonal specular sheen pass
    LaunchedEffect(bootIntroPhase == BootIntroPhase.BOOT) {
        if (bootIntroPhase != BootIntroPhase.BOOT) return@LaunchedEffect
        cradleScale.snapTo(0.86f)
        cradleAlpha.snapTo(0f)
        sphereIntroScale.snapTo(0.76f)
        sphereIntroOffsetY.snapTo(4f)
        calibrationSweep.snapTo(0f)
        calibrationAlpha.snapTo(0.85f)
        specularSweep.snapTo(-1.4f)
        specularAlpha.snapTo(0f)
        sonarRipple1.snapTo(0f)
        sonarRipple2.snapTo(0f)

        launch {
            cradleAlpha.animateTo(1f, tween(durationMillis = 420, easing = EaseOutExpo))
        }
        launch {
            cradleScale.animateTo(
                1f,
                spring(dampingRatio = 0.78f, stiffness = Spring.StiffnessLow)
            )
        }
        launch {
            sphereIntroScale.animateTo(
                1f,
                spring(dampingRatio = 0.74f, stiffness = Spring.StiffnessMediumLow)
            )
        }
        launch {
            sphereIntroOffsetY.animateTo(
                0f,
                spring(dampingRatio = 0.78f, stiffness = Spring.StiffnessMediumLow)
            )
        }
        // Precision hairline teal calibration arc sweeps 0 -> 360 deg over 790ms, then fades cleanly
        launch {
            calibrationSweep.animateTo(1f, tween(durationMillis = 795, easing = EaseOutExpo))
            calibrationAlpha.animateTo(0f, tween(durationMillis = 420, easing = FastOutSlowInEasing))
        }
        // Soft diagonal specular highlight sweep across terracotta sphere (delay 400ms, duration 720ms)
        launch {
            delay(400L)
            launch {
                specularSweep.animateTo(1.4f, tween(durationMillis = 720, easing = EaseOutExpo))
            }
            launch {
                specularAlpha.animateTo(0.44f, tween(durationMillis = 260, easing = FastOutSlowInEasing))
                specularAlpha.animateTo(0f, tween(durationMillis = 440, easing = FastOutSlowInEasing))
            }
        }
    }

    // Stage 2 (LOCK): Fire dual staggered coral/terracotta concentric sonar ripples
    LaunchedEffect(bootIntroPhase) {
        if (bootIntroPhase == BootIntroPhase.LOCK) {
            launch {
                sonarRipple1.snapTo(0.001f)
                sonarRipple1.animateTo(1f, tween(durationMillis = 880, easing = EaseOutExpo))
            }
            launch {
                delay(140L)
                sonarRipple2.snapTo(0.001f)
                sonarRipple2.animateTo(1f, tween(durationMillis = 880, easing = EaseOutExpo))
            }
        } else if (bootIntroPhase == BootIntroPhase.DONE) {
            cradleScale.snapTo(1f)
            cradleAlpha.snapTo(1f)
            sphereIntroScale.snapTo(1f)
            sphereIntroOffsetY.snapTo(0f)
        }
    }

    val circadianBreathMs = if (v45QuietCoWorking || v45AmbientCalm) {
        4200
    } else when (bioClockPhase) {
        BioClockPhase.LATE_NIGHT_SOFT -> 3600
        BioClockPhase.COZY_MORNING -> 3000
        BioClockPhase.SHARP_DAY -> 2600
        BioClockPhase.HIGH_ENERGY_EVENING -> 2100
    }
    val rawBreathPhase: Float
    val wavePhase: Float
    if (animateAmbient) {
        val infiniteTransition = rememberInfiniteTransition(label = "jarvisClayOrbMotion")
        val animatedBreath by infiniteTransition.animateFloat(
            initialValue = 0f,
            targetValue = 1f,
            animationSpec = infiniteRepeatable(
                animation = tween(durationMillis = circadianBreathMs, easing = FastOutSlowInEasing),
                repeatMode = RepeatMode.Reverse
            ),
            label = "orbBreathPhase"
        )
        val animatedWave by infiniteTransition.animateFloat(
            initialValue = 0f,
            targetValue = (2.0 * PI).toFloat(),
            animationSpec = infiniteRepeatable(
                animation = tween(durationMillis = 1050),
                repeatMode = RepeatMode.Restart
            ),
            label = "orbWavePhase"
        )
        // Quantize idle breathing smoothly (~28fps equivalent steps) to keep thermal/GPU budget minimal
        rawBreathPhase = if (!isListening && !isSpeaking && !isThinking) {
            (animatedBreath * 28f).roundToInt() / 28f
        } else {
            animatedBreath
        }
        wavePhase = animatedWave
    } else {
        rawBreathPhase = 0.5f
        wavePhase = 0f
    }
    val breathPhase = rawBreathPhase

    // Natural blink rhythm (3.8s-6.2s) for ultra-minimalist geometric idle eyes
    var isBlinking by remember { mutableStateOf(false) }
    LaunchedEffect(animateAmbient, isListening, isSpeaking, isThinking, isMutedIdle, isBootCalibrating) {
        val idleEyesActive = animateAmbient && !isListening && !isSpeaking && !isThinking && !isMutedIdle && !isBootCalibrating
        if (!idleEyesActive) {
            isBlinking = false
            return@LaunchedEffect
        }
        var cycle = 0
        while (true) {
            val waitMs = if (bioClockPhase == BioClockPhase.LATE_NIGHT_SOFT) 3600L else (4200L + (cycle % 3) * 850L)
            delay(waitMs)
            isBlinking = true
            delay(130L)
            isBlinking = false
            cycle++
        }
    }

    val targetScale = when {
        isPressed && !isBootCalibrating -> 0.945f
        isMutedIdle -> 1.0f
        isListening || isSpeaking -> 1.035f
        else -> 1.0f
    }
    val springScale by animateFloatAsState(
        targetValue = targetScale,
        animationSpec = spring(
            dampingRatio = 0.68f,
            stiffness = 700f
        ),
        label = "orbSpringScale"
    )
    val pressFraction by animateFloatAsState(
        targetValue = if (isPressed && !isBootCalibrating) 1f else 0f,
        animationSpec = spring(
            dampingRatio = 0.66f,
            stiffness = 760f
        ),
        label = "orbPressFraction"
    )

    // Exact sphere tones matching Images 12, 32, 34, 36 & VoiceHub.tsx (stays signature Terracotta during boot intro)
    val sphereTop: Color
    val sphereMid: Color
    val sphereBottom: Color
    val sphereLip: Color
    val shadowTone: Color
    val cradleRingColor: Color

    when {
        equalizerOnlyMode && connectionState == LiveConnectionState.RECONNECTING -> {
            sphereTop = palette.terracottaTop
            sphereMid = palette.terracottaMid
            sphereBottom = palette.terracottaBottom
            sphereLip = palette.terracottaBevel
            shadowTone = Color(0x52A8331E)
            cradleRingColor = palette.terracottaMid.copy(alpha = 0.22f)
        }
        isSpeaking || isThinking -> {
            sphereTop = palette.tealTop
            sphereMid = palette.tealMid
            sphereBottom = palette.tealBottom
            sphereLip = palette.tealBevel
            shadowTone = Color(0x52174245)
            cradleRingColor = palette.tealMid.copy(alpha = 0.34f)
        }
        equalizerOnlyMode && isMutedIdle -> {
            // Exact Web v87 clay-orb-soft surface when microphone is muted
            if (palette.isDark) {
                sphereTop = Color(0xFF332B25)
                sphereMid = Color(0xFF2B241F)
                sphereBottom = Color(0xFF231D19)
                sphereLip = Color(0xFF120E0B)
                shadowTone = Color(0xAD000000)
            } else {
                sphereTop = Color(0xFFFFFDF9)
                sphereMid = Color(0xFFF8F4EC)
                sphereBottom = Color(0xFFF3EFE6)
                sphereLip = Color(0xFFD6CBBB)
                shadowTone = Color(0x3D664F39)
            }
            cradleRingColor = Color(0xFF8A8075).copy(alpha = 0.20f)
        }
        isMutedIdle -> {
            // Home Hub orb muted state (warm neutral soft surface with subtle stone cradle)
            if (palette.isDark) {
                sphereTop = Color(0xFF332B25)
                sphereMid = Color(0xFF2B241F)
                sphereBottom = Color(0xFF231D19)
                sphereLip = Color(0xFF120E0B)
                shadowTone = Color(0xAD000000)
            } else {
                sphereTop = Color(0xFF8E8479)
                sphereMid = Color(0xFF7D746A)
                sphereBottom = Color(0xFF6B635A)
                sphereLip = Color(0xFF524B44)
                shadowTone = Color(0x3D4A423A)
            }
            cradleRingColor = Color(0xFF8A8075).copy(alpha = 0.26f)
        }
        isListening -> {
            sphereTop = palette.dangerTop
            sphereMid = palette.dangerMid
            sphereBottom = palette.dangerBottom
            sphereLip = palette.dangerBevel
            shadowTone = Color(0x52991F1F)
            cradleRingColor = palette.tealMid.copy(alpha = 0.42f)
        }
        else -> {
            sphereTop = palette.terracottaTop
            sphereMid = palette.terracottaMid
            sphereBottom = palette.terracottaBottom
            sphereLip = palette.terracottaBevel
            shadowTone = Color(0x52A8331E)
            cradleRingColor = palette.terracottaMid.copy(alpha = 0.16f)
        }
    }

    val centerLabel = when {
        isBootCalibrating -> "JARVIS"
        !isIntroActive && connectionState == LiveConnectionState.CONNECTING -> "Connecting"
        !isIntroActive && connectionState == LiveConnectionState.RECONNECTING -> "Reconnecting"
        isThinking -> "Thinking"
        isSpeaking -> "Speaking"
        isMutedIdle -> "Muted"
        isListening -> "Listening"
        else -> "Tap to Speak"
    }

    val a11yDescription = when {
        isBootCalibrating -> "JARVIS is calibrating"
        isMutedIdle -> "Microphone is muted. Tap to unmute."
        isListening -> "JARVIS is listening. Tap to stop."
        isSpeaking -> "JARVIS is speaking. Tap to interrupt."
        isThinking -> "JARVIS is thinking."
        else -> "Tap to speak to JARVIS"
    }

    val sonarStrokeColor = if (palette.isDark) Color(0xFFF38660) else Color(0xFFDC5537)
    val calibrationArcColor = if (palette.isDark) Color(0xFF63BEB9) else Color(0xFF2C6769)

    // Outer unclipped wrapper allows the dual 1.55x coral sonar ripples to radiate freely into the canvas
    Box(
        modifier = modifier.size(size),
        contentAlignment = Alignment.Center
    ) {
        // Dual Concentric Sonar Ripple Canvas (unclipped, radiates cleanly to 1.55x perimeter)
        if (sonarRipple1.value > 0f && sonarRipple1.value < 1f ||
            sonarRipple2.value > 0f && sonarRipple2.value < 1f
        ) {
            Canvas(modifier = Modifier.fillMaxSize()) {
                val center = Offset(this.size.width / 2f, this.size.height / 2f)
                val baseRadius = this.size.minDimension * 0.45f

                val p1 = sonarRipple1.value
                if (p1 > 0f && p1 < 1f) {
                    val alpha1 = if (p1 < 0.16f) {
                        (p1 / 0.16f) * 0.46f
                    } else {
                        (1f - (p1 - 0.16f) / 0.84f).coerceIn(0f, 1f) * 0.46f
                    }
                    val radius1 = baseRadius * (0.94f + p1 * 0.56f)
                    drawCircle(
                        color = sonarStrokeColor.copy(alpha = alpha1),
                        radius = radius1,
                        center = center,
                        style = Stroke(width = 2.dp.toPx())
                    )
                }

                val p2 = sonarRipple2.value
                if (p2 > 0f && p2 < 1f) {
                    val alpha2 = if (p2 < 0.18f) {
                        (p2 / 0.18f) * 0.34f
                    } else {
                        (1f - (p2 - 0.18f) / 0.82f).coerceIn(0f, 1f) * 0.34f
                    }
                    val radius2 = baseRadius * (0.96f + p2 * 0.62f)
                    drawCircle(
                        color = sonarStrokeColor.copy(alpha = alpha2),
                        radius = radius2,
                        center = center,
                        style = Stroke(width = 1.4.dp.toPx())
                    )
                }
            }
        }

        // Clipped interactive orb cradle & sphere
        Box(
            modifier = Modifier
                .size(size)
                .graphicsLayer {
                    scaleX = cradleScale.value
                    scaleY = cradleScale.value
                    alpha = cradleAlpha.value
                }
                .testTag("jarvis_clay_orb")
                .semantics { contentDescription = a11yDescription }
                .clip(CircleShape)
                .clickable(
                    interactionSource = interactionSource,
                    indication = null,
                    role = Role.Button
                ) {
                    if (isBootCalibrating) return@clickable
                    JarvisHaptics.perform(context, HapticStyle.MEDIUM)
                    onClick()
                },
            contentAlignment = Alignment.Center
        ) {
            Canvas(
                modifier = Modifier
                    .size(size)
                    .graphicsLayer {
                        val rms = if (isMutedIdle) 0f else audioLevelState.value.coerceIn(0f, 1f)
                        val s = springScale + (rms * 0.045f)
                        scaleX = s
                        scaleY = s
                    }
            ) {
                val rms = if (isMutedIdle) 0f else audioLevelState.value.coerceIn(0f, 1f)
                val center = Offset(this.size.width / 2f, this.size.height / 2f)
                val outerHaloRadius = this.size.minDimension * 0.485f
                val wellRadius = this.size.minDimension * 0.445f
                val baseSphereRadius = this.size.minDimension * 0.345f
                val sphereRadius = baseSphereRadius * sphereIntroScale.value
                val pressDepthPx = 3.2.dp.toPx() * pressFraction
                val sphereCenter = Offset(center.x, center.y + sphereIntroOffsetY.value.dp.toPx() + pressDepthPx)

                // 1. V3 Living Emotion outer ambient embossed halo + afterglow sheen
                val effectiveHaloColor = if (!isListening && !isSpeaking && !isThinking && !isMutedIdle && affectiveState != null) {
                    animatedEmotionalAura
                } else {
                    cradleRingColor
                }
                val haloAlpha = if (isMutedIdle) {
                    0.22f
                } else if (hasActiveAfterglow && !isListening && !isSpeaking) {
                    (0.36f + breathPhase * 0.20f).coerceIn(0.18f, 0.64f)
                } else {
                    (0.28f + breathPhase * 0.16f).coerceIn(0.12f, 0.55f)
                }
                val haloScale = if (isMutedIdle) 0.985f else (0.97f + breathPhase * 0.025f + rms * 0.03f)
                drawCircle(
                    color = effectiveHaloColor.copy(alpha = haloAlpha),
                    radius = outerHaloRadius * haloScale,
                    center = center,
                    style = Stroke(width = if (hasActiveAfterglow) 2.0.dp.toPx() else 1.4.dp.toPx())
                )
                if (hasActiveAfterglow && !isMutedIdle) {
                    drawCircle(
                        color = animatedAfterglowRim.copy(alpha = 0.24f + breathPhase * 0.14f),
                        radius = wellRadius * (0.99f + breathPhase * 0.01f),
                        center = center,
                        style = Stroke(width = 1.1.dp.toPx())
                    )
                }

                // 2. Recessed circular clay well (clay-inset cradle)
                drawCircle(
                    brush = Brush.verticalGradient(
                        colors = listOf(palette.insetTop, palette.insetBottom),
                        startY = center.y - wellRadius,
                        endY = center.y + wellRadius
                    ),
                    radius = wellRadius,
                    center = center
                )
                drawCircle(
                    brush = Brush.verticalGradient(
                        colors = listOf(palette.insetShadow, Color.Transparent),
                        startY = center.y - wellRadius,
                        endY = center.y + wellRadius * 0.25f
                    ),
                    radius = wellRadius - 2.dp.toPx(),
                    center = center,
                    style = Stroke(width = 6.dp.toPx())
                )
                // Bottom 1.2dp restrained catchlight rim on the carved cradle
                drawArc(
                    color = if (palette.isDark) Color.White.copy(alpha = 0.045f) else Color.White.copy(alpha = 0.48f),
                    startAngle = 20f,
                    sweepAngle = 140f,
                    useCenter = false,
                    topLeft = Offset(center.x - wellRadius, center.y - wellRadius),
                    size = Size(wellRadius * 2f, wellRadius * 2f),
                    style = Stroke(width = 1.2.dp.toPx(), cap = StrokeCap.Round)
                )
                drawCircle(
                    color = if (isListening || isThinking) cradleRingColor else palette.insetBorder,
                    radius = wellRadius,
                    center = center,
                    style = Stroke(width = 1.25.dp.toPx())
                )

                // 2B. Precision Hairline Teal Calibration Sweep Arc around the inner well rim (Stage 1)
                if (calibrationAlpha.value > 0.01f && calibrationSweep.value > 0.005f) {
                    val arcRadius = wellRadius - 6.dp.toPx()
                    drawArc(
                        color = calibrationArcColor.copy(alpha = calibrationAlpha.value * 0.62f),
                        startAngle = -90f,
                        sweepAngle = 360f * calibrationSweep.value,
                        useCenter = false,
                        topLeft = Offset(center.x - arcRadius, center.y - arcRadius),
                        size = Size(arcRadius * 2f, arcRadius * 2f),
                        style = Stroke(width = 1.6.dp.toPx(), cap = StrokeCap.Round)
                    )
                }

                // 3. Calm diffused ambient shadow beneath the 3D sphere
                val lipOffset = 4.6.dp.toPx() * (1f - pressFraction * 0.88f)
                drawIntoCanvas { canvas ->
                    orbShadowPaint.color = shadowTone.copy(alpha = 0.05f * (1f - pressFraction * 0.6f)).toArgb()
                    orbShadowPaint.setShadowLayer(
                        (14.dp.toPx()) * (1f - pressFraction * 0.55f),
                        0f,
                        (8.dp.toPx()) * (1f - pressFraction * 0.6f),
                        shadowTone.copy(alpha = 0.24f * (1f - pressFraction * 0.55f)).toArgb()
                    )
                    canvas.nativeCanvas.drawCircle(
                        sphereCenter.x,
                        sphereCenter.y + lipOffset * 0.7f,
                        sphereRadius * 0.94f,
                        orbShadowPaint
                    )
                    orbShadowPaint.clearShadowLayer()
                }

                // 4. Crisp 3D physical bottom bevel lip (compresses smoothly on press)
                drawCircle(
                    color = sphereLip,
                    radius = sphereRadius,
                    center = Offset(sphereCenter.x, sphereCenter.y + lipOffset)
                )

                // 5. Plush 3-stop sculpted matte sphere face
                drawCircle(
                    brush = Brush.linearGradient(
                        colors = listOf(sphereTop, sphereMid, sphereBottom),
                        start = Offset(sphereCenter.x - sphereRadius * 0.55f, sphereCenter.y - sphereRadius * 0.85f),
                        end = Offset(sphereCenter.x + sphereRadius * 0.55f, sphereCenter.y + sphereRadius * 0.9f)
                    ),
                    radius = sphereRadius,
                    center = sphereCenter
                )

                // 5A. Pressed-face matte shade wash when physically depressed
                if (pressFraction > 0.01f) {
                    drawCircle(
                        color = Color.Black.copy(alpha = 0.085f * pressFraction),
                        radius = sphereRadius,
                        center = sphereCenter
                    )
                }

                // 5B. Inner bottom contour shadow arc (softened on light cream muted sphere)
                val bottomContourAlpha = if (equalizerOnlyMode && isMutedIdle && !palette.isDark) 0.06f else 0.16f
                drawCircle(
                    brush = Brush.verticalGradient(
                        colors = listOf(Color.Transparent, Color.Black.copy(alpha = bottomContourAlpha)),
                        startY = sphereCenter.y + sphereRadius * 0.28f,
                        endY = sphereCenter.y + sphereRadius
                    ),
                    radius = sphereRadius,
                    center = sphereCenter
                )

                // 6. Subtle matte satin crown tint (no harsh white spotlight glare)
                val highlightCenter = Offset(
                    x = sphereCenter.x - sphereRadius * 0.22f,
                    y = sphereCenter.y - sphereRadius * 0.30f
                )
                drawCircle(
                    brush = Brush.radialGradient(
                        colors = listOf(Color(0x28FFF6EE), Color.Transparent),
                        center = highlightCenter,
                        radius = sphereRadius * 0.68f
                    ),
                    radius = sphereRadius * 0.68f,
                    center = highlightCenter
                )

                // 6B. Diagonal Specular Sheen Pass during Boot Calibration (VoiceHub.tsx:698-710)
                if (specularAlpha.value > 0.01f) {
                    val sphereClip = Path().apply {
                        addOval(
                            androidx.compose.ui.geometry.Rect(
                                left = sphereCenter.x - sphereRadius,
                                top = sphereCenter.y - sphereRadius,
                                right = sphereCenter.x + sphereRadius,
                                bottom = sphereCenter.y + sphereRadius
                            )
                        )
                    }
                    clipPath(sphereClip) {
                        val bandW = sphereRadius * 0.9f
                        val sweepX = sphereCenter.x + specularSweep.value * sphereRadius * 1.4f
                        rotate(degrees = -14f, pivot = sphereCenter) {
                            drawRect(
                                brush = Brush.horizontalGradient(
                                    colors = listOf(
                                        Color.Transparent,
                                        Color.White.copy(alpha = specularAlpha.value),
                                        Color.Transparent
                                    ),
                                    startX = sweepX - bandW / 2f,
                                    endX = sweepX + bandW / 2f
                                ),
                                topLeft = Offset(sweepX - bandW / 2f, sphereCenter.y - sphereRadius * 1.4f),
                                size = Size(bandW, sphereRadius * 2.8f)
                            )
                        }
                    }
                }

                // 7. Restrained matte top rim catchlight
                drawCircle(
                    brush = Brush.verticalGradient(
                        colors = listOf(Color(0x38FFF2E8), Color.Transparent),
                        startY = sphereCenter.y - sphereRadius,
                        endY = sphereCenter.y - sphereRadius * 0.15f
                    ),
                    radius = sphereRadius - 0.8.dp.toPx(),
                    center = sphereCenter,
                    style = Stroke(width = 1.2.dp.toPx())
                )
            }

            // Foreground Icon / Equalizer Waveform + Label inside the 3D Orb
            if (equalizerOnlyMode) {
                Canvas(
                    modifier = Modifier
                        .size(width = 96.dp, height = 38.dp)
                        .testTag("orb_waveform_bars")
                ) {
                    val rms = if (isMutedIdle) 0f else audioLevelState.value.coerceIn(0f, 1f)
                    val barCount = 8
                    val barWidth = 5.dp.toPx()
                    val spacing = 6.dp.toPx()
                    val totalWidth = barCount * barWidth + (barCount - 1) * spacing
                    val startX = (this.size.width - totalWidth) / 2f
                    val maxBarHeight = this.size.height
                    val minBarHeight = 10.dp.toPx()
                    val isActiveAudio = (isListening && !isMutedIdle) || isSpeaking
                    val barColor = if (isMutedIdle) Color(0xFF8A8075) else Color.White

                    for (i in 0 until barCount) {
                        val barH = if (isMutedIdle) {
                            minBarHeight
                        } else {
                            val wave = ((sin(wavePhase + i * 0.7f) + 1f) * 0.5f)
                            val energy = if (isActiveAudio) {
                                (wave * 0.35f + rms * 0.85f).coerceIn(0.18f, 1f)
                            } else {
                                0.12f
                            }
                            minBarHeight + (maxBarHeight - minBarHeight) * energy
                        }
                        val left = startX + i * (barWidth + spacing)
                        val top = (maxBarHeight - barH) / 2f
                        drawRoundRect(
                            color = barColor,
                            topLeft = Offset(left, top),
                            size = Size(barWidth, barH),
                            cornerRadius = CornerRadius(2.5.dp.toPx(), 2.5.dp.toPx())
                        )
                    }
                }
            } else {
                val coreMode = when {
                    isBootCalibrating -> "BOOT_MARK"
                    isMutedIdle -> "MUTED_MIC"
                    isListening || isSpeaking -> "WAVE"
                    isThinking -> "THINKING"
                    else -> "MIC"
                }

                Column(
                    horizontalAlignment = Alignment.CenterHorizontally,
                    verticalArrangement = Arrangement.Center,
                    modifier = Modifier.padding(horizontal = 12.dp)
                ) {
                    AnimatedContent(
                        targetState = coreMode,
                        transitionSpec = {
                            (fadeIn(tween(220, easing = EaseOutExpo)) +
                                scaleIn(initialScale = 0.84f, animationSpec = tween(220, easing = EaseOutExpo))) togetherWith
                                (fadeOut(tween(160)) + scaleOut(targetScale = 0.86f, animationSpec = tween(160)))
                        },
                        label = "orbCoreIconCrossfade"
                    ) { mode ->
                        when (mode) {
                            "BOOT_MARK" -> {
                                JarvisMarkIcon(
                                    size = 30.dp,
                                    tint = Color(0xFFFFFDF9)
                                )
                            }
                            "WAVE" -> {
                                Canvas(
                                    modifier = Modifier
                                        .size(width = 48.dp, height = 28.dp)
                                        .testTag("orb_waveform_bars")
                                ) {
                                    val rms = audioLevelState.value.coerceIn(0f, 1f)
                                    val barCount = 5
                                    val barWidth = 4.5.dp.toPx()
                                    val spacing = 5.dp.toPx()
                                    val totalWidth = barCount * barWidth + (barCount - 1) * spacing
                                    val startX = (this.size.width - totalWidth) / 2f
                                    val maxBarHeight = this.size.height
                                    val minBarHeight = 7.dp.toPx()
                                    val phaseMultipliers = floatArrayOf(0.45f, 0.72f, 0.90f, 1.0f, 0.82f)

                                    for (i in 0 until barCount) {
                                        val idleWave = ((sin(wavePhase + i * 0.85f) + 1f) * 0.5f)
                                        val energy = (idleWave * 0.42f + rms * 0.80f) * phaseMultipliers[i]
                                        val barH = minBarHeight + (maxBarHeight - minBarHeight) * energy.coerceIn(0.18f, 1f)
                                        val left = startX + i * (barWidth + spacing)
                                        val top = (maxBarHeight - barH) / 2f
                                        drawRoundRect(
                                            color = Color.White,
                                            topLeft = Offset(left, top),
                                            size = Size(barWidth, barH),
                                            cornerRadius = CornerRadius(barWidth / 2f, barWidth / 2f)
                                        )
                                    }
                                }
                            }
                            "THINKING" -> {
                                Canvas(
                                    modifier = Modifier
                                        .size(width = 42.dp, height = 22.dp)
                                        .testTag("orb_thinking_dots")
                                ) {
                                    val dotRadius = 3.8.dp.toPx()
                                    val gap = 12.dp.toPx()
                                    val cx = this.size.width / 2f
                                    val cy = this.size.height / 2f
                                    for (i in -1..1) {
                                        val pulse = ((sin(wavePhase + (i + 1) * 1.1f) + 1f) * 0.5f)
                                        drawCircle(
                                            color = Color.White.copy(alpha = 0.48f + pulse * 0.52f),
                                            radius = dotRadius * (0.88f + pulse * 0.22f),
                                            center = Offset(cx + i * gap, cy)
                                        )
                                    }
                                }
                            }
                            "MUTED_MIC" -> {
                                Icon(
                                    imageVector = Icons.Outlined.MicOff,
                                    contentDescription = null,
                                    tint = Color.White,
                                    modifier = Modifier.size(28.dp)
                                )
                            }
                            else -> {
                                // Safeguard #4: Ultra-minimalist geometric living eyes (soft dots/crescents,
                                // never cartoonish eyeballs) nestled subtly above the mic glyph when idle.
                                Column(
                                    horizontalAlignment = Alignment.CenterHorizontally,
                                    verticalArrangement = Arrangement.spacedBy(5.dp)
                                ) {
                                    if (affectiveState != null || bondStage.stageNumber >= 1) {
                                        Canvas(
                                            modifier = Modifier
                                                .size(width = 34.dp, height = 10.dp)
                                                .testTag("living_orb_minimalist_eyes")
                                        ) {
                                            val eyeY = this.size.height * 0.55f
                                            val leftX = this.size.width * 0.28f
                                            val rightX = this.size.width * 0.72f
                                            val strokePx = 1.9.dp.toPx()
                                            val eyeColor = Color.White.copy(alpha = 0.88f)
                                            if (isBlinking) {
                                                val w = 3.2.dp.toPx()
                                                drawLine(eyeColor, Offset(leftX - w, eyeY), Offset(leftX + w, eyeY), strokeWidth = strokePx, cap = StrokeCap.Round)
                                                drawLine(eyeColor, Offset(rightX - w, eyeY), Offset(rightX + w, eyeY), strokeWidth = strokePx, cap = StrokeCap.Round)
                                            } else {
                                                when (livingMoodPreset) {
                                                    LivingOrbMoodPreset.JOY_PRIDE_AMBER -> {
                                                        // Soft minimalist happy crescent arcs
                                                        val arcSize = Size(7.dp.toPx(), 5.5.dp.toPx())
                                                        drawArc(eyeColor, 200f, 140f, false, Offset(leftX - arcSize.width / 2f, eyeY - arcSize.height / 2f), arcSize, style = Stroke(strokePx, cap = StrokeCap.Round))
                                                        drawArc(eyeColor, 200f, 140f, false, Offset(rightX - arcSize.width / 2f, eyeY - arcSize.height / 2f), arcSize, style = Stroke(strokePx, cap = StrokeCap.Round))
                                                    }
                                                    LivingOrbMoodPreset.DEEP_EMPATHY_CYAN,
                                                    LivingOrbMoodPreset.AMBIENT_CALM_TEAL_AMBER -> {
                                                        // Softly relaxed sleepy / empathetic / calm sanctuary low crescents
                                                        val arcSize = Size(7.dp.toPx(), 4.5.dp.toPx())
                                                        drawArc(eyeColor, 20f, 140f, false, Offset(leftX - arcSize.width / 2f, eyeY - arcSize.height / 2f), arcSize, style = Stroke(strokePx, cap = StrokeCap.Round))
                                                        drawArc(eyeColor, 20f, 140f, false, Offset(rightX - arcSize.width / 2f, eyeY - arcSize.height / 2f), arcSize, style = Stroke(strokePx, cap = StrokeCap.Round))
                                                    }
                                                    LivingOrbMoodPreset.MILD_HURT_SLATE -> {
                                                        // Subtle flat minimalist dashes
                                                        val w = 3.4.dp.toPx()
                                                        drawLine(eyeColor, Offset(leftX - w, eyeY), Offset(leftX + w, eyeY + 0.6.dp.toPx()), strokeWidth = strokePx, cap = StrokeCap.Round)
                                                        drawLine(eyeColor, Offset(rightX - w, eyeY + 0.6.dp.toPx()), Offset(rightX + w, eyeY), strokeWidth = strokePx, cap = StrokeCap.Round)
                                                    }
                                                    LivingOrbMoodPreset.SASSY_CHAOS_CORAL -> {
                                                        // Playful crisp dot + wink crescent
                                                        drawCircle(eyeColor, radius = 2.4.dp.toPx(), center = Offset(leftX, eyeY))
                                                        val arcSize = Size(6.8.dp.toPx(), 5.dp.toPx())
                                                        drawArc(eyeColor, 200f, 140f, false, Offset(rightX - arcSize.width / 2f, eyeY - arcSize.height / 2f), arcSize, style = Stroke(strokePx, cap = StrokeCap.Round))
                                                    }
                                                    LivingOrbMoodPreset.BASELINE_TERRACOTTA -> {
                                                        // Minimalist calm soft geometric dots
                                                        val r = 2.2.dp.toPx()
                                                        drawCircle(eyeColor, radius = r, center = Offset(leftX, eyeY))
                                                        drawCircle(eyeColor, radius = r, center = Offset(rightX, eyeY))
                                                    }
                                                }
                                            }
                                        }
                                    }
                                    Icon(
                                        imageVector = Icons.Outlined.Mic,
                                        contentDescription = null,
                                        tint = Color.White,
                                        modifier = Modifier.size(28.dp)
                                    )
                                }
                            }
                        }
                    }

                    Spacer(Modifier.height(6.dp))

                    AnimatedContent(
                        targetState = centerLabel,
                        transitionSpec = {
                            fadeIn(tween(200, easing = EaseOutExpo)) togetherWith fadeOut(tween(150))
                        },
                        label = "orbCoreLabelCrossfade"
                    ) { labelText ->
                        Text(
                            text = labelText,
                            style = MaterialTheme.typography.labelLarge.copy(
                                fontSize = 12.5.sp,
                                fontWeight = FontWeight.SemiBold,
                                letterSpacing = if (labelText == "JARVIS") 1.1.sp else 0.1.sp
                            ),
                            color = Color.White
                        )
                    }
                }
            }
        }
    }
}
