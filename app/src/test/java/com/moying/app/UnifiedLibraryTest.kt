package com.moying.app

import org.junit.Assert.*
import org.junit.Test

class UnifiedLibraryTest {
    private val a = Movie("tvbox:alpha:1", "远山 第二季", "剧集", "2024", "", "", "", "", "", "", "", 3, 90_000)
    private val b = a.copy(id = "tvbox:beta:7", title = "远山第二季（国语）[1080P]", category = "国产剧")
    private val from = PlaybackRoute("line:a", "甲", listOf(
        Episode(1, "第1集", "1"), Episode(2, "第2集", "2"), Episode(3, "第3集", "3")))
    private val to = PlaybackRoute("line:b", "乙", listOf(
        Episode(1, "预告", "x"), Episode(2, "EP03", "y"), Episode(3, "EP02", "z")))
    private val record = WatchHistory(a.id, 3, 14000, 90000, 900, from.id)

    @Test fun identityKeepsEditionsSeasonsAndYearsSeparate() {
        assertEquals(a.workKey(), b.workKey())
        for (other in listOf(b.copy(year = "2023"), b.copy(title = "远山第一季"), b.copy(category = "电影"),
            b.copy(title = "远山第二季 导演剪辑版"), b.copy(status = "直播"), b.copy(id = "user:local"),
            b.copy(id = "device:private"), b.copy(year = ""))) assertNotEquals(a.workKey(), other.workKey())
    }

    @Test fun missingMetadataDoesNotCollapseUnrelatedSources() {
        val unknown = a.copy(year = "")
        assertNotEquals(unknown.workKey(), b.copy(year = "").workKey())
        val credited = unknown.copy(director = "陈某", cast = "甲,乙")
        assertEquals(credited.workKey(), credited.copy(id = b.id).workKey())
        assertNotEquals(credited.workKey(), credited.copy(id = b.id, director = "张某").workKey())
    }

    @Test fun newestWatchAndFavoriteMayBeOnDifferentServers() {
        val c = b.copy(id = "tvbox:gamma:2")
        val films = listOf(a,b).associateBy { it.id }
        val older = record.copy(movieId = b.id, positionMillis = 80000, watchedAt = 500)
        val versions = workVersions(listOf(older,record), listOf(b,a), films::get)
        val index = WorkIndex(versions)
        assertEquals(a.workKey(), b.copy(title = "远山第二季 1080P").workKey())
        assertEquals(2, versions.size)
        assertEquals(listOf(a.id), index.historyIds)
        assertEquals(listOf(b.id), index.favoriteIds)
        assertEquals(a.id, index.latest(c.id,c))
        assertEquals(b.id, index.favorite(c.id,c))
        assertEquals(setOf(a.id,b.id,c.id), index.aliases(c.id,c))
        assertNull(index.latest(c.id,c.copy(year = "2020")))
        assertEquals(versions, workVersions(listOf(older,record), listOf(b,a), films::get))
    }

    @Test fun resumeUsesPublishedNumberAndKeepsTimestamp() {
        val match = projectHistory(record, a, listOf(from), b, listOf(to))!!
        assertEquals(record.copy(movieId = b.id, routeId = to.id, episode = 2), match)
        assertEquals(record, projectHistory(match, b, listOf(to), a, listOf(from)))
        assertEquals(match, projectHistory(record.copy(routeId = null), a, listOf(from), b, listOf(to)))
    }

    @Test fun sameSeasonLabelWorksWithReversedEpisodeOrder() {
        val line = to.copy(episodes = listOf(Episode(1,"S02E03","u")))
        val mapped = projectHistory(record, a, listOf(from), b, listOf(line))!!.withLabel(listOf(line))
        assertEquals(1, mapped.episode)
        assertEquals(3, mapped.displayEpisode)
    }

    @Test fun rejectMissingRepeatedAndBonusEpisodes() {
        for (invalid in listOf("第3集预告","花絮","第03集 番外","S01E03","第4集","第3集上","")) {
            val line = to.copy(episodes = listOf(Episode(3,invalid,"u")))
            assertNull(projectHistory(record, a, listOf(from), b, listOf(line)))
        }
        val duplicate = to.copy(episodes = to.episodes + Episode(4,"第3集","dup"))
        assertNull(projectHistory(record, a, listOf(from), b, listOf(duplicate)))
        assertNull(duplicate.transferIndex(b)["ep:2:3"])
        assertNull(projectHistory(record.copy(routeId = "gone"), a, listOf(from), b, listOf(to)))
    }

    @Test fun singleFeaturesCanUseDifferentLabels() {
        val film = a.copy(category = "电影", episodeCount = 1)
        val r = record.copy(episode = 1)
        val source = from.copy(episodes = listOf(Episode(1,"正片","a")))
        val target = to.copy(episodes = listOf(Episode(1,"HD国语","b")))
        assertEquals(14000L,projectHistory(r,film,listOf(source),film.copy(id=b.id),listOf(target))!!.positionMillis)
        assertNull(projectHistory(r,film,listOf(source),film,listOf(target.copy(episodes=listOf(Episode(1,"预告","x"))))))
    }
}
