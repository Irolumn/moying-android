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
    val title: String = "",
) {
    fun arguments() = JSONObject().apply {
        if (action.isNotBlank()) put("action", action)
        if (query.isNotBlank()) put("query", query)
        if (title.isNotBlank()) put("title", title)
        if (amount != null) put(when (tool) {
            "set_sleep_timer" -> "minutes"
            "play_movie" -> "episode"
            else -> "offset_seconds"
        }, amount)
    }
}

private val relativeTime = Regex("""(快进|快退|后退)\s*(\d{1,3})\s*秒""")
private val timerMinutes = Regex("""(?:定时\s*(\d{1,3})\s*分钟|(\d{1,3})\s*分钟后暂停)""")
private val plainSearch = Regex("""搜片\s+([^《》？?]{1,36})""")
private val filmCommand = Regex("""(?:请)?(?:帮我)?(搜片|搜|搜索|找|播放|打开|放|续播|接着看|继续看|继续播放|收藏)\s*《([^《》\r\n]{1,60})》(?:\s*第\s*([1-9]\d{0,3})\s*集)?""")
private val pickGenre = Regex("""(?:帮我挑|推荐|来|给我推荐|挑)(?:一部|个)(喜剧|科幻|动作|悬疑|犯罪|恐怖|剧情|惊悚|动画|动漫|爱情|古装|冒险|奇幻|纪录|战争|武侠|推理|治愈|家庭|轻松)(?:片|电影|剧)?""")
private val savePreference = Regex("""(?:请)?(?:帮我)?记住[：:]([\s\S]*)""")

// Match full commands only. Normal discussion, negative sentences and questions stay in chat.
internal fun momoShortcut(raw: String, watching: Boolean): MomoShortcut? {
    val text = raw.trim().trimEnd('。', '！', '!').trim()
    when (text) {
        "更新片源", "刷新片源", "同步片源", "更新默认片源", "帮我更新片源" -> return MomoShortcut("refresh_sources")
        "片源状态", "检查片源", "查看片源状态" -> return MomoShortcut("source_status")
        "我的口味", "我的偏好", "你记得我喜欢什么", "你记得我喜欢什么？", "你记住了哪些偏好" ->
            return MomoShortcut("show_tastes")
        "回顾这段", "刚才讲了什么", "刚才讲了什么？", "回顾刚才的剧情" ->
            if (watching) return MomoShortcut("scene_recap")
    }
    savePreference.matchEntire(text)?.let { return MomoShortcut("remember_taste", query = it.groupValues[1].trim()) }
    filmCommand.matchEntire(text)?.let {
        val (verb, rawTitle, episode) = it.destructured
        val name = rawTitle.trim()
        if (name.isEmpty() || "://" in name) return null
        return when (verb) {
            "播放", "打开", "放" -> MomoShortcut("play_movie", title = name, amount = episode.toIntOrNull())
            else -> if (episode.isNotEmpty()) null else when (verb) {
                "续播", "接着看", "继续看", "继续播放" -> MomoShortcut("resume_watching", title = name)
                "收藏" -> MomoShortcut("toggle_favorite", title = name)
                else -> MomoShortcut("search_library", query = name)
            }
        }
    }
    if (!watching) {
        pickGenre.matchEntire(text)?.let { return MomoShortcut("pick_local", query = it.groupValues[1]) }
        plainSearch.matchEntire(text)?.let {
            val keyword = it.groupValues[1].trim()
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
    genre: String = "",
): AiToolOutcome {
    val box = repository as? TvBoxMovieRepository
    val watched = if (useHistory) repository?.history.orEmpty().toList() else emptyList()
    val favorites = if (useHistory) box?.favorites.orEmpty().toList() else emptyList()
    val memories = AiMemoryStore.readSnapshot(context).recalled
    val feedback = RecommendationFeedbackStore.get(context).snapshot
    val movie = withContext(Dispatchers.Default) {
        val candidates = AiDailyPicksLogic.selectThreeCandidates(
            momoTastePool(catalog, memories, genre), watched.mapTo(hashSetOf()) { it.movieId },
            watched.mapNotNull { repository?.getMovie(it.movieId)?.recommendationTitleKey() }.toSet(),
            favorites, feedback, memories, refreshOffset = index / 3,
        )
        if (candidates.isEmpty()) null else candidates[index % candidates.size]
    } ?: return AiToolOutcome("当前列表里没挑到合适的" + genre + "片子。换个分类，或者去搜片试试。")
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
