package com.moying.app

import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.semantics.*
import androidx.compose.ui.unit.dp

@Composable
internal fun CinemaShelf(
    movies: List<Movie>,
    open: (Movie) -> Unit,
    reasons: Map<String, String> = emptyMap(),
    dismiss: ((String) -> Unit)? = null,
    badges: Map<String, String> = emptyMap(),
) {
    if (movies.isEmpty()) return
    val tiles = movies.take(3)
    val shape = RoundedCornerShape(Theme.Radius.Poster)
    var selectedId by remember(tiles.map { it.id }) { mutableStateOf(tiles.first().id) }
    val active = tiles.firstOrNull { it.id == selectedId } ?: tiles.first()
    val accent = Theme.Colors.Accent
    Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(10.dp)) {
        tiles.forEach { film ->
            val focused = reasons.isNotEmpty() && film.id == active.id
            Column(Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(4.dp)) {
                Box(Modifier.fillMaxWidth().aspectRatio(Theme.Size.CoverAspect)
                    .clip(shape).background(Theme.Colors.PosterFallback)
                    .hapticClickable { open(film) }
                    .semantics { role = Role.Button; contentDescription = "打开《${film.title}》" }) {
                    AssetImage(film.poster.ifBlank { film.backdrop }, "", Modifier.fillMaxSize(),
                        alignment = HeroPosterAlignment, placeholder = { CinemaStandIn(film.id) })
                    Box(Modifier.fillMaxWidth().height(36.dp).align(Alignment.BottomCenter)
                        .background(Brush.verticalGradient(listOf(Color.Transparent, Color.Black.copy(alpha = .76f)))))
                    val year = film.year.trim().take(4)
                    val score = film.score.takeIf { parseMovieScore(it) > 0f }?.let { "${it}分" }.orEmpty()
                    AppText(badges[film.id] ?: listOf(year, score).filter { it.isNotBlank() }.joinToString(" · "),
                        Modifier.align(Alignment.BottomStart).padding(6.dp), Theme.Type.NumericMicro, Color.White, maxLines = 1)
                }
                Row(Modifier.fillMaxWidth().heightIn(min = Theme.Size.Touch)
                    .hapticClickable { if (reasons.isEmpty()) open(film) else selectedId = film.id }
                    .semantics(mergeDescendants = true) {
                        role = Role.Button
                        if (reasons.isNotEmpty()) {
                            selected = focused
                            contentDescription = "查看《${film.title}》推荐理由"
                        }
                    }, verticalAlignment = Alignment.CenterVertically) {
                    if (focused) Box(Modifier.width(3.dp).height(14.dp).background(accent))
                    AppText(film.title, Modifier.weight(1f).padding(start = if (focused) 4.dp else 0.dp),
                        style = Theme.Type.Label, color = if (focused) accent else Theme.Colors.Text, maxLines = 2)
                }
            }
        }
        repeat(3 - tiles.size) { Spacer(Modifier.weight(1f)) }
    }
    reasons[active.id]?.let { reason ->
        Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
            Column(Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(4.dp)) {
                AppText("推荐《${active.title}》 · ${active.genres.ifBlank { active.category }}",
                    style = Theme.Type.Caption, color = accent, maxLines = 1)
                AppText(reason, style = Theme.Type.Caption, color = Theme.Colors.Secondary, maxLines = 3)
            }
            if (dismiss != null) IconAction("少推荐《${active.title}》", Theme.IconPaths.Close,
                { dismiss(active.id) }, jelly = false)
        }
    }
}

@Composable
internal fun CollectionCover(name: String, count: Int, movies: List<Movie>, active: Boolean, choose: () -> Unit) {
    val shape = RoundedCornerShape(Theme.Radius.Card.coerceAtMost(16.dp))
    val accent = Theme.Colors.Accent
    Row(Modifier.heightIn(min = 60.dp).widthIn(max = 184.dp).clip(shape)
        .background(if (active) accent.copy(alpha = .12f) else Theme.Glass.FieldFill)
        .border(1.dp, if (active) accent else Theme.Colors.Border, shape)
        .hapticClickable(onClick = choose)
        .semantics(mergeDescendants = true) { role = Role.Button; selected = active }
        .padding(horizontal = 10.dp, vertical = 6.dp),
        verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(8.dp)) {
        Box(Modifier.size(46.dp, 44.dp), contentAlignment = Alignment.CenterStart) {
            if (movies.isEmpty()) AppIcon(Theme.IconPaths.Library, Modifier.size(24.dp), tint = accent)
            movies.take(3).asReversed().forEachIndexed { i, movie ->
                val card = RoundedCornerShape(Theme.Radius.Poster.coerceAtMost(6.dp))
                AssetImage(movie.poster, "", Modifier.offset(x = ((movies.size.coerceAtMost(3) - i - 1) * 8).dp)
                    .size(28.dp, (38 + i * 3).dp).clip(card).border(1.dp, Theme.Colors.Surface, card))
            }
        }
        Column {
            AppText(name, style = Theme.Type.Label, maxLines = 1)
            AppText("$count 部", style = Theme.Type.Caption, color = Theme.Colors.Secondary)
        }
    }
}
