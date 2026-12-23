package com.moying.app

import java.text.Normalizer

private val librarySeries = Regex("剧集|连续剧|电视剧|国产剧|日韩剧|韩剧|日剧|美剧|泰剧|欧美剧|港台剧|港剧|台剧|短剧|网剧")
private val qualitySuffix = Regex("""(?i)\s+(?:4k|1080p|720p|hd|高清|超清|中字|国语|粤语|普通话|英语|日语|双语)(?:版|中字|配音)?$""")
private val genericTitle = Regex("^(?:正片|电影|全集|完整版|高清|导入媒体|未知|暂无|null|第?[0-9]+[集话期]?)$")

/** The work key never replaces a source id in URLs, caches or backups. */
internal fun Movie.workKey(): String {
    val separate = "source:$id"
    if ((!id.startsWith("tvbox:") && !id.startsWith("xbpq:")) || status.contains("直播")) return separate
    val (name, yearKey) = recommendationIdentity(title.trim().replace(qualitySuffix, ""), year)
    if (name.isBlank() || genericTitle.matches(name)) return separate
    val evidence = if (yearKey.isNotEmpty()) yearKey else {
        // A title alone isn't sufficient to merge yearless items.
        val filmmaker = director.trim().lowercase()
        if (filmmaker.isBlank() || filmmaker in setOf("未知", "佚名", "暂无", "null", "不详", "无", "unknown") ||
            cast.isBlank() || cast.contains("未知")) return separate
        "credit:${filmmaker.length}:$filmmaker:${cast.trim().lowercase()}"
    }
    val kind = when {
        "综艺" in category || "综艺" in genres -> "variety"
        "动漫" in category || "动画" in category || "动漫" in genres || "动画" in genres -> "animation"
        librarySeries.containsMatchIn(category) || librarySeries.containsMatchIn(genres) -> "series"
        category == "电影" || category.endsWith("片") -> "film"
        episodeCount > 1 -> "series"
        else -> "film"
    }
    return "work:$kind:${name.length}:$name:$evidence"
}

internal data class WorkVersion(
    val id: String, val work: String, val historyRank: Int = -1, val favoriteRank: Int = -1,
)

/** Rank 0 is the most recent item. Each source remains independently recoverable. */
internal fun workVersions(
    records: List<WatchHistory>, favorites: List<Movie>, lookup: (String) -> Movie?,
): List<WorkVersion> {
    val rows = linkedMapOf<String, WorkVersion>()
    records.sortedByDescending { it.watchedAt }.forEachIndexed { rank, rec ->
        val id = rec.movieId
        if (id !in rows) rows[id] = WorkVersion(id, lookup(id)?.workKey() ?: "source:$id", historyRank = rank)
    }
    favorites.forEachIndexed { rank, film ->
        val existing = rows[film.id] ?: WorkVersion(film.id, film.workKey())
        rows[film.id] = existing.copy(favoriteRank = rank)
    }
    return rows.values.toList()
}

internal class WorkIndex(rows: List<WorkVersion>) {
    private val versions = rows.associateBy { it.id }
    private val members = rows.groupBy { it.work }.mapValues { (_, list) -> list.map { it.id }.toSet() }
    private val recent = rows.filter { it.historyRank >= 0 }.sortedBy { it.historyRank }.distinctBy { it.work }
    private val saved = rows.filter { it.favoriteRank >= 0 }.sortedBy { it.favoriteRank }.distinctBy { it.work }
    val historyIds = recent.map { it.id }
    val favoriteIds = saved.map { it.id }
    private val byHistory = recent.associate { it.work to it.id }
    private val byFavorite = saved.associate { it.work to it.id }
    fun key(id: String, movie: Movie?) = versions[id]?.work ?: movie?.workKey() ?: "source:$id"
    fun aliases(id: String, movie: Movie?) = members[key(id, movie)].orEmpty() + id
    fun latest(id: String, movie: Movie?) = byHistory[key(id, movie)]
    fun favorite(id: String, movie: Movie?) = byFavorite[key(id, movie)]
}

/** Only map a unique published label in both directions. Playlist offsets can differ. */
private val extras = Regex("""预告|預告|花絮|彩蛋|番外|特典|幕后|先导|片段|\b(?:trailer|teaser|preview|extra|special)\b""")
private val seasonInName = Regex("""(?i)(?:第\s*([0-9一二三四五六七八九十两]+)\s*季|(?:season\s*|s)(\d{1,2})(?!\d))""")
private fun Movie.publishedSeason(): Int? {
    val match = seasonInName.find(title) ?: return null
    val token = match.groupValues.drop(1).first { it.isNotBlank() }
    return token.toIntOrNull() ?: "一二三四五六七八九十".indexOf(token.replace("两", "二"))
        .takeIf { it >= 0 && token.length == 1 }?.plus(1)
}
private val feature = Regex("""(?:正片|完整版|国语|粤语|普通话|原声|高清|超清|蓝光|中字|双语|bd|hd|uhd|4k|[127]\d{2,3}p|[-_ .()【】])+""")
private val whitespace = Regex("""\s+""")
internal fun Episode.transferKey(movie: Movie, single: Boolean): String? {
    val label = Normalizer.normalize(name, Normalizer.Form.NFKC).trim().lowercase().replace(whitespace, " ")
    if (label.isBlank() || extras.containsMatchIn(label)) return null
    val number = label.publishedNumber()
    if (number != null) {
        val season = movie.publishedSeason()
        if (number.season != null && season != null && season != number.season) return null
        return "ep:${number.season ?: season ?: 1}:${number.episode}"
    }
    if (feature.matches(label)) return if (single && movie.episodeCount == 1) "feature" else null
    return "name:$label"
}

internal fun projectHistory(
    record: WatchHistory, from: Movie, sourceRoutes: List<PlaybackRoute>,
    to: Movie, targetRoutes: List<PlaybackRoute>,
): WatchHistory? {
    val source = if (record.routeId == null) sourceRoutes.firstOrNull()
        else sourceRoutes.firstOrNull { it.id == record.routeId }
    val original = source?.item(record.episode) ?: return null
    val key = original.transferKey(from, source.episodes.size == 1) ?: return null
    if (source.transferIndex(from)[key] != record.episode) return null
    for (route in targetRoutes) {
        val offset = route.transferIndex(to)[key] ?: continue
        if (route.item(offset)?.url.isNullOrBlank()) continue
        return record.copy(movieId = to.id, routeId = route.id, episode = offset, publishedEpisode = null)
    }
    return null
}

internal fun PlaybackRoute.item(number: Int): Episode? =
    episodes.getOrNull(number - 1)?.takeIf { it.number == number } ?: episodes.firstOrNull { it.number == number }

internal fun Episode.publishedIndex(): Int {
    val label = Normalizer.normalize(name, Normalizer.Form.NFKC).trim().lowercase()
    return label.publishedNumber()?.episode?.takeIf { it > 0 } ?: number
}

internal fun WatchHistory.withLabel(routes: List<PlaybackRoute>): WatchHistory {
    val line = if (routeId == null) routes.firstOrNull() else routes.firstOrNull { it.id == routeId }
    val published = line?.item(episode)?.publishedIndex()?.takeUnless { it == episode }
    return if (published == publishedEpisode) this else copy(publishedEpisode = published)
}
