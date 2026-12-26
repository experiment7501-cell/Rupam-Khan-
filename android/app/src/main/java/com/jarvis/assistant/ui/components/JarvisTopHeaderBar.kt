package com.jarvis.assistant.ui.components

import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.expandVertically
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.animation.shrinkVertically
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxWithConstraints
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
import androidx.compose.material.icons.outlined.DarkMode
import androidx.compose.material.icons.outlined.Group
import androidx.compose.material.icons.outlined.MarkUnreadChatAlt
import androidx.compose.material.icons.outlined.Settings
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.material3.minimumInteractiveComponentSize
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
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.jarvis.assistant.data.MainTab
import com.jarvis.assistant.ui.ActiveModalSheet
import com.jarvis.assistant.ui.theme.BricolageFontFamily
import com.jarvis.assistant.ui.theme.ClayButtonContainer
import com.jarvis.assistant.ui.theme.ClayTone
import com.jarvis.assistant.ui.theme.IconReminderBellVector
import com.jarvis.assistant.ui.theme.JarvisTheme
import com.jarvis.assistant.ui.theme.clayIconTile
import com.jarvis.assistant.ui.theme.clayInset
import com.jarvis.assistant.ui.theme.claySurface
import com.jarvis.assistant.ui.theme.clayTactileClickable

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
    bootIntroPhase: BootIntroPhase = BootIntroPhase.DONE,
    onOpenHistoryDrawer: (() -> Unit)? = null,
    companionName: String = "JOVIN",
    onBrandHeaderTap: (() -> Unit)? = null,
    currentPage: Int = 0
) {
    val palette = JarvisTheme.clay
    var showNotificationsPopover by remember { mutableStateOf(false) }

    val startedInBoot = bootIntroPhase == BootIntroPhase.BOOT
    val headerAlpha = remember { Animatable(if (startedInBoot) 0f else 1f) }
    LaunchedEffect(startedInBoot) {
        if (startedInBoot) {
            headerAlpha.snapTo(0f)
            headerAlpha.animateTo(
                targetValue = 1f,
                animationSpec = tween(
                    durationMillis = 350,
                    easing = EaseOutExpo
                )
            )
        } else {
            headerAlpha.snapTo(1f)
        }
    }

    Column(
        modifier = modifier
            .fillMaxWidth()
            .statusBarsPadding()
            .graphicsLayer { alpha = headerAlpha.value }
    ) {
        BoxWithConstraints(modifier = Modifier.fillMaxWidth()) {
            val narrow = maxWidth < 375.dp
            val tileSize = if (narrow) 36.dp else 40.dp
            val tileCorner = if (narrow) 12.dp else 13.dp
            val tileSpacing = if (narrow) 5.dp else 6.dp
            val iconSize = if (narrow) 17.dp else 18.dp
            val brandBadgeSize = if (narrow) 31.dp else 33.dp

            Row(
                modifier = Modifier
                    .fillMaxWidth()
                    .height(54.dp)
                    .padding(horizontal = if (narrow) 12.dp else 14.dp),
                horizontalArrangement = Arrangement.SpaceBetween,
                verticalAlignment = Alignment.CenterVertically
            ) {
                // Left: Terracotta 3D Brand Badge + wide-kerned Bricolage dynamic companion name (5 rapid taps on Home unlocks Developer Vault)
                Row(
                    modifier = Modifier
                        .clip(RoundedCornerShape(14.dp))
                        .testTag("top_brand_home_button")
                        .clayTactileClickable(
                            role = Role.Button,
                            cornerRadius = 14.dp,
                            onClick = {
                                if (onBrandHeaderTap != null) {
                                    onBrandHeaderTap()
                                } else {
                                    onNavigateHome()
                                }
                            }
                        )
                        .padding(end = 6.dp, top = 4.dp, bottom = 4.dp),
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(if (narrow) 8.dp else 10.dp)
                ) {
                    JarvisBrandCrest(size = brandBadgeSize, showOuterBezel = false)
                    val rawBrand = companionName.trim()
                    val displayBrand = if (rawBrand.isBlank() || rawBrand.equals("JARVIS", ignoreCase = true)) {
                        "JOVIN"
                    } else {
                        rawBrand.uppercase()
                    }
                    Text(
                        text = displayBrand,
                        style = MaterialTheme.typography.titleMedium.copy(
                            fontFamily = BricolageFontFamily,
                            fontSize = if (narrow) 13.5.sp else 14.5.sp,
                            fontWeight = FontWeight.Bold,
                            letterSpacing = if (narrow) 1.6.sp else 2.1.sp
                        ),
                        color = palette.ink
                    )
                }

                // Right: 5 Rounded-Square Sculpted Soft-Clay Action Tiles
                Row(
                    horizontalArrangement = Arrangement.spacedBy(tileSpacing),
                    verticalAlignment = Alignment.CenterVertically
                ) {
                    // 1. Notifications Bell
                    Box {
                        ClayButtonContainer(
                            modifier = Modifier
                                .minimumInteractiveComponentSize()
                                .size(tileSize)
                                .testTag("top_notifications_button"),
                            tone = if (showNotificationsPopover) ClayTone.PRIMARY else ClayTone.SOFT,
                            cornerRadius = tileCorner,
                            enforceMinTouchTarget = false,
                            onClick = { showNotificationsPopover = !showNotificationsPopover }
                        ) {
                            IconReminderBellVector(
                                size = iconSize,
                                tint = if (showNotificationsPopover) Color.White else palette.ink,
                                modifier = Modifier.semantics { contentDescription = "Notifications" }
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
                            .minimumInteractiveComponentSize()
                            .size(tileSize)
                            .testTag("top_theme_toggle_button"),
                        tone = ClayTone.SOFT,
                        cornerRadius = tileCorner,
                        enforceMinTouchTarget = false,
                        onClick = onToggleTheme
                    ) {
                        Icon(
                            imageVector = if (palette.isDark) Icons.Filled.LightMode else Icons.Outlined.DarkMode,
                            contentDescription = if (palette.isDark) "Switch to Light Theme" else "Switch to Dark Theme",
                            tint = if (palette.isDark) Color(0xFFF0B46B) else palette.ink,
                            modifier = Modifier.size(iconSize)
                        )
                    }

                    val isChatHeader = selectedTab == MainTab.CHAT || currentPage == 1

                    if (!isChatHeader) {
                        // 3A. Home Hub: Contacts
                        ClayButtonContainer(
                            modifier = Modifier
                                .minimumInteractiveComponentSize()
                                .size(tileSize)
                                .testTag("top_contacts_button"),
                            tone = ClayTone.SOFT,
                            cornerRadius = tileCorner,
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
                                modifier = Modifier.size(iconSize)
                            )
                        }

                        // 4A. Home Hub: Autonomous Reply (monochrome exact Settings icon, opens AutonomousCommSheet directly)
                        ClayButtonContainer(
                            modifier = Modifier
                                .minimumInteractiveComponentSize()
                                .size(tileSize)
                                .testTag("top_autonomous_reply_button"),
                            tone = ClayTone.SOFT,
                            cornerRadius = tileCorner,
                            enforceMinTouchTarget = false,
                            onClick = {
                                showNotificationsPopover = false
                                onOpenSheet(ActiveModalSheet.AUTONOMOUS_COMM)
                            }
                        ) {
                            Icon(
                                imageVector = Icons.Outlined.MarkUnreadChatAlt,
                                contentDescription = "Autonomous Reply",
                                tint = palette.ink,
                                modifier = Modifier.size(iconSize)
                            )
                        }
                    } else {
                        // 3B. Chat Page: History (Contacts removed on Chat)
                        ClayButtonContainer(
                            modifier = Modifier
                                .minimumInteractiveComponentSize()
                                .size(tileSize)
                                .testTag("top_history_button"),
                            tone = ClayTone.SOFT,
                            cornerRadius = tileCorner,
                            enforceMinTouchTarget = false,
                            onClick = {
                                showNotificationsPopover = false
                                if (onOpenHistoryDrawer != null) {
                                    onOpenHistoryDrawer()
                                } else {
                                    onOpenSheet(ActiveModalSheet.HISTORY)
                                }
                            }
                        ) {
                            Icon(
                                imageVector = Icons.Filled.History,
                                contentDescription = "Conversation History",
                                tint = palette.ink,
                                modifier = Modifier.size(iconSize)
                            )
                        }
                    }

                    // 5. Settings Gear (exposes home_settings_button / chat_settings_button for tests)
                    val settingsTag = if (selectedTab == MainTab.CHAT) {
                        "chat_settings_button"
                    } else {
                        "home_settings_button"
                    }
                    ClayButtonContainer(
                        modifier = Modifier
                            .minimumInteractiveComponentSize()
                            .size(tileSize)
                            .testTag(settingsTag),
                        tone = ClayTone.SOFT,
                        cornerRadius = tileCorner,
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
                            modifier = Modifier.size(iconSize)
                        )
                    }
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
                                .clayTactileClickable(cornerRadius = 8.dp) {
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
                                .clayIconTile(palette, tone = ClayTone.SOFT, cornerRadius = 12.dp),
                            contentAlignment = Alignment.Center
                        ) {
                            IconReminderBellVector(
                                size = 18.dp,
                                tint = palette.tealAccentText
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
