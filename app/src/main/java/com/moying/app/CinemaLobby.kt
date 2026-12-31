package com.moying.app

import androidx.compose.foundation.background
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.runtime.*
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.semantics.*
import androidx.compose.ui.unit.dp
import java.time.LocalTime
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext

internal fun fitsCinemaBreak(item: WatchHistory): Boolean =
    item.positionMillis > 0L && item.durationMillis > item.positionMillis &&
        item.durationMillis - item.positionMillis <= 20 * 60_000L && !isHistoryWatched(item)

internal fun Movie.isLightCinemaPick(): Boolean =
    listOf("喜剧", "搞笑", "轻松", "治愈", "日常", "下饭", "综艺").any { it in genres || it in category } &&
        listOf("恐怖", "惊悚", "虐心").none { it in genres || it in category }

private enum class LobbyMode { PERSONAL, LIGHT, SHORT }

@Composable
private fun RowScope.LobbyAction(text: String, primary: Boolean = false, onClick: () -> Unit) {
    Box(Modifier.weight(1f).heightIn(min = Theme.Size.Touch).clip(RoundedCornerShape(Theme.Radius.Poster))
        .background(if (primary) Theme.Colors.Accent else Theme.Glass.FieldFill)
        .hapticClickable(onClick = onClick).semantics { role = Role.Button }
        .padding(8.dp), contentAlignment = Alignment.Center) {
        AppText(text, style = Theme.Type.Label, maxLines = 2,
            color = if (primary) Theme.Colors.OnAccent else Theme.Colors.Text)
    }
}

@Composable
internal fun CinemaLobby(
    catalog: List<Movie>,
    repository: MovieRepository?,
    useHistory: Boolean,
    hasHistory: Boolean,
    toggleHistory: () -> Unit,
    hasChat: Boolean,
    resumeChat: () -> Unit,
    diary: (() -> Unit)?,
    annual: () -> Unit,
    perform: (MomoShortcut) -> Unit,
    play: (Movie) -> Unit,
) {
    val context = LocalContext.current.applicationContext
    val hour = remember { LocalTime.now().hour }
    val greeting = when (hour) {
        in 5..10 -> "早上好"
        in 11..13 -> "中午好"
        in 14..17 -> "下午好"
        in 18..22 -> "晚上好"
        else -> "夜深了"
    }
    var mode by rememberSaveable(useHistory) { mutableStateOf(LobbyMode.PERSONAL) }
    var offset by rememberSaveable(mode) { mutableIntStateOf(0) }
    var archive by rememberSaveable { mutableStateOf(false) }
    val history = if (useHistory) repository?.history.orEmpty().toList() else emptyList()
    val favorites = if (useHistory) (repository as? TvBoxMovieRepository)?.favorites.orEmpty().toList() else emptyList()
    val memories = AiMemoryStore.rememberSnapshot().recalled
    val feedback = RecommendationFeedbackStore.get(context).snapshot
    val recent = remember(history, repository, catalog) {
        history.take(80).mapNotNull { item -> repository?.getMovie(item.movieId)?.let { item to it } }
    }
    val page = key(mode, offset, useHistory, memories, feedback) {
        produceState<Pair<List<Movie>, Boolean>?>(null, catalog, recent, favorites) {
            value = withContext(Dispatchers.Default) {
                if (mode == LobbyMode.SHORT) {
                    val ready = recent.filter { fitsCinemaBreak(it.first) }.map { it.second }
                        .filterNot { feedback.isDismissed(it) }.distinctBy { it.cinemaPickKey() }
                    if (ready.size <= 3) ready to false else List(3) { ready[(offset * 3 + it) % ready.size] } to true
                } else {
                    var count = 0
                    AiDailyPicksLogic.selectThreeCandidates(
                        momoTastePool(catalog, memories, if (mode == LobbyMode.LIGHT) "轻松" else ""),
                        history.mapTo(hashSetOf()) { it.movieId },
                        recent.mapTo(hashSetOf()) { it.second.recommendationTitleKey() },
                        favorites + recent.take(4).map { it.second }, feedback, memories, hour, offset,
                        poolSize = { count = it },
                    ) to (count > 3)
                }
            }
        }.value
    }
    val picks = page?.first
    val recentGenre = recent.firstOrNull()?.second?.genres?.let { metadataValues(it).firstOrNull() }
        ?.takeIf { it.length in 2..6 }
    val title = when (mode) {
        LobbyMode.PERSONAL -> if (recentGenre != null) "$greeting，想再看点${recentGenre}吗？" else "$greeting，今天看点什么？"
        LobbyMode.LIGHT -> "挑点轻松的，歇一会儿"
        LobbyMode.SHORT -> "还剩 20 分钟以内的剧集"
    }
    AppText(title, style = Theme.Type.Section, maxLines = 2)
    Row(Modifier.fillMaxWidth().horizontalScroll(rememberScrollState()), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
        AiChip("今天有点累", mode == LobbyMode.LIGHT) {
            mode = if (mode == LobbyMode.LIGHT) LobbyMode.PERSONAL else LobbyMode.LIGHT
        }
        AiChip("只有 20 分钟", mode == LobbyMode.SHORT) {
            mode = if (mode == LobbyMode.SHORT) LobbyMode.PERSONAL else LobbyMode.SHORT
        }
        if (hasHistory) AiChip(if (useHistory) "参考最近观看" else "未参考历史", useHistory, onClick = toggleHistory)
    }
    when {
        picks == null -> Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            repeat(3) { PosterSkeletonCard(Modifier.weight(1f)) }
        }
        picks.isNotEmpty() -> {
            val badges = if (mode != LobbyMode.SHORT) emptyMap() else recent.associate { (record, movie) ->
                movie.id to "剩 ${formatTime((record.durationMillis - record.positionMillis).coerceAtLeast(0L))}"
            }
            CinemaShelf(picks, play, badges = badges)
            Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                LobbyAction(if (picks.size > 1) "随便放一部" else "播放这部", true) { play(picks.random()) }
                if (page?.second == true) LobbyAction("换一批") { offset++ }
            }
        }
        else -> AppText(when (mode) {
            LobbyMode.SHORT -> if (useHistory) "最近没有能在 20 分钟内看完的续播记录。" else "开启「参考最近观看」后，可按实际剩余时长筛选。"
            LobbyMode.LIGHT -> "当前列表没有合适的轻松片，去搜片试试「喜剧」。"
            else -> "暂时没有新的推荐，换个分类或直接告诉我想看什么。"
        }, style = Theme.Type.Body, color = Theme.Colors.Secondary)
    }
    Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
        LobbyAction(if (hasChat) "继续上次的话题" else "聊聊想看的片") { resumeChat() }
        LobbyAction(if (archive) "收起观影足迹" else "我的观影足迹") { archive = !archive }
    }
    if (archive) Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
        if (diary != null) LobbyAction("观影日记", onClick = diary)
        LobbyAction("书签") { perform(MomoShortcut("find_moment_bookmarks")) }
        if (repository != null) LobbyAction("年度报告", onClick = annual)
    }
    Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
        LobbyAction("接着看") { perform(MomoShortcut("resume_watching")) }
        LobbyAction("帮我挑一部") { perform(MomoShortcut("pick_local")) }
    }
    Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
        LobbyAction("我的口味") { perform(MomoShortcut("show_tastes")) }
        LobbyAction("片源状态") { perform(MomoShortcut("source_status")) }
        LobbyAction("更新片源") { perform(MomoShortcut("refresh_sources")) }
    }
}
