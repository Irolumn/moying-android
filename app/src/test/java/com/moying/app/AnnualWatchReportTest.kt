package com.moying.app

import java.time.LocalDate
import java.time.ZoneOffset
import org.junit.Assert.*
import org.junit.Test

class AnnualWatchReportTest {
    private val today = LocalDate.of(2026, 12, 30)
    private fun film(id: String, title: String, genre: String = "喜剧") =
        Movie(id, title, "电影", "2024", "内地", genre, "", "", "", "", "", 1, 7_200_000L)
    private fun history(id: String, day: String) = WatchHistory(
        id, 1, 6_000_000L, 7_200_000L, LocalDate.parse(day).atStartOfDay(ZoneOffset.UTC).toInstant().toEpochMilli(),
    )

    @Test fun recognizesPersonalYearQuestionsWithoutInterceptingOrdinaryChat() {
        assertEquals(2026, annualReportRequest("墨墨，生成一份年度观影报告", 2026))
        assertEquals(2026, annualReportRequest("帮我生成一份观影报告", 2026))
        assertEquals(2025, annualReportRequest("我去年看了多少部电影？", 2026))
        assertEquals(2024, annualReportRequest("帮我看下 2024 年的观影报告", 2026))
        assertNull(annualReportRequest("推荐几部今年的电影", 2026))
        assertNull(annualReportRequest("别生成年度报告", 2026))
    }

    @Test fun calendarYearDeduplicatesSourcesAndNeverCountsResumeAsWatchTime() {
        val movies = listOf(film("tvbox:a", "花开"), film("tvbox:b", "花开"), film("tvbox:c", "暮色")).associateBy { it.id }
        fun day(date: String, id: String, tag: String) = DailyWatchBucket(date, 600L, mapOf(tag to 600L), mapOf(id to 600L))
        val days = listOf(day("2025-12-31", "tvbox:a", "悬疑"), day("2026-01-01", "tvbox:a", "喜剧"),
            day("2026-01-02", "tvbox:b", "喜剧"), day("2026-10-05", "tvbox:c", "动作"),
            day("2026-12-31", "tvbox:c", "动作"))
        val archive = AnnualArchive(days, emptyMap(), listOf(history("tvbox:a", "2026-03-12")),
            listOf(movies.getValue("tvbox:b")), today, ZoneOffset.UTC)
        val report = archive.report(2026, movies::get)
        assertEquals(1800L, report.seconds)
        assertEquals(2, report.films.size)
        assertEquals(1200L, report.ranked.first().seconds)
        assertEquals(1, report.favoriteCount)
        assertEquals(2, report.longestStreak)
        assertEquals(3, report.measuredDays)
        assertEquals(1, report.peak?.number)
        assertNotNull(report.change)
        assertEquals(600L, archive.report(2025, movies::get).seconds)
        assertTrue(archive.report(2024, movies::get).films.isEmpty())
    }

    @Test fun partialHistoryAndPrivateMoviesAreHandledWithoutExposingLocalData() {
        val raw = listOf(history("device:private", "2026-04-03"), history("online", "2026-07-02"))
        val names = mapOf("device:private" to "私密视频", "online" to "繁花", "bad" to "https://secret.invalid/play")
        val archive = AnnualArchive(emptyList(), names, raw, emptyList(), today, ZoneOffset.UTC)
        val report = archive.report(2026) { null }
        assertFalse(report.clocked)
        assertEquals("繁花", report.films.single().title)
        assertEquals(1, report.months[6].count)
        val mixed = DailyWatchBucket("2026-05-01", 420, mapOf("私人标签" to 420L),
            mapOf("device:private" to 300L, "online" to 60L, "bad" to 60L))
        val yearly = AnnualArchive(listOf(mixed), names, raw, emptyList(), today, ZoneOffset.UTC).report(2026) { null }
        assertEquals(60L, yearly.seconds)
        val prompt = yearly.letterPrompt(AiPersonaProfile(), false)
        assertTrue("繁花" in prompt)
        assertFalse(listOf("device:", "私密视频", "私人标签", "secret.invalid", "online", "6000000").any { it in prompt })
    }

    @Test fun annualArchiveKeepsLeapDayAndDoesNotInflateNinetyDayStatistics() {
        val item = film("one", "晨光")
        val now = today.atTime(12, 0).atZone(java.time.ZoneId.systemDefault()).toInstant().toEpochMilli()
        var days = mapOf("2024-02-29" to DailyWatchBucket("2024-02-29", 70, movies = mapOf("one" to 70L)))
        repeat(135) { i -> days = WatchStatsEngine.recordDelta(days, item, 60L, now - (134 - i) * 86400000L) }
        val archive = AnnualArchive(days.values.toList(), emptyMap(), emptyList(), emptyList(), today)
        assertEquals(70L, archive.report(2024) { item }.seconds)
        assertEquals(8100L, archive.report(2026) { item }.seconds)
        assertEquals(5400L, WatchStatsEngine.buildReport(days, now) { item.title }.totalSeconds)
    }
}
