package com.moying.app

import android.content.Context
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import org.json.JSONObject

internal data class MomoShortcut(
    val tool: String,
    val action: String = "",
    val amount: Int? = null,
    val query: String = "",
) {
    fun arguments() = JSONObject().apply {
        if (action.isNotBlank()) put("action", action)
        if (query.isNotBlank()) put("query", query)
        if (amount != null) put(if (tool == "set_sleep_timer") "minutes" else "offset_seconds", amount)
    }
}

private val relativeTime = Regex("""(快进|快退|后退)\s*(\d{1,3})\s*秒""")
private val timerMinutes = Regex("""(?:定时\s*(\d{1,3})\s*分钟|(\d{1,3})\s*分钟后暂停)""")
private val explicitSearch = Regex("""搜片\s+(.{1,36})|(?:搜片|搜|搜索)\s*《([^《》]{1,36})》""")

// Match full commands only. Normal discussion, negative sentences and questions stay in chat.
internal fun momoShortcut(raw: String, watching: Boolean): MomoShortcut? {
    val text = raw.trim().trimEnd('。', '！', '!').trim()
    if (!watching) {
        explicitSearch.matchEntire(text)?.let {
            val keyword = it.groupValues[1].ifBlank { it.groupValues[2] }.trim()
            if (keyword.isNotEmpty() && !keyword.contains("://")) return MomoShortcut("search_library", query = keyword)
        }
        return when (text) {
            "接着看", "继续播放", "继续看", "续播" -> MomoShortcut("resume_watching")
            "帮我挑", "帮我挑一部", "换一部" -> MomoShortcut("pick_local")
            "我的书签", "最近书签" -> MomoShortcut("find_moment_bookmarks")
            else -> null
        }
    }
    relativeTime.matchEntire(text)?.let {
        val delta = it.groupValues[2].toInt()
        if (delta in 1..600) return MomoShortcut("control_player", "seek_relative",
            if (it.groupValues[1] == "快进") delta else -delta)
    }
    timerMinutes.matchEntire(text)?.let {
        val n = it.groupValues[1].ifBlank { it.groupValues[2] }.toInt()
        if (n in 1..480) return MomoShortcut("set_sleep_timer", amount = n)
    }
    return when (text) {
        "记下这幕", "记下这一幕", "存书签", "保存书签" -> MomoShortcut("save_moment_bookmark")
        "收藏这部", "收藏本片" -> MomoShortcut("toggle_favorite")
        "跳过片头", "帮我跳过片头" -> MomoShortcut("control_player", "skip_intro")
        "换源", "换个源" -> MomoShortcut("control_player", "switch_source")
        "暂停", "暂停播放" -> MomoShortcut("control_player", "pause")
        "接着看", "继续播放", "继续看" -> MomoShortcut("control_player", "play")
        "下一集" -> MomoShortcut("control_player", "next_episode")
        "取消定时" -> MomoShortcut("set_sleep_timer", amount = 0)
        else -> null
    }
}

internal suspend fun pickMomoMovie(
    context: Context,
    repository: MovieRepository?,
    catalog: List<Movie>,
    index: Int,
    useHistory: Boolean,
): AiToolOutcome {
    val box = repository as? TvBoxMovieRepository
    val watched = if (useHistory) repository?.history.orEmpty().toList() else emptyList()
    val favorites = if (useHistory) box?.favorites.orEmpty().toList() else emptyList()
    val memories = AiMemoryStore.readSnapshot(context).recalled
    val feedback = RecommendationFeedbackStore.get(context).snapshot
    val movie = withContext(Dispatchers.Default) {
        val candidates = AiDailyPicksLogic.selectThreeCandidates(
            catalog, watched.mapTo(hashSetOf()) { it.movieId },
            watched.mapNotNull { repository?.getMovie(it.movieId)?.recommendationTitleKey() }.toSet(),
            favorites, feedback, memories, refreshOffset = index / 3,
        )
        if (candidates.isEmpty()) null else candidates[index % candidates.size]
    } ?: return AiToolOutcome("当前列表里没挑到合适的片子。换个分类，或者去搜片试试。")
    val meta = listOf(movie.year, movie.genres.ifBlank { movie.category }, movie.score.takeIf { parseMovieScore(it) > 0 }?.let { "${it}分" }.orEmpty())
        .filter { it.isNotBlank() }.joinToString(" · ")
    return AiToolOutcome(AiDailyPicksLogic.fallbackReason(movie, favorites, memories), movieCards = listOf(
        AiMovieCard(movie.id, movie.title, meta, isFavorite = box?.isFavorite(movie.id) == true),
    ))
}

internal suspend fun TvBoxMovieRepository.changeMomoFavorite(movie: Movie, favorite: Boolean): Boolean {
    if (favorite && getPlaybackRoutes(movie.id).isEmpty()) {
        withContext(Dispatchers.IO) { runCatching { ensureMovieDetailLoaded(movie.id) } }
    }
    return withContext(Dispatchers.Main) { setFavorite(movie, favorite) }
}
