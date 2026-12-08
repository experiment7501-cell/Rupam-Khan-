package com.jarvis.assistant.ui.components

import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.expandVertically
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.animation.shrinkVertically
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.statusBarsPadding
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.ChevronRight
import androidx.compose.material.icons.filled.History
import androidx.compose.material.icons.filled.LightMode
import androidx.compose.material.icons.filled.Notifications
import androidx.compose.material.icons.outlined.DarkMode
import androidx.compose.material.icons.outlined.Group
import androidx.compose.material.icons.outlined.NotificationsNone
import androidx.compose.material.icons.outlined.Settings
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.animation.core.Animatable
import androidx.compose.animation.core.tween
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
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.jarvis.assistant.data.MainTab
import com.jarvis.assistant.ui.ActiveModalSheet
import com.jarvis.assistant.ui.theme.BricolageFontFamily
import com.jarvis.assistant.ui.theme.ClayButtonContainer
import com.jarvis.assistant.ui.theme.ClayTone
import com.jarvis.assistant.ui.theme.JarvisBrandBadge
import com.jarvis.assistant.ui.theme.JarvisTheme
import com.jarvis.assistant.ui.theme.clayInset
import com.jarvis.assistant.ui.theme.claySurface

/**
 * Exact 1:1 Persistent Warm Cotton Top Header Bar matching reference screenshots (Images 7, 28, 32):
 * - 54dp top bar with `statusBarsPadding()` and delicate bottom hairline divider
 * - Left: 34dp rounded-12dp terracotta 3D `JarvisBrandBadge` + wide-kerned `JARVIS` wordmark
 * - Right: Five 40dp rounded-13dp sculpted soft-clay tiles (Bell, Moon/Sun, Contacts, History, Settings gear)
 * - Sculpted Notifications popover anchored below matching Image 28
 */
@Composable
fun JarvisTopHeaderBar(
    selectedTab: MainTab,
    pendingRemindersCount: Int,
    onNavigateHome: () -> Unit,
    onToggleTheme: () -> Unit,
    onOpenSheet: (ActiveModalSheet) -> Unit,
    modifier: Modifier = Modifier,
    bootIntroPhase: BootIntroPhase = BootIntroPhase.DONE
) {
    val palette = JarvisTheme.clay
    var showNotificationsPopover by remember { mutableStateOf(false) }

    val startedInBoot = remember { bootIntroPhase == BootIntroPhase.BOOT }
    val headerAlpha = remember { Animatable(if (startedInBoot) 0f else 1f) }
    LaunchedEffect(startedInBoot) {
        if (startedInBoot) {
            headerAlpha.animateTo(
                targetValue = 1f,
                animationSpec = tween(
                    durationMillis = 350,
                    easing = EaseOutExpo
                )
            )
        }
    }

    Column(
        modifier = modifier
            .fillMaxWidth()
            .statusBarsPadding()
            .graphicsLayer { alpha = headerAlpha.value }
    ) {
        Row(
            modifier = Modifier
                .fillMaxWidth()
                .height(54.dp)
                .padding(horizontal = 14.dp),
            horizontalArrangement = Arrangement.SpaceBetween,
            verticalAlignment = Alignment.CenterVertically
        ) {
            // Left: 34dp Terracotta 3D Brand Badge + wide-kerned Bricolage "JARVIS"
            Row(
                modifier = Modifier
                    .clip(RoundedCornerShape(14.dp))
                    .testTag("top_brand_home_button")
                    .clickable(
                        interactionSource = remember { MutableInteractionSource() },
                        indication = null,
                        role = Role.Button,
                        onClick = onNavigateHome
                    )
                    .padding(end = 6.dp, top = 4.dp, bottom = 4.dp),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(10.dp)
            ) {
                JarvisBrandBadge(size = 33.dp, cornerRadius = 11.dp)
                Text(
                    text = "JARVIS",
                    style = MaterialTheme.typography.titleMedium.copy(
                        fontFamily = BricolageFontFamily,
                        fontSize = 14.5.sp,
                        fontWeight = FontWeight.Bold,
                        letterSpacing = 2.1.sp
                    ),
                    color = palette.ink
                )
            }

            // Right: 5 Rounded-Square Sculpted Soft-Clay Action Tiles (40dp x 40dp, 6dp gap)
            Row(
                horizontalArrangement = Arrangement.spacedBy(6.dp),
                verticalAlignment = Alignment.CenterVertically
            ) {
                // 1. Notifications Bell
                Box {
                    ClayButtonContainer(
                        modifier = Modifier
                            .size(40.dp)
                            .testTag("top_notifications_button"),
                        tone = if (showNotificationsPopover) ClayTone.PRIMARY else ClayTone.SOFT,
                        cornerRadius = 13.dp,
                        enforceMinTouchTarget = false,
                        onClick = { showNotificationsPopover = !showNotificationsPopover }
                    ) {
                        Icon(
                            imageVector = if (pendingRemindersCount > 0) {
                                Icons.Filled.Notifications
                            } else {
                                Icons.Outlined.NotificationsNone
                            },
                            contentDescription = "Notifications",
                            tint = if (showNotificationsPopover) Color.White else palette.ink,
                            modifier = Modifier.size(18.dp)
                        )
                    }
                    if (pendingRemindersCount > 0) {
                        Box(
                            modifier = Modifier
                                .align(Alignment.TopEnd)
                                .padding(top = 3.dp, end = 3.dp)
                                .size(8.dp)
                                .background(palette.terracottaMid, CircleShape)
                        )
                    }
                }

                // 2. Theme Toggle (Moon in Warm Cotton / Warm Amber Sun in Warm Espresso)
                ClayButtonContainer(
                    modifier = Modifier
                        .size(40.dp)
                        .testTag("top_theme_toggle_button"),
                    tone = ClayTone.SOFT,
                    cornerRadius = 13.dp,
                    enforceMinTouchTarget = false,
                    onClick = onToggleTheme
                ) {
                    Icon(
                        imageVector = if (palette.isDark) Icons.Filled.LightMode else Icons.Outlined.DarkMode,
                        contentDescription = if (palette.isDark) "Switch to Light Theme" else "Switch to Dark Theme",
                        tint = if (palette.isDark) Color(0xFFF0B46B) else palette.ink,
                        modifier = Modifier.size(18.dp)
                    )
                }

                // 3. Contacts
                ClayButtonContainer(
                    modifier = Modifier
                        .size(40.dp)
                        .testTag("top_contacts_button"),
                    tone = ClayTone.SOFT,
                    cornerRadius = 13.dp,
                    enforceMinTouchTarget = false,
                    onClick = {
                        showNotificationsPopover = false
                        onOpenSheet(ActiveModalSheet.CONTACTS)
                    }
                ) {
                    Icon(
                        imageVector = Icons.Outlined.Group,
                        contentDescription = "Contacts",
                        tint = palette.ink,
                        modifier = Modifier.size(18.dp)
                    )
                }

                // 4. History
                ClayButtonContainer(
                    modifier = Modifier
                        .size(40.dp)
                        .testTag("top_history_button"),
                    tone = ClayTone.SOFT,
                    cornerRadius = 13.dp,
                    enforceMinTouchTarget = false,
                    onClick = {
                        showNotificationsPopover = false
                        onOpenSheet(ActiveModalSheet.HISTORY)
                    }
                ) {
                    Icon(
                        imageVector = Icons.Filled.History,
                        contentDescription = "Conversation History",
                        tint = palette.ink,
                        modifier = Modifier.size(18.dp)
                    )
                }

                // 5. Settings Gear (exposes home_settings_button / chat_settings_button for tests)
                val settingsTag = if (selectedTab == MainTab.CHAT) {
                    "chat_settings_button"
                } else {
                    "home_settings_button"
                }
                ClayButtonContainer(
                    modifier = Modifier
                        .size(40.dp)
                        .testTag(settingsTag),
                    tone = ClayTone.SOFT,
                    cornerRadius = 13.dp,
                    enforceMinTouchTarget = false,
                    onClick = {
                        showNotificationsPopover = false
                        onOpenSheet(ActiveModalSheet.SETTINGS)
                    }
                ) {
                    Icon(
                        imageVector = Icons.Outlined.Settings,
                        contentDescription = "Open Settings",
                        tint = palette.ink,
                        modifier = Modifier.size(18.dp)
                    )
                }
            }
        }

        HorizontalDivider(thickness = 0.8.dp, color = palette.divider)

        // Sculpted Clay Notifications Popover matching Image 28
        AnimatedVisibility(
            visible = showNotificationsPopover,
            enter = fadeIn() + expandVertically(),
            exit = fadeOut() + shrinkVertically()
        ) {
            Box(
                modifier = Modifier
                    .fillMaxWidth()
                    .padding(start = 42.dp, end = 14.dp, top = 8.dp, bottom = 6.dp),
                contentAlignment = Alignment.CenterEnd
            ) {
                Column(
                    modifier = Modifier
                        .fillMaxWidth()
                        .widthIn(max = 340.dp)
                        .claySurface(palette, cornerRadius = 22.dp, elevationDp = 6.dp)
                        .padding(14.dp),
                    verticalArrangement = Arrangement.spacedBy(12.dp)
                ) {
                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        horizontalArrangement = Arrangement.SpaceBetween,
                        verticalAlignment = Alignment.CenterVertically
                    ) {
                        Text(
                            text = "Notifications",
                            style = MaterialTheme.typography.titleMedium.copy(fontWeight = FontWeight.SemiBold),
                            color = palette.ink
                        )
                        Row(
                            modifier = Modifier
                                .clip(RoundedCornerShape(8.dp))
                                .clickable {
                                    showNotificationsPopover = false
                                    onOpenSheet(ActiveModalSheet.REMINDERS)
                                }
                                .padding(horizontal = 4.dp, vertical = 2.dp),
                            verticalAlignment = Alignment.CenterVertically
                        ) {
                            Text(
                                text = "All",
                                style = MaterialTheme.typography.labelLarge.copy(fontSize = 12.5.sp),
                                color = palette.terracottaAccentText
                            )
                            Icon(
                                imageVector = Icons.Filled.ChevronRight,
                                contentDescription = null,
                                tint = palette.terracottaAccentText,
                                modifier = Modifier.size(15.dp)
                            )
                        }
                    }

                    HorizontalDivider(thickness = 0.8.dp, color = palette.divider)

                    Row(
                        modifier = Modifier
                            .fillMaxWidth()
                            .clayInset(palette, cornerRadius = 16.dp)
                            .padding(horizontal = 12.dp, vertical = 12.dp),
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.spacedBy(12.dp)
                    ) {
                        Box(
                            modifier = Modifier
                                .size(38.dp)
                                .claySurface(palette, cornerRadius = 12.dp, elevationDp = 2.dp),
                            contentAlignment = Alignment.Center
                        ) {
                            Icon(
                                imageVector = Icons.Outlined.NotificationsNone,
                                contentDescription = null,
                                tint = palette.tealAccentText,
                                modifier = Modifier.size(18.dp)
                            )
                        }
                        Column(verticalArrangement = Arrangement.spacedBy(2.dp)) {
                            Text(
                                text = if (pendingRemindersCount > 0) {
                                    "$pendingRemindersCount scheduled reminder${if (pendingRemindersCount == 1) "" else "s"}"
                                } else {
                                    "All caught up"
                                },
                                style = MaterialTheme.typography.titleMedium.copy(fontSize = 13.5.sp),
                                color = palette.ink
                            )
                            Text(
                                text = if (pendingRemindersCount > 0) {
                                    "Open Reminders to inspect or manage upcoming alerts."
                                } else {
                                    "No urgent or missed reminders right now."
                                },
                                style = MaterialTheme.typography.bodySmall.copy(fontSize = 12.sp),
                                color = palette.inkMuted
                            )
                        }
                    }

                    ClayButtonContainer(
                        modifier = Modifier
                            .fillMaxWidth()
                            .height(42.dp)
                            .testTag("notifications_open_reminders_button"),
                        tone = ClayTone.SOFT,
                        cornerRadius = 14.dp,
                        enforceMinTouchTarget = false,
                        onClick = {
                            showNotificationsPopover = false
                            onOpenSheet(ActiveModalSheet.REMINDERS)
                        }
                    ) {
                        Text(
                            text = "Open Reminders",
                            style = MaterialTheme.typography.labelLarge.copy(fontSize = 13.5.sp),
                            color = palette.ink
                        )
                    }
                }
            }
        }
    }
}
