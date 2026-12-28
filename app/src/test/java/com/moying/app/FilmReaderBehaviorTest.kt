package com.moying.app

import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.compositeOver
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class FilmReaderBehaviorTest {
    private class MapReadingStorage : FilmReadingStorage {
        val entries = linkedMapOf<String, String>()
        var writeCount = 0
            private set

        override fun getString(key: String): String? = entries[key]

        override fun edit(block: FilmReadingStorage.Editor.() -> Unit) {
            writeCount++
            object : FilmReadingStorage.Editor {
                override fun putString(key: String, value: String?) {
                    if (value == null) entries.remove(key) else entries[key] = value
                }

                override fun remove(key: String) {
                    entries.remove(key)
                }
            }.block()
        }
    }

    private class FakeWebHostBridge(
        private val session: FilmWebSession,
    ) : FilmWebHostBridge {
        private val stack = mutableListOf<Pair<String, String>>()
        private var cursor = -1
        override var scrollY: Int = 0
        var pendingScrollAction: Runnable? = null
            private set
        var destroyed = false
            private set
        var clearedHistory = false
            private set
        var flushedCookies = false
            private set

        fun commit(url: String, pageTitle: String) {
            while (stack.size > cursor + 1) stack.removeAt(stack.lastIndex)
            stack += url to pageTitle
            cursor = stack.lastIndex
            session.onCommittedNavigation(url, pageTitle)
        }

        override fun canGoBack(): Boolean = !destroyed && cursor > 0
        override fun canGoForward(): Boolean = !destroyed && cursor in 0 until stack.lastIndex

        override fun goBack() {
            if (!canGoBack()) return
            cursor--
            val (url, pageTitle) = stack[cursor]
            session.onCommittedNavigation(url, pageTitle)
        }

        override fun goForward() {
            if (!canGoForward()) return
            cursor++
            val (url, pageTitle) = stack[cursor]
            session.onCommittedNavigation(url, pageTitle)
        }

        override fun loadUrl(url: String) = Unit
        override fun reload() = Unit
        override fun stopLoading() = Unit
        override fun onResume() = Unit
        override fun onPause() = Unit

        override fun removePendingScrollSave(action: Runnable) {
            if (pendingScrollAction === action) pendingScrollAction = null
        }

        override fun postScrollSave(action: Runnable, delayMillis: Long) {
            pendingScrollAction = action
        }

        override fun destroy(clearHistory: Boolean, flushCookies: Boolean) {
            destroyed = true
            clearedHistory = clearHistory
            flushedCookies = flushCookies
            stack.clear()
            cursor = -1
            pendingScrollAction = null
        }
    }

    @Test
    fun deviceMediaNeverAutoQueriesFilenameAndOnlySendsExplicitlyConfirmedKeyword() = runBlocking {
        val fictionalFilename = "虚构家庭录像_周末公园_2026_1080p.mp4"
        val cleanedFilename = cleanTitleForDouban(fictionalFilename)
        val storage = MapReadingStorage()
        val store = FilmReadingStore(workKey = "source:device:fictional-hash-001", storage = storage)
        assertTrue(store.ephemeral)

        val state = FilmReaderState(
            initialStore = store,
            title = cleanedFilename,
            isDeviceMedia = true,
        )
        assertFalse(state.includeTitle)
        assertEquals("", state.lookup)

        val requestedPaths = mutableListOf<String>()
        val stubFetcher: FilmSubjectFetcher = { title, year ->
            findFilmSubjects(title, year) { path, _ ->
                requestedPaths += path
                """{"subjects":{"items":[{"target_type":"movie","target":{"id":"5313100","title":"寻龙记","year":"2010","original_title":"Sintel","rating":{"count":1111,"value":7.4}}}]}}"""
            }
        }

        // 1. 打开本机资料页：绝不自动发出文件名查询
        state.browsing = true
        assertFalse(state.syncSubjectMatches(started = true, year = "", fetcher = stubFetcher))
        assertTrue(requestedPaths.isEmpty())
        assertFalse(state.lookupLoading)

        // 2. 切换选集 / 再次触发检查：仍不自动发出查询
        assertFalse(state.syncSubjectMatches(started = true, year = "", fetcher = stubFetcher))
        assertTrue(requestedPaths.isEmpty())

        // 3. 打开空搜索面板与选条目面板：初始不勾选带入文件名，不自动联网
        state.search(episode = null)
        assertFalse(state.includeTitle)
        assertEquals("", state.activeSearchQuery())
        assertFalse(state.syncSubjectMatches(started = true, year = "", fetcher = stubFetcher))
        assertTrue(requestedPaths.isEmpty())

        state.search("幕后制作", episode = null)
        assertFalse(state.includeTitle)
        assertEquals("幕后制作", state.activeSearchQuery())

        state.pick()
        assertFalse(state.syncSubjectMatches(started = true, year = "", fetcher = stubFetcher))
        assertTrue(requestedPaths.isEmpty())

        // 4. 仅当用户主动输入并确认片名后，才仅发送用户确认词，绝不携带本机文件名
        assertTrue(state.requestSubjectLookup("寻龙记"))
        assertTrue(state.syncSubjectMatches(started = true, year = "2010", fetcher = stubFetcher))
        assertEquals(1, requestedPaths.size)
        assertTrue(requestedPaths.single().contains(encodeBrowserQuery("寻龙记")))
        assertFalse(requestedPaths.single().contains(encodeBrowserQuery(cleanedFilename)))
        assertEquals("5313100", state.matches?.best?.id)

        // 5. 本机临时媒体在会话内的搜索/浏览/选条目操作绝不落盘到持久化存储
        store.recordSearch("寻龙记 幕后制作")
        store.visit("https://m.douban.com/movie/subject/5313100/", "寻龙记", 120)
        store.preferSubject("5313100")
        store.toggleBookmark("https://m.douban.com/movie/subject/5313100/", "寻龙记")
        assertEquals(0, storage.writeCount)
        assertTrue(storage.entries.isEmpty())
    }

    @Test
    fun onlineMovieRetainsAutomaticDoubanMatchingAndLegacyEscapedJsonPersistence() = runBlocking {
        val storage = MapReadingStorage()
        val store = FilmReadingStore(workKey = "work:film:3:辛特尔:2010", storage = storage)
        assertFalse(store.ephemeral)

        val state = FilmReaderState(
            initialStore = store,
            title = cleanTitleForDouban("辛特尔 [HD]"),
            isDeviceMedia = false,
        )
        assertTrue(state.includeTitle)
        assertEquals("辛特尔", state.lookup)

        val requestedPaths = mutableListOf<String>()
        state.browsing = true
        val fetched = state.syncSubjectMatches(started = true, year = "2010") { title, year ->
            findFilmSubjects(title, year) { path, _ ->
                requestedPaths += path
                """{"subjects":{"items":[{"target_type":"movie","target":{"id":"5313100","title":"寻龙记","year":"2010","original_title":"Sintel","aka":["辛特尔"],"rating":{"count":1111,"value":7.4}}}]}}"""
            }
        }
        assertTrue(fetched)
        assertEquals(1, requestedPaths.size)
        assertEquals("寻龙记", state.subject?.title)
        assertEquals("7.4", state.subject?.rating)
        assertEquals("https://m.douban.com/movie/subject/5313100/comments", state.subject?.commentsUrl)

        // 验证与既有 Android org.json（含 \/ 转义）格式完全兼容
        store.visit("https://m.douban.com/movie/subject/5313100/comments", "寻龙记 短评", 640)
        store.toggleBookmark("https://m.douban.com/movie/subject/5313100/", "寻龙记")
        store.preferSubject("5313100")
        val legacyRecentKey = storage.entries.keys.first { it.startsWith("recent:") }
        storage.entries[legacyRecentKey] = storage.entries.getValue(legacyRecentKey).replace("/", "\\/")

        val reloaded = FilmReadingStore(workKey = "work:film:3:辛特尔:2010", storage = storage)
        assertEquals("5313100", reloaded.preferredSubjectId)
        assertEquals(
            FilmPage("https://m.douban.com/movie/subject/5313100/comments", "寻龙记 短评", 640),
            reloaded.history.single(),
        )
        assertEquals("https://m.douban.com/movie/subject/5313100/", reloaded.bookmarks.single().url)
    }

    @Test
    fun unknownDurationUsesConsistentPlaceholderAndPreservesElapsedPosition() {
        assertFalse(hasKnownDuration(0L))
        assertFalse(hasKnownDuration(-500L))
        assertTrue(hasKnownDuration(888_000L))

        assertEquals("--:--", formatDurationOrPlaceholder(0L))
        assertEquals("--:--", formatDurationOrPlaceholder(-1L))
        assertEquals("14:48", formatDurationOrPlaceholder(888_000L))

        // 00:12 恢复播放但总时长未知时，不显示虚假的 00:00，保留已知已播进度
        assertEquals("00:12，总时长未知", formatSeekAccessibilityState(12_000L, 0L, 0f))
        assertEquals("00:12，总时长 14:48", formatSeekAccessibilityState(12_000L, 888_000L, 12_000f / 888_000f))
    }

    @Test
    fun searchLocksOpeningEpisodeAcrossAutoNextAndOnlyUpdatesAfterReopen() {
        val storage = MapReadingStorage()
        val seriesState = FilmReaderState(
            initialStore = FilmReadingStore("work:series:5:大王别慌张:2024", storage),
            title = "大王别慌张",
            isDeviceMedia = false,
        )

        // 第 3 集打开「第 3 集剧情」
        seriesState.search("剧情解析", episode = 3)
        assertEquals(3, seriesState.searchEpisode)
        assertEquals("大王别慌张 第3集 剧情解析", seriesState.activeSearchQuery())

        // 后台自动连播到第 4 集时，正在编辑的搜索保持锁定第 3 集（含切换快捷词）
        seriesState.applySearchShortcut("结局解析")
        assertEquals(3, seriesState.searchEpisode)
        assertEquals("大王别慌张 第3集 结局解析", seriesState.activeSearchQuery())

        // 用户取消带入、手输其他集号或粘贴网址时尊重原输入
        seriesState.includeTitle = false
        assertEquals("结局解析", seriesState.activeSearchQuery())
        seriesState.includeTitle = true
        seriesState.query = "第6集 彩蛋"
        assertEquals("大王别慌张 第6集 彩蛋", seriesState.activeSearchQuery())
        seriesState.query = "https://m.douban.com/movie/subject/36665465/"
        assertEquals("https://m.douban.com/movie/subject/36665465/", seriesState.activeSearchQuery())

        // 关闭搜索后在第 4 集新建搜索，才带入第 4 集
        seriesState.closePanel()
        assertNull(seriesState.searchEpisode)
        seriesState.search("剧情解析", episode = 4)
        assertEquals(4, seriesState.searchEpisode)
        assertEquals("大王别慌张 第4集 剧情解析", seriesState.activeSearchQuery())

        // 电影不追加集号
        val movieState = FilmReaderState(
            initialStore = FilmReadingStore("work:film:3:辛特尔:2010", storage),
            title = "辛特尔",
            isDeviceMedia = false,
        )
        movieState.search("幕后制作", episode = null)
        assertNull(movieState.searchEpisode)
        assertEquals("辛特尔 幕后制作", movieState.activeSearchQuery())
    }

    @Test
    fun safeTopicsKeepTheLockedEpisodeAndCommentsStayOutOfSuggestions() {
        val topics = filmTopics(series = true, animation = true)
        assertEquals(listOf("演员与角色", "本集插曲", "取景地"), topics.take(3))
        assertTrue(topics.contains("配音与主创"))
        assertFalse(filmTopics(false, false).contains("本集插曲"))
        assertTrue(topics.none { spoilerWarning(it, 3) != null })
        val reader = FilmReaderState(FilmReadingStore("work:3", MapReadingStorage()), "大王别慌张")
        reader.search("演员与角色", episode = 3)
        reader.applySearchShortcut("插曲 歌名")
        assertEquals("大王别慌张 第3集 插曲 歌名", reader.activeSearchQuery())
        assertNull(spoilerWarning(reader.activeSearchQuery(), 3))
        reader.applySearchShortcut("第 四 集 取景地")
        assertEquals("大王别慌张 第 四 集 取景地", reader.activeSearchQuery())
        assertTrue(spoilerWarning(reader.activeSearchQuery(), 3)?.contains("第 4 集") == true)
        assertNull(spoilerWarning("第2集 取景地", 3))
        for (words in listOf("结局解析", "后续剧情", "豆瓣短评", "S02E06 配乐", "https://m.douban.com/movie/subject/1/comments")) {
            assertTrue(spoilerWarning(words, 3) != null)
        }
        assertEquals(3, reader.searchEpisode)
        assertTrue(reader.store.searches.isEmpty())
    }

    @Test
    fun clearingHistoryResetsWebSessionPreventsRewriteAndPreservesBookmarksAndOtherFilms() {
        val storage = MapReadingStorage()
        val storeA = FilmReadingStore("work:film:3:辛特尔:2010", storage)
        val storeOther = FilmReadingStore("work:film:3:大雄兔:2008", storage)
        storeOther.visit("https://m.douban.com/movie/subject/3075287/", "大雄兔", 180)
        storeOther.recordSearch("大雄兔 配乐")

        val state = FilmReaderState(initialStore = storeA, title = "辛特尔", isDeviceMedia = false)
        val bridge1 = FakeWebHostBridge(state.web)
        state.web.attachBridge(bridge1)
        state.web.setActive(true, storeA::visit)

        val urlA = "https://m.douban.com/movie/subject/5313100/"
        val urlB = "https://m.douban.com/movie/subject/5313100/comments"
        state.choose(FilmSubject("5313100", "寻龙记", "2010", "Sintel", "7.4"))
        state.open(urlA)
        state.web.dispatchPendingLoad()
        bridge1.commit(urlA, "寻龙记")
        storeA.toggleBookmark(urlA, "寻龙记")
        bridge1.scrollY = 240
        state.web.onScrollChanged()

        // 从 A 打开 B 并排队一个延迟滚动保存任务
        state.open(urlB)
        state.web.dispatchPendingLoad()
        bridge1.commit(urlB, "寻龙记 短评")
        bridge1.scrollY = 520
        state.web.onScrollChanged()
        val stalePendingScroll = bridge1.pendingScrollAction
        storeA.recordSearch("寻龙记 短评")

        assertTrue(state.web.hasBack)
        assertTrue(state.showingWeb)
        assertTrue(state.canResumeReading)
        assertEquals(2, storeA.history.size)

        // 清空本片历史
        state.clearHistory()

        assertTrue(bridge1.destroyed)
        assertTrue(bridge1.clearedHistory)
        assertFalse(bridge1.flushedCookies)
        assertNull(bridge1.pendingScrollAction)
        assertFalse(state.showingWeb)
        assertFalse(state.canResumeReading)
        assertFalse(state.web.hasBack)
        assertFalse(state.web.hasForward)
        assertEquals("", state.web.address)
        assertFalse(state.web.back())
        assertTrue(storeA.history.isEmpty())
        assertTrue(storeA.searches.isEmpty())

        // 即使旧滚动回调或面板重绑/失活触发，也绝不把旧网页回写进历史
        stalePendingScroll?.run()
        state.web.setActive(false, null)
        state.web.setActive(true, storeA::visit)
        assertTrue(storeA.history.isEmpty())

        // 重载持久化存储：保留网页收藏、手选条目与其他影片记录
        val reloadedA = FilmReadingStore("work:film:3:辛特尔:2010", storage)
        assertTrue(reloadedA.history.isEmpty())
        assertTrue(reloadedA.searches.isEmpty())
        assertEquals("5313100", reloadedA.preferredSubjectId)
        assertEquals(listOf(urlA), reloadedA.bookmarks.map { it.url })

        val reloadedOther = FilmReadingStore("work:film:3:大雄兔:2008", storage)
        assertEquals(1, reloadedOther.history.size)
        assertEquals(listOf("大雄兔 配乐"), reloadedOther.searches)

        // 清空后仍可打开收藏或新访问页面并重新记录
        val bridge2 = FakeWebHostBridge(state.web)
        state.web.setActive(true, storeA::visit)
        val urlC = "https://m.douban.com/movie/subject/5313100/reviews"
        state.open(urlC)
        state.web.attachBridge(bridge2)
        state.web.dispatchPendingLoad()
        bridge2.commit(urlC, "寻龙记 影评")
        assertTrue(state.showingWeb)
        assertFalse(state.web.hasBack)
        assertEquals(listOf(urlC), storeA.history.map { it.url })
    }

    @Test
    fun filmReaderBottomPaddingAvoidsStackingNavSafeAreaAboveKeyboard() {
        // 键盘关闭：保留导航栏安全区
        assertEquals(64f, resolveFilmReaderBottomPaddingDp(imeBottomDp = 0f, navBottomPaddingDp = 64f, splitLayout = false), 0.01f)
        // 键盘弹起：仅按键盘高度让位，不再把 64dp 叠在键盘上方
        assertEquals(300f, resolveFilmReaderBottomPaddingDp(imeBottomDp = 300f, navBottomPaddingDp = 64f, splitLayout = false), 0.01f)
        // 分栏模式关闭/开启键盘
        assertEquals(6f, resolveFilmReaderBottomPaddingDp(imeBottomDp = 0f, navBottomPaddingDp = 64f, splitLayout = true), 0.01f)
        assertEquals(280f, resolveFilmReaderBottomPaddingDp(imeBottomDp = 280f, navBottomPaddingDp = 64f, splitLayout = true), 0.01f)
    }

    @Test
    fun compactVideoPillsKeepWcagContrastOnPureWhiteAndYellowFrames() {
        val brightBackdrops = listOf(Color.White, Color.Yellow, Color.Cyan)
        val pillInks = listOf(
            Theme.Colors.OnMedia,
            VideoOverlayTokens.CompactPillSeekForward,
            VideoOverlayTokens.CompactPillSeekBackward,
            VideoOverlayTokens.CompactPillBoostAccent,
            VideoOverlayTokens.CompactPillDanger,
        )
        for (backdrop in brightBackdrops) {
            val effectiveBg = VideoOverlayTokens.CompactPillScrim.compositeOver(backdrop)
            for (ink in pillInks) {
                val ratio = ThemeContrast.ratio(ink, effectiveBg)
                assertTrue("Ink $ink on $backdrop composite $effectiveBg has low contrast: $ratio", ratio >= 4.5f)
            }
        }
    }
}
