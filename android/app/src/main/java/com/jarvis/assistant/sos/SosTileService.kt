package com.jarvis.assistant.sos

import android.app.PendingIntent
import android.content.Intent
import android.os.Build
import android.service.quicksettings.Tile
import android.service.quicksettings.TileService
import com.jarvis.assistant.MainActivity
import com.jarvis.assistant.sentinel.SentinelGuardService

/**
 * JARVIS V6.5 Pillar 2 — 1-Tap Stealth Emergency SOS Quick Settings Tile.
 *
 * - Default alert mode is Silent Stealth (configurable per trigger in Settings -> Security & Sentinel).
 * - If SOS is active (and not masked in covert Duress mode), opens Security Sheet via Android 14+
 *   safe `startActivityAndCollapse(PendingIntent)` for Master PIN / Duress PIN / Biometric cancel.
 */
class SosTileService : TileService() {

    override fun onStartListening() {
        super.onStartListening()
        refreshTileState()
    }

    override fun onClick() {
        super.onClick()
        val cur = StealthSosEngine.state.value
        if (!cur.active || cur.uiMaskedAsSafe) {
            StealthSosEngine.triggerSos(
                context = this,
                source = SosTriggerSource.QUICK_SETTINGS_TILE
            )
            SentinelGuardService.startServiceAction(this, SentinelGuardService.ACTION_START_SOS_TICKER)
        } else {
            val intent = Intent(this, MainActivity::class.java).apply {
                flags = Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_SINGLE_TOP
                putExtra(SentinelGuardService.EXTRA_OPEN_SECURITY_SHEET, true)
            }
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.UPSIDE_DOWN_CAKE) {
                val pi = PendingIntent.getActivity(
                    this,
                    6512,
                    intent,
                    PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE
                )
                startActivityAndCollapse(pi)
            } else {
                @Suppress("DEPRECATION")
                startActivityAndCollapse(intent)
            }
        }
        refreshTileState()
    }

    private fun refreshTileState() {
        val tile = qsTile ?: return
        val cur = StealthSosEngine.state.value
        tile.label = "JARVIS SOS"
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
            tile.subtitle = when {
                cur.active && !cur.uiMaskedAsSafe -> "SOS Active"
                else -> "Silent Standby"
            }
        }
        tile.state = if (cur.active && !cur.uiMaskedAsSafe) Tile.STATE_ACTIVE else Tile.STATE_INACTIVE
        tile.updateTile()
    }
}
