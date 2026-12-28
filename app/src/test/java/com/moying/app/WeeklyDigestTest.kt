package com.moying.app

import java.time.LocalDate
import org.junit.Assert.*
import org.junit.Test

class WeeklyDigestTest {
    private val monday = LocalDate.of(2024, 12, 30)
    private fun ticket(day: LocalDate, number: Long) = ScreeningTicket(
        "private-$number", number, "私人片名", "2024", "电影", "https://private.example/", "", day,
    )
    private fun day(offset: Long, seconds: Long) = DailyWatchBucket(monday.plusDays(offset).toString(), seconds)

    @Test fun issueUsesMondayToTodayInsteadOfRollingSevenDays() {
        val digest = weeklyDigest(monday.plusDays(2),
            listOf(day(-1, 7200), day(0, 1800), day(2, 40), day(4, 550)),
            listOf(ticket(monday.minusDays(1), 1), ticket(monday, 2), ticket(monday.plusDays(3), 3)))
        assertEquals(listOf(1800L, 0L, 40L, 0L, 0L, 0L, 0L), digest.dailySeconds)
        assertEquals(1840L, digest.totalSeconds)
        assertEquals(listOf(2L), digest.tickets.map { it.number })
        assertEquals(IssueCard(monday, 2, 1), digest.shareCard())
        assertFalse(digest.weekend)
    }

    @Test fun weekendResetsOnMondayAndShareHasNoPrivateData() {
        val sunday = monday.plusDays(6)
        val stubs = listOf(ticket(sunday, 10), ticket(monday, 4), ticket(sunday, 11))
        val days = listOf(day(6, 7261))
        val digest = weeklyDigest(sunday, days, stubs)
        assertTrue(digest.weekend)
        assertEquals(listOf(11L, 10L, 4L), digest.tickets.map { it.number })
        val card = digest.shareCard().toString()
        assertFalse(card.contains("7261") || card.contains("私人片名") || card.contains("private"))
        val next = weeklyDigest(sunday.plusDays(1), days, stubs)
        assertEquals(0L, next.totalSeconds)
        assertTrue(next.tickets.isEmpty())
    }

    @Test fun durationFilterKeepsUnknownTitlesOnlyUnderUnlimited() {
        val movie = Movie("a", "电影", "电影", "", "", "", "", "", "", "", "", 1, 1_200_000)
        val watch = WatchHistory("a", 1, 300_000, 1_200_000, 1)
        val fits = IssueFilm(movie, watch)
        val long = IssueFilm(movie.copy(id = "b"), null)
        val unknown = IssueFilm(movie.copy(id = "c", episodeCount = 20), null)
        val shelf = IssueShelf(emptyList(), listOf(fits, long, unknown))
        assertEquals(listOf(fits), shelf.within(15))
        assertEquals(listOf(long, fits), shelf.within(30))
        assertEquals(shelf.queue, shelf.within(0))
        assertNull(unknown.remaining)
    }
}
