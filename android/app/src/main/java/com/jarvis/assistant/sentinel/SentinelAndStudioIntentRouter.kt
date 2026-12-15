package com.jarvis.assistant.sentinel

import androidx.annotation.Keep
import java.util.Locale

@Keep
enum class V65IntentAction {
    NONE,
    ARM_SENTINEL,
    DISARM_SENTINEL,
    START_SAFETY_CHECK_IN,
    CONFIRM_IM_SAFE,
    UNLOCK_PC_VAULT,
    LOCK_PC_VAULT,
    STUDIO_CREATE_PPT,
    STUDIO_EDIT_PPT,
    STUDIO_CREATE_EXCEL,
    STUDIO_CONVERT_PDF
}

@Keep
data class V65ParsedIntent(
    val action: V65IntentAction = V65IntentAction.NONE,
    val checkInMinutes: Int = 30,
    val requestedTheme: String? = null,
    val requestedSlideIndex: Int? = null,
    val requestedChartType: String? = null
)

/**
 * JARVIS V6.5 — 3-Language Native Intent Router (Hinglish, Banglish, English ONLY).
 *
 * Recognizes natural voice/text commands across Pillars 1–4 without colliding with general chat:
 * - Anti-Theft Guard ("arm pocket guard", "phone guard on kar do", "pocket guard chalu koro")
 * - Dead-Man Safety Check-In ("30 min mein check in karna", "20 min por check in koro", "I'm safe")
 * - PC Vault ("unlock my PC vault", "vault kholo", "vault lock kar do", "vault bondho koro")
 * - Executive Studio ("make a ppt", "slides banao", "ppt baniye dao", "slide 3 ko bar chart bana do",
 *   "midnight navy theme", "excel sheet banao")
 */
object SentinelAndStudioIntentRouter {

    fun parse(utterance: String): V65ParsedIntent {
        val norm = utterance.trim().lowercase(Locale.US)
        if (norm.isEmpty()) return V65ParsedIntent()

        // 1. Dead-Man Safety Check-In confirmation ("I'm safe" / "main safe hoon" / "ami safe achi")
        if (norm.contains("i'm safe") || norm.contains("im safe") || norm.contains("i am safe") ||
            norm.contains("main safe") || norm.contains("ami safe") || norm.contains("cancel check in") ||
            norm.contains("check-in cancel")
        ) {
            return V65ParsedIntent(action = V65IntentAction.CONFIRM_IM_SAFE)
        }

        // 2. Start Safety Check-In ("check in on me in 30 min", "25 min mein check in", "20 min por check in")
        if (norm.contains("check in") || norm.contains("check-in") || norm.contains("safety timer") ||
            norm.contains("dead man")
        ) {
            val minsMatch = Regex("(\\d{1,3})\\s*(min|minute|minutes|m\\b)").find(norm)
            val mins = minsMatch?.groupValues?.get(1)?.toIntOrNull()?.coerceIn(1, 240) ?: 30
            return V65ParsedIntent(action = V65IntentAction.START_SAFETY_CHECK_IN, checkInMinutes = mins)
        }

        // 3. Anti-Theft Guard Arm / Disarm
        val mentionsGuard = norm.contains("anti-theft") || norm.contains("anti theft") ||
            norm.contains("sentinel guard") || norm.contains("pocket guard") ||
            norm.contains("charger guard") || norm.contains("table guard") ||
            norm.contains("phone guard")
        if (mentionsGuard) {
            val isDisarm = norm.contains("disarm") || norm.contains("off") ||
                norm.contains("band") || norm.contains("bondho") || norm.contains("stop")
            return V65ParsedIntent(
                action = if (isDisarm) V65IntentAction.DISARM_SENTINEL else V65IntentAction.ARM_SENTINEL
            )
        }

        // 4. PC Vault Unlock / Lock
        if (norm.contains("vault")) {
            val isLock = norm.contains("lock") || norm.contains("band") ||
                norm.contains("bondho") || norm.contains("panic")
            val isUnlock = norm.contains("unlock") || norm.contains("open") ||
                norm.contains("kholo") || norm.contains("khulo")
            if (isLock && !isUnlock) {
                return V65ParsedIntent(action = V65IntentAction.LOCK_PC_VAULT)
            }
            if (isUnlock) {
                return V65ParsedIntent(action = V65IntentAction.UNLOCK_PC_VAULT)
            }
        }

        // 5. Studio Presentation Edit (`slide N`, `theme`, `chart`)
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

        // 6. Studio Create Presentation
        if (norm.contains("ppt") || norm.contains("powerpoint") || norm.contains("presentation") ||
            norm.contains("pitch deck") || norm.contains("slides banao") || norm.contains("slide baniye")
        ) {
            return V65ParsedIntent(
                action = V65IntentAction.STUDIO_CREATE_PPT,
                requestedTheme = requestedTheme
            )
        }

        // 7. Studio Create Excel
        if (norm.contains("excel") || norm.contains("spreadsheet") || norm.contains("xlsx") ||
            norm.contains("budget sheet") || norm.contains("expense sheet")
        ) {
            return V65ParsedIntent(
                action = V65IntentAction.STUDIO_CREATE_EXCEL,
                requestedChartType = chartType ?: "bar"
            )
        }

        // 8. Studio Convert to PDF
        if ((norm.contains("convert") || norm.contains("export")) && norm.contains("pdf")) {
            return V65ParsedIntent(action = V65IntentAction.STUDIO_CONVERT_PDF)
        }

        return V65ParsedIntent()
    }
}
