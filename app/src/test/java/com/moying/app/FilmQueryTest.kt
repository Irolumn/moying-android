package com.moying.app

import org.junit.Assert.assertEquals
import org.junit.Test

class FilmQueryTest {
    @Test fun usesPublishedEpisodeWithoutRepeatingAnExplicitTitleOrEpisode() {
        assertEquals("大王别慌张 第3集 插曲", filmQuery(" 插曲 ", "大王别慌张", 3, true))
        assertEquals("大王别慌张 第6集 插曲", filmQuery("第6集 插曲", "大王别慌张", 3, true))
        assertEquals("大王别慌张 剧情", filmQuery("大王别慌张 剧情", "大王别慌张", 3, true))
        assertEquals("拍摄地点", filmQuery("拍摄地点", "辛特尔", null, false))
    }

    @Test fun pastedUrlsAreNeverCombinedWithMovieContext() {
        for (url in listOf("m.douban.com/movie/", "https://example.org/a?b=c", "HTTP://example.org")) {
            assertEquals(url, filmQuery(url, "寻龙记", 1, true))
        }
    }
}
