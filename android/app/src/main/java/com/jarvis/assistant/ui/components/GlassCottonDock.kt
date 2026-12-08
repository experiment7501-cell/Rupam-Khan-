package com.jarvis.assistant.ui.components

import androidx.compose.animation.core.Spring
import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.animation.core.spring
import androidx.compose.foundation.clickable
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.offset
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Call
import androidx.compose.material.icons.filled.ChatBubble
import androidx.compose.material.icons.filled.Home
import androidx.compose.material.icons.filled.Videocam
import androidx.compose.material.icons.outlined.Call
import androidx.compose.material.icons.outlined.ChatBubbleOutline
import androidx.compose.material.icons.outlined.Home
import androidx.compose.material.icons.outlined.Videocam
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.remember
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.drawBehind
import androidx.compose.ui.geometry.CornerRadius
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.unit.IntOffset
import androidx.compose.ui.unit.dp
import com.jarvis.assistant.data.MainTab
import com.jarvis.assistant.ui.theme.HapticStyle
import com.jarvis.assistant.ui.theme.JarvisHaptics
import com.jarvis.assistant.ui.theme.JarvisTheme
import kotlin.math.roundToInt

/**
 * 4-Tab Sculpted Warm Cotton Dock (`Home`, `Chat`, `Call`, `Camera`) with 120Hz spring
 * sliding lens pill and edge-to-edge `navigationBarsPadding()`.
 */
@Composable
fun GlassCottonDock(
    selectedTab: MainTab,
    isLiveCallActive: Boolean,
    onTabSelected: (MainTab) -> Unit,
    modifier: Modifier = Modifier
) {
    val palette = JarvisTheme.clay
    val context = LocalContext.current
    val tabs = MainTab.entries
    val activeIndex = tabs.indexOf(selectedTab).coerceAtLeast(0)

    val animatedIndex by animateFloatAsState(
        targetValue = activeIndex.toFloat(),
        animationSpec = spring(
            dampingRatio = 0.72f,
            stiffness = Spring.StiffnessMedium
        ),
        label = "dockLensSlide"
    )

    Box(
        modifier = modifier
            .fillMaxWidth()
            .navigationBarsPadding()
            .padding(horizontal = 18.dp, vertical = 10.dp),
        contentAlignment = Alignment.Center
    ) {
        BoxWithConstraints(
            modifier = Modifier
                .fillMaxWidth()
                .widthIn(max = 460.dp)
                .height(68.dp)
                .drawBehind {
                    val cr = CornerRadius(34.dp.toPx(), 34.dp.toPx())
                    // Soft ambient dock shadow
                    drawRoundRect(
                        color = palette.cardAmbientShadow,
                        topLeft = Offset(0f, 5.dp.toPx()),
                        size = Size(size.width, size.height),
                        cornerRadius = cr
                    )
                    // Sculpted cotton dock shell
                    drawRoundRect(
                        brush = Brush.verticalGradient(
                            colors = listOf(palette.dockTop, palette.dockBottom)
                        ),
                        cornerRadius = cr
                    )
                    drawRoundRect(
                        color = palette.cardBorder,
                        cornerRadius = cr,
                        style = Stroke(width = 1.dp.toPx())
                    )
                }
                .padding(6.dp)
        ) {
            val slotWidth = maxWidth / tabs.size

            // Spring-sliding active sculpted clay lens pill
            Box(
                modifier = Modifier
                    .width(slotWidth)
                    .fillMaxHeight()
                    .offset {
                        IntOffset((animatedIndex * slotWidth.toPx()).roundToInt(), 0)
                    }
                    .drawBehind {
                        val cr = CornerRadius(28.dp.toPx(), 28.dp.toPx())
                        drawRoundRect(
                            brush = Brush.verticalGradient(
                                colors = listOf(palette.dockLensTop, palette.dockLensBottom)
                            ),
                            cornerRadius = cr
                        )
                        drawRoundRect(
                            color = palette.cardBorder,
                            cornerRadius = cr,
                            style = Stroke(width = 1.dp.toPx())
                        )
                    }
            )

            Row(
                modifier = Modifier.fillMaxSize(),
                horizontalArrangement = Arrangement.SpaceEvenly,
                verticalAlignment = Alignment.CenterVertically
            ) {
                tabs.forEach { tab ->
                    val isSelected = tab == selectedTab
                    val icon = when (tab) {
                        MainTab.HOME -> if (isSelected) Icons.Filled.Home else Icons.Outlined.Home
                        MainTab.CHAT -> if (isSelected) Icons.Filled.ChatBubble else Icons.Outlined.ChatBubbleOutline
                        MainTab.CALL -> if (isSelected) Icons.Filled.Call else Icons.Outlined.Call
                        MainTab.CAMERA -> if (isSelected) Icons.Filled.Videocam else Icons.Outlined.Videocam
                    }
                    val tint = when {
                        tab == MainTab.CALL && isLiveCallActive -> palette.tealAccentText
                        isSelected -> palette.terracottaAccentText
                        else -> palette.inkMuted
                    }

                    val interaction = remember { MutableInteractionSource() }
                    Column(
                        modifier = Modifier
                            .weight(1f)
                            .fillMaxHeight()
                            .clip(RoundedCornerShape(26.dp))
                            .testTag("dock_tab_${tab.route}")
                            .clickable(
                                interactionSource = interaction,
                                indication = null,
                                role = Role.Tab
                            ) {
                                JarvisHaptics.perform(context, HapticStyle.LIGHT)
                                onTabSelected(tab)
                            },
                        horizontalAlignment = Alignment.CenterHorizontally,
                        verticalArrangement = Arrangement.Center
                    ) {
                        Icon(
                            imageVector = icon,
                            contentDescription = tab.label,
                            tint = tint,
                            modifier = Modifier.size(22.dp)
                        )
                        Text(
                            text = tab.label,
                            style = MaterialTheme.typography.labelMedium,
                            color = tint,
                            maxLines = 1
                        )
                    }
                }
            }
        }
    }
}
