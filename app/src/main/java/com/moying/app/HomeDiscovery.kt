package com.moying.app

/**
 * 每次只维护前五条备选，普通候选优先，保留候选间的原始推荐顺序。
 * 纯直链片单可能完全没有图，此时允许本地绘制的封面进入聚光灯。
 */
internal fun selectSpotlightFilms(
    movies: List<Movie>,
    preferences: List<Movie>,
    feedback: RecommendationFeedbackSnapshot,
): List<Movie> {
    val allowsVariety = preferences.any { it.isDailyChatterCategory() }
    val allowsRegionalShows = preferences.any { it.isHkTwDramaOrVariety() }
    val preferred = ArrayList<Movie>(5)
    val alternate = ArrayList<Movie>(5)
    val withoutArt = ArrayList<Movie>(5)
    for (film in movies) {
        if (feedback.isDismissed(film)) continue
        if (film.poster.isBlank() && film.backdrop.isBlank()) {
            if (withoutArt.size < 5 && withoutArt.none { it.id == film.id }) withoutArt.add(film)
            continue
        }
        if (preferred.any { it.id == film.id } || alternate.any { it.id == film.id }) continue
        if ((!allowsVariety && film.isDailyChatterCategory()) ||
            (!allowsRegionalShows && film.isHkTwDramaOrVariety())
        ) {
            if (alternate.size < 5) alternate.add(film)
        } else {
            preferred.add(film)
            if (preferred.size == 5) return preferred
        }
    }
    return (preferred + alternate).take(5).ifEmpty { withoutArt }
}

internal fun homePosterStatus(raw: String): String =
    PosterBadgePolicy.displayPosterStatus(raw).takeUnless {
        it == "更新至正片" || it == "更新至完整版" || it == "更新至高清" || it == "暂无"
    }.orEmpty()

internal fun homePosterScore(raw: String): String {
    val value = raw.trim().toDoubleOrNull() ?: return ""
    if (!value.isFinite() || value <= 0.0 || value > 10.0) return ""
    return if (value < 0.05) "" else String.format(java.util.Locale.ROOT, "%.1f", value)
}

internal enum class DiscoveryAction(val label: String) {
    RETRY("重试"),
    REFRESH("刷新片单"),
    SOURCES("选择片源"),
    ADD("添加片源"),
    RESET_FILTERS("重置筛选"),
    SEARCH_ALL("搜索其他片源"),
    CLEAR_QUERY("清空搜索"),
}

internal data class DiscoveryRecovery(
    val title: String,
    val message: String,
    val primary: DiscoveryAction,
    val secondary: DiscoveryAction? = null,
)

/** 独立决定恢复路径，渲染层仅负责将动作交回 HomeState 或片源面板。 */
internal fun discoveryRecovery(
    failed: Boolean,
    query: String,
    filtered: Boolean,
    localOnly: Boolean,
    canSearchOtherSources: Boolean,
): DiscoveryRecovery {
    val keyword = query.trim()
    return when {
        failed -> DiscoveryRecovery(
            "暂时无法加载片单", "请检查网络连接，或切换到可用的片源。",
            DiscoveryAction.RETRY, DiscoveryAction.SOURCES,
        )
        filtered -> DiscoveryRecovery(
            "没有符合条件的影片",
            if (keyword.isEmpty()) "试试减少筛选条件，或选择其他片源。" else "重置筛选后会保留当前搜索词。",
            DiscoveryAction.RESET_FILTERS,
            if (keyword.isEmpty()) DiscoveryAction.SOURCES else DiscoveryAction.CLEAR_QUERY,
        )
        keyword.isNotEmpty() -> DiscoveryRecovery(
            "没有找到相关影片", "当前片源中没有匹配「$keyword」的结果。",
            if (canSearchOtherSources) DiscoveryAction.SEARCH_ALL else DiscoveryAction.CLEAR_QUERY,
            if (canSearchOtherSources) DiscoveryAction.CLEAR_QUERY else DiscoveryAction.SOURCES,
        )
        localOnly -> DiscoveryRecovery(
            "添加第一部影片", "在片源面板中选择「导入与直链」，添加订阅、文件或视频直链。",
            DiscoveryAction.ADD,
        )
        else -> DiscoveryRecovery(
            "这个频道暂时没有影片", "试试其他频道，或切换片源查看更多内容。",
            DiscoveryAction.SOURCES, DiscoveryAction.REFRESH,
        )
    }
}
