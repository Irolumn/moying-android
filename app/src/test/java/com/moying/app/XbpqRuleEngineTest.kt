package com.moying.app

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertTrue
import org.junit.Test
import java.util.Base64

class XbpqRuleEngineTest {

    @Test
    fun parseRule_supportsBothCategoryFormatsHeadersAndUrlTemplates() {
        val gimyJson = """
            {
              "站名": "Gimy剧迷2",
              "主页url": "https://gimytw.cc/",
              "请求头": "User-Agent${'$'}CustomUA/1.0#Referer${'$'}https://gimytw.cc/",
              "嗅探词": "/index.m3u8#.mp4",
              "分类url": "https://gimytw.cc/{cateId}/?page={catePg};;akx",
              "分类": "电视剧&电影&动漫",
              "分类值": "drama&movie&anime",
              "搜索url": "/search?q={wd}"
            }
        """.trimIndent()
        val rule = XbpqRuleEngine.parseRule(gimyJson)
        assertNotNull(rule)
        assertEquals("Gimy剧迷2", rule!!.siteName)
        assertEquals("CustomUA/1.0", rule.headers["User-Agent"])
        assertEquals(listOf(XbpqCategory("drama", "电视剧"), XbpqCategory("movie", "电影"), XbpqCategory("anime", "动漫")), rule.categories)
        assertEquals("https://gimytw.cc/movie/?page=2", XbpqRuleEngine.buildCategoryUrl(rule, "movie", 2))
        assertEquals("https://gimytw.cc/search?q=%E4%B8%89%E4%BD%93", XbpqRuleEngine.buildSearchUrl(rule, "三体"))
        assertEquals(listOf("/index.m3u8", ".mp4"), rule.sniffKeywords)
    }

    @Test
    fun parseListAndDetail_extractsItemsRoutesOrderingAndSniffResolvers() {
        val ruleJson = """
            {
              "站名": "麻花示例",
              "主页url": "https://mh.example.com",
              "二次截取": "<section class=\"list\">&&</section>",
              "数组": "<div class=\"card\">&&</div>",
              "标题": "title=\"&&\"",
              "图片": "data-original=\"&&\"",
              "链接": "href=\"&&\"",
              "副标题": "<span class=\"sub\">&&</span>",
              "简介": "<p class=\"desc\">&&</p>",
              "线路数组": "<li class=\"tab\">&&</li>[不包含:有广][排序:BF>FF]",
              "线路标题": ">&&</a>",
              "播放数组": "<ul class=\"eps\">&&</ul>",
              "播放列表": "<li&&</li>",
              "播放标题": ">&&</a>",
              "播放链接": "href=\"&&\"",
              "嗅探词": ".m3u8#.mp4",
              "分类url": "https://mh.example.com/type/{cateId}-{catePg}/",
              "分类": "电视剧${'$'}1#电影${'$'}2"
            }
        """.trimIndent()
        val rule = XbpqRuleEngine.parseRule(ruleJson)!!

        val listHtml = """
            <header><div class="card"><a href="/">nav</a></div></header>
            <section class="list">
              <div class="card"><a href="/vod/101.html" title="流浪地球" data-original="/pic/101.jpg"><span class="sub">HD中字</span></a></div>
              <div class="card"><a href="/vod/102.html" title="三体" data-original="https://img.example.com/102.jpg"><span class="sub">更新至30集</span></a></div>
            </section>
        """.trimIndent()
        val list = XbpqRuleEngine.parseListPage(rule, listHtml, "https://mh.example.com/type/1-1/")
        assertEquals(2, list.size)
        assertEquals("流浪地球", list[0].title)
        assertEquals("https://mh.example.com/vod/101.html", list[0].detailUrl)
        assertEquals("https://mh.example.com/pic/101.jpg", list[0].posterUrl)
        assertEquals("HD中字", list[0].subtitle)

        val detailHtml = """
            <p class="desc">太阳即将毁灭，人类开启<b>流浪地球</b>计划。</p>
            <li class="tab"><a href="#">FF线路</a></li>
            <li class="tab"><a href="#">不卡有广</a></li>
            <li class="tab"><a href="#">BF极速</a></li>
            <ul class="eps"><li><a href="/play/101-1-1.html">第01集</a></li><li><a href="/play/101-1-2.html">第02集</a></li></ul>
            <ul class="eps"><li><a href="/play/101-ad-1.html">广告线路</a></li></ul>
            <ul class="eps"><li><a href="/play/101-2-1.html">HD</a></li></ul>
        """.trimIndent()
        val detail = XbpqRuleEngine.parseDetailPage(rule, detailHtml, "https://mh.example.com/vod/101.html")
        assertEquals("太阳即将毁灭，人类开启 流浪地球 计划。", detail.synopsis)
        assertEquals(2, detail.routes.size)
        // [不包含:有广] 应连同对应索引的播放列表一起跳过，[排序:BF>FF] 应把 BF 极速排在前面
        assertEquals("BF极速", detail.routes[0].name)
        assertEquals("https://mh.example.com/play/101-2-1.html", detail.routes[0].episodes[0].url)
        assertEquals("FF线路", detail.routes[1].name)
        assertEquals("https://mh.example.com/play/101-1-1.html", detail.routes[1].episodes[0].url)
        assertTrue(XbpqRuleEngine.isSniffResolver(detail.routes[1].episodes[0].resolver))
    }

    @Test
    fun extractDirectMediaFromPlayHtml_handlesPlayerAaaaEncryptModesAndFiltersAds() {
        val plainHtml = """
            <script>var player_aaaa={"flag":"play","encrypt":0,"url":"https:\/\/v.cdn.example.com\/2026\/index.m3u8?token=abc"};</script>
        """.trimIndent()
        val plain = XbpqRuleEngine.extractDirectMediaFromPlayHtml(plainHtml, "https://site.example.com/play/1.html")
        assertNotNull(plain)
        assertEquals("https://v.cdn.example.com/2026/index.m3u8?token=abc", plain!!.url)
        assertEquals("https://site.example.com/play/1.html", plain.headers["Referer"])

        val enc2Url = Base64.getEncoder().encodeToString("https%3A%2F%2Fcdn2.example.com%2Fep1.mp4".toByteArray())
        val enc2Html = """<script>var player_aaaa={"encrypt":2,"url":"$enc2Url"};</script>"""
        val enc2 = XbpqRuleEngine.extractDirectMediaFromPlayHtml(enc2Html, "https://site.example.com/play/2.html")
        assertNotNull(enc2)
        assertEquals("https://cdn2.example.com/ep1.mp4", enc2!!.url)

        assertFalse(XbpqRuleEngine.isCandidatePlayableMedia("https://cdn.example.com/script.js"))
        assertFalse(XbpqRuleEngine.isCandidatePlayableMedia("https://hm.baidu.com/hm.m3u8"))
        assertTrue(XbpqRuleEngine.isCandidatePlayableMedia("https://video.example.com/hls/index.m3u8?sign=1"))
    }
}
