package com.moying.app

import android.content.Context
import android.content.Intent
import android.graphics.Bitmap
import android.graphics.Canvas as AndroidCanvas
import android.graphics.LinearGradient
import android.graphics.Paint
import android.graphics.RadialGradient
import android.graphics.RectF
import android.graphics.Shader
import android.graphics.Typeface
import androidx.activity.compose.BackHandler
import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.background
import androidx.compose.foundation.border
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
import androidx.compose.ui.graphics.toArgb
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.unit.dp
import androidx.core.content.FileProvider
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import org.json.JSONArray
import org.json.JSONObject
import java.io.File
import java.io.FileOutputStream
import java.util.Calendar
import java.util.Locale

internal const val WATCH_STATS_STORE = "moying-watch-stats"
internal const val WatchStatsSummaryMinimumSeconds = 600L

/** 新用户累计观影不足 10 分钟时隐藏片库汇总卡，避免空数据打扰。 */
internal fun shouldShowWatchStatsSummary(totalSeconds: Long): Boolean =
    totalSeconds >= WatchStatsSummaryMinimumSeconds

internal enum class WatchReportRange(val label: String, val days: Int?) {
    DAYS_7("近 7 天", 7),
    DAYS_30("近 30 天", 30),
    ALL("近 90 天", null),
}

@Immutable
internal data class WatchReportScope(
    val range: WatchReportRange,
    val seconds: Long,
    val activeDays: Int,
    val favoriteGenres: List<GenreWatchStat>,
    val topMovies: List<MovieWatchStat>,
    val personaTitle: String,
    val personaSubtitle: String,
)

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
    val scopes: Map<WatchReportRange, WatchReportScope> = emptyMap(),
) {
    fun scopeFor(range: WatchReportRange): WatchReportScope = scopes[range] ?: WatchReportScope(
        range = range,
        seconds = if (range == WatchReportRange.DAYS_7) weeklySeconds else totalSeconds,
        activeDays = if (range == WatchReportRange.DAYS_7) weeklyActiveDays else totalActiveDays,
        favoriteGenres = favoriteGenres,
        topMovies = topMovies,
        personaTitle = personaTitle,
        personaSubtitle = personaSubtitle,
    )
}

/**
 * 纯 Kotlin 观影统计引擎（零网络依赖，完全支持 JVM 单元测试与备份恢复）：
 * 按日桶增量记录真实播放时长、偏好类型和影片热度，生成个人周度观影报告。
 */
internal object WatchStatsEngine {
    const val RetentionDays = 90 // Window of the original short report, independent of the annual archive.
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
        if (existing.seconds == 0L) {
            // Retain the current calendar year and two prior years, including leap days.
            val start = (dayKey.take(4).toInt() - 2).toString() + "-01-01"
            nextMap.keys.removeAll { it < start }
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
        val monthKeySet = recentDayKeys(nowMillis, 30).mapTo(hashSetOf()) { it.first }

        fun buildScope(range: WatchReportRange, allowedKeys: Set<String>?): WatchReportScope {
            var scopeSeconds = 0L
            var scopeActiveDays = 0
            val genreTotals = LinkedHashMap<String, Long>()
            val movieTotals = LinkedHashMap<String, Long>()
            buckets.values.forEach { bucket ->
                if (bucket.seconds <= 0L) return@forEach
                if (allowedKeys != null && bucket.dayKey !in allowedKeys) return@forEach
                scopeSeconds += bucket.seconds
                scopeActiveDays++
                bucket.genres.forEach { (g, sec) -> genreTotals[g] = (genreTotals[g] ?: 0L) + sec }
                bucket.movies.forEach { (id, sec) -> movieTotals[id] = (movieTotals[id] ?: 0L) + sec }
            }
            val totalGenreSec = genreTotals.values.sum().coerceAtLeast(1L)
            val favGenres = genreTotals.entries
                .sortedByDescending { it.value }
                .take(5)
                .map { (genre, sec) -> GenreWatchStat(genre, sec, (sec.toFloat() / totalGenreSec).coerceIn(0f, 1f)) }
            val movies = movieTotals.entries
                .sortedByDescending { it.value }
                .take(3)
                .mapNotNull { (id, sec) ->
                    val title = titleForMovie(id)?.takeIf { it.isNotBlank() } ?: return@mapNotNull null
                    MovieWatchStat(id, title, sec)
                }
            val (pTitle, pSub) = resolvePersona(scopeSeconds, scopeActiveDays, favGenres.firstOrNull()?.genre, range.label)
            return WatchReportScope(
                range = range,
                seconds = scopeSeconds,
                activeDays = scopeActiveDays,
                favoriteGenres = favGenres,
                topMovies = movies,
                personaTitle = pTitle,
                personaSubtitle = pSub,
            )
        }

        val scope7 = buildScope(WatchReportRange.DAYS_7, weekKeySet)
        val scope30 = buildScope(WatchReportRange.DAYS_30, monthKeySet)
        val scopeAll = buildScope(WatchReportRange.ALL, recentDayKeys(nowMillis, RetentionDays).mapTo(hashSetOf()) { it.first })

        // 计算连续观影天数（含今日或昨日起连续有记录的天数）。
        val streakDays = computeStreakDays(buckets, nowMillis)
        val last7Days = weekDays.map { (dayKey, shortLabel) ->
            val sec = buckets[dayKey]?.seconds ?: 0L
            DailyWatchPoint(dayKey, shortLabel, (sec + 29L) / 60L)
        }

        return WatchReport(
            weeklySeconds = scope7.seconds,
            totalSeconds = scopeAll.seconds,
            weeklyActiveDays = scope7.activeDays,
            totalActiveDays = scopeAll.activeDays,
            currentStreakDays = streakDays,
            favoriteGenres = scopeAll.favoriteGenres,
            last7Days = last7Days,
            topMovies = scopeAll.topMovies,
            personaTitle = scope7.personaTitle,
            personaSubtitle = scope7.personaSubtitle,
            scopes = mapOf(
                WatchReportRange.DAYS_7 to scope7,
                WatchReportRange.DAYS_30 to scope30,
                WatchReportRange.ALL to scopeAll,
            ),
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

    private fun resolvePersona(
        scopeSeconds: Long,
        scopeDays: Int,
        topGenre: String?,
        rangeLabel: String = "近 7 天",
    ): Pair<String, String> {
        val hours = scopeSeconds / 3600f
        return when {
            scopeSeconds < 60L -> "光影启程者" to "${rangeLabel}暂无观影记录，播放任意影片即可自动生成报告"
            topGenre != null && (topGenre.contains("科幻") || topGenre.contains("奇幻")) ->
                "星际造梦家" to "${rangeLabel}偏爱「$topGenre」，在银幕里探索另一个宇宙"
            topGenre != null && (topGenre.contains("悬疑") || topGenre.contains("犯罪") || topGenre.contains("惊悚")) ->
                "细节侦探" to "${rangeLabel}沉迷「$topGenre」，每一个伏笔都不放过"
            topGenre != null && (topGenre.contains("动漫") || topGenre.contains("动画") || topGenre.contains("番")) ->
                "次元追番党" to "${rangeLabel}沉浸「$topGenre」，热血与治愈全都要"
            topGenre != null && (topGenre.contains("喜剧") || topGenre.contains("爱情")) ->
                "轻松治愈派" to "${rangeLabel}偏爱「$topGenre」，好心情从一部好片开始"
            hours >= 10f || scopeDays >= 5 ->
                "银幕常驻影迷" to "${rangeLabel}活跃 $scopeDays 天，沉浸式追剧节奏拉满"
            else ->
                "光影鉴赏家" to if (topGenre != null) "${rangeLabel}最偏爱「$topGenre」题材" else "保持自己的观影节奏，好片值得慢慢看"
        }
    }

    /** 将观看秒数拆分为「主数值 + 单位」，确保窄屏指标卡大字等宽排版永不截断。 */
    fun splitDurationParts(seconds: Long): Pair<String, String> {
        val safe = seconds.coerceAtLeast(0L)
        if (safe in 1L..59L) return safe.toString() to "秒"
        if (safe >= 3_600L) {
            val hours = safe / 3600.0
            val formatted = String.format(Locale.US, "%.1f", hours).removeSuffix(".0")
            return formatted to "小时"
        }
        return (safe / 60L).toString() to "分钟"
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
        val priorDays = buckets.size
        buckets = WatchStatsEngine.recordDelta(buckets, movie, deltaSeconds, nowMillis)
        if (movie.id.isNotBlank() && movie.title.isNotBlank()) {
            titles[movie.id] = movie.title
            if (buckets.size < priorDays || (titles.size > 160 && buckets.size != priorDays)) {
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
    fun viewingDays(): List<DailyWatchBucket> = buckets.values.toList().takeLast(WatchStatsEngine.RetentionDays)

    @Synchronized
    fun annualSnapshot(): Pair<List<DailyWatchBucket>, Map<String, String>> =
        buckets.values.toList() to titles.toMap()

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

/** 片库历史页顶部紧凑观影摘要卡：带迷你 7 日柱状微图 Sparkline，一键展开完整多维度报告。 */
@Composable
internal fun WatchStatsSummaryCard(
    report: WatchReport,
    motion: ScrollGlassMotion,
    onOpenReport: () -> Unit,
) {
    val weekScope = report.scopeFor(WatchReportRange.DAYS_7)
    val accent = Theme.Colors.Accent
    val track = Theme.Colors.Border.copy(alpha = if (Theme.isDark) 0.42f else 0.52f)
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
                    "近 7 天观影 · ${WatchStatsEngine.formatDurationZh(weekScope.seconds)}",
                    style = Theme.Type.NumericLabel,
                    color = Theme.Colors.Text,
                    maxLines = 1,
                )
                val topGenre = weekScope.favoriteGenres.firstOrNull()?.genre
                val sub = buildList {
                    add("活跃 ${weekScope.activeDays} 天")
                    if (report.currentStreakDays >= 2) add("连续 ${report.currentStreakDays} 天")
                    if (topGenre != null) add("偏爱 $topGenre")
                }.joinToString(" · ")
                WallpaperText(sub, style = Theme.Type.Caption, color = Theme.Colors.Secondary, maxLines = 1)
            }
            // 迷你 7 日观影柱状 Sparkline
            val maxMin = (report.last7Days.maxOfOrNull { it.minutes } ?: 0L).coerceAtLeast(15L)
            Canvas(Modifier.width(52.dp).height(26.dp)) {
                val count = report.last7Days.size.coerceAtLeast(1)
                val slotW = size.width / count
                val barW = (slotW * 0.56f).coerceIn(3.dp.toPx(), 6.dp.toPx())
                val radius = CornerRadius(2.dp.toPx(), 2.dp.toPx())
                report.last7Days.forEachIndexed { idx, point ->
                    val left = slotW * idx + (slotW - barW) * 0.5f
                    if (point.minutes > 0L) {
                        val h = (size.height * (point.minutes.toFloat() / maxMin.toFloat())).coerceIn(4.dp.toPx(), size.height)
                        drawRoundRect(
                            color = if (idx == count - 1) accent else accent.copy(alpha = 0.65f),
                            topLeft = Offset(left, size.height - h),
                            size = Size(barW, h),
                            cornerRadius = radius,
                        )
                    } else {
                        val h = 3.dp.toPx()
                        drawRoundRect(
                            color = track,
                            topLeft = Offset(left, size.height - h),
                            size = Size(barW, h),
                            cornerRadius = radius,
                        )
                    }
                }
            }
            AppIcon(Theme.IconPaths.Chevron, Modifier.size(16.dp), tint = Theme.Colors.Accent)
        }
    }
}

/** 完整个人观影报告液态玻璃弹窗：支持近 7 天 / 近 30 天 / 近 90 天口径切换、分级数字排版与精美长图分享。 */
@Composable
internal fun WatchReportOverlay(
    visible: Boolean,
    report: WatchReport,
    appearance: AppAppearanceState,
    reducedMotion: Boolean,
    onDismiss: () -> Unit,
    onOpenMovieId: ((String) -> Unit)? = null,
    onClearStats: (() -> Unit)? = null,
    onAnnual: (() -> Unit)? = null,
    onNotice: ((String) -> Unit)? = null,
    modifier: Modifier = Modifier,
) {
    BackHandler(enabled = visible, onBack = onDismiss)
    var confirmClear by remember { mutableStateOf(false) }
    var selectedRange by remember(visible) { mutableStateOf(WatchReportRange.DAYS_7) }
    var sharingCard by remember { mutableStateOf(false) }
    val context = LocalContext.current
    val scope = rememberCoroutineScope()
    AnimatedVisibility(
        visible = visible,
        modifier = modifier,
        enter = ColorOs17Motion.scrimEnter(reducedMotion),
        exit = ColorOs17Motion.scrimExit(reducedMotion),
    ) {
        val activeScope = report.scopeFor(selectedRange)
        val (durationNumber, durationUnit) = WatchStatsEngine.splitDurationParts(activeScope.seconds)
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
                        .animateEnterExit(
                            enter = ColorOs17Motion.dialogCardEnter(reducedMotion),
                            exit = ColorOs17Motion.dialogCardExit(reducedMotion),
                        )
                        .clickable(interactionSource = cardInteraction, indication = null) {},
                    shape = shape,
                    lightResponse = false,
                    style = CatalogGlassStyle.OSHIN_PANEL,
                    surfaceOverlay = { outline -> drawOutline(outline, wash) },
                ) {
                    Column(
                        Modifier.fillMaxWidth()
                            .heightIn(max = 640.dp)
                            .verticalScroll(rememberScrollState())
                            .padding(Theme.Space.XLarge),
                        verticalArrangement = Arrangement.spacedBy(Theme.Space.Large),
                    ) {
                        Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
                            Column(Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(2.dp)) {
                                AppText("个人观影报告", style = Theme.Type.PageTitle)
                                AppText(activeScope.personaTitle, style = Theme.Type.Label, color = accent)
                            }
                            IconAction("关闭观影报告", Theme.IconPaths.Close, onDismiss)
                        }
                        if (onAnnual != null) AnnualReportLink(onAnnual)
                        // 口径明确分段切换：近 7 天 / 近 30 天 / 近 90 天
                        Row(
                            Modifier.fillMaxWidth()
                                .clip(RoundedCornerShape(Theme.Radius.Pill))
                                .background(Theme.Colors.Elevated.copy(alpha = if (Theme.isDark) 0.44f else 0.56f))
                                .padding(3.dp),
                            horizontalArrangement = Arrangement.spacedBy(3.dp),
                        ) {
                            WatchReportRange.entries.forEach { range ->
                                val active = selectedRange == range
                                Box(
                                    Modifier.weight(1f)
                                        .heightIn(min = 38.dp)
                                        .clip(RoundedCornerShape(Theme.Radius.Pill))
                                        .background(if (active) Theme.Colors.AccentSurface else Color.Transparent)
                                        .hapticClickable(pressScale = false) { selectedRange = range },
                                    contentAlignment = Alignment.Center,
                                ) {
                                    AppText(
                                        range.label,
                                        style = Theme.Type.Caption,
                                        color = if (active) accent else Theme.Colors.Secondary,
                                        maxLines = 1,
                                    )
                                }
                            }
                        }
                        AppText(activeScope.personaSubtitle, style = Theme.Type.Caption, color = Theme.Colors.Secondary)

                        Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(Theme.Space.Small)) {
                            StatMetricCard("${selectedRange.label}时长", durationNumber, durationUnit, Modifier.weight(1f))
                            StatMetricCard("${selectedRange.label}活跃", activeScope.activeDays.toString(), "天", Modifier.weight(1f))
                            StatMetricCard("连续打卡", report.currentStreakDays.toString(), "天", Modifier.weight(1f))
                        }

                        Column(verticalArrangement = Arrangement.spacedBy(Theme.Space.Small)) {
                            Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.SpaceBetween) {
                                AppText("近 7 天观看趋势", style = Theme.Type.Label)
                                AppText("近 90 天累计 ${WatchStatsEngine.formatDurationZh(report.totalSeconds)}", style = Theme.Type.NumericCaption, color = Theme.Colors.Muted)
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

                        if (activeScope.favoriteGenres.isNotEmpty()) {
                            Column(verticalArrangement = Arrangement.spacedBy(Theme.Space.Small)) {
                                AppText("${selectedRange.label}偏爱类型", style = Theme.Type.Label)
                                activeScope.favoriteGenres.forEach { item ->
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

                        if (activeScope.topMovies.isNotEmpty()) {
                            Column(verticalArrangement = Arrangement.spacedBy(Theme.Space.Small)) {
                                AppText("${selectedRange.label}最常观看", style = Theme.Type.Label)
                                activeScope.topMovies.forEachIndexed { idx, item ->
                                    Row(
                                        Modifier.fillMaxWidth()
                                            .heightIn(min = 44.dp)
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
                                        if (onOpenMovieId != null) {
                                            AppIcon(Theme.IconPaths.Chevron, Modifier.size(14.dp), tint = Theme.Colors.Muted)
                                        }
                                    }
                                }
                            }
                        }
                        if (report.totalSeconds > 0L) {
                            val accentArgb = accent.toArgb()
                            Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(Theme.Space.Small)) {
                                ActionButton(
                                    label = if (sharingCard) "生成中…" else "分享观影长图",
                                    onClick = {
                                        if (sharingCard) return@ActionButton
                                        sharingCard = true
                                        scope.launch {
                                            val ok = WatchReportCardRenderer.renderAndShare(
                                                context = context,
                                                report = report,
                                                range = selectedRange,
                                                accentArgb = accentArgb,
                                            )
                                            sharingCard = false
                                            if (!ok) onNotice?.invoke("生成分享长图失败")
                                        }
                                    },
                                    modifier = Modifier.weight(1f),
                                    primary = true,
                                    enabled = !sharingCard,
                                )
                                if (onClearStats != null) {
                                    ActionButton(
                                        label = "清空统计",
                                        onClick = { confirmClear = true },
                                        modifier = Modifier.weight(1f),
                                        primary = false,
                                        destructive = true,
                                    )
                                }
                            }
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
private fun StatMetricCard(label: String, value: String, unit: String, modifier: Modifier = Modifier) {
    Column(
        modifier
            .clip(RoundedCornerShape(18.dp))
            .background(Theme.Colors.Elevated.copy(alpha = if (Theme.isDark) 0.36f else 0.50f))
            .padding(horizontal = Theme.Space.Small, vertical = Theme.Space.Medium),
        horizontalAlignment = Alignment.CenterHorizontally,
        verticalArrangement = Arrangement.spacedBy(3.dp),
    ) {
        Row(
            verticalAlignment = Alignment.Bottom,
            horizontalArrangement = Arrangement.spacedBy(2.dp),
        ) {
            AppText(value, style = Theme.Type.Title.copy(fontFeatureSettings = "tnum"), color = Theme.Colors.Accent, maxLines = 1)
            AppText(unit, style = Theme.Type.Micro, color = Theme.Colors.Accent.copy(alpha = 0.85f), maxLines = 1, modifier = Modifier.padding(bottom = 2.dp))
        }
        AppText(label, style = Theme.Type.Micro, color = Theme.Colors.Secondary, maxLines = 1)
    }
}

/** Share only the supplied image and caption. Each chooser gets its own read-only file. */
internal suspend fun shareCardImage(
    context: Context, bitmap: Bitmap, prefix: String, description: String, chooserTitle: String,
): Boolean {
    val file = withContext(Dispatchers.IO) {
        runCatching {
            val dir = File(context.cacheDir, "shares").apply { mkdirs() }
            val expiry = System.currentTimeMillis() - 48 * 60 * 60 * 1000L
            dir.listFiles()?.filter { it.name.startsWith("$prefix-") && it.lastModified() < expiry }?.forEach { it.delete() }
            val outFile = File.createTempFile("$prefix-", ".png", dir)
            FileOutputStream(outFile).use { stream ->
                check(bitmap.compress(Bitmap.CompressFormat.PNG, 100, stream))
            }
            outFile
        }.getOrNull()
    } ?: return false
    return runCatching {
        val uri = FileProvider.getUriForFile(context, "${context.packageName}.fileprovider", file)
        val intent = Intent(Intent.ACTION_SEND).apply {
            type = "image/png"
            putExtra(Intent.EXTRA_STREAM, uri)
            putExtra(Intent.EXTRA_TEXT, description)
            addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION)
        }
        context.startActivity(Intent.createChooser(intent, chooserTitle).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK))
        true
    }.getOrDefault(false)
}

internal object WatchReportCardRenderer {
    suspend fun renderAndShare(
        context: Context,
        report: WatchReport,
        range: WatchReportRange,
        accentArgb: Int,
    ): Boolean {
        val bitmap = withContext(Dispatchers.Default) {
            runCatching { renderBitmap(report, range, accentArgb) }.getOrNull()
        } ?: return false
        return try {
            shareCardImage(context, bitmap, "moying-watch-report",
                "我的墨映观影报告 · ${report.scopeFor(range).personaTitle}", "分享个人观影报告")
        } finally { bitmap.recycle() }
    }

    internal fun renderBitmap(report: WatchReport, range: WatchReportRange, accentArgb: Int): Bitmap {
        val w = 1080
        val h = 1520
        val bmp = Bitmap.createBitmap(w, h, Bitmap.Config.ARGB_8888)
        val canvas = AndroidCanvas(bmp)
        val scope = report.scopeFor(range)

        // 1. 曜石墨韵暗底 + 主题强调光晕
        val bgPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
            shader = LinearGradient(0f, 0f, 0f, h.toFloat(), 0xFF0A0F1A.toInt(), 0xFF131B2E.toInt(), Shader.TileMode.CLAMP)
        }
        canvas.drawRect(0f, 0f, w.toFloat(), h.toFloat(), bgPaint)

        val glowColor = (0x44 shl 24) or (accentArgb and 0x00FFFFFF)
        val glowPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
            shader = RadialGradient(w * 0.82f, 220f, 560f, glowColor, 0x00000000, Shader.TileMode.CLAMP)
        }
        canvas.drawRect(0f, 0f, w.toFloat(), h.toFloat(), glowPaint)

        val cardFill = Paint(Paint.ANTI_ALIAS_FLAG).apply { color = 0x26FFFFFF }
        val cardStroke = Paint(Paint.ANTI_ALIAS_FLAG).apply {
            style = Paint.Style.STROKE
            strokeWidth = 2f
            color = 0x38FFFFFF
        }
        val titlePaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
            color = 0xFFF5F8FF.toInt()
            textSize = 60f
            typeface = Typeface.DEFAULT_BOLD
        }
        val accentPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
            color = accentArgb
            textSize = 36f
            typeface = Typeface.DEFAULT_BOLD
        }
        val subPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
            color = 0xB8DDE6F5.toInt()
            textSize = 30f
        }
        val labelPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
            color = 0xFFF5F8FF.toInt()
            textSize = 34f
            typeface = Typeface.DEFAULT_BOLD
        }
        val mutedPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
            color = 0x99C8D4E6.toInt()
            textSize = 26f
        }

        // 2. 顶部影票标题区
        canvas.drawText("MOYING · 个人观影报告", 72f, 118f, mutedPaint)
        canvas.drawText(scope.personaTitle, 72f, 198f, titlePaint)
        canvas.drawText("${range.label}统计口径", 72f, 250f, accentPaint)
        canvas.drawText(scope.personaSubtitle.take(30), 72f, 300f, subPaint)

        // 3. 三项核心分级大数字卡片
        val (durNum, durUnit) = WatchStatsEngine.splitDurationParts(scope.seconds)
        val metrics = listOf(
            Triple(durNum, durUnit, "${range.label}观影"),
            Triple(scope.activeDays.toString(), "天", "活跃天数"),
            Triple(report.currentStreakDays.toString(), "天", "连续打卡"),
        )
        val cardW = (w - 144f - 48f) / 3f
        val metricTop = 348f
        val metricBottom = 516f
        val bigNumPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
            color = accentArgb
            textSize = 56f
            typeface = Typeface.DEFAULT_BOLD
            textAlign = Paint.Align.CENTER
        }
        val centerMutedPaint = Paint(mutedPaint).apply { textAlign = Paint.Align.CENTER }
        metrics.forEachIndexed { idx, (num, unit, lbl) ->
            val left = 72f + idx * (cardW + 24f)
            val rect = RectF(left, metricTop, left + cardW, metricBottom)
            canvas.drawRoundRect(rect, 32f, 32f, cardFill)
            canvas.drawRoundRect(rect, 32f, 32f, cardStroke)
            val cx = rect.centerX()
            canvas.drawText("$num $unit", cx, metricTop + 88f, bigNumPaint)
            canvas.drawText(lbl, cx, metricTop + 138f, centerMutedPaint)
        }

        // 4. 近 7 天趋势柱状图
        val chartRect = RectF(72f, 558f, w - 72f, 860f)
        canvas.drawRoundRect(chartRect, 36f, 36f, cardFill)
        canvas.drawRoundRect(chartRect, 36f, 36f, cardStroke)
        canvas.drawText("近 7 天观影趋势", 108f, 618f, labelPaint)
        val barAreaLeft = 112f
        val barAreaRight = w - 112f
        val barBottom = 796f
        val barMaxH = 140f
        val maxMinutes = (report.last7Days.maxOfOrNull { it.minutes } ?: 0L).coerceAtLeast(15L)
        val trackPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply { color = 0x2EFFFFFF }
        val barPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply { color = accentArgb }
        val slotW = (barAreaRight - barAreaLeft) / report.last7Days.size.coerceAtLeast(1)
        val barW = 42f
        report.last7Days.forEachIndexed { idx, point ->
            val cx = barAreaLeft + slotW * idx + slotW * 0.5f
            canvas.drawRoundRect(RectF(cx - barW * 0.5f, barBottom - barMaxH, cx + barW * 0.5f, barBottom), 14f, 14f, trackPaint)
            if (point.minutes > 0L) {
                val barH = (barMaxH * (point.minutes.toFloat() / maxMinutes.toFloat())).coerceIn(18f, barMaxH)
                canvas.drawRoundRect(RectF(cx - barW * 0.5f, barBottom - barH, cx + barW * 0.5f, barBottom), 14f, 14f, barPaint)
            }
            canvas.drawText(point.shortLabel, cx, 836f, centerMutedPaint)
        }

        // 5. 偏爱类型 & 最常观看
        var cursorY = 928f
        if (scope.favoriteGenres.isNotEmpty()) {
            canvas.drawText("${range.label}偏爱类型", 72f, cursorY, labelPaint)
            cursorY += 46f
            scope.favoriteGenres.take(3).forEach { g ->
                canvas.drawText("${g.genre}  ·  ${WatchStatsEngine.formatDurationZh(g.seconds)} (${(g.share * 100).toInt()}%)", 72f, cursorY, subPaint)
                cursorY += 18f
                val trackRect = RectF(72f, cursorY, w - 72f, cursorY + 14f)
                canvas.drawRoundRect(trackRect, 7f, 7f, trackPaint)
                val fillW = (w - 144f) * g.share.coerceIn(0.06f, 1f)
                canvas.drawRoundRect(RectF(72f, cursorY, 72f + fillW, cursorY + 14f), 7f, 7f, barPaint)
                cursorY += 54f
            }
        }
        if (scope.topMovies.isNotEmpty()) {
            cursorY += 16f
            canvas.drawText("${range.label}最常观看", 72f, cursorY, labelPaint)
            cursorY += 48f
            scope.topMovies.take(3).forEachIndexed { idx, m ->
                canvas.drawText("${idx + 1}. ${m.title.take(22)}  ·  ${WatchStatsEngine.formatDurationZh(m.seconds)}", 72f, cursorY, subPaint)
                cursorY += 52f
            }
        }

        // 6. 底部品牌水印
        canvas.drawText("墨映 · 液态玻璃旗舰影院", 72f, h - 68f, mutedPaint)
        val rightMuted = Paint(mutedPaint).apply { textAlign = Paint.Align.RIGHT }
        canvas.drawText("累计观影 ${WatchStatsEngine.formatDurationZh(report.totalSeconds)}", w - 72f, h - 68f, rightMuted)
        return bmp
    }
}
