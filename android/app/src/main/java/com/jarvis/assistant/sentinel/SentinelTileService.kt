package com.jarvis.assistant.sentinel

import android.app.PendingIntent
import android.content.Intent
import android.os.Build
import android.service.quicksettings.Tile
import android.service.quicksettings.TileService
import androidx.core.service.quicksettings.PendingIntentActivityWrapper
import androidx.core.service.quicksettings.TileServiceCompat
import com.jarvis.assistant.MainActivity

/**
 * JARVIS V7 — Single Android Quick Settings Tile for Smart Phone Guards.
 *
 * - 1-tap toggles Arm <-> Disarm directly from Quick Settings without any PIN or biometric gate.
 * - Keeps PendingIntentActivityWrapper + TileServiceCompat pattern clean for API 26–36.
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
            SentinelLifecycleState.ALERTED -> {
                SentinelGuardService.attemptDisarm(this)
                SentinelGuardService.startServiceAction(this, SentinelGuardService.ACTION_STOP_ALL_IF_IDLE)
            }
        }
        refreshTileState()
    }

    @Suppress("unused")
    private fun launchSmartGuardsSheetSafely() {
        val intent = Intent(this, MainActivity::class.java).apply {
            flags = Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_SINGLE_TOP
            putExtra(SentinelGuardService.EXTRA_OPEN_SECURITY_SHEET, true)
        }
        val wrapper = PendingIntentActivityWrapper(
            this,
            6511,
            intent,
            PendingIntent.FLAG_UPDATE_CURRENT,
            false
        )
        TileServiceCompat.startActivityAndCollapse(this, wrapper)
    }

    private fun refreshTileState() {
        val tile = qsTile ?: return
        val snap = SentinelGuardService.snapshot.value
        tile.label = "Smart Guards"
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
            tile.subtitle = when (snap.lifecycleState) {
                SentinelLifecycleState.DISARMED -> "Tap to Arm"
                SentinelLifecycleState.ARMED -> "Armed · ${snap.chargerTargetPercent}%"
                SentinelLifecycleState.ALERTED -> "Alerted · Tap Disarm"
            }
        }
        tile.state = when (snap.lifecycleState) {
            SentinelLifecycleState.DISARMED -> Tile.STATE_INACTIVE
            else -> Tile.STATE_ACTIVE
        }
        tile.updateTile()
    }
}
