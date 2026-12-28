package com.moying.app

import java.time.LocalDate
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotEquals
import org.junit.Test

class WeeklyIssueTest {
    @Test fun issueFollowsIsoWeekAcrossNewYear() {
        val last = LocalDate.of(2020, 12, 28)
        assertEquals(last, issueMonday(LocalDate.of(2021, 1, 3)))
        assertEquals("2020 · 第 53 期", issueNumber(last.plusDays(4)))
        assertEquals("12.28 — 01.03", issueDates(last))
        assertEquals("2021 · 第 01 期", issueNumber(last.plusWeeks(1)))
        assertEquals("2025 · 第 01 期", issueNumber(LocalDate.of(2024, 12, 30)))
    }

    @Test fun coverRotationPreservesCandidatesAndOrderWithinOneIssue() {
        val monday = LocalDate.of(2026, 12, 28)
        val items = listOf("a", "b", "c", "d")
        val result = weeklyCovers(items, monday)
        assertEquals(items.toSet(), result.toSet())
        assertEquals(result, weeklyCovers(items, issueMonday(monday.plusDays(6))))
        assertNotEquals(result.first(), weeklyCovers(items, monday.plusWeeks(1)).first())
        assertEquals(items.take(1), weeklyCovers(items.take(1), monday))
        assertEquals(emptyList<String>(), weeklyCovers(emptyList<String>(), monday))
    }
}
