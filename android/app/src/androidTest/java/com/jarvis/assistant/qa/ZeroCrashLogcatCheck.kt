package com.jarvis.assistant.qa

import android.Manifest
import android.os.Build
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.junit4.createAndroidComposeRule
import androidx.compose.ui.test.onAllNodesWithTag
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.performClick
import androidx.lifecycle.ViewModelProvider
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.rule.GrantPermissionRule
import com.jarvis.assistant.MainActivity
import com.jarvis.assistant.ui.ActiveModalSheet
import com.jarvis.assistant.ui.JarvisMainViewModel
import com.jarvis.assistant.ui.onboarding.FirstInstallWelcomeGate
import com.jarvis.assistant.ui.onboarding.WelcomeGateState
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.RuleChain
import org.junit.runner.RunWith
import java.io.BufferedReader
import java.io.InputStreamReader
import java.util.concurrent.CopyOnWriteArrayList

/**
 * Layer 2 Zero-Crash Logcat & Uncaught Exception Guard:
 * Walks all tabs (including fullscreen Camera Vision exit) and modal sheets under an active
 * UncaughtExceptionHandler monitor and scans logcat to guarantee zero FATAL EXCEPTION / ANR crashes.
 */
@RunWith(AndroidJUnit4::class)
class ZeroCrashLogcatCheck {

    private val permissionRule: GrantPermissionRule = GrantPermissionRule.grant(*runtimePermissionsForApi())
    private val composeRule = createAndroidComposeRule<MainActivity>()

    @get:Rule
    val rules: RuleChain = RuleChain.outerRule(permissionRule).around(composeRule)

    private fun waitForTag(tag: String, timeoutMs: Long = 25_000L) {
        composeRule.waitUntil(timeoutMillis = timeoutMs) {
            composeRule.onAllNodesWithTag(tag).fetchSemanticsNodes().isNotEmpty()
        }
    }

    private fun ensureWelcomeDismissedIfShown(timeoutMs: Long = 25_000L) {
        composeRule.waitUntil(timeoutMillis = timeoutMs) {
            FirstInstallWelcomeGate.state.value != WelcomeGateState.CHECKING
        }
        if (FirstInstallWelcomeGate.state.value == WelcomeGateState.SHOW ||
            composeRule.onAllNodesWithTag("first_install_welcome_overlay").fetchSemanticsNodes().isNotEmpty()
        ) {
            waitForTag("welcome_explore_app_button", timeoutMs)
            composeRule.onNodeWithTag("welcome_explore_app_button").assertIsDisplayed().performClick()
            composeRule.waitUntil(timeoutMillis = timeoutMs) {
                FirstInstallWelcomeGate.state.value == WelcomeGateState.DISMISSED &&
                    composeRule.onAllNodesWithTag("first_install_welcome_overlay").fetchSemanticsNodes().isEmpty()
            }
            composeRule.waitForIdle()
        }
    }

    @Test
    fun traverseAllScreensAndSheets_producesZeroFatalExceptionsOrAnrs() {
        val uncaughtErrors = CopyOnWriteArrayList<Throwable>()
        val previousHandler = Thread.getDefaultUncaughtExceptionHandler()
        Thread.setDefaultUncaughtExceptionHandler { thread, throwable ->
            uncaughtErrors.add(throwable)
            previousHandler?.uncaughtException(thread, throwable)
        }

        try {
            ensureWelcomeDismissedIfShown()
            waitForTag("dock_tab_home")
            composeRule.waitForIdle()
            val vm = ViewModelProvider(composeRule.activity)[JarvisMainViewModel::class.java]

            // Traverse dock tabs (CameraVisionScreen is fullscreen and exits via camera_close_button)
            listOf("dock_tab_chat", "dock_tab_call", "dock_tab_camera").forEach { tag ->
                waitForTag(tag)
                composeRule.onNodeWithTag(tag).assertIsDisplayed().performClick()
                composeRule.waitForIdle()
            }

            waitForTag("camera_close_button")
            composeRule.onNodeWithTag("camera_close_button").assertIsDisplayed().performClick()
            waitForTag("dock_tab_home")
            composeRule.onNodeWithTag("dock_tab_home").assertIsDisplayed().performClick()
            composeRule.waitForIdle()

            // Open and dismiss every modal sheet
            listOf(
                ActiveModalSheet.SETTINGS,
                ActiveModalSheet.CONTACTS,
                ActiveModalSheet.MEMORY_AND_GUIDES,
                ActiveModalSheet.REMINDERS,
                ActiveModalSheet.AUTONOMOUS_COMM,
                ActiveModalSheet.HISTORY
            ).forEach { sheet ->
                composeRule.runOnUiThread { vm.openSheet(sheet) }
                composeRule.waitForIdle()
                Thread.sleep(250)
                composeRule.runOnUiThread { vm.dismissSheet() }
                composeRule.waitForIdle()
            }

            assertTrue(
                "Uncaught exceptions detected: ${uncaughtErrors.joinToString { it.stackTraceToString() }}",
                uncaughtErrors.isEmpty()
            )

            // Scan app-scoped logcat for fatal crashes or ANRs
            val fatalLines = readFatalLogcatLines()
            assertTrue(
                "Fatal crash or ANR lines found in logcat:\n${fatalLines.joinToString("\n")}",
                fatalLines.isEmpty()
            )
        } finally {
            Thread.setDefaultUncaughtExceptionHandler(previousHandler)
        }
    }

    private fun readFatalLogcatLines(): List<String> {
        val matches = mutableListOf<String>()
        runCatching {
            val proc = Runtime.getRuntime().exec(arrayOf("logcat", "-d", "-t", "500"))
            BufferedReader(InputStreamReader(proc.inputStream)).use { reader ->
                var line: String?
                while (reader.readLine().also { line = it } != null) {
                    val l = line.orEmpty()
                    if (l.contains("FATAL EXCEPTION") ||
                        (l.contains("AndroidRuntime") && (l.contains("com.rupamkhan.jovin") || l.contains("com.jarvis.assistant"))) ||
                        l.contains("ANR in com.rupamkhan.jovin") ||
                        l.contains("ANR in com.jarvis.assistant")
                    ) {
                        matches.add(l)
                    }
                }
            }
            proc.destroy()
        }
        return matches
    }

    companion object {
        private fun runtimePermissionsForApi(): Array<String> = buildList {
            add(Manifest.permission.RECORD_AUDIO)
            add(Manifest.permission.CAMERA)
            add(Manifest.permission.READ_CONTACTS)
            add(Manifest.permission.CALL_PHONE)
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
                add(Manifest.permission.POST_NOTIFICATIONS)
            }
        }.toTypedArray()
    }
}

