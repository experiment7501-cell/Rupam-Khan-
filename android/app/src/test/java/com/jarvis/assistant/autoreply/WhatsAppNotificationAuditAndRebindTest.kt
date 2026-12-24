package com.jarvis.assistant.autoreply

import android.app.Notification
import android.app.PendingIntent
import android.app.RemoteInput
import android.content.ComponentName
import android.content.Context
import android.content.Intent
import android.os.Process
import android.provider.Settings
import android.service.notification.StatusBarNotification
import androidx.core.app.NotificationCompat
import androidx.core.app.Person
import androidx.test.core.app.ApplicationProvider
import com.jarvis.assistant.automation.AccessibilityHealthState
import com.jarvis.assistant.automation.AccessibilityServiceHealth
import com.jarvis.assistant.automation.NativeDeviceController
import com.jarvis.assistant.context.JarvisContextEngine
import com.jarvis.assistant.context.RawScreenCapture
import com.jarvis.assistant.context.ScreenTextItem
import kotlinx.coroutines.runBlocking
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.Robolectric
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

/**
 * Deterministic Robolectric regression suite for Critical Fix 6:
 * - NotificationListenerService onListenerConnected / onListenerDisconnected live binder state & requestRebind()
 * - Detached binder visibility in DevicePermissionsHealth, HealthDiagnosticsSnapshot, and OemCompatibilityReport
 * - WhatsApp & WhatsApp Business RemoteInput discovery (standard Actions + WearableExtender) & group summary filtering
 * - NotificationCompat.MessagingStyle & WhatsApp quoted-reply header extraction ("You: ...\nhaan") + echo safeguard fix
 * - Mandatory audit logging on ALL drop paths ("haan" ack-only, AVAILABLE, Auto-Reply paused, Missing RemoteInput,
 *   Blocked contact, Active-Chat Guard) so zero incoming messages disappear without a Skipped audit ledger row
 */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35])
class WhatsAppNotificationAuditAndRebindTest {

    private lateinit var context: Context
    private lateinit var service: JarvisNotificationListenerService

    @Before
    fun setUp() {
        context = ApplicationProvider.getApplicationContext()
        resetAllState()
        service = Robolectric.buildService(JarvisNotificationListenerService::class.java)
            .create()
            .get()
    }

    @After
    fun tearDown() {
        resetAllState()
    }

    private fun resetAllState() {
        val appCtx = context.applicationContext
        JarvisNotificationListenerService.clearAllCaches()
        JarvisNotificationListenerService.setBoundStateForTesting(false)
        JarvisAutonomousDatabase.getInstance(appCtx).clearAllData()
        JarvisContextEngine.resetForTesting()
        runBlocking {
            UserConfigRepository.getInstance(appCtx).resetToDefaults()
        }
        Settings.Secure.putString(appCtx.contentResolver, "enabled_notification_listeners", "")
    }

    private fun grantNotificationListenerInSettings() {
        val component = ComponentName(context, JarvisNotificationListenerService::class.java)
        Settings.Secure.putString(
            context.contentResolver,
            "enabled_notification_listeners",
            component.flattenToString()
        )
    }

    private fun configureBusyAutoReply() {
        val repo = UserConfigRepository.getInstance(context)
        repo.updateIdentity(
            userName = "Abhishek",
            userHonorific = "Sir",
            assistantName = "JARVIS"
        )
        repo.updateAutoReplyControls(
            autoReplyEnabled = true,
            messagingMode = MessagingAutoReplyMode.FULL_AUTONOMOUS,
            whitelistedPackages = setOf("com.whatsapp", "com.whatsapp.w4b", "com.instagram.android")
        )
        repo.updateAutoReplySettings(
            availabilityStatus = AvailabilityStatus.BUSY,
            quietHoursEnabled = false
        )
    }

    private fun buildReplyPendingIntent(reqCode: Int = 101): PendingIntent {
        return PendingIntent.getBroadcast(
            context,
            reqCode,
            Intent("com.jarvis.assistant.TEST_WHATSAPP_REPLY"),
            PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE
        )
    }

    private fun buildPlatformReplyAction(label: String = "Reply"): Notification.Action {
        val ri = RemoteInput.Builder("key_text_reply")
            .setLabel(label)
            .setAllowFreeFormInput(true)
            .build()
        val icon = android.graphics.drawable.Icon.createWithResource(context, android.R.drawable.ic_menu_send)
        return Notification.Action.Builder(
            icon,
            label,
            buildReplyPendingIntent()
        ).addRemoteInput(ri).build()
    }

    private fun buildWhatsAppMessagingStyleNotification(
        senderName: String = "Rahul",
        senderKey: String? = "peer_rahul",
        messageText: String = "haan",
        timestampMs: Long = 1_750_000_000_000L,
        withRemoteInput: Boolean = true,
        isGroupSummary: Boolean = false,
        conversationTitle: String? = null
    ): Notification {
        val selfPerson = Person.Builder().setName("You").setKey("self_user").build()
        val peerPerson = Person.Builder().setName(senderName).setKey(senderKey).build()
        val style = NotificationCompat.MessagingStyle(selfPerson)
        if (!conversationTitle.isNullOrBlank()) {
            style.setConversationTitle(conversationTitle)
            style.setGroupConversation(true)
        }
        style.addMessage(messageText, timestampMs, peerPerson)

        val builder = NotificationCompat.Builder(context, "whatsapp_messages")
            .setSmallIcon(android.R.drawable.ic_dialog_email)
            .setContentTitle(senderName)
            .setContentText(messageText)
            .setStyle(style)

        if (isGroupSummary) {
            builder.setGroup("whatsapp_group_thread").setGroupSummary(true)
        }
        if (withRemoteInput) {
            val compatRi = androidx.core.app.RemoteInput.Builder("key_text_reply")
                .setLabel("Reply")
                .setAllowFreeFormInput(true)
                .build()
            val compatAction = NotificationCompat.Action.Builder(
                android.R.drawable.ic_menu_send,
                "Reply",
                buildReplyPendingIntent()
            ).addRemoteInput(compatRi).build()
            builder.addAction(compatAction)
        }
        return builder.build()
    }

    private fun wrapSbn(
        pkg: String = "com.whatsapp",
        id: Int = 1001,
        tag: String? = "chat_rahul",
        notification: Notification,
        postTime: Long = System.currentTimeMillis()
    ): StatusBarNotification {
        @Suppress("DEPRECATION")
        return StatusBarNotification(
            pkg,
            pkg,
            id,
            tag,
            10010,
            10010,
            0,
            notification,
            Process.myUserHandle(),
            postTime
        )
    }

    // -------------------------------------------------------------------------
    // 1. Binder Lifecycle, requestRebind() Hardening & Diagnostics Surface
    // -------------------------------------------------------------------------

    @Test
    fun binderLifecycle_updatesStateAndRequestsRebindOnlyWhenPermissionGranted() {
        assertFalse(JarvisNotificationListenerService.isNotificationListenerBound())
        assertFalse(JarvisNotificationListenerService.isBoundFlow.value)

        // Connected -> bound = true
        service.onListenerConnected()
        assertTrue(JarvisNotificationListenerService.isNotificationListenerBound())
        assertTrue(JarvisNotificationListenerService.isBoundFlow.value)

        // Disconnected WITHOUT permission -> bound = false, NO rebind attempted
        val capturedComponents = mutableListOf<ComponentName>()
        JarvisNotificationListenerService.rebindInvokerForTesting = { cn ->
            capturedComponents.add(cn)
        }
        service.onListenerDisconnected()
        assertFalse(JarvisNotificationListenerService.isNotificationListenerBound())
        assertFalse(JarvisNotificationListenerService.isBoundFlow.value)
        assertEquals(0, JarvisNotificationListenerService.rebindRequestCountForTesting)
        assertTrue(capturedComponents.isEmpty())

        // Grant permission, connect, then disconnect -> must automatically invoke requestRebind()
        grantNotificationListenerInSettings()
        service.onListenerConnected()
        assertTrue(JarvisNotificationListenerService.isNotificationListenerBound())

        service.onListenerDisconnected()
        assertFalse(JarvisNotificationListenerService.isNotificationListenerBound())
        assertFalse(JarvisNotificationListenerService.isBoundFlow.value)
        assertEquals(1, JarvisNotificationListenerService.rebindRequestCountForTesting)
        assertEquals(
            ComponentName(context, JarvisNotificationListenerService::class.java),
            capturedComponents.single()
        )
    }

    @Test
    fun diagnosticsAndOemWizard_surfaceDetachedBinderStateAfterApkUpdate() {
        grantNotificationListenerInSettings()
        JarvisNotificationListenerService.setBoundStateForTesting(false)

        val rebindCalls = mutableListOf<ComponentName>()
        JarvisNotificationListenerService.rebindInvokerForTesting = { cn -> rebindCalls.add(cn) }

        val deviceController = NativeDeviceController(context)
        val perms = deviceController.inspectPermissionsHealth()
        assertTrue(perms.notificationListenerEnabled)
        assertFalse(
            "Detached binder must report isNotificationListenerBound = false even when Settings permission is granted",
            perms.isNotificationListenerBound
        )
        assertEquals(11, perms.totalCount)

        val oemReport = OemCompatibilityWizard.inspectDeviceCompatibility(context)
        assertTrue(oemReport.notificationListenerPermissionGranted)
        assertFalse(oemReport.isNotificationListenerBound)
        val nlsCheck = oemReport.checks.first { it.key == "notification_listener" }
        assertFalse(
            "OEM Notification Listener check must not report ready while binder is detached",
            nlsCheck.granted
        )
        assertTrue(
            nlsCheck.description.contains("detached", ignoreCase = true) ||
                nlsCheck.description.contains("APK update", ignoreCase = true)
        )
        assertTrue("Rebind should have been triggered automatically", rebindCalls.isNotEmpty())

        val snapshot = AccessibilityServiceHealth.buildDiagnosticsSnapshot(
            context = context,
            oemUi = "Hello UI",
            lastWebSearchResultCode = "NONE",
            healthStateOverride = AccessibilityHealthState.ACTIVE,
            lastErrorOverride = ""
        )
        assertTrue(snapshot.notificationListenerPermissionGranted)
        assertFalse(snapshot.isNotificationListenerBound)
        assertTrue(snapshot.toRedactedReport().contains("Notification Listener: DETACHED_UNBOUND"))

        // Once binder reconnects, Diagnostics & OEM Wizard report BOUND / granted
        JarvisNotificationListenerService.setBoundStateForTesting(true)
        val reconnectedSnap = AccessibilityServiceHealth.buildDiagnosticsSnapshot(
            context = context,
            oemUi = "Hello UI",
            lastWebSearchResultCode = "NONE",
            healthStateOverride = AccessibilityHealthState.ACTIVE,
            lastErrorOverride = ""
        )
        assertTrue(reconnectedSnap.toRedactedReport().contains("Notification Listener: BOUND"))
    }

    // -------------------------------------------------------------------------
    // 2. RemoteInput Discovery & Group Summary Handling
    // -------------------------------------------------------------------------

    @Test
    fun remoteInputCompat_findsActionsInPlatformWearableAndCompatWearableExtenders() {
        val action = buildPlatformReplyAction("Reply")
        val platformWearableNotif = Notification.Builder(context, "wa_msgs")
            .setSmallIcon(android.R.drawable.ic_dialog_email)
            .setContentTitle("Rahul")
            .setContentText("haan")
            .extend(Notification.WearableExtender().addAction(action))
            .build()

        val resolvedPlatformWearable = JarvisNotificationListenerService.findRemoteInputActionCompat(platformWearableNotif)
        assertNotNull("Expected RemoteInput discovery inside Notification.WearableExtender", resolvedPlatformWearable)
        assertEquals("platform_wearable_extender", resolvedPlatformWearable!!.source)
        assertTrue(JarvisNotificationListenerService.hasRemoteInputReplyAction(platformWearableNotif))

        val compatRi = androidx.core.app.RemoteInput.Builder("w4b_reply")
            .setLabel("Reply")
            .setAllowFreeFormInput(true)
            .build()
        val compatAction = NotificationCompat.Action.Builder(
            android.R.drawable.ic_menu_send,
            "Reply",
            buildReplyPendingIntent(202)
        ).addRemoteInput(compatRi).build()
        val compatWearableNotif = NotificationCompat.Builder(context, "w4b_msgs")
            .setSmallIcon(android.R.drawable.ic_dialog_email)
            .setContentTitle("Ananya")
            .setContentText("Calling in 5m?")
            .extend(NotificationCompat.WearableExtender().addAction(compatAction))
            .build()

        val resolvedCompatWearable = JarvisNotificationListenerService.findRemoteInputActionCompat(compatWearableNotif)
        assertNotNull("Expected RemoteInput discovery inside NotificationCompat.WearableExtender", resolvedCompatWearable)
        assertTrue(
            "Expected source in platform_wearable_extender or compat_wearable_extender, got ${resolvedCompatWearable!!.source}",
            resolvedCompatWearable.source in setOf("platform_wearable_extender", "compat_wearable_extender")
        )
        assertEquals("w4b_reply", resolvedCompatWearable.remoteInputs.firstOrNull()?.resultKey)
        assertTrue(resolvedCompatWearable.remoteInputs.any { it.allowFreeFormInput })
        assertTrue(JarvisNotificationListenerService.hasRemoteInputReplyAction(compatWearableNotif))

        // Grouped WhatsApp summary WITH RemoteInput is NOT discarded; summary WITHOUT RemoteInput IS discarded
        val replyableGroupSummary = buildWhatsAppMessagingStyleNotification(
            senderName = "Rahul",
            messageText = "haan",
            withRemoteInput = true,
            isGroupSummary = true
        )
        assertFalse(
            "Grouped summary carrying a valid RemoteInput action must not be silently dropped",
            JarvisNotificationListenerService.isOngoingOrProgressSystemNotification(replyableGroupSummary)
        )

        val bareGroupSummary = buildWhatsAppMessagingStyleNotification(
            senderName = "WhatsApp",
            messageText = "2 new messages",
            withRemoteInput = false,
            isGroupSummary = true
        )
        assertTrue(
            "Pure group summary placeholder without RemoteInput must stay blocked",
            JarvisNotificationListenerService.isOngoingOrProgressSystemNotification(bareGroupSummary)
        )
    }

    // -------------------------------------------------------------------------
    // 3. MessagingStyle, Quoted Replies ("You: ...\nhaan") & Echo Safeguard
    // -------------------------------------------------------------------------

    @Test
    fun messagingStyle_extractsQuotedReplyFromPeerAndDropsSelfSentMessages() {
        val cfg = UserPersonalizationConfig(userName = "Abhishek", assistantName = "JARVIS")

        val peerQuotedReply = buildWhatsAppMessagingStyleNotification(
            senderName = "Rahul",
            senderKey = "peer_rahul",
            messageText = "You: Kal call karu?\nhaan",
            withRemoteInput = true
        )
        val extracted = JarvisNotificationListenerService.extractIncomingPayloadForTesting(peerQuotedReply, cfg)
        assertNotNull("WhatsApp quoted reply from peer must NOT be discarded as self-sent", extracted)
        assertEquals("Rahul", extracted!!.first)
        assertEquals("haan", extracted.second)

        // Genuine self-sent message (person == null) -> MUST return null
        val selfPerson = Person.Builder().setName("You").setKey("self_user").build()
        val selfStyle = NotificationCompat.MessagingStyle(selfPerson)
            .addMessage(
                "Haan main 10 min mein call karta hoon",
                1_750_000_005_000L,
                null as Person?
            )
        val selfNotif = NotificationCompat.Builder(context, "whatsapp_messages")
            .setSmallIcon(android.R.drawable.ic_dialog_email)
            .setContentTitle("Rahul")
            .setStyle(selfStyle)
            .build()
        assertNull(
            "Self-sent MessagingStyle message (person == null) must return null",
            JarvisNotificationListenerService.extractIncomingPayloadForTesting(selfNotif, cfg)
        )

        // Fresh incoming "haan" must not be dropped as echo if stale rawText matches RemoteInput history
        val staleEchoNotDropped = JarvisNotificationListenerService.isRemoteInputEchoUpdate(
            remoteInputHistory = listOf("I'll call you back soon"),
            latestMessage = "haan",
            senderName = "Rahul",
            rawText = "I'll call you back soon",
            sbnKey = "0|com.whatsapp|50|chat_rahul|10010",
            convKey = "com.whatsapp|Rahul",
            packageName = "com.whatsapp",
            nowMs = 1_750_000_020_000L
        )
        assertFalse(
            "Genuinely new incoming 'haan' must not be dropped because of stale Notification.EXTRA_TEXT",
            staleEchoNotDropped
        )
    }

    // -------------------------------------------------------------------------
    // 4. Mandatory Audit Logging on ALL Drop Paths ("haan" & Co.)
    // -------------------------------------------------------------------------

    @Test
    fun onNotificationPosted_logsSkippedAuditRowForHaanAndEveryOperationalSkipPath() {
        val db = JarvisAutonomousDatabase.getInstance(context)
        assertEquals(23, JarvisAutonomousDatabase.DB_VERSION)

        configureBusyAutoReply()
        val repo = UserConfigRepository.getInstance(context)
        val baseTs = 1_750_000_100_000L

        // Case A: Exact repro — WhatsApp "haan" in BUSY mode must log Skipped: Short/ack-only message
        val haanNotif = buildWhatsAppMessagingStyleNotification(
            senderName = "Rahul",
            senderKey = "peer_rahul",
            messageText = "haan",
            timestampMs = baseTs,
            withRemoteInput = true
        )
        service.onNotificationPosted(wrapSbn(pkg = "com.whatsapp", id = 101, tag = "rahul", notification = haanNotif, postTime = baseTs))
        JarvisNotificationListenerService.drainPendingNotificationWorkForTest()

        // Case B: Missing RemoteInput on WhatsApp Business must log Skipped: Missing RemoteInput
        val noReplyNotif = buildWhatsAppMessagingStyleNotification(
            senderName = "Priya",
            senderKey = "peer_priya",
            messageText = "Kal meeting 11 baje hai?",
            timestampMs = baseTs + 1_000L,
            withRemoteInput = false
        )
        service.onNotificationPosted(wrapSbn(pkg = "com.whatsapp.w4b", id = 102, tag = "priya", notification = noReplyNotif, postTime = baseTs + 1_000L))
        JarvisNotificationListenerService.drainPendingNotificationWorkForTest()

        // Case C: Blocked contact must log Skipped: Blocked contact
        db.upsertContactRule("Spam Merchant", ContactAutoReplyRuleMode.BLOCK)
        val blockedNotif = buildWhatsAppMessagingStyleNotification(
            senderName = "Spam Merchant",
            senderKey = "peer_spam",
            messageText = "Urgent call me back",
            timestampMs = baseTs + 2_000L,
            withRemoteInput = true
        )
        service.onNotificationPosted(wrapSbn(pkg = "com.whatsapp", id = 103, tag = "spam", notification = blockedNotif, postTime = baseTs + 2_000L))
        JarvisNotificationListenerService.drainPendingNotificationWorkForTest()

        // Case D: Active-Chat Guard open on same chat must log Skipped: Active-Chat Guard
        val engine = JarvisContextEngine.getInstance(context)
        engine.ingestRawScreenCapture(
            RawScreenCapture(
                packageName = "com.whatsapp",
                appLabel = "WhatsApp",
                snippets = listOf(ScreenTextItem("Karan"), ScreenTextItem("Online")),
                chatHeaderTitle = "Karan",
                hasFocusedEditableInput = true,
                isOpenChatThread = true,
                capturedAtMs = System.currentTimeMillis()
            )
        )
        val activeChatNotif = buildWhatsAppMessagingStyleNotification(
            senderName = "Karan",
            senderKey = "peer_karan",
            messageText = "Project file bhej do bhai",
            timestampMs = baseTs + 3_000L,
            withRemoteInput = true
        )
        service.onNotificationPosted(wrapSbn(pkg = "com.whatsapp", id = 104, tag = "karan", notification = activeChatNotif, postTime = baseTs + 3_000L))
        JarvisNotificationListenerService.drainPendingNotificationWorkForTest()
        JarvisContextEngine.resetForTesting()

        // Case E: Status AVAILABLE must log Skipped: Status AVAILABLE
        repo.updateAutoReplySettings(availabilityStatus = AvailabilityStatus.AVAILABLE)
        val availableNotif = buildWhatsAppMessagingStyleNotification(
            senderName = "Aditya",
            senderKey = "peer_aditya",
            messageText = "Free ho kya abhi?",
            timestampMs = baseTs + 4_000L,
            withRemoteInput = true
        )
        service.onNotificationPosted(wrapSbn(pkg = "com.whatsapp", id = 105, tag = "aditya", notification = availableNotif, postTime = baseTs + 4_000L))
        JarvisNotificationListenerService.drainPendingNotificationWorkForTest()

        // Case F: Auto-Reply paused must log Skipped: Auto-Reply paused
        repo.updateAutoReplyControls(autoReplyEnabled = false)
        val pausedNotif = buildWhatsAppMessagingStyleNotification(
            senderName = "Meera",
            senderKey = "peer_meera",
            messageText = "Dinner tonight?",
            timestampMs = baseTs + 5_000L,
            withRemoteInput = true
        )
        service.onNotificationPosted(wrapSbn(pkg = "com.whatsapp", id = 106, tag = "meera", notification = pausedNotif, postTime = baseTs + 5_000L))

        JarvisNotificationListenerService.drainPendingNotificationWorkForTest()

        val skippedPage = db.getAutoReplyHistoryPage(
            limit = 50,
            offset = 0,
            filter = AutoReplyHistoryFilter.SKIPPED
        )
        assertEquals(
            "Every skipped incoming message (including 'haan') must leave an audit entry in Skipped ledger",
            6,
            skippedPage.items.size
        )

        val bySender = skippedPage.items.associateBy { it.senderName }
        assertEquals("haan", bySender["Rahul"]?.messageText)
        assertEquals("Skipped: Short/ack-only message", bySender["Rahul"]?.skipReason)

        assertEquals("Skipped: Missing RemoteInput", bySender["Priya"]?.skipReason)
        assertTrue(bySender["Spam Merchant"]?.skipReason.orEmpty().startsWith("Skipped: Blocked contact"))
        assertEquals("Skipped: Active-Chat Guard", bySender["Karan"]?.skipReason)
        assertEquals("Skipped: Status AVAILABLE", bySender["Aditya"]?.skipReason)
        assertEquals("Skipped: Auto-Reply paused", bySender["Meera"]?.skipReason)

        // Verify ALL rows have SKIPPED decisionStatus and status = "skipped"
        assertTrue(skippedPage.items.all { it.status == "skipped" && it.resolvedDecisionStatus == AutoReplyDecisionStatus.SKIPPED })
    }
}
