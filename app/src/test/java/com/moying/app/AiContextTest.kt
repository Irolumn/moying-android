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
        assertTrue(aiInstruction(true).contains("不主动透露"))
        assertTrue(aiInstruction(true).contains("主动询问后续剧情"))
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

    @Test fun momoPersonaAndMovieMetadataContextWorkAndRespectDevicePrivacy() {
        val film = movie("m1", "逃学战警").copy(
            year = "1995",
            region = "香港",
            genres = "喜剧 / 动作",
            director = "朱延平",
            cast = "吴奇隆, 金城武, 杨采妮",
            synopsis = "香港皇家警察蒜头与绰头卧底黄飞鸿中学保护江美丽。",
        )
        val meta = buildAiMovieMeta(film)
        val premise = buildAiMoviePremise(film)
        assertTrue(meta.contains("1995") && meta.contains("朱延平") && meta.contains("金城武"))
        assertTrue(premise.contains("蒜头") && premise.contains("黄飞鸿中学"))

        val scene = AiScene(film.title, null, 2_100_000L, 5_076_000L, "台词", meta, premise)
        val desc = scene.describe()
        assertTrue(desc.contains("影片资料：") && desc.contains("故事背景：") && desc.contains("当前字幕："))

        val deviceFilm = film.copy(id = "device:local1")
        assertEquals("", buildAiMovieMeta(deviceFilm))
        assertEquals("", buildAiMoviePremise(deviceFilm))

        val chatSys = aiInstruction(chat = true, webSearch = true)
        assertTrue(chatSys.contains("墨墨") && chatSys.contains("不主动透露") && chatSys.contains("web_search"))
        assertTrue(chatSys.contains("人格与行为设定") && chatSys.contains("这就是墨墨存在的意义"))
    }

    @Test fun bingHtmlParserExtractsCleanSnippetsAndDecodesEntities() {
        val html = """
            <ol id="b_results">
              <li class="b_algo">
                <h2><a href="https://movie.douban.com/subject/1302287/">逃学战警 (豆瓣)</a></h2>
                <div class="b_caption">
                  <cite>movie.douban.com</cite>
                  <p>1995年&ensp;&#0183;&ensp;朱延平执导，吴奇隆、金城武主演的&quot;校园卧底&quot;动作喜剧。</p>
                </div>
              </li>
              <li class="b_algo">
                <h2><a href="https://movie.douban.com/subject/1302287/">逃学战警 (豆瓣)</a></h2>
                <p>重复条目应去重。</p>
              </li>
            </ol>
        """.trimIndent()
        val parsed = AiWebSearch.parseBingHtml(html, limit = 5)
        assertEquals(1, parsed.size)
        assertEquals("逃学战警 (豆瓣)", parsed[0].title)
        assertEquals("movie.douban.com", parsed[0].source)
        assertTrue(parsed[0].snippet.contains("·") && parsed[0].snippet.contains("\"校园卧底\""))
        assertTrue(AiWebSearch.formatResultsForModel("逃学战警", parsed).contains("逃学战警 (豆瓣)"))
        assertTrue(AiWebSearch.formatResultsForModel("逃学战警", parsed).contains("主动问起后续"))
        assertTrue(AiWebSearch.formatResultsForModel("空结果", emptyList()).contains("暂未返回"))
    }

    @Test fun personaSanitizationAndCustomPromptInjectionAndSpoilerPolicy() {
        val fallback = sanitizeAiPersonaProfile("  \n\t  ", "   ")
        assertEquals(AI_DEFAULT_NAME, fallback.displayName)
        assertEquals("", fallback.customPrompt)
        assertFalse(fallback.isCustomized)

        // Saving verbatim default prompt normalizes back to built-in default (not customized)
        val sameAsDefault = sanitizeAiPersonaProfile(AI_DEFAULT_NAME, AI_DEFAULT_PERSONA_PROMPT)
        assertEquals("", sameAsDefault.customPrompt)
        assertFalse(sameAsDefault.isCustomized)

        // Multi-line custom prompt preserves paragraph structure while collapsing excess blank lines
        val custom = sanitizeAiPersonaProfile(
            "  毒舌老周\n\t超长名字测试超出上限  ",
            "## 设定\r\n\r\n\r\n说话像港片老影评人，\n爱拆解运镜和台词。",
        )
        assertEquals(AI_PERSONA_NAME_MAX, custom.displayName.length)
        assertTrue(custom.displayName.startsWith("毒舌老周"))
        assertTrue(custom.customPrompt.contains("## 设定\n\n说话像港片老影评人，\n爱拆解运镜和台词。"))
        assertTrue(custom.isCustomized)

        val capped = sanitizeAiPersonaProfile("阿明", "字".repeat(AI_PERSONA_PROMPT_MAX + 80))
        assertEquals(AI_PERSONA_PROMPT_MAX, capped.customPrompt.length)

        val watchingSys = aiInstruction(chat = true, webSearch = true, persona = custom)
        assertTrue(watchingSys.contains(custom.displayName))
        assertTrue(watchingSys.contains(custom.customPrompt))
        assertTrue(watchingSys.contains("默认不主动剧透"))
        assertTrue(watchingSys.contains("web_search"))

        // Renaming while keeping default personality substitutes display name across default spec
        val renamedDefault = sanitizeAiPersonaProfile("小影", "")
        val renamedSys = aiInstruction(chat = false, webSearch = false, persona = renamedDefault)
        assertTrue(renamedSys.contains("你叫小影"))
        assertTrue(renamedSys.contains("这就是小影存在的意义"))
        assertTrue(renamedSys.contains("当前未开启联网搜索工具"))
        assertFalse(AI_PERSONA_PREFS == AI_KEY_STORE)
    }
}
