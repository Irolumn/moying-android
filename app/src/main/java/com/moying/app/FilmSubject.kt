package com.moying.app

import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.withContext
import okhttp3.Request
import java.io.IOException
import java.util.Locale
import java.util.concurrent.TimeUnit

internal data class FilmSubject(
    val id: String,
    val title: String,
    val year: String,
    val subtitle: String,
    val rating: String,
) {
    val url get() = buildDoubanSubjectUrl(id)
    val commentsUrl get() = url + "comments"
}

internal data class FilmMatches(val best: FilmSubject?, val choices: List<FilmSubject>)

private data class FilmCandidate(val subject: FilmSubject, val type: String, val aliases: List<String>)

private val numericId = Regex("""^\d{5,12}$""")
private val yearPattern = Regex("""(?<!\d)\d{4}(?!\d)""")
private val punctuation = Regex("""[\s·•:：\-—_.,，。!！?？'"]+""")
private fun normalized(text: String) = punctuation.replace(text.lowercase(Locale.ROOT), "")

private fun String?.fields(): Map<String, String> {
    val obj = this?.trim().orEmpty()
    if (!obj.startsWith('{') || !obj.endsWith('}')) return emptyMap()
    return parseJsonObjectMembers(obj.substring(1, obj.lastIndex))
}

private fun Map<String, String>.field(key: String) = get(key)?.trim()?.takeUnless { it == "null" }.orEmpty()

private fun Map<String, String>.aliases(): List<String> = buildList {
    add(field("original_title"))
    add(field("sub_title"))
    val aka = field("aka")
    if (aka.startsWith("[")) {
        var start = aka.indexOf('"')
        while (start >= 0) {
            val (value, next) = readJsonString(aka, start) ?: break
            add(value)
            start = aka.indexOf('"', next)
        }
    } else add(aka)
}.filter { it.isNotBlank() }.distinct()

private fun Map<String, String>.ratingText(): String {
    val rating = this["rating"].fields()
    if (rating["count"]?.toIntOrNull() == 0) return ""
    val value = rating.field("value").ifBlank { field("rate") }
    return value.takeIf { (it.toDoubleOrNull() ?: 0.0) in 0.1..10.0 }.orEmpty()
}

private fun candidates(json: String): List<FilmCandidate> {
    val raw = json.trim()
    val legacy = raw.startsWith('[')
    val items = if (legacy) raw else raw.fields()["subjects"].fields().field("items")
    val result = mutableListOf<FilmCandidate>()
    forEachTopLevelJsonObject(items) { body ->
        val entry = parseJsonObjectMembers(body)
        val target = if (legacy) entry else entry["target"].fields()
        val type = entry.field("target_type").ifBlank { target.field("type") }.lowercase(Locale.ROOT)
        if (type != "movie" && type != "tv" && !(legacy && type.isEmpty())) return@forEachTopLevelJsonObject
        val id = target.field("id").ifBlank { entry.field("target_id") }
        val title = target.field("title")
        if (!numericId.matches(id) || title.isBlank()) return@forEachTopLevelJsonObject
        val aliases = target.aliases()
        val subtitle = aliases.firstOrNull { it != title } ?: target.field("card_subtitle")
        val year = yearPattern.find(target.field("year"))?.value.orEmpty()
        result += FilmCandidate(FilmSubject(id, title, year, subtitle, target.ratingText()), type, aliases)
    }
    return result.distinctBy { it.subject.id }
}

private fun List<FilmCandidate>.match(title: String, year: String): FilmMatches {
    val name = normalized(cleanTitleForDouban(title))
    val date = yearPattern.find(year)?.value.orEmpty()
    val exact = filter { candidate ->
        name.isNotEmpty() && (normalized(candidate.subject.title) == name ||
            candidate.aliases.any { normalized(it) == name })
    }
    // 标题相似或同年不足以确认；同名翻拍没有年份时保留给用户选择。
    val best = when {
        date.isEmpty() -> exact.singleOrNull()
        else -> exact.filter { it.subject.year == date }.singleOrNull()
            ?: exact.singleOrNull()?.takeIf { it.subject.year.isEmpty() }
    }
    return FilmMatches(best?.subject, map { it.subject })
}

internal fun parseFilmMatches(json: String, title: String, year: String) = candidates(json).match(title, year)

internal fun parseDoubanSuggestBestSubjectId(json: String, targetTitle: String, targetYear: String = "") =
    parseFilmMatches(json, targetTitle, targetYear).best?.id

private val subjectClient by lazy {
    MoyingNetwork.sharedClient.newBuilder()
        .connectTimeout(4, TimeUnit.SECONDS)
        .readTimeout(5, TimeUnit.SECONDS)
        .callTimeout(7, TimeUnit.SECONDS)
        .build()
}

private fun fetchSubjectJson(path: String, referer: String): String {
    val request = Request.Builder()
        .url("https://m.douban.com/rexxar/api/v2/$path")
        .header("Referer", referer)
        .header("Accept", "application/json")
        .header("User-Agent", "Mozilla/5.0 (Linux; Android 14; Pixel 8) AppleWebKit/537.36 (KHTML, like Gecko) Chrome/126.0.0.0 Mobile Safari/537.36")
        .build()
    return try {
        subjectClient.newCall(request).execute().use {
            if (it.isSuccessful) it.peekBody(1024L * 1024L).string() else ""
        }
    } catch (_: IOException) {
        ""
    }
}

internal typealias FilmSubjectFetcher = suspend (title: String, year: String) -> FilmMatches

internal suspend fun findFilmSubjects(
    title: String,
    year: String,
    fetchJson: (path: String, referer: String) -> String = ::fetchSubjectJson,
): FilmMatches {
    val clean = cleanTitleForDouban(title)
    if (clean.isBlank()) return FilmMatches(null, emptyList())
    return withContext(Dispatchers.IO) {
        val query = encodeBrowserQuery(clean)
        val pool = candidates(fetchJson("search?q=$query&type=movie&start=0&count=5", buildDoubanSearchUrl(clean)))
        val initial = pool.match(clean, year)
        if (initial.best != null) return@withContext initial

        // 移动搜索并不总返回别名。仅为唯一同年的条目补查一次元数据，仍需精确匹配。
        val date = yearPattern.find(year)?.value ?: return@withContext initial
        val candidate = pool.singleOrNull { it.subject.year == date } ?: return@withContext initial
        val film = candidate.subject
        ensureActive()
        val type = candidate.type.ifBlank { "movie" }
        val extra = fetchJson("$type/${film.id}", film.url).fields()
        if (extra.field("id") != film.id) return@withContext initial
        val aliases = extra.aliases()
        val confirmed = candidate.copy(
            subject = film.copy(subtitle = aliases.firstOrNull() ?: film.subtitle),
            aliases = candidate.aliases + aliases,
        )
        pool.map { if (it == candidate) confirmed else it }.match(clean, year)
    }
}

private inline fun forEachTopLevelJsonObject(arrayJson: String, onObjectBody: (String) -> Unit) {
    val arrayEnd = findJsonContainerEnd(arrayJson, 0, '[', ']')
    if (arrayEnd <= 1) return
    var i = 1
    while (i < arrayEnd) {
        when (arrayJson[i]) {
            '{' -> {
                val objEnd = findJsonContainerEnd(arrayJson, i, '{', '}')
                if (objEnd < 0 || objEnd >= arrayEnd) return
                onObjectBody(arrayJson.substring(i + 1, objEnd))
                i = objEnd + 1
            }
            '"' -> {
                val (_, next) = readJsonString(arrayJson, i) ?: return
                i = next
            }
            '[' -> {
                val nestedEnd = findJsonContainerEnd(arrayJson, i, '[', ']')
                if (nestedEnd < 0) return
                i = nestedEnd + 1
            }
            else -> i++
        }
    }
}

private fun findJsonContainerEnd(s: String, startIndex: Int, openChar: Char, closeChar: Char): Int {
    if (startIndex < 0 || startIndex >= s.length || s[startIndex] != openChar) return -1
    var depth = 0
    var inStr = false
    var esc = false
    for (idx in startIndex until s.length) {
        val c = s[idx]
        if (inStr) {
            if (esc) esc = false
            else if (c == '\\') esc = true
            else if (c == '"') inStr = false
        } else {
            when (c) {
                '"' -> inStr = true
                openChar -> depth++
                closeChar -> {
                    depth--
                    if (depth == 0) return idx
                }
            }
        }
    }
    return -1
}

private fun parseJsonObjectMembers(body: String): Map<String, String> {
    val map = HashMap<String, String>()
    var i = 0
    val n = body.length
    while (i < n) {
        while (i < n && (body[i].isWhitespace() || body[i] == ',')) i++
        if (i >= n || body[i] != '"') break
        val (key, afterKey) = readJsonString(body, i) ?: break
        i = afterKey
        while (i < n && (body[i].isWhitespace() || body[i] == ':')) i++
        if (i >= n) break
        when (body[i]) {
            '"' -> {
                val (value, afterVal) = readJsonString(body, i) ?: break
                map[key] = value
                i = afterVal
            }
            '{' -> {
                val end = findJsonContainerEnd(body, i, '{', '}')
                if (end < 0) break
                map[key] = body.substring(i, end + 1)
                i = end + 1
            }
            '[' -> {
                val end = findJsonContainerEnd(body, i, '[', ']')
                if (end < 0) break
                map[key] = body.substring(i, end + 1)
                i = end + 1
            }
            else -> {
                val start = i
                while (i < n && body[i] != ',' && body[i] != '}') i++
                map[key] = body.substring(start, i).trim()
            }
        }
    }
    return map
}

private fun readJsonString(s: String, startQuote: Int): Pair<String, Int>? {
    if (startQuote >= s.length || s[startQuote] != '"') return null
    val sb = StringBuilder()
    var i = startQuote + 1
    val n = s.length
    while (i < n) {
        val c = s[i++]
        when (c) {
            '"' -> return sb.toString() to i
            '\\' -> {
                if (i >= n) return null
                when (val esc = s[i++]) {
                    '"', '\\', '/' -> sb.append(esc)
                    'n' -> sb.append('\n')
                    'r' -> sb.append('\r')
                    't' -> sb.append('\t')
                    'u' -> {
                        if (i + 4 <= n) {
                            val code = s.substring(i, i + 4).toIntOrNull(16)
                            if (code != null) {
                                sb.append(code.toChar())
                                i += 4
                            }
                        }
                    }
                    else -> sb.append(esc)
                }
            }
            else -> sb.append(c)
        }
    }
    return null
}
