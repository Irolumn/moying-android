package com.moying.app

import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.unit.dp
import androidx.compose.ui.window.Dialog
import androidx.compose.ui.window.DialogProperties
import java.time.LocalDate
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

@Composable
internal fun AnnualReportLink(onOpen: () -> Unit) {
    val accent = Theme.Colors.Accent
    val shape = RoundedCornerShape(18.dp)
    Row(
        Modifier.fillMaxWidth().clip(shape).background(Theme.Colors.Surface)
            .background(Brush.horizontalGradient(listOf(accent.copy(alpha = .12f), accent.copy(alpha = .02f))))
            .border(Theme.Space.Hairline, accent.copy(alpha = .22f), shape)
            .hapticClickable(onClick = onOpen).padding(horizontal = 16.dp, vertical = 12.dp),
        verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(10.dp),
    ) {
        AppIcon(AiSpark, Modifier.size(21.dp), tint = accent)
        Column(Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(3.dp)) {
            AppText("年度观影报告", style = Theme.Type.Section)
            AppText("翻翻这一年，听${AiPersonaStore.rememberCurrent().displayName}聊聊你的片单", style = Theme.Type.Caption,
                color = Theme.Colors.Secondary, maxLines = 1)
        }
        AppText(LocalDate.now().year.toString(), style = Theme.Type.Title, color = accent)
        AppIcon(Theme.IconPaths.Chevron, Modifier.size(16.dp), tint = accent)
    }
}

@Composable
internal fun AnnualReportDialog(
    repository: MovieRepository,
    initialYear: Int = LocalDate.now().year,
    onMovie: ((String) -> Unit)? = null,
    onSearch: ((String) -> Unit)? = null,
    onDismiss: () -> Unit,
) {
    val context = LocalContext.current.applicationContext
    val store = remember { WatchStatsStore.get(context) }
    // Freeze this viewing snapshot while it is open, including during active playback.
    val archive by produceState<AnnualArchive?>(null, repository) {
        val history = repository.history.toList()
        val favorites = (repository as? TvBoxMovieRepository)?.favorites?.toList().orEmpty()
        value = withContext(Dispatchers.Default) {
            val (days, names) = store.annualSnapshot()
            AnnualArchive(days, names, history, favorites)
        }
    }
    var year by remember(initialYear) { mutableIntStateOf(initialYear) }
    val letters = remember { mutableStateMapOf<Int, String>() }
    val picks = remember { mutableStateMapOf<Int, String>() }
    LaunchedEffect(year) {
        if (year !in letters) {
            AiMemoryStore.loadAnnualLetter(context, year)?.let { saved -> letters[year] = saved }
        }
    }
    ColorOs17Dialog(onDismissRequest = onDismiss, properties = DialogProperties(usePlatformDefaultWidth = false)) { animateDismiss ->
        CompositionLocalProvider(LocalVideoBackdrop provides null, LocalAmbientBackdrop provides null) {
            val shape = RoundedCornerShape(26.dp)
            Column(
                Modifier.padding(horizontal = 14.dp, vertical = 16.dp).widthIn(max = 510.dp)
                    .fillMaxWidth().fillMaxHeight(.94f).clip(shape).background(Theme.Colors.Background)
                    .border(Theme.Space.Hairline, Theme.Colors.Border, shape),
            ) {
                Row(Modifier.fillMaxWidth().padding(start = 20.dp, end = 8.dp, top = 9.dp, bottom = 6.dp),
                    verticalAlignment = Alignment.CenterVertically) {
                    AppText("年度观影报告", Modifier.weight(1f), style = Theme.Type.Title)
                    IconAction("关闭年度报告", Theme.IconPaths.Close, animateDismiss)
                }
                val years = remember(archive, initialYear) {
                    (listOf(initialYear) + archive?.years.orEmpty()).distinct()
                }
                Row(Modifier.horizontalScroll(rememberScrollState()).padding(horizontal = 20.dp),
                    horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    years.forEach { y ->
                        val selected = y == year
                        AppText("$y 年", Modifier.clip(RoundedCornerShape(24.dp))
                            .background(if (selected) Theme.Colors.Accent else Theme.Colors.Surface)
                            .hapticClickable { year = y }.padding(horizontal = 16.dp, vertical = 10.dp),
                            style = Theme.Type.NumericLabel, color = if (selected) Theme.Colors.OnAccent else Theme.Colors.Secondary)
                    }
                }
                key(year, archive) {
                    val report by produceState<AnnualWatchReport?>(null) {
                        val source = archive ?: return@produceState
                        value = withContext(Dispatchers.Default) { source.report(year, repository::getMovie) }
                    }
                    val data = report
                    if (data == null || data.films.isEmpty()) {
                        Column(Modifier.fillMaxSize().verticalScroll(rememberScrollState()).padding(26.dp),
                            verticalArrangement = Arrangement.spacedBy(12.dp, Alignment.CenterVertically)) {
                            AppIcon(AiSpark, Modifier.size(32.dp), tint = Theme.Colors.Accent)
                            AppText(if (data == null) "正在翻阅片单…" else "$year 年还没有可用的观影记录",
                                style = Theme.Type.Title)
                            if (data != null) AppText("可以切换到其他年份。年报使用这台设备上保留的观看历史和播放统计，不含本机视频。",
                                color = Theme.Colors.Secondary)
                        }
                    } else {
                        AnnualPages(data, letters[year], picks[year],
                            onLetter = { text ->
                                letters[year] = text
                                AiMemoryStore.saveAnnualLetter(context, year, text)
                            },
                            onPicks = { picks[year] = it },
                            onMovie = onMovie?.let { open -> { id -> onDismiss(); open(id) } },
                            onSearch = onSearch?.let { search -> { name -> onDismiss(); search(name) } })
                    }
                }
            }
        }
    }
}

@Composable
private fun AnnualPages(
    data: AnnualWatchReport, letter: String?, recommendations: String?,
    onLetter: (String) -> Unit, onPicks: (String) -> Unit,
    onMovie: ((String) -> Unit)?, onSearch: ((String) -> Unit)?,
) {
    val accent = Theme.Colors.Accent
    val secondary = Theme.Colors.Secondary
    val context = LocalContext.current
    val scope = rememberCoroutineScope()
    val persona = AiPersonaStore.rememberCurrent()
    val aiName = persona.displayName
    val store = remember { AiKeyStore(context.applicationContext) }
    var settings by remember { mutableStateOf(false) }
    var generating by remember { mutableStateOf<Boolean?>(null) }
    var sharing by remember { mutableStateOf(false) }
    var error by remember { mutableStateOf<String?>(null) }
    var shareError by remember { mutableStateOf(false) }
    fun write(recommend: Boolean) {
        if (generating != null) return
        if (!store.configured) {
            settings = true
            return
        }
        generating = recommend
        error = null
        scope.launch {
            try {
                val text = withContext(Dispatchers.IO) {
                    val personal = AiMemoryStore.collectAnnualPersonalContext(
                        context = context.applicationContext,
                        year = data.year,
                        diarySnippets = AiViewingDiaryStore.annualSnippets(context.applicationContext, data.year),
                    )
                    val (sysPrompt, userPrompt) = data.letterRequest(persona, recommend, personal)
                    val raw = deepSeek.completeQuick(
                        key = store.read(),
                        prompt = userPrompt,
                        maxTokens = if (recommend) 1000 else 3200,
                        jsonObject = false,
                        systemPrompt = sysPrompt,
                        temperature = if (recommend) 0.72 else 0.78,
                    )
                    formatAiDisplayText(raw)
                }
                if (text.isBlank()) error = "这次没有收到回复，请检查 DeepSeek 密钥和余额后重试。"
                else if (recommend) onPicks(text) else onLetter(text)
            } catch (cancelled: CancellationException) {
                throw cancelled
            } catch (_: Exception) {
                error = "暂时无法连接 DeepSeek，本机年报仍可查看和分享。"
            } finally {
                generating = null
            }
        }
    }
    if (settings) AiKeyDialog(store, onChanged = { settings = false }, onDismiss = { settings = false })
    Column(Modifier.fillMaxWidth().verticalScroll(rememberScrollState()).padding(20.dp),
        verticalArrangement = Arrangement.spacedBy(18.dp)) {
        Column(
            Modifier.fillMaxWidth().clip(RoundedCornerShape(20.dp))
                .background(Brush.linearGradient(listOf(accent.copy(alpha = .15f), accent.copy(alpha = .03f))))
                .padding(17.dp), verticalArrangement = Arrangement.spacedBy(10.dp),
        ) {
            AppText("墨映   /   ${data.year}   ·   ${if (data.clocked) "实测观影时长" else "历史片单"}",
                style = Theme.Type.NumericLabel, color = accent)
            AppText(if (data.clocked) WatchStatsEngine.formatDurationZh(data.seconds) else "${data.films.size} 部作品",
                style = Theme.Type.Hero)
            Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                if (data.clocked) {
                    AnnualMetric("有记录", "${data.films.size} 部")
                    AnnualMetric("观影天数", "${data.measuredDays} 天")
                    AnnualMetric("最长连续", "${data.longestStreak} 天")
                } else AnnualMetric("仍在收藏", "${data.favoriteCount} 部")
            }
            AppText(data.range, style = Theme.Type.NumericCaption, color = secondary)
        }
        Column(verticalArrangement = Arrangement.spacedBy(9.dp)) {
            Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                AppIcon(AiSpark, Modifier.size(18.dp), tint = accent)
                AppText(if (letter == null) "片单里的这一年" else "${aiName}的年度来信", style = Theme.Type.Section)
            }
            AppText(letter ?: data.note())
            Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                ActionButton(when {
                    generating == false -> "正在写信…"
                    letter != null -> "再写一封"
                    else -> "写年度来信"
                }, { write(false) }, Modifier.weight(1f), enabled = generating == null)
                ActionButton(if (generating == true) "正在选片…" else "按口味荐片",
                    { write(true) }, Modifier.weight(1f), primary = false, enabled = generating == null)
            }
            AppText(if (AiMemoryStore.rememberSnapshot().autoEnabled)
                "点击后，$aiName 会将人设、本年观影摘要及这一年的记忆、聊天和日记摘录发给 DeepSeek。来信保存在本机。"
                else "记忆已暂停。点击后只将人设和本年观影摘要发给 DeepSeek。来信保存在本机。",
                style = Theme.Type.Micro, color = secondary)
            error?.let {
                AppText(it, color = Theme.Colors.Danger, style = Theme.Type.Caption)
                AppText("检查密钥", Modifier.hapticClickable { settings = true }.padding(vertical = 6.dp), color = accent)
            }
            if (recommendations != null) {
                AppText("${aiName}的下一张片单", style = Theme.Type.Section)
                AppText(recommendations)
                if (onSearch != null) recommendedTitles(recommendations).distinct()
                    .filter { title -> data.films.none { it.title == title } }.take(3).forEach { title ->
                        AppText("搜片   《$title》", Modifier.fillMaxWidth().hapticClickable { onSearch(title) }
                            .padding(vertical = 10.dp), color = accent)
                    }
            }
        }
        FilmDivider()
        AnnualChart(data)
        if (data.genres.isNotEmpty()) {
            Column(verticalArrangement = Arrangement.spacedBy(7.dp)) {
                AppText("常看的类型", style = Theme.Type.Section)
                AppText(data.genres.joinToString("   /   "), color = accent, style = Theme.Type.Section)
                data.change?.let { if (letter != null) AppText(it, color = secondary) }
            }
        }
        FilmDivider()
        Column(verticalArrangement = Arrangement.spacedBy(4.dp)) {
            AppText(if (data.clocked) "看得最久的作品" else "这一年的片单", style = Theme.Type.Section)
            data.ranked.forEachIndexed { index, film ->
                val replay = film.available && onMovie != null
                val enabled = replay || onSearch != null
                Row(Modifier.fillMaxWidth().hapticClickable(enabled = enabled) {
                    if (replay) onMovie?.invoke(film.id) else onSearch?.invoke(film.title)
                }.padding(vertical = 9.dp), verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(10.dp)) {
                    AppText("0${index + 1}", style = Theme.Type.Title, color = accent)
                    Column(Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(3.dp)) {
                        AppText(film.title, maxLines = 2, style = Theme.Type.Body)
                        val meta = if (data.clocked) WatchStatsEngine.formatDurationZh(film.seconds)
                            else "${film.latest.monthValue} 月 ${film.latest.dayOfMonth} 日"
                        AppText(meta + if (film.favorite) "  ·  已收藏" else "", style = Theme.Type.NumericCaption, color = secondary)
                    }
                    if (enabled) AppText(if (replay) "重温  ›" else "搜片  ›", color = accent, style = Theme.Type.Label)
                }
            }
        }
        AppText("按本机现存的播放计时和观看历史汇总。历史只补充片名和最近观看日期，已清除或旧版未保留的时长无法补算。本机视频不计入年报。",
            style = Theme.Type.Caption, color = secondary)
        ActionButton(if (sharing) "正在绘制…" else "分享年度长图", {
            sharing = true
            scope.launch {
                try {
                    shareError = !shareAnnualCard(context, data, aiName, letter)
                } finally { sharing = false }
            }
        }, Modifier.fillMaxWidth(), enabled = !sharing)
        if (shareError) AppText("暂时无法分享，请稍后再试。", color = Theme.Colors.Danger)
    }
}

@Composable
private fun RowScope.AnnualMetric(label: String, value: String) {
    Column(Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(3.dp)) {
        AppText(value, style = Theme.Type.Section)
        AppText(label, style = Theme.Type.Caption, color = Theme.Colors.Secondary)
    }
}

@Composable
private fun AnnualChart(data: AnnualWatchReport) {
    var selected by remember(data) { mutableIntStateOf(data.peak?.number ?: 1) }
    val accent = Theme.Colors.Accent
    val month = data.months[selected - 1]
    fun amount(point: AnnualMonth) = if (data.clocked) point.seconds else point.count.toLong()
    val max = data.months.maxOf(::amount).coerceAtLeast(1L)
    Column(verticalArrangement = Arrangement.spacedBy(10.dp)) {
        AppText(if (data.clocked) "每月观影时长" else "每月留下记录的作品", style = Theme.Type.Section)
        Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.Bottom) {
            data.months.forEach { point ->
                val active = selected == point.number
                val amount = amount(point)
                val label = if (data.clocked) WatchStatsEngine.formatDurationZh(amount) else "$amount 部"
                Column(Modifier.weight(1f).height(114.dp)
                    .semantics { contentDescription = "${point.number}月，$label" }
                    .hapticClickable(pressScale = false) { selected = point.number },
                    verticalArrangement = Arrangement.Bottom, horizontalAlignment = Alignment.CenterHorizontally) {
                    val h = if (amount == 0L) 3.dp else (80f * amount / max).coerceAtLeast(7f).dp
                    Box(Modifier.fillMaxWidth(.57f).height(h).clip(RoundedCornerShape(7.dp))
                        .background(if (active) accent else if (amount > 0) accent.copy(alpha = .4f) else Theme.Colors.Border))
                    Spacer(Modifier.height(7.dp))
                    AppText(point.number.toString(), style = Theme.Type.NumericMicro,
                        color = if (active) accent else Theme.Colors.Secondary, maxLines = 1)
                }
            }
        }
        val line = buildString {
            append("$selected 月   ·   ")
            if (month.count == 0) append("没有保留记录") else {
                if (data.clocked && month.seconds > 0) append(WatchStatsEngine.formatDurationZh(month.seconds) + "   ·   ")
                append("${month.count} 部")
                month.highlight?.let { append("   /   《$it》") }
            }
        }
        AppText(line, color = accent, style = Theme.Type.NumericLabel, maxLines = 2)
        data.busiestDay?.let { (day, secs) ->
            AppText("看得最久的一天是 ${day.monthValue} 月 ${day.dayOfMonth} 日，记录了${WatchStatsEngine.formatDurationZh(secs)}。",
                style = Theme.Type.Caption, color = Theme.Colors.Secondary)
        }
    }
}
