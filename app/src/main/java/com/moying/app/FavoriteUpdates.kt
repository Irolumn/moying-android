package com.moying.app

import android.content.Context
import android.net.ConnectivityManager
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.withContext

internal fun sameSeriesWithNewEpisodes(old: Movie, next: Movie): Boolean {
    if (old.id != next.id || old.recommendationTitleKey().first != next.recommendationTitleKey().first) return false
    if (old.year.isNotBlank() && next.year.isNotBlank() && old.year != next.year) return false
    return next.episodeCount > old.episodeCount
}

internal fun Context.hasUnmeteredConnection(): Boolean = runCatching {
    val cm = getSystemService(ConnectivityManager::class.java) ?: return false
    cm.activeNetwork != null && !cm.isActiveNetworkMetered
}.getOrDefault(false)

internal data class FavoriteCheck(val updated: List<String>, val checked: Int, val missed: Int) {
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
    for (source in sources.filter { it.format == "cms" && it.id != "local" }.sortedByDescending { it.id.length }) {
        val prefix = "tvbox:${source.id}:"
        val targets = favorites.filter { it.id.startsWith(prefix) }.associateBy { it.id.removePrefix(prefix) }
            .filterKeys { it.matches(Regex("[a-zA-Z0-9_-]{1,80}")) }
        for (ids in targets.keys.chunked(12)) {
            currentCoroutineContext().ensureActive()
            if (automatic && !context.hasUnmeteredConnection()) return@withContext FavoriteCheck(changed, checked, missed)
            try {
                val address = cmsRequestUrl(source.api, "detail", filters = mapOf("ids" to ids.joinToString(",")), omitTimeWindow = true)
                val rows = SourceImport.cmsDocument(SourceImport.download(address)).rows.associateBy { it.optString("vod_id") }
                for (id in ids) {
                    currentCoroutineContext().ensureActive()
                    val old = targets.getValue(id)
                    val row = rows[id]
                    val normalized = row?.let { SourceImport.normalizeMovie(it, old.id, old.category, old.sourceCredit, source) }
                    if (normalized == null) { missed++; continue }
                    if (accept(source, old, normalized)) changed += old.title
                    checked++
                }
            } catch (cancel: CancellationException) { throw cancel }
            catch (_: Exception) { missed += ids.size }
        }
    }
    FavoriteCheck(changed, checked, missed)
}
