package com.moying.app

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class PlaybackAndCacheLogicTest {

    @Test
    fun contentCacheKey_stripsQueryTokensAndDistinguishesIdentity() {
        val rootA = ContentCacheKey.root("m1", "r1", 1)
        val rootB = ContentCacheKey.root("m1", "r1", 2)
        assertNotEquals(rootA, rootB)
        assertTrue(rootA.startsWith("c2-"))

        val child1 = ContentCacheKey.child(rootA, "https://cdn.example.com/hls/seg01.ts?token=abc&exp=100")
        val child2 = ContentCacheKey.child(rootA, "https://cdn.example.com/hls/seg01.ts?token=xyz&exp=999")
        val child3 = ContentCacheKey.child(rootA, "https://cdn.example.com/hls/seg02.ts?token=abc")
        assertEquals(child1, child2)
        assertNotEquals(child1, child3)

        assertTrue(ContentCacheKey.isLegacyId("a".repeat(64)))
        assertFalse(ContentCacheKey.isLegacyId(rootA))
    }

    @Test
    fun matchRouteEpisode_matchesPublishedNumbersAndSkipsPreviews() {
        val current = Episode(number = 3, name = "第03集", url = "https://a.example/3.m3u8")
        val targetRoute = PlaybackRoute(
            id = "route-b",
            name = "备用线路",
            episodes = listOf(
                Episode(number = 1, name = "第03集 预告", url = "https://b.example/p3.m3u8"),
                Episode(number = 2, name = "EP3: 标题", url = "https://b.example/3.m3u8"),
                Episode(number = 3, name = "EP4", url = "https://b.example/4.m3u8"),
            ),
        )
        val matched = matchRouteEpisode(current, listOf(targetRoute))
        assertNotNull(matched)
        assertEquals(2, matched!!.episode.number)
        assertEquals("https://b.example/3.m3u8", matched.episode.url)

        val previewOnly = Episode(number = 1, name = "第03集 预告", url = "https://a.example/p3.m3u8")
        val exactPreview = matchRouteEpisode(previewOnly, listOf(targetRoute))
        assertNotNull(exactPreview)
        assertEquals(1, exactPreview!!.episode.number)

        val missing = Episode(number = 99, name = "第99集", url = "https://a.example/99.m3u8")
        assertNull(matchRouteEpisode(missing, listOf(targetRoute)))
    }

    @Test
    fun playerHelpers_scaleModeCycleAndNearEpisodeEnd() {
        var mode = VideoScaleMode.FIT
        repeat(VideoScaleMode.entries.size) { mode = mode.next() }
        assertEquals(VideoScaleMode.FIT, mode)

        assertFalse(isNearEpisodeEnd(0L, 2_400_000L))
        assertFalse(isNearEpisodeEnd(1_000_000L, 2_400_000L))
        assertTrue(isNearEpisodeEnd(2_340_000L, 2_400_000L))
        assertFalse(isNearEpisodeEnd(2_400_000L, 2_400_000L))
    }

    @Test
    fun introHlsPlaylist_choosesLowestBandwidthVariantAndParsesMediaPrefix() {
        val master = """
            #EXTM3U
            #EXT-X-STREAM-INF:BANDWIDTH=2400000
            high/index.m3u8
            #EXT-X-STREAM-INF:BANDWIDTH=800000
            low/index.m3u8
        """.trimIndent()
        val parsedMaster = IntroHlsPlaylist.parse("https://cdn.example.com/v/master.m3u8", master, 120_000_000L)
        assertTrue(parsedMaster is IntroHlsPlaylist.VariantPlaylist)
        assertEquals("https://cdn.example.com/v/low/index.m3u8", (parsedMaster as IntroHlsPlaylist.VariantPlaylist).url)

        val media = """
            #EXTM3U
            #EXT-X-TARGETDURATION:10
            #EXTINF:10.0,
            seg1.ts
            #EXTINF:10.0,
            seg2.ts
            #EXT-X-ENDLIST
        """.trimIndent()
        val parsedMedia = IntroHlsPlaylist.parse("https://cdn.example.com/v/low/index.m3u8", media, 15_000_000L)
        assertTrue(parsedMedia is IntroHlsPlaylist.MediaPrefix)
        val prefix = parsedMedia as IntroHlsPlaylist.MediaPrefix
        assertEquals(2, prefix.resources.size)
        assertEquals("https://cdn.example.com/v/low/seg1.ts", prefix.resources[0].url)
    }

    @Test
    fun cacheLimitTuning_normalizesOptionsAndAllocatesBalancedBudgets() {
        assertEquals(128, CacheLimitTuning.normalizeLimitMb(64))
        assertEquals(256, CacheLimitTuning.normalizeLimitMb(250))
        assertEquals(1024, CacheLimitTuning.normalizeLimitMb(900))
        assertEquals(2048, CacheLimitTuning.normalizeLimitMb(4096))

        assertEquals("128 MB", CacheLimitTuning.formatLimitLabel(128))
        assertEquals("512 MB", CacheLimitTuning.formatLimitLabel(512))
        assertEquals("1 GB", CacheLimitTuning.formatLimitLabel(1024))
        assertEquals("2 GB", CacheLimitTuning.formatLimitLabel(2048))

        CacheLimitTuning.OptionsMb.forEachIndexed { idx, mb ->
            assertEquals(idx, CacheLimitTuning.indexForLimitMb(mb))
            assertEquals(mb, CacheLimitTuning.limitMbForIndex(idx))
            val alloc = CacheLimitTuning.allocateCacheBudget(mb)
            assertEquals(mb.toLong() * 1024L * 1024L, alloc.totalMaxBytes)
            assertEquals(alloc.totalMaxBytes, alloc.playbackBudgetBytes + alloc.posterBudgetBytes)
            assertTrue(alloc.posterTrimTargetBytes in 1L until alloc.posterBudgetBytes)
        }
    }
}
