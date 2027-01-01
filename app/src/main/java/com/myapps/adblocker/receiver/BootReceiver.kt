package com.myapps.adblocker.receiver

import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.net.VpnService
import androidx.core.content.ContextCompat
import com.myapps.adblocker.AdBlockerApp
import com.myapps.adblocker.vpn.AdBlockVpnService

/**
 * Automatically restarts Ad Shield after phone reboot or app update when enabled.
 */
class BootReceiver : BroadcastReceiver() {
    override fun onReceive(context: Context, intent: Intent?) {
        val action = intent?.action ?: return
        if (action != Intent.ACTION_BOOT_COMPLETED && action != Intent.ACTION_MY_PACKAGE_REPLACED) {
            return
        }

        val app = context.applicationContext as? AdBlockerApp ?: return
        val settings = app.preferences.current
        if (!settings.startOnBoot || !settings.shieldEnabled || settings.selectedPackages.isEmpty()) {
            return
        }

        // Only restart silently if VPN permission was already granted previously
        if (VpnService.prepare(context) == null) {
            val startIntent = Intent(context, AdBlockVpnService::class.java).apply {
                this.action = AdBlockVpnService.ACTION_START
            }
            runCatching {
                ContextCompat.startForegroundService(context, startIntent)
            }
        }
    }
}
