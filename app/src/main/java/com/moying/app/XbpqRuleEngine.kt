package com.moying.app

import java.net.URI
import java.net.URLDecoder
import java.net.URLEncoder
import java.util.Base64
import java.util.Locale

internal data class XbpqCategory(
    val id: String,
    val name: String,
)

internal data class XbpqListItem(
    val title: String,
    val detailUrl: String,
    val posterUrl: String,
    val subtitle: String,
)

internal data class XbpqDetailResult(
    val synopsis: String,
    val director: String,
    val actor: String,
    val status: String,
    val genres: String,
    val region: String,
    val year: String,
    val routes: List<PlaybackRoute>,
)

internal data class XbpqDirectMedia(
    val url: String,
    val headers: Map<String, String> = emptyMap(),
)

/**
 * 纯 Kotlin 声明式 XBPQ 规则配置模型（无任何第三方 .jar 字节码执行，零 Android 依赖）。
 */
internal data class XbpqRule(
    val siteName: String,
    val homeUrl: String,
    val headers: Map<String, String>,
    val categories: List<XbpqCategory>,
    val categoryUrlTemplate: String,
    val searchUrlTemplate: String,
    val secondCut: String,
    val listRule: String,
    val titleRule: String,
    val picRule: String,
    val linkRule: String,
    val subtitleRule: String,
    val linkPrefix: String,
    val linkSuffix: String,
    val searchSecondCut: String,
    val searchListRule: String,
    val searchTitleRule: String,
    val searchPicRule: String,
    val searchLinkRule: String,
    val searchSubtitleRule: String,
    val synopsisRule: String,
    val directorRule: String,
    val actorRule: String,
    val statusRule: String,
    val genreRule: String,
    val regionRule: String,
    val yearRule: String,
    val routeSecondCut: String,
    val routeListRule: String,
    val routeTitleRule: String,
    val playSecondCut: String,
    val playArrayRule: String,
    val playListRule: String,
    val playTitleRule: String,
    val playLinkRule: String,
    val playLinkPrefix: String,
    val playLinkSuffix: String,
    val sniffKeywords: List<String>,
    val excludeKeywords: List<String>,
)

/**
 * 纯 Kotlin XBPQ 声明式网页规则解析引擎：
 * - 完整支持 `A&&B` 截取、`||` 回退、`[不包含:...]`、`[包含:...]`、`[替换:A>>B#C>>D]`、`[排序:A>B>C]`、`二次截取`；
 * - 完整支持 `分类`（`名称$ID#...`）与 `分类`+`分类值`（`名称&...` + `ID&...`）双写法；
 * - 支持播放页 `player_aaaa`（含 encrypt=0/1/2）及直链 `.m3u8`/`.mp4` 快速免嗅提取，未命中时再交由 WebViewMediaSniffer 兜底。
 */
internal object XbpqRuleEngine {
    const val DefaultBrowserUserAgent =
        "Mozilla/5.0 (Windows NT 10.0; Win64; x64) AppleWebKit/537.36 (KHTML, like Gecko) Chrome/131.0.0.0 Safari/537.36"
    const val SniffResolverTemplate = "xbpq://sniff?url={url}"

    private val ModifierRegex = Regex("""\[(不包含|包含|替换|排序|跳转):([^\]]*)]""")
    private val HtmlTagRegex = Regex("<[^>]+>")
    private val WhitespaceRegex = Regex("\\s+")
    private val PlayerAaaaRegex = Regex("""player_aaaa\s*=\s*(\{[\s\S]*?\})\s*(?:;|</script>)""", RegexOption.IGNORE_CASE)
    private val DirectMediaRegex = Regex(
        """https?:\\?/\\?/[^"'\s<>\\)]+?\.(?:m3u8|mp4|flv|mpd)(?:\?[^"'\s<>\\)]*)?""",
        RegexOption.IGNORE_CASE,
    )
    private val DefaultSniffKeywords = listOf(".m3u8", ".mp4", ".flv", ".mpd")
    private val DefaultExcludeKeywords = listOf(
        ".js", ".css", ".png", ".jpg", ".jpeg", ".gif", ".webp", ".svg", ".ico", ".woff", ".ttf",
        "hm.baidu.com", "cnzz.com", "google-analytics", "doubleclick", "51.la", "umeng",
    )

    fun parseRule(rawJson: String): XbpqRule? {
        val cleaned = TvBoxConfigNormalizer.sanitizeTvBoxJson(rawJson)
        val map = parseFlatJsonStringMap(cleaned) ?: return null
        fun str(vararg keys: String): String =
            keys.firstNotNullOfOrNull { k -> map[k]?.takeIf { it.isNotBlank() } }.orEmpty()

        val homeUrl = str("主页url", "主页").trim()
        val categoryUrlRaw = str("分类url")
        val categoryUrl = categoryUrlRaw.substringBefore(";;").trim()
        val effectiveHome = homeUrl.ifBlank { originOf(categoryUrl) }
        if (effectiveHome.isBlank() && categoryUrl.isBlank()) return null

        val headers = parseRuleHeaders(str("请求头"), effectiveHome)
        val categories = parseCategories(str("分类"), str("分类值"))
        val sniffWords = str("嗅探词")
            .split('#', '|', ',')
            .map { it.trim() }
            .filter { it.isNotEmpty() }
            .ifEmpty { DefaultSniffKeywords }
        val excludeWords = str("过滤词")
            .split('#', '|', ',')
            .map { it.trim() }
            .filter { it.isNotEmpty() }

        return XbpqRule(
            siteName = str("站名").ifBlank { hostOf(effectiveHome) },
            homeUrl = effectiveHome,
            headers = headers,
            categories = categories,
            categoryUrlTemplate = categoryUrl,
            searchUrlTemplate = str("搜索url").substringBefore(";;").trim(),
            secondCut = str("二次截取", "分类二次截取"),
            listRule = str("数组"),
            titleRule = str("标题").ifBlank { "title=\"&&\"" },
            picRule = str("图片").ifBlank { "data-original=\"&&\"||src=\"&&\"" },
            linkRule = str("链接").ifBlank { "href=\"&&\"" },
            subtitleRule = str("副标题"),
            linkPrefix = str("链接前缀"),
            linkSuffix = str("链接后缀"),
            searchSecondCut = str("搜索二次截取"),
            searchListRule = str("搜索数组"),
            searchTitleRule = str("搜索标题"),
            searchPicRule = str("搜索图片"),
            searchLinkRule = str("搜索链接"),
            searchSubtitleRule = str("搜索副标题"),
            synopsisRule = str("简介"),
            directorRule = str("导演"),
            actorRule = str("主演"),
            statusRule = str("影片状态"),
            genreRule = str("影片类型"),
            regionRule = str("影片地区"),
            yearRule = str("影片年代"),
            routeSecondCut = str("线路二次截取"),
            routeListRule = str("线路数组"),
            routeTitleRule = str("线路标题"),
            playSecondCut = str("播放二次截取"),
            playArrayRule = str("播放数组"),
            playListRule = str("播放列表").ifBlank { "<a&&/a>" },
            playTitleRule = str("播放标题").ifBlank { ">&&<" },
            playLinkRule = str("播放链接").ifBlank { "href=\"&&\"" },
            playLinkPrefix = str("播放链接前缀"),
            playLinkSuffix = str("播放链接后缀"),
            sniffKeywords = sniffWords,
            excludeKeywords = excludeWords,
        )
    }

    fun buildCategoryUrl(rule: XbpqRule, categoryId: String?, pageOneBased: Int): String {
        val pg = pageOneBased.coerceAtLeast(1).toString()
        if (rule.categoryUrlTemplate.isBlank()) return rule.homeUrl
        val effectiveCateId = categoryId?.takeIf { it.isNotBlank() }
            ?: rule.categories.firstOrNull()?.id
            ?: return rule.homeUrl
        val filled = rule.categoryUrlTemplate
            .replace("{cateId}", effectiveCateId)
            .replace("{catePg}", pg)
            .replace("{pg}", pg)
            .replace("{class}", "")
            .replace("{area}", "")
            .replace("{year}", "")
            .replace("{by}", "")
            .replace("{lang}", "")
            .replace("{letter}", "")
        return resolveUrl(rule.homeUrl, filled)
    }

    fun buildSearchUrl(rule: XbpqRule, query: String, pageOneBased: Int = 1): String? {
        if (rule.searchUrlTemplate.isBlank() || query.isBlank()) return null
        val encoded = URLEncoder.encode(query.trim(), Charsets.UTF_8.name())
        val filled = rule.searchUrlTemplate
            .replace("{wd}", encoded)
            .replace("{key}", encoded)
            .replace("{pg}", pageOneBased.coerceAtLeast(1).toString())
            .replace("{catePg}", pageOneBased.coerceAtLeast(1).toString())
        return resolveUrl(rule.homeUrl, filled)
    }

    fun parseListPage(rule: XbpqRule, html: String, baseUrl: String, isSearch: Boolean = false): List<XbpqListItem> {
        val effectiveSecondCut = if (isSearch) rule.searchSecondCut.ifBlank { "" } else rule.secondCut
        val effectiveListRule = if (isSearch) rule.searchListRule.ifBlank { rule.listRule } else rule.listRule
        val effectiveTitleRule = if (isSearch) rule.searchTitleRule.ifBlank { rule.titleRule } else rule.titleRule
        val effectivePicRule = if (isSearch) rule.searchPicRule.ifBlank { rule.picRule } else rule.picRule
        val effectiveLinkRule = if (isSearch) rule.searchLinkRule.ifBlank { rule.linkRule } else rule.linkRule
        val effectiveSubRule = if (isSearch) rule.searchSubtitleRule.ifBlank { rule.subtitleRule } else rule.subtitleRule

        val scoped = if (effectiveSecondCut.isNotBlank()) {
            extractFirst(html, effectiveSecondCut).ifBlank { html }
        } else html

        val blocks = if (effectiveListRule.isNotBlank()) {
            extractAll(scoped, effectiveListRule)
        } else {
            // 规则未显式声明数组时（如 gm1.json），按常见 stui/myui/video-pic 卡片锚点自动回退提取。
            extractAll(scoped, "<a class=\"video-pic&&</a>")
                .ifEmpty { extractAll(scoped, "vodlist__thumb&&</a>") }
                .ifEmpty { extractAll(scoped, "<li&&</li>") }
        }

        val items = ArrayList<XbpqListItem>(blocks.size)
        val seenUrls = HashSet<String>()
        for (block in blocks) {
            val rawTitle = cleanHtmlText(extractFirst(block, effectiveTitleRule))
            val rawLink = extractFirst(block, effectiveLinkRule).trim()
            if (rawTitle.isBlank() || rawLink.isBlank() || rawLink == "/" || rawLink.startsWith("javascript:", true)) continue
            val decoratedLink = rule.linkPrefix + rawLink + rule.linkSuffix
            val detailUrl = resolveUrl(baseUrl, decoratedLink)
            if (!detailUrl.startsWith("http://", true) && !detailUrl.startsWith("https://", true)) continue
            if (!seenUrls.add(detailUrl)) continue
            val rawPic = extractFirst(block, effectivePicRule).trim()
            val posterUrl = if (rawPic.isNotBlank()) resolveUrl(baseUrl, rawPic) else ""
            val subtitle = if (effectiveSubRule.isNotBlank()) cleanHtmlText(extractFirst(block, effectiveSubRule)) else ""
            items += XbpqListItem(
                title = rawTitle,
                detailUrl = detailUrl,
                posterUrl = posterUrl,
                subtitle = subtitle,
            )
        }
        return items
    }

    fun parseDetailPage(rule: XbpqRule, html: String, detailUrl: String): XbpqDetailResult {
        val synopsis = cleanHtmlText(extractFirst(html, rule.synopsisRule))
        val director = cleanHtmlText(extractFirst(html, rule.directorRule))
        val actor = cleanHtmlText(extractFirst(html, rule.actorRule))
        val status = cleanHtmlText(extractFirst(html, rule.statusRule))
        val genres = cleanHtmlText(extractFirst(html, rule.genreRule))
        val region = cleanHtmlText(extractFirst(html, rule.regionRule))
        val year = cleanHtmlText(extractFirst(html, rule.yearRule))

        val routeScope = if (rule.routeSecondCut.isNotBlank()) extractFirst(html, rule.routeSecondCut).ifBlank { html } else html
        val routeEntries = extractRouteEntries(routeScope, rule.routeListRule, rule.routeTitleRule)

        val playScope = if (rule.playSecondCut.isNotBlank()) extractFirst(html, rule.playSecondCut).ifBlank { html } else html
        val playContainers = if (rule.playArrayRule.isNotBlank()) extractAll(playScope, rule.playArrayRule) else emptyList()

        val resolver = buildSniffResolver(rule, detailUrl)
        val epHeaders = buildMap {
            putAll(rule.headers)
            put("Referer", detailUrl)
        }

        val rawRoutes = ArrayList<PlaybackRoute>()
        playContainers.forEachIndexed { idx, container ->
            val routeEntry = routeEntries.getOrNull(idx)
            if (routeEntry != null && routeEntry.excluded) return@forEachIndexed
            val rawItems = extractAll(container, rule.playListRule)
                .ifEmpty { extractAll(container, "<a&&/a>") }
            val episodes = ArrayList<Episode>()
            val seenEpUrls = HashSet<String>()
            for (item in rawItems) {
                val rawLink = extractFirst(item, rule.playLinkRule).trim()
                if (rawLink.isBlank() || rawLink == "/" || rawLink.startsWith("javascript:", true)) continue
                val playUrl = resolveUrl(detailUrl, rule.playLinkPrefix + rawLink + rule.playLinkSuffix)
                if (!playUrl.startsWith("http://", true) && !playUrl.startsWith("https://", true)) continue
                if (!seenEpUrls.add(playUrl)) continue
                val epName = cleanHtmlText(extractFirst(item, rule.playTitleRule))
                    .ifBlank { "第 ${episodes.size + 1} 集" }
                episodes += Episode(
                    number = episodes.size + 1,
                    name = epName,
                    url = playUrl,
                    headers = epHeaders,
                    resolver = if (looksLikeDirectMediaUrl(playUrl)) null else resolver,
                )
            }
            if (episodes.isNotEmpty()) {
                val name = routeEntry?.name?.takeIf { it.isNotBlank() }
                    ?: if (playContainers.size == 1 && rule.routeTitleRule.isNotBlank() && !rule.routeTitleRule.contains("&&")) {
                        cleanHtmlText(rule.routeTitleRule)
                    } else "线路 ${rawRoutes.size + 1}"
                rawRoutes += PlaybackRoute("xbpq:$idx", name, episodes)
            }
        }

        val orderedRoutes = applyRouteOrdering(rawRoutes, rule.routeListRule)
        return XbpqDetailResult(
            synopsis = synopsis,
            director = director,
            actor = actor,
            status = status,
            genres = genres,
            region = region,
            year = year,
            routes = orderedRoutes,
        )
    }

    fun buildSniffResolver(rule: XbpqRule, refererUrl: String): PlaybackResolver {
        val encodedSniff = rule.sniffKeywords.joinToString("#")
        val headers = buildMap {
            putAll(rule.headers)
            put("Referer", refererUrl)
        }
        return PlaybackResolver(
            urlTemplate = SniffResolverTemplate,
            urlField = encodedSniff.ifBlank { ".m3u8#.mp4" },
            requestHeaders = headers,
        )
    }

    fun isSniffResolver(resolver: PlaybackResolver?): Boolean =
        resolver?.urlTemplate?.startsWith("xbpq://", ignoreCase = true) == true

    /**
     * 快速免嗅播放页媒体提取：
     * 1. 优先解析 AppleCMS / MacCMS 播放页内嵌 `var player_aaaa = {...}`（支持 encrypt=0/1/2）；
     * 2. 次选扫描页面内直接出现的 `.m3u8` / `.mp4` / `.flv` 媒体链接（过滤广告与静态资源）。
     */
    fun extractDirectMediaFromPlayHtml(
        html: String,
        playPageUrl: String,
        sniffKeywords: List<String> = DefaultSniffKeywords,
        baseHeaders: Map<String, String> = emptyMap(),
    ): XbpqDirectMedia? {
        val playerMatch = PlayerAaaaRegex.find(html)
        if (playerMatch != null) {
            val fields = parseFlatJsonStringMap(playerMatch.groupValues[1])
            val rawUrl = fields?.get("url")?.trim().orEmpty()
            val encrypt = fields?.get("encrypt")?.toIntOrNull() ?: 0
            val decoded = when (encrypt) {
                1 -> runCatching { URLDecoder.decode(rawUrl, Charsets.UTF_8.name()) }.getOrDefault(rawUrl)
                2 -> runCatching {
                    val b64 = String(Base64.getDecoder().decode(rawUrl), Charsets.UTF_8)
                    URLDecoder.decode(b64, Charsets.UTF_8.name())
                }.getOrDefault(rawUrl)
                else -> rawUrl
            }.replace("\\/", "/").trim()
            if (isCandidatePlayableMedia(decoded, sniffKeywords)) {
                return XbpqDirectMedia(
                    url = resolveUrl(playPageUrl, decoded),
                    headers = buildMap {
                        putAll(baseHeaders)
                        putIfAbsent("Referer", playPageUrl)
                    },
                )
            }
        }

        for (match in DirectMediaRegex.findAll(html)) {
            val candidate = match.value.replace("\\/", "/").trim()
            if (isCandidatePlayableMedia(candidate, sniffKeywords)) {
                return XbpqDirectMedia(
                    url = candidate,
                    headers = buildMap {
                        putAll(baseHeaders)
                        putIfAbsent("Referer", playPageUrl)
                    },
                )
            }
        }
        return null
    }

    fun isCandidatePlayableMedia(
        url: String,
        sniffKeywords: List<String> = DefaultSniffKeywords,
        extraExcludes: List<String> = emptyList(),
    ): Boolean {
        val trimmed = url.trim()
        if (!trimmed.startsWith("http://", ignoreCase = true) && !trimmed.startsWith("https://", ignoreCase = true)) {
            return false
        }
        val lower = trimmed.lowercase(Locale.ROOT)
        val pathWithoutQuery = lower.substringBefore('?').substringBefore('#')
        if (DefaultExcludeKeywords.any { lower.contains(it) }) return false
        if (extraExcludes.any { it.isNotBlank() && lower.contains(it.lowercase(Locale.ROOT)) }) return false
        if (pathWithoutQuery.endsWith(".html") || pathWithoutQuery.endsWith(".htm") || pathWithoutQuery.endsWith(".php")) {
            return false
        }
        val effectiveSniff = sniffKeywords.filter { it.isNotBlank() }.ifEmpty { DefaultSniffKeywords }
        return effectiveSniff.any { lower.contains(it.lowercase(Locale.ROOT)) } ||
            pathWithoutQuery.endsWith(".m3u8") ||
            pathWithoutQuery.endsWith(".mp4") ||
            pathWithoutQuery.endsWith(".flv") ||
            pathWithoutQuery.endsWith(".mpd")
    }

    internal fun extractAll(source: String, ruleExpr: String): List<String> {
        if (source.isEmpty() || ruleExpr.isBlank()) return emptyList()
        val modifiers = parseModifiers(ruleExpr)
        val core = stripModifiers(ruleExpr).trim()
        val sep = core.indexOf("&&")
        if (sep < 0) return emptyList()
        val startToken = core.substring(0, sep)
        val endToken = core.substring(sep + 2)
        if (startToken.isEmpty() && endToken.isEmpty()) return emptyList()

        val rawMatches = ArrayList<String>()
        var cursor = 0
        while (cursor < source.length) {
            val a = if (startToken.isEmpty()) cursor else source.indexOf(startToken, cursor)
            if (a < 0) break
            val contentStart = a + startToken.length
            val b = if (endToken.isEmpty() || endToken == "##") source.length else source.indexOf(endToken, contentStart)
            if (b < 0) break
            rawMatches += source.substring(contentStart, b)
            cursor = if (endToken.isEmpty() || endToken == "##") source.length else b + endToken.length
            if (rawMatches.size >= 400) break
        }
        return rawMatches.mapNotNull { applyModifiers(it, modifiers) }
    }

    internal fun extractFirst(source: String, ruleExpr: String): String {
        if (source.isEmpty() || ruleExpr.isBlank()) return ""
        for (branch in ruleExpr.split("||")) {
            val candidate = branch.trim()
            if (candidate.isEmpty()) continue
            if (!candidate.contains("&&")) {
                // 字面量常量规则（如 pkys.json 中的 "线路标题": "独播库"）
                continue
            }
            val found = extractAll(source, candidate).firstOrNull()
            if (!found.isNullOrBlank()) return found
        }
        return ""
    }

    private data class RouteEntry(val name: String, val excluded: Boolean)

    private fun extractRouteEntries(scope: String, routeListRule: String, routeTitleRule: String): List<RouteEntry> {
        if (routeListRule.isBlank()) return emptyList()
        val modifiers = parseModifiers(routeListRule)
        val coreExpr = stripModifiers(routeListRule)
        val rawBlocks = extractAll(scope, coreExpr)
        if (rawBlocks.isEmpty()) return emptyList()
        val staticLiteral = routeTitleRule.isNotBlank() && !routeTitleRule.contains("&&")
        return rawBlocks.mapIndexed { idx, block ->
            val filtered = applyModifiers(block, modifiers)
            if (filtered == null) {
                RouteEntry("", excluded = true)
            } else {
                val raw = when {
                    staticLiteral -> routeTitleRule
                    routeTitleRule.isNotBlank() -> extractFirst(filtered, routeTitleRule)
                    else -> filtered
                }
                RouteEntry(cleanHtmlText(raw).ifBlank { "线路 ${idx + 1}" }, excluded = false)
            }
        }
    }

    private fun applyRouteOrdering(routes: List<PlaybackRoute>, routeListRule: String): List<PlaybackRoute> {
        val sortSpec = ModifierRegex.findAll(routeListRule)
            .firstOrNull { it.groupValues[1] == "排序" }
            ?.groupValues?.getOrNull(2)
            ?.split('>')
            ?.map { it.trim() }
            ?.filter { it.isNotEmpty() }
            .orEmpty()
        if (sortSpec.isEmpty() || routes.size <= 1) return routes
        return routes.sortedBy { route ->
            val idx = sortSpec.indexOfFirst { token -> route.name.contains(token, ignoreCase = true) }
            if (idx >= 0) idx else sortSpec.size
        }
    }

    private data class RuleModifiers(
        val includes: List<String> = emptyList(),
        val excludes: List<String> = emptyList(),
        val replacements: List<Pair<String, String>> = emptyList(),
    )

    private fun parseModifiers(expr: String): RuleModifiers {
        val includes = ArrayList<String>()
        val excludes = ArrayList<String>()
        val replacements = ArrayList<Pair<String, String>>()
        for (match in ModifierRegex.findAll(expr)) {
            val kind = match.groupValues[1]
            val body = match.groupValues[2]
            when (kind) {
                "包含" -> includes += body.split('#').filter { it.isNotEmpty() }
                "不包含" -> excludes += body.split('#').filter { it.isNotEmpty() }
                "替换" -> body.split('#').forEach { pair ->
                    val sep = pair.indexOf(">>")
                    if (sep > 0) {
                        val from = pair.substring(0, sep)
                        val to = pair.substring(sep + 2).let { if (it == "空") "" else it }
                        replacements += from to to
                    }
                }
            }
        }
        return RuleModifiers(includes, excludes, replacements)
    }

    private fun stripModifiers(expr: String): String = ModifierRegex.replace(expr, "")

    private fun applyModifiers(value: String, modifiers: RuleModifiers): String? {
        if (modifiers.includes.isNotEmpty() && modifiers.includes.none { value.contains(it, ignoreCase = true) }) {
            return null
        }
        if (modifiers.excludes.any { value.contains(it, ignoreCase = true) }) {
            return null
        }
        var current = value
        for ((from, to) in modifiers.replacements) {
            current = current.replace(from, to)
        }
        return current
    }

    private fun parseCategories(cateField: String, cateValuesField: String): List<XbpqCategory> {
        if (cateField.isBlank()) return emptyList()
        if (cateField.contains('$')) {
            return cateField.split('#').mapNotNull { entry ->
                val idx = entry.indexOf('$')
                if (idx <= 0) return@mapNotNull null
                val name = entry.substring(0, idx).trim()
                val id = entry.substring(idx + 1).trim()
                if (name.isBlank() || id.isBlank()) null else XbpqCategory(id, name)
            }
        }
        if (cateValuesField.isNotBlank()) {
            val names = cateField.split('&', '#').map { it.trim() }.filter { it.isNotEmpty() }
            val values = cateValuesField.split('&', '#').map { it.trim() }.filter { it.isNotEmpty() }
            return names.zip(values).map { (name, id) -> XbpqCategory(id, name) }
        }
        return emptyList()
    }

    private fun parseRuleHeaders(raw: String, homeUrl: String): Map<String, String> = buildMap {
        put("User-Agent", DefaultBrowserUserAgent)
        if (homeUrl.isNotBlank()) put("Referer", homeUrl)
        if (raw.isBlank()) return@buildMap
        if (raw.trimStart().startsWith("{")) {
            parseFlatJsonStringMap(raw)?.forEach { (k, v) -> if (k.isNotBlank() && v.isNotBlank()) put(k, v) }
            return@buildMap
        }
        raw.split('#').forEach { pair ->
            val sep = pair.indexOf('$')
            if (sep > 0) {
                val key = pair.substring(0, sep).trim()
                val value = pair.substring(sep + 1).trim()
                if (key.isNotBlank() && value.isNotBlank()) {
                    put(key, expandHeaderPreset(key, value))
                }
            }
        }
    }

    private fun expandHeaderPreset(key: String, value: String): String {
        if (!key.equals("User-Agent", ignoreCase = true)) return value
        return when (value.uppercase(Locale.ROOT)) {
            "MOBILE_UA" -> "Mozilla/5.0 (Linux; Android 13; Pixel 7) AppleWebKit/537.36 (KHTML, like Gecko) Chrome/131.0.0.0 Mobile Safari/537.36"
            "PC_UA" -> DefaultBrowserUserAgent
            else -> value
        }
    }

    internal fun cleanHtmlText(raw: String): String = raw
        .replace(HtmlTagRegex, " ")
        .replace("&nbsp;", " ")
        .replace("&amp;", "&")
        .replace("&lt;", "<")
        .replace("&gt;", ">")
        .replace("&quot;", "\"")
        .replace("&#39;", "'")
        .replace("&apos;", "'")
        .replace(WhitespaceRegex, " ")
        .trim()

    internal fun resolveUrl(base: String, ref: String): String {
        val cleanRef = ref.trim()
        if (cleanRef.isEmpty()) return ""
        if (cleanRef.startsWith("http://", true) || cleanRef.startsWith("https://", true)) return cleanRef
        if (cleanRef.startsWith("//")) {
            val scheme = if (base.startsWith("http://", true)) "http:" else "https:"
            return "$scheme$cleanRef"
        }
        return runCatching { URI(base).resolve(cleanRef).toString() }.getOrDefault(cleanRef)
    }

    private fun looksLikeDirectMediaUrl(url: String): Boolean {
        val path = url.substringBefore('?').substringBefore('#').lowercase(Locale.ROOT)
        return path.endsWith(".m3u8") || path.endsWith(".mp4") || path.endsWith(".flv") || path.endsWith(".mpd")
    }

    private fun originOf(url: String): String = runCatching {
        val uri = URI(url)
        val port = if (uri.port > 0) ":${uri.port}" else ""
        "${uri.scheme}://${uri.host}$port/"
    }.getOrDefault("")

    private fun hostOf(url: String): String = runCatching { URI(url).host.orEmpty() }.getOrDefault("网页规则源")

    /** 轻量纯 Kotlin JSON 顶层键值对解析器（不依赖 org.json，支持标准转义与数字/字符串值）。 */
    internal fun parseFlatJsonStringMap(json: String): Map<String, String>? {
        val text = json.trim()
        if (!text.startsWith("{")) return null
        val out = LinkedHashMap<String, String>()
        var pos = 1
        fun skipWs() {
            while (pos < text.length && text[pos].isWhitespace()) pos++
        }
        fun readString(): String? {
            skipWs()
            if (pos >= text.length || text[pos] != '"') return null
            pos++
            val sb = StringBuilder()
            while (pos < text.length) {
                val ch = text[pos++]
                when (ch) {
                    '"' -> return sb.toString()
                    '\\' -> {
                        if (pos >= text.length) return null
                        when (val esc = text[pos++]) {
                            '"' -> sb.append('"')
                            '\\' -> sb.append('\\')
                            '/' -> sb.append('/')
                            'b' -> sb.append('\b')
                            'f' -> sb.append('\u000C')
                            'n' -> sb.append('\n')
                            'r' -> sb.append('\r')
                            't' -> sb.append('\t')
                            'u' -> {
                                if (pos + 4 > text.length) return null
                                val code = text.substring(pos, pos + 4).toIntOrNull(16) ?: return null
                                sb.append(code.toChar())
                                pos += 4
                            }
                            else -> sb.append(esc)
                        }
                    }
                    else -> sb.append(ch)
                }
            }
            return null
        }
        fun skipBalanced(open: Char, close: Char): String {
            val start = pos
            var depth = 0
            var inStr = false
            var esc = false
            while (pos < text.length) {
                val ch = text[pos++]
                if (inStr) {
                    if (esc) esc = false else if (ch == '\\') esc = true else if (ch == '"') inStr = false
                    continue
                }
                when (ch) {
                    '"' -> inStr = true
                    open -> depth++
                    close -> {
                        depth--
                        if (depth == 0) return text.substring(start, pos)
                    }
                }
            }
            return text.substring(start)
        }
        while (pos < text.length) {
            skipWs()
            if (pos >= text.length || text[pos] == '}') break
            if (text[pos] == ',') { pos++; continue }
            val key = readString() ?: break
            skipWs()
            if (pos >= text.length || text[pos] != ':') break
            pos++
            skipWs()
            if (pos >= text.length) break
            val value = when (text[pos]) {
                '"' -> readString() ?: ""
                '{' -> skipBalanced('{', '}')
                '[' -> skipBalanced('[', ']')
                else -> {
                    val start = pos
                    while (pos < text.length && text[pos] !in charArrayOf(',', '}', '\r', '\n')) pos++
                    text.substring(start, pos).trim()
                }
            }
            out[key] = value
        }
        return out
    }
}
