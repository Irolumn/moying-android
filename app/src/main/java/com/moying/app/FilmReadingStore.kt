package com.moying.app

import android.content.Context
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import okhttp3.HttpUrl.Companion.toHttpUrlOrNull
import org.json.JSONArray
import org.json.JSONObject
import java.security.MessageDigest

internal data class FilmPage(val url: String, val title: String, val scrollY: Int)

private const val MaxRecentFilms = 48
private const val MaxPages = 16
private const val MaxBookmarks = 64
private const val MaxQueries = 12
private val subjectIdPattern = Regex("""\d{5,12}""")
private val privateRoute = Regex(
    """(?i)(?:^|[./#?&=;_-])(?:accounts?|passport|sso|sign[-_]?in|log[-_]?in|logout|register|oauth2?|auth|authorize|authorization|callback|captcha|password|payment|checkout)(?:[./#?&=;_-]|$)"""
)
private val privateQuery = Regex(
    """(?i)(?:^|[?&#;/\s])(?:[\w.-]*(?:token|secret|session|password|passwd|auth|signature|cookie)|api_?key|access_?key|code|sid|ticket|pwd|sign|key|credential)\s*="""
)

/** URL input is handled by navigation. Only ordinary keyword searches belong in the query list. */
internal fun filmSearchHistory(previous: List<String>, raw: String): List<String> {
    val query = raw.trim()
    if (query.length !in 1..160 || "://" in query || privateQuery.containsMatchIn(query) ||
        (!query.contains(' ') && '.' in query && "https://$query".toHttpUrlOrNull() != null)
    ) return previous
    return (listOf(query) + previous.filterNot { it.equals(query, ignoreCase = true) }).take(MaxQueries)
}

/** Do not persist credentials, login routes or signed links, even in explicit bookmarks. */
internal fun filmPage(url: String, title: String, scrollY: Int): FilmPage? {
    if (url.length > 2048) return null
    val parsed = url.trim().toHttpUrlOrNull() ?: return null
    if (parsed.username.isNotEmpty() || parsed.password.isNotEmpty()) return null
    val decoded = parsed.host + "/" + parsed.pathSegments.joinToString("/") +
        "?" + parsed.query.orEmpty() + "#" + parsed.fragment.orEmpty()
    if (privateRoute.containsMatchIn(decoded) || privateQuery.containsMatchIn(decoded)) return null
    val canonical = parsed.toString()
    if (canonical.length > 2048) return null
    val label = title.trim().takeIf {
        it.isNotEmpty() && "://" !in it && !privateQuery.containsMatchIn(it)
    } ?: parsed.host
    return FilmPage(canonical, label.take(120), scrollY.coerceAtLeast(0))
}

internal fun List<FilmPage>.withLatestVisit(page: FilmPage): List<FilmPage> =
    (listOf(page) + filterNot { it.url == page.url }).take(MaxPages)

private fun JSONArray?.readPages(limit: Int): List<FilmPage> {
    val array = this ?: return emptyList()
    return (0 until minOf(array.length(), limit)).mapNotNull { index ->
        val entry = array.optJSONObject(index) ?: return@mapNotNull null
        filmPage(entry.optString("url"), entry.optString("title"), entry.optInt("y"))
    }.distinctBy { it.url }
}

private fun List<FilmPage>.asPages() = JSONArray().also { array ->
    for (page in this) array.put(JSONObject().put("url", page.url).put("title", page.title).put("y", page.scrollY))
}

/** Recent reads can age out. Explicit bookmarks and manually selected subjects are independent. */
internal class FilmReadingStore(context: Context, workKey: String) {
    private val prefs = context.applicationContext.getSharedPreferences("moying-film-reading", Context.MODE_PRIVATE)
    private val key = MessageDigest.getInstance("SHA-256").digest(workKey.toByteArray()).joinToString("") {
        (it.toInt() and 255).toString(16).padStart(2, '0')
    }
    private val recentKey = "recent:$key"
    private val savedKey = "bookmarks:$key"
    private val subjectKey = "subject:$key"

    var history by mutableStateOf<List<FilmPage>>(emptyList())
        private set
    var bookmarks by mutableStateOf<List<FilmPage>>(emptyList())
        private set
    var searches by mutableStateOf<List<String>>(emptyList())
        private set
    var preferredSubjectId by mutableStateOf(prefs.getString(subjectKey, null)?.takeIf(subjectIdPattern::matches))
        private set

    init {
        val recent = runCatching { JSONObject(prefs.getString(recentKey, null) ?: "{}") }.getOrNull()
        history = recent?.optJSONArray("history").readPages(MaxPages)
        recent?.optJSONArray("queries")?.let { queries ->
            for (i in minOf(queries.length(), MaxQueries) - 1 downTo 0) {
                searches = filmSearchHistory(searches, queries.optString(i))
            }
        }
        bookmarks = runCatching { JSONArray(prefs.getString(savedKey, null) ?: "[]") }.getOrNull().readPages(MaxBookmarks)
    }

    private fun saveRecent() {
        val editor = prefs.edit()
        val keys = prefs.getString("recentKeys", "").orEmpty().split(',').filter { it.isNotEmpty() && it != key }
        if (history.isEmpty() && searches.isEmpty()) {
            editor.remove(recentKey).putString("recentKeys", keys.joinToString(","))
        } else {
            val updated = listOf(key) + keys
            for (old in updated.drop(MaxRecentFilms)) editor.remove("recent:$old")
            val recent = JSONObject().put("history", history.asPages()).put("queries", JSONArray(searches))
            editor.putString(recentKey, recent.toString())
                .putString("recentKeys", updated.take(MaxRecentFilms).joinToString(","))
        }
        editor.apply()
    }

    fun visit(url: String, title: String, scrollY: Int) {
        val page = filmPage(url, title, scrollY) ?: return
        if (history.firstOrNull() == page) return
        history = history.withLatestVisit(page)
        saveRecent()
        if (bookmarks.any { it.url == page.url && it.scrollY != page.scrollY }) {
            updateBookmarks(bookmarks.map { if (it.url == page.url) it.copy(scrollY = page.scrollY) else it })
        }
    }

    fun recordSearch(query: String) {
        val next = filmSearchHistory(searches, query)
        if (next == searches) return
        searches = next
        saveRecent()
    }

    fun clearHistory() {
        history = emptyList()
        searches = emptyList()
        saveRecent()
    }

    fun preferSubject(id: String?) {
        if (id != null && !subjectIdPattern.matches(id)) return
        preferredSubjectId = id
        prefs.edit().putString(subjectKey, id).apply()
    }

    fun isBookmarked(url: String): Boolean {
        val canonical = url.toHttpUrlOrNull()?.toString() ?: return false
        return bookmarks.any { it.url == canonical }
    }

    fun canBookmark(url: String): Boolean =
        filmPage(url, "", 0) != null && (bookmarks.size < MaxBookmarks || isBookmarked(url))

    fun toggleBookmark(url: String, title: String): Boolean {
        val page = filmPage(url, title, 0) ?: return false
        if (isBookmarked(page.url)) {
            removeBookmark(page.url)
            return false
        }
        if (bookmarks.size >= MaxBookmarks) return false
        val y = history.firstOrNull { it.url == page.url }?.scrollY ?: 0
        updateBookmarks(listOf(page.copy(scrollY = y)) + bookmarks)
        return true
    }

    fun removeBookmark(url: String) {
        val canonical = url.toHttpUrlOrNull()?.toString() ?: return
        updateBookmarks(bookmarks.filterNot { it.url == canonical })
    }

    private fun updateBookmarks(next: List<FilmPage>) {
        bookmarks = next
        val editor = prefs.edit()
        if (next.isEmpty()) editor.remove(savedKey) else editor.putString(savedKey, next.asPages().toString())
        editor.apply()
    }
}
