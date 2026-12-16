package com.moying.app

import java.io.IOException
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.runBlocking
import org.junit.Assert.*
import org.junit.Test

class DanmakuMatchingTest {
    private fun candidate(id: String, title: String, episode: String, server: String = "https://a.example") =
        DanmakuEpisodeCandidate(id, title, episode, server = server)
    private val item = DanmakuItem(2_000, DanmakuMode.SCROLL, -1, "弹幕")

    @Test fun labelsDoNotConfusePlatformsYearsAndSeasonNumbers() {
        val samples = mapOf(
            "【bilibili1】 第8集" to 8, "【qq】 三体_01" to 1, "S02E08" to 8,
            "第二季 第十二话" to 12, "【优酷】2024-03-05 第6期" to 6, "3体 第2集" to 2,
            "第１２０集" to 120, "EP.09" to 9, "第十二集" to 12,
        )
        for ((label, expected) in samples) assertEquals(label, expected, DanmakuMatching.episodeNumber(label))
        for (label in listOf("彩蛋1", "第1集预告", "花絮_2", "2024-11-01", "电影 2023", "【bilibili1】 正片", "第二季")) {
            assertNull(label, DanmakuMatching.episodeNumber(label))
        }
    }

    @Test fun originalSeriesAndPublishedEpisodeBeatSequelAndListPosition() {
        val target = DanmakuMatching.target("中国奇谭", 1, "第8集", "2023", 0)
        val choices = listOf(
            candidate("1", "中国奇谭2(2026)【动漫】from 360", "【bilibili1】 第8集"),
            candidate("2", "中国奇谭(2023)【动漫】from 360", "【bilibili1】 第1集"),
            candidate("3", "中国奇谭(2023)【动漫】from 360", "【bilibili1】 第8集"),
        )
        val ranked = DanmakuMatching.rank(choices, target)
        assertEquals("3", ranked.first().episodeId)
        assertEquals(1, ranked.count { it.autoMatch })
        assertEquals(3, ranked.size)
    }

    @Test fun sameEpisodeDifferentYearsAndExtrasAreManualOnly() {
        val target = DanmakuTarget("庆余年", 1, "2019", 2_700_000)
        val choices = listOf(
            candidate("1", "庆余年 第二季(2024)【国产剧】from tencent", "【qq】 庆余年第二季_01"),
            candidate("2", "庆余年 第一季(2019)【国产剧】from tencent", "【qq】 庆余年_01"),
            candidate("3", "庆余年(2024)【电视剧】from 360", "第1集"),
            candidate("4", "庆余年第一季 特别版(2024)【电视剧】from 360", "第1集"),
            candidate("5", "庆余年(2019)【电视剧】from 360", "【qiyi】 第1集"),
            candidate("6", "庆余年", "彩蛋1").copy(episodeNumber = 1),
            candidate("7", "庆余年", "第1集").copy(durationMs = 50_000),
        )
        val ranked = DanmakuMatching.rank(choices, target)
        assertEquals(listOf("5", "2"), ranked.filter { it.autoMatch }.map { it.episodeId })
    }

    @Test fun explicitSeasonSurvivesAndUnknownSeasonCannotOverrideIt() {
        val target = DanmakuTarget("剧名 第二季", 8)
        val choices = listOf(
            candidate("1", "剧名 第一季", "第8集"), candidate("2", "剧名", "第8集"),
            candidate("3", "剧名", "S02E08"), candidate("4", "剧名2", "第8集"),
        )
        assertEquals(setOf("3", "4"), DanmakuMatching.rank(choices, target).filter { it.autoMatch }.map { it.episodeId }.toSet())
    }

    @Test fun customIdsAreScopedAndFastFailureFallsBackAcrossSources() = runBlocking {
        val a = candidate("7", "影片", "正片")
        val b = a.copy(server = "https://b.example")
        val ranked = DanmakuMatching.rank(listOf(a, a, b), DanmakuTarget("影片", 1))
        val tried = mutableListOf<String>()
        val loaded = DanmakuMatching.loadBest(ranked, 0) {
            tried += it.server
            if (it.server == a.server) throw IOException("offline")
            DanmakuTrack("影片", "自定义 2", listOf(item))
        }
        assertEquals(listOf(a.server, b.server), tried)
        assertEquals("自定义 2", loaded?.sourceLabel)
    }

    @Test fun fifthCandidateCanWinAfterEmptyAndMismatchedResponses() = runBlocking {
        val ranked = DanmakuMatching.rank((1..6).map { candidate("$it", "剧名", "第1集") }, DanmakuTarget("剧名", 1))
        val result = DanmakuMatching.loadBest(ranked, 2_700_000) {
            when (it.episodeId) {
                "1", "2" -> DanmakuTrack("", "", emptyList())
                "3", "4" -> DanmakuTrack("", "", listOf(item), 150_000)
                else -> DanmakuTrack(it.episodeId, "", listOf(item), 2_710_000)
            }
        }
        assertEquals("5", result?.title)
    }

    @Test fun noBlindFallbackOrRetriesAfterCancellation() = runBlocking {
        val list = listOf(candidate("x", "影片", "第3集"))
        val mismatch = DanmakuMatching.rank(list, DanmakuTarget("影片", 1))
        assertNull(DanmakuMatching.loadBest(mismatch, 0) { error("must not load a different episode") })
        val ok = DanmakuMatching.rank(list, DanmakuTarget("影片", 3))
        try {
            DanmakuMatching.loadBest(ok, 0) { throw CancellationException() }
            fail("cancellation lost")
        } catch (_: CancellationException) { }
    }

    @Test fun validateAndNormalizeMultiSourceWithoutOptingInOrSharingTokens() {
        assertFalse(DanmakuConfig().includeCustomInAuto)
        assertEquals(listOf("https://a.example/path", "https://b.example"), DanmakuServers.addresses(
            " https://a.example/path/\r\nhttps://a.example/path/api/v2\nhttps://b.example/\n"
        ))
        assertTrue(DanmakuServers.direct("https://cdn.example/ep.xml"))
        assertFalse(DanmakuServers.direct("https://a.example\nhttps://cdn.example/ep.xml"))
        assertThrows(IllegalArgumentException::class.java) { DanmakuServers.addresses("file:///tmp/file") }
        assertThrows(IllegalArgumentException::class.java) { DanmakuServers.addresses("https://cdn.example/ep.xml") }
        assertThrows(IllegalArgumentException::class.java) { DanmakuServers.addresses((0..6).joinToString("\n") { "https://s$it.example" }) }
        val url = "https://v.youku.com/v_show/id_Abc123==.html"
        assertEquals(url, DanmakuServers.platformPage("$url?share=foo#frag"))
        assertEquals("https://www.mgtv.com/b/1/2.html", DanmakuServers.platformPage("https://www.mgtv.com/b/1/2.html"))
        assertNull(DanmakuServers.platformPage("https://v.youku.com.example/v_show/id_a.html"))
        assertNull(DanmakuServers.platformPage("https://www.mgtv.com/b/clip.m3u8"))
    }
}
