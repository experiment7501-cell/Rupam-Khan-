package com.jarvis.assistant.ui.sheets

import androidx.biometric.BiometricManager
import androidx.biometric.BiometricPrompt
import androidx.compose.animation.AnimatedVisibility
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.ArrowBack
import androidx.compose.material.icons.filled.Add
import androidx.compose.material.icons.filled.CheckCircle
import androidx.compose.material.icons.filled.DeleteOutline
import androidx.compose.material.icons.filled.Fingerprint
import androidx.compose.material.icons.filled.GppGood
import androidx.compose.material.icons.filled.Key
import androidx.compose.material.icons.filled.Lock
import androidx.compose.material.icons.filled.LockOpen
import androidx.compose.material.icons.filled.NotificationsActive
import androidx.compose.material.icons.filled.PhotoCamera
import androidx.compose.material.icons.filled.Security
import androidx.compose.material.icons.filled.Shield
import androidx.compose.material.icons.filled.Timer
import androidx.compose.material.icons.filled.VerifiedUser
import androidx.compose.material.icons.filled.Warning
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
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
import androidx.compose.ui.text.input.PasswordVisualTransformation
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.core.content.ContextCompat
import androidx.fragment.app.FragmentActivity
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.jarvis.assistant.sentinel.SentinelDisarmAuthenticator
import com.jarvis.assistant.sentinel.SentinelGuardMode
import com.jarvis.assistant.sentinel.SentinelGuardService
import com.jarvis.assistant.sentinel.SentinelLifecycleState
import com.jarvis.assistant.sentinel.SentinelSecurityStore
import com.jarvis.assistant.sentinel.TrustedEmergencyContact
import com.jarvis.assistant.sos.SosTriggerSource
import com.jarvis.assistant.sos.StealthSosEngine
import com.jarvis.assistant.ui.theme.ClayButtonContainer
import com.jarvis.assistant.ui.theme.ClaySectionLabel
import com.jarvis.assistant.ui.theme.ClaySheetHeader
import com.jarvis.assistant.ui.theme.ClaySwitch
import com.jarvis.assistant.ui.theme.ClayTextField
import com.jarvis.assistant.ui.theme.ClayTone
import com.jarvis.assistant.ui.theme.JarvisTheme
import com.jarvis.assistant.ui.theme.JetBrainsMonoFontFamily
import com.jarvis.assistant.ui.theme.clayIconTile
import com.jarvis.assistant.ui.theme.clayInset
import com.jarvis.assistant.ui.theme.claySoftSurface
import com.jarvis.assistant.ui.theme.claySurface
import com.jarvis.assistant.vault.PcVaultController
import kotlinx.coroutines.launch
import java.util.UUID

/**
 * JARVIS V6.5 — Unified Security, Anti-Theft Sentinel, Stealth SOS & Military-Grade PC Vault Sheet.
 *
 * Lives cleanly inside Settings (plus opened via Quick Settings Tiles or Sentinel FGS notification)
 * so the Home Hub stays calm and uncluttered while every critical protection control is 1-tap away.
 */
@OptIn(ExperimentalLayoutApi::class)
@Composable
fun SecuritySentinelSheet(
    onDismiss: () -> Unit,
    onBackToSettings: (() -> Unit)? = null,
    onShowToast: (String) -> Unit = {}
) {
    val palette = JarvisTheme.clay
    val context = LocalContext.current
    val scope = rememberCoroutineScope()

    val sentinelSnapshot by SentinelGuardService.snapshot.collectAsStateWithLifecycle()
    val sosSnapshot by StealthSosEngine.state.collectAsStateWithLifecycle()
    val vaultSnapshot by PcVaultController.snapshot.collectAsStateWithLifecycle()

    var enabledModes by remember { mutableStateOf(SentinelSecurityStore.getEnabledGuardModes(context)) }
    var hasMasterPin by remember { mutableStateOf(SentinelSecurityStore.hasMasterPin(context)) }
    var hasDuressPin by remember { mutableStateOf(SentinelSecurityStore.hasDuressPin(context)) }
    var hasCodeword by remember { mutableStateOf(SentinelSecurityStore.hasStealthVoiceCodeword(context)) }
    var trustedContacts by remember { mutableStateOf(SentinelSecurityStore.getTrustedContacts(context)) }
    var evidenceRecords by remember { mutableStateOf(SentinelSecurityStore.getIntruderEvidenceRecords(context)) }

    var tileSilentDefault by remember { mutableStateOf(SentinelSecurityStore.isSosTileSilentDefault(context)) }
    var deadManSilentDefault by remember { mutableStateOf(SentinelSecurityStore.isSosDeadManSilentDefault(context)) }
    var vaultDisconnectGraceSec by remember { mutableIntStateOf(SentinelSecurityStore.getVaultDisconnectGraceSec(context)) }
    var vaultIdleTimeoutMin by remember { mutableIntStateOf(SentinelSecurityStore.getVaultIdleTimeoutMin(context)) }

    var masterPinDraft by remember { mutableStateOf("") }
    var duressPinDraft by remember { mutableStateOf("") }
    var codewordDraft by remember { mutableStateOf("") }
    var alarmDisarmPinDraft by remember { mutableStateOf("") }
    var sosCancelPinDraft by remember { mutableStateOf("") }

    var contactNameDraft by remember { mutableStateOf("") }
    var contactPhoneDraft by remember { mutableStateOf("") }

    var vaultPinDraft by remember { mutableStateOf("") }
    var vaultDecoyPinDraft by remember { mutableStateOf("") }
    var bip39RecoveryDraft by remember { mutableStateOf("") }
    var bip39NewPinDraft by remember { mutableStateOf("") }
    var showBip39RecoveryPanel by remember { mutableStateOf(false) }

    LaunchedEffect(Unit) {
        PcVaultController.refreshLocalMetadata(context)
        evidenceRecords = SentinelSecurityStore.getIntruderEvidenceRecords(context)
    }

    fun launchStrongBiometricPrompt(
        title: String,
        subtitle: String,
        onStrongSuccess: () -> Unit
    ) {
        val activity = context as? FragmentActivity
        if (activity == null || !SentinelDisarmAuthenticator.canAuthenticateStrongBiometric(context)) {
            onShowToast("Class-3 strong biometric unavailable — use Master Security PIN fallback.")
            return
        }
        val executor = ContextCompat.getMainExecutor(activity)
        val prompt = BiometricPrompt(
            activity,
            executor,
            object : BiometricPrompt.AuthenticationCallback() {
                override fun onAuthenticationSucceeded(result: BiometricPrompt.AuthenticationResult) {
                    onStrongSuccess()
                }

                override fun onAuthenticationError(errorCode: Int, errString: CharSequence) {
                    onShowToast("Biometric cancelled — Master Security PIN remains available.")
                }
            }
        )
        prompt.authenticate(
            SentinelDisarmAuthenticator.buildStrongBiometricPromptInfo(
                title = title,
                subtitle = subtitle
            )
        )
    }

    LazyColumn(
        modifier = Modifier
            .fillMaxWidth()
            .testTag("security_sentinel_sheet"),
        contentPadding = PaddingValues(horizontal = 16.dp, vertical = 10.dp),
        verticalArrangement = Arrangement.spacedBy(12.dp)
    ) {
        item(key = "security_header") {
            Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                if (onBackToSettings != null) {
                    ClayButtonContainer(
                        modifier = Modifier
                            .height(36.dp)
                            .testTag("security_back_to_settings_button"),
                        tone = ClayTone.SOFT,
                        cornerRadius = 12.dp,
                        enforceMinTouchTarget = false,
                        onClick = onBackToSettings
                    ) {
                        Row(
                            modifier = Modifier.padding(horizontal = 10.dp),
                            verticalAlignment = Alignment.CenterVertically,
                            horizontalArrangement = Arrangement.spacedBy(4.dp)
                        ) {
                            Icon(
                                imageVector = Icons.AutoMirrored.Filled.ArrowBack,
                                contentDescription = "Back to Settings",
                                tint = palette.ink,
                                modifier = Modifier.size(15.dp)
                            )
                            Text(
                                text = "Settings",
                                style = MaterialTheme.typography.labelLarge.copy(fontSize = 12.sp),
                                color = palette.ink
                            )
                        }
                    }
                }
                ClaySheetHeader(
                    title = "Security & Sentinel",
                    subtitle = "Anti-theft guard, stealth SOS, encrypted PC vault & intruder log",
                    onDismiss = onDismiss,
                    closeContentDescription = "Close Security & Sentinel"
                )
            }
        }

        // =====================================================================
        // PILLAR 1: ANTI-THEFT SENTINEL GUARD + CLASS-3 BIOMETRIC / PIN DISARM
        // =====================================================================
        item(key = "sec_sentinel_label") {
            ClaySectionLabel("Anti-Theft Sentinel Guard")
        }

        item(key = "sentinel_guard_card") {
            val isArmedOrTriggered = sentinelSnapshot.lifecycleState != SentinelLifecycleState.DISARMED
            val isAlarmTriggered = sentinelSnapshot.lifecycleState == SentinelLifecycleState.ALARM_TRIGGERED
            Column(
                modifier = Modifier
                    .fillMaxWidth()
                    .claySurface(palette, cornerRadius = 22.dp, elevationDp = 5.dp)
                    .padding(16.dp),
                verticalArrangement = Arrangement.spacedBy(12.dp)
            ) {
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.SpaceBetween,
                    verticalAlignment = Alignment.CenterVertically
                ) {
                    Row(
                        modifier = Modifier.weight(1f),
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.spacedBy(10.dp)
                    ) {
                        Box(
                            modifier = Modifier
                                .size(40.dp)
                                .clayIconTile(
                                    palette = palette,
                                    tone = when {
                                        isAlarmTriggered -> ClayTone.DANGER
                                        isArmedOrTriggered -> ClayTone.PRIMARY
                                        else -> ClayTone.SOFT
                                    },
                                    cornerRadius = 13.dp
                                ),
                            contentAlignment = Alignment.Center
                        ) {
                            Icon(
                                imageVector = if (isAlarmTriggered) Icons.Filled.Warning else Icons.Filled.Shield,
                                contentDescription = "Sentinel status",
                                tint = if (isArmedOrTriggered) Color.White else palette.terracottaAccentText,
                                modifier = Modifier.size(20.dp)
                            )
                        }
                        Column {
                            Text(
                                text = when (sentinelSnapshot.lifecycleState) {
                                    SentinelLifecycleState.ALARM_TRIGGERED -> "ALARM TRIGGERED"
                                    SentinelLifecycleState.GRACE_COUNTDOWN -> "Disarm Grace Active"
                                    SentinelLifecycleState.ARMED -> "Sentinel Armed"
                                    SentinelLifecycleState.DISARMED -> "Sentinel Standby"
                                },
                                style = MaterialTheme.typography.titleMedium,
                                color = if (isAlarmTriggered) palette.dangerMid else palette.ink
                            )
                            Text(
                                text = sentinelSnapshot.lastEventMessage,
                                style = MaterialTheme.typography.bodySmall,
                                color = palette.inkMuted,
                                maxLines = 2,
                                overflow = TextOverflow.Ellipsis
                            )
                        }
                    }

                    if (!isAlarmTriggered) {
                        ClayButtonContainer(
                            modifier = Modifier
                                .height(48.dp)
                                .testTag("sentinel_arm_button"),
                            tone = if (isArmedOrTriggered) ClayTone.SOFT else ClayTone.PRIMARY,
                            cornerRadius = 14.dp,
                            onClick = {
                                if (isArmedOrTriggered) {
                                    val res = SentinelGuardService.attemptDisarm(context)
                                    SentinelGuardService.startServiceAction(context, SentinelGuardService.ACTION_STOP_ALL_IF_IDLE)
                                    onShowToast(res.message)
                                } else {
                                    SentinelGuardService.armSentinel(context, enabledModes)
                                    SentinelGuardService.startServiceAction(context, SentinelGuardService.ACTION_ARM_SENTINEL)
                                    onShowToast("JARVIS Sentinel armed.")
                                }
                            }
                        ) {
                            Text(
                                text = if (isArmedOrTriggered) "Disarm" else "Arm Guard",
                                style = MaterialTheme.typography.labelLarge,
                                color = if (isArmedOrTriggered) palette.ink else Color.White,
                                modifier = Modifier.padding(horizontal = 14.dp)
                            )
                        }
                    }
                }

                // Post-trigger Class-3 Strong Biometric + Master PIN Fallback panel (Zero Owner Lockout)
                AnimatedVisibility(visible = isAlarmTriggered) {
                    Column(
                        modifier = Modifier
                            .fillMaxWidth()
                            .clayInset(palette, cornerRadius = 16.dp)
                            .border(1.dp, palette.dangerMid.copy(alpha = 0.45f), RoundedCornerShape(16.dp))
                            .padding(12.dp),
                        verticalArrangement = Arrangement.spacedBy(10.dp)
                    ) {
                        Text(
                            text = "Alarm Active — Strong Biometric or Master PIN Required",
                            style = MaterialTheme.typography.labelLarge,
                            color = palette.dangerMid
                        )
                        ClayButtonContainer(
                            modifier = Modifier
                                .fillMaxWidth()
                                .height(48.dp)
                                .testTag("sentinel_biometric_disarm_button"),
                            tone = ClayTone.PRIMARY,
                            cornerRadius = 14.dp,
                            onClick = {
                                launchStrongBiometricPrompt(
                                    title = "Disarm JARVIS Sentinel Alarm",
                                    subtitle = "Class-3 strong biometric required (weak 2D face disallowed)"
                                ) {
                                    val res = SentinelGuardService.attemptDisarm(
                                        context = context,
                                        biometricClassUsed = BiometricManager.Authenticators.BIOMETRIC_STRONG
                                    )
                                    SentinelGuardService.startServiceAction(context, SentinelGuardService.ACTION_SILENCE_SIREN_ONLY)
                                    onShowToast(res.message)
                                }
                            }
                        ) {
                            Row(
                                verticalAlignment = Alignment.CenterVertically,
                                horizontalArrangement = Arrangement.spacedBy(8.dp)
                            ) {
                                Icon(
                                    imageVector = Icons.Filled.Fingerprint,
                                    contentDescription = "Strong Biometric Disarm",
                                    tint = Color.White,
                                    modifier = Modifier.size(18.dp)
                                )
                                Text(
                                    text = "Disarm with Strong Biometric",
                                    style = MaterialTheme.typography.labelLarge,
                                    color = Color.White
                                )
                            }
                        }

                        Row(
                            modifier = Modifier.fillMaxWidth(),
                            horizontalArrangement = Arrangement.spacedBy(8.dp),
                            verticalAlignment = Alignment.CenterVertically
                        ) {
                            ClayTextField(
                                value = alarmDisarmPinDraft,
                                onValueChange = { alarmDisarmPinDraft = it.filter { ch -> ch.isDigit() }.take(12) },
                                placeholder = "Master PIN fallback",
                                visualTransformation = PasswordVisualTransformation(),
                                modifier = Modifier
                                    .weight(1f)
                                    .testTag("sentinel_master_pin_disarm_input")
                            )
                            ClayButtonContainer(
                                modifier = Modifier
                                    .height(48.dp)
                                    .testTag("sentinel_master_pin_disarm_button"),
                                tone = ClayTone.TEAL,
                                cornerRadius = 14.dp,
                                onClick = {
                                    val res = SentinelGuardService.attemptDisarm(
                                        context = context,
                                        masterPinInput = alarmDisarmPinDraft
                                    )
                                    if (res.allowed) {
                                        alarmDisarmPinDraft = ""
                                        SentinelGuardService.startServiceAction(context, SentinelGuardService.ACTION_SILENCE_SIREN_ONLY)
                                    }
                                    onShowToast(res.message)
                                }
                            ) {
                                Text(
                                    text = "Verify",
                                    style = MaterialTheme.typography.labelLarge,
                                    color = Color.White,
                                    modifier = Modifier.padding(horizontal = 12.dp)
                                )
                            }
                        }
                    }
                }

                HorizontalDivider(thickness = 0.8.dp, color = palette.divider)

                SentinelGuardMode.entries.forEach { mode ->
                    val checked = mode in enabledModes
                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        horizontalArrangement = Arrangement.SpaceBetween,
                        verticalAlignment = Alignment.CenterVertically
                    ) {
                        Column(modifier = Modifier.weight(1f).padding(end = 10.dp)) {
                            Text(
                                text = mode.displayLabel,
                                style = MaterialTheme.typography.bodyLarge.copy(fontSize = 14.sp, fontWeight = FontWeight.Medium),
                                color = palette.ink
                            )
                            Text(
                                text = when (mode) {
                                    SentinelGuardMode.CHARGER_GUARD -> "Triggers siren if unplugged while armed (3s grace)"
                                    SentinelGuardMode.POCKET_GUARD -> "3-sensor consensus (proximity + light + gyro)"
                                    SentinelGuardMode.TABLE_MOTION_GUARD -> "Rejects <150ms table bumps; triggers on lift"
                                },
                                style = MaterialTheme.typography.bodySmall,
                                color = palette.inkMuted
                            )
                        }
                        ClaySwitch(
                            checked = checked,
                            onCheckedChange = { next ->
                                val updated = if (next) enabledModes + mode else enabledModes - mode
                                enabledModes = updated
                                SentinelSecurityStore.setEnabledGuardModes(context, updated)
                            },
                            modifier = Modifier.testTag("sentinel_mode_toggle_${mode.wireValue.lowercase()}")
                        )
                    }
                }

                HorizontalDivider(thickness = 0.8.dp, color = palette.divider)

                // Master Security PIN setup
                Text(
                    text = if (hasMasterPin) "Master Security PIN configured (Biometric lockout fallback)" else "Set Master Security PIN (4–12 digits)",
                    style = MaterialTheme.typography.labelLarge,
                    color = if (hasMasterPin) palette.tealAccentText else palette.terracottaAccentText
                )
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.spacedBy(8.dp),
                    verticalAlignment = Alignment.CenterVertically
                ) {
                    ClayTextField(
                        value = masterPinDraft,
                        onValueChange = { masterPinDraft = it.filter { ch -> ch.isDigit() }.take(12) },
                        placeholder = "4–12 digit Master PIN",
                        visualTransformation = PasswordVisualTransformation(),
                        modifier = Modifier
                            .weight(1f)
                            .testTag("sentinel_set_master_pin_input")
                    )
                    ClayButtonContainer(
                        modifier = Modifier
                            .height(48.dp)
                            .testTag("sentinel_set_master_pin_button"),
                        tone = ClayTone.PRIMARY,
                        cornerRadius = 14.dp,
                        onClick = {
                            if (SentinelSecurityStore.setMasterPin(context, masterPinDraft)) {
                                hasMasterPin = true
                                masterPinDraft = ""
                                onShowToast("Master Security PIN saved securely.")
                            } else {
                                onShowToast("Use 4–12 digits (must differ from Duress PIN).")
                            }
                        }
                    ) {
                        Text(
                            text = "Save PIN",
                            style = MaterialTheme.typography.labelLarge,
                            color = Color.White,
                            modifier = Modifier.padding(horizontal = 12.dp)
                        )
                    }
                }
            }
        }

        // =====================================================================
        // PILLAR 2: STEALTH EMERGENCY SOS + DEAD-MAN CHECK-IN + DURESS PIN
        // =====================================================================
        item(key = "sec_sos_label") {
            ClaySectionLabel("Stealth Emergency SOS & Safety Check-In")
        }

        item(key = "sos_control_card") {
            Column(
                modifier = Modifier
                    .fillMaxWidth()
                    .claySurface(palette, cornerRadius = 22.dp, elevationDp = 5.dp)
                    .padding(16.dp),
                verticalArrangement = Arrangement.spacedBy(12.dp)
            ) {
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.SpaceBetween,
                    verticalAlignment = Alignment.CenterVertically
                ) {
                    Column(modifier = Modifier.weight(1f)) {
                        Text(
                            text = if (sosSnapshot.active && !sosSnapshot.uiMaskedAsSafe) {
                                "Emergency SOS Active"
                            } else {
                                sosSnapshot.uiStatusBanner.ifBlank { "Stealth SOS Ready" }
                            },
                            style = MaterialTheme.typography.titleMedium,
                            color = if (sosSnapshot.active && !sosSnapshot.uiMaskedAsSafe) palette.dangerMid else palette.ink
                        )
                        Text(
                            text = "True 5-min GPS pings · zero Power-button OS collisions",
                            style = MaterialTheme.typography.bodySmall,
                            color = palette.inkMuted
                        )
                    }
                    ClayButtonContainer(
                        modifier = Modifier
                            .height(48.dp)
                            .testTag("sos_manual_trigger_button"),
                        tone = ClayTone.DANGER,
                        cornerRadius = 14.dp,
                        onClick = {
                            StealthSosEngine.triggerSos(
                                context = context,
                                source = SosTriggerSource.MANUAL_SETTINGS_PANEL
                            )
                            SentinelGuardService.startServiceAction(context, SentinelGuardService.ACTION_START_SOS_TICKER)
                            onShowToast("SOS dispatched with 5-minute live location pings.")
                        }
                    ) {
                        Row(
                            modifier = Modifier.padding(horizontal = 12.dp),
                            verticalAlignment = Alignment.CenterVertically,
                            horizontalArrangement = Arrangement.spacedBy(6.dp)
                        ) {
                            Icon(
                                imageVector = Icons.Filled.NotificationsActive,
                                contentDescription = "Trigger SOS",
                                tint = Color.White,
                                modifier = Modifier.size(16.dp)
                            )
                            Text(
                                text = "SOS Now",
                                style = MaterialTheme.typography.labelLarge,
                                color = Color.White
                            )
                        }
                    }
                }

                // SOS Cancel with Master PIN vs Covert Duress PIN
                AnimatedVisibility(visible = sosSnapshot.active && !sosSnapshot.uiMaskedAsSafe) {
                    Row(
                        modifier = Modifier
                            .fillMaxWidth()
                            .clayInset(palette, cornerRadius = 14.dp)
                            .padding(10.dp),
                        horizontalArrangement = Arrangement.spacedBy(8.dp),
                        verticalAlignment = Alignment.CenterVertically
                    ) {
                        ClayTextField(
                            value = sosCancelPinDraft,
                            onValueChange = { sosCancelPinDraft = it.filter { ch -> ch.isDigit() }.take(12) },
                            placeholder = "Enter PIN to cancel SOS",
                            visualTransformation = PasswordVisualTransformation(),
                            modifier = Modifier
                                .weight(1f)
                                .testTag("sos_cancel_pin_input")
                        )
                        ClayButtonContainer(
                            modifier = Modifier
                                .height(48.dp)
                                .testTag("sos_cancel_pin_button"),
                            tone = ClayTone.TEAL,
                            cornerRadius = 12.dp,
                            onClick = {
                                val outcome = StealthSosEngine.attemptCancelSos(
                                    context = context,
                                    pinInput = sosCancelPinDraft
                                )
                                sosCancelPinDraft = ""
                                if (outcome.uiShowsCancelled) {
                                    SentinelGuardService.startServiceAction(context, SentinelGuardService.ACTION_SILENCE_SIREN_ONLY)
                                }
                                onShowToast(outcome.uiDisplayMessage)
                            }
                        ) {
                            Text(
                                text = "Cancel",
                                style = MaterialTheme.typography.labelLarge,
                                color = Color.White,
                                modifier = Modifier.padding(horizontal = 12.dp)
                            )
                        }
                    }
                }

                HorizontalDivider(thickness = 0.8.dp, color = palette.divider)

                // Dead-Man Safety Check-In Timer
                Row(
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(8.dp)
                ) {
                    Icon(
                        imageVector = Icons.Filled.Timer,
                        contentDescription = null,
                        tint = palette.terracottaAccentText,
                        modifier = Modifier.size(18.dp)
                    )
                    Text(
                        text = if (sosSnapshot.checkIn.active) {
                            "Safety Check-In Active (${sosSnapshot.checkIn.durationMinutes}m)"
                        } else {
                            "Dead-Man Safety Check-In"
                        },
                        style = MaterialTheme.typography.titleMedium.copy(fontSize = 14.sp),
                        color = palette.ink
                    )
                }

                if (sosSnapshot.checkIn.active) {
                    ClayButtonContainer(
                        modifier = Modifier
                            .fillMaxWidth()
                            .height(48.dp)
                            .testTag("sos_im_safe_button"),
                        tone = ClayTone.TEAL,
                        cornerRadius = 14.dp,
                        onClick = {
                            StealthSosEngine.confirmImSafe(context)
                            onShowToast("Check-In confirmed — glad you're safe.")
                        }
                    ) {
                        Row(
                            verticalAlignment = Alignment.CenterVertically,
                            horizontalArrangement = Arrangement.spacedBy(6.dp)
                        ) {
                            Icon(
                                imageVector = Icons.Filled.CheckCircle,
                                contentDescription = "Confirm I am safe",
                                tint = Color.White,
                                modifier = Modifier.size(17.dp)
                            )
                            Text(
                                text = "I'm Safe — Cancel Check-In",
                                style = MaterialTheme.typography.labelLarge,
                                color = Color.White
                            )
                        }
                    }
                } else {
                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        horizontalArrangement = Arrangement.spacedBy(8.dp)
                    ) {
                        listOf(15, 30, 60).forEach { mins ->
                            ClayButtonContainer(
                                modifier = Modifier
                                    .weight(1f)
                                    .height(48.dp)
                                    .testTag("sos_checkin_${mins}m_button"),
                                tone = ClayTone.SOFT,
                                cornerRadius = 13.dp,
                                onClick = {
                                    StealthSosEngine.startSafetyCheckIn(context, durationMinutes = mins)
                                    onShowToast("Safety Check-In set for $mins minutes.")
                                }
                            ) {
                                Text(
                                    text = "${mins}m",
                                    style = MaterialTheme.typography.labelLarge,
                                    color = palette.ink
                                )
                            }
                        }
                    }
                }

                HorizontalDivider(thickness = 0.8.dp, color = palette.divider)

                // Per-trigger Silent vs Loud default toggles (Silent is default)
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.SpaceBetween,
                    verticalAlignment = Alignment.CenterVertically
                ) {
                    Column(modifier = Modifier.weight(1f).padding(end = 8.dp)) {
                        Text(
                            text = "Quick Settings SOS Tile · Silent Default",
                            style = MaterialTheme.typography.bodyMedium.copy(fontWeight = FontWeight.Medium),
                            color = palette.ink
                        )
                        Text(
                            text = if (tileSilentDefault) "Silent Stealth (zero sound/screen flash)" else "Loud Panic Siren",
                            style = MaterialTheme.typography.bodySmall,
                            color = palette.inkMuted
                        )
                    }
                    ClaySwitch(
                        checked = tileSilentDefault,
                        onCheckedChange = {
                            tileSilentDefault = it
                            SentinelSecurityStore.setSosTileSilentDefault(context, it)
                        },
                        modifier = Modifier.testTag("sos_tile_silent_switch")
                    )
                }

                Row(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.SpaceBetween,
                    verticalAlignment = Alignment.CenterVertically
                ) {
                    Column(modifier = Modifier.weight(1f).padding(end = 8.dp)) {
                        Text(
                            text = "Missed Safety Check-In · Silent Default",
                            style = MaterialTheme.typography.bodyMedium.copy(fontWeight = FontWeight.Medium),
                            color = palette.ink
                        )
                        Text(
                            text = if (deadManSilentDefault) "Silent Stealth (covert 5-min pings)" else "Loud Panic Siren",
                            style = MaterialTheme.typography.bodySmall,
                            color = palette.inkMuted
                        )
                    }
                    ClaySwitch(
                        checked = deadManSilentDefault,
                        onCheckedChange = {
                            deadManSilentDefault = it
                            SentinelSecurityStore.setSosDeadManSilentDefault(context, it)
                        },
                        modifier = Modifier.testTag("sos_deadman_silent_switch")
                    )
                }

                HorizontalDivider(thickness = 0.8.dp, color = palette.divider)

                // Stealth Voice Codeword (hashed only) + Duress PIN
                Text(
                    text = if (hasCodeword) "Stealth Voice Codeword set (always silent · SHA-256 hashed)" else "Stealth Voice Duress Codeword",
                    style = MaterialTheme.typography.labelLarge,
                    color = if (hasCodeword) palette.tealAccentText else palette.ink
                )
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.spacedBy(8.dp),
                    verticalAlignment = Alignment.CenterVertically
                ) {
                    ClayTextField(
                        value = codewordDraft,
                        onValueChange = { codewordDraft = it },
                        placeholder = "e.g. red umbrella tonight",
                        modifier = Modifier
                            .weight(1f)
                            .testTag("sos_codeword_input")
                    )
                    ClayButtonContainer(
                        modifier = Modifier
                            .height(48.dp)
                            .testTag("sos_codeword_save_button"),
                        tone = ClayTone.SOFT,
                        cornerRadius = 13.dp,
                        onClick = {
                            if (SentinelSecurityStore.setStealthVoiceCodeword(context, codewordDraft)) {
                                hasCodeword = true
                                codewordDraft = ""
                                onShowToast("Stealth Voice Codeword saved securely.")
                            } else {
                                onShowToast("Enter at least 4 characters for the codeword.")
                            }
                        }
                    ) {
                        Text(
                            text = "Save",
                            style = MaterialTheme.typography.labelLarge,
                            color = palette.ink,
                            modifier = Modifier.padding(horizontal = 12.dp)
                        )
                    }
                }

                Text(
                    text = if (hasDuressPin) "Duress Fake-Cancel PIN set (must differ from Master PIN)" else "Duress / Fake-Cancel PIN (covertly keeps SOS active)",
                    style = MaterialTheme.typography.labelLarge,
                    color = if (hasDuressPin) palette.tealAccentText else palette.ink
                )
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.spacedBy(8.dp),
                    verticalAlignment = Alignment.CenterVertically
                ) {
                    ClayTextField(
                        value = duressPinDraft,
                        onValueChange = { duressPinDraft = it.filter { ch -> ch.isDigit() }.take(12) },
                        placeholder = "4–12 digit Duress PIN",
                        visualTransformation = PasswordVisualTransformation(),
                        modifier = Modifier
                            .weight(1f)
                            .testTag("sos_duress_pin_input")
                    )
                    ClayButtonContainer(
                        modifier = Modifier
                            .height(48.dp)
                            .testTag("sos_duress_pin_save_button"),
                        tone = ClayTone.SOFT,
                        cornerRadius = 13.dp,
                        onClick = {
                            if (SentinelSecurityStore.setDuressPin(context, duressPinDraft)) {
                                hasDuressPin = true
                                duressPinDraft = ""
                                onShowToast("Duress PIN saved securely.")
                            } else {
                                onShowToast("Use 4–12 digits different from Master PIN.")
                            }
                        }
                    ) {
                        Text(
                            text = "Save",
                            style = MaterialTheme.typography.labelLarge,
                            color = palette.ink,
                            modifier = Modifier.padding(horizontal = 12.dp)
                        )
                    }
                }

                HorizontalDivider(thickness = 0.8.dp, color = palette.divider)

                // Trusted Emergency Contacts (up to 5)
                Text(
                    text = "Trusted Emergency Contacts (${trustedContacts.size}/5)",
                    style = MaterialTheme.typography.labelLarge,
                    color = palette.ink
                )
                trustedContacts.forEach { contact ->
                    Row(
                        modifier = Modifier
                            .fillMaxWidth()
                            .claySoftSurface(palette, cornerRadius = 14.dp)
                            .padding(horizontal = 12.dp, vertical = 8.dp),
                        horizontalArrangement = Arrangement.SpaceBetween,
                        verticalAlignment = Alignment.CenterVertically
                    ) {
                        Column(modifier = Modifier.weight(1f)) {
                            Text(
                                text = contact.name,
                                style = MaterialTheme.typography.bodyMedium.copy(fontWeight = FontWeight.SemiBold),
                                color = palette.ink
                            )
                            Text(
                                text = contact.phoneNumber,
                                style = MaterialTheme.typography.labelSmall,
                                color = palette.inkMuted
                            )
                        }
                        ClayButtonContainer(
                            modifier = Modifier.size(48.dp),
                            tone = ClayTone.SOFT,
                            cornerRadius = 12.dp,
                            onClick = {
                                val updated = trustedContacts.filterNot { it.id == contact.id }
                                SentinelSecurityStore.saveTrustedContacts(context, updated)
                                trustedContacts = updated
                            }
                        ) {
                            Icon(
                                imageVector = Icons.Filled.DeleteOutline,
                                contentDescription = "Remove emergency contact",
                                tint = palette.dangerMid,
                                modifier = Modifier.size(18.dp)
                            )
                        }
                    }
                }

                if (trustedContacts.size < 5) {
                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        horizontalArrangement = Arrangement.spacedBy(8.dp),
                        verticalAlignment = Alignment.CenterVertically
                    ) {
                        ClayTextField(
                            value = contactNameDraft,
                            onValueChange = { contactNameDraft = it },
                            placeholder = "Name",
                            modifier = Modifier
                                .weight(1f)
                                .testTag("sos_contact_name_input")
                        )
                        ClayTextField(
                            value = contactPhoneDraft,
                            onValueChange = { contactPhoneDraft = it },
                            placeholder = "+91...",
                            modifier = Modifier
                                .weight(1.1f)
                                .testTag("sos_contact_phone_input")
                        )
                        ClayButtonContainer(
                            modifier = Modifier
                                .size(48.dp)
                                .testTag("sos_contact_add_button"),
                            tone = ClayTone.PRIMARY,
                            cornerRadius = 13.dp,
                            onClick = {
                                val phone = contactPhoneDraft.trim()
                                if (phone.length >= 6) {
                                    val next = trustedContacts + TrustedEmergencyContact(
                                        id = "em_${UUID.randomUUID().toString().take(8)}",
                                        name = contactNameDraft.trim().ifBlank { phone },
                                        phoneNumber = phone
                                    )
                                    SentinelSecurityStore.saveTrustedContacts(context, next)
                                    trustedContacts = next
                                    contactNameDraft = ""
                                    contactPhoneDraft = ""
                                } else {
                                    onShowToast("Enter a valid phone number.")
                                }
                            }
                        ) {
                            Icon(
                                imageVector = Icons.Filled.Add,
                                contentDescription = "Add trusted contact",
                                tint = Color.White,
                                modifier = Modifier.size(18.dp)
                            )
                        }
                    }
                }
            }
        }

        // =====================================================================
        // PILLAR 3: MILITARY-GRADE PC VAULT (2-OF-2 PHONE 2FA + BIP-39)
        // =====================================================================
        item(key = "sec_pc_vault_label") {
            ClaySectionLabel("Military-Grade PC Vault (AES-256-GCM)")
        }

        item(key = "pc_vault_card") {
            Column(
                modifier = Modifier
                    .fillMaxWidth()
                    .claySurface(palette, cornerRadius = 22.dp, elevationDp = 5.dp)
                    .padding(16.dp),
                verticalArrangement = Arrangement.spacedBy(12.dp)
            ) {
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.SpaceBetween,
                    verticalAlignment = Alignment.CenterVertically
                ) {
                    Row(
                        modifier = Modifier.weight(1f),
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.spacedBy(10.dp)
                    ) {
                        Box(
                            modifier = Modifier
                                .size(40.dp)
                                .clayIconTile(
                                    palette = palette,
                                    tone = if (vaultSnapshot.unlocked) ClayTone.TEAL else ClayTone.SOFT,
                                    cornerRadius = 13.dp
                                ),
                            contentAlignment = Alignment.Center
                        ) {
                            Icon(
                                imageVector = if (vaultSnapshot.unlocked) Icons.Filled.LockOpen else Icons.Filled.Lock,
                                contentDescription = "PC Vault state",
                                tint = if (vaultSnapshot.unlocked) Color.White else palette.terracottaAccentText,
                                modifier = Modifier.size(19.dp)
                            )
                        }
                        Column {
                            Text(
                                text = if (vaultSnapshot.unlocked) {
                                    "PC Vault Unlocked (${vaultSnapshot.fileCount} files)"
                                } else if (vaultSnapshot.hasPhoneShareB) {
                                    "PC Vault Locked · Phone 2FA Ready"
                                } else {
                                    "PC Vault Not Initialized"
                                },
                                style = MaterialTheme.typography.titleMedium,
                                color = palette.ink
                            )
                            Text(
                                text = vaultSnapshot.lastStatusMessage,
                                style = MaterialTheme.typography.bodySmall,
                                color = palette.inkMuted,
                                maxLines = 2,
                                overflow = TextOverflow.Ellipsis
                            )
                        }
                    }

                    ClayButtonContainer(
                        modifier = Modifier
                            .height(48.dp)
                            .testTag("pc_vault_panic_lock_button"),
                        tone = ClayTone.DANGER,
                        cornerRadius = 13.dp,
                        onClick = {
                            scope.launch {
                                val (_, msg) = PcVaultController.panicLockPcVault(context)
                                onShowToast(msg)
                            }
                        }
                    ) {
                        Text(
                            text = "Panic Lock",
                            style = MaterialTheme.typography.labelLarge,
                            color = Color.White,
                            modifier = Modifier.padding(horizontal = 12.dp)
                        )
                    }
                }

                // ONE-TIME 24-word BIP-39 Recovery Phrase Banner (cleared immediately on acknowledgement)
                val oneTimePhrase = vaultSnapshot.pendingOneTimeMnemonic24
                AnimatedVisibility(visible = !oneTimePhrase.isNullOrBlank()) {
                    Column(
                        modifier = Modifier
                            .fillMaxWidth()
                            .clayInset(palette, cornerRadius = 16.dp)
                            .border(1.dp, palette.terracottaMid.copy(alpha = 0.5f), RoundedCornerShape(16.dp))
                            .padding(12.dp),
                        verticalArrangement = Arrangement.spacedBy(8.dp)
                    ) {
                        Text(
                            text = "24-Word Offline Recovery Phrase (Shown ONCE — Write on Paper)",
                            style = MaterialTheme.typography.labelLarge,
                            color = palette.terracottaAccentText
                        )
                        Text(
                            text = oneTimePhrase.orEmpty(),
                            style = MaterialTheme.typography.bodySmall.copy(
                                fontFamily = JetBrainsMonoFontFamily,
                                lineHeight = 19.sp
                            ),
                            color = palette.ink,
                            modifier = Modifier.testTag("pc_vault_bip39_one_time_text")
                        )
                        ClayButtonContainer(
                            modifier = Modifier
                                .fillMaxWidth()
                                .height(48.dp)
                                .testTag("pc_vault_ack_bip39_button"),
                            tone = ClayTone.PRIMARY,
                            cornerRadius = 13.dp,
                            onClick = {
                                PcVaultController.acknowledgeOneTimeMnemonic()
                                onShowToast("24-word phrase cleared from memory forever.")
                            }
                        ) {
                            Text(
                                text = "I wrote it down — Hide Forever",
                                style = MaterialTheme.typography.labelLarge,
                                color = Color.White
                            )
                        }
                    }
                }

                // Auto-lock timings (Default: 30s phone disconnect grace & 10m idle)
                Text(
                    text = "Auto-Lock Policy · ${vaultDisconnectGraceSec}s disconnect grace · ${vaultIdleTimeoutMin}m idle · instant on Win+L/Sleep",
                    style = MaterialTheme.typography.labelSmall,
                    color = palette.inkMuted
                )
                FlowRow(
                    horizontalArrangement = Arrangement.spacedBy(8.dp),
                    verticalArrangement = Arrangement.spacedBy(8.dp)
                ) {
                    listOf(15, 30, 60).forEach { sec ->
                        val active = vaultDisconnectGraceSec == sec
                        ClayButtonContainer(
                            modifier = Modifier.height(38.dp),
                            tone = if (active) ClayTone.TEAL else ClayTone.SOFT,
                            cornerRadius = 11.dp,
                            enforceMinTouchTarget = false,
                            onClick = {
                                vaultDisconnectGraceSec = sec
                                SentinelSecurityStore.setVaultDisconnectGraceSec(context, sec)
                            }
                        ) {
                            Text(
                                text = "${sec}s grace",
                                style = MaterialTheme.typography.labelMedium,
                                color = if (active) Color.White else palette.ink,
                                modifier = Modifier.padding(horizontal = 10.dp)
                            )
                        }
                    }
                    listOf(5, 10, 15).forEach { min ->
                        val active = vaultIdleTimeoutMin == min
                        ClayButtonContainer(
                            modifier = Modifier.height(38.dp),
                            tone = if (active) ClayTone.PRIMARY else ClayTone.SOFT,
                            cornerRadius = 11.dp,
                            enforceMinTouchTarget = false,
                            onClick = {
                                vaultIdleTimeoutMin = min
                                SentinelSecurityStore.setVaultIdleTimeoutMin(context, min)
                            }
                        ) {
                            Text(
                                text = "${min}m idle",
                                style = MaterialTheme.typography.labelMedium,
                                color = if (active) Color.White else palette.ink,
                                modifier = Modifier.padding(horizontal = 10.dp)
                            )
                        }
                    }
                }

                HorizontalDivider(thickness = 0.8.dp, color = palette.divider)

                // Init / Unlock Vault with 2-of-2 Phone Share B
                ClayTextField(
                    value = vaultPinDraft,
                    onValueChange = { vaultPinDraft = it },
                    placeholder = "Vault PIN (min 6 chars)",
                    visualTransformation = PasswordVisualTransformation(),
                    modifier = Modifier
                        .fillMaxWidth()
                        .testTag("pc_vault_pin_input")
                )
                if (!vaultSnapshot.hasPhoneShareB) {
                    ClayTextField(
                        value = vaultDecoyPinDraft,
                        onValueChange = { vaultDecoyPinDraft = it },
                        placeholder = "Optional Decoy Vault PIN",
                        visualTransformation = PasswordVisualTransformation(),
                        modifier = Modifier
                            .fillMaxWidth()
                            .testTag("pc_vault_decoy_pin_input")
                    )
                }

                Row(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.spacedBy(8.dp)
                ) {
                    if (!vaultSnapshot.hasPhoneShareB) {
                        ClayButtonContainer(
                            modifier = Modifier
                                .weight(1f)
                                .height(48.dp)
                                .testTag("pc_vault_init_button"),
                            tone = ClayTone.PRIMARY,
                            cornerRadius = 14.dp,
                            onClick = {
                                scope.launch {
                                    val (_, msg) = PcVaultController.initializePcVault(
                                        context = context,
                                        realPin = vaultPinDraft,
                                        decoyPin = vaultDecoyPinDraft.takeIf { it.isNotBlank() }
                                    )
                                    vaultPinDraft = ""
                                    vaultDecoyPinDraft = ""
                                    onShowToast(msg)
                                }
                            }
                        ) {
                            Text(
                                text = "Initialize PC Vault",
                                style = MaterialTheme.typography.labelLarge,
                                color = Color.White
                            )
                        }
                    } else {
                        ClayButtonContainer(
                            modifier = Modifier
                                .weight(1f)
                                .height(48.dp)
                                .testTag("pc_vault_unlock_2fa_button"),
                            tone = ClayTone.TEAL,
                            cornerRadius = 14.dp,
                            onClick = {
                                launchStrongBiometricPrompt(
                                    title = "Approve PC Vault 2FA Unlock",
                                    subtitle = "Release Phone Share B over pinned WSS"
                                ) {
                                    scope.launch {
                                        val (_, msg) = PcVaultController.unlockPcVaultWithPhone2Fa(
                                            context = context,
                                            pin = vaultPinDraft,
                                            biometricClassUsed = BiometricManager.Authenticators.BIOMETRIC_STRONG
                                        )
                                        vaultPinDraft = ""
                                        onShowToast(msg)
                                    }
                                }
                            }
                        ) {
                            Row(
                                verticalAlignment = Alignment.CenterVertically,
                                horizontalArrangement = Arrangement.spacedBy(6.dp)
                            ) {
                                Icon(
                                    imageVector = Icons.Filled.VerifiedUser,
                                    contentDescription = "Unlock with Phone 2FA",
                                    tint = Color.White,
                                    modifier = Modifier.size(16.dp)
                                )
                                Text(
                                    text = "Unlock (Phone 2FA)",
                                    style = MaterialTheme.typography.labelLarge,
                                    color = Color.White
                                )
                            }
                        }
                    }

                    ClayButtonContainer(
                        modifier = Modifier
                            .height(48.dp)
                            .testTag("pc_vault_toggle_bip39_recovery_button"),
                        tone = ClayTone.SOFT,
                        cornerRadius = 14.dp,
                        onClick = { showBip39RecoveryPanel = !showBip39RecoveryPanel }
                    ) {
                        Row(
                            modifier = Modifier.padding(horizontal = 12.dp),
                            verticalAlignment = Alignment.CenterVertically,
                            horizontalArrangement = Arrangement.spacedBy(5.dp)
                        ) {
                            Icon(
                                imageVector = Icons.Filled.Key,
                                contentDescription = "BIP-39 Recovery",
                                tint = palette.terracottaAccentText,
                                modifier = Modifier.size(15.dp)
                            )
                            Text(
                                text = "Recover",
                                style = MaterialTheme.typography.labelLarge,
                                color = palette.ink
                            )
                        }
                    }
                }

                AnimatedVisibility(visible = showBip39RecoveryPanel) {
                    Column(
                        modifier = Modifier
                            .fillMaxWidth()
                            .clayInset(palette, cornerRadius = 16.dp)
                            .padding(12.dp),
                        verticalArrangement = Arrangement.spacedBy(8.dp)
                    ) {
                        Text(
                            text = "Offline 24-Word BIP-39 Vault Recovery",
                            style = MaterialTheme.typography.labelLarge,
                            color = palette.ink
                        )
                        ClayTextField(
                            value = bip39RecoveryDraft,
                            onValueChange = { bip39RecoveryDraft = it },
                            placeholder = "Enter 24-word recovery phrase",
                            modifier = Modifier
                                .fillMaxWidth()
                                .testTag("pc_vault_bip39_recovery_input")
                        )
                        ClayTextField(
                            value = bip39NewPinDraft,
                            onValueChange = { bip39NewPinDraft = it },
                            placeholder = "New Vault PIN (min 6 chars)",
                            visualTransformation = PasswordVisualTransformation(),
                            modifier = Modifier
                                .fillMaxWidth()
                                .testTag("pc_vault_bip39_new_pin_input")
                        )
                        ClayButtonContainer(
                            modifier = Modifier
                                .fillMaxWidth()
                                .height(48.dp)
                                .testTag("pc_vault_bip39_recover_submit_button"),
                            tone = ClayTone.PRIMARY,
                            cornerRadius = 13.dp,
                            onClick = {
                                scope.launch {
                                    val (ok, msg) = PcVaultController.recoverPcVaultWithBip39(
                                        context = context,
                                        mnemonic24 = bip39RecoveryDraft,
                                        newPin = bip39NewPinDraft
                                    )
                                    if (ok) {
                                        bip39RecoveryDraft = ""
                                        bip39NewPinDraft = ""
                                        showBip39RecoveryPanel = false
                                    }
                                    onShowToast(msg)
                                }
                            }
                        ) {
                            Text(
                                text = "Recover Vault & Re-Pair Phone",
                                style = MaterialTheme.typography.labelLarge,
                                color = Color.White
                            )
                        }
                    }
                }
            }
        }

        // =====================================================================
        // PRIVATE ENCRYPTED INTRUDER EVIDENCE VIEWER (ZERO GALLERY LEAK)
        // =====================================================================
        item(key = "sec_evidence_label") {
            ClaySectionLabel("Encrypted Intruder Evidence (${evidenceRecords.size})")
        }

        item(key = "intruder_evidence_card") {
            Column(
                modifier = Modifier
                    .fillMaxWidth()
                    .claySurface(palette, cornerRadius = 22.dp, elevationDp = 5.dp)
                    .padding(16.dp),
                verticalArrangement = Arrangement.spacedBy(10.dp)
            ) {
                Row(
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(8.dp)
                ) {
                    Icon(
                        imageVector = Icons.Filled.GppGood,
                        contentDescription = null,
                        tint = palette.tealAccentText,
                        modifier = Modifier.size(18.dp)
                    )
                    Text(
                        text = "AES-256-GCM · Private .nomedia Vault · Zero Cloud/Gallery Leak",
                        style = MaterialTheme.typography.labelSmall,
                        color = palette.tealAccentText
                    )
                }

                if (evidenceRecords.isEmpty()) {
                    Text(
                        text = "No intruder captures recorded. Sharpest 3-frame burst captures will appear here privately when Sentinel triggers.",
                        style = MaterialTheme.typography.bodySmall,
                        color = palette.inkMuted
                    )
                } else {
                    evidenceRecords.take(8).forEach { rec ->
                        Row(
                            modifier = Modifier
                                .fillMaxWidth()
                                .claySoftSurface(palette, cornerRadius = 14.dp)
                                .padding(12.dp),
                            verticalAlignment = Alignment.CenterVertically,
                            horizontalArrangement = Arrangement.spacedBy(10.dp)
                        ) {
                            Box(
                                modifier = Modifier
                                    .size(36.dp)
                                    .clip(CircleShape)
                                    .background(palette.insetTop),
                                contentAlignment = Alignment.Center
                            ) {
                                Icon(
                                    imageVector = Icons.Filled.PhotoCamera,
                                    contentDescription = "Encrypted intruder capture",
                                    tint = palette.terracottaAccentText,
                                    modifier = Modifier.size(18.dp)
                                )
                            }
                            Column(modifier = Modifier.weight(1f)) {
                                Text(
                                    text = "${rec.triggerMode} · Battery ${rec.batteryPercent}%",
                                    style = MaterialTheme.typography.labelLarge,
                                    color = palette.ink
                                )
                                Text(
                                    text = "IST: ${rec.capturedAtIstIso}",
                                    style = MaterialTheme.typography.labelSmall,
                                    color = palette.inkMuted,
                                    maxLines = 1,
                                    overflow = TextOverflow.Ellipsis
                                )
                                Text(
                                    text = String.format(
                                        java.util.Locale.US,
                                        "Sharpness %.1f · Encrypted",
                                        rec.sharpnessVariance
                                    ),
                                    style = MaterialTheme.typography.labelSmall,
                                    color = palette.tealAccentText
                                )
                            }
                        }
                    }
                }
            }
        }
    }
}
