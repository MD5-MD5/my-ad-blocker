package com.myapps.adblocker.data

import android.content.Context
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.withContext
import java.io.BufferedReader
import java.io.File
import java.io.InputStreamReader
import java.net.HttpURLConnection
import java.net.URL

data class BlocklistStatus(
    val id: String,
    val domainCount: Int,
    val updatedAtMs: Long,
    val isDownloaded: Boolean
)

class BlocklistRepository(
    private val context: Context,
    private val prefs: AppPreferences
) {
    private val listsDir = File(context.applicationContext.filesDir, "blocklists").apply { mkdirs() }

    private val _matcher = MutableStateFlow(DomainMatcher())
    val matcher: StateFlow<DomainMatcher> = _matcher.asStateFlow()

    private val _bundledCount = MutableStateFlow(0)
    val bundledCount: StateFlow<Int> = _bundledCount.asStateFlow()

    private val _listStatuses = MutableStateFlow<Map<String, BlocklistStatus>>(emptyMap())
    val listStatuses: StateFlow<Map<String, BlocklistStatus>> = _listStatuses.asStateFlow()

    init {
        refreshListStatuses()
    }

    private fun listFile(id: String): File = File(listsDir, "$id.txt")

    fun refreshListStatuses() {
        val statuses = COMMUNITY_BLOCKLISTS.associate { meta ->
            val file = listFile(meta.id)
            meta.id to BlocklistStatus(
                id = meta.id,
                domainCount = prefs.getListDomainCount(meta.id),
                updatedAtMs = prefs.getListUpdatedAt(meta.id),
                isDownloaded = file.exists() && file.length() > 0
            )
        }
        _listStatuses.value = statuses
    }

    suspend fun reloadMatcher(): DomainMatcher = withContext(Dispatchers.IO) {
        val settings = prefs.current
        val blocked = HashSet<String>(4096)
        val safeAllow = HashSet<String>(128)
        val exceptions = HashSet<String>(128)

        // Built-in safe allowlist protects essential login, push, payment, and deep-link domains
        runCatching {
            context.assets.open("default_allow_domains.txt").use { input ->
                BufferedReader(InputStreamReader(input)).forEachLine { line ->
                    DomainMatcher.parseFilterLine(line)?.let { (domain, _) ->
                        safeAllow.add(domain)
                    }
                }
            }
        }

        // Bundled curated mobile ad list
        var bundled = 0
        runCatching {
            context.assets.open("default_ad_domains.txt").use { input ->
                BufferedReader(InputStreamReader(input)).forEachLine { line ->
                    DomainMatcher.parseFilterLine(line)?.let { (domain, isExc) ->
                        if (!isExc) {
                            if (settings.bundledListEnabled) {
                                blocked.add(domain)
                            }
                            bundled++
                        }
                    }
                }
            }
        }
        _bundledCount.value = bundled

        // Enabled remote lists cached on disk
        for (listId in settings.enabledRemoteLists) {
            val file = listFile(listId)
            if (!file.exists()) continue
            runCatching {
                file.bufferedReader().useLines { lines ->
                    lines.forEach { raw ->
                        val isExc = raw.startsWith("!")
                        val domain = if (isExc) raw.substring(1) else raw
                        if (domain.isNotEmpty()) {
                            if (isExc) exceptions.add(domain) else blocked.add(domain)
                        }
                    }
                }
            }
        }

        val built = DomainMatcher(
            userAllow = settings.userAllowDomains,
            userBlock = settings.userBlockDomains,
            safeAllow = safeAllow,
            blockedDomains = blocked,
            listExceptions = exceptions
        )
        _matcher.value = built
        built
    }

    /**
     * Downloads and normalizes a community blocklist directly into internal storage.
     * Streaming parsing keeps memory usage low even for large lists.
     */
    suspend fun updateRemoteList(meta: RemoteBlocklistMeta): Result<Int> = withContext(Dispatchers.IO) {
        runCatching {
            val conn = (URL(meta.url).openConnection() as HttpURLConnection).apply {
                requestMethod = "GET"
                connectTimeout = 15_000
                readTimeout = 25_000
                instanceFollowRedirects = true
                setRequestProperty("User-Agent", "MyAdBlocker-Android/1.0")
            }

            try {
                val code = conn.responseCode
                if (code !in 200..299) {
                    throw IllegalStateException("HTTP $code from ${meta.name}")
                }

                val seenBlock = HashSet<String>(16_384)
                val seenExc = HashSet<String>(256)

                conn.inputStream.bufferedReader().useLines { lines ->
                    lines.forEach { line ->
                        val parsed = DomainMatcher.parseFilterLine(line) ?: return@forEach
                        val (domain, isException) = parsed
                        if (isException) seenExc.add(domain) else seenBlock.add(domain)
                    }
                }

                val tmpFile = File(listsDir, "${meta.id}.tmp")
                val targetFile = listFile(meta.id)
                tmpFile.bufferedWriter().use { writer ->
                    for (exc in seenExc) {
                        writer.write("!$exc\n")
                    }
                    for (d in seenBlock) {
                        writer.write("$d\n")
                    }
                }
                if (targetFile.exists()) targetFile.delete()
                if (!tmpFile.renameTo(targetFile)) {
                    tmpFile.copyTo(targetFile, overwrite = true)
                    tmpFile.delete()
                }

                prefs.saveListMeta(meta.id, System.currentTimeMillis(), seenBlock.size)
                refreshListStatuses()
                seenBlock.size
            } finally {
                conn.disconnect()
            }
        }
    }

    suspend fun updateAllEnabledLists(): Map<String, Result<Int>> {
        val enabledIds = prefs.current.enabledRemoteLists
        val targets = COMMUNITY_BLOCKLISTS.filter { it.id in enabledIds }
        val results = mutableMapOf<String, Result<Int>>()
        for (meta in targets) {
            results[meta.id] = updateRemoteList(meta)
        }
        reloadMatcher()
        return results
    }
}
