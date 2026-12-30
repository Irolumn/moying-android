/*
 * Multi-source, whole-internet search & film intelligence engine for Momo (墨墨).
 * Uses direct Proxy.NO_PROXY HTTPS requests across multiple independent mainland-accessible sites:
 * 1. Baidu Web Search (www.baidu.com) — multi-site articles, Baidu episode summary cards, reviews
 * 2. 360 Mobile Search (m.so.com) — multi-site plot breakdowns, iQIYI/QQ/Douyin episode summaries
 * 3. Douban Rexxar API — full synopsis, actor->character table, FULL plot-rich long reviews & comments
 * 4. Maoyan Film API (m.maoyan.com) — official theatrical synopsis & cast for recent releases
 * 5. Baidu Baike OpenAPI — structured encyclopedia card with film relevance guard
 * 6. Bangumi v0 OpenAPI + Bilibili Articles — anime/series episode plots & deep breakdowns
 * 7. Safe autonomous `readWebpage(url)` — allows Momo to open and read full web articles across rounds.
 */
package com.moying.app

import java.net.InetAddress
import java.net.Proxy
import java.net.URI
import java.net.URLDecoder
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

    private val htmlCommentPattern = Regex("""<!--[\s\S]*?-->""")
    private val algoBlockPattern = Regex("""<li[^>]*b_algo[^>]*>([\s\S]*?)</li>""", RegexOption.IGNORE_CASE)
    private val baiduCardPattern = Regex(
        """<div[^>]*class="[^"]*\bc-container\b[^"]*"[^>]*>([\s\S]*?)(?=<div[^>]*class="[^"]*\bc-container\b|<div\s+id="page"|\z)""",
        RegexOption.IGNORE_CASE,
    )
    private val so360CardPattern = Regex(
        """<div[^>]*class="[^"]*\bg-card\b[^"]*"[^>]*>([\s\S]*?)(?=<div[^>]*class="[^"]*\bg-card\b|</section>|<footer|\z)""",
        RegexOption.IGNORE_CASE,
    )
    private val h2Pattern = Regex("""<h2[^>]*>([\s\S]*?)</h2>""", RegexOption.IGNORE_CASE)
    private val h3Pattern = Regex("""<h3[^>]*>([\s\S]*?)</h3>""", RegexOption.IGNORE_CASE)
    private val headingAnyPattern = Regex("""<h[234][^>]*>([\s\S]*?)</h[234]>""", RegexOption.IGNORE_CASE)
    private val anchorPattern = Regex("""<a[^>]*href="(https?://[^"]+)"[^>]*>([\s\S]*?)</a>""", RegexOption.IGNORE_CASE)
    private val hrefPattern = Regex("""href="(https?://[^"]+)"""", RegexOption.IGNORE_CASE)
    private val embeddedUrlPattern = Regex(""""url"\s*:\s*"(https?://[^"]+)"""")
    private val muUrlPattern = Regex("""mu="(https?://[^"]+)"""", RegexOption.IGNORE_CASE)
    private val dataUrlPattern = Regex("""data-url="(https?://[^"]+)"""", RegexOption.IGNORE_CASE)
    private val paragraphPattern = Regex("""<p[^>]*>([\s\S]*?)</p>""", RegexOption.IGNORE_CASE)
    private val captionPattern = Regex("""<div\s+class="b_caption"[^>]*>([\s\S]*?)</div>""", RegexOption.IGNORE_CASE)
    private val citePattern = Regex("""<cite[^>]*>([\s\S]*?)</cite>""", RegexOption.IGNORE_CASE)
    private val scriptOrStylePattern = Regex("""<(script|style|noscript|header|footer|nav|aside)[^>]*>[\s\S]*?</\1>""", RegexOption.IGNORE_CASE)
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
    private val noiseCardTitles = listOf("为您推荐", "其他人还在搜", "相关推荐", "视频大全", "大家还在搜", "热搜")
    private val filmKeywordMarkers = listOf(
        "电影", "电视剧", "剧集", "动画", "动漫", "微短剧", "网剧", "喜剧", "悬疑", "动作",
        "爱情", "科幻", "纪录片", "恐怖片", "惊悚", "执导", "导演", "主演", "饰", "播出", "上映", "出品", "编剧", "全剧共",
    )
    private val episodePlotHosts = listOf("tvmao.com", "tvsou.com", "tvzn.com", "juqingba.cn", "ijq.tv")
    private val plotReviewSignals = listOf(
        "剧透", "剧情", "结局", "结尾", "开头", "前半段", "后半段", "最后", "反转",
        "解析", "梳理", "故事", "主角", "男主", "女主", "实验室", "真相", "凶手", "伏笔", "名场面",
    )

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

    private fun httpGet(
        url: String,
        ua: String = DESKTOP_UA,
        referer: String = "",
        navHeaders: Boolean = false,
    ): String {
        val builder = Request.Builder()
            .url(url)
            .header("User-Agent", ua)
            .header("Accept", "application/json,text/html,application/xhtml+xml,*/*;q=0.8")
            .header("Accept-Language", "zh-CN,zh;q=0.9,en;q=0.7")
        if (referer.isNotBlank()) builder.header("Referer", referer)
        if (navHeaders) {
            builder.header("Sec-Fetch-Dest", "document")
            builder.header("Sec-Fetch-Mode", "navigate")
            builder.header("Sec-Fetch-Site", "none")
        }
        return runCatching {
            http.newCall(builder.build()).execute().use { resp ->
                if (!resp.isSuccessful) "" else resp.peekBody(640L * 1024L).string()
            }
        }.getOrDefault("")
    }

    /** Non-blocking RAM cache check so sending a question never flashes a transient "翻看资料" state when pre-warmed. */
    fun peekCachedFilmDossier(
        rawTitle: String,
        yearHint: String = "",
        episode: Int? = null,
        metaHint: String = "",
    ): AiFilmDossier? {
        val title = cleanTitleForDouban(rawTitle).trim()
        if (title.isBlank() || title == "本机视频" || title == "未命名影片") return null
        val year = yearRegex.find(yearHint)?.value ?: yearRegex.find(metaHint)?.value.orEmpty()
        val cacheKey = "$title|$year|${episode ?: 0}"
        return synchronized(dossierCache) {
            dossierCache[cacheKey]?.takeIf { System.currentTimeMillis() - it.fetchedAt < 30 * 60_000L }
        }
    }

    /**
     * Pre-fetch a rich, multi-website film & episode dossier for the currently watched title
     * (combining Baidu Web Search, 360 Mobile Search, Douban full plot reviews & credits, Maoyan,
     * Baidu Baike, Bangumi, and Bilibili articles). Cached in memory per (title, episode).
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

        val summary = withTimeoutOrNull(7_000L) {
            coroutineScope {
                val doubanJob = async { fetchDoubanDossierBlock(title, year, isSeries = episode != null) }
                val webMultiJob = async { fetchMultiSitePlotBlock(title, year, episode) }
                val baikeJob = async { fetchBaikeBlock(title, year, metaHint) }
                val maoyanJob = async { if (episode == null) fetchMaoyanBlock(title, year) else "" }
                val bgmJob = async {
                    if (episode != null && episode > 0) {
                        queryBangumiEpisodeSnippet(title, episode)?.let {
                            "第${episode}集剧集库资料（${it.title}）：${it.snippet}"
                        }.orEmpty()
                    } else ""
                }

                val parts = listOfNotNull(
                    doubanJob.await().takeIf { it.isNotBlank() },
                    webMultiJob.await().takeIf { it.isNotBlank() },
                    bgmJob.await().takeIf { it.isNotBlank() },
                    baikeJob.await().takeIf { it.isNotBlank() },
                    maoyanJob.await().takeIf { it.isNotBlank() },
                )
                parts.joinToString("\n").trim().take(4200)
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
     * Multi-website general search invoked by DeepSeek `web_search` tool calls.
     * Queries Baidu Web Search, 360 Mobile Search, Douban (full reviews & credits), Baidu Baike,
     * Bilibili articles, and Bangumi episodes in parallel with relevance + spam filtering.
     */
    suspend fun search(query: String, limit: Int = 8): List<AiWebSnippet> = withContext(Dispatchers.IO) {
        val clean = query.trim().take(100)
        if (clean.isEmpty()) return@withContext emptyList()
        val safeLimit = limit.coerceIn(1, 10)
        val coreSubject = extractCoreQuerySubject(clean)
        val askedEpisode = episodeQueryRegex.find(clean)?.groupValues?.get(1)?.toIntOrNull()

        withTimeoutOrNull(8_000L) {
            coroutineScope {
                val baiduJob = async { queryBaiduWeb(clean, coreSubject, limit = 4) }
                val so360Job = async { querySo360Mobile(clean, coreSubject, limit = 4) }
                val doubanJob = async {
                    if (coreSubject.length >= 2) queryDoubanAsSnippets(coreSubject) else emptyList()
                }
                val baikeJob = async {
                    if (coreSubject.length >= 2) queryBaikeAsSnippet(coreSubject) else null
                }
                val biliJob = async { queryBilibiliArticles(clean, coreSubject, limit = 2) }
                val bgmJob = async {
                    if (coreSubject.length >= 2 && askedEpisode != null) {
                        queryBangumiEpisodeSnippet(coreSubject, askedEpisode)
                    } else null
                }

                val merged = mutableListOf<AiWebSnippet>()
                val seen = hashSetOf<String>()
                fun addIfFresh(item: AiWebSnippet?) {
                    if (item == null || item.snippet.isBlank()) return
                    val key = (item.title.take(22) + "|" + item.snippet.take(32)).lowercase(Locale.ROOT)
                    if (seen.add(key)) merged += item
                }

                // Interleave across multiple distinct websites so the model always sees multi-site viewpoints
                val baiduList = baiduJob.await()
                val so360List = so360Job.await()
                val doubanList = doubanJob.await()
                val biliList = biliJob.await()

                addIfFresh(bgmJob.await())
                baiduList.take(2).forEach(::addIfFresh)
                so360List.take(2).forEach(::addIfFresh)
                doubanList.take(2).forEach(::addIfFresh)
                addIfFresh(baikeJob.await())
                biliList.forEach(::addIfFresh)
                baiduList.drop(2).forEach(::addIfFresh)
                so360List.drop(2).forEach(::addIfFresh)
                doubanList.drop(2).forEach(::addIfFresh)
                merged.take(safeLimit)
            }
        }.orEmpty()
    }

    /**
     * Safe autonomous webpage reader invoked by DeepSeek `read_webpage(url)` tool calls.
     * Follows redirects (including Baidu link redirects) on public HTTP/HTTPS hosts only and
     * extracts clean main-article paragraphs.
     */
    suspend fun readWebpage(rawUrl: String, maxChars: Int = 2200): String = withContext(Dispatchers.IO) {
        val url = rawUrl.trim()
        if (!isSafePublicHttpUrl(url)) {
            return@withContext "无法读取该地址（仅支持公开的 http/https 网页链接）。"
        }
        val html = withTimeoutOrNull(7_000L) {
            httpGet(url, ua = DESKTOP_UA, navHeaders = true)
        }.orEmpty()
        val directBody = if (html.isNotBlank()) extractArticleBodyText(html, maxChars = maxChars) else ""
        val body = if (directBody.length >= 80) {
            directBody
        } else {
            // Fallback to open-source Jina Reader (jina-ai/reader, used by RikkaHub & Cherry Studio) for JS-rendered pages
            val jinaRaw = withTimeoutOrNull(7_000L) {
                httpGet("https://r.jina.ai/$url", ua = BGM_UA)
            }.orEmpty()
            cleanJinaReaderText(jinaRaw, maxChars = maxChars).ifBlank { directBody }
        }
        if (body.length < 40) {
            return@withContext "该网页正文受访问限制或需要脚本渲染，未能提取出有效文章段落，请换一个网页链接或继续用 web_search 查证。"
        }
        val host = extractHostLabel(url)
        "网页正文摘录（来源：$host，仅供参考，聊剧情时注意遵守剧透尺度，且不要在回复里贴网址）：\n$body"
    }

    internal fun cleanJinaReaderText(raw: String, maxChars: Int = 2200): String {
        if (raw.isBlank()) return ""
        val afterMarker = raw.substringAfter("Markdown Content:", raw)
        return afterMarker
            .replace(Regex("""!\[[^\]]*]\([^)]+\)"""), "")
            .replace(Regex("""\[([^\]]+)]\([^)]+\)"""), "$1")
            .replace(Regex("""\n{3,}"""), "\n\n")
            .trim()
            .take(maxChars)
    }

    internal fun isSafePublicHttpUrl(rawUrl: String): Boolean {
        val uri = runCatching { URI(rawUrl.trim()) }.getOrNull() ?: return false
        val scheme = uri.scheme?.lowercase(Locale.ROOT) ?: return false
        if (scheme != "http" && scheme != "https") return false
        val host = uri.host?.lowercase(Locale.ROOT)?.trimEnd('.') ?: return false
        if (host.isBlank() || host == "localhost" || host.endsWith(".local") || host.endsWith(".internal")) return false
        // Reject obvious private / loopback IP literals immediately without DNS
        if (host == "::1" || host.startsWith("[") || host.startsWith("127.") ||
            host.startsWith("10.") || host.startsWith("192.168.") || host.startsWith("169.254.") ||
            host.startsWith("0.") || Regex("""^172\.(1[6-9]|2\d|3[01])\.""").containsMatchIn(host)
        ) return false
        val addr = runCatching { InetAddress.getByName(host) }.getOrNull()
        if (addr != null && (addr.isAnyLocalAddress || addr.isLoopbackAddress || addr.isLinkLocalAddress || addr.isSiteLocalAddress)) {
            return false
        }
        return true
    }

    internal fun extractHostLabel(rawUrl: String): String =
        runCatching { URI(rawUrl.trim()).host.orEmpty().removePrefix("www.") }.getOrDefault("网页")

    // ---- Source 1 & 2: Whole-Internet Baidu Web Search + 360 Mobile Search ----

    private suspend fun fetchMultiSitePlotBlock(title: String, year: String, episode: Int?): String = coroutineScope {
        val query = if (episode != null && episode > 0) {
            "$title 第${episode}集 分集剧情"
        } else {
            listOf(title, year, "剧情 解析 结局").filter { it.isNotBlank() }.joinToString(" ")
        }
        val baiduJob = async { queryBaiduWeb(query, title, limit = 3) }
        val so360Job = async { querySo360Mobile(query, title, limit = 3) }
        val biliJob = async { queryBilibiliArticles(query, title, limit = 2) }

        val snippets = buildList {
            addAll(baiduJob.await())
            addAll(so360Job.await())
            addAll(biliJob.await())
        }.distinctBy { it.title.take(20) }.take(5)
        if (snippets.isEmpty()) return@coroutineScope ""

        // If we got a high-signal episode or plot article URL (tvmao/tvsou/moviewikia/baike.so/etc.), enrich #1 with its real page text!
        val deepCandidate = snippets.firstOrNull { item ->
            item.url.startsWith("http") &&
                (episodePlotHosts.any { it in item.url.lowercase(Locale.ROOT) } ||
                    item.url.contains("moviewikia", ignoreCase = true) ||
                    item.url.contains("baike.so.com", ignoreCase = true))
        }
        val deepExcerpt = if (deepCandidate != null && isSafePublicHttpUrl(deepCandidate.url)) {
            val html = httpGet(deepCandidate.url, ua = DESKTOP_UA, navHeaders = true)
            if (episode != null) extractEpisodePageText(html, title, episode).take(680)
            else extractArticleBodyText(html, maxChars = 680)
        } else ""

        buildString {
            appendLine(if (episode != null) "全网多站第${episode}集剧情与讨论汇总：" else "全网多站剧情解析与影评汇总（百度/360/B站等）：")
            if (deepExcerpt.length >= 80) {
                append("- [").append(extractHostLabel(deepCandidate!!.url)).append(" 正文摘录] ").appendLine(deepExcerpt)
            }
            snippets.forEach { s ->
                append("- [").append(s.source.ifBlank { "全网资料" }).append("] ").append(s.title.take(48))
                append("：").appendLine(s.snippet.take(220))
            }
        }.trim()
    }

    private fun queryBaiduWeb(query: String, coreSubject: String, limit: Int): List<AiWebSnippet> {
        val enc = URLEncoder.encode(query, "UTF-8")
        val html = httpGet(
            "https://www.baidu.com/s?wd=$enc&rn=8",
            ua = DESKTOP_UA,
            navHeaders = true,
        )
        if (html.isEmpty()) return emptyList()
        return parseBaiduHtml(html, coreSubject, limit)
    }

    private fun querySo360Mobile(query: String, coreSubject: String, limit: Int): List<AiWebSnippet> {
        val enc = URLEncoder.encode(query, "UTF-8")
        val html = httpGet(
            "https://m.so.com/s?q=$enc",
            ua = MOBILE_UA,
            navHeaders = true,
        )
        if (html.isEmpty()) return emptyList()
        return parseSo360Html(html, coreSubject, limit)
    }

    internal fun parseBaiduHtml(html: String, coreSubject: String, limit: Int = 5): List<AiWebSnippet> {
        val results = mutableListOf<AiWebSnippet>()
        val seen = hashSetOf<String>()
        for (match in baiduCardPattern.findAll(html)) {
            if (results.size >= limit) break
            val card = match.groupValues[1]
            val h3Raw = h3Pattern.find(card)?.groupValues?.get(1).orEmpty()
            val title = cleanHtmlText(htmlCommentPattern.replace(h3Raw, " ")).take(85)
            if (title.length < 4 || noiseCardTitles.any { it in title }) continue
            if (!seen.add(title.lowercase(Locale.ROOT))) continue

            // Extract real URL before stripping comments (Baidu stores real target URL in SSR comment/mu attr)
            val realUrl = embeddedUrlPattern.find(card)?.groupValues?.get(1)
                ?.takeIf { !it.contains("baidu.com/s") && !it.contains("sf/vsearch") }
                ?: muUrlPattern.find(card)?.groupValues?.get(1)
                ?: hrefPattern.find(h3Raw)?.groupValues?.get(1).orEmpty()

            // Strip HTML comments FIRST so <!--s-data:{...}--> JSON noise never leaks into snippet!
            val withoutHeading = h3Pattern.replaceFirst(card, " ")
            val noComments = htmlCommentPattern.replace(withoutHeading, " ")
            val body = cleanHtmlText(scriptOrStylePattern.replace(noComments, " "))
                .replace("查看此网页的中文翻译，请点击 翻译此页", "")
                .replace("总结全网", "")
                .trim()
                .take(280)
            if (body.length < 20) continue
            // Accept Baidu's own episode summary cards ("这一集主要发生了什么" / "这一集是怎么开始的") directly
            val isEpisodeCard = "这一集" in title
            if (!isEpisodeCard && !isSnippetRelevant(title, body, coreSubject)) continue

            val source = if (realUrl.startsWith("http") && !realUrl.contains("baidu.com/link")) {
                "百度·${extractHostLabel(realUrl)}"
            } else "百度搜索"
            results += AiWebSnippet(title = title, snippet = body, source = source, url = realUrl)
        }
        return results
    }

    internal fun parseSo360Html(html: String, coreSubject: String, limit: Int = 5): List<AiWebSnippet> {
        val results = mutableListOf<AiWebSnippet>()
        val seen = hashSetOf<String>()
        for (match in so360CardPattern.findAll(html)) {
            if (results.size >= limit) break
            val card = match.groupValues[1]
            val headingRaw = headingAnyPattern.find(card)?.groupValues?.get(1)
                ?: anchorPattern.find(card)?.groupValues?.get(2).orEmpty()
            val title = cleanHtmlText(headingRaw).take(85)
            if (title.length < 4 || noiseCardTitles.any { it in title }) continue
            if (!seen.add(title.lowercase(Locale.ROOT))) continue

            val rawHref = dataUrlPattern.find(card)?.groupValues?.get(1)
                ?: hrefPattern.find(card)?.groupValues?.get(1).orEmpty()
            val realUrl = decodeSo360JumpUrl(rawHref)

            val fullText = cleanHtmlText(scriptOrStylePattern.replace(htmlCommentPattern.replace(card, " "), " "))
            val body = fullText.removePrefix(title).trim().take(280)
            if (body.length < 20 || !isSnippetRelevant(title, body, coreSubject)) continue

            val source = if (realUrl.startsWith("http")) "360·${extractHostLabel(realUrl)}" else "360搜索"
            results += AiWebSnippet(title = title, snippet = body, source = source, url = realUrl)
        }
        return results
    }

    internal fun decodeSo360JumpUrl(rawUrl: String): String {
        if (!rawUrl.contains("m.so.com/jump")) return rawUrl
        val uParam = Regex("""[?&]u=([^&]+)""").find(rawUrl)?.groupValues?.get(1) ?: return ""
        val decoded = runCatching { URLDecoder.decode(uParam, "UTF-8") }.getOrDefault("")
        return if (decoded.startsWith("http://") || decoded.startsWith("https://")) decoded else ""
    }

    // ---- Source 3: Douban Rexxar Complete Film Dossier + Full Long Review Bodies ----

    private data class DoubanHit(val id: String, val type: String, val title: String, val year: String)

    private fun resolveDoubanSubject(title: String, year: String, preferSeries: Boolean): DoubanHit? {
        val enc = URLEncoder.encode(title, "UTF-8")
        val rexxarJson = httpGet(
            "https://m.douban.com/rexxar/api/v2/search?q=$enc&type=movie&start=0&count=5",
            ua = MOBILE_UA,
            referer = "https://m.douban.com/search/?query=$enc",
        )
        val hits = parseDoubanSearchHits(rexxarJson).ifEmpty {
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
            val r = async { httpGet("https://m.douban.com/rexxar/api/v2/$resolvedType/${hit.id}/reviews?count=8&order_by=hot", MOBILE_UA, referer) }
            val i = async { httpGet("https://m.douban.com/rexxar/api/v2/$resolvedType/${hit.id}/interests?count=6&order_by=hot", MOBILE_UA, referer) }
            Triple(c.await(), r.await(), i.await())
        }

        val castRoles = parseDoubanCreditsJson(creditsJson)
        val reviewSummaries = parseDoubanReviewEntries(reviewsJson)
        val comments = parseDoubanInterestsJson(interestsJson)

        val chosenReviews = pickPlotRichReviews(reviewSummaries, limit = 2)
        val fullReviews = if (chosenReviews.isNotEmpty()) {
            coroutineScope {
                chosenReviews.map { rv ->
                    async {
                        val fullJson = if (rv.id.isNotBlank()) {
                            httpGet("https://m.douban.com/rexxar/api/v2/review/${rv.id}", MOBILE_UA, referer)
                        } else ""
                        val fullText = parseDoubanFullReviewContent(fullJson).ifBlank { rv.abstract }
                        rv.title to fullText.take(1000)
                    }
                }.map { it.await() }.filter { it.second.length >= 40 }
            }
        } else emptyList()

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
            if (fullReviews.isNotEmpty()) {
                appendLine("豆瓣深度长影评与具体剧情梳理（含真实情节细节，严禁脱离事实自行脑补）：")
                fullReviews.forEach { (rTitle, rBody) ->
                    append("【").append(rTitle).append("】").appendLine(rBody)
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
        val (creditsJson, reviewsJson) = coroutineScope {
            val c = async { httpGet("https://m.douban.com/rexxar/api/v2/$actualType/${hit.id}/credits", MOBILE_UA, referer) }
            val r = async { httpGet("https://m.douban.com/rexxar/api/v2/$actualType/${hit.id}/reviews?count=6&order_by=hot", MOBILE_UA, referer) }
            c.await() to r.await()
        }
        val credits = parseDoubanCreditsJson(creditsJson)
        val picked = pickPlotRichReviews(parseDoubanReviewEntries(reviewsJson), limit = 1)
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
        picked.forEach { rv ->
            val fullBody = if (rv.id.isNotBlank()) {
                parseDoubanFullReviewContent(httpGet("https://m.douban.com/rexxar/api/v2/review/${rv.id}", MOBILE_UA, referer))
            } else ""
            val text = fullBody.ifBlank { rv.abstract }.take(760)
            if (text.length >= 24) {
                out += AiWebSnippet(
                    title = "影评《${rv.title}》",
                    snippet = text,
                    source = "豆瓣长影评全文",
                )
            }
        }
        return out
    }

    // ---- Source 4: Maoyan Film API ----

    private fun fetchMaoyanBlock(title: String, year: String): String {
        val enc = URLEncoder.encode(title, "UTF-8")
        val searchJson = httpGet(
            "https://m.maoyan.com/ajax/search?kw=$enc&cityId=1&stype=-1",
            ua = MOBILE_UA,
            referer = "https://m.maoyan.com/",
        )
        val movieId = parseMaoyanBestId(searchJson, title, year) ?: return ""
        val detailJson = httpGet(
            "https://m.maoyan.com/ajax/detailmovie?movieId=$movieId",
            ua = MOBILE_UA,
            referer = "https://m.maoyan.com/",
        )
        val dra = parseMaoyanDetailSynopsis(detailJson)
        return if (dra.length >= 30) "猫眼官方剧情简介：${dra.take(420)}" else ""
    }

    internal fun parseMaoyanBestId(json: String, title: String, year: String): String? {
        val obj = parseMiniJsonObject(json) ?: return null
        val movies = obj["movies"] as? Map<*, *> ?: return null
        val list = movies["list"] as? List<*> ?: return null
        val norm = normalizeKey(title)
        return list.mapNotNull { raw ->
            val m = raw as? Map<*, *> ?: return@mapNotNull null
            val id = m["id"]?.toString().orEmpty()
            val nm = m.str("nm")
            val frt = m.str("frt")
            if (id.isBlank() || nm.isBlank()) return@mapNotNull null
            var score = 0
            val nn = normalizeKey(nm)
            if (nn == norm) score += 20 else if (norm in nn || nn in norm) score += 10
            if (year.isNotBlank() && year in frt) score += 8
            if (score > 0) id to score else null
        }.maxByOrNull { it.second }?.first
    }

    internal fun parseMaoyanDetailSynopsis(json: String): String {
        val obj = parseMiniJsonObject(json) ?: return ""
        val dm = obj["detailMovie"] as? Map<*, *> ?: return ""
        return dm.str("dra").replace(Regex("""\s+"""), " ").trim()
    }

    // ---- Source 5: Baidu Baike OpenAPI ----

    private fun fetchBaikeBlock(title: String, year: String, metaHint: String): String {
        val enc = URLEncoder.encode(title, "UTF-8")
        val json = httpGet(
            "https://baike.baidu.com/api/openapi/BaikeLemmaCardApi?scope=103&format=json&appid=379020&bk_key=$enc&bk_length=1600",
            ua = DESKTOP_UA,
        )
        val card = parseBaikeCardJson(json) ?: return ""
        if (!isBaikeFilmRelevant(card, year, metaHint)) return ""
        return buildString {
            append("百度百科剧情与人物补充")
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

    // ---- Source 6: Bangumi v0 + Bilibili Articles ----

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

    // ---- Pure Kotlin Parsers, Extractors & Relevance Filters (100% JVM Unit-Testable) ----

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

    internal fun extractArticleBodyText(html: String, maxChars: Int = 2200): String {
        if (html.isBlank()) return ""
        val noNoise = scriptOrStylePattern.replace(htmlCommentPattern.replace(html, " "), " ")
        val paragraphs = paragraphPattern.findAll(noNoise)
            .map { cleanHtmlText(it.groupValues[1]) }
            .filter { p ->
                p.length >= 22 &&
                    !p.contains("版权所有") &&
                    !p.contains("ICP备") &&
                    !p.contains("京公网安备") &&
                    !p.contains("联系我们") &&
                    !p.contains("免责声明") &&
                    !p.contains("登录后")
            }
            .distinct()
            .toList()
        if (paragraphs.isNotEmpty()) {
            val sb = StringBuilder()
            for (p in paragraphs) {
                if (sb.length + p.length + 1 > maxChars && sb.isNotEmpty()) break
                if (sb.isNotEmpty()) sb.append('\n')
                sb.append(p)
            }
            if (sb.length >= 40) return sb.toString().take(maxChars)
        }
        return cleanHtmlText(noNoise).take(maxChars)
    }

    internal fun extractEpisodePageText(html: String, title: String, episode: Int?): String {
        if (html.isBlank()) return ""
        val noNoise = scriptOrStylePattern.replace(htmlCommentPattern.replace(html, " "), " ")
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

    internal data class DoubanReviewEntry(
        val id: String,
        val title: String,
        val abstract: String,
        val spoiler: Boolean = false,
    )

    internal fun parseDoubanReviewEntries(json: String): List<DoubanReviewEntry> {
        val obj = parseMiniJsonObject(json) ?: return emptyList()
        val reviews = obj["reviews"] as? List<*> ?: return emptyList()
        return reviews.mapNotNull { raw ->
            val m = raw as? Map<*, *> ?: return@mapNotNull null
            val id = m["id"]?.toString().orEmpty().trim()
            val title = m.str("title").take(60)
            val abs = m.str("abstract").replace(Regex("""\s+"""), " ").trim().take(320)
            val spoiler = (m["spoiler"] as? Boolean) == true
            if (abs.length < 20) null else DoubanReviewEntry(id, title.ifBlank { "豆瓣长评" }, abs, spoiler)
        }
    }

    internal fun pickPlotRichReviews(entries: List<DoubanReviewEntry>, limit: Int = 2): List<DoubanReviewEntry> {
        if (entries.size <= limit) return entries
        return entries
            .mapIndexed { idx, rv ->
                val text = "${rv.title} ${rv.abstract}"
                var score = plotReviewSignals.count { it in text } * 4
                if (rv.spoiler) score += 6
                score += (entries.size - idx).coerceAtMost(4)
                rv to score
            }
            .sortedByDescending { it.second }
            .take(limit)
            .map { it.first }
    }

    internal fun parseDoubanFullReviewContent(json: String): String {
        val obj = parseMiniJsonObject(json) ?: return ""
        val raw = obj.str("content").ifBlank { obj.str("abstract") }
        if (raw.isBlank()) return ""
        return cleanHtmlText(raw)
    }

    internal fun parseDoubanReviewsJson(json: String): List<Pair<String, String>> =
        parseDoubanReviewEntries(json).take(3).map { it.title to it.abstract.take(260) }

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
            return "全网多源搜索「$query」暂未返回有效结果，请换个更简洁的关键词重试，或诚实告诉观众查不到该细节，切勿编造。"
        }
        return buildString {
            appendLine("全网多源搜索「$query」结果（来自多个独立网站；聊剧情时默认不主动剧透，观众主动问起后续或结局时如实回答；若某条摘要不够细可调用 read_webpage 读取其链接正文，回答里不要贴网址）：")
            snippets.forEachIndexed { idx, item ->
                append(idx + 1).append(". ").append(item.title)
                if (item.source.isNotBlank()) append(" [").append(item.source).append("]")
                if (item.url.startsWith("http")) append(" (url: ").append(item.url.take(180)).append(")")
                appendLine()
                append("   ").appendLine(item.snippet)
            }
        }.trim().take(3600)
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
            pos++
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
            pos++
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
            pos++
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
