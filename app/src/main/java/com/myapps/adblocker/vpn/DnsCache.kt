package com.myapps.adblocker.vpn

/**
 * Small bounded LRU cache for allowed DNS responses respecting upstream TTL.
 */
class DnsCache(private val maxEntries: Int = 1024) {

    private data class Entry(val response: ByteArray, val expiresAtMs: Long)

    private val map = object : LinkedHashMap<String, Entry>(maxEntries + 1, 0.75f, true) {
        override fun removeEldestEntry(eldest: MutableMap.MutableEntry<String, Entry>?): Boolean {
            return size > maxEntries
        }
    }

    @Synchronized
    fun get(domain: String, qType: Int, txId: Int, nowMs: Long = System.currentTimeMillis()): ByteArray? {
        val key = "$qType:$domain"
        val entry = map[key] ?: return null
        if (entry.expiresAtMs <= nowMs) {
            map.remove(key)
            return null
        }
        return DnsCodec.withTransactionId(entry.response, txId)
    }

    @Synchronized
    fun put(domain: String, qType: Int, response: ByteArray, ttlSeconds: Int, nowMs: Long = System.currentTimeMillis()) {
        if (ttlSeconds <= 0) return
        val key = "$qType:$domain"
        map[key] = Entry(response.copyOf(), nowMs + ttlSeconds * 1000L)
    }

    @Synchronized
    fun clear() {
        map.clear()
    }
}
