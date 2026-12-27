package com.moying.app

import android.widget.Toast
import androidx.activity.compose.BackHandler
import androidx.compose.foundation.ScrollState
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.pager.HorizontalPager
import androidx.compose.foundation.pager.rememberPagerState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.runtime.*
import androidx.compose.runtime.saveable.SaveableStateHolder
import androidx.compose.runtime.saveable.rememberSaveableStateHolder
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.semantics.*
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.launch

internal enum class FilmPanel { SEARCH, PICKER, SAVED }

internal class FilmReaderState(
    initialStore: FilmReadingStore, val title: String, val detailState: SaveableStateHolder,
) {
    var store by mutableStateOf(initialStore)
    val web = FilmWebSession()
    val infoScroll = ScrollState(0)
    var browsing by mutableStateOf(false)
    var expandedControls by mutableStateOf(false)
    var reading by mutableStateOf(false)
    var showingWeb by mutableStateOf(false)
    var panel by mutableStateOf<FilmPanel?>(null)
    val coverPlayer get() = browsing && (reading || panel == FilmPanel.SEARCH || panel == FilmPanel.PICKER)
    var query by mutableStateOf("")
    var includeTitle by mutableStateOf(true)
    var engine by mutableStateOf(BrowserSearchEngine.BING)
    var expandedSynopsis by mutableStateOf(false)

    var lookup by mutableStateOf(title)
    var matches by mutableStateOf<FilmMatches?>(null)
    var request by mutableIntStateOf(0)
    var initialMatch by mutableStateOf<FilmSubject?>(null)
    private var chosen by mutableStateOf<FilmSubject?>(null)
    private var openComments by mutableStateOf<Boolean?>(null)
    val subject: FilmSubject? get() {
        chosen?.let { return it }
        val id = store.preferredSubjectId
        if (id != null) return matches?.choices?.find { it.id == id } ?: FilmSubject(id, "", "", "", "")
        return initialMatch
    }

    fun open(url: String, scroll: Int = 0) {
        web.open(url, scroll)
        showingWeb = true
        panel = null
    }

    fun pick(comments: Boolean? = null) {
        openComments = comments
        panel = FilmPanel.PICKER
    }

    fun showSubject(comments: Boolean) {
        val film = subject ?: return pick(comments)
        open(if (comments) film.commentsUrl else film.url)
    }

    fun choose(film: FilmSubject) {
        chosen = film
        store.preferSubject(film.id)
        panel = null
        openComments?.let { showSubject(it) }
    }

    fun search(words: String = "", withTitle: Boolean = true) {
        query = words
        includeTitle = withTitle
        panel = FilmPanel.SEARCH
    }

    fun details() {
        panel = null
        expandedControls = false
        reading = false
        browsing = false
    }
}

// Own the session above both the fullscreen branch and the lower pager.
@Composable
internal fun rememberFilmReader(movie: Movie): FilmReaderState {
    val context = LocalContext.current.applicationContext
    val workKey = remember(movie) { movie.workKey() }
    val store = remember(context, workKey) { FilmReadingStore(context, workKey) }
    val detailState = rememberSaveableStateHolder()
    val state = remember(context, movie.id, movie.title) {
        FilmReaderState(store, cleanTitleForDouban(movie.title), detailState)
    }
    SideEffect { state.store = store }
    DisposableEffect(state) { onDispose { state.web.release() } }
    val started = state.browsing || state.panel != null
    LaunchedEffect(state, started, state.request, movie.year) {
        if (started && state.matches == null) {
            val query = state.lookup
            val result = try {
                findFilmSubjects(query, movie.year)
            } catch (e: CancellationException) {
                throw e
            } catch (_: Exception) {
                FilmMatches(null, emptyList())
            }
            if (query == state.lookup) {
                state.matches = result
                if (query == state.title) state.initialMatch = result.best
            }
        }
    }
    return state
}

@Composable
internal fun FilmCompactControls(
    position: Long, duration: Long, playing: Boolean,
    onPlayPause: () -> Unit, onSeek: (Long) -> Unit, onExpand: () -> Unit, onFullscreen: () -> Unit,
) {
    Row(
        Modifier.fillMaxWidth().background(Theme.Colors.Background.copy(alpha = .92f)).padding(horizontal = 4.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        BrowserBarIconButton(if (playing) Theme.IconPaths.Pause else Theme.IconPaths.Play,
            if (playing) "暂停" else "播放", onPlayPause)
        AppText(formatTime(position), style = Theme.Type.NumericCaption, maxLines = 1)
        SeekBar(position, duration, onSeek, Modifier.padding(horizontal = 8.dp).height(42.dp).weight(1f))
        AppText(formatTime(duration), style = Theme.Type.NumericCaption, color = Theme.Colors.Secondary, maxLines = 1)
        BrowserBarIconButton(Theme.IconPaths.Settings, "展开播放控制", onExpand)
        BrowserBarIconButton(Theme.IconPaths.Fullscreen, "全屏播放", onFullscreen)
    }
}

private const val BookIcon = "M12 6 Q7 3 2 5 L2 19 Q7 17 12 20 Q17 17 22 19 L22 5 Q17 3 12 6 L12 20"

@Composable
private fun ReaderTab(text: String, active: Boolean, onClick: () -> Unit) {
    Box(
        Modifier.heightIn(min = 46.dp).hapticClickable(onClick = onClick)
            .semantics { role = Role.Tab; selected = active }.padding(horizontal = 9.dp),
        contentAlignment = Alignment.Center,
    ) {
        AppText(text, style = Theme.Type.Label, color = if (active) Theme.Colors.Accent else Theme.Colors.Secondary,
            maxLines = 1)
        if (active) Spacer(Modifier.align(Alignment.BottomCenter).width(30.dp).height(3.dp)
            .clip(RoundedCornerShape(2.dp)).background(Theme.Colors.Accent))
    }
}

@Composable
internal fun PlayerLowerPaneHost(
    state: FilmReaderState, episodeNumber: Int?, movie: Movie, active: Boolean, hasOpenOverlay: Boolean,
    splitLayout: Boolean, bottomPadding: Dp, modifier: Modifier = Modifier, detailPage: @Composable () -> Unit,
) = key(state) {
    val context = LocalContext.current
    val scope = rememberCoroutineScope()
    val reduced = LocalReducedMotion.current
    val pager = rememberPagerState(initialPage = if (state.browsing) 1 else 0) { 2 }
    val store = state.store
    fun switch(index: Int) {
        scope.launch {
            if (reduced) pager.scrollToPage(index) else pager.animateScrollToPage(index)
        }
    }
    LaunchedEffect(pager) {
        snapshotFlow { pager.settledPage }.collect { index ->
            if (index == 0) state.details() else state.browsing = true
        }
    }
    BackHandler(enabled = active && !hasOpenOverlay && state.browsing) {
        when {
            state.panel != null -> state.panel = null
            state.reading -> state.reading = false
            state.showingWeb -> if (!state.web.back()) state.showingWeb = false
            else -> switch(0)
        }
    }
    Column(modifier) {
        if (state.panel == null) {
            Row(Modifier.fillMaxWidth().padding(horizontal = 5.dp), verticalAlignment = Alignment.CenterVertically) {
                ReaderTab("详情 · 选集", pager.currentPage == 0) { switch(0) }
                ReaderTab("影片资料", pager.currentPage == 1) {
                    if (pager.currentPage == 1) state.showingWeb = false else switch(1)
                }
                Spacer(Modifier.weight(1f))
                if (state.browsing) {
                    if (state.expandedControls && !splitLayout && !state.reading) {
                        BrowserBarIconButton(Theme.IconPaths.ChevronDown, "收起播放控制", { state.expandedControls = false })
                    }
                    BrowserBarIconButton(Theme.IconPaths.History, "网页收藏和历史", { state.panel = FilmPanel.SAVED })
                    BrowserBarIconButton(Theme.IconPaths.Search, "搜索影片资料", { state.search() })
                    BrowserBarIconButton(if (state.reading) Theme.IconPaths.ExitFullscreen else BookIcon,
                        if (state.reading) "返回边看边查" else "展开阅读", { state.reading = !state.reading })
                } else {
                    val resume = state.showingWeb || store.history.isNotEmpty()
                    AppText(if (resume) "接着读" else "左滑查看", Modifier.hapticClickable {
                        if (!state.showingWeb) store.history.firstOrNull()?.let { state.open(it.url, it.scrollY) }
                        switch(1)
                    }.padding(horizontal = 10.dp, vertical = 12.dp), style = Theme.Type.Caption,
                        color = Theme.Colors.Secondary, maxLines = 1)
                }
            }
            FilmDivider()
        }
        HorizontalPager(
            state = pager, modifier = Modifier.weight(1f).fillMaxWidth(),
            beyondViewportPageCount = 1, userScrollEnabled = active && !hasOpenOverlay && state.panel == null,
            verticalAlignment = Alignment.Top,
        ) { page ->
            if (page == 0) {
                state.detailState.SaveableStateProvider(movie.id) { detailPage() }
            } else {
                Box(Modifier.fillMaxSize().background(Theme.Colors.Background.copy(alpha = .96f))
                    .imePadding().padding(bottom = if (splitLayout) 6.dp else bottomPadding)) {
                    when (state.panel) {
                        FilmPanel.SEARCH -> FilmSearch(state, episodeNumber)
                        FilmPanel.PICKER -> SubjectPicker(state)
                        FilmPanel.SAVED -> FilmSavedPages(state)
                        null -> if (state.showingWeb) {
                            FilmWebPane(
                                session = state.web, active = active && state.browsing && !hasOpenOverlay,
                                onClose = { state.showingWeb = false }, onSearch = { state.search() },
                                onBookmark = { url, title ->
                                    val message = when {
                                        !store.canBookmark(url) -> "本片网页收藏已满"
                                        store.toggleBookmark(url, title) -> "已收藏到本片资料"
                                        else -> "已取消网页收藏"
                                    }
                                    Toast.makeText(context, message, Toast.LENGTH_SHORT).show()
                                },
                                bookmarked = store::isBookmarked, onVisit = store::visit, modifier = Modifier.fillMaxSize(),
                            )
                        } else FilmInfoPane(state, movie, episodeNumber)
                    }
                }
            }
        }
    }
}
