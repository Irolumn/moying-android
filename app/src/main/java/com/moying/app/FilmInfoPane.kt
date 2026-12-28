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
        Row(horizontalArrangement = Arrangement.spacedBy(10.dp)) {
            FilmAction("本片短评", Modifier.weight(1f), primary = true, icon = ChatIcon) { state.showSubject(true) }
            FilmAction("豆瓣原页", Modifier.weight(1f), icon = GlobeIcon) { state.showSubject(false) }
        }
        AppText("短评可能含剧透", Modifier.align(Alignment.CenterHorizontally),
            style = Theme.Type.Caption, color = Theme.Colors.Muted)
        state.store.history.firstOrNull()?.let { page ->
            FilmLink(page.title, "接着读", Theme.IconPaths.History) { state.open(page.url, page.scrollY) }
        }
        if (movie.synopsis.isNotBlank()) {
            Column(verticalArrangement = Arrangement.spacedBy(7.dp)) {
                Row(verticalAlignment = Alignment.CenterVertically) {
                    AppText("剧情简介", Modifier.weight(1f), style = Theme.Type.Body.copy(fontWeight = FontWeight.Bold))
                    if (movie.synopsis.length > 60) {
                        AppText(if (state.expandedSynopsis) "收起" else "展开全文",
                            Modifier.hapticClickable { state.expandedSynopsis = !state.expandedSynopsis }.padding(vertical = 7.dp),
                            style = Theme.Type.Caption, color = Theme.Colors.Accent)
                    }
                }
                AppText(movie.synopsis, style = Theme.Type.Body, color = Theme.Colors.Secondary,
                    maxLines = if (state.expandedSynopsis || movie.synopsis.length <= 60) Int.MAX_VALUE else 3)
            }
            FilmDivider()
        }
        Column {
            AppText("继续探索", Modifier.padding(bottom = 4.dp), style = Theme.Type.Body.copy(fontWeight = FontWeight.Bold))
            if (episodeNumber != null) FilmLink("第" + episodeNumber + "集剧情", "含剧透") {
                state.search("剧情解析", episode = episodeNumber)
            }
            val cast = if (movie.genres.contains("动画") || movie.category.contains("动漫")) "配音与主创" else "演员与主创"
            FilmLink(cast, state.engine.label) { state.search(cast, episode = episodeNumber) }
            FilmLink("幕后制作", state.engine.label) { state.search("幕后制作", episode = episodeNumber) }
            FilmLink("结局解析", "含剧透") { state.search("结局解析", episode = episodeNumber) }
        }
    }
}
