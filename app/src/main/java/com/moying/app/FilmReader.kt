package com.moying.app

import android.widget.Toast
import androidx.activity.compose.BackHandler
import androidx.compose.foundation.ScrollState
import androidx.compose.foundation.background
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.rememberScrollState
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
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.semantics.*
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.launch

internal enum class FilmPanel { SEARCH, PICKER, SAVED }

/**
 * 计算资料/搜索面板底部留白：
 * 键盘弹起时仅按软键盘高度让位，不再叠加上层导航栏安全区，避免键盘上方出现多余裁切空带；
 * 键盘收起后恢复导航栏安全区。
 */
internal fun resolveFilmReaderBottomPaddingDp(
    imeBottomDp: Float,
    navBottomPaddingDp: Float,
    splitLayout: Boolean,
): Float {
    val restingBottom = if (splitLayout) 6f else navBottomPaddingDp.coerceAtLeast(0f)
    return maxOf(imeBottomDp.coerceAtLeast(0f), restingBottom)
}

internal class FilmReaderState(
    initialStore: FilmReadingStore,
    val title: String,
    val detailState: SaveableStateHolder? = null,
    val isDeviceMedia: Boolean = false,
) {
    var store by mutableStateOf(initialStore)
    val web = FilmWebSession()
    val infoScroll = ScrollState(0)
    var browsing by mutableStateOf(false)
    var chatting by mutableStateOf(false)
    var expandedControls by mutableStateOf(false)
    var reading by mutableStateOf(false)
    var showingWeb by mutableStateOf(false)
    var panel by mutableStateOf<FilmPanel?>(null)
    val coverPlayer get() = browsing && (reading || panel == FilmPanel.SEARCH || panel == FilmPanel.PICKER)
    var query by mutableStateOf("")
    var includeTitle by mutableStateOf(!isDeviceMedia)
    var searchEpisode by mutableStateOf<Int?>(null)
        private set
    var engine by mutableStateOf(BrowserSearchEngine.BING)

    var lookup by mutableStateOf(if (isDeviceMedia) "" else title)
    var matches by mutableStateOf<FilmMatches?>(null)
    var request by mutableIntStateOf(0)
    var lookupLoading by mutableStateOf(false)
        private set
    var initialMatch by mutableStateOf<FilmSubject?>(null)
    private var chosen by mutableStateOf<FilmSubject?>(null)
    private var openComments by mutableStateOf<Boolean?>(null)
    val chosenTitle: String get() = chosen?.title?.takeIf { it.isNotBlank() }.orEmpty()
    val searchTitle: String get() = if (isDeviceMedia) chosenTitle.ifBlank { title } else title
    val canResumeReading: Boolean get() = showingWeb || store.history.isNotEmpty()
    val subject: FilmSubject? get() {
        chosen?.let { return it }
        val id = store.preferredSubjectId
        if (id != null) return matches?.choices?.find { it.id == id } ?: FilmSubject(id, "", "", "", "")
        return initialMatch
    }

    fun activeSearchQuery(): String = filmQuery(query, searchTitle, searchEpisode, includeTitle)

    fun shouldFetchSubjects(started: Boolean): Boolean {
        if (!started || matches != null) return false
        if (isDeviceMedia) return request > 0 && lookup.isNotBlank()
        return lookup.isNotBlank()
    }

    fun requestSubjectLookup(rawQuery: String): Boolean {
        val clean = rawQuery.trim()
        if (clean.isBlank()) return false
        lookup = clean
        matches = null
        request++
        return true
    }

    suspend fun syncSubjectMatches(
        started: Boolean,
        year: String,
        fetcher: FilmSubjectFetcher = ::findFilmSubjects,
    ): Boolean {
        if (!shouldFetchSubjects(started)) {
            lookupLoading = false
            return false
        }
        val activeQuery = lookup
        val activeRequest = request
        lookupLoading = true
        return try {
            val result = try {
                fetcher(activeQuery, year)
            } catch (e: CancellationException) {
                throw e
            } catch (_: Exception) {
                FilmMatches(null, emptyList())
            }
            if (activeQuery == lookup && activeRequest == request) {
                matches = result
                if (!isDeviceMedia && activeQuery == title) initialMatch = result.best
            }
            true
        } finally {
            if (activeQuery == lookup && activeRequest == request) {
                lookupLoading = false
            }
        }
    }

    fun closePanel() {
        if (panel == FilmPanel.SEARCH) searchEpisode = null
        panel = null
    }

    fun open(url: String, scroll: Int = 0) {
        web.open(url, scroll)
        showingWeb = true
        closePanel()
    }

    fun pick(comments: Boolean? = null) {
        openComments = comments
        searchEpisode = null
        panel = FilmPanel.PICKER
    }

    fun showSubject(comments: Boolean) {
        val film = subject ?: return pick(comments)
        open(if (comments) film.commentsUrl else film.url)
    }

    fun choose(film: FilmSubject) {
        chosen = film
        store.preferSubject(film.id)
        closePanel()
        openComments?.let { showSubject(it) }
    }

    fun search(words: String = "", withTitle: Boolean = !isDeviceMedia, episode: Int? = null) {
        query = words
        includeTitle = withTitle
        searchEpisode = episode
        panel = FilmPanel.SEARCH
    }

    fun applySearchShortcut(words: String, withTitle: Boolean = !isDeviceMedia) {
        query = words
        includeTitle = withTitle
        panel = FilmPanel.SEARCH
    }

    fun clearHistory() {
        store.clearHistory()
        web.clearHistory()
        showingWeb = false
    }

    fun details() {
        closePanel()
        expandedControls = false
        reading = false
        browsing = false
        chatting = false
    }
}

// Own the session above both the fullscreen branch and the lower pager.
@Composable
internal fun rememberFilmReader(movie: Movie): FilmReaderState {
    val context = LocalContext.current.applicationContext
    val isDeviceMedia = movie.id.isDeviceMovieId()
    val workKey = remember(movie) { movie.workKey() }
    val store = remember(context, workKey, isDeviceMedia) {
        FilmReadingStore(context, workKey, ephemeral = isDeviceMedia)
    }
    val detailState = rememberSaveableStateHolder()
    val state = remember(context, movie.id, movie.title, isDeviceMedia) {
        FilmReaderState(
            initialStore = store,
            title = cleanTitleForDouban(movie.title),
            detailState = detailState,
            isDeviceMedia = isDeviceMedia,
        )
    }
    SideEffect { state.store = store }
    DisposableEffect(state) { onDispose { state.web.release() } }
    val started = state.browsing || state.panel != null
    LaunchedEffect(state, started, state.request, movie.year) {
        state.syncSubjectMatches(started = started, year = movie.year)
    }
    return state
}

@Composable
internal fun FilmCompactControls(
    position: Long, duration: Long, playing: Boolean,
    onPlayPause: () -> Unit, onSeek: (Long) -> Unit, onExpand: () -> Unit, onFullscreen: () -> Unit,
    showExpand: Boolean = true,
) {
    val knownDuration = hasKnownDuration(duration)
    val safeSeek: (Long) -> Unit = { target ->
        if (knownDuration) onSeek(target)
    }
    Row(
        Modifier.fillMaxWidth().background(Theme.Colors.Background.copy(alpha = .92f)).padding(horizontal = 4.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        BrowserBarIconButton(if (playing) Theme.IconPaths.Pause else Theme.IconPaths.Play,
            if (playing) "暂停" else "播放", onPlayPause)
        AppText(formatTime(position), style = Theme.Type.NumericCaption, maxLines = 1)
        SeekBar(position, duration, safeSeek, Modifier.padding(horizontal = 8.dp).height(42.dp).weight(1f))
        AppText(
            formatDurationOrPlaceholder(duration),
            style = Theme.Type.NumericCaption,
            color = Theme.Colors.Secondary,
            maxLines = 1,
        )
        if (showExpand) BrowserBarIconButton(Theme.IconPaths.Settings, "展开播放控制", onExpand)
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
    splitLayout: Boolean, bottomPadding: Dp, modifier: Modifier = Modifier,
    chatPage: @Composable () -> Unit, detailPage: @Composable () -> Unit,
) = key(state) {
    val context = LocalContext.current
    val density = LocalDensity.current
    val scope = rememberCoroutineScope()
    val reduced = LocalReducedMotion.current
    val pager = rememberPagerState(initialPage = when {
        state.chatting -> 2
        state.browsing -> 1
        else -> 0
    }) { 3 }
    val store = state.store
    val aiPersona = AiPersonaStore.rememberCurrent()
    val chatTabLabel = if (aiPersona.displayName.length <= 3) "${aiPersona.displayName}聊片" else "聊剧情"
    fun switch(index: Int) {
        scope.launch {
            if (reduced) pager.scrollToPage(index) else pager.animateScrollToPage(index)
        }
    }
    LaunchedEffect(pager) {
        snapshotFlow { pager.settledPage }.collect { index ->
            if (index == 1) {
                state.chatting = false
                state.browsing = true
            } else {
                state.details()
                state.chatting = index == 2
            }
        }
    }
    LaunchedEffect(state.chatting) {
        if (state.chatting && pager.currentPage != 2) switch(2)
    }
    BackHandler(enabled = active && !hasOpenOverlay && (state.browsing || state.chatting)) {
        when {
            state.chatting -> switch(0)
            state.panel != null -> state.closePanel()
            state.reading -> state.reading = false
            state.showingWeb -> if (!state.web.back()) state.showingWeb = false
            else -> switch(0)
        }
    }
    Column(modifier) {
        if (state.panel == null) {
            Row(Modifier.fillMaxWidth().padding(horizontal = 5.dp), verticalAlignment = Alignment.CenterVertically) {
                Row(Modifier.weight(1f).horizontalScroll(rememberScrollState())) {
                    ReaderTab(if (state.browsing) "选集" else "详情 · 选集", pager.currentPage == 0) { switch(0) }
                    ReaderTab("影片资料", pager.currentPage == 1) {
                        if (pager.currentPage == 1) state.showingWeb = false else switch(1)
                    }
                    ReaderTab(chatTabLabel, pager.currentPage == 2) { switch(2) }
                }
                if (state.browsing) {
                    if (state.expandedControls && !splitLayout && !state.reading) {
                        BrowserBarIconButton(Theme.IconPaths.ChevronDown, "收起播放控制", { state.expandedControls = false })
                    }
                    BrowserBarIconButton(Theme.IconPaths.History, "网页收藏和历史", { state.panel = FilmPanel.SAVED })
                    BrowserBarIconButton(Theme.IconPaths.Search, "搜索影片资料", { state.search(episode = episodeNumber) })
                    BrowserBarIconButton(if (state.reading) Theme.IconPaths.ExitFullscreen else BookIcon,
                        if (state.reading) "返回边看边查" else "展开阅读", { state.reading = !state.reading })
                } else if (!state.chatting) {
                    val resume = state.canResumeReading
                    AppText(if (resume) "接着读" else "左滑查看", Modifier.hapticClickable {
                        if (!state.showingWeb) store.history.firstOrNull()?.let { state.open(it.url, it.scrollY) }
                        switch(1)
                    }.padding(horizontal = 10.dp, vertical = 12.dp), style = Theme.Type.Caption,
                        color = Theme.Colors.Secondary, maxLines = 1)
                }
            }
            FilmDivider()
        }
        val imeBottomDp = with(density) { WindowInsets.ime.getBottom(density).toDp() }
        val readerBottomPadding = resolveFilmReaderBottomPaddingDp(
            imeBottomDp = imeBottomDp.value,
            navBottomPaddingDp = bottomPadding.value,
            splitLayout = splitLayout,
        ).dp
        HorizontalPager(
            state = pager, modifier = Modifier.weight(1f).fillMaxWidth(),
            beyondViewportPageCount = 1, userScrollEnabled = active && !hasOpenOverlay && state.panel == null,
            verticalAlignment = Alignment.Top,
        ) { page ->
            if (page == 0) {
                state.detailState?.SaveableStateProvider(movie.id) { detailPage() } ?: detailPage()
            } else if (page == 2) {
                Box(Modifier.fillMaxSize().background(Theme.Colors.Background.copy(alpha = .96f))
                    .padding(bottom = readerBottomPadding)) {
                    if (pager.currentPage == 2) chatPage()
                }
            } else {
                Box(
                    Modifier.fillMaxSize()
                        .background(Theme.Colors.Background.copy(alpha = .96f))
                        .padding(bottom = readerBottomPadding),
                ) {
                    when (state.panel) {
                        FilmPanel.SEARCH -> FilmSearch(state, movie)
                        FilmPanel.PICKER -> SubjectPicker(state)
                        FilmPanel.SAVED -> FilmSavedPages(state, episodeNumber)
                        null -> if (state.showingWeb) {
                            FilmWebPane(
                                session = state.web, active = active && state.browsing && !hasOpenOverlay,
                                onClose = { state.showingWeb = false },
                                onSearch = { state.search(episode = episodeNumber) },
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
