package com.moying.app

import android.net.ConnectivityManager
import android.net.Network
import android.net.NetworkCapabilities
import android.os.Handler
import android.os.Looper
import android.os.SystemClock
import androidx.activity.compose.BackHandler
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.EnterTransition
import androidx.compose.animation.animateColorAsState
import androidx.compose.animation.core.snap
import androidx.compose.animation.core.tween
import androidx.compose.animation.fadeOut
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.runtime.*
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.clipToBounds
import androidx.compose.ui.draw.drawBehind
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Rect
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.lerp
import androidx.compose.ui.input.pointer.PointerEventPass
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.layout.boundsInRoot
import androidx.compose.ui.layout.onGloballyPositioned
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.LocalWindowInfo
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.delay
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

internal const val IntroSettingsPanel = "片头设置"
internal const val SleepTimerPanel = "定时关闭"
internal const val SubtitlePanel = "字幕与音轨"
internal const val CastPanel = "投屏"
internal const val ConfirmSwitchPanel = "确认目标集数"
internal const val MinimumIntroEndMillis = 1_000L
internal const val MinimumOutroMillis = 5_000L
internal const val MaximumOutroMillis = 600_000L
private const val EpisodeRangeThreshold = 30

@Composable
private fun rememberIntroUnmeteredNetwork(enabled: Boolean): Boolean {
    val context = LocalContext.current.applicationContext
    val connectivity = remember(context) { context.getSystemService(ConnectivityManager::class.java) }
    var unmetered by remember(enabled, connectivity) { mutableStateOf(false) }
    DisposableEffect(enabled, connectivity) {
        if (!enabled || connectivity == null) return@DisposableEffect onDispose { }
        val callback = object : ConnectivityManager.NetworkCallback() {
            private var defaultNetwork: Network? = null

            override fun onAvailable(network: Network) {
                defaultNetwork = network
                unmetered = false
            }

            override fun onCapabilitiesChanged(network: Network, capabilities: NetworkCapabilities) {
                if (network == defaultNetwork) {
                    unmetered = capabilities.hasCapability(NetworkCapabilities.NET_CAPABILITY_NOT_METERED)
                }
            }

            override fun onLost(network: Network) {
                if (network == defaultNetwork) {
                    defaultNetwork = null
                    unmetered = false
                }
            }
        }
        val registered = runCatching {
            connectivity.registerDefaultNetworkCallback(callback, Handler(Looper.getMainLooper()))
        }.isSuccess
        onDispose {
            if (registered) runCatching { connectivity.unregisterNetworkCallback(callback) }
        }
    }
    return unmetered
}

/** 输入：影片、续播记录、数据/播放接口；输出：支持手势、预载、自动连播、锁屏、比例、定时、画中画、换源和选集的播放页。 */
@Composable
fun PlayerScreen(
    movie: Movie, initialHistory: WatchHistory?, repository: MovieRepository,
    controller: PlayerController, fullscreen: Boolean, onFullscreen: () -> Unit,
    playbackSession: PlaybackSession, playbackOwner: Any,
    onSwitchMovie: ((Movie, WatchHistory) -> Unit)? = null,
    bottomPadding: Dp = Theme.Space.None,
    active: Boolean = true,
    surfaceVisible: Boolean = true,
    routesOverride: List<PlaybackRoute>? = null,
    isFavorite: Boolean = false,
    onToggleFavorite: (() -> Unit)? = null,
    onManageCollections: (() -> Unit)? = null,
    appearance: AppAppearanceState? = null,
    pipMode: Boolean = false,
    onEnterPip: (() -> Unit)? = null,
    sleepTimerMinutes: Int? = null,
    sleepTimerLabel: String? = null,
    onSelectSleepTimer: ((Int?) -> Unit)? = null,
    onEpisodeCompletedForTimer: (() -> Unit)? = null,
    onVideoStageBounds: ((Rect) -> Unit)? = null,
    heroOpeningActive: Boolean = false,
) {
    var detailRoutes by remember(movie.id, routesOverride) { mutableStateOf<List<PlaybackRoute>?>(null) }
    var displayMovie by remember(movie.id) { mutableStateOf(movie) }
    var detailAttempt by remember(movie.id) { mutableIntStateOf(0) }
    var detailLoading by remember(movie.id) { mutableStateOf(false) }
    var detailError by remember(movie.id) { mutableStateOf<String?>(null) }
    val baseRoutes = remember(movie.id, routesOverride, detailRoutes) {
        routesOverride?.takeIf { it.isNotEmpty() }
            ?: detailRoutes?.takeIf { it.isNotEmpty() }
            ?: repository.getPlaybackRoutes(movie.id)
    }
    val needsDetailFetch = routesOverride == null && baseRoutes.isEmpty()
    val routes = remember(baseRoutes, movie.id) {
        baseRoutes.ifEmpty { listOf(PlaybackRoute("default", "默认线路", repository.getEpisodes(movie.id))) }
    }
    val retained = remember(movie.id, routesOverride) {
        if (routesOverride != null) null else playbackSession.selection?.takeIf { it.movieId == movie.id }
    }
    val requestedRouteId = retained?.routeId ?: initialHistory?.routeId
    val requestedEpisode = retained?.episode ?: initialHistory?.episode ?: Playback.FirstEpisode
    val initialRoute = routes.firstOrNull { it.id == requestedRouteId } ?: routes.first()
    val initialTrack = initialRoute.episodes.firstOrNull { it.number == requestedEpisode && it.url.isNotBlank() }
        ?: initialRoute.episodes.firstOrNull { it.url.isNotBlank() }
    val canResume = initialTrack?.number == requestedEpisode && (requestedRouteId == null || requestedRouteId == initialRoute.id)
    var routeId by rememberSaveable(movie.id) { mutableStateOf(initialRoute.id) }
    val route = routes.firstOrNull { it.id == routeId } ?: routes.first()
    val episodes = route.episodes
    var episode by rememberSaveable(movie.id) {
        mutableIntStateOf(initialTrack?.number ?: Playback.FirstEpisode)
    }
    var position by rememberSaveable(movie.id) {
        mutableLongStateOf(when {
            !canResume -> Playback.Start
            retained != null -> controller.getPosition()
            else -> initialHistory?.positionMillis ?: Playback.Start
        })
    }
    var knownDuration by rememberSaveable(movie.id) {
        val resumeDuration = if (canResume) {
            (if (retained != null) controller.getDuration() else initialHistory?.durationMillis)
                ?.takeIf { it > Playback.Start }
        } else null
        mutableLongStateOf(resumeDuration ?: movie.durationMillis.coerceAtLeast(Playback.Start))
    }
    var loadedPlaybackKey by remember(movie.id) { mutableStateOf<String?>(null) }
    var showSpeed by remember { mutableStateOf(false) }
    var controlsVisible by remember { mutableStateOf(false) }
    var controlsTouched by remember { mutableStateOf(false) }
    var gestureActive by remember { mutableStateOf(false) }
    var holdSpeedActive by remember { mutableStateOf(false) }
    var feedback by remember { mutableStateOf<GestureFeedback?>(null) }
    var panel by remember { mutableStateOf<String?>(null) }
    var locked by remember { mutableStateOf(false) }
    var lockButtonVisible by remember { mutableStateOf(false) }
    val context = LocalContext.current
    val movieSettings = remember(context, movie.id) { MoviePlaybackSettings(context, movie.id) }
    var scaleMode by remember(movieSettings) { mutableStateOf(movieSettings.scale) }
    fun selectScale(next: VideoScaleMode) {
        if (next == scaleMode) return
        scaleMode = next
        movieSettings.scale = next
        feedback = GestureFeedback("画面：${next.label}")
    }
    var reverseEpisodes by rememberSaveable(movie.id) { mutableStateOf(false) }
    var downloadMode by rememberSaveable(movie.id) { mutableStateOf(false) }
    var selectedRangeIndex by rememberSaveable(movie.id, routeId) { mutableIntStateOf(0) }
    var autoNextCountdown by remember { mutableStateOf<Int?>(null) }
    var autoNextFromOutro by remember { mutableStateOf(false) }
    var autoNextDismissedKey by remember { mutableStateOf<String?>(null) }
    var handledCompletionForKey by remember { mutableStateOf<String?>(null) }
    val panelDismissInteractionSource = remember { MutableInteractionSource() }
    var findingSources by remember(movie.id) { mutableStateOf(false) }
    var searchedSources by remember(movie.id) { mutableStateOf(false) }
    var sourceError by remember(movie.id) { mutableStateOf<String?>(null) }
    var switchNotice by remember { mutableStateOf<String?>(null) }
    var pendingSwitch by remember(movie.id) { mutableStateOf<PendingEpisodeSwitch?>(null) }
    var pendingSwitchInheritPos by remember(movie.id) { mutableStateOf(false) }
    var alternatives by remember(movie.id) { mutableStateOf(emptyList<Movie>()) }
    LaunchedEffect(movie.id, active, panel, findingSources) {
        if (!findingSources) return@LaunchedEffect
        if (!active || panel != "换源") {
            findingSources = false
            return@LaunchedEffect
        }
        try {
            repository.findAlternatives(movie.id) { batch ->
                alternatives = (alternatives + batch).distinctBy { it.id }
            }
            searchedSources = true
        } catch (cancelled: CancellationException) {
            throw cancelled
        } catch (_: Exception) {
            sourceError = "查找失败，请稍后重试"
        } finally {
            findingSources = false
        }
    }
    val scope = rememberCoroutineScope()
    val offlineCache = remember(context) { OfflineCacheManager.get(context.applicationContext) }
    val watchStats = remember(context) { WatchStatsStore.get(context.applicationContext) }
    val bookmarkStore = remember(context) { MomentBookmarksStore.get(context.applicationContext) }
    val frameCapturer = remember { VideoFrameCapturer() }
    val failoverTracker = playbackSession.failover
    LaunchedEffect(movie.id, routeId, episode) {
        failoverTracker.attach(movie.id, episode, routeId)
    }
    val offlineState = offlineCache.state
    var cacheNotice by remember { mutableStateOf<String?>(null) }
    val currentIndex = episodes.indexOfFirst { it.number == episode }
    val currentEpisode = episodes.getOrNull(currentIndex)
    val currentUrl = currentEpisode?.url.orEmpty()
    val nextEpisode = episodes.drop(currentIndex + 1).firstOrNull { it.url.isNotBlank() }
    val nextIntroReference = nextEpisode?.takeIf { it.url.isNotBlank() && it.url != currentUrl }
    val introReference = nextIntroReference
        ?: episodes.getOrNull(currentIndex - 1)?.takeIf { it.url.isNotBlank() && it.url != currentUrl }
    val playbackKey = ContentCacheKey.root(movie.id, routeId, episode)
    var autoSwitchingSource by remember(playbackKey) { mutableStateOf(false) }
    var autoSwitchCancelToken by remember(playbackKey) { mutableIntStateOf(0) }
    var capturingMoment by remember(playbackKey) { mutableStateOf(false) }
    val previewTime = remember(playbackKey, active, fullscreen) { mutableStateOf<Long?>(null) }
    var externalSubtitle by remember(playbackKey) { mutableStateOf<SubtitleTrack?>(null) }
    var secondarySubtitle by remember(playbackKey) { mutableStateOf<SubtitleTrack?>(null) }
    var subtitleNotice by remember(playbackKey) { mutableStateOf<String?>(null) }
    var subtitleStyle by remember(context) { mutableStateOf(SubtitleStylePreferences.read(context)) }
    val subtitlePicker = rememberLauncherForActivityResult(ActivityResultContracts.OpenDocument()) { uri ->
        if (uri != null) {
            scope.launch {
                val loaded = runCatching {
                    withContext(Dispatchers.IO) { SubtitleParser.loadFromUri(context, uri) }
                }
                loaded.onSuccess { track ->
                    externalSubtitle = track
                    subtitleNotice = null
                    feedback = GestureFeedback("已加载主字幕：${track.name}")
                }.onFailure { err ->
                    subtitleNotice = err.message ?: "无法解析字幕文件"
                }
            }
        }
    }
    val secondarySubtitlePicker = rememberLauncherForActivityResult(ActivityResultContracts.OpenDocument()) { uri ->
        if (uri != null) {
            scope.launch {
                val loaded = runCatching {
                    withContext(Dispatchers.IO) { SubtitleParser.loadFromUri(context, uri) }
                }
                loaded.onSuccess { track ->
                    secondarySubtitle = track
                    subtitleNotice = null
                    feedback = GestureFeedback("已加载副字幕：${track.name}")
                }.onFailure { err ->
                    subtitleNotice = err.message ?: "无法解析副字幕文件"
                }
            }
        }
    }
    var danmakuConfig by remember(context) { mutableStateOf(DanmakuPreferences.read(context)) }
    var danmakuTrack by remember(playbackKey) { mutableStateOf<DanmakuTrack?>(null) }
    var danmakuNotice by remember(playbackKey) { mutableStateOf<String?>(null) }
    var danmakuSearching by remember(playbackKey) { mutableStateOf(false) }
    var danmakuCandidates by remember(movie.id) { mutableStateOf<List<DanmakuEpisodeCandidate>>(emptyList()) }
    val danmakuPicker = rememberLauncherForActivityResult(ActivityResultContracts.OpenDocument()) { uri ->
        if (uri != null) {
            scope.launch {
                val loaded = runCatching {
                    withContext(Dispatchers.IO) { DanmakuParser.loadFromUri(context, uri) }
                }
                loaded.onSuccess { track ->
                    danmakuTrack = track
                    danmakuNotice = "已加载本地弹幕：${track.items.size} 条"
                    if (!danmakuConfig.enabled) {
                        danmakuConfig = danmakuConfig.copy(enabled = true)
                        DanmakuPreferences.write(context, danmakuConfig)
                    }
                    feedback = GestureFeedback("已加载 ${track.items.size} 条弹幕")
                }.onFailure { err ->
                    danmakuNotice = err.message ?: "无法解析弹幕文件"
                }
            }
        }
    }
    val hasActiveSubtitle = externalSubtitle != null || secondarySubtitle != null || controller.embeddedSubtitleTracks.any { it.selected }
    val danmakuActive = danmakuTrack != null && danmakuConfig.enabled
    val movieBookmarks = bookmarkStore.forMovie(movie.id)
    val needsResolution = currentEpisode?.resolver != null
    val canResolve = !needsResolution || playbackSession.isForeground(playbackOwner)
    var dlnaDevices by remember { mutableStateOf<List<DlnaDevice>>(emptyList()) }
    var dlnaScanning by remember { mutableStateOf(false) }
    var castDevice by remember { mutableStateOf<DlnaDevice?>(null) }
    var castStatus by remember { mutableStateOf<String?>(null) }
    var castModeLabel by remember { mutableStateOf<String?>(null) }
    var castPlaybackInfo by remember(playbackKey) { mutableStateOf<DlnaPlaybackInfo?>(null) }
    var castVolume by remember { mutableStateOf<Int?>(null) }
    var castMuted by remember { mutableStateOf(false) }
    var castPositionMillis by remember(playbackKey) { mutableLongStateOf(position) }
    val castMediaUrl = playbackSession.selection
        ?.takeIf { it.key == playbackKey && it.url.isNotBlank() }
        ?.url
        ?: currentUrl.takeIf { !needsResolution && it.isNotBlank() }
    val castMediaHeaders = playbackSession.selection
        ?.takeIf { it.key == playbackKey }
        ?.headers
        ?: currentEpisode?.headers.orEmpty()
    var resolutionAttempt by remember(playbackKey, currentEpisode) { mutableIntStateOf(0) }
    var resolutionError by remember(playbackKey, currentEpisode, resolutionAttempt) { mutableStateOf<String?>(null) }
    val effectiveResolutionError = detailError ?: resolutionError
    val resolving = detailLoading || (needsResolution && loadedPlaybackKey != playbackKey && resolutionError == null)
    LaunchedEffect(movie.id, needsDetailFetch, active, detailAttempt) {
        if (!active || !needsDetailFetch) return@LaunchedEffect
        detailLoading = true
        detailError = null
        try {
            val fetched = withContext(Dispatchers.IO) { repository.ensureMovieDetailLoaded(movie.id) }
            if (fetched.isNotEmpty()) {
                detailRoutes = fetched
                repository.getMovie(movie.id)?.let { displayMovie = it }
                val preferredRoute = fetched.firstOrNull { it.id == requestedRouteId } ?: fetched.first()
                routeId = preferredRoute.id
                val preferredTrack = preferredRoute.episodes.firstOrNull { it.number == requestedEpisode && it.url.isNotBlank() }
                    ?: preferredRoute.episodes.firstOrNull { it.url.isNotBlank() }
                if (preferredTrack != null) episode = preferredTrack.number
            } else {
                detailError = "未能从该网页提取到剧集，请重试或换源"
            }
        } catch (cancelled: CancellationException) {
            throw cancelled
        } catch (error: Exception) {
            detailError = error.message ?: "无法加载该片源详情，请重试或换源"
        } finally {
            detailLoading = false
        }
    }
    val introPreferences = remember(context, movie.id, route.id) {
        IntroSkipPreferences(context.applicationContext, movie.id, route.id)
    }
    val introRecognition = remember(introPreferences) { IntroRecognition(context) }
    var introRule by remember(introPreferences) { mutableStateOf(introPreferences.read()) }
    var introChecked by rememberSaveable(playbackKey) { mutableStateOf(false) }
    var detectedIntro by remember(introPreferences, currentEpisode) {
        mutableStateOf(currentEpisode?.let(introPreferences::readDetection))
    }
    var detectedIntroSkipped by rememberSaveable(playbackKey, currentUrl) { mutableStateOf(false) }
    var detectionRequest by remember(playbackKey, currentUrl) { mutableStateOf<Any?>(null) }
    val request = detectionRequest
    var detectionMessage by remember(playbackKey, currentUrl) { mutableStateOf<String?>(null) }
    val introPanelOpen = panel == IntroSettingsPanel
    val windowFocused = LocalWindowInfo.current.isWindowFocused
    var allowRevealVideo by remember(playbackKey) { mutableStateOf(!heroOpeningActive) }
    LaunchedEffect(playbackKey, heroOpeningActive) {
        allowRevealVideo = !heroOpeningActive
    }
    val currentMediaReady = loadedPlaybackKey == playbackKey && playbackSession.selection?.key == playbackKey &&
        controller.errorMessage == null && !controller.isBuffering
    val videoFrameReady = allowRevealVideo && loadedPlaybackKey == playbackKey &&
        playbackSession.selection?.key == playbackKey &&
        controller.hasRenderedVideoFrame && controller.errorMessage == null && effectiveResolutionError == null
    var nextIntroFinished by rememberSaveable(playbackKey, currentUrl, nextIntroReference) { mutableStateOf(false) }
    var nextIntroAttempts by rememberSaveable(playbackKey, currentUrl, nextIntroReference) { mutableIntStateOf(0) }
    var nextIntroRunning by remember(playbackKey, currentEpisode, nextIntroReference) { mutableStateOf(false) }
    var nextIntroMessage by remember(playbackKey, currentEpisode, nextIntroReference) { mutableStateOf<String?>(null) }
    val unmeteredIntro = rememberIntroUnmeteredNetwork(active && introRule.autoDetectNext && nextIntroReference != null)
    val canPrepareNextIntro = active && surfaceVisible && windowFocused && currentMediaReady && controller.isPlaying &&
        introRule.autoDetectNext && introRule.endMillis == 0L && unmeteredIntro && request == null &&
        isNearEpisodeEnd(position, knownDuration)
    val latestNextIntroEligibility by rememberUpdatedState(canPrepareNextIntro)
    val canSkipIntro = if (introRule.endMillis > 0L) introRule.canSkip(position, knownDuration)
        else detectedIntro?.canSkip(position, knownDuration) == true
    val showIntroSkip = active && !pipMode && !locked && currentMediaReady && canSkipIntro
    val latestPlaybackKey by rememberUpdatedState(playbackKey)
    val playbackControlsVisible = active && !pipMode && !locked && (controlsVisible || panel != null)
    val activeNow = rememberUpdatedState(active)
    val autoPlayNextEnabled = appearance?.autoPlayNext ?: true
    val holdSpeedPref = appearance?.holdSpeed ?: Playback.HoldSpeed
    val doubleTapSeekEnabled = appearance?.doubleTapSeekEnabled ?: false
    val videoAspect = controller.videoAspectRatio?.takeIf { playbackSession.selection?.movieId == movie.id } ?: Theme.Size.VideoAspect
    val nextBufferLabel = when {
        nextEpisode == null -> null
        nextEpisode.resolver != null -> "下一集将在播放时解析"
        controller.nextBufferedDuration > Playback.Start -> "下一集已缓冲 ${formatTime(controller.nextBufferedDuration)}" +
            if (controller.nextPreloadDuration > Playback.Start) " / ${formatTime(controller.nextPreloadDuration)}" else ""
        controller.nextBufferedBytes > Playback.Start -> "下一集已缓存 ${formatCacheSize(controller.nextBufferedBytes)}"
        else -> controller.nextPreloadMessage ?: "下一集等待预缓冲"
    }
    // 精准门控视频采样：仅当画面上方真实存在视频玻璃控件时才启用实时 PixelCopy；
    // 浮层退出期间保留 420ms 实时采样宽限，且点击继续播放后立刻切入高帧采样，让按钮按压与淡出全程实时透出底层动态画面、绝不闪黑。
    val hasVideoGlassConsumer = (fullscreen && controlsVisible) ||
        panel != null ||
        feedback != null ||
        showSpeed ||
        autoNextCountdown != null ||
        lockButtonVisible ||
        showIntroSkip ||
        castDevice != null ||
        !controller.playbackRequested ||
        controller.isBuffering ||
        resolving ||
        effectiveResolutionError != null ||
        controller.errorMessage != null
    var keepBackdropAlive by remember { mutableStateOf(hasVideoGlassConsumer) }
    LaunchedEffect(hasVideoGlassConsumer) {
        if (hasVideoGlassConsumer) {
            keepBackdropAlive = true
        } else {
            delay(420L)
            keepBackdropAlive = false
        }
    }
    val backdrop = rememberVideoBackdrop(
        enabled = surfaceVisible && !pipMode && (hasVideoGlassConsumer || keepBackdropAlive),
        ambientEnabled = surfaceVisible && active && !fullscreen && !pipMode && controller.isPlaying,
        livePlayback = controller.isPlaying || controller.isBuffering || controller.playbackRequested,
        refreshToken = position,
        frameCommitVersion = controller.frameCommitVersion,
    )
    var posterGlowSeed by remember(movie.poster) { mutableStateOf(PosterColorExtractor.peek(movie.poster)) }
    LaunchedEffect(movie.poster) {
        if (posterGlowSeed == null && movie.poster.isNotBlank()) {
            posterGlowSeed = PosterColorExtractor.extract(context.applicationContext, movie.poster)
        }
    }
    val reducedMotion = LocalReducedMotion.current
    val fallbackGlow = posterGlowSeed ?: Theme.Colors.Accent
    val rawTopGlow = backdrop.ambientColors?.first ?: fallbackGlow
    val rawBottomGlow = backdrop.ambientColors?.second ?: fallbackGlow
    val ambientSpec = if (reducedMotion) AppleMotion.colorSmooth(reduced = true) else tween<Color>(durationMillis = 1100)
    val animatedTopGlow by animateColorAsState(rawTopGlow, ambientSpec, label = "ambient-top-glow")
    val animatedBottomGlow by animateColorAsState(rawBottomGlow, ambientSpec, label = "ambient-bottom-glow")

    // 进度条 10% 刻度、片头/片尾标记与精彩片段书签视觉标记。
    val introEndMillis = if (introRule.endMillis > 0L) introRule.endMillis else (detectedIntro?.endMillis ?: 0L)
    val episodeBookmarkFractions = remember(bookmarkStore.bookmarks, movie.id, episode, knownDuration) {
        MomentBookmarksLogic.markerFractionsFor(bookmarkStore.bookmarks, movie.id, episode, knownDuration)
    }
    val seekMarkers = remember(knownDuration, introEndMillis, introRule.outroSkipMillis, episodeBookmarkFractions) {
        if (knownDuration <= Playback.Start) emptyList() else buildList {
            if (introEndMillis in 1L until knownDuration) add((introEndMillis.toFloat() / knownDuration).coerceIn(0.01f, 0.99f))
            if (introRule.outroSkipMillis in 1L until knownDuration) {
                add(((knownDuration - introRule.outroSkipMillis).toFloat() / knownDuration).coerceIn(0.01f, 0.99f))
            }
            addAll(episodeBookmarkFractions)
        }.distinct().sorted()
    }
    val seekDetents = remember(seekMarkers) {
        (1..9).map { it / 10f } + seekMarkers
    }
    var displayedPanel by remember { mutableStateOf<String?>(null) }
    LaunchedEffect(panel) { if (panel != null) displayedPanel = panel }
    var displayedFeedback by remember { mutableStateOf<GestureFeedback?>(null) }
    LaunchedEffect(feedback) { if (feedback != null) displayedFeedback = feedback }
    var displayedCountdown by remember { mutableIntStateOf(5) }
    LaunchedEffect(autoNextCountdown) { autoNextCountdown?.let { displayedCountdown = it } }

    // 自动定位到当前播放集所属的分段区间。
    val orderedEpisodes = remember(episodes, reverseEpisodes) {
        if (reverseEpisodes) episodes.asReversed() else episodes
    }
    val episodeRanges = remember(orderedEpisodes) {
        if (orderedEpisodes.size > EpisodeRangeThreshold) orderedEpisodes.chunked(EpisodeRangeSize) else emptyList()
    }
    LaunchedEffect(episode, reverseEpisodes, routeId, episodeRanges.size) {
        if (episodeRanges.isNotEmpty()) {
            val idx = episodeRanges.indexOfFirst { chunk -> chunk.any { it.number == episode } }
            if (idx >= 0) selectedRangeIndex = idx
        } else {
            selectedRangeIndex = 0
        }
    }
    val visibleEpisodes = if (episodeRanges.isNotEmpty()) {
        episodeRanges[selectedRangeIndex.coerceIn(episodeRanges.indices)]
    } else orderedEpisodes

    BackHandler(active && fullscreen && locked) {
        lockButtonVisible = true
        feedback = GestureFeedback("屏幕已锁定，请点击左侧解锁图标")
    }
    BackHandler(active && !locked && (panel != null || showSpeed)) {
        panel = null; showSpeed = false; controlsVisible = true
    }

    fun refreshProgress() {
        if (loadedPlaybackKey == null || loadedPlaybackKey != latestPlaybackKey || loadedPlaybackKey != playbackSession.selection?.key) return
        val sampled = controller.getPosition().coerceAtLeast(Playback.Start)
        if (sampled > Playback.Start || position == Playback.Start || (!controller.isBuffering && controller.errorMessage == null)) position = sampled
        controller.getDuration().takeIf { it > Playback.Start }?.let { knownDuration = it }
    }
    fun saveProgress() {
        refreshProgress()
        loadedPlaybackKey?.let { playbackSession.saveProgress(repository, it) }
    }
    fun playOrRetry() {
        if (controller.errorMessage != null || effectiveResolutionError != null) {
            autoSwitchCancelToken = 0
            failoverTracker.resetForNewEpisode(movie.id, routeId)
        }
        if (!activeNow.value || resolving) return
        autoNextCountdown = null
        handledCompletionForKey = null
        if (detailError != null) {
            detailAttempt++
        } else if (resolutionError != null || (needsResolution && controller.errorMessage != null)) {
            resolutionAttempt++
        } else {
            controller.play()
            position = controller.getPosition()
        }
    }
    fun togglePanel(name: String) {
        if (!activeNow.value) return
        panel = if (panel == name) null else name
        switchNotice = null
        showSpeed = false
        controlsVisible = true
    }
    fun seekTo(target: Long) {
        if (!activeNow.value || loadedPlaybackKey != latestPlaybackKey ||
            loadedPlaybackKey != playbackSession.selection?.key) return
        introChecked = true
        autoNextCountdown = null
        handledCompletionForKey = null
        controller.seek(target)
        position = target
        saveProgress()
    }
    fun seekByDelta(deltaMillis: Long) {
        if (!activeNow.value || loadedPlaybackKey != latestPlaybackKey ||
            loadedPlaybackKey != playbackSession.selection?.key) return
        refreshProgress()
        if (knownDuration <= Playback.Start) return
        val target = (position + deltaMillis).coerceIn(Playback.Start, knownDuration)
        seekTo(target)
        val seconds = kotlin.math.abs(deltaMillis) / Playback.MillisPerSecond
        val progress = (target.toFloat() / knownDuration.toFloat()).coerceIn(0f, 1f)
        feedback = GestureFeedback(
            text = if (deltaMillis >= 0L) "快进 ${seconds} 秒 · ${formatTime(target)}" else "快退 ${seconds} 秒 · ${formatTime(target)}",
            kind = GestureFeedbackKind.SEEK,
            progress = progress,
        )
    }
    fun updateIntroRule(rule: IntroSkipRule) {
        introPreferences.write(rule)
        introRule = rule
    }
    fun skipIntro() {
        if (loadedPlaybackKey != latestPlaybackKey || loadedPlaybackKey != playbackSession.selection?.key ||
            controller.errorMessage != null || controller.isBuffering) return
        refreshProgress()
        val duration = controller.getDuration()
        if (introRule.endMillis > 0L) {
            if (introRule.canSkip(position, duration)) seekTo(introRule.endMillis)
        } else detectedIntro?.takeIf { it.canSkip(position, duration) }?.let {
            detectedIntroSkipped = true
            seekTo(it.endMillis)
        }
    }
    val journal = (repository as? TvBoxMovieRepository)?.journal
    fun progressFor(track: Episode): EpisodeProgress? =
        if (track.number == episode && position > 0L && knownDuration > 0L) EpisodeProgress(position, knownDuration)
        else journal?.read(movie.id, routeId, track.number)

    fun selectEpisode(number: Int) {
        if (!activeNow.value) return
        autoNextCountdown = null
        autoNextDismissedKey = null
        handledCompletionForKey = null
        if (number != episode && episodes.any { it.number == number && it.url.isNotBlank() }) {
            saveProgress()
            loadedPlaybackKey = null
            position = journal?.read(movie.id, routeId, number)?.resumeAt ?: Playback.Start
            knownDuration = movie.durationMillis.coerceAtLeast(Playback.Start)
            episode = number
        }
        panel = null; controlsVisible = true
    }
    /** 宽容换源：精确匹配或单集影片直接切换；多集且命名不一致时保留当前播放并弹出确认选集，避免串集误切。 */
    fun selectRoute(target: PlaybackRoute) {
        if (!activeNow.value) return
        autoNextCountdown = null
        if (target.id != routeId) {
            val match = currentEpisode?.let { matchRouteEpisode(it, listOf(target)) }
            if (match != null) {
                saveProgress()
                loadedPlaybackKey = null
                episode = match.episode.number
                routeId = target.id
                panel = null
                pendingSwitch = null
                switchNotice = null
                controlsVisible = true
            } else {
                val playable = target.episodes.filter { it.url.isNotBlank() }
                val fallback = playable.firstOrNull { it.number == episode }
                    ?: playable.getOrNull(currentIndex.coerceIn(0, (playable.size - 1).coerceAtLeast(0)))
                    ?: playable.firstOrNull()
                if (fallback == null) {
                    switchNotice = "「${target.name}」暂无可播放剧集"
                    return
                }
                if (playable.size <= 1) {
                    saveProgress()
                    loadedPlaybackKey = null
                    position = Playback.Start
                    episode = fallback.number
                    routeId = target.id
                    panel = null
                    pendingSwitch = null
                    switchNotice = null
                    controlsVisible = true
                    return
                }
                pendingSwitchInheritPos = false
                pendingSwitch = PendingEpisodeSwitch(
                    targetName = target.name,
                    episodes = playable,
                    suggestedNumber = fallback.number,
                    onConfirm = { chosenNumber, inheritPosition ->
                        saveProgress()
                        loadedPlaybackKey = null
                        if (!inheritPosition) position = Playback.Start
                        episode = chosenNumber
                        routeId = target.id
                        pendingSwitch = null
                        switchNotice = null
                        panel = null
                        controlsVisible = true
                    },
                )
                panel = ConfirmSwitchPanel
                controlsVisible = true
            }
        } else {
            panel = null; controlsVisible = true
        }
    }
    fun selectSource(target: Movie) {
        if (!activeNow.value || onSwitchMovie == null) return
        val targetRoutes = repository.getPlaybackRoutes(target.id)
        val match = currentEpisode?.let { matchRouteEpisode(it, targetRoutes) }
        if (match != null) {
            saveProgress()
            pendingSwitch = null
            onSwitchMovie(target, WatchHistory(target.id, match.episode.number, position, knownDuration,
                System.currentTimeMillis(), routeId = match.route.id))
        } else {
            val fallbackRoute = targetRoutes.firstOrNull { r -> r.episodes.any { it.url.isNotBlank() } }
            val playable = fallbackRoute?.episodes?.filter { it.url.isNotBlank() }.orEmpty()
            val fallbackEpisode = playable.firstOrNull { it.number == episode } ?: playable.firstOrNull()
            if (fallbackRoute == null || fallbackEpisode == null) {
                switchNotice = "该片源暂无可播放剧集"
                return
            }
            if (playable.size <= 1) {
                saveProgress()
                pendingSwitch = null
                onSwitchMovie(target, WatchHistory(target.id, fallbackEpisode.number, Playback.Start, target.durationMillis,
                    System.currentTimeMillis(), routeId = fallbackRoute.id))
                return
            }
            pendingSwitchInheritPos = false
            pendingSwitch = PendingEpisodeSwitch(
                targetName = "${target.title} · ${fallbackRoute.name}",
                episodes = playable,
                suggestedNumber = fallbackEpisode.number,
                onConfirm = { chosenNumber, inheritPosition ->
                    saveProgress()
                    pendingSwitch = null
                    panel = null
                    onSwitchMovie(target, WatchHistory(
                        target.id,
                        chosenNumber,
                        if (inheritPosition) position else Playback.Start,
                        target.durationMillis,
                        System.currentTimeMillis(),
                        routeId = fallbackRoute.id,
                    ))
                },
            )
            panel = ConfirmSwitchPanel
            controlsVisible = true
        }
    }
    fun cacheEpisodes(tracks: List<Episode>) {
        val requests = tracks.filter { it.url.isNotBlank() }.map {
            OfflineRequest(movie, routeId, route.name, episodes.size, it, it.url)
        }
        cacheNotice = offlineCache.enqueue(requests)
    }
    fun recordFor(track: Episode): OfflineRecord? =
        offlineState.recordFor(ContentCacheKey.root(movie.id, routeId, track.number))
    fun toggleEpisodeDownload(track: Episode) {
        when (recordFor(track)?.status) {
            null -> cacheEpisodes(listOf(track))
            OfflineStatus.QUEUED, OfflineStatus.WAITING, OfflineStatus.DOWNLOADING ->
                offlineCache.pause(ContentCacheKey.root(movie.id, routeId, track.number))
            OfflineStatus.PAUSED, OfflineStatus.FAILED ->
                offlineCache.resume(ContentCacheKey.root(movie.id, routeId, track.number))
            OfflineStatus.COMPLETED -> cacheNotice = "${track.name} 已完成缓存"
        }
    }
    fun scanDlnaDevices() {
        if (dlnaScanning) return
        dlnaScanning = true
        castStatus = null
        scope.launch {
            try {
                val found = withContext(Dispatchers.IO) { DlnaCastClient.discover(context.applicationContext) }
                dlnaDevices = found
                if (found.isEmpty()) castStatus = "未扫描到局域网电视设备"
            } catch (cancelled: CancellationException) {
                throw cancelled
            } catch (_: Exception) {
                castStatus = "局域网扫描失败，请检查 Wi-Fi 连接"
            } finally {
                dlnaScanning = false
            }
        }
    }
    fun startCastTo(device: DlnaDevice) {
        val rawUrl = castMediaUrl
        if (rawUrl.isNullOrBlank()) {
            castStatus = "当前片源尚未解析出播放地址"
            return
        }
        refreshProgress()
        val startPos = position.coerceAtLeast(Playback.Start)
        val castTitle = listOf(movie.title, currentEpisode?.name.orEmpty()).filter { it.isNotBlank() }.joinToString(" · ")
        castStatus = "正在连接到 ${device.name}…"
        scope.launch {
            try {
                val prepared = withContext(Dispatchers.IO) {
                    val target = DlnaCastClient.prepareCastMedia(
                        context = context.applicationContext,
                        rawUrl = rawUrl,
                        contentKey = playbackKey,
                        headers = castMediaHeaders,
                        externalSubtitle = externalSubtitle,
                        subtitleOffsetMillis = subtitleStyle.offsetMillis,
                    )
                    DlnaCastClient.castMedia(device, target.castUrl, castTitle, startPos, target.options)
                    target
                }
                castDevice = device
                castModeLabel = prepared.modeLabel
                castPositionMillis = startPos
                castPlaybackInfo = DlnaPlaybackInfo(startPos, knownDuration, "PLAYING")
                castStatus = "已在电视端起播（${formatTime(startPos)}）"
                if (controller.playbackRequested) {
                    controller.pause()
                    saveProgress()
                }
                feedback = GestureFeedback("已投屏到 ${device.name}")
                if (device.renderingControlUrl != null) {
                    val (vol, muted) = withContext(Dispatchers.IO) {
                        DlnaCastClient.getVolume(device) to (DlnaCastClient.getMute(device) ?: false)
                    }
                    castVolume = vol
                    castMuted = muted
                } else {
                    castVolume = null
                    castMuted = false
                }
            } catch (cancelled: CancellationException) {
                throw cancelled
            } catch (error: Exception) {
                castStatus = error.message ?: "投屏失败，请确认电视支持该视频格式"
            }
        }
    }
    fun runCastCommand(successStatus: String, block: (DlnaDevice) -> Unit) {
        val device = castDevice ?: return
        scope.launch {
            try {
                withContext(Dispatchers.IO) { block(device) }
                castStatus = successStatus
            } catch (cancelled: CancellationException) {
                throw cancelled
            } catch (error: Exception) {
                castStatus = error.message ?: "遥控电视失败"
            }
        }
    }

    LaunchedEffect(panel) {
        if (panel == CastPanel && dlnaDevices.isEmpty() && !dlnaScanning) {
            scanDlnaDevices()
        }
    }
    // 投屏连接期间实时轮询电视端播放进度与状态（打开投屏面板时 2s 轮询，平时 5s 低频刷新）。
    LaunchedEffect(castDevice, panel, active) {
        val activeTv = castDevice ?: return@LaunchedEffect
        if (!active) return@LaunchedEffect
        while (true) {
            val info = runCatching { withContext(Dispatchers.IO) { DlnaCastClient.queryPlaybackInfo(activeTv) } }.getOrNull()
            if (info != null) {
                castPlaybackInfo = info
                if (info.positionMillis > 0L) castPositionMillis = info.positionMillis
            }
            delay(if (panel == CastPanel) 2_000L else 5_000L)
        }
    }

    LaunchedEffect(active) {
        controlsVisible = false
        if (!active) { panel = null; showSpeed = false; locked = false; autoNextCountdown = null }
    }
    LaunchedEffect(fullscreen) {
        if (fullscreen) {
            controlsVisible = false
            panel = null
            showSpeed = false
        } else {
            locked = false
            lockButtonVisible = false
        }
    }
    // 锁屏提示按钮 3 秒自动淡隐。
    LaunchedEffect(locked, lockButtonVisible) {
        if (locked && lockButtonVisible) {
            delay(3_000L)
            lockButtonVisible = false
        }
    }
    // 正在播放/缓冲时 4 秒自动收起控制栏；暂停时保持常驻（仍可单击手动隐藏）。
    LaunchedEffect(active, showSpeed, controlsTouched, controlsVisible, gestureActive, panel, controller.playbackRequested, locked) {
        if (active && controlsVisible && controller.playbackRequested && !showSpeed && !controlsTouched && !gestureActive && panel == null && !locked) {
            delay(Theme.Motion.ControlsHideMillis); controlsVisible = false
        }
    }
    LaunchedEffect(feedback, gestureActive) {
        if (!gestureActive && feedback != null) { delay(Theme.Motion.GestureFeedbackMillis); feedback = null }
    }
    LaunchedEffect(cacheNotice) {
        if (cacheNotice != null) { delay(4_000L); cacheNotice = null }
    }
    // 自动连播下一集 / 片尾跳过触发 / 定时“播完本集”处理。
    LaunchedEffect(
        active, pipMode, controller.isCompleted, controller.isPlaying, position, knownDuration,
        introRule.outroSkipMillis, nextEpisode, playbackKey, autoPlayNextEnabled, sleepTimerMinutes, autoNextDismissedKey,
    ) {
        if (!active || loadedPlaybackKey != playbackKey) return@LaunchedEffect
        if (controller.isCompleted && handledCompletionForKey != playbackKey) {
            handledCompletionForKey = playbackKey
            if (sleepTimerMinutes == 0) {
                onEpisodeCompletedForTimer?.invoke()
                feedback = GestureFeedback("定时关闭：本集已播完，已暂停")
                return@LaunchedEffect
            }
            if (autoPlayNextEnabled && nextEpisode != null && autoNextDismissedKey != playbackKey) {
                if (pipMode) {
                    selectEpisode(nextEpisode.number)
                } else {
                    autoNextFromOutro = false
                    autoNextCountdown = 5
                }
            }
            return@LaunchedEffect
        }
        val shouldSkipOutro = !controller.isCompleted && controller.isPlaying &&
            autoPlayNextEnabled && nextEpisode != null && sleepTimerMinutes != 0 &&
            autoNextDismissedKey != playbackKey && autoNextCountdown == null &&
            introRule.shouldSkipOutro(position, knownDuration)
        if (shouldSkipOutro) {
            if (pipMode) {
                selectEpisode(nextEpisode.number)
            } else {
                autoNextFromOutro = true
                autoNextCountdown = 4
            }
        }
    }
    LaunchedEffect(autoNextCountdown, playbackKey, active) {
        val currentCount = autoNextCountdown ?: return@LaunchedEffect
        if (!active) { autoNextCountdown = null; return@LaunchedEffect }
        if (currentCount <= 0) {
            autoNextCountdown = null
            nextEpisode?.let { selectEpisode(it.number) }
            return@LaunchedEffect
        }
        delay(1_000L)
        if (autoNextCountdown == currentCount) {
            autoNextCountdown = currentCount - 1
        }
    }

    LaunchedEffect(request, active, introPanelOpen, windowFocused, playbackKey, currentUrl, introReference) {
        if (request == null) return@LaunchedEffect
        try {
            val first = currentEpisode ?: return@LaunchedEffect
            val second = introReference ?: return@LaunchedEffect
            if (!active || !introPanelOpen || !windowFocused) return@LaunchedEffect
            val (match, scanCoverage) = introRecognition.compare(first, second)
            currentCoroutineContext().ensureActive()
            if (detectionRequest !== request || panel != IntroSettingsPanel ||
                !activeNow.value || latestPlaybackKey != playbackKey) return@LaunchedEffect
            if (match == null) {
                detectionMessage = when {
                    IntroAudioScanCoverage.BYTE_LIMIT in scanCoverage ->
                        "流量上限内未找到完整片头。可以换低码率线路，或手动设置片头结束点。"
                    IntroAudioScanCoverage.TIMELINE_BOUNDARY in scanCoverage ->
                        "HLS 开头的时间轴有跳变，连续区间内未找到完整片头。可以手动设置片头结束点。"
                    else -> "前 3 分钟内没有找到可靠的重复片头"
                }
            } else {
                val range = DetectedIntro(match.startMillis, match.endMillis)
                val referenceRange = DetectedIntro(match.referenceStartMillis, match.referenceEndMillis)
                introPreferences.saveDetections(first, range, second, referenceRange)
                detectedIntro = range
                detectedIntroSkipped = false
                detectionMessage = "已保存两集各自的片头位置"
            }
        } catch (cancelled: CancellationException) {
            throw cancelled
        } catch (error: PlaybackResolutionException) {
            detectionMessage = error.message ?: "无法解析这条线路"
        } catch (error: IntroAudioScanException) {
            detectionMessage = error.message ?: "暂时无法识别此线路的音频"
        } catch (_: Exception) {
            detectionMessage = "暂时无法识别此线路的音频"
        } finally {
            if (detectionRequest === request) detectionRequest = null
        }
    }
    LaunchedEffect(canPrepareNextIntro, playbackKey, currentEpisode, nextIntroReference, introRecognition) {
        val current = currentEpisode ?: return@LaunchedEffect
        val next = nextIntroReference ?: return@LaunchedEffect
        if (!canPrepareNextIntro || nextIntroFinished || nextIntroAttempts >= 3 || current.url.isBlank()) return@LaunchedEffect
        if (introPreferences.readDetection(next) != null) {
            nextIntroFinished = true
            nextIntroMessage = "已识别下一集片头"
            return@LaunchedEffect
        }

        nextIntroAttempts++
        nextIntroRunning = true
        nextIntroMessage = null
        try {
            if (!controller.nextPreloadReady) {
                playbackSession.preload(RetainedPlayback(movie.id, routeId, next.number, ""))
            }
            val (match, _) = introRecognition.compare(current, next, background = true)
            currentCoroutineContext().ensureActive()
            if (!latestNextIntroEligibility || latestPlaybackKey != playbackKey ||
                playbackSession.selection?.key != playbackKey) return@LaunchedEffect
            nextIntroFinished = true
            if (match == null) {
                nextIntroMessage = "未找到下一集的完整片头，可手动识别"
            } else {
                val nextRange = DetectedIntro(match.referenceStartMillis, match.referenceEndMillis)
                if (introPreferences.readDetection(current) == null) {
                    val currentRange = DetectedIntro(match.startMillis, match.endMillis)
                    introPreferences.saveDetections(current, currentRange, next, nextRange)
                    detectedIntro = currentRange
                } else {
                    introPreferences.saveDetection(next, nextRange)
                }
                nextIntroMessage = "已识别下一集片头"
            }
        } catch (error: CancellationException) {
            // 缓冲或短暂失焦取消时不永久锁死本集预识别，恢复稳定播放后按剩余次数重试。
            throw error
        } catch (_: Exception) {
            nextIntroFinished = true
            nextIntroMessage = "未能识别下一集片头，可手动重试"
        } finally {
            nextIntroRunning = false
        }
    }
    LaunchedEffect(playbackKey, currentEpisode, active, canResolve, resolutionAttempt) {
        if (!active || !canResolve || resolutionError != null) return@LaunchedEffect
        loadedPlaybackKey = null
        val requested = RetainedPlayback(movie.id, routeId, episode, currentUrl,
            currentEpisode?.headers.orEmpty(), originalEpisode = currentEpisode)
        val resolved = if (currentEpisode != null && needsResolution) {
            val current = playbackSession.selection
            if (current?.key == playbackKey && current.originalEpisode == currentEpisode &&
                current.url.isNotBlank() && controller.errorMessage == null) {
                current
            } else {
                playbackSession.ensurePlayback(requested.copy(url = ""), movie.durationMillis, position)
                try {
                    val media = resolvePlaybackEpisode(currentEpisode)
                    requested.copy(url = media.url, headers = media.headers)
                } catch (error: PlaybackResolutionException) {
                    resolutionError = error.message ?: "无法解析这条线路"
                    return@LaunchedEffect
                }
            }
        } else requested
        playbackSession.ensurePlayback(resolved, movie.durationMillis, position)
        if (resolved.url.isBlank()) return@LaunchedEffect
        loadedPlaybackKey = playbackKey
        val next = nextEpisode?.takeIf { it.resolver == null }
        var lastSave = Playback.Start
        var lastStatsUptime = SystemClock.uptimeMillis()
        var statsAccumMillis = 0L
        try {
            while (true) {
                refreshProgress()
                val nowUptime = SystemClock.uptimeMillis()
                val stepMs = (nowUptime - lastStatsUptime).coerceIn(0L, 2_000L)
                lastStatsUptime = nowUptime
                if (controller.isPlaying && !controller.isBuffering && activeNow.value) {
                    statsAccumMillis += stepMs
                    if (statsAccumMillis >= 10_000L) {
                        val flushSec = statsAccumMillis / 1_000L
                        statsAccumMillis %= 1_000L
                        watchStats.recordPlaybackSeconds(displayMovie, flushSec)
                    }
                }
                if (controller.isPlaying && !controller.isBuffering &&
                    loadedPlaybackKey == latestPlaybackKey && loadedPlaybackKey == playbackSession.selection?.key) {
                    if (!introChecked) {
                        introChecked = true
                        if (introRule.endMillis > 0L && introRule.automatic) skipIntro()
                    }
                    if (introRule.endMillis == 0L && introRule.automatic && !detectedIntroSkipped &&
                        detectedIntro?.canSkip(position, knownDuration) == true) {
                        skipIntro()
                    }
                }
                if (!nextIntroRunning) {
                    playbackSession.preload(RetainedPlayback(movie.id, routeId, nextEpisode?.number ?: episode,
                        next?.url.orEmpty(), next?.headers.orEmpty()))
                }
                if (controller.isPlaying && System.currentTimeMillis() - lastSave >= Theme.Motion.HistorySaveMillis) {
                    saveProgress(); lastSave = System.currentTimeMillis()
                }
                delay(Theme.Motion.PlayerPollMillis)
            }
        } finally {
            if (statsAccumMillis >= 1_000L) {
                watchStats.recordPlaybackSeconds(displayMovie, statsAccumMillis / 1_000L)
            }
            watchStats.flushAsync()
        }
    }
    // 流畅播放满 18 秒后重置自动换源计数，避免偶发抖动消耗后续容错机会。
    LaunchedEffect(playbackKey, controller.isPlaying, controller.isBuffering, active, effectiveResolutionError, controller.errorMessage) {
        if (active && controller.isPlaying && !controller.isBuffering && effectiveResolutionError == null && controller.errorMessage == null) {
            delay(AutoSourceFailoverTracker.HealthyResetMillis)
            if (activeNow.value && controller.isPlaying && !controller.isBuffering) {
                failoverTracker.markPlaybackHealthy(movie.id, routeId)
                autoSwitchCancelToken = 0
            }
        }
    }
    // A disconnected device cannot reach an alternative either. Cancel any in-flight
    // source search when a local retry, pause or a connectivity change takes priority.
    val waitingForConnection = controller.waitingForConnection
    val reconnectAttempt = controller.reconnectAttempt
    val canSwitchAfterFailure = !waitingForConnection && reconnectAttempt == 0 &&
        (effectiveResolutionError != null || controller.playbackRequested)
    suspend fun runAutoFailover(reasonLabel: String) {
        if (!canSwitchAfterFailure) return
        if (appearance?.autoSwitchSource != true || !activeNow.value || pipMode || routesOverride != null || autoSwitchingSource) return
        val nowElapsed = SystemClock.elapsedRealtime()
        if (!failoverTracker.canTrigger(nowElapsed)) return
        failoverTracker.markCurrentTried(movie.id, routeId)
        val resumePos = maxOf(position, controller.getPosition()).coerceAtLeast(Playback.Start)
        val nextRouteMatch = failoverTracker.selectFallbackRoute(currentEpisode, routes)
        if (nextRouteMatch != null) {
            failoverTracker.recordAttempt(nowElapsed)
            saveProgress()
            loadedPlaybackKey = null
            resolutionError = null
            position = resumePos
            failoverTracker.expectSwitch(movie.id, nextRouteMatch.episode.number)
            episode = nextRouteMatch.episode.number
            routeId = nextRouteMatch.route.id
            feedback = GestureFeedback("${reasonLabel}，已自动切至「${nextRouteMatch.route.name}」并恢复进度")
            return
        }
        if (onSwitchMovie == null) return
        failoverTracker.recordAttempt(nowElapsed)
        autoSwitchingSource = true
        var switched = false
        try {
            val found = kotlinx.coroutines.CompletableDeferred<Triple<Movie, PlaybackRoute, Episode>?>()
            kotlinx.coroutines.coroutineScope {
                val searchJob = launch {
                    try {
                        repository.findAlternatives(movie.id) { batch ->
                            if (!found.isCompleted) {
                                val pick = failoverTracker.selectFallbackMovie(currentEpisode, batch, repository::getPlaybackRoutes)
                                if (pick != null) found.complete(pick)
                            }
                        }
                        if (!found.isCompleted) found.complete(null)
                    } catch (c: CancellationException) {
                        throw c
                    } catch (_: Exception) {
                        if (!found.isCompleted) found.complete(null)
                    }
                }
                val pick = found.await()
                searchJob.cancel()
                if (pick != null && activeNow.value) {
                    val (altMovie, altRoute, altEpisode) = pick
                    failoverTracker.expectSwitch(altMovie.id, altEpisode.number)
                    switched = true
                    saveProgress()
                    val sourceLabel = altMovie.sourceCredit.substringAfter("片源：").substringBefore('·').trim().ifBlank { altRoute.name }
                    feedback = GestureFeedback("${reasonLabel}，已自动切换至「$sourceLabel」并恢复进度")
                    onSwitchMovie(
                        altMovie,
                        WatchHistory(
                            altMovie.id,
                            altEpisode.number,
                            resumePos,
                            knownDuration.takeIf { it > Playback.Start } ?: altMovie.durationMillis,
                            System.currentTimeMillis(),
                            routeId = altRoute.id,
                        ),
                    )
                }
            }
        } catch (c: CancellationException) {
            throw c
        } finally {
            autoSwitchingSource = false
            if (!switched && activeNow.value && currentCoroutineContext().isActive) {
                feedback = GestureFeedback("暂未找到更优可用线路，可手动换源")
            }
        }
    }
    // 故障触发 1：解析或播放报错时延迟 1.4 秒自动尝试换源并恢复进度。
    LaunchedEffect(effectiveResolutionError, controller.errorMessage, playbackKey, active, appearance?.autoSwitchSource, autoSwitchCancelToken, resolving, pipMode, canSwitchAfterFailure) {
        if (!canSwitchAfterFailure) return@LaunchedEffect
        val err = effectiveResolutionError ?: controller.errorMessage
        if (!active || pipMode || resolving || err == null || appearance?.autoSwitchSource != true || autoSwitchCancelToken != 0) return@LaunchedEffect
        delay(maxOf(AutoSourceFailoverTracker.ErrorTriggerDelayMillis, failoverTracker.remainingCooldown(SystemClock.elapsedRealtime())))
        if (activeNow.value && (effectiveResolutionError != null || controller.errorMessage != null)) {
            runAutoFailover("线路失效")
        }
    }
    // 故障触发 2：连续缓冲卡顿超过 12 秒且进度未推进时自动尝试换源。
    LaunchedEffect(controller.isBuffering, controller.isPlaying, controller.playbackRequested, playbackKey, active, appearance?.autoSwitchSource, autoSwitchCancelToken, resolving, pipMode, effectiveResolutionError, controller.errorMessage, canSwitchAfterFailure) {
        if (!canSwitchAfterFailure) return@LaunchedEffect
        if (!active || pipMode || resolving || appearance?.autoSwitchSource != true || autoSwitchCancelToken != 0) return@LaunchedEffect
        if (!controller.playbackRequested || !controller.isBuffering || controller.isPlaying) return@LaunchedEffect
        if (effectiveResolutionError != null || controller.errorMessage != null) return@LaunchedEffect
        while (activeNow.value && controller.playbackRequested && controller.isBuffering && !controller.isPlaying) {
            val startPos = controller.getPosition()
            val startBuffered = controller.bufferedPosition
            delay(maxOf(AutoSourceFailoverTracker.StallThresholdMillis, failoverTracker.remainingCooldown(SystemClock.elapsedRealtime())))
            if (!controller.waitingForConnection && controller.reconnectAttempt == 0 &&
                controller.isBuffering && !controller.isPlaying && controller.playbackRequested &&
                controller.getPosition() <= startPos + 500L && controller.bufferedPosition <= startBuffered) {
                runAutoFailover("持续卡顿")
                break
            }
        }
    }
    DisposableEffect(movie.id, playbackOwner, active) {
        if (active) playbackSession.setVisible(playbackOwner, movie.id, true)
        onDispose {
            if (active) {
                saveProgress()
                playbackSession.setVisible(playbackOwner, movie.id, false)
            }
        }
    }

    // 跨竖屏、全屏、平板分栏与系统画中画共享同一份 VideoSurface 组合身份，旋转/切布局绝不销毁重建 SurfaceView。
    val movableVideoSurface = remember(controller) {
        movableContentOf<Modifier, VideoBackdrop?> { surfaceModifier, surfaceBackdrop ->
            VideoSurface(controller, surfaceModifier, surfaceBackdrop, frameCapturer)
        }
    }
    val engineStatusLabel = if (controller.multiStreamBuffering) {
        "${controller.engineBadge} · 多路"
    } else {
        controller.engineBadge
    }

    // 画中画小窗模式：只保留纯视频画布，不渲染任何浮层、状态栏或详情列表。
    if (pipMode) {
        BoxWithConstraints(Modifier.fillMaxSize().background(Theme.Colors.Black).clipToBounds()) {
            val videoWidth = minOf(maxWidth, maxHeight * videoAspect)
            if (surfaceVisible && (active || playbackSession.selection?.movieId == movie.id)) {
                movableVideoSurface(Modifier.size(videoWidth, videoWidth / videoAspect).align(Alignment.Center), null)
            }
        }
        return
    }

    val statusBarTop = WindowInsets.statusBars.asPaddingValues().calculateTopPadding()
    val cutoutTop = WindowInsets.displayCutout.asPaddingValues().calculateTopPadding()
    val topInset = maxOf(statusBarTop, cutoutTop)
    val windowLayout = LocalWindowLayout.current
    val splitLayout = !fullscreen && windowLayout.isLargeScreen && windowLayout.isLandscape
    val widePlayer = windowLayout.isWide
    Column(Modifier.fillMaxSize()
        .background(if (fullscreen) Theme.Colors.Black else Theme.Colors.Transparent)
        .drawBehind {
            if (!fullscreen) {
                // 克制的银幕边界环境光：上缘承接状态栏，下缘自视频底边收窄 48dp 渐隐，保持下方简介纯净阅读底色。
                val topAlpha = if (Theme.isDark) 0.18f else 0.09f
                val bottomAlpha = if (Theme.isDark) 0.16f else 0.08f
                val videoBottomY = (topInset.toPx() + size.width / videoAspect.coerceAtLeast(Theme.Size.MinPortraitVideoAspect))
                    .coerceIn(0f, size.height)
                drawRect(
                    Brush.verticalGradient(
                        0f to animatedTopGlow.copy(alpha = topAlpha),
                        1f to Color.Transparent,
                        startY = 0f,
                        endY = (topInset.toPx() + 56.dp.toPx()).coerceAtLeast(1f),
                    ),
                )
                val fadeHeight = 48.dp.toPx()
                drawRect(
                    Brush.verticalGradient(
                        0f to animatedBottomGlow.copy(alpha = bottomAlpha),
                        1f to Color.Transparent,
                        startY = videoBottomY,
                        endY = (videoBottomY + fadeHeight).coerceAtMost(size.height),
                    ),
                    topLeft = Offset(0f, videoBottomY),
                    size = androidx.compose.ui.geometry.Size(size.width, fadeHeight.coerceAtMost((size.height - videoBottomY).coerceAtLeast(0f))),
                )
            }
        }
        .pointerInput(active) {
        if (active) try {
            awaitPointerEventScope {
                while (true) controlsTouched = awaitPointerEvent(PointerEventPass.Initial).changes.any { it.pressed }
            }
        } finally { controlsTouched = false }
    }) {
        if (!fullscreen) {
            Spacer(Modifier.fillMaxWidth().height(topInset))
        }
        val videoStage: @Composable (Modifier) -> Unit = { stageModifier ->
        BoxWithConstraints(
            stageModifier.background(Theme.Colors.Black).clipToBounds()
                .onGloballyPositioned { coordinates ->
                    if (active && !fullscreen) onVideoStageBounds?.invoke(coordinates.boundsInRoot())
                },
        ) {
            val stagePosterBackdrop = rememberAmbientBackdrop()
            val stageCoverVisible = surfaceVisible && !heroOpeningActive && (!active || !videoFrameReady)
            val stageFallback = remember(stagePosterBackdrop, stageCoverVisible) {
                VideoStageFallbackBackdrop(stagePosterBackdrop, preferOverVideo = stageCoverVisible)
            }
            CompositionLocalProvider(
                LocalVideoBackdrop provides backdrop,
                LocalVideoStageFallbackBackdrop provides stageFallback,
            ) {
                val panelWidth = if (widePlayer) Theme.Layout.PlayerPanelWidthWide else Theme.Size.PlayerPanelWidth
                val panelMaxHeight = if (widePlayer) Theme.Layout.PlayerPanelMaxHeightWide else Theme.Size.PlayerPanelMaxHeight
                val panelColumns = if (widePlayer) Theme.Layout.PlayerEpisodeColumnsWide else Theme.Size.PlayerEpisodeColumns
                val activeScale = if (fullscreen) scaleMode else VideoScaleMode.FIT
                val (videoWidth, videoHeight) = when (activeScale) {
                    VideoScaleMode.FIT -> {
                        val w = minOf(maxWidth, maxHeight * videoAspect)
                        w to (w / videoAspect)
                    }
                    VideoScaleMode.FILL -> {
                        val w = maxOf(maxWidth, maxHeight * videoAspect)
                        w to (w / videoAspect)
                    }
                    VideoScaleMode.RATIO_16_9 -> {
                        val targetAspect = 16f / 9f
                        val w = minOf(maxWidth, maxHeight * targetAspect)
                        w to (w / targetAspect)
                    }
                    VideoScaleMode.STRETCH -> maxWidth to maxHeight
                }
            if (surfaceVisible && (active || playbackSession.selection?.movieId == movie.id)) {
                movableVideoSurface(Modifier.size(videoWidth, videoHeight).align(Alignment.Center), backdrop)
            }
            // 海报飞入前目标区域保持黑底，避免出现两张海报重叠；落地瞬间无缝切换为舞台海报并维持至视频首帧渲染完成。
            if (heroOpeningActive) {
                Box(Modifier.matchParentSize().background(Theme.Colors.Black))
            }
            androidx.compose.animation.AnimatedVisibility(
                visible = stageCoverVisible,
                modifier = Modifier.matchParentSize(),
                enter = EnterTransition.None,
                exit = fadeOut(if (reducedMotion) snap() else tween(durationMillis = 280)),
            ) {
                // 将起播/切集/解析/缓冲期可见的封面图（或无海报时的影院径向光底）录进独立 GPU 层，让「正在缓冲…」等玻璃胶囊全程呈现真实液态玻璃折射。
                AmbientBackdropHost(stagePosterBackdrop, Modifier.fillMaxSize()) {
                    if (movie.poster.isNotBlank()) {
                        AssetImage(
                            asset = movie.poster,
                            description = movie.title,
                            modifier = Modifier.fillMaxSize(),
                            contentScale = ContentScale.Crop,
                        )
                    } else {
                        Box(
                            Modifier.fillMaxSize().background(
                                Brush.radialGradient(
                                    colors = listOf(
                                        lerp(Color(0xFF1A2538), Theme.Colors.Accent, 0.22f),
                                        Color(0xFF0B1018),
                                        Color(0xFF04060A),
                                    ),
                                ),
                            ),
                        )
                    }
                }
            }
            if (active) PlayerGestures(
                controller = controller,
                onTap = {
                    if (locked) {
                        lockButtonVisible = !lockButtonVisible
                    } else if (panel == null) {
                        controlsVisible = !controlsVisible
                        if (!controlsVisible) showSpeed = false
                    }
                },
                onSeek = ::seekTo,
                onActive = { gestureActive = it },
                onFeedback = { feedback = it },
                onHoldSpeedChanged = { holdSpeedActive = it },
                modifier = Modifier.matchParentSize(),
                onDoubleTap = {
                    if (controller.playbackRequested) { controller.pause(); saveProgress() } else playOrRetry()
                    controlsVisible = true
                    feedback = null
                },
                onDoubleTapSeek = ::seekByDelta,
                doubleTapSeekEnabled = doubleTapSeekEnabled,
                holdSpeed = holdSpeedPref,
                locked = fullscreen && locked,
                onPinchZoom = if (fullscreen) {
                    { zoomIn ->
                        selectScale(if (zoomIn) VideoScaleMode.FILL else VideoScaleMode.FIT)
                    }
                } else null,
            )
            if (!heroOpeningActive && !pipMode) {
                DanmakuOverlay(
                    track = danmakuTrack,
                    config = danmakuConfig,
                    positionMillis = position,
                    isPlaying = controller.isPlaying && !controller.isBuffering,
                    active = active,
                    modifier = Modifier.matchParentSize(),
                )
            }
            val (activePrimarySubtitle, activeSecondarySubtitle) = resolveDualSubtitleTexts(
                primaryExternal = externalSubtitle,
                secondaryExternal = secondarySubtitle,
                embeddedCueText = controller.activeEmbeddedCueText,
                positionMillis = position,
                style = subtitleStyle,
            )
            if (!heroOpeningActive && !pipMode) {
                SubtitleOverlay(
                    text = activePrimarySubtitle,
                    secondaryText = activeSecondarySubtitle,
                    style = subtitleStyle,
                    controlsVisible = playbackControlsVisible,
                    fullscreen = fullscreen,
                    modifier = Modifier.align(Alignment.BottomCenter),
                )
            }
            val error = effectiveResolutionError ?: controller.errorMessage.takeUnless { resolving }
            PlayerCenterStatusOverlay(
                heroOpeningActive = heroOpeningActive,
                active = active,
                resolving = resolving,
                error = error,
                resolutionError = effectiveResolutionError,
                currentUrl = currentUrl,
                isBuffering = controller.isBuffering,
                bufferingBytesPerSecond = controller.bufferingBytesPerSecond,
                waitingForConnection = waitingForConnection,
                reconnectAttempt = reconnectAttempt,
                currentEngine = controller.engine,
                reducedMotion = reducedMotion,
                autoSwitching = autoSwitchingSource,
                onCancelAutoSwitch = {
                    autoSwitchingSource = false
                    autoSwitchCancelToken++
                    feedback = GestureFeedback("已取消自动换源")
                },
                onRetry = ::playOrRetry,
                onSwitchSource = { togglePanel("换源") },
                onSwitchFallbackEngine = { fallbackEngine ->
                    controller.switchEngine(fallbackEngine, persist = false)
                    feedback = GestureFeedback("已切至${fallbackEngine.label}内核并续播")
                },
            )
            PlayerTopStageBadges(
                fullscreen = fullscreen,
                active = active,
                pipMode = pipMode,
                playbackControlsVisible = playbackControlsVisible,
                heroOpeningActive = heroOpeningActive,
                engineStatusLabel = engineStatusLabel,
                castDevice = castDevice,
                reducedMotion = reducedMotion,
                onOpenCastPanel = { togglePanel(CastPanel) },
            )
            val showCenterPausePlay = active && !locked && !controller.playbackRequested && !controller.isBuffering &&
                !resolving && error == null && currentUrl.isNotBlank() && panel == null &&
                !showSpeed && feedback == null && autoNextCountdown == null
            PlayerCenterPausePlayButton(
                visible = showCenterPausePlay,
                reducedMotion = reducedMotion,
                onClick = ::playOrRetry,
            )
            val showLockButton = fullscreen && active && ((!locked && playbackControlsVisible && panel == null) || (locked && lockButtonVisible))
            PlayerScreenLockButton(
                visible = showLockButton,
                locked = locked,
                reducedMotion = reducedMotion,
                onToggleLock = {
                    locked = !locked
                    lockButtonVisible = locked
                    if (locked) {
                        controlsVisible = false
                        panel = null
                        showSpeed = false
                        feedback = GestureFeedback("已锁定屏幕手势")
                    } else {
                        controlsVisible = true
                        feedback = GestureFeedback("已解锁屏幕")
                    }
                },
            )
            PlayerFullscreenTopBar(
                visible = fullscreen && playbackControlsVisible,
                landscape = windowLayout.isLandscape,
                cutoutTop = cutoutTop,
                movieTitle = movie.title,
                episodeName = currentEpisode?.name.orEmpty(),
                engineStatusLabel = engineStatusLabel,
                isFavorite = isFavorite,
                onToggleFavorite = onToggleFavorite,
                castActive = castDevice != null,
                onOpenCast = { togglePanel(CastPanel) },
                bookmarkCount = movieBookmarks.size,
                onOpenBookmarks = { togglePanel(MomentBookmarkPanel) },
                scaleModeLabel = scaleMode.label,
                onCycleScale = { selectScale(scaleMode.next()) },
                sleepTimerLabel = sleepTimerLabel,
                onOpenSleepTimer = if (onSelectSleepTimer != null) { { togglePanel(SleepTimerPanel) } } else null,
                onExitFullscreen = onFullscreen,
                reducedMotion = reducedMotion,
            )
            PlayerFullscreenBottomDock(
                visible = fullscreen && playbackControlsVisible,
                moveExtrasToTop = windowLayout.isLandscape,
                playbackKey = playbackKey,
                position = position,
                knownDuration = knownDuration,
                bufferedPosition = controller.bufferedPosition,
                playing = controller.playbackRequested,
                canNext = nextEpisode != null,
                speed = controller.speed,
                scaleModeLabel = scaleMode.label,
                sleepTimerLabel = sleepTimerLabel,
                seekDetents = seekDetents,
                seekMarkers = seekMarkers,
                onSeekPreview = { previewTime.value = it },
                hasActiveSubtitle = hasActiveSubtitle,
                danmakuActive = danmakuActive,
                bookmarkCount = movieBookmarks.size,
                castActive = castDevice != null,
                reducedMotion = reducedMotion,
                onSeek = ::seekTo,
                onPlayPause = { if (controller.playbackRequested) { controller.pause(); saveProgress() } else playOrRetry() },
                onNext = { nextEpisode?.let { selectEpisode(it.number) } },
                onSpeed = { panel = null; controlsVisible = true; showSpeed = !showSpeed },
                onCycleScale = { selectScale(scaleMode.next()) },
                onOpenSleepTimer = if (onSelectSleepTimer != null) { { togglePanel(SleepTimerPanel) } } else null,
                onEnterPip = onEnterPip,
                onOpenPanel = { togglePanel(it) },
                onToggleFullscreen = onFullscreen,
                onOpenSubtitle = { togglePanel(SubtitlePanel) },
                onOpenDanmaku = { togglePanel(DanmakuPanel) },
                onOpenBookmarks = { togglePanel(MomentBookmarkPanel) },
                onOpenCast = { togglePanel(CastPanel) },
            )
            val showAutoNext = active && !locked && autoNextCountdown != null && nextEpisode != null && panel == null
            PlayerAutoNextCard(
                visible = showAutoNext,
                fullscreen = fullscreen,
                playbackControlsVisible = playbackControlsVisible,
                upcomingEpisode = nextEpisode,
                displayedCountdown = displayedCountdown,
                autoNextFromOutro = autoNextFromOutro,
                reducedMotion = reducedMotion,
                onCancel = {
                    autoNextDismissedKey = playbackKey
                    autoNextCountdown = null
                },
                onPlayNow = { number ->
                    autoNextCountdown = null
                    selectEpisode(number)
                },
            )
            val showSkipRow = active && !locked && panel == null && !showSpeed && feedback == null && autoNextCountdown == null &&
                (showIntroSkip || (fullscreen && playbackControlsVisible))
            PlayerIntroSkipAndNextBufferOverlays(
                showSkipRow = showSkipRow,
                showIntroSkip = showIntroSkip,
                fullscreen = fullscreen,
                playbackControlsVisible = playbackControlsVisible,
                showNextBufferPill = fullscreen && playbackControlsVisible && panel == null && !showSpeed && nextBufferLabel != null,
                nextBufferLabel = nextBufferLabel,
                reducedMotion = reducedMotion,
                onSkipIntro = ::skipIntro,
                onOpenIntroSettings = { togglePanel(IntroSettingsPanel) },
            )
            PlayerSpeedPickerOverlay(
                visible = playbackControlsVisible && showSpeed,
                fullscreen = fullscreen,
                currentSpeed = controller.speed,
                reducedMotion = reducedMotion,
                onSelectSpeed = { speed ->
                    controller.setSpeed(speed)
                    // 只有手动确认的倍速才保存，长按临时加速不改写偏好。
                    if (controller.speed == speed) movieSettings.speed = speed
                    showSpeed = false
                },
            )
            PlayerGestureFeedbackOverlay(
                visible = active && feedback != null,
                hud = displayedFeedback,
                holdSpeedActive = holdSpeedActive,
                fullscreen = fullscreen,
                cutoutTop = cutoutTop,
                reducedMotion = reducedMotion,
            )
            if (active && !pipMode && !locked && panel == null) {
                SeekPreview(previewTime, playbackKey, castMediaUrl, castMediaHeaders, knownDuration,
                    Modifier.align(Alignment.Center))
            }
            val activePanelName = panel ?: displayedPanel
            PlayerDrawerOverlay(
                visible = active && !locked && panel != null,
                activePanelName = activePanelName,
                fullscreen = fullscreen,
                stageMaxWidth = maxWidth,
                stageMaxHeight = maxHeight,
                cutoutTop = cutoutTop,
                panelWidth = panelWidth,
                panelMaxHeight = panelMaxHeight,
                canToggleEpisodeOrder = episodes.size > 1,
                reverseEpisodes = reverseEpisodes,
                reducedMotion = reducedMotion,
                dismissInteractionSource = panelDismissInteractionSource,
                onToggleReverseEpisodes = { reverseEpisodes = !reverseEpisodes },
                onDismiss = { panel = null; controlsVisible = true },
            ) { compactPanel ->
                when (activePanelName) {
                    ConfirmSwitchPanel -> ConfirmEpisodeSwitchPanelContent(
                        request = pendingSwitch,
                        positionMillis = position,
                        inheritPosition = pendingSwitchInheritPos,
                        panelColumns = panelColumns,
                        onToggleInheritPosition = { pendingSwitchInheritPos = !pendingSwitchInheritPos },
                    )
                    SleepTimerPanel -> SleepTimerPanelContent(
                        selectedMinutes = sleepTimerMinutes,
                        activeLabel = sleepTimerLabel,
                        onSelect = { minutes ->
                            onSelectSleepTimer?.invoke(minutes)
                            panel = null
                            controlsVisible = true
                        },
                    )
                    SubtitlePanel -> SubtitleAndTracksPanelContent(
                        externalTrack = externalSubtitle,
                        secondaryTrack = secondarySubtitle,
                        externalNotice = subtitleNotice,
                        audioTracks = controller.audioTracks,
                        embeddedSubtitles = controller.embeddedSubtitleTracks,
                        style = subtitleStyle,
                        onImportExternal = { subtitlePicker.launch(arrayOf("*/*")) },
                        onClearExternal = {
                            externalSubtitle = null
                            subtitleNotice = null
                        },
                        onImportSecondary = { secondarySubtitlePicker.launch(arrayOf("*/*")) },
                        onClearSecondary = {
                            secondarySubtitle = null
                            subtitleNotice = null
                        },
                        onSeekToCue = { targetMs ->
                            seekTo(targetMs)
                            panel = null
                            feedback = GestureFeedback("台词定位 · ${formatTime(targetMs)}")
                        },
                        onSelectAudio = { option ->
                            controller.selectAudioTrack(option)
                            feedback = GestureFeedback("音轨：${option.label}")
                        },
                        onSelectEmbeddedSubtitle = { option ->
                            controller.selectEmbeddedSubtitleTrack(option)
                            feedback = GestureFeedback(if (option == null) "已关闭内嵌字幕" else "字幕：${option.label}")
                        },
                        onStyleChange = { updated ->
                            subtitleStyle = updated
                            SubtitleStylePreferences.write(context, updated)
                        },
                    )
                    DanmakuPanel -> DanmakuPanelContent(
                        movieTitle = displayMovie.title,
                        track = danmakuTrack,
                        notice = danmakuNotice,
                        config = danmakuConfig,
                        searching = danmakuSearching,
                        candidates = danmakuCandidates,
                        onConfigChange = { updated ->
                            danmakuConfig = updated
                            DanmakuPreferences.write(context, updated)
                        },
                        onImportLocal = { danmakuPicker.launch(arrayOf("*/*")) },
                        onClearTrack = {
                            danmakuTrack = null
                            danmakuNotice = "已清除当前弹幕"
                        },
                        onAutoMatch = { preset, serverUrl, keyword ->
                            if (!danmakuSearching) {
                                danmakuSearching = true
                                danmakuNotice = "正在从${preset.label}匹配第 $episode 集弹幕…"
                                scope.launch {
                                    val searchRes = runCatching {
                                        withContext(Dispatchers.IO) {
                                            DanmakuSourceClient.searchEpisodes(preset, serverUrl, keyword, preferredEpisode = episode)
                                        }
                                    }
                                    searchRes.onSuccess { list ->
                                        danmakuCandidates = list
                                        if (list.isEmpty()) {
                                            danmakuNotice = "未搜到公开弹幕，可精简片名或切换弹幕源重试"
                                        } else {
                                            var loaded: DanmakuTrack? = null
                                            var lastErr: Throwable? = null
                                            for (candidate in list.take(3)) {
                                                val fetchRes = runCatching {
                                                    withContext(Dispatchers.IO) {
                                                        DanmakuSourceClient.fetchEpisodeComments(serverUrl, candidate)
                                                    }
                                                }
                                                if (fetchRes.isSuccess) {
                                                    loaded = fetchRes.getOrNull()
                                                    break
                                                } else {
                                                    lastErr = fetchRes.exceptionOrNull()
                                                }
                                            }
                                            if (loaded != null) {
                                                danmakuTrack = loaded
                                                danmakuNotice = "已匹配「${loaded.title}」· ${loaded.items.size} 条弹幕"
                                                if (!danmakuConfig.enabled) {
                                                    danmakuConfig = danmakuConfig.copy(enabled = true)
                                                    DanmakuPreferences.write(context, danmakuConfig)
                                                }
                                                feedback = GestureFeedback("已加载 ${loaded.items.size} 条弹幕（${loaded.sourceLabel}）")
                                            } else {
                                                danmakuNotice = lastErr?.message ?: "匹配到 ${list.size} 个剧集，但加载弹幕失败，请手动切换其他源"
                                            }
                                        }
                                    }.onFailure { err ->
                                        danmakuNotice = err.message ?: "连接公开弹幕源失败"
                                    }
                                    danmakuSearching = false
                                }
                            }
                        },
                        onSearchOnline = { preset, serverUrl, keyword ->
                            if (!danmakuSearching) {
                                danmakuSearching = true
                                danmakuNotice = "正在搜索${preset.label}…"
                                scope.launch {
                                    val res = runCatching {
                                        withContext(Dispatchers.IO) {
                                            DanmakuSourceClient.searchEpisodes(preset, serverUrl, keyword, preferredEpisode = episode)
                                        }
                                    }
                                    res.onSuccess { list ->
                                        danmakuCandidates = list
                                        danmakuNotice = if (list.isEmpty()) "未搜到匹配剧集，可换关键词或切换弹幕源" else "找到 ${list.size} 个公开弹幕剧集"
                                    }.onFailure { err ->
                                        danmakuNotice = err.message ?: "连接弹幕源失败"
                                    }
                                    danmakuSearching = false
                                }
                            }
                        },
                        onLoadDirectUrl = { url ->
                            if (!danmakuSearching) {
                                danmakuSearching = true
                                danmakuNotice = "正在拉取弹幕文件…"
                                scope.launch {
                                    val res = runCatching {
                                        withContext(Dispatchers.IO) { DanmakuSourceClient.fetchDirectUrl(url) }
                                    }
                                    res.onSuccess { track ->
                                        danmakuTrack = track
                                        danmakuNotice = "已加载 ${track.items.size} 条弹幕（${track.sourceLabel}）"
                                        if (!danmakuConfig.enabled) {
                                            danmakuConfig = danmakuConfig.copy(enabled = true)
                                            DanmakuPreferences.write(context, danmakuConfig)
                                        }
                                        feedback = GestureFeedback("已加载 ${track.items.size} 条弹幕")
                                    }.onFailure { err ->
                                        danmakuNotice = err.message ?: "拉取弹幕失败"
                                    }
                                    danmakuSearching = false
                                }
                            }
                        },
                        onSelectCandidate = { serverUrl, candidate ->
                            if (!danmakuSearching) {
                                danmakuSearching = true
                                danmakuNotice = "正在加载「${candidate.displayLabel}」弹幕…"
                                scope.launch {
                                    val res = runCatching {
                                        withContext(Dispatchers.IO) { DanmakuSourceClient.fetchEpisodeComments(serverUrl, candidate) }
                                    }
                                    res.onSuccess { track ->
                                        danmakuTrack = track
                                        danmakuNotice = "已加载 ${track.items.size} 条弹幕（${track.sourceLabel}）"
                                        if (!danmakuConfig.enabled) {
                                            danmakuConfig = danmakuConfig.copy(enabled = true)
                                            DanmakuPreferences.write(context, danmakuConfig)
                                        }
                                        feedback = GestureFeedback("已加载 ${track.items.size} 条弹幕")
                                    }.onFailure { err ->
                                        danmakuNotice = err.message ?: "获取剧集弹幕失败"
                                    }
                                    danmakuSearching = false
                                }
                            }
                        },
                    )
                    MomentBookmarkPanel -> MomentBookmarksPanelContent(
                        movieId = movie.id,
                        currentEpisode = episode,
                        currentPositionMillis = position,
                        allBookmarks = bookmarkStore.bookmarks,
                        capturing = capturingMoment,
                        onCaptureMoment = { note ->
                            if (!capturingMoment) {
                                capturingMoment = true
                                refreshProgress()
                                val snapPos = position.coerceAtLeast(Playback.Start)
                                val snapDur = knownDuration
                                val snapEp = episode
                                val snapEpName = currentEpisode?.name.orEmpty()
                                val snapRouteId = routeId
                                val snapKey = playbackKey
                                val snapUrl = castMediaUrl
                                val snapHeaders = castMediaHeaders
                                scope.launch {
                                    try {
                                        val frame = frameCapturer.captureFrame()
                                            ?: snapUrl?.let { extractPreview(context.applicationContext, snapKey, it, snapHeaders, snapPos) }
                                        val saved = withContext(Dispatchers.IO) {
                                            bookmarkStore.saveMoment(
                                                movie = displayMovie,
                                                routeId = snapRouteId,
                                                episode = snapEp,
                                                episodeName = snapEpName,
                                                positionMillis = snapPos,
                                                durationMillis = snapDur,
                                                note = note,
                                                frameBitmap = frame,
                                            )
                                        }
                                        frame?.recycle()
                                        feedback = GestureFeedback("已收藏瞬间 · ${formatTime(saved.positionMillis)}")
                                    } finally {
                                        capturingMoment = false
                                    }
                                }
                            }
                        },
                        onJumpToMoment = { item ->
                            panel = null
                            if (item.movieId == movie.id) {
                                if (item.episode == episode && (item.routeId == null || item.routeId == routeId)) {
                                    seekTo(item.positionMillis)
                                } else {
                                    saveProgress()
                                    loadedPlaybackKey = null
                                    if (item.routeId != null && routes.any { it.id == item.routeId }) {
                                        routeId = item.routeId
                                    }
                                    episode = item.episode
                                    position = item.positionMillis
                                }
                                feedback = GestureFeedback("已跳转 · ${formatTime(item.positionMillis)}")
                            } else if (onSwitchMovie != null) {
                                val targetMovie = repository.getMovie(item.movieId)
                                if (targetMovie != null) {
                                    saveProgress()
                                    onSwitchMovie(
                                        targetMovie,
                                        WatchHistory(
                                            targetMovie.id,
                                            item.episode,
                                            item.positionMillis,
                                            item.durationMillis,
                                            System.currentTimeMillis(),
                                            routeId = item.routeId,
                                        ),
                                    )
                                } else {
                                    feedback = GestureFeedback("该影片已不在本地记录中")
                                }
                            }
                        },
                        onDeleteMoment = { item ->
                            bookmarkStore.deleteBookmark(item.id)
                            feedback = GestureFeedback("已删除精彩书签")
                        },
                    )
                    CastPanel -> DlnaCastPanelContent(
                        devices = dlnaDevices,
                        scanning = dlnaScanning,
                        connectedDevice = castDevice,
                        playbackInfo = castPlaybackInfo,
                        castModeLabel = castModeLabel,
                        tvVolume = castVolume,
                        tvMuted = castMuted,
                        statusMessage = castStatus,
                        canCastCurrent = !castMediaUrl.isNullOrBlank(),
                        onRescan = ::scanDlnaDevices,
                        onSelectDevice = ::startCastTo,
                        onPlay = { runCastCommand("已发送电视播放指令", DlnaCastClient::play) },
                        onPause = { runCastCommand("已发送电视暂停指令", DlnaCastClient::pause) },
                        onSeekTo = { target ->
                            val safeTarget = target.coerceAtLeast(Playback.Start)
                            castPositionMillis = safeTarget
                            castPlaybackInfo = castPlaybackInfo?.copy(positionMillis = safeTarget)
                            runCastCommand("已定位至 ${formatTime(safeTarget)}") { tv ->
                                DlnaCastClient.seek(tv, safeTarget)
                            }
                        },
                        onSeekDelta = { delta ->
                            val maxDur = castPlaybackInfo?.durationMillis?.takeIf { it > Playback.Start }
                                ?: knownDuration.takeIf { it > Playback.Start } ?: Long.MAX_VALUE
                            val base = castPlaybackInfo?.positionMillis?.takeIf { it > 0L } ?: castPositionMillis
                            val target = (base + delta).coerceIn(Playback.Start, maxDur)
                            castPositionMillis = target
                            castPlaybackInfo = castPlaybackInfo?.copy(positionMillis = target)
                            runCastCommand("已定位至 ${formatTime(target)}") { tv ->
                                DlnaCastClient.seek(tv, target)
                            }
                        },
                        onSyncPosition = {
                            refreshProgress()
                            val target = position.coerceAtLeast(Playback.Start)
                            castPositionMillis = target
                            castPlaybackInfo = castPlaybackInfo?.copy(positionMillis = target)
                            runCastCommand("已同步本地进度 ${formatTime(target)}") { tv ->
                                DlnaCastClient.seek(tv, target)
                            }
                        },
                        onVolumeDelta = { delta ->
                            val tv = castDevice ?: return@DlnaCastPanelContent
                            scope.launch {
                                try {
                                    val updated = withContext(Dispatchers.IO) {
                                        val current = castVolume ?: DlnaCastClient.getVolume(tv) ?: 50
                                        val target = (current + delta).coerceIn(0, 100)
                                        DlnaCastClient.setVolume(tv, target)
                                        target
                                    }
                                    castVolume = updated
                                    if (updated > 0 && castMuted) castMuted = false
                                    castStatus = "电视音量：$updated%"
                                } catch (cancelled: CancellationException) {
                                    throw cancelled
                                } catch (error: Exception) {
                                    castStatus = error.message ?: "调节电视音量失败"
                                }
                            }
                        },
                        onToggleMute = {
                            val tv = castDevice ?: return@DlnaCastPanelContent
                            val nextMuted = !castMuted
                            scope.launch {
                                try {
                                    withContext(Dispatchers.IO) { DlnaCastClient.setMute(tv, nextMuted) }
                                    castMuted = nextMuted
                                    castStatus = if (nextMuted) "电视已静音" else "已取消电视静音"
                                } catch (cancelled: CancellationException) {
                                    throw cancelled
                                } catch (error: Exception) {
                                    castStatus = error.message ?: "切换电视静音失败"
                                }
                            }
                        },
                        onDisconnect = {
                            val activeTv = castDevice
                            castDevice = null
                            castPlaybackInfo = null
                            castModeLabel = null
                            castVolume = null
                            castMuted = false
                            castStatus = "已退出投屏"
                            scope.launch {
                                withContext(Dispatchers.IO) {
                                    if (activeTv != null) runCatching { DlnaCastClient.stop(activeTv) }
                                    DlnaLocalMediaServer.stop()
                                }
                            }
                            feedback = GestureFeedback("已断开电视投屏")
                        },
                    )
                    IntroSettingsPanel -> {
                        val remainingMillis = (knownDuration - position).coerceAtLeast(0L)
                        IntroSkipSettings(
                            manualEndMillis = introRule.endMillis.takeIf { it > 0L },
                            outroSkipMillis = introRule.outroSkipMillis,
                            detected = detectedIntro,
                            autoSkip = introRule.automatic,
                            autoDetectNext = introRule.autoDetectNext,
                            canAutoDetectNext = episodes.size > 1,
                            currentMillis = position,
                            remainingMillis = remainingMillis,
                            canSetEnd = currentMediaReady && position in MinimumIntroEndMillis until knownDuration,
                            canSetOutro = currentMediaReady && remainingMillis in MinimumOutroMillis..MaximumOutroMillis && knownDuration > remainingMillis + 10_000L,
                            canDetect = currentUrl.isNotBlank() && introReference != null,
                            detecting = request != null,
                            playing = controller.isPlaying,
                            detectionMessage = detectionMessage,
                            nextDetectionMessage = when {
                                !introRule.autoDetectNext -> null
                                nextIntroRunning -> "正在识别下一集片头…"
                                else -> nextIntroMessage
                            },
                            onDetect = {
                                if (detectionRequest != null) {
                                    detectionRequest = null
                                    detectionMessage = "已停止识别"
                                } else if (currentUrl.isNotBlank() && introReference != null) {
                                    if (controller.isPlaying || controller.isBuffering) controller.pause()
                                    detectionMessage = null
                                    detectionRequest = Any()
                                }
                            },
                            onSetEnd = {
                                refreshProgress()
                                if (loadedPlaybackKey == latestPlaybackKey &&
                                    loadedPlaybackKey == playbackSession.selection?.key &&
                                    !controller.isBuffering && controller.errorMessage == null &&
                                    position in MinimumIntroEndMillis until controller.getDuration()) {
                                    updateIntroRule(introRule.copy(endMillis = position))
                                }
                            },
                            onSetOutro = {
                                refreshProgress()
                                val duration = controller.getDuration()
                                val remain = (duration - position).coerceAtLeast(0L)
                                if (loadedPlaybackKey == latestPlaybackKey &&
                                    loadedPlaybackKey == playbackSession.selection?.key &&
                                    !controller.isBuffering && controller.errorMessage == null &&
                                    remain in MinimumOutroMillis..MaximumOutroMillis && duration > remain + 10_000L) {
                                    updateIntroRule(introRule.copy(outroSkipMillis = remain))
                                }
                            },
                            onClearOutro = { updateIntroRule(introRule.copy(outroSkipMillis = 0L)) },
                            onAutoSkipChange = { updateIntroRule(introRule.copy(automatic = it)) },
                            onAutoDetectNextChange = { updateIntroRule(introRule.copy(autoDetectNext = it)) },
                            onClear = {
                                if (introRule.endMillis > 0L) {
                                    updateIntroRule(introRule.copy(endMillis = 0L, automatic = detectedIntro != null && introRule.automatic))
                                } else {
                                    currentEpisode?.let(introPreferences::clearDetection)
                                    detectedIntro = null
                                    detectionMessage = null
                                }
                            },
                        )
                    }
                    "选集" -> EpisodeDrawerPanelContent(
                        switchNotice = switchNotice,
                        episodeRanges = episodeRanges,
                        selectedRangeIndex = selectedRangeIndex,
                        visibleEpisodes = visibleEpisodes,
                        currentEpisodeNumber = episode,
                        panelColumns = panelColumns,
                        compactPanel = compactPanel,
                        recordFor = ::recordFor,
                        progressFor = ::progressFor,
                        onSelectRange = { selectedRangeIndex = it },
                        onSelectEpisode = ::selectEpisode,
                        onToggleEpisodeDownload = ::toggleEpisodeDownload,
                    )
                    else -> RouteAndSourceDrawerPanelContent(
                        currentEpisode = currentEpisode,
                        routes = routes,
                        currentRouteId = route.id,
                        alternatives = alternatives,
                        repository = repository,
                        switchNotice = switchNotice,
                        canSwitchMovie = onSwitchMovie != null,
                        findingSources = findingSources,
                        searchedSources = searchedSources,
                        sourceError = sourceError,
                        onSelectRoute = ::selectRoute,
                        onFindAlternatives = {
                            if (!findingSources) {
                                alternatives = emptyList()
                                sourceError = null
                                searchedSources = false
                                findingSources = true
                            }
                        },
                        onSelectSource = ::selectSource,
                    )
                }
            }
        }
        }
        }
        val controlsBar: @Composable () -> Unit = {
            val barShape = RoundedCornerShape(24.dp)
            AmbientGlassSurface(
                Modifier.fillMaxWidth()
                    .padding(horizontal = Theme.Space.Medium, vertical = Theme.Space.Small),
                shape = barShape,
                style = CatalogGlassStyle.SCROLL,
            ) {
                PlaybackControls(
                    fullscreen = false,
                    playbackKey = playbackKey,
                    position = position,
                    knownDuration = knownDuration,
                    bufferedPosition = controller.bufferedPosition,
                    playing = controller.playbackRequested,
                    canNext = nextEpisode != null,
                    speed = controller.speed,
                    scaleModeLabel = null,
                    sleepTimerLabel = sleepTimerLabel,
                    detentFractions = seekDetents,
                    markerFractions = seekMarkers,
                    onSeekPreview = { previewTime.value = it },
                    onSeek = ::seekTo,
                    onPlayPause = { if (controller.playbackRequested) { controller.pause(); saveProgress() } else playOrRetry() },
                    onNext = { nextEpisode?.let { selectEpisode(it.number) } },
                    onSpeed = { controlsVisible = true; showSpeed = !showSpeed },
                    onCycleScale = null,
                    onSleepTimer = if (onSelectSleepTimer != null) { { togglePanel(SleepTimerPanel) } } else null,
                    onEnterPip = onEnterPip,
                    onPanel = { togglePanel(it) },
                    onToggleFullscreen = onFullscreen,
                    onIntroSettings = { togglePanel(IntroSettingsPanel) },
                    onSubtitle = { togglePanel(SubtitlePanel) },
                    subtitleActive = hasActiveSubtitle,
                    onDanmaku = { togglePanel(DanmakuPanel) },
                    danmakuActive = danmakuActive,
                    onBookmarks = { togglePanel(MomentBookmarkPanel) },
                    bookmarkCount = movieBookmarks.size,
                    onCast = { togglePanel(CastPanel) },
                    castActive = castDevice != null,
                )
            }
        }
        val details: @Composable (Modifier) -> Unit = { detailsModifier ->
            PlayerDetailSection(
                movie = displayMovie,
                route = route,
                nextBufferLabel = nextBufferLabel,
                episodes = episodes,
                visibleEpisodes = visibleEpisodes,
                episodeRanges = episodeRanges,
                selectedRangeIndex = selectedRangeIndex,
                currentEpisodeNumber = episode,
                reverseEpisodes = reverseEpisodes,
                downloadMode = downloadMode,
                cacheNotice = cacheNotice,
                isFavorite = isFavorite,
                splitLayout = splitLayout,
                bottomPadding = bottomPadding,
                recordFor = ::recordFor,
                progressFor = ::progressFor,
                onToggleFavorite = onToggleFavorite,
                onManageCollections = onManageCollections,
                onOpenRoutes = { togglePanel("换源") },
                onToggleReverseEpisodes = { reverseEpisodes = !reverseEpisodes },
                onToggleDownloadMode = { downloadMode = !downloadMode },
                onCacheAll = { cacheEpisodes(it) },
                onSelectRange = { selectedRangeIndex = it },
                onSelectEpisode = ::selectEpisode,
                onToggleEpisodeDownload = ::toggleEpisodeDownload,
                modifier = detailsModifier,
            )
        }
        if (splitLayout) {
            // 平板横屏分栏播放舞台：左侧圆角影院舞台 + 等宽控制栏，右侧完整高度详情与多列选集。
            Row(
                Modifier.fillMaxWidth().weight(Theme.Size.Weight)
                    .padding(start = Theme.Space.Large, end = Theme.Space.Small, top = Theme.Space.Small, bottom = bottomPadding),
                horizontalArrangement = Arrangement.spacedBy(Theme.Space.Medium),
            ) {
                BoxWithConstraints(Modifier.weight(Theme.Layout.PlayerSplitMainWeight).fillMaxHeight()) {
                    val paneMaxWidth = maxWidth
                    val stageAspect = videoAspect.coerceAtLeast(Theme.Size.MinPortraitVideoAspect)
                    val singleRowControls = paneMaxWidth >= 560.dp && LocalDensity.current.fontScale <= 1.15f
                    val controlsAllowance = if (singleRowControls) Theme.Size.PlayerControlsHeight + 28.dp
                        else Theme.Size.PlayerControlsHeight + 76.dp
                    val stageHeight = (maxHeight - controlsAllowance).coerceAtLeast(Theme.Space.None)
                    val stageWidth = minOf(paneMaxWidth, stageHeight * stageAspect)
                    val stageShape = RoundedCornerShape(20.dp)
                    Column(
                        Modifier.fillMaxSize(),
                        verticalArrangement = Arrangement.spacedBy(Theme.Space.Small, Alignment.CenterVertically),
                        horizontalAlignment = Alignment.CenterHorizontally,
                    ) {
                        videoStage(
                            Modifier.width(stageWidth)
                                .aspectRatio(stageAspect)
                                .appleFloatingShadow(stageShape, elevation = 18.dp)
                                .clip(stageShape)
                                .border(Theme.Space.Hairline, Theme.Colors.Border.copy(alpha = if (Theme.isDark) 0.28f else 0.35f), stageShape),
                        )
                        Box(Modifier.width(stageWidth.coerceAtLeast(minOf(paneMaxWidth, 560.dp)))) {
                            controlsBar()
                        }
                    }
                }
                details(Modifier.weight(Theme.Layout.PlayerSplitSideWeight).fillMaxHeight())
            }
        } else {
            val portraitStageModifier = when {
                fullscreen -> Modifier.fillMaxWidth().weight(Theme.Size.FullscreenWeight)
                windowLayout.isLargeScreen -> Modifier.fillMaxWidth()
                    .aspectRatio(videoAspect.coerceAtLeast(Theme.Size.MinPortraitVideoAspect))
                    .heightIn(max = 380.dp)
                else -> Modifier.fillMaxWidth().aspectRatio(videoAspect.coerceAtLeast(Theme.Size.MinPortraitVideoAspect))
            }
            videoStage(portraitStageModifier)
            if (!fullscreen) controlsBar()
            if (!fullscreen) details(Modifier.fillMaxWidth().weight(Theme.Size.Weight))
        }
    }
}
