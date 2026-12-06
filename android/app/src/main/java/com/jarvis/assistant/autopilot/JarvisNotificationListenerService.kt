package com.jarvis.assistant.autopilot

import android.app.Notification
import android.app.PendingIntent
import android.app.RemoteInput
import android.content.Intent
import android.os.Bundle
import android.service.notification.NotificationListenerService
import android.service.notification.StatusBarNotification
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.flow.MutableSharedFlow
import kotlinx.coroutines.flow.SharedFlow
import kotlinx.coroutines.flow.asSharedFlow
import kotlinx.coroutines.launch
import org.json.JSONObject
import java.util.concurrent.ConcurrentHashMap

data class IncomingChatNotification(
    val key: String,
    val packageName: String,
    val senderName: String,
    val messageText: String,
    val timestampMs: Long,
    val hasDirectRemoteReply: Boolean,
    val autoReplied: Boolean = false,
    val generatedReply: String = ""
) {
    fun toJsonObject(): JSONObject {
        return JSONObject().apply {
            put("key", key)
            put("packageName", packageName)
            put("senderName", senderName)
            put("messageText", messageText)
            put("timestampMs", timestampMs)
            put("hasDirectRemoteReply", hasDirectRemoteReply)
            put("autoReplied", autoReplied)
            put("generatedReply", generatedReply)
        }
    }
}

class JarvisNotificationListenerService : NotificationListenerService() {

    private data class CachedRemoteReplyAction(
        val actionIntent: PendingIntent,
        val remoteInputs: Array<RemoteInput>,
        val senderName: String,
        val packageName: String,
        val capturedAtMs: Long
    )

    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)

    override fun onListenerConnected() {
        super.onListenerConnected()
        instance = this
    }

    override fun onListenerDisconnected() {
        if (instance === this) {
            instance = null
        }
        super.onListenerDisconnected()
    }

    override fun onDestroy() {
        if (instance === this) {
            instance = null
        }
        scope.coroutineContext[kotlinx.coroutines.Job]?.cancel()
        super.onDestroy()
    }

    override fun onNotificationPosted(sbn: StatusBarNotification?) {
        val notificationSbn = sbn ?: return
        val pkg = notificationSbn.packageName ?: return
        if (pkg == packageName) return

        val configRepo = UserConfigRepository.getInstance(applicationContext)
        val cfg = configRepo.currentConfig
        if (!cfg.whitelistedPackages.contains(pkg)) return

        val notification = notificationSbn.notification ?: return
        if ((notification.flags and Notification.FLAG_GROUP_SUMMARY) != 0) return

        val extras = notification.extras ?: return
        val title = extras.getCharSequence(Notification.EXTRA_TITLE)?.toString()?.trim() ?: ""
        val text = (extras.getCharSequence(Notification.EXTRA_BIG_TEXT)
            ?: extras.getCharSequence(Notification.EXTRA_TEXT))?.toString()?.trim() ?: ""

        if (title.isEmpty() || text.isEmpty()) return
        if (isIgnoredSystemOrOngoingBanner(title, text)) return

        // Dedup identical notification bursts within 4 seconds and evict stale entries
        val signature = "$pkg|$title|$text"
        val now = System.currentTimeMillis()
        val prevTime = recentSignatures[signature] ?: 0L
        if (now - prevTime < 4_000L) return
        recentSignatures[signature] = now
        if (recentSignatures.size > 200) {
            val cutoff = now - 60_000L
            recentSignatures.entries.removeIf { it.value < cutoff }
        }

        val sbnKey = notificationSbn.key ?: return
        val replyAction = findRemoteInputAction(notification)
        if (replyAction != null) {
            val remoteInputs = replyAction.remoteInputs
            val actionIntent = replyAction.actionIntent
            if (remoteInputs != null && remoteInputs.isNotEmpty() && actionIntent != null) {
                cachedReplyActions[sbnKey] = CachedRemoteReplyAction(
                    actionIntent = actionIntent,
                    remoteInputs = remoteInputs,
                    senderName = title,
                    packageName = pkg,
                    capturedAtMs = now
                )
                if (cachedReplyActions.size > 64) {
                    val actionCutoff = now - 30 * 60_000L
                    cachedReplyActions.entries.removeIf { it.value.capturedAtMs < actionCutoff }
                }
            }
        }

        val event = IncomingChatNotification(
            key = sbnKey,
            packageName = pkg,
            senderName = title,
            messageText = text,
            timestampMs = now,
            hasDirectRemoteReply = replyAction != null
        )
        synchronized(recentMessages) {
            recentMessages.add(0, event)
            while (recentMessages.size > 30) {
                recentMessages.removeAt(recentMessages.lastIndex)
            }
        }

        scope.launch {
            _incomingFlow.emit(event)
            // Edge Case: If an incoming phone call is ringing or active, prioritize call handling over chat auto-reply
            if (JarvisCallManager.isCallActiveOrRingingStatic()) {
                return@launch
            }
            if (cfg.effectiveAutoPilotActive &&
                cfg.effectiveMessagingMode == MessagingAutoPilotMode.FULL_AUTONOMOUS &&
                replyAction != null
            ) {
                val replyText = CallerIntelligencePipeline.generateStyleMatchedChatReply(
                    config = cfg,
                    appPackage = pkg,
                    senderName = title,
                    incomingMessage = text
                )
                if (replyText.isNotBlank()) {
                    val sent = sendDirectRemoteReply(sbnKey, replyText)
                    if (sent) {
                        val updated = event.copy(autoReplied = true, generatedReply = replyText)
                        _incomingFlow.emit(updated)
                    }
                }
            }
        }
    }

    private fun isIgnoredSystemOrOngoingBanner(title: String, text: String): Boolean {
        val lowerTitle = title.lowercase()
        val lowerText = text.lowercase()
        return lowerText.contains("checking for new messages") ||
            lowerText.contains("whatsapp web is currently active") ||
            lowerText.contains("backup in progress") ||
            lowerTitle == "whatsapp" && lowerText.contains("new messages")
    }

    private fun findRemoteInputAction(notification: Notification): Notification.Action? {
        val actions = notification.actions ?: return null
        for (action in actions) {
            val inputs = action.remoteInputs ?: continue
            if (inputs.isNotEmpty() && action.actionIntent != null) {
                return action
            }
        }
        return null
    }

    companion object {
        @Volatile
        private var instance: JarvisNotificationListenerService? = null

        private val cachedReplyActions = ConcurrentHashMap<String, CachedRemoteReplyAction>()
        private val recentSignatures = ConcurrentHashMap<String, Long>()
        private val recentMessages = java.util.Collections.synchronizedList(mutableListOf<IncomingChatNotification>())

        private val _incomingFlow = MutableSharedFlow<IncomingChatNotification>(extraBufferCapacity = 32)
        val incomingFlow: SharedFlow<IncomingChatNotification> = _incomingFlow.asSharedFlow()

        @JvmStatic
        fun isConnected(): Boolean = instance != null

        @JvmStatic
        fun getRecentNotifications(): List<IncomingChatNotification> =
            synchronized(recentMessages) { ArrayList(recentMessages) }

        @JvmStatic
        fun sendDirectRemoteReply(notificationKey: String, replyText: String): Boolean {
            val svc = instance ?: return false
            val cached = cachedReplyActions[notificationKey] ?: return false
            return try {
                val fillIntent = Intent()
                val bundle = Bundle()
                for (input in cached.remoteInputs) {
                    bundle.putCharSequence(input.resultKey, replyText)
                }
                RemoteInput.addResultsToIntent(cached.remoteInputs, fillIntent, bundle)
                cached.actionIntent.send(svc.applicationContext, 0, fillIntent)
                true
            } catch (_: Exception) {
                false
            }
        }
    }
}
