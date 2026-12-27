package com.moying.app

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class PlayerDoubanBrowserTest {
    @Test fun cleansTvBoxNoiseFromMovieTitle() {
        assertEquals("大王别慌张", cleanTitleForDouban("大王别慌张 [HD] 国语中字 (2024)"))
        assertEquals("流浪地球2", cleanTitleForDouban("流浪地球2 4K 蓝光 1080P 未删减.mp4"))
        assertEquals("繁花", cleanTitleForDouban("【更新至30集】繁花 全集"))
        assertEquals("HD", cleanTitleForDouban("HD"))
        assertEquals("", cleanTitleForDouban("   "))
    }

    @Test fun parsesDoubanSuggestJsonAndMatchesBestMovieWithYear() {
        val sampleJson = """
            [
              {"id":"1292052","title":"肖申克的救赎","sub_title":"The Shawshank Redemption","year":"1994","type":"movie"},
              {"id":"36665465","title":"\u5927\u738b\u522b\u614c\u5f20","sub_title":"Da Wang Bie Huang Zhang","year":"2024","type":"tv"},
              {"id":"99999999","title":"大王别慌张","sub_title":"旧版同名","year":"2010","type":"movie"},
              {"id":"55555555","title":"大王别慌张","sub_title":"相关影人","year":"2024","type":"celebrity"}
            ]
        """.trimIndent()
        assertEquals("36665465", parseDoubanSuggestBestSubjectId(sampleJson, "大王别慌张 HD", "2024"))
        assertEquals("99999999", parseDoubanSuggestBestSubjectId(sampleJson, "大王别慌张", "2010"))
        assertEquals("1292052", parseDoubanSuggestBestSubjectId(sampleJson, "The Shawshank Redemption", "1994"))
        assertNull(parseDoubanSuggestBestSubjectId("[]", "不存在的片名", "2026"))
        assertNull(parseDoubanSuggestBestSubjectId("not json", "大王别慌张", "2024"))
    }

    @Test fun parsesLiveRexxarMobileSearchJsonAndFiltersNonVideoSubjects() {
        val rexxarTvJson = """
            {
              "banned": "",
              "contents": {
                "count": 1,
                "items": [
                  {"layout": "content", "target": {"id": "509478527", "title": "\u5927\u738b\u522b\u614c\u5f202 \u5b9a\u6863"}, "target_id": "509478527", "target_type": "topic"}
                ]
              },
              "subjects": {
                "items": [
                  {
                    "layout": "subject",
                    "target": {
                      "id": "36665465",
                      "rating": {"count": 60505, "max": 10, "value": 7.8},
                      "title": "\u5927\u738b\u522b\u614c\u5f20",
                      "year": "2024"
                    },
                    "target_id": "36665465",
                    "target_type": "tv",
                    "type_name": "\u7535\u89c6\u5267"
                  },
                  {
                    "layout": "subject",
                    "target": {
                      "id": "37006325",
                      "rating": {"count": 0, "max": 10, "value": 0},
                      "title": "\u5927\u738b\u522b\u614c\u5f202",
                      "year": "2026"
                    },
                    "target_id": "37006325",
                    "target_type": "tv"
                  }
                ]
              }
            }
        """.trimIndent()
        assertEquals("36665465", parseDoubanSuggestBestSubjectId(rexxarTvJson, "大王别慌张", "2024"))
        assertEquals("37006325", parseDoubanSuggestBestSubjectId(rexxarTvJson, "大王别慌张2", "2026"))

        val rexxarBookOnlyJson = """
            {
              "subjects": {
                "items": [
                  {
                    "layout": "subject",
                    "target": {"id": "1829226", "title": "\u8096\u7533\u514b\u7684\u6551\u8d4e", "rating": {"value": 9.1}},
                    "target_id": "1829226",
                    "target_type": "book"
                  }
                ]
              }
            }
        """.trimIndent()
        assertNull(parseDoubanSuggestBestSubjectId(rexxarBookOnlyJson, "肖申克的救赎", "1994"))
    }

    @Test fun resolvesDirectUrlsBareDomainsAndEngineQueries() {
        assertEquals(
            "https://m.douban.com/movie/subject/36207519/",
            resolveBrowserInputUrl("https://m.douban.com/movie/subject/36207519/", BrowserSearchEngine.DOUBAN),
        )
        assertEquals(
            "https://movie.douban.com/subject/36207519/",
            resolveBrowserInputUrl("movie.douban.com/subject/36207519/", BrowserSearchEngine.BING),
        )
        assertEquals(
            "https://m.douban.com/search/?query=%E5%A4%A7%E7%8E%8B%E5%88%AB%E6%85%8C%E5%BC%A0",
            resolveBrowserInputUrl("大王别慌张", BrowserSearchEngine.DOUBAN),
        )
        assertEquals(
            "https://cn.bing.com/search?q=%E5%A4%A7%E7%8E%8B%E5%88%AB%E6%85%8C%E5%BC%A0%20%E7%BB%93%E5%B1%80",
            resolveBrowserInputUrl("大王别慌张 结局", BrowserSearchEngine.BING),
        )
        assertEquals(
            "https://m.baidu.com/s?word=%E7%BB%86%E8%8A%82%E8%A7%A3%E6%9E%90",
            resolveBrowserInputUrl("细节解析", BrowserSearchEngine.BAIDU),
        )
        assertEquals("", resolveBrowserInputUrl("   ", BrowserSearchEngine.DOUBAN))
    }

    @Test fun sanitizesNavigationUrlsToKeepUsersInsideBrowser() {
        assertEquals(
            BrowserNavDecision.Allow,
            sanitizeBrowserNavigationUrl("https://m.douban.com/movie/subject/36207519/"),
        )
        assertEquals(
            BrowserNavDecision.Allow,
            sanitizeBrowserNavigationUrl("https://accounts.douban.com/passport/login"),
        )
        assertEquals(
            BrowserNavDecision.RedirectTo("https://m.douban.com/movie/subject/36207519/comments"),
            sanitizeBrowserNavigationUrl(
                "https://m.douban.com/to_app?copy_open=1&url=https%3A%2F%2Fm.douban.com%2Fmovie%2Fsubject%2F36207519%2Fcomments",
            ),
        )
        assertEquals(BrowserNavDecision.Block, sanitizeBrowserNavigationUrl("https://m.douban.com/to_app?copy_open=1"))
        assertEquals(BrowserNavDecision.Block, sanitizeBrowserNavigationUrl("douban://douban.com/movie/36207519"))
        assertEquals(BrowserNavDecision.Block, sanitizeBrowserNavigationUrl("intent://scan/#Intent;end"))
    }

    @Test fun pagerArbitrationHandsBackRightSwipeOnlyAtLeftEdge() {
        assertTrue(shouldLetParentPagerIntercept(dx = 48f, dy = 8f, touchSlop = 24f, canScrollLeft = false))
        assertFalse(shouldLetParentPagerIntercept(dx = 48f, dy = 8f, touchSlop = 24f, canScrollLeft = true))
        assertFalse(shouldLetParentPagerIntercept(dx = -48f, dy = 8f, touchSlop = 24f, canScrollLeft = false))
        assertFalse(shouldLetParentPagerIntercept(dx = 30f, dy = 40f, touchSlop = 24f, canScrollLeft = false))
        assertFalse(shouldLetParentPagerIntercept(dx = 16f, dy = 2f, touchSlop = 24f, canScrollLeft = false))
    }

    @Test fun formatsDisplayLabelGracefully() {
        assertEquals("大王别慌张 (豆瓣)", formatBrowserDisplayLabel("大王别慌张 (豆瓣)", "https://m.douban.com/movie/subject/36207519/", "大王别慌张"))
        assertEquals("m.douban.com", formatBrowserDisplayLabel("", "https://m.douban.com/movie/subject/36207519/", "大王别慌张"))
        assertEquals("豆瓣 · 大王别慌张", formatBrowserDisplayLabel("about:blank", "", "大王别慌张"))
    }
}
