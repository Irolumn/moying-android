package com.moying.app

import androidx.activity.compose.BackHandler

import androidx.compose.animation.core.LinearEasing
import androidx.compose.animation.core.RepeatMode
import androidx.compose.animation.core.animateFloat
import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.animation.core.infiniteRepeatable
import androidx.compose.animation.core.rememberInfiniteTransition
import androidx.compose.animation.core.tween
import androidx.compose.foundation.ExperimentalFoundationApi
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.combinedClickable
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.BasicTextField
import androidx.compose.foundation.text.KeyboardActions
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.foundation.verticalScroll
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.rotate
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.focus.focusRequester
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.SolidColor
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.input.key.Key
import androidx.compose.ui.input.key.KeyEventType
import androidx.compose.ui.input.key.key
import androidx.compose.ui.input.key.onPreInterceptKeyBeforeSoftKeyboard
import androidx.compose.ui.input.key.type
import androidx.compose.ui.platform.LocalSoftwareKeyboardController
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.role
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.TextRange
import androidx.compose.ui.text.input.ImeAction
import androidx.compose.ui.text.input.TextFieldValue
import androidx.compose.ui.unit.dp
import kotlinx.coroutines.delay
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import kotlinx.coroutines.ensureActive

/**
 * 全局悬浮液态玻璃搜索面板内容：
 * - 完整保留外层 `CapsulePanelHost` 的液态变形展开/收起动效与顶部输入槽几何（不动顶行高度与右侧关闭槽）；
 * - 彻底无光标劫持（支持自由点选修改中间错字），最近搜索采用 `FlowRow` 多行排布 + 长按/管理模式防误删；
 * - 内置「当前片源 | 全源聚合」液态玻璃滑动 Tab、片库直达、带 46×68dp 竖海报的富媒体联想与面板内实时聚合对比。
 */
@OptIn(ExperimentalFoundationApi::class, ExperimentalLayoutApi::class, androidx.compose.ui.ExperimentalComposeUiApi::class)
@Composable
internal fun SearchPanelContent(
    state: HomeState,
    ready: Boolean,
    onDismiss: () -> Unit,
    onViewResults: () -> Unit,
    onSearchOtherSources: (() -> Unit)? = null,
    repository: MovieRepository? = null,
    collectionsStore: LibraryCollectionsStore? = null,
    bookmarkStore: MomentBookmarksStore? = null,
    sleepTimer: SleepTimerState? = null,
    onSelectSleepTimer: ((Int?) -> Unit)? = null,
    onOpenLocalMovie: ((Movie, WatchHistory?) -> Unit)? = null,
    onOpenAiMovie: ((Movie, WatchHistory?) -> Unit)? = onOpenLocalMovie,
    startWithMomo: Boolean = false,
    petPrompt: String? = null,
    onPetPromptUsed: () -> Unit = {},
    onOpenBookmark: ((MomentBookmark) -> Unit)? = null,
    onOpenAnnualMovie: ((String) -> Unit)? = null,
    onOpenDiary: (() -> Unit)? = null,
    onQuickActionMovie: ((Movie) -> Unit)? = null,
) {
    val focus = remember { FocusRequester() }
    val keyboard = LocalSoftwareKeyboardController.current
    val haptics = LocalInteractionHaptics.current
    val reducedMotion = LocalReducedMotion.current
    var field by remember(state) { mutableStateOf(state.filmQuery.raw.asSearchFieldValue()) }
    var submittedCandidate by remember(state) { mutableStateOf(false) }
    var managingHistory by remember { mutableStateOf(false) }
    var expandHistory by remember { mutableStateOf(false) }
    var confirmClear by remember { mutableStateOf(false) }
    val resultsScroll = rememberScrollState()
    var activeTab by remember(state) { mutableStateOf(SearchPanelTab.CURRENT_SOURCE) }
    @Suppress("DEPRECATION")
    val clipboard = androidx.compose.ui.platform.LocalClipboardManager.current
    var confirming by remember { mutableStateOf(false) }
    val intent = remember(field.text) { parseFilmQuery(field.text) }
    val trimmedQuery = if (confirming) "" else intent.keyword
    fun paste(text: String) {
        confirming = true
        managingHistory = false
        field = sharedFilmTitle(text).asSearchFieldValue()
    }
    fun confirmTitle() {
        if (intent.keyword.isBlank() || looksLikeShare(intent.raw)) return
        confirming = false
        state.setQuery(intent.raw)
        keyboard?.hide()
    }
    val tvBoxRepo = repository as? TvBoxMovieRepository
    val canSearchAll = onSearchOtherSources != null
    val history = repository?.history?.toList().orEmpty()
    var asking by remember(state, startWithMomo) { mutableStateOf(startWithMomo) }
    var enterLobby by remember(state, startWithMomo) { mutableStateOf(startWithMomo && petPrompt.isNullOrBlank()) }
    val ai = rememberAiConversation("search", persistKey = "search")
    LaunchedEffect(ai, petPrompt) {
        if (!petPrompt.isNullOrBlank()) {
            if (ai.useHistory && ai.draft.isBlank()) ai.draft = petPrompt.take(600)
            onPetPromptUsed()
        }
    }
    val aiPersona = AiPersonaStore.rememberCurrent()
    val askAiLabel = if (aiPersona.displayName.length <= 3) "问${aiPersona.displayName}" else "问 AI"
    val favorites = tvBoxRepo?.favorites.orEmpty()
    val movies = state.movies.toList()
    val loaded = remember(state.sourceId) { movies }
    val candidates = remember(history, favorites, loaded) {
        buildList {
            history.forEach { rec -> repository?.getMovie(rec.movieId)?.let {
                add(LocalSearchHit(it, rec, "观看历史 · " + episodeLabel(it, rec.displayEpisode)))
            } }
            favorites.forEach { add(LocalSearchHit(it, null, "我的收藏")) }
            loaded.forEach { add(LocalSearchHit(it, null, "已载入片单")) }
        }
    }
    var localHits by remember(intent, confirming) { mutableStateOf(emptyList<LocalSearchHit>()) }
    LaunchedEffect(intent, confirming, candidates) {
        if (trimmedQuery.isEmpty()) return@LaunchedEffect
        localHits = withContext(Dispatchers.Default) {
            candidates.mapNotNull { hit ->
                ensureActive()
                val rank = intent.suggestionRank(hit.movie) ?: return@mapNotNull null
                val hint = hit.movie.matchedCreditSummary(trimmedQuery) ?: if (rank == 7) "拼音首字母" else ""
                rank to hit.copy(subtitle = listOf(hit.subtitle, hint).filter { it.isNotEmpty() }.joinToString(" · "))
            }.sortedBy { it.first }.distinctBy { it.second.movie.workKey() }.take(5).map { it.second }
        }
    }
    val currentSourceHits = remember(intent, trimmedQuery, movies) {
        resolveCurrentSourceSearchHits(movies.filter(intent::accepts), trimmedQuery, limit = 6)
    }
    val currentSourceName = tvBoxRepo?.sources?.firstOrNull { it.id == state.sourceId }?.name ?: "当前片源"

    fun ensureAllSourceAggregation() {
        if (trimmedQuery.isEmpty() || !canSearchAll) return
        state.recordSearchHistory(intent.raw)
        state.setQuery(intent.raw)
        if (!state.crossSourceRunning && state.crossSourceTotal == 0) {
            onSearchOtherSources?.invoke()
        }
    }

    fun commitAndDismiss() {
        if (trimmedQuery.isEmpty() || submittedCandidate) return
        submittedCandidate = true
        if (activeTab == SearchPanelTab.ALL_SOURCES) ensureAllSourceAggregation()
        else {
            state.recordSearchHistory(intent.raw)
            state.setQuery(intent.raw)
        }
        onDismiss()
        onViewResults()
    }

    fun submitFromKeyboard() {
        if (confirming) return confirmTitle()
        if (activeTab == SearchPanelTab.CURRENT_SOURCE && (localHits.isNotEmpty() || intent.episode != null)) {
            state.recordSearchHistory(intent.raw)
            keyboard?.hide()
            return
        }
        if (activeTab == SearchPanelTab.ALL_SOURCES) {
            ensureAllSourceAggregation()
            keyboard?.hide()
        } else commitAndDismiss()
    }

    fun openMovieDirect(movie: Movie, history: WatchHistory?) {
        submittedCandidate = true
        state.recordSearchHistory(if (intent.episode != null) intent.raw else movie.title)
        onDismiss()
        if (onOpenLocalMovie != null) {
            onOpenLocalMovie(movie, history)
        } else {
            state.setQuery(movie.title)
        }
    }

    // 输入框独占光标与组合区。异步目录状态不回写 TextFieldValue，避免中文输入和中间改字跳到末尾。
    LaunchedEffect(trimmedQuery, activeTab, canSearchAll, confirming) {
        resultsScroll.scrollTo(0)
        if (trimmedQuery.isEmpty() || !canSearchAll) activeTab = SearchPanelTab.CURRENT_SOURCE
        else if (activeTab == SearchPanelTab.ALL_SOURCES) {
            // 切换到全源后继续打字，等输入稳定再检索。中间词不进入历史，也不重启手动停止的任务。
            delay(Theme.Motion.SearchDebounceMillis + 200L)
            if (shouldRefreshAggregation(trimmedQuery, state.query, state.crossSourceTotal, state.crossSourceRunning)) {
                onSearchOtherSources?.invoke()
            }
        }
    }
    LaunchedEffect(ready, asking) {
        if (ready && !asking) {
            // 仅在面板首次展开聚焦时置于末尾，编辑过程中绝不劫持光标位置。
            field = field.copy(selection = TextRange(field.text.length))
            focus.requestFocus()
            withFrameNanos { }
            keyboard?.show()
        }
    }

    if (asking) {
        LaunchedEffect(state, state.catalogKey, repository) {
            if (repository != null) state.ensureRecommendationCatalog(repository)
        }
        val appContext = androidx.compose.ui.platform.LocalContext.current.applicationContext
        val films = remember(history, repository) { recentAiFilms(history) { repository?.getMovie(it) } }
        val watchSignals = remember(history, favorites, repository) {
            buildAiWatchBehaviorSignals(history, favorites) { repository?.getMovie(it) }
        }
        val appToolHost = remember(repository, collectionsStore, bookmarkStore, sleepTimer) {
            MoyingAiAppHost(
                context = appContext,
                repository = repository,
                collectionsStore = collectionsStore,
                bookmarkStore = bookmarkStore,
                sleepTimer = sleepTimer,
                onSelectSleepTimer = onSelectSleepTimer,
                onOpenMovie = { targetMovie, targetHistory ->
                    onDismiss()
                    if (onOpenAiMovie != null) onOpenAiMovie(targetMovie, targetHistory)
                    else {
                        state.recordSearchHistory(targetMovie.title)
                        state.setQuery(targetMovie.title)
                    }
                },
                onOpenBookmark = { bm ->
                    onDismiss()
                    onOpenBookmark?.invoke(bm)
                },
                onSearchInApp = { q ->
                    state.recordSearchHistory(q)
                    state.setQuery(q)
                },
                onWriteDiary = { target ->
                    AiViewingDiaryStore.generateAndSave(appContext, target).fold(
                        onSuccess = { "已为《${it.movieTitle}》写好并保存观影日记啦，随时可以在「观影日记」里翻看。" },
                        onFailure = { it.message ?: "生成观影日记失败，请稍后重试。" },
                    )
                },
            )
        }
        BackHandler { if (startWithMomo) onDismiss() else asking = false }
        Column(Modifier.fillMaxWidth()) {
            Row(Modifier.fillMaxWidth().height(Theme.Size.Touch)
                .padding(end = Theme.Size.Touch + Theme.Space.Small)
                .background(Theme.Colors.Surface.copy(alpha = .82f), RoundedCornerShape(Theme.Radius.Pill))
                .padding(horizontal = 14.dp), verticalAlignment = Alignment.CenterVertically) {
                MomoOrb(Modifier.size(29.dp), thinking = ai.pending != null, searching = ai.searchingQuery != null,
                    reply = ai.turns.lastOrNull()?.number ?: 0L)
                AppText("个人影院", Modifier.weight(1f).padding(start = 8.dp), style = Theme.Type.Label)
                AppText(if (startWithMomo) "去搜片" else "返回搜片", Modifier.hapticClickable { asking = false }.padding(10.dp),
                    style = Theme.Type.Label, color = Theme.Colors.Accent)
            }
            Spacer(Modifier.height(Theme.Space.Medium))
            Box(Modifier.fillMaxWidth()) {
                AmbientGlassSurface(Modifier.fillMaxWidth().heightIn(max = 580.dp),
                    shape = RoundedCornerShape(Theme.Appearance.PanelRadius),
                    style = CatalogGlassStyle.OSHIN_PANEL, lightResponse = false) {
                    AiChatPane(
                        ai, films, watchSignals = watchSignals, annualRepository = repository,
                        catalog = state.recommendationCatalog, startAtHome = enterLobby && ai.draft.isBlank(),
                        openAnnualMovie = onOpenAnnualMovie,
                        appToolHost = appToolHost,
                        onPlayMovieCard = { card ->
                            val movie = repository?.getMovie(card.movieId)
                            if (movie != null && onOpenAiMovie != null) {
                                onDismiss()
                                onOpenAiMovie(movie, repository.historyFor(movie.id))
                            } else {
                                field = card.title.asSearchFieldValue()
                                state.recordSearchHistory(card.title)
                                state.setQuery(card.title)
                                asking = false
                            }
                        },
                        onJumpBookmarkCard = { card ->
                            val bm = (bookmarkStore ?: MomentBookmarksStore.get(appContext)).bookmarks
                                .firstOrNull { it.id == card.bookmarkId }
                            if (bm != null && onOpenBookmark != null) {
                                onDismiss()
                                onOpenBookmark(bm)
                            }
                        },
                        onOpenDiary = onOpenDiary,
                        searchTitle = { title ->
                            field = title.asSearchFieldValue()
                            confirming = false
                            activeTab = SearchPanelTab.CURRENT_SOURCE
                            state.recordSearchHistory(title)
                            state.setQuery(title)
                            asking = false
                        },
                    )
                }
                MomoPanelPeek(
                    thinking = ai.pending != null,
                    searching = ai.searchingQuery != null,
                    happyTick = ai.turns.lastOrNull()?.number ?: 0L,
                    modifier = Modifier.align(Alignment.TopEnd).offset(x = (-66).dp, y = (-22).dp),
                )
            }
        }
        return
    }

    if (confirmClear) {
        GlassConfirmDialog(
            title = "清空搜索记录？",
            body = "将移除本机的最近搜索，观看历史和收藏会保留。",
            confirmLabel = "清空记录",
            destructive = true,
            onDismiss = { confirmClear = false },
            onConfirm = {
                state.clearSearchHistory()
                managingHistory = false
                confirmClear = false
            },
        )
    }

    // 顶行与右侧关闭按钮仍完整挂载在 CapsulePanelHost 同一片液态变形玻璃上，保持原展开/收起动效丝滑不变。
    Column(Modifier.fillMaxWidth()) {
        Row(
            Modifier.fillMaxWidth().height(Theme.Size.Touch)
                .padding(end = Theme.Size.Touch + Theme.Space.Small)
                .background(Theme.Colors.Surface.copy(alpha = .82f), RoundedCornerShape(Theme.Radius.Pill))
                .padding(start = Theme.Space.Large, end = Theme.Space.Small),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(Theme.Space.Small),
        ) {
            AppIcon(Theme.IconPaths.Search, Modifier.size(18.dp), tint = Theme.Colors.Secondary)
            Box(Modifier.weight(Theme.Size.Weight)) {
                if (field.text.isEmpty()) AppText("搜片名、演员", color = Theme.Colors.Secondary, maxLines = 1)
                BasicTextField(
                    value = field,
                    onValueChange = { edited ->
                        if (!submittedCandidate) {
                            val previousText = field.text
                            field = edited
                            if (edited.text != previousText) {
                                managingHistory = false
                                when {
                                    looksLikeShare(edited.text) -> paste(edited.text)
                                    !confirming -> state.setQuery(edited.text.trim())
                                }
                            }
                        }
                    },
                    textStyle = Theme.Type.Body,
                    singleLine = true,
                    cursorBrush = SolidColor(Theme.Colors.Accent),
                    keyboardOptions = KeyboardOptions(imeAction = ImeAction.Search),
                    keyboardActions = KeyboardActions(onSearch = { submitFromKeyboard() }),
                    modifier = Modifier.fillMaxWidth().focusRequester(focus)
                        .onPreInterceptKeyBeforeSoftKeyboard { event ->
                            // 成对消费物理回车，防止抬键作用到退场后重新获得焦点的设置按钮。
                            if ((event.key == Key.Enter || event.key == Key.NumPadEnter) && field.composition == null) {
                                if (event.type == KeyEventType.KeyUp) submitFromKeyboard()
                                true
                            } else false
                        }
                        .semantics { contentDescription = "搜索片名、导演或演员" },
                )
            }
            Box(Modifier.height(48.dp).widthIn(min = 48.dp)
                .hapticClickable {
                    keyboard?.hide()
                    if (ai.draft.isBlank() && field.text.isNotBlank() && !confirming && !looksLikeShare(field.text)) {
                        ai.draft = field.text.trim().take(600)
                    }
                    enterLobby = false
                        asking = true
                }.semantics { contentDescription = askAiLabel; role = Role.Button },
                contentAlignment = Alignment.Center) {
                if (field.text.isBlank()) AppText(askAiLabel, style = Theme.Type.Caption,
                    color = Theme.Colors.Accent, maxLines = 1)
                else MomoOrb(Modifier.size(24.dp), animate = false)
            }
            if (field.text.isEmpty()) {
                AppText("粘贴", modifier = Modifier.hapticClickable {
                    paste(clipboard.getText()?.text.orEmpty())
                }.padding(Theme.Space.Medium), style = Theme.Type.Label, color = Theme.Colors.Accent)
            } else {
                Box(
                    Modifier.size(Theme.Size.Touch).clip(RoundedCornerShape(Theme.Radius.Pill))
                        .hapticClickable {
                            confirming = false
                            field = "".asSearchFieldValue()
                            state.setQuery("")
                            focus.requestFocus()
                            keyboard?.show()
                            activeTab = SearchPanelTab.CURRENT_SOURCE
                        }
                        .semantics {
                            role = Role.Button
                            contentDescription = "清空搜索词"
                        },
                    contentAlignment = Alignment.Center,
                ) {
                    AppIcon(Theme.IconPaths.Close, Modifier.size(Theme.Size.SmallIcon), tint = Theme.Colors.Secondary)
                }
            }
        }
        Spacer(Modifier.height(Theme.Space.Medium))
        Box(Modifier.fillMaxWidth()) {
            AmbientGlassSurface(
                Modifier.fillMaxWidth(), shape = RoundedCornerShape(Theme.Appearance.PanelRadius),
                style = CatalogGlassStyle.OSHIN_PANEL, lightResponse = false,
            ) {
                Column(
                    Modifier.fillMaxWidth().verticalScroll(resultsScroll).padding(Theme.Space.Large),
                    verticalArrangement = Arrangement.spacedBy(Theme.Space.Large),
                ) {
                if (confirming) {
                    AppText(if (intent.raw.isEmpty()) "未识别到片名，请在上方输入" else "请确认上方片名，可直接修改",
                        style = Theme.Type.Label)
                    ActionButton("确认搜索", ::confirmTitle, Modifier.fillMaxWidth(), enabled = intent.raw.isNotBlank())
                    return@Column
                }
                if (intent.hint.isNotBlank()) {
                    AppText(intent.keyword + " · " + intent.hint, style = Theme.Type.Label, color = Theme.Colors.Accent)
                }
                // 1. 最近搜索（未输入或管理中优先呈现，采用 FlowRow 自动换行 + 管理模式防误删）
                if (state.searchHistory.isNotEmpty() && (trimmedQuery.isEmpty() || managingHistory)) {
                    Column(Modifier.fillMaxWidth(), verticalArrangement = Arrangement.spacedBy(Theme.Space.Small)) {
                        Row(
                            Modifier.fillMaxWidth(),
                            verticalAlignment = Alignment.CenterVertically,
                            horizontalArrangement = Arrangement.SpaceBetween,
                        ) {
                            AppText(
                                if (managingHistory) "点按移除" else "最近搜索",
                                style = Theme.Type.Caption,
                                color = if (managingHistory) Theme.Colors.Accent else Theme.Colors.Secondary,
                            )
                            Row(
                                horizontalArrangement = Arrangement.spacedBy(Theme.Space.XSmall),
                                verticalAlignment = Alignment.CenterVertically,
                            ) {
                            if (!managingHistory && state.searchHistory.size > 2) {
                                AppText(if (expandHistory) "收起" else "展开", Modifier
                                    .hapticClickable { expandHistory = !expandHistory }
                                    .padding(horizontal = 10.dp, vertical = 16.dp),
                                    style = Theme.Type.Caption, color = Theme.Colors.Accent)
                            }
                                if (managingHistory) {
                                    Box(
                                        Modifier.heightIn(min = 36.dp).clip(RoundedCornerShape(Theme.Radius.Pill))
                                            .hapticClickable {
                                                keyboard?.hide()
                                                confirmClear = true
                                            }
                                            .padding(horizontal = Theme.Space.Small),
                                        contentAlignment = Alignment.Center,
                                    ) {
                                        AppText("清空全部", style = Theme.Type.Caption, color = Theme.Colors.Danger)
                                    }
                                }
                                Box(
                                    Modifier.heightIn(min = 36.dp).clip(RoundedCornerShape(Theme.Radius.Pill))
                                        .hapticClickable {
                                            managingHistory = !managingHistory
                                            if (managingHistory) keyboard?.hide()
                                        }
                                        .padding(horizontal = Theme.Space.Small),
                                    contentAlignment = Alignment.Center,
                                ) {
                                    AppText(
                                        if (managingHistory) "完成" else "管理",
                                        style = Theme.Type.Caption,
                                        color = if (managingHistory) Theme.Colors.Accent else Theme.Colors.Muted,
                                    )
                                }
                            }
                        }
                        FlowRow(
                            modifier = Modifier.fillMaxWidth(),
                            maxLines = if (managingHistory || expandHistory) Int.MAX_VALUE else 2,
                            horizontalArrangement = Arrangement.spacedBy(Theme.Space.Small),
                            verticalArrangement = Arrangement.spacedBy(Theme.Space.Small),
                        ) {
                            state.searchHistory.forEach { term ->
                                val chipShape = RoundedCornerShape(Theme.Radius.Pill)
                                val chipInteraction = remember { MutableInteractionSource() }
                                Row(
                                    Modifier.heightIn(min = 48.dp).widthIn(max = 188.dp)
                                        .clip(chipShape)
                                        .background(
                                            if (managingHistory) Theme.Colors.Danger.copy(alpha = if (Theme.isDark) 0.14f else 0.10f)
                                            else Theme.Glass.FieldFill,
                                        )
                                        .border(
                                            Theme.Space.Hairline,
                                            if (managingHistory) Theme.Colors.Danger.copy(alpha = 0.34f)
                                            else Theme.Colors.Border.copy(alpha = if (Theme.isDark) 0.32f else 0.44f),
                                            chipShape,
                                        )
                                        .combinedClickable(
                                            interactionSource = chipInteraction,
                                            indication = null,
                                            onClick = {
                                                haptics.tap()
                                                if (managingHistory) {
                                                    state.removeSearchHistory(term)
                                                    if (state.searchHistory.isEmpty()) managingHistory = false
                                                } else {
                                                    field = term.asSearchFieldValue()
                                                    state.recordSearchHistory(term)
                                                    state.setQuery(term)
                                                    keyboard?.hide()
                                                }
                                            },
                                            onLongClick = {
                                                haptics.hold()
                                                managingHistory = true
                                            },
                                        )
                                        .padding(
                                            start = Theme.Space.Medium,
                                            end = if (managingHistory) Theme.Space.Small else Theme.Space.Medium,
                                        ),
                                    verticalAlignment = Alignment.CenterVertically,
                                    horizontalArrangement = Arrangement.spacedBy(5.dp),
                                ) {
                                    AppText(
                                        term,
                                        style = Theme.Type.Caption,
                                        color = Theme.Colors.Text,
                                        maxLines = 1,
                                        modifier = Modifier.weight(1f, fill = false),
                                    )
                                    if (managingHistory) {
                                        Box(
                                            Modifier.size(18.dp)
                                                .clip(chipShape)
                                                .background(Theme.Colors.Danger.copy(alpha = 0.16f))
                                                .semantics { contentDescription = "删除历史 $term" },
                                            contentAlignment = Alignment.Center,
                                        ) {
                                            AppIcon(Theme.IconPaths.Close, Modifier.size(10.dp), tint = Theme.Colors.Danger)
                                        }
                                    }
                                }
                            }
                        }
                    }
                }

                if (trimmedQuery.isEmpty() && !managingHistory) {
                    SearchDiscovery(
                        sourceName = currentSourceName,
                        movies = movies,
                        loading = state.loading,
                        onPick = { title ->
                            field = title.asSearchFieldValue()
                            state.recordSearchHistory(title)
                            state.setQuery(title)
                            keyboard?.hide()
                        },
                    )
                }

                // 2. 片库直达（本地历史与收藏即时命中，带竖海报直点续播）
                if (localHits.isNotEmpty() && onOpenLocalMovie != null) {
                    Column(
                        Modifier.fillMaxWidth(),
                        verticalArrangement = Arrangement.spacedBy(Theme.Space.Small),
                    ) {
                        AppText("本地直达", style = Theme.Type.Caption, color = Theme.Colors.Accent)
                        localHits.forEach { hit ->
                            SearchCandidateRow(
                                title = hit.movie.title,
                                sourceName = hit.subtitle,
                                poster = hit.movie.poster,
                                scoreBadge = PosterBadgePolicy.displayPosterScore(hit.movie.score).takeIf { it.isNotBlank() },
                                trailingChevron = true,
                                onLongClick = onQuickActionMovie?.let { handler -> { handler(hit.movie) } },
                            ) {
                                openMovieDirect(hit.movie, hit.history ?: repository?.historyFor(hit.movie.id))
                            }
                        }
                    }
                }

                // 3. 输入关键词后：面板内「当前片源 | 全源聚合」液态滑动双 Tab
                if (trimmedQuery.isNotEmpty()) {
                    if (canSearchAll) {
                        val currentLabel = if (!state.loading && currentSourceHits.isNotEmpty()) {
                            "${SearchPanelTab.CURRENT_SOURCE.label} · ${state.movies.size}"
                        } else SearchPanelTab.CURRENT_SOURCE.label
                        val allLabel = if (state.crossSourceGroups.isNotEmpty()) {
                            "${SearchPanelTab.ALL_SOURCES.label} · ${state.crossSourceGroups.size}"
                        } else SearchPanelTab.ALL_SOURCES.label
                        val tabItems = remember(currentLabel, allLabel) {
                            listOf(
                                SlidingPillItem(SearchPanelTab.CURRENT_SOURCE.name, currentLabel),
                                SlidingPillItem(SearchPanelTab.ALL_SOURCES.name, allLabel),
                            )
                        }
                        Box(Modifier.fillMaxWidth(), contentAlignment = Alignment.CenterStart) {
                            AmbientGlassSurface(
                                shape = RoundedCornerShape(Theme.Radius.Pill),
                                lightResponse = false,
                                style = CatalogGlassStyle.SCROLL,
                            ) {
                                SlidingGlassPillRow(
                                    items = tabItems,
                                    selectedId = activeTab.name,
                                    onSelect = { id ->
                                        val next = SearchPanelTab.entries.firstOrNull { it.name == id } ?: return@SlidingGlassPillRow
                                        activeTab = next
                                        if (next == SearchPanelTab.ALL_SOURCES) {
                                            keyboard?.hide()
                                            ensureAllSourceAggregation()
                                        }
                                    },
                                    textStyle = Theme.Type.Label,
                                    compactWrap = true,
                                    itemRole = Role.Tab,
                                    minItemHeight = 40.dp,
                                    itemHorizontalPadding = Theme.Space.Medium,
                                    itemSpacing = Theme.Space.XSmall,
                                    containerHorizontalPadding = Theme.Space.XSmall,
                                    containerVerticalPadding = 2.dp,
                                )
                            }
                        }
                    }

                    when (activeTab) {
                        SearchPanelTab.CURRENT_SOURCE -> {
                            Column(
                                Modifier.fillMaxWidth(),
                                verticalArrangement = Arrangement.spacedBy(Theme.Space.Small),
                            ) {
                                Row(
                                    Modifier.fillMaxWidth(),
                                    verticalAlignment = Alignment.CenterVertically,
                                    horizontalArrangement = Arrangement.SpaceBetween,
                                ) {
                                    AppText(
                                        currentSourceName,
                                        modifier = Modifier.weight(1f),
                                        maxLines = 1,
                                        style = Theme.Type.Caption,
                                        color = Theme.Colors.Secondary,
                                    )
                                    if (state.loading) {
                                        SearchLoadingBadge(reducedMotion)
                                    } else if (currentSourceHits.isNotEmpty()) {
                                        Row(
                                            Modifier.heightIn(min = Theme.Size.Touch)
                                                .hapticClickable(onClick = ::commitAndDismiss)
                                                .semantics { role = Role.Button },
                                            verticalAlignment = Alignment.CenterVertically,
                                        ) {
                                            AppText("查看全部结果", style = Theme.Type.Label, color = Theme.Colors.Accent)
                                            AppIcon(Theme.IconPaths.Chevron, Modifier.size(15.dp), tint = Theme.Colors.Accent)
                                        }
                                    }
                                }
                                if (currentSourceHits.isNotEmpty()) {
                                    currentSourceHits.forEach { movie ->
                                        val statusText = PosterBadgePolicy.displayPosterStatus(movie.status)
                                        val creditHint = movie.matchedCreditSummary(trimmedQuery)
                                        val meta = listOfNotNull(
                                            creditHint,
                                            movie.year.takeIf { it.isNotBlank() },
                                            movie.genres.takeIf { it.isNotBlank() },
                                            statusText.takeIf { it.isNotBlank() },
                                        ).distinct().joinToString(" · ")
                                            .ifBlank { currentSourceName }
                                        SearchCandidateRow(
                                            title = movie.title,
                                            sourceName = meta,
                                            poster = movie.poster,
                                            scoreBadge = PosterBadgePolicy.displayPosterScore(movie.score).takeIf { it.isNotBlank() },
                                            trailingChevron = true,
                                            onLongClick = onQuickActionMovie?.let { handler -> { handler(movie) } },
                                        ) {
                                            openMovieDirect(movie, repository?.historyFor(movie.id))
                                        }
                                    }
                                } else if (state.loading) {
                                    SearchCandidateSkeletonRow()
                                    SearchCandidateSkeletonRow()
                                } else if (state.loadError != null) {
                                    AppText("当前片源连接失败", style = Theme.Type.Label)
                                    ActionButton("重试当前片源", state::retryLoad, Modifier.fillMaxWidth(), primary = false)
                                } else {
                                    Column(
                                        Modifier.fillMaxWidth()
                                            .clip(RoundedCornerShape(18.dp))
                                            .background(Theme.Glass.FieldFill)
                                            .padding(Theme.Space.Large),
                                        verticalArrangement = Arrangement.spacedBy(Theme.Space.Small),
                                    ) {
                                        AppText(
                                            "「$currentSourceName」未找到「$trimmedQuery」",
                                            style = Theme.Type.Label,
                                            color = Theme.Colors.Secondary,
                                        )
                                        if (canSearchAll && state.crossSourceGroups.isNotEmpty()) {
                                            ActionButton(
                                                label = "查看其他片源的 ${state.crossSourceGroups.size} 部结果",
                                                onClick = {
                                                    activeTab = SearchPanelTab.ALL_SOURCES
                                                    keyboard?.hide()
                                                },
                                                primary = false,
                                                modifier = Modifier.fillMaxWidth(),
                                            )
                                        } else if (canSearchAll) {
                                            AppText(
                                                when {
                                                    state.crossSourceRunning -> "正在查询其他片源…"
                                                    state.crossSourceStopped -> "已停止全源搜索，可在全源聚合中重试"
                                                    state.crossSourceTotal > 0 -> "试试更短的片名，或检查演员姓名"
                                                    else -> "试试全源聚合，部分片源只支持片名"
                                                },
                                                style = Theme.Type.Caption,
                                                color = Theme.Colors.Muted,
                                            )
                                        }
                                    }
                                }
                            }
                        }

                        SearchPanelTab.ALL_SOURCES -> {
                            Column(
                                Modifier.fillMaxWidth(),
                                verticalArrangement = Arrangement.spacedBy(Theme.Space.Small),
                            ) {
                                if (state.crossSourceTotal == 0) SearchLoadingBadge(reducedMotion)
                                else CrossSourceSearchStatus(state) {
                                    onSearchOtherSources?.invoke()
                                }
                                if (state.crossSourceGroups.isNotEmpty()) {
                                    state.crossSourceGroups.take(12).forEach { group ->
                                        CrossSourceResult(
                                            group = group,
                                            sourceChecks = state.sourceChecks,
                                            onLongClick = onQuickActionMovie,
                                        ) { selectedMovie ->
                                            openMovieDirect(selectedMovie, repository?.historyFor(selectedMovie.id))
                                        }
                                    }
                                } else if (state.crossSourceRunning) {
                                    SearchCandidateSkeletonRow()
                                    SearchCandidateSkeletonRow()
                                }
                            }
                        }
                    }
                }

                // 聚合由页签切换。仅在有输入时提供结果出口，避免空白查询出现两枚不可用的按钮。
                if (trimmedQuery.isNotEmpty() && (activeTab == SearchPanelTab.ALL_SOURCES || currentSourceHits.isEmpty())) {
                    ActionButton(
                        label = "在首页查看结果",
                        onClick = ::commitAndDismiss,
                        modifier = Modifier.fillMaxWidth(),
                    )
                }
            }
            }
            MomoPanelPeek(
                typing = trimmedQuery.isNotEmpty() && localHits.isEmpty() && currentSourceHits.isEmpty() && state.crossSourceGroups.isEmpty(),
                searching = state.crossSourceRunning,
                hasResults = trimmedQuery.isNotEmpty() && (localHits.isNotEmpty() || currentSourceHits.isNotEmpty() || state.crossSourceGroups.isNotEmpty()),
                modifier = Modifier.align(Alignment.TopEnd).offset(x = (-66).dp, y = (-22).dp),
                onClick = {
                    keyboard?.hide()
                    if (ai.draft.isBlank() && field.text.isNotBlank() && !confirming && !looksLikeShare(field.text)) {
                        ai.draft = field.text.trim().take(600)
                    }
                    enterLobby = false
                    asking = true
                },
            )
        }
    }
}

@Composable
private fun SearchLoadingBadge(reducedMotion: Boolean) {
    val spinState: State<Float>? = if (!reducedMotion) {
        rememberInfiniteTransition(label = "search-loading-spin").animateFloat(
            initialValue = 0f,
            targetValue = 360f,
            animationSpec = infiniteRepeatable(
                animation = tween(durationMillis = 820, easing = LinearEasing),
                repeatMode = RepeatMode.Restart,
            ),
            label = "search-loading-angle",
        )
    } else null
    Row(
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(4.dp),
    ) {
        AppIcon(
            Theme.IconPaths.Refresh,
            Modifier.size(13.dp).graphicsLayer { rotationZ = spinState?.value ?: 0f },
            tint = Theme.Colors.Accent,
        )
        AppText("检索中", style = Theme.Type.Micro, color = Theme.Colors.Accent)
    }
}

@Composable
private fun SearchCandidateSkeletonRow() {
    val baseFill = Theme.Colors.Elevated.copy(alpha = if (Theme.isDark) 0.44f else 0.56f)
    val shimmer = Modifier.posterShimmerBackground(active = true, baseFill = baseFill)
    Row(
        Modifier.fillMaxWidth()
            .clip(RoundedCornerShape(18.dp))
            .background(Theme.Glass.FieldFill)
            .padding(horizontal = Theme.Space.Large, vertical = Theme.Space.Medium),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(Theme.Space.Medium),
    ) {
        Box(
            Modifier.width(46.dp)
                .aspectRatio(Theme.Size.CoverAspect)
                .clip(RoundedCornerShape(10.dp))
                .then(shimmer),
        )
        Column(Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(8.dp)) {
            Box(Modifier.fillMaxWidth(0.68f).height(14.dp).clip(RoundedCornerShape(Theme.Radius.Tag)).then(shimmer))
            Box(Modifier.fillMaxWidth(0.46f).height(11.dp).clip(RoundedCornerShape(Theme.Radius.Tag)).background(baseFill))
        }
    }
}

@OptIn(ExperimentalFoundationApi::class)
@Composable
internal fun SearchCandidateRow(
    title: String,
    sourceName: String? = null,
    poster: String? = null,
    scoreBadge: String? = null,
    badge: String? = null,
    trailingChevron: Boolean = false,
    chevronExpanded: Boolean = false,
    onLongClick: (() -> Unit)? = null,
    onClick: () -> Unit,
) {
    val shape = RoundedCornerShape(18.dp)
    val haptics = LocalInteractionHaptics.current
    val reducedMotion = LocalReducedMotion.current
    val interaction = remember { MutableInteractionSource() }
    val chevronRotation by animateFloatAsState(
        targetValue = if (chevronExpanded) 90f else 0f,
        animationSpec = AppleMotion.floatSnappy(reducedMotion),
        label = "search-row-chevron",
    )
    AmbientGlassSurface(
        Modifier.fillMaxWidth(), shape = shape,
        tint = Theme.Glass.FieldFill, style = CatalogGlassStyle.SCROLL,
    ) {
        val clickModifier = if (onLongClick != null) {
            Modifier.combinedClickable(
                interactionSource = interaction,
                indication = null,
                onClick = {
                    haptics.tap()
                    onClick()
                },
                onLongClick = {
                    haptics.hold()
                    onLongClick()
                },
            )
        } else {
            Modifier.hapticClickable(onClick = onClick)
        }
        Row(
            modifier = Modifier.fillMaxWidth()
                .clip(shape)
                .then(clickModifier)
                .sizeIn(minHeight = 64.dp)
                .padding(horizontal = Theme.Space.Large, vertical = Theme.Space.Small + 2.dp),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(Theme.Space.Medium),
        ) {
            if (!poster.isNullOrBlank()) {
                val posterShape = RoundedCornerShape(10.dp)
                Box(
                    Modifier.width(46.dp)
                        .aspectRatio(Theme.Size.CoverAspect)
                        .clip(posterShape)
                        .background(Theme.Colors.PosterFallback)
                        .border(Theme.Space.Hairline, Color.White.copy(alpha = 0.22f), posterShape),
                ) {
                    AssetImage(
                        poster,
                        title,
                        Modifier.fillMaxSize(),
                        alignment = HeroPosterAlignment,
                    )
                }
            }
            Column(Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(4.dp)) {
                Row(
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(6.dp),
                ) {
                    AppText(
                        title,
                        style = Theme.Type.Label,
                        maxLines = 1,
                        modifier = Modifier.weight(1f, fill = false),
                    )
                    if (!scoreBadge.isNullOrBlank()) {
                        Box(
                            Modifier.clip(RoundedCornerShape(Theme.Radius.Pill))
                                .background(Color(0x28FFD166))
                                .padding(horizontal = 5.dp, vertical = 1.dp),
                        ) {
                            AppText(
                                "★ $scoreBadge",
                                style = Theme.Type.NumericMicro,
                                color = if (Theme.isDark) Color(0xFFFFD166) else Color(0xFF754300),
                            )
                        }
                    }
                }
                sourceName?.takeIf { it.isNotBlank() }?.let {
                    AppText(it, style = Theme.Type.Caption, color = Theme.Colors.Secondary, maxLines = 1)
                }
            }
            if (!badge.isNullOrBlank()) {
                Box(
                    Modifier.clip(RoundedCornerShape(Theme.Radius.Pill))
                        .background(Theme.Colors.AccentSurface)
                        .border(Theme.Space.Hairline, Theme.Colors.Accent.copy(alpha = 0.30f), RoundedCornerShape(Theme.Radius.Pill))
                        .padding(horizontal = Theme.Space.Small, vertical = 3.dp),
                ) {
                    AppText(badge, style = Theme.Type.Micro, color = Theme.Colors.Accent, maxLines = 1)
                }
            }
            if (trailingChevron) {
                AppIcon(
                    Theme.IconPaths.Chevron,
                    Modifier.size(16.dp).rotate(chevronRotation),
                    tint = if (chevronExpanded) Theme.Colors.Accent else Theme.Colors.Muted,
                )
            }
        }
    }
}

private fun String.asSearchFieldValue() = TextFieldValue(this, selection = TextRange(length))
