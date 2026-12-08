package com.jarvis.assistant.qa

import androidx.compose.ui.test.junit4.createAndroidComposeRule
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.performClick
import androidx.lifecycle.ViewModelProvider
import androidx.test.ext.junit.runners.AndroidJUnit4
import com.jarvis.assistant.MainActivity
import com.jarvis.assistant.ui.ActiveModalSheet
import com.jarvis.assistant.ui.JarvisMainViewModel
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import java.io.BufferedReader
import java.io.InputStreamReader
import java.util.concurrent.CopyOnWriteArrayList

/**
 * Layer 2 Zero-Crash Logcat & Uncaught Exception Guard:
 * Walks all tabs and modal sheets under an active UncaughtExceptionHandler monitor
 * and scans logcat to guarantee zero FATAL EXCEPTION / ANR / uncaught coroutine crashes.
 */
@RunWith(AndroidJUnit4::class)
class ZeroCrashLogcatCheck {

    @get:Rule
    val composeRule = createAndroidComposeRule<MainActivity>()

    @Test
    fun traverseAllScreensAndSheets_producesZeroFatalExceptionsOrAnrs() {
        val uncaughtErrors = CopyOnWriteArrayList<Throwable>()
        val previousHandler = Thread.getDefaultUncaughtExceptionHandler()
        Thread.setDefaultUncaughtExceptionHandler { thread, throwable ->
            uncaughtErrors.add(throwable)
            previousHandler?.uncaughtException(thread, throwable)
        }

        try {
            composeRule.waitForIdle()
            val vm = ViewModelProvider(composeRule.activity)[JarvisMainViewModel::class.java]

            // Traverse dock tabs
            listOf("dock_tab_chat", "dock_tab_call", "dock_tab_camera", "dock_tab_home").forEach { tag ->
                composeRule.onNodeWithTag(tag).performClick()
                composeRule.waitForIdle()
            }

            // Open and dismiss every modal sheet
            listOf(
                ActiveModalSheet.SETTINGS,
                ActiveModalSheet.CONTACTS,
                ActiveModalSheet.MEMORY_AND_GUIDES,
                ActiveModalSheet.REMINDERS,
                ActiveModalSheet.AUTONOMOUS_COMM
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
                        (l.contains("AndroidRuntime") && l.contains("com.jarvis.assistant")) ||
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
}
