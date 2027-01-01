package com.myapps.adblocker

import android.app.Application
import android.app.NotificationChannel
import android.app.NotificationManager
import android.os.Build
import com.myapps.adblocker.data.AppPreferences
import com.myapps.adblocker.data.BlocklistRepository
import com.myapps.adblocker.data.DnsLogStore
import com.myapps.adblocker.data.InstalledAppsRepository
import com.myapps.adblocker.vpn.DnsCache
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.launch

class AdBlockerApp : Application() {

    lateinit var preferences: AppPreferences
        private set
    lateinit var blocklists: BlocklistRepository
        private set
    lateinit var logStore: DnsLogStore
        private set
    lateinit var installedApps: InstalledAppsRepository
        private set
    val dnsCache = DnsCache(maxEntries = 1024)

    val appScope = CoroutineScope(SupervisorJob() + Dispatchers.IO)

    /** Live status emitted by AdBlockVpnService for UI & Quick Settings tile */
    val vpnRunning = MutableStateFlow(false)
    val vpnActiveMode = MutableStateFlow(com.myapps.adblocker.data.ShieldMode.AD_SHIELD)
    val vpnProtectedCount = MutableStateFlow(0)
    val vpnError = MutableStateFlow<String?>(null)

    override fun onCreate() {
        super.onCreate()
        preferences = AppPreferences(this)
        blocklists = BlocklistRepository(this, preferences)
        logStore = DnsLogStore(this)
        installedApps = InstalledAppsRepository(this)

        createNotificationChannel()

        // Warm up default ad blocklist immediately and fetch any missing enabled community lists
        appScope.launch {
            blocklists.reloadMatcher()
            val enabled = preferences.current.enabledRemoteLists
            val statuses = blocklists.listStatuses.value
            val missing = enabled.filter { statuses[it]?.isDownloaded != true }
            if (missing.isNotEmpty()) {
                missing.forEach { listId ->
                    com.myapps.adblocker.data.COMMUNITY_BLOCKLISTS
                        .find { it.id == listId }
                        ?.let { meta -> blocklists.updateRemoteList(meta) }
                }
                dnsCache.clear()
                blocklists.reloadMatcher()
            }
        }
    }

    private fun createNotificationChannel() {
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
            val channel = NotificationChannel(
                CHANNEL_VPN_STATUS,
                getString(R.string.vpn_channel_name),
                NotificationManager.IMPORTANCE_LOW
            ).apply {
                description = getString(R.string.vpn_channel_description)
                setShowBadge(false)
            }
            val manager = getSystemService(NotificationManager::class.java)
            manager?.createNotificationChannel(channel)
        }
    }

    companion object {
        const val CHANNEL_VPN_STATUS = "vpn_status_channel"
    }
}
