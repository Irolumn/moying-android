package com.moying.app

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class FilmReadingStoreTest {
    @Test fun skipsLoginCallbacksCredentialsAndPrivateSchemes() {
        for (url in listOf(
            "about:blank", "file:///tmp/foo", "javascript:alert(1)",
            "https://name:pass@example.com", "https://accounts.douban.com/passport",
            "https://example.com/oauth2/authorize", "https://example.com/%6Cogin",
            "https://example.com/page#access_token=secret", "https://example.com/page?sid=abc",
            "https://example.com/?redirect=https%3A%2F%2Fexample.com%2F%3Ftoken%3Dsecret",
            "https://example.com/?apiKey=123", "https://example.com/?code=abc",
        )) assertNull(url, filmPage(url, "title", 200))
    }

    @Test fun browserAddressesAreCanonicalAndPositionsAreNonnegative() {
        assertEquals(FilmPage("https://example.org/", "example.org", 0),
            filmPage("https://EXAMPLE.org:443", "", -99))
        assertEquals("短评", filmPage("https://m.douban.com/movie/subject/12345/comments", " 短评 ", 55)?.title)
    }

    @Test fun revisitingMovesThePageToTheFrontWithItsNewPosition() {
        var pages = emptyList<FilmPage>()
        for (n in 0..40) pages = pages.withLatestVisit(FilmPage("https://example.org/$n", "tab$n", n))
        assertTrue(pages.size in 2..16)
        val revisited = pages[1].copy(scrollY = 913)
        val latest = pages.withLatestVisit(revisited)
        assertEquals(revisited, latest.first())
        assertEquals(1, latest.count { it.url == revisited.url })
        assertEquals(pages.size, latest.size)
    }

    @Test fun searchHistoryDoesNotDuplicateWordsOrKeepAddresses() {
        val initial = listOf("主创", "Sintel")
        assertEquals(listOf("sintel", "主创"), filmSearchHistory(initial, " sintel "))
        for (raw in listOf("", "https://example.org/q", "example.org/login", "token=abc")) {
            assertEquals(initial, filmSearchHistory(initial, raw))
        }
        val recent = (1..30).fold(initial) { words, n -> filmSearchHistory(words, "第 $n 集") }
        assertEquals("第 30 集", recent.first())
        assertEquals(12, recent.size)
    }
}
