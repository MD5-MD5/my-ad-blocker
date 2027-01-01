package com.myapps.adblocker.data

import android.content.Context
import android.content.SharedPreferences
import com.myapps.adblocker.vpn.DnsCodec
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow

enum class UpstreamDnsMode(val label: String, val subtitle: String, val servers: List<String>) {
    AUTO(
        "Auto (Network DNS)",
        "Uses your Wi-Fi/5G DNS first with 1.1.1.1 fallback for best app compatibility",
        listOf("1.1.1.1", "8.8.8.8")
    ),
    CLOUDFLARE(
        "Cloudflare (1.1.1.1)",
        "Fast, privacy-focused public DNS",
        listOf("1.1.1.1", "1.0.0.1")
    ),
    GOOGLE(
        "Google (8.8.8.8)",
        "Reliable global public DNS",
        listOf("8.8.8.8", "8.8.4.4")
    ),
    QUAD9(
        "Quad9 (9.9.9.9)",
        "Security-filtering DNS that blocks known malware domains",
        listOf("9.9.9.9", "149.112.112.112")
    ),
    CUSTOM(
        "Custom DNS",
        "Use your own IPv4 or IPv6 DNS server",
        emptyList()
    )
}

data class RemoteBlocklistMeta(
    val id: String,
    val name: String,
    val description: String,
    val url: String
)

val COMMUNITY_BLOCKLISTS = listOf(
    RemoteBlocklistMeta(
        id = "adaway",
        name = "AdAway Official",
        description = "Clean, mobile-focused hosts list with low app breakage",
        url = "https://adaway.org/hosts.txt"
    ),
    RemoteBlocklistMeta(
        id = "peter_lowe",
        name = "Peter Lowe's Ad Servers",
        description = "Lightweight, long-running ad & tracking server list",
        url = "https://pgl.yoyo.org/adservers/serverlist.php?hostformat=hosts&showintro=0&mimetype=plaintext"
    ),
    RemoteBlocklistMeta(
        id = "oisd_small",
        name = "OISD Small",
        description = "Tuned specifically to block ads & trackers without breaking apps",
        url = "https://small.oisd.nl"
    ),
    RemoteBlocklistMeta(
        id = "hagezi_light",
        name = "HaGeZi Multi Light",
        description = "Balanced ad, tracker & telemetry list for daily use",
        url = "https://raw.githubusercontent.com/hagezi/dns-blocklists/main/adblock/light.txt"
    ),
    RemoteBlocklistMeta(
        id = "steven_black",
        name = "StevenBlack Unified",
        description = "Popular unified adware & malware hosts list",
        url = "https://raw.githubusercontent.com/StevenBlack/hosts/master/hosts"
    )
)

enum class ShieldMode(val label: String, val subtitle: String) {
    AD_SHIELD(
        "Ad Shield",
        "Blocks ads on Ads apps (ultra-low battery DNS filter); blocks DNS on No Internet apps"
    ),
    INTERNET_CUTOFF(
        "Internet Cutoff",
        "100% full IPv4/IPv6/TCP/UDP sinkhole for No Internet apps (zero leaks, ultra-low battery)"
    )
}

enum class AppProtectionMode {
    OFF,
    AD_BLOCK,
    NO_INTERNET
}

data class AppSettingsSnapshot(
    val shieldEnabled: Boolean = false,
    val shieldMode: ShieldMode = ShieldMode.AD_SHIELD,
    val pauseUntilMs: Long = 0L,
    val selectedPackages: Set<String> = emptySet(),
    val internetBlockedPackages: Set<String> = emptySet(),
    val strictAdPackages: Set<String> = emptySet(),
    val userAllowDomains: Set<String> = emptySet(),
    val userBlockDomains: Set<String> = emptySet(),
    val bundledListEnabled: Boolean = true,
    val enabledRemoteLists: Set<String> = emptySet(),
    val blockMode: DnsCodec.BlockMode = DnsCodec.BlockMode.UNSPECIFIED_IP,
    val upstreamDnsMode: UpstreamDnsMode = UpstreamDnsMode.AUTO,
    val customDnsServer: String = "1.1.1.1",
    val appAttributionEnabled: Boolean = true,
    val startOnBoot: Boolean = true,
    val showSystemApps: Boolean = false
) {
    fun modeFor(packageName: String): AppProtectionMode = when {
        packageName in internetBlockedPackages -> AppProtectionMode.NO_INTERNET
        packageName in selectedPackages -> AppProtectionMode.AD_BLOCK
        else -> AppProtectionMode.OFF
    }

    val hasAnySelectedApp: Boolean
        get() = selectedPackages.isNotEmpty() || internetBlockedPackages.isNotEmpty()
}

class AppPreferences(context: Context) {

    private val prefs: SharedPreferences =
        context.applicationContext.getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE)

    private val _state = MutableStateFlow(readSnapshot())
    val state: StateFlow<AppSettingsSnapshot> = _state.asStateFlow()

    val current: AppSettingsSnapshot
        get() = _state.value

    init {
        if (!prefs.getBoolean(KEY_V11_LIST_DEFAULTS, false)) {
            val existing = prefs.getStringSet(KEY_ENABLED_REMOTE_LISTS, emptySet())?.toMutableSet() ?: mutableSetOf()
            existing.addAll(DEFAULT_REMOTE_LISTS)
            prefs.edit()
                .putStringSet(KEY_ENABLED_REMOTE_LISTS, existing)
                .putBoolean(KEY_V11_LIST_DEFAULTS, true)
                .apply()
            _state.value = readSnapshot()
        }
    }

    private fun readSnapshot(): AppSettingsSnapshot {
        val blockModeName = prefs.getString(KEY_BLOCK_MODE, DnsCodec.BlockMode.UNSPECIFIED_IP.name)
        val blockMode = runCatching { DnsCodec.BlockMode.valueOf(blockModeName!!) }
            .getOrDefault(DnsCodec.BlockMode.UNSPECIFIED_IP)

        val upstreamName = prefs.getString(KEY_UPSTREAM_MODE, UpstreamDnsMode.AUTO.name)
        val upstreamMode = runCatching { UpstreamDnsMode.valueOf(upstreamName!!) }
            .getOrDefault(UpstreamDnsMode.AUTO)

        val shieldModeName = prefs.getString(KEY_SHIELD_MODE, ShieldMode.AD_SHIELD.name)
        val shieldMode = runCatching { ShieldMode.valueOf(shieldModeName!!) }
            .getOrDefault(ShieldMode.AD_SHIELD)

        return AppSettingsSnapshot(
            shieldEnabled = prefs.getBoolean(KEY_SHIELD_ENABLED, false),
            shieldMode = shieldMode,
            pauseUntilMs = prefs.getLong(KEY_PAUSE_UNTIL, 0L),
            selectedPackages = prefs.getStringSet(KEY_SELECTED_APPS, emptySet())?.toSet() ?: emptySet(),
            internetBlockedPackages = prefs.getStringSet(KEY_INTERNET_BLOCKED_APPS, emptySet())?.toSet() ?: emptySet(),
            strictAdPackages = prefs.getStringSet(KEY_STRICT_AD_APPS, emptySet())?.toSet() ?: emptySet(),
            userAllowDomains = prefs.getStringSet(KEY_USER_ALLOW, emptySet())?.toSet() ?: emptySet(),
            userBlockDomains = prefs.getStringSet(KEY_USER_BLOCK, emptySet())?.toSet() ?: emptySet(),
            bundledListEnabled = prefs.getBoolean(KEY_BUNDLED_ENABLED, true),
            enabledRemoteLists = prefs.getStringSet(KEY_ENABLED_REMOTE_LISTS, DEFAULT_REMOTE_LISTS)?.toSet() ?: DEFAULT_REMOTE_LISTS,
            blockMode = blockMode,
            upstreamDnsMode = upstreamMode,
            customDnsServer = prefs.getString(KEY_CUSTOM_DNS, "1.1.1.1") ?: "1.1.1.1",
            appAttributionEnabled = prefs.getBoolean(KEY_APP_ATTRIBUTION, true),
            startOnBoot = prefs.getBoolean(KEY_START_ON_BOOT, true),
            showSystemApps = prefs.getBoolean(KEY_SHOW_SYSTEM_APPS, false)
        )
    }

    private fun update(transform: SharedPreferences.Editor.() -> Unit) {
        prefs.edit().apply(transform).apply()
        _state.value = readSnapshot()
    }

    fun setShieldEnabled(enabled: Boolean) = update {
        putBoolean(KEY_SHIELD_ENABLED, enabled)
        if (!enabled) putLong(KEY_PAUSE_UNTIL, 0L)
    }

    fun setPauseUntilMs(timestampMs: Long) = update {
        putLong(KEY_PAUSE_UNTIL, timestampMs)
    }

    fun setShieldMode(mode: ShieldMode) = update {
        putString(KEY_SHIELD_MODE, mode.name)
    }

    fun setAppProtectionMode(packageName: String, mode: AppProtectionMode) = update {
        val adApps = current.selectedPackages.toMutableSet()
        val netBlocked = current.internetBlockedPackages.toMutableSet()
        val strictApps = current.strictAdPackages.toMutableSet()
        when (mode) {
            AppProtectionMode.OFF -> {
                adApps.remove(packageName)
                netBlocked.remove(packageName)
                strictApps.remove(packageName)
            }
            AppProtectionMode.AD_BLOCK -> {
                adApps.add(packageName)
                netBlocked.remove(packageName)
            }
            AppProtectionMode.NO_INTERNET -> {
                netBlocked.add(packageName)
                adApps.remove(packageName)
                strictApps.remove(packageName)
            }
        }
        putStringSet(KEY_SELECTED_APPS, adApps)
        putStringSet(KEY_INTERNET_BLOCKED_APPS, netBlocked)
        putStringSet(KEY_STRICT_AD_APPS, strictApps)
    }

    fun setStrictAdsEnabled(packageName: String, enabled: Boolean) = update {
        val strictApps = current.strictAdPackages.toMutableSet()
        if (enabled) strictApps.add(packageName) else strictApps.remove(packageName)
        putStringSet(KEY_STRICT_AD_APPS, strictApps)
    }

    fun setAppSelected(packageName: String, selected: Boolean) {
        setAppProtectionMode(
            packageName,
            if (selected) AppProtectionMode.AD_BLOCK else AppProtectionMode.OFF
        )
    }

    fun addUserAllowDomain(rawDomain: String): Boolean {
        val normalized = DomainMatcher.normalizeDomain(rawDomain) ?: return false
        update {
            val allow = current.userAllowDomains.toMutableSet().apply { add(normalized) }
            val block = current.userBlockDomains.toMutableSet().apply { remove(normalized) }
            putStringSet(KEY_USER_ALLOW, allow)
            putStringSet(KEY_USER_BLOCK, block)
        }
        return true
    }

    fun removeUserAllowDomain(domain: String) = update {
        val allow = current.userAllowDomains.toMutableSet().apply { remove(domain) }
        putStringSet(KEY_USER_ALLOW, allow)
    }

    fun addUserBlockDomain(rawDomain: String): Boolean {
        val normalized = DomainMatcher.normalizeDomain(rawDomain) ?: return false
        update {
            val block = current.userBlockDomains.toMutableSet().apply { add(normalized) }
            val allow = current.userAllowDomains.toMutableSet().apply { remove(normalized) }
            putStringSet(KEY_USER_BLOCK, block)
            putStringSet(KEY_USER_ALLOW, allow)
        }
        return true
    }

    fun removeUserBlockDomain(domain: String) = update {
        val block = current.userBlockDomains.toMutableSet().apply { remove(domain) }
        putStringSet(KEY_USER_BLOCK, block)
    }

    fun setBundledListEnabled(enabled: Boolean) = update {
        putBoolean(KEY_BUNDLED_ENABLED, enabled)
    }

    fun setRemoteListEnabled(listId: String, enabled: Boolean) = update {
        val next = current.enabledRemoteLists.toMutableSet()
        if (enabled) next.add(listId) else next.remove(listId)
        putStringSet(KEY_ENABLED_REMOTE_LISTS, next)
    }

    fun setBlockMode(mode: DnsCodec.BlockMode) = update {
        putString(KEY_BLOCK_MODE, mode.name)
    }

    fun setUpstreamDnsMode(mode: UpstreamDnsMode) = update {
        putString(KEY_UPSTREAM_MODE, mode.name)
    }

    fun setCustomDnsServer(ip: String) = update {
        putString(KEY_CUSTOM_DNS, ip.trim())
    }

    fun setAppAttributionEnabled(enabled: Boolean) = update {
        putBoolean(KEY_APP_ATTRIBUTION, enabled)
    }

    fun setStartOnBoot(enabled: Boolean) = update {
        putBoolean(KEY_START_ON_BOOT, enabled)
    }

    fun setShowSystemApps(show: Boolean) = update {
        putBoolean(KEY_SHOW_SYSTEM_APPS, show)
    }

    fun getListUpdatedAt(listId: String): Long = prefs.getLong("list_updated_$listId", 0L)
    fun getListDomainCount(listId: String): Int = prefs.getInt("list_count_$listId", 0)

    fun saveListMeta(listId: String, updatedAtMs: Long, domainCount: Int) {
        prefs.edit()
            .putLong("list_updated_$listId", updatedAtMs)
            .putInt("list_count_$listId", domainCount)
            .apply()
    }

    companion object {
        private const val PREFS_NAME = "adblocker_prefs"
        private const val KEY_SHIELD_ENABLED = "shield_enabled"
        private const val KEY_SHIELD_MODE = "shield_mode"
        private const val KEY_PAUSE_UNTIL = "pause_until_ms"
        private const val KEY_SELECTED_APPS = "selected_apps"
        private const val KEY_INTERNET_BLOCKED_APPS = "internet_blocked_apps"
        private const val KEY_STRICT_AD_APPS = "strict_ad_apps"
        private const val KEY_USER_ALLOW = "user_allow"
        private const val KEY_USER_BLOCK = "user_block"
        private const val KEY_BUNDLED_ENABLED = "bundled_enabled"
        private const val KEY_ENABLED_REMOTE_LISTS = "enabled_remote_lists"
        private const val KEY_BLOCK_MODE = "block_mode"
        private const val KEY_UPSTREAM_MODE = "upstream_mode"
        private const val KEY_CUSTOM_DNS = "custom_dns"
        private const val KEY_APP_ATTRIBUTION = "app_attribution"
        private const val KEY_START_ON_BOOT = "start_on_boot"
        private const val KEY_SHOW_SYSTEM_APPS = "show_system_apps"
        private const val KEY_V11_LIST_DEFAULTS = "v11_list_defaults_applied"
        val DEFAULT_REMOTE_LISTS = setOf("adaway", "peter_lowe", "oisd_small")
    }
}
