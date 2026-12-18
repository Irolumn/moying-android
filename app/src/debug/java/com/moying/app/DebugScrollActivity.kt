package com.moying.app

import android.os.Bundle
import androidx.activity.ComponentActivity
import androidx.activity.compose.setContent
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.statusBarsPadding
import androidx.compose.foundation.lazy.grid.LazyGridState
import androidx.compose.foundation.lazy.grid.rememberLazyGridState
import androidx.compose.foundation.pager.HorizontalPager
import androidx.compose.foundation.pager.rememberPagerState
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.SideEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.Rect
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.input.nestedscroll.nestedScroll
import androidx.compose.ui.layout.boundsInWindow
import androidx.compose.ui.layout.onGloballyPositioned
import androidx.compose.ui.unit.dp

/** Production grid, cards, pager, navigation and backdrop. No subscriptions or saved history. */
class DebugScrollActivity : ComponentActivity() {
    internal var styleChanged by mutableStateOf(false)
    internal var grid: LazyGridState? = null
    internal var activePage: Int? = null
    internal var nav = Rect.Zero
    private val catalog = object : MovieRepository {
        override val categories = listOf("电影", "剧集", "动漫")
        private val films = List(96) { i ->
            Movie("scroll-$i", "演示影片 第 ${i + 1} 部", "电影", "2026", "中国", "剧情", "8.5",
                "已完结", "", "", "", 1, 300_000L)
        }
        override val history = films.mapIndexed { i, film ->
            WatchHistory(film.id, 1, 65_000L, film.durationMillis, System.currentTimeMillis() - i * 3000L)
        }
        override fun getMovies(page: Int, category: String, query: String) = MoviePage(films, false)
        override fun getMovie(id: String) = films.firstOrNull { it.id == id }
        override fun saveHistory(record: WatchHistory) = Unit
        override fun deleteHistory(movieId: String) = Unit
        override fun clearHistory() = Unit
    }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        setContent {
            val state = rememberHomeState(catalog)
            val library = rememberLazyGridState()
            val panels = rememberCapsulePanelState()
            val pager = rememberPagerState { Theme.PagerMotion.PageCount }
            val navigation = rememberScreenPagerState(pager)
            val selected = Theme.PagerMotion.PageNames[navigation.targetPage]
            val scroll = rememberScrollNavigationState(true, selected)
            val backdrop = rememberPageBackdrop(true, page = selected, shareRenderedPage = true)
            val wallpaper = rememberAmbientBackdrop()
            val tuning = remember(styleChanged) {
                mutableStateOf(if (styleChanged) GlassTuning(blur = .05f, transparency = .94f) else GlassTuning())
            }
            val visible = if (navigation.committedPage == Theme.PagerMotion.HistoryPage) library else state.gridState
            SideEffect {
                grid = visible
                activePage = navigation.activePage
            }
            CompositionLocalProvider(
                LocalPageBackdrop provides backdrop,
                LocalAmbientBackdrop provides wallpaper,
                LocalGlassTuning provides tuning,
            ) {
                Box(Modifier.fillMaxSize()) {
                    PageBackdropHost(backdrop, Modifier.fillMaxSize().nestedScroll(scroll.connection)) {
                        AmbientBackdropHost(wallpaper, Modifier.fillMaxSize()) {
                            Box(Modifier.fillMaxSize().background(Brush.verticalGradient(
                                listOf(Color(0xFF20294B), Color(0xFF614565), Color(0xFF173833)),
                            )))
                        }
                        HorizontalPager(
                            state = pager, modifier = Modifier.fillMaxSize().statusBarsPadding(),
                            userScrollEnabled = false, pageNestedScrollConnection = NavigationOnlyPageConnection,
                            beyondViewportPageCount = Theme.PagerMotion.AdjacentPages,
                        ) { index ->
                            CompositionLocalProvider(LocalPageActive provides (navigation.activePage == index)) {
                                when (index) {
                                    Theme.PagerMotion.HomePage -> HomeScreen(catalog, state, { _, _ -> }, panels, tuning, tuning, bottomPadding = 100.dp)
                                    Theme.PagerMotion.HistoryPage -> HistoryScreen(
                                        catalog, { _, _ -> }, bottomPadding = 100.dp, listState = library,
                                        sectionPager = rememberPagerState { 3 },
                                        favoritesGridState = rememberLazyGridState(), offlineGridState = rememberLazyGridState(),
                                        switcherGlassTuning = tuning,
                                    )
                                    else -> Box(Modifier.fillMaxSize())
                                }
                            }
                        }
                    }
                    Box(Modifier.align(Alignment.BottomCenter).onGloballyPositioned { nav = it.boundsInWindow() }) {
                        BottomNavigation(
                            selected, { navigation.navigateTo(Theme.PagerMotion.PageNames.indexOf(it)) },
                            scroll, navigation.position, navigation::beginDrag, navigation::dragTo,
                            navigation::finishDrag, navigation::cancelDrag, pageScrollState = visible,
                        )
                    }
                }
            }
        }
    }
}
