package com.moying.app

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class DefaultSourceFeedTest {
    @Test fun automaticChecksRespectSuccessRetryAndClockRollback() {
        val now = 100_000_000L
        val sixHours = 6 * 60 * 60_000L
        val retry = 15 * 60_000L
        assertTrue(shouldCheckFeed(now, 0, 0))
        assertFalse(shouldCheckFeed(now, now - sixHours + 1, now - sixHours + 1))
        assertTrue(shouldCheckFeed(now, now - sixHours, now - sixHours))
        assertFalse(shouldCheckFeed(now, now - sixHours, now - retry + 1))
        assertTrue(shouldCheckFeed(now, 0, now - retry))
        assertTrue(shouldCheckFeed(now, now + 1, now + 1))
    }

    @Test fun relativeRulesStayOnTheSecureSubscriptionHost() {
        val base = "https://xh.159e.cn/vip.json"
        assertEquals("https://xh.159e.cn/lib/pkys.json", defaultSiteAddress("./lib/pkys.json", base, rule = true))
        assertEquals("https://xh.159e.cn/lib/live.txt", defaultSiteAddress("./lib/live.txt", base))
        val cms = "https://caiji.xgzyapi.com/api.php/provide/vod/?ac=list"
        assertEquals(cms, defaultSiteAddress(cms, base))
        for (unsafe in listOf("//other.example/r.json", "http://xh.159e.cn/r.json", "./lib/spider.jar")) {
            assertNull(unsafe, defaultSiteAddress(unsafe, base, rule = true))
        }
        for (unsafe in listOf("file:///data/test", "http://127.0.0.1/feed", "http://router.local/vod",
            "https://user@site.example/vod", "https://site.example:8080/vod")) {
            assertNull(unsafe, defaultSiteAddress(unsafe, base))
        }
    }

    @Test fun mergedSitesPreserveManualIdentityOrderAndDeletions() {
        val first = TvBoxSource("xh-a", "默认甲", "https://a.example/vod/?ac=list")
        val removed = TvBoxSource("xh-b", "已删除", "https://b.example/vod/")
        val added = TvBoxSource("xh-c", "新增", "https://c.example/vod")
        val manual = TvBoxSource("import:a", "自定义甲", "https://a.example/vod")
        val custom = TvBoxSource("import:d", "自定义丁", "https://d.example/vod")
        val merged = mergeDefaultSites(
            listOf(first, removed, added), listOf(custom, manual), setOf("https://b.example/vod"),
        ) { it.substringBefore('?').trimEnd('/') }
        assertEquals(listOf(manual, added, custom), merged)
    }
}
