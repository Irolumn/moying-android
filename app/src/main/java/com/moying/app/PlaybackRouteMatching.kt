package com.moying.app

import java.text.Normalizer
import java.util.Locale

private val episodeLabel = Regex("""(?:第\s*|(?:episode|ep)\.?\s*)(\d+)(?:\s*[集话話期])?(?:\s*[:：.、\-–—]\s*.*)?""")
private val seasonEpisodeLabel = Regex("""s(\d+)\s*e(\d+)(?:\s*[:：.、\-–—]\s*.*)?""")
private val numericEpisodeLabel = Regex("""(\d+)(?:\s*[集话話期])?""")
private val episodeLabelWhitespace = Regex("""\s+""")
private val previewLabel = Regex("""预告|預告|花絮|\b(?:trailer|teaser|preview)\b""")

private fun Episode.normalizedLabel(): String =
    Normalizer.normalize(name, Normalizer.Form.NFKC).trim()
        .lowercase(Locale.ROOT).replace(episodeLabelWhitespace, " ")

internal data class PublishedEpisodeNumber(val season: Int?, val episode: Int)

internal fun String.publishedNumber(): PublishedEpisodeNumber? {
    if (previewLabel.containsMatchIn(this)) return null
    seasonEpisodeLabel.matchEntire(this)?.let { match ->
        val season = match.groupValues[1].toIntOrNull() ?: return null
        val episode = match.groupValues[2].toIntOrNull() ?: return null
        return PublishedEpisodeNumber(season, episode)
    }
    val match = episodeLabel.matchEntire(this) ?: numericEpisodeLabel.matchEntire(this) ?: return null
    return match.groupValues[1].toIntOrNull()?.let { PublishedEpisodeNumber(null, it) }
}

internal data class RouteEpisodeMatch(val route: PlaybackRoute, val episode: Episode)

/** Episode.number is the list order assigned on import. Use the published label to match across lists. */
internal fun matchRouteEpisode(current: Episode, routes: List<PlaybackRoute>): RouteEpisodeMatch? {
    val label = current.normalizedLabel()
    val number = label.publishedNumber()
    val candidates = routes.flatMap { route ->
        route.episodes.filter { it.url.isNotBlank() }.map { RouteEpisodeMatch(route, it) }
    }
    return candidates.singleMatchOnAnyRoute { label.isNotEmpty() && it.normalizedLabel() == label }
        ?: candidates.singleMatchOnAnyRoute { number != null && it.normalizedLabel().publishedNumber() == number }
        ?: candidates.singleMatchOnAnyRoute {
            (label.isEmpty() || it.normalizedLabel().isEmpty()) && it.url == current.url &&
                it.headers == current.headers && it.resolver == current.resolver
        }
}

private fun List<RouteEpisodeMatch>.singleMatchOnAnyRoute(matches: (Episode) -> Boolean): RouteEpisodeMatch? =
    groupBy { it.route.id }.values.firstNotNullOfOrNull { route -> route.singleOrNull { matches(it.episode) } }
