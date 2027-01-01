package com.myapps.adblocker.vpn

import android.net.ConnectivityManager
import android.net.LinkProperties
import android.net.VpnService
import android.os.Build
import android.os.Process
import android.system.OsConstants
import com.myapps.adblocker.data.AppPreferences
import com.myapps.adblocker.data.BlocklistRepository
import com.myapps.adblocker.data.DnsLogStore
import com.myapps.adblocker.data.DomainMatcher
import com.myapps.adblocker.data.InstalledAppsRepository
import com.myapps.adblocker.data.UpstreamDnsMode
import java.net.DatagramPacket
import java.net.DatagramSocket
import java.net.InetAddress
import java.net.InetSocketAddress

/**
 * Battery-optimized DNS packet processor:
 * - Zero-regex domain matching (`evaluateNormalized`)
 * - Cached upstream network DNS servers (zero per-packet ConnectivityManager IPC)
 * - Skips UID attribution IPC when screen/UI is backgrounded and no per-app overrides are active
 * - Supports per-app Strict Meta/promo ad blocking (e.g. OLX) and per-app DNS kill switch
 */
class AdBlockEngine(
    private val vpnService: VpnService,
    private val connectivityManager: ConnectivityManager?,
    private val prefs: AppPreferences,
    private val blocklists: BlocklistRepository,
    private val logStore: DnsLogStore,
    private val installedApps: InstalledAppsRepository,
    private val dnsCache: DnsCache
) {
    private val virtualDnsIps = setOf(
        AdBlockVpnService.VPN_DNS_V4,
        AdBlockVpnService.VPN_DNS_V6,
        AdBlockVpnService.VPN_ADDR_V4,
        AdBlockVpnService.VPN_ADDR_V6
    )

    @Volatile
    private var cachedNetworkDns: List<InetAddress> = emptyList()

    @Volatile
    private var lastNetworkDnsRefreshMs: Long = 0L

    private val fallbackAutoServers: List<InetAddress> by lazy {
        UpstreamDnsMode.AUTO.servers.mapNotNull { runCatching { InetAddress.getByName(it) }.getOrNull() }
    }

    /**
     * Called by AdBlockVpnService's NetworkCallback when Wi-Fi/5G changes.
     */
    fun updateNetworkDns(linkProperties: LinkProperties?) {
        val resolved = ArrayList<InetAddress>(4)
        linkProperties?.dnsServers?.forEach { addr ->
            val host = addr.hostAddress?.substringBefore('%') ?: return@forEach
            if (host !in virtualDnsIps && !addr.isLoopbackAddress && !addr.isAnyLocalAddress) {
                resolved.add(addr)
            }
        }
        cachedNetworkDns = resolved
        lastNetworkDnsRefreshMs = System.currentTimeMillis()
    }

    fun refreshNetworkDnsIfStale() {
        val now = System.currentTimeMillis()
        if (cachedNetworkDns.isNotEmpty() && now - lastNetworkDnsRefreshMs < NETWORK_DNS_TTL_MS) {
            return
        }
        val cm = connectivityManager ?: return
        runCatching {
            val active = cm.activeNetwork
            updateNetworkDns(active?.let { cm.getLinkProperties(it) })
        }
    }

    fun processUdpDnsPacket(udp: PacketCodec.UdpPacket): ByteArray? {
        if (udp.dstPort != DNS_PORT || udp.payloadLength < 12) return null

        val question = DnsCodec.parseQuestion(udp.payload, udp.payloadOffset, udp.payloadLength)
            ?: return null

        val settings = prefs.current
        val now = System.currentTimeMillis()
        val isPaused = settings.pauseUntilMs > now

        // Battery optimization: only query ConnectivityManager.getConnectionOwnerUid when needed
        val needsUidLookup = settings.internetBlockedPackages.isNotEmpty() ||
            settings.strictAdPackages.isNotEmpty() ||
            (settings.appAttributionEnabled && logStore.isUiActive)

        val (pkgName, appLabel) = if (needsUidLookup) {
            resolveAppForUdp(udp)
        } else {
            null to null
        }

        // Complete DNS cutoff for apps set to NO_INTERNET while running in Ad Shield mode
        val isNoInternetApp = pkgName != null && pkgName in settings.internetBlockedPackages
        if (isNoInternetApp) {
            logStore.record(
                domain = question.domain,
                queryType = question.typeLabel,
                decision = DomainMatcher.Decision.BLOCKED,
                packageName = pkgName,
                appLabel = appLabel
            )
            val blockedDns = DnsCodec.buildBlockedResponse(
                request = udp.payload,
                reqOffset = udp.payloadOffset,
                question = question,
                mode = DnsCodec.BlockMode.NXDOMAIN,
                ttlSeconds = 60
            )
            return PacketCodec.buildUdpResponse(udp, blockedDns)
        }

        val matcher = blocklists.matcher.value
        val decision = when {
            isPaused -> DomainMatcher.Decision.ALLOWED
            pkgName != null && pkgName in settings.strictAdPackages && matcher.isStrictAppAdDomain(question.domain) ->
                DomainMatcher.Decision.BLOCKED
            else -> matcher.evaluateNormalized(question.domain)
        }

        if (decision == DomainMatcher.Decision.BLOCKED) {
            logStore.record(
                domain = question.domain,
                queryType = question.typeLabel,
                decision = DomainMatcher.Decision.BLOCKED,
                packageName = pkgName,
                appLabel = appLabel
            )
            val blockedDns = DnsCodec.buildBlockedResponse(
                request = udp.payload,
                reqOffset = udp.payloadOffset,
                question = question,
                mode = settings.blockMode
            )
            return PacketCodec.buildUdpResponse(udp, blockedDns)
        }

        // Fast cache hit (zero radio/socket wakeup!)
        dnsCache.get(question.domain, question.qType, question.transactionId, now)?.let { cached ->
            logStore.record(
                domain = question.domain,
                queryType = question.typeLabel,
                decision = decision,
                packageName = pkgName,
                appLabel = appLabel
            )
            return PacketCodec.buildUdpResponse(udp, cached)
        }

        val queryBytes = udp.copyPayload()
        val upstreamResponse = forwardToUpstream(queryBytes, settings.upstreamDnsMode, settings.customDnsServer)

        logStore.record(
            domain = question.domain,
            queryType = question.typeLabel,
            decision = decision,
            packageName = pkgName,
            appLabel = appLabel
        )

        val finalDns = if (upstreamResponse != null) {
            val ttl = DnsCodec.extractMinTtl(upstreamResponse)
            if (ttl > 0) {
                dnsCache.put(question.domain, question.qType, upstreamResponse, ttl, now)
            }
            upstreamResponse
        } else {
            DnsCodec.buildErrorResponse(question.transactionId, question.flags, DnsCodec.RCODE_SERVFAIL)
        }

        return PacketCodec.buildUdpResponse(udp, finalDns)
    }

    private fun resolveUpstreamServers(mode: UpstreamDnsMode, customServer: String): List<InetAddress> {
        return when (mode) {
            UpstreamDnsMode.AUTO -> {
                refreshNetworkDnsIfStale()
                val netDns = cachedNetworkDns
                if (netDns.isEmpty()) fallbackAutoServers else netDns + fallbackAutoServers
            }
            UpstreamDnsMode.CUSTOM -> {
                val list = ArrayList<InetAddress>(2)
                if (customServer.isNotBlank() && customServer !in virtualDnsIps) {
                    runCatching { InetAddress.getByName(customServer.trim()) }.getOrNull()?.let { list.add(it) }
                }
                fallbackAutoServers.firstOrNull()?.let { list.add(it) }
                list
            }
            else -> mode.servers.mapNotNull { runCatching { InetAddress.getByName(it) }.getOrNull() }
        }
    }

    private fun forwardToUpstream(
        queryBytes: ByteArray,
        mode: UpstreamDnsMode,
        customServer: String
    ): ByteArray? {
        val servers = resolveUpstreamServers(mode, customServer)
        val recvBuffer = ByteArray(2048)

        for (server in servers) {
            var socket: DatagramSocket? = null
            try {
                socket = DatagramSocket()
                if (!vpnService.protect(socket)) {
                    continue
                }
                socket.soTimeout = UPSTREAM_TIMEOUT_MS
                val requestPacket = DatagramPacket(queryBytes, queryBytes.size, server, DNS_PORT)
                socket.send(requestPacket)

                val responsePacket = DatagramPacket(recvBuffer, recvBuffer.size)
                socket.receive(responsePacket)
                if (responsePacket.length >= 12) {
                    return recvBuffer.copyOfRange(0, responsePacket.length)
                }
            } catch (_: Exception) {
                // Try next upstream server smoothly
            } finally {
                runCatching { socket?.close() }
            }
        }
        return null
    }

    private fun resolveAppForUdp(udp: PacketCodec.UdpPacket): Pair<String?, String?> {
        val cm = connectivityManager ?: return null to null
        if (Build.VERSION.SDK_INT < Build.VERSION_CODES.Q) {
            return null to null
        }
        return runCatching {
            val localAddr = InetSocketAddress(InetAddress.getByAddress(udp.srcIp), udp.srcPort)
            val remoteAddr = InetSocketAddress(InetAddress.getByAddress(udp.dstIp), udp.dstPort)
            val uid = cm.getConnectionOwnerUid(OsConstants.IPPROTO_UDP, localAddr, remoteAddr)
            if (uid == Process.INVALID_UID || uid <= 0) {
                null to null
            } else {
                val pkg = installedApps.getPackageNameForUid(uid)
                val label = pkg?.let { installedApps.getAppLabel(it) }
                pkg to label
            }
        }.getOrDefault(null to null)
    }

    companion object {
        const val DNS_PORT = 53
        private const val UPSTREAM_TIMEOUT_MS = 1_500
        private const val NETWORK_DNS_TTL_MS = 120_000L
    }
}
