package com.moying.app

import android.app.PendingIntent
import android.appwidget.AppWidgetManager
import android.appwidget.AppWidgetProvider
import android.content.ComponentName
import android.content.Context
import android.content.Intent
import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.graphics.Canvas
import android.graphics.Paint
import android.graphics.PorterDuff
import android.graphics.PorterDuffXfermode
import android.graphics.RectF
import android.os.Build
import android.os.Bundle
import android.os.SystemClock
import android.util.SizeF
import android.view.View
import android.widget.RemoteViews
import okhttp3.OkHttpClient
import okhttp3.Request
import org.json.JSONArray
import org.json.JSONObject
import java.io.File
import java.util.concurrent.Executors
import java.util.concurrent.TimeUnit
import kotlin.math.roundToInt

internal data class ResumeWidgetState(
    val movieId: String,
    val title: String,
    val subtitle: String,
    val compactTag: String,
    val progressPercent: Int,
    val posterUrl: String,
    val hasHistory: Boolean,
)

/** 判断桌面小组件在给定高度下是否切换为 4×2 多剧封面墙模式。 */
internal fun resolveWidgetUsesExpandedLayout(minHeightDp: Int, recentCount: Int): Boolean =
    minHeightDp >= 118 && recentCount >= 2

/** 桌面小组件统一完播/续播文案生成：准确区分「本集已看完·续播下集」与「全剧已看完」。 */
internal fun formatWidgetResumeSubtitle(
    episode: Int,
    episodeCount: Int,
    positionMillis: Long,
    durationMillis: Long,
    display: HistoryDisplayState,
    hasNext: Boolean = episodeCount > episode,
): Pair<String, String> {
    val epLabel = if (episodeCount > 1) "第 $episode 集" else "正片"
    val fullSubtitle = buildString {
        append(epLabel)
        when {
            display.seriesFinished -> append(" · 已看完")
            display.episodeFinished && hasNext -> append("已看完 · 续播第 ${episode + 1} 集")
            display.episodeFinished -> append(" · 本集已看完")
            positionMillis > 0L -> {
                append(" · 已看 ")
                append(formatTime(positionMillis))
                if (durationMillis > positionMillis) {
                    append(" / ")
                    append(formatTime(durationMillis))
                }
            }
            else -> append(" · 点击继续播放")
        }
    }
    val pct = (display.visualProgress * 100f).roundToInt().coerceIn(0, 100)
    val shortTag = when {
        display.seriesFinished -> "已看完"
        display.episodeFinished && hasNext -> "续播第${episode + 1}集"
        display.episodeFinished -> "本集已完"
        episodeCount > 1 -> "第${episode}集 · ${pct}%"
        else -> "已看 ${pct}%"
    }
    return fullSubtitle to shortTag
}

/**
 * 原生轻量响应式桌面小组件（零 Jetpack Glance 依赖，包体增量极小）：
 * - 4×1 紧凑条：单部最近观看封面 + 进度条 + 36dp 显性播放圆钮，杜绝低高度裁切；
 * - 4×2 封面墙：展示最近 3 部在追剧横向封面墙，各自独立点击直达续播；
 * - Android 12+ 自动适配 Material You 系统动态取色，Android 8–11 自动响应日夜模式。
 */
internal object ResumeWidgetStateReader {
    fun readLatest(context: Context): ResumeWidgetState =
        readRecent(context, maxCount = 1).firstOrNull() ?: emptyState()

    fun readRecent(context: Context, maxCount: Int = 3): List<ResumeWidgetState> {
        val app = context.applicationContext
        val prefs = app.getSharedPreferences("moying_tvbox_v1", Context.MODE_PRIVATE)
        val progressPrefs = app.getSharedPreferences(PROGRESS_STORE, Context.MODE_PRIVATE)
        val historyArr = runCatching { JSONArray(prefs.getString("history", "[]")) }.getOrNull() ?: return emptyList()
        val watchedArr = runCatching { JSONArray(prefs.getString("watchedMovies", "[]")) }.getOrNull()
        val movieMap = LinkedHashMap<String, JSONObject>()
        if (watchedArr != null) {
            for (i in 0 until watchedArr.length()) {
                val row = watchedArr.optJSONObject(i) ?: continue
                val id = row.optString("id").trim()
                if (id.isNotEmpty()) movieMap[id] = row
            }
        }
        val progressMovieId = progressPrefs.getString("movieId", null)
        val progressBase = progressPrefs.getLong("base", -1L)

        val results = mutableListOf<ResumeWidgetState>()
        val seen = hashSetOf<String>()
        for (i in 0 until historyArr.length()) {
            if (results.size >= maxCount) break
            val head = historyArr.optJSONObject(i) ?: continue
            val movieId = head.optString("movieId").trim()
            if (movieId.isEmpty()) continue
            val movieRow = movieMap[movieId] ?: continue
            val title = movieRow.optString("title").trim()
            if (title.isBlank()) continue
            val poster = movieRow.optString("poster").trim()
            val episodeCount = movieRow.optInt("savedEpisodeCount", movieRow.optJSONArray("episodes")?.length() ?: 1).coerceAtLeast(1)

            val movie = Movie(movieId, title, movieRow.optString("category"), movieRow.optString("year"),
                movieRow.optString("region"), movieRow.optString("genres"), "", movieRow.optString("status"),
                poster, "", "", episodeCount, 0, director = movieRow.optString("director"), cast = movieRow.optString("cast"))
            if (!seen.add(movie.workKey())) continue
            var episode = head.optInt("episode", Playback.FirstEpisode)
            var position = head.optLong("position", 0L)
            var duration = head.optLong("duration", 0L)
            val watchedAt = head.optLong("watchedAt", 0L)
            if (progressMovieId == movieId && progressBase == watchedAt) {
                episode = progressPrefs.getInt("episode", episode)
                position = progressPrefs.getLong("position", position)
                duration = progressPrefs.getLong("duration", duration)
            }
            val routeId = if (progressMovieId == movieId && progressBase == watchedAt)
                progressPrefs.getString("route", null) else head.optString("routeId").ifBlank { null }
            val routes = SourceImport.readRoutes(movieRow)
            val rec = WatchHistory(movieId, episode, position, duration, watchedAt, routeId).withLabel(routes)
            episode = rec.displayEpisode
            val display = resolveHistoryDisplayState(
                rec,
                episodeCount,
            )
            val pct = (display.visualProgress * 100f).roundToInt().coerceIn(0, 100)
            val (subtitle, shortTag) = formatWidgetResumeSubtitle(
                episode, episodeCount, position, duration, display, nextMainEpisode(movie, routes, rec) != null,
            )
            results += ResumeWidgetState(
                movieId = movieId,
                title = title,
                subtitle = subtitle,
                compactTag = shortTag,
                progressPercent = pct,
                posterUrl = poster,
                hasHistory = true,
            )
        }
        return results
    }

    internal fun emptyState() = ResumeWidgetState(
        movieId = "",
        title = "墨映 · 最近观看",
        subtitle = "打开墨映观看影片后，这里将显示续播进度",
        compactTag = "待观看",
        progressPercent = 0,
        posterUrl = "",
        hasHistory = false,
    )
}

internal object ResumeWidgetUpdater {
    private val worker = Executors.newSingleThreadExecutor { task ->
        Thread(task, "Moying-ResumeWidget").apply { isDaemon = true }
    }
    private val http: OkHttpClient by lazy {
        OkHttpClient.Builder()
            .dns(MoyingHostsDns)
            .callTimeout(4, TimeUnit.SECONDS)
            .build()
    }
    @Volatile private var lastRefreshElapsed = 0L
    @Volatile private var lastMovieKey = ""

    fun refreshIfActive(context: Context, force: Boolean = false, movieKey: String = "") {
        val app = context.applicationContext
        val manager = AppWidgetManager.getInstance(app) ?: return
        val ids = runCatching {
            manager.getAppWidgetIds(ComponentName(app, ResumeAppWidgetProvider::class.java))
        }.getOrNull() ?: return
        if (ids.isEmpty()) return
        val now = SystemClock.elapsedRealtime()
        if (!force && movieKey == lastMovieKey && now - lastRefreshElapsed < 25_000L) return
        lastRefreshElapsed = now
        lastMovieKey = movieKey
        worker.execute {
            runCatching { pushUpdate(app, manager, ids) }
        }
    }

    internal fun pushUpdate(context: Context, manager: AppWidgetManager, widgetIds: IntArray) {
        val recent = ResumeWidgetStateReader.readRecent(context, maxCount = 3)
        val primary = recent.firstOrNull() ?: ResumeWidgetStateReader.emptyState()
        val bitmaps = recent.map { loadThumbnailBitmap(context, it.posterUrl) }
        val compactViews = buildCompactViews(context, primary, bitmaps.firstOrNull())
        val expandedViews = if (recent.size >= 2) buildExpandedViews(context, recent, bitmaps) else compactViews

        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.S) {
            val responsive = RemoteViews(
                mapOf(
                    SizeF(250f, 68f) to compactViews,
                    SizeF(250f, 124f) to expandedViews,
                ),
            )
            manager.updateAppWidget(widgetIds, responsive)
        } else {
            widgetIds.forEach { widgetId ->
                val minHeightDp = manager.getAppWidgetOptions(widgetId)
                    ?.getInt(AppWidgetManager.OPTION_APPWIDGET_MIN_HEIGHT, 0) ?: 0
                val selected = if (resolveWidgetUsesExpandedLayout(minHeightDp, recent.size)) expandedViews else compactViews
                manager.updateAppWidget(widgetId, selected)
            }
        }
    }

    private fun buildCompactViews(context: Context, state: ResumeWidgetState, posterBitmap: Bitmap?): RemoteViews {
        val views = RemoteViews(context.packageName, R.layout.widget_resume)
        views.setTextViewText(R.id.widget_title, state.title)
        views.setTextViewText(R.id.widget_subtitle, state.subtitle)
        views.setTextViewText(R.id.widget_badge, if (state.hasHistory) "墨映 · 继续观看" else "墨映")
        views.setProgressBar(R.id.widget_progress, 100, state.progressPercent, false)
        views.setViewVisibility(R.id.widget_progress, if (state.hasHistory) View.VISIBLE else View.GONE)
        views.setViewVisibility(R.id.widget_play_badge, if (state.hasHistory) View.VISIBLE else View.GONE)
        if (posterBitmap != null) {
            views.setImageViewBitmap(R.id.widget_poster, posterBitmap)
        } else {
            views.setImageViewResource(R.id.widget_poster, R.mipmap.ic_launcher_round)
        }
        views.setOnClickPendingIntent(R.id.widget_root, createMoviePendingIntent(context, state.movieId, state.hasHistory, 4201))
        return views
    }

    private fun buildExpandedViews(
        context: Context,
        recent: List<ResumeWidgetState>,
        bitmaps: List<Bitmap?>,
    ): RemoteViews {
        val views = RemoteViews(context.packageName, R.layout.widget_resume_expanded)
        views.setOnClickPendingIntent(R.id.widget_expanded_header, createMoviePendingIntent(context, "", false, 4200))
        val slotIds = intArrayOf(R.id.widget_slot_0, R.id.widget_slot_1, R.id.widget_slot_2)
        val posterIds = intArrayOf(R.id.widget_slot_poster_0, R.id.widget_slot_poster_1, R.id.widget_slot_poster_2)
        val titleIds = intArrayOf(R.id.widget_slot_title_0, R.id.widget_slot_title_1, R.id.widget_slot_title_2)
        val subIds = intArrayOf(R.id.widget_slot_sub_0, R.id.widget_slot_sub_1, R.id.widget_slot_sub_2)
        val progressIds = intArrayOf(R.id.widget_slot_progress_0, R.id.widget_slot_progress_1, R.id.widget_slot_progress_2)

        for (i in 0 until 3) {
            val item = recent.getOrNull(i)
            if (item == null) {
                views.setViewVisibility(slotIds[i], View.INVISIBLE)
                continue
            }
            views.setViewVisibility(slotIds[i], View.VISIBLE)
            views.setTextViewText(titleIds[i], item.title)
            views.setTextViewText(subIds[i], item.compactTag)
            views.setProgressBar(progressIds[i], 100, item.progressPercent, false)
            val bmp = bitmaps.getOrNull(i)
            if (bmp != null) {
                views.setImageViewBitmap(posterIds[i], bmp)
            } else {
                views.setImageViewResource(posterIds[i], R.mipmap.ic_launcher_round)
            }
            views.setOnClickPendingIntent(slotIds[i], createMoviePendingIntent(context, item.movieId, true, 4210 + i))
        }
        return views
    }

    private fun createMoviePendingIntent(context: Context, movieId: String, hasHistory: Boolean, requestCode: Int): PendingIntent {
        val launchIntent = Intent(context, MainActivity::class.java).apply {
            addFlags(Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_SINGLE_TOP or Intent.FLAG_ACTIVITY_CLEAR_TOP)
            if (hasHistory && movieId.isNotBlank()) {
                putExtra(ExtraOpenMovieId, movieId)
                putExtra(ExtraOpenMovieAutoPlay, true)
            }
        }
        val flags = PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE
        return PendingIntent.getActivity(context, requestCode, launchIntent, flags)
    }

    /** 严控 RemoteViews Bitmap 尺寸（<= 132x184）以防触发系统跨进程内存上限。 */
    private fun loadThumbnailBitmap(context: Context, url: String): Bitmap? {
        if (url.isBlank()) return null
        val bytes: ByteArray? = when {
            url.startsWith("http://", ignoreCase = true) || url.startsWith("https://", ignoreCase = true) -> {
                val cached = findCachedPosterFile(context, url)
                if (cached != null) runCatching { cached.readBytes() }.getOrNull()
                else runCatching {
                    val req = Request.Builder().url(url).header("User-Agent", "Mozilla/5.0").build()
                    http.newCall(req).execute().use { resp ->
                        if (!resp.isSuccessful) null else resp.body?.bytes()?.takeIf { it.size <= 3 * 1024 * 1024 }
                    }
                }.getOrNull()
            }
            else -> runCatching { context.assets.open(url).use { it.readBytes() } }.getOrNull()
        }
        if (bytes == null || bytes.isEmpty()) return null
        val opts = BitmapFactory.Options().apply { inJustDecodeBounds = true }
        BitmapFactory.decodeByteArray(bytes, 0, bytes.size, opts)
        if (opts.outWidth <= 0 || opts.outHeight <= 0) return null
        var sample = 1
        while (opts.outWidth / sample > 240 || opts.outHeight / sample > 340) sample *= 2
        val decodeOpts = BitmapFactory.Options().apply {
            inSampleSize = sample
            inPreferredConfig = Bitmap.Config.ARGB_8888
        }
        val raw = BitmapFactory.decodeByteArray(bytes, 0, bytes.size, decodeOpts) ?: return null
        val targetW = 132
        val targetH = 184
        val scaled = centerCropRounded(raw, targetW, targetH, 24f)
        if (scaled !== raw) raw.recycle()
        return scaled
    }

    private fun findCachedPosterFile(context: Context, url: String): File? {
        val dir = File(context.cacheDir, "posters")
        if (!dir.isDirectory) return null
        val key = SourceImport.hash(url)
        val exact = File(dir, "$key.img")
        return if (exact.isFile && exact.length() > 0L) exact else null
    }

    private fun centerCropRounded(src: Bitmap, width: Int, height: Int, radiusPx: Float): Bitmap {
        val out = Bitmap.createBitmap(width, height, Bitmap.Config.ARGB_8888)
        val canvas = Canvas(out)
        val paint = Paint(Paint.ANTI_ALIAS_FLAG or Paint.FILTER_BITMAP_FLAG)
        val rect = RectF(0f, 0f, width.toFloat(), height.toFloat())
        canvas.drawRoundRect(rect, radiusPx, radiusPx, paint)
        paint.xfermode = PorterDuffXfermode(PorterDuff.Mode.SRC_IN)
        val scale = maxOf(width.toFloat() / src.width, height.toFloat() / src.height)
        val drawW = (src.width * scale).roundToInt()
        val drawH = (src.height * scale).roundToInt()
        val left = (width - drawW) / 2f
        val top = (height - drawH) / 2f
        canvas.drawBitmap(src, null, RectF(left, top, left + drawW, top + drawH), paint)
        return out
    }
}

class ResumeAppWidgetProvider : AppWidgetProvider() {
    override fun onUpdate(context: Context, appWidgetManager: AppWidgetManager, appWidgetIds: IntArray) {
        val pending = goAsync()
        Thread({
            try {
                ResumeWidgetUpdater.pushUpdate(context.applicationContext, appWidgetManager, appWidgetIds)
            } finally {
                pending.finish()
            }
        }, "Moying-WidgetUpdate").start()
    }

    override fun onAppWidgetOptionsChanged(
        context: Context,
        appWidgetManager: AppWidgetManager,
        appWidgetId: Int,
        newOptions: Bundle?,
    ) {
        val pending = goAsync()
        Thread({
            try {
                ResumeWidgetUpdater.pushUpdate(context.applicationContext, appWidgetManager, intArrayOf(appWidgetId))
            } finally {
                pending.finish()
            }
        }, "Moying-WidgetResize").start()
    }
}
