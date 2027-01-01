package com.myapps.adblocker.data

import android.content.Context
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import java.time.LocalDate
import java.util.ArrayDeque
import java.util.concurrent.atomic.AtomicLong

data class DnsLogEntry(
    val id: Long,
    val timestampMs: Long,
    val domain: String,
    val queryType: String,
    val decision: DomainMatcher.Decision,
    val packageName: String?,
    val appLabel: String?
)

data class DnsStats(
    val blockedToday: Long = 0L,
    val allowedToday: Long = 0L,
    val perAppBlocked: Map<String, Long> = emptyMap()
)

class DnsLogStore(context: Context) {

    private val prefs = context.applicationContext.getSharedPreferences("adblocker_stats", Context.MODE_PRIVATE)
    private val nextId = AtomicLong(1L)
    private val lock = Any()
    private val entries = ArrayDeque<DnsLogEntry>(MAX_ENTRIES)

    private var currentDay: String = LocalDate.now().toString()
    private var blockedToday: Long = 0L
    private var allowedToday: Long = 0L
    private val perAppBlocked = mutableMapOf<String, Long>()
    private var lastPersistMs: Long = 0L
    private var lastUiEmitMs: Long = 0L
    @Volatile
    var isUiActive: Boolean = false
        set(value) {
            field = value
            if (value) {
                flushUiSnapshot()
            } else {
                flushStatsToDisk()
            }
        }

    private val _logs = MutableStateFlow<List<DnsLogEntry>>(emptyList())
    val logs: StateFlow<List<DnsLogEntry>> = _logs.asStateFlow()

    private val _stats = MutableStateFlow(DnsStats())
    val stats: StateFlow<DnsStats> = _stats.asStateFlow()

    init {
        val savedDay = prefs.getString("day", null)
        if (savedDay == currentDay) {
            blockedToday = prefs.getLong("blocked_today", 0L)
            allowedToday = prefs.getLong("allowed_today", 0L)
        }
        _stats.value = DnsStats(blockedToday, allowedToday, emptyMap())
    }

    fun record(
        domain: String,
        queryType: String,
        decision: DomainMatcher.Decision,
        packageName: String?,
        appLabel: String?
    ) {
        val now = System.currentTimeMillis()
        val entry = DnsLogEntry(
            id = nextId.getAndIncrement(),
            timestampMs = now,
            domain = domain,
            queryType = queryType,
            decision = decision,
            packageName = packageName,
            appLabel = appLabel
        )

        var snapshotLogs: List<DnsLogEntry>? = null
        var snapshotStats: DnsStats? = null
        var shouldPersist = false
        val daySnapshot: String
        val bSnapshot: Long
        val aSnapshot: Long

        synchronized(lock) {
            val today = LocalDate.now().toString()
            if (today != currentDay) {
                currentDay = today
                blockedToday = 0L
                allowedToday = 0L
                perAppBlocked.clear()
                shouldPersist = true
            }

            if (decision == DomainMatcher.Decision.BLOCKED) {
                blockedToday++
                if (!packageName.isNullOrEmpty()) {
                    perAppBlocked[packageName] = (perAppBlocked[packageName] ?: 0L) + 1L
                }
            } else {
                allowedToday++
            }

            entries.addFirst(entry)
            while (entries.size > MAX_ENTRIES) {
                entries.removeLast()
            }

            // Battery optimization: avoid copying 500-entry list & map when UI is closed/screen off
            if (isUiActive && now - lastUiEmitMs >= UI_THROTTLE_MS) {
                lastUiEmitMs = now
                snapshotLogs = entries.toList()
                snapshotStats = DnsStats(
                    blockedToday = blockedToday,
                    allowedToday = allowedToday,
                    perAppBlocked = perAppBlocked.toMap()
                )
            }

            if (shouldPersist || now - lastPersistMs >= PERSIST_INTERVAL_MS) {
                lastPersistMs = now
                shouldPersist = true
            }
            daySnapshot = currentDay
            bSnapshot = blockedToday
            aSnapshot = allowedToday
        }

        snapshotLogs?.let { _logs.value = it }
        snapshotStats?.let { _stats.value = it }

        if (shouldPersist) {
            prefs.edit()
                .putString("day", daySnapshot)
                .putLong("blocked_today", bSnapshot)
                .putLong("allowed_today", aSnapshot)
                .apply()
        }
    }

    fun flushUiSnapshot() {
        val logsCopy: List<DnsLogEntry>
        val statsCopy: DnsStats
        synchronized(lock) {
            lastUiEmitMs = System.currentTimeMillis()
            logsCopy = entries.toList()
            statsCopy = DnsStats(
                blockedToday = blockedToday,
                allowedToday = allowedToday,
                perAppBlocked = perAppBlocked.toMap()
            )
        }
        _logs.value = logsCopy
        _stats.value = statsCopy
    }

    fun flushStatsToDisk() {
        val daySnapshot: String
        val bSnapshot: Long
        val aSnapshot: Long
        synchronized(lock) {
            lastPersistMs = System.currentTimeMillis()
            daySnapshot = currentDay
            bSnapshot = blockedToday
            aSnapshot = allowedToday
        }
        prefs.edit()
            .putString("day", daySnapshot)
            .putLong("blocked_today", bSnapshot)
            .putLong("allowed_today", aSnapshot)
            .apply()
    }

    fun clearLogs() {
        synchronized(lock) {
            entries.clear()
        }
        _logs.value = emptyList()
    }

    fun resetTodayStats() {
        synchronized(lock) {
            currentDay = LocalDate.now().toString()
            blockedToday = 0L
            allowedToday = 0L
            perAppBlocked.clear()
        }
        _stats.value = DnsStats()
        prefs.edit()
            .putString("day", currentDay)
            .putLong("blocked_today", 0L)
            .putLong("allowed_today", 0L)
            .apply()
    }

    companion object {
        private const val MAX_ENTRIES = 500
        private const val UI_THROTTLE_MS = 200L
        private const val PERSIST_INTERVAL_MS = 60_000L
    }
}
