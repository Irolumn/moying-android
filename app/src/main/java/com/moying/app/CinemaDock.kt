package com.moying.app

import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.animation.core.tween
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.BasicText
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.CacheDrawScope
import androidx.compose.ui.draw.clip
import androidx.compose.ui.geometry.CornerRadius
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.*
import androidx.compose.ui.graphics.drawscope.DrawScope
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.graphics.drawscope.withTransform
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.semantics.*
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import androidx.core.graphics.PathParser
import kotlin.math.abs

internal data class CinemaDockMetrics(val margin: Float, val gap: Float, val action: Float)

internal enum class DockReading(val mode: Float) {
    NONE(0f), TABS(2f), ACTION(1f), MINI(-1f), MINI_RTL(-2f)
}

/** 以黑/白为基准限定文字正下方的亮度偏移，供玻璃采样和前景选色共用。 */
internal fun dockInkRange(dark: Boolean): Float = if (dark) .235f else .15f

internal fun dockInkLimit(dark: Boolean): Color {
    val level = if (dark) dockInkRange(true) else 1f - dockInkRange(false)
    return Color(level, level, level)
}

/** 低版本或暂时没有可采样背景时，缓存局部柔光，保留原玻璃明暗与边缘。 */
internal fun CacheDrawScope.dockFallback(reading: DockReading): DrawScope.() -> Unit {
    if (reading == DockReading.NONE || size.isEmpty()) return {}
    val color = if (Theme.isDark) Color.Black else Color.White
    val core = color.copy(alpha = if (Theme.isDark) .65f else .74f)
    val clear = color.copy(alpha = 0f)
    if (reading == DockReading.MINI || reading == DockReading.MINI_RTL) {
        val gradient = Brush.verticalGradient(0f to clear, .22f to core, .78f to core, 1f to clear)
        val inset = 43.dp.toPx().coerceAtMost(size.width)
        val bounds = Size(size.width - inset, size.height)
        val start = Offset(if (reading == DockReading.MINI) inset else 0f, 0f)
        return { drawRoundRect(gradient, start, bounds, CornerRadius(size.height * .5f)) }
    }
    val radius = minOf(31.dp.toPx(), size.height * .5f, size.width * .5f)
    val offset = if (reading == DockReading.TABS) (size.width - Theme.NavGlass.CapsuleInset.toPx() * 2f) * .25f else 0f
    val centers = if (offset > 0f) listOf(size.width * .5f - offset, size.width * .5f + offset) else listOf(size.width * .5f)
    val brushes = centers.map { x ->
        Brush.radialGradient(.65f to core, 1f to clear, center = Offset(x, size.height * .5f), radius = radius)
    }
    return { brushes.forEach { drawRect(it) } }
}

/** The two tabs share the sliding lens. Reserve both 48dp hit areas and both 4dp insets first. */
internal fun cinemaDockMetrics(widthDp: Float, actions: Int): CinemaDockMetrics {
    val count = actions.coerceIn(0, 2)
    val width = widthDp.coerceIn(0f, 400f)
    val spare = (width - 104f - count * 48f).coerceAtLeast(0f)
    val gap = if (count == 0) 0f else (spare / count).coerceAtMost(8f)
    val margin = minOf((spare - gap * count).coerceAtLeast(0f) / 4f, when {
        count == 0 -> 40f
        width < 320f -> 8f
        width < 360f -> 12f
        width < 392f -> 16f
        else -> 20f
    })
    val cell = (width - margin * 2f - count * gap - 8f) / (count + 2)
    return CinemaDockMetrics(margin, gap, (cell * .94f).coerceIn(48f, 80f))
}

internal fun dockProximity(position: Float, index: Int): Float =
    (1f - abs(position.coerceIn(0f, 1f) - index)).coerceIn(0f, 1f)

internal fun dockShowsReturn(index: Int, offsetPx: Int, viewportPx: Int): Boolean =
    index > 0 || (viewportPx > 0 && offsetPx >= viewportPx / 2)

@Composable
internal fun dockAssistantLabel(name: String, width: Dp): String {
    val em = with(LocalDensity.current) { minOf(Theme.BottomTabsGlass.LabelSize.toDp(), 16.dp) }
    return name.takeIf { it.length in 1..3 && em * it.length <= width - 8.dp } ?: "问 AI"
}

@Composable
internal fun dockLabelStyle(): TextStyle {
    val density = LocalDensity.current
    return Theme.Type.Caption.copy(
        fontSize = with(density) { minOf(Theme.BottomTabsGlass.LabelSize.toDp(), 16.dp).toSp() },
        lineHeight = with(density) { minOf(Theme.BottomTabsGlass.LabelLineHeight.toDp(), 21.dp).toSp() },
        fontWeight = FontWeight.SemiBold,
        shadow = Shadow(
            if (Theme.isDark) Color.Black.copy(alpha = .76f) else Color.White.copy(alpha = .94f),
            blurRadius = with(density) { 2.dp.toPx() },
        ),
    )
}

@Composable
internal fun dockInk(active: Boolean): Color {
    val base = Theme.NavGlass.Tint
    val accent = Theme.Colors.Accent
    val ink = if (active) accent else Theme.NavGlass.InactiveText
    val fill = dockInkBackground(active)
    return remember(ink, base, fill) { ThemeContrast.readable(ink, base, fill, fill) }
}

internal fun dockInkBackground(active: Boolean): Color {
    val fillAlpha = when {
        !active -> 0f
        Theme.stylePack.usesPrintNavigation -> if (Theme.isDark) .24f else .15f
        else -> Theme.NavGlass.CapsuleTintAlpha
    }
    val backdrop = Theme.NavGlass.ReadingVeil.compositeOver(dockInkLimit(Theme.isDark))
    return Theme.Colors.Accent.copy(alpha = fillAlpha).compositeOver(backdrop)
}

// Matching silhouettes at 24dp. The door and the play mark are transparent cut-outs over the glass.
private const val House = "M3 10.9 Q3 10 3.8 9.3 L10.6 3.5 Q12 2.3 13.4 3.5 L20.2 9.3 Q21 10 21 10.9 V18.3 Q21 21 18.3 21 H14.6 V15 Q14.6 14 13.6 14 H10.4 Q9.4 14 9.4 15 V21 H5.7 Q3 21 3 18.3 Z"
private const val Film = "M5.1 7.8 H18.9 Q21.5 7.8 21.5 10.4 V18 Q21.5 20.6 18.9 20.6 H5.1 Q2.5 20.6 2.5 18 V10.4 Q2.5 7.8 5.1 7.8 Z"
private const val Play = "M10.4 11.1 L15.5 14.2 L10.4 17.3 Z"

@Composable
private fun DockGlyph(index: Int, icon: String, pos: State<Float>, ink: Color, accent: Color, quiet: Boolean) {
    val custom = Theme.isAnimeIcons
    val pathData = if (custom) icon else if (index == 0) House else Film
    val film = !custom && index == 1
    val shape = remember(pathData) { PathParser.createPathFromPathData(pathData)!!.asComposePath() }
    val solid = remember(pathData, film) {
        PathParser.createPathFromPathData(pathData + if (film) " $Play" else "")!!.asComposePath().apply {
            fillType = PathFillType.EvenOdd
        }
    }
    val play = remember { PathParser.createPathFromPathData(Play)!!.asComposePath() }
    val outline = remember { Stroke(width = 1.85f, cap = StrokeCap.Round, join = StrokeJoin.Round) }
    Canvas(Modifier.size(Theme.BottomTabsGlass.IconSize)) {
        val proximity = dockProximity(pos.value, index)
        val color = lerp(ink, accent, proximity)
        val gridScale = size.minDimension / 24f
        withTransform({
            scale(gridScale, gridScale, Offset.Zero)
            if (!quiet) scale(1f + .075f * proximity, 1f + .075f * proximity, Offset(12f, 12f))
        }) {
            if (custom) {
                drawPath(shape, color, style = outline)
            } else {
                if (film) drawLine(color, Offset(6f, 4f), Offset(18f, 4f), 1.9f, StrokeCap.Round)
                if (proximity < 1f) {
                    drawPath(shape, color, alpha = 1f - proximity, style = outline)
                    if (film) drawPath(play, color, alpha = 1f - proximity)
                }
                if (proximity > 0f) drawPath(solid, color, alpha = proximity)
            }
        }
    }
}

@Composable
internal fun DockDestination(
    modifier: Modifier,
    label: String,
    icon: String,
    index: Int,
    selected: Boolean,
    position: State<Float>,
    showReturn: Boolean,
    rail: Boolean = false,
    onNavigate: () -> Unit,
) {
    val quiet = LocalReducedMotion.current
    val ink = dockInk(false)
    val accent = dockInk(true)
    val style = dockLabelStyle()
    val cue by animateFloatAsState(if (selected && showReturn) 1f else 0f,
        animationSpec = tween(if (quiet) 0 else 160), label = "导航回顶提示")
    val action = when {
        selected && showReturn -> "回到${label}顶部"
        !selected -> "切换到$label"
        else -> "再次点按$label"
    }
    Column(
        modifier.clip(RoundedCornerShape(if (rail) 20.dp else Theme.Radius.Dock))
            .hapticClickable(pressScale = false, onClick = onNavigate)
            .clearAndSetSemantics {
                contentDescription = label
                role = Role.Tab
                this.selected = selected
                onClick(label = action) { onNavigate(); true }
            },
        horizontalAlignment = Alignment.CenterHorizontally,
        verticalArrangement = Arrangement.spacedBy(Theme.BottomTabsGlass.ContentGap, Alignment.CenterVertically),
    ) {
        DockGlyph(index, icon, position, ink, accent, quiet)
        Box(contentAlignment = Alignment.Center) {
            // Read the pager only during drawing. Two crossfading text layers made the midpoint faint.
            BasicText(label, style = style.copy(fontWeight = if (selected) FontWeight.SemiBold else FontWeight.Medium),
                maxLines = 1, softWrap = false,
                color = ColorProducer { lerp(ink, accent, dockProximity(position.value, index)) })
            Canvas(Modifier.matchParentSize()) {
                if (cue <= 0f) return@Canvas
                val x = size.width + 5.dp.toPx()
                val y = center.y + if (quiet) 0f else (1f - cue) * 2.dp.toPx()
                val half = 2.3.dp.toPx()
                val peak = Offset(x, y - half * .55f)
                val color = accent.copy(alpha = cue)
                drawLine(color, Offset(x - half, y + half * .55f), peak, 1.5.dp.toPx(), StrokeCap.Round)
                drawLine(color, peak, Offset(x + half, y + half * .55f), 1.5.dp.toPx(), StrokeCap.Round)
            }
        }
    }
}
