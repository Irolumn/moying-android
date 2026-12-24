package com.moying.app

import org.junit.Assert.*
import org.junit.Test

class ScreeningTicketTest {
    private val movie = Movie("tvbox:a:1", "山海", "电影", "2025", "", "剧情", "", "", "", "", "", 1, 90000)
    private val ep = Episode(1, "正片", "https://example.invalid/main.mp4")
    private val line = PlaybackRoute("main", "主线", listOf(ep))

    @Test fun ignoresTemporaryMediaLiveAndExtras() {
        assertTrue(movie.canIssueTicket(ep, line))
        assertFalse(movie.copy(id = "device:temp").canIssueTicket(ep, line))
        assertFalse(movie.copy(status = "直播").canIssueTicket(ep, line))
        for (name in listOf("预告片", "花絮", "Trailer", "幕后", "番外")) {
            val extra = ep.copy(name = name)
            assertFalse(movie.canIssueTicket(extra, line.copy(episodes = listOf(extra))))
        }
    }

    @Test fun seriesUsesPublishedNumberAndRejectsAmbiguousFinale() {
        val show = movie.copy(episodeCount = 2, category = "剧集")
        val last = ep.copy(name = "第2集")
        val first = ep.copy(number = 2, name = "第1集")
        val reversed = line.copy(episodes = listOf(last, first))
        assertTrue(show.canIssueTicket(last, reversed))
        assertFalse(show.copy(status = "更新至第2集").canIssueTicket(last, reversed))
        assertFalse(show.canIssueTicket(first, reversed))
        assertFalse(show.canIssueTicket(last, line.copy(episodes = listOf(last, first.copy(name = "EP2")))))
    }

    @Test fun ticketStoreTravelsInBackupsAndIsOptionalForLegacySnapshots() {
        val legacy = AppBackupSnapshot(1, 1L, BackupSummary(0, 0, 0, 0, 1), mapOf("moying-appearance" to emptyMap()))
        assertEquals(legacy, AppBackupCodec.decode(AppBackupCodec.encode(legacy)))
        val now = legacy.copy(stores = mapOf(TICKET_STORE to mapOf("serial" to BackupValue.LongNum(7L))))
        assertEquals(now, AppBackupCodec.decode(AppBackupCodec.encode(now)))
    }
}
