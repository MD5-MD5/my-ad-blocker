package com.myapps.adblocker.vpn

import android.net.ConnectivityManager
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
 * Handles individual DNS packets: domain matching, block responses, caching,
 * app attribution (API 29+), and protected upstream DNS forwarding.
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

    fun processUdpDnsPacket(udp: PacketCodec.UdpPacket): ByteArray? {
        if (udp.dstPort != DNS_PORT || udp.payloadLength < 12) return null

        val question = DnsCodec.parseQuestion(udp.payload, udp.payloadOffset, udp.payloadLength)
            ?: return null

        val settings = prefs.current
        val now = System.currentTimeMillis()
        val isPaused = settings.pauseUntilMs > now

        val (pkgName, appLabel) = if (settings.appAttributionEnabled) {
            resolveAppForUdp(udp)
        } else {
            null to null
        }

        // If temporarily paused (e.g. user wants to watch a rewarded ad), allow everything cleanly
        val decision = if (isPaused) {
            DomainMatcher.Decision.ALLOWED
        } else {
            blocklists.matcher.value.evaluate(question.domain)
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

        // Fast cache hit for allowed domains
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
        val candidates = LinkedHashSet<String>()

        when (mode) {
            UpstreamDnsMode.AUTO -> {
                // Prefer active Wi-Fi/5G network DNS first so carrier CDNs, routers & captive portals work
                runCatching {
                    val active = connectivityManager?.activeNetwork
                    val linkProps = if (active != null) connectivityManager.getLinkProperties(active) else null
                    linkProps?.dnsServers?.forEach { addr ->
                        val host = addr.hostAddress?.substringBefore('%') ?: return@forEach
                        if (host !in virtualDnsIps && !addr.isLoopbackAddress && !addr.isAnyLocalAddress) {
                            candidates.add(host)
                        }
                    }
                }
                candidates.addAll(UpstreamDnsMode.AUTO.servers)
            }
            UpstreamDnsMode.CUSTOM -> {
                if (customServer.isNotBlank() && customServer !in virtualDnsIps) {
                    candidates.add(customServer.trim())
                }
                candidates.add("1.1.1.1")
            }
            else -> {
                candidates.addAll(mode.servers)
            }
        }

        return candidates.mapNotNull { host ->
            runCatching { InetAddress.getByName(host) }.getOrNull()
        }
    }

    private fun forwardToUpstream(
        queryBytes: ByteArray,
        mode: UpstreamDnsMode,
        customServer: String
    ): ByteArray? {
        val servers = resolveUpstreamServers(mode, customServer)
        val recvBuffer = ByteArray(4096)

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
        private const val UPSTREAM_TIMEOUT_MS = 2_000
    }
}
