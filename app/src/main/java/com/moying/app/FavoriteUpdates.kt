package com.moying.app

import android.Manifest
import android.app.Notification
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.net.ConnectivityManager
import android.os.Build
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.withContext

internal const val ExtraOpenMovieId = "com.moying.app.OPEN_MOVIE_ID"
internal const val ExtraOpenMovieAutoPlay = "com.moying.app.OPEN_MOVIE_AUTO_PLAY"

internal data class SeriesTrackingBadge(
    val totalEpisodes: Int,
    val watchedEpisode: Int,
    val unwatchedCount: Int,
    val hasNewUpdate: Boolean,
    val label: String,
)

/**
 * 计算收藏剧集的追更状态文案：
 * 例如收藏共 18 集、看到第 15 集时展示「更新至第 18 集 · 还有 3 集未看」。
 */
internal fun computeSeriesTrackingBadge(
    movie: Movie,
    history: WatchHistory?,
    highestJournalEpisode: Int = 0,
    hasNewUpdate: Boolean = false,
): SeriesTrackingBadge? {
    val total = movie.episodeCount
    if (total <= 1) return null
    val furthest = maxOf(history?.episode ?: 0, highestJournalEpisode).coerceAtMost(total)
    val unwatched = if (furthest > 0) (total - furthest).coerceAtLeast(0) else total
    val label = when {
        hasNewUpdate && furthest > 0 && unwatched > 0 ->
            "更新至第 $total 集 · 还有 $unwatched 集未看"
        hasNewUpdate && furthest == 0 ->
            "更新至第 $total 集 · 有新集待看"
        furthest > 0 && unwatched > 0 ->
            "更新至第 $total 集 · 还有 $unwatched 集未看"
        hasNewUpdate ->
            "更新至第 $total 集 · 已追平"
        else -> return null
    }
    return SeriesTrackingBadge(
        totalEpisodes = total,
        watchedEpisode = furthest,
        unwatchedCount = unwatched,
        hasNewUpdate = hasNewUpdate,
        label = label,
    )
}

internal object SeriesUpdateNotifier {
    private const val ChannelId = "moying_series_updates"
    private const val NotificationId = 4108

    fun hasPermission(context: Context): Boolean {
        if (Build.VERSION.SDK_INT < Build.VERSION_CODES.TIRAMISU) return true
        return context.checkSelfPermission(Manifest.permission.POST_NOTIFICATIONS) == PackageManager.PERMISSION_GRANTED
    }

    fun notifyUpdates(
        context: Context,
        updatedMovies: List<Movie>,
        historyByMovieId: Map<String, WatchHistory>,
        highestEpisodeFor: (String) -> Int,
    ) {
        if (updatedMovies.isEmpty() || !hasPermission(context)) return
        val app = context.applicationContext
        val manager = app.getSystemService(NotificationManager::class.java) ?: return
        val channel = NotificationChannel(
            ChannelId,
            "追剧更新提醒",
            NotificationManager.IMPORTANCE_DEFAULT,
        ).apply {
            description = "收藏剧集更新新集数时推送本地通知"
        }
        manager.createNotificationChannel(channel)
        val first = updatedMovies.first()
        val badge = computeSeriesTrackingBadge(
            movie = first,
            history = historyByMovieId[first.id],
            highestJournalEpisode = highestEpisodeFor(first.id),
            hasNewUpdate = true,
        )
        val title = if (updatedMovies.size == 1) "追剧更新 · ${first.title}" else "有 ${updatedMovies.size} 部收藏剧集更新"
        val body = if (updatedMovies.size == 1) {
            badge?.label ?: "已更新至第 ${first.episodeCount} 集，点击立即续播"
        } else {
            val preview = updatedMovies.take(3).joinToString("、") { "《${it.title}》" }
            "$preview 等已更新，点击查看片库"
        }
        val intent = Intent(app, MainActivity::class.java).apply {
            addFlags(Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_SINGLE_TOP or Intent.FLAG_ACTIVITY_CLEAR_TOP)
            putExtra(ExtraOpenMovieId, first.id)
            putExtra(ExtraOpenMovieAutoPlay, true)
        }
        val flags = PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE
        val pending = PendingIntent.getActivity(app, NotificationId, intent, flags)
        val notification = Notification.Builder(app, ChannelId)
            .setSmallIcon(R.drawable.ic_launcher_monochrome)
            .setContentTitle(title)
            .setContentText(body)
            .setAutoCancel(true)
            .setContentIntent(pending)
            .build()
        runCatching { manager.notify(NotificationId, notification) }
    }
}

internal fun sameSeriesWithNewEpisodes(old: Movie, next: Movie): Boolean {
    if (old.id != next.id || old.recommendationTitleKey().first != next.recommendationTitleKey().first) return false
    if (old.year.isNotBlank() && next.year.isNotBlank() && old.year != next.year) return false
    return next.episodeCount > old.episodeCount
}

internal fun Context.hasUnmeteredConnection(): Boolean = runCatching {
    val cm = getSystemService(ConnectivityManager::class.java) ?: return false
    cm.activeNetwork != null && !cm.isActiveNetworkMetered
}.getOrDefault(false)

internal data class FavoriteCheck(
    val updated: List<String>,
    val checked: Int,
    val missed: Int,
    val updatedIds: List<String> = emptyList(),
) {
    val message: String get() = when {
        updated.isNotEmpty() -> "《${updated.first()}》" + (if (updated.size > 1) "等 ${updated.size} 部有新集" else "有新集")
        missed > 0 -> "已检查 $checked 部，$missed 部暂时无法确认"
        checked == 0 -> "仅支持仍在片源列表中的 CMS 收藏"
        else -> "已检查 $checked 部，暂无新集"
    }
}

/** 每站按 ID 小批查询，不切换当前片源，不探测播放地址。 */
internal suspend fun checkSeries(
    sources: List<TvBoxSource>, favorites: List<Movie>, automatic: Boolean, context: Context,
    accept: (TvBoxSource, Movie, org.json.JSONObject) -> Boolean,
): FavoriteCheck = withContext(Dispatchers.IO) {
    var checked = 0
    var missed = 0
    val changed = mutableListOf<String>()
    val changedIds = mutableListOf<String>()
    for (source in sources.filter { it.format == "cms" && it.id != "local" }.sortedByDescending { it.id.length }) {
        val prefix = "tvbox:${source.id}:"
        val targets = favorites.filter { it.id.startsWith(prefix) }.associateBy { it.id.removePrefix(prefix) }
            .filterKeys { it.matches(Regex("[a-zA-Z0-9_-]{1,80}")) }
        for (ids in targets.keys.chunked(12)) {
            currentCoroutineContext().ensureActive()
            if (automatic && !context.hasUnmeteredConnection()) return@withContext FavoriteCheck(changed, checked, missed, changedIds)
            try {
                val address = cmsRequestUrl(source.api, "detail", filters = mapOf("ids" to ids.joinToString(",")), omitTimeWindow = true)
                val rows = SourceImport.cmsDocument(SourceImport.download(address)).rows.associateBy { it.optString("vod_id") }
                for (id in ids) {
                    currentCoroutineContext().ensureActive()
                    val old = targets.getValue(id)
                    val row = rows[id]
                    val normalized = row?.let { SourceImport.normalizeMovie(it, old.id, old.category, old.sourceCredit, source) }
                    if (normalized == null) { missed++; continue }
                    if (accept(source, old, normalized)) {
                        changed += old.title
                        changedIds += old.id
                    }
                    checked++
                }
            } catch (cancel: CancellationException) { throw cancel }
            catch (_: Exception) { missed += ids.size }
        }
    }
    FavoriteCheck(changed, checked, missed, changedIds)
}
