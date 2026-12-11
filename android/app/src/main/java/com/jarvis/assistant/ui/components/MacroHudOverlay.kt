package com.jarvis.assistant.ui.components

import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.animation.core.tween
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.animation.slideInVertically
import androidx.compose.animation.slideOutVertically
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.defaultMinSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.statusBarsPadding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Check
import androidx.compose.material.icons.filled.CheckCircle
import androidx.compose.material.icons.filled.Close
import androidx.compose.material.icons.filled.Edit
import androidx.compose.material.icons.filled.Pause
import androidx.compose.material.icons.filled.PlayArrow
import androidx.compose.material.icons.filled.Shield
import androidx.compose.material.icons.filled.SkipNext
import androidx.compose.material.icons.filled.Warning
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.Icon
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.ModalBottomSheet
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.OutlinedTextFieldDefaults
import androidx.compose.material3.Text
import androidx.compose.material3.rememberModalBottomSheetState
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableLongStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.jarvis.assistant.macro.MacroConfirmationRequest
import com.jarvis.assistant.macro.MacroExecutionPhase
import com.jarvis.assistant.macro.MacroExecutionState
import com.jarvis.assistant.macro.MacroRiskCategory
import com.jarvis.assistant.ui.theme.BricolageFontFamily
import com.jarvis.assistant.ui.theme.ClayButtonContainer
import com.jarvis.assistant.ui.theme.ClayTone
import com.jarvis.assistant.ui.theme.HapticStyle
import com.jarvis.assistant.ui.theme.JarvisHaptics
import com.jarvis.assistant.ui.theme.JarvisTheme
import com.jarvis.assistant.ui.theme.JetBrainsMonoFontFamily
import com.jarvis.assistant.ui.theme.PlusJakartaFontFamily
import com.jarvis.assistant.ui.theme.claySurface
import kotlinx.coroutines.delay
import kotlin.math.ceil
import kotlin.math.max

/**
 * Compact, non-intrusive Warm Cotton / Warm Espresso Sculpted 3D Clay floating HUD pill
 * displaying live sequential Macro Agent step progress (`Step 2/3: Opening YouTube...`)
 * with minimum 48dp touch-target Pause/Resume and Cancel controls.
 */
@Composable
fun MacroProgressHudPill(
    macroState: MacroExecutionState,
    onTogglePause: () -> Unit,
    onCancelAll: () -> Unit,
    onOpenConfirmation: () -> Unit,
    onDismissTerminal: () -> Unit,
    modifier: Modifier = Modifier
) {
    val palette = JarvisTheme.clay
    val context = LocalContext.current

    AnimatedVisibility(
        visible = macroState.isHudVisible,
        enter = fadeIn(tween(240, easing = EaseOutExpo)) +
            slideInVertically(tween(260, easing = EaseOutExpo)) { -it / 2 },
        exit = fadeOut(tween(180)) +
            slideOutVertically(tween(200)) { -it / 2 },
        modifier = modifier
            .statusBarsPadding()
            .padding(top = 60.dp, start = 14.dp, end = 14.dp)
    ) {
        val animatedProgress by animateFloatAsState(
            targetValue = macroState.progressFraction,
            animationSpec = tween(280),
            label = "macroProgress"
        )

        val accentColor = when (macroState.phase) {
            MacroExecutionPhase.AWAITING_CONFIRMATION,
            MacroExecutionPhase.PAUSED -> palette.terracottaAccentText
            MacroExecutionPhase.COMPLETED -> palette.successInk
            MacroExecutionPhase.FAILED,
            MacroExecutionPhase.CANCELLED -> palette.dangerMid
            else -> palette.tealAccentText
        }

        Column(
            modifier = Modifier
                .fillMaxWidth()
                .widthIn(max = 520.dp)
                .claySurface(palette, cornerRadius = 22.dp, elevationDp = 6.dp)
                .border(
                    width = 1.dp,
                    color = accentColor.copy(alpha = 0.24f),
                    shape = RoundedCornerShape(22.dp)
                )
                .clip(RoundedCornerShape(22.dp))
                .clickable(
                    enabled = macroState.phase == MacroExecutionPhase.AWAITING_CONFIRMATION || !macroState.isActive,
                    onClick = {
                        if (macroState.phase == MacroExecutionPhase.AWAITING_CONFIRMATION) {
                            onOpenConfirmation()
                        } else if (!macroState.isActive) {
                            onDismissTerminal()
                        }
                    }
                )
                .padding(horizontal = 14.dp, vertical = 10.dp)
                .testTag("macro_hud_pill")
        ) {
            Row(
                modifier = Modifier.fillMaxWidth(),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(10.dp)
            ) {
                // Status indicator badge
                Box(
                    modifier = Modifier
                        .size(34.dp)
                        .clip(CircleShape)
                        .background(accentColor.copy(alpha = 0.14f)),
                    contentAlignment = Alignment.Center
                ) {
                    when (macroState.phase) {
                        MacroExecutionPhase.PLANNING,
                        MacroExecutionPhase.RUNNING -> {
                            CircularProgressIndicator(
                                modifier = Modifier.size(18.dp),
                                strokeWidth = 2.2.dp,
                                color = accentColor,
                                trackColor = accentColor.copy(alpha = 0.22f)
                            )
                        }

                        MacroExecutionPhase.PAUSED -> {
                            Icon(
                                imageVector = Icons.Filled.Pause,
                                contentDescription = "Macro paused",
                                tint = accentColor,
                                modifier = Modifier.size(18.dp)
                            )
                        }

                        MacroExecutionPhase.AWAITING_CONFIRMATION -> {
                            Icon(
                                imageVector = Icons.Filled.Shield,
                                contentDescription = "Confirmation required",
                                tint = accentColor,
                                modifier = Modifier.size(18.dp)
                            )
                        }

                        MacroExecutionPhase.COMPLETED -> {
                            Icon(
                                imageVector = Icons.Filled.CheckCircle,
                                contentDescription = "Macro completed",
                                tint = accentColor,
                                modifier = Modifier.size(18.dp)
                            )
                        }

                        else -> {
                            Icon(
                                imageVector = Icons.Filled.Warning,
                                contentDescription = "Macro stopped",
                                tint = accentColor,
                                modifier = Modifier.size(18.dp)
                            )
                        }
                    }
                }

                // Step counter + live action headline
                Column(
                    modifier = Modifier.weight(1f),
                    verticalArrangement = Arrangement.spacedBy(2.dp)
                ) {
                    Row(
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.spacedBy(6.dp)
                    ) {
                        Text(
                            text = macroState.stepCounterLabel,
                            style = MaterialTheme.typography.labelSmall.copy(
                                fontFamily = JetBrainsMonoFontFamily,
                                fontWeight = FontWeight.SemiBold,
                                fontSize = 11.sp
                            ),
                            color = accentColor
                        )
                        if (macroState.phase == MacroExecutionPhase.PAUSED) {
                            Text(
                                text = "PAUSED",
                                style = MaterialTheme.typography.labelSmall.copy(
                                    fontFamily = JetBrainsMonoFontFamily,
                                    fontWeight = FontWeight.Bold,
                                    fontSize = 10.sp
                                ),
                                color = palette.terracottaAccentText
                            )
                        } else if (macroState.phase == MacroExecutionPhase.AWAITING_CONFIRMATION) {
                            Text(
                                text = "TAP TO REVIEW",
                                style = MaterialTheme.typography.labelSmall.copy(
                                    fontFamily = JetBrainsMonoFontFamily,
                                    fontWeight = FontWeight.Bold,
                                    fontSize = 10.sp
                                ),
                                color = palette.terracottaAccentText
                            )
                        }
                    }

                    Text(
                        text = macroState.statusHeadline.ifBlank {
                            macroState.activePlan?.summary ?: "Running sequential macro..."
                        },
                        style = MaterialTheme.typography.bodyMedium.copy(
                            fontFamily = PlusJakartaFontFamily,
                            fontWeight = FontWeight.SemiBold,
                            fontSize = 13.5.sp
                        ),
                        color = palette.ink,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis,
                        modifier = Modifier.testTag("macro_hud_status_text")
                    )
                }

                // Controls (minimum 48dp touch targets)
                if (macroState.isActive) {
                    if (macroState.phase == MacroExecutionPhase.RUNNING ||
                        macroState.phase == MacroExecutionPhase.PAUSED
                    ) {
                        val isPaused = macroState.phase == MacroExecutionPhase.PAUSED
                        Box(
                            modifier = Modifier
                                .defaultMinSize(minWidth = 48.dp, minHeight = 48.dp)
                                .clip(RoundedCornerShape(14.dp))
                                .background(palette.softBottom.copy(alpha = 0.85f))
                                .border(1.dp, palette.softBevel, RoundedCornerShape(14.dp))
                                .clickable(
                                    role = Role.Button,
                                    onClickLabel = if (isPaused) "Resume macro" else "Pause macro",
                                    onClick = {
                                        JarvisHaptics.perform(context, HapticStyle.LIGHT)
                                        onTogglePause()
                                    }
                                )
                                .testTag("macro_hud_pause_resume_button"),
                            contentAlignment = Alignment.Center
                        ) {
                            Icon(
                                imageVector = if (isPaused) Icons.Filled.PlayArrow else Icons.Filled.Pause,
                                contentDescription = if (isPaused) "Resume macro" else "Pause macro",
                                tint = palette.ink,
                                modifier = Modifier.size(20.dp)
                            )
                        }
                    }

                    Box(
                        modifier = Modifier
                            .defaultMinSize(minWidth = 48.dp, minHeight = 48.dp)
                            .clip(RoundedCornerShape(14.dp))
                            .background(palette.dangerTop.copy(alpha = 0.16f))
                            .border(1.dp, palette.dangerMid.copy(alpha = 0.32f), RoundedCornerShape(14.dp))
                            .clickable(
                                role = Role.Button,
                                onClickLabel = "Cancel macro",
                                onClick = {
                                    JarvisHaptics.perform(context, HapticStyle.MEDIUM)
                                    onCancelAll()
                                }
                            )
                            .testTag("macro_hud_cancel_button"),
                        contentAlignment = Alignment.Center
                    ) {
                        Icon(
                            imageVector = Icons.Filled.Close,
                            contentDescription = "Cancel macro",
                            tint = palette.dangerMid,
                            modifier = Modifier.size(20.dp)
                        )
                    }
                } else {
                    Box(
                        modifier = Modifier
                            .defaultMinSize(minWidth = 48.dp, minHeight = 48.dp)
                            .clip(RoundedCornerShape(14.dp))
                            .clickable(
                                role = Role.Button,
                                onClickLabel = "Dismiss macro status",
                                onClick = onDismissTerminal
                            )
                            .testTag("macro_hud_dismiss_button"),
                        contentAlignment = Alignment.Center
                    ) {
                        Icon(
                            imageVector = Icons.Filled.Close,
                            contentDescription = "Dismiss macro banner",
                            tint = palette.inkSecondary,
                            modifier = Modifier.size(18.dp)
                        )
                    }
                }
            }

            if (macroState.totalSteps > 0 && macroState.isActive) {
                Spacer(modifier = Modifier.height(8.dp))
                if (macroState.phase == MacroExecutionPhase.PLANNING) {
                    LinearProgressIndicator(
                        modifier = Modifier
                            .fillMaxWidth()
                            .height(4.dp)
                            .clip(RoundedCornerShape(4.dp)),
                        color = accentColor,
                        trackColor = palette.insetTop
                    )
                } else {
                    LinearProgressIndicator(
                        progress = { animatedProgress.coerceAtLeast(0.06f) },
                        modifier = Modifier
                            .fillMaxWidth()
                            .height(4.dp)
                            .clip(RoundedCornerShape(4.dp)),
                        color = accentColor,
                        trackColor = palette.insetTop
                    )
                }
            }
        }
    }
}

/**
 * High-Impact Macro Action Confirmation Sheet (Material 3 ModalBottomSheet in Warm Cotton / Warm Espresso Clay).
 *
 * Triggered ONLY for user-initiated Macro Agent steps flagged by `MacroSafetyGate`
 * (`SEND_MESSAGE`, `DELETE`, `PAYMENT_UPI`, `CALL_UNKNOWN`) — NEVER for background Auto-Reply.
 * Provides all 4 confirmed controls: Confirm, Edit Draft, Skip Step, and Cancel All.
 */
@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun MacroConfirmationBottomSheet(
    request: MacroConfirmationRequest,
    onConfirm: (editedPayload: String?) -> Unit,
    onSkipStep: () -> Unit,
    onCancelAll: () -> Unit,
    onDismissToBackground: () -> Unit
) {
    val palette = JarvisTheme.clay
    val context = LocalContext.current
    val sheetState = rememberModalBottomSheetState(skipPartiallyExpanded = true)

    var isEditingDraft by remember(request.stepId) { mutableStateOf(false) }
    var draftText by remember(request.stepId, request.draftPayload) {
        mutableStateOf(request.draftPayload)
    }
    var remainingSec by remember(request.stepId, request.expiresAtMs) {
        mutableLongStateOf(max(0L, ceil((request.expiresAtMs - System.currentTimeMillis()) / 1000.0).toLong()))
    }

    LaunchedEffect(request.stepId, request.expiresAtMs) {
        while (remainingSec > 0L) {
            delay(1000L)
            remainingSec = max(0L, ceil((request.expiresAtMs - System.currentTimeMillis()) / 1000.0).toLong())
        }
    }

    val riskAccent = when (request.riskCategory) {
        MacroRiskCategory.DELETE,
        MacroRiskCategory.PAYMENT_UPI -> palette.dangerMid
        MacroRiskCategory.CALL_UNKNOWN,
        MacroRiskCategory.SEND_MESSAGE -> palette.terracottaAccentText
        MacroRiskCategory.NONE -> palette.tealAccentText
    }

    ModalBottomSheet(
        onDismissRequest = onDismissToBackground,
        sheetState = sheetState,
        containerColor = if (palette.isDark) Color(0xFC211C18) else Color(0xFFFAF7F1),
        contentColor = palette.ink,
        scrimColor = if (palette.isDark) Color(0x99080605) else Color(0x66261C12),
        shape = RoundedCornerShape(topStart = 28.dp, topEnd = 28.dp)
    ) {
        Column(
            modifier = Modifier
                .fillMaxWidth()
                .widthIn(max = 560.dp)
                .verticalScroll(rememberScrollState())
                .navigationBarsPadding()
                .padding(horizontal = 20.dp, vertical = 10.dp)
                .testTag("macro_confirmation_sheet"),
            verticalArrangement = Arrangement.spacedBy(14.dp)
        ) {
            // Header row with Risk Badge + Step counter + Auto-pause countdown
            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.SpaceBetween,
                verticalAlignment = Alignment.CenterVertically
            ) {
                Row(
                    modifier = Modifier
                        .clip(RoundedCornerShape(12.dp))
                        .background(riskAccent.copy(alpha = 0.14f))
                        .border(1.dp, riskAccent.copy(alpha = 0.30f), RoundedCornerShape(12.dp))
                        .padding(horizontal = 10.dp, vertical = 5.dp),
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(6.dp)
                ) {
                    Icon(
                        imageVector = Icons.Filled.Shield,
                        contentDescription = null,
                        tint = riskAccent,
                        modifier = Modifier.size(14.dp)
                    )
                    Text(
                        text = request.riskCategory.badgeLabel.uppercase(),
                        style = MaterialTheme.typography.labelSmall.copy(
                            fontFamily = JetBrainsMonoFontFamily,
                            fontWeight = FontWeight.Bold,
                            fontSize = 11.sp
                        ),
                        color = riskAccent
                    )
                }

                Text(
                    text = "STEP ${request.stepNumber}/${request.totalSteps} · AUTO-PAUSE ${remainingSec}s",
                    style = MaterialTheme.typography.labelSmall.copy(
                        fontFamily = JetBrainsMonoFontFamily,
                        fontWeight = FontWeight.Medium,
                        fontSize = 11.sp
                    ),
                    color = palette.inkSecondary
                )
            }

            // Title & Safety Reason
            Column(verticalArrangement = Arrangement.spacedBy(4.dp)) {
                Text(
                    text = "Confirm High-Impact Action",
                    style = MaterialTheme.typography.headlineSmall.copy(
                        fontFamily = BricolageFontFamily,
                        fontWeight = FontWeight.Bold,
                        fontSize = 21.sp
                    ),
                    color = palette.ink
                )
                Text(
                    text = request.reason,
                    style = MaterialTheme.typography.bodyMedium.copy(
                        fontFamily = PlusJakartaFontFamily,
                        fontSize = 14.sp
                    ),
                    color = palette.inkSecondary
                )
            }

            // Target App & Recipient Details Card
            Column(
                modifier = Modifier
                    .fillMaxWidth()
                    .claySurface(palette, cornerRadius = 18.dp, elevationDp = 3.dp)
                    .padding(14.dp),
                verticalArrangement = Arrangement.spacedBy(8.dp)
            ) {
                if (request.targetApp.isNotBlank()) {
                    DetailLineRow(
                        label = "TARGET APP",
                        value = request.targetApp,
                        ink = palette.ink,
                        muted = palette.inkSecondary
                    )
                }
                if (request.recipientOrTarget.isNotBlank()) {
                    DetailLineRow(
                        label = if (request.riskCategory == MacroRiskCategory.SEND_MESSAGE) "RECIPIENT" else "TARGET",
                        value = request.recipientOrTarget,
                        ink = palette.ink,
                        muted = palette.inkSecondary
                    )
                }

                if (request.draftPayload.isNotBlank() || request.isPayloadEditable) {
                    Spacer(modifier = Modifier.height(2.dp))
                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        horizontalArrangement = Arrangement.SpaceBetween,
                        verticalAlignment = Alignment.CenterVertically
                    ) {
                        Text(
                            text = if (draftText != request.draftPayload) "DRAFT PAYLOAD (EDITED)" else "DRAFT PAYLOAD",
                            style = MaterialTheme.typography.labelSmall.copy(
                                fontFamily = JetBrainsMonoFontFamily,
                                fontWeight = FontWeight.SemiBold,
                                fontSize = 10.5.sp
                            ),
                            color = if (draftText != request.draftPayload) palette.tealAccentText else palette.inkSecondary
                        )
                        if (request.isPayloadEditable) {
                            Text(
                                text = "${draftText.length} chars",
                                style = MaterialTheme.typography.labelSmall.copy(
                                    fontFamily = JetBrainsMonoFontFamily,
                                    fontSize = 10.5.sp
                                ),
                                color = palette.inkMuted
                            )
                        }
                    }

                    if (isEditingDraft && request.isPayloadEditable) {
                        OutlinedTextField(
                            value = draftText,
                            onValueChange = { draftText = it },
                            modifier = Modifier
                                .fillMaxWidth()
                                .testTag("macro_confirm_draft_input"),
                            minLines = 2,
                            maxLines = 5,
                            placeholder = { Text("Edit message or text payload...") },
                            shape = RoundedCornerShape(14.dp),
                            colors = OutlinedTextFieldDefaults.colors(
                                focusedBorderColor = palette.tealAccentText,
                                unfocusedBorderColor = palette.insetBorder,
                                focusedTextColor = palette.ink,
                                unfocusedTextColor = palette.ink,
                                cursorColor = palette.tealAccentText
                            )
                        )
                    } else {
                        Box(
                            modifier = Modifier
                                .fillMaxWidth()
                                .clip(RoundedCornerShape(12.dp))
                                .background(palette.insetTop.copy(alpha = 0.65f))
                                .border(1.dp, palette.insetBorder, RoundedCornerShape(12.dp))
                                .padding(horizontal = 12.dp, vertical = 10.dp)
                        ) {
                            Text(
                                text = draftText.ifBlank { "(No text payload)" },
                                style = MaterialTheme.typography.bodyMedium.copy(
                                    fontFamily = PlusJakartaFontFamily,
                                    fontSize = 14.5.sp,
                                    fontWeight = FontWeight.Medium
                                ),
                                color = palette.ink,
                                modifier = Modifier.testTag("macro_confirm_draft_preview")
                            )
                        }
                    }
                }
            }

            // Primary Action Row: Confirm + Edit Draft
            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.spacedBy(10.dp)
            ) {
                ClayButtonContainer(
                    modifier = Modifier
                        .weight(1.35f)
                        .defaultMinSize(minHeight = 50.dp)
                        .testTag("macro_confirm_approve_button"),
                    tone = ClayTone.TEAL,
                    cornerRadius = 16.dp,
                    onClick = {
                        JarvisHaptics.perform(context, HapticStyle.SUCCESS)
                        val edited = if (request.isPayloadEditable) draftText.trim() else null
                        onConfirm(edited)
                    }
                ) {
                    Row(
                        modifier = Modifier
                            .fillMaxWidth()
                            .padding(horizontal = 14.dp, vertical = 13.dp),
                        horizontalArrangement = Arrangement.Center,
                        verticalAlignment = Alignment.CenterVertically
                    ) {
                        Icon(
                            imageVector = Icons.Filled.Check,
                            contentDescription = null,
                            tint = Color.White,
                            modifier = Modifier.size(18.dp)
                        )
                        Spacer(modifier = Modifier.width(6.dp))
                        Text(
                            text = "Confirm",
                            style = MaterialTheme.typography.labelLarge.copy(
                                fontFamily = PlusJakartaFontFamily,
                                fontWeight = FontWeight.Bold
                            ),
                            color = Color.White
                        )
                    }
                }

                if (request.isPayloadEditable) {
                    ClayButtonContainer(
                        modifier = Modifier
                            .weight(1f)
                            .defaultMinSize(minHeight = 50.dp)
                            .testTag("macro_confirm_edit_button"),
                        tone = ClayTone.SOFT,
                        cornerRadius = 16.dp,
                        onClick = {
                            JarvisHaptics.perform(context, HapticStyle.LIGHT)
                            isEditingDraft = !isEditingDraft
                        }
                    ) {
                        Row(
                            modifier = Modifier
                                .fillMaxWidth()
                                .padding(horizontal = 12.dp, vertical = 13.dp),
                            horizontalArrangement = Arrangement.Center,
                            verticalAlignment = Alignment.CenterVertically
                        ) {
                            Icon(
                                imageVector = Icons.Filled.Edit,
                                contentDescription = null,
                                tint = palette.ink,
                                modifier = Modifier.size(17.dp)
                            )
                            Spacer(modifier = Modifier.width(6.dp))
                            Text(
                                text = if (isEditingDraft) "Done Edit" else "Edit Draft",
                                style = MaterialTheme.typography.labelLarge.copy(
                                    fontFamily = PlusJakartaFontFamily,
                                    fontWeight = FontWeight.SemiBold
                                ),
                                color = palette.ink
                            )
                        }
                    }
                }
            }

            // Secondary Row: Skip Step + Cancel All
            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.spacedBy(10.dp)
            ) {
                ClayButtonContainer(
                    modifier = Modifier
                        .weight(1f)
                        .defaultMinSize(minHeight = 48.dp)
                        .testTag("macro_confirm_skip_button"),
                    tone = ClayTone.SOFT,
                    cornerRadius = 16.dp,
                    onClick = {
                        JarvisHaptics.perform(context, HapticStyle.LIGHT)
                        onSkipStep()
                    }
                ) {
                    Row(
                        modifier = Modifier
                            .fillMaxWidth()
                            .padding(horizontal = 12.dp, vertical = 12.dp),
                        horizontalArrangement = Arrangement.Center,
                        verticalAlignment = Alignment.CenterVertically
                    ) {
                        Icon(
                            imageVector = Icons.Filled.SkipNext,
                            contentDescription = null,
                            tint = palette.inkSecondary,
                            modifier = Modifier.size(18.dp)
                        )
                        Spacer(modifier = Modifier.width(6.dp))
                        Text(
                            text = "Skip Step",
                            style = MaterialTheme.typography.labelLarge.copy(
                                fontFamily = PlusJakartaFontFamily,
                                fontWeight = FontWeight.SemiBold
                            ),
                            color = palette.inkSecondary
                        )
                    }
                }

                ClayButtonContainer(
                    modifier = Modifier
                        .weight(1f)
                        .defaultMinSize(minHeight = 48.dp)
                        .testTag("macro_confirm_cancel_all_button"),
                    tone = ClayTone.DANGER,
                    cornerRadius = 16.dp,
                    onClick = {
                        JarvisHaptics.perform(context, HapticStyle.MEDIUM)
                        onCancelAll()
                    }
                ) {
                    Row(
                        modifier = Modifier
                            .fillMaxWidth()
                            .padding(horizontal = 12.dp, vertical = 12.dp),
                        horizontalArrangement = Arrangement.Center,
                        verticalAlignment = Alignment.CenterVertically
                    ) {
                        Icon(
                            imageVector = Icons.Filled.Close,
                            contentDescription = null,
                            tint = Color.White,
                            modifier = Modifier.size(18.dp)
                        )
                        Spacer(modifier = Modifier.width(6.dp))
                        Text(
                            text = "Cancel All",
                            style = MaterialTheme.typography.labelLarge.copy(
                                fontFamily = PlusJakartaFontFamily,
                                fontWeight = FontWeight.Bold
                            ),
                            color = Color.White
                        )
                    }
                }
            }

            Spacer(modifier = Modifier.height(6.dp))
        }
    }
}

@Composable
private fun DetailLineRow(
    label: String,
    value: String,
    ink: Color,
    muted: Color
) {
    Row(
        modifier = Modifier.fillMaxWidth(),
        horizontalArrangement = Arrangement.SpaceBetween,
        verticalAlignment = Alignment.CenterVertically
    ) {
        Text(
            text = label,
            style = MaterialTheme.typography.labelSmall.copy(
                fontFamily = JetBrainsMonoFontFamily,
                fontWeight = FontWeight.SemiBold,
                fontSize = 10.5.sp
            ),
            color = muted
        )
        Text(
            text = value,
            style = MaterialTheme.typography.bodyMedium.copy(
                fontFamily = PlusJakartaFontFamily,
                fontWeight = FontWeight.SemiBold,
                fontSize = 14.sp
            ),
            color = ink,
            maxLines = 1,
            overflow = TextOverflow.Ellipsis
        )
    }
}
