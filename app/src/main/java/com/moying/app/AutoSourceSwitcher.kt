package com.moying.app

/**
 * 纯 Kotlin 自动换源状态机（参考 FongMi/TV 多线路故障转移思路，零 Android 依赖）：
 * - 持续卡顿超阈值或线路报错时，按「同片其余线路 → 跨片源同名可用线路」顺序自动切换并恢复进度；
 * - 内置已试黑名单、冷却间隔与单集上限，避免弱网环境下死循环抖动。
 */
internal class AutoSourceFailoverTracker(
    private val cooldownMillis: Long = DefaultCooldownMillis,
    private val maxAttempts: Int = DefaultMaxAttempts,
) {
    private val triedRoutes = LinkedHashSet<String>()
    private val triedMovies = LinkedHashSet<String>()
    private var attempts = 0
    private var lastAttemptAt = 0L
    private var current: Pair<String, Int>? = null
    private var pendingSwitch: Pair<String, Int>? = null

    // 跨源会重建 PlayerScreen，只有同一集的自动交接才沿用尝试记录。
    fun expectSwitch(movieId: String, episode: Int) {
        pendingSwitch = movieId to episode
    }

    fun attach(movieId: String, episode: Int, routeId: String) {
        val next = movieId to episode
        if (current != next) {
            if (pendingSwitch != next) resetForNewEpisode(movieId, routeId)
            else if (current?.first != movieId) triedRoutes.clear()
            current = next
        }
        pendingSwitch = null
        markCurrentTried(movieId, routeId)
    }

    fun remainingCooldown(now: Long): Long =
        if (lastAttemptAt == 0L) 0L else (cooldownMillis - (now - lastAttemptAt)).coerceAtLeast(0L)

    val attemptCount: Int get() = attempts

    fun resetForNewEpisode(movieId: String, routeId: String) {
        triedRoutes.clear()
        triedMovies.clear()
        if (movieId.isNotBlank()) triedMovies.add(movieId)
        if (routeId.isNotBlank()) triedRoutes.add(routeId)
        attempts = 0
        lastAttemptAt = 0L
    }

    fun markCurrentTried(movieId: String, routeId: String) {
        if (movieId.isNotBlank()) triedMovies.add(movieId)
        if (routeId.isNotBlank()) triedRoutes.add(routeId)
    }

    /** 稳定流畅播放一段时间后重置尝试次数，允许后续再次遇到故障时兜底切换。 */
    fun markPlaybackHealthy(movieId: String, routeId: String) {
        resetForNewEpisode(movieId, routeId)
    }

    fun canTrigger(nowElapsedMillis: Long): Boolean {
        if (attempts >= maxAttempts) return false
        return remainingCooldown(nowElapsedMillis) == 0L
    }

    fun recordAttempt(nowElapsedMillis: Long) {
        attempts++
        lastAttemptAt = nowElapsedMillis
    }

    fun selectFallbackRoute(
        currentEpisode: Episode?,
        routes: List<PlaybackRoute>,
    ): RouteEpisodeMatch? {
        if (currentEpisode == null) return null
        for (candidate in routes) {
            if (candidate.id in triedRoutes) continue
            val matched = matchRouteEpisode(currentEpisode, listOf(candidate)) ?: continue
            if (matched.episode.url.isNotBlank()) {
                triedRoutes.add(candidate.id)
                return matched
            }
        }
        return null
    }

    fun selectFallbackMovie(
        currentEpisode: Episode?,
        alternatives: List<Movie>,
        routesFor: (String) -> List<PlaybackRoute>,
    ): Triple<Movie, PlaybackRoute, Episode>? {
        if (currentEpisode == null) return null
        for (movie in alternatives) {
            if (movie.id in triedMovies) continue
            val routes = routesFor(movie.id)
            val matched = matchRouteEpisode(currentEpisode, routes) ?: continue
            if (matched.episode.url.isNotBlank()) {
                triedMovies.add(movie.id)
                return Triple(movie, matched.route, matched.episode)
            }
        }
        return null
    }

    companion object {
        const val StallThresholdMillis = 12_000L
        const val ErrorTriggerDelayMillis = 1_400L
        const val HealthyResetMillis = 18_000L
        const val DefaultCooldownMillis = 12_000L
        const val DefaultMaxAttempts = 4
    }
}
