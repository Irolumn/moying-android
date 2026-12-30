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
        assertFalse(AI_MEMORY_PREFS == AI_KEY_STORE)
        assertFalse(AI_SESSIONS_PREFS == AI_KEY_STORE)
    }

    @Test fun rollingSummaryContinuesAfterWindowFillsAndLateSavesKeepNewerMessages() {
        var session = AiSessionState()
        val archived = mutableListOf<Long>()
        for (n in 1L..50L) {
            session = session.append(AiTurn("问$n", "答$n", number = n))
            val batch = session.pendingArchive()
            if (batch.isNotEmpty()) {
                archived.addAll(batch.map { it.number })
                session = session.withArchive(batch, "摘要$n")
            }
            assertEquals((1L..n).toList(), archived + aiMemory(session.turns, null, session.through).map { it.number })
        }
        assertEquals(16, session.turns.size)
        assertEquals(45L, session.through)
        val pending = session.append(AiTurn("51", "答", number = 51))
        val batch = pending.pendingArchive()
        val newer = pending.append(AiTurn("52", "答", number = 52))
        assertEquals(52L, newer.withArchive(batch, "新摘要").turns.last().number)
        assertEquals(batch, pending.withArchive(batch, "").pendingArchive())
    }

    @Test fun movieMemoriesAreScopedAndDoNotFillUnrelatedPrompts() {
        val turns = listOf(AiTurn("问", "答"), AiTurn("再问", "答"))
        val ops = listOf("狂飙", "繁花").map {
            buildFallbackMovieMemoryOp(emptyList(), it, "", turns)!!
        }
        val items = mergeAiMemoryOps(emptyList(), ops)
        assertEquals(setOf("狂飙", "繁花"), items.map { it.movieTitle }.toSet())
        assertTrue(retrieveRelevantMemories(items, "他在干嘛", "大王别慌张").isEmpty())
        assertEquals("繁花", retrieveRelevantMemories(items, "繁花怎么样").single().movieTitle)
        val removed = mergeAiMemoryOps(items, listOf(AiMemoryOp("delete", id = items.first().id)))
        assertEquals(removed, mergeAiMemoryOps(removed, listOf(ops.first().copy(op = "update", id = items.first().id))))
    }

    @Test fun rewindingGuardsBothMemoriesAndSummariesWithoutBlockingExplicitQuestions() {
        val later = AiScene("繁花", 14, 600000L, 1200000L)
        val earlier = later.copy(position = 120000L)
        val item = mergeAiMemoryOps(emptyList(), listOf(AiMemoryOp("add",
            category = AiMemoryCategory.MOVIE, content = "这段对手戏很精彩", source = later))).single()
        assertFalse(item.visibleAt(earlier))
        assertFalse(item.visibleAt(later.copy(episode = 3)))
        assertTrue(item.visibleAt(later.copy(episode = 15, position = 100L)))
        assertFalse(item.copy(sourceTitle = "", position = null).visibleAt(later))
        val late = AiSessionState(summary = "后来的事", through = 4L, summaryPosition = later.position)
        val branch = late.append(AiTurn("再看这里", "好", earlier, number = 6))
        assertFalse(late.canUseSummary(earlier))
        assertTrue(branch.summary.isEmpty())
        assertTrue(branch.threadId != late.threadId)
        assertFalse(asksForSpoilers("别告诉我结局"))
        assertFalse(asksForSpoilers("展开说说但不要剧透后面发生的事情"))
        assertTrue(asksForSpoilers("可以剧透，告诉我大结局"))
    }

    @Test fun memoryOpsParsingMergingAndHybridRetrievalWorkSafely() {
        val modelOutput = """
            ```json
            {
              "ops": [
                {"op": "add", "category": "TASTE", "content": "特别喜欢九十年代香港无厘头喜剧，讨厌强行煽情", "movie": ""},
                {"op": "add", "category": "MOVIE", "content": "很喜欢吴奇隆和金城武校园卧底的对手戏", "movie": "逃学战警"},
                {"op": "add", "category": "BOND", "content": "希望墨墨叫自己阿浩，喜欢深夜吐槽烂尾", "movie": ""},
                {"op": "add", "category": "NOTE", "content": "泄露测试 sk-1234567890abcdef 不该入库", "movie": ""}
              ]
            }
            ```
        """.trimIndent()
        val parsed = parseAiMemoryOpsJson(modelOutput)
        // Secret sk- line must be stripped by sanitizer
        assertEquals(3, parsed.size)
        assertEquals(AiMemoryCategory.TASTE, parsed[0].category)
        assertEquals("逃学战警", parsed[1].movieTitle)

        val merged = mergeAiMemoryOps(emptyList(), parsed, nowMillis = 1_000_000L)
        assertEquals(3, merged.size)

        // Near-duplicate update should merge in place instead of duplicating
        val dupOp = listOf(
            AiMemoryOp("add", category = AiMemoryCategory.TASTE, content = "特别喜欢九十年代香港无厘头喜剧，讨厌强行煽情桥段"),
        )
        val mergedAgain = mergeAiMemoryOps(merged, dupOp, nowMillis = 2_000_000L)
        assertEquals(3, mergedAgain.size)
        assertTrue(mergedAgain.any { it.content.contains("强行煽情桥段") })

        // Retrieval while watching 《逃学战警》 must rank that movie's callback memory #1
        val top = retrieveRelevantMemories(
            items = mergedAgain,
            query = "这段对手戏太好笑了",
            currentMovieTitle = "逃学战警",
            currentMovieMeta = "1995 · 香港 · 喜剧",
            limit = 3,
        )
        assertEquals(3, top.size)
        assertEquals("逃学战警", top.first().movieTitle)

        // Delete removes exact id
        val afterDel = mergeAiMemoryOps(mergedAgain, listOf(AiMemoryOp("delete", id = top.first().id)))
        assertEquals(2, afterDel.size)
    }

    @Test fun emotionAppraisalAntiDriftAndWatchSignalsWorkAccurately() {
        assertEquals(AiEmotionCue.EMPATHY_SAD, assessAiEmotion("这个角色死了我好难受意难平", 1, true, 23).cue)
        assertEquals(AiEmotionCue.PLAYFUL_LAUGH, assessAiEmotion("哈哈哈哈哈这男主是不是有病", 1, true, 21).cue)
        assertEquals(AiEmotionCue.FRUSTRATED_RANT, assessAiEmotion("编剧降智烂尾气死我了", 1, true, 20).cue)
        assertEquals(AiEmotionCue.DEEP_ANALYSIS, assessAiEmotion("展开说说这里的镜头语言和隐喻", 2, true, 22).cue)
        assertEquals(AiEmotionCue.SPOILER_ASK, assessAiEmotion("直接告诉我大结局吧不怕剧透", 1, true, 22).cue)
        assertEquals(AiEmotionCue.TIRED_CASUAL, assessAiEmotion("下班好累找一部轻松下饭的", 0, false, 19).cue)

        val longChat = assessAiEmotion("你觉得他后面还会反水吗", recentTurnCount = 5, watching = true, hourOfDay = 2)
        assertTrue(longChat.timePeriod.contains("凌晨深夜"))
        assertTrue(longChat.guidance.contains("连续聊了多轮"))

        val now = 10_000_000_000L
        val finished = movie("m1", "大话西游").copy(year = "1995", genres = "喜剧 / 奇幻")
        val dropped = movie("m2", "无聊片").copy(year = "2024", genres = "爱情")
        val secretDevice = movie("device:9", "私人视频")
        val favOnly = movie("m3", "重庆森林").copy(year = "1994", genres = "剧情")
        val map = mapOf("m1" to finished, "m2" to dropped, "device:9" to secretDevice, "m3" to favOnly)
        val history = listOf(
            WatchHistory("m1", 1, 95_000, 100_000, now - 1_000L),
            WatchHistory("m2", 1, 5_000, 100_000, now - 5L * 86_400_000L),
            WatchHistory("device:9", 1, 50_000, 100_000, now),
        )
        val signals = buildAiWatchBehaviorSignals(history, listOf(finished, favOnly), nowMillis = now, lookup = map::get)
        assertTrue(signals.any { "《大话西游》" in it && "已看完·已收藏" in it })
        assertTrue(signals.any { "《无聊片》" in it && "仅看了开头暂放" in it })
        assertTrue(signals.any { "《重庆森林》" in it && "已收藏片单" in it })
        assertFalse(signals.any { "私人视频" in it })

        val sys = aiInstruction(
            chat = true,
            webSearch = true,
            memory = AiMemoryContext(
                relevantMemories = listOf("[默契与梗] 叫我阿浩"),
                sessionSummary = "前面聊过男主嘴硬心软，观众已明确允许剧透。",
                watchSignals = signals,
                bondStage = AiBondStats(totalChats = 15, watchedTogether = listOf("大话西游")).describeStage(),
                emotionAnchor = buildAiEmotionAnchor(longChat, AI_DEFAULT_NAME, false),
            ),
        )
        assertTrue(sys.contains("叫我阿浩"))
        assertTrue(sys.contains("前面聊过男主嘴硬心软"))
        assertTrue(sys.contains("凌晨深夜"))
        assertTrue(sys.contains("默契搭子"))
    }

    @Test fun recentSubtitleWindowCapturesLastMinuteAndExcludesFutureSpoilers() {
        val track = SubtitleTrack(
            name = "zh.srt",
            cues = listOf(
                SubtitleCue(10_000L, 14_000L, "太早以前的台词不该出现"),
                SubtitleCue(65_000L, 69_000L, "你真的打算一个人去？"),
                SubtitleCue(72_000L, 76_000L, "你真的打算一个人去？"),
                SubtitleCue(88_000L, 95_000L, "放心，天亮之前我就回来。"),
                SubtitleCue(130_000L, 136_000L, "未来的剧透台词绝不能出现"),
            ),
        )
        val window = track.recentDialogueWindow(positionMillis = 100_000L, windowMillis = 60_000L)
        assertFalse(window.contains("太早以前"))
        assertTrue(window.contains("你真的打算一个人去？"))
        assertTrue(window.contains("放心，天亮之前我就回来。"))
        assertFalse(window.contains("未来的剧透"))
        // Consecutive duplicate cues are collapsed
        assertEquals(1, Regex("你真的打算一个人去？").findAll(window).count())

        // Embedded subtitle rolling buffer fallback when no external track is loaded
        val embedded = buildRecentSubtitleWindow(
            primaryExternal = null,
            secondaryExternal = null,
            embeddedHistory = listOf(55_000L to "刚才第一句", 85_000L to "刚才第二句"),
            currentSubtitleText = "当前第三句",
            positionMillis = 90_000L,
            style = SubtitleStyleConfig(),
        )
        assertTrue(embedded.contains("刚才第一句") && embedded.contains("刚才第二句") && embedded.contains("当前第三句"))

        val scene = AiScene("测试片", 2, 100_000L, 2_400_000L, "放心，天亮之前我就回来。", recentSubtitles = window)
        val desc = scene.describe()
        assertTrue(desc.contains("最近一分钟台词流"))
        assertTrue(desc.contains("你真的打算一个人去？"))
    }

    @Test fun multiSourceFilmSearchParsersAndRelevanceFiltersRejectBingGarbage() {
        // 1. Relevance filter rejects Bing 1-char dictionary & diaper spam, accepts real matches
        assertEquals("大王别慌张", AiWebSearch.extractCoreQuerySubject("大王别慌张 第14集 分集剧情"))
        assertEquals("庆余年", AiWebSearch.extractCoreQuerySubject("《庆余年》 2019 第1集 剧情详解"))
        assertFalse(AiWebSearch.isSnippetRelevant("大王纸尿裤官网", "日本大王制纸婴儿纸尿裤", "大王别慌张"))
        assertFalse(AiWebSearch.isSnippetRelevant("庆（汉语文字）_百度百科", "字义名词化表示可庆贺", "庆余年"))
        assertFalse(AiWebSearch.isSnippetRelevant("大王别慌张2 4K高清完整版网盘资源", "百度网盘提取码", "大王别慌张"))
        assertTrue(AiWebSearch.isSnippetRelevant("狂飙第5集分集剧情_电视猫", "高启强失手电死徐雷惹麻烦", "狂飙"))

        // 2. Douban Rexxar detail + actor->character credits + reviews + comments parsers
        val detail = AiWebSearch.parseDoubanDetailJson(
            """{"title":"周处除三害","rating":{"value":8.1},"intro":"通缉犯陈桂林决定仿效周处除三害。"}""",
        )
        assertEquals("周处除三害", detail.title)
        assertEquals("8.1", detail.rating)
        assertTrue(detail.intro.contains("陈桂林"))

        val credits = AiWebSearch.parseDoubanCreditsJson(
            """{"items":[{"name":"黄精甫","character":"导演 Director"},{"name":"阮经天","character":"演员 Actor (饰 陈桂林)"},{"name":"陈以文","character":"演员 Actor (饰 尊者 / 林禄和)"}]}""",
        )
        assertEquals(listOf("黄精甫（导演）", "阮经天 饰 陈桂林", "陈以文 饰 尊者 / 林禄和"), credits)

        val reviews = AiWebSearch.parseDoubanReviewsJson(
            """{"reviews":[{"title":"好汉的身价","abstract":"宗教外衣之下电影在讲好汉的身价与自我救赎的故事。"}]}""",
        )
        assertEquals(1, reviews.size)
        assertEquals("好汉的身价", reviews[0].first)

        val comments = AiWebSearch.parseDoubanInterestsJson(
            """{"interests":[{"comment":"看点全在五浪真言了，浪花浪漫浪费太好笑了！"},{"comment":"短"}]}""",
        )
        assertEquals(1, comments.size)
        assertTrue(comments[0].contains("五浪真言"))

        // 3. Baike relevance guard rejects historical idiom unless film keywords/year match
        val idiomCard = AiWebSearch.parseBaikeCardJson(
            """{"title":"周处除三害","desc":"历史典故","abstract":"周处除三害是出自《晋书·周处传》和《世说新语》的历史典故，讲述周处杀虎斩蛟。"}""",
        )!!
        assertFalse(AiWebSearch.isBaikeFilmRelevant(idiomCard, "2023", "黄精甫"))

        val filmCard = AiWebSearch.parseBaikeCardJson(
            """{"title":"逃学战警","desc":"1995年朱延平执导的电影","abstract":"《逃学战警》是由朱延平执导，吴奇隆、金城武主演的动作喜剧电影，讲述蒜头卧底学校保护江美丽。"}""",
        )!!
        assertTrue(AiWebSearch.isBaikeFilmRelevant(filmCard, "1995", "朱延平"))

        // 4. Bangumi episode + Bilibili spam-filtered parser + TVMao page text extraction
        val bgmId = AiWebSearch.parseBangumiBestSubjectId(
            """{"list":[{"id":400602,"type":2,"name":"葬送のフリーレン","name_cn":"葬送的芙莉莲"}]}""",
            "葬送的芙莉莲",
        )
        assertEquals("400602", bgmId)
        val ep = AiWebSearch.parseBangumiEpisodeJson(
            """{"data":[{"sort":2,"name_cn":"不见得一定是靠魔法…","desc":"芙莉莲拜访海塔并收菲伦为徒，踏上新旅程。"}]}""",
            2,
        )!!
        assertTrue(ep.name.contains("魔法") && ep.desc.contains("菲伦"))

        val bili = AiWebSearch.parseBilibiliSearchJson(
            """{"code":0,"data":{"result":[{"title":"2026《大王别慌张》4K网盘资源下载","desc":"百度网盘免费在线观看提取码1234"},{"title":"《大王别慌张》第14集结局深度解析","desc":"花脖子山大圣收尾与鼹师的忠诚伏笔全梳理。"}]}}""",
            "大王别慌张",
            3,
        )
        assertEquals(1, bili.size)
        assertTrue(bili[0].title.contains("第14集"))

        val epPage = AiWebSearch.extractEpisodePageText(
            "<html><body><p>导航登录</p><p>第5集：高启强在鱼塘边失手电死徐雷，随后陷入白江波与徐江的连环追查危机。</p><p>版权所有 ICP备</p></body></html>",
            "狂飙",
            5,
        )
        assertTrue(epPage.contains("高启强") && epPage.contains("徐雷") && !epPage.contains("版权所有"))

        // 5. Film dossier, anti-hallucination rule & display markdown sanitizer
        val sys = aiInstruction(
            chat = true,
            webSearch = true,
            memory = AiMemoryContext(filmDossier = "主创与角色对照：吴奇隆 饰 蒜头、金城武 饰 绰头"),
        )
        assertTrue(sys.contains("识图与情节对齐要求"))
        assertTrue(sys.contains("严禁胡编桥段"))
        assertTrue(sys.contains("吴奇隆 饰 蒜头"))

        // 6. Plot-rich Douban full review ranking & content extraction
        val reviewEntries = AiWebSearch.parseDoubanReviewEntries(
            """{"reviews":[
                {"id":"1","title":"好爽","abstract":"太好看了强烈推荐大家去电影院看！","spoiler":false},
                {"id":"2","title":"深度解读生化危机","abstract":"内容包含剧透：雪夜主角撞飞金婚女僵尸，隧道房车救孩子被咬，医院顶楼实验室出事故结局主角变异。","spoiler":true},
                {"id":"3","title":"草台班子实验室剧情梳理","abstract":"剧情从医院顶楼实验室泄露病毒开始，保护伞叫同城快递送解药试剂。","spoiler":false}
            ]}""",
        )
        val picked = AiWebSearch.pickPlotRichReviews(reviewEntries, limit = 2)
        assertEquals(listOf("2", "3"), picked.map { it.id })
        val fullBody = AiWebSearch.parseDoubanFullReviewContent(
            """{"content":"<p>雪夜里布莱恩撞飞了变成僵尸的金婚女，又在隧道房车被变异孩子咬伤。</p>"}""",
        )
        assertTrue(fullBody.contains("金婚女") && fullBody.contains("隧道房车") && !fullBody.contains("<p>"))

        // 7. Markdown symbol cleaner strips raw ** (including mid-stream unclosed **) and ### without breaking titles
        val cleaned = formatAiDisplayText("### **一、故事骨架**\n---\n《生化危机：爆发夜》讲的是**布莱恩**雪夜送**快递")
        assertFalse(cleaned.contains("**"))
        assertFalse(cleaned.contains("###"))
        assertFalse(cleaned.contains("---"))
        assertTrue(cleaned.contains("一、故事骨架") && cleaned.contains("《生化危机：爆发夜》") && cleaned.contains("布莱恩") && cleaned.contains("送快递"))

        // 8. Baidu Web Search parser strips <!--s-data--> comments & extracts real URLs
        val baiduHtml = """
            <div class="result c-container">
              <h3><a href="http://www.baidu.com/link?url=abc">《生化危机：爆发夜》剧情详解 - Movie Wikia</a></h3>
              <!--s-data:{"url":"https://www.moviewikia.com/movies/resident-evil-2026/","clamp":3}-->
              <p>2026年9月上映的重启版《生化危机：爆发夜》，讲述医疗快递员布莱恩在雪夜送包裹途中陷入病毒危机。</p>
            </div>
            <div class="result c-container">
              <h3><a href="https://ikan.baidu.com/pedia/">🎬 这一集主要发生了什么</a></h3>
              <p>第五集核心是高启强意外电死徐雷，徐江为子复仇，指导组暗中调查。</p>
            </div>
        """.trimIndent()
        val baiduItems = AiWebSearch.parseBaiduHtml(baiduHtml, "生化危机：爆发夜", 5)
        assertEquals(2, baiduItems.size)
        assertEquals("https://www.moviewikia.com/movies/resident-evil-2026/", baiduItems[0].url)
        assertFalse(baiduItems[0].snippet.contains("clamp"))
        assertTrue(baiduItems[0].snippet.contains("医疗快递员布莱恩"))
        assertTrue(baiduItems[1].title.contains("这一集"))

        // 9. 360 Mobile Search parser decodes jump URLs & filters noise recommendation cards
        val so360Html = """
            <div class="g-card"><h3>为您推荐</h3><a href="https://m.so.com/jump?u=noise">生化危机4</a></div>
            <div class="g-card">
              <h3><a href="https://m.so.com/jump?u=https%3A%2F%2Fm.iqiyi.com%2Fv_123.html&m=abc">《大王别慌张》第14集分集剧情</a></h3>
              <p>苦心经营数月，小熊的山寨被一把大火付之一炬，小熊结束潜伏任务。</p>
            </div>
        """.trimIndent()
        val soItems = AiWebSearch.parseSo360Html(so360Html, "大王别慌张", 5)
        assertEquals(1, soItems.size)
        assertEquals("https://m.iqiyi.com/v_123.html", soItems[0].url)
        assertTrue(soItems[0].source.contains("m.iqiyi.com"))

        // 10. Maoyan parser + webpage body extractor + SSRF safety guard
        val myId = AiWebSearch.parseMaoyanBestId(
            """{"movies":{"list":[{"id":1586199,"nm":"生化危机：爆发夜","frt":"2026-09-18"}]}}""",
            "生化危机：爆发夜",
            "2026",
        )
        assertEquals("1586199", myId)
        val myDra = AiWebSearch.parseMaoyanDetailSynopsis("""{"detailMovie":{"dra":"医疗速递员布莱恩奉命奔赴浣熊市。"}}""")
        assertTrue(myDra.contains("布莱恩"))

        val articleText = AiWebSearch.extractArticleBodyText(
            "<html><nav>首页 登录</nav><body><p>开场布莱恩在暴雪夜开车撞飞了变成僵尸的金婚老太太，随后在金婚夫妇之家遭到追杀。</p><p>中段他在隧道房车救下变异孩子反被咬伤，最终来到市中心综合医院顶楼实验室。</p><footer>版权所有 ICP备</footer></body></html>",
        )
        assertTrue(articleText.contains("金婚老太太") && articleText.contains("顶楼实验室") && !articleText.contains("版权所有"))

        assertFalse(AiWebSearch.isSafePublicHttpUrl("http://127.0.0.1:8080/admin"))
        assertFalse(AiWebSearch.isSafePublicHttpUrl("http://192.168.1.1/"))
        assertFalse(AiWebSearch.isSafePublicHttpUrl("http://localhost/secret"))
        assertFalse(AiWebSearch.isSafePublicHttpUrl("file:///etc/passwd"))
        assertTrue(AiWebSearch.isSafePublicHttpUrl("https://www.moviewikia.com/movies/resident-evil-2026/"))
        assertTrue(sys.contains("read_webpage"))
    }

    @Test fun dsmlShieldParsesAndStripsLeakedTagsAndMemoryUnicodeFallbackWorks() {
        val leaked = """
            先帮你核对一下顺序：
            <｜DSML｜calls>
            <｜DSML｜invoke name="web_search">
            <｜DSML｜parameter name="query" string="true">生化危机 爆发夜 剧情 布莱恩 金婚夫妇 隧道 房车</｜DSML｜parameter>
            </｜DSML｜invoke>
            </｜DSML｜calls>
        """.trimIndent()

        // 1. Streaming and final stripping remove all DSML XML including partial streaming tails
        assertEquals("先帮你核对一下顺序：", stripLeakedDsml(leaked, hidePartialTail = false).trim())
        assertEquals("正在思考", stripLeakedDsml("正在思考<｜DS", hidePartialTail = true))
        assertEquals("先帮你核对一下顺序：", formatAiDisplayText(leaked))

        // 2. Leaked DSML invoke tags (both single-bar & double-bar spaced variants) are cleanly rescued
        val rescued = parseLeakedDsmlToolCalls(leaked)
        assertEquals(1, rescued.size)
        assertEquals("web_search", rescued[0].first)
        assertEquals("生化危机 爆发夜 剧情 布莱恩 金婚夫妇 隧道 房车", rescued[0].second["query"])

        val doubleBarLeaked = """
            < | | DSML | | calls>
            < | | DSML | | invoke name="web_search">
            < | | DSML | | parameter name="query" string="true">生化危机 爆发夜 剧情 布莱恩 金婚夫妇 隧道 房车 小孩 下水道 产房 顺序</ | | DSML | | parameter>
            </ | | DSML | | invoke>
            </ | | DSML | | calls>
        """.trimIndent()
        assertEquals("", formatAiDisplayText(doubleBarLeaked))
        val rescuedDouble = parseLeakedDsmlToolCalls(doubleBarLeaked)
        assertEquals(1, rescuedDouble.size)
        assertEquals("web_search", rescuedDouble[0].first)
        assertTrue(rescuedDouble[0].second["query"]!!.contains("产房 顺序"))

        val jinaClean = AiWebSearch.cleanJinaReaderText(
            "Title: Demo\nURL Source: https://example.com\nMarkdown Content:\n![img](https://a/b.png)\n[布莱恩](https://example.com)开着破车驶入浣熊市。",
        )
        assertEquals("布莱恩开着破车驶入浣熊市。", jinaClean)

        // 3. Memory JSON parser decodes \uXXXX unicode escapes cleanly
        val unicodeJson = """{"ops":[{"op":"add","category":"TASTE","content":"\u559c\u6b22\u60ca\u609a\u4e27\u5c38\u7247\uff0c\u7231\u770b\u8be6\u7ec6\u5267\u60c5","movie":"\u751f\u5316\u5371\u673a"}]}"""
        val ops = parseAiMemoryOpsJson(unicodeJson)
        assertEquals(1, ops.size)
        assertEquals("喜欢惊悚丧尸片，爱看详细剧情", ops[0].content)
        assertEquals("生化危机", ops[0].movieTitle)

        // 4. Fallback movie memory activates after >=2 turns and skips private device media
        val twoTurns = listOf(AiTurn("详细讲一下这部电影", "答1"), AiTurn("讲的不够详细", "答2"))
        val fb = buildFallbackMovieMemoryOp(emptyList(), "生化危机：爆发夜", "2026 · 惊悚 · 剧情", twoTurns)
        assertNotNull(fb)
        assertTrue(fb!!.content.contains("生化危机：爆发夜") && fb.content.contains("细致完整"))
        assertNull(buildFallbackMovieMemoryOp(emptyList(), "本机视频", "", twoTurns))
    }

    @Test fun streamingThinkingPacerAndSmoothScrollGuardAgainstFrameZeroFlashAndJitter() {
        // 1. Frame-0 unmeasured ScrollState.maxValue (Int.MAX_VALUE) MUST return 0 to prevent blank flash
        assertEquals(0, computeSmoothScrollStep(0, Int.MAX_VALUE, 0.016f))
        assertEquals(0, computeSmoothScrollStep(0, 0, 0.016f))
        assertEquals(0, computeSmoothScrollStep(120, 120, 0.016f))

        // 2. Real positive scroll gaps ease smoothly on both 120Hz (8.3ms) and 60Hz (16.7ms) without overshooting
        val step120 = computeSmoothScrollStep(0, 100, 1f / 120f)
        val step60 = computeSmoothScrollStep(0, 100, 1f / 60f)
        assertTrue("120Hz step should be gentle and positive ($step120)", step120 in 1..40)
        assertTrue("60Hz step should cover roughly twice 120Hz step ($step60 vs $step120)", step60 >= step120 && step60 < 100)
        assertEquals(3, computeSmoothScrollStep(97, 100, 1f / 120f))

        // 3. Adaptive VSync character pacer smoothly reveals gentle streams and accelerates during bursts
        assertEquals(0, computeStreamingRevealStep(0, 1f / 120f))
        val gentle120 = computeStreamingRevealStep(8, 1f / 120f)
        val burst120 = computeStreamingRevealStep(200, 1f / 120f)
        assertTrue("Gentle stream reveals 1-2 chars per 120Hz frame ($gentle120)", gentle120 in 1..2)
        assertTrue("Burst stream accelerates smoothly without teleporting entire 200-char chunk ($burst120)", burst120 in 5..30)

        // 4. Streaming display formatter hides dangling partial markdown tokens (* / ### / --) so they never flash
        assertEquals("重点来了", formatAiDisplayText("重点来了*", streaming = true))
        assertEquals("重点来了", formatAiDisplayText("重点来了**", streaming = true))
        assertEquals("第一段", formatAiDisplayText("第一段\n###", streaming = true))
        assertEquals("第一段\n标题", formatAiDisplayText("第一段\n### 标题", streaming = true))
        assertEquals("正思考", formatAiDisplayText("正思考<｜DS", streaming = true))

        // 5. Synchronous dossier cache peek returns null safely for cold/private entries
        assertNull(AiWebSearch.peekCachedFilmDossier("本机视频"))
        assertNull(AiWebSearch.peekCachedFilmDossier("未缓存的测试冷门片_xyz"))
    }
}
