package com.moying.app

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

class FilmSubjectTest {
    @Test fun verifiedNamesMatchAndKeepRatingAndDirectLinks() {
        val result = """{"subjects":{"items":[
            {"target_type":"movie","target":{"id":"5313100","title":"寻龙记","year":"2010",
              "original_title":"Sintel","aka":["辛特尔","其他别名"],"rating":{"count":1111,"value":7.4}}},
            {"target_type":"book","target":{"id":"5313101","title":"辛特尔","year":"2010"}}
        ]}}"""
        val subject = parseFilmMatches(result, "辛特尔 [HD]", "2010").choices.single()
        assertEquals("寻龙记", subject.title)
        assertEquals("2010", subject.year)
        assertEquals("Sintel", subject.subtitle)
        assertEquals("7.4", subject.rating)
        assertEquals("https://m.douban.com/movie/subject/5313100/", subject.url)
        assertEquals("https://m.douban.com/movie/subject/5313100/comments", subject.commentsUrl)
        for (name in listOf("辛特尔 [HD]", "SINTEL", "其他别名", "寻龙记")) {
            assertEquals(subject, parseFilmMatches(result, name, "2010").best)
        }
    }

    @Test fun ambiguousOrUnrelatedSubjectsStayAvailableForManualSelection() {
        val choices = """[
            {"id":"10001","title":"观海","year":"2010","type":"movie"},
            {"id":"10002","title":"观海","year":"2024","type":"tv"},
            {"id":"10003","title":"观海2","year":"2025","type":"movie"},
            {"id":"10003","title":"观海2","year":"2025","type":"movie"},
            {"id":"invalid","title":"观海","year":"2025","type":"tv"}
        ]"""
        val unknown = parseFilmMatches(choices, "另一部片", "2010")
        assertNull(unknown.best)
        assertEquals(listOf("10001", "10002", "10003"), unknown.choices.map { it.id })
        assertNull(parseFilmMatches(choices, "观海", "").best)
        assertNull(parseFilmMatches(choices, "观海", "2025").best)
        assertNull(parseFilmMatches(choices, "观", "2024").best)
        assertEquals("10002", parseFilmMatches(choices, "观海", "2024年").best?.id)
    }

    @Test fun unknownAndUnratedAreNotShownAsZero() {
        val result = """{"subjects":{"items":[
           {"target_type":"tv","target":{"id":"12345","title":"新剧","year":null,"rating":{"count":0,"value":0}}},
           {"target_type":"movie","target":{"id":"12346","title":"短片","rating":null}}
        ]}}"""
        val matches = parseFilmMatches(result, "新剧", "")
        assertEquals("", matches.best?.year)
        assertEquals(listOf("", ""), matches.choices.map { it.rating })
        assertEquals("https://m.douban.com/movie/subject/12345/comments", matches.best?.commentsUrl)
    }
}
