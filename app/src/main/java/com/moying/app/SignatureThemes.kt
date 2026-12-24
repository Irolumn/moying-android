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
import java.time.LocalDate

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
    AppStylePack.JOURNAL -> 2.dp
    AppStylePack.ADMISSION -> 12.dp
    AppStylePack.DARKROOM -> 10.dp
    else -> 28.dp
}

@Composable
internal fun SignaturePreview(appearance: AppAppearanceState, movie: Movie?) {
    Column(verticalArrangement = Arrangement.spacedBy(12.dp)) {
        listOf(AppStylePack.DARKROOM, AppStylePack.JOURNAL, AppStylePack.ADMISSION).forEach { pack ->
            val active = appearance.stylePack == pack
            val swatch = checkNotNull(Theme.previewSwatchFor(pack))
            val dark = if (active) Theme.isDark else pack.preferredMode == AppThemeMode.DARK
            val bg = if (dark) swatch.darkBg else swatch.lightBg
            val color = if (dark) swatch.darkAccent else swatch.lightAccent
            val paper = pack == AppStylePack.JOURNAL
            val stub = pack == AppStylePack.ADMISSION
            val ink = if (stub) Color(0xFF123334) else ThemeContrast.foreground(bg)
            val shape = if (stub) StubShape(10.dp) else RoundedCornerShape(pack.spotlightRadius)
            Column(Modifier.fillMaxWidth().clip(RoundedCornerShape(12.dp))
                .background(bg).border(if (active) 2.dp else 1.dp, if (active) Theme.Colors.Accent else Theme.Colors.Border, RoundedCornerShape(12.dp))
                .hapticClickable { appearance.setStylePack(pack) }
                .semantics(mergeDescendants = true) { selected = active; role = Role.RadioButton }.padding(13.dp),
                verticalArrangement = Arrangement.spacedBy(8.dp)) {
                Row(verticalAlignment = Alignment.CenterVertically) {
                    AppText(pack.label, Modifier.weight(1f), Theme.Type.Title.copy(
                        fontFamily = if (paper) FontFamily.Serif else FontFamily.SansSerif), color)
                    AppText(if (active) "使用中" else "使用", style = Theme.Type.Label, color = color)
                }
                Row(Modifier.fillMaxWidth().clip(shape).background(if (stub) Color(0xFFDBEBDF) else bg)
                    .padding(if (stub) 12.dp else 0.dp), verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(13.dp)) {
                    val artwork = movie?.poster.orEmpty().ifBlank { movie?.backdrop.orEmpty() }
                    AssetImage(artwork, "", Modifier.width(52.dp).height(76.dp).clip(RoundedCornerShape(3.dp)),
                        placeholder = { Box(Modifier.fillMaxSize().background(ink.copy(alpha = .1f)), contentAlignment = Alignment.Center) {
                            AppText("映", style = Theme.Type.Title.copy(fontFamily = FontFamily.Serif), color = ink)
                        } })
                    Column(Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(6.dp)) {
                        if (paper) Box(Modifier.fillMaxWidth().height(1.dp).background(ink))
                        if (stub) Barcode(ink, Modifier.size(70.dp, 10.dp))
                        AppText(movie?.title ?: "墨映", style = Theme.Type.Section.copy(
                            fontFamily = if (paper) FontFamily.Serif else FontFamily.SansSerif), color = ink, maxLines = 1)
                        AppText(when {
                            stub -> "电影票面 · 薄荷绿与存根"
                            paper -> "宋体标题 · 朱印与留白"
                            else -> "海报取色 · 沉浸光影"
                        }, style = Theme.Type.Caption, color = ink)
                    }
                }
            }
        }
    }
}

/** The carousel, swipe tracking, accessibility and hero transition stay shared with classic themes. */
@Composable
internal fun BoxScope.SignatureSpotlight(
    film: Movie, shade: Color, position: Int, favorite: Boolean, toggle: (() -> Unit)?,
    compact: Boolean, offset: () -> Float, resume: Boolean, play: () -> Unit,
) {
    val pack = Theme.stylePack
    val journal = pack == AppStylePack.JOURNAL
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
    val issue = if (journal) remember { LocalDate.now().monthValue.toString().padStart(2, '0') } else ""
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
                journal -> "墨映场刊   /   ${issue} 月"
                stub -> "今日放映   ·   NO. " + position.toString().padStart(2, '0')
                else -> "推荐放映"
            }, Modifier.weight(1f), Theme.Type.NumericLabel, accent, maxLines = 1)
            if (stub) Barcode(ink, Modifier.size(68.dp, 13.dp))
            else if (journal) AppText("MOYING", style = Theme.Type.NumericMicro, color = ink)
        }
        if (journal) Box(Modifier.fillMaxWidth().padding(top = 6.dp).height(1.dp).background(ink))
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
                    journal || darkroom -> Theme.Type.PageTitle
                    else -> Theme.Type.Section
                }, color = ink, maxLines = if (darkroom && !compact) 2 else 1)
                if (meta.isNotBlank()) AppText(meta, style = Theme.Type.Caption, color = ink, maxLines = 1)
            }
            if (toggle != null && !darkroom) SpotlightSave(film, favorite, ink, accent, toggle)
        }
        if (darkroom) {
            Row(Modifier.padding(top = 7.dp), verticalAlignment = Alignment.CenterVertically) {
                Row(Modifier.heightIn(min = 42.dp).clip(RoundedCornerShape(24.dp)).background(accent)
                    .hapticClickable { play() }.padding(horizontal = 14.dp, vertical = 5.dp),
                    verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(5.dp)) {
                    AppIcon(Theme.IconPaths.Play, Modifier.size(17.dp), tint = Color.Black, filled = true)
                    AppText(if (resume) "继续观看" else "播放", style = Theme.Type.Label, color = Color.Black, maxLines = 1)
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
private fun SpotlightSave(film: Movie, favorite: Boolean, ink: Color, accent: Color, toggle: () -> Unit) {
    val darkroom = Theme.stylePack == AppStylePack.DARKROOM
    val surface = if (darkroom) Modifier.size(42.dp).clip(RoundedCornerShape(22.dp))
        .background(Color.Black.copy(alpha = .56f)) else Modifier.size(54.dp, 48.dp)
    Box(surface.hapticClickable { toggle() }.semantics {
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
