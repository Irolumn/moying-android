package com.moying.app

import androidx.compose.foundation.background
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.runtime.*
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.unit.dp
import androidx.compose.ui.window.Dialog
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.withContext

internal fun remainingWatchMillis(movie: Movie, record: WatchHistory?): Long? {
    val duration = record?.durationMillis?.takeIf { it > 0 }
        ?: movie.durationMillis.takeIf { it > 0 && movie.episodeCount == 1 } ?: return null
    return (duration - (record?.positionMillis ?: 0)).takeIf { it > 0 }
}

internal data class MealPick(val movie: Movie, val record: WatchHistory?, val replay: Boolean) {
    val remaining: Long? get() = remainingWatchMillis(movie, record)
    val description: String get() = listOfNotNull(
        if (replay) "重温" else if ((record?.positionMillis ?: 0) > 0) "续播" else null,
        record?.let { episodeLabel(movie, it.displayEpisode) },
        remaining?.let { "剩 " + formatTime(it) } ?: "时长未知",
    ).joinToString(" · ")
}

internal fun mealCandidates(picks: List<MealPick>, minutes: Int): List<MealPick> {
    if (minutes <= 0) return picks
    val fits = picks.filter { (it.remaining ?: Long.MAX_VALUE) <= minutes * 60_000L }
    return fits.ifEmpty { picks }
}

private suspend fun TvBoxMovieRepository.mealPicks(films: List<Movie>, replay: Boolean): List<MealPick> =
    withContext(Dispatchers.Default) {
        buildList {
            for (movie in films) {
                ensureActive()
                val prior = historyFor(movie.id)
                val routes = getPlaybackRoutes(movie.id)
                if (!replay) {
                    val resume = seriesResume(movie, prior)
                    if (resume != null && isHistoryWatched(resume)) continue
                    if (prior == null && latestFor(movie.id) != null) continue
                    add(MealPick(movie, resume, false))
                    continue
                }
                val route = routes.lineFor(prior) ?: continue
                val line = route.seriesLine(movie)
                for (episode in route.episodes) {
                    if (episode.url.isBlank()) continue
                    val published = episode.publishedIndex()
                    if (movie.episodeCount > 1 && line?.byNumber?.get(published) != episode) continue
                    val old = if (episode.number == prior?.episode) EpisodeProgress(prior.positionMillis, prior.durationMillis)
                        else journal.read(movie.id, route.id, episode.number)
                    if (old == null || !old.watched) continue
                    val position = replayJournal.read(movie.id, route.id, episode.number)?.resumeAt ?: 0L
                    val start = WatchHistory(movie.id, episode.number, position, old.duration, 0, route.id, published)
                    add(MealPick(movie, start, true))
                }
            }
        }
    }

@Composable
internal fun MealDialog(
    repository: TvBoxMovieRepository, store: LibraryCollectionsStore, loaded: List<Movie>,
    onDismiss: () -> Unit, onStart: (MealPick, Int) -> Unit,
) {
    var minutes by rememberSaveable { mutableIntStateOf(15) }
    var replay by rememberSaveable { mutableStateOf(false) }
    var folder by rememberSaveable { mutableStateOf("") }
    val collections = repository.unifiedCollections(store.snapshot).collections
    val favorites = repository.favorites
    val history = repository.history
    val films = remember(folder, favorites, history, collections, loaded) {
        when (folder) {
            "" -> history.mapNotNull { repository.getMovie(it.movieId) } + favorites + loaded
            "favorites" -> favorites
            else -> collections.find { it.id == folder }?.movieIds.orEmpty().mapNotNull(repository::getMovie)
        }.distinctBy { it.workKey() }
    }
    var picks by remember(films, replay) { mutableStateOf<List<MealPick>?>(null) }
    LaunchedEffect(films, replay) { picks = repository.mealPicks(films, replay) }
    val choices = remember(picks, minutes) { mealCandidates(picks.orEmpty(), minutes) }
    var pick by remember(choices, minutes) { mutableStateOf(choices.randomOrNull()) }
    ColorOs17Dialog(onDismissRequest = onDismiss) { animateDismiss ->
        Column(Modifier.fillMaxWidth().heightIn(max = 620.dp).clip(RoundedCornerShape(24.dp))
            .background(Theme.Colors.Background).padding(18.dp),
            verticalArrangement = Arrangement.spacedBy(12.dp)) {
            Row(verticalAlignment = Alignment.CenterVertically) {
                AppText("下饭模式", Modifier.weight(1f), Theme.Type.Title)
                IconAction("关闭下饭模式", Theme.IconPaths.Close, animateDismiss)
            }
            Column(Modifier.weight(1f, fill = false).verticalScroll(rememberScrollState()),
                verticalArrangement = Arrangement.spacedBy(12.dp)) {
                Row(Modifier.horizontalScroll(rememberScrollState()), horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                    for (value in listOf(15, 30, 0)) {
                        PlayerChip(if (value > 0) "$value 分钟" else "只看一集", { minutes = value }, selected = minutes == value)
                    }
                }
                AppText("从哪里挑", style = Theme.Type.Label)
                Row(Modifier.horizontalScroll(rememberScrollState()), horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                    PlayerChip("随便挑", { folder = "" }, selected = folder.isEmpty())
                    PlayerChip("全部收藏", { folder = "favorites" }, selected = folder == "favorites")
                    collections.forEach { item ->
                        PlayerChip(item.name, { folder = item.id }, selected = folder == item.id)
                    }
                }
                Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    PlayerChip("接着看", { replay = false }, selected = !replay)
                    PlayerChip("经典重温", { replay = true }, selected = replay)
                }
                if (replay) AppText("只挑看完的剧集，重温进度单独保存", style = Theme.Type.Caption, color = Theme.Colors.Accent)
                val selected = pick
                if (selected == null) {
                    AppText(when {
                        picks == null -> "正在挑片…"
                        replay -> "这里还没有看完的剧集，试试其他片单"
                        else -> "暂无可续播的影片，试试其他片单或经典重温"
                    }, style = Theme.Type.Body)
                } else {
                    Row(Modifier.fillMaxWidth().clip(RoundedCornerShape(16.dp)).background(Theme.Colors.AccentSurface)
                        .padding(12.dp), verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.spacedBy(12.dp)) {
                        AssetImage(selected.movie.poster, selected.movie.title,
                            Modifier.width(62.dp).aspectRatio(Theme.Size.CoverAspect).clip(RoundedCornerShape(10.dp)))
                        Column(Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(6.dp)) {
                            AppText(selected.movie.title, style = Theme.Type.Label, maxLines = 2)
                            AppText(selected.description, style = Theme.Type.Caption)
                        }
                    }
                    AppText(when {
                        minutes == 0 -> "本集播完自动暂停"
                        selected.remaining == null -> "时长未知，播放 $minutes 分钟后暂停"
                        selected.remaining!! > minutes * 60_000L -> "本集较长，$minutes 分钟后暂停，可下次续播"
                        else -> "按原速预计能看完，$minutes 分钟后暂停"
                    }, style = Theme.Type.Caption, color = Theme.Colors.Secondary)
                }
            }
            Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(10.dp)) {
                ActionButton("换一个", { pick = choices.filterNot { it == pick }.randomOrNull() },
                    Modifier.weight(1f), primary = false, enabled = choices.size > 1)
                ActionButton("开始播放", { pick?.let { onStart(it, minutes) } }, Modifier.weight(1f), enabled = pick != null)
            }
        }
    }
}
