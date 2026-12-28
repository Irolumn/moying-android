package com.moying.app

import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp

private const val ChatIcon = "M3 4 H21 V17 H11 L6 21 V17 H3 Z M7 9 H17 M7 13 H13"
private const val GlobeIcon = "M12 2 A10 10 0 1 0 12 22 A10 10 0 1 0 12 2 M2 12 H22 M12 2 Q3 12 12 22 Q21 12 12 2"

@Composable
internal fun FilmDivider() {
    Spacer(Modifier.fillMaxWidth().height(Theme.Space.Hairline).background(Theme.Colors.Border.copy(alpha = .38f)))
}

@Composable
internal fun FilmLink(label: String, secondary: String = "", icon: String = Theme.IconPaths.Search, onClick: () -> Unit) {
    Row(Modifier.fillMaxWidth().heightIn(min = 48.dp).hapticClickable(onClick = onClick)
        .padding(vertical = 8.dp), verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(10.dp)) {
        AppIcon(icon, Modifier.size(16.dp), tint = Theme.Colors.Accent)
        AppText(label, Modifier.weight(1f), style = Theme.Type.Body, maxLines = 2)
        if (secondary.isNotBlank()) AppText(secondary, style = Theme.Type.Caption, color = Theme.Colors.Secondary)
        AppIcon(Theme.IconPaths.Chevron, Modifier.size(13.dp), tint = Theme.Colors.Muted)
    }
    FilmDivider()
}

@Composable
internal fun FilmAction(
    label: String, modifier: Modifier = Modifier, primary: Boolean = false, icon: String? = null, onClick: () -> Unit,
) {
    val shape = RoundedCornerShape(12.dp)
    val color = if (primary) Theme.Colors.OnAccent else Theme.Colors.Text
    Row(modifier.heightIn(min = 46.dp).clip(shape)
        .background(if (primary) Theme.Colors.Accent else Theme.Colors.Surface.copy(alpha = .52f))
        .border(Theme.Space.Hairline, if (primary) Theme.Colors.Accent else Theme.Colors.Border, shape)
        .hapticClickable(onClick = onClick).padding(horizontal = 8.dp, vertical = 8.dp),
        horizontalArrangement = Arrangement.spacedBy(7.dp, Alignment.CenterHorizontally),
        verticalAlignment = Alignment.CenterVertically) {
        icon?.let { AppIcon(it, Modifier.size(16.dp), tint = color) }
        AppText(label, style = Theme.Type.Label, color = color, maxLines = 1)
    }
}

@Composable
private fun FilmIdentity(state: FilmReaderState, movie: Movie) {
    val film = state.subject
    val meta = listOf(movie.year.ifBlank { film?.year.orEmpty() }, movie.region,
        movie.genres.ifBlank { movie.category }).filter { it.isNotBlank() }.joinToString("  ·  ")
    Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(14.dp),
        verticalAlignment = Alignment.CenterVertically) {
        if (movie.poster.isNotBlank()) {
            AssetImage(movie.poster, movie.title, Modifier.width(91.dp).aspectRatio(2f / 3f)
                .clip(RoundedCornerShape(10.dp)).background(Theme.Colors.Surface))
        }
        Column(Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(5.dp)) {
            Row(verticalAlignment = Alignment.CenterVertically) {
                AppText(state.title.ifBlank { movie.title }, Modifier.weight(1f), style = Theme.Type.Title, maxLines = 2)
                AppText("换条目  ›", Modifier.hapticClickable { state.pick() }.padding(start = 6.dp, top = 11.dp, bottom = 11.dp),
                    style = Theme.Type.Caption, color = Theme.Colors.Accent)
            }
            if (meta.isNotBlank()) AppText(meta, style = Theme.Type.Caption, color = Theme.Colors.Secondary, maxLines = 2)
            val description = when {
                film == null && state.lookupLoading -> "正在匹配豆瓣条目…"
                film == null && state.isDeviceMedia && state.matches == null ->
                    "本机视频默认不自动联网匹配，点「换条目」手动查找"
                film == null && state.matches == null && state.title.isBlank() ->
                    "尚未匹配，点「换条目」选择影片"
                film == null && state.matches == null -> "正在匹配豆瓣条目…"
                film == null -> "尚未匹配，点「换条目」选择影片"
                film.title.isBlank() -> "已选定豆瓣条目"
                !film.title.equals(state.title, true) -> "豆瓣片名《" + film.title + "》"
                else -> film.subtitle
            }
            if (description.isNotBlank()) AppText(description, style = Theme.Type.Caption, color = Theme.Colors.Secondary, maxLines = 2)
            val douban = film?.rating.orEmpty()
            val score = douban.ifBlank { movie.score.takeIf { (it.toDoubleOrNull() ?: 0.0) > 0.0 }.orEmpty() }
            if (score.isNotEmpty()) {
                Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                    AppText("★ $score", style = Theme.Type.Section, color = Theme.Colors.Warning)
                    AppText(if (douban.isNotBlank()) "豆瓣评分" else "片源评分", style = Theme.Type.Caption,
                        color = Theme.Colors.Secondary)
                }
            }
        }
    }
}

@Composable
internal fun FilmInfoPane(state: FilmReaderState, movie: Movie, episodeNumber: Int?) {
    Column(Modifier.fillMaxSize().verticalScroll(state.infoScroll).padding(horizontal = 18.dp, vertical = 16.dp),
        verticalArrangement = Arrangement.spacedBy(16.dp)) {
        FilmIdentity(state, movie)
        FilmTopics(state, movie, episodeNumber, editing = false)
        state.store.history.firstOrNull()?.let { page ->
            FilmLink("上次浏览的网页", "接着读", Theme.IconPaths.History) { state.open(page.url, page.scrollY) }
        }
        FilmLink("豆瓣原页", "可能含剧透", GlobeIcon) { state.showSubject(false) }
    }
}

internal fun filmTopics(series: Boolean, animation: Boolean): List<String> = buildList {
    add("演员与角色")
    add(if (series) "本集插曲" else "电影原声")
    add("取景地")
    if (animation) add("配音与主创")
    add("幕后制作")
}

@Composable
internal fun FilmTopics(state: FilmReaderState, movie: Movie, episode: Int?, editing: Boolean) {
    val animation = movie.genres.contains("动画") || movie.category.contains("动漫")
    var revealed by remember(state, episode) { mutableStateOf(false) }
    fun ask(term: String) {
        if (editing) state.applySearchShortcut(term)
        else state.search(term, episode = episode)
    }
    Column(Modifier.fillMaxWidth()) {
        val heading = when {
            editing -> "常用查询"
            episode != null -> "边看边查 · 第 $episode 集"
            else -> "边看边查"
        }
        AppText(heading, style = Theme.Type.Body.copy(fontWeight = FontWeight.Bold))
        AppText("外部网页可能包含剧透", Modifier.padding(top = 4.dp, bottom = 6.dp),
            style = Theme.Type.Caption, color = Theme.Colors.Secondary)
        for (topic in filmTopics(episode != null, animation)) {
            FilmLink(topic) { ask(if (topic == "本集插曲") "插曲 歌名" else topic) }
        }
        FilmAction(if (revealed) "收起剧透内容" else "短评与剧情 · 可能含剧透",
            Modifier.fillMaxWidth().padding(top = 12.dp), icon = ChatIcon) { revealed = !revealed }
        if (revealed) {
            FilmLink("豆瓣短评", "原站 · 可能含剧透", ChatIcon) { state.showSubject(true) }
            if (episode != null) {
                FilmLink("第 $episode 集剧情", "含剧透") { ask("剧情解析") }
                FilmLink("后续剧情", "含剧透") { ask("后续剧情") }
            }
            FilmLink("结局解析", "含剧透") { ask("结局解析") }
            if (!editing && movie.synopsis.isNotBlank()) {
                AppText("剧情简介", Modifier.padding(vertical = 10.dp), style = Theme.Type.Label)
                AppText(movie.synopsis, style = Theme.Type.Body, color = Theme.Colors.Secondary)
            }
        }
    }
}
