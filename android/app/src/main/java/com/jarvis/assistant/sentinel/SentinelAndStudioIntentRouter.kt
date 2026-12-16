package com.jarvis.assistant.sentinel

import androidx.annotation.Keep
import java.util.Locale

@Keep
enum class V65IntentAction {
    NONE,
    ARM_SENTINEL,
    DISARM_SENTINEL,
    STUDIO_CREATE_PPT,
    STUDIO_EDIT_PPT,
    STUDIO_CREATE_EXCEL,
    STUDIO_CONVERT_PDF
}

@Keep
data class V65ParsedIntent(
    val action: V65IntentAction = V65IntentAction.NONE,
    val requestedTheme: String? = null,
    val requestedSlideIndex: Int? = null,
    val requestedChartType: String? = null
)

/**
 * JARVIS V7 — 3-Language Native Intent Router (Hinglish, Banglish, English ONLY).
 *
 * Recognizes natural voice/text commands without colliding with general chat:
 * - Smart Phone Guards ("arm smart guards", "charger guard on kar do", "table guard band karo")
 * - Executive Studio ("make a ppt", "slides banao", "ppt baniye dao", "slide 3 ko bar chart bana do",
 *   "midnight navy theme", "excel sheet banao", "convert pdf")
 */
object SentinelAndStudioIntentRouter {

    fun parse(utterance: String): V65ParsedIntent {
        val norm = utterance.trim().lowercase(Locale.US)
        if (norm.isEmpty()) return V65ParsedIntent()

        // 1. Smart Phone Guards Arm / Disarm
        val mentionsGuard = norm.contains("smart guard") || norm.contains("smart phone guard") ||
            norm.contains("sentinel guard") || norm.contains("charger guard") ||
            norm.contains("table guard") || norm.contains("table lift guard") ||
            norm.contains("intruder selfie") || norm.contains("phone guard")
        if (mentionsGuard) {
            val isDisarm = norm.contains("disarm") || norm.contains("off") ||
                norm.contains("band") || norm.contains("bondho") || norm.contains("stop")
            return V65ParsedIntent(
                action = if (isDisarm) V65IntentAction.DISARM_SENTINEL else V65IntentAction.ARM_SENTINEL
            )
        }

        // 2. Studio Presentation Edit (`slide N`, `theme`, `chart`)
        val requestedTheme = when {
            norm.contains("midnight navy") || norm.contains("dark blue") -> "midnight_navy"
            norm.contains("clean minimal") || norm.contains("minimal white") -> "clean_minimal"
            norm.contains("tech slate") || norm.contains("slate dark") -> "tech_slate"
            norm.contains("terracotta") -> "terracotta_clay"
            else -> null
        }
        val slideNum = Regex("slide\\s*#?(\\d{1,2})").find(norm)?.groupValues?.get(1)?.toIntOrNull()
        val chartType = when {
            norm.contains("bar chart") || norm.contains("column chart") -> "bar"
            norm.contains("line chart") || norm.contains("trend chart") -> "line"
            norm.contains("pie chart") -> "pie"
            else -> null
        }
        if ((slideNum != null && (chartType != null || norm.contains("change") || norm.contains("edit") || norm.contains("badlo") || norm.contains("palte"))) ||
            (requestedTheme != null && (norm.contains("theme") || norm.contains("deck") || norm.contains("ppt") || norm.contains("slide")))
        ) {
            return V65ParsedIntent(
                action = V65IntentAction.STUDIO_EDIT_PPT,
                requestedTheme = requestedTheme,
                requestedSlideIndex = slideNum,
                requestedChartType = chartType
            )
        }

        // 3. Studio Convert / Export to PDF (must precede broader PPT/Excel creation matchers)
        if ((norm.contains("convert") || norm.contains("export")) && norm.contains("pdf")) {
            return V65ParsedIntent(action = V65IntentAction.STUDIO_CONVERT_PDF)
        }

        // 4. Studio Create Presentation
        if (norm.contains("ppt") || norm.contains("powerpoint") || norm.contains("presentation") ||
            norm.contains("pitch deck") || norm.contains("slides banao") || norm.contains("slide baniye")
        ) {
            return V65ParsedIntent(
                action = V65IntentAction.STUDIO_CREATE_PPT,
                requestedTheme = requestedTheme
            )
        }

        // 5. Studio Create Excel
        if (norm.contains("excel") || norm.contains("spreadsheet") || norm.contains("xlsx") ||
            norm.contains("budget sheet") || norm.contains("expense sheet")
        ) {
            return V65ParsedIntent(
                action = V65IntentAction.STUDIO_CREATE_EXCEL,
                requestedChartType = chartType ?: "bar"
            )
        }

        return V65ParsedIntent()
    }
}
