package com.moying.app

import java.time.LocalDate
import java.time.ZoneOffset
import org.junit.Assert.*
import org.junit.Test

class AiMomoAgentTest {
    private fun movie(
        id: String,
        title: String,
        genres: String = "喜剧",
        score: String = "8.2",
        episodes: Int = 1,
        cast: String = "",
    ) = Movie(
        id = id,
        title = title,
        category = if (episodes > 1) "剧集" else "电影",
        year = "2024",
        region = "内地",
        genres = genres,
        score = score,
        status = "已完结",
        poster = "",
        backdrop = "",
        director = "",
        synopsis = "测试简介",
        episodeCount = episodes,
        durationMillis = 5_400_000L,
        cast = cast,
    )

    @Test fun onlySingleExactEditionMayAutoPlay() {
        val original = movie("tvbox:a", "重逢", episodes = 6)
        val pool = listOf(original, original.copy(id = "tvbox:b"), original.copy(id = "tvbox:c", year = "2020"),
            original.copy(id = "tvbox:d", title = "重逢第二季"), original.copy(id = "tvbox:e", title = "重逢以后"))
        assertEquals(3, MomoTitle("重逢").candidates(pool).size)
        assertEquals("tvbox:c", MomoTitle("《重逢》(2020)").candidates(pool).single().id)
        assertEquals("tvbox:d", MomoTitle("重逢第2季").candidates(pool).single().id)
        assertTrue(MomoTitle("重").candidates(pool).isEmpty())
        assertTrue(MomoTitle("重逢第三季").candidates(pool).isEmpty())
    }

    @Test fun yearBelongsToTurnAndMixedOrUndatedSummariesAreExcluded() {
        val old = AiTurn("去年", "旧", number = 1L, sentYear = 2025)
        val now = AiTurn("今年", "新", number = 2L, sentYear = 2026)
        val saved = AiSessionState(turns = listOf(old, now, AiTurn("不知道", "旧版")))
            .withArchive(listOf(old), "往事")
        assertEquals(listOf(now), saved.inYear(2026).turns)
        assertEquals("往事", saved.inYear(2025).summary)
        assertEquals("", saved.inYear(2026).summary)
        assertEquals("", saved.withArchive(listOf(now), "混合").inYear(2026).summary)
        assertEquals("", saved.copy(summaryYear = 0).inYear(2025).summary)
    }

    @Test fun pausedRecallAndDailyRequestGateAreIndependentOfManualStorage() {
        val item = AiMemoryItem("1", AiMemoryCategory.TASTE, "喜欢科幻")
        val paused = AiMemorySnapshot(false, listOf(item))
        assertEquals(listOf(item), paused.items)
        assertTrue(paused.recalled.isEmpty())
        assertFalse(AiDailyPicksStore.canRequest(false, true, null, "today"))
        assertFalse(AiDailyPicksStore.canRequest(true, false, null, "today"))
        assertFalse(AiDailyPicksStore.canRequest(true, true, "today", "today"))
        assertTrue(AiDailyPicksStore.canRequest(true, true, "yesterday", "today"))
    }

    @Test fun shortcutsRespectScreenAndOnlyInterceptExplicitCommands() {
        assertEquals("resume_watching", momoShortcut("接着看", false)?.tool)
        assertEquals("play", momoShortcut("继续播放", true)?.action)
        assertEquals("重逢", momoShortcut("搜片 重逢", false)?.query)
        assertEquals(-10, momoShortcut("快退10秒", true)?.amount)
        assertEquals(30, momoShortcut("30分钟后暂停", true)?.amount)
        assertEquals("save_moment_bookmark", momoShortcut("记下这幕", true)?.tool)
        assertNull(momoShortcut("暂停", false))
        assertNull(momoShortcut("别帮我换源", true))
        assertNull(momoShortcut("这段为什么要暂停？", true))
    }

    @Test fun toolConfirmationGuardProtectsDestructiveBatchAndDownloadOperations() {
        // Direct non-destructive ops require zero confirmation
        assertNull(AiToolPolicy.evaluateConfirmation("play_movie", ""))
        assertNull(AiToolPolicy.evaluateConfirmation("search_library", ""))
        assertNull(AiToolPolicy.evaluateConfirmation("control_player", "skip_intro"))
        assertNull(AiToolPolicy.evaluateConfirmation("control_player", "switch_source"))
        assertNull(AiToolPolicy.evaluateConfirmation("manage_collection", "add", "下饭剧", listOf("大王别慌张", "少爷和我")))

        // Destructive, batch (>3), and offline cache download require confirmation
        val del = AiToolPolicy.evaluateConfirmation("manage_collection", "delete_collection", "下饭剧")
        assertNotNull(del)
        assertTrue(del!!.destructive)

        val rem = AiToolPolicy.evaluateConfirmation("manage_collection", "remove", "下饭剧", listOf("大王别慌张"))
        assertNotNull(rem)
        assertTrue(rem!!.destructive)

        val batch = AiToolPolicy.evaluateConfirmation("manage_collection", "add", "下饭剧", listOf("片1", "片2", "片3", "片4"))
        assertNotNull(batch)
        assertFalse(batch!!.destructive)

        val cache = AiToolPolicy.evaluateConfirmation("control_player", "open_cache")
        assertNotNull(cache)
        assertTrue(cache!!.title.contains("缓存"))
    }

    @Test fun directMovieCommandsKeepEpisodeAndRejectNegations() {
        assertEquals(MomoShortcut("play_movie", amount = 3, title = "重逢"), momoShortcut("帮我播放《重逢》第3集", false))
        assertEquals(MomoShortcut("toggle_favorite", title = "重逢"), momoShortcut("收藏《重逢》", true))
        assertEquals(MomoShortcut("resume_watching", title = "重逢"), momoShortcut("续播《重逢》", false))
        assertEquals("重逢", momoShortcut("搜片 《重逢》", false)?.query)
        assertEquals("refresh_sources", momoShortcut("同步片源", false)?.tool)
        assertEquals("source_status", momoShortcut("片源状态", true)?.tool)
        assertEquals("switch_source", momoShortcut("换源", true)?.action)
        assertNull(momoShortcut("不要播放《重逢》", false))
        assertNull(momoShortcut("收藏《重逢》了吗？", false))
        assertNull(momoShortcut("播放《重逢》第0集", false))
        assertNull(momoShortcut("不要更新片源", true))
    }

    @Test fun tasteFiltersAvoidExplicitDislikesAndProtectSecrets() {
        val taste = AiMemoryItem("taste", AiMemoryCategory.TASTE, "我喜欢喜剧，不看恐怖片", manual = true)
        val comedy = movie("tvbox:1", "相遇")
        val pool = listOf(comedy, movie("tvbox:2", "敲门", "恐怖"), movie("tvbox:3", "追捕", "悬疑"))
        assertEquals("喜剧", momoShortcut("推荐一部喜剧", false)?.query)
        assertEquals("我爱科幻", momoShortcut("记住：我爱科幻", false)?.query)
        assertTrue(momoPreferenceText("密码是123456").isEmpty())
        assertTrue(momoPreferenceText("https://example.org").isEmpty())
        assertEquals(listOf(comedy), momoTastePool(pool, listOf(taste), "喜剧"))
        assertEquals(listOf(comedy, pool.last()), momoTastePool(pool, listOf(taste)))
        assertEquals(pool, momoTastePool(pool, emptyList()))
    }

    @Test fun recapIncludesOnlyVisibleDialogueAndEarlierQuestionsInThisEpisode() {
        val scene = AiScene("重逢", 2, 25_000L, 90_000L, "慢点", recentSubtitles = "等一下")
        val recap = momoLocalRecap(scene, listOf(
            AiTurn("怎么了", "回答", scene.copy(position = 1_000L)),
            AiTurn("后来的事", "答案", scene.copy(position = 27_000L)),
            AiTurn("另一集", "答案", scene.copy(episode = 1)),
        ))
        assertTrue("等一下" in recap && "慢点" in recap && "怎么了" in recap)
        assertFalse("后来的事" in recap || "另一集" in recap || "回答" in recap)
        assertNull(momoShortcut("回顾这段", false))
        assertEquals("scene_recap", momoShortcut("回顾这段", true)?.tool)
    }

    @Test fun bookmarkFuzzyMatcherFindsChineseSceneDescriptions() {
        val pandaBm = MomentBookmark(
            id = "bm1",
            movieId = "m1",
            movieTitle = "大王别慌张",
            routeId = null,
            episode = 3,
            episodeName = "第 3 集",
            positionMillis = 420_000L,
            durationMillis = 1_200_000L,
            note = "熊猫小熊被山寨小妖误认为大王那段笑死",
            thumbnailPath = "",
            createdAt = 1000L,
        )
        val otherBm = MomentBookmark(
            id = "bm2",
            movieId = "m2",
            movieTitle = "狂飙",
            routeId = null,
            episode = 5,
            episodeName = "第 5 集",
            positionMillis = 600_000L,
            durationMillis = 2_700_000L,
            note = "高启强吃猪脚面",
            thumbnailPath = "",
            createdAt = 2000L,
        )
        val hitScore = AiToolPolicy.scoreBookmarkMatch(pandaBm, "上次那个熊猫被误认为大王的搞笑片段")
        val missScore = AiToolPolicy.scoreBookmarkMatch(otherBm, "上次那个熊猫被误认为大王的搞笑片段")
        assertTrue("Expected panda bookmark score ($hitScore) >> other ($missScore)", hitScore > missScore && hitScore >= 30)
    }

    @Test fun companionEngineAutoMutesOnClimaxDetectsFamiliarActorsAndSelectsTriggers() {
        // Auto-mute during emotional peak or dense rapid dialogue
        assertTrue(AiCompanionEngine.shouldStayQuiet("你别走\n求求你了", "我爱你！！"))
        assertTrue(AiCompanionEngine.shouldStayQuiet((1..12).joinToString("\n") { "台词$it" }, "快说"))
        assertFalse(AiCompanionEngine.shouldStayQuiet("这熊猫怎么自己当上大王了\n笑死我了", "大王别慌张"))

        // Familiar actor cross-referencing skips same work and device media
        val current = movie("m_now", "少爷和我", cast = "张哲华 / 鑫仔 / 吕严")
        val watched = listOf(
            movie("m_now_dup", "少爷和我", cast = "张哲华"),
            movie("device:1", "私密", cast = "张哲华"),
            movie("m_old", "大王别慌张", cast = "土豆 / 吕严 / 马旭东"),
        )
        val overlap = AiCompanionEngine.findFamiliarActorOverlap(current, watched)
        assertEquals("吕严" to "大王别慌张", overlap)

        // Quiet mode never triggers; finale triggers series finale; humor triggers banter
        assertNull(AiCompanionEngine.selectTrigger(AiCompanionLevel.QUIET, "哈哈笑死", "搞笑", 0.5f, false, overlap, false, false))
        assertEquals(
            AiCompanionTrigger.SERIES_FINALE,
            AiCompanionEngine.selectTrigger(AiCompanionLevel.OCCASIONAL, "再见", "完", 0.94f, true, overlap, true, false),
        )
        assertEquals(
            AiCompanionTrigger.FAMILIAR_ACTOR,
            AiCompanionEngine.selectTrigger(AiCompanionLevel.OCCASIONAL, "普通台词", "普通", 0.15f, false, overlap, false, false),
        )
        assertEquals(
            AiCompanionTrigger.HUMOR_BANTER,
            AiCompanionEngine.selectTrigger(AiCompanionLevel.BANTER, "这人离谱笑死我了，大王误会大了", "哈哈", 0.5f, false, null, true, false),
        )
    }

    @Test fun familiarActorSkipsSequelsAudioEditionsAndRotatesWithoutRepeatingSamePerson() {
        val current = movie("m_now", "大王别慌张2 粤语版", cast = "土豆 / 吕严 / 马旭东 / 张哲华")
        val watched = listOf(
            // 同系列第一部 & 同片不同音轨版都不该被当成跨片熟面孔
            movie("m_s1", "大王别慌张", cast = "土豆 / 吕严"),
            movie("m_dup_audio", "大王别慌张2 国语版", cast = "土豆 / 吕严"),
            movie("m_other_1", "少爷和我", cast = "张哲华 / 吕严 / 鑫仔"),
            movie("m_other_2", "喜人奇妙夜", cast = "土豆 / 马旭东 / 吕严"),
        )
        // 不同轮换种子不再永远死锁在第一主演身上
        val pick0 = AiCompanionEngine.findFamiliarActorOverlap(current, watched, rotationSeed = 0)
        val pick1 = AiCompanionEngine.findFamiliarActorOverlap(current, watched, rotationSeed = 1)
        assertNotNull(pick0)
        assertNotNull(pick1)
        assertNotEquals("Rotation should cycle across multiple familiar actors", pick0!!.first, pick1!!.first)
        assertNotEquals("Should skip same-franchise prequel 《大王别慌张》", "大王别慌张", pick0.second)

        // 本作品已提醒过的演员与 24h 冷却期内近期提及过的演员均严格跳过
        val afterTwo = AiCompanionEngine.findFamiliarActorOverlap(
            currentMovie = current,
            watchedPool = watched,
            announcedInWork = setOf("吕严", "张哲华"),
            recentlyMentionedActors = setOf("土豆"),
            rotationSeed = 0,
        )
        assertEquals("马旭东" to "喜人奇妙夜", afterTwo)

        // 当全部熟面孔都在已播报或冷却期时返回 null，绝不复读同一个人
        val allExhausted = AiCompanionEngine.findFamiliarActorOverlap(
            currentMovie = current,
            watchedPool = watched,
            announcedInWork = setOf("吕严", "张哲华", "马旭东"),
            recentlyMentionedActors = setOf("土豆"),
        )
        assertNull(allExhausted)
    }

    @Test fun portraitCompanionBubbleIsCompactAndMoreTranslucentThanLandscape() {
        val portrait = resolveCompanionBubbleSpec(compactPortrait = true)
        val landscape = resolveCompanionBubbleSpec(compactPortrait = false)
        assertTrue("Portrait bubble must be narrower than landscape", portrait.maxWidthDp < landscape.maxWidthDp && portrait.maxWidthDp <= 224f)
        assertTrue("Portrait bubble must be noticeably translucent (<= 0.45f)", portrait.backgroundAlpha <= 0.45f && portrait.backgroundAlpha < landscape.backgroundAlpha)
        assertTrue("Portrait bubble keeps compact height (<= 2 body lines)", portrait.bodyMaxLines <= 2)
        assertTrue("Portrait padding is tighter than landscape", portrait.horizontalPaddingDp < landscape.horizontalPaddingDp && portrait.verticalPaddingDp < landscape.verticalPaddingDp)
    }

    @Test fun dailyPicksSelectsPlayableUnwatchedTitlesAndDropOffHeuristicRespectsThrottle() {
        val catalog = listOf(
            movie("m1", "已看过喜剧", genres = "喜剧", score = "9.0"),
            movie("m2", "年会不能停！", genres = "喜剧 / 剧情", score = "8.2", episodes = 1),
            movie("m3", "少爷和我", genres = "喜剧 / 奇幻", score = "8.0", episodes = 12),
            movie("m4", "漫长的季节", genres = "悬疑 / 剧情", score = "9.4", episodes = 12),
            movie("m5", "40集深夜大长剧", genres = "爱情", score = "6.5", episodes = 40),
            movie("device:9", "本机隐私", genres = "喜剧", score = "9.9"),
        )
        val favs = listOf(movie("fav1", "大王别慌张", genres = "喜剧"))
        val mems = listOf(AiMemoryItem("id1", AiMemoryCategory.TASTE, "喜欢一本正经胡说八道的喜剧"))
        val picks = AiDailyPicksLogic.selectThreeCandidates(
            catalog = catalog,
            watchedIds = setOf("m1"),
            watchedTitleKeys = setOf(catalog[0].recommendationTitleKey()),
            favoriteMovies = favs,
            feedback = RecommendationFeedbackSnapshot(),
            memories = mems,
            hourOfDay = 23,
            refreshOffset = 0,
        )
        assertEquals(3, picks.size)
        assertTrue(picks.none { it.id == "m1" || it.id.isDeviceMovieId() })
        assertEquals("年会不能停！", picks.first().title)

        val reason = AiDailyPicksLogic.fallbackReason(picks.first(), favs, mems, hourOfDay = 23)
        assertTrue(reason.contains("电影") || reason.contains("凌晨"))

        // Drop-off heuristic: triggers only on early exit (2%-28%, >=45s watch, >=30min cooldown)
        val film = movie("m_test", "测试片")
        val now = 10_000_000L
        assertTrue(AiDailyPicksLogic.shouldAskDropOffFeedback(film, 600_000L, 5_400_000L, 90L, 0L, now))
        assertFalse(AiDailyPicksLogic.shouldAskDropOffFeedback(film, 600_000L, 5_400_000L, 20L, 0L, now)) // too brief
        assertFalse(AiDailyPicksLogic.shouldAskDropOffFeedback(film, 4_000_000L, 5_400_000L, 300L, 0L, now)) // watched >28%
        assertFalse(AiDailyPicksLogic.shouldAskDropOffFeedback(film, 600_000L, 5_400_000L, 90L, now - 5 * 60_000L, now)) // cooldown
        assertFalse(AiDailyPicksLogic.shouldAskDropOffFeedback(movie("device:1", "私密"), 600_000L, 5_400_000L, 90L, 0L, now))
    }

    @Test fun annualLetterInheritsFullMomoPersonaMemoriesAndRemovesWordLimit() {
        val today = LocalDate.of(2026, 12, 30)
        val films = (1..6).map { i -> movie("tvbox:$i", "作品$i") }.associateBy { it.id }
        val days = films.values.mapIndexed { idx, m ->
            DailyWatchBucket("2026-0${idx + 1}-10", 3600L * (7 - idx), mapOf("喜剧" to 3600L), mapOf(m.id to 3600L * (7 - idx)))
        }
        val report = AnnualArchive(days, emptyMap(), emptyList(), listOf(films.getValue("tvbox:1")), today, ZoneOffset.UTC)
            .report(2026, films::get)
        val personal = AnnualPersonalContext(
            memories = listOf(AiMemoryItem("m1", AiMemoryCategory.TASTE, "偏爱荒诞喜剧和紧凑悬疑", "作品1")),
            bond = AiBondStats(totalChats = 25, watchedTogether = listOf("作品1", "作品2")),
            chatHighlights = listOf("【聊《作品1》】观众说：「这反转也太离谱了」；回复摘录：「编剧脑洞确实大」"),
            diarySnippets = listOf("《作品1》（2026-05-01）：笑着笑着竟然被结局戳到了。"),
        )
        val (sys, user) = report.letterRequest(AiPersonaProfile(), recommend = false, personal = personal)
        // Full Momo persona inherited in system prompt
        assertTrue(sys.contains("墨墨 · 人格与行为设定"))
        // User's heartfelt verbatim prompt & unbounded freedom
        assertTrue(user.contains("墨墨，现在是你写年度来信的时间"))
        assertTrue(user.contains("不规定字数，不规定段落，不规定文章结构"))
        assertTrue(user.contains("——墨墨"))
        assertFalse(user.contains("120 到 180 字"))
        // Includes >3 films, long-term memories, real chat excerpts & diary snippets
        assertTrue(user.contains("《作品6》"))
        assertTrue(user.contains("偏爱荒诞喜剧和紧凑悬疑"))
        assertTrue(user.contains("这反转也太离谱了"))
        assertTrue(user.contains("笑着笑着竟然被结局戳到了"))

        // Diary prompt also inherits full Momo persona and real chat/bookmark records
        val (diarySys, diaryUser) = AiViewingDiaryLogic.buildDiaryRequest(
            persona = AiPersonaProfile(),
            movieTitle = "大王别慌张",
            movieMeta = "2024 · 喜剧",
            chatDigest = listOf("观众：「玲珑太好笑了」 -> 搭子：「全剧笑点担当」"),
            bookmarks = emptyList(),
            memories = personal.memories,
        )
        assertTrue(diarySys.contains("墨墨 · 人格与行为设定"))
        assertTrue(diaryUser.contains("大王别慌张") && diaryUser.contains("玲珑太好笑了") && diaryUser.contains("——墨墨"))
    }
}
