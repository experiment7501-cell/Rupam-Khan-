package com.jarvis.assistant.ui.sheets

import android.graphics.BitmapFactory
import androidx.compose.animation.AnimatedVisibility
import androidx.compose.foundation.Image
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
import androidx.compose.material.icons.filled.AdminPanelSettings
import androidx.compose.material.icons.filled.BatteryChargingFull
import androidx.compose.material.icons.filled.CheckCircle
import androidx.compose.material.icons.filled.DeleteOutline
import androidx.compose.material.icons.filled.GppGood
import androidx.compose.material.icons.filled.NotificationsActive
import androidx.compose.material.icons.filled.PhotoCamera
import androidx.compose.material.icons.filled.Shield
import androidx.compose.material.icons.filled.Visibility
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
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.jarvis.assistant.sentinel.IntruderSelfieCaptureEngine
import com.jarvis.assistant.sentinel.SentinelGuardMode
import com.jarvis.assistant.sentinel.SentinelGuardService
import com.jarvis.assistant.sentinel.SentinelLifecycleState
import com.jarvis.assistant.sentinel.SentinelSecurityStore
import com.jarvis.assistant.sentinel.SmartGuardDeviceAdminReceiver
import com.jarvis.assistant.ui.theme.ClayButtonContainer
import com.jarvis.assistant.ui.theme.ClaySectionLabel
import com.jarvis.assistant.ui.theme.ClaySheetHeader
import com.jarvis.assistant.ui.theme.ClaySwitch
import com.jarvis.assistant.ui.theme.ClayTone
import com.jarvis.assistant.ui.theme.JarvisTheme
import com.jarvis.assistant.ui.theme.clayIconTile
import com.jarvis.assistant.ui.theme.clayInset
import com.jarvis.assistant.ui.theme.claySoftSurface
import com.jarvis.assistant.ui.theme.claySurface
import java.util.Locale

/**
 * JARVIS V7 — Voice-First Smart Phone Guards Sheet.
 *
 * Lives cleanly inside Settings (plus opened from Smart Guards Quick Settings tile / notification):
 * - Charger Guard: target % chips (`80%`, `85%`, `90%`, `95%`) + disconnect alert in Gemini voice.
 * - Table Lift Guard: rejects `<150ms` bumps, speaks once on sustained lift, auto-disarms until re-armed.
 * - Local Intruder Selfie: counts failed lock-screen unlocks via DeviceAdminReceiver (`>= 2` triggers
 *   silent AES-256-GCM `.jenc` capture in private `.nomedia` vault; resets to `0` on valid unlock).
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

    val sentinelSnapshot by SentinelGuardService.snapshot.collectAsStateWithLifecycle()

    var enabledModes by remember { mutableStateOf(SentinelSecurityStore.getEnabledGuardModes(context)) }
    var chargerTargetPercent by remember { mutableIntStateOf(SentinelSecurityStore.getChargerTargetPercent(context)) }
    var evidenceRecords by remember { mutableStateOf(SentinelSecurityStore.getIntruderEvidenceRecords(context)) }
    var deviceAdminEnabled by remember { mutableStateOf(SmartGuardDeviceAdminReceiver.isAdminActive(context)) }
    var decryptedPreviewId by remember { mutableStateOf<String?>(null) }
    var decryptedPreviewBitmap by remember { mutableStateOf<androidx.compose.ui.graphics.ImageBitmap?>(null) }

    LaunchedEffect(Unit) {
        SentinelGuardService.syncFromStore(context)
        evidenceRecords = SentinelSecurityStore.getIntruderEvidenceRecords(context)
        deviceAdminEnabled = SmartGuardDeviceAdminReceiver.isAdminActive(context)
        chargerTargetPercent = SentinelSecurityStore.getChargerTargetPercent(context)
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
                            .height(48.dp)
                            .testTag("security_back_to_settings_button"),
                        tone = ClayTone.SOFT,
                        cornerRadius = 12.dp,
                        onClick = onBackToSettings
                    ) {
                        Row(
                            modifier = Modifier.padding(horizontal = 12.dp),
                            verticalAlignment = Alignment.CenterVertically,
                            horizontalArrangement = Arrangement.spacedBy(4.dp)
                        ) {
                            Icon(
                                imageVector = Icons.AutoMirrored.Filled.ArrowBack,
                                contentDescription = "Back to Settings",
                                tint = palette.ink,
                                modifier = Modifier.size(16.dp)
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
                    title = "Smart Phone Guards",
                    subtitle = "Voice-first charger target, table lift guard & local intruder selfie",
                    onDismiss = onDismiss,
                    closeContentDescription = "Close Smart Phone Guards"
                )
            }
        }

        // =====================================================================
        // SMART PHONE GUARDS MASTER CARD (1-TAP FREE ARM / DISARM)
        // =====================================================================
        item(key = "sec_sentinel_label") {
            ClaySectionLabel("Smart Phone Guards")
        }

        item(key = "sentinel_guard_card") {
            val isArmedOrAlerted = sentinelSnapshot.lifecycleState != SentinelLifecycleState.DISARMED
            val isAlerted = sentinelSnapshot.lifecycleState == SentinelLifecycleState.ALERTED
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
                                        isAlerted -> ClayTone.TERRACOTTA
                                        isArmedOrAlerted -> ClayTone.PRIMARY
                                        else -> ClayTone.SOFT
                                    },
                                    cornerRadius = 13.dp
                                ),
                            contentAlignment = Alignment.Center
                        ) {
                            Icon(
                                imageVector = if (isAlerted) Icons.Filled.NotificationsActive else Icons.Filled.Shield,
                                contentDescription = "Smart Guards status",
                                tint = if (isArmedOrAlerted) Color.White else palette.terracottaAccentText,
                                modifier = Modifier.size(20.dp)
                            )
                        }
                        Column {
                            Text(
                                text = when (sentinelSnapshot.lifecycleState) {
                                    SentinelLifecycleState.ALERTED -> "Guard Alert Spoken"
                                    SentinelLifecycleState.ARMED -> "Smart Guards Armed"
                                    SentinelLifecycleState.DISARMED -> "Smart Guards Standby"
                                },
                                style = MaterialTheme.typography.titleMedium,
                                color = palette.ink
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

                    ClayButtonContainer(
                        modifier = Modifier
                            .height(48.dp)
                            .testTag("sentinel_arm_button"),
                        tone = if (isArmedOrAlerted) ClayTone.SOFT else ClayTone.PRIMARY,
                        cornerRadius = 14.dp,
                        onClick = {
                            if (isArmedOrAlerted) {
                                val res = SentinelGuardService.attemptDisarm(context)
                                SentinelGuardService.startServiceAction(context, SentinelGuardService.ACTION_STOP_ALL_IF_IDLE)
                                onShowToast(res.message)
                            } else {
                                SentinelGuardService.armSentinel(context, enabledModes)
                                SentinelGuardService.startServiceAction(context, SentinelGuardService.ACTION_ARM_SENTINEL)
                                onShowToast("Smart Phone Guards armed.")
                            }
                        }
                    ) {
                        Text(
                            text = if (isArmedOrAlerted) "Disarm" else "Arm Guards",
                            style = MaterialTheme.typography.labelLarge,
                            color = if (isArmedOrAlerted) palette.ink else Color.White,
                            modifier = Modifier.padding(horizontal = 14.dp)
                        )
                    }
                }

                AnimatedVisibility(visible = sentinelSnapshot.tableGuardAutoDisarmed) {
                    Text(
                        text = "Table Lift Guard spoke once on pickup and auto-disarmed until you re-arm.",
                        style = MaterialTheme.typography.labelSmall,
                        color = palette.tealAccentText
                    )
                }

                HorizontalDivider(thickness = 0.8.dp, color = palette.divider)

                SentinelGuardMode.entries.forEach { mode ->
                    val checked = mode in enabledModes
                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        horizontalArrangement = Arrangement.SpaceBetween,
                        verticalAlignment = Alignment.CenterVertically
                    ) {
                        Column(
                            modifier = Modifier
                                .weight(1f)
                                .padding(end = 10.dp)
                        ) {
                            Text(
                                text = mode.displayLabel,
                                style = MaterialTheme.typography.bodyLarge.copy(fontSize = 14.sp, fontWeight = FontWeight.Medium),
                                color = palette.ink
                            )
                            Text(
                                text = when (mode) {
                                    SentinelGuardMode.CHARGER_GUARD ->
                                        "Calm voice alert at $chargerTargetPercent% target or disconnect (3s grace)"
                                    SentinelGuardMode.TABLE_MOTION_GUARD ->
                                        "Ignores <150ms bumps; speaks once on lift & auto-disarms until re-armed"
                                    SentinelGuardMode.INTRUDER_SELFIE ->
                                        "Silent front-camera AES-256 selfie after 2 wrong unlock tries (fails: ${sentinelSnapshot.failedUnlockAttempts})"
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
                                SentinelGuardService.syncFromStore(context)
                            },
                            modifier = Modifier.testTag("sentinel_mode_toggle_${mode.wireValue.lowercase()}")
                        )
                    }
                }

                HorizontalDivider(thickness = 0.8.dp, color = palette.divider)

                // Charger Target Percentage Selector (80% / 85% / 90% / 95%)
                Row(
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(8.dp)
                ) {
                    Icon(
                        imageVector = Icons.Filled.BatteryChargingFull,
                        contentDescription = null,
                        tint = palette.tealAccentText,
                        modifier = Modifier.size(18.dp)
                    )
                    Text(
                        text = "Charger Target Voice Alert ($chargerTargetPercent%)",
                        style = MaterialTheme.typography.labelLarge,
                        color = palette.ink
                    )
                }

                FlowRow(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.spacedBy(8.dp),
                    verticalArrangement = Arrangement.spacedBy(8.dp)
                ) {
                    SentinelSecurityStore.ALLOWED_CHARGER_TARGETS.forEach { pct ->
                        val selected = chargerTargetPercent == pct
                        ClayButtonContainer(
                            modifier = Modifier
                                .height(48.dp)
                                .testTag("charger_target_$pct"),
                            tone = if (selected) ClayTone.TEAL else ClayTone.SOFT,
                            cornerRadius = 13.dp,
                            onClick = {
                                chargerTargetPercent = SentinelGuardService.updateChargerTargetPercent(context, pct)
                                onShowToast("Charger target alert set to $chargerTargetPercent%.")
                            }
                        ) {
                            Text(
                                text = "$pct%",
                                style = MaterialTheme.typography.labelLarge,
                                color = if (selected) Color.White else palette.ink,
                                modifier = Modifier.padding(horizontal = 14.dp)
                            )
                        }
                    }
                }

                HorizontalDivider(thickness = 0.8.dp, color = palette.divider)

                // Lock-Screen Device Admin Watch Status for Local Intruder Selfie
                Row(
                    modifier = Modifier
                        .fillMaxWidth()
                        .claySoftSurface(palette, cornerRadius = 14.dp)
                        .padding(12.dp),
                    horizontalArrangement = Arrangement.SpaceBetween,
                    verticalAlignment = Alignment.CenterVertically
                ) {
                    Row(
                        modifier = Modifier
                            .weight(1f)
                            .padding(end = 8.dp),
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.spacedBy(8.dp)
                    ) {
                        Icon(
                            imageVector = if (deviceAdminEnabled) Icons.Filled.CheckCircle else Icons.Filled.AdminPanelSettings,
                            contentDescription = "Lock-screen watcher status",
                            tint = if (deviceAdminEnabled) palette.tealAccentText else palette.terracottaAccentText,
                            modifier = Modifier.size(18.dp)
                        )
                        Column {
                            Text(
                                text = if (deviceAdminEnabled) {
                                    "Lock-Screen Watch Active"
                                } else {
                                    "Lock-Screen Watch Needed"
                                },
                                style = MaterialTheme.typography.labelLarge,
                                color = palette.ink
                            )
                            Text(
                                text = if (deviceAdminEnabled) {
                                    "Counts consecutive wrong unlocks (>= 2 triggers capture; resets to 0 on unlock)"
                                } else {
                                    "Grant Device Admin watch-login policy for wrong-PIN intruder selfie"
                                },
                                style = MaterialTheme.typography.labelSmall,
                                color = palette.inkMuted
                            )
                        }
                    }
                    if (!deviceAdminEnabled) {
                        ClayButtonContainer(
                            modifier = Modifier
                                .height(48.dp)
                                .testTag("intruder_enable_device_admin_button"),
                            tone = ClayTone.PRIMARY,
                            cornerRadius = 12.dp,
                            onClick = {
                                runCatching {
                                    context.startActivity(SmartGuardDeviceAdminReceiver.buildAddDeviceAdminIntent(context))
                                }.onFailure {
                                    onShowToast("Open Android Settings -> Device Admin apps to enable JARVIS Smart Guards.")
                                }
                            }
                        ) {
                            Text(
                                text = "Enable",
                                style = MaterialTheme.typography.labelLarge,
                                color = Color.White,
                                modifier = Modifier.padding(horizontal = 12.dp)
                            )
                        }
                    }
                }
            }
        }

        // =====================================================================
        // PRIVATE ENCRYPTED INTRUDER EVIDENCE VIEWER (AES-256-GCM / .NOMEDIA)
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
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.SpaceBetween,
                    verticalAlignment = Alignment.CenterVertically
                ) {
                    Row(
                        modifier = Modifier.weight(1f),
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
                    if (evidenceRecords.isNotEmpty()) {
                        ClayButtonContainer(
                            modifier = Modifier
                                .height(48.dp)
                                .testTag("intruder_clear_evidence_button"),
                            tone = ClayTone.SOFT,
                            cornerRadius = 12.dp,
                            onClick = {
                                IntruderSelfieCaptureEngine.deleteAllPrivateEvidenceFiles(context)
                                evidenceRecords = emptyList()
                                decryptedPreviewId = null
                                decryptedPreviewBitmap = null
                                SentinelGuardService.syncFromStore(context)
                                onShowToast("Encrypted intruder log cleared.")
                            }
                        ) {
                            Row(
                                modifier = Modifier.padding(horizontal = 10.dp),
                                verticalAlignment = Alignment.CenterVertically,
                                horizontalArrangement = Arrangement.spacedBy(4.dp)
                            ) {
                                Icon(
                                    imageVector = Icons.Filled.DeleteOutline,
                                    contentDescription = "Clear encrypted intruder log",
                                    tint = palette.dangerMid,
                                    modifier = Modifier.size(16.dp)
                                )
                                Text(
                                    text = "Clear",
                                    style = MaterialTheme.typography.labelLarge,
                                    color = palette.dangerMid
                                )
                            }
                        }
                    }
                }

                if (decryptedPreviewBitmap != null) {
                    Column(
                        modifier = Modifier
                            .fillMaxWidth()
                            .clayInset(palette, cornerRadius = 16.dp)
                            .border(1.dp, palette.tealMid.copy(alpha = 0.4f), RoundedCornerShape(16.dp))
                            .padding(10.dp),
                        verticalArrangement = Arrangement.spacedBy(8.dp)
                    ) {
                        Text(
                            text = "In-Memory Decrypted Preview (never saved to gallery)",
                            style = MaterialTheme.typography.labelSmall,
                            color = palette.tealAccentText
                        )
                        decryptedPreviewBitmap?.let { bmp ->
                            Image(
                                bitmap = bmp,
                                contentDescription = "Decrypted intruder photo preview",
                                contentScale = ContentScale.Crop,
                                modifier = Modifier
                                    .fillMaxWidth()
                                    .height(200.dp)
                                    .clip(RoundedCornerShape(12.dp))
                            )
                        }
                    }
                }

                if (evidenceRecords.isEmpty()) {
                    Text(
                        text = "No intruder captures recorded. Silent sharpest-frame captures appear here privately after 2 failed lock-screen attempts.",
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
                                        Locale.US,
                                        "Sharpness %.1f · AES-256-GCM",
                                        rec.sharpnessVariance
                                    ),
                                    style = MaterialTheme.typography.labelSmall,
                                    color = palette.tealAccentText
                                )
                            }
                            ClayButtonContainer(
                                modifier = Modifier.size(48.dp),
                                tone = if (decryptedPreviewId == rec.id) ClayTone.TEAL else ClayTone.SOFT,
                                cornerRadius = 12.dp,
                                onClick = {
                                    if (decryptedPreviewId == rec.id) {
                                        decryptedPreviewId = null
                                        decryptedPreviewBitmap = null
                                    } else {
                                        val bytes = IntruderSelfieCaptureEngine.decryptEvidenceBytes(context, rec)
                                        val bmp = bytes?.let {
                                            BitmapFactory.decodeByteArray(it, 0, it.size)?.asImageBitmap()
                                        }
                                        if (bmp != null) {
                                            decryptedPreviewId = rec.id
                                            decryptedPreviewBitmap = bmp
                                        } else {
                                            onShowToast("Encrypted evidence file unavailable.")
                                        }
                                    }
                                }
                            ) {
                                Icon(
                                    imageVector = Icons.Filled.Visibility,
                                    contentDescription = "Decrypt and view intruder photo in memory",
                                    tint = if (decryptedPreviewId == rec.id) Color.White else palette.ink,
                                    modifier = Modifier.size(18.dp)
                                )
                            }
                        }
                    }
                }
            }
        }
    }
}
