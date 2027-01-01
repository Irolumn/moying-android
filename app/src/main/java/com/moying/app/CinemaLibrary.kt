package com.moying.app

import androidx.compose.foundation.background
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.semantics.*
import androidx.compose.ui.unit.dp
import java.time.LocalDate
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext

@Composable
internal fun CinemaLibraryHeader(
    repo: MovieRepository, history: List<WatchHistory>, favorites: List<Movie>, day: Int,
    ticketCount: Int, ticketItems: Map<String, ScreeningTicket>, diaryCount: Int,
    tickets: (() -> Unit)?, diary: (() -> Unit)?,
    annual: (() -> Unit)?, stats: (() -> Unit)?, wall: Boolean, toggle: () -> Unit,
) {
    val context = LocalContext.current.applicationContext
    val year = remember(day) { LocalDate.now().year }
    val today = if (Theme.stylePack == AppStylePack.JOURNAL) rememberIssueDate() else null
    val weekly = remember(ticketItems, today) {
        today?.let { date -> ticketItems.values.count { ticketInIssue(it.date, date) } }
    }
    val statsStore = remember(context) { WatchStatsStore.get(context) }
    val snapshot by produceState<AnnualWatchReport?>(null, repo, history, favorites, year, statsStore.revision) {
        val saved = favorites.toList()
        value = withContext(Dispatchers.Default) {
            val (days, names) = statsStore.annualSnapshot()
            AnnualArchive(days, names, history, saved).report(year) { repo.getMovie(it) }
        }
    }
    val ink = Theme.Colors.Accent
    val shape = RoundedCornerShape(Theme.Radius.Card)
    Column(Modifier.fillMaxWidth()
        .momoLedge(
            id = "library-cinema-header",
            kind = MomoLedgeKind.HERO_CARD,
            cornerRadius = Theme.Radius.Card,
            allowPeekBehind = true,
            label = "我的影院",
        )
        .clip(shape).background(Theme.Colors.Surface)
        .background(Brush.horizontalGradient(listOf(ink.copy(alpha = .09f), ink.copy(alpha = .015f))))
        .padding(horizontal = 14.dp, vertical = 8.dp), verticalArrangement = Arrangement.spacedBy(4.dp)) {
        Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
            Column(Modifier.weight(1f).heightIn(min = 48.dp)
                .hapticClickable(enabled = stats != null) { stats?.invoke() }, verticalArrangement = Arrangement.Center) {
                AppText("$year · 我的影院", style = Theme.Type.Caption, color = ink)
                val report = snapshot
                AppText(when {
                    report == null -> "正在整理观影记录…"
                    report.films.isEmpty() -> "今年的第一部，等你开场"
                    else -> "${report.films.size} 部  ·  " + if (report.clocked) WatchStatsEngine.formatDurationZh(report.seconds) else "暂无计时"
                }, style = Theme.Type.Section, maxLines = 2)
            }
            AppText(if (wall) "列表视图" else "海报墙", Modifier.hapticClickable(onClick = toggle)
                .semantics { role = Role.Button }.padding(horizontal = 8.dp, vertical = 16.dp),
                style = Theme.Type.Caption, color = ink)
        }
        FilmDivider()
        Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            LibraryLink("票根 $ticketCount", tickets, weekly?.let { "本周收票 $it 张" })
            LibraryLink("日记 $diaryCount", diary)
            LibraryLink("年度报告", annual)
        }
    }
}

@Composable
private fun RowScope.LibraryLink(title: String, action: (() -> Unit)?, detail: String? = null) {
    if (action == null) return
    Row(Modifier.weight(1f).heightIn(min = 48.dp).hapticClickable(onClick = action)
        .semantics(mergeDescendants = true) { role = Role.Button },
        verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.Center) {
        Column(horizontalAlignment = Alignment.CenterHorizontally) {
            AppText(title, style = Theme.Type.Label, maxLines = 2)
            if (detail != null) AppText(detail, style = Theme.Type.Micro, color = Theme.Colors.Secondary, maxLines = 2)
        }
        AppIcon(Theme.IconPaths.Chevron, Modifier.size(14.dp), tint = Theme.Colors.Secondary)
    }
}
