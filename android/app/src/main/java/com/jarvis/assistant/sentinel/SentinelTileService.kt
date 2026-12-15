package com.jarvis.assistant.sentinel

import android.app.PendingIntent
import android.content.Intent
import android.os.Build
import android.service.quicksettings.Tile
import android.service.quicksettings.TileService
import com.jarvis.assistant.MainActivity

/**
 * JARVIS V6.5 Pillar 1 — Android Quick Settings Tile for Anti-Theft Sentinel Guard.
 *
 * - Pre-trigger: instant 1-tap toggle (Arm <-> Disarm) directly from Quick Settings.
 * - Post-trigger (`ALARM_TRIGGERED`): collapses Quick Settings via Android 14+ safe
 *   `startActivityAndCollapse(PendingIntent)` to present the strong biometric / Master PIN disarm screen.
 */
class SentinelTileService : TileService() {

    override fun onStartListening() {
        super.onStartListening()
        refreshTileState()
    }

    override fun onClick() {
        super.onClick()
        val snap = SentinelGuardService.snapshot.value
        when (snap.lifecycleState) {
            SentinelLifecycleState.DISARMED -> {
                val modes = SentinelSecurityStore.getEnabledGuardModes(this)
                SentinelGuardService.armSentinel(this, modes)
                SentinelGuardService.startServiceAction(this, SentinelGuardService.ACTION_ARM_SENTINEL)
            }
            SentinelLifecycleState.ARMED,
            SentinelLifecycleState.GRACE_COUNTDOWN -> {
                // Pre-trigger instant 1-tap disarm
                SentinelGuardService.attemptDisarm(this)
                SentinelGuardService.startServiceAction(this, SentinelGuardService.ACTION_STOP_ALL_IF_IDLE)
            }
            SentinelLifecycleState.ALARM_TRIGGERED -> {
                // Post-trigger requires BIOMETRIC_STRONG or Master PIN inside app
                launchSecuritySheetSafely()
            }
        }
        refreshTileState()
    }

    private fun launchSecuritySheetSafely() {
        val intent = Intent(this, MainActivity::class.java).apply {
            flags = Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_SINGLE_TOP
            putExtra(SentinelGuardService.EXTRA_OPEN_SECURITY_SHEET, true)
        }
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.UPSIDE_DOWN_CAKE) {
            val pi = PendingIntent.getActivity(
                this,
                6511,
                intent,
                PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE
            )
            startActivityAndCollapse(pi)
        } else {
            @Suppress("DEPRECATION")
            startActivityAndCollapse(intent)
        }
    }

    private fun refreshTileState() {
        val tile = qsTile ?: return
        val snap = SentinelGuardService.snapshot.value
        tile.label = "JARVIS Guard"
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
            tile.subtitle = when (snap.lifecycleState) {
                SentinelLifecycleState.DISARMED -> "Tap to Arm"
                SentinelLifecycleState.ARMED -> "Armed"
                SentinelLifecycleState.GRACE_COUNTDOWN -> "Disarm Now"
                SentinelLifecycleState.ALARM_TRIGGERED -> "ALARM ACTIVE"
            }
        }
        tile.state = when (snap.lifecycleState) {
            SentinelLifecycleState.DISARMED -> Tile.STATE_INACTIVE
            else -> Tile.STATE_ACTIVE
        }
        tile.updateTile()
    }
}
