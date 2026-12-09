package com.jarvis.assistant.ui.components

import androidx.compose.animation.core.Spring
import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.animation.core.spring
import androidx.compose.animation.core.tween
import androidx.compose.foundation.clickable
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.ime
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.offset
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.outlined.Call
import androidx.compose.material.icons.outlined.ChatBubbleOutline
import androidx.compose.material.icons.outlined.Home
import androidx.compose.material.icons.outlined.PhotoCamera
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
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.IntOffset
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.jarvis.assistant.data.MainTab
import com.jarvis.assistant.ui.theme.ClayTone
import com.jarvis.assistant.ui.theme.HapticStyle
import com.jarvis.assistant.ui.theme.JarvisHaptics
import com.jarvis.assistant.ui.theme.JarvisTheme
import com.jarvis.assistant.ui.theme.PlusJakartaFontFamily
import com.jarvis.assistant.ui.theme.clayIconTile
import com.jarvis.assistant.ui.theme.drawDiffusedShadow
import com.jarvis.assistant.ui.theme.drawSharpBottomBevelLip
import kotlin.math.roundToInt

/**
 * Exact 1:1 Floating Glass Cotton Dock matching `v87` (`GlassCottonDock.tsx` & `src/index.css`):
 * - 74dp tall floating cotton glass dock (24dp corner radius, 14dp margin, max 448dp)
 * - Creamy diffused ambient shadow + crisp 2.2dp physical bottom lip + spring-sliding 3D active lens pill
 * - Automatically tucks down & hides when the Android IME keyboard opens so it never collides with Chat input
 * - Signature 36dp x 36dp (12dp radius, 3.2dp crisp bevel lip) 3D sculpted clay icon tiles on ALL 4 slots:
 *   - Home & Chat: Soft porcelain 3D tile (inactive) -> Terracotta 3D tile (active)
 *   - Call: Always sculpted Teal 3D tile + crisp white phone icon + teal label
 *   - Camera: Always sculpted Espresso 3D tile + crisp white camera icon + ink label
 */
@Composable
fun GlassCottonDock(
    selectedTab: MainTab,
    isLiveCallActive: Boolean,
    onTabSelected: (MainTab) -> Unit,
    modifier: Modifier = Modifier,
    isHiddenForIntro: Boolean = false
) {
    val palette = JarvisTheme.clay
    val context = LocalContext.current
    val density = LocalDensity.current
    val imeBottomPx = WindowInsets.ime.getBottom(density)
    val isKeyboardOpen = imeBottomPx > with(density) { 48.dp.toPx() }
    val shouldHideDock = isHiddenForIntro || isKeyboardOpen

    val tabs = MainTab.entries
    val activeIndex = tabs.indexOf(selectedTab).coerceAtLeast(0)

    val animatedIndex by animateFloatAsState(
        targetValue = activeIndex.toFloat(),
        animationSpec = spring(
            dampingRatio = 0.72f,
            stiffness = 520f
        ),
        label = "dockLensSlide120Hz"
    )
    val dockAlpha by animateFloatAsState(
        targetValue = if (shouldHideDock) 0f else 1f,
        animationSpec = tween(
            durationMillis = 240,
            easing = EaseOutExpo
        ),
        label = "dockVisibilityAlpha"
    )
    val dockOffsetY by animateFloatAsState(
        targetValue = if (shouldHideDock) 88f else 0f,
        animationSpec = tween(
            durationMillis = 260,
            easing = EaseOutExpo
        ),
        label = "dockVisibilityOffsetY"
    )

    if (isKeyboardOpen && dockAlpha <= 0.02f) {
        return
    }

    Box(
        modifier = modifier
            .fillMaxWidth()
            .navigationBarsPadding()
            .padding(horizontal = 14.dp, vertical = 10.dp)
            .graphicsLayer {
                alpha = dockAlpha
                translationY = dockOffsetY.dp.toPx()
            },
        contentAlignment = Alignment.Center
    ) {
        BoxWithConstraints(
            modifier = Modifier
                .fillMaxWidth()
                .widthIn(max = 448.dp)
                .height(74.dp)
                .drawBehind {
                    val r = 24.dp.toPx()
                    val cr = CornerRadius(r, r)
                    val dockLipColor = if (palette.isDark) Color(0xFF100D0B) else Color(0xFFDAD0C0)

                    // 1. Soft diffused floating dock shadow
                    drawDiffusedShadow(
                        cornerRadiusPx = r,
                        blurRadiusPx = 18.dp.toPx(),
                        offsetY = 7.dp.toPx(),
                        shadowColor = palette.cardAmbientShadow,
                        insetPx = 2.dp.toPx()
                    )
                    // 2. Crisp 2.2dp physical bottom bevel lip on the floating dock shell
                    drawSharpBottomBevelLip(
                        cornerRadius = cr,
                        lipHeightPx = 2.2.dp.toPx(),
                        bevelColor = dockLipColor
                    )
                    // 3. Translucent satin cotton glass shell
                    drawRoundRect(
                        brush = Brush.verticalGradient(
                            colors = listOf(palette.dockTop, palette.dockBottom)
                        ),
                        cornerRadius = cr
                    )
                    // 4. Inner bottom contour shade
                    drawRoundRect(
                        brush = Brush.verticalGradient(
                            colors = listOf(
                                Color.Transparent,
                                if (palette.isDark) Color(0x36000000) else Color(0x18B29C82)
                            ),
                            startY = size.height * 0.70f,
                            endY = size.height
                        ),
                        cornerRadius = cr
                    )
                    // 5. Top specular highlight rim
                    drawRoundRect(
                        brush = Brush.verticalGradient(
                            colors = listOf(palette.cardHighlightTop, Color.Transparent),
                            startY = 0f,
                            endY = 16.dp.toPx()
                        ),
                        cornerRadius = cr,
                        style = Stroke(width = 1.5.dp.toPx())
                    )
                    drawRoundRect(
                        color = palette.cardBorder,
                        cornerRadius = cr,
                        style = Stroke(width = 1.dp.toPx())
                    )
                }
                .padding(5.dp)
        ) {
            val slotWidth = maxWidth / tabs.size

            // Spring-sliding active sculpted 3D glass lens pill (`.cotton-dock-active-pill`)
            Box(
                modifier = Modifier
                    .width(slotWidth)
                    .fillMaxHeight()
                    .offset {
                        IntOffset((animatedIndex * slotWidth.toPx()).roundToInt(), 0)
                    }
                    .drawBehind {
                        val r = 19.dp.toPx()
                        val cr = CornerRadius(r, r)
                        val lensLipColor = if (palette.isDark) Color(0xFF14100D) else Color(0xFFD6CBBB)

                        drawDiffusedShadow(
                            cornerRadiusPx = r,
                            blurRadiusPx = 9.dp.toPx(),
                            offsetY = 3.dp.toPx(),
                            shadowColor = if (palette.isDark) Color(0x66000000) else Color(0x22664F39),
                            insetPx = 1.5.dp.toPx()
                        )
                        // Crisp 2.4dp physical bottom bevel lip on active lens pill
                        drawSharpBottomBevelLip(
                            cornerRadius = cr,
                            lipHeightPx = 2.4.dp.toPx(),
                            bevelColor = lensLipColor
                        )
                        drawRoundRect(
                            brush = Brush.linearGradient(
                                colors = listOf(palette.dockLensTop, palette.dockLensBottom),
                                start = Offset(0f, 0f),
                                end = Offset(size.width * 0.36f, size.height)
                            ),
                            cornerRadius = cr
                        )
                        // Top inner specular dome arc on active lens pill
                        drawRoundRect(
                            brush = Brush.verticalGradient(
                                colors = listOf(palette.cardHighlightTop, Color.Transparent),
                                startY = 0f,
                                endY = size.height * 0.42f
                            ),
                            cornerRadius = cr,
                            style = Stroke(width = 1.4.dp.toPx())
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
                        MainTab.HOME -> Icons.Outlined.Home
                        MainTab.CHAT -> Icons.Outlined.ChatBubbleOutline
                        MainTab.CALL -> Icons.Outlined.Call
                        MainTab.CAMERA -> Icons.Outlined.PhotoCamera
                    }
                    val tileTone = when (tab) {
                        MainTab.HOME -> if (isSelected) ClayTone.PRIMARY else ClayTone.SOFT
                        MainTab.CHAT -> if (isSelected) ClayTone.PRIMARY else ClayTone.SOFT
                        MainTab.CALL -> ClayTone.TEAL
                        MainTab.CAMERA -> ClayTone.ESPRESSO
                    }
                    val iconTint = when (tab) {
                        MainTab.CALL, MainTab.CAMERA -> Color(0xFFFFFDF9)
                        MainTab.HOME, MainTab.CHAT -> if (isSelected) Color(0xFFFFFDF9) else palette.ink
                    }
                    val labelColor = when (tab) {
                        MainTab.CALL -> palette.tealAccentText
                        MainTab.CAMERA -> if (isSelected) palette.ink else palette.inkSecondary
                        MainTab.HOME, MainTab.CHAT -> if (isSelected) palette.terracottaAccentText else palette.inkSecondary
                    }

                    val interaction = remember { MutableInteractionSource() }
                    Column(
                        modifier = Modifier
                            .weight(1f)
                            .fillMaxHeight()
                            .clip(RoundedCornerShape(19.dp))
                            .testTag("dock_tab_${tab.route}")
                            .clickable(
                                interactionSource = interaction,
                                indication = null,
                                enabled = !shouldHideDock,
                                role = Role.Tab
                            ) {
                                JarvisHaptics.perform(context, HapticStyle.LIGHT)
                                onTabSelected(tab)
                            },
                        horizontalAlignment = Alignment.CenterHorizontally,
                        verticalArrangement = Arrangement.Center
                    ) {
                        Box(
                            modifier = Modifier
                                .size(36.dp)
                                .clayIconTile(
                                    palette = palette,
                                    tone = tileTone,
                                    cornerRadius = 12.dp,
                                    lipDp = if (isSelected || tab == MainTab.CALL && isLiveCallActive) 3.4.dp else 3.0.dp
                                ),
                            contentAlignment = Alignment.Center
                        ) {
                            Icon(
                                imageVector = icon,
                                contentDescription = tab.label,
                                tint = iconTint,
                                modifier = Modifier.size(18.dp)
                            )
                        }
                        Spacer(Modifier.height(4.dp))
                        Text(
                            text = tab.label,
                            style = MaterialTheme.typography.labelMedium.copy(
                                fontFamily = PlusJakartaFontFamily,
                                fontSize = 10.5.sp,
                                fontWeight = if (isSelected || tab == MainTab.CALL) FontWeight.SemiBold else FontWeight.Medium,
                                letterSpacing = 0.1.sp
                            ),
                            color = labelColor,
                            maxLines = 1
                        )
                    }
                }
            }
        }
    }
}
