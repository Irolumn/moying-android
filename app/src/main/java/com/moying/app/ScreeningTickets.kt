package com.moying.app

import android.content.Context
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import org.json.JSONObject
import java.time.LocalDate

internal const val TICKET_STORE = "moying-screening-tickets"

internal enum class Impression(val label: String) {
    LINGER("意犹未尽"), REWATCH("值得重看"), VISUALS("画面绝美")
}

internal data class ScreeningTicket(
    val work: String, val number: Long, val title: String, val year: String, val genre: String,
    val poster: String, val backdrop: String, val date: LocalDate, val stamp: Impression? = null,
)

internal fun Movie.canIssueTicket(episode: Episode, route: PlaybackRoute): Boolean {
    if (id.isDeviceMovieId() || status.contains("直播") || category.contains("直播") ||
        title.isBlank() || episode.url.isBlank() || route.item(episode.number) != episode) return false
    val key = episode.transferKey(this, route.episodes.size == 1) ?: return false
    if (isOngoingStatus(status) && (episodeCount > 1 || category.contains("剧") || key.startsWith("ep:"))) return false
    if (episodeCount <= 1 && route.episodes.size == 1) return true
    // Do not infer completion from the last array position (some lists run backwards).
    if (!key.startsWith("ep:") || episode.publishedIndex() != episodeCount || episodeCount < 2) return false
    return route.episodes.count { it.transferKey(this, false) == key } == 1
}

/** Local souvenirs have an independent lifetime. Never copy streams, headers or device URIs. */
internal class ScreeningTickets(context: Context) {
    private val prefs = context.applicationContext.getSharedPreferences(TICKET_STORE, Context.MODE_PRIVATE)
    var items by mutableStateOf<Map<String, ScreeningTicket>>(emptyMap())
        private set
    var enabled by mutableStateOf(true)
        private set
    private var lastNumber = 0L

    init { reload() }

    fun reload() {
        val data = prefs.all
        enabled = data["enabled"] as? Boolean ?: true
        items = buildMap {
            for ((key, raw) in data) {
                if (!key.startsWith("film:") || raw !is String) continue
                val work = key.removePrefix("film:")
                val ticket = runCatching {
                    val obj = JSONObject(raw)
                    ScreeningTicket(work, obj.getLong("number"), obj.getString("title"),
                        obj.optString("year"), obj.optString("genre"), obj.optString("poster"),
                        obj.optString("backdrop"), LocalDate.parse(obj.getString("date")),
                        Impression.entries.find { it.name == obj.optString("stamp") })
                }.getOrNull() ?: continue
                put(work, ticket)
            }
        }
        lastNumber = maxOf(data["serial"] as? Long ?: 0L, items.values.maxOfOrNull { it.number } ?: 0L)
    }

    fun enable(value: Boolean) {
        enabled = value
        prefs.edit().putBoolean("enabled", value).apply()
    }

    /** Called only on a confirmed end event. A replay, second source or restarted Activity cannot reissue. */
    fun issue(movie: Movie, episode: Episode, route: PlaybackRoute): ScreeningTicket? {
        if (!enabled || !movie.canIssueTicket(episode, route)) return null
        val key = movie.workKey()
        if (key in items) return null
        val ticket = ScreeningTicket(key, ++lastNumber, movie.title, movie.year, movie.genres,
            movie.poster, movie.backdrop.takeUnless { it == movie.poster }.orEmpty(), LocalDate.now())
        save(ticket)
        return ticket
    }

    fun stamp(work: String, impression: Impression?) {
        val current = items[work] ?: return
        save(current.copy(stamp = impression))
    }

    private fun save(ticket: ScreeningTicket) {
        val json = with(ticket) {
            JSONObject().put("number", number).put("title", title).put("year", year).put("genre", genre)
                .put("poster", poster).put("backdrop", backdrop).put("date", date.toString())
                .put("stamp", stamp?.name.orEmpty())
        }
        prefs.edit().putLong("serial", lastNumber).putString("film:" + ticket.work, json.toString()).apply()
        items = items + (ticket.work to ticket)
    }

    fun remove(work: String) {
        prefs.edit().remove("film:$work").apply()
        items = items - work
    }

    fun clear() {
        prefs.edit().clear().putBoolean("enabled", enabled).putLong("serial", lastNumber).apply()
        items = emptyMap()
    }
}
