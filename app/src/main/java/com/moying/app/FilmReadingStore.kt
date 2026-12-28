package com.moying.app

import android.content.Context
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import okhttp3.HttpUrl.Companion.toHttpUrlOrNull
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

private fun escapeReadingJson(raw: String): String = buildString(raw.length + 2) {
    append('"')
    for (ch in raw) {
        when (ch) {
            '"' -> append("\\\"")
            '\\' -> append("\\\\")
            '\b' -> append("\\b")
            '\u000C' -> append("\\f")
            '\n' -> append("\\n")
            '\r' -> append("\\r")
            '\t' -> append("\\t")
            else -> if (ch.code < 0x20) {
                append("\\u")
                append(ch.code.toString(16).padStart(4, '0'))
            } else append(ch)
        }
    }
    append('"')
}

private fun List<FilmPage>.encodePagesJson(): String =
    joinToString(separator = ",", prefix = "[", postfix = "]") { page ->
        """{"url":${escapeReadingJson(page.url)},"title":${escapeReadingJson(page.title)},"y":${page.scrollY}}"""
    }

private fun List<String>.encodeStringsJson(): String =
    joinToString(separator = ",", prefix = "[", postfix = "]") { escapeReadingJson(it) }

private fun encodeRecentReadingJson(history: List<FilmPage>, searches: List<String>): String =
    """{"history":${history.encodePagesJson()},"queries":${searches.encodeStringsJson()}}"""

private class ReadingJsonScanner(private val src: String) {
    var index = 0
        private set

    fun skipWs() {
        while (index < src.length && src[index].isWhitespace()) index++
    }

    fun peek(): Char? {
        skipWs()
        return if (index < src.length) src[index] else null
    }

    fun consume(expected: Char): Boolean {
        skipWs()
        if (index < src.length && src[index] == expected) {
            index++
            return true
        }
        return false
    }

    fun readString(): String? {
        skipWs()
        if (index >= src.length || src[index] != '"') return null
        index++
        val sb = StringBuilder()
        while (index < src.length) {
            val c = src[index++]
            when (c) {
                '"' -> return sb.toString()
                '\\' -> {
                    if (index >= src.length) return null
                    when (val esc = src[index++]) {
                        '"', '\\', '/' -> sb.append(esc)
                        'b' -> sb.append('\b')
                        'f' -> sb.append('\u000C')
                        'n' -> sb.append('\n')
                        'r' -> sb.append('\r')
                        't' -> sb.append('\t')
                        'u' -> {
                            if (index + 4 > src.length) return null
                            val code = src.substring(index, index + 4).toIntOrNull(16) ?: return null
                            sb.append(code.toChar())
                            index += 4
                        }
                        else -> sb.append(esc)
                    }
                }
                else -> sb.append(c)
            }
        }
        return null
    }

    fun readIntOrNull(): Int? {
        skipWs()
        val start = index
        if (index < src.length && src[index] == '-') index++
        while (index < src.length && src[index].isDigit()) index++
        if (index == start) return null
        return src.substring(start, index).toIntOrNull()
    }

    fun skipValue(): Boolean {
        when (peek()) {
            '"' -> return readString() != null
            '{' -> {
                consume('{')
                if (consume('}')) return true
                while (true) {
                    if (readString() == null || !consume(':') || !skipValue()) return false
                    if (consume('}')) return true
                    if (!consume(',')) return false
                }
            }
            '[' -> {
                consume('[')
                if (consume(']')) return true
                while (true) {
                    if (!skipValue()) return false
                    if (consume(']')) return true
                    if (!consume(',')) return false
                }
            }
            null -> return false
            else -> {
                val start = index
                while (index < src.length && src[index] !in setOf(',', '}', ']') && !src[index].isWhitespace()) index++
                return index > start
            }
        }
    }
}

private fun ReadingJsonScanner.readPageArray(limit: Int): List<FilmPage> {
    if (!consume('[')) return emptyList()
    val result = mutableListOf<FilmPage>()
    if (consume(']')) return result
    while (true) {
        if (consume('{')) {
            var url = ""
            var title = ""
            var y = 0
            if (!consume('}')) {
                while (true) {
                    val key = readString() ?: return result.distinctBy { it.url }
                    if (!consume(':')) return result.distinctBy { it.url }
                    when (key) {
                        "url" -> url = readString().orEmpty()
                        "title" -> title = readString().orEmpty()
                        "y" -> y = readIntOrNull() ?: run { skipValue(); 0 }
                        else -> if (!skipValue()) return result.distinctBy { it.url }
                    }
                    if (consume('}')) break
                    if (!consume(',')) return result.distinctBy { it.url }
                }
            }
            if (result.size < limit) {
                filmPage(url, title, y)?.let(result::add)
            }
        } else if (!skipValue()) {
            break
        }
        if (consume(']')) break
        if (!consume(',')) break
    }
    return result.distinctBy { it.url }
}

private fun ReadingJsonScanner.readStringArray(limit: Int): List<String> {
    if (!consume('[')) return emptyList()
    val result = mutableListOf<String>()
    if (consume(']')) return result
    while (true) {
        val value = readString()
        if (value != null) {
            if (result.size < limit) result += value
        } else if (!skipValue()) {
            break
        }
        if (consume(']')) break
        if (!consume(',')) break
    }
    return result
}

private fun decodeFilmPagesJson(raw: String?, limit: Int): List<FilmPage> {
    val text = raw?.trim().orEmpty()
    if (text.isEmpty()) return emptyList()
    return ReadingJsonScanner(text).readPageArray(limit)
}

private fun decodeRecentReadingJson(raw: String?): Pair<List<FilmPage>, List<String>> {
    val text = raw?.trim().orEmpty()
    if (text.isEmpty()) return emptyList<FilmPage>() to emptyList()
    val scanner = ReadingJsonScanner(text)
    if (!scanner.consume('{')) return emptyList<FilmPage>() to emptyList()
    var history = emptyList<FilmPage>()
    var queries = emptyList<String>()
    if (scanner.consume('}')) return history to queries
    while (true) {
        val key = scanner.readString() ?: break
        if (!scanner.consume(':')) break
        when (key) {
            "history" -> history = scanner.readPageArray(MaxPages)
            "queries" -> queries = scanner.readStringArray(MaxQueries)
            else -> if (!scanner.skipValue()) break
        }
        if (scanner.consume('}')) break
        if (!scanner.consume(',')) break
    }
    return history to queries
}

internal fun String.isDeviceWorkKey(): Boolean = isDeviceMovieId() || startsWith("source:device:")

internal interface FilmReadingStorage {
    fun getString(key: String): String?
    fun edit(block: Editor.() -> Unit)

    interface Editor {
        fun putString(key: String, value: String?)
        fun remove(key: String)
    }
}

private class SharedPrefsFilmReadingStorage(context: Context) : FilmReadingStorage {
    private val prefs = context.applicationContext.getSharedPreferences("moying-film-reading", Context.MODE_PRIVATE)

    override fun getString(key: String): String? = prefs.getString(key, null)

    override fun edit(block: FilmReadingStorage.Editor.() -> Unit) {
        val editor = prefs.edit()
        object : FilmReadingStorage.Editor {
            override fun putString(key: String, value: String?) {
                editor.putString(key, value)
            }

            override fun remove(key: String) {
                editor.remove(key)
            }
        }.block()
        editor.apply()
    }
}

/** Recent reads can age out. Explicit bookmarks and manually selected subjects are independent. */
internal class FilmReadingStore internal constructor(
    workKey: String,
    storage: FilmReadingStorage?,
    val ephemeral: Boolean = workKey.isDeviceWorkKey() || storage == null,
) {
    constructor(
        context: Context,
        workKey: String,
        ephemeral: Boolean = workKey.isDeviceWorkKey(),
    ) : this(
        workKey = workKey,
        storage = if (ephemeral) null else SharedPrefsFilmReadingStorage(context),
        ephemeral = ephemeral,
    )

    // 本机临时媒体遵循 DeviceMedia 约定：仅保留本次会话内存态，绝不向本地偏好持久化文件名或阅读记录。
    private val prefs: FilmReadingStorage? = if (ephemeral) null else storage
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
    var preferredSubjectId by mutableStateOf(prefs?.getString(subjectKey)?.takeIf(subjectIdPattern::matches))
        private set

    init {
        val backing = prefs
        if (backing != null) {
            val (savedHistory, savedQueries) = decodeRecentReadingJson(backing.getString(recentKey))
            history = savedHistory
            for (i in savedQueries.lastIndex downTo 0) {
                searches = filmSearchHistory(searches, savedQueries[i])
            }
            bookmarks = decodeFilmPagesJson(backing.getString(savedKey), MaxBookmarks)
        }
    }

    private fun saveRecent() {
        val backing = prefs ?: return
        val keys = backing.getString("recentKeys").orEmpty().split(',').filter { it.isNotEmpty() && it != key }
        backing.edit {
            if (history.isEmpty() && searches.isEmpty()) {
                remove(recentKey)
                putString("recentKeys", keys.joinToString(","))
            } else {
                val updated = listOf(key) + keys
                for (old in updated.drop(MaxRecentFilms)) remove("recent:$old")
                putString(recentKey, encodeRecentReadingJson(history, searches))
                putString("recentKeys", updated.take(MaxRecentFilms).joinToString(","))
            }
        }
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
        prefs?.edit { putString(subjectKey, id) }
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
        prefs?.edit {
            if (next.isEmpty()) remove(savedKey) else putString(savedKey, next.encodePagesJson())
        }
    }
}
