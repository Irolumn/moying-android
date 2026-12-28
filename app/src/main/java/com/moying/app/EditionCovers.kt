package com.moying.app

import androidx.compose.foundation.Canvas
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.geometry.*
import androidx.compose.ui.graphics.*
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp

internal val AppStylePack.usesPrintNavigation: Boolean
    get() = this == AppStylePack.JOURNAL || this == AppStylePack.CONTACT || this == AppStylePack.ADMISSION

internal val AppStylePack.isEditionCover: Boolean
    get() = this == AppStylePack.JOURNAL || this == AppStylePack.RADIO ||
        this == AppStylePack.CONTACT || this == AppStylePack.THEATRE

/** The same artwork, type and title layout are used on the home page and in the theme picker. */
@Composable
internal fun EditionCover(
    pack: AppStylePack, film: Movie, position: Int, count: Int, history: WatchHistory?,
    compact: Boolean, offset: () -> Float, toggle: (() -> Unit)?, favorite: Boolean, play: () -> Unit,
    onOpenIssue: (() -> Unit)?,
) {
    val ink = Theme.Colors.Text
    val accent = Theme.Colors.Accent
    val surface = Theme.Colors.Surface
    Column(Modifier.fillMaxSize().background(surface).padding(bottom = 44.dp)) {
        Box(Modifier.weight(1f).fillMaxWidth()) {
            EditionArtwork(pack, film, position, count, compact, ink, accent, surface, offset, onOpenIssue)
        }
        Row(Modifier.fillMaxWidth().padding(horizontal = 14.dp),
            verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            val face = ThemeContrast.foreground(accent)
            val corners = when (pack) {
                AppStylePack.RADIO -> 24.dp
                AppStylePack.THEATRE -> 9.dp
                else -> 3.dp
            }
            Row(Modifier.heightIn(min = 44.dp).clip(RoundedCornerShape(corners)).background(accent)
                .hapticClickable(onClick = play).padding(horizontal = 14.dp, vertical = 6.dp),
                verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                AppIcon(Theme.IconPaths.Play, Modifier.size(16.dp), tint = face, filled = true)
                AppText(if (history != null) "继续观看" else "播放", style = Theme.Type.Label, color = face, maxLines = 1)
            }
            val detail = when {
                history != null -> (if (film.episodeCount > 1) "第" + history.displayEpisode + "集  " else "") +
                    formatTime(history.positionMillis)
                pack == AppStylePack.JOURNAL -> film.director.takeIf { it.isNotBlank() }?.let { "导演  $it" }.orEmpty()
                else -> homePosterStatus(film.status)
            }
            AppText(detail, Modifier.weight(1f), style = Theme.Type.NumericCaption, color = Theme.Colors.Secondary, maxLines = 1)
            if (toggle != null) SpotlightSave(film, favorite, ink, accent, toggle)
        }
    }
}

@Composable
internal fun EditionArtwork(
    pack: AppStylePack, film: Movie, position: Int, count: Int, compact: Boolean,
    ink: Color, accent: Color, surface: Color, offset: () -> Float = { 0f },
    onOpenIssue: (() -> Unit)? = null,
) {
    val week = if (pack == AppStylePack.JOURNAL) rememberIssueMonday() else null
    val index = position.toString().padStart(2, '0')
    val radio = pack == AppStylePack.RADIO
    val theatre = pack == AppStylePack.THEATRE
    val contact = pack == AppStylePack.CONTACT
    val metadata = listOf(film.year, film.region, film.genres.ifBlank { film.category })
        .filter { it.isNotBlank() }.distinct().joinToString("  ·  ")
    val image = film.poster.ifBlank { film.backdrop }
    val heading = Theme.Type.Title.copy(
        fontFamily = if (theatre || week != null) FontFamily.Serif else FontFamily.SansSerif,
        fontSize = if (compact || film.title.length > 9) 19.sp else 25.sp,
        fontWeight = FontWeight.Bold,
    )
    val numeric = Theme.Type.NumericCaption.copy(
        fontFamily = if (contact || radio) FontFamily.Monospace else FontFamily.SansSerif,
    )
    Box(Modifier.fillMaxSize().background(surface)) {
        if (theatre) TheatreBackdrop(accent)
        Column(Modifier.fillMaxSize().padding(horizontal = if (theatre) 24.dp else 15.dp, vertical = 12.dp),
            verticalArrangement = Arrangement.spacedBy(if (compact) 6.dp else 10.dp)) {
            val issueLink = if (week != null && onOpenIssue != null)
                Modifier.hapticClickable(onClick = onOpenIssue) else Modifier
            Row(Modifier.fillMaxWidth().then(issueLink), verticalAlignment = Alignment.CenterVertically) {
                val title = when {
                    week != null -> issueNumber(week) + if (onOpenIssue != null) "  ›" else ""
                    contact -> "FRAME  $index"
                    radio -> "第 $index 频道"
                    else -> "第 $index 幕"
                }
                AppText(title, Modifier.weight(1f), numeric.copy(fontWeight = FontWeight.Bold), accent, maxLines = 1)
                AppText(when {
                    week != null -> issueDates(week)
                    radio -> "MOYING  FM"
                    contact -> "胶片档案"
                    else -> "首映剧场"
                }, style = numeric, color = ink, maxLines = 1)
            }
            if (week != null) {
                Column(verticalArrangement = Arrangement.spacedBy(2.dp)) {
                    Spacer(Modifier.fillMaxWidth().height(2.dp).background(ink))
                    Spacer(Modifier.fillMaxWidth().height(Theme.Space.Hairline).background(ink))
                }
            }
            Row(Modifier.weight(1f).fillMaxWidth(), verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(if (compact) 12.dp else 16.dp)) {
                val art: @Composable RowScope.() -> Unit = {
                    val artShape = when {
                        radio -> CircleShape
                        theatre -> RoundedCornerShape(topStartPercent = 50, topEndPercent = 50,
                            bottomStartPercent = 3, bottomEndPercent = 3)
                        else -> RoundedCornerShape(1.dp)
                    }
                    Box(Modifier.fillMaxHeight().weight(if (radio) .42f else .36f),
                        contentAlignment = Alignment.Center) {
                        Box(Modifier.aspectRatio(if (radio) 1f else if (contact) .84f else .69f)
                            .clip(artShape).background(lerp(surface, ink, .09f))
                            .border(if (theatre) 1.dp else Theme.Space.Hairline, accent.copy(alpha = .58f), artShape),
                            contentAlignment = Alignment.Center) {
                            val artModifier = when {
                                contact -> Modifier.background(Color(0xFF191917)).padding(vertical = 11.dp, horizontal = 4.dp)
                                radio -> Modifier.padding(6.dp).clip(CircleShape)
                                else -> Modifier
                            }
                            AssetImage(image, "", artModifier.fillMaxSize(), contentScale = ContentScale.Crop,
                                placeholder = {
                                    AppText(film.title.take(1).ifBlank { "映" }, style = heading, color = if (contact) Color.White else ink)
                                })
                            if (contact) FilmEdges()
                            if (radio) {
                                Box(Modifier.size(17.dp).background(surface, CircleShape)
                                    .border(2.dp, accent, CircleShape))
                            }
                        }
                    }
                }
                if (week == null) art()
                Column(Modifier.weight(if (radio) .58f else .64f),
                    verticalArrangement = Arrangement.spacedBy(if (compact) 4.dp else 8.dp, Alignment.CenterVertically)) {
                    AppText(film.title, style = heading, color = ink, maxLines = if (compact) 1 else 2)
                    if (metadata.isNotBlank()) AppText(metadata, style = Theme.Type.Caption, color = ink.copy(alpha = .84f), maxLines = 1)
                    if (radio) Tuner(ink, accent, position, count, offset)
                    else if (!compact) {
                        val line = when {
                            contact && film.director.isNotBlank() -> "导演  " + film.director
                            theatre && film.cast.isNotBlank() -> "主演  " + film.cast
                            else -> film.synopsis
                        }
                        if (line.isNotBlank()) AppText(line, style = Theme.Type.Caption.copy(
                            fontFamily = if (week != null) FontFamily.Serif else FontFamily.SansSerif),
                            color = ink.copy(alpha = .78f), maxLines = 2)
                    }
                }
                if (week != null) art()
            }
        }
    }
}

// The pointer follows horizontal paging. There is no background animation or audio analysis.
@Composable
private fun Tuner(ink: Color, accent: Color, position: Int, count: Int, offset: () -> Float) {
    val reduced = LocalReducedMotion.current
    Canvas(Modifier.fillMaxWidth().height(22.dp)) {
        val y = size.height * .5f
        for (i in 0..36) {
            val x = size.width * i / 36f
            val length = size.height * (if (i % 6 == 0) .32f else if (i % 3 == 0) .21f else .12f)
            drawLine(ink.copy(alpha = .48f), Offset(x, y - length), Offset(x, y + length), 1.dp.toPx())
        }
        val slide = if (reduced) 0f else offset().coerceIn(-1f, 1f)
        val mark = size.width * ((position - .5f + slide) / count.coerceAtLeast(1)).coerceIn(.01f, .99f)
        drawLine(accent, Offset(mark, 0f), Offset(mark, size.height), 2.dp.toPx())
        drawCircle(accent, 3.dp.toPx(), Offset(mark, y))
    }
}

@Composable
private fun FilmEdges() {
    Canvas(Modifier.fillMaxSize()) {
        val gap = size.width / 10
        for (i in 0..9) {
            val left = (i + .21f) * gap
            for (y in listOf(3.dp.toPx(), size.height - 7.dp.toPx())) {
                drawRoundRect(Color(0xFFEAE8E1), Offset(left, y), Size(.58f * gap, 4.dp.toPx()), CornerRadius(1.dp.toPx()))
            }
        }
    }
}

@Composable
private fun TheatreBackdrop(gold: Color) {
    Canvas(Modifier.fillMaxSize()) {
        val w = size.width
        val h = size.height
        drawRect(Brush.radialGradient(listOf(gold.copy(alpha = .14f), Color.Transparent),
            center = Offset(.42f * w, 0f), radius = .84f * h))
        for (edge in listOf(0f, w)) {
            val inset = if (edge == 0f) 1f else -1f
            repeat(4) { i ->
                val span = inset * (42 - i * 9).dp.toPx()
                val fold = Path().apply {
                    moveTo(edge + span, 0f)
                    quadraticTo(edge + span * .72f, .32f * h, edge + .24f * span, .68f * h)
                    lineTo(edge + .41f * span, h)
                    lineTo(edge, h)
                    lineTo(edge, 0f)
                    close()
                }
                drawPath(fold, Color(0xFF9A1E3D).copy(alpha = .08f + .09f * i))
                if (i == 0) drawPath(fold, gold.copy(alpha = .32f), style = Stroke(1.dp.toPx()))
            }
        }
    }
}
