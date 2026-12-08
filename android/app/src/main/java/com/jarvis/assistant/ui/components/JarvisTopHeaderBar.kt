package com.jarvis.assistant.ui.components

import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.statusBarsPadding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.DarkMode
import androidx.compose.material.icons.filled.History
import androidx.compose.material.icons.filled.LightMode
import androidx.compose.material.icons.filled.Notifications
import androidx.compose.material.icons.filled.People
import androidx.compose.material.icons.filled.Tune
import androidx.compose.material.icons.outlined.NotificationsNone
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.jarvis.assistant.data.MainTab
import com.jarvis.assistant.ui.ActiveModalSheet
import com.jarvis.assistant.ui.theme.ClayButtonContainer
import com.jarvis.assistant.ui.theme.ClayTone
import com.jarvis.assistant.ui.theme.JarvisMarkIcon
import com.jarvis.assistant.ui.theme.JarvisTheme
import com.jarvis.assistant.ui.theme.clayInset
import com.jarvis.assistant.ui.theme.claySurface

/**
 * Persistent Warm Cotton Top Header Bar rendered on Home Hub and Chat screens.
 * Matches `App.tsx` header 1:1 with custom geometric `JarvisMarkIcon` + "JARVIS" wordmark
 * on the left and 5 circular sculpted clay action buttons on the right.
 */
@Composable
fun JarvisTopHeaderBar(
    selectedTab: MainTab,
    pendingRemindersCount: Int,
    onNavigateHome: () -> Unit,
    onToggleTheme: () -> Unit,
    onOpenSheet: (ActiveModalSheet) -> Unit,
    modifier: Modifier = Modifier
) {
    val palette = JarvisTheme.clay
    var showNotificationsPopover by remember { mutableStateOf(false) }

    Column(
        modifier = modifier
            .fillMaxWidth()
            .statusBarsPadding()
            .padding(horizontal = 16.dp, vertical = 10.dp)
    ) {
        Row(
            modifier = Modifier.fillMaxWidth(),
            horizontalArrangement = Arrangement.SpaceBetween,
            verticalAlignment = Alignment.CenterVertically
        ) {
            // Left: Circular Terracotta JARVIS Emblem + "JARVIS" Wordmark
            Row(
                modifier = Modifier
                    .clip(RoundedCornerShape(16.dp))
                    .testTag("top_brand_home_button")
                    .clickable(
                        interactionSource = remember { MutableInteractionSource() },
                        indication = null,
                        role = Role.Button,
                        onClick = onNavigateHome
                    )
                    .padding(end = 8.dp, top = 2.dp, bottom = 2.dp),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(10.dp)
            ) {
                JarvisMarkIcon(size = 36.dp)
                Text(
                    text = "JARVIS",
                    style = MaterialTheme.typography.titleMedium.copy(
                        fontSize = 17.sp,
                        fontWeight = FontWeight.Bold,
                        letterSpacing = (-0.3).sp
                    ),
                    color = palette.ink
                )
            }

            // Right: 5 Circular Sculpted Clay Action Buttons (44dp visual, 48dp touch target)
            Row(
                horizontalArrangement = Arrangement.spacedBy(8.dp),
                verticalAlignment = Alignment.CenterVertically
            ) {
                // 1. Notifications Bell
                Box {
                    ClayButtonContainer(
                        modifier = Modifier
                            .size(44.dp)
                            .testTag("top_notifications_button"),
                        tone = if (showNotificationsPopover) ClayTone.PRIMARY else ClayTone.SOFT,
                        cornerRadius = 22.dp,
                        onClick = { showNotificationsPopover = !showNotificationsPopover }
                    ) {
                        Icon(
                            imageVector = if (pendingRemindersCount > 0) {
                                Icons.Filled.Notifications
                            } else {
                                Icons.Outlined.NotificationsNone
                            },
                            contentDescription = "Notifications",
                            tint = if (showNotificationsPopover) Color.White else palette.inkSecondary,
                            modifier = Modifier.size(19.dp)
                        )
                    }
                    if (pendingRemindersCount > 0) {
                        Box(
                            modifier = Modifier
                                .align(Alignment.TopEnd)
                                .padding(top = 2.dp, end = 2.dp)
                                .size(9.dp)
                                .background(palette.terracottaMid, CircleShape)
                        )
                    }
                }

                // 2. Theme Toggle (Moon in light mode / Sun in dark mode)
                ClayButtonContainer(
                    modifier = Modifier
                        .size(44.dp)
                        .testTag("top_theme_toggle_button"),
                    tone = ClayTone.SOFT,
                    cornerRadius = 22.dp,
                    onClick = onToggleTheme
                ) {
                    Icon(
                        imageVector = if (palette.isDark) Icons.Filled.LightMode else Icons.Filled.DarkMode,
                        contentDescription = if (palette.isDark) "Switch to Light Theme" else "Switch to Dark Theme",
                        tint = palette.inkSecondary,
                        modifier = Modifier.size(18.dp)
                    )
                }

                // 3. Contacts
                ClayButtonContainer(
                    modifier = Modifier
                        .size(44.dp)
                        .testTag("top_contacts_button"),
                    tone = ClayTone.SOFT,
                    cornerRadius = 22.dp,
                    onClick = {
                        showNotificationsPopover = false
                        onOpenSheet(ActiveModalSheet.CONTACTS)
                    }
                ) {
                    Icon(
                        imageVector = Icons.Filled.People,
                        contentDescription = "Contacts",
                        tint = palette.inkSecondary,
                        modifier = Modifier.size(19.dp)
                    )
                }

                // 4. History
                ClayButtonContainer(
                    modifier = Modifier
                        .size(44.dp)
                        .testTag("top_history_button"),
                    tone = ClayTone.SOFT,
                    cornerRadius = 22.dp,
                    onClick = {
                        showNotificationsPopover = false
                        onOpenSheet(ActiveModalSheet.HISTORY)
                    }
                ) {
                    Icon(
                        imageVector = Icons.Filled.History,
                        contentDescription = "Conversation History",
                        tint = palette.inkSecondary,
                        modifier = Modifier.size(19.dp)
                    )
                }

                // 5. Settings (exposes both home_settings_button and chat_settings_button depending on tab)
                val settingsTag = if (selectedTab == MainTab.CHAT) {
                    "chat_settings_button"
                } else {
                    "home_settings_button"
                }
                ClayButtonContainer(
                    modifier = Modifier
                        .size(44.dp)
                        .testTag(settingsTag),
                    tone = ClayTone.SOFT,
                    cornerRadius = 22.dp,
                    onClick = {
                        showNotificationsPopover = false
                        onOpenSheet(ActiveModalSheet.SETTINGS)
                    }
                ) {
                    Icon(
                        imageVector = Icons.Filled.Tune,
                        contentDescription = "Open Settings",
                        tint = palette.inkSecondary,
                        modifier = Modifier.size(19.dp)
                    )
                }
            }
        }

        // Sculpted Clay Notifications Popover Card
        AnimatedVisibility(
            visible = showNotificationsPopover,
            enter = fadeIn(),
            exit = fadeOut()
        ) {
            Column(
                modifier = Modifier
                    .fillMaxWidth()
                    .padding(top = 10.dp)
                    .claySurface(palette, cornerRadius = 24.dp)
                    .padding(16.dp),
                verticalArrangement = Arrangement.spacedBy(10.dp)
            ) {
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.SpaceBetween,
                    verticalAlignment = Alignment.CenterVertically
                ) {
                    Text(
                        text = "Notifications",
                        style = MaterialTheme.typography.titleMedium,
                        color = palette.ink
                    )
                    Text(
                        text = if (pendingRemindersCount > 0) "$pendingRemindersCount scheduled" else "All caught up",
                        style = MaterialTheme.typography.labelMedium,
                        color = if (pendingRemindersCount > 0) palette.terracottaAccentText else palette.inkMuted
                    )
                }

                Box(
                    modifier = Modifier
                        .fillMaxWidth()
                        .clayInset(palette, cornerRadius = 16.dp)
                        .padding(horizontal = 14.dp, vertical = 12.dp)
                ) {
                    Text(
                        text = if (pendingRemindersCount > 0) {
                            "You have $pendingRemindersCount active reminder${if (pendingRemindersCount == 1) "" else "s"} ready in your schedule."
                        } else {
                            "All caught up — no missed reminders or system alerts."
                        },
                        style = MaterialTheme.typography.bodySmall,
                        color = palette.inkSecondary
                    )
                }

                Row(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.End
                ) {
                    ClayButtonContainer(
                        modifier = Modifier
                            .height(38.dp)
                            .testTag("notifications_open_reminders_button"),
                        tone = ClayTone.PRIMARY,
                        cornerRadius = 14.dp,
                        onClick = {
                            showNotificationsPopover = false
                            onOpenSheet(ActiveModalSheet.REMINDERS)
                        }
                    ) {
                        Text(
                            text = "Open Reminders",
                            style = MaterialTheme.typography.labelMedium,
                            color = Color.White,
                            modifier = Modifier.padding(horizontal = 14.dp)
                        )
                    }
                }
            }
        }
    }
}
