package com.jarvis.assistant.ui.components

import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.expandVertically
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.animation.shrinkVertically
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.outlined.VolumeUp
import androidx.compose.material.icons.outlined.Check
import androidx.compose.material.icons.outlined.Close
import androidx.compose.material.icons.outlined.Headset
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.material3.minimumInteractiveComponentSize
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.jarvis.assistant.ui.theme.JarvisTheme
import com.jarvis.assistant.ui.theme.JetBrainsMonoFontFamily
import com.jarvis.assistant.ui.theme.claySurface
import com.jarvis.assistant.ui.theme.clayTactileClickable

/**
 * Compact minimal Micro-Pill status strip replacing heavy legacy headers.
 *
 * - Zero edge glow, zero floating chat bubbles.
 * - Shows live audio route badge (`BLE` / `SCO` / `Wired` / `Speaker AEC`), active step,
 *   and sleek 1-tap Approve / Stop controls when awaiting user confirmation.
 * - Preserves refined Material-3/Clay polish with invisible `>=48dp` TalkBack touch targets.
 */
@Composable
fun JovinMicroPill(
    visible: Boolean,
    audioRouteBadge: String,
    statusLabel: String,
    awaitingApproval: Boolean,
    onApprove: () -> Unit,
    onStop: () -> Unit,
    modifier: Modifier = Modifier
) {
    val palette = JarvisTheme.clay
    AnimatedVisibility(
        visible = visible,
        enter = fadeIn() + expandVertically(),
        exit = fadeOut() + shrinkVertically(),
        modifier = modifier
    ) {
        Row(
            modifier = Modifier
                .fillMaxWidth()
                .padding(horizontal = 16.dp, vertical = 6.dp)
                .claySurface(palette, cornerRadius = 999.dp, elevationDp = 2.dp)
                .padding(start = 12.dp, end = 6.dp, top = 4.dp, bottom = 4.dp)
                .testTag("jovin_micro_pill"),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(8.dp)
        ) {
            val isHeadset = audioRouteBadge.contains("BLE", ignoreCase = true) ||
                audioRouteBadge.contains("SCO", ignoreCase = true) ||
                audioRouteBadge.contains("WIRED", ignoreCase = true) ||
                audioRouteBadge.contains("USB", ignoreCase = true)
            Icon(
                imageVector = if (isHeadset) Icons.Outlined.Headset else Icons.AutoMirrored.Outlined.VolumeUp,
                contentDescription = "Audio route $audioRouteBadge",
                tint = if (awaitingApproval) palette.terracottaAccentText else palette.tealAccentText,
                modifier = Modifier.size(15.dp)
            )
            Text(
                text = formatCompactAudioBadge(audioRouteBadge),
                style = MaterialTheme.typography.labelSmall.copy(
                    fontFamily = JetBrainsMonoFontFamily,
                    fontSize = 10.sp,
                    fontWeight = FontWeight.SemiBold
                ),
                color = if (awaitingApproval) palette.terracottaAccentText else palette.tealAccentText,
                maxLines = 1
            )
            Box(
                modifier = Modifier
                    .size(3.dp)
                    .background(palette.inkMuted.copy(alpha = 0.45f), CircleShape)
            )
            Text(
                text = statusLabel.ifBlank { "Ready" },
                style = MaterialTheme.typography.labelMedium.copy(
                    fontSize = 12.sp,
                    fontWeight = FontWeight.Medium
                ),
                color = palette.ink,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis,
                modifier = Modifier.weight(1f)
            )
            if (awaitingApproval) {
                Box(
                    modifier = Modifier
                        .minimumInteractiveComponentSize()
                        .clip(CircleShape)
                        .background(palette.tealMid.copy(alpha = 0.14f))
                        .clayTactileClickable(role = Role.Button, cornerRadius = 999.dp, onClick = onApprove)
                        .semantics { contentDescription = "Approve action" }
                        .testTag("micro_pill_approve_button")
                        .padding(6.dp),
                    contentAlignment = Alignment.Center
                ) {
                    Icon(
                        imageVector = Icons.Outlined.Check,
                        contentDescription = null,
                        tint = palette.tealAccentText,
                        modifier = Modifier.size(16.dp)
                    )
                }
            }
            Box(
                modifier = Modifier
                    .minimumInteractiveComponentSize()
                    .clip(CircleShape)
                    .background(palette.terracottaMid.copy(alpha = 0.12f))
                    .clayTactileClickable(role = Role.Button, cornerRadius = 999.dp, onClick = onStop)
                    .semantics { contentDescription = "Stop active task" }
                    .testTag("micro_pill_stop_button")
                    .padding(6.dp),
                contentAlignment = Alignment.Center
            ) {
                Icon(
                    imageVector = Icons.Outlined.Close,
                    contentDescription = null,
                    tint = palette.terracottaAccentText,
                    modifier = Modifier.size(16.dp)
                )
            }
        }
    }
}

/** Formats internal audio route telemetry into a crisp human-readable Micro-Pill badge. */
fun formatCompactAudioBadge(rawRoute: String): String {
    val upper = rawRoute.uppercase()
    return when {
        upper.contains("BLE") -> "BLE"
        upper.contains("SCO") -> "SCO"
        upper.contains("USB") -> "USB"
        upper.contains("WIRED") || upper.contains("EARBUDS") -> "Wired"
        upper.contains("CALL_AEC") -> "Speaker AEC"
        upper.contains("SPEAKER") -> "Speaker"
        else -> "Speaker AEC"
    }
}
