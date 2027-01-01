package com.moying.app

internal data class PetSuggestion(
    val text: String,
    val prompt: String,
    val movie: Movie? = null,
    val key: String,
    val recent: List<PetViewing> = emptyList(),
)

private val petGenericTags = setOf("电影", "电视剧", "连续剧", "剧集", "其他", "其它", "未分类", "视频")

private fun Movie.petEligible(feedback: RecommendationFeedbackSnapshot): Boolean =
    id.isNotBlank() && !id.isDeviceMovieId() && !id.startsWith("local:") && !id.startsWith("live:") &&
        "直播" !in status && "直播" !in category && "本地" !in category &&
        title.aiLabel().isNotBlank() && title.trim() !in setOf("未知", "暂无", "导入媒体", "null") &&
        !feedback.isDismissed(this) && metadataValues(genres).none { (feedback.dislikedGenres[it] ?: 0) > 0 }

// The parent stores opaque daily tokens only. Never persist a title, playhead or source ID.
private fun Movie.petKey(type: String): String {
    val (name, date) = recommendationTitleKey()
    return "$type:" + (name.withoutAudioSuffix() to date).hashCode().toUInt().toString(16)
}

private fun Movie.chatKey(history: WatchHistory) =
    "chat:" + (petKey("chat") to history.displayEpisode).hashCode().toUInt().toString(16)

private fun Movie.bubbleTitle(): String {
    val name = title.aiLabel()
    return if (name.length <= 12) "《$name》" else "《${name.take(11).trimEnd()}…》"
}

private fun petConversation(movie: Movie, history: WatchHistory, seed: Int): PetSuggestion {
    val episode = if ((movie.episodeCount > 1 || history.displayEpisode > 1) && history.displayEpisode > 0) {
        "第${history.displayEpisode}集"
    } else ""
    val time = if (history.positionMillis >= 1_000L) formatTime(history.positionMillis) else ""
    val point = listOf(episode, time).filter { it.isNotEmpty() }.joinToString(" ")
    val title = movie.bubbleTitle()
    val focus = episode.ifEmpty { time }
    val opening = if (focus.isEmpty()) title else "${title}看到$focus"
    val (question, topic) = when (Math.floorMod(seed, 6)) {
        0 -> "哪一幕让你停下来想了想？" to "先问问我对哪一幕印象最深"
        1 -> "你最想跟谁聊两句呀？" to "要是能和里面的人聊几句，你会选谁"
        2 -> "有没有谁让你改观了？" to "聊聊哪个角色最让人改观"
        3 -> "哪句台词还在你脑子里打转？" to "聊聊让人记得住的台词"
        4 -> "你最想拉谁一起看？" to "聊聊这部片适合跟谁一起看"
        else -> "这个节奏你喜欢吗？" to "我想聊聊故事的节奏"
    }
    val progress = if (point.isEmpty()) "" else "我看到${point}了。"
    return PetSuggestion(
        text = "$opening，$question",
        prompt = "墨墨，陪我聊聊《${movie.title.aiLabel()}》吧。${progress}${topic}，先别剧透哦。",
        key = movie.chatKey(history),
    )
}

/** No request or playback side effects. The caller decides when a bubble is appropriate. */
internal fun petSuggestion(
    recent: List<Pair<WatchHistory, Movie>>,
    catalog: List<Movie>,
    memories: List<AiMemoryItem>,
    feedback: RecommendationFeedbackSnapshot,
    preferFilm: Boolean,
    previous: Set<String>,
    seed: Int,
): PetSuggestion? {
    val now = System.currentTimeMillis()
    val records = recent.take(12).filter { (history, movie) ->
        now - history.watchedAt in 0L..30L * 86_400_000L && history.movieId == movie.id && movie.petEligible(feedback)
    }
    val anchors = momoTastePool(records.map { it.second }, memories).distinctBy { it.petKey("chat") }.take(4)
    if (anchors.isEmpty()) return null

    // Project only eligible records into the small set of fields allowed in an invitation.
    fun views(first: Movie? = null) = anchors.sortedByDescending { it == first }.take(3).map { film ->
        val history = records.first { it.second == film }.first
        PetViewing(film.title.aiLabel(), film.genres.petTags(), history.displayEpisode
            .takeIf { it > 0 && (film.episodeCount > 1 || it > 1) }, history.positionMillis.coerceAtLeast(0))
    }

    fun chat(): PetSuggestion? {
        for (movie in anchors) {
            val history = records.first { it.second == movie }.first
            if (movie.chatKey(history) !in previous) return petConversation(movie, history, seed).copy(recent = views(movie))
        }
        return null
    }
    if (!preferFilm) chat()?.let { return it }

    val genres = anchors.flatMap { metadataValues(it.genres) }.toSet() - petGenericTags
    val cast = anchors.flatMap { metadataValues(it.cast) }.toSet()
    fun shared(tags: String, known: Set<String>) = metadataValues(tags).firstOrNull {
        it in known && it.length in 2..12 && it.aiLabel() == it
    }
    val matches = catalog.filter { candidate ->
        (shared(candidate.genres, genres) != null || shared(candidate.cast, cast) != null) &&
            candidate.petEligible(feedback) && candidate.petKey("film") !in previous
    }
    val picks = AiDailyPicksLogic.selectThreeCandidates(
        catalog = momoTastePool(matches, memories),
        watchedIds = recent.mapTo(hashSetOf()) { it.first.movieId },
        watchedTitleKeys = recent.mapTo(hashSetOf()) { it.second.recommendationTitleKey() },
        favoriteMovies = anchors,
        feedback = feedback,
        memories = memories,
        hourOfDay = 12,
    )
    if (picks.isEmpty()) return chat()
    val movie = picks[Math.floorMod(seed, picks.size)]
    val actor = shared(movie.cast, cast)
    val title = movie.bubbleTitle()
    val text = if (actor != null) {
        "${title}里也有$actor，要一起看看吗？"
    } else {
        "还想看${shared(movie.genres, genres)}吗？我给你挑了$title。"
    }
    val related = anchors.firstOrNull { anchor ->
        if (actor != null) actor in metadataValues(anchor.cast)
        else metadataValues(anchor.genres).any { it == shared(movie.genres, genres) }
    }
    return PetSuggestion(text, prompt = "", movie = movie, key = movie.petKey("film"), recent = views(related))
}
