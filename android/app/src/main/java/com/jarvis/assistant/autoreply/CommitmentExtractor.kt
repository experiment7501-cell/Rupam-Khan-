package com.jarvis.assistant.autoreply

import java.util.Locale

data class ExtractedCommitment(
    val summary: String,
    val dueHint: String = "",
    val urgency: String = "normal"
)

/**
 * Deterministic extractor for actionable commitments, callbacks, meetings, and file requests
 * inside incoming notification bursts so JARVIS persists structured follow-ups locally.
 */
object CommitmentExtractor {

    private val CALLBACK_REGEX = Regex(
        "\\b(call\\s+(?:me\\s+)?back|ring\\s+me|call\\s+kar(?:na|o|dena)?|call\\s+koro|phone\\s+koro|ekbar\\s+call|mujhe\\s+call)\\b",
        RegexOption.IGNORE_CASE
    )
    private val SCHEDULE_REGEX = Regex(
        "\\b(meet(?:ing)?|milte|milna|dekha\\s+hobe|kal\\s+(?:aa|mil|call)|tomorrow|tonight|today\\s+evening|aaj\\s+shaam|ajke\\s+bikal|appointment|session|standup|zoom|gmeet)\\b",
        RegexOption.IGNORE_CASE
    )
    private val DELIVERABLE_REGEX = Regex(
        "\\b(send\\s+(?:me\\s+)?(?:the\\s+)?(?:file|pdf|doc|document|report|link|notes|photo|photos|invoice|code|details)|bhej\\s+dena|bhejo|pathiye\\s+dio|pathao|share\\s+(?:the\\s+)?(?:file|link|report))\\b",
        RegexOption.IGNORE_CASE
    )
    private val REMINDER_ACTION_REGEX = Regex(
        "\\b(don'?t\\s+forget|remind(?:er)?|yaad\\s+(?:rakhna|dilana)|mone\\s+rakho|deadline|submit|by\\s+\\d{1,2}(?::\\d{2})?\\s*(?:am|pm)?)\\b",
        RegexOption.IGNORE_CASE
    )

    private val TIME_HINT_REGEX = Regex(
        "\\b(\\d{1,2}(?::\\d{2})?\\s*(?:am|pm|baje|ta)|tonight|tomorrow|today|kal|aaj|ajke|evening|shaam|morning|subah|sokal|bikal|after\\s+\\d+\\s*(?:min|mins|hr|hrs|hour|hours))\\b",
        RegexOption.IGNORE_CASE
    )

    @JvmStatic
    fun extract(
        senderName: String,
        incomingMessage: String,
        urgencyLevel: MessageUrgencyLevel = MessageUrgencyLevel.NORMAL
    ): ExtractedCommitment? {
        val text = incomingMessage.trim()
        if (text.length < 4) return null

        val lower = text.lowercase(Locale.ROOT)
        val kindLabel = when {
            CALLBACK_REGEX.containsMatchIn(lower) || text.contains("কল") -> "Callback requested"
            DELIVERABLE_REGEX.containsMatchIn(lower) || text.contains("পাঠাও") || text.contains("ফাইল") -> "Send requested item"
            SCHEDULE_REGEX.containsMatchIn(lower) || text.contains("দেখা") -> "Scheduled follow-up / meetup"
            REMINDER_ACTION_REGEX.containsMatchIn(lower) || text.contains("মনে") -> "Action reminder"
            else -> return null
        }

        val dueHint = TIME_HINT_REGEX.find(text)?.value?.trim().orEmpty()
        val cleanSender = senderName.trim().ifEmpty { "Contact" }
        val compactMsg = text.replace(Regex("\\s+"), " ").take(110)
        val summary = "$kindLabel ($cleanSender): $compactMsg"
        val resolvedUrgency = when (urgencyLevel) {
            MessageUrgencyLevel.EMERGENCY -> "emergency"
            MessageUrgencyLevel.HIGH -> "urgent"
            MessageUrgencyLevel.LOW -> "low"
            MessageUrgencyLevel.NORMAL -> "normal"
        }

        return ExtractedCommitment(
            summary = summary,
            dueHint = dueHint,
            urgency = resolvedUrgency
        )
    }
}
