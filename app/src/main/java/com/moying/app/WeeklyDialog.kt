package com.moying.app

import android.graphics.Bitmap
import android.widget.Toast
import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.LazyListScope
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.runtime.*
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.unit.dp
import androidx.compose.ui.window.Dialog
import androidx.compose.ui.window.DialogProperties
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

@Composable
internal fun WeeklyDialog(
    repository: TvBoxMovieRepository, collections: LibraryCollectionsStore, tickets: ScreeningTickets,
    stats: WatchStatsStore, close: () -> Unit, open: (IssueFilm) -> Unit,
) {
    val today = rememberIssueDate()
    val digest = remember(today, stats.revision, tickets.items) {
        weeklyDigest(today, stats.viewingDays(), tickets.items.values)
    }
    val saved = repository.favorites
    val updates = repository.newEpisodes
    val status = repository.unifiedCollections(collections.snapshot).statusByMovie
    var shelf by remember { mutableStateOf<IssueShelf?>(null) }
    LaunchedEffect(saved, updates, repository.history, status) {
        shelf = repository.issueShelf(saved, updates, status)
    }
    var minutes by rememberSaveable { mutableIntStateOf(0) }
    var allUpdates by rememberSaveable { mutableStateOf(false) }
    var allPicks by rememberSaveable(minutes) { mutableStateOf(false) }
    var ticket by rememberSaveable { mutableStateOf<String?>(null) }
    var preview by remember(digest.monday) { mutableStateOf<Bitmap?>(null) }
    var working by remember { mutableStateOf(false) }
    val context = LocalContext.current
    val scope = rememberCoroutineScope()
    val issue = shelf
    val picks = remember(issue, minutes) { issue?.within(minutes).orEmpty() }
    val image = preview
    ColorOs17Dialog(
        onDismissRequest = close,
        properties = DialogProperties(usePlatformDefaultWidth = false),
        onInterceptDismiss = { animateDismiss ->
            if (image != null) preview = null else animateDismiss()
        },
    ) { animateDismiss ->
        val dismiss: () -> Unit = { if (image != null) preview = null else animateDismiss() }
        Column(Modifier.widthIn(max = 540.dp).fillMaxWidth().heightIn(max = 780.dp)
            .systemBarsPadding().padding(horizontal = 14.dp, vertical = 10.dp)
            .clip(RoundedCornerShape(8.dp)).background(Theme.Colors.Background)
            .padding(horizontal = 18.dp, vertical = 10.dp)) {
            Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
                Column(Modifier.weight(1f)) {
                    AppText(if (image == null) "墨映周刊" else "分享预览", style = Theme.Type.Title.copy(fontFamily = FontFamily.Serif))
                    AppText(issueNumber(digest.monday) + "    " + issueDates(digest.monday),
                        style = Theme.Type.NumericCaption, color = Theme.Colors.Accent)
                }
                IconAction(if (image == null) "关闭周刊" else "返回周刊", Theme.IconPaths.Close, dismiss)
            }
            Spacer(Modifier.padding(top = 8.dp).fillMaxWidth().height(2.dp).background(Theme.Colors.Text))
            if (image == null) {
                LazyColumn(Modifier.fillMaxWidth().weight(1f, fill = false), contentPadding = PaddingValues(bottom = 12.dp)) {
                    item("week") { WeekStrip(digest) }
                    if (issue == null) item("preparing") { WeeklyNote("正在整理片单…") }
                    else {
                        fun LazyListScope.news() {
                            item("news") { WeeklyHeading("收藏追更", "${issue.updates.size} 部有新集") }
                            if (issue.updates.isEmpty()) item { WeeklyNote("暂未检测到收藏更新。可在片库的收藏页检查新集。") }
                            filmRows("news", issue.updates, allUpdates, { allUpdates = !allUpdates }, open)
                        }
                        fun LazyListScope.queue() {
                            item("picks") {
                                WeeklyHeading(if (digest.weekend) "周末挑一部" else "有空看一部", "想看与在看")
                                Row(Modifier.horizontalScroll(rememberScrollState()).padding(vertical = 8.dp),
                                    horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                                    for ((limit, label) in listOf(0 to "不限", 15 to "15 分钟", 30 to "30 分钟", 60 to "1 小时", 120 to "2 小时")) {
                                        PlayerChip(label, { minutes = limit }, selected = minutes == limit)
                                    }
                                }
                                when {
                                    issue.queue.isEmpty() -> WeeklyNote("收藏想看的影片后，待看片单会出现在这里。")
                                    picks.isEmpty() -> WeeklyNote("没有能确认在时限内看完的内容。选「不限」可查看时长未知的影片。")
                                    minutes > 0 -> WeeklyNote("按原速估算，剧集仅计算当前一集。")
                                }
                            }
                            filmRows("pick", picks, allPicks, { allPicks = !allPicks }, open)
                        }
                        if (digest.weekend) { queue(); news() } else { news(); queue() }
                    }
                    item("tickets") {
                        WeeklyHeading("本周票根", "${digest.tickets.size} 张")
                        if (digest.tickets.isEmpty()) WeeklyNote(if (tickets.enabled) "本周还没有新票根。" else "自动收票已关闭。")
                    }
                    items(digest.tickets, key = { "ticket-" + it.work }) { stub ->
                        Row(Modifier.fillMaxWidth().hapticClickable { ticket = stub.work }.padding(vertical = 13.dp),
                            verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(10.dp)) {
                            AppText("${stub.date.monthValue}.${stub.date.dayOfMonth}", style = Theme.Type.NumericCaption, color = Theme.Colors.Accent)
                            AppText(stub.title, Modifier.weight(1f), Theme.Type.Label, maxLines = 2)
                            AppText(stub.stamp?.label ?: "查看票根", style = Theme.Type.Caption, color = Theme.Colors.Secondary)
                        }
                        FilmDivider()
                    }
                }
            } else {
                Image(image.asImageBitmap(), "本期分享图", Modifier.fillMaxWidth().weight(1f).padding(vertical = 10.dp),
                    contentScale = ContentScale.Fit)
            }
            FilmDivider()
            WeeklyNote("分享图仅含期号、日期、观影天数和票根数量。")
            ActionButton(if (working) "处理中…" else if (image == null) "生成分享图" else "分享图片", {
                working = true
                scope.launch {
                    try {
                        if (image == null) {
                            val card = digest.shareCard()
                            preview = withContext(Dispatchers.Default) { runCatching { drawIssueCard(card) }.getOrNull() }
                            if (preview == null) Toast.makeText(context, "图片生成失败，请稍后再试", Toast.LENGTH_SHORT).show()
                        } else if (!shareCardImage(context, image, "moying-weekly", "墨映周刊", "分享墨映周刊")) {
                            Toast.makeText(context, "无法分享图片，请稍后再试", Toast.LENGTH_SHORT).show()
                        }
                    } finally { working = false }
                }
            }, Modifier.fillMaxWidth(), enabled = !working)
        }
    }
    ticket?.let { work -> TicketDialog(tickets, work) { ticket = null } }
}

private fun LazyListScope.filmRows(
    section: String, entries: List<IssueFilm>, expanded: Boolean, toggle: () -> Unit, open: (IssueFilm) -> Unit,
) {
    items(if (expanded) entries else entries.take(3), key = { section + "-" + it.film.id }) { row ->
        Row(Modifier.fillMaxWidth().hapticClickable { open(row) }.padding(vertical = 9.dp),
            verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(12.dp)) {
            AssetImage(row.film.poster, row.film.title, Modifier.width(42.dp).aspectRatio(Theme.Size.CoverAspect)
                .clip(RoundedCornerShape(3.dp)))
            Column(Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(4.dp)) {
                AppText(row.film.title, style = Theme.Type.Label, maxLines = 2)
                AppText(row.subtitle, style = Theme.Type.Caption, color = Theme.Colors.Secondary, maxLines = 2)
            }
            AppIcon(if (row.chooseEpisode) Theme.IconPaths.Chevron else Theme.IconPaths.Play,
                Modifier.size(18.dp), tint = Theme.Colors.Accent, filled = !row.chooseEpisode)
        }
        FilmDivider()
    }
    if (entries.size > 3) item("$section-more") {
        AppText(if (expanded) "收起" else "展开全部 ${entries.size} 部",
            Modifier.fillMaxWidth().hapticClickable(onClick = toggle).padding(vertical = 13.dp),
            Theme.Type.Label, Theme.Colors.Accent)
    }
}

@Composable
private fun WeeklyHeading(title: String, note: String) {
    Row(Modifier.fillMaxWidth().padding(top = 20.dp, bottom = 4.dp), verticalAlignment = Alignment.CenterVertically) {
        AppText(title, Modifier.weight(1f), Theme.Type.Section)
        AppText(note, style = Theme.Type.Caption, color = Theme.Colors.Secondary)
    }
}

@Composable
private fun WeeklyNote(text: String) {
    AppText(text, Modifier.padding(vertical = 9.dp), style = Theme.Type.Caption, color = Theme.Colors.Secondary)
}

@Composable
private fun WeekStrip(digest: WeeklyDigest) {
    WeeklyHeading("本周看了 " + WatchStatsEngine.formatDurationZh(digest.totalSeconds), "${digest.activeDays} 天")
    val peak = digest.dailySeconds.maxOrNull()?.coerceAtLeast(1L) ?: 1L
    Row(Modifier.fillMaxWidth().padding(vertical = 10.dp), horizontalArrangement = Arrangement.spacedBy(6.dp),
        verticalAlignment = Alignment.Bottom) {
        digest.dailySeconds.forEachIndexed { index, seconds ->
            val today = digest.today.dayOfWeek.value == index + 1
            Column(Modifier.weight(1f), horizontalAlignment = Alignment.CenterHorizontally) {
                val color = if (seconds > 0) Theme.Colors.Accent else Theme.Colors.Border
                Spacer(Modifier.fillMaxWidth().height((3 + 29 * seconds.toFloat() / peak).dp).background(color))
                AppText("一二三四五六日"[index].toString(), Modifier.padding(top = 4.dp), Theme.Type.Caption,
                    if (today) Theme.Colors.Accent else Theme.Colors.Secondary)
            }
        }
    }
    FilmDivider()
}
