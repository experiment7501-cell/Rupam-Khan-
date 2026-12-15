package com.jarvis.assistant.ui.components

import android.content.ContentValues
import android.content.Context
import android.graphics.Bitmap
import android.graphics.Canvas
import android.os.Build
import android.os.Environment
import android.provider.MediaStore
import android.webkit.WebResourceRequest
import android.webkit.WebResourceResponse
import android.webkit.WebSettings
import android.webkit.WebView
import android.webkit.WebViewClient
import androidx.annotation.Keep
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Download
import androidx.compose.material.icons.filled.Widgets
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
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
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.viewinterop.AndroidView
import com.jarvis.assistant.ui.theme.JarvisTheme
import com.jarvis.assistant.ui.theme.claySurface
import java.io.ByteArrayInputStream

@Keep
data class VisualWorkbenchPayload(
    val title: String,
    val htmlOrSvgContent: String,
    val fallbackSummary: String = ""
)

/**
 * JARVIS V6 — Interactive Visual Workbench Card.
 *
 * Security & Policy Compliance (Override #6):
 * - Strictly offline sandboxed `WebView` with CSP `default-src 'none'; style-src 'unsafe-inline'; img-src data:;`,
 *   `allowFileAccess = false`, `allowContentAccess = false`, `blockNetworkLoads = true`, and
 *   `shouldInterceptRequest` blocking all external network requests.
 * - Deterministic native Compose fallback if the payload is malformed or contains disallowed script tags.
 * - Exports PNG strictly via Scoped Storage `MediaStore` (`Pictures/JARVIS`) — zero `WRITE_EXTERNAL_STORAGE`.
 */
object VisualWorkbenchSanitizer {

    private val FORBIDDEN_EXTERNAL_OR_SCRIPT_REGEX = Regex(
        "(?:<\\s*script\\b|https?://|javascript:|onerror\\s*=|onload\\s*=)",
        RegexOption.IGNORE_CASE
    )

    private val WORKBENCH_FENCE_REGEX = Regex(
        "```(?:visual|svg|html-visual)\\s*\\n([\\s\\S]*?)\\n```",
        RegexOption.IGNORE_CASE
    )

    fun extractFromAssistantText(rawText: String): VisualWorkbenchPayload? {
        val match = WORKBENCH_FENCE_REGEX.find(rawText) ?: return null
        val body = match.groupValues.getOrNull(1)?.trim().orEmpty()
        if (body.isEmpty()) return null
        return VisualWorkbenchPayload(
            title = "JARVIS Visual Workbench",
            htmlOrSvgContent = body,
            fallbackSummary = "Offline visual preview ready."
        )
    }

    fun isSafeOfflineVisualHtml(raw: String): Boolean {
        val trimmed = raw.trim()
        if (trimmed.length < 10) return false
        if (FORBIDDEN_EXTERNAL_OR_SCRIPT_REGEX.containsMatchIn(trimmed)) return false
        return trimmed.contains("<svg", ignoreCase = true) ||
            trimmed.contains("<div", ignoreCase = true) ||
            trimmed.contains("<table", ignoreCase = true)
    }

    fun wrapWithStrictOfflineCsp(rawBody: String): String {
        return """
            <!DOCTYPE html>
            <html>
            <head>
              <meta charset="utf-8" />
              <meta http-equiv="Content-Security-Policy" content="default-src 'none'; connect-src 'none'; script-src 'none'; style-src 'unsafe-inline'; img-src data:;" />
              <style>
                body { margin: 0; padding: 12px; background: #FAF6F1; color: #241C16; font-family: sans-serif; }
                svg { max-width: 100%; height: auto; display: block; }
                table { width: 100%; border-collapse: collapse; font-size: 13px; }
                th, td { border: 1px solid #DFD3C6; padding: 6px 8px; text-align: left; }
              </style>
            </head>
            <body>$rawBody</body>
            </html>
        """.trimIndent()
    }

    /**
     * Scoped Storage MediaStore PNG export (`Pictures/JARVIS`) — requires zero legacy storage permissions.
     */
    fun exportBitmapToPicturesJarvis(
        context: Context,
        bitmap: Bitmap,
        fileNamePrefix: String = "jarvis_workbench"
    ): Boolean {
        val resolver = context.applicationContext.contentResolver
        val fileName = "${fileNamePrefix}_${System.currentTimeMillis()}.png"
        val cv = ContentValues().apply {
            put(MediaStore.Images.Media.DISPLAY_NAME, fileName)
            put(MediaStore.Images.Media.MIME_TYPE, "image/png")
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
                put(MediaStore.Images.Media.RELATIVE_PATH, "${Environment.DIRECTORY_PICTURES}/JARVIS")
                put(MediaStore.Images.Media.IS_PENDING, 1)
            }
        }
        val uri = resolver.insert(MediaStore.Images.Media.EXTERNAL_CONTENT_URI, cv) ?: return false
        return try {
            resolver.openOutputStream(uri)?.use { out ->
                bitmap.compress(Bitmap.CompressFormat.PNG, 100, out)
            } ?: return false
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
                val done = ContentValues().apply { put(MediaStore.Images.Media.IS_PENDING, 0) }
                resolver.update(uri, done, null, null)
            }
            true
        } catch (_: Exception) {
            runCatching { resolver.delete(uri, null, null) }
            false
        }
    }
}

@Composable
fun VisualWorkbenchCard(
    payload: VisualWorkbenchPayload,
    modifier: Modifier = Modifier,
    onExportStatus: (String) -> Unit = {}
) {
    val palette = JarvisTheme.clay
    val context = LocalContext.current
    val isSafe = remember(payload.htmlOrSvgContent) {
        VisualWorkbenchSanitizer.isSafeOfflineVisualHtml(payload.htmlOrSvgContent)
    }
    var webViewRef by remember { mutableStateOf<WebView?>(null) }

    Column(
        modifier = modifier
            .fillMaxWidth()
            .claySurface(palette, cornerRadius = 20.dp, elevationDp = 3.dp)
            .padding(12.dp)
            .testTag("visual_workbench_card"),
        verticalArrangement = Arrangement.spacedBy(8.dp)
    ) {
        Row(
            modifier = Modifier.fillMaxWidth(),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.SpaceBetween
        ) {
            Row(
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(8.dp)
            ) {
                Icon(
                    imageVector = Icons.Filled.Widgets,
                    contentDescription = "Visual Workbench",
                    tint = palette.terracottaAccentText,
                    modifier = Modifier.size(18.dp)
                )
                Text(
                    text = payload.title.ifBlank { "Visual Workbench" },
                    style = MaterialTheme.typography.titleSmall.copy(fontWeight = FontWeight.SemiBold),
                    color = palette.ink
                )
            }
            if (isSafe) {
                IconButton(
                    onClick = {
                        val wv = webViewRef
                        if (wv != null && wv.width > 0 && wv.height > 0) {
                            val bmp = Bitmap.createBitmap(wv.width, wv.height, Bitmap.Config.ARGB_8888)
                            wv.draw(Canvas(bmp))
                            val saved = VisualWorkbenchSanitizer.exportBitmapToPicturesJarvis(context, bmp)
                            bmp.recycle()
                            onExportStatus(if (saved) "Saved PNG to Pictures/JARVIS" else "Export failed")
                        } else {
                            onExportStatus("Visual still loading")
                        }
                    },
                    modifier = Modifier.testTag("visual_workbench_export_png_button")
                ) {
                    Icon(
                        imageVector = Icons.Filled.Download,
                        contentDescription = "Export PNG to Pictures/JARVIS",
                        tint = palette.ink
                    )
                }
            }
        }

        if (isSafe) {
            val wrappedHtml = remember(payload.htmlOrSvgContent) {
                VisualWorkbenchSanitizer.wrapWithStrictOfflineCsp(payload.htmlOrSvgContent)
            }
            AndroidView(
                factory = { ctx ->
                    runCatching {
                        WebView(ctx).apply {
                            settings.apply {
                                javaScriptEnabled = false
                                allowFileAccess = false
                                allowContentAccess = false
                                blockNetworkLoads = true
                                cacheMode = WebSettings.LOAD_NO_CACHE
                            }
                            webViewClient = object : WebViewClient() {
                                override fun shouldInterceptRequest(
                                    view: WebView?,
                                    request: WebResourceRequest?
                                ): WebResourceResponse? {
                                    val url = request?.url?.toString().orEmpty()
                                    if (url.startsWith("about:") || url.startsWith("data:")) {
                                        return null
                                    }
                                    // Strictly block all external network fetches
                                    return WebResourceResponse(
                                        "text/plain",
                                        "utf-8",
                                        ByteArrayInputStream(ByteArray(0))
                                    )
                                }
                            }
                            loadDataWithBaseURL("about:blank", wrappedHtml, "text/html", "utf-8", null)
                            webViewRef = this
                        }
                    }.getOrElse {
                        android.widget.Space(ctx)
                    }
                },
                update = { view ->
                    if (view is WebView) {
                        webViewRef = view
                    }
                },
                modifier = Modifier
                    .fillMaxWidth()
                    .height(210.dp)
                    .clip(RoundedCornerShape(14.dp))
                    .testTag("visual_workbench_webview")
            )
        } else {
            // Deterministic native Compose fallback for malformed or unsafe payloads
            Box(
                modifier = Modifier
                    .fillMaxWidth()
                    .clip(RoundedCornerShape(14.dp))
                    .background(palette.softBottom)
                    .padding(12.dp)
                    .testTag("visual_workbench_native_fallback")
            ) {
                Text(
                    text = payload.fallbackSummary.ifBlank {
                        "Rendered safe native summary (offline visual sandbox blocked unsupported HTML)."
                    },
                    style = MaterialTheme.typography.bodySmall,
                    color = palette.inkMuted
                )
            }
        }
    }
}
