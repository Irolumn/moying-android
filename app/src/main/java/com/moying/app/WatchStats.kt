package com.moying.app

import android.content.Context
import androidx.activity.compose.BackHandler
import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.geometry.CornerRadius
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.drawOutline
import androidx.compose.ui.unit.dp
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.launch
import org.json.JSONArray
import org.json.JSONObject
import java.util.Calendar
import java.util.Locale

internal const val WATCH_STATS_STORE = "moying-watch-stats"

@Immutable
internal data class DailyWatchBucket(
    val dayKey: String,
    val seconds: Long,
    val genres: Map<String, Long> = emptyMap(),
    val movies: Map<String, Long> = emptyMap(),
)

@Immutable
internal data class GenreWatchStat(
    val genre: String,
    val seconds: Long,
    val share: Float,
)

@Immutable
internal data class DailyWatchPoint(
    val dayKey: String,
    val shortLabel: String,
    val minutes: Long,
)

@Immutable
internal data class MovieWatchStat(
    val movieId: String,
    val title: String,
    val seconds: Long,
)

@Immutable
internal data class WatchReport(
    val weeklySeconds: Long,
    val totalSeconds: Long,
    val weeklyActiveDays: Int,
    val totalActiveDays: Int,
    val currentStreakDays: Int,
    val favoriteGenres: List<GenreWatchStat>,
    val last7Days: List<DailyWatchPoint>,
    val topMovies: List<MovieWatchStat>,
    val personaTitle: String,
    val personaSubtitle: String,
)

/**
 * 纯 Kotlin 观影统计引擎（零网络依赖，完全支持 JVM 单元测试与备份恢复）：
 * 按日桶增量记录真实播放时长、偏好类型和影片热度，生成个人周度观影报告。
 */
internal object WatchStatsEngine {
    const val RetentionDays = 90
    private val WeekDayLabels = arrayOf("日", "一", "二", "三", "四", "五", "六")

    fun dayKeyOf(epochMillis: Long): String {
        val cal = Calendar.getInstance().apply { timeInMillis = epochMillis }
        return String.format(
            Locale.ROOT,
            "%04d-%02d-%02d",
            cal.get(Calendar.YEAR),
            cal.get(Calendar.MONTH) + 1,
            cal.get(Calendar.DAY_OF_MONTH),
        )
    }

    fun recentDayKeys(nowMillis: Long, count: Int): List<Pair<String, String>> {
        val cal = Calendar.getInstance().apply {
            timeInMillis = nowMillis
            set(Calendar.HOUR_OF_DAY, 12)
            set(Calendar.MINUTE, 0)
            set(Calendar.SECOND, 0)
            set(Calendar.MILLISECOND, 0)
        }
        val out = ArrayList<Pair<String, String>>(count)
        cal.add(Calendar.DAY_OF_YEAR, -(count - 1))
        for (i in 0 until count) {
            val key = String.format(
                Locale.ROOT,
                "%04d-%02d-%02d",
                cal.get(Calendar.YEAR),
                cal.get(Calendar.MONTH) + 1,
                cal.get(Calendar.DAY_OF_MONTH),
            )
            val label = if (i == count - 1) "今" else "周" + WeekDayLabels[cal.get(Calendar.DAY_OF_WEEK) - 1]
            out += key to label
            cal.add(Calendar.DAY_OF_YEAR, 1)
        }
        return out
    }

    fun recordDelta(
        buckets: Map<String, DailyWatchBucket>,
        movie: Movie,
        deltaSeconds: Long,
        nowMillis: Long,
    ): Map<String, DailyWatchBucket> {
        if (deltaSeconds <= 0L) return buckets
        val safeDelta = deltaSeconds.coerceAtMost(300L)
        val dayKey = dayKeyOf(nowMillis)
        val existing = buckets[dayKey] ?: DailyWatchBucket(dayKey, 0L)
        val genreList = metadataValues(movie.genres).ifEmpty {
            movie.category.trim().takeIf { it.isNotEmpty() && it != "未分类" && it != CatalogRecommend }?.let(::listOf).orEmpty()
        }.take(3)
        val nextGenres = LinkedHashMap(existing.genres)
        for (genre in genreList) {
            nextGenres[genre] = (nextGenres[genre] ?: 0L) + safeDelta
        }
        val nextMovies = LinkedHashMap(existing.movies)
        if (movie.id.isNotBlank()) {
            nextMovies[movie.id] = (nextMovies[movie.id] ?: 0L) + safeDelta
        }
        val nextMap = LinkedHashMap(buckets)
        nextMap[dayKey] = existing.copy(
            seconds = existing.seconds + safeDelta,
            genres = nextGenres,
            movies = nextMovies,
        )
        val sortedKeys = nextMap.keys.sorted()
        if (sortedKeys.size > RetentionDays) {
            sortedKeys.take(sortedKeys.size - RetentionDays).forEach { nextMap.remove(it) }
        }
        return nextMap
    }

    fun buildReport(
        buckets: Map<String, DailyWatchBucket>,
        nowMillis: Long,
        titleForMovie: (String) -> String?,
    ): WatchReport {
        val weekDays = recentDayKeys(nowMillis, 7)
        val weekKeySet = weekDays.mapTo(hashSetOf()) { it.first }
        var weeklySeconds = 0L
        var totalSeconds = 0L
        var weeklyActiveDays = 0
        var totalActiveDays = 0
        val genreTotals = LinkedHashMap<String, Long>()
        val movieTotals = LinkedHashMap<String, Long>()

        buckets.values.forEach { bucket ->
            if (bucket.seconds <= 0L) return@forEach
            totalSeconds += bucket.seconds
            totalActiveDays++
            if (bucket.dayKey in weekKeySet) {
                weeklySeconds += bucket.seconds
                weeklyActiveDays++
            }
            bucket.genres.forEach { (g, sec) -> genreTotals[g] = (genreTotals[g] ?: 0L) + sec }
            bucket.movies.forEach { (id, sec) -> movieTotals[id] = (movieTotals[id] ?: 0L) + sec }
        }

        // 计算连续观影天数（含今日或昨日起连续有记录的天数）。
        val streakDays = computeStreakDays(buckets, nowMillis)
        val totalGenreSec = genreTotals.values.sum().coerceAtLeast(1L)
        val favoriteGenres = genreTotals.entries
            .sortedByDescending { it.value }
            .take(5)
            .map { (genre, sec) -> GenreWatchStat(genre, sec, (sec.toFloat() / totalGenreSec).coerceIn(0f, 1f)) }

        val last7Days = weekDays.map { (dayKey, shortLabel) ->
            val sec = buckets[dayKey]?.seconds ?: 0L
            DailyWatchPoint(dayKey, shortLabel, (sec + 29L) / 60L)
        }
        val topMovies = movieTotals.entries
            .sortedByDescending { it.value }
            .take(3)
            .mapNotNull { (id, sec) ->
                val title = titleForMovie(id)?.takeIf { it.isNotBlank() } ?: return@mapNotNull null
                MovieWatchStat(id, title, sec)
            }

        val topGenre = favoriteGenres.firstOrNull()?.genre
        val (personaTitle, personaSubtitle) = resolvePersona(weeklySeconds, weeklyActiveDays, topGenre)

        return WatchReport(
            weeklySeconds = weeklySeconds,
            totalSeconds = totalSeconds,
            weeklyActiveDays = weeklyActiveDays,
            totalActiveDays = totalActiveDays,
            currentStreakDays = streakDays,
            favoriteGenres = favoriteGenres,
            last7Days = last7Days,
            topMovies = topMovies,
            personaTitle = personaTitle,
            personaSubtitle = personaSubtitle,
        )
    }

    private fun computeStreakDays(buckets: Map<String, DailyWatchBucket>, nowMillis: Long): Int {
        val cal = Calendar.getInstance().apply {
            timeInMillis = nowMillis
            set(Calendar.HOUR_OF_DAY, 12)
            set(Calendar.MINUTE, 0)
            set(Calendar.SECOND, 0)
            set(Calendar.MILLISECOND, 0)
        }
        fun hasWatch(c: Calendar): Boolean {
            val k = String.format(Locale.ROOT, "%04d-%02d-%02d", c.get(Calendar.YEAR), c.get(Calendar.MONTH) + 1, c.get(Calendar.DAY_OF_MONTH))
            return (buckets[k]?.seconds ?: 0L) >= 30L
        }
        if (!hasWatch(cal)) {
            cal.add(Calendar.DAY_OF_YEAR, -1)
            if (!hasWatch(cal)) return 0
        }
        var streak = 0
        while (streak < RetentionDays && hasWatch(cal)) {
            streak++
            cal.add(Calendar.DAY_OF_YEAR, -1)
        }
        return streak
    }

    private fun resolvePersona(weeklySeconds: Long, weeklyDays: Int, topGenre: String?): Pair<String, String> {
        val hours = weeklySeconds / 3600f
        return when {
            weeklySeconds < 60L -> "光影启程者" to "播放任意影片即可自动生成你的个人观影报告"
            topGenre != null && (topGenre.contains("科幻") || topGenre.contains("奇幻")) ->
                "星际造梦家" to "本周偏爱「$topGenre」，在银幕里探索另一个宇宙"
            topGenre != null && (topGenre.contains("悬疑") || topGenre.contains("犯罪") || topGenre.contains("惊悚")) ->
                "细节侦探" to "本周沉迷「$topGenre」，每一个伏笔都不放过"
            topGenre != null && (topGenre.contains("动漫") || topGenre.contains("动画") || topGenre.contains("番")) ->
                "次元追番党" to "本周沉浸「$topGenre」，热血与治愈全都要"
            topGenre != null && (topGenre.contains("喜剧") || topGenre.contains("爱情")) ->
                "轻松治愈派" to "本周偏爱「$topGenre」，好心情从一部好片开始"
            hours >= 10f || weeklyDays >= 5 ->
                "银幕常驻影迷" to "本周打卡 $weeklyDays 天，沉浸式追剧节奏拉满"
            else ->
                "光影鉴赏家" to if (topGenre != null) "本周最偏爱「$topGenre」题材" else "保持自己的观影节奏，好片值得慢慢看"
        }
    }

    fun formatDurationZh(seconds: Long): String {
        val totalMinutes = (seconds / 60L).coerceAtLeast(0L)
        if (seconds in 1L..59L) return "${seconds} 秒"
        val hours = totalMinutes / 60L
        val minutes = totalMinutes % 60L
        return when {
            hours > 0L && minutes > 0L -> "${hours} 小时 ${minutes} 分钟"
            hours > 0L -> "${hours} 小时"
            else -> "${minutes} 分钟"
        }
    }

    fun encode(buckets: Map<String, DailyWatchBucket>, titles: Map<String, String>): String {
        val root = JSONObject()
        val arr = JSONArray()
        buckets.values.sortedBy { it.dayKey }.forEach { b ->
            val gObj = JSONObject().apply { b.genres.forEach { (k, v) -> put(k, v) } }
            val mObj = JSONObject().apply { b.movies.forEach { (k, v) -> put(k, v) } }
            arr.put(
                JSONObject()
                    .put("day", b.dayKey)
                    .put("sec", b.seconds)
                    .put("genres", gObj)
                    .put("movies", mObj),
            )
        }
        val titleObj = JSONObject().apply { titles.forEach { (k, v) -> put(k, v) } }
        root.put("days", arr)
        root.put("titles", titleObj)
        return root.toString()
    }

    fun decode(raw: String?): Pair<Map<String, DailyWatchBucket>, Map<String, String>> {
        if (raw.isNullOrBlank()) return emptyMap<String, DailyWatchBucket>() to emptyMap()
        return runCatching {
            val root = JSONObject(raw)
            val buckets = LinkedHashMap<String, DailyWatchBucket>()
            val arr = root.optJSONArray("days")
            if (arr != null) {
                for (i in 0 until arr.length()) {
                    val row = arr.optJSONObject(i) ?: continue
                    val day = row.optString("day").trim()
                    val sec = row.optLong("sec", 0L).coerceAtLeast(0L)
                    if (day.isBlank() || sec <= 0L) continue
                    val genres = LinkedHashMap<String, Long>()
                    row.optJSONObject("genres")?.let { gObj ->
                        val it = gObj.keys()
                        while (it.hasNext()) {
                            val k = it.next()
                            val v = gObj.optLong(k, 0L)
                            if (v > 0L) genres[k] = v
                        }
                    }
                    val movies = LinkedHashMap<String, Long>()
                    row.optJSONObject("movies")?.let { mObj ->
                        val it = mObj.keys()
                        while (it.hasNext()) {
                            val k = it.next()
                            val v = mObj.optLong(k, 0L)
                            if (v > 0L) movies[k] = v
                        }
                    }
                    buckets[day] = DailyWatchBucket(day, sec, genres, movies)
                }
            }
            val titles = LinkedHashMap<String, String>()
            root.optJSONObject("titles")?.let { tObj ->
                val it = tObj.keys()
                while (it.hasNext()) {
                    val k = it.next()
                    val v = tObj.optString(k).trim()
                    if (v.isNotEmpty()) titles[k] = v
                }
            }
            buckets to titles
        }.getOrDefault(emptyMap<String, DailyWatchBucket>() to emptyMap())
    }
}

@Stable
internal class WatchStatsStore private constructor(context: Context) {
    private val prefs = context.applicationContext.getSharedPreferences(WATCH_STATS_STORE, Context.MODE_PRIVATE)
    private var buckets: Map<String, DailyWatchBucket> = emptyMap()
    private var titles: MutableMap<String, String> = LinkedHashMap()
    private val io = CoroutineScope(SupervisorJob() + Dispatchers.IO)
    private val writeLock = Any()
    private var pendingSeconds = 0L
    var revision by mutableIntStateOf(0)
        private set

    init {
        reloadFromPreferences()
    }

    @Synchronized
    fun reloadFromPreferences() {
        val (loadedBuckets, loadedTitles) = WatchStatsEngine.decode(prefs.getString(KeyPayload, null))
        buckets = loadedBuckets
        titles = LinkedHashMap(loadedTitles)
        pendingSeconds = 0L
        revision++
    }

    @Synchronized
    fun recordPlaybackSeconds(movie: Movie, deltaSeconds: Long, nowMillis: Long = System.currentTimeMillis()) {
        if (deltaSeconds <= 0L) return
        buckets = WatchStatsEngine.recordDelta(buckets, movie, deltaSeconds, nowMillis)
        if (movie.id.isNotBlank() && movie.title.isNotBlank()) {
            titles[movie.id] = movie.title
            if (titles.size > 160) {
                val activeIds = buckets.values.flatMapTo(hashSetOf()) { it.movies.keys }
                titles.keys.retainAll(activeIds)
            }
        }
        pendingSeconds += deltaSeconds
        if (pendingSeconds >= 60L) flushAsync()
        revision++
    }

    fun flushAsync() {
        io.launch { flushForBackup() }
    }

    // 编码只读快照，播放计时不等待 JSON 序列化。导入、导出与后台写入按同一顺序执行。
    fun flushForBackup() = synchronized(writeLock) {
        val snapshot = synchronized(this) {
            if (pendingSeconds == 0L) return
            pendingSeconds = 0L
            buckets to titles.toMap()
        }
        prefs.edit().putString(KeyPayload, WatchStatsEngine.encode(snapshot.first, snapshot.second)).apply()
    }

    fun restore(write: () -> Unit) = synchronized(writeLock) {
        write()
        reloadFromPreferences()
    }

    fun clearAll() = synchronized(writeLock) {
        synchronized(this) {
            buckets = emptyMap()
            titles.clear()
            pendingSeconds = 0L
            revision++
        }
        prefs.edit().remove(KeyPayload).apply()
    }

    @Synchronized
    fun viewingDays(): List<DailyWatchBucket> = buckets.values.toList()

    fun buildReport(
        nowMillis: Long = System.currentTimeMillis(),
        repository: MovieRepository? = null,
    ): WatchReport {
        val (days, labels) = synchronized(this) { buckets to titles.toMap() }
        return WatchStatsEngine.buildReport(days, nowMillis) { id ->
            repository?.getMovie(id)?.title ?: labels[id]
        }
    }

    companion object {
        private const val KeyPayload = "payload"
        @Volatile private var instance: WatchStatsStore? = null

        fun get(context: Context): WatchStatsStore = instance ?: synchronized(this) {
            instance ?: WatchStatsStore(context.applicationContext).also { instance = it }
        }
    }
}

/** 片库历史页顶部轻盈本周观影摘要卡片，一键展开完整个人观影报告。 */
@Composable
internal fun WatchStatsSummaryCard(
    report: WatchReport,
    motion: ScrollGlassMotion,
    onOpenReport: () -> Unit,
) {
    ScrollGlassContainer(Modifier.fillMaxWidth(), motion = motion) {
        Row(
            Modifier.fillMaxWidth()
                .hapticClickable(onClick = onOpenReport)
                .padding(horizontal = Theme.Space.Large, vertical = Theme.Space.Medium),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(Theme.Space.Medium),
        ) {
            Column(Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(3.dp)) {
                WallpaperText(
                    "近 7 天观影 · ${WatchStatsEngine.formatDurationZh(report.weeklySeconds)}",
                    style = Theme.Type.NumericLabel,
                    color = Theme.Colors.Text,
                    maxLines = 1,
                )
                val topGenre = report.favoriteGenres.firstOrNull()?.genre
                val sub = buildList {
                    add("活跃 ${report.weeklyActiveDays} 天")
                    if (report.currentStreakDays >= 2) add("连续 ${report.currentStreakDays} 天")
                    if (topGenre != null) add("偏爱 $topGenre")
                }.joinToString(" · ")
                WallpaperText(sub, style = Theme.Type.Caption, color = Theme.Colors.Secondary, maxLines = 1)
            }
            AppText("观影报告", style = Theme.Type.Caption, color = Theme.Colors.Accent)
            AppIcon(Theme.IconPaths.Chevron, Modifier.size(16.dp), tint = Theme.Colors.Accent)
        }
    }
}

/** 完整个人观影报告液态玻璃弹窗：本周时长、天数、连续打卡、7 日趋势图与偏爱题材。 */
@Composable
internal fun WatchReportOverlay(
    visible: Boolean,
    report: WatchReport,
    appearance: AppAppearanceState,
    reducedMotion: Boolean,
    onDismiss: () -> Unit,
    onOpenMovieId: ((String) -> Unit)? = null,
    onClearStats: (() -> Unit)? = null,
    modifier: Modifier = Modifier,
) {
    BackHandler(enabled = visible, onBack = onDismiss)
    var confirmClear by remember { mutableStateOf(false) }
    AnimatedVisibility(
        visible = visible,
        modifier = modifier,
        enter = fadeIn(AppleMotion.floatSmooth(reducedMotion)),
        exit = fadeOut(AppleMotion.floatSnappy(reducedMotion)),
    ) {
        val scrimInteraction = remember { MutableInteractionSource() }
        val cardInteraction = remember { MutableInteractionSource() }
        val shape = RoundedCornerShape(Theme.Appearance.PanelRadius)
        val accent = Theme.Colors.Accent
        val track = Theme.Colors.Border.copy(alpha = if (Theme.isDark) 0.42f else 0.55f)
        val wash = if (Theme.isDark) Color(0xFF141822).copy(alpha = 0.36f) else Color(0xFFFAFAFA).copy(alpha = 0.52f)
        Box(
            Modifier.fillMaxSize()
                .background(Theme.Appearance.PanelScrim)
                .clickable(interactionSource = scrimInteraction, indication = null, onClick = onDismiss)
                .safeDrawingPadding()
                .padding(horizontal = Theme.Space.Large, vertical = Theme.Space.XLarge),
            contentAlignment = Alignment.Center,
        ) {
            CompositionLocalProvider(LocalGlassTuning provides appearance.glassTuningState(GlassArea.PANELS)) {
                AmbientGlassSurface(
                    Modifier.widthIn(max = 460.dp).fillMaxWidth()
                        .clickable(interactionSource = cardInteraction, indication = null) {},
                    shape = shape,
                    lightResponse = false,
                    style = CatalogGlassStyle.OSHIN_PANEL,
                    surfaceOverlay = { outline -> drawOutline(outline, wash) },
                ) {
                    Column(
                        Modifier.fillMaxWidth()
                            .heightIn(max = 620.dp)
                            .verticalScroll(rememberScrollState())
                            .padding(Theme.Space.XLarge),
                        verticalArrangement = Arrangement.spacedBy(Theme.Space.Large),
                    ) {
                        Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
                            Column(Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(2.dp)) {
                                AppText("个人观影报告", style = Theme.Type.PageTitle)
                                AppText(report.personaTitle, style = Theme.Type.Label, color = accent)
                            }
                            IconAction("关闭观影报告", Theme.IconPaths.Close, onDismiss)
                        }
                        AppText(report.personaSubtitle, style = Theme.Type.Caption, color = Theme.Colors.Secondary)

                        Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(Theme.Space.Small)) {
                            StatMetricCard("近 7 天时长", WatchStatsEngine.formatDurationZh(report.weeklySeconds), Modifier.weight(1f))
                            StatMetricCard("近 7 天活跃", "${report.weeklyActiveDays} 天", Modifier.weight(1f))
                            StatMetricCard("连续观影", "${report.currentStreakDays} 天", Modifier.weight(1f))
                        }

                        Column(verticalArrangement = Arrangement.spacedBy(Theme.Space.Small)) {
                            Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.SpaceBetween) {
                                AppText("近 7 天观看趋势", style = Theme.Type.Label)
                                AppText("累计 ${WatchStatsEngine.formatDurationZh(report.totalSeconds)}", style = Theme.Type.NumericCaption, color = Theme.Colors.Muted)
                            }
                            val maxMinutes = (report.last7Days.maxOfOrNull { it.minutes } ?: 0L).coerceAtLeast(15L)
                            Column(
                                Modifier.fillMaxWidth()
                                    .clip(RoundedCornerShape(18.dp))
                                    .background(Theme.Colors.Elevated.copy(alpha = if (Theme.isDark) 0.34f else 0.48f))
                                    .padding(horizontal = Theme.Space.Medium, vertical = Theme.Space.Medium),
                                verticalArrangement = Arrangement.spacedBy(Theme.Space.Small),
                            ) {
                                Canvas(Modifier.fillMaxWidth().height(92.dp)) {
                                    val count = report.last7Days.size.coerceAtLeast(1)
                                    val slotWidth = size.width / count
                                    val barWidth = (slotWidth * 0.44f).coerceIn(10.dp.toPx(), 24.dp.toPx())
                                    val radius = CornerRadius(6.dp.toPx(), 6.dp.toPx())
                                    report.last7Days.forEachIndexed { idx, point ->
                                        val cx = slotWidth * idx + slotWidth * 0.5f
                                        val left = cx - barWidth * 0.5f
                                        drawRoundRect(
                                            color = track,
                                            topLeft = Offset(left, 0f),
                                            size = Size(barWidth, size.height),
                                            cornerRadius = radius,
                                        )
                                        if (point.minutes > 0L) {
                                            val frac = (point.minutes.toFloat() / maxMinutes.toFloat()).coerceIn(0.08f, 1f)
                                            val barH = size.height * frac
                                            drawRoundRect(
                                                brush = Brush.verticalGradient(listOf(accent, accent.copy(alpha = 0.58f))),
                                                topLeft = Offset(left, size.height - barH),
                                                size = Size(barWidth, barH),
                                                cornerRadius = radius,
                                            )
                                        }
                                    }
                                }
                                Row(Modifier.fillMaxWidth()) {
                                    report.last7Days.forEach { point ->
                                        Column(Modifier.weight(1f), horizontalAlignment = Alignment.CenterHorizontally) {
                                            AppText(
                                                if (point.minutes > 0L) "${point.minutes}m" else "—",
                                                style = Theme.Type.NumericMicro,
                                                color = if (point.minutes > 0L) Theme.Colors.Text else Theme.Colors.Muted,
                                            )
                                            AppText(point.shortLabel, style = Theme.Type.Micro, color = Theme.Colors.Secondary)
                                        }
                                    }
                                }
                            }
                        }

                        if (report.favoriteGenres.isNotEmpty()) {
                            Column(verticalArrangement = Arrangement.spacedBy(Theme.Space.Small)) {
                                AppText("近 90 天偏爱类型", style = Theme.Type.Label)
                                report.favoriteGenres.forEach { item ->
                                    Column(verticalArrangement = Arrangement.spacedBy(4.dp)) {
                                        Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.SpaceBetween) {
                                            AppText(item.genre, style = Theme.Type.Caption, color = Theme.Colors.Text)
                                            AppText(
                                                "${WatchStatsEngine.formatDurationZh(item.seconds)} · ${(item.share * 100).toInt()}%",
                                                style = Theme.Type.NumericMicro,
                                                color = Theme.Colors.Secondary,
                                            )
                                        }
                                        Box(
                                            Modifier.fillMaxWidth().height(6.dp)
                                                .clip(RoundedCornerShape(Theme.Radius.Pill))
                                                .background(track),
                                        ) {
                                            Box(
                                                Modifier.fillMaxWidth(item.share.coerceIn(0.06f, 1f))
                                                    .fillMaxHeight()
                                                    .clip(RoundedCornerShape(Theme.Radius.Pill))
                                                    .background(accent),
                                            )
                                        }
                                    }
                                }
                            }
                        }

                        if (report.topMovies.isNotEmpty()) {
                            Column(verticalArrangement = Arrangement.spacedBy(Theme.Space.Small)) {
                                AppText("近 90 天最常观看", style = Theme.Type.Label)
                                report.topMovies.forEachIndexed { idx, item ->
                                    Row(
                                        Modifier.fillMaxWidth()
                                            .clip(RoundedCornerShape(14.dp))
                                            .background(Theme.Colors.Elevated.copy(alpha = if (Theme.isDark) 0.30f else 0.44f))
                                            .then(
                                                if (onOpenMovieId != null) Modifier.hapticClickable {
                                                    onDismiss()
                                                    onOpenMovieId(item.movieId)
                                                } else Modifier,
                                            )
                                            .padding(horizontal = Theme.Space.Medium, vertical = Theme.Space.Small),
                                        verticalAlignment = Alignment.CenterVertically,
                                        horizontalArrangement = Arrangement.spacedBy(Theme.Space.Small),
                                    ) {
                                        AppText("${idx + 1}", style = Theme.Type.NumericLabel, color = accent)
                                        AppText(item.title, style = Theme.Type.Caption, modifier = Modifier.weight(1f), maxLines = 1)
                                        AppText(WatchStatsEngine.formatDurationZh(item.seconds), style = Theme.Type.NumericMicro, color = Theme.Colors.Secondary)
                                    }
                                }
                            }
                        }
                        if (onClearStats != null && report.totalSeconds > 0L) {
                            ActionButton("清空观影统计", { confirmClear = true }, Modifier.fillMaxWidth(), primary = false)
                        }
                    }
                }
            }
        }
    }
    if (confirmClear && onClearStats != null) {
        GlassConfirmDialog(
            title = "清空观影统计？",
            body = "将清空本地累计观看时长、趋势图与偏爱类型数据，不影响观看历史与收藏。",
            confirmLabel = "确认清空",
            onDismiss = { confirmClear = false },
            onConfirm = {
                confirmClear = false
                onClearStats()
                onDismiss()
            },
        )
    }
}

@Composable
private fun StatMetricCard(label: String, value: String, modifier: Modifier = Modifier) {
    Column(
        modifier
            .clip(RoundedCornerShape(18.dp))
            .background(Theme.Colors.Elevated.copy(alpha = if (Theme.isDark) 0.36f else 0.50f))
            .padding(horizontal = Theme.Space.Small, vertical = Theme.Space.Medium),
        horizontalAlignment = Alignment.CenterHorizontally,
        verticalArrangement = Arrangement.spacedBy(4.dp),
    ) {
        AppText(value, style = Theme.Type.NumericCaption, color = Theme.Colors.Accent, maxLines = 2)
        AppText(label, style = Theme.Type.Micro, color = Theme.Colors.Secondary, maxLines = 1)
    }
}
