package com.moying.app

import androidx.compose.foundation.Canvas
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.rotate
import androidx.compose.ui.geometry.*
import androidx.compose.ui.graphics.*
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.semantics.*
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.*

/** True cutouts keep the paper edge legible on custom wallpapers. */
internal class StubShape(private val radius: Dp, private val foot: Dp? = null) : Shape {
    override fun createOutline(size: Size, layoutDirection: LayoutDirection, density: Density): Outline {
        val notch = with(density) { 8.dp.toPx() }
        val y = foot?.let { size.height - with(density) { it.toPx() } } ?: size.height / 2
        val paper = Path().apply {
            addRoundRect(RoundRect(Rect(Offset.Zero, size), CornerRadius(with(density) { radius.toPx() })))
        }
        val cuts = Path().apply {
            for (x in listOf(0f, size.width)) addOval(Rect(Offset(x, y), notch))
        }
        return Outline.Generic(Path.combine(PathOperation.Difference, paper, cuts))
    }
}

@Composable
internal fun Perforation(color: Color, modifier: Modifier = Modifier) {
    Canvas(modifier.fillMaxWidth().height(1.dp)) {
        drawLine(color, Offset.Zero, Offset(size.width, 0f), 1.dp.toPx(),
            pathEffect = PathEffect.dashPathEffect(floatArrayOf(4.dp.toPx(), 3.dp.toPx())))
    }
}

@Composable
internal fun Barcode(ink: Color, modifier: Modifier) {
    Canvas(modifier) {
        val bars = intArrayOf(1, 2, 3, 1, 1, 2, 1, 1, 2, 3)
        val unit = size.width / (bars.sum() * 4)
        var x = 0f
        repeat(4) {
            bars.forEachIndexed { index, bar ->
                if (index % 2 == 0) drawRect(ink, Offset(x, 0f), Size(bar * unit, size.height))
                x += bar * unit
            }
        }
    }
}

internal val AppStylePack.spotlightRadius: Dp get() = when (this) {
    AppStylePack.JOURNAL, AppStylePack.CONTACT -> 2.dp
    AppStylePack.RADIO -> 24.dp
    AppStylePack.THEATRE -> 14.dp
    AppStylePack.ADMISSION -> 12.dp
    AppStylePack.DARKROOM -> 10.dp
    else -> 28.dp
}

/** The carousel, swipe tracking, accessibility and hero transition stay shared with classic themes. */
@Composable
internal fun BoxScope.SignatureSpotlight(
    film: Movie, shade: Color, position: Int, favorite: Boolean, toggle: (() -> Unit)?,
    compact: Boolean, offset: () -> Float, history: WatchHistory?, count: Int,
    onOpenIssue: (() -> Unit)?, play: () -> Unit,
) {
    val pack = Theme.stylePack
    if (pack.isEditionCover) {
        EditionCover(pack, film, position, count, history, compact, offset, toggle, favorite, play, onOpenIssue)
        return
    }
    val stub = pack == AppStylePack.ADMISSION
    val darkroom = pack == AppStylePack.DARKROOM
    val ink = when {
        darkroom -> Color.White
        stub -> Color(0xFF123334)
        else -> Theme.Colors.Text
    }
    val accent = when {
        darkroom -> lerp(shade, Color.White, .68f)
        stub -> Color(0xFF175842)
        else -> Theme.Colors.Accent
    }
    val full = film.backdrop.isNotBlank() && film.backdrop != film.poster
    val hasPoster = film.poster.isNotBlank()
    val meta = listOf(film.year, film.region, film.genres, homePosterStatus(film.status))
        .filter(String::isNotBlank).distinct().joinToString(" · ")
    if (darkroom) {
        if (full || hasPoster) {
            CinemaCardArtwork(film, shade, pageOffsetProvider = offset, floatingPosterHeightFraction = .72f,
                floatingPosterEndPadding = 14.dp, floatingPosterTiltDeg = 0f)
        } else {
            AppText("映", Modifier.align(Alignment.CenterEnd).padding(end = 14.dp),
                Theme.Type.Hero.copy(fontSize = 128.sp, fontFamily = FontFamily.Serif), accent.copy(alpha = .15f))
        }
        Box(Modifier.fillMaxSize().background(Brush.verticalGradient(listOf(Color.Black.copy(alpha = .15f),
            Color.Transparent, Color(0xE6090B0D)))))
    }
    Column(Modifier.fillMaxSize().padding(horizontal = 16.dp).padding(top = 12.dp, bottom = if (stub) 51.dp else 43.dp)) {
        Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
            AppText(when {
                stub -> "今日放映   ·   NO. " + position.toString().padStart(2, '0')
                else -> "推荐放映"
            }, Modifier.weight(1f), Theme.Type.NumericLabel, accent, maxLines = 1)
            if (stub) Barcode(ink, Modifier.size(68.dp, 13.dp))
        }
        if (!darkroom && !compact) {
            Box(Modifier.weight(1f).fillMaxWidth().padding(vertical = 10.dp)
                .clip(RoundedCornerShape(if (stub) 4.dp else 0.dp))
                .background(Brush.horizontalGradient(listOf(shade, lerp(shade, ink, .26f)))),
                contentAlignment = Alignment.Center) {
                val image = if (full) film.backdrop else film.poster
                AssetImage(image, "", Modifier.fillMaxSize(), contentScale = if (full) ContentScale.Crop else ContentScale.Fit,
                    placeholder = {
                        AppText(film.year.ifBlank { "墨映" }, style = Theme.Type.Hero.copy(fontFamily = FontFamily.Serif),
                            color = Color.White, maxLines = 1)
                    })
                if (!full && hasPoster) {
                    listOf(Alignment.CenterStart, Alignment.CenterEnd).forEach { edge ->
                        AppText(if (edge == Alignment.CenterStart) "墨" else "映",
                            Modifier.align(edge).padding(horizontal = 16.dp), Theme.Type.Title.copy(fontFamily = FontFamily.Serif),
                            Color.White.copy(alpha = .72f))
                    }
                }
            }
        } else Spacer(Modifier.weight(1f))
        val portrait = darkroom && !full && hasPoster
        Row(Modifier.fillMaxWidth(if (portrait) .64f else 1f), verticalAlignment = Alignment.CenterVertically) {
            if (!darkroom && compact && hasPoster) {
                AssetImage(film.poster, "", Modifier.width(56.dp).height(82.dp))
                Spacer(Modifier.width(12.dp))
            }
            Column(Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(5.dp)) {
                AppText(film.title, style = when {
                    compact || film.title.length > 9 -> Theme.Type.Title
                    darkroom -> Theme.Type.PageTitle
                    else -> Theme.Type.Section
                }, color = ink, maxLines = if (darkroom && !compact) 2 else 1)
                if (meta.isNotBlank()) AppText(meta, style = Theme.Type.Caption, color = ink, maxLines = 1)
            }
        }
        if (darkroom || stub) {
            Row(Modifier.padding(top = 7.dp), verticalAlignment = Alignment.CenterVertically) {
                Row(Modifier.heightIn(min = 44.dp).petObstacle().clip(RoundedCornerShape(24.dp)).background(accent)
                    .hapticClickable { play() }.padding(horizontal = 14.dp, vertical = 5.dp),
                    verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(5.dp)) {
                    AppIcon(Theme.IconPaths.Play, Modifier.size(17.dp), tint = ThemeContrast.foreground(accent), filled = true)
                    AppText(if (history != null) "继续观看" else "播放", style = Theme.Type.Label, color = ThemeContrast.foreground(accent), maxLines = 1)
                }
                if (toggle != null) {
                    Spacer(Modifier.width(6.dp))
                    SpotlightSave(film, favorite, ink, accent, toggle)
                }
            }
        }
    }
    if (stub) Perforation(ink.copy(alpha = .42f), Modifier.align(Alignment.BottomCenter).padding(bottom = 40.dp))
}

@Composable
internal fun SpotlightSave(film: Movie, favorite: Boolean, ink: Color, accent: Color, toggle: () -> Unit) {
    val darkroom = Theme.stylePack == AppStylePack.DARKROOM
    val surface = if (darkroom) Modifier.size(44.dp).clip(RoundedCornerShape(22.dp))
        .background(Color.Black.copy(alpha = .56f)) else Modifier.size(54.dp, 48.dp)
    Box(surface.petObstacle().hapticClickable { toggle() }.semantics {
        contentDescription = (if (favorite) "取消收藏" else "收藏") + film.title
        selected = favorite
        role = Role.Button
    }, contentAlignment = Alignment.Center) {
        if (Theme.stylePack == AppStylePack.JOURNAL) {
            val seal = RoundedCornerShape(1.dp)
            AppText(if (favorite) "已藏" else "收藏", Modifier.rotate(-6f).border(1.dp, accent, seal)
                .background(if (favorite) accent else Color.Transparent).padding(horizontal = 6.dp, vertical = 3.dp),
                Theme.Type.Label.copy(fontFamily = FontFamily.Serif, fontWeight = FontWeight.Bold),
                if (favorite) Theme.Colors.OnAccent else accent, maxLines = 1)
        } else {
            AppIcon(Theme.IconPaths.Bookmark, Modifier.size(21.dp), tint = if (favorite) accent else ink, filled = favorite)
        }
    }
}
