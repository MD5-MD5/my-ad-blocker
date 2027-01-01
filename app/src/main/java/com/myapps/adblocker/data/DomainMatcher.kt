package com.myapps.adblocker.data

import java.util.Locale

/**
 * Immutable, lock-free domain matcher supporting exact and parent-suffix matching.
 *
 * Precedence (highest to lowest):
 * 1. User custom allow rules
 * 2. User custom block rules
 * 3. Built-in safe allowlist (protects login, push, payments, connectivity)
 * 4. Enabled blocklists (bundled + downloaded)
 */
class DomainMatcher(
    private val userAllow: Set<String> = emptySet(),
    private val userBlock: Set<String> = emptySet(),
    private val safeAllow: Set<String> = emptySet(),
    private val blockedDomains: Set<String> = emptySet(),
    private val listExceptions: Set<String> = emptySet()
) {
    enum class Decision {
        BLOCKED,
        USER_ALLOWED,
        SAFE_ALLOWED,
        ALLOWED
    }

    val totalBlockCount: Int
        get() = blockedDomains.size + userBlock.size

    val totalAllowCount: Int
        get() = userAllow.size + safeAllow.size + listExceptions.size

    fun evaluate(rawDomain: String): Decision {
        val domain = normalizeDomain(rawDomain) ?: return Decision.ALLOWED
        return evaluateNormalized(domain)
    }

    /**
     * Fast path for pre-normalized lowercase DNS query names (avoids regex overhead per packet).
     */
    fun evaluateNormalized(domain: String): Decision {
        if (domain.isEmpty()) return Decision.ALLOWED
        if (matchesDomainOrParent(domain, userAllow)) return Decision.USER_ALLOWED
        if (matchesDomainOrParent(domain, userBlock)) return Decision.BLOCKED
        if (matchesDomainOrParent(domain, safeAllow)) return Decision.SAFE_ALLOWED
        if (matchesDomainOrParent(domain, listExceptions)) return Decision.SAFE_ALLOWED
        if (matchesDomainOrParent(domain, blockedDomains)) return Decision.BLOCKED
        return Decision.ALLOWED
    }

    /**
     * Checks whether a domain belongs to Meta Audience Network / aggressive promo trackers
     * when the user explicitly enables Strict Ad Mode for a specific app (e.g. OLX).
     */
    fun isStrictAppAdDomain(domain: String): Boolean {
        if (matchesDomainOrParent(domain, userAllow)) return false
        return matchesDomainOrParent(domain, STRICT_APP_AD_DOMAINS)
    }

    companion object {
        private val INVALID_IPS = setOf("0.0.0.0", "127.0.0.1", "::", "::1", "localhost", "localhost.localdomain")
        private val DOMAIN_REGEX = Regex("^[a-z0-9]([a-z0-9-]{0,61}[a-z0-9])?(\\.[a-z0-9]([a-z0-9-]{0,61}[a-z0-9])?)+$")
        val STRICT_APP_AD_DOMAINS = setOf(
            "graph.facebook.com",
            "web.facebook.com",
            "video.xx.fbcdn.net",
            "scontent.xx.fbcdn.net",
            "external.xx.fbcdn.net",
            "fbcdn.net",
            "clevertap-prod.com",
            "tracking.olx.in"
        )

        fun matchesDomainOrParent(domain: String, set: Set<String>): Boolean {
            if (set.isEmpty()) return false
            if (domain in set) return true
            var dot = domain.indexOf('.')
            while (dot != -1 && dot + 1 < domain.length) {
                val parent = domain.substring(dot + 1)
                if (parent in set) return true
                dot = domain.indexOf('.', dot + 1)
            }
            return false
        }

        fun normalizeDomain(raw: String): String? {
            var s = raw.trim().lowercase(Locale.ROOT)
            if (s.isEmpty()) return null
            if (s.startsWith("*.")) s = s.substring(2)
            if (s.startsWith(".")) s = s.substring(1)
            s = s.trimEnd('.')
            if (s.isEmpty() || s in INVALID_IPS) return null
            return if (DOMAIN_REGEX.matches(s)) s else null
        }

        /**
         * Parses a single line from hosts files, plain domain lists, wildcard lists,
         * or AdGuard/AdBlock DNS filter lists.
         *
         * Returns Pair(domain, isException) or null if the line is a comment/unsupported rule.
         */
        fun parseFilterLine(rawLine: String): Pair<String, Boolean>? {
            var line = rawLine.trim()
            if (line.isEmpty() || line.startsWith("#") || line.startsWith("!") || line.startsWith("[")) {
                return null
            }

            // Reject regex or cosmetic/element-hiding rules BEFORE stripping inline '#' comments
            if (line.startsWith("/") || line.contains("##") || line.contains("#@#") ||
                line.contains("#?#") || line.contains("#$#")
            ) {
                return null
            }

            // Strip inline comments for hosts/domain lines
            val hashIdx = line.indexOf('#')
            if (hashIdx >= 0) {
                line = line.substring(0, hashIdx).trim()
                if (line.isEmpty()) return null
            }

            // AdBlock exception rule: @@||example.com^
            if (line.startsWith("@@||")) {
                val body = line.substring(4).substringBefore('^').substringBefore('$').substringBefore('/')
                val domain = normalizeDomain(body) ?: return null
                return domain to true
            }

            // AdBlock block rule: ||example.com^
            if (line.startsWith("||")) {
                if (line.contains('$') && !line.contains("important")) {
                    // Ignore rules with restrictive modifiers we can't evaluate at DNS level
                    return null
                }
                val body = line.substring(2).substringBefore('^').substringBefore('$').substringBefore('/')
                if (body.contains('*')) return null
                val domain = normalizeDomain(body) ?: return null
                return domain to false
            }

            // Hosts file format: "0.0.0.0 example.com" or "127.0.0.1 example.com"
            val parts = line.split(Regex("\\s+"))
            val candidate = if (parts.size >= 2 && isHostSinkholeIp(parts[0])) {
                parts[1]
            } else if (parts.size == 1) {
                parts[0]
            } else {
                return null
            }

            val domain = normalizeDomain(candidate) ?: return null
            return domain to false
        }

        private fun isHostSinkholeIp(token: String): Boolean {
            return token == "0.0.0.0" || token == "127.0.0.1" || token == "::" || token == "::1"
        }
    }
}
