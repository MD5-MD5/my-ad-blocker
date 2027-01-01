package com.myapps.adblocker.service

import android.content.Intent
import android.net.VpnService
import android.os.Build
import android.service.quicksettings.Tile
import android.service.quicksettings.TileService
import androidx.core.content.ContextCompat
import com.myapps.adblocker.AdBlockerApp
import com.myapps.adblocker.ui.MainActivity
import com.myapps.adblocker.vpn.AdBlockVpnService

/**
 * Quick Settings tile for toggling Ad Shield directly from the Motorola notification shade.
 */
class AdBlockTileService : TileService() {

    override fun onStartListening() {
        super.onStartListening()
        refreshTile()
    }

    override fun onClick() {
        super.onClick()
        val app = application as AdBlockerApp
        val isRunning = app.vpnRunning.value

        if (isRunning) {
            val stopIntent = Intent(this, AdBlockVpnService::class.java).apply {
                action = AdBlockVpnService.ACTION_STOP
            }
            startService(stopIntent)
            updateTileState(active = false, subtitle = "Off")
            return
        }

        // Cannot show VPN permission dialog from tile; open MainActivity if needed
        val prepareIntent = VpnService.prepare(this)
        if (prepareIntent != null || app.preferences.current.selectedPackages.isEmpty()) {
            val launch = Intent(this, MainActivity::class.java).apply {
                addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
            }
            startActivity(launch)
            return
        }

        val startIntent = Intent(this, AdBlockVpnService::class.java).apply {
            action = AdBlockVpnService.ACTION_START
        }
        ContextCompat.startForegroundService(this, startIntent)
        updateTileState(active = true, subtitle = "${app.preferences.current.selectedPackages.size} apps")
    }

    private fun refreshTile() {
        val app = application as AdBlockerApp
        val active = app.vpnRunning.value
        val count = app.preferences.current.selectedPackages.size
        val subtitle = when {
            active && app.preferences.current.pauseUntilMs > System.currentTimeMillis() -> "Paused"
            active -> "$count apps"
            else -> "Off"
        }
        updateTileState(active, subtitle)
    }

    private fun updateTileState(active: Boolean, subtitle: String) {
        val tile = qsTile ?: return
        tile.state = if (active) Tile.STATE_ACTIVE else Tile.STATE_INACTIVE
        tile.label = "Ad Shield"
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
            tile.subtitle = subtitle
        }
        tile.updateTile()
    }
}
