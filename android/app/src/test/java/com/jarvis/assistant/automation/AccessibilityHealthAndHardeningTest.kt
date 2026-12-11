package com.jarvis.assistant.automation

import android.content.Context
import androidx.test.core.app.ApplicationProvider
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import java.io.File

/**
 * Deterministic verification for Phase 1 + Enhancements 1 & 4:
 * - True 3-state Accessibility Health evaluator (DISABLED / MALFUNCTIONING_OR_UNBOUND / ACTIVE)
 * - Crash diagnostic persistence & strict redaction (API keys, Bearer tokens, emails, long numbers)
 * - Dynamic OEM skin detection across Android 14-17 devices (no hardcoded OEM assumptions)
 * - Single unified accessibility XML config (no xml-v30 split) & ProGuard keep rule check
 * - Compact indexed UI map pruning (`[id] role/"label"/traits`)
 * - On-device Privacy Shield redacting passwords, OTP/PIN, and banking/UPI sensitive views
 * - Post-action verification comparing window/node signatures
 * - One-tap redacted diagnostics snapshot formatting
 */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35])
class AccessibilityHealthAndHardeningTest {

    private lateinit var context: Context

    @Before
    fun setUp() {
        context = ApplicationProvider.getApplicationContext()
        AccessibilityServiceHealth.markBound(false)
        AccessibilityServiceHealth.clearDiagnostic(context)
    }

    @Test
    fun evaluateThreeState_distinguishesDisabledMalfunctioningAndActive() {
        assertEquals(
            AccessibilityHealthState.DISABLED,
            AccessibilityServiceHealth.evaluateThreeState(
                isBound = false,
                enabledInSecureSettings = false,
                activeInAccessibilityManager = false
            )
        )
        assertEquals(
            AccessibilityHealthState.MALFUNCTIONING_OR_UNBOUND,
            AccessibilityServiceHealth.evaluateThreeState(
                isBound = false,
                enabledInSecureSettings = true,
                activeInAccessibilityManager = false
            )
        )
        assertEquals(
            AccessibilityHealthState.MALFUNCTIONING_OR_UNBOUND,
            AccessibilityServiceHealth.evaluateThreeState(
                isBound = false,
                enabledInSecureSettings = false,
                activeInAccessibilityManager = true
            )
        )
        assertEquals(
            AccessibilityHealthState.ACTIVE,
            AccessibilityServiceHealth.evaluateThreeState(
                isBound = true,
                enabledInSecureSettings = false,
                activeInAccessibilityManager = false
            )
        )
        assertEquals(
            AccessibilityHealthState.ACTIVE,
            AccessibilityServiceHealth.evaluateThreeState(
                isBound = true,
                enabledInSecureSettings = true,
                activeInAccessibilityManager = true
            )
        )
    }

    @Test
    fun crashDiagnosticStore_persistsSanitizedDiagnosticsAndRedactsSecrets() {
        val leaked = IllegalStateException(
            "Binder failed with AIzaSyAbCdEfGhIjKlMnOpQrStUvWxYz123456 Bearer secret_tok_99 " +
                "user@example.com phone 9876543210 key=mySecretValue"
        )
        AccessibilityServiceHealth.recordCrashDiagnostic(context, "onAccessibilityEvent", leaked)

        val stored = AccessibilityServiceHealth.getLastDiagnostic(context)
        assertNotNull(stored)
        assertEquals("java.lang.IllegalStateException", stored!!.errorClass)
        assertEquals("onAccessibilityEvent", stored.methodName)
        assertFalse("Raw Gemini API key must be redacted", stored.errorMessage.contains("AIzaSy"))
        assertFalse("Bearer token must be redacted", stored.errorMessage.contains("secret_tok_99"))
        assertFalse("Email must be redacted", stored.errorMessage.contains("user@example.com"))
        assertFalse("10-digit number must be redacted", stored.errorMessage.contains("9876543210"))
        assertFalse("key= secret must be redacted", stored.errorMessage.contains("mySecretValue"))
        assertTrue(stored.errorMessage.contains("[REDACTED"))

        AccessibilityServiceHealth.clearDiagnostic(context)
        assertNull(AccessibilityServiceHealth.getLastDiagnostic(context))
    }

    @Test
    fun oneTapDiagnosticsSnapshot_includesRequiredFieldsAndRedactsPii() {
        val snapshot = HealthDiagnosticsSnapshot(
            apiLevel = 35,
            androidRelease = "15",
            oemUi = "Hello UI",
            accessibilityState = AccessibilityHealthState.MALFUNCTIONING_OR_UNBOUND,
            accessibilityLastError = "SecurityException key=AIzaSySecretKey12345678901234567890 for ops@corp.io",
            lastWebSearchResultCode = "SUCCESS_CACHE"
        )
        val report = snapshot.toRedactedReport()
        assertTrue(report.contains("API Level: 35 (Android 15)"))
        assertTrue(report.contains("OEM UI: Hello UI"))
        assertTrue(report.contains("Accessibility: MALFUNCTIONING_OR_UNBOUND"))
        assertTrue(report.contains("Last Web Search: SUCCESS_CACHE"))
        assertFalse("Report must never leak API keys", report.contains("AIzaSySecretKey"))
        assertFalse("Report must never leak email PII", report.contains("ops@corp.io"))
    }

    @Test
    fun dynamicOemDetection_mapsMajorManufacturersWithoutHardcodingSingleVendor() {
        assertEquals("Hello UI", NativeDeviceController.detectOemSkin("motorola", "motorola"))
        assertEquals("OneUI", NativeDeviceController.detectOemSkin("samsung", "samsung"))
        assertEquals("MIUI / HyperOS", NativeDeviceController.detectOemSkin("Xiaomi", "Redmi"))
        assertEquals("OxygenOS", NativeDeviceController.detectOemSkin("OnePlus", "OnePlus"))
        assertEquals("ColorOS", NativeDeviceController.detectOemSkin("OPPO", "realme"))
        assertEquals("FuntouchOS", NativeDeviceController.detectOemSkin("vivo", "iQOO"))
        assertEquals("Stock Android", NativeDeviceController.detectOemSkin("Google", "google"))
    }

    @Test
    fun accessibilityConfig_usesSingleUnifiedXmlAndExplicitProGuardKeepRule() {
        val cwd = File(System.getProperty("user.dir") ?: ".")
        val resDir = listOf(
            File(cwd, "src/main/res"),
            File(cwd, "app/src/main/res"),
            File(cwd, "android/app/src/main/res")
        ).firstOrNull { it.exists() }
        assertNotNull("Could not locate Android res directory", resDir)

        val unifiedXml = File(resDir!!, "xml/jarvis_accessibility_config.xml")
        assertTrue("Unified jarvis_accessibility_config.xml must exist", unifiedXml.exists())
        val xmlV30 = File(resDir, "xml-v30")
        assertFalse("Do not split accessibility XML into xml-v30", xmlV30.exists())

        val xmlText = unifiedXml.readText()
        assertTrue(xmlText.contains("android:canTakeScreenshot=\"true\""))
        assertTrue(xmlText.contains("android:canPerformGestures=\"true\""))
        assertTrue(xmlText.contains("android:canRetrieveWindowContent=\"true\""))

        val proguardFile = listOf(
            File(cwd, "proguard-rules.pro"),
            File(cwd, "app/proguard-rules.pro"),
            File(cwd, "android/app/proguard-rules.pro")
        ).firstOrNull { it.exists() }
        assertNotNull("proguard-rules.pro must exist", proguardFile)
        val proguardText = proguardFile!!.readText()
        assertTrue(proguardText.contains("JarvisAccessibilityService"))
        assertTrue(proguardText.contains("public <init>();"))
    }

    @Test
    fun privacyShieldAndIndexedMap_prunesDecorativeNodesAndRedactsSensitiveFields() {
        val rawNodes = listOf(
            // Non-visible node -> must be pruned
            RawUiNode(
                index = 0, text = "Hidden Banner", desc = "", resourceId = "app:id/hidden",
                role = "android.widget.TextView", clickable = false, editable = false,
                scrollable = false, checked = false, focused = false,
                left = 0, top = 0, right = 400, bottom = 100, visibleToUser = false
            ),
            // Decorative empty ViewGroup -> must be pruned
            RawUiNode(
                index = 1, text = "", desc = "", resourceId = "",
                role = "android.widget.FrameLayout", clickable = true, editable = false,
                scrollable = false, checked = false, focused = false,
                left = 0, top = 0, right = 1080, bottom = 2400, visibleToUser = true
            ),
            // Password field -> MUST be redacted
            RawUiNode(
                index = 2, text = "MySuperSecret123!", desc = "Account password",
                resourceId = "com.example:id/et_password", role = "android.widget.EditText",
                clickable = true, editable = true, scrollable = false, checked = false, focused = true,
                left = 40, top = 300, right = 1040, bottom = 420, isPassword = true
            ),
            // OTP field -> MUST be redacted
            RawUiNode(
                index = 3, text = "Your OTP is 482910", desc = "Verification OTP",
                resourceId = "com.example:id/otp_input", role = "android.widget.EditText",
                clickable = true, editable = true, scrollable = false, checked = false, focused = false,
                left = 40, top = 460, right = 1040, bottom = 580, isPassword = false
            ),
            // Normal interactive button -> MUST stay visible in indexed map
            RawUiNode(
                index = 4, text = "Continue", desc = "", resourceId = "com.example:id/btn_continue",
                role = "android.widget.Button", clickable = true, editable = false,
                scrollable = false, checked = false, focused = false,
                left = 200, top = 700, right = 880, bottom = 820
            )
        )

        val pruned = AccessibilityTreePruner.prune(
            packageName = "com.example.login",
            screenWidth = 1080,
            screenHeight = 2400,
            rawNodes = rawNodes
        )
        assertEquals(3, pruned.nodes.size)
        val map = pruned.toIndexedElementMap()
        val json = pruned.toCompactJson().toString()

        assertFalse("Hidden node must be pruned", map.contains("Hidden Banner"))
        assertFalse("Password plaintext must NEVER appear", json.contains("MySuperSecret123!"))
        assertFalse("OTP digits must NEVER appear", json.contains("482910"))
        assertTrue("Redacted token must appear in indexed map", map.contains("[REDACTED]"))
        assertTrue("Clickable button must be in indexed map", map.contains("[4] Button/\"Continue\"/clickable"))

        // Banking / UPI app privacy shield: editable field and account balance digits redacted
        val upiNodes = listOf(
            RawUiNode(
                index = 10, text = "9876543210123456", desc = "Account number",
                resourceId = "com.phonepe.app:id/tv_account", role = "android.widget.TextView",
                clickable = false, editable = false, scrollable = false, checked = false, focused = false,
                left = 20, top = 120, right = 900, bottom = 220
            ),
            RawUiNode(
                index = 11, text = "1234", desc = "Enter amount",
                resourceId = "com.phonepe.app:id/et_amount", role = "android.widget.EditText",
                clickable = true, editable = true, scrollable = false, checked = false, focused = true,
                left = 20, top = 260, right = 900, bottom = 360
            )
        )
        val upiPruned = AccessibilityTreePruner.prune(
            packageName = "com.phonepe.app",
            screenWidth = 1080,
            screenHeight = 2400,
            rawNodes = upiNodes
        )
        val upiJson = upiPruned.toCompactJson().toString()
        assertTrue(AccessibilityTreePruner.isBankingOrUpiPackage("com.phonepe.app"))
        assertFalse("Bank account digits must be redacted", upiJson.contains("9876543210123456"))
        assertFalse("UPI editable amount must be redacted", upiJson.contains("1234"))
        assertTrue(upiPruned.nodes.all { it.redacted && it.text == AccessibilityTreePruner.REDACTED_TOKEN })
    }

    @Test
    fun verifyActionOutcome_detectsRealUiChangeVsUnchangedScreen() {
        val before = AccessibilityTreePruner.prune(
            packageName = "com.example.shop",
            screenWidth = 1080,
            screenHeight = 2400,
            rawNodes = listOf(
                RawUiNode(
                    index = 1, text = "Add to Cart", desc = "", resourceId = "app:id/add",
                    role = "android.widget.Button", clickable = true, editable = false,
                    scrollable = false, checked = false, focused = false,
                    left = 100, top = 500, right = 900, bottom = 620
                )
            )
        )
        val afterChanged = AccessibilityTreePruner.prune(
            packageName = "com.example.shop",
            screenWidth = 1080,
            screenHeight = 2400,
            rawNodes = listOf(
                RawUiNode(
                    index = 1, text = "Go to Cart (1)", desc = "", resourceId = "app:id/cart",
                    role = "android.widget.Button", clickable = true, editable = false,
                    scrollable = false, checked = false, focused = false,
                    left = 100, top = 500, right = 900, bottom = 620
                )
            )
        )

        val verified = AccessibilityTreePruner.verifyActionOutcome(
            actionLabel = "click_ui_element",
            actionSucceeded = true,
            actionMessage = "Clicked Add to Cart.",
            beforeTree = before,
            afterTreeProvider = { afterChanged },
            delayMs = 0L
        )
        assertTrue(verified.actionSucceeded)
        assertTrue(verified.verifiedUiChanged)
        assertTrue(verified.message.contains("Verified: screen updated"))

        val unchanged = AccessibilityTreePruner.verifyActionOutcome(
            actionLabel = "click_ui_element",
            actionSucceeded = true,
            actionMessage = "Clicked Add to Cart.",
            beforeTree = before,
            afterTreeProvider = { before },
            delayMs = 0L
        )
        assertTrue(unchanged.actionSucceeded)
        assertFalse(unchanged.verifiedUiChanged)
        assertTrue(unchanged.message.contains("Unverified: UI signature unchanged"))

        val failed = AccessibilityTreePruner.verifyActionOutcome(
            actionLabel = "click_ui_element",
            actionSucceeded = false,
            actionMessage = "Element not found.",
            beforeTree = before,
            afterTreeProvider = { afterChanged },
            delayMs = 0L
        )
        assertFalse(failed.actionSucceeded)
        assertFalse(failed.verifiedUiChanged)
        assertEquals("Element not found.", failed.message)
    }
}
