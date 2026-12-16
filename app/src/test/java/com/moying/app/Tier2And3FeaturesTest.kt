package com.moying.app

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.ByteArrayOutputStream
import java.net.ConnectException
import java.net.InetSocketAddress
import java.net.Proxy
import java.net.SocketTimeoutException
import java.net.URI
import java.util.Base64
import java.util.Calendar
import java.util.zip.Deflater

class Tier2And3FeaturesTest {

    private fun sampleMovie(
        id: String,
        title: String = "影片 $id",
        category: String = "电视剧",
        year: String = "2026",
        genres: String = "科幻、悬疑",
        score: String = "8.4",
        status: String = "更新至18集",
        episodeCount: Int = 18,
    ) = Movie(
        id = id,
        title = title,
        category = category,
        year = year,
        region = "中国大陆",
        genres = genres,
        score = score,
        status = status,
        poster = "",
        backdrop = "",
        synopsis = "",
        episodeCount = episodeCount,
        durationMillis = 2_700_000L,
    )

    // --- 1. 自动追剧未看集数计算 ---
    @Test
    fun seriesTrackingBadge_displaysExactUpdatedAndUnwatchedCount() {
        val series = sampleMovie("tv:1", episodeCount = 18)
        val history = WatchHistory("tv:1", episode = 15, positionMillis = 1_200_000L, durationMillis = 2_700_000L, watchedAt = 1000L)
        val badge = computeSeriesTrackingBadge(series, history, highestJournalEpisode = 15, hasNewUpdate = true)
        assertNotNull(badge)
        assertEquals(3, badge!!.unwatchedCount)
        assertEquals("更新至第 18 集 · 还有 3 集未看", badge.label)

        val singleFilm = sampleMovie("film:1", category = "电影", episodeCount = 1)
        assertNull(computeSeriesTrackingBadge(singleFilm, null, hasNewUpdate = true))

        val untouchedUpdate = computeSeriesTrackingBadge(series, null, highestJournalEpisode = 0, hasNewUpdate = true)
        assertEquals("更新至第 18 集 · 有新集待看", untouchedUpdate?.label)
    }

    // --- 2. 智能推荐 2.0（四维分栏 + 不感兴趣负反馈）---
    @Test
    fun smartRecommendations2_supportsModesAndNotInterestedFeedback() {
        val anchor = sampleMovie("anchor", "星际穿越", "电影", "2014", "科幻、冒险", "9.4", "HD", 1)
        val scifiNew = sampleMovie("m1", "新科幻热播", "电视剧", "2026", "科幻、悬疑", "8.1", "更新至12集", 12)
        val hiddenClassic = sampleMovie("m2", "冷门神作", "电影", "2011", "剧情、悬疑", "9.1", "HD", 1)
        val romance = sampleMovie("m3", "都市爱情", "电视剧", "2025", "爱情", "6.2", "全24集", 24)
        val horrorDismissed = sampleMovie("m4", "恐怖片", "电影", "2026", "恐怖", "5.5", "HD", 1)
        val pool = listOf(romance, horrorDismissed, scifiNew, hiddenClassic)

        val feedback = RecommendationFeedbackSnapshot(
            dismissedMovieIds = setOf("m4"),
            dislikedGenres = mapOf("爱情" to 3),
        )

        val forYou = curateRecommendations(pool, RecommendationMode.FOR_YOU, listOf(anchor), emptyList(), feedback, currentYear = 2026)
        assertFalse(forYou.any { it.id == "m4" })
        assertEquals("m1", forYou.first().id)

        val trending = curateRecommendations(pool, RecommendationMode.TRENDING, emptyList(), emptyList(), feedback, currentYear = 2026)
        assertEquals("m1", trending.first().id)

        val gems = curateRecommendations(pool, RecommendationMode.HIDDEN_GEMS, emptyList(), emptyList(), feedback, currentYear = 2026)
        assertEquals("m2", gems.first().id)

        val similar = curateRecommendations(pool + anchor, RecommendationMode.SIMILAR, listOf(anchor), emptyList(), feedback, similarAnchor = anchor, currentYear = 2026)
        assertFalse(similar.any { it.id == anchor.id })
        assertEquals("m1", similar.first().id)
    }

    // --- 3. 自动换源状态机 ---
    @Test
    fun autoSourceFailover_switchesRouteThenMovieWithCooldownAndReset() {
        val ep1RouteA = Episode(1, "第1集", "https://a.example/1.m3u8")
        val ep1RouteB = Episode(1, "第1集", "https://b.example/1.m3u8")
        val routeA = PlaybackRoute("rA", "线路A", listOf(ep1RouteA))
        val routeB = PlaybackRoute("rB", "线路B", listOf(ep1RouteB))
        val altMovie = sampleMovie("alt:1", "同片源B")
        val altRoute = PlaybackRoute("altR", "备用源", listOf(Episode(1, "第1集", "https://c.example/1.m3u8")))

        val tracker = AutoSourceFailoverTracker(cooldownMillis = 10_000L, maxAttempts = 2)
        tracker.resetForNewEpisode("m:1", "rA")
        assertTrue(tracker.canTrigger(1_000L))

        val routeMatch = tracker.selectFallbackRoute(ep1RouteA, listOf(routeA, routeB))
        assertNotNull(routeMatch)
        assertEquals("rB", routeMatch!!.route.id)
        tracker.recordAttempt(1_000L)

        // 冷却期内拒绝抖动切换
        assertFalse(tracker.canTrigger(5_000L))
        assertTrue(tracker.canTrigger(12_000L))

        // 同片无更多未试线路，进入跨源自动匹配
        assertNull(tracker.selectFallbackRoute(ep1RouteA, listOf(routeA, routeB)))
        val moviePick = tracker.selectFallbackMovie(ep1RouteA, listOf(altMovie)) { listOf(altRoute) }
        assertNotNull(moviePick)
        assertEquals("alt:1", moviePick!!.first.id)
        tracker.recordAttempt(12_000L)

        // 达到上限后停止自动换源
        assertFalse(tracker.canTrigger(30_000L))

        // 稳定播放后重置状态允许后续再次兜底
        tracker.markPlaybackHealthy("alt:1", "altR")
        assertTrue(tracker.canTrigger(35_000L))
    }

    // --- 4. 观看统计与个人观影报告 ---
    @Test
    fun watchStatsEngine_tracksWeeklyTimeStreakAndFavoriteGenres() {
        val cal = Calendar.getInstance().apply {
            set(2026, Calendar.DECEMBER, 13, 20, 0, 0)
            set(Calendar.MILLISECOND, 0)
        }
        val day0 = cal.timeInMillis
        val dayMinus1 = day0 - 86_400_000L
        val dayMinus2 = day0 - 2 * 86_400_000L

        val scifi = sampleMovie("m1", "三体", genres = "科幻、悬疑")
        val comedy = sampleMovie("m2", "喜剧之王", genres = "喜剧")

        var buckets = emptyMap<String, DailyWatchBucket>()
        buckets = WatchStatsEngine.recordDelta(buckets, scifi, 180L, dayMinus2)
        buckets = WatchStatsEngine.recordDelta(buckets, scifi, 240L, dayMinus1)
        buckets = WatchStatsEngine.recordDelta(buckets, comedy, 120L, day0)
        buckets = WatchStatsEngine.recordDelta(buckets, scifi, 300L, day0)

        val report = WatchStatsEngine.buildReport(buckets, day0) { id ->
            if (id == "m1") "三体" else "喜剧之王"
        }
        assertEquals(840L, report.weeklySeconds)
        assertEquals(3, report.weeklyActiveDays)
        assertEquals(3, report.currentStreakDays)
        assertEquals("科幻", report.favoriteGenres.first().genre)
        assertEquals("三体", report.topMovies.first().title)
        assertEquals("14 分钟", WatchStatsEngine.formatDurationZh(report.weeklySeconds))
        assertEquals("1 小时 5 分钟", WatchStatsEngine.formatDurationZh(3900L))
    }

    // --- 5. 片库分组自动归类与手动覆盖 ---
    @Test
    fun libraryCollections_autoClassifiesAndRespectsManualOverride() {
        val movie = sampleMovie("m:1", episodeCount = 10)
        assertEquals(WatchStatusGroup.WANT, LibraryCollectionsLogic.effectiveStatus(movie, null, null))

        val midHistory = WatchHistory("m:1", episode = 4, positionMillis = 500_000L, durationMillis = 2_000_000L, watchedAt = 1L)
        assertEquals(WatchStatusGroup.WATCHING, LibraryCollectionsLogic.effectiveStatus(movie, midHistory, null))

        val finishedHistory = WatchHistory("m:1", episode = 10, positionMillis = 1_990_000L, durationMillis = 2_000_000L, watchedAt = 2L)
        assertEquals(WatchStatusGroup.COMPLETED, LibraryCollectionsLogic.effectiveStatus(movie, finishedHistory, null))

        // 手动分组优先于自动判断
        assertEquals(WatchStatusGroup.WANT, LibraryCollectionsLogic.effectiveStatus(movie, finishedHistory, WatchStatusGroup.WANT))
        assertEquals("周末 补番", LibraryCollectionsLogic.normalizeName("  周末   补番  "))
    }

    // --- 6. 精彩片段书签时间轴标记 ---
    @Test
    fun momentBookmarks_computesTimelineMarkersForMatchingEpisode() {
        val items = listOf(
            MomentBookmark("1", "m1", "片A", "r1", 2, "第2集", 30_000L, 100_000L, "名场面", "", 20L),
            MomentBookmark("2", "m1", "片A", "r1", 2, "第2集", 75_000L, 100_000L, "结局反转", "", 30L),
            MomentBookmark("3", "m1", "片A", "r1", 1, "第1集", 50_000L, 100_000L, "其他集", "", 10L),
        )
        val markers = MomentBookmarksLogic.markerFractionsFor(items, "m1", episode = 2, durationMillis = 100_000L)
        assertEquals(listOf(0.30f, 0.75f), markers)
    }

    // --- 7. 双语字幕 + 台词搜索 ---
    @Test
    fun dualSubtitlesAndDialogueSearch_resolveBothTracksAndLocateCues() {
        val zhSrt = """
            1
            00:00:10,000 --> 00:00:14,000
            不要温和地走进那个良夜

            2
            00:01:02,500 --> 00:01:06,000
            墨菲定律并不意味着坏事一定会发生
        """.trimIndent()
        val enSrt = """
            1
            00:00:10,000 --> 00:00:14,000
            Do not go gentle into that good night

            2
            00:01:02,500 --> 00:01:06,000
            Murphy's law doesn't mean something bad will happen
        """.trimIndent()
        val primary = SubtitleParser.parseText(zhSrt, "zh.srt")
        val secondary = SubtitleParser.parseText(enSrt, "en.srt")
        val style = SubtitleStyleConfig(offsetMillis = 0L, secondaryOffsetMillis = 0L)

        val (top, bottom) = resolveDualSubtitleTexts(primary, secondary, embeddedCueText = null, positionMillis = 12_000L, style = style)
        assertEquals("不要温和地走进那个良夜", top)
        assertEquals("Do not go gentle into that good night", bottom)

        // 外挂 + 内嵌自动双语模式
        val (extTop, embBottom) = resolveDualSubtitleTexts(primary, null, embeddedCueText = "Embedded English", positionMillis = 12_000L, style = style)
        assertEquals("不要温和地走进那个良夜", extTop)
        assertEquals("Embedded English", embBottom)

        // 台词搜索支持中英文与多词匹配并精准返回时间码
        val zhHits = SubtitleSearchEngine.search(primary, secondary, "墨菲 定律")
        assertEquals(1, zhHits.size)
        assertEquals(62_500L, zhHits.first().startMillis)

        val enHits = SubtitleSearchEngine.search(primary, secondary, "gentle night")
        assertEquals(1, enHits.size)
        assertEquals(10_000L, enHits.first().startMillis)
        assertEquals("副字幕", enHits.first().trackLabel)
    }

    // --- 8. 弹幕系统（B站 XML 解析 + 实体还原 + 屏蔽词 + 二分滑窗）---
    @Test
    fun danmakuParser_parsesBiliXmlFiltersKeywordsAndWindowsAccurately() {
        val xml = """
            <?xml version="1.0" encoding="UTF-8"?>
            <i>
              <d p="12.500,1,25,16777215,1700000000,0,abc,1">高能预警 &amp; 前方核能</d>
              <d p="15.000,5,25,16711680,1700000001,0,def,2">剧透警告</d>
              <d p="16.200,4,25,65535,1700000002,0,ghi,3">底部字幕致敬</d>
            </i>
        """.trimIndent()
        val track = DanmakuParser.parseText(xml, "ep1.xml", "本地文件")
        assertEquals(3, track.items.size)
        assertEquals("高能预警 & 前方核能", track.items[0].text)
        assertEquals(DanmakuMode.SCROLL, track.items[0].mode)
        assertEquals(DanmakuMode.TOP, track.items[1].mode)
        assertEquals(DanmakuMode.BOTTOM, track.items[2].mode)

        val visible = mutableListOf<DanmakuItem>()
        DanmakuLayout(
            items = track.items,
            scrollDurationMs = 8_000L,
            showTopBottom = true,
            blockWords = listOf("剧透"),
            maxVisible = 20,
            measureWidth = { 120f },
        ).forEachVisible(17_000L, 1080f, 8) { item, _, _ -> visible.add(item) }
        assertEquals(2, visible.size)
        assertFalse(visible.any { it.text.contains("剧透") })
        assertTrue(DanmakuSourceClient.isDirectDanmakuUrl("https://cdn.example/ep1.xml"))
        assertFalse(DanmakuSourceClient.isDirectDanmakuUrl("https://danmu.example.com"))
    }

    // --- 9. 新数据存储全部纳入备份恢复 ---
    @Test
    fun backupCodec_includesAllNewTier2And3Stores() {
        val stores = AppBackupCodec.SUPPORTED_STORES
        assertTrue(LIBRARY_COLLECTIONS_STORE in stores)
        assertTrue(WATCH_STATS_STORE in stores)
        assertTrue(RECOMMENDATION_FEEDBACK_STORE in stores)
        assertTrue(MOMENT_BOOKMARKS_STORE in stores)
        assertTrue(DANMAKU_PREFS_STORE in stores)
        assertTrue(PROXY_PREFS_STORE in stores)
    }

    // --- 10. 推荐算法回归：真实采集站缺评分/同年份片单下「近期热门」与「冷门佳片」必须显著区分 ---
    @Test
    fun curateRecommendations_trendingAndHiddenGemsDivergeOnSparseCmsCatalog() {
        // 模拟真实 AppleCMS 首屏：90% 影片 vod_score 为空且年份集中在当年（2026）
        val sparsePool = listOf(
            sampleMovie("s01", "热播都市1", "国产剧", "2026", "国产剧", "", "更新至12集", 12),
            sampleMovie("s02", "热播都市2", "国产剧", "2026", "国产剧", "", "更新至08集", 8),
            sampleMovie("s03", "热播都市3", "国产剧", "2026", "国产剧", "", "更新至23集", 23),
            sampleMovie("s04", "热播番剧1", "日韩动漫", "2026", "日韩动漫", "", "更新至10集", 10),
            sampleMovie("s05", "热播都市4", "国产剧", "2026", "国产剧", "", "更新至16集", 16),
            sampleMovie("s06", "热播都市5", "国产剧", "2026", "国产剧", "", "更新至29集", 29),
            sampleMovie("s07", "热播都市6", "国产剧", "2026", "国产剧", "", "更新至14集", 14),
            sampleMovie("s08", "热播都市7", "国产剧", "2026", "国产剧", "", "更新至18集", 18),
            sampleMovie("s09", "经典口碑片", "电影", "2015", "剧情、悬疑", "8.8", "HD", 1),
            sampleMovie("s10", "高分冷门剧", "欧美剧", "2018", "犯罪、悬疑", "7.8", "全10集", 10),
            sampleMovie("s11", "法外狂徒", "剧情片", "2026", "剧情片", "", "正片", 1),
            sampleMovie("s12", "小众纪录片", "纪录片", "2026", "纪录片", "", "HD", 1),
            sampleMovie("s13", "热播都市8", "国产剧", "2026", "国产剧", "", "更新至06集", 6),
            sampleMovie("s14", "独立科幻片", "电影", "2026", "科幻、文艺", "", "BD正片", 1),
            sampleMovie("s15", "战争纪实", "电影", "2026", "战争、历史", "", "正片", 1),
            sampleMovie("s16", "悬疑短剧", "台湾剧", "2026", "悬疑", "", "全8集", 8),
        )
        val trendingTop6 = curateRecommendations(
            sparsePool, RecommendationMode.TRENDING, emptyList(), emptyList(), RecommendationFeedbackSnapshot(), currentYear = 2026
        ).take(6).map { it.id }
        val gemsTop6 = curateRecommendations(
            sparsePool, RecommendationMode.HIDDEN_GEMS, emptyList(), emptyList(), RecommendationFeedbackSnapshot(), currentYear = 2026
        ).take(6).map { it.id }

        assertEquals("s09", gemsTop6.first())
        assertTrue("s10" in gemsTop6)
        assertTrue("s01" in trendingTop6)
        val overlap = trendingTop6.intersect(gemsTop6.toSet())
        assertTrue("近期热门与冷门佳片前6重叠过多: $overlap", overlap.isEmpty())

        // 极端退化场景：全部 16 部影片均无评分且全部为 2026 年，依然不能出现相同排位
        val allZeroScoreSameYear = sparsePool.map { it.copy(score = "", year = "2026") }
        val t2 = curateRecommendations(
            allZeroScoreSameYear, RecommendationMode.TRENDING, emptyList(), emptyList(), RecommendationFeedbackSnapshot(), currentYear = 2026
        ).take(6).map { it.id }
        val g2 = curateRecommendations(
            allZeroScoreSameYear, RecommendationMode.HIDDEN_GEMS, emptyList(), emptyList(), RecommendationFeedbackSnapshot(), currentYear = 2026
        ).take(6).map { it.id }
        assertTrue("无评分同年份片单下近期热门与冷门佳片仍高度重合: ${t2.intersect(g2.toSet())}", t2.intersect(g2.toSet()).size <= 1)
    }

    // --- 11. 内置公开弹幕源解析与解压（Raw DEFLATE B站 XML + Zlib 爱奇艺 XML + 剧集智能排序）---
    @Test
    fun danmakuPublicSources_decompressAndParseBiliIqiyiAndRankCandidates() {
        fun deflate(raw: ByteArray, nowrap: Boolean): ByteArray {
            val deflater = Deflater(Deflater.DEFAULT_COMPRESSION, nowrap)
            deflater.setInput(raw)
            deflater.finish()
            val out = ByteArrayOutputStream()
            val buf = ByteArray(1024)
            while (!deflater.finished()) {
                val n = deflater.deflate(buf)
                if (n > 0) out.write(buf, 0, n)
            }
            deflater.end()
            return out.toByteArray()
        }

        // 默认配置启用内置全网公开弹幕源
        assertEquals(DanmakuSourcePreset.AUTO, DanmakuConfig().sourcePreset)

        // 1. Raw RFC-1951 DEFLATE (comment.bilibili.com/{cid}.xml)
        val biliXml = """<?xml version="1.0" encoding="UTF-8"?><i><d p="10.2,1,25,16777215,1,0,u,1">凡人修仙传封神</d></i>"""
        val rawDeflated = deflate(biliXml.toByteArray(Charsets.UTF_8), nowrap = true)
        val biliTrack = DanmakuParser.parse(rawDeflated, "凡人修仙传", "哔哩哔哩")
        assertEquals(1, biliTrack.items.size)
        assertEquals("凡人修仙传封神", biliTrack.items[0].text)

        // 2. Zlib DEFLATE (cmts.iqiyi.com/bullet/..._300_1.z)
        val iqiyiXml = """
            <?xml version="1.0" encoding="UTF-8"?>
            <danmu><data><entry><list>
              <bulletInfo><content>京海不大，创造神话</content><showTime>12</showTime><color>ff0000</color><position>1</position></bulletInfo>
              <bulletInfo><content>安欣太不容易了</content><showTime>25</showTime><color>ffffff</color><position>0</position></bulletInfo>
            </list></entry></data></danmu>
        """.trimIndent()
        val zlibCompressed = deflate(iqiyiXml.toByteArray(Charsets.UTF_8), nowrap = false)
        val iqiyiTrack = DanmakuParser.parse(zlibCompressed, "狂飙 · 第 1 集", "爱奇艺")
        assertEquals(2, iqiyiTrack.items.size)
        assertEquals("京海不大，创造神话", iqiyiTrack.items[0].text)
        assertEquals(DanmakuMode.TOP, iqiyiTrack.items[0].mode)
        assertEquals(0xFFFF0000.toInt(), iqiyiTrack.items[0].colorArgb)
        assertEquals(25_000L, iqiyiTrack.items[1].timeMillis)

        // 3. 多平台候选按片名匹配 + 当前集数置顶
        val candidates = listOf(
            DanmakuEpisodeCandidate("v1", "狂飙花絮", "第 1 集", DanmakuProviderKind.TENCENT_VID, "腾讯", 1),
            DanmakuEpisodeCandidate("v2", "狂飙", "第 1 集", DanmakuProviderKind.IQIYI_TVID, "爱奇艺", 1),
            DanmakuEpisodeCandidate("v3", "狂飙", "第 5 集", DanmakuProviderKind.IQIYI_TVID, "爱奇艺", 5),
            DanmakuEpisodeCandidate("v4", "狂飙", "第 5 集", DanmakuProviderKind.BILIBILI_CID, "B站", 5),
        )
        val ranked = DanmakuSourceClient.rankCandidates(candidates, "狂飙", preferredEpisode = 5)
        assertEquals("v4", ranked[0].episodeId)
        assertEquals("v3", ranked[1].episodeId)

        // 4. B站链接识别与 HTML 高亮清洗
        assertEquals("凡人修仙传", DanmakuSourceClient.cleanHtmlTags("""<em class="keyword">凡人修仙传</em>"""))
        assertEquals(12, DanmakuSourceClient.extractEpisodeNumber("第12集"))
        assertTrue(DanmakuSourceClient.isDirectDanmakuUrl("https://www.bilibili.com/video/BV1xx411c7mD"))
        assertTrue(DanmakuSourceClient.extractBilibiliDirectTarget("https://www.bilibili.com/bangumi/play/ep733316") is DanmakuSourceClient.BiliDirectTarget.EpId)
    }

    // --- 12. 内置 Clash (Mihomo) 代理配置生成、订阅校验与动态分流器 ---
    @Test
    fun proxyAccelerator_buildsValidMihomoConfigNormalizesSubscriptionsAndRoutesCorrectly() {
        // 1. 输入类型识别
        assertEquals(ClashConfigBuilder.InputKind.HTTP_URL, ClashConfigBuilder.detectInputKind("https://sub.example.com/api/v1/client/subscribe?token=abc"))
        assertEquals(ClashConfigBuilder.InputKind.RAW_YAML, ClashConfigBuilder.detectInputKind("proxies:\n  - name: HK-01\n    type: ss"))
        assertEquals(ClashConfigBuilder.InputKind.NODE_URIS, ClashConfigBuilder.detectInputKind("vless://uuid@example.com:443#HK\nhy2://pass@example.com:443#JP"))
        assertEquals(ClashConfigBuilder.InputKind.BASE64_PAYLOAD, ClashConfigBuilder.detectInputKind("dm1lc3M6Ly9leUp6SWpvaU1TSjlmUT09Cg=="))
        assertEquals(ClashConfigBuilder.InputKind.INVALID, ClashConfigBuilder.detectInputKind("hello world"))

        // 2. 订阅校验与嵌套 proxy-providers 提取
        val nestedYaml = """
            proxy-providers:
              airport:
                type: http
                url: "https://cdn.example.com/nodes.yaml"
        """.trimIndent()
        assertEquals("https://cdn.example.com/nodes.yaml", ClashConfigBuilder.extractNestedProviderUrl(nestedYaml))

        val normalizedUris = ClashConfigBuilder.normalizeProviderPayload("ss://YWVzLTEyOC1nY206cGFzcw@1.2.3.4:443#HK")
        assertFalse(normalizedUris.contains("ss://")) // 已转 Base64 供 Mihomo Subscription Vault 解析

        val htmlRejected = runCatching { ClashConfigBuilder.normalizeProviderPayload("<!DOCTYPE html><html><body>403</body></html>") }.isFailure
        assertTrue(htmlRejected)

        // 3. 运行时配置零 GeoIP 依赖且仅监听回环地址
        val yaml = ClashConfigBuilder.buildRuntimeConfigYaml(17890, 19090, "secret123")
        assertTrue(yaml.contains("mixed-port: 17890"))
        assertTrue(yaml.contains("bind-address: 127.0.0.1"))
        assertTrue(yaml.contains("external-controller: 127.0.0.1:19090"))
        assertTrue(yaml.contains("secret: \"secret123\""))
        assertFalse(yaml.contains("GEOIP"))
        assertFalse(yaml.contains("GEOSITE"))

        // 4. 机场流量头解析
        val info = ClashConfigBuilder.formatSubscriptionUserInfo("upload=1073741824; download=2147483648; total=107374182400")
        assertEquals("流量已用 3.0 GB / 100.0 GB", info)

        // 5. 动态 ProxySelector：回环/局域网永远直连，按分流范围决定片源与弹幕路由
        try {
            val localProxy = Proxy(Proxy.Type.HTTP, InetSocketAddress("127.0.0.1", 17890))
            MoyingProxySelector.updateRoute(localProxy, ProxyScope.SOURCES_AND_VIDEO)

            assertEquals(Proxy.NO_PROXY, MoyingProxySelector.select(URI("http://127.0.0.1:19090/proxies")).first())
            assertEquals(Proxy.NO_PROXY, MoyingProxySelector.select(URI("http://192.168.1.88:8008/dlna")).first())
            assertEquals(Proxy.NO_PROXY, MoyingProxySelector.select(URI("https://comment.bilibili.com/1176840.xml")).first())
            assertEquals(localProxy, MoyingProxySelector.select(URI("https://bfzyapi.com/api.php/provide/vod")).first())

            MoyingProxySelector.updateRoute(localProxy, ProxyScope.ALL_TRAFFIC)
            assertEquals(localProxy, MoyingProxySelector.select(URI("https://comment.bilibili.com/1176840.xml")).first())
            assertEquals(Proxy.NO_PROXY, MoyingProxySelector.select(URI("http://10.0.0.5:8080/stream")).first())
        } finally {
            MoyingProxySelector.clearRoute()
        }
        assertEquals(Proxy.NO_PROXY, MoyingProxySelector.select(URI("https://bfzyapi.com/api.php/provide/vod")).first())
    }

    // --- 13. 首选应用内 Hosts + DoH 解析与通配符/抗污染规则 ---
    @Test
    fun hostsDns_isPreferredDefaultAndResolvesExactWildcardAndRemoteRules() {
        // 默认首选模式为 Hosts / DoH
        assertEquals(ProxyMode.HOSTS_DOH, ProxyConfig().mode)
        assertEquals(ProxyMode.HOSTS_DOH, ProxyMode.entries.first())

        // 1. 解析标准 Hosts（含多域名、注释、通配符）并过滤污染假 IP（0.0.0.0 / 28.0.0.25）
        val hostsRaw = """
            # 片源优选 IP
            104.18.1.1 bfzyapi.com api.bfzyapi.com
            104.18.2.2 *.suoniapi.com
            28.0.0.25 poisoned.example.com
            0.0.0.0 blocked.example.com
        """.trimIndent()
        val table = HostsRuleTable.parse(hostsRaw)
        assertEquals(3, table.ruleCount)
        assertEquals(listOf("104.18.1.1"), table.lookupIps("BFZYAPI.COM"))
        assertEquals(listOf("104.18.1.1"), table.lookupIps("api.bfzyapi.com"))
        assertEquals(listOf("104.18.2.2"), table.lookupIps("cdn.suoniapi.com"))
        assertTrue(table.lookupIps("suoniapi.com").isEmpty())
        assertTrue(table.lookupIps("poisoned.example.com").isEmpty())
        assertTrue(table.lookupIps("blocked.example.com").isEmpty())

        // 2. 自定义 Hosts 优先级高于远端 Hosts（如 GitHub520）
        val remoteRaw = """
            140.82.113.26 github.com
            104.18.9.9 bfzyapi.com
        """.trimIndent()
        try {
            MoyingHostsDns.configure(
                enabled = true,
                useDoh = false,
                customHostsRaw = hostsRaw,
                remoteHostsRaw = remoteRaw,
            )
            val customHit = MoyingHostsDns.lookup("bfzyapi.com")
            assertEquals("104.18.1.1", customHit.first().hostAddress)
            assertEquals("bfzyapi.com", customHit.first().hostName)

            val remoteHit = MoyingHostsDns.lookup("github.com")
            assertEquals("140.82.113.26", remoteHit.first().hostAddress)

            val wildcardHit = MoyingHostsDns.lookup("v2.suoniapi.com")
            assertEquals("104.18.2.2", wildcardHit.first().hostAddress)
        } finally {
            MoyingHostsDns.disable()
        }
    }

    // --- 14. Clash 订阅导入审计全场景回归（独立缓存键 / 多远程提供器 / proxy-groups 含 proxies / 行内 YAML / 带注释节点 / Base64 过期提示拦截 / 错误分类）---
    @Test
    fun clashConfigBuilder_fixesAllSixSubscriptionAuditCasesAndErrorClassification() {
        // 1. 独立订阅缓存键：不同 URL 绝对隔离，空白差异归一化
        val keyA = ClashConfigBuilder.subscriptionCacheKey("https://sub-a.example/clash")
        val keyB = ClashConfigBuilder.subscriptionCacheKey("https://sub-b.example/clash")
        assertFalse(keyA == keyB)
        assertEquals(keyA, ClashConfigBuilder.subscriptionCacheKey("  https://sub-a.example/clash \r\n"))

        // 2. 包含多个远程 proxy-providers + proxy-groups 内含缩进 proxies:（且不串入 rule-providers）
        val multiProviderYaml = """
            proxy-providers:
              hk-provider:
                type: http
                url: "https://a.example/hk.yaml"
                interval: 3600
              jp-provider:
                type: http
                url: 'https://b.example/jp.yaml'
              sg-provider: {type: http, url: https://c.example/sg.yaml}
            proxy-groups:
              - name: Proxy
                type: select
                proxies:
                  - DIRECT
                use:
                  - hk-provider
            rule-providers:
              reject:
                type: http
                url: "https://rules.example/reject.yaml"
        """.trimIndent()
        assertFalse("proxy-groups 内缩进的 proxies: 不能误判为顶层内联节点", ClashConfigBuilder.hasTopLevelInlineProxies(multiProviderYaml))
        assertEquals(
            listOf("https://a.example/hk.yaml", "https://b.example/jp.yaml", "https://c.example/sg.yaml"),
            ClashConfigBuilder.extractRemoteProviderUrls(multiProviderYaml),
        )

        // 同时拥有顶层 proxies: 和远程 proxy-providers: 时两者都要保留
        val hybridYaml = """
            proxies:
              - name: Local-HK
                type: ss
                server: 1.2.3.4
                port: 443
            proxy-providers:
              remote1:
                type: http
                url: https://remote.example/nodes.yaml
        """.trimIndent()
        assertTrue(ClashConfigBuilder.hasTopLevelInlineProxies(hybridYaml))
        assertEquals(listOf("https://remote.example/nodes.yaml"), ClashConfigBuilder.extractRemoteProviderUrls(hybridYaml))

        // 3. 行内流式 YAML & 无头 YAML 节点列表
        val inlineArray = """proxies: [{name: HK, type: ss, server: 1.2.3.4, port: 443, cipher: aes-128-gcm, password: pwd}]"""
        assertEquals(ClashConfigBuilder.InputKind.RAW_YAML, ClashConfigBuilder.detectInputKind(inlineArray))
        assertTrue(ClashConfigBuilder.hasTopLevelInlineProxies(inlineArray))
        assertTrue(ClashConfigBuilder.normalizeProviderPayload(inlineArray).contains("HK"))

        val inlineRoot = """{"proxies": [{"name": "JP", "type": "trojan", "server": "2.2.2.2", "port": 443}]}"""
        assertEquals(ClashConfigBuilder.InputKind.RAW_YAML, ClashConfigBuilder.detectInputKind(inlineRoot))
        assertTrue(ClashConfigBuilder.hasTopLevelInlineProxies(inlineRoot))

        val bareList = """- {name: SG, type: ss, server: 3.3.3.3, port: 443, cipher: aes-128-gcm, password: pwd}"""
        assertEquals(ClashConfigBuilder.InputKind.RAW_YAML, ClashConfigBuilder.detectInputKind(bareList))
        assertTrue(ClashConfigBuilder.normalizeProviderPayload(bareList).startsWith("proxies:\n"))

        // 4. 带注释的节点列表
        val commentedNodes = """
            # 我的高速节点
            // 更新于 2026-12-13
            ss://YWVzLTEyOC1nY206cGFzcw@1.2.3.4:443#HK-01
            ; 备用节点
            vless://11111111-1111-1111-1111-111111111111@2.2.2.2:443#JP-01
        """.trimIndent()
        assertEquals(ClashConfigBuilder.InputKind.NODE_URIS, ClashConfigBuilder.detectInputKind(commentedNodes))
        val normalizedCommented = ClashConfigBuilder.normalizeProviderPayload(commentedNodes)
        val decodedBack = ClashConfigBuilder.decodeBase64Flexible(normalizedCommented).orEmpty()
        assertFalse(decodedBack.contains("# 我的高速节点"))
        assertTrue(decodedBack.contains("ss://"))
        assertTrue(decodedBack.contains("vless://"))

        // 5. Base64 编码的过期提示 / 乱码必须被精准拦截，不再伪装成有效订阅！
        val expiredB64 = Base64.getEncoder().encodeToString("您的订阅已过期，请前往官网续费".toByteArray(Charsets.UTF_8))
        val expiredErr = runCatching { ClashConfigBuilder.normalizeProviderPayload(expiredB64) }.exceptionOrNull()
        assertTrue(expiredErr is ProxyOperationException)
        assertEquals(ProxyFailureKind.SUBSCRIPTION_EXPIRED, (expiredErr as ProxyOperationException).kind)

        val garbageB64 = Base64.getEncoder().encodeToString("hello this is not a proxy subscription".toByteArray(Charsets.UTF_8))
        val garbageErr = runCatching { ClashConfigBuilder.normalizeProviderPayload(garbageB64) }.exceptionOrNull()
        assertTrue(garbageErr is ProxyOperationException)
        assertEquals(ProxyFailureKind.FORMAT_INVALID, (garbageErr as ProxyOperationException).kind)

        // Base64 编码的完整 Clash YAML（含远程提供器）可正确解包
        val b64Yaml = Base64.getEncoder().encodeToString(multiProviderYaml.toByteArray(Charsets.UTF_8))
        val unwrapped = ClashConfigBuilder.unwrapBase64YamlIfNeeded(b64Yaml)
        assertEquals(3, ClashConfigBuilder.extractRemoteProviderUrls(unwrapped).size)

        // 6. 多 provider 运行时配置生成 & 错误分类
        val multiCfg = ClashConfigBuilder.buildRuntimeConfigYaml(
            mixedPort = 17890,
            controllerPort = 19090,
            secret = "sec",
            providerFileNames = listOf("provider_0.yaml", "provider_1.yaml", "provider_2.yaml"),
        )
        assertTrue(multiCfg.contains("sub_0:") && multiCfg.contains("sub_1:") && multiCfg.contains("sub_2:"))
        assertTrue(multiCfg.contains("path: ./provider_2.yaml"))

        assertEquals(ProxyFailureKind.NETWORK_TIMEOUT, ClashConfigBuilder.classifyDownloadException(SocketTimeoutException("timeout")).kind)
        assertEquals(ProxyFailureKind.NETWORK_CONNECT, ClashConfigBuilder.classifyDownloadException(ConnectException("Failed to connect to sub.example/127.0.0.1:443")).kind)
        assertTrue(ClashConfigBuilder.isSubscriptionHeaderExpired("upload=10; download=90; total=100; expire=1900000000", nowMillis = 1_700_000_000_000L))
        assertTrue(ClashConfigBuilder.isSubscriptionHeaderExpired("upload=1; download=1; total=100; expire=1600000000", nowMillis = 1_700_000_000_000L))
    }

    @Test
    fun clashRuntimeConfig_enablesAndroidSafeDnsAndSanitizesVlessFlowNone() {
        val cfg = ClashConfigBuilder.buildRuntimeConfigYaml(17890, 19090, "sec123")
        // 必须启用内置纯 IP + DoH DNS（Android 无 /etc/resolv.conf，关闭 DNS 会导致全部域名节点回退 [::1]:53 超时）
        assertTrue(cfg.contains("dns:\n  enable: true") || cfg.contains("dns:\r\n  enable: true"))
        assertTrue(cfg.contains("default-nameserver:"))
        assertTrue(cfg.contains("proxy-server-nameserver:"))
        assertTrue(cfg.contains("119.29.29.29"))
        assertTrue(cfg.contains("223.5.5.5"))
        assertTrue(cfg.contains("https://1.12.12.12/dns-query"))
        // 对齐 FlClash 性能与测速默认参数
        assertTrue(cfg.contains("unified-delay: true"))
        assertTrue(cfg.contains("tcp-concurrent: true"))
        assertTrue(cfg.contains("keep-alive-idle: 15"))
        assertTrue(cfg.contains("https://www.gstatic.com/generate_204"))
        assertFalse(cfg.contains("global-client-fingerprint:"))
        assertTrue(cfg.contains("allow-lan: false"))
        assertTrue(cfg.contains("bind-address: 127.0.0.1"))
        // 不绑定 listen 端口，避免无 Root 占用 53 端口冲突
        assertFalse(cfg.contains("listen:"))
        assertFalse(cfg.contains("GEOIP"))

        // 清理 VLESS 链接中的无效 flow=none，保留合法的 xtls-rprx-vision
        val wsUri = "vless://uuid@example.com:443?security=tls&type=ws&flow=none&sni=a.example.com#HK"
        assertEquals(
            "vless://uuid@example.com:443?security=tls&type=ws&sni=a.example.com#HK",
            ClashConfigBuilder.sanitizeNodeUri(wsUri),
        )
        val firstParamUri = "vless://uuid@example.com:443?flow=none&type=ws#TW"
        assertEquals(
            "vless://uuid@example.com:443?type=ws#TW",
            ClashConfigBuilder.sanitizeNodeUri(firstParamUri),
        )
        val lastParamUri = "vless://uuid@example.com:443?type=ws&flow=none#SG"
        assertEquals(
            "vless://uuid@example.com:443?type=ws#SG",
            ClashConfigBuilder.sanitizeNodeUri(lastParamUri),
        )
        val visionUri = "vless://uuid@example.com:443?security=reality&flow=xtls-rprx-vision&sni=d1.awsstatic.com#JP"
        assertEquals(visionUri, ClashConfigBuilder.sanitizeNodeUri(visionUri))
    }

    @Test
    fun clashDelayUrls_useMihomoProviderAndGroupRoutesCorrectly() {
        val groupUrl = ClashConfigBuilder.buildGroupDelayUrl(19090, ClashConfigBuilder.AUTO_GROUP, timeoutMs = 6000)
        assertTrue(groupUrl.startsWith("http://127.0.0.1:19090/group/"))
        assertTrue(groupUrl.contains("/delay?timeout=6000&url="))
        assertFalse(groupUrl.contains("+"))

        val providerNode = ProxyNodeInfo(name = "香港 CF", type = "Vless", providerName = "sub_0")
        val providerUrl = ClashConfigBuilder.buildNodeDelayProbeUrl(19090, providerNode, timeoutMs = 6000)
        assertTrue(providerUrl.startsWith("http://127.0.0.1:19090/providers/proxies/sub_0/"))
        assertTrue(providerUrl.contains("%20CF/healthcheck?timeout=6000&url="))
        assertFalse(providerUrl.contains("/proxies/%E9%A6%99"))

        val directNode = ProxyNodeInfo(name = "HK-Direct", type = "Vless", providerName = "")
        val directUrl = ClashConfigBuilder.buildNodeDelayProbeUrl(19090, directNode, timeoutMs = 5000)
        assertTrue(directUrl.startsWith("http://127.0.0.1:19090/proxies/HK-Direct/delay?timeout=5000&url="))
    }
}
