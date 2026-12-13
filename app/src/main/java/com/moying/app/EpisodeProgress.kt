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

// 线路之间集号可能对应不同内容。只有同影片、同线路、同集才恢复。
internal class EpisodeJournal(private val prefs: SharedPreferences) {
    private fun prefix(id: String) = "${id.length}:$id:"
    private fun key(id: String, route: String, number: Int) = prefix(id) + "$route:$number"

    fun read(id: String, route: String, number: Int) =
        EpisodeProgress.parse(prefs.getString(key(id, route, number), null))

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
            "${record.positionMillis}/${record.durationMillis}").apply()
    }

    fun remove(id: String?) {
        val edit = prefs.edit()
        if (id == null) edit.clear()
        else prefs.all.keys.filter { it.startsWith(prefix(id)) }.forEach { edit.remove(it) }
        edit.apply()
    }
}
