package com.jarvis.assistant.ui.onboarding

import android.content.ActivityNotFoundException
import android.content.ClipData
import android.content.ClipboardManager
import android.content.Context
import android.content.Intent
import android.net.Uri
import android.widget.Toast
import androidx.activity.compose.BackHandler
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.safeDrawingPadding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.outlined.BugReport
import androidx.compose.material.icons.outlined.CameraAlt
import androidx.compose.material.icons.outlined.Computer
import androidx.compose.material.icons.outlined.GraphicEq
import androidx.compose.material.icons.outlined.Key
import androidx.compose.material.icons.outlined.MarkChatUnread
import androidx.compose.material.icons.outlined.NotificationsActive
import androidx.compose.material.icons.outlined.PhoneAndroid
import androidx.compose.material.icons.outlined.Shield
import androidx.compose.material.icons.outlined.TouchApp
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.remember
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.jarvis.assistant.ui.components.JarvisBrandCrest
import com.jarvis.assistant.ui.theme.BricolageFontFamily
import com.jarvis.assistant.ui.theme.ClayButtonContainer
import com.jarvis.assistant.ui.theme.ClayTone
import com.jarvis.assistant.ui.theme.JarvisTheme

object FirstInstallWelcomeCopy {
    const val GITHUB_BUG_REPORT_URL = "https://github.com/experiment7501-cell/Jarvis-chat-bot-/issues"
    const val HEADER_TITLE = "Welcome to JARVIS"
    const val HEADER_SUBTITLE = "Your AI companion for Phone & PC"
    const val HEADER_BADGE = "First-Time Guide · By Rupam Khan"
}

/**
 * Full-screen Warm Cotton & 3D Clay First-Install Welcome Note.
 *
 * - On first install (`isManualQuickGuide = false`), blocks accidental scrim taps and Back button
 *   until the user chooses **Explore App** or **Add Key ->**.
 * - On manual re-open (`isManualQuickGuide = true`), allows scrim tap and Back to close cleanly.
 * - Uses strictly everyday simple English with zero technical jargon.
 */
@Composable
fun FirstInstallWelcomeOverlay(
    isManualQuickGuide: Boolean,
    useDeepFallbackScrim: Boolean,
    onExploreApp: () -> Unit,
    onAddKey: () -> Unit,
    onCloseManual: () -> Unit,
    modifier: Modifier = Modifier
) {
    val palette = JarvisTheme.clay
    val context = LocalContext.current
    val scrollState = rememberScrollState()
    val scrimInteraction = remember { MutableInteractionSource() }

    BackHandler(enabled = true) {
        if (isManualQuickGuide) {
            onCloseManual()
        }
        // On first install, Back is intentionally intercepted so onboarding completes cleanly.
    }

    val scrimAlpha = if (useDeepFallbackScrim) 0.72f else 0.42f

    Box(
        modifier = modifier
            .fillMaxSize()
            .background(Color(0xFF101818).copy(alpha = scrimAlpha))
            .clickable(
                interactionSource = scrimInteraction,
                indication = null,
                onClick = {
                    if (isManualQuickGuide) {
                        onCloseManual()
                    }
                }
            )
            .safeDrawingPadding()
            .testTag("first_install_welcome_overlay"),
        contentAlignment = Alignment.Center
    ) {
        BoxWithConstraints(
            modifier = Modifier.fillMaxSize(),
            contentAlignment = Alignment.Center
        ) {
            val maxCardHeight = maxHeight * 0.84f
            val cardShape = RoundedCornerShape(26.dp)
            val cardBg = if (palette.isDark) Color(0xFF201A16) else Color(0xFFFAF6EE)
            val cardBorder = if (palette.isDark) Color(0xFF3A312A) else Color(0xFFE5DDD0)

            Column(
                modifier = Modifier
                    .widthIn(max = 460.dp)
                    .fillMaxWidth(0.92f)
                    .heightIn(max = maxCardHeight)
                    .clip(cardShape)
                    .background(cardBg)
                    .border(width = 1.dp, color = cardBorder, shape = cardShape)
                    .clickable(
                        interactionSource = remember { MutableInteractionSource() },
                        indication = null,
                        onClick = {}
                    )
                    .testTag("first_install_welcome_card")
            ) {
                // Pinned Header
                Column(
                    modifier = Modifier
                        .fillMaxWidth()
                        .padding(start = 20.dp, end = 20.dp, top = 20.dp, bottom = 12.dp),
                    horizontalAlignment = Alignment.CenterHorizontally
                ) {
                    JarvisBrandCrest(size = 64.dp, showOuterBezel = true)
                    Spacer(modifier = Modifier.height(12.dp))
                    Text(
                        text = FirstInstallWelcomeCopy.HEADER_TITLE,
                        style = MaterialTheme.typography.headlineSmall.copy(
                            fontFamily = BricolageFontFamily,
                            fontSize = 22.sp,
                            fontWeight = FontWeight.Bold
                        ),
                        color = palette.ink,
                        textAlign = TextAlign.Center
                    )
                    Spacer(modifier = Modifier.height(3.dp))
                    Text(
                        text = FirstInstallWelcomeCopy.HEADER_SUBTITLE,
                        style = MaterialTheme.typography.bodyMedium.copy(
                            fontSize = 13.5.sp,
                            fontWeight = FontWeight.Medium
                        ),
                        color = palette.inkMuted,
                        textAlign = TextAlign.Center
                    )
                    Spacer(modifier = Modifier.height(8.dp))
                    Box(
                        modifier = Modifier
                            .clip(RoundedCornerShape(99.dp))
                            .background(Color(0xFF185A56).copy(alpha = if (palette.isDark) 0.32f else 0.12f))
                            .border(
                                width = 1.dp,
                                color = Color(0xFF185A56).copy(alpha = 0.28f),
                                shape = RoundedCornerShape(99.dp)
                            )
                            .padding(horizontal = 12.dp, vertical = 4.dp)
                    ) {
                        Text(
                            text = FirstInstallWelcomeCopy.HEADER_BADGE,
                            style = MaterialTheme.typography.labelSmall.copy(
                                fontSize = 11.5.sp,
                                fontWeight = FontWeight.SemiBold
                            ),
                            color = if (palette.isDark) Color(0xFF8CD2CC) else Color(0xFF185A56)
                        )
                    }
                }

                HorizontalDivider(color = palette.divider.copy(alpha = 0.7f), thickness = 1.dp)

                // Scrollable Body with subtle bottom scroll fade
                Box(
                    modifier = Modifier
                        .weight(1f, fill = false)
                        .fillMaxWidth()
                ) {
                    Column(
                        modifier = Modifier
                            .fillMaxWidth()
                            .verticalScroll(scrollState)
                            .padding(horizontal = 18.dp, vertical = 14.dp)
                            .testTag("first_install_welcome_scroll"),
                        verticalArrangement = Arrangement.spacedBy(14.dp)
                    ) {
                        WelcomeSectionCard(title = "What JARVIS Can Do") {
                            WelcomeBulletRow(
                                icon = Icons.Outlined.GraphicEq,
                                title = "Talk & Chat Naturally",
                                body = "Speak or type in Hindi, Hinglish, Bengali, or English. JARVIS can even hear you while you watch YouTube or Reels."
                            )
                            WelcomeBulletRow(
                                icon = Icons.Outlined.TouchApp,
                                title = "Hands-Free Phone Control",
                                body = "Play or change YouTube songs, skip ads, scroll Reels or Shorts, set alarms, and control your screen."
                            )
                            WelcomeBulletRow(
                                icon = Icons.Outlined.MarkChatUnread,
                                title = "Auto-Reply & Memory",
                                body = "Reply for you on WhatsApp, Instagram, Telegram, Signal, or SMS, and remember your name and likes from your very first chat."
                            )
                            WelcomeBulletRow(
                                icon = Icons.Outlined.Computer,
                                title = "Control Your Windows PC",
                                body = "Connect your Windows PC once by scanning a QR code in Settings, then control it from your phone."
                            )
                            WelcomeBulletRow(
                                icon = Icons.Outlined.CameraAlt,
                                title = "Live Camera & Daily Help",
                                body = "Show anything with your camera and get helpful check-ins anytime."
                            )
                        }

                        WelcomeSectionCard(title = "How to Start (3 Simple Steps)") {
                            WelcomeBulletRow(
                                icon = Icons.Outlined.Key,
                                title = "1. Add Your Key",
                                body = "Open Settings, tap Create Key, copy your key, paste it here, and tap Save Key."
                            )
                            WelcomeBulletRow(
                                icon = Icons.Outlined.NotificationsActive,
                                title = "2. Turn On Permissions",
                                body = "Allow Mic & Notifications for voice, Accessibility for screen control, Notification Access for auto-reply, and set Battery to Unrestricted so JARVIS stays active in the background."
                            )
                            WelcomeBulletRow(
                                icon = Icons.Outlined.Computer,
                                title = "3. Connect Your PC (Optional)",
                                body = "Open Settings -> Connect PC whenever you want."
                            )
                        }

                        WelcomeSectionCard(title = "Things to Know") {
                            WelcomeBulletRow(
                                icon = Icons.Outlined.PhoneAndroid,
                                title = "Saved on Your Phone",
                                body = "Your chats, memories, and key stay on this phone. Normal app updates will not delete your data."
                            )
                            WelcomeBulletRow(
                                icon = Icons.Outlined.Key,
                                title = "Uses Google AI",
                                body = "Your messages, voice, and shared camera or screen go straight to Google Gemini using your own key. Free keys can hit daily limits sometimes."
                            )
                            WelcomeBulletRow(
                                icon = Icons.Outlined.Shield,
                                title = "Screen Privacy",
                                body = "JARVIS tries to hide OTP, UPI, and bank screens, but it is safest to pause Screen Sharing yourself before opening private chats or passwords."
                            )
                            WelcomeBulletRow(
                                icon = Icons.Outlined.NotificationsActive,
                                title = "Background Care",
                                body = "Some phones close background apps to save power, so keep Battery set to Unrestricted."
                            )
                        }

                        WelcomeSectionCard(title = "Found a Bug?") {
                            Text(
                                text = "If anything crashes, freezes, or works wrong, please tell us:",
                                style = MaterialTheme.typography.bodySmall.copy(
                                    fontSize = 12.5.sp,
                                    lineHeight = 17.sp
                                ),
                                color = palette.inkMuted
                            )
                            Spacer(modifier = Modifier.height(6.dp))
                            ClayButtonContainer(
                                tone = ClayTone.SOFT,
                                cornerRadius = 14.dp,
                                modifier = Modifier
                                    .fillMaxWidth()
                                    .heightIn(min = 48.dp)
                                    .testTag("welcome_report_bug_button"),
                                onClick = { openBugReportUrl(context) }
                            ) {
                                Row(
                                    modifier = Modifier.padding(horizontal = 14.dp, vertical = 10.dp),
                                    verticalAlignment = Alignment.CenterVertically,
                                    horizontalArrangement = Arrangement.spacedBy(8.dp)
                                ) {
                                    Icon(
                                        imageVector = Icons.Outlined.BugReport,
                                        contentDescription = "Report a Bug",
                                        tint = palette.terracottaAccentText,
                                        modifier = Modifier.size(18.dp)
                                    )
                                    Text(
                                        text = "Report a Bug on GitHub ↗",
                                        style = MaterialTheme.typography.labelLarge.copy(
                                            fontSize = 13.sp,
                                            fontWeight = FontWeight.SemiBold
                                        ),
                                        color = palette.ink
                                    )
                                }
                            }
                            Spacer(modifier = Modifier.height(6.dp))
                            Text(
                                text = "Share your phone name, Android version, and what happened. Never send screenshots of your key, OTP, or passwords.",
                                style = MaterialTheme.typography.bodySmall.copy(
                                    fontSize = 11.5.sp,
                                    lineHeight = 16.sp
                                ),
                                color = palette.inkMuted
                            )
                        }

                        Spacer(modifier = Modifier.height(8.dp))
                    }

                    // Subtle bottom scroll cue gradient when more content lies below
                    if (scrollState.canScrollForward) {
                        Box(
                            modifier = Modifier
                                .fillMaxWidth()
                                .height(26.dp)
                                .align(Alignment.BottomCenter)
                                .background(
                                    Brush.verticalGradient(
                                        colors = listOf(
                                            cardBg.copy(alpha = 0f),
                                            cardBg.copy(alpha = 0.94f)
                                        )
                                    )
                                )
                        )
                    }
                }

                HorizontalDivider(color = palette.divider.copy(alpha = 0.7f), thickness = 1.dp)

                // Pinned Bottom Action Bar (never scrolls off-screen)
                Row(
                    modifier = Modifier
                        .fillMaxWidth()
                        .padding(horizontal = 16.dp, vertical = 14.dp),
                    horizontalArrangement = Arrangement.spacedBy(10.dp),
                    verticalAlignment = Alignment.CenterVertically
                ) {
                    ClayButtonContainer(
                        tone = ClayTone.SOFT,
                        cornerRadius = 15.dp,
                        modifier = Modifier
                            .weight(1f)
                            .heightIn(min = 48.dp)
                            .testTag("welcome_explore_app_button"),
                        onClick = {
                            if (isManualQuickGuide) onCloseManual() else onExploreApp()
                        }
                    ) {
                        Text(
                            text = if (isManualQuickGuide) "Close Guide" else "Explore App",
                            style = MaterialTheme.typography.labelLarge.copy(
                                fontSize = 13.5.sp,
                                fontWeight = FontWeight.SemiBold
                            ),
                            color = palette.ink,
                            maxLines = 1
                        )
                    }

                    ClayButtonContainer(
                        tone = ClayTone.TEAL,
                        cornerRadius = 15.dp,
                        modifier = Modifier
                            .weight(1f)
                            .heightIn(min = 48.dp)
                            .testTag("welcome_add_key_button"),
                        onClick = onAddKey
                    ) {
                        Text(
                            text = "Add Key →",
                            style = MaterialTheme.typography.labelLarge.copy(
                                fontSize = 13.5.sp,
                                fontWeight = FontWeight.Bold
                            ),
                            color = Color.White,
                            maxLines = 1
                        )
                    }
                }
            }
        }
    }
}

@Composable
private fun WelcomeSectionCard(
    title: String,
    content: @Composable () -> Unit
) {
    val palette = JarvisTheme.clay
    val shape = RoundedCornerShape(18.dp)
    Column(
        modifier = Modifier
            .fillMaxWidth()
            .clip(shape)
            .background(if (palette.isDark) Color(0xFF28211C) else Color(0xFFF3ECE0))
            .border(
                width = 1.dp,
                color = palette.divider.copy(alpha = 0.7f),
                shape = shape
            )
            .padding(horizontal = 14.dp, vertical = 12.dp),
        verticalArrangement = Arrangement.spacedBy(9.dp)
    ) {
        Text(
            text = title,
            style = MaterialTheme.typography.titleSmall.copy(
                fontFamily = BricolageFontFamily,
                fontSize = 14.sp,
                fontWeight = FontWeight.Bold
            ),
            color = if (palette.isDark) Color(0xFF8CD2CC) else Color(0xFF185A56)
        )
        content()
    }
}

@Composable
private fun WelcomeBulletRow(
    icon: ImageVector,
    title: String,
    body: String
) {
    val palette = JarvisTheme.clay
    Row(
        modifier = Modifier.fillMaxWidth(),
        horizontalArrangement = Arrangement.spacedBy(10.dp),
        verticalAlignment = Alignment.Top
    ) {
        Icon(
            imageVector = icon,
            contentDescription = title,
            tint = if (palette.isDark) Color(0xFFE8A464) else Color(0xFF185A56),
            modifier = Modifier
                .padding(top = 2.dp)
                .size(18.dp)
        )
        Column(modifier = Modifier.weight(1f)) {
            Text(
                text = title,
                style = MaterialTheme.typography.labelLarge.copy(
                    fontSize = 13.sp,
                    fontWeight = FontWeight.SemiBold
                ),
                color = palette.ink
            )
            Text(
                text = body,
                style = MaterialTheme.typography.bodySmall.copy(
                    fontSize = 12.sp,
                    lineHeight = 16.5.sp
                ),
                color = palette.inkMuted
            )
        }
    }
}

private fun openBugReportUrl(context: Context) {
    val uri = Uri.parse(FirstInstallWelcomeCopy.GITHUB_BUG_REPORT_URL)
    try {
        val intent = Intent(Intent.ACTION_VIEW, uri).apply {
            addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
        }
        context.startActivity(intent)
    } catch (_: ActivityNotFoundException) {
        runCatching {
            val cb = context.getSystemService(Context.CLIPBOARD_SERVICE) as? ClipboardManager
            cb?.setPrimaryClip(ClipData.newPlainText("GitHub Bug Report Link", FirstInstallWelcomeCopy.GITHUB_BUG_REPORT_URL))
        }
        Toast.makeText(
            context,
            "No browser found. Bug report link copied.",
            Toast.LENGTH_SHORT
        ).show()
    }
}
