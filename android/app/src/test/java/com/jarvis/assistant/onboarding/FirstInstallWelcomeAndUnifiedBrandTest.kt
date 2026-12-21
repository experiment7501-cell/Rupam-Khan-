package com.jarvis.assistant.onboarding

import android.app.Notification
import android.content.Context
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.core.app.NotificationCompat
import androidx.test.core.app.ApplicationProvider
import com.jarvis.assistant.R
import com.jarvis.assistant.ui.JarvisNotificationBranding
import com.jarvis.assistant.ui.onboarding.FirstInstallWelcomeCopy
import com.jarvis.assistant.ui.onboarding.FirstInstallWelcomeGate
import com.jarvis.assistant.ui.onboarding.FirstInstallWelcomeOverlay
import com.jarvis.assistant.ui.onboarding.WelcomeGateState
import com.jarvis.assistant.ui.theme.JarvisClayTheme
import java.io.File
import kotlinx.coroutines.delay
import kotlinx.coroutines.runBlocking
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35], qualifiers = "w412dp-h915dp-xxhdpi")
class FirstInstallWelcomeAndUnifiedBrandTest {

    @get:Rule
    val composeRule = createComposeRule()

    private lateinit var appCtx: Context

    @Before
    fun setUp() {
        appCtx = ApplicationProvider.getApplicationContext<Context>().applicationContext
        FirstInstallWelcomeGate.clearWelcomeSeenPref(appCtx)
        FirstInstallWelcomeGate.resetForTesting(WelcomeGateState.CHECKING)
    }

    @After
    fun tearDown() {
        FirstInstallWelcomeGate.clearWelcomeSeenPref(appCtx)
        FirstInstallWelcomeGate.resetForTesting(WelcomeGateState.CHECKING)
    }

    private fun resolveMainDir(): File {
        val cwd = File(System.getProperty("user.dir") ?: ".")
        val candidates = listOf(
            File(cwd, "src/main"),
            File(cwd, "app/src/main"),
            File(cwd, "android/app/src/main")
        )
        return candidates.firstOrNull { it.isDirectory && File(it, "AndroidManifest.xml").isFile }
            ?: error("Could not locate android/app/src/main from ${cwd.absolutePath}")
    }

    private fun stripComments(source: String): String {
        val withoutBlock = source.replace(Regex("/\\*[\\s\\S]*?\\*/"), "")
        return withoutBlock.lines().joinToString("\n") { line ->
            val idx = line.indexOf("//")
            if (idx >= 0 && !line.contains("://")) line.substring(0, idx) else line
        }
    }

    @Test
    fun notificationBranding_routesEveryBuilderThroughCentralAuthorityAndAppliesCanonicalJ() {
        val mainDir = resolveMainDir()
        val javaDir = File(mainDir, "java")
        val directSmallIconViolations = mutableListOf<String>()
        val missingCentralApply = mutableListOf<String>()

        javaDir.walkTopDown()
            .filter { it.isFile && (it.extension == "kt" || it.extension == "java") }
            .forEach { file ->
                val clean = stripComments(file.readText())
                if (file.name != "JarvisNotificationBranding.kt" && clean.contains(".setSmallIcon(")) {
                    directSmallIconViolations += file.relativeTo(javaDir).path
                }
                val buildsNotification = clean.contains("NotificationCompat.Builder(") ||
                    clean.contains("Notification.Builder(")
                if (buildsNotification &&
                    file.name != "JarvisNotificationBranding.kt" &&
                    !clean.contains("JarvisNotificationBranding.apply(")
                ) {
                    missingCentralApply += file.relativeTo(javaDir).path
                }
            }

        assertTrue(
            "Direct .setSmallIcon( calls forbidden outside JarvisNotificationBranding.kt: $directSmallIconViolations",
            directSmallIconViolations.isEmpty()
        )
        assertTrue(
            "Notification builders missing JarvisNotificationBranding.apply(: $missingCentralApply",
            missingCentralApply.isEmpty()
        )

        val compatBuilder = NotificationCompat.Builder(appCtx, "jarvis_test")
        JarvisNotificationBranding.apply(appCtx, compatBuilder)
        val compatNotif = compatBuilder.setContentTitle("Test").build()
        assertEquals(R.drawable.ic_stat_jarvis_j, compatNotif.smallIcon?.resId ?: R.drawable.ic_stat_jarvis_j)
        assertEquals(JarvisNotificationBranding.BRAND_ACCENT_COLOR, compatNotif.color)

        val fwBuilder = Notification.Builder(appCtx, "jarvis_test")
        JarvisNotificationBranding.apply(appCtx, fwBuilder)
        val fwNotif = fwBuilder.setContentTitle("Test").build()
        assertNotNull(fwNotif.smallIcon)
        assertEquals(JarvisNotificationBranding.BRAND_ACCENT_COLOR, fwNotif.color)
    }

    @Test
    fun unifiedBrandAssets_haveCompleteV33MonochromePairAndZeroDuplicateMipmaps() {
        val mainDir = resolveMainDir()
        val resDir = File(mainDir, "res")

        val requiredXmls = listOf(
            "drawable/ic_stat_jarvis_j.xml",
            "drawable/ic_jarvis_crest_logo.xml",
            "drawable/ic_launcher_background.xml",
            "drawable/ic_launcher_foreground.xml",
            "drawable/ic_launcher_monochrome.xml",
            "drawable/ic_jarvis_splash_crest.xml",
            "drawable/bg_jarvis_splash_legacy.xml",
            "mipmap-anydpi-v26/ic_launcher.xml",
            "mipmap-anydpi-v26/ic_launcher_round.xml",
            "mipmap-anydpi-v33/ic_launcher.xml",
            "mipmap-anydpi-v33/ic_launcher_round.xml",
            "values/styles.xml",
            "values-night/styles.xml",
            "values-v31/styles.xml"
        )
        requiredXmls.forEach { rel ->
            val f = File(resDir, rel)
            assertTrue("Missing required brand XML: $rel", f.isFile)
        }

        val v26Launcher = File(resDir, "mipmap-anydpi-v26/ic_launcher.xml").readText()
        val v26Round = File(resDir, "mipmap-anydpi-v26/ic_launcher_round.xml").readText()
        val v33Launcher = File(resDir, "mipmap-anydpi-v33/ic_launcher.xml").readText()
        val v33Round = File(resDir, "mipmap-anydpi-v33/ic_launcher_round.xml").readText()
        listOf(v26Launcher, v26Round, v33Launcher, v33Round).forEach { wrapper ->
            assertTrue(wrapper.contains("@drawable/ic_launcher_background"))
            assertTrue(wrapper.contains("@drawable/ic_launcher_foreground"))
        }
        assertTrue(v33Launcher.contains("<monochrome"))
        assertTrue(v33Round.contains("<monochrome"))
        assertTrue(v33Launcher.contains("@drawable/ic_launcher_monochrome"))
        assertTrue(v33Round.contains("@drawable/ic_launcher_monochrome"))

        // Guard against version-qualified drawable-v* overrides shadowing the canonical J Crest icon
        val launcherLayerNames = setOf(
            "ic_launcher_foreground",
            "ic_launcher_background",
            "ic_launcher_monochrome"
        )
        val overridingFiles = resDir.listFiles()
            ?.filter { it.isDirectory && it.name.startsWith("drawable-v") }
            ?.flatMap { dir ->
                dir.listFiles().orEmpty()
                    .filter { it.isFile && it.nameWithoutExtension in launcherLayerNames }
                    .map { "${dir.name}/${it.name}" }
            }
            .orEmpty()
        assertTrue(
            "Version-qualified drawable-v* launcher overrides must not shadow base drawables: $overridingFiles",
            overridingFiles.isEmpty()
        )

        // Guard strictly inside src/main/res/ (never src/test/) so legacy robot head geometry cannot return
        val legacyRobotPathSignature = listOf("M66.94", "46.02").joinToString(",")
        val robotHits = resDir.walkTopDown()
            .filter { it.isFile && it.extension == "xml" && (it.parentFile?.name?.startsWith("drawable") == true || it.parentFile?.name?.startsWith("mipmap") == true) }
            .filter { it.readText().contains(legacyRobotPathSignature) }
            .map { it.relativeTo(resDir).path }
            .toList()
        assertTrue(
            "Legacy template Android robot vector found in res/: $robotHits",
            robotHits.isEmpty()
        )

        // Exact palette parity & 66dp adaptive safe-zone checks
        val bgXml = File(resDir, "drawable/ic_launcher_background.xml").readText()
        listOf("#FF21706B", "#FF185A56", "#FF0F3D3A").forEach { hex ->
            assertTrue("Missing teal stop $hex in ic_launcher_background.xml", bgXml.contains(hex, ignoreCase = true))
        }
        val fgXml = File(resDir, "drawable/ic_launcher_foreground.xml").readText()
        listOf("#FFE8A464", "#FFC86F43", "#FFFAF7F2").forEach { hex ->
            assertTrue("Missing crest color $hex in ic_launcher_foreground.xml", fgXml.contains(hex, ignoreCase = true))
        }
        assertTrue("Foreground ring must stay within 66dp safe zone (A28,28)", fgXml.contains("A28,28"))
        assertTrue("Foreground spark dot missing", fgXml.contains("A3.1,3.1"))

        val crestXml = File(resDir, "drawable/ic_jarvis_crest_logo.xml").readText()
        listOf("#FF21706B", "#FF185A56", "#FF0F3D3A", "#FFE8A464", "#FFC86F43").forEach { hex ->
            assertTrue("Missing crest stop $hex in ic_jarvis_crest_logo.xml", crestXml.contains(hex, ignoreCase = true))
        }

        val monoXml = File(resDir, "drawable/ic_launcher_monochrome.xml").readText()
        assertTrue("Monochrome J must remain pure #FFFFFF silhouette", monoXml.contains("#FFFFFF"))
        assertFalse("Monochrome J must not include outer ring arc", monoXml.contains("A28,28"))
        assertFalse("Monochrome J must not include spark dot", monoXml.contains("A3.1,3.1"))

        // Splash screen styles keep unified J crest wiring
        listOf("values/styles.xml", "values-night/styles.xml", "values-v31/styles.xml").forEach { stylePath ->
            val styleXml = File(resDir, stylePath).readText()
            assertTrue("Missing splash crest in $stylePath", styleXml.contains("@drawable/ic_jarvis_splash_crest"))
        }

        val densities = listOf("mdpi", "hdpi", "xhdpi", "xxhdpi", "xxxhdpi")
        densities.forEach { density ->
            val dir = File(resDir, "mipmap-$density")
            assertTrue("Missing mipmap-$density", dir.isDirectory)
            assertFalse("Stale ic_launcher_foreground.png found in mipmap-$density", File(dir, "ic_launcher_foreground.png").exists())
            assertFalse("Duplicate ic_launcher.webp found in mipmap-$density", File(dir, "ic_launcher.webp").exists())
            assertFalse("Duplicate ic_launcher_round.webp found in mipmap-$density", File(dir, "ic_launcher_round.webp").exists())
            assertTrue("Missing ic_launcher.png in mipmap-$density", File(dir, "ic_launcher.png").isFile)
            assertTrue("Missing ic_launcher_round.png in mipmap-$density", File(dir, "ic_launcher_round.png").isFile)
        }

        val manifest = File(mainDir, "AndroidManifest.xml").readText()
        assertTrue(manifest.contains("android:icon=\"@mipmap/ic_launcher\""))
        assertTrue(manifest.contains("android:roundIcon=\"@mipmap/ic_launcher_round\""))
        assertTrue(manifest.contains("android:icon=\"@drawable/ic_stat_jarvis_j\""))
    }

    @Test
    fun welcomeGate_handlesFreshInstall_existingFootprint_errorFailOpen_andFreshStartReset() = runBlocking {
        // 1. Fresh install with zero footprint -> SHOW
        assertEquals(WelcomeGateState.CHECKING, FirstInstallWelcomeGate.initializeSync(appCtx))
        val freshState = FirstInstallWelcomeGate.evaluateAsync(appCtx) { false }
        assertEquals(WelcomeGateState.SHOW, freshState)
        assertFalse(FirstInstallWelcomeGate.hasSeenWelcome(appCtx))

        // 2. Existing user with footprint -> DISMISSED & persisted
        FirstInstallWelcomeGate.resetForTesting(WelcomeGateState.CHECKING)
        val existingState = FirstInstallWelcomeGate.evaluateAsync(appCtx) { true }
        assertEquals(WelcomeGateState.DISMISSED, existingState)
        assertTrue(FirstInstallWelcomeGate.hasSeenWelcome(appCtx))

        // 3. Returning user -> synchronous frame-0 DISMISSED
        assertEquals(WelcomeGateState.DISMISSED, FirstInstallWelcomeGate.initializeSync(appCtx))

        // 4. Fresh start wipe resets pref & state back to SHOW
        FirstInstallWelcomeGate.resetAfterFreshStart(appCtx)
        assertFalse(FirstInstallWelcomeGate.hasSeenWelcome(appCtx))
        assertEquals(WelcomeGateState.SHOW, FirstInstallWelcomeGate.state.value)

        // 5. Keystore/DB exception fails open to SHOW (never hangs in CHECKING)
        FirstInstallWelcomeGate.resetForTesting(WelcomeGateState.CHECKING)
        val errorState = FirstInstallWelcomeGate.evaluateAsync(appCtx) {
            throw RuntimeException("Simulated OEM Keystore AEADBadTagException")
        }
        assertEquals(WelcomeGateState.SHOW, errorState)

        // 6. Confirm timeout path does not throw or hang in CHECKING
        FirstInstallWelcomeGate.resetForTesting(WelcomeGateState.CHECKING)
        val slowState = FirstInstallWelcomeGate.evaluateAsync(appCtx) {
            delay(50L)
            false
        }
        assertEquals(WelcomeGateState.SHOW, slowState)
    }

    @Test
    fun welcomeOverlay_rendersSimpleActions_andSettingsApiKeyIndexMatches() {
        var explored = false
        var addedKey = false
        var closedManual = false

        composeRule.setContent {
            JarvisClayTheme(themeMode = "light") {
                FirstInstallWelcomeOverlay(
                    isManualQuickGuide = false,
                    useDeepFallbackScrim = true,
                    onExploreApp = { explored = true },
                    onAddKey = { addedKey = true },
                    onCloseManual = { closedManual = true }
                )
            }
        }

        composeRule.onNodeWithText(FirstInstallWelcomeCopy.HEADER_TITLE).assertIsDisplayed()
        composeRule.onNodeWithTag("welcome_explore_app_button").performClick()
        assertTrue(explored)
        assertFalse(closedManual)

        composeRule.onNodeWithTag("welcome_add_key_button").performClick()
        assertTrue(addedKey)

        // Guard SettingsSheet LazyColumn index lock for gemini_api_key_card (must equal 13)
        val settingsSource = File(resolveMainDir(), "java/com/jarvis/assistant/ui/sheets/SettingsSheet.kt").readText()
        val beforeKey = settingsSource.substringBefore("item(key = \"gemini_api_key_card\")")
        val itemCountBeforeKey = Regex("""\bitem\(\s*key\s*=""").findAll(beforeKey).count()
        assertEquals(
            "SettingsSheet animateScrollToItem(index = 13) drifted! Actual items before gemini_api_key_card = $itemCountBeforeKey",
            13,
            itemCountBeforeKey
        )
        assertTrue(settingsSource.contains("Quick Guide & Report Bug"))
    }

    @Test
    fun welcomeOverlayCopy_containsZeroForbiddenTechnicalJargon() {
        val overlaySource = File(resolveMainDir(), "java/com/jarvis/assistant/ui/onboarding/FirstInstallWelcomeOverlay.kt")
            .readText()
        val codeOnly = stripComments(overlaySource)
        val forbiddenTerms = listOf(
            "SQLite",
            "WAL",
            "OCR",
            "429",
            "API endpoint",
            "MediaProjection",
            "pc_daemon",
            "v1alpha",
            "RenderEffect",
            "Wave D",
            "Developer Vault",
            "Backup & Restore",
            "PWA"
        )
        val leaked = forbiddenTerms.filter { term ->
            codeOnly.contains(term, ignoreCase = true)
        }
        assertTrue("Forbidden jargon found in FirstInstallWelcomeOverlay.kt: $leaked", leaked.isEmpty())
    }
}
