package com.myapps.adblocker.ui

import android.app.Application
import android.content.Intent
import android.net.ConnectivityManager
import android.net.VpnService
import android.os.Build
import androidx.core.content.ContextCompat
import androidx.lifecycle.AndroidViewModel
import androidx.lifecycle.viewModelScope
import com.myapps.adblocker.AdBlockerApp
import com.myapps.adblocker.data.COMMUNITY_BLOCKLISTS
import com.myapps.adblocker.data.InstalledAppInfo
import com.myapps.adblocker.data.UpstreamDnsMode
import com.myapps.adblocker.vpn.AdBlockVpnService
import com.myapps.adblocker.vpn.DnsCodec
import kotlinx.coroutines.flow.MutableSharedFlow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asSharedFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.launch

class MainViewModel(application: Application) : AndroidViewModel(application) {

    private val app = application as AdBlockerApp
    val preferences = app.preferences.state
    val vpnRunning = app.vpnRunning
    val vpnActiveMode = app.vpnActiveMode
    val vpnProtectedCount = app.vpnProtectedCount
    val vpnError = app.vpnError
    val logs = app.logStore.logs
    val stats = app.logStore.stats
    val matcher = app.blocklists.matcher
    val bundledCount = app.blocklists.bundledCount
    val listStatuses = app.blocklists.listStatuses

    private val _installedApps = MutableStateFlow<List<InstalledAppInfo>>(emptyList())
    val installedApps: StateFlow<List<InstalledAppInfo>> = _installedApps.asStateFlow()

    private val _appsLoading = MutableStateFlow(true)
    val appsLoading: StateFlow<Boolean> = _appsLoading.asStateFlow()

    private val _updatingLists = MutableStateFlow(false)
    val updatingLists: StateFlow<Boolean> = _updatingLists.asStateFlow()

    private val _privateDnsActive = MutableStateFlow(false)
    val privateDnsActive: StateFlow<Boolean> = _privateDnsActive.asStateFlow()

    private val _privateDnsServer = MutableStateFlow<String?>(null)
    val privateDnsServer: StateFlow<String?> = _privateDnsServer.asStateFlow()

    private val _messages = MutableSharedFlow<String>(extraBufferCapacity = 8)
    val messages = _messages.asSharedFlow()

    init {
        refreshInstalledApps()
        checkPrivateDns()
    }

    fun refreshInstalledApps() {
        viewModelScope.launch {
            _appsLoading.value = true
            _installedApps.value = app.installedApps.loadApps()
            _appsLoading.value = false
        }
    }

    fun checkPrivateDns() {
        if (Build.VERSION.SDK_INT < Build.VERSION_CODES.P) {
            _privateDnsActive.value = false
            _privateDnsServer.value = null
            return
        }
        val cm = app.getSystemService(ConnectivityManager::class.java)
        val linkProps = cm?.activeNetwork?.let { cm.getLinkProperties(it) }
        val active = linkProps?.isPrivateDnsActive == true
        val host = linkProps?.privateDnsServerName
        _privateDnsActive.value = active
        _privateDnsServer.value = host
    }

    fun prepareVpnIntent(): Intent? = VpnService.prepare(app)

    fun startVpnService() {
        val current = app.preferences.current
        if (!current.hasAnySelectedApp) {
            _messages.tryEmit("Choose at least one app below (Ads or No Internet).")
            return
        }
        if (current.shieldMode == com.myapps.adblocker.data.ShieldMode.INTERNET_CUTOFF &&
            current.internetBlockedPackages.isEmpty()
        ) {
            _messages.tryEmit("Mark at least one app as No Internet first.")
            return
        }
        val intent = Intent(app, AdBlockVpnService::class.java).apply {
            action = AdBlockVpnService.ACTION_START
        }
        ContextCompat.startForegroundService(app, intent)
    }

    fun stopVpnService() {
        val intent = Intent(app, AdBlockVpnService::class.java).apply {
            action = AdBlockVpnService.ACTION_STOP
        }
        runCatching { app.startService(intent) }
    }

    fun setShieldMode(mode: com.myapps.adblocker.data.ShieldMode) {
        app.preferences.setShieldMode(mode)
        app.dnsCache.clear()
        if (app.vpnRunning.value) {
            val current = app.preferences.current
            if (mode == com.myapps.adblocker.data.ShieldMode.INTERNET_CUTOFF &&
                current.internetBlockedPackages.isEmpty()
            ) {
                stopVpnService()
                _messages.tryEmit("Mark at least one app as No Internet, then turn shield ON.")
            } else {
                reloadVpn()
                _messages.tryEmit("Switched to ${mode.label} mode.")
            }
        }
    }

    fun pause15Minutes() {
        if (!app.vpnRunning.value) return
        val intent = Intent(app, AdBlockVpnService::class.java).apply {
            action = AdBlockVpnService.ACTION_PAUSE_15M
        }
        runCatching { app.startService(intent) }
        _messages.tryEmit("Ad Shield paused for 15 minutes.")
    }

    fun resumeShield() {
        if (!app.vpnRunning.value) return
        val intent = Intent(app, AdBlockVpnService::class.java).apply {
            action = AdBlockVpnService.ACTION_RESUME
        }
        runCatching { app.startService(intent) }
        _messages.tryEmit("Ad Shield resumed.")
    }

    fun setAppMode(packageName: String, mode: com.myapps.adblocker.data.AppProtectionMode) {
        app.preferences.setAppProtectionMode(packageName, mode)
        app.dnsCache.clear()
        if (app.vpnRunning.value) {
            val current = app.preferences.current
            val stillHasTargets = when (current.shieldMode) {
                com.myapps.adblocker.data.ShieldMode.AD_SHIELD -> current.hasAnySelectedApp
                com.myapps.adblocker.data.ShieldMode.INTERNET_CUTOFF -> current.internetBlockedPackages.isNotEmpty()
            }
            if (!stillHasTargets) {
                stopVpnService()
                _messages.tryEmit("No apps left in this mode — shield turned off.")
            } else {
                reloadVpn()
            }
        }
    }

    fun setStrictAdsEnabled(packageName: String, enabled: Boolean) {
        app.preferences.setStrictAdsEnabled(packageName, enabled)
        app.dnsCache.clear()
        if (enabled) {
            _messages.tryEmit("Meta & promo ads blocked for this app.")
        }
    }

    fun toggleAppProtection(packageName: String, enabled: Boolean) {
        setAppMode(
            packageName,
            if (enabled) com.myapps.adblocker.data.AppProtectionMode.AD_BLOCK
            else com.myapps.adblocker.data.AppProtectionMode.OFF
        )
    }

    fun allowDomain(rawDomain: String) {
        val ok = app.preferences.addUserAllowDomain(rawDomain)
        if (!ok) {
            _messages.tryEmit("Enter a valid domain like ads.example.com")
            return
        }
        app.dnsCache.clear()
        viewModelScope.launch {
            app.blocklists.reloadMatcher()
        }
        _messages.tryEmit("Allowed $rawDomain")
    }

    fun removeAllowDomain(domain: String) {
        app.preferences.removeUserAllowDomain(domain)
        app.dnsCache.clear()
        viewModelScope.launch { app.blocklists.reloadMatcher() }
    }

    fun blockDomain(rawDomain: String) {
        val ok = app.preferences.addUserBlockDomain(rawDomain)
        if (!ok) {
            _messages.tryEmit("Enter a valid domain like tracker.example.com")
            return
        }
        app.dnsCache.clear()
        viewModelScope.launch {
            app.blocklists.reloadMatcher()
        }
        _messages.tryEmit("Blocked $rawDomain")
    }

    fun removeBlockDomain(domain: String) {
        app.preferences.removeUserBlockDomain(domain)
        app.dnsCache.clear()
        viewModelScope.launch { app.blocklists.reloadMatcher() }
    }

    fun setBundledListEnabled(enabled: Boolean) {
        app.preferences.setBundledListEnabled(enabled)
        app.dnsCache.clear()
        viewModelScope.launch { app.blocklists.reloadMatcher() }
    }

    fun toggleRemoteList(listId: String, enabled: Boolean) {
        app.preferences.setRemoteListEnabled(listId, enabled)
        app.dnsCache.clear()
        viewModelScope.launch {
            val status = app.blocklists.listStatuses.value[listId]
            if (enabled && status?.isDownloaded != true) {
                val meta = COMMUNITY_BLOCKLISTS.find { it.id == listId }
                if (meta != null) {
                    _updatingLists.value = true
                    val res = app.blocklists.updateRemoteList(meta)
                    _updatingLists.value = false
                    res.onSuccess { count ->
                        _messages.tryEmit("Downloaded ${meta.name} ($count domains)")
                    }.onFailure { err ->
                        _messages.tryEmit("Failed to download ${meta.name}: ${err.message}")
                    }
                }
            }
            app.blocklists.reloadMatcher()
        }
    }

    fun updateEnabledLists() {
        val enabled = app.preferences.current.enabledRemoteLists
        if (enabled.isEmpty()) {
            _messages.tryEmit("Enable a community list first to download updates.")
            return
        }
        viewModelScope.launch {
            _updatingLists.value = true
            val results = app.blocklists.updateAllEnabledLists()
            app.dnsCache.clear()
            _updatingLists.value = false
            val succeeded = results.values.count { it.isSuccess }
            val failed = results.values.count { it.isFailure }
            val msg = if (failed == 0) {
                "Updated $succeeded filter list${if (succeeded == 1) "" else "s"}."
            } else {
                "Updated $succeeded list(s), $failed failed."
            }
            _messages.tryEmit(msg)
        }
    }

    fun setBlockMode(mode: DnsCodec.BlockMode) {
        app.preferences.setBlockMode(mode)
        app.dnsCache.clear()
    }

    fun setUpstreamDnsMode(mode: UpstreamDnsMode) {
        app.preferences.setUpstreamDnsMode(mode)
        app.dnsCache.clear()
    }

    fun setCustomDnsServer(ip: String) {
        app.preferences.setCustomDnsServer(ip)
        app.dnsCache.clear()
    }

    fun setAppAttributionEnabled(enabled: Boolean) {
        app.preferences.setAppAttributionEnabled(enabled)
    }

    fun setStartOnBoot(enabled: Boolean) {
        app.preferences.setStartOnBoot(enabled)
    }

    fun setShowSystemApps(show: Boolean) {
        app.preferences.setShowSystemApps(show)
    }

    fun clearLogs() {
        app.logStore.clearLogs()
        _messages.tryEmit("Activity log cleared.")
    }

    fun resetTodayStats() {
        app.logStore.resetTodayStats()
        _messages.tryEmit("Today's stats reset.")
    }

    fun clearVpnError() {
        app.vpnError.value = null
    }

    fun notify(message: String) {
        _messages.tryEmit(message)
    }

    private fun reloadVpn() {
        val intent = Intent(app, AdBlockVpnService::class.java).apply {
            action = AdBlockVpnService.ACTION_RELOAD
        }
        runCatching { app.startService(intent) }
    }
}
