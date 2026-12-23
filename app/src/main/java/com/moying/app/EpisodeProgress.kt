package com.moying.app

import android.content.SharedPreferences

internal const val EPISODE_STORE = "moying-episode-progress"

internal data class EpisodeProgress(val position: Long, val duration: Long) {
    val fraction get() = if (duration <= 0) 0f else (position.toFloat() / duration).coerceIn(0f, 1f)
    val watched get() = duration > 0 && position > 0 &&
        (fraction >= .96f || duration - position <= minOf(30_000L, duration / 10))
    val resumeAt get() = if (watched) 0L else position

    companion object {
        fun parse(text: String?): EpisodeProgress? {
            val position = text?.substringBefore('/')?.toLongOrNull() ?: return null
            val duration = text.substringAfter('/', "").toLongOrNull() ?: return null
            return if (position > 0 && duration > 0) EpisodeProgress(position, duration) else null
        }
    }
}

/** 只读取一次进度快照。影片 ID 和线路都可包含冒号，使用原始长度前缀确定 ID 的边界。 */
internal fun highestEpisodesFromSnapshot(entries: Map<String, *>): Map<String, Int> {
    val result = hashMapOf<String, Int>()
    for ((key, raw) in entries) {
        val id = episodeMovieId(key) ?: continue
        val episode = key.substringAfterLast(':').toIntOrNull() ?: continue
        if (episode <= 0 || EpisodeProgress.parse(raw as? String) == null) continue
        if (episode > (result[id] ?: 0)) result[id] = episode
    }
    return result
}

private fun episodeMovieId(key: String): String? {
    val start = key.indexOf(':') + 1
    if (start <= 1) return null
    val length = key.substring(0, start - 1).toIntOrNull() ?: return null
    if (length !in 1..(key.length - start - 1)) return null
    val end = start + length
    return if (key[end] == ':' && key.lastIndexOf(':') > end) key.substring(start, end) else null
}

// 兼容旧格式。附加时间戳只用于比较各线路进度，删除和撤销与原记录使用相同的 ID 前缀。
internal class EpisodeJournal(private val prefs: SharedPreferences) {
    private fun prefix(id: String) = "${id.length}:$id:"
    private fun key(id: String, route: String, number: Int) = prefix(id) + "$route:$number"

    fun read(id: String, route: String, number: Int) =
        EpisodeProgress.parse(prefs.getString(key(id, route, number), null))

    fun savedAt(id: String, route: String, number: Int): Long =
        prefs.getString(key(id, route, number) + "@at", null)?.toLongOrNull() ?: 0L

    fun highestEpisodes(): Map<String, Int> = highestEpisodesFromSnapshot(prefs.all)

    /** 统计同一影片在任意线路下已触达的最高集号（用于自动追剧计算未看集数）。 */
    fun highestEpisode(id: String): Int {
        val head = prefix(id)
        var maxEp = 0
        for ((k, raw) in prefs.all) {
            if (!k.startsWith(head)) continue
            val ep = k.substringAfterLast(':').toIntOrNull() ?: continue
            if (EpisodeProgress.parse(raw as? String) != null && ep > maxEp) maxEp = ep
        }
        return maxEp
    }

    fun save(record: WatchHistory) {
        val route = record.routeId ?: return
        if (record.positionMillis <= 0 || record.durationMillis <= 0) return
        prefs.edit().putString(key(record.movieId, route, record.episode),
            "${record.positionMillis}/${record.durationMillis}")
            .putString(key(record.movieId, route, record.episode) + "@at", record.watchedAt.toString()).apply()
    }

    /** 删除时仅保留本次涉及的进度，撤销时让新写入的记录优先。 */
    fun takeProgress(ids: Set<String>): Map<String, String> {
        val removed = mutableMapOf<String, String>()
        val edit = prefs.edit()
        for ((key, value) in prefs.all) {
            if (value is String && episodeMovieId(key) in ids) {
                removed[key] = value
                edit.remove(key)
            }
        }
        edit.apply()
        return removed
    }

    fun restoreProgress(removed: Map<String, String>) {
        val edit = prefs.edit()
        for ((key, value) in removed) if (!prefs.contains(key)) edit.putString(key, value)
        edit.apply()
    }

    fun remove(id: String?) {
        val edit = prefs.edit()
        if (id == null) edit.clear()
        else prefs.all.keys.filter { it.startsWith(prefix(id)) }.forEach { edit.remove(it) }
        edit.apply()
    }
}
