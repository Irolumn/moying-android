package com.moying.app

internal enum class SearchPanelTab(val label: String) {
    CURRENT_SOURCE("当前片源"),
    ALL_SOURCES("全源聚合"),
}

internal data class LocalSearchHit(
    val movie: Movie,
    val history: WatchHistory?,
    val subtitle: String,
)

/** 从本地观看历史与收藏检索匹配的直达影片，历史优先、自动去重。 */
internal fun resolveLocalLibrarySearchHits(
    query: String,
    history: List<WatchHistory>,
    favorites: List<Movie>,
    movieById: (String) -> Movie?,
    limit: Int = 4,
    identity: (Movie) -> String = { it.id },
): List<LocalSearchHit> {
    val keyword = query.trim()
    if (keyword.isEmpty() || limit <= 0) return emptyList()
    val seen = LinkedHashSet<String>()
    val result = mutableListOf<LocalSearchHit>()
    history.forEach { rec ->
        val film = movieById(rec.movieId) ?: return@forEach
        if (film.matchesSearchKeyword(keyword) && seen.add(identity(film))) {
            val creditHint = film.matchedCreditSummary(keyword)
            val subtitle = listOfNotNull(
                "观看历史 · ${episodeLabel(film, rec.displayEpisode)}",
                creditHint,
            ).joinToString(" · ")
            result += LocalSearchHit(film, rec, subtitle)
        }
    }
    val historyMap = history.associateBy { it.movieId }
    favorites.forEach { film ->
        if (film.matchesSearchKeyword(keyword) && seen.add(identity(film))) {
            val creditHint = film.matchedCreditSummary(keyword)
            val subtitle = listOfNotNull("我的收藏", creditHint).joinToString(" · ")
            result += LocalSearchHit(film, historyMap[film.id], subtitle)
        }
    }
    return result.sortedBy { it.movie.searchMatchRank(keyword) }.take(limit)
}

/** 从当前片源片单提取富媒体联想候选（片名前缀 > 片名包含 > 演职员精确 > 演职员包含），保留海报、评分与剧集状态。 */
internal fun resolveCurrentSourceSearchHits(
    movies: List<Movie>,
    query: String,
    limit: Int = 6,
): List<Movie> {
    val keyword = query.trim()
    if (keyword.isEmpty() || movies.isEmpty() || limit <= 0) return emptyList()
    return movies.asSequence()
        .filter { it.title.isNotBlank() }
        .distinctBy { it.id }
        .sortedBy { it.searchMatchRank(keyword) }
        .take(limit)
        .toList()
}


internal fun shouldRefreshAggregation(
    input: String,
    query: String,
    total: Int,
    running: Boolean,
) = input.isNotBlank() && input == query && total == 0 && !running

/** 从当前片单取少量可直接查找的片名，不创建新的热门榜单请求。 */
internal fun discoveryTitles(movies: List<Movie>): List<Movie> =
    movies.asSequence()
        .filter { it.title.isNotBlank() }
        .distinctBy { it.title.trim().lowercase() }
        .take(6)
        .toList()
