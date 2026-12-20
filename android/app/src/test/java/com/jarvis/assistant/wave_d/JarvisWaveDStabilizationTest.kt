package com.jarvis.assistant.wave_d

import android.content.Context
import androidx.test.core.app.ApplicationProvider
import com.jarvis.assistant.BuildConfig
import com.jarvis.assistant.data.BackupVaultManager
import com.jarvis.assistant.data.JarvisSettings
import com.jarvis.assistant.data.JarvisSettingsStore
import com.jarvis.assistant.data.JarvisSqliteMaintenanceWorker
import com.jarvis.assistant.hyperawareness.JarvisFreshStartWiper
import com.jarvis.assistant.hyperawareness.JarvisPipelineDiagnostics
import com.jarvis.assistant.hyperawareness.PipelineDiagnosticError
import com.jarvis.assistant.pcautomation.PcCapabilityRegistry
import com.jarvis.assistant.reminders.ReminderBootAndTimeReceiver
import com.jarvis.assistant.sky.HealthCheckProbeSnapshot
import com.jarvis.assistant.sky.HealthCheckStatus
import com.jarvis.assistant.sky.V75HealthCheckRunner
import com.jarvis.assistant.ui.sheets.formatWave6TickLabel
import com.jarvis.assistant.ui.sheets.isMemoryHygieneHealthy
import com.jarvis.assistant.voice.GeminiModelResolver
import com.jarvis.assistant.youtube.YouTubeSmartPreferences
import kotlinx.coroutines.runBlocking
import org.json.JSONObject
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner

@RunWith(RobolectricTestRunner::class)
class JarvisWaveDStabilizationTest {

    @Test
    fun versionLock_dynamicV750_matchesBuildConfigAndRegistry() {
        assertEquals("7.5.0", BuildConfig.VERSION_NAME)
        assertEquals("7.5.0", PcCapabilityRegistry.TARGET_DAEMON_VERSION)
    }

    @Test
    fun healthCheckRunner_loudModeNormalWithAdaptiveEchoShield_isGreen() = runBlocking {
        val runner = V75HealthCheckRunner {
            HealthCheckProbeSnapshot(
                micAudioReady = true,
                hardwareAecAttached = false,
                adaptiveEchoShieldReady = true,
                accessibilityEnabled = true,
                canPerformGestures = true,
                canTakeScreenshot = true,
                pcTunnelConnected = true,
                pcSupportsPush = true,
                keySyncFingerprint = "abc123",
                keySyncStatus = "SYNCED",
                voiceOwner = "PHONE",
                pcVoiceReady = true,
                memoryHygieneHealthy = true,
                youtubeRouterReady = true
            )
        }
        val rows = runner.runAll()
        val audioRow = rows.first { it.id == "audio_aec" }
        assertEquals(HealthCheckStatus.GREEN, audioRow.status)
        assertTrue(audioRow.detail.contains("MODE_NORMAL"))
    }

    @Test
    fun developerVaultHelpers_formatEpochTickHumanReadable_andScopeMemoryHygiene() {
        val now = 1_760_000_120_000L
        assertEquals("Tick=Never", formatWave6TickLabel(0L, now))
        assertEquals("LastTick=45s ago", formatWave6TickLabel(now - 45_000L, now))
        assertEquals("LastTick=2m ago", formatWave6TickLabel(now - 120_000L, now))
        assertEquals("LastTick=3h ago", formatWave6TickLabel(now - 3L * 3_600_000L, now))

        val unrelatedErrors = listOf(
            PipelineDiagnosticError(now, "ZeroTouchPcTunnel", "PC offline")
        )
        assertTrue(isMemoryHygieneHealthy(unrelatedErrors))

        val memoryErrors = listOf(
            PipelineDiagnosticError(now, "SqliteMaintenance/AutoDB", "checkpoint locked")
        )
        assertFalse(isMemoryHygieneHealthy(memoryErrors))
    }

    @Test
    fun modelResolver_sanitizesPoisonedManualOverridesAndPreservesCleanEntries() {
        val context = ApplicationProvider.getApplicationContext<Context>()
        val ovPrefs = context.getSharedPreferences("jarvis_dev_model_overrides_v1", Context.MODE_PRIVATE)
        ovPrefs.edit()
            .putString("manual_live_model_override", "lyria-realtime-exp")
            .putString("manual_chat_model_override", "antigravity-preview")
            .commit()

        val cleared = GeminiModelResolver.sanitizePoisonedCachedAndManualModels(context)
        assertTrue(cleared >= 2)
        assertEquals("", ovPrefs.getString("manual_live_model_override", ""))
        assertEquals("", ovPrefs.getString("manual_chat_model_override", ""))
    }

    @Test
    fun reminderBootReceiver_debouncesMinorNtpDriftUnder5Seconds() {
        ReminderBootAndTimeReceiver.resetDebounceForTesting()
        assertFalse(ReminderBootAndTimeReceiver.shouldDebounceNtpDrift(nowMs = 10_000L, previousRecoveryMs = 0L))
        assertTrue(ReminderBootAndTimeReceiver.shouldDebounceNtpDrift(nowMs = 12_500L, previousRecoveryMs = 10_000L))
        assertFalse(ReminderBootAndTimeReceiver.shouldDebounceNtpDrift(nowMs = 16_000L, previousRecoveryMs = 10_000L))
    }

    @Test
    fun backupVaultManager_excludesSecretsByDefault_andRejectsCorruptJson() {
        val settings = JarvisSettings(geminiApiKey = "AIzaSySecretKeyShouldNotLeak12345")
        val json = BackupVaultManager.buildBackupJson(
            settings = settings,
            memories = emptyList(),
            guides = emptyList(),
            chats = emptyList(),
            contacts = emptyList(),
            aliases = emptyList(),
            reminders = emptyList(),
            autoTransferActiveCallToPcOnUnlock = true,
            youTubeAutoAdSkipEnabled = false,
            hardwareCallAecModeEnabled = true
        )
        val root = JSONObject(json)
        assertTrue(root.getJSONObject("stats").getBoolean("secretsExcluded"))
        assertFalse(json.contains("AIzaSySecretKeyShouldNotLeak12345"))

        val parsed = BackupVaultManager.parseBackupJson(json)
        assertEquals(true, parsed.autoTransferActiveCallToPcOnUnlock)
        assertEquals(false, parsed.youTubeAutoAdSkipEnabled)
        assertEquals(true, parsed.hardwareCallAecModeEnabled)

        var threw = false
        try {
            BackupVaultManager.parseBackupJson("{not valid json")
        } catch (_: Exception) {
            threw = true
        }
        assertTrue(threw)
    }

    @Test
    fun sqliteMaintenance_vacuumGate_enforcesFreelistStorageAndOffCallGuards() {
        assertFalse(JarvisSqliteMaintenanceWorker.shouldRunVacuum(100, 50, 1024, 10_000, inCallOrVoice = true))
        assertFalse(JarvisSqliteMaintenanceWorker.shouldRunVacuum(100, 10, 1024, 10_000, inCallOrVoice = false))
        assertFalse(JarvisSqliteMaintenanceWorker.shouldRunVacuum(100, 40, 5_000, 10_000, inCallOrVoice = false))
        assertTrue(JarvisSqliteMaintenanceWorker.shouldRunVacuum(100, 40, 1_000, 10_000, inCallOrVoice = false))
    }

    @Test
    fun diagnostics_redactsSecretsAndRateLimitsDuplicates() {
        JarvisPipelineDiagnostics.clearForTesting()
        val redacted = JarvisPipelineDiagnostics.redactSecrets(
            "failed key=AIzaSy1234567890ABCDEFGH Bearer tok_abc123456789 token=mysecret99"
        )
        assertFalse(redacted.contains("AIzaSy1234567890ABCDEFGH"))
        assertFalse(redacted.contains("mysecret99"))
        assertTrue(redacted.contains("REDACTED"))

        JarvisPipelineDiagnostics.recordNonFatal("WaveDTest", "dup msg", nowMs = 1_000L)
        JarvisPipelineDiagnostics.recordNonFatal("WaveDTest", "dup msg", nowMs = 2_000L)
        assertEquals(1, JarvisPipelineDiagnostics.recentErrors.value.size)
        JarvisPipelineDiagnostics.recordNonFatal("WaveDTest", "dup msg", nowMs = 15_000L)
        assertEquals(2, JarvisPipelineDiagnostics.recentErrors.value.size)
        assertEquals(50, JarvisPipelineDiagnostics.MAX_ERROR_RING)
    }

    @Test
    fun freshStartWiper_wipesSavedApiKeyAndResetsVaultPreferences() = runBlocking {
        val context = ApplicationProvider.getApplicationContext<Context>()
        val settingsStore = JarvisSettingsStore.getInstance(context)
        settingsStore.updateAndPersist { it.copy(geminiApiKey = "AIzaSyToBeWiped9999999999") }
        YouTubeSmartPreferences.setAutoAdSkipEnabled(context, false)

        JarvisFreshStartWiper.executeCompleteFreshStartWipe(context)

        assertEquals("", settingsStore.current.geminiApiKey)
        assertTrue(YouTubeSmartPreferences.isAutoAdSkipEnabled(context))
    }
}
