package com.jarvis.assistant.ui.components

import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.util.Base64
import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyRow
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Close
import androidx.compose.material.icons.filled.Palette
import androidx.compose.material.icons.filled.PictureAsPdf
import androidx.compose.material.icons.filled.Slideshow
import androidx.compose.material.icons.filled.TableChart
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.remember
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.jarvis.assistant.studio.StudioArtifactPreviewCard
import com.jarvis.assistant.studio.StudioSlidePreview
import com.jarvis.assistant.ui.theme.ClayButtonContainer
import com.jarvis.assistant.ui.theme.ClayTone
import com.jarvis.assistant.ui.theme.JarvisTheme
import com.jarvis.assistant.ui.theme.JetBrainsMonoFontFamily
import com.jarvis.assistant.ui.theme.clayIconTile
import com.jarvis.assistant.ui.theme.clayInset
import com.jarvis.assistant.ui.theme.claySurface

/**
 * JARVIS V6.5 Pillar 4 — Inline Chat Studio Preview Card.
 *
 * Streams generated PPTX slide & XLSX sheet PNG previews directly into ChatScreen with
 * Terracotta Clay visual parity, version pill (`v1`, `v2`), quick theme switch, and 1-tap PDF export.
 */
@Composable
fun StudioPreviewCard(
    card: StudioArtifactPreviewCard,
    onSwitchTheme: (String) -> Unit,
    onExportPdf: () -> Unit,
    onDismiss: () -> Unit,
    modifier: Modifier = Modifier
) {
    val palette = JarvisTheme.clay
    val isExcel = card.kind.equals("XLSX", ignoreCase = true)

    Column(
        modifier = modifier
            .fillMaxWidth()
            .claySurface(palette, cornerRadius = 20.dp, elevationDp = 5.dp)
            .padding(14.dp)
            .testTag("studio_preview_card"),
        verticalArrangement = Arrangement.spacedBy(10.dp)
    ) {
        Row(
            modifier = Modifier.fillMaxWidth(),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(10.dp)
        ) {
            Box(
                modifier = Modifier
                    .size(38.dp)
                    .clayIconTile(
                        palette = palette,
                        tone = if (isExcel) ClayTone.TEAL else ClayTone.PRIMARY,
                        cornerRadius = 12.dp
                    ),
                contentAlignment = Alignment.Center
            ) {
                Icon(
                    imageVector = if (isExcel) Icons.Filled.TableChart else Icons.Filled.Slideshow,
                    contentDescription = "JARVIS Studio artifact",
                    tint = Color.White,
                    modifier = Modifier.size(19.dp)
                )
            }
            Column(modifier = Modifier.weight(1f)) {
                Text(
                    text = card.title,
                    style = MaterialTheme.typography.titleMedium.copy(fontSize = 14.5.sp),
                    color = palette.ink,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis
                )
                val metaLine = if (isExcel) {
                    "Excel · v${card.version} · ${card.liveFormulasCount} live formulas"
                } else {
                    "PPTX · v${card.version} · ${card.slideCount} slides · ${card.themeDisplayName}"
                }
                Text(
                    text = metaLine,
                    style = MaterialTheme.typography.labelSmall.copy(
                        fontFamily = JetBrainsMonoFontFamily,
                        fontSize = 11.sp
                    ),
                    color = palette.tealAccentText,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis
                )
            }
            ClayButtonContainer(
                modifier = Modifier
                    .size(48.dp)
                    .testTag("studio_preview_dismiss_button"),
                tone = ClayTone.SOFT,
                cornerRadius = 12.dp,
                onClick = onDismiss
            ) {
                Icon(
                    imageVector = Icons.Filled.Close,
                    contentDescription = "Dismiss studio preview",
                    tint = palette.inkMuted,
                    modifier = Modifier.size(16.dp)
                )
            }
        }

        if (card.slides.isNotEmpty()) {
            LazyRow(
                horizontalArrangement = Arrangement.spacedBy(10.dp),
                contentPadding = PaddingValues(vertical = 2.dp),
                modifier = Modifier
                    .fillMaxWidth()
                    .testTag("studio_preview_slides_row")
            ) {
                items(card.slides, key = { "${card.artifactId}_${card.version}_${it.slideIndex}" }) { slide ->
                    StudioSlideThumbnail(slide = slide)
                }
            }
        }

        if (card.pcFilePath.isNotBlank()) {
            Text(
                text = card.pcFilePath,
                style = MaterialTheme.typography.labelSmall,
                color = palette.inkMuted,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis
            )
        }

        Row(
            modifier = Modifier.fillMaxWidth(),
            horizontalArrangement = Arrangement.spacedBy(8.dp)
        ) {
            if (!isExcel) {
                val nextTheme = if (card.themeKey == "midnight_navy") "terracotta_clay" else "midnight_navy"
                val nextThemeLabel = if (nextTheme == "midnight_navy") "Midnight Navy" else "Terracotta Clay"
                ClayButtonContainer(
                    modifier = Modifier
                        .weight(1f)
                        .height(48.dp)
                        .testTag("studio_switch_theme_button"),
                    tone = ClayTone.SOFT,
                    cornerRadius = 13.dp,
                    onClick = { onSwitchTheme(nextTheme) }
                ) {
                    Row(
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.spacedBy(6.dp)
                    ) {
                        Icon(
                            imageVector = Icons.Filled.Palette,
                            contentDescription = "Switch presentation theme",
                            tint = palette.terracottaAccentText,
                            modifier = Modifier.size(15.dp)
                        )
                        Text(
                            text = nextThemeLabel,
                            style = MaterialTheme.typography.labelLarge.copy(fontSize = 12.sp),
                            color = palette.ink,
                            maxLines = 1
                        )
                    }
                }
            }
            if (card.pcFilePath.isNotBlank()) {
                ClayButtonContainer(
                    modifier = Modifier
                        .weight(1f)
                        .height(48.dp)
                        .testTag("studio_export_pdf_button"),
                    tone = ClayTone.PRIMARY,
                    cornerRadius = 13.dp,
                    onClick = onExportPdf
                ) {
                    Row(
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.spacedBy(6.dp)
                    ) {
                        Icon(
                            imageVector = Icons.Filled.PictureAsPdf,
                            contentDescription = "Export to PDF",
                            tint = Color.White,
                            modifier = Modifier.size(15.dp)
                        )
                        Text(
                            text = "Export PDF",
                            style = MaterialTheme.typography.labelLarge.copy(fontSize = 12.sp),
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
private fun StudioSlideThumbnail(slide: StudioSlidePreview) {
    val palette = JarvisTheme.clay
    val decodedBitmap: Bitmap? = remember(slide.pngBase64) {
        runCatching {
            val bytes = Base64.decode(slide.pngBase64, Base64.DEFAULT)
            BitmapFactory.decodeByteArray(bytes, 0, bytes.size)
        }.getOrNull()
    }

    Column(
        modifier = Modifier
            .width(196.dp)
            .clayInset(palette, cornerRadius = 14.dp)
            .border(1.dp, palette.cardBorder, RoundedCornerShape(14.dp))
            .padding(6.dp),
        verticalArrangement = Arrangement.spacedBy(4.dp)
    ) {
        if (decodedBitmap != null) {
            Image(
                bitmap = decodedBitmap.asImageBitmap(),
                contentDescription = "Preview slide ${slide.slideIndex}: ${slide.title}",
                contentScale = ContentScale.Crop,
                modifier = Modifier
                    .fillMaxWidth()
                    .height(106.dp)
                    .clip(RoundedCornerShape(10.dp))
            )
        } else {
            Box(
                modifier = Modifier
                    .fillMaxWidth()
                    .height(106.dp)
                    .clip(RoundedCornerShape(10.dp))
                    .background(palette.softTop),
                contentAlignment = Alignment.Center
            ) {
                Text(
                    text = "Slide ${slide.slideIndex}",
                    style = MaterialTheme.typography.labelLarge,
                    color = palette.inkMuted
                )
            }
        }
        Text(
            text = "${slide.slideIndex}. ${slide.title}",
            style = MaterialTheme.typography.labelSmall.copy(fontWeight = FontWeight.Medium),
            color = palette.inkSecondary,
            maxLines = 1,
            overflow = TextOverflow.Ellipsis,
            modifier = Modifier.padding(horizontal = 2.dp)
        )
    }
}
