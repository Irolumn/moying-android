package com.moying.app

private const val LocalGenre = "genre"
private const val LocalRegion = "region"
private const val LocalYear = "year"
private const val LocalSort = "sort"
private const val SortByYear = "year"
private const val SortByScore = "score"
private const val GroupPrefix = "local:"

private val metadataSeparators = Regex("[/、,，|;；]+")
private val missingMetadata = setOf("未知", "不详", "暂无", "无", "-", "—", "0", "null", "none", "n/a")
private val yearPattern = Regex("""(?<!\d)(?:18|19|20|21)\d{2}(?!\d)""")
private val searchNormalizePattern = Regex("""[\s·・•.\-_　]+""")
private val personSplitSeparators = Regex("""[·・•\s　]+""")

/** 规范化搜索词与演职员姓名：忽略空格及中英文间隔号（·/・/•/.）差异。 */
internal fun normalizeSearchToken(raw: String): String =
    raw.trim().lowercase().replace(searchNormalizePattern, "")

/** 判断影片是否匹配关键词（同时检索片名、导演与主演，并兼容外文译名间隔号差异）。 */
internal fun Movie.matchesSearchKeyword(rawQuery: String): Boolean {
    val keyword = rawQuery.trim()
    if (keyword.isEmpty()) return true
    if (title.contains(keyword, ignoreCase = true) ||
        director.contains(keyword, ignoreCase = true) ||
        cast.contains(keyword, ignoreCase = true)
    ) {
        return true
    }
    val normalizedQuery = normalizeSearchToken(keyword)
    if (normalizedQuery.length < 2) return false
    return normalizeSearchToken(title).contains(normalizedQuery) ||
        normalizeSearchToken(director).contains(normalizedQuery) ||
        normalizeSearchToken(cast).contains(normalizedQuery)
}

/** 排序权重：0=片名前缀，1=片名包含，2=演职员精确命中，3=演职员包含，4=其他。 */
internal fun Movie.searchMatchRank(rawQuery: String): Int {
    val keyword = rawQuery.trim()
    if (keyword.isEmpty()) return 4
    val cleanTitle = title.trim()
    if (cleanTitle.startsWith(keyword, ignoreCase = true)) return 0
    if (cleanTitle.contains(keyword, ignoreCase = true)) return 1
    val normalizedQuery = normalizeSearchToken(keyword)
    if (normalizedQuery.length >= 2 && normalizeSearchToken(cleanTitle).contains(normalizedQuery)) return 1
    val creditTokens = parseCreditNames(director, limit = 16) + parseCreditNames(cast, limit = 32)
    if (creditTokens.any { token ->
            token.equals(keyword, ignoreCase = true) ||
                (normalizedQuery.length >= 2 && normalizeSearchToken(token) == normalizedQuery)
        }
    ) return 2
    if (director.contains(keyword, ignoreCase = true) ||
        cast.contains(keyword, ignoreCase = true) ||
        (normalizedQuery.length >= 2 && (
            normalizeSearchToken(director).contains(normalizedQuery) ||
                normalizeSearchToken(cast).contains(normalizedQuery)
            ))
    ) return 3
    return 4
}

/** 当影片通过导演或主演而非片名命中搜索词时，返回直观的演职员命中提示标签。 */
internal fun Movie.matchedCreditSummary(rawQuery: String): String? {
    val keyword = rawQuery.trim()
    if (keyword.isEmpty()) return null
    val normalizedQuery = normalizeSearchToken(keyword)
    val titleMatched = title.contains(keyword, ignoreCase = true) ||
        (normalizedQuery.length >= 2 && normalizeSearchToken(title).contains(normalizedQuery))
    if (titleMatched) return null
    val matchedDirector = parseCreditNames(director, limit = 16).firstOrNull { name ->
        name.contains(keyword, ignoreCase = true) ||
            (normalizedQuery.length >= 2 && normalizeSearchToken(name).contains(normalizedQuery))
    }
    if (matchedDirector != null) return "导演：$matchedDirector"
    val matchedActor = parseCreditNames(cast, limit = 32).firstOrNull { name ->
        name.contains(keyword, ignoreCase = true) ||
            (normalizedQuery.length >= 2 && normalizeSearchToken(name).contains(normalizedQuery))
    }
    if (matchedActor != null) return "主演：$matchedActor"
    return null
}

/**
 * 外文人名/带空格姓名在 CMS `wd=` 返回 0 结果时的兜底检索词：
 * 例如「克里斯托弗·诺兰」-> 尝试「克里斯托弗诺兰」或姓氏「诺兰」（结果会再按原词规范化校验，绝不引入无关噪声）。
 */
internal fun personFallbackSearchQueries(rawQuery: String): List<String> {
    val trimmed = rawQuery.trim()
    if (trimmed.length < 2) return emptyList()
    val candidates = LinkedHashSet<String>()
    val collapsed = trimmed.replace(Regex("""[\s　]+"""), "")
    if (collapsed.length >= 2 && !collapsed.equals(trimmed, ignoreCase = true)) {
        candidates += collapsed
    }
    val parts = trimmed.split(personSplitSeparators).map { it.trim() }.filter { it.length >= 2 }
    if (parts.size >= 2) {
        val lastPart = parts.last()
        if (!lastPart.equals(trimmed, ignoreCase = true)) {
            candidates += lastPart
        }
    }
    return candidates.take(2)
}

internal fun buildLocalCatalog(movies: Collection<Movie>): SourceCatalog {
    val grouped = movies.groupBy { localChannelLabel(it.category) }
    val channels = listOf(CatalogChannel(CatalogRecommend, CatalogRecommend)) +
        grouped.keys.map { CatalogChannel(localChannelId(it), it) }
    val facets = buildMap {
        put(CatalogRecommend, localCatalogFacets(movies))
        for ((label, group) in grouped) put(localChannelId(label), localCatalogFacets(group))
    }
    return SourceCatalog(channels, facets)
}

internal fun localCatalogPage(
    movies: Collection<Movie>,
    page: Int,
    channelId: String,
    query: String,
    filters: Map<String, String>,
): MoviePage {
    val keyword = query.trim()
    val genre = filters[LocalGenre].orEmpty()
    val region = filters[LocalRegion].orEmpty()
    val year = filters[LocalYear].orEmpty()
    val matches = movies.filter { movie ->
        (channelId == CatalogRecommend || localChannelId(localChannelLabel(movie.category)) == channelId) &&
            movie.matchesSearchKeyword(keyword) &&
            (genre.isEmpty() || metadataValues(movie.genres).any { it.equals(genre, ignoreCase = true) }) &&
            (region.isEmpty() || metadataValues(movie.region).any { it.equals(region, ignoreCase = true) }) &&
            (year.isEmpty() || catalogYears(movie.year).any { it.toString() == year })
    }
    val sorted = when (filters[LocalSort]) {
        SortByYear -> matches.map { it to catalogYears(it.year).maxOrNull() }.sortedByDescending { it.second }.map { it.first }
        SortByScore -> matches.map { it to catalogScore(it.score) }.sortedByDescending { it.second }.map { it.first }
        else -> matches
    }
    val start = page.coerceAtLeast(Catalog.FirstPage).toLong() * Catalog.PageSize
    val end = (start + Catalog.PageSize).coerceAtMost(sorted.size.toLong())
    if (start >= end) return MoviePage(emptyList(), false)
    return MoviePage(sorted.subList(start.toInt(), end.toInt()), end < sorted.size)
}

private fun localChannelLabel(category: String): String = category.trim().ifBlank { "未分类" }

// Reserve the synthetic recommendation id without losing a playlist group with the same name.
private fun localChannelId(label: String): String =
    if (label == CatalogRecommend || label.startsWith(GroupPrefix)) GroupPrefix + label else label

private fun localCatalogFacets(movies: Collection<Movie>): List<CatalogFacet> = buildList {
    val genres = movies.flatMap { metadataValues(it.genres) }.distinctBy { it.lowercase() }
    val regions = movies.flatMap { metadataValues(it.region) }.distinctBy { it.lowercase() }
    val years = movies.flatMap { catalogYears(it.year) }.distinct().sortedDescending().map { it.toString() }
    if (genres.isNotEmpty()) add(CatalogFacet(LocalGenre, "类型", genres.map { CatalogOption(it, it) }))
    if (regions.isNotEmpty()) add(CatalogFacet(LocalRegion, "地区", regions.map { CatalogOption(it, it) }))
    if (years.isNotEmpty()) add(CatalogFacet(LocalYear, "年份", years.map { CatalogOption(it, it) }))

    val sorts = buildList {
        add(CatalogOption("", "默认"))
        if (years.isNotEmpty()) add(CatalogOption(SortByYear, "年份从新到旧"))
        if (movies.any { catalogScore(it.score) != null }) add(CatalogOption(SortByScore, "评分"))
    }
    if (sorts.size > 1) add(CatalogFacet(LocalSort, "排序", sorts))
}

internal fun metadataValues(text: String): List<String> {
    if (text.trim().lowercase() in missingMetadata) return emptyList()
    return text.split(metadataSeparators).map { it.trim() }.filter {
        it.isNotEmpty() && it.lowercase() !in missingMetadata
    }
}

private fun catalogYears(text: String): List<Int> = yearPattern.findAll(text).map { it.value.toInt() }.toList()

private fun catalogScore(text: String): Double? =
    text.trim().removeSuffix("分").trim().toDoubleOrNull()?.takeIf { it.isFinite() && it > 0 }
