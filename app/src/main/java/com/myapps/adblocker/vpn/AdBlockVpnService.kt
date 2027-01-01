package com.myapps.adblocker.vpn

import android.app.Notification
import android.app.NotificationManager
import android.app.PendingIntent
import android.content.Intent
import android.content.pm.PackageManager
import android.content.pm.ServiceInfo
import android.net.ConnectivityManager
import android.net.LinkProperties
import android.net.Network
import android.net.VpnService
import android.os.Build
import android.os.Handler
import android.os.Looper
import android.os.ParcelFileDescriptor
import androidx.core.app.NotificationCompat
import com.myapps.adblocker.AdBlockerApp
import com.myapps.adblocker.R
import com.myapps.adblocker.data.ShieldMode
import com.myapps.adblocker.ui.MainActivity
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.launch
import java.io.FileInputStream
import java.io.FileOutputStream
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale
import java.util.concurrent.ExecutorService
import java.util.concurrent.LinkedBlockingQueue
import java.util.concurrent.ThreadPoolExecutor
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicBoolean

/**
 * Dual-mode, battery-optimized local VPN service:
 *
 * 1. `AD_SHIELD` mode (DNS-only):
 *    Routes ONLY virtual DNS IPs (/32 IPv4, /128 IPv6) for Ad-Blocked apps (+ DNS kill for No-Internet apps).
 *    All regular HTTPS, video, calls, gaming, UPI/banking traffic bypasses the TUN completely.
 *    Uses a shrinking worker pool (0 idle threads when phone sleeps!) and NetworkCallback-cached DNS.
 *
 * 2. `INTERNET_CUTOFF` mode (Full Sinkhole):
 *    Routes ALL traffic (0.0.0.0/0 and ::/0) ONLY for apps marked `No Internet`, silently dropping
 *    every packet inside a single blocking kernel `read()` loop (zero leaks, near-0% battery).
 */
class AdBlockVpnService : VpnService() {

    private val app by lazy { application as AdBlockerApp }
    private val serviceScope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
    private val mainHandler = Handler(Looper.getMainLooper())
    private val isLoopRunning = AtomicBoolean(false)
    private val writeLock = Any()

    private var connectivityManager: ConnectivityManager? = null
    private var vpnInterface: ParcelFileDescriptor? = null
    private var readerThread: Thread? = null
    private var workerPool: ExecutorService? = null
    private var engine: AdBlockEngine? = null
    private var resumeRunnable: Runnable? = null
    private var networkCallbackRegistered = false
    private var lastNotificationSignature: String = ""

    private val networkCallback = object : ConnectivityManager.NetworkCallback() {
        override fun onLinkPropertiesChanged(network: Network, linkProperties: LinkProperties) {
            engine?.updateNetworkDns(linkProperties)
        }

        override fun onAvailable(network: Network) {
            val props = runCatching { connectivityManager?.getLinkProperties(network) }.getOrNull()
            engine?.updateNetworkDns(props)
        }
    }

    override fun onCreate() {
        super.onCreate()
        connectivityManager = getSystemService(ConnectivityManager::class.java)
        engine = AdBlockEngine(
            vpnService = this,
            connectivityManager = connectivityManager,
            prefs = app.preferences,
            blocklists = app.blocklists,
            logStore = app.logStore,
            installedApps = app.installedApps,
            dnsCache = app.dnsCache
        )
        registerNetworkCallback()
    }

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        when (intent?.action) {
            ACTION_STOP -> {
                app.preferences.setShieldEnabled(false)
                stopVpn()
                return START_NOT_STICKY
            }
            ACTION_PAUSE_15M -> {
                if (app.preferences.current.shieldMode == ShieldMode.AD_SHIELD) {
                    pauseForMinutes(15)
                }
                return START_STICKY
            }
            ACTION_RESUME -> {
                cancelScheduledResume()
                app.preferences.setPauseUntilMs(0L)
                app.dnsCache.clear()
                updateNotification(force = true)
                return START_STICKY
            }
            ACTION_RELOAD -> {
                if (app.preferences.current.shieldEnabled) {
                    app.dnsCache.clear()
                    serviceScope.launch {
                        app.blocklists.reloadMatcher()
                        mainHandler.post { startOrRebuildVpn() }
                    }
                }
                return START_STICKY
            }
            else -> {
                app.preferences.setShieldEnabled(true)
                app.preferences.setPauseUntilMs(0L)
                startOrRebuildVpn()
                return START_STICKY
            }
        }
    }

    private fun startOrRebuildVpn() {
        val settings = app.preferences.current
        val mode = settings.shieldMode

        val targetPackages = when (mode) {
            ShieldMode.AD_SHIELD -> settings.selectedPackages + settings.internetBlockedPackages
            ShieldMode.INTERNET_CUTOFF -> settings.internetBlockedPackages
        }

        if (targetPackages.isEmpty()) {
            app.vpnError.value = if (mode == ShieldMode.INTERNET_CUTOFF) {
                "Mark at least one app as No Internet first."
            } else {
                "Select at least one app to protect."
            }
            app.preferences.setShieldEnabled(false)
            stopVpn()
            return
        }

        // Move to foreground promptly for Android 14/15/16 FGS requirements
        val initialNotification = buildNotification(mode, targetPackages.size, settings.pauseUntilMs)
        startForegroundCompat(initialNotification)

        val builder = Builder()
            .setSession("My Ad Blocker")
            .setMtu(1500)

        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
            builder.setMetered(false)
        }

        if (mode == ShieldMode.INTERNET_CUTOFF) {
            // Full sinkhole: 100% of IPv4 + IPv6 + TCP + UDP + DNS traffic dropped in kernel read loop
            builder
                .addAddress("10.215.216.1", 32)
                .addRoute("0.0.0.0", 0)
            runCatching {
                builder
                    .addAddress("fd00:1:fd00:2::1", 128)
                    .addRoute("::", 0)
            }
        } else {
            // DNS-only routing: all non-ad traffic flows directly over Wi-Fi/5G at full speed
            builder
                .addAddress(VPN_ADDR_V4, 30)
                .addDnsServer(VPN_DNS_V4)
                .addRoute(VPN_DNS_V4, 32)
            runCatching {
                builder
                    .addAddress(VPN_ADDR_V6, 126)
                    .addDnsServer(VPN_DNS_V6)
                    .addRoute(VPN_DNS_V6, 128)
            }
        }

        var addedCount = 0
        for (pkg in targetPackages) {
            if (pkg == packageName) continue
            try {
                builder.addAllowedApplication(pkg)
                addedCount++
            } catch (_: PackageManager.NameNotFoundException) {
                // App uninstalled — skip gracefully
            }
        }

        if (addedCount == 0) {
            app.vpnError.value = "None of the selected apps are currently installed."
            app.preferences.setShieldEnabled(false)
            stopVpn()
            return
        }

        val newInterface = try {
            builder.establish()
        } catch (e: Exception) {
            app.vpnError.value = "Could not start shield: ${e.message ?: "VPN permission denied"}"
            app.preferences.setShieldEnabled(false)
            stopVpn()
            return
        }

        if (newInterface == null) {
            app.vpnError.value = "VPN permission is required. Please allow it and try again."
            app.preferences.setShieldEnabled(false)
            stopVpn()
            return
        }

        stopReaderLoop()
        runCatching { vpnInterface?.close() }

        vpnInterface = newInterface
        app.vpnError.value = null
        app.vpnActiveMode.value = mode
        app.vpnProtectedCount.value = addedCount
        app.vpnRunning.value = true

        updateNotification(force = true)

        if (mode == ShieldMode.INTERNET_CUTOFF) {
            startSinkholeLoop(newInterface)
        } else {
            engine?.refreshNetworkDnsIfStale()
            startDnsReaderLoop(newInterface)
        }
    }

    /**
     * Ultra-low battery full sinkhole loop: sleeps inside kernel `read()` until a blocked app
     * tries to send a packet, then drops it with zero allocations and zero socket activity.
     */
    private fun startSinkholeLoop(tun: ParcelFileDescriptor) {
        isLoopRunning.set(true)
        readerThread = Thread({
            val buffer = ByteArray(4096)
            try {
                FileInputStream(tun.fileDescriptor).use { input ->
                    while (isLoopRunning.get()) {
                        val length = input.read(buffer)
                        if (length < 0) break
                        // Silently drop all packets from cut-off apps so they back off cleanly
                    }
                }
            } catch (_: Exception) {
                // Expected on TUN close
            } finally {
                isLoopRunning.set(false)
            }
        }, "AdBlock-Sinkhole").apply {
            isDaemon = true
            start()
        }
    }

    /**
     * Battery-optimized DNS reader loop with a shrinking thread pool (0 idle threads when phone sleeps).
     */
    private fun startDnsReaderLoop(tun: ParcelFileDescriptor) {
        isLoopRunning.set(true)
        val pool = ThreadPoolExecutor(
            MAX_DNS_WORKERS,
            MAX_DNS_WORKERS,
            IDLE_WORKER_TIMEOUT_SEC,
            TimeUnit.SECONDS,
            LinkedBlockingQueue(64),
            ThreadPoolExecutor.DiscardPolicy()
        ).apply {
            allowCoreThreadTimeOut(true)
        }
        workerPool = pool

        readerThread = Thread({
            val input = FileInputStream(tun.fileDescriptor)
            val output = FileOutputStream(tun.fileDescriptor)
            val packetBuffer = ByteArray(4096)

            try {
                while (isLoopRunning.get()) {
                    val length = input.read(packetBuffer)
                    if (length < 0) break
                    if (length == 0) continue

                    val packetCopy = packetBuffer.copyOfRange(0, length)
                    when (val parsed = PacketCodec.parse(packetCopy, length)) {
                        is PacketCodec.ParsedPacket.Udp -> {
                            if (parsed.packet.dstPort == AdBlockEngine.DNS_PORT) {
                                pool.execute {
                                    val resp = engine?.processUdpDnsPacket(parsed.packet)
                                    if (resp != null && isLoopRunning.get()) {
                                        writeTunPacket(output, resp)
                                    }
                                }
                            }
                        }
                        is PacketCodec.ParsedPacket.Tcp -> {
                            // Immediate TCP RST so DNS-over-TCP falls back to UDP without hanging
                            if (parsed.dstPort == AdBlockEngine.DNS_PORT) {
                                val rst = PacketCodec.buildTcpResetResponse(parsed)
                                if (rst != null && isLoopRunning.get()) {
                                    writeTunPacket(output, rst)
                                }
                            }
                        }
                        PacketCodec.ParsedPacket.Ignored -> Unit
                    }
                }
            } catch (_: Exception) {
                // Expected when TUN file descriptor is closed during stop/reload
            } finally {
                isLoopRunning.set(false)
            }
        }, "AdBlock-TUN-Reader").apply {
            isDaemon = true
            start()
        }
    }

    private fun writeTunPacket(output: FileOutputStream, data: ByteArray) {
        synchronized(writeLock) {
            runCatching {
                output.write(data)
            }
        }
    }

    private fun pauseForMinutes(minutes: Int) {
        cancelScheduledResume()
        val until = System.currentTimeMillis() + minutes * 60_000L
        app.preferences.setPauseUntilMs(until)
        app.dnsCache.clear()
        updateNotification(force = true)

        val runnable = Runnable {
            if (app.preferences.current.shieldEnabled) {
                app.preferences.setPauseUntilMs(0L)
                app.dnsCache.clear()
                updateNotification(force = true)
            }
        }
        resumeRunnable = runnable
        mainHandler.postDelayed(runnable, minutes * 60_000L)
    }

    private fun cancelScheduledResume() {
        resumeRunnable?.let { mainHandler.removeCallbacks(it) }
        resumeRunnable = null
    }

    private fun stopReaderLoop() {
        isLoopRunning.set(false)
        workerPool?.shutdownNow()
        workerPool = null
        readerThread?.interrupt()
        readerThread = null
    }

    private fun stopVpn() {
        cancelScheduledResume()
        stopReaderLoop()
        app.logStore.flushStatsToDisk()
        runCatching { vpnInterface?.close() }
        vpnInterface = null
        app.vpnRunning.value = false
        app.vpnProtectedCount.value = 0
        lastNotificationSignature = ""
        stopForeground(STOP_FOREGROUND_REMOVE)
        stopSelf()
    }

    private fun registerNetworkCallback() {
        if (networkCallbackRegistered) return
        val cm = connectivityManager ?: return
        runCatching {
            cm.registerDefaultNetworkCallback(networkCallback)
            networkCallbackRegistered = true
        }
    }

    private fun unregisterNetworkCallback() {
        if (!networkCallbackRegistered) return
        val cm = connectivityManager ?: return
        runCatching { cm.unregisterNetworkCallback(networkCallback) }
        networkCallbackRegistered = false
    }

    private fun startForegroundCompat(notification: Notification) {
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.UPSIDE_DOWN_CAKE) {
            startForeground(
                NOTIFICATION_ID,
                notification,
                ServiceInfo.FOREGROUND_SERVICE_TYPE_SPECIAL_USE
            )
        } else {
            startForeground(NOTIFICATION_ID, notification)
        }
    }

    private fun updateNotification(force: Boolean = false) {
        val mode = app.vpnActiveMode.value
        val count = app.vpnProtectedCount.value
        val pauseUntil = app.preferences.current.pauseUntilMs
        val signature = "${mode.name}|$count|$pauseUntil"
        if (!force && signature == lastNotificationSignature) return
        lastNotificationSignature = signature

        val manager = getSystemService(NotificationManager::class.java) ?: return
        manager.notify(NOTIFICATION_ID, buildNotification(mode, count, pauseUntil))
    }

    private fun buildNotification(mode: ShieldMode, protectedCount: Int, pauseUntilMs: Long): Notification {
        val openIntent = PendingIntent.getActivity(
            this,
            0,
            Intent(this, MainActivity::class.java),
            PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE
        )

        val stopIntent = PendingIntent.getService(
            this,
            1,
            Intent(this, AdBlockVpnService::class.java).apply { action = ACTION_STOP },
            PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE
        )

        val appWord = if (protectedCount == 1) "app" else "apps"
        val builder = NotificationCompat.Builder(this, AdBlockerApp.CHANNEL_VPN_STATUS)
            .setSmallIcon(R.drawable.ic_shield_tile)
            .setOngoing(true)
            .setSilent(true)
            .setOnlyAlertOnce(true)
            .setContentIntent(openIntent)
            .setPriority(NotificationCompat.PRIORITY_LOW)

        if (mode == ShieldMode.INTERNET_CUTOFF) {
            builder
                .setContentTitle("Internet Cutoff active • $protectedCount $appWord")
                .setContentText("Wi-Fi & mobile data completely blocked for safety")
                .addAction(0, "Stop", stopIntent)
            return builder.build()
        }

        val now = System.currentTimeMillis()
        if (pauseUntilMs > now) {
            val formatted = SimpleDateFormat("HH:mm", Locale.getDefault()).format(Date(pauseUntilMs))
            val resumeIntent = PendingIntent.getService(
                this,
                2,
                Intent(this, AdBlockVpnService::class.java).apply { action = ACTION_RESUME },
                PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE
            )
            builder
                .setContentTitle("Ad Shield paused until $formatted")
                .setContentText("Ads temporarily allowed on $protectedCount $appWord")
                .addAction(0, "Resume", resumeIntent)
                .addAction(0, "Stop", stopIntent)
        } else {
            val pauseIntent = PendingIntent.getService(
                this,
                3,
                Intent(this, AdBlockVpnService::class.java).apply { action = ACTION_PAUSE_15M },
                PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE
            )
            builder
                .setContentTitle("Ad Shield active • $protectedCount $appWord")
                .setContentText("Ultra-low battery DNS filter running")
                .addAction(0, "Pause 15m", pauseIntent)
                .addAction(0, "Stop", stopIntent)
        }

        return builder.build()
    }

    override fun onRevoke() {
        app.preferences.setShieldEnabled(false)
        stopVpn()
        super.onRevoke()
    }

    override fun onDestroy() {
        cancelScheduledResume()
        stopReaderLoop()
        unregisterNetworkCallback()
        app.logStore.flushStatsToDisk()
        runCatching { vpnInterface?.close() }
        vpnInterface = null
        app.vpnRunning.value = false
        app.vpnProtectedCount.value = 0
        serviceScope.cancel()
        super.onDestroy()
    }

    companion object {
        const val ACTION_START = "com.myapps.adblocker.START"
        const val ACTION_STOP = "com.myapps.adblocker.STOP"
        const val ACTION_RELOAD = "com.myapps.adblocker.RELOAD"
        const val ACTION_PAUSE_15M = "com.myapps.adblocker.PAUSE_15M"
        const val ACTION_RESUME = "com.myapps.adblocker.RESUME"

        const val VPN_ADDR_V4 = "10.215.215.1"
        const val VPN_DNS_V4 = "10.215.215.2"
        const val VPN_ADDR_V6 = "fd00:1:fd00:1::1"
        const val VPN_DNS_V6 = "fd00:1:fd00:1::2"

        private const val NOTIFICATION_ID = 4201
        private const val MAX_DNS_WORKERS = 8
        private const val IDLE_WORKER_TIMEOUT_SEC = 25L
    }
}
