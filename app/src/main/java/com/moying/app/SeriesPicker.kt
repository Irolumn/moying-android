package com.moying.app

import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.isSystemInDarkTheme
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.selection.selectableGroup
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.runtime.*
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.semantics.*
import androidx.compose.ui.unit.dp

private val series = listOf(AppStylePack.JOURNAL, AppStylePack.RADIO, AppStylePack.CONTACT,
    AppStylePack.THEATRE, AppStylePack.DARKROOM, AppStylePack.ADMISSION)

private val previewExample = Movie(
    id = "series-preview", title = "辛特尔", category = "电影", year = "2010", region = "荷兰",
    genres = "奇幻 / 冒险", score = "", status = "", poster = "open-sintel.jpg", backdrop = "",
    synopsis = "少女踏上旅途，寻找曾与她一起生活的小龙。", episodeCount = 1, durationMillis = 0,
)

@Composable
internal fun SignaturePreview(appearance: AppAppearanceState, movie: Movie?) {
    val active = appearance.stylePack
    var pack by rememberSaveable(active) { mutableStateOf(active.takeIf { it.isSignature } ?: AppStylePack.JOURNAL) }
    var mode by rememberSaveable(pack, active, appearance.themeMode) { mutableStateOf(appearance.modeFor(pack)) }
    val dark = when (mode) {
        AppThemeMode.DARK -> true
        AppThemeMode.LIGHT -> false
        AppThemeMode.SYSTEM -> isSystemInDarkTheme()
    }
    val applied = pack == active && appearance.themeMode == mode
    Column(Modifier.fillMaxWidth(), verticalArrangement = Arrangement.spacedBy(10.dp)) {
        BoxWithConstraints(Modifier.fillMaxWidth().selectableGroup()) {
            val columns = if (maxWidth.value / LocalDensity.current.fontScale < 290) 2 else 3
            Column(verticalArrangement = Arrangement.spacedBy(7.dp)) {
                for (line in series.chunked(columns)) {
                    Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                        for (item in line) {
                            val selected = pack == item
                            val swatch = checkNotNull(Theme.previewSwatchFor(item))
                            val shape = RoundedCornerShape(12.dp)
                            val fill = if (selected) Theme.Colors.AccentSurface else Theme.Colors.Surface
                            Row(
                                Modifier.weight(1f).heightIn(min = 46.dp).clip(shape).background(fill)
                                    .border(if (selected) 1.5.dp else Theme.Space.Hairline,
                                        if (selected) Theme.Colors.Accent else Theme.Colors.Border, shape)
                                    .hapticClickable { pack = item }
                                    .semantics(mergeDescendants = true) {
                                        this.selected = selected
                                        role = Role.RadioButton
                                        if (item == active) stateDescription = "当前主题"
                                    }.padding(horizontal = 4.dp, vertical = 6.dp),
                                verticalAlignment = Alignment.CenterVertically,
                                horizontalArrangement = Arrangement.spacedBy(5.dp, Alignment.CenterHorizontally),
                            ) {
                                val dot = if (item.preferredMode == AppThemeMode.LIGHT) swatch.lightAccent else swatch.darkAccent
                                Box(Modifier.size(10.dp).background(dot, CircleShape)
                                    .border(Theme.Space.Hairline, Theme.Colors.Text.copy(alpha = .25f), CircleShape))
                                AppText(item.label, style = Theme.Type.Label, color = Theme.Colors.Text, maxLines = 2)
                            }
                        }
                    }
                }
            }
        }
        SeriesSample(pack, movie ?: previewExample, dark)
        AppText(when (pack) {
            AppStylePack.JOURNAL -> "点期号看追更、按时长挑片，收下本周票根。"
            AppStylePack.RADIO -> "左右滑动切换频道，刻度标记观看进度。"
            AppStylePack.CONTACT -> "底片齿孔、档案编号和等宽时间码。"
            AppStylePack.THEATRE -> "帷幕与拱形海报，金线勾勒片库海报。"
            AppStylePack.DARKROOM -> "从海报取色，让画面延伸到界面。"
            else -> "薄荷绿票面、裁口和散场存根。"
        }, style = Theme.Type.Caption, color = Theme.Colors.Secondary)
        ThemeSelector(mode) { mode = it }
        ActionButton(if (applied) "使用中 · " + pack.label else "应用「" + pack.label + "」", {
            appearance.setStylePack(pack)
            if (appearance.themeMode != mode) appearance.setThemeMode(mode)
        }, Modifier.fillMaxWidth(), enabled = !applied)
        if (!appearance.cinemaHome) {
            ActionButton("开启影院首页以显示封面", { appearance.chooseCinemaHome(true) },
                Modifier.fillMaxWidth(), primary = false)
        }
    }
}

@Composable
private fun SeriesSample(pack: AppStylePack, film: Movie, dark: Boolean) {
    val swatch = checkNotNull(Theme.previewSwatchFor(pack))
    val bg = if (dark) swatch.darkCard else swatch.lightCard
    val ink = ThemeContrast.foreground(bg)
    val accent = if (dark) swatch.darkAccent else swatch.lightAccent
    val large = LocalDensity.current.fontScale > 1.25f
    val shape = RoundedCornerShape(pack.spotlightRadius)
    Box(Modifier.fillMaxWidth().height(if (large) 184.dp else 162.dp)
        .clip(shape).background(bg).border(Theme.Space.Hairline, ink.copy(alpha = .18f), shape)
        .semantics { contentDescription = pack.label + "封面预览" }) {
        if (pack.isEditionCover) {
            EditionArtwork(pack, film, 1, 4, true, ink, accent, bg)
        } else {
            val stub = pack == AppStylePack.ADMISSION
            val text = if (stub) Color(0xFF123334) else ink
            Row(Modifier.fillMaxSize().padding(10.dp).clip(if (stub) StubShape(8.dp) else shape)
                .background(if (stub) Color(0xFFDBEBDF) else bg).padding(12.dp),
                verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(16.dp)) {
                AssetImage(film.poster.ifBlank { film.backdrop }, "", Modifier.width(74.dp).fillMaxHeight()
                    .clip(RoundedCornerShape(4.dp)), placeholder = {
                    AppText("映", style = Theme.Type.Hero, color = text)
                })
                Column(Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(8.dp)) {
                    AppText(if (stub) "今日放映" else "推荐放映", style = Theme.Type.Label,
                        color = if (stub) text else accent, maxLines = 1)
                    AppText(film.title, style = Theme.Type.Title, color = text, maxLines = 1)
                    if (stub) Barcode(text, Modifier.size(76.dp, 13.dp))
                }
            }
        }
    }
}
