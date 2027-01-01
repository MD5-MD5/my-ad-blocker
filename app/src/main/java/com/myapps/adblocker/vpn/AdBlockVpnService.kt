package com.myapps.adblocker.vpn

import android.app.Notification
import android.app.NotificationManager
import android.app.PendingIntent
import android.content.Intent
import android.content.pm.PackageManager
import android.content.pm.ServiceInfo
import android.net.ConnectivityManager
import android.net.VpnService
import android.os.Build
import android.os.Handler
import android.os.Looper
import android.os.ParcelFileDescriptor
import androidx.core.app.NotificationCompat
import com.myapps.adblocker.AdBlockerApp
import com.myapps.adblocker.R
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
import java.util.concurrent.Executors
import java.util.concurrent.atomic.AtomicBoolean

/**
 * Selective per-app DNS-only local VPN sinkhole.
 *
 * Only apps explicitly enabled by the user are routed via `addAllowedApplication`,
 * and only virtual DNS IP traffic (/32 for IPv4, /128 for IPv6) enters the TUN interface.
 * All regular HTTPS, video, gaming, VoIP, banking, and download traffic flows directly
 * over Wi-Fi / 5G so every non-ad feature works normally at full speed.
 */
class AdBlockVpnService : VpnService() {

    private val app by lazy { application as AdBlockerApp }
    private val serviceScope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
    private val mainHandler = Handler(Looper.getMainLooper())
    private val isLoopRunning = AtomicBoolean(false)
    private val writeLock = Any()

    private var vpnInterface: ParcelFileDescriptor? = null
    private var readerThread: Thread? = null
    private var workerPool: ExecutorService? = null
    private var engine: AdBlockEngine? = null
    private var resumeRunnable: Runnable? = null

    override fun onCreate() {
        super.onCreate()
        val cm = getSystemService(ConnectivityManager::class.java)
        engine = AdBlockEngine(
            vpnService = this,
            connectivityManager = cm,
            prefs = app.preferences,
            blocklists = app.blocklists,
            logStore = app.logStore,
            installedApps = app.installedApps,
            dnsCache = app.dnsCache
        )
    }

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        when (intent?.action) {
            ACTION_STOP -> {
                app.preferences.setShieldEnabled(false)
                stopVpn()
                return START_NOT_STICKY
            }
            ACTION_PAUSE_15M -> {
                pauseForMinutes(15)
                return START_STICKY
            }
            ACTION_RESUME -> {
                cancelScheduledResume()
                app.preferences.setPauseUntilMs(0L)
                app.dnsCache.clear()
                updateNotification()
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
        val selected = app.preferences.current.selectedPackages
        if (selected.isEmpty()) {
            app.vpnError.value = "Select at least one app to protect."
            app.preferences.setShieldEnabled(false)
            stopVpn()
            return
        }

        // Move to foreground promptly to satisfy Android 14/15/16 FGS limits
        val initialNotification = buildNotification(selected.size, app.preferences.current.pauseUntilMs)
        startForegroundCompat(initialNotification)

        val builder = Builder()
            .setSession("My Ad Blocker")
            .setMtu(1500)
            .addAddress(VPN_ADDR_V4, 30)
            .addDnsServer(VPN_DNS_V4)
            .addRoute(VPN_DNS_V4, 32)

        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
            builder.setMetered(false)
        }

        // Add IPv6 virtual DNS route so IPv6-capable apps on Jio/Airtel 5G also filter cleanly
        runCatching {
            builder
                .addAddress(VPN_ADDR_V6, 126)
                .addDnsServer(VPN_DNS_V6)
                .addRoute(VPN_DNS_V6, 128)
        }

        var addedCount = 0
        for (pkg in selected) {
            if (pkg == packageName) continue
            try {
                builder.addAllowedApplication(pkg)
                addedCount++
            } catch (_: PackageManager.NameNotFoundException) {
                // App was uninstalled — skip gracefully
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
            app.vpnError.value = "Could not start Ad Shield: ${e.message ?: "VPN permission denied"}"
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

        // Stop previous reader cleanly before swapping tunnel
        stopReaderLoop()
        runCatching { vpnInterface?.close() }

        vpnInterface = newInterface
        app.vpnError.value = null
        app.vpnProtectedCount.value = addedCount
        app.vpnRunning.value = true

        updateNotification()
        startReaderLoop(newInterface)
    }

    private fun startReaderLoop(tun: ParcelFileDescriptor) {
        isLoopRunning.set(true)
        val pool = Executors.newFixedThreadPool(MAX_DNS_WORKERS)
        workerPool = pool

        readerThread = Thread({
            val input = FileInputStream(tun.fileDescriptor)
            val output = FileOutputStream(tun.fileDescriptor)
            val packetBuffer = ByteArray(32767)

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
                            // Immediately reset DNS-over-TCP so apps fall back to UDP instantaneously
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
        updateNotification()

        val runnable = Runnable {
            if (app.preferences.current.shieldEnabled) {
                app.preferences.setPauseUntilMs(0L)
                app.dnsCache.clear()
                updateNotification()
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
        runCatching { vpnInterface?.close() }
        vpnInterface = null
        app.vpnRunning.value = false
        app.vpnProtectedCount.value = 0
        stopForeground(STOP_FOREGROUND_REMOVE)
        stopSelf()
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

    private fun updateNotification() {
        val manager = getSystemService(NotificationManager::class.java) ?: return
        val count = app.vpnProtectedCount.value
        val pauseUntil = app.preferences.current.pauseUntilMs
        manager.notify(NOTIFICATION_ID, buildNotification(count, pauseUntil))
    }

    private fun buildNotification(protectedCount: Int, pauseUntilMs: Long): Notification {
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

        val now = System.currentTimeMillis()
        val isPaused = pauseUntilMs > now

        val builder = NotificationCompat.Builder(this, AdBlockerApp.CHANNEL_VPN_STATUS)
            .setSmallIcon(R.drawable.ic_shield_tile)
            .setOngoing(true)
            .setOnlyAlertOnce(true)
            .setContentIntent(openIntent)
            .setPriority(NotificationCompat.PRIORITY_LOW)

        if (isPaused) {
            val formatted = SimpleDateFormat("HH:mm", Locale.getDefault()).format(Date(pauseUntilMs))
            val resumeIntent = PendingIntent.getService(
                this,
                2,
                Intent(this, AdBlockVpnService::class.java).apply { action = ACTION_RESUME },
                PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE
            )
            builder
                .setContentTitle("Ad Shield paused until $formatted")
                .setContentText("Ads temporarily allowed on $protectedCount apps")
                .addAction(0, "Resume", resumeIntent)
                .addAction(0, "Stop", stopIntent)
        } else {
            val pauseIntent = PendingIntent.getService(
                this,
                3,
                Intent(this, AdBlockVpnService::class.java).apply { action = ACTION_PAUSE_15M },
                PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE
            )
            val appWord = if (protectedCount == 1) "app" else "apps"
            builder
                .setContentTitle("Ad Shield active • $protectedCount $appWord")
                .setContentText("Blocking ads only — all other features run directly")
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
        private const val MAX_DNS_WORKERS = 16
    }
}
