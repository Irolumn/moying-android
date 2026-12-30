package com.moying.app

import android.os.Build
import java.text.Normalizer

private val episodeSuffix = Regex("""(?i)(?:第\s*([0-9零一二两三四五六七八九十百]+)\s*[集话期]|(?:ep|e)\s*(\d+))\s*$""")
private val seasonSuffix = Regex("""(?i)(?:第\s*([0-9一二两三四五六七八九十]+)\s*[季部]|(?:season|s)\s*(\d{1,2})|(?<=[\u3400-\u9fff])([1-9]\d?))$""")
private val versionSuffix = Regex("""[（(【\s]*(普通话|国语|粤语|沪语|四川话|日语|韩语|英语|原声)(?:版)?[】)）\s]*$""")
private val titleInBrackets = Regex("""《([^《》\r\n]{1,64})》""")
private val tag = Regex("""[#＃]([^#＃\s，。！!]{1,35})""")
private val shareMarker = Regex("""(?i)https?://|www\.|复制.{0,10}打开|分享给你|抖音|小红书|[《》#＃\r\n]""")
private val nicknames = mapOf("甄传" to "甄嬛传", "庆余" to "庆余年", "琅榜" to "琅琊榜", "大明1566" to "大明王朝1566")
private val latinQuery = Regex("[a-z]{2,24}[0-9]*")

internal fun String.withoutAudioSuffix(): String {
    val suffix = versionSuffix.find(this)?.takeIf { it.range.first > 0 } ?: return this
    return take(suffix.range.first).trimEnd()
}

internal fun looksLikeShare(text: String) = text.length > 80 || shareMarker.containsMatchIn(text)
internal fun sharedFilmTitle(text: String): String {
    val part = text.trim().take(4096)
    val candidate = titleInBrackets.find(part)?.groupValues?.get(1)
        ?: tag.findAll(part).map { it.groupValues[1] }.firstOrNull { it !in setOf("追剧", "影视", "电视剧", "电影", "好剧推荐") }
        ?: part.takeUnless(::looksLikeShare).orEmpty()
    return candidate.trim().takeUnless(::looksLikeShare).orEmpty()
}

internal fun chineseNumber(raw: String): Int? {
    raw.toIntOrNull()?.let { return it.takeIf { n -> n in 1..9999 } }
    if (raw.isEmpty()) return null
    var result = 0
    var digit = 0
    for (ch in raw.replace('两', '二')) {
        when (ch) {
            '百', '十' -> {
                result += digit.coerceAtLeast(1) * if (ch == '百') 100 else 10
                digit = 0
            }
            else -> digit = "零一二三四五六七八九".indexOf(ch).takeIf { it >= 0 } ?: return null
        }
    }
    return (result + digit).takeIf { it > 0 }
}

internal data class FilmQuery(
    val raw: String, val keyword: String, val season: Int?, val episode: Int?, val language: String?,
) {
    val hint: String get() = listOfNotNull(season?.let { "第 $it 季" }, language, episode?.let { "第 $it 集" }).joinToString(" · ")

    fun accepts(movie: Movie): Boolean {
        if (season == null && language == null) return true
        val named = parseFilmQuery(movie.title)
        return (season == null || season == named.season) &&
            (language == null || language == named.language || movie.title.contains(language))
    }

    fun episodeTarget(movie: Movie, routes: List<PlaybackRoute>, prior: WatchHistory?): WatchHistory? {
        val requested = episode ?: return null
        if (!accepts(movie)) return null
        for (route in routes.sortedByDescending { it.id == prior?.routeId }) {
            val line = route.seriesLine(movie) ?: continue
            val item = line.byNumber[requested] ?: continue
            if (season != null && item.name.trim().lowercase().publishedNumber()?.season?.let { it != season } == true) continue
            if (prior != null && prior.episode == item.number && routes.lineFor(prior) == route && !isHistoryWatched(prior)) return prior
            return WatchHistory(movie.id, item.number, 0, 0, 0, route.id, requested)
        }
        return null
    }
}

internal fun parseFilmQuery(text: String): FilmQuery {
    val raw = text.trim()
    var base = Normalizer.normalize(raw, Normalizer.Form.NFKC)
    val episode = episodeSuffix.find(base)?.takeIf { it.range.first > 0 }
    val number = episode?.groupValues?.drop(1)?.firstOrNull { it.isNotEmpty() }?.let(::chineseNumber)
    if (episode != null && number != null) base = base.take(episode.range.first).trim()
    val language = versionSuffix.find(base)?.takeIf { it.range.first > 0 }
    if (language != null) base = base.take(language.range.first).trim()
    val suffix = seasonSuffix.find(base)?.takeIf { it.range.first > 0 }
    if (suffix == null && base in nicknames) base = nicknames.getValue(base)
    val season = suffix?.groupValues?.drop(1)?.firstOrNull { it.isNotEmpty() }?.let(::chineseNumber)
    if (suffix != null && season != null) base = base.take(suffix.range.first).trim()
    return FilmQuery(raw, base.ifEmpty { raw }, season, number, language?.groupValues?.get(1))
}

/** Invoked only on a worker. Cache code points instead of storing users' search terms. */
internal object TitleInitials {
    private val engine by lazy {
        if (Build.VERSION.SDK_INT >= 29) runCatching {
            val icu = android.icu.text.Transliterator.getInstance("Han-Latin; Latin-ASCII")
            val convert: (String) -> String = { word -> icu.transliterate(word) }
            convert
        }.getOrNull() else null
    }
    private val cache = mutableMapOf<Char, Char>()
    private val gb = charset("GB2312")
    private val boundaries = intArrayOf(1601, 1637, 1833, 2078, 2274, 2302, 2433, 2594, 2787, 3106, 3212,
        3472, 3635, 3722, 3730, 3858, 4027, 4086, 4390, 4558, 4684, 4925, 5249)
    private fun legacy(char: Char): Char? {
        val bytes = char.toString().toByteArray(gb)
        if (bytes.size != 2) return null
        val code = ((bytes[0].toInt() and 255) - 160) * 100 + (bytes[1].toInt() and 255) - 160
        if (code !in 1601..5589) return null
        return "abcdefghjklmnopqrstwxyz"[boundaries.indexOfLast { it <= code }]
    }
    @Synchronized
    fun of(title: String): String = buildString {
        for (ch in title.lowercase().take(100)) {
            if (ch in 'a'..'z' || ch.isDigit()) append(ch)
            else if (ch in '\u3400'..'\u9fff') {
                if (cache.size >= 4096) cache.clear()
                append(cache.getOrPut(ch) {
                    if (ch == '嬛') 'h' else engine?.invoke(ch.toString())?.firstOrNull()?.lowercaseChar()?.takeIf { it in 'a'..'z' }
                        ?: legacy(ch) ?: '?'
                })
            }
        }
    }
}

internal fun FilmQuery.suggestionRank(movie: Movie, initials: (String) -> String = TitleInitials::of): Int? {
    if (keyword.isBlank() || !accepts(movie)) return null
    if (normalizeSearchToken(movie.title) == normalizeSearchToken(raw)) return 0
    if (movie.matchesSearchKeyword(keyword)) return 1 + movie.searchMatchRank(keyword)
    val token = normalizeSearchToken(keyword)
    if (!latinQuery.matches(token)) return null
    val title = movie.title
    val code = initials(title)
    if (code.contains(token) || (title.endsWith("传") && (code.dropLast(1) + "z").contains(token))) return 7
    return null
}
