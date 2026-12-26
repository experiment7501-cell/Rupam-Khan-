package com.jarvis.assistant.diagnostics

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import java.io.File
import java.nio.charset.StandardCharsets
import java.nio.file.Files
import java.util.concurrent.CountDownLatch
import java.util.concurrent.Executors
import java.util.concurrent.TimeUnit

class InAppFlightRecorderTest {

    @Before
    fun setUp() {
        JovinFlightRecorder.resetForTesting()
        ProcessExitHistoryCollector.resetSeenForTesting()
    }

    @Test
    fun `ring buffer strictly caps at 2500 events under 10000 concurrent writes`() {
        val threads = 8
        val perThread = 1_500 // 12,000 total > 10,000
        val pool = Executors.newFixedThreadPool(threads)
        val latch = CountDownLatch(threads)
        repeat(threads) { tid ->
            pool.execute {
                try {
                    repeat(perThread) { idx ->
                        JovinFlightRecorder.record(
                            domain = FlightDomain.AGENT_BRAIN,
                            severity = FlightSeverity.DEBUG,
                            event = "EVT_${tid}_$idx",
                            message = "Concurrent write test $tid/$idx"
                        )
                    }
                } finally {
                    latch.countDown()
                }
            }
        }
        assertTrue("Concurrent writes timed out", latch.await(15, TimeUnit.SECONDS))
        pool.shutdownNow()

        val count = JovinFlightRecorder.currentEventCount()
        assertEquals("Ring buffer must stay strictly capped at MAX_EVENTS", JovinFlightRecorder.MAX_EVENTS, count)
        assertEquals((threads * perThread).toLong(), JovinFlightRecorder.totalRecordedCount())
        assertEquals(JovinFlightRecorder.MAX_EVENTS, JovinFlightRecorder.snapshotEvents().size)
    }

    @Test
    fun `log redactor strips API keys, bearer tokens, query params, and OTP or PIN values`() {
        val fakeKey = "AIzaSyD1234567890abcdefghijklmnopQRSTUV"
        val raw = "GET https://example.com/v1?key=$fakeKey api_key=$fakeKey " +
            "Authorization: Bearer eyJhbGciOiJIUzI1NiJ9.payload.sig " +
            "token=superSecretToken123 Your OTP is 482910 and MPIN: 9876, password=myPass99"
        val cleaned = LogRedactor.redact(raw)

        assertFalse("Gemini API key leaked", cleaned.contains("AIzaSyD1234567890"))
        assertFalse("Bearer token leaked", cleaned.contains("eyJhbGciOiJIUzI1NiJ9"))
        assertFalse("Token param leaked", cleaned.contains("superSecretToken123"))
        assertFalse("OTP digits leaked", cleaned.contains("482910"))
        assertFalse("MPIN digits leaked", cleaned.contains("9876"))
        assertFalse("Password leaked", cleaned.contains("myPass99"))
        assertTrue(cleaned.contains("Bearer [REDACTED]"))
        assertTrue(cleaned.contains("[REDACTED_SECRET]"))

        val standaloneKey = LogRedactor.redact("rawKey=$fakeKey $fakeKey")
        assertTrue(standaloneKey.contains("[REDACTED_KEY]"))
        assertFalse(standaloneKey.contains(fakeKey))

        val reverseOtp = LogRedactor.redact("654321 is your OTP for login")
        assertFalse(reverseOtp.contains("654321"))
        assertTrue(reverseOtp.contains("[REDACTED_SECRET]"))

        val redactedMeta = LogRedactor.redactMeta(mapOf("api_key" to fakeKey, "otp" to "112233", "ok" to "true"))
        assertEquals("[REDACTED_KEY]", redactedMeta["api_key"])
        assertEquals("[REDACTED_SECRET]", redactedMeta["otp"])
        assertEquals("true", redactedMeta["ok"])
    }

    @Test
    fun `process exit classifier maps API 30 to 37 reasons and deduplicates by pid and timestamp`() {
        val anr = ProcessExitHistoryCollector.classifyExitReason(ProcessExitHistoryCollector.REASON_ANR, "")
        assertEquals("ANR", anr.reasonLabel)
        assertTrue(anr.isAbnormal)

        val nativeCrash = ProcessExitHistoryCollector.classifyExitReason(ProcessExitHistoryCollector.REASON_CRASH_NATIVE, "SIGSEGV")
        assertEquals("CRASH_NATIVE", nativeCrash.reasonLabel)
        assertTrue(nativeCrash.isAbnormal)

        val lmk = ProcessExitHistoryCollector.classifyExitReason(ProcessExitHistoryCollector.REASON_LOW_MEMORY, "lmkd")
        assertEquals("LOW_MEMORY", lmk.reasonLabel)
        assertTrue(lmk.isAbnormal)

        val freezer = ProcessExitHistoryCollector.classifyExitReason(14, "freezer")
        assertEquals("FREEZER", freezer.reasonLabel)
        assertTrue(freezer.isAbnormal)

        val memLimiter37 = ProcessExitHistoryCollector.classifyExitReason(17, "anon swap")
        assertEquals("MEMORY_LIMITER", memLimiter37.reasonLabel)
        assertTrue(memLimiter37.isAbnormal)

        val memLimiterOther = ProcessExitHistoryCollector.classifyExitReason(
            ProcessExitHistoryCollector.REASON_OTHER,
            "MemoryLimiter:AnonSwap exceeded budget"
        )
        assertEquals("MEMORY_LIMITER", memLimiterOther.reasonLabel)
        assertTrue(memLimiterOther.isAbnormal)

        val anomaly37 = ProcessExitHistoryCollector.classifyExitReason(18, "system anomaly")
        assertEquals("ANOMALY_KILL", anomaly37.reasonLabel)
        assertTrue(anomaly37.isAbnormal)

        val userStop = ProcessExitHistoryCollector.classifyExitReason(ProcessExitHistoryCollector.REASON_USER_REQUESTED, "swipe away")
        assertEquals("USER_REQUESTED", userStop.reasonLabel)
        assertFalse(userStop.isAbnormal)

        assertTrue(ProcessExitHistoryCollector.markExitSeen(1234, 99999L))
        assertFalse(ProcessExitHistoryCollector.markExitSeen(1234, 99999L))
        assertTrue(ProcessExitHistoryCollector.markExitSeen(1234, 100000L))
    }

    @Test
    fun `diagnostic analyzer returns GREEN when healthy and RED on each target bug`() {
        val healthy = JovinSelfDiagnosticAnalyzer.analyze(
            events = emptyList(),
            processExits = emptyList(),
            lastCrashText = null,
            systemFlags = SystemHealthFlags(a11yEnabled = true, batteryUnrestricted = true, defaultAssistEnabled = true)
        )
        assertEquals(SubsystemVerdict.GREEN, healthy.overallVerdict)
        assertEquals(0, healthy.anomalyCount)
        assertTrue(healthy.subsystems.all { it.verdict == SubsystemVerdict.GREEN })

        // (a) TTS_LEAK_DETECTED
        val ttsReport = JovinSelfDiagnosticAnalyzer.analyze(
            events = listOf(
                FlightEvent(1L, FlightDomain.AUDIO_TTS, FlightSeverity.ANOMALY, "TTS_LEAK_DETECTED", "leak", meta = mapOf("caller" to "ReminderCue"))
            )
        )
        val audioSub = ttsReport.subsystems.first { it.subsystem == DiagnosticSubsystem.AUDIO_TTS }
        assertEquals(SubsystemVerdict.RED, audioSub.verdict)
        assertTrue(audioSub.summary.contains("TTS_LEAK_DETECTED"))

        // (b) WS 1011 + slow toolCall > 2000ms
        val wsReport = JovinSelfDiagnosticAnalyzer.analyze(
            events = listOf(
                FlightEvent(1L, FlightDomain.LIVE_WS, FlightSeverity.ERROR, "WS_CLOSED", "code=1011", meta = mapOf("close_code" to "1011")),
                FlightEvent(2L, FlightDomain.LIVE_WS, FlightSeverity.WARN, "TOOL_RESPONSE", "slow", latencyMs = 3_400L)
            )
        )
        val liveSub = wsReport.subsystems.first { it.subsystem == DiagnosticSubsystem.LIVE_WS }
        assertEquals(SubsystemVerdict.RED, liveSub.verdict)
        assertTrue(liveSub.anomalies.any { it.contains("1011") })
        assertTrue(liveSub.anomalies.any { it.contains("3400ms") })

        // (c) SILENT_EXIT & STAGNANT_LOOP
        val agentReport = JovinSelfDiagnosticAnalyzer.analyze(
            events = listOf(
                FlightEvent(1L, FlightDomain.AGENT_BRAIN, FlightSeverity.WARN, "GOAL_ENDED", "silent", meta = mapOf("spoken_outcome" to "false")),
                FlightEvent(2L, FlightDomain.AGENT_BRAIN, FlightSeverity.WARN, "AGENT_SCREEN_DELTA", "noop", meta = mapOf("goal_id" to "g1", "screen_changed" to "false")),
                FlightEvent(3L, FlightDomain.AGENT_BRAIN, FlightSeverity.WARN, "AGENT_SCREEN_DELTA", "noop", meta = mapOf("goal_id" to "g1", "screen_changed" to "false")),
                FlightEvent(4L, FlightDomain.AGENT_BRAIN, FlightSeverity.WARN, "AGENT_SCREEN_DELTA", "noop", meta = mapOf("goal_id" to "g1", "screen_changed" to "false"))
            )
        )
        val agentSub = agentReport.subsystems.first { it.subsystem == DiagnosticSubsystem.AGENT_BRAIN }
        assertEquals(SubsystemVerdict.RED, agentSub.verdict)
        assertTrue(agentSub.anomalies.any { it.contains("SILENT_EXIT") })
        assertTrue(agentSub.anomalies.any { it.contains("STAGNANT_LOOP") })

        // (d) 429_RETRY_STORM
        val modelReport = JovinSelfDiagnosticAnalyzer.analyze(
            events = listOf(
                FlightEvent(1_000L, FlightDomain.MODEL_429, FlightSeverity.WARN, "SEARCH_MODEL_429", "429", meta = mapOf("model" to "gemini-2.5-flash", "http_status" to "429")),
                FlightEvent(5_000L, FlightDomain.MODEL_429, FlightSeverity.WARN, "SEARCH_MODEL_429", "429", meta = mapOf("model" to "gemini-2.5-flash", "http_status" to "429"))
            )
        )
        val modelSub = modelReport.subsystems.first { it.subsystem == DiagnosticSubsystem.MODEL_429 }
        assertEquals(SubsystemVerdict.RED, modelSub.verdict)
        assertTrue(modelSub.summary.contains("429_RETRY_STORM"))

        // (e) ISLAND_TEXT_CLIP
        val islandReport = JovinSelfDiagnosticAnalyzer.analyze(
            events = listOf(
                FlightEvent(1L, FlightDomain.DYNAMIC_ISLAND, FlightSeverity.ANOMALY, "ISLAND_TEXT_CLIP", "wrapped", meta = mapOf("button" to "Open Jovin", "lines" to "2"))
            )
        )
        val islandSub = islandReport.subsystems.first { it.subsystem == DiagnosticSubsystem.DYNAMIC_ISLAND }
        assertEquals(SubsystemVerdict.RED, islandSub.verdict)
        assertTrue(islandSub.summary.contains("ISLAND_TEXT_CLIP"))

        // (f) last_crash.txt / UI_FREEZE / abnormal OS process exit
        val sysReport = JovinSelfDiagnosticAnalyzer.analyze(
            events = listOf(
                FlightEvent(1L, FlightDomain.UI_FREEZE, FlightSeverity.ANOMALY, "MAIN_THREAD_STALL", "stalled", latencyMs = 4_500L)
            ),
            processExits = listOf(
                ProcessExitRecord(
                    pid = 42,
                    timestampMs = 1_000L,
                    reasonCode = 17,
                    reasonLabel = "MEMORY_LIMITER",
                    isAbnormal = true,
                    pssKb = 250_000L,
                    rssKb = 410_000L,
                    description = "MemoryLimiter:AnonSwap"
                )
            ),
            lastCrashText = "java.lang.IllegalStateException: Boom"
        )
        val sysSub = sysReport.subsystems.first { it.subsystem == DiagnosticSubsystem.SYSTEM_HEALTH }
        assertEquals(SubsystemVerdict.RED, sysSub.verdict)
        assertTrue(sysSub.anomalies.any { it.contains("last_crash.txt") })
        assertTrue(sysSub.anomalies.any { it.contains("UI_FREEZE") })
        assertTrue(sysSub.anomalies.any { it.contains("MEMORY_LIMITER") })
    }

    @Test
    fun `clipboard AI report stays strictly under 16KB, redacts secrets, and includes all 5 sections`() {
        val fakeKey = "AIzaSyZ9999999999abcdefghijklmnopWXYZ12"
        val heavyEvents = (0 until 500).map { idx ->
            FlightEvent(
                tsMs = 1_700_000_000_000L + idx * 100L,
                domain = FlightDomain.LIVE_WS,
                severity = if (idx % 10 == 0) FlightSeverity.ERROR else FlightSeverity.INFO,
                event = "EVT_$idx",
                message = "Payload with key=$fakeKey OTP 123456 " + "x".repeat(120)
            )
        }
        val heavyLogcat = (0 until 200).map { idx ->
            "12-26 12:00:00.000 100 100 E JovinTag: Error line $idx Bearer secretBearerToken$idx " + "y".repeat(120)
        }
        val report = JovinSelfDiagnosticAnalyzer.analyze(
            events = heavyEvents,
            processExits = listOf(
                ProcessExitRecord(99, 1_700_000_000_000L, 6, "ANR", true, 120_000L, 200_000L, "Input dispatching timed out")
            ),
            lastCrashText = "java.lang.RuntimeException: key=$fakeKey\n" + "at com.jarvis.Foo.bar(Foo.kt:42)\n".repeat(100),
            systemFlags = SystemHealthFlags(androidSdkInt = 35, androidRelease = "15", appVersion = "7.5.0", deviceModel = "Pixel")
        )
        val payload = JovinSelfDiagnosticAnalyzer.buildAiReadyClipboardReport(
            report = report,
            events = heavyEvents,
            logcatLines = heavyLogcat,
            lastCrashText = "java.lang.RuntimeException: key=$fakeKey\n" + "at com.jarvis.Foo.bar(Foo.kt:42)\n".repeat(100),
            systemFlags = SystemHealthFlags(androidSdkInt = 35, androidRelease = "15", appVersion = "7.5.0", deviceModel = "Pixel")
        )
        val byteLen = payload.toByteArray(StandardCharsets.UTF_8).size
        assertTrue("Clipboard report exceeded 16KB: $byteLen bytes", byteLen <= JovinSelfDiagnosticAnalyzer.MAX_CLIPBOARD_BYTES)
        assertFalse("Secret API key leaked in clipboard report", payload.contains("AIzaSyZ9999999999"))
        assertFalse("Bearer token leaked in clipboard report", payload.contains("secretBearerToken"))
        assertFalse("OTP leaked in clipboard report", payload.contains("123456"))
        assertTrue(payload.contains("=== 1. JOVIN FLIGHT RECORDER HEADER ==="))
        assertTrue(payload.contains("=== 2. ANOMALIES & OS PROCESS EXITS ==="))
        assertTrue(payload.contains("=== 3. LAST CRASH ==="))
        assertTrue(payload.contains("=== 4. KEY FLIGHT EVENTS (MAX 120) ==="))
        assertTrue(payload.contains("=== 5. OWN-PROCESS LOGCAT WARN/ERROR (MAX 80) ==="))
    }

    @Test
    fun `crash recorder writes redacted stack trace and recent events synchronously`() {
        val tempDir: File = Files.createTempDirectory("jovin_crash_test").toFile()
        try {
            val fakeKey = "AIzaSyA1111111111abcdefghijklmnopQRS999"
            val recent = listOf(
                FlightEvent(1L, FlightDomain.SYSTEM_HEALTH, FlightSeverity.INFO, "INIT", "ok"),
                FlightEvent(2L, FlightDomain.LIVE_WS, FlightSeverity.ERROR, "DROP", "key=$fakeKey")
            )
            JovinCrashRecorder.writeCrashSync(
                dir = tempDir,
                threadName = "main",
                throwable = IllegalStateException("Boom with $fakeKey"),
                recentEvents = recent
            )
            val saved = JovinCrashRecorder.readLastCrash(tempDir)
            assertNotNull(saved)
            assertTrue(saved!!.contains("IllegalStateException"))
            assertTrue(saved.contains("LAST_2_FLIGHT_EVENTS"))
            assertFalse(saved.contains(fakeKey))
            assertTrue(JovinCrashRecorder.clearLastCrash(tempDir))
        } finally {
            tempDir.deleteRecursively()
        }
    }

    @Test
    fun `JvmStatic methods exist for Java callers like JarvisAccessibilityService`() {
        val record4 = JovinFlightRecorder::class.java.getMethod(
            "record",
            FlightDomain::class.java,
            FlightSeverity::class.java,
            String::class.java,
            String::class.java
        )
        assertTrue(java.lang.reflect.Modifier.isStatic(record4.modifiers))

        val record6 = JovinFlightRecorder::class.java.getMethod(
            "record",
            FlightDomain::class.java,
            FlightSeverity::class.java,
            String::class.java,
            String::class.java,
            java.lang.Long::class.java,
            Map::class.java
        )
        assertTrue(java.lang.reflect.Modifier.isStatic(record6.modifiers))

        val initMethod = JovinFlightRecorder::class.java.getMethod("ensureInitialized", android.content.Context::class.java)
        assertTrue(java.lang.reflect.Modifier.isStatic(initMethod.modifiers))

        val watchdogScreenMethod = MainThreadWatchdog::class.java.getMethod("setScreenInteractive", Boolean::class.javaPrimitiveType)
        assertTrue(java.lang.reflect.Modifier.isStatic(watchdogScreenMethod.modifiers))

        val logcatScreenMethod = OwnProcessLogcatCollector::class.java.getMethod("setScreenInteractive", Boolean::class.javaPrimitiveType)
        assertTrue(java.lang.reflect.Modifier.isStatic(logcatScreenMethod.modifiers))
    }

    @Test
    fun `logcat spam filter preserves errors and app tags while dropping noisy framework spam`() {
        assertTrue(OwnProcessLogcatCollector.shouldKeepLogcatLine("12-26 12:00:00.000 100 100 E AndroidRuntime: FATAL EXCEPTION: main"))
        assertTrue(OwnProcessLogcatCollector.shouldKeepLogcatLine("12-26 12:00:00.000 100 100 I AudioTrack: underrun detected"))
        assertTrue(OwnProcessLogcatCollector.shouldKeepLogcatLine("12-26 12:00:00.000 100 100 W ViewRootImpl: slow draw"))
        assertFalse(OwnProcessLogcatCollector.shouldKeepLogcatLine("12-26 12:00:00.000 100 100 D Choreographer: Skipped 1 frame"))
        assertFalse(OwnProcessLogcatCollector.shouldKeepLogcatLine("12-26 12:00:00.000 100 100 I OpenGLRenderer: Davey!"))
    }
}
