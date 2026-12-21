package com.jarvis.assistant.autoreply

import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.content.Context
import android.media.AudioAttributes
import android.media.RingtoneManager
import android.os.Build
import android.util.Log
import androidx.core.app.NotificationCompat
import com.jarvis.assistant.MainActivity
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import java.util.Locale
import java.util.concurrent.ConcurrentHashMap

enum class MessageUrgencyLevel(val wireValue: String, val displayLabel: String) {
    LOW("low", "Low"),
    NORMAL("normal", "Normal"),
    HIGH("urgent", "High"),
    EMERGENCY("emergency", "Emergency")
}

data class UrgencyAssessment(
    val level: MessageUrgencyLevel,
    val matchedSignals: List<String> = emptyList(),
    val shouldBypassQuietHours: Boolean = false,
    val shouldTriggerEmergencyAlert: Boolean = false,
    val shouldSpeakEmergencyWarning: Boolean = false
)

/**
 * Multi-lingual Urgency & Emergency Escalation Classifier (English, Hinglish, Benglish, Bangla).
 * Detects true emergencies (medical/hospital/accident/SOS or repeated urgent ping bursts >= 3 in 5m)
 * so critical alerts bypass Quiet Hours / Sleeping mode with a high-priority alert + JARVIS voice warning.
 */
object UrgencyClassifier {

    private const val TAG = "JarvisUrgencyClassifier"
    const val EMERGENCY_CHANNEL_ID = "jarvis_emergency_alerts"
    private const val EMERGENCY_PING_WINDOW_MS = 5L * 60_000L
    private const val REPEATED_URGENT_BURST_THRESHOLD = 3

    private val urgentPingHistoryBySender = ConcurrentHashMap<String, MutableList<Long>>()

    @Volatile
    internal var emergencyAudioHookForTesting: ((spokenWarning: String) -> Boolean)? = null

    @Volatile
    internal var emergencyNotificationHookForTesting: ((senderName: String, appLabel: String, snippet: String) -> Unit)? = null

    @Volatile
    private var lastEmergencyEscalationAtMs: Long = 0L

    private const val EMERGENCY_PREEMPT_WINDOW_MS = 15_000L

    fun isEmergencyAlertActiveNow(nowMs: Long = System.currentTimeMillis()): Boolean {
        val last = lastEmergencyEscalationAtMs
        return last > 0L && (nowMs - last) in 0L..EMERGENCY_PREEMPT_WINDOW_MS
    }

    fun markEmergencyAlertActiveForTesting(nowMs: Long = System.currentTimeMillis()) {
        lastEmergencyEscalationAtMs = nowMs
    }

    fun clearForTesting() {
        urgentPingHistoryBySender.clear()
        emergencyAudioHookForTesting = null
        emergencyNotificationHookForTesting = null
        lastEmergencyEscalationAtMs = 0L
    }

    /**
     * Calm, reassuring immediate acknowledgment dispatched on EMERGENCY bypassing
     * typing delay and per-sender turn cap (still honoring Block Auto-Reply).
     */
    @JvmStatic
    fun buildEmergencyInstantAck(userTitle: String, incomingText: String): String {
        val title = userTitle.trim().ifEmpty { "Sir" }
        val lower = incomingText.lowercase(Locale.ROOT)
        val hasBengali = incomingText.any { it in '\u0980'..'\u09FF' }
        val isBenglish = hasBengali || Regex("\\b(khub\\s+joruri|taratari|bhorti|bipod|ekhoni|dhoro)\\b").containsMatchIn(lower)
        val isHinglish = Regex("\\b(bahut\\s+urgent|bohot\\s+urgent|jaldi|turant|musibat|uthao|abhi\\s+call)\\b").containsMatchIn(lower)
        return when {
            isBenglish -> "Ami eta urgent hishebe mark kore $title-ke ekhoni alert kore diyechi. Unni shiggiri jogajog korben."
            isHinglish -> "Maine is message ko urgent mark karke $title ko abhi alert kar diya hai. Wo turant aapse contact karenge."
            else -> "I've flagged this as urgent and alerted $title right now."
        }
    }

    private val HARD_EMERGENCY_PATTERNS = listOf(
        Regex("\\b(emergency|ambulance|accident|icu|heart\\s+attack|bleeding|unconscious|injured|collapse|collapsed|kidnap|fire\\s+help|police|911|100|102|108|112|sos)\\b", RegexOption.IGNORE_CASE) to "emergency_keyword",
        Regex("\\b(hospital|hospitalized|admitted|er|trauma)\\b.*\\b(urgent|please|help|fast|jaldi|now|rush|call|taratari|accident|serious)\\b", RegexOption.IGNORE_CASE) to "hospital_urgent",
        Regex("\\b(urgent|please|help|fast|jaldi|now|rush|call|taratari)\\b.*\\b(hospital|accident|ambulance|icu)\\b", RegexOption.IGNORE_CASE) to "hospital_urgent",
        Regex("\\b(bahut\\s+urgent|bohot\\s+urgent|sakht\\s+zaroori|musibat\\s+mein|jaldi\\s+call\\s+(?:karo|uthao|pick\\s+kar)|jaan\\s+khatre)\\b", RegexOption.IGNORE_CASE) to "hinglish_emergency",
        Regex("\\b(khub\\s+joruri|taratari\\s+call\\s+(?:koro|kor|dhoro)|hospital-e\\s+bhorti|accident\\s+hoyeche|bipod|bipode)\\b", RegexOption.IGNORE_CASE) to "benglish_emergency"
    )

    private val NATIVE_BANGLA_EMERGENCY_TOKENS = listOf(
        "হাসপাতাল", "অ্যাক্সিডেন্ট", "খুব জরুরি", "বিপদে", "অ্যাম্বুলেন্স", "তাড়াতাড়ি কল", "দুর্ঘটনা"
    )

    private val HIGH_URGENCY_REGEX = Regex(
        "\\b(urgent|asap|right\\s+now|immediately|call\\s+me\\s+now|pick\\s+up\\s+(?:the\\s+)?(?:phone|call)|jaldi|turant|abhi\\s+call|taratari|ekhoni\\s+call|deadline\\s+now|flight\\s+gate)\\b",
        RegexOption.IGNORE_CASE
    )

    private val LOW_SIGNAL_REGEX = Regex(
        "^(?:fyi|no\\s+hurry|no\\s+rush|whenever\\s+you\\s+(?:can|are\\s+free)|later\\s+is\\s+fine|chill|casual|just\\s+sharing).*$",
        RegexOption.IGNORE_CASE
    )

    @JvmStatic
    @JvmOverloads
    fun classify(
        packageName: String,
        senderName: String,
        messageText: String,
        nowMs: Long = System.currentTimeMillis(),
        recordPingState: Boolean = true
    ): UrgencyAssessment {
        val text = messageText.trim()
        if (text.isEmpty()) {
            return UrgencyAssessment(level = MessageUrgencyLevel.LOW)
        }

        val matched = LinkedHashSet<String>()
        for ((pattern, tag) in HARD_EMERGENCY_PATTERNS) {
            if (pattern.containsMatchIn(text)) {
                matched.add(tag)
            }
        }
        if (NATIVE_BANGLA_EMERGENCY_TOKENS.any { text.contains(it) }) {
            matched.add("bangla_emergency")
        }

        if (matched.isNotEmpty()) {
            return UrgencyAssessment(
                level = MessageUrgencyLevel.EMERGENCY,
                matchedSignals = matched.toList(),
                shouldBypassQuietHours = true,
                shouldTriggerEmergencyAlert = true,
                shouldSpeakEmergencyWarning = true
            )
        }

        val hasHighUrgencyCue = HIGH_URGENCY_REGEX.containsMatchIn(text) ||
            text.contains("জরুরি") ||
            text.contains("তাড়াতাড়ি")
        val questionMarks = text.count { it == '?' }
        val exclamationMarks = text.count { it == '!' }
        val isRepeatedUrgentTone = hasHighUrgencyCue || questionMarks >= 3 || exclamationMarks >= 3

        if (recordPingState && isRepeatedUrgentTone) {
            val senderKey = "${packageName.trim().lowercase(Locale.ROOT)}|${JarvisAutonomousDatabase.normalizeContactRuleKey(senderName)}"
            val timestamps = urgentPingHistoryBySender.getOrPut(senderKey) { mutableListOf() }
            val recentCount = synchronized(timestamps) {
                val cutoff = nowMs - EMERGENCY_PING_WINDOW_MS
                timestamps.removeAll { it < cutoff }
                timestamps.add(nowMs)
                timestamps.size
            }
            if (urgentPingHistoryBySender.size > 500) {
                val cutoff = nowMs - EMERGENCY_PING_WINDOW_MS
                val staleKeys = urgentPingHistoryBySender.entries
                    .filter { (_, list) -> synchronized(list) { list.all { it < cutoff } } }
                    .map { it.key }
                staleKeys.forEach { urgentPingHistoryBySender.remove(it) }
                if (urgentPingHistoryBySender.size > 500) {
                    urgentPingHistoryBySender.keys.firstOrNull()?.let { urgentPingHistoryBySender.remove(it) }
                }
            }
            if (recentCount >= REPEATED_URGENT_BURST_THRESHOLD) {
                matched.add("repeated_urgent_pings_${recentCount}x_5m")
                return UrgencyAssessment(
                    level = MessageUrgencyLevel.EMERGENCY,
                    matchedSignals = matched.toList(),
                    shouldBypassQuietHours = true,
                    shouldTriggerEmergencyAlert = true,
                    shouldSpeakEmergencyWarning = true
                )
            }
        }

        if (hasHighUrgencyCue) {
            return UrgencyAssessment(
                level = MessageUrgencyLevel.HIGH,
                matchedSignals = listOf("high_urgency_cue")
            )
        }

        if (LOW_SIGNAL_REGEX.matches(text)) {
            return UrgencyAssessment(
                level = MessageUrgencyLevel.LOW,
                matchedSignals = listOf("low_urgency_hint")
            )
        }

        return UrgencyAssessment(level = MessageUrgencyLevel.NORMAL)
    }

    suspend fun triggerEmergencyEscalation(
        context: Context,
        senderName: String,
        appLabel: String,
        messageText: String,
        isOnCall: Boolean
    ) {
        lastEmergencyEscalationAtMs = System.currentTimeMillis()
        val cleanSender = AutoReplyHyperContextEngine.sanitizeSenderDisplayName(
            rawName = senderName,
            context = context
        ).ifEmpty { senderName.trim().ifEmpty { "Unknown contact" } }
        val cleanApp = appLabel.trim().ifEmpty { "Messages" }
        val snippet = messageText.trim().take(160)

        emergencyNotificationHookForTesting?.invoke(cleanSender, cleanApp, snippet)
            ?: postEmergencyHighPriorityNotification(context, cleanSender, cleanApp, snippet)

        if (!isOnCall) {
            val spokenWarning = "Urgent emergency message from $cleanSender on $cleanApp."
            val hook = emergencyAudioHookForTesting
            if (hook != null) {
                runCatching { hook(spokenWarning) }
            } else {
                withContext(Dispatchers.IO) {
                    runCatching {
                        CallerIntelligencePipeline.getInstance(context.applicationContext)
                            .speakAndAwaitCompletion(
                                text = spokenWarning,
                                languageCode = "en-IN",
                                forInAppAssistant = true
                            )
                    }.onFailure { err ->
                        Log.w(TAG, "Emergency voice warning failed cleanly: ${err.message}")
                    }
                }
            }
        }
    }

    private fun postEmergencyHighPriorityNotification(
        context: Context,
        cleanSender: String,
        cleanApp: String,
        snippet: String
    ) {
        runCatching {
            val nm = context.getSystemService(Context.NOTIFICATION_SERVICE) as? NotificationManager ?: return
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
                val soundUri = runCatching {
                    RingtoneManager.getDefaultUri(RingtoneManager.TYPE_NOTIFICATION)
                }.getOrNull()
                val audioAttrs = AudioAttributes.Builder()
                    .setUsage(AudioAttributes.USAGE_NOTIFICATION_EVENT)
                    .setContentType(AudioAttributes.CONTENT_TYPE_SONIFICATION)
                    .build()
                val channel = NotificationChannel(
                    EMERGENCY_CHANNEL_ID,
                    "Emergency Bypass Alerts",
                    NotificationManager.IMPORTANCE_HIGH
                ).apply {
                    description = "High-priority alerts when an urgent emergency message bypasses Quiet Hours"
                    enableVibration(true)
                    vibrationPattern = longArrayOf(0L, 280L, 140L, 320L)
                    if (soundUri != null) {
                        setSound(soundUri, audioAttrs)
                    }
                }
                nm.createNotificationChannel(channel)
            }

            val openIntent = PendingIntent.getActivity(
                context,
                91_400,
                context.packageManager.getLaunchIntentForPackage(context.packageName)
                    ?: android.content.Intent(context, MainActivity::class.java),
                PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE
            )

            val notifId = 91_400 + ((cleanSender.hashCode() and 0x7FF))
            val builder = NotificationCompat.Builder(context, EMERGENCY_CHANNEL_ID)
                .setContentTitle("EMERGENCY · $cleanApp ($cleanSender)")
                .setContentText(snippet)
                .setStyle(NotificationCompat.BigTextStyle().bigText(snippet))
                .setCategory(NotificationCompat.CATEGORY_ALARM)
                .setPriority(NotificationCompat.PRIORITY_MAX)
                .setDefaults(NotificationCompat.DEFAULT_ALL)
                .setAutoCancel(true)
                .setContentIntent(openIntent)

            nm.notify(
                notifId,
                com.jarvis.assistant.ui.JarvisNotificationBranding.apply(context, builder).build()
            )
        }
    }
}
