package com.jarvis.assistant

import android.Manifest
import android.app.Activity
import android.content.Context
import android.content.Intent
import android.media.projection.MediaProjectionConfig
import android.media.projection.MediaProjectionManager
import android.os.Build
import android.os.Bundle
import android.view.WindowManager
import androidx.activity.compose.setContent
import androidx.activity.enableEdgeToEdge
import androidx.activity.result.contract.ActivityResultContracts
import androidx.activity.viewModels
import androidx.fragment.app.FragmentActivity
import androidx.core.content.ContextCompat
import androidx.core.splashscreen.SplashScreen.Companion.installSplashScreen
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.lifecycleScope
import androidx.lifecycle.repeatOnLifecycle
import com.jarvis.assistant.autoreply.AutoReplyBriefingCoordinator
import com.jarvis.assistant.autoreply.CommitmentReminderNotificationHelper
import com.jarvis.assistant.autoreply.JarvisAutoReplyService
import com.jarvis.assistant.data.BackupVaultManager
import com.jarvis.assistant.macro.MacroNotificationController
import com.jarvis.assistant.ui.JarvisApp
import com.jarvis.assistant.ui.JarvisMainViewModel
import com.jarvis.assistant.ui.components.BootIntroSessionGuard
import com.jarvis.assistant.ui.onboarding.FirstInstallWelcomeGate
import com.jarvis.assistant.ui.onboarding.WelcomeGateState
import java.util.concurrent.atomic.AtomicBoolean
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch

/**
 * Pure Native Kotlin + Jetpack Compose MainActivity for J.A.R.V.I.S. AI Assistant.
 * Zero WebView / Zero Capacitor — hosts the 120Hz Warm Cotton & Sculpted 3D Clay UI,
 * manages edge-to-edge insets, runtime permissions, MediaProjection Screen Vision consent,
 * and Storage Access Framework (SAF) JSON Vault Export/Import.
 */
class MainActivity : FragmentActivity() {

    private val viewModel: JarvisMainViewModel by viewModels()
    private val deferredStartupChecksReleased = AtomicBoolean(false)

    private val permissionsLauncher = registerForActivityResult(
        ActivityResultContracts.RequestMultiplePermissions()
    ) {
        viewModel.refreshPermissionsHealth()
    }

    private val screenShareLauncher = registerForActivityResult(
        ActivityResultContracts.StartActivityForResult()
    ) { result ->
        if (result.resultCode == Activity.RESULT_OK && result.data != null) {
            viewModel.startScreenVision(result.resultCode, result.data!!)
            viewModel.showToast("Live Screen Vision active.")
        } else {
            viewModel.showToast("Screen Vision consent canceled.")
        }
    }

    private val exportBackupLauncher = registerForActivityResult(
        ActivityResultContracts.CreateDocument("application/json")
    ) { uri ->
        if (uri != null) {
            viewModel.exportBackupToUri(uri)
        }
    }

    private val importBackupLauncher = registerForActivityResult(
        ActivityResultContracts.OpenDocument()
    ) { uri ->
        if (uri != null) {
            viewModel.importBackupFromUri(uri)
        }
    }

    private val importContactsLauncher = registerForActivityResult(
        ActivityResultContracts.OpenDocument()
    ) { uri ->
        if (uri != null) {
            viewModel.importContactsFromUri(uri)
        }
    }

    override fun onCreate(savedInstanceState: Bundle?) {
        installSplashScreen()
        super.onCreate(savedInstanceState)
        enableEdgeToEdge()

        // Frame-0 synchronous welcome gate read (zero flicker, zero blur RenderNode on returning users)
        FirstInstallWelcomeGate.initializeSync(applicationContext)
        lifecycleScope.launch {
            FirstInstallWelcomeGate.evaluateAsync(applicationContext)
        }

        // Pre-warm the Tactile Clay & Quartz PCM synthesis buffer on a worker thread
        com.jarvis.assistant.audio.JarvisBootSoundEngine.preloadAsync()

        // Ensure intro choreography & sound play on every fresh app launch / reopen (skip on rotation)
        BootIntroSessionGuard.onActivityCreated(isFreshLaunch = savedInstanceState == null)
        com.jarvis.assistant.hyperawareness.BackgroundSurvivalLocks.registerLifecycleCallbacksOnce(application)

        // Defer in-Activity startup checks until Welcome Note is DISMISSED (never gates BootReceiver/alarms/workers)
        lifecycleScope.launch {
            repeatOnLifecycle(Lifecycle.State.STARTED) {
                FirstInstallWelcomeGate.state.collect { gateState ->
                    if (gateState == WelcomeGateState.DISMISSED) {
                        releaseDeferredStartupChecksOnce()
                    }
                }
            }
        }

        lifecycleScope.launch {
            repeatOnLifecycle(Lifecycle.State.STARTED) {
                viewModel.settings.collect { s ->
                    if (s.keepAwake) {
                        window.addFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON)
                    } else {
                        window.clearFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON)
                    }
                }
            }
        }

        setContent {
            JarvisApp(
                viewModel = viewModel,
                onRequestRuntimePermissions = ::requestCoreRuntimePermissions,
                onRequestScreenShare = ::requestScreenShareProjection,
                onLaunchBackupExport = {
                    BootIntroSessionGuard.suppressNextForegroundReplay()
                    exportBackupLauncher.launch(BackupVaultManager.AUTO_BACKUP_FILENAME)
                },
                onLaunchBackupImport = {
                    BootIntroSessionGuard.suppressNextForegroundReplay()
                    importBackupLauncher.launch(arrayOf("application/json", "text/plain", "*/*"))
                },
                onLaunchContactsImport = {
                    BootIntroSessionGuard.suppressNextForegroundReplay()
                    importContactsLauncher.launch(
                        arrayOf(
                            "text/vcard",
                            "text/x-vcard",
                            "text/csv",
                            "text/comma-separated-values",
                            "text/plain",
                            "*/*"
                        )
                    )
                },
                onMoveToBackground = {
                    moveTaskToBack(true)
                }
            )
        }

        handleDeepLinkIntent(intent)
    }

    override fun onNewIntent(intent: Intent) {
        super.onNewIntent(intent)
        setIntent(intent)
        handleDeepLinkIntent(intent)
    }

    private fun handleDeepLinkIntent(targetIntent: Intent?) {
        if (targetIntent?.getBooleanExtra(AutoReplyBriefingCoordinator.EXTRA_OPEN_AUTOREPLY_MSGS, false) == true) {
            targetIntent.removeExtra(AutoReplyBriefingCoordinator.EXTRA_OPEN_AUTOREPLY_MSGS)
            viewModel.openAutonomousCommMsgs()
        }
        if (targetIntent?.getBooleanExtra(MacroNotificationController.EXTRA_OPEN_MACRO_CONFIRMATION, false) == true) {
            targetIntent.removeExtra(MacroNotificationController.EXTRA_OPEN_MACRO_CONFIRMATION)
            viewModel.openMacroConfirmationFromNotification()
        }
        val openSheet = targetIntent?.getStringExtra(CommitmentReminderNotificationHelper.EXTRA_OPEN_SHEET)
        if (openSheet == "reminders") {
            targetIntent.removeExtra(CommitmentReminderNotificationHelper.EXTRA_OPEN_SHEET)
            viewModel.openSheet(com.jarvis.assistant.ui.ActiveModalSheet.REMINDERS)
        } else if (openSheet == CommitmentReminderNotificationHelper.SHEET_AUTONOMOUS_COMM) {
            targetIntent.removeExtra(CommitmentReminderNotificationHelper.EXTRA_OPEN_SHEET)
            targetIntent.removeExtra(CommitmentReminderNotificationHelper.EXTRA_COMM_TAB)
            viewModel.openAutonomousCommMsgs()
        }
        if (targetIntent?.getBooleanExtra(
                com.jarvis.assistant.sentinel.SentinelGuardService.EXTRA_OPEN_SECURITY_SHEET,
                false
            ) == true
        ) {
            targetIntent.removeExtra(com.jarvis.assistant.sentinel.SentinelGuardService.EXTRA_OPEN_SECURITY_SHEET)
            viewModel.openSheet(com.jarvis.assistant.ui.ActiveModalSheet.SECURITY_SENTINEL)
        }
        if (targetIntent?.getBooleanExtra(
                com.jarvis.assistant.voice.ProactiveFollowUpMicController.EXTRA_OPEN_DIRECT_LIVE_MIC,
                false
            ) == true
        ) {
            targetIntent.removeExtra(com.jarvis.assistant.voice.ProactiveFollowUpMicController.EXTRA_OPEN_DIRECT_LIVE_MIC)
            val openerContext = targetIntent.getStringExtra(
                com.jarvis.assistant.voice.ProactiveFollowUpMicController.EXTRA_PROACTIVE_OPENER_CONTEXT
            ).orEmpty()
            targetIntent.removeExtra(com.jarvis.assistant.voice.ProactiveFollowUpMicController.EXTRA_PROACTIVE_OPENER_CONTEXT)
            viewModel.openDirectLiveListeningFromNotification(openerContext)
        }
        if (targetIntent?.getBooleanExtra(
                com.jarvis.assistant.voice.AssistTriggerActivity.EXTRA_START_LIVE_VOICE,
                false
            ) == true
        ) {
            targetIntent.removeExtra(com.jarvis.assistant.voice.AssistTriggerActivity.EXTRA_START_LIVE_VOICE)
            viewModel.openDirectLiveListeningFromNotification("")
        }
    }

    override fun onStart() {
        super.onStart()
        BootIntroSessionGuard.onActivityStarted()
    }

    override fun onResume() {
        super.onResume()
        viewModel.refreshPermissionsHealth()
        viewModel.refreshOemCompatibilityReport()
        viewModel.refreshUnbriefedAutoReplySummary()
    }

    override fun onStop() {
        viewModel.flushPendingDeleteImmediately()
        BootIntroSessionGuard.onActivityStopped(isConfigurationChange = isChangingConfigurations)
        super.onStop()
    }

    override fun onDestroy() {
        BootIntroSessionGuard.onActivityDestroyed(isConfigurationChange = isChangingConfigurations)
        super.onDestroy()
    }

    private fun requestCoreRuntimePermissions() {
        BootIntroSessionGuard.suppressNextForegroundReplay()
        val perms = buildList {
            add(Manifest.permission.RECORD_AUDIO)
            add(Manifest.permission.CAMERA)
            add(Manifest.permission.READ_CONTACTS)
            add(Manifest.permission.CALL_PHONE)
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
                add(Manifest.permission.POST_NOTIFICATIONS)
            }
        }
        permissionsLauncher.launch(perms.toTypedArray())
    }

    private fun requestScreenShareProjection() {
        val mediaProjectionManager =
            getSystemService(Context.MEDIA_PROJECTION_SERVICE) as? MediaProjectionManager
        if (mediaProjectionManager == null) {
            viewModel.showToast("Screen capture is unavailable on this device.")
            return
        }
        BootIntroSessionGuard.suppressNextForegroundReplay()
        val captureIntent = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.UPSIDE_DOWN_CAKE) {
            val config = MediaProjectionConfig.createConfigForDefaultDisplay()
            mediaProjectionManager.createScreenCaptureIntent(config)
        } else {
            mediaProjectionManager.createScreenCaptureIntent()
        }
        screenShareLauncher.launch(captureIntent)
    }

    private fun releaseDeferredStartupChecksOnce() {
        if (!deferredStartupChecksReleased.compareAndSet(false, true)) return
        window.decorView.post {
            if (!isDestroyed) {
                lifecycleScope.launch(Dispatchers.IO) {
                    runCatching {
                        com.jarvis.assistant.voice.GeminiModelResolver
                            .sanitizePoisonedCachedAndManualModels(applicationContext)
                    }
                    runCatching {
                        com.jarvis.assistant.data.JarvisSqliteMaintenanceWorker
                            .scheduleDaily(applicationContext)
                    }
                    runCatching { JarvisAutoReplyService.ensureRunning(applicationContext) }
                }
            }
        }
    }
}
