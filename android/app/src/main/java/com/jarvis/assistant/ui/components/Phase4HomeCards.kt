package com.jarvis.assistant.ui.components

import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.Reply
import androidx.compose.material.icons.filled.Check
import androidx.compose.material.icons.filled.Close
import androidx.compose.material.icons.filled.NotificationsOff
import androidx.compose.material.icons.filled.Psychology
import androidx.compose.material.icons.filled.Summarize
import androidx.compose.material.icons.filled.VolumeUp
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.jarvis.assistant.hyperawareness.CompanionDeliveryMode
import com.jarvis.assistant.hyperawareness.ProactiveBriefingDigest
import com.jarvis.assistant.hyperawareness.ProactiveWhisperCard
import com.jarvis.assistant.ui.theme.ClayButtonContainer
import com.jarvis.assistant.ui.theme.ClayTone
import com.jarvis.assistant.ui.theme.JarvisTheme
import com.jarvis.assistant.ui.theme.JetBrainsMonoFontFamily
import com.jarvis.assistant.ui.theme.clayIconTile
import com.jarvis.assistant.ui.theme.clayInset
import com.jarvis.assistant.ui.theme.claySurface

/**
 * Sculpted Warm Clay Whisper Card for Autonomous Companion check-ins on HomeHubScreen.
 * Includes Reply, Dismiss (3h backoff), and Refinement 3 one-tap "Mute Today" button.
 */
@Composable
fun CompanionWhisperClayCard(
    card: ProactiveWhisperCard,
    onReply: () -> Unit,
    onDismiss: () -> Unit,
    onMuteToday: () -> Unit,
    modifier: Modifier = Modifier
) {
    val palette = JarvisTheme.clay
    val isWhisperOnly = card.deliveryMode == CompanionDeliveryMode.WHISPER_CARD_ONLY

    Column(
        modifier = modifier
            .fillMaxWidth()
            .widthIn(max = 448.dp)
            .claySurface(palette, cornerRadius = 24.dp, elevationDp = 4.dp)
            .padding(16.dp)
            .testTag("home_companion_whisper_card"),
        verticalArrangement = Arrangement.spacedBy(12.dp)
    ) {
        Row(
            modifier = Modifier.fillMaxWidth(),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(10.dp)
        ) {
            Box(
                modifier = Modifier
                    .size(36.dp)
                    .clayIconTile(palette, tone = ClayTone.SOFT, cornerRadius = 12.dp),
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
                    text = if (isWhisperOnly) "COMPANION WHISPER · SILENT" else "JARVIS COMPANION",
                    style = MaterialTheme.typography.labelSmall.copy(
                        fontFamily = JetBrainsMonoFontFamily,
                        fontSize = 10.sp,
                        fontWeight = FontWeight.Bold,
                        letterSpacing = 0.6.sp
                    ),
                    color = palette.terracottaAccentText
                )
                Text(
                    text = card.contextBadge,
                    style = MaterialTheme.typography.labelMedium,
                    color = palette.inkMuted,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis
                )
            }
            ClayButtonContainer(
                modifier = Modifier
                    .size(36.dp)
                    .testTag("whisper_card_dismiss_button"),
                tone = ClayTone.SOFT,
                cornerRadius = 12.dp,
                enforceMinTouchTarget = false,
                onClick = onDismiss
            ) {
                Icon(
                    imageVector = Icons.Filled.Close,
                    contentDescription = "Dismiss companion check-in",
                    tint = palette.inkMuted,
                    modifier = Modifier.size(16.dp)
                )
            }
        }

        Box(
            modifier = Modifier
                .fillMaxWidth()
                .clayInset(palette, cornerRadius = 16.dp)
                .padding(horizontal = 13.dp, vertical = 11.dp)
        ) {
            Text(
                text = card.openerText,
                style = MaterialTheme.typography.bodyMedium.copy(
                    fontSize = 14.sp,
                    lineHeight = 20.sp,
                    fontWeight = FontWeight.Medium
                ),
                color = palette.ink
            )
        }

        Row(
            modifier = Modifier.fillMaxWidth(),
            horizontalArrangement = Arrangement.spacedBy(8.dp),
            verticalAlignment = Alignment.CenterVertically
        ) {
            ClayButtonContainer(
                modifier = Modifier
                    .weight(1f)
                    .height(48.dp)
                    .testTag("whisper_card_reply_button"),
                tone = ClayTone.PRIMARY,
                cornerRadius = 15.dp,
                onClick = onReply
            ) {
                Row(
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(6.dp)
                ) {
                    Icon(
                        imageVector = Icons.AutoMirrored.Filled.Reply,
                        contentDescription = null,
                        tint = Color.White,
                        modifier = Modifier.size(16.dp)
                    )
                    Text(
                        text = "Reply",
                        style = MaterialTheme.typography.labelLarge.copy(fontWeight = FontWeight.SemiBold),
                        color = Color.White
                    )
                }
            }

            ClayButtonContainer(
                modifier = Modifier
                    .weight(1f)
                    .height(48.dp)
                    .testTag("whisper_card_mute_today_button"),
                tone = ClayTone.SOFT,
                cornerRadius = 15.dp,
                onClick = onMuteToday
            ) {
                Row(
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(6.dp)
                ) {
                    Icon(
                        imageVector = Icons.Filled.NotificationsOff,
                        contentDescription = null,
                        tint = palette.inkSecondary,
                        modifier = Modifier.size(15.dp)
                    )
                    Text(
                        text = "Mute Today",
                        style = MaterialTheme.typography.labelLarge.copy(fontSize = 12.5.sp),
                        color = palette.ink,
                        maxLines = 1
                    )
                }
            }
        }
    }
}

/**
 * Confirmed Decision 3: Sculpted Clay Briefing Digest Card (3–4 crisp bullets) shown when
 * returning from Busy/Driving/Gaming/Sleeping -> Available or on verbal catch-up request.
 */
@Composable
fun ProactiveBriefingDigestClayCard(
    digest: ProactiveBriefingDigest,
    onSpeakAgain: () -> Unit,
    onOpenMsgs: () -> Unit,
    onMarkBriefed: () -> Unit,
    modifier: Modifier = Modifier
) {
    val palette = JarvisTheme.clay

    Column(
        modifier = modifier
            .fillMaxWidth()
            .widthIn(max = 448.dp)
            .claySurface(palette, cornerRadius = 24.dp, elevationDp = 4.dp)
            .padding(16.dp)
            .testTag("home_proactive_briefing_digest_card"),
        verticalArrangement = Arrangement.spacedBy(11.dp)
    ) {
        Row(
            modifier = Modifier.fillMaxWidth(),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(10.dp)
        ) {
            Box(
                modifier = Modifier
                    .size(36.dp)
                    .clayIconTile(palette, tone = ClayTone.TEAL, cornerRadius = 12.dp),
                contentAlignment = Alignment.Center
            ) {
                Icon(
                    imageVector = Icons.Filled.Summarize,
                    contentDescription = null,
                    tint = Color.White,
                    modifier = Modifier.size(18.dp)
                )
            }
            Column(modifier = Modifier.weight(1f)) {
                Text(
                    text = "PROACTIVE CATCH-UP BRIEFING",
                    style = MaterialTheme.typography.labelSmall.copy(
                        fontFamily = JetBrainsMonoFontFamily,
                        fontSize = 10.sp,
                        fontWeight = FontWeight.Bold,
                        letterSpacing = 0.6.sp
                    ),
                    color = palette.tealAccentText
                )
                Text(
                    text = digest.triggerLabel,
                    style = MaterialTheme.typography.titleSmall.copy(fontWeight = FontWeight.SemiBold),
                    color = palette.ink
                )
            }
        }

        Column(
            modifier = Modifier
                .fillMaxWidth()
                .clayInset(palette, cornerRadius = 16.dp)
                .padding(horizontal = 12.dp, vertical = 10.dp),
            verticalArrangement = Arrangement.spacedBy(8.dp)
        ) {
            digest.bullets.forEachIndexed { idx, bullet ->
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    verticalAlignment = Alignment.Top,
                    horizontalArrangement = Arrangement.spacedBy(8.dp)
                ) {
                    Box(
                        modifier = Modifier
                            .padding(top = 6.dp)
                            .size(6.dp)
                            .clip(CircleShape)
                            .background(palette.tealAccentText)
                    )
                    Column(modifier = Modifier.weight(1f)) {
                        Text(
                            text = bullet.headline,
                            style = MaterialTheme.typography.bodySmall.copy(
                                fontWeight = FontWeight.SemiBold,
                                fontSize = 13.sp
                            ),
                            color = palette.ink
                        )
                        Text(
                            text = bullet.detail,
                            style = MaterialTheme.typography.labelSmall.copy(
                                fontSize = 11.5.sp,
                                lineHeight = 15.sp
                            ),
                            color = palette.inkSecondary,
                            maxLines = 2,
                            overflow = TextOverflow.Ellipsis
                        )
                    }
                }
                if (idx < digest.bullets.lastIndex) {
                    HorizontalDivider(thickness = 0.6.dp, color = palette.divider)
                }
            }
        }

        Row(
            modifier = Modifier.fillMaxWidth(),
            horizontalArrangement = Arrangement.spacedBy(8.dp),
            verticalAlignment = Alignment.CenterVertically
        ) {
            ClayButtonContainer(
                modifier = Modifier
                    .weight(1f)
                    .height(48.dp)
                    .testTag("briefing_speak_again_button"),
                tone = ClayTone.SOFT,
                cornerRadius = 14.dp,
                onClick = onSpeakAgain
            ) {
                Row(
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(5.dp)
                ) {
                    Icon(
                        imageVector = Icons.Filled.VolumeUp,
                        contentDescription = null,
                        tint = palette.tealAccentText,
                        modifier = Modifier.size(15.dp)
                    )
                    Text(
                        text = "Speak",
                        style = MaterialTheme.typography.labelLarge.copy(fontSize = 12.5.sp),
                        color = palette.ink
                    )
                }
            }
            ClayButtonContainer(
                modifier = Modifier
                    .weight(1f)
                    .height(48.dp)
                    .testTag("briefing_open_msgs_button"),
                tone = ClayTone.TEAL,
                cornerRadius = 14.dp,
                onClick = onOpenMsgs
            ) {
                Text(
                    text = "Open Msgs",
                    style = MaterialTheme.typography.labelLarge.copy(
                        fontSize = 12.5.sp,
                        fontWeight = FontWeight.SemiBold
                    ),
                    color = Color.White
                )
            }
            ClayButtonContainer(
                modifier = Modifier
                    .height(48.dp)
                    .testTag("briefing_mark_briefed_button"),
                tone = ClayTone.SOFT,
                cornerRadius = 14.dp,
                onClick = onMarkBriefed
            ) {
                Row(
                    modifier = Modifier.padding(horizontal = 12.dp),
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(4.dp)
                ) {
                    Icon(
                        imageVector = Icons.Filled.Check,
                        contentDescription = "Mark briefed",
                        tint = palette.inkSecondary,
                        modifier = Modifier.size(16.dp)
                    )
                    Text(
                        text = "Done",
                        style = MaterialTheme.typography.labelLarge.copy(fontSize = 12.5.sp),
                        color = palette.ink
                    )
                }
            }
        }
    }
}
