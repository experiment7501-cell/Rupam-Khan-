package com.jarvis.assistant.studio

import android.content.Context
import androidx.annotation.Keep
import com.jarvis.assistant.pcautomation.ZeroTouchPcTunnel
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import org.json.JSONArray
import org.json.JSONObject

@Keep
data class StudioSlidePreview(
    val slideIndex: Int,
    val title: String,
    val pngBase64: String
)

@Keep
data class StudioArtifactPreviewCard(
    val artifactId: String,
    val kind: String, // "PPTX" | "XLSX" | "PDF"
    val title: String,
    val version: Int = 1,
    val themeKey: String = "terracotta_clay",
    val themeDisplayName: String = "Terracotta Clay",
    val pcFilePath: String = "",
    val slideCount: Int = 0,
    val liveFormulasCount: Int = 0,
    val slides: List<StudioSlidePreview> = emptyList(),
    val createdAtMs: Long = System.currentTimeMillis()
)

/**
 * JARVIS V6.5 Pillar 4 — Android Executive Studio Controller.
 *
 * Bridges conversational Hinglish/Banglish/English presentation, Excel, and PDF requests
 * to the Windows PC Daemon (`#115..#119`), caching inline PNG preview cards for ChatScreen
 * and tracking the active `deckId` so follow-up edits ("Slide 3 ko bar chart bana do",
 * "theme midnight navy kar do") smoothly produce versioned `v1 -> v2` decks.
 */
object ExecutiveStudioController {

    const val DEFAULT_THEME_KEY = "terracotta_clay"

    private val _latestCard = MutableStateFlow<StudioArtifactPreviewCard?>(null)
    val latestCard: StateFlow<StudioArtifactPreviewCard?> = _latestCard.asStateFlow()

    private val _artifactHistory = MutableStateFlow<List<StudioArtifactPreviewCard>>(emptyList())
    val artifactHistory: StateFlow<List<StudioArtifactPreviewCard>> = _artifactHistory.asStateFlow()

    fun activeDeckId(): String? = _latestCard.value?.takeIf { it.kind == "PPTX" }?.artifactId

    suspend fun generatePresentation(
        context: Context,
        title: String,
        slides: List<JSONObject>,
        theme: String = DEFAULT_THEME_KEY,
        subtitle: String = ""
    ): Pair<StudioArtifactPreviewCard?, String> {
        val slidesArr = JSONArray().apply { slides.forEach { put(it) } }
        val args = JSONObject()
            .put("title", title)
            .put("subtitle", subtitle)
            .put("theme", theme.ifBlank { DEFAULT_THEME_KEY })
            .put("slides", slidesArr)

        val resp = ZeroTouchPcTunnel.getInstance(context.applicationContext)
            .invokeCapabilityAction("studio_generate_pptx", args, timeoutMs = 25_000L)
            ?: return null to "PC is not connected. Connect your Windows PC in Settings to build presentations."

        if (!resp.optBoolean("ok", false)) {
            return null to resp.optString("message", "Could not generate presentation.")
        }
        val data = resp.optJSONObject("data") ?: resp
        val card = parseDeckCardFromData(data, fallbackTitle = title)
        publishCard(card)
        return card to resp.optString("message", "Presentation ready on PC (v${card.version}).")
    }

    suspend fun editPresentation(
        context: Context,
        deckId: String,
        edits: JSONObject
    ): Pair<StudioArtifactPreviewCard?, String> {
        val args = JSONObject()
            .put("deck_id", deckId)
            .put("edits", edits)

        val resp = ZeroTouchPcTunnel.getInstance(context.applicationContext)
            .invokeCapabilityAction("studio_edit_pptx", args, timeoutMs = 20_000L)
            ?: return null to "PC is not connected."

        if (!resp.optBoolean("ok", false)) {
            return null to resp.optString("message", "Could not edit presentation.")
        }
        val data = resp.optJSONObject("data") ?: resp
        val card = parseDeckCardFromData(
            data,
            fallbackTitle = _latestCard.value?.title ?: "Executive Presentation"
        )
        publishCard(card)
        return card to resp.optString("message", "Updated deck to v${card.version}.")
    }

    suspend fun generateExcelWorkbook(
        context: Context,
        title: String,
        headers: List<String>,
        rows: List<List<Any>>,
        chartType: String = "bar",
        currencySymbol: String = "₹"
    ): Pair<StudioArtifactPreviewCard?, String> {
        val args = JSONObject()
            .put("title", title)
            .put("headers", JSONArray(headers))
            .put(
                "rows",
                JSONArray().apply {
                    rows.forEach { row -> put(JSONArray(row)) }
                }
            )
            .put("chart_type", chartType)
            .put("currency_symbol", currencySymbol)

        val resp = ZeroTouchPcTunnel.getInstance(context.applicationContext)
            .invokeCapabilityAction("studio_generate_excel", args, timeoutMs = 20_000L)
            ?: return null to "PC is not connected."

        if (!resp.optBoolean("ok", false)) {
            return null to resp.optString("message", "Could not generate Excel workbook.")
        }
        val data = resp.optJSONObject("data") ?: resp
        val previewObj = data.optJSONObject("preview")
        val previews = if (previewObj != null && previewObj.optString("png_base64").isNotBlank()) {
            listOf(
                StudioSlidePreview(
                    slideIndex = 1,
                    title = previewObj.optString("title", title),
                    pngBase64 = previewObj.optString("png_base64")
                )
            )
        } else {
            emptyList()
        }
        val card = StudioArtifactPreviewCard(
            artifactId = data.optString("workbook_id", "workbook"),
            kind = "XLSX",
            title = title,
            version = 1,
            themeKey = DEFAULT_THEME_KEY,
            themeDisplayName = "Terracotta Clay",
            pcFilePath = data.optString("xlsx_path", ""),
            slideCount = 1,
            liveFormulasCount = data.optInt("live_formulas_count", 0),
            slides = previews
        )
        publishCard(card)
        return card to resp.optString("message", "Live-formula Excel workbook created on PC.")
    }

    suspend fun exportArtifactToPdf(context: Context, pcFilePath: String): Pair<Boolean, String> {
        val args = JSONObject()
            .put("paths", JSONArray().put(pcFilePath))
            .put("target_format", "pdf")
        val resp = ZeroTouchPcTunnel.getInstance(context.applicationContext)
            .invokeCapabilityAction("studio_convert_batch", args, timeoutMs = 25_000L)
            ?: return false to "PC is not connected."
        val ok = resp.optBoolean("ok", false)
        return ok to resp.optString("message", if (ok) "Exported to PDF on PC." else "PDF export failed.")
    }

    fun parseDeckCardFromData(data: JSONObject, fallbackTitle: String): StudioArtifactPreviewCard {
        val previewsArr = data.optJSONArray("previews")
        val slidePreviews = buildList {
            if (previewsArr != null) {
                for (i in 0 until previewsArr.length()) {
                    val o = previewsArr.optJSONObject(i) ?: continue
                    val b64 = o.optString("png_base64", "")
                    if (b64.isNotBlank()) {
                        add(
                            StudioSlidePreview(
                                slideIndex = o.optInt("slide_index", i + 1),
                                title = o.optString("title", "Slide ${i + 1}"),
                                pngBase64 = b64
                            )
                        )
                    }
                }
            }
        }
        return StudioArtifactPreviewCard(
            artifactId = data.optString("deck_id", "deck"),
            kind = "PPTX",
            title = fallbackTitle,
            version = data.optInt("version", 1),
            themeKey = data.optString("theme", DEFAULT_THEME_KEY),
            themeDisplayName = data.optString("theme_display_name", "Terracotta Clay"),
            pcFilePath = data.optString("pptx_path", ""),
            slideCount = data.optInt("slide_count", slidePreviews.size),
            slides = slidePreviews
        )
    }

    fun publishCard(card: StudioArtifactPreviewCard) {
        _latestCard.value = card
        _artifactHistory.value = (listOf(card) + _artifactHistory.value.filterNot {
            it.artifactId == card.artifactId && it.version == card.version
        }).take(12)
    }

    fun clearPreview() {
        _latestCard.value = null
    }

    fun resetForTesting() {
        _latestCard.value = null
        _artifactHistory.value = emptyList()
    }
}
