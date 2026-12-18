package com.moying.app

import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.async
import kotlinx.coroutines.awaitAll
import kotlinx.coroutines.coroutineScope
import java.text.Normalizer

// Only fold presentation differences. Season numbers, subtitles, cuts and remake years stay significant.
private val spacing = Regex("""[\s\p{Z}]+""")
private val hanGap = Regex("""(?<=[\u3400-\u9fff]) | (?=[\u3400-\u9fff])""")
private val releaseTag = Regex("""\s*(?:[(【\[]\s*(?:4k|1080p|720p|hd|高清|超清|中字|国语|粤语|普通话|英语|日语|双语)(?:版|中字|配音)?\s*[)】\]]|(?:国语|粤语|普通话|高清)版)$""")
private val titleYear = Regex("""\s*[(【\[]((?:19|20)\d{2})[)】\]]$""")

internal fun recommendationIdentity(title: String, year: String): Pair<String, String> {
    val original = Normalizer.normalize(title, Normalizer.Form.NFKC).trim().lowercase().replace(spacing, " ")
    var name = original
    val rawYear = Normalizer.normalize(year, Normalizer.Form.NFKC).trim()
    var date = parseMovieYear(rawYear).takeIf { it > 0 }?.toString().orEmpty()
    // Some sources stack tags, e.g. 片名（2024）[国语][1080P].
    for (iteration in 0 until 4) {
        if (name.isEmpty() || name.last() !in "版)】]") break
        val tag = releaseTag.find(name)
        if (tag != null && tag.range.first > 0) {
            name = name.take(tag.range.first).trimEnd()
        } else {
            val suffix = titleYear.find(name)
            if (suffix != null && suffix.range.first > 0 && (date.isEmpty() || date == suffix.groupValues[1])) {
                date = suffix.groupValues[1]
                name = name.take(suffix.range.first).trimEnd()
            } else break
        }
    }
    return (if (' ' in name) name.replace(hanGap, "") else name) to date
}

internal fun Movie.recommendationTitleKey(): Pair<String, String> = recommendationIdentity(title, year)

internal data class SupplementQuery(
    val sourceId: String,
    val channelId: String,
    val page: Int = Catalog.FirstPage,
    val filters: Map<String, String> = emptyMap(),
)

private fun CatalogOption.isSecondarySupplementSubtype(): Boolean {
    val name = label.trim()
    return name.contains("港") || name.contains("台") || name.contains("澳") ||
        name.contains("综艺") || name.contains("短剧") || name.contains("伦理") || name.contains("福利")
}

internal fun categoryQueries(
    source: String, directory: SourceCatalog, batch: Int, top: List<Movie>,
): List<SupplementQuery> {
    val round = (batch - 1).coerceAtLeast(0)
    return supplementalChannels(directory.channels, round, top).map { channel ->
        val rawSubtypes = directory.facetsByChannel[channel.id].orEmpty()
            .firstOrNull { it.key == CatalogSubtype }?.options.orEmpty()
        // 主力子分类（国产剧/欧美剧/动作片/科幻片/动漫等）优先轮询，避免无偏好时主动整页拉取港台剧/综艺子分类。
        val subtypes = rawSubtypes.filterNot { it.isSecondarySupplementSubtype() }.ifEmpty { rawSubtypes }
        val filters = if (subtypes.isEmpty()) emptyMap() else
            mapOf(CatalogSubtype to subtypes[round % subtypes.size].value)
        val depth = round / subtypes.size.coerceAtLeast(1) % 3
        SupplementQuery(source, channel.id, Catalog.FirstPage + depth, filters)
    }
}

/** Keep the original order within each pool, including when the smaller pool runs out. */
internal fun mixPools(primary: List<Movie>, extra: List<Movie>, stride: Int = 1): List<Movie> {
    if (extra.isEmpty()) return primary
    if (primary.isEmpty()) return extra
    return buildList(primary.size + extra.size) {
        var index = 0
        for (film in extra) {
            repeat(stride) { if (index < primary.size) add(primary[index++]) }
            add(film)
        }
        addAll(primary.subList(index, primary.size))
    }
}

internal fun TvBoxSource.canRecommend() = id != "local" && format == "cms" && api.isNotBlank()

internal fun companionQueries(
    current: String, sources: List<TvBoxSource>, history: List<WatchHistory>,
    checks: Map<String, SourceCheckResult>, batch: Int, now: Long,
): List<SupplementQuery> {
    val selected = sources.firstOrNull { it.id == current && it.canRecommend() } ?: return emptyList()
    val candidates = sources.filter { source ->
        val check = checks[source.id]?.takeIf { now - it.checkedAtMillis in 0L..1_800_000L }
        source.canRecommend() && source.id != current && source.api != selected.api &&
            (check == null || check.status == SourceAvailability.AVAILABLE)
    }.distinctBy { it.api }
    if (candidates.isEmpty()) return emptyList()
    val ranked = prioritizeSources(candidates, history, checks, now)
    val round = (batch - 1).coerceAtLeast(0)
    val offset = (round * 2) % ranked.size
    return List(minOf(2, ranked.size)) { index ->
        val source = ranked[(offset + index) % ranked.size]
        val depth = (round * 2 + index) / ranked.size.coerceAtLeast(2) % 3
        SupplementQuery(source.id, CatalogRecommend, Catalog.FirstPage + depth)
    }
}

/** Request one pair at a time. One slow or unavailable catalog must never invalidate its sibling or the main page. */
internal suspend fun loadSupplements(
    queries: List<SupplementQuery>, exclude: List<Movie>, limit: Int,
    fetch: suspend (SupplementQuery) -> List<Movie>,
): List<Movie> = coroutineScope {
    val pages = queries.take(2).map { query ->
        async {
            try {
                fetch(query)
            } catch (cancelled: CancellationException) {
                throw cancelled
            } catch (_: Exception) {
                emptyList()
            }
        }
    }.awaitAll()
    val ids = exclude.mapTo(hashSetOf()) { it.id }
    val titles = exclude.mapTo(hashSetOf()) { it.recommendationTitleKey() }
    val pools = pages.map { page ->
        page.asSequence().filter { ids.add(it.id) && titles.add(it.recommendationTitleKey()) }.take(limit).toList()
    }
    mixPools(pools.firstOrNull().orEmpty(), pools.getOrNull(1).orEmpty())
}
