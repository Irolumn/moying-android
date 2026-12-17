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
import android.os.SystemClock
import android.view.View
import android.widget.RemoteViews
import okhttp3.OkHttpClient
import okhttp3.Request
import org.json.JSONArray
import java.io.File
import java.util.concurrent.Executors
import java.util.concurrent.TimeUnit
import kotlin.math.roundToInt

internal data class ResumeWidgetState(
    val movieId: String,
    val title: String,
    val subtitle: String,
    val progressPercent: Int,
    val posterUrl: String,
    val hasHistory: Boolean,
)

/**
 * 原生轻量桌面小组件（零 Jetpack Glance 依赖，包体增量 < 15 KB）：
 * 直接读取持久化最近观看记录 + 增量进度，在桌面展示封面、标题与续播进度条，点击直达续播。
 */
internal object ResumeWidgetStateReader {
    fun readLatest(context: Context): ResumeWidgetState {
        val app = context.applicationContext
        val prefs = app.getSharedPreferences("moying_tvbox_v1", Context.MODE_PRIVATE)
        val progressPrefs = app.getSharedPreferences(PROGRESS_STORE, Context.MODE_PRIVATE)
        val historyArr = runCatching { JSONArray(prefs.getString("history", "[]")) }.getOrNull()
        val head = historyArr?.optJSONObject(0) ?: return emptyState()
        val movieId = head.optString("movieId").trim()
        if (movieId.isEmpty()) return emptyState()

        var episode = head.optInt("episode", Playback.FirstEpisode)
        var position = head.optLong("position", 0L)
        var duration = head.optLong("duration", 0L)
        val watchedAt = head.optLong("watchedAt", 0L)
        if (progressPrefs.getString("movieId", null) == movieId &&
            progressPrefs.getLong("base", -1L) == watchedAt
        ) {
            episode = progressPrefs.getInt("episode", episode)
            position = progressPrefs.getLong("position", position)
            duration = progressPrefs.getLong("duration", duration)
        }

        val watchedArr = runCatching { JSONArray(prefs.getString("watchedMovies", "[]")) }.getOrNull()
        var title = ""
        var poster = ""
        var episodeCount = 1
        if (watchedArr != null) {
            for (i in 0 until watchedArr.length()) {
                val row = watchedArr.optJSONObject(i) ?: continue
                if (row.optString("id") == movieId) {
                    title = row.optString("title").trim()
                    poster = row.optString("poster").trim()
                    episodeCount = row.optJSONArray("episodes")?.length()?.coerceAtLeast(1) ?: 1
                    break
                }
            }
        }
        if (title.isBlank()) return emptyState()

        val epLabel = if (episodeCount > 1) "第 $episode 集" else "正片"
        val display = resolveHistoryDisplayState(
            WatchHistory(movieId, episode, position, duration, watchedAt),
            episodeCount,
        )
        val pct = (display.visualProgress * 100f).roundToInt().coerceIn(0, 100)
        val subtitle = buildString {
            append(epLabel)
            when {
                display.seriesFinished -> append(" · 已看完")
                display.episodeFinished -> append(" · 本集已看完")
                position > 0L -> {
                    append(" · 已看 ")
                    append(formatTime(position))
                    if (duration > position) {
                        append(" / ")
                        append(formatTime(duration))
                    }
                }
                else -> append(" · 点击继续播放")
            }
        }
        return ResumeWidgetState(
            movieId = movieId,
            title = title,
            subtitle = subtitle,
            progressPercent = pct,
            posterUrl = poster,
            hasHistory = true,
        )
    }

    private fun emptyState() = ResumeWidgetState(
        movieId = "",
        title = "墨映 · 最近观看",
        subtitle = "打开墨映观看影片后，这里将显示续播进度",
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
        val state = ResumeWidgetStateReader.readLatest(context)
        val posterBitmap = loadThumbnailBitmap(context, state.posterUrl)
        val views = RemoteViews(context.packageName, R.layout.widget_resume)
        views.setTextViewText(R.id.widget_title, state.title)
        views.setTextViewText(R.id.widget_subtitle, state.subtitle)
        views.setTextViewText(R.id.widget_badge, if (state.hasHistory) "墨映 · 继续观看" else "墨映")
        views.setProgressBar(R.id.widget_progress, 100, state.progressPercent, false)
        views.setViewVisibility(R.id.widget_progress, if (state.hasHistory) View.VISIBLE else View.GONE)
        views.setViewVisibility(R.id.widget_play_badge, if (state.hasHistory) View.VISIBLE else View.GONE)
        if (posterBitmap != null) {
            views.setImageViewBitmap(R.id.widget_poster, posterBitmap)
            views.setViewVisibility(R.id.widget_poster, View.VISIBLE)
        } else {
            views.setImageViewResource(R.id.widget_poster, R.mipmap.ic_launcher_round)
            views.setViewVisibility(R.id.widget_poster, View.VISIBLE)
        }
        val launchIntent = Intent(context, MainActivity::class.java).apply {
            addFlags(Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_SINGLE_TOP or Intent.FLAG_ACTIVITY_CLEAR_TOP)
            if (state.hasHistory) {
                putExtra(ExtraOpenMovieId, state.movieId)
                putExtra(ExtraOpenMovieAutoPlay, true)
            }
        }
        val flags = PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE
        val pending = PendingIntent.getActivity(context, 4201, launchIntent, flags)
        views.setOnClickPendingIntent(R.id.widget_root, pending)
        manager.updateAppWidget(widgetIds, views)
    }

    /** 严控 RemoteViews Bitmap 尺寸（<= 160x220）以防触发系统跨进程内存上限。 */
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
}
