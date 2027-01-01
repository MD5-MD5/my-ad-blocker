package com.myapps.adblocker

import com.myapps.adblocker.data.DomainMatcher
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

class DomainMatcherTest {

    @Test
    fun `matches exact and parent subdomains`() {
        val matcher = DomainMatcher(
            blockedDomains = setOf("doubleclick.net", "ads.inmobi.com")
        )
        assertEquals(DomainMatcher.Decision.BLOCKED, matcher.evaluate("doubleclick.net"))
        assertEquals(DomainMatcher.Decision.BLOCKED, matcher.evaluate("googleads.g.doubleclick.net"))
        assertEquals(DomainMatcher.Decision.BLOCKED, matcher.evaluate("ADS.INMOBI.COM."))
        assertEquals(DomainMatcher.Decision.ALLOWED, matcher.evaluate("inmobi.com"))
        assertEquals(DomainMatcher.Decision.ALLOWED, matcher.evaluate("notdoubleclick.net"))
    }

    @Test
    fun `precedence respects user allow over user block and safe allow`() {
        val matcher = DomainMatcher(
            userAllow = setOf("allowed.doubleclick.net"),
            userBlock = setOf("custom-block.example.com", "graph.facebook.com"),
            safeAllow = setOf("graph.facebook.com"),
            blockedDomains = setOf("doubleclick.net", "tracker.example.org"),
            listExceptions = setOf("tracker.example.org")
        )
        assertEquals(DomainMatcher.Decision.USER_ALLOWED, matcher.evaluate("allowed.doubleclick.net"))
        assertEquals(DomainMatcher.Decision.USER_ALLOWED, matcher.evaluate("sub.allowed.doubleclick.net"))
        assertEquals(DomainMatcher.Decision.BLOCKED, matcher.evaluate("other.doubleclick.net"))
        assertEquals(DomainMatcher.Decision.BLOCKED, matcher.evaluate("graph.facebook.com"))
        assertEquals(DomainMatcher.Decision.SAFE_ALLOWED, matcher.evaluate("tracker.example.org"))
        assertEquals(DomainMatcher.Decision.BLOCKED, matcher.evaluate("custom-block.example.com"))
    }

    @Test
    fun `parses hosts plain domain and adblock rules`() {
        assertEquals("ads.example.com" to false, DomainMatcher.parseFilterLine("0.0.0.0 ads.example.com # comment"))
        assertEquals("track.example.com" to false, DomainMatcher.parseFilterLine("127.0.0.1\ttrack.example.com"))
        assertEquals("plain.example.com" to false, DomainMatcher.parseFilterLine("*.plain.example.com"))
        assertEquals("adblock.example.com" to false, DomainMatcher.parseFilterLine("||adblock.example.com^"))
        assertEquals("safe.example.com" to true, DomainMatcher.parseFilterLine("@@||safe.example.com^"))
        assertNull(DomainMatcher.parseFilterLine("# comment line"))
        assertNull(DomainMatcher.parseFilterLine("! adblock comment"))
        assertNull(DomainMatcher.parseFilterLine("0.0.0.0 localhost"))
        assertNull(DomainMatcher.parseFilterLine("example.com##.banner"))
        assertNull(DomainMatcher.parseFilterLine("youtube.com#@#.ytd-ad"))
        assertNull(DomainMatcher.parseFilterLine("reddit.com#?#.promoted"))
    }

    @Test
    fun `strict app ad domains match Meta Audience Network and respect user allow`() {
        val matcher = DomainMatcher(
            userAllow = setOf("scontent.xx.fbcdn.net"),
            safeAllow = setOf("graph.facebook.com")
        )
        assertEquals(DomainMatcher.Decision.SAFE_ALLOWED, matcher.evaluateNormalized("graph.facebook.com"))
        assertEquals(true, matcher.isStrictAppAdDomain("graph.facebook.com"))
        assertEquals(true, matcher.isStrictAppAdDomain("video.xx.fbcdn.net"))
        assertEquals(true, matcher.isStrictAppAdDomain("eu1-spiky.clevertap-prod.com"))
        assertEquals(true, matcher.isStrictAppAdDomain("tracking.olx.in"))
        assertEquals(false, matcher.isStrictAppAdDomain("scontent.xx.fbcdn.net")) // overridden by userAllow
        assertEquals(false, matcher.isStrictAppAdDomain("api.olx.in"))
    }
}
