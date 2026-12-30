/*
 * Multi-source, zero-extra-API-key film intelligence & web search engine for Momo (墨墨).
 * Uses direct Proxy.NO_PROXY HTTPS requests across mainland-accessible sources:
 * 1. Douban Rexxar API (full synopsis, actor->character table, hot reviews & comments, alias resolution)
 * 2. Baidu Baike OpenAPI (structured film/drama synopsis & character details with relevance guard)
 * 3. Bangumi v0 OpenAPI (episode-by-episode plot summaries & character lists for anime/series)
 * 4. Bilibili article/video search (plot breakdowns with spam filtering) + relevance-verified Bing
 *    with deep episode-plot page extraction (tvmao/tvsou/tvzn).
 */
package com.moying.app

import java.net.Proxy
import java.net.URLEncoder
import java.util.Locale
import java.util.concurrent.TimeUnit
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.async
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeoutOrNull
import okhttp3.OkHttpClient
import okhttp3.Request

internal data class AiWebSnippet(
    val title: String,
    val snippet: String,
    val source: String = "",
    val url: String = "",
)

internal data class AiFilmDossier(
    val title: String,
    val episode: Int?,
    val summaryText: String,
    val fetchedAt: Long = System.currentTimeMillis(),
)

internal object AiWebSearch {
    private const val DESKTOP_UA =
        "Mozilla/5.0 (Windows NT 10.0; Win64; x64) AppleWebKit/537.36 (KHTML, like Gecko) Chrome/131.0.0.0 Safari/537.36"
    private const val MOBILE_UA =
        "Mozilla/5.0 (Linux; Android 14; Pixel 8) AppleWebKit/537.36 (KHTML, like Gecko) Chrome/131.0.0.0 Mobile Safari/537.36"
    private const val BGM_UA = "Moying/3.1 (https://github.com/Irolumn/moying-android)"

    private val algoBlockPattern = Regex("""<li[^>]*b_algo[^>]*>([\s\S]*?)</li>""", RegexOption.IGNORE_CASE)
    private val h2Pattern = Regex("""<h2[^>]*>([\s\S]*?)</h2>""", RegexOption.IGNORE_CASE)
    private val hrefPattern = Regex("""href="(https?://[^"]+)"""", RegexOption.IGNORE_CASE)
    private val paragraphPattern = Regex("""<p[^>]*>([\s\S]*?)</p>""", RegexOption.IGNORE_CASE)
    private val captionPattern = Regex("""<div\s+class="b_caption"[^>]*>([\s\S]*?)</div>""", RegexOption.IGNORE_CASE)
    private val citePattern = Regex("""<cite[^>]*>([\s\S]*?)</cite>""", RegexOption.IGNORE_CASE)
    private val scriptOrStylePattern = Regex("""<(script|style|noscript|header|footer|nav)[^>]*>[\s\S]*?</\1>""", RegexOption.IGNORE_CASE)
    private val tagPattern = Regex("""<[^>]+>""")
    private val whitespacePattern = Regex("""\s+""")
    private val numericEntityPattern = Regex("""&#(x?[0-9a-fA-F]+);""")
    private val yearRegex = Regex("""(?<!\d)(19|20)\d{2}(?!\d)""")
    private val episodeQueryRegex = Regex("""第\s*(\d{1,4})\s*[集话回]""")
    private val fillerWords = setOf(
        "剧情", "分集", "分集剧情", "剧情简介", "剧情介绍", "剧情详解", "解析", "深度解析",
        "角色", "人物", "人物关系", "演员", "演员表", "豆瓣", "评分", "口碑", "影评", "彩蛋",
        "幕后", "花絮", "配乐", "插曲", "电影", "电视剧", "动漫", "动画", "网剧", "短剧",
        "大结局", "结局", "名场面", "台词", "在线观看", "完整版", "最新", "推荐", "高分",
    )
    private val spamMarkers = listOf(
        "网盘", "夸克", "pan.baidu", "quark.cn", "uc网盘", "资源下载", "免费在线观看",
        "4k高清完整版", "4k完整版", "迅雷下载", "磁力", "提取码", "pwd=",
    )
    private val filmKeywordMarkers = listOf(
        "电影", "电视剧", "剧集", "动画", "动漫", "微短剧", "网剧", "喜剧", "悬疑", "动作",
        "爱情", "科幻", "纪录片", "执导", "导演", "主演", "饰", "播出", "上映", "出品", "编剧", "全剧共", "共",
    )
    private val episodePlotHosts = listOf("tvmao.com", "tvsou.com", "tvzn.com", "juqingba.cn", "ijq.tv")

    private val dossierCache = LinkedHashMap<String, AiFilmDossier>(16, 0.75f, true)

    private val http: OkHttpClient by lazy {
        OkHttpClient.Builder()
            .proxy(Proxy.NO_PROXY)
            .connectTimeout(5, TimeUnit.SECONDS)
            .readTimeout(7, TimeUnit.SECONDS)
            .callTimeout(9, TimeUnit.SECONDS)
            .followRedirects(true)
            .build()
    }

    private fun httpGet(url: String, ua: String = DESKTOP_UA, referer: String = ""): String {
        val builder = Request.Builder()
            .url(url)
            .header("User-Agent", ua)
            .header("Accept", "application/json,text/html,application/xhtml+xml,*/*;q=0.8")
            .header("Accept-Language", "zh-CN,zh;q=0.9,en;q=0.7")
        if (referer.isNotBlank()) builder.header("Referer", referer)
        return runCatching {
            http.newCall(builder.build()).execute().use { resp ->
                if (!resp.isSuccessful) "" else resp.peekBody(512L * 1024L).string()
            }
        }.getOrDefault("")
    }

    /**
     * Pre-fetch a rich, structured film & episode dossier for the currently watched title so Momo
     * knows exact character names, full plot, critic/audience iconic scenes, and episode plot beats
     * even before/alongside vision recognition. Cached in memory per (title, episode).
     */
    suspend fun fetchFilmDossier(
        rawTitle: String,
        yearHint: String = "",
        episode: Int? = null,
        metaHint: String = "",
    ): AiFilmDossier? = withContext(Dispatchers.IO) {
        val title = cleanTitleForDouban(rawTitle).trim()
        if (title.isBlank() || title == "本机视频" || title == "未命名影片") return@withContext null
        val year = yearRegex.find(yearHint)?.value ?: yearRegex.find(metaHint)?.value.orEmpty()
        val cacheKey = "$title|$year|${episode ?: 0}"
        synchronized(dossierCache) {
            dossierCache[cacheKey]?.takeIf { System.currentTimeMillis() - it.fetchedAt < 30 * 60_000L }?.let {
                return@withContext it
            }
        }

        val summary = withTimeoutOrNull(5_500L) {
            coroutineScope {
                val doubanJob = async { fetchDoubanDossierBlock(title, year, isSeries = episode != null) }
                val baikeJob = async { fetchBaikeBlock(title, year, metaHint) }
                val episodeJob = async {
                    if (episode != null && episode > 0) fetchEpisodePlotBlock(title, year, episode)
                    else fetchMovieDeepBreakdownBlock(title, year)
                }

                val parts = listOfNotNull(
                    doubanJob.await().takeIf { it.isNotBlank() },
                    baikeJob.await().takeIf { it.isNotBlank() },
                    episodeJob.await().takeIf { it.isNotBlank() },
                )
                parts.joinToString("\n").trim().take(2400)
            }
        }.orEmpty()

        if (summary.isBlank()) return@withContext null
        val dossier = AiFilmDossier(title = title, episode = episode, summaryText = summary)
        synchronized(dossierCache) {
            dossierCache[cacheKey] = dossier
            while (dossierCache.size > 14) {
                val oldestKey = dossierCache.keys.firstOrNull() ?: break
                dossierCache.remove(oldestKey)
            }
        }
        dossier
    }

    /**
     * Multi-source web search invoked by DeepSeek `web_search` tool calls.
     * Combines Douban film intelligence, Baidu Baike, Bilibili plot articles, and relevance-filtered
     * Bing (with automatic deep page extraction for episode-plot sites).
     */
    suspend fun search(query: String, limit: Int = 6): List<AiWebSnippet> = withContext(Dispatchers.IO) {
        val clean = query.trim().take(100)
        if (clean.isEmpty()) return@withContext emptyList()
        val safeLimit = limit.coerceIn(1, 8)
        val coreSubject = extractCoreQuerySubject(clean)
        val askedEpisode = episodeQueryRegex.find(clean)?.groupValues?.get(1)?.toIntOrNull()

        withTimeoutOrNull(7_500L) {
            coroutineScope {
                val doubanJob = async {
                    if (coreSubject.length >= 2) queryDoubanAsSnippets(coreSubject) else emptyList()
                }
                val baikeJob = async {
                    if (coreSubject.length >= 2) queryBaikeAsSnippet(coreSubject) else null
                }
                val biliJob = async {
                    queryBilibiliArticles(clean, coreSubject, limit = 3)
                }
                val bingJob = async {
                    queryBingFilteredAndDeep(clean, coreSubject, askedEpisode, limit = 4)
                }
                val bgmJob = async {
                    if (coreSubject.length >= 2 && askedEpisode != null) {
                        queryBangumiEpisodeSnippet(coreSubject, askedEpisode)
                    } else null
                }

                val merged = mutableListOf<AiWebSnippet>()
                val seen = hashSetOf<String>()
                fun addIfFresh(item: AiWebSnippet?) {
                    if (item == null || item.snippet.isBlank()) return
                    val key = (item.title.take(24) + "|" + item.snippet.take(36)).lowercase(Locale.ROOT)
                    if (seen.add(key)) merged += item
                }

                // Prioritize exact episode plots & structured film data before generic web snippets
                addIfFresh(bgmJob.await())
                bingJob.await().forEach(::addIfFresh)
                doubanJob.await().forEach(::addIfFresh)
                addIfFresh(baikeJob.await())
                biliJob.await().forEach(::addIfFresh)
                merged.take(safeLimit)
            }
        }.orEmpty()
    }

    // ---- Source 1: Douban Rexxar Complete Film Dossier ----

    private data class DoubanHit(val id: String, val type: String, val title: String, val year: String)

    private fun resolveDoubanSubject(title: String, year: String, preferSeries: Boolean): DoubanHit? {
        val enc = URLEncoder.encode(title, "UTF-8")
        // 1. Rexxar mobile search (best alias resolution, e.g. 逃学战警 -> 新扎师兄追女仔)
        val rexxarJson = httpGet(
            "https://m.douban.com/rexxar/api/v2/search?q=$enc&type=movie&start=0&count=5",
            ua = MOBILE_UA,
            referer = "https://m.douban.com/search/?query=$enc",
        )
        val hits = parseDoubanSearchHits(rexxarJson).ifEmpty {
            // 2. Desktop subject_suggest fallback
            val suggestJson = httpGet(
                "https://movie.douban.com/j/subject_suggest?q=$enc",
                ua = DESKTOP_UA,
                referer = "https://movie.douban.com/",
            )
            parseDoubanSuggestHits(suggestJson)
        }
        if (hits.isEmpty()) return null
        val normTitle = normalizeKey(title)
        return hits.maxByOrNull { h ->
            var score = 0
            val nh = normalizeKey(h.title)
            if (nh == normTitle) score += 20
            else if (normTitle in nh || nh in normTitle) score += 10
            if (year.isNotBlank() && h.year == year) score += 12
            if (preferSeries && h.type == "tv") score += 4
            if (!preferSeries && h.type == "movie") score += 3
            score
        }
    }

    private suspend fun fetchDoubanDossierBlock(title: String, year: String, isSeries: Boolean): String {
        val hit = resolveDoubanSubject(title, year, isSeries) ?: return ""
        val primaryType = hit.type.ifBlank { if (isSeries) "tv" else "movie" }
        val altType = if (primaryType == "tv") "movie" else "tv"
        val referer = "https://m.douban.com/movie/subject/${hit.id}/"

        var resolvedType = primaryType
        var detailJson = httpGet("https://m.douban.com/rexxar/api/v2/$primaryType/${hit.id}", MOBILE_UA, referer)
        if (!detailJson.contains("\"intro\"")) {
            val altJson = httpGet("https://m.douban.com/rexxar/api/v2/$altType/${hit.id}", MOBILE_UA, referer)
            if (altJson.contains("\"intro\"")) {
                detailJson = altJson
                resolvedType = altType
            }
        }
        val detail = parseDoubanDetailJson(detailJson)

        val (creditsJson, reviewsJson, interestsJson) = coroutineScope {
            val c = async { httpGet("https://m.douban.com/rexxar/api/v2/$resolvedType/${hit.id}/credits", MOBILE_UA, referer) }
            val r = async { httpGet("https://m.douban.com/rexxar/api/v2/$resolvedType/${hit.id}/reviews?count=3&order_by=hot", MOBILE_UA, referer) }
            val i = async { httpGet("https://m.douban.com/rexxar/api/v2/$resolvedType/${hit.id}/interests?count=6&order_by=hot", MOBILE_UA, referer) }
            Triple(c.await(), r.await(), i.await())
        }

        val castRoles = parseDoubanCreditsJson(creditsJson)
        val reviews = parseDoubanReviewsJson(reviewsJson)
        val comments = parseDoubanInterestsJson(interestsJson)

        return buildString {
            val headerTitle = detail.title.ifBlank { hit.title }
            if (headerTitle.isNotBlank() && !headerTitle.equals(title, ignoreCase = true)) {
                appendLine("豆瓣收录原名/别名：《$headerTitle》${if (hit.year.isNotBlank()) "（${hit.year}）" else ""}")
            }
            if (detail.rating.isNotBlank() || detail.intro.isNotBlank()) {
                append("豆瓣完整简介")
                if (detail.rating.isNotBlank()) append("（评分 ${detail.rating}）")
                append("：").appendLine(detail.intro.take(520))
            }
            if (castRoles.isNotEmpty()) {
                append("主创与角色对照：").appendLine(castRoles.take(10).joinToString("、"))
            }
            if (reviews.isNotEmpty()) {
                appendLine("热门影评核心观点与名场面分析：")
                reviews.take(2).forEach { (rTitle, rAbs) ->
                    append("- ").append(rTitle).append("：").appendLine(rAbs.take(220))
                }
            }
            if (comments.isNotEmpty()) {
                append("观众热议看点与名梗：").appendLine(comments.take(4).joinToString(" ｜ "))
            }
        }.trim()
    }

    private suspend fun queryDoubanAsSnippets(coreTitle: String): List<AiWebSnippet> {
        val hit = resolveDoubanSubject(coreTitle, "", preferSeries = false) ?: return emptyList()
        val type = hit.type.ifBlank { "movie" }
        val referer = "https://m.douban.com/movie/subject/${hit.id}/"
        var actualType = type
        var detailJson = httpGet("https://m.douban.com/rexxar/api/v2/$type/${hit.id}", MOBILE_UA, referer)
        if (!detailJson.contains("\"intro\"")) {
            val alt = if (type == "tv") "movie" else "tv"
            val altJson = httpGet("https://m.douban.com/rexxar/api/v2/$alt/${hit.id}", MOBILE_UA, referer)
            if (altJson.contains("\"intro\"")) {
                detailJson = altJson
                actualType = alt
            }
        }
        val detail = parseDoubanDetailJson(detailJson)
        val credits = parseDoubanCreditsJson(
            httpGet("https://m.douban.com/rexxar/api/v2/$actualType/${hit.id}/credits", MOBILE_UA, referer),
        )
        val reviews = parseDoubanReviewsJson(
            httpGet("https://m.douban.com/rexxar/api/v2/$actualType/${hit.id}/reviews?count=2&order_by=hot", MOBILE_UA, referer),
        )
        val out = mutableListOf<AiWebSnippet>()
        if (detail.intro.isNotBlank() || credits.isNotEmpty()) {
            val body = buildString {
                if (detail.rating.isNotBlank()) append("豆瓣 ${detail.rating} 分。")
                if (detail.intro.isNotBlank()) append(detail.intro.take(360))
                if (credits.isNotEmpty()) append(" 角色表：").append(credits.take(8).joinToString("、"))
            }
            out += AiWebSnippet(
                title = "${detail.title.ifBlank { hit.title }} ${hit.year}".trim(),
                snippet = body.take(520),
                source = "豆瓣影视",
            )
        }
        reviews.take(2).forEach { (rTitle, rAbs) ->
            out += AiWebSnippet(
                title = "影评《$rTitle》",
                snippet = rAbs.take(260),
                source = "豆瓣热门影评",
            )
        }
        return out
    }

    // ---- Source 2: Baidu Baike OpenAPI ----

    private fun fetchBaikeBlock(title: String, year: String, metaHint: String): String {
        val enc = URLEncoder.encode(title, "UTF-8")
        val json = httpGet(
            "https://baike.baidu.com/api/openapi/BaikeLemmaCardApi?scope=103&format=json&appid=379020&bk_key=$enc&bk_length=1600",
            ua = DESKTOP_UA,
        )
        val card = parseBaikeCardJson(json) ?: return ""
        if (!isBaikeFilmRelevant(card, year, metaHint)) return ""
        return buildString {
            append("百科剧情与人物补充")
            if (card.desc.isNotBlank()) append("（").append(card.desc.take(60)).append("）")
            append("：").append(card.abstract.take(520))
        }
    }

    private fun queryBaikeAsSnippet(coreTitle: String): AiWebSnippet? {
        val enc = URLEncoder.encode(coreTitle, "UTF-8")
        val json = httpGet(
            "https://baike.baidu.com/api/openapi/BaikeLemmaCardApi?scope=103&format=json&appid=379020&bk_key=$enc&bk_length=1200",
            ua = DESKTOP_UA,
        )
        val card = parseBaikeCardJson(json) ?: return null
        if (!isBaikeFilmRelevant(card, "", "")) return null
        return AiWebSnippet(
            title = "${card.title}（${card.desc.ifBlank { "百科词条" }}）",
            snippet = card.abstract.take(420),
            source = "百度百科",
        )
    }

    // ---- Source 3: Episode Plots (Bangumi v0 + Bilibili Articles + Verified Episode Page Fetch) ----

    private suspend fun fetchEpisodePlotBlock(title: String, year: String, episode: Int): String = coroutineScope {
        val bgmJob = async { queryBangumiEpisodeSnippet(title, episode) }
        val bingEpJob = async {
            val query = "$title 第${episode}集 分集剧情"
            queryBingFilteredAndDeep(query, title, episode, limit = 2).firstOrNull()
        }
        val biliJob = async {
            queryBilibiliArticles("$title 第${episode}集 剧情", title, limit = 2).firstOrNull()
                ?: queryBilibiliArticles("$title 分集剧情 解析", title, limit = 2).firstOrNull()
        }

        val parts = mutableListOf<String>()
        bgmJob.await()?.let { parts += "第${episode}集剧集资料（${it.title}）：${it.snippet}" }
        bingEpJob.await()?.let { parts += "第${episode}集分集剧情摘录（${it.source.ifBlank { "联网资料" }}）：${it.snippet}" }
        biliJob.await()?.let { parts += "相关剧情解析（${it.title}）：${it.snippet}" }
        parts.joinToString("\n").take(950)
    }

    private suspend fun fetchMovieDeepBreakdownBlock(title: String, year: String): String {
        val q = listOf(title, year, "剧情 解析").filter { it.isNotBlank() }.joinToString(" ")
        val articles = queryBilibiliArticles(q, title, limit = 2)
        if (articles.isEmpty()) return ""
        return buildString {
            appendLine("全网剧情解析摘录：")
            articles.forEach { a ->
                append("- ").append(a.title.take(50)).append("：").appendLine(a.snippet.take(220))
            }
        }.trim()
    }

    private fun queryBangumiEpisodeSnippet(title: String, episode: Int): AiWebSnippet? {
        val enc = URLEncoder.encode(title, "UTF-8")
        val searchJson = httpGet(
            "https://api.bgm.tv/search/subject/$enc?responseGroup=small&max_results=5",
            ua = BGM_UA,
        )
        val subjectId = parseBangumiBestSubjectId(searchJson, title) ?: return null
        val offset = (episode - 2).coerceAtLeast(0)
        val epJson = httpGet(
            "https://api.bgm.tv/v0/episodes?subject_id=$subjectId&type=0&limit=4&offset=$offset",
            ua = BGM_UA,
        )
        val epInfo = parseBangumiEpisodeJson(epJson, episode) ?: return null
        return AiWebSnippet(
            title = "第${episode}集 ${epInfo.name}".trim(),
            snippet = epInfo.desc.take(480),
            source = "Bangumi 剧集库",
        )
    }

    private fun queryBilibiliArticles(query: String, coreSubject: String, limit: Int): List<AiWebSnippet> {
        val enc = URLEncoder.encode(query, "UTF-8")
        val json = httpGet(
            "https://api.bilibili.com/x/web-interface/search/type?search_type=article&keyword=$enc&page=1&page_size=6",
            ua = DESKTOP_UA,
            referer = "https://www.bilibili.com/",
        )
        return parseBilibiliSearchJson(json, coreSubject, limit)
    }

    // ---- Source 4: Relevance-Filtered Bing + Full Episode Plot Page Fetch ----

    private fun queryBingFilteredAndDeep(
        query: String,
        coreSubject: String,
        askedEpisode: Int?,
        limit: Int,
    ): List<AiWebSnippet> {
        val encoded = URLEncoder.encode(query, "UTF-8")
        val url = "https://cn.bing.com/search?q=$encoded&setlang=zh-Hans&mkt=zh-CN"
        val html = httpGet(url, ua = DESKTOP_UA)
        if (html.isEmpty()) return emptyList()
        val rawResults = parseBingHtml(html, limit = 8)
        val relevant = rawResults.filter { isSnippetRelevant(it.title, it.snippet, coreSubject) }
        if (relevant.isEmpty()) return emptyList()

        // If any relevant result is a Chinese episode-plot site (tvmao/tvsou/tvzn), fetch its real plot paragraphs!
        val enriched = mutableListOf<AiWebSnippet>()
        var deepFetched = false
        for (item in relevant.take(limit)) {
            val isEpisodeSite = episodePlotHosts.any { host ->
                item.url.contains(host, ignoreCase = true) || item.source.contains(host, ignoreCase = true)
            }
            if (!deepFetched && isEpisodeSite && item.url.startsWith("http")) {
                deepFetched = true
                val pageHtml = httpGet(item.url, ua = DESKTOP_UA, referer = "https://cn.bing.com/")
                val deepText = extractEpisodePageText(pageHtml, coreSubject, askedEpisode)
                if (deepText.length > item.snippet.length + 40) {
                    enriched += item.copy(snippet = deepText.take(780))
                    continue
                }
            }
            enriched += item
        }
        return enriched
    }

    // ---- Pure Kotlin Parsers & Relevance Filters (100% JVM Unit-Testable) ----

    internal fun extractCoreQuerySubject(query: String): String {
        val noBrackets = query.replace("《", " ").replace("》", " ").replace("\"", " ")
        val noEp = episodeQueryRegex.replace(noBrackets, " ")
        val noYear = yearRegex.replace(noEp, " ")
        val tokens = noYear.split(Regex("""[\s,，、/：:？?！!]+"""))
            .map { it.trim() }
            .filter { it.isNotEmpty() && it !in fillerWords }
        return tokens.firstOrNull().orEmpty().take(30)
    }

    internal fun isSnippetRelevant(title: String, snippet: String, coreSubject: String): Boolean {
        val combined = "$title $snippet"
        val lower = combined.lowercase(Locale.ROOT)
        if (spamMarkers.any { it in lower }) return false
        val cleanCore = normalizeKey(coreSubject)
        if (cleanCore.length < 2) return true
        val cleanTarget = normalizeKey(combined)
        if (cleanCore in cleanTarget) return true
        if (cleanCore.length >= 3) {
            val coreBigrams = (0 until cleanCore.length - 1).map { cleanCore.substring(it, it + 2) }.toSet()
            val hits = coreBigrams.count { it in cleanTarget }
            return hits * 100 >= coreBigrams.size * 65
        }
        return false
    }

    internal fun parseBingHtml(html: String, limit: Int = 5): List<AiWebSnippet> {
        val results = mutableListOf<AiWebSnippet>()
        val seen = hashSetOf<String>()
        for (match in algoBlockPattern.findAll(html)) {
            if (results.size >= limit) break
            val block = match.groupValues[1]
            val h2Raw = h2Pattern.find(block)?.groupValues?.get(1).orEmpty()
            val title = cleanHtmlText(h2Raw).take(90)
            if (title.isBlank() || !seen.add(title.lowercase(Locale.ROOT))) continue
            val href = hrefPattern.find(h2Raw)?.groupValues?.get(1).orEmpty()
            val rawSnippet = paragraphPattern.find(block)?.groupValues?.get(1)
                ?: captionPattern.find(block)?.groupValues?.get(1)
                ?: ""
            val snippet = cleanHtmlText(rawSnippet).take(260)
            if (snippet.isBlank()) continue
            val source = citePattern.find(block)?.groupValues?.get(1)?.let(::cleanHtmlText).orEmpty().take(60)
            results += AiWebSnippet(title = title, snippet = snippet, source = source, url = href)
        }
        return results
    }

    internal fun extractEpisodePageText(html: String, title: String, episode: Int?): String {
        if (html.isBlank()) return ""
        val noNoise = scriptOrStylePattern.replace(html, " ")
        val paragraphs = paragraphPattern.findAll(noNoise)
            .map { cleanHtmlText(it.groupValues[1]) }
            .filter { p ->
                p.length >= 28 &&
                    !p.contains("版权所有") &&
                    !p.contains("ICP备") &&
                    !p.contains("联系我们") &&
                    !p.contains("登录") &&
                    !p.contains("免费播放")
            }
            .toList()
        if (paragraphs.isNotEmpty()) {
            val epTag = episode?.let { "第${it}集" }.orEmpty()
            val startIdx = if (epTag.isNotEmpty()) {
                paragraphs.indexOfFirst { epTag in it }.takeIf { it >= 0 } ?: 0
            } else 0
            val joined = paragraphs.drop(startIdx).take(5).joinToString(" ").take(820)
            if (joined.length >= 28) return joined
        }
        // Fallback: find text right after "第N集" in stripped text and trim common footer boilerplate
        val plain = cleanHtmlText(noNoise)
        val anchor = episode?.let { "第${it}集" } ?: title
        val idx = plain.indexOf(anchor)
        if (idx < 0) return ""
        val tail = plain.substring(idx).take(760)
        val footerIdx = listOf("版权所有", "ICP备", "联系我们").mapNotNull { m -> tail.indexOf(m).takeIf { it > 0 } }.minOrNull()
        return if (footerIdx != null) tail.substring(0, footerIdx).trim() else tail
    }

    internal data class DoubanDetailInfo(val title: String, val rating: String, val intro: String)

    internal fun parseDoubanDetailJson(json: String): DoubanDetailInfo {
        val obj = parseMiniJsonObject(json) ?: return DoubanDetailInfo("", "", "")
        val title = obj.str("title")
        val intro = obj.str("intro").replace(Regex("""\s+"""), " ").trim()
        val ratingObj = obj["rating"] as? Map<*, *>
        val ratingVal = ratingObj?.get("value")?.toString()?.takeIf { (it.toDoubleOrNull() ?: 0.0) in 0.1..10.0 }.orEmpty()
        return DoubanDetailInfo(title = title, rating = ratingVal, intro = intro)
    }

    internal fun parseDoubanCreditsJson(json: String): List<String> {
        val obj = parseMiniJsonObject(json) ?: return emptyList()
        val items = obj["items"] as? List<*> ?: return emptyList()
        val result = mutableListOf<String>()
        for (raw in items) {
            if (result.size >= 12) break
            val m = raw as? Map<*, *> ?: continue
            val name = m.str("name")
            if (name.isBlank()) continue
            val charRaw = m.str("character")
            val roleMatch = Regex("""饰\s*([^)）]+)""").find(charRaw)?.groupValues?.get(1)?.trim()
            val entry = when {
                !roleMatch.isNullOrBlank() -> "$name 饰 $roleMatch"
                "导演" in charRaw -> "$name（导演）"
                "编剧" in charRaw -> "$name（编剧）"
                else -> name
            }
            if (entry !in result) result += entry
        }
        return result
    }

    internal fun parseDoubanReviewsJson(json: String): List<Pair<String, String>> {
        val obj = parseMiniJsonObject(json) ?: return emptyList()
        val reviews = obj["reviews"] as? List<*> ?: return emptyList()
        return reviews.mapNotNull { raw ->
            val m = raw as? Map<*, *> ?: return@mapNotNull null
            val title = m.str("title").take(45)
            val abs = m.str("abstract").replace(Regex("""\s+"""), " ").trim().take(260)
            if (abs.length < 20) null else title.ifBlank { "豆瓣长评" } to abs
        }.take(3)
    }

    internal fun parseDoubanInterestsJson(json: String): List<String> {
        val obj = parseMiniJsonObject(json) ?: return emptyList()
        val list = obj["interests"] as? List<*> ?: return emptyList()
        return list.mapNotNull { raw ->
            val m = raw as? Map<*, *> ?: return@mapNotNull null
            val comment = m.str("comment").replace(Regex("""\s+"""), " ").trim().take(120)
            comment.takeIf { it.length >= 10 }
        }.take(5)
    }

    private fun parseDoubanSearchHits(json: String): List<DoubanHit> {
        val obj = parseMiniJsonObject(json) ?: return emptyList()
        val subjects = obj["subjects"] as? Map<*, *> ?: return emptyList()
        val items = subjects["items"] as? List<*> ?: return emptyList()
        return items.mapNotNull { raw ->
            val m = raw as? Map<*, *> ?: return@mapNotNull null
            val type = m.str("target_type").lowercase(Locale.ROOT)
            if (type != "movie" && type != "tv") return@mapNotNull null
            val target = m["target"] as? Map<*, *> ?: return@mapNotNull null
            val id = target.str("id")
            val title = target.str("title")
            val year = yearRegex.find(target.str("year"))?.value.orEmpty()
            if (id.isBlank() || title.isBlank()) null else DoubanHit(id, type, title, year)
        }
    }

    private fun parseDoubanSuggestHits(json: String): List<DoubanHit> {
        val arr = parseMiniJsonValue(json) as? List<*> ?: return emptyList()
        return arr.mapNotNull { raw ->
            val m = raw as? Map<*, *> ?: return@mapNotNull null
            val id = m.str("id")
            val title = m.str("title")
            val year = yearRegex.find(m.str("year"))?.value.orEmpty()
            val type = if (m.str("episode").isNotBlank()) "tv" else "movie"
            if (id.isBlank() || title.isBlank()) null else DoubanHit(id, type, title, year)
        }
    }

    internal data class BaikeCardInfo(val title: String, val desc: String, val abstract: String)

    internal fun parseBaikeCardJson(json: String): BaikeCardInfo? {
        val obj = parseMiniJsonObject(json) ?: return null
        val title = obj.str("title")
        val desc = obj.str("desc")
        val abs = obj.str("abstract").replace(Regex("""\s+"""), " ").trim()
        if (title.isBlank() || abs.length < 24) return null
        return BaikeCardInfo(title, desc, abs)
    }

    internal fun isBaikeFilmRelevant(card: BaikeCardInfo, year: String, metaHint: String): Boolean {
        val combined = "${card.desc} ${card.abstract}"
        if (year.isNotBlank() && year in combined) return true
        val hitCount = filmKeywordMarkers.count { it in combined }
        if (hitCount >= 2) return true
        // Reject dictionary / historical idioms unless explicitly matching director/cast hint
        if (metaHint.isNotBlank()) {
            val tokens = metaHint.split(Regex("""[·、,，\s：:]+""")).filter { it.length >= 2 }
            if (tokens.any { it in combined }) return true
        }
        return false
    }

    internal data class BangumiEpisodeInfo(val name: String, val desc: String)

    internal fun parseBangumiBestSubjectId(json: String, targetTitle: String): String? {
        val obj = parseMiniJsonObject(json) ?: return null
        val list = obj["list"] as? List<*> ?: return null
        val normTarget = normalizeKey(targetTitle)
        var bestId: String? = null
        var bestScore = 0
        for (raw in list) {
            val m = raw as? Map<*, *> ?: continue
            val type = m["type"]?.toString()?.toIntOrNull() ?: 0
            // 2 = anime, 6 = real/TV drama
            if (type != 2 && type != 6) continue
            val id = m["id"]?.toString().orEmpty()
            val nameCn = normalizeKey(m.str("name_cn"))
            val name = normalizeKey(m.str("name"))
            val score = when {
                nameCn == normTarget || name == normTarget -> 20
                normTarget in nameCn || normTarget in name -> 10
                else -> 0
            }
            if (score > bestScore && id.isNotBlank()) {
                bestScore = score
                bestId = id
            }
        }
        return bestId
    }

    internal fun parseBangumiEpisodeJson(json: String, targetEpisode: Int): BangumiEpisodeInfo? {
        val obj = parseMiniJsonObject(json) ?: return null
        val data = obj["data"] as? List<*> ?: return null
        for (raw in data) {
            val m = raw as? Map<*, *> ?: continue
            val sort = m["sort"]?.toString()?.toDoubleOrNull()?.toInt()
            val ep = m["ep"]?.toString()?.toDoubleOrNull()?.toInt()
            if (sort == targetEpisode || ep == targetEpisode) {
                val name = m.str("name_cn").ifBlank { m.str("name") }
                val desc = m.str("desc").replace(Regex("""\s+"""), " ").trim()
                if (name.isNotBlank() || desc.isNotBlank()) {
                    return BangumiEpisodeInfo(name = name, desc = desc.ifBlank { "本集标题：《$name》" })
                }
            }
        }
        return null
    }

    internal fun parseBilibiliSearchJson(json: String, coreSubject: String, limit: Int): List<AiWebSnippet> {
        val obj = parseMiniJsonObject(json) ?: return emptyList()
        val data = obj["data"] as? Map<*, *> ?: return emptyList()
        val list = data["result"] as? List<*> ?: return emptyList()
        val out = mutableListOf<AiWebSnippet>()
        for (raw in list) {
            if (out.size >= limit) break
            val m = raw as? Map<*, *> ?: continue
            val title = cleanHtmlText(m.str("title")).take(80)
            val desc = cleanHtmlText(m.str("desc").ifBlank { m.str("description") }).take(260)
            if (title.isBlank() || desc.length < 18) continue
            if (!isSnippetRelevant(title, desc, coreSubject)) continue
            out += AiWebSnippet(title = title, snippet = desc, source = "B站剧情专栏")
        }
        return out
    }

    internal fun formatResultsForModel(query: String, snippets: List<AiWebSnippet>): String {
        if (snippets.isEmpty()) {
            return "联网搜索「$query」暂未返回有效结果，请结合自身影视知识诚实作答，不要编造具体细节。"
        }
        return buildString {
            appendLine("联网搜索「$query」摘要（仅供参考，聊剧情时默认不主动剧透，但观众主动问起后续或结局时可如实回答，且不要在回复里贴网址）：")
            snippets.forEachIndexed { idx, item ->
                append(idx + 1).append(". ").append(item.title)
                if (item.source.isNotBlank()) append(" [").append(item.source).append("]")
                appendLine()
                append("   ").appendLine(item.snippet)
            }
        }.trim().take(2600)
    }

    internal fun cleanHtmlText(raw: String): String {
        if (raw.isBlank()) return ""
        val stripped = tagPattern.replace(raw, " ")
        val decoded = decodeHtmlEntities(stripped)
        return whitespacePattern.replace(decoded, " ").trim()
    }

    private fun normalizeKey(text: String): String =
        text.lowercase(Locale.ROOT).replace(Regex("""[^\p{L}\p{N}]"""), "")

    private fun decodeHtmlEntities(input: String): String {
        val named = input
            .replace("&nbsp;", " ")
            .replace("&ensp;", " ")
            .replace("&emsp;", " ")
            .replace("&middot;", "·")
            .replace("&amp;", "&")
            .replace("&lt;", "<")
            .replace("&gt;", ">")
            .replace("&quot;", "\"")
            .replace("&apos;", "'")
            .replace("&#39;", "'")
            .replace("&hellip;", "…")
            .replace("&mdash;", "—")
            .replace("&ndash;", "–")
        return numericEntityPattern.replace(named) { m ->
            val token = m.groupValues[1]
            val code = if (token.startsWith("x", ignoreCase = true)) {
                token.substring(1).toIntOrNull(16)
            } else {
                token.toIntOrNull(10)
            }
            if (code != null && code in 32..0x10FFFF) {
                runCatching { String(Character.toChars(code)) }.getOrDefault(" ")
            } else " "
        }
    }

    // ---- Lightweight pure-Kotlin JSON parser (runs identically on Android & JVM unit tests) ----

    private fun Map<*, *>.str(key: String): String = (this[key] as? String)?.trim().orEmpty()

    private fun parseMiniJsonObject(text: String): Map<String, Any?>? {
        @Suppress("UNCHECKED_CAST")
        return parseMiniJsonValue(text) as? Map<String, Any?>
    }

    private fun parseMiniJsonValue(text: String): Any? {
        val trimmed = text.trim()
        if (trimmed.isEmpty()) return null
        val parser = MiniJsonParser(trimmed)
        return runCatching { parser.readValue() }.getOrNull()
    }

    private class MiniJsonParser(private val s: String) {
        private var pos = 0

        fun readValue(): Any? {
            skipWs()
            if (pos >= s.length) return null
            return when (s[pos]) {
                '{' -> readObject()
                '[' -> readArray()
                '"' -> readString()
                't' -> { pos += 4; true }
                'f' -> { pos += 5; false }
                'n' -> { pos += 4; null }
                else -> readNumber()
            }
        }

        private fun readObject(): Map<String, Any?> {
            pos++ // '{'
            val map = LinkedHashMap<String, Any?>()
            skipWs()
            if (pos < s.length && s[pos] == '}') { pos++; return map }
            while (pos < s.length) {
                skipWs()
                if (pos >= s.length || s[pos] != '"') break
                val key = readString()
                skipWs()
                if (pos < s.length && s[pos] == ':') pos++
                map[key] = readValue()
                skipWs()
                if (pos < s.length && s[pos] == ',') { pos++; continue }
                if (pos < s.length && s[pos] == '}') { pos++; break }
                break
            }
            return map
        }

        private fun readArray(): List<Any?> {
            pos++ // '['
            val list = ArrayList<Any?>()
            skipWs()
            if (pos < s.length && s[pos] == ']') { pos++; return list }
            while (pos < s.length) {
                list += readValue()
                skipWs()
                if (pos < s.length && s[pos] == ',') { pos++; continue }
                if (pos < s.length && s[pos] == ']') { pos++; break }
                break
            }
            return list
        }

        private fun readString(): String {
            pos++ // '"'
            val sb = StringBuilder()
            while (pos < s.length) {
                val c = s[pos++]
                when (c) {
                    '"' -> return sb.toString()
                    '\\' -> if (pos < s.length) {
                        when (val esc = s[pos++]) {
                            '"', '\\', '/' -> sb.append(esc)
                            'n' -> sb.append('\n')
                            'r' -> sb.append('\r')
                            't' -> sb.append('\t')
                            'u' -> if (pos + 4 <= s.length) {
                                s.substring(pos, pos + 4).toIntOrNull(16)?.let { sb.append(it.toChar()) }
                                pos += 4
                            }
                            else -> sb.append(esc)
                        }
                    }
                    else -> sb.append(c)
                }
            }
            return sb.toString()
        }

        private fun readNumber(): String {
            val start = pos
            while (pos < s.length && s[pos] in "-0123456789.eE+") pos++
            return s.substring(start, pos)
        }

        private fun skipWs() {
            while (pos < s.length && s[pos].isWhitespace()) pos++
        }
    }
}
