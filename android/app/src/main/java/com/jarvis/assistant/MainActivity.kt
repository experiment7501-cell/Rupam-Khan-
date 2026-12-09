package com.jarvis.assistant

import android.Manifest
import android.app.Activity
import android.content.Context
import android.content.Intent
import android.media.projection.MediaProjectionManager
import android.os.Build
import android.os.Bundle
import android.view.WindowManager
import androidx.activity.ComponentActivity
import androidx.activity.compose.setContent
import androidx.activity.enableEdgeToEdge
import androidx.activity.result.contract.ActivityResultContracts
import androidx.activity.viewModels
import androidx.core.content.ContextCompat
import androidx.core.splashscreen.SplashScreen.Companion.installSplashScreen
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.lifecycleScope
import androidx.lifecycle.repeatOnLifecycle
import com.jarvis.assistant.autopilot.JarvisAutonomousCallService
import com.jarvis.assistant.bridge.JarvisPhoneBridgeClient
import com.jarvis.assistant.data.BackupVaultManager
import com.jarvis.assistant.ui.JarvisApp
import com.jarvis.assistant.ui.JarvisMainViewModel
import kotlinx.coroutines.launch

/**
 * Pure Native Kotlin + Jetpack Compose MainActivity for J.A.R.V.I.S. AI Assistant.
 * Zero WebView / Zero Capacitor — hosts the 120Hz Warm Cotton & Sculpted 3D Clay UI,
 * manages edge-to-edge insets, runtime permissions, MediaProjection Screen Vision consent,
 * Storage Access Framework (SAF) JSON Vault Export/Import, and JARVIS Phone Bridge lifecycle.
 */
class MainActivity : ComponentActivity() {

    private val viewModel: JarvisMainViewModel by viewModels()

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

        // Keep existing JARVIS Phone companion bridge & autonomous call service alive
        JarvisPhoneBridgeClient.getInstance(applicationContext).ensureBound(forceReconnect = false)
        runCatching { JarvisAutonomousCallService.ensureRunning(applicationContext) }
        viewModel.reconcileCallStateOnResume()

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
                    exportBackupLauncher.launch(BackupVaultManager.AUTO_BACKUP_FILENAME)
                },
                onLaunchBackupImport = {
                    importBackupLauncher.launch(arrayOf("application/json", "text/plain", "*/*"))
                },
                onLaunchContactsImport = {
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
    }

    override fun onResume() {
        super.onResume()
        viewModel.refreshPermissionsHealth()
        viewModel.reconcileCallStateOnResume()
        viewModel.refreshOemCompatibilityReport()
        JarvisPhoneBridgeClient.getInstance(applicationContext).ensureBound(forceReconnect = false)
    }

    override fun onStop() {
        viewModel.flushPendingDeleteImmediately()
        super.onStop()
    }

    private fun requestCoreRuntimePermissions() {
        val perms = buildList {
            add(Manifest.permission.RECORD_AUDIO)
            add(Manifest.permission.CAMERA)
            add(Manifest.permission.READ_CONTACTS)
            add(Manifest.permission.CALL_PHONE)
            add(Manifest.permission.READ_PHONE_STATE)
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
                add(Manifest.permission.ANSWER_PHONE_CALLS)
            }
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
                add(Manifest.permission.POST_NOTIFICATIONS)
            }
        }
        permissionsLauncher.launch(perms.toTypedArray())
    }

    private fun requestScreenShareProjection() {
        val pm = getSystemService(Context.MEDIA_PROJECTION_SERVICE) as? MediaProjectionManager
        if (pm == null) {
            viewModel.showToast("Screen capture is unavailable on this device.")
            return
        }
        screenShareLauncher.launch(pm.createScreenCaptureIntent())
    }
}
