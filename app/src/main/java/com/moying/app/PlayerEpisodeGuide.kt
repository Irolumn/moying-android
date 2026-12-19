package com.moying.app

/** 与 ContentCacheKey.root 的身份一致。只在下载快照变化时建立一次索引，避免逐格计算哈希或扫描下载队列。 */
internal fun indexEpisodeDownloads(
    records: List<OfflineRecord>,
    movieId: String,
    routeId: String,
): Map<Int, OfflineRecord> = records.asSequence()
    .filter { it.movie.id == movieId && it.routeId == routeId }
    .associateBy { it.episode }

/** 按当前线路的播放顺序展示全剧完成项。剧集编号可能有缺口，绝不用列表下标推算。 */
internal fun completedEpisodes(
    orderedEpisodes: List<Episode>,
    downloads: Map<Int, OfflineRecord>,
): List<Episode> = if (downloads.isEmpty()) emptyList() else orderedEpisodes.filter {
    downloads[it.number]?.status == OfflineStatus.COMPLETED
}

internal fun currentEpisodeRange(ranges: List<List<Episode>>, episodeNumber: Int): Int =
    ranges.indexOfFirst { range -> range.any { it.number == episodeNumber } }.coerceAtLeast(0)

/** 当前集所在行靠上显示。切到没有当前集的分段时，展示该段第一行。 */
internal fun episodeGridAnchor(shown: List<Episode>, episodeNumber: Int, columns: Int): Int {
    val index = shown.indexOfFirst { it.number == episodeNumber }.coerceAtLeast(0)
    return index - index % columns.coerceAtLeast(1)
}
