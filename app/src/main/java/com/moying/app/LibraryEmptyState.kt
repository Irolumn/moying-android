package com.moying.app

import androidx.compose.foundation.Canvas
import androidx.compose.foundation.layout.*
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.CornerRadius
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.graphics.drawscope.rotate
import androidx.compose.ui.graphics.drawscope.withTransform
import androidx.compose.ui.graphics.lerp
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.dp

/** 入口、筛选无匹配、索引不可用是三种不同情形，索引异常时不引导发起下载。 */
@Composable
internal fun LibraryEmptyState(
    section: LibrarySection,
    motion: ScrollGlassMotion?,
    onBrowse: (() -> Unit)? = null,
    indexUnavailable: Boolean = false,
) {
    val (title, hint) = when {
        indexUnavailable -> "暂时读不到离线记录" to "本地文件已保留，下载已暂停。请重启墨映后再试。"
        section == LibrarySection.HISTORY -> "从第一部影片开始" to "播放过的影片会留在这里，下次可以接着看。"
        section == LibrarySection.FAVORITES -> "把想看的片留在这里" to "长按首页海报，选择收藏。之后就能分组和追更。"
        else -> "留几集，路上看" to "在详情页或播放页点「缓存」，选好剧集后就能下载。"
    }
    val compact = LocalWindowLayout.current.hasCompactHeight
    ScrollGlassContainer(Modifier.fillMaxWidth(), motion = motion) {
        Column(
            Modifier.fillMaxWidth().padding(horizontal = Theme.Space.Page, vertical = if (compact) 16.dp else 28.dp),
            horizontalAlignment = Alignment.CenterHorizontally,
        ) {
            if (!compact) {
                LibraryFilmFrame(section)
                Spacer(Modifier.height(Theme.Space.Large))
            }
            WallpaperText(title, style = Theme.Type.Section.copy(textAlign = TextAlign.Center))
            Spacer(Modifier.height(Theme.Space.Small))
            WallpaperText(
                hint, color = Theme.Colors.Secondary, modifier = Modifier.widthIn(max = 276.dp),
                style = Theme.Type.Label.copy(textAlign = TextAlign.Center, lineHeight = Theme.Type.Body.lineHeight),
            )
            if (!indexUnavailable && onBrowse != null) {
                Spacer(Modifier.height(Theme.Space.Page))
                ActionButton("去首页找片", onBrowse, Modifier.widthIn(max = if (LocalDensity.current.fontScale > 1.4f) 200.dp else 152.dp))
            }
        }
    }
}

@Composable
internal fun LibraryNoMatches(
    motion: ScrollGlassMotion?,
    filteredGroup: Boolean = false,
    onReset: () -> Unit,
) {
    ScrollGlassContainer(Modifier.fillMaxWidth(), motion = motion) {
        Column(
            Modifier.fillMaxWidth().padding(Theme.Space.Page),
            horizontalAlignment = Alignment.CenterHorizontally,
            verticalArrangement = Arrangement.spacedBy(Theme.Space.Medium),
        ) {
            WallpaperText(if (filteredGroup) "这个分组暂时没有影片" else "没有匹配的影片", style = Theme.Type.Section)
            ActionButton(
                if (filteredGroup) "查看全部收藏" else "清空搜索词", onReset,
                Modifier.widthIn(max = if (LocalDensity.current.fontScale > 1.4f) 220.dp else 160.dp),
                primary = false,
            )
        }
    }
}

/** 一叠带齿孔的胶片。光晕、反射和印记都取自当前主题，静态绘制，不在空页持续请求帧。 */
@Composable
private fun LibraryFilmFrame(section: LibrarySection) {
    val accent = Theme.Colors.Accent
    val surface = Theme.Colors.Surface
    val dark = Theme.isDark
    val mark = if (dark) Color.White else lerp(accent, Color.Black, .36f)
    val path = when (section) {
        LibrarySection.HISTORY -> Theme.IconPaths.History
        LibrarySection.FAVORITES -> Theme.IconPaths.Bookmark
        LibrarySection.OFFLINE -> Theme.IconPaths.Download
    }
    Box(Modifier.width(176.dp).aspectRatio(176f / 112f), contentAlignment = Alignment.Center) {
        Canvas(Modifier.fillMaxSize()) {
            withTransform({ scale(size.width / 176f, size.height / 112f, Offset.Zero) }) {
                val origin = Offset(88f, 56f)
                drawCircle(
                    Brush.radialGradient(listOf(accent.copy(alpha = .32f), Color.Transparent), origin, 78f),
                    radius = 78f, center = origin,
                )
                drawOval(accent.copy(alpha = .10f), Offset(43f, 98f), Size(90f, 5f))
                rotate(-14f, origin) {
                    drawRoundRect(accent.copy(alpha = .23f), Offset(40f, 19f), Size(86f, 62f), CornerRadius(13f))
                    drawRoundRect(accent.copy(alpha = .6f), Offset(40f, 19f), Size(86f, 62f), CornerRadius(13f), style = Stroke(1f))
                }
                rotate(8f, origin) {
                    drawRoundRect(accent.copy(alpha = .3f), Offset(54f, 20f), Size(85f, 64f), CornerRadius(13f))
                }
                val face = Brush.linearGradient(
                    listOf(lerp(surface, accent, .86f), lerp(surface, accent, .32f), lerp(surface, accent, .55f)),
                    start = Offset(43f, 24f), end = Offset(133f, 88f),
                )
                drawRoundRect(face, Offset(43f, 24f), Size(90f, 64f), CornerRadius(12f))
                drawRoundRect(Color.White.copy(alpha = .65f), Offset(43f, 24f), Size(90f, 64f), CornerRadius(12f), style = Stroke(1.2f))
                for (x in listOf(49f, 122f)) {
                    repeat(5) { i ->
                        drawRoundRect(surface.copy(alpha = .9f), Offset(x, 33f + i * 10f), Size(5f, 6f), CornerRadius(1.5f))
                    }
                }
                fun glint(x: Float, y: Float, radius: Float) {
                    drawLine(accent, Offset(x - radius, y), Offset(x + radius, y), 1.8f, StrokeCap.Round)
                    drawLine(accent, Offset(x, y - radius), Offset(x, y + radius), 1.8f, StrokeCap.Round)
                }
                glint(146f, 17f, 5f)
                glint(22f, 75f, 3.5f)
                drawCircle(accent.copy(alpha = .58f), 2f, Offset(159f, 64f))
                drawCircle(accent.copy(alpha = .5f), 2.5f, Offset(26f, 32f))
            }
        }
        AppIcon(path, Modifier.size(32.dp), tint = mark)
    }
}
