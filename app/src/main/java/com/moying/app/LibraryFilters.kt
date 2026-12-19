package com.moying.app

internal enum class HistoryDateBucket(val label: String) {
    TODAY("今天"),
    RECENT("近 7 天"),
    EARLIER("更早"),
}

/** 只投影可见项，保留仓库指定的顺序。日期桶在每次午夜刷新，搜索词只匹配本地元数据。 */
internal fun groupLibraryHistory(
    entries: List<Pair<Movie, WatchHistory>>,
    query: String,
    todayStartMillis: Long,
    weekStartMillis: Long,
): List<Pair<HistoryDateBucket, List<Pair<Movie, WatchHistory>>>> {
    val keyword = query.trim()
    val groups = entries.asSequence()
        .filter { keyword.isBlank() || it.first.matchesSearchKeyword(keyword) }
        .groupBy { (_, record) ->
            when {
                record.watchedAt >= todayStartMillis -> HistoryDateBucket.TODAY
                record.watchedAt >= weekStartMillis -> HistoryDateBucket.RECENT
                else -> HistoryDateBucket.EARLIER
            }
        }
    return HistoryDateBucket.entries.mapNotNull { bucket ->
        groups[bucket]?.let { bucket to it }
    }
}

/** null 表示正常浏览，非 null 表示查找全部收藏。查找不改写当前分组，取消即恢复。 */
internal fun filterLibraryFavorites(
    favorites: List<Movie>,
    filter: String,
    query: String?,
    updatedIds: Set<String>,
    collections: List<CustomCollection>,
    statuses: Map<String, WatchStatusGroup>,
): List<Movie> {
    val keyword = query?.trim()
    val members = if (filter.startsWith("COL:")) {
        collections.firstOrNull { it.id == filter.removePrefix("COL:") }?.movieIds.orEmpty().toHashSet()
    } else null
    val status = if (filter.startsWith("STATUS:")) WatchStatusGroup.fromKey(filter.removePrefix("STATUS:")) else null
    return favorites.filter { movie ->
        when {
            keyword != null -> movie.matchesSearchKeyword(keyword)
            filter == "UPDATED" -> movie.id in updatedIds
            members != null -> movie.id in members
            status != null -> statuses[movie.id] == status
            else -> true
        }
    }.sortedByDescending { it.id in updatedIds }
}
