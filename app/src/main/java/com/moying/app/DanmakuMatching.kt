package com.moying.app

import java.text.Normalizer
import java.util.Locale
import kotlin.math.abs
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive

internal data class DanmakuTarget(
    val title: String,
    val episode: Int?,
    val year: String = "",
    val durationMs: Long = 0,
    val episodeLabel: String = "",
)

/** Parse season, episode and release year independently. Never use the first number in a title. */
internal object DanmakuMatching {
    private val tags = Regex("""【[^】]*】|\[[^]]*]""")
    private val provider = Regex("""(?i)\s+from\s+[\w.-]+\s*$""")
    private val date = Regex("""(?<!\d)(?:19|20)\d{2}[-./年]\d{1,2}[-./月]\d{1,2}日?""")
    private val year = Regex("""(?<!\d)(?:19|20)\d{2}(?!\d)""")
    private val release = Regex("""(?:\(|\s)((?:19|20)\d{2})(?:\)|(?=\s|$))""")
    private val noise = Regex("""[^\p{L}\p{N}]+""")
    private const val Number = """[0-9零〇一二两三四五六七八九十百千]+"""
    private val season = Regex("""(?:第\s*($Number)\s*[季部]|(?<![a-z])(?:season|s)\s*(\d{1,2})(?=\s*e\d|[^a-z\d]|$))""")
    private val explicit = Regex("""(?:第\s*($Number)\s*[集话話期回]|(?<![a-z])(?:s\d{1,2}[\s._-]*)?(?:episode|ep|e)\.?\s*(\d{1,4})(?!\d))""")
    private val sinceStart = Regex("""^(?:第\s*)?($Number)(?:\s*[集话話期回])?(?:\s*[:：.、—-]\s*.*)?$""")
    private val trailing = Regex("""(?:[_ .-])(\d{1,4})(?:\s*[集话話期回])?$""")
    private val extra = Regex("""预告|預告|花絮|彩蛋|片花|幕后|先导片|预览|解说|速看|混剪|片段|特别版|纪念版|番外|(?<![a-z])(?:pv|trailer|teaser|preview|bonus|making of)(?![a-z])""")

    private fun clean(raw: String) = Normalizer.normalize(raw, Normalizer.Form.NFKC)
        .lowercase(Locale.ROOT).trim()

    private fun number(text: String): Int? {
        text.toIntOrNull()?.let { return it }
        var sum = 0
        var digit = 0
        for (c in text.replace('〇', '零').replace('两', '二')) {
            val multiplier = when (c) { '十' -> 10; '百' -> 100; '千' -> 1000; else -> 0 }
            if (multiplier > 0) {
                sum += maxOf(1, digit) * multiplier
                digit = 0
            } else {
                val value = "零一二三四五六七八九".indexOf(c)
                if (value < 0) return null
                digit = digit * 10 + value
            }
        }
        return sum + digit
    }

    private fun component(pattern: Regex, value: String): Int? =
        pattern.find(value)?.groupValues?.drop(1)?.firstOrNull { it.isNotEmpty() }?.let(::number)

    fun episodeNumber(raw: String): Int? {
        val label = clean(raw).replace(tags, " ").trim()
        if (extra.containsMatchIn(label)) return null
        component(explicit, label)?.let { return it.takeIf { n -> n in 1..9999 } }
        if (date.containsMatchIn(label)) return null
        val n = component(sinceStart, label) ?: component(trailing, label)
        return n?.takeIf { it in 1..9999 && it !in 1900..2099 }
    }

    private data class Title(val key: String, val season: Int?, val year: Int?, val bonus: Boolean)
    private fun title(raw: String, episode: String, knownYear: String = ""): Title {
        // A service may append "【电视剧】from 360" with no space before "from".
        val text = clean(raw).replace(tags, " ").replace(provider, "").trim()
        val label = clean(episode).replace(tags, "").trim()
        val y = year.find(knownYear)?.value?.toIntOrNull() ?: component(release, text)
        val seasonId = component(season, text) ?: component(season, label)
        val key = text.replace(release, " ").replace(explicit, "").replace(season, "")
            .replace(noise, "").ifEmpty { text.replace(noise, "") }
        return Title(key, seasonId, y, extra.containsMatchIn(text) || extra.containsMatchIn(label))
    }

    // Prefer the actual published label over the source's potentially reversed list order.
    fun target(keyword: String, order: Int, label: String, year: String, durationMs: Long) =
        DanmakuTarget(keyword.trim(), episodeNumber(label) ?: order, year, durationMs, label)

    fun durationFits(actual: Long, expected: Long): Boolean =
        actual <= 0L || expected <= 0L || abs(actual - expected) <= maxOf(45_000L, expected / 8L)

    private data class Scored(val candidate: DanmakuEpisodeCandidate, val score: Int)

    fun rank(candidates: List<DanmakuEpisodeCandidate>, target: DanmakuTarget): List<DanmakuEpisodeCandidate> {
        val wanted = title(target.title, target.episodeLabel, target.year)
        val titles = mutableMapOf<String, Title>()
        return candidates.asSequence()
            .distinctBy { Triple(it.provider, it.server, it.episodeId) }
            .map { candidate ->
                val series = titles.getOrPut(candidate.animeTitle) { title(candidate.animeTitle, "") }
                val label = clean(candidate.episodeTitle).replace(tags, "").trim()
                val n = candidate.episodeNumber ?: episodeNumber(label)
                val seasonId = series.season ?: component(season, label)
                val exactTitle = series.key.isNotEmpty() && series.key == wanted.key
                // Only equate “剧名2” with “剧名第二季” when the other title supplies a season.
                val seasonAlias = (wanted.season != null && series.key == wanted.key + wanted.season) ||
                    (seasonId != null && wanted.key == series.key + seasonId)
                val exactSeason = wanted.season == seasonId || seasonAlias
                val compatibleSeason = exactSeason || (wanted.season ?: 1) == (seasonId ?: 1)
                val compatibleYear = wanted.year == null || series.year == null || wanted.year == series.year
                val compatibleDuration = durationFits(candidate.durationMs, target.durationMs)
                val bonus = series.bonus || extra.containsMatchIn(label)
                val exactEpisode = target.episode != null && n == target.episode
                val movie = n == null && target.episode == 1 && (label == "正片" ||
                    candidate.provider == DanmakuProviderKind.BILIBILI_BVID && candidate.durationMs > 0 && target.durationMs > 0)
                val eligible = (exactTitle || seasonAlias) && compatibleSeason && compatibleYear &&
                    compatibleDuration && !bonus && (exactEpisode || movie)
                var score = when {
                    exactTitle || seasonAlias -> 180
                    series.key.startsWith(wanted.key) || wanted.key.startsWith(series.key) -> 60
                    series.key.contains(wanted.key) -> 20
                    else -> 0
                }
                score += when { exactEpisode -> 100; movie -> 60; n == null -> 0; else -> -20 }
                score += when { !compatibleSeason -> -140; exactSeason -> 20; else -> 0 }
                score += when { !compatibleYear -> -100; wanted.year != null && series.year != null -> 45; else -> 0 }
                score += when {
                    !compatibleDuration -> -110
                    target.durationMs > 0 && candidate.durationMs > 0 ->
                        30 - (abs(candidate.durationMs - target.durationMs) / 10_000L).coerceAtMost(25).toInt()
                    else -> 0
                }
                if (bonus) score -= 300
                if (eligible) score += 1000
                score += when (candidate.provider) {
                    DanmakuProviderKind.BILIBILI_CID -> 6
                    DanmakuProviderKind.IQIYI_TVID, DanmakuProviderKind.DANDANPLAY -> 5
                    DanmakuProviderKind.TENCENT_VID -> 4
                    DanmakuProviderKind.BILIBILI_BVID -> 1
                }
                Scored(candidate.copy(episodeNumber = n, autoMatch = eligible), score)
            }
            .sortedByDescending { it.score }.map { it.candidate }.toList()
    }

    /** Never fill the retry budget with unrelated episodes just because a source is empty. */
    suspend fun loadBest(
        ranked: List<DanmakuEpisodeCandidate>, expectedMs: Long,
        load: suspend (DanmakuEpisodeCandidate) -> DanmakuTrack,
    ): DanmakuTrack? {
        val eligible = ranked.filter { it.autoMatch }
        val firstPerSource = eligible.distinctBy { it.provider to it.server }
        val attempts = (firstPerSource + eligible).distinct().take(8)
        for (candidate in attempts) {
            currentCoroutineContext().ensureActive()
            val track = try {
                load(candidate)
            } catch (cancelled: CancellationException) {
                throw cancelled
            } catch (_: Exception) {
                continue
            }
            if (track.items.isNotEmpty() && durationFits(track.durationMs, expectedMs)) return track
        }
        return null
    }
}
