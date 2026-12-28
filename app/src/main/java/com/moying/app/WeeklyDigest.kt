package com.moying.app

import java.time.LocalDate
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.withContext

internal data class WeeklyDigest(
    val today: LocalDate, val dailySeconds: List<Long>, val tickets: List<ScreeningTicket>,
) {
    val monday = issueMonday(today)
    val totalSeconds = dailySeconds.sum()
    val activeDays = dailySeconds.count { it > 0 }
    val weekend = today.dayOfWeek.value >= 6

    // Only anonymous counts and the issue date cross the boundary to the image renderer.
    fun shareCard() = IssueCard(monday, activeDays, tickets.size)
}

internal data class IssueCard(val monday: LocalDate, val activeDays: Int, val ticketCount: Int)

internal fun ticketInIssue(date: LocalDate, today: LocalDate): Boolean =
    date in issueMonday(today)..today

internal fun weeklyDigest(
    today: LocalDate, days: List<DailyWatchBucket>, tickets: Collection<ScreeningTicket>,
): WeeklyDigest {
    val start = issueMonday(today)
    val byDate = days.associateBy { it.dayKey }
    val seconds = List(7) { offset ->
        val date = start.plusDays(offset.toLong())
        if (date > today) 0L else byDate[date.toString()]?.seconds?.coerceAtLeast(0L) ?: 0L
    }
    return WeeklyDigest(today, seconds, tickets.filter { ticketInIssue(it.date, today) }
        .sortedWith(compareByDescending<ScreeningTicket> { it.date }.thenByDescending { it.number }))
}

internal data class IssueFilm(
    val film: Movie,
    val resume: WatchHistory?,
    val update: String? = null,
    val chooseEpisode: Boolean = false,
) {
    val remaining = if (chooseEpisode) null else remainingWatchMillis(film, resume)
    val subtitle: String get() = listOfNotNull(
        update,
        when {
            chooseEpisode -> "手动选集"
            resume != null && film.episodeCount > 1 -> "续播第 ${resume.displayEpisode} 集"
            resume != null && resume.positionMillis > 0 -> "继续观看"
            update == null -> "想看"
            else -> null
        },
        if (update == null) remaining?.let { "还需 " + formatTime(it) } ?: "时长未知" else null,
    ).joinToString(" · ")
}

internal data class IssueShelf(val updates: List<IssueFilm>, val queue: List<IssueFilm>) {
    fun within(minutes: Int): List<IssueFilm> {
        if (minutes <= 0) return queue
        val limit = minutes * 60_000L
        return queue.filter { (it.remaining ?: Long.MAX_VALUE) <= limit }.sortedByDescending { it.remaining }
    }
}

internal suspend fun TvBoxMovieRepository.issueShelf(
    saved: List<Movie>, updated: Set<String>, statuses: Map<String, WatchStatusGroup>,
): IssueShelf = withContext(Dispatchers.Default) {
    val newIds = updated.mapTo(hashSetOf()) { favoriteId(it) ?: it }
    val news = mutableListOf<IssueFilm>()
    val pending = mutableListOf<IssueFilm>()
    for (movie in saved.distinctBy { it.workKey() }) {
        ensureActive()
        if (movie.status.contains("直播") || movie.category.contains("直播")) continue
        val history = historyFor(movie.id)
        val resume = seriesResume(movie, history)
        val unresolved = history == null && latestFor(movie.id) != null
        val completed = resume != null && isHistoryWatched(resume)
        if (movie.id in newIds) {
            val latest = tracking(movie, history, true)?.latest
            news += IssueFilm(movie, resume, latest?.let { "更至第 $it 集" } ?: "有新集", unresolved || completed)
        } else if (!unresolved && !completed && statuses[movie.id] != WatchStatusGroup.COMPLETED) {
            pending += IssueFilm(movie, resume)
        }
    }
    IssueShelf(news, pending.sortedWith(compareBy<IssueFilm> { it.remaining == null }
        .thenByDescending { it.resume?.watchedAt ?: 0L }))
}
