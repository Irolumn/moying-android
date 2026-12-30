package com.moying.app

import org.junit.Assert.*
import org.junit.Test

class AiContextTest {
    private fun movie(id: String, title: String) = Movie(
        id, title, "电影", "2024", "大陆", "喜剧", "8", "已完结",
        "https://poster.invalid", "", "剧透内容", 14, 0L,
    )

    @Test fun historyIsRecentDeduplicatedAndLimitedToPublicMetadata() {
        val items = (0..10).associate { "$it" to movie("$it", "影片$it") } + mapOf(
            "11" to movie("11", "影片10（高清）"),
            "12" to movie("12", "https://example.invalid/a?token=hidden"),
            "13" to movie("13", "电视台").copy(status = "直播"),
            "device:14" to movie("device:14", "私人录像"),
        )
        val records = items.keys.mapIndexed { index, id -> WatchHistory(id, 5, 555, 999, index.toLong(), "hidden") }
        val recent = recentAiFilms(records, items::get)
        assertEquals(6, recent.size)
        assertEquals("《影片10（高清）》 2024 喜剧", recent.first())
        assertEquals("《影片5》 2024 喜剧", recent.last())
        assertFalse(recent.any { "hidden" in it || "555" in it || "剧透内容" in it || "私人" in it })
        assertTrue(recentAiFilms(records) { null }.isEmpty())
    }

    @Test fun slashDelimitedGenresRemainWhileAddressesFallBackToCategory() {
        val film = movie("bbb", "大雄兔").copy(year = "2008", genres = "喜剧 / 冒险", category = "动漫")
        val history = listOf(WatchHistory(film.id, 1, 165000, 596000, 1234))
        assertEquals("《大雄兔》 2008 喜剧、冒险", recentAiFilms(history) { film }.single())
        val bad = film.copy(genres = "https://invalid.example/secret?a=1")
        assertEquals("《大雄兔》 2008 动漫", recentAiFilms(history) { bad }.single())
    }

    @Test fun noHistoryStillAcceptsAQuestion() {
        assertEquals("观众：下饭喜剧", aiQuestion(" 下饭喜剧 ", emptyList(), null))
        assertTrue(aiQuestion("推荐", listOf("片名"), null).contains("片名"))
    }

    @Test fun sceneHasPublishedEpisodeClockAndCurrentCaptionOnly() {
        val scene = AiScene("大王别慌张", 14, 1_030_000, 1_232_000, "刚才的台词")
        val prompt = aiQuestion("怎么看", listOf("无关记录"), scene)
        assertTrue(prompt.contains("第 14 集 · 17:10 / 20:32"))
        assertTrue(prompt.contains("刚才的台词"))
        assertFalse(prompt.contains("无关记录"))
        assertEquals("1:02:03", scene.copy(episode = null, position = 3723000, duration = 0).label)
        assertTrue(aiInstruction(true).contains("绝不透露"))
    }

    @Test fun contextCannotCrossModesEpisodesTitlesOrRewinds() {
        val at = AiScene("明天", 3, 60_000, 0)
        val earlier = AiTurn("上一问", "上一答", at)
        val mixed = listOf(earlier, earlier.copy(scene = at.copy(episode = 4)),
            earlier.copy(scene = at.copy(title = "昨天")), earlier.copy(scene = at.copy(position = 61_000)),
            earlier.copy(scene = null))
        assertEquals(listOf(earlier), aiMemory(mixed, at))
        assertEquals(listOf(mixed.last()), aiMemory(mixed, null))
        assertEquals(4, aiMemory(List(7) { earlier }, at).size)
    }

    @Test fun titlesOnlyTriggerSearchableText() {
        assertEquals(listOf("甲", "乙"), recommendedTitles("《 甲 》和《乙》及《乙》《https://bad.invalid》"))
        assertTrue(recommendedTitles("没有片名").isEmpty())
    }

    @Test fun malformedKeysNeverBecomeHeadersOrBackups() {
        assertFalse(validAiKey("not an API key"))
        assertFalse(validAiKey("sk-" + "a".repeat(20) + "\nheader"))
        assertFalse(validAiKey("sk-" + "x".repeat(300)))
        assertFalse(AI_KEY_STORE in AppBackupCodec.SUPPORTED_STORES)
    }

    @Test fun actionableStatusMessages() {
        assertTrue(aiHttpProblem(401).hint.contains("密钥"))
        assertTrue(aiHttpProblem(402).hint.contains("余额"))
        assertTrue(aiHttpProblem(429).hint.contains("频繁"))
        assertTrue(aiHttpProblem(503).hint.contains("繁忙"))
    }

    @Test fun defaultDeepSeekHttpClientBypassesGlobalSourceProxy() {
        val client = createDefaultDeepSeekHttpClient()
        assertEquals(java.net.Proxy.NO_PROXY, client.proxy)
        assertFalse(client.followRedirects)
        assertFalse(client.followSslRedirects)
    }
}
