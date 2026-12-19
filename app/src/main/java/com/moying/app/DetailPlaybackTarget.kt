package com.moying.app

/** 详情页的播放、缓存和选集高亮必须指向同一线路。集号只在单条线路内有效。 */
internal data class DetailPlaybackTarget(
    val route: PlaybackRoute,
    val episode: Episode,
    val resume: WatchHistory?,
)

internal fun detailPlaybackTarget(
    routes: List<PlaybackRoute>,
    selectedRouteId: String,
    record: WatchHistory?,
): DetailPlaybackTarget? {
    val route = routes.firstOrNull { it.id == selectedRouteId } ?: return null
    val first = route.episodes.firstOrNull() ?: return null
    val sameRoute = record != null && (record.routeId == route.id || record.routeId == null && routes.firstOrNull()?.id == route.id)
    val previous = if (sameRoute) route.episodes.firstOrNull { it.number == record?.episode } else null
    val matched = if (record != null && !sameRoute) {
        val original = routes.firstOrNull { it.id == record.routeId }?.episodes?.firstOrNull { it.number == record.episode }
        original?.let { matchRouteEpisode(it, listOf(route))?.episode }
    } else null
    return DetailPlaybackTarget(route, previous ?: matched ?: first, record?.takeIf { previous != null })
}
