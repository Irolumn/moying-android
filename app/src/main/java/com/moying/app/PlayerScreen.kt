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
import androidx.compose.animation.fadeIn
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
import androidx.compose.ui.graphics.drawOutline
import androidx.compose.ui.graphics.lerp
import androidx.compose.ui.input.pointer.PointerEventPass
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.layout.boundsInRoot
import androidx.compose.ui.layout.onGloballyPositioned
import androidx.compose.ui.layout.positionInParent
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
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

internal const val IntroSettingsPanel = "片头设置"
internal const val SleepTimerPanel = "定时关闭"
internal const val SubtitlePanel = "字幕与音轨"
internal const val CastPanel = "投屏"
internal const val MoreSettingsPanel = "更多设置"
internal const val ConfirmSwitchPanel = "确认目标集数"
internal const val MinimumIntroEndMillis = 1_000L
internal const val MinimumOutroMillis = 5_000L
internal const val MaximumOutroMillis = 600_000L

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
internal fun shouldShowCenterPausePlay(
    active: Boolean,
    locked: Boolean,
    playbackKey: String,
    loadedPlaybackKey: String?,
    sessionSelectionKey: String?,
    playbackRequested: Boolean,
    isBuffering: Boolean,
    resolving: Boolean,
    hasError: Boolean,
    hasUrl: Boolean,
    hasOpenPanel: Boolean,
    showSpeed: Boolean,
    hasFeedback: Boolean,
    hasAutoNextCountdown: Boolean,
): Boolean = active && !locked &&
    loadedPlaybackKey == playbackKey &&
    sessionSelectionKey == playbackKey &&
    !playbackRequested && !isBuffering &&
    !resolving && !hasError && hasUrl && !hasOpenPanel &&
    !showSpeed && !hasFeedback && !hasAutoNextCountdown

@Composable
fun PlayerScreen(
    movie: Movie, initialHistory: WatchHistory?, repository: MovieRepository,
    controller: PlayerController, fullscreen: Boolean, onFullscreen: () -> Unit,
    playbackSession: PlaybackSession, playbackOwner: Any,
    onSwitchMovie: ((Movie, WatchHistory) -> Unit)? = null,
    replay: Boolean = false,
    requestId: Int = 0,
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
    onTicket: ((String) -> Unit)? = null,
    onVideoStageBounds: ((Rect) -> Unit)? = null,
    heroOpeningActive: Boolean = false,
    heroStageArtwork: String? = null,
    onRegisterClosingSnapshot: ((() -> androidx.compose.ui.graphics.ImageBitmap?)?) -> Unit = {},
    onBack: (() -> Unit)? = null,
    onSearchPerson: ((String) -> Unit)? = null,
    onUndoNotice: ((String, () -> Unit) -> Unit)? = null,
    onOpenDiary: ((Movie) -> Unit)? = null,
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
        if (routesOverride != null) null else playbackSession.selection?.takeIf { it.movieId == movie.id && it.replay == replay && it.requestId == requestId }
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
    var pendingAutoPlayKey by remember(movie.id) { mutableStateOf<String?>(null) }
    var showSpeed by remember { mutableStateOf(false) }
    var controlsVisible by remember { mutableStateOf(false) }
    var controlsTouched by remember { mutableStateOf(false) }
    var gestureActive by remember { mutableStateOf(false) }
    var holdSpeedActive by remember { mutableStateOf(false) }
    var feedback by remember { mutableStateOf<GestureFeedback?>(null) }
    var panel by remember { mutableStateOf<String?>(null) }
    var locked by remember { mutableStateOf(false) }
    var lockButtonVisible by remember { mutableStateOf(false) }
    var lockButtonOnRight by remember { mutableStateOf(false) }
    var nightDimAlpha by remember { mutableFloatStateOf(0f) }
    var lockedHoldSpeed by remember(movie.id) { mutableStateOf<Float?>(null) }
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
    val offlineRecords = offlineCache.state.records
    val episodeDownloads = remember(offlineRecords, movie.id, routeId) {
        indexEpisodeDownloads(offlineRecords, movie.id, routeId)
    }
    var cacheNotice by remember { mutableStateOf<String?>(null) }
    val currentIndex = episodes.indexOfFirst { it.number == episode }
    val currentEpisode = episodes.getOrNull(currentIndex)
    val currentUrl = currentEpisode?.url.orEmpty()
    val nextEpisode = episodes.drop(currentIndex + 1).firstOrNull { it.url.isNotBlank() }
    val nextIntroReference = nextEpisode?.takeIf { it.url.isNotBlank() && it.url != currentUrl }
    val introReference = nextIntroReference
        ?: episodes.getOrNull(currentIndex - 1)?.takeIf { it.url.isNotBlank() && it.url != currentUrl }
    val playbackKey = ContentCacheKey.root(movie.id, routeId, episode)
    val latestPlaybackKey by rememberUpdatedState(playbackKey)
    var autoSwitchingSource by remember(playbackKey) { mutableStateOf(false) }
    var autoSwitchCancelToken by remember(playbackKey) { mutableIntStateOf(0) }
    var capturingMoment by remember(playbackKey) { mutableStateOf(false) }
    val previewTime = remember(playbackKey, active, fullscreen) { mutableStateOf<Long?>(null) }
    var scrubPrecision by remember(playbackKey, active, fullscreen) { mutableStateOf(ScrubPrecision.NORMAL) }
    var externalSubtitle by remember(playbackKey) { mutableStateOf<SubtitleTrack?>(null) }
    var secondarySubtitle by remember(playbackKey) { mutableStateOf<SubtitleTrack?>(null) }
    var subtitleNotice by remember(playbackKey) { mutableStateOf<String?>(null) }
    var subtitleStyle by remember(context) { mutableStateOf(SubtitleStylePreferences.read(context)) }
    var pendingAttachment by remember(playbackKey) { mutableStateOf<String?>(null) }
    var primaryImport by remember(playbackKey) { mutableStateOf<kotlinx.coroutines.Job?>(null) }
    var secondaryImport by remember(playbackKey) { mutableStateOf<kotlinx.coroutines.Job?>(null) }
    DisposableEffect(playbackKey) {
        onDispose {
            primaryImport?.cancel()
            secondaryImport?.cancel()
        }
    }
    val subtitlePicker = rememberLauncherForActivityResult(ActivityResultContracts.OpenDocument()) { uri ->
        if (pendingAttachment != "primary") return@rememberLauncherForActivityResult
        pendingAttachment = null
        if (uri != null) {
            val targetKey = latestPlaybackKey
            primaryImport?.cancel()
            primaryImport = scope.launch {
                val loaded = runCatching {
                    withContext(Dispatchers.IO) { SubtitleParser.loadFromUri(context, uri) }
                }
                ensureActive()
                if (latestPlaybackKey != targetKey) return@launch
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
        if (pendingAttachment != "secondary") return@rememberLauncherForActivityResult
        pendingAttachment = null
        if (uri != null) {
            val targetKey = latestPlaybackKey
            secondaryImport?.cancel()
            secondaryImport = scope.launch {
                val loaded = runCatching {
                    withContext(Dispatchers.IO) { SubtitleParser.loadFromUri(context, uri) }
                }
                ensureActive()
                if (latestPlaybackKey != targetKey) return@launch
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
    var danmakuAutoRelayActive by rememberSaveable(movie.id) { mutableStateOf(false) }
    var danmakuRelayKeyword by rememberSaveable(movie.id) { mutableStateOf("") }
    val danmakuLookup = remember(playbackKey) { DanmakuLookup(scope) }
    DisposableEffect(danmakuLookup) {
        onDispose { danmakuLookup.reset() }
    }
    fun showDanmaku(track: DanmakuTrack) {
        danmakuTrack = track
        danmakuAutoRelayActive = !movie.id.isDeviceMovieId()
        if (!danmakuConfig.enabled) {
            danmakuConfig = danmakuConfig.copy(enabled = true)
            DanmakuPreferences.write(context, danmakuConfig)
        }
        feedback = GestureFeedback("已加载 ${track.items.size} 条弹幕（${track.sourceLabel}）")
    }
    // 跨集弹幕自动接力：本片已开启过弹幕匹配时，切集后自动静默为新集拉取对应弹幕，无需每集重搜。
    LaunchedEffect(playbackKey, danmakuAutoRelayActive, danmakuConfig.enabled, active) {
        if (!active || !danmakuAutoRelayActive || !danmakuConfig.enabled || danmakuTrack != null) return@LaunchedEffect
        val keyword = danmakuRelayKeyword.ifBlank { displayMovie.title }.trim()
        if (keyword.isEmpty()) return@LaunchedEffect
        val servers = danmakuConfig.serverUrl.trim()
        if (danmakuConfig.sourcePreset == DanmakuSourcePreset.CUSTOM && servers.isEmpty()) return@LaunchedEffect
        delay(450L)
        if (danmakuTrack == null && danmakuConfig.enabled) {
            val target = DanmakuMatching.target(
                keyword, episode, currentEpisode?.name.orEmpty(), displayMovie.year, knownDuration,
            )
            danmakuLookup.search(
                danmakuConfig.sourcePreset,
                servers,
                target,
                danmakuConfig.includeCustomInAuto,
                auto = true,
                loaded = { track ->
                    danmakuTrack = track
                    feedback = GestureFeedback("已自动接力 ${track.items.size} 条弹幕")
                },
            )
        }
    }
    val danmakuPicker = rememberLauncherForActivityResult(ActivityResultContracts.OpenDocument()) { uri ->
        if (pendingAttachment != "danmaku") return@rememberLauncherForActivityResult
        pendingAttachment = null
        if (uri != null) {
            danmakuLookup.reset()
            danmakuAutoRelayActive = false
            danmakuLookup.select({ track ->
                showDanmaku(track)
                danmakuAutoRelayActive = false
            }) { DanmakuParser.loadFromUri(context, uri) }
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
                val resume = if (replay) initialHistory else repository.historyFor(movie.id)
                val preferredRoute = fetched.firstOrNull { it.id == (resume?.routeId ?: requestedRouteId) } ?: fetched.first()
                routeId = preferredRoute.id
                val preferredTrack = preferredRoute.episodes.firstOrNull { it.number == (resume?.episode ?: requestedEpisode) && it.url.isNotBlank() }
                    ?: preferredRoute.episodes.firstOrNull { it.url.isNotBlank() }
                if (preferredTrack != null) {
                    episode = preferredTrack.number
                    if (resume != null && resume.episode == episode) position = resume.positionMillis
                }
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
    val playbackControlsVisible = active && !pipMode && !locked && (controlsVisible || panel != null)
    val activeNow = rememberUpdatedState(active)
    val autoPlayNextEnabled = appearance?.autoPlayNext ?: true
    val holdSpeedPref = appearance?.holdSpeed ?: Playback.HoldSpeed
    val videoAspect = controller.videoAspectRatio?.takeIf { playbackSession.selection?.movieId == movie.id } ?: Theme.Size.VideoAspect
    val nextBufferLabel = when {
        nextEpisode == null -> null
        nextEpisode.resolver != null -> "下一集将在播放时解析"
        controller.nextBufferedDuration > Playback.Start -> "下一集已缓冲 ${formatTime(controller.nextBufferedDuration)}" +
            if (controller.nextPreloadDuration > Playback.Start) " / ${formatTime(controller.nextPreloadDuration)}" else ""
        controller.nextBufferedBytes > Playback.Start -> "下一集已缓存 ${formatCacheSize(controller.nextBufferedBytes)}"
        else -> controller.nextPreloadMessage ?: "下一集等待预缓冲"
    }
    // 玻璃按可见状态调度，播放请求、暂停和缓冲本身都不代表视频帧在推进。
    val showPortraitTopGlass = !fullscreen && active && !pipMode && !heroOpeningActive &&
        (playbackControlsVisible || (onBack != null && !controller.isPlaying))
    val hasHighRateGlassConsumer = (fullscreen && controlsVisible) ||
        showPortraitTopGlass ||
        lockedHoldSpeed != null ||
        previewTime.value != null ||
        panel != null ||
        feedback != null ||
        showSpeed ||
        autoNextCountdown != null ||
        lockButtonVisible ||
        !controller.playbackRequested ||
        controller.isBuffering ||
        resolving ||
        effectiveResolutionError != null ||
        controller.errorMessage != null
    val hasVideoGlassConsumer = hasHighRateGlassConsumer || showIntroSkip || castDevice != null
    var keepBackdropAlive by remember { mutableStateOf(hasVideoGlassConsumer) }
    LaunchedEffect(hasVideoGlassConsumer) {
        if (hasVideoGlassConsumer) {
            keepBackdropAlive = true
        } else {
            delay(420L)
            keepBackdropAlive = false
        }
    }
    val reducedMotion = LocalReducedMotion.current
    val ambientVideo = surfaceVisible && active && !fullscreen && !pipMode && controller.isPlaying && !controller.isBuffering && windowFocused
    val backdrop = rememberVideoBackdrop(
        enabled = surfaceVisible && !pipMode && (hasVideoGlassConsumer || keepBackdropAlive),
        ambientEnabled = ambientVideo,
        livePlayback = liveVideoGlass(controller.isPlaying, controller.isBuffering, active && hasVideoGlassConsumer, ambientVideo && !keepBackdropAlive, windowFocused),
        refreshToken = if (controller.isPlaying || controller.isBuffering) 0L else position,
        frameCommitVersion = controller.frameCommitVersion,
        lowPowerRate = reducedMotion || LocalGlassPerformanceMode.current ||
            (!hasHighRateGlassConsumer && (showIntroSkip || castDevice != null)),
    )
    DisposableEffect(backdrop, onRegisterClosingSnapshot) {
        onRegisterClosingSnapshot { backdrop.snapshotCopy() }
        onDispose { onRegisterClosingSnapshot(null) }
    }
    var posterGlowSeed by remember(movie.poster) { mutableStateOf(PosterColorExtractor.peek(movie.poster)) }
    LaunchedEffect(movie.poster) {
        if (posterGlowSeed == null && movie.poster.isNotBlank()) {
            posterGlowSeed = PosterColorExtractor.extract(context.applicationContext, movie.poster)
        }
    }
    val fallbackGlow = posterGlowSeed ?: Theme.Colors.Accent
    val rawTopGlow = backdrop.ambientColors?.first ?: fallbackGlow
    val rawBottomGlow = backdrop.ambientColors?.second ?: fallbackGlow
    val ambientSpec = if (reducedMotion) AppleMotion.colorSmooth(reduced = true) else tween<Color>(durationMillis = 1100)
    val animatedTopGlow by animateColorAsState(rawTopGlow, ambientSpec, label = "ambient-top-glow")
    val animatedBottomGlow by animateColorAsState(rawBottomGlow, ambientSpec, label = "ambient-bottom-glow")

    // 进度条 10% 刻度、片头/片尾阴影区间与金色菱形精彩书签视觉标记。
    val introEndMillis = if (introRule.endMillis > 0L) introRule.endMillis else (detectedIntro?.endMillis ?: 0L)
    val episodeBookmarkFractions = remember(bookmarkStore.bookmarks, movie.id, episode, knownDuration) {
        MomentBookmarksLogic.markerFractionsFor(bookmarkStore.bookmarks, movie.id, episode, knownDuration)
    }
    val seekTrackMarkers = remember(knownDuration, introEndMillis, introRule.outroSkipMillis, episodeBookmarkFractions) {
        if (knownDuration <= Playback.Start) SeekTrackMarkers() else SeekTrackMarkers(
            introEndFraction = introEndMillis.takeIf { it in 1L until knownDuration }
                ?.let { (it.toFloat() / knownDuration).coerceIn(0.01f, 0.99f) },
            outroStartFraction = introRule.outroSkipMillis.takeIf { it in 1L until knownDuration }
                ?.let { ((knownDuration - it).toFloat() / knownDuration).coerceIn(0.01f, 0.99f) },
            bookmarkFractions = episodeBookmarkFractions,
        )
    }
    val seekMarkers = remember(seekTrackMarkers) {
        buildList {
            seekTrackMarkers.introEndFraction?.let(::add)
            seekTrackMarkers.outroStartFraction?.let(::add)
            addAll(seekTrackMarkers.bookmarkFractions)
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
        if (orderedEpisodes.size > EpisodeRangeSize) orderedEpisodes.chunked(EpisodeRangeSize) else emptyList()
    }
    // 同帧切到对应分段，避免倒序或切集后短暂展示上一个下标对应的错误区间。
    var selectedRangeIndex by rememberSaveable(movie.id, routeId, episode, episodeRanges) {
        mutableIntStateOf(currentEpisodeRange(episodeRanges, episode))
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
        if (loadedPlaybackKey != latestPlaybackKey ||
            playbackSession.selection?.matches(latestPlaybackKey, requestId, replay) != true) return
        val sampled = controller.getPosition().coerceAtLeast(Playback.Start)
        if (sampled > Playback.Start || position == Playback.Start || (!controller.isBuffering && controller.errorMessage == null)) position = sampled
        controller.getDuration().takeIf { it > Playback.Start }?.let { knownDuration = it }
    }
    fun saveProgress() {
        refreshProgress()
        loadedPlaybackKey?.let { key ->
            if (playbackSession.selection?.matches(key, requestId, replay) == true) playbackSession.saveProgress(repository, key)
        }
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
        if (movie.id.isDeviceMovieId() && (name == CastPanel || name == "换源")) {
            feedback = GestureFeedback("本机视频不支持$name")
            return
        }
        if (name == "选集" && panel != name) selectedRangeIndex = currentEpisodeRange(episodeRanges, episode)
        panel = if (panel == name) null else name
        switchNotice = null
        showSpeed = false
        controlsVisible = true
    }
    val openCast: (() -> Unit)? = if (movie.id.isDeviceMovieId()) null else ({ togglePanel(CastPanel) })
    fun toggleMuteQuick() {
        val next = !controller.isMuted
        controller.setMuted(next)
        feedback = GestureFeedback(if (next) "已静音" else "已取消静音")
    }
    fun toggleDanmakuQuick() {
        if (danmakuTrack == null) {
            togglePanel(DanmakuPanel)
            return
        }
        val updated = danmakuConfig.copy(enabled = !danmakuConfig.enabled)
        danmakuConfig = updated
        DanmakuPreferences.write(context, updated)
        feedback = GestureFeedback(if (updated.enabled) "已开启弹幕" else "已关闭弹幕")
    }
    fun captureMomentNow(note: String = "") {
        if (capturingMoment) return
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
    fun seekTo(target: Long) {
        if (!activeNow.value || loadedPlaybackKey != latestPlaybackKey ||
            loadedPlaybackKey != playbackSession.selection?.key) return
        if (!hasKnownDuration(knownDuration) && !hasKnownDuration(controller.getDuration())) return
        introChecked = true
        autoNextCountdown = null
        handledCompletionForKey = null
        playbackSession.recordSeekIntent(target)
        position = target
        saveProgress()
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
    val library = repository as? TvBoxMovieRepository
    fun savedEpisode(id: String, line: String, number: Int): EpisodeProgress? =
        if (replay) library?.replayJournal?.read(id, line, number) else library?.episodeProgress(id, line, number)

    fun progressFor(track: Episode): EpisodeProgress? =
        if (track.number == episode && position > 0L && knownDuration > 0L) EpisodeProgress(position, knownDuration)
        else savedEpisode(movie.id, routeId, track.number)

    fun selectEpisode(number: Int, showControls: Boolean = true) {
        if (!activeNow.value) return
        autoNextCountdown = null
        autoNextDismissedKey = null
        handledCompletionForKey = null
        if (number != episode && episodes.any { it.number == number && it.url.isNotBlank() }) {
            saveProgress()
            loadedPlaybackKey = null
            pendingAutoPlayKey = ContentCacheKey.root(movie.id, routeId, number)
            position = savedEpisode(movie.id, routeId, number)?.resumeAt ?: Playback.Start
            knownDuration = movie.durationMillis.coerceAtLeast(Playback.Start)
            episode = number
        }
        panel = null
        if (showControls) controlsVisible = true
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
        val match = if (movie.workKey() == target.workKey()) {
            val mapped = projectHistory(WatchHistory(movie.id, episode, position, knownDuration, 0, routeId),
                movie, listOf(route), target, targetRoutes)
            val line = targetRoutes.firstOrNull { it.id == mapped?.routeId }
            if (line != null && mapped != null) line.item(mapped.episode)?.let { RouteEpisodeMatch(line, it) } else null
        } else currentEpisode?.let { matchRouteEpisode(it, targetRoutes) }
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
                val prior = savedEpisode(target.id, fallbackRoute.id, fallbackEpisode.number)
                onSwitchMovie(target, WatchHistory(target.id, fallbackEpisode.number, prior?.resumeAt ?: Playback.Start, target.durationMillis,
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
        if (movie.id.isDeviceMovieId()) return
        val requests = tracks.filter { it.url.isNotBlank() }.map {
            OfflineRequest(movie, routeId, route.name, episodes.size, it, it.url)
        }
        cacheNotice = offlineCache.enqueue(requests)
    }
    fun recordFor(track: Episode): OfflineRecord? = episodeDownloads[track.number]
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
        if (movie.id.isDeviceMovieId()) return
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
    // 投屏期间切换剧集或线路：一旦新集地址就绪，自动推送到已连接的电视端无缝连播。
    var lastCastPushedKey by remember { mutableStateOf<String?>(null) }
    LaunchedEffect(castDevice, playbackKey, castMediaUrl, active) {
        val activeTv = castDevice ?: run {
            lastCastPushedKey = null
            return@LaunchedEffect
        }
        if (!active || castMediaUrl.isNullOrBlank()) return@LaunchedEffect
        if (lastCastPushedKey == null) {
            lastCastPushedKey = playbackKey
            return@LaunchedEffect
        }
        if (lastCastPushedKey != playbackKey) {
            lastCastPushedKey = playbackKey
            startCastTo(activeTv)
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
            panel = null
            showSpeed = false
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
            val ticket = playbackSession.onScreeningEnd(movie, route)
            if (ticket != null && !locked && !pipMode && sleepTimerMinutes != 0 && nextEpisode == null && windowFocused) {
                onTicket?.invoke(ticket.work)
            }
            if (sleepTimerMinutes == 0) {
                onEpisodeCompletedForTimer?.invoke()
                feedback = GestureFeedback("定时关闭：本集已播完，已暂停")
                return@LaunchedEffect
            }
            if (autoPlayNextEnabled && nextEpisode != null && autoNextDismissedKey != playbackKey) {
                if (pipMode) {
                    selectEpisode(nextEpisode.number, showControls = false)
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
                selectEpisode(nextEpisode.number, showControls = false)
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
            nextEpisode?.let { selectEpisode(it.number, showControls = false) }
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
            currentEpisode?.headers.orEmpty(), originalEpisode = currentEpisode, replay = replay, requestId = requestId)
        val resolved = if (currentEpisode != null && needsResolution) {
            val current = playbackSession.selection
            if (current?.matches(playbackKey, requestId, replay) == true && current.originalEpisode == currentEpisode &&
                current.url.isNotBlank() && controller.errorMessage == null) {
                current
            } else {
                playbackSession.ensurePlayback(requested.copy(url = ""), movie.durationMillis, position)
                try {
                    val media = resolvePlaybackEpisode(currentEpisode)
                    currentCoroutineContext().ensureActive()
                    if (!activeNow.value || latestPlaybackKey != playbackKey ||
                        playbackSession.selection?.matches(playbackKey, requestId, replay) != true) return@LaunchedEffect
                    requested.copy(url = media.url, headers = media.headers)
                } catch (error: PlaybackResolutionException) {
                    resolutionError = error.message ?: "无法解析这条线路"
                    return@LaunchedEffect
                }
            }
        } else requested
        val shouldForcePlay = pendingAutoPlayKey == playbackKey
        playbackSession.ensurePlayback(resolved, movie.durationMillis, position, forcePlay = shouldForcePlay)
        if (shouldForcePlay) pendingAutoPlayKey = null
        if (resolved.url.isBlank()) return@LaunchedEffect
        loadedPlaybackKey = playbackKey
        val next = nextEpisode?.takeIf { it.resolver == null }
        var lastSave = Playback.Start
        var lastStatsUptime = SystemClock.uptimeMillis()
        var statsAccumMillis = 0L
        try {
            while (playbackSession.selection?.matches(playbackKey, requestId, replay) == true) {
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
                if (controller.isPlaying && (lastSave == Playback.Start || nowUptime - lastSave >= Theme.Motion.HistorySaveMillis)) {
                    saveProgress()
                    lastSave = nowUptime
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
    PlaybackFailoverEffects(
        controller, failoverTracker, repository, movie, routeId, currentEpisode, routes, playbackKey,
        active = active, enabled = appearance?.autoSwitchSource == true && !pipMode &&
            routesOverride == null && !movie.id.isDeviceMovieId() && panel != "换源" && pendingSwitch == null,
        resolving = resolving, resolutionError = effectiveResolutionError,
        cancelled = autoSwitchCancelToken != 0, allowOtherMovies = onSwitchMovie != null,
        stillCurrent = {
            activeNow.value && latestPlaybackKey == playbackKey && autoSwitchCancelToken == 0 &&
                panel != "换源" && pendingSwitch == null && playbackSession.selection?.matches(playbackKey, requestId, replay) == true
        },
        onHealthy = { autoSwitchCancelToken = 0 },
        onSearching = { autoSwitchingSource = it },
        onUnavailable = { feedback = GestureFeedback("暂未找到更优可用线路，可手动换源") },
    ) { pick, reason ->
        // Re-sample at handoff, not before a possibly slow cross-source lookup.
        saveProgress()
        val target = pick.movie
        val resume = position.coerceAtLeast(Playback.Start)
        failoverTracker.expectSwitch(target.id, pick.episode.number)
        if (target.id == movie.id) {
            loadedPlaybackKey = null
            resolutionError = null
            position = resume
            episode = pick.episode.number
            routeId = pick.route.id
            feedback = GestureFeedback("${reason.label}，已自动切至「${pick.route.name}」并恢复进度")
        } else {
            val label = target.sourceCredit.substringAfter("片源：").substringBefore('·').trim().ifBlank { pick.route.name }
            feedback = GestureFeedback("${reason.label}，已自动切换至「$label」并恢复进度")
            onSwitchMovie?.invoke(target, WatchHistory(
                target.id, pick.episode.number, resume,
                knownDuration.takeIf { it > Playback.Start } ?: target.durationMillis,
                System.currentTimeMillis(), routeId = pick.route.id,
            ))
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
    val activeStreamInfo = controller.streamInfo
    val (portraitSpecBadge, portraitEngineLabel) = formatEngineCapsuleText(
        engineBadge = controller.engineBadge,
        streamInfo = activeStreamInfo,
        multiStreamBuffering = controller.multiStreamBuffering,
        compact = false,
    )
    val (fullscreenSpecBadge, fullscreenEngineLabel) = formatEngineCapsuleText(
        engineBadge = controller.engineBadge,
        streamInfo = activeStreamInfo,
        multiStreamBuffering = controller.multiStreamBuffering,
        compact = true,
    )
    val highlightStreamSpec = activeStreamInfo?.isPremiumSignal == true

    val filmReader = rememberFilmReader(displayMovie)
    val aiPersistKey = remember(movie.id, displayMovie, episode, episodes.size, currentEpisode) {
        if (movie.id.isDeviceMovieId()) null
        else {
            val ep = if (episodes.size > 1 || displayMovie.episodeCount > 1) {
                currentEpisode?.publishedIndex() ?: episode
            } else 0
            "film:${displayMovie.workKey()}:$ep"
        }
    }
    val aiChat = rememberAiConversation(playbackKey, persistKey = aiPersistKey)
    val companionLevel = AiCompanionPrefs.rememberLevel()
    val aiPersonaNow = AiPersonaStore.rememberCurrent()
    var companionRemark by remember(playbackKey) { mutableStateOf<AiCompanionRemark?>(null) }
    var lastCompanionSpokeAt by remember(movie.workKey()) { mutableLongStateOf(0L) }
    val embeddedSubtitleHistory = remember(playbackKey) { ArrayDeque<Pair<Long, String>>() }
    LaunchedEffect(playbackKey, controller.activeEmbeddedCueText) {
        val text = controller.activeEmbeddedCueText?.trim().orEmpty()
        if (text.isEmpty()) return@LaunchedEffect
        val nowMs = controller.getPosition()
        while (embeddedSubtitleHistory.isNotEmpty() && embeddedSubtitleHistory.last().first > nowMs + 2_000L) {
            embeddedSubtitleHistory.removeLast()
        }
        if (embeddedSubtitleHistory.lastOrNull()?.second != text) {
            embeddedSubtitleHistory.addLast(nowMs to text)
        }
        while (embeddedSubtitleHistory.size > 40 ||
            (embeddedSubtitleHistory.isNotEmpty() && nowMs - embeddedSubtitleHistory.first().first > 70_000L)
        ) {
            embeddedSubtitleHistory.removeFirst()
        }
    }
    LaunchedEffect(companionRemark?.id) {
        if (companionRemark != null) {
            delay(9_500L)
            companionRemark = null
        }
    }
    LaunchedEffect(playbackKey, companionLevel, active, pipMode) {
        companionRemark = null
        if (!active || pipMode || movie.id.isDeviceMovieId() || companionLevel == AiCompanionLevel.QUIET) return@LaunchedEffect
        val appCtx = context.applicationContext
        val keyStore = AiKeyStore(appCtx)
        if (!keyStore.configured) return@LaunchedEffect
        var familiarActorAnnounced = false
        var episodeWrapAnnounced = false
        val allowRecall = AiMemoryStore.readSnapshot(appCtx).autoEnabled
        val workKey = displayMovie.workKey()
        val watchedPool = if (!allowRecall) emptyList() else repository.history
            .filterNot { it.movieId.isDeviceMovieId() || it.movieId == movie.id }
            .mapNotNull { repository.getMovie(it.movieId) } +
            (repository as? TvBoxMovieRepository)?.favorites.orEmpty()
        var familiarActor = AiCompanionEngine.findFamiliarActorOverlap(
            currentMovie = displayMovie,
            watchedPool = watchedPool,
            announcedInWork = AiCompanionPrefs.readAnnouncedActorsForWork(appCtx, workKey),
            recentlyMentionedActors = AiCompanionPrefs.readRecentlyMentionedActors(appCtx),
            rotationSeed = AiCompanionPrefs.readFamiliarRotationCount(appCtx),
        )
        val movieMeta = buildAiMovieMeta(displayMovie)
        val moviePremise = buildAiMoviePremise(displayMovie)
        val epNum = if (episodes.size > 1 || displayMovie.episodeCount > 1) currentEpisode?.publishedIndex() ?: episode else null
        val isLastEpisode = nextEpisode == null
        delay(24_000L)
        while (true) {
            delay(18_000L)
            if (!activeNow.value || !controller.playbackRequested || controller.isBuffering || locked || filmReader.chatting) continue
            val nowMs = System.currentTimeMillis()
            val pos = controller.getPosition().coerceAtLeast(0L)
            val dur = controller.getDuration().coerceAtLeast(knownDuration)
            val ratio = if (dur > 0L) (pos.toFloat() / dur.toFloat()).coerceIn(0f, 1f) else 0f
            val subNow = resolveDualSubtitleTexts(
                externalSubtitle, secondarySubtitle, controller.activeEmbeddedCueText, pos, subtitleStyle,
            ).toList().filterNotNull().joinToString(" / ")
            val recentSub = buildRecentSubtitleWindow(
                primaryExternal = externalSubtitle,
                secondaryExternal = secondarySubtitle,
                embeddedHistory = embeddedSubtitleHistory.toList(),
                currentSubtitleText = subNow,
                positionMillis = pos,
                style = subtitleStyle,
            )
            val trigger = AiCompanionEngine.selectTrigger(
                level = companionLevel,
                recentSubtitles = recentSub,
                currentSubtitle = subNow,
                progressRatio = ratio,
                isLastEpisode = isLastEpisode,
                familiarActor = familiarActor,
                familiarActorAnnounced = familiarActorAnnounced,
                episodeWrapAnnounced = episodeWrapAnnounced,
            ) ?: continue
            val allowNow = trigger == AiCompanionTrigger.EPISODE_WRAP ||
                trigger == AiCompanionTrigger.SERIES_FINALE ||
                lastCompanionSpokeAt == 0L ||
                nowMs - lastCompanionSpokeAt >= companionLevel.cooldownMs
            if (!allowNow) continue
            val apiKey = withContext(Dispatchers.IO) { runCatching { keyStore.read() }.getOrDefault("") }
            if (apiKey.isBlank()) continue
            val sceneNow = AiScene(displayMovie.title, epNum, pos, dur, subNow, movieMeta, moviePremise, recentSub)
            val mems = AiMemoryStore.readSnapshot(appCtx).recalled.filter { it.visibleAt(sceneNow) }
            val (sys, usr) = AiCompanionEngine.buildRemarkRequest(
                persona = AiPersonaStore.read(appCtx),
                level = companionLevel,
                trigger = trigger,
                scene = sceneNow,
                familiarActor = familiarActor,
                memories = mems,
            )
            val replyText = withContext(Dispatchers.IO) {
                runCatching {
                    formatAiDisplayText(
                        deepSeek.completeQuick(
                            key = apiKey,
                            prompt = usr,
                            maxTokens = 140,
                            jsonObject = false,
                            systemPrompt = sys,
                            temperature = 0.80,
                        ),
                    )
                }.getOrDefault("")
            }
            if (replyText.isNotBlank() && activeNow.value && !filmReader.chatting) {
                val spokeAt = System.currentTimeMillis()
                lastCompanionSpokeAt = spokeAt
                if (trigger == AiCompanionTrigger.FAMILIAR_ACTOR) {
                    familiarActorAnnounced = true
                    familiarActor?.first?.let { actorName ->
                        AiCompanionPrefs.recordFamiliarActor(appCtx, workKey, actorName, spokeAt)
                    }
                    familiarActor = null
                }
                if (trigger == AiCompanionTrigger.EPISODE_WRAP || trigger == AiCompanionTrigger.SERIES_FINALE) {
                    episodeWrapAnnounced = true
                }
                companionRemark = AiCompanionRemark(
                    id = spokeAt,
                    text = replyText.take(90),
                    trigger = trigger,
                    showDiaryAction = trigger == AiCompanionTrigger.SERIES_FINALE || (trigger == AiCompanionTrigger.EPISODE_WRAP && episodes.size <= 1),
                )
            }
        }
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
    val splitLayout = !fullscreen && windowLayout.useSplitPlayerLayout
    val portraitBelowVideoDrawer = !fullscreen && !splitLayout
    val widePlayer = windowLayout.isWide
    val drawerPanelWidth = if (widePlayer) Theme.Layout.PlayerPanelWidthWide else Theme.Size.PlayerPanelWidth
    val drawerPanelMaxHeight = if (widePlayer) Theme.Layout.PlayerPanelMaxHeightWide else Theme.Size.PlayerPanelMaxHeight
    val drawerPanelColumns = if (widePlayer) Theme.Layout.PlayerEpisodeColumnsWide else Theme.Size.PlayerEpisodeColumns
    val activePanelName = panel ?: displayedPanel
    val drawerContent: @Composable ColumnScope.(Boolean) -> Unit = { compactPanel ->
        when (activePanelName) {
            ConfirmSwitchPanel -> ConfirmEpisodeSwitchPanelContent(
                request = pendingSwitch,
                positionMillis = position,
                inheritPosition = pendingSwitchInheritPos,
                panelColumns = drawerPanelColumns,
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
                onImportExternal = { pendingAttachment = "primary"; subtitlePicker.launch(arrayOf("*/*")) },
                onClearExternal = {
                    primaryImport?.cancel()
                    externalSubtitle = null
                    subtitleNotice = null
                },
                onImportSecondary = { pendingAttachment = "secondary"; secondarySubtitlePicker.launch(arrayOf("*/*")) },
                onClearSecondary = {
                    secondaryImport?.cancel()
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
                currentEngine = controller.engine,
                onSwitchToMedia3 = {
                    controller.switchEngine(PlaybackEngine.MEDIA3, persist = false)
                    feedback = GestureFeedback("已切至 Media3 内核以支持多音轨")
                },
            )
            DanmakuPanel -> DanmakuPanelContent(
                movieTitle = displayMovie.title,
                track = danmakuTrack,
                notice = danmakuLookup.notice,
                config = danmakuConfig,
                searching = danmakuLookup.searching,
                candidates = danmakuLookup.candidates,
                onConfigChange = { updated ->
                    danmakuConfig = updated
                    DanmakuPreferences.write(context, updated)
                },
                onImportLocal = { pendingAttachment = "danmaku"; danmakuPicker.launch(arrayOf("*/*")) },
                onClearTrack = {
                    danmakuTrack = null
                    danmakuAutoRelayActive = false
                    danmakuLookup.reset()
                },
                onResetSearch = danmakuLookup::reset,
                onSearch = { preset, servers, keyword, auto ->
                    danmakuRelayKeyword = keyword.trim()
                    val target = DanmakuMatching.target(
                        keyword, episode, currentEpisode?.name.orEmpty(), displayMovie.year, knownDuration,
                    )
                    danmakuLookup.search(preset, servers, target, danmakuConfig.includeCustomInAuto, auto, ::showDanmaku)
                },
                onLoadDirectUrl = { url ->
                    danmakuLookup.select(::showDanmaku) { DanmakuSourceClient.fetchDirectUrl(url) }
                },
                onLoadPlatformPage = { servers, page ->
                    danmakuLookup.select(::showDanmaku) { DanmakuSourceClient.fetchPlatformPage(servers, page) }
                },
                onSelectCandidate = { candidate ->
                    danmakuLookup.select(::showDanmaku) { DanmakuSourceClient.fetchEpisodeComments(candidate) }
                },
            )
            MoreSettingsPanel -> {
                val introSummary = when {
                    introRule.endMillis > 0L -> "片头 ${formatTime(introRule.endMillis)}"
                    detectedIntro != null -> "已识别片头"
                    introRule.outroSkipMillis > 0L -> "片尾 ${formatTime(introRule.outroSkipMillis)}"
                    else -> "片头片尾设置"
                }
                MoreSettingsPanelContent(
                    engineSummary = listOfNotNull(portraitSpecBadge, portraitEngineLabel).joinToString(" · "),
                    streamStatus = buildString {
                        val buffered = (controller.bufferedPosition - position).coerceAtLeast(0L)
                        append(if (controller.isBuffering) "正在缓冲" else "已缓冲 ${formatTime(buffered)}")
                        if (controller.bufferingBytesPerSecond > 0) append(" · ${formatSpeed(controller.bufferingBytesPerSecond)}")
                        if (controller.nextBufferedDuration > 0) append(" · 下集已预载 ${formatTime(controller.nextBufferedDuration)}")
                    },
                    onOpenAudio = { togglePanel(SubtitlePanel) },
                    onOpenDanmakuSettings = { togglePanel(DanmakuPanel) },
                    onCastFromPanel = openCast,
                    appearance = appearance,
                    scaleMode = scaleMode,
                    muted = controller.isMuted,
                    volumeBoost = controller.volumeBoost,
                    currentEngine = controller.engine,
                    streamInfo = activeStreamInfo,
                    sleepTimerMinutes = sleepTimerMinutes,
                    sleepTimerLabel = sleepTimerLabel,
                    introSummary = introSummary,
                    bookmarkCount = movieBookmarks.size,
                    onSelectScale = ::selectScale,
                    onToggleMute = ::toggleMuteQuick,
                    onSelectVolumeBoost = { targetBoost ->
                        val clamped = clampVolumeBoost(targetBoost)
                        if (clamped > VolumeBoostSpec.Default + VolumeBoostSpec.ActiveEpsilon && controller.isMuted) {
                            controller.setMuted(false)
                        }
                        controller.setVolumeBoost(clamped)
                        feedback = if (clamped > VolumeBoostSpec.Default + VolumeBoostSpec.ActiveEpsilon) {
                            GestureFeedback(
                                text = "增强 ${formatVolumeBoostPercent(clamped)}",
                                kind = GestureFeedbackKind.VOLUME,
                                progress = ((clamped - VolumeBoostSpec.Default) / (VolumeBoostSpec.Max - VolumeBoostSpec.Default)).coerceIn(0f, 1f),
                                boosted = true,
                            )
                        } else {
                            GestureFeedback("已恢复原声音量 100%")
                        }
                    },
                    onSwitchEngine = { targetEngine ->
                        controller.switchEngine(targetEngine, persist = false)
                        feedback = GestureFeedback("已切换至${targetEngine.label}内核")
                    },
                    onSelectSleepTimer = onSelectSleepTimer?.let { handler ->
                        { minutes ->
                            handler(minutes)
                            panel = null
                            controlsVisible = true
                        }
                    },
                    onOpenIntroSettings = { panel = IntroSettingsPanel },
                    onOpenBookmarks = { panel = MomentBookmarkPanel },
                )
            }
            MomentBookmarkPanel -> MomentBookmarksPanelContent(
                movieId = movie.id,
                currentEpisode = episode,
                currentPositionMillis = position,
                allBookmarks = bookmarkStore.bookmarks,
                capturing = capturingMoment,
                onCaptureMoment = ::captureMomentNow,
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
                    val hasUndo = onUndoNotice != null
                    bookmarkStore.deleteBookmark(item.id, keepFile = hasUndo)
                    if (onUndoNotice != null) {
                        onUndoNotice("已删除精彩书签") {
                            bookmarkStore.restoreBookmark(item)
                        }
                    } else {
                        feedback = GestureFeedback("已删除精彩书签")
                    }
                },
                onUpdateNote = { item, newNote ->
                    bookmarkStore.updateNote(item.id, newNote)
                    feedback = GestureFeedback("已更新书签备注")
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
                    onSetEndMillis = { targetEnd ->
                        val maxEnd = knownDuration.takeIf { it > MinimumIntroEndMillis }?.minus(1_000L) ?: 600_000L
                        updateIntroRule(introRule.copy(endMillis = targetEnd.coerceIn(MinimumIntroEndMillis, maxEnd.coerceAtLeast(MinimumIntroEndMillis))))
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
                    onSetOutroMillis = { targetOutro ->
                        updateIntroRule(introRule.copy(outroSkipMillis = targetOutro.coerceIn(MinimumOutroMillis, MaximumOutroMillis)))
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
            "选集" -> key(movie.id, routeId) {
                EpisodeDrawerPanelContent(
                    switchNotice = switchNotice,
                    episodeRanges = episodeRanges,
                    selectedRangeIndex = selectedRangeIndex,
                    visibleEpisodes = visibleEpisodes,
                    orderedEpisodes = orderedEpisodes,
                    currentEpisodeNumber = episode,
                    panelColumns = drawerPanelColumns,
                    compactPanel = compactPanel,
                    reverseEpisodes = reverseEpisodes,
                    onToggleReverse = { reverseEpisodes = !reverseEpisodes },
                    downloads = episodeDownloads,
                    progressFor = ::progressFor,
                    onSelectRange = { selectedRangeIndex = it },
                    onSelectEpisode = ::selectEpisode,
                    onToggleEpisodeDownload = ::toggleEpisodeDownload,
                )
            }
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
    val playerDensity = LocalDensity.current
    var portraitControlsBottomDp by remember { mutableStateOf(360.dp) }
    var portraitStageBottomPx by remember { mutableFloatStateOf(0f) }
    val nextPreloadedEpisodeNumber = nextEpisode?.number?.takeIf {
        controller.nextPreloadReady || controller.nextBufferedDuration > Playback.Start || controller.nextBufferedBytes > Playback.Start
    }
    val readingOverlay = !fullscreen && filmReader.coverPlayer
    val chatKeyboard = !fullscreen && filmReader.chatting && WindowInsets.ime.getBottom(playerDensity) > 0
    val publishedEpisode = if (episodes.size > 1 || displayMovie.episodeCount > 1) currentEpisode?.publishedIndex() ?: episode else null
    val details: @Composable (Modifier) -> Unit = { detailsModifier ->
        PlayerLowerPaneHost(
            state = filmReader,
            episodeNumber = publishedEpisode,
            movie = displayMovie,
            active = active,
            hasOpenOverlay = locked || panel != null || showSpeed,
            splitLayout = splitLayout && !readingOverlay,
            bottomPadding = bottomPadding,
            modifier = detailsModifier,
            chatPage = {
                val title = if (movie.id.isDeviceMovieId()) "本机视频" else displayMovie.title
                val movieMeta = remember(displayMovie) { buildAiMovieMeta(displayMovie) }
                val moviePremise = remember(displayMovie) { buildAiMoviePremise(displayMovie) }
                LaunchedEffect(title, displayMovie.year, publishedEpisode, aiChat.webSearch) {
                    if (aiChat.webSearch && !movie.id.isDeviceMovieId() && title.isNotBlank()) {
                        AiWebSearch.fetchFilmDossier(title, displayMovie.year, publishedEpisode, movieMeta)
                    }
                }
                val playerBridge = remember(displayMovie, episode, routeId, routes) {
                    object : AiPlayerBridge {
                        override val currentMovie: Movie get() = displayMovie
                        override val currentEpisode: Int get() = episode
                        override val currentPositionMillis: Long get() = controller.getPosition().coerceAtLeast(position)
                        override val currentDurationMillis: Long get() = controller.getDuration().coerceAtLeast(knownDuration)
                        override val currentSubtitle: String
                            get() = resolveDualSubtitleTexts(
                                externalSubtitle, secondarySubtitle, controller.activeEmbeddedCueText, currentPositionMillis, subtitleStyle,
                            ).toList().filterNotNull().joinToString(" / ")

                        override fun skipIntro(): String {
                            refreshProgress()
                            val dur = controller.getDuration().coerceAtLeast(knownDuration)
                            return when {
                                introRule.endMillis > 0L && introRule.canSkip(position, dur) -> {
                                    skipIntro()
                                    feedback = GestureFeedback("已跳过片头 · ${formatTime(introRule.endMillis)}")
                                    "已为你跳过片头，跳转到 ${formatTime(introRule.endMillis)}。"
                                }
                                detectedIntro != null && detectedIntro!!.canSkip(position, dur) -> {
                                    val target = detectedIntro!!.endMillis
                                    skipIntro()
                                    feedback = GestureFeedback("已跳过片头 · ${formatTime(target)}")
                                    "已识别并跳过片头，跳转到 ${formatTime(target)}。"
                                }
                                position < 180_000L && dur > 240_000L -> {
                                    val target = (position + 90_000L).coerceAtMost(dur - 5_000L)
                                    seekTo(target)
                                    feedback = GestureFeedback("已快进跳过片头 · ${formatTime(target)}")
                                    "本片暂未设片头点，已帮你向前跳过 90 秒到 ${formatTime(target)}。"
                                }
                                else -> "当前进度（${formatTime(position)}）已经过了片头时段。"
                            }
                        }

                        override fun seekToSeconds(seconds: Long): String {
                            val dur = controller.getDuration().coerceAtLeast(knownDuration)
                            val target = (seconds * 1000L).coerceIn(0L, if (dur > 0L) dur else seconds * 1000L)
                            seekTo(target)
                            feedback = GestureFeedback("已跳转到 ${formatTime(target)}")
                            return "已跳转到 ${formatTime(target)}。"
                        }

                        override fun seekRelativeSeconds(deltaSeconds: Long): String {
                            refreshProgress()
                            val dur = controller.getDuration().coerceAtLeast(knownDuration)
                            val raw = position + deltaSeconds * 1000L
                            val target = if (dur > 0L) raw.coerceIn(0L, dur) else raw.coerceAtLeast(0L)
                            seekTo(target)
                            val dir = if (deltaSeconds >= 0) "快进" else "快退"
                            feedback = GestureFeedback("已$dir ${kotlin.math.abs(deltaSeconds)} 秒")
                            return "已帮你$dir ${kotlin.math.abs(deltaSeconds)} 秒，当前位置 ${formatTime(target)}。"
                        }

                        override fun setPlaying(play: Boolean): String {
                            if (play) {
                                playOrRetry()
                                return "已恢复播放。"
                            } else {
                                controller.pause()
                                saveProgress()
                                return "已暂停播放。"
                            }
                        }

                        override fun selectEpisode(episode: Int): String {
                            return if (episodes.any { it.number == episode && it.url.isNotBlank() }) {
                                selectEpisode(episode, showControls = false)
                                "已切换到第 $episode 集。"
                            } else {
                                "当前线路没有找到第 $episode 集（共 ${episodes.size} 集）。"
                            }
                        }

                        override fun nextEpisode(): String {
                            val upcoming = nextEpisode
                            return if (upcoming != null) {
                                selectEpisode(upcoming.number, showControls = false)
                                "已切换到下一集（${upcoming.name.ifBlank { "第${upcoming.number}集" }}）。"
                            } else "当前已经是最后一集啦。"
                        }

                        override fun switchSource(): String {
                            if (movie.id.isDeviceMovieId()) return "本机视频无法切换在线片源。"
                            val idx = routes.indexOfFirst { it.id == routeId }
                            if (routes.size > 1 && idx >= 0) {
                                val nextRoute = routes[(idx + 1) % routes.size]
                                selectRoute(nextRoute)
                                feedback = GestureFeedback("已切换线路 · ${nextRoute.name}")
                                return "已为你切换到备用线路「${nextRoute.name}」并保留当前进度。"
                            }
                            togglePanel("换源")
                            return "当前源只有一条线路，已帮你打开全源「换源」面板匹配其他片源并保留进度。"
                        }

                        override fun openOfflineCachePicker(): String {
                            if (movie.id.isDeviceMovieId()) return "本机视频已在本地，无需离线缓存。"
                            panel = null
                            filmReader.details()
                            filmReader.chatting = false
                            downloadMode = true
                            return "已为你打开离线缓存选集面板，勾选想缓存的剧集即可开始下载。"
                        }

                        override suspend fun saveMomentBookmark(note: String): MomentBookmark? {
                            refreshProgress()
                            val snapPos = position.coerceAtLeast(Playback.Start)
                            val snapDur = knownDuration
                            val snapEp = episode
                            val snapEpName = currentEpisode?.name.orEmpty()
                            val snapRouteId = routeId
                            val snapKey = playbackKey
                            val snapUrl = castMediaUrl
                            val snapHeaders = castMediaHeaders
                            val frame = withContext(Dispatchers.Main) {
                                frameCapturer.captureFrame()
                            } ?: snapUrl?.let { extractPreview(context.applicationContext, snapKey, it, snapHeaders, snapPos) }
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
                            withContext(Dispatchers.Main) {
                                feedback = GestureFeedback("已收藏瞬间 · ${formatTime(saved.positionMillis)}")
                            }
                            return saved
                        }

                        override fun jumpToMomentBookmark(bookmark: MomentBookmark): Boolean {
                            if (bookmark.movieId == movie.id) {
                                if (bookmark.episode == episode && (bookmark.routeId == null || bookmark.routeId == routeId)) {
                                    seekTo(bookmark.positionMillis)
                                } else {
                                    saveProgress()
                                    loadedPlaybackKey = null
                                    if (bookmark.routeId != null && routes.any { it.id == bookmark.routeId }) {
                                        routeId = bookmark.routeId
                                    }
                                    episode = bookmark.episode
                                    position = bookmark.positionMillis
                                }
                                feedback = GestureFeedback("已跳转书签 · ${formatTime(bookmark.positionMillis)}")
                                return true
                            }
                            val target = repository.getMovie(bookmark.movieId) ?: return false
                            onSwitchMovie?.invoke(
                                target,
                                WatchHistory(
                                    movieId = target.id,
                                    episode = bookmark.episode,
                                    positionMillis = bookmark.positionMillis,
                                    durationMillis = bookmark.durationMillis,
                                    watchedAt = System.currentTimeMillis(),
                                    routeId = bookmark.routeId,
                                ),
                            ) ?: return false
                            return true
                        }
                    }
                }
                val playerCollections = remember(context) { LibraryCollectionsStore.get(context.applicationContext) }
                val appToolHost = remember(repository, playerCollections, bookmarkStore, playerBridge, onSelectSleepTimer) {
                    MoyingAiAppHost(
                        context = context.applicationContext,
                        repository = repository,
                        collectionsStore = playerCollections,
                        bookmarkStore = bookmarkStore,
                        onSelectSleepTimer = onSelectSleepTimer,
                        onOpenMovie = { targetMovie, targetHistory ->
                            onSwitchMovie?.invoke(
                                targetMovie,
                                targetHistory ?: WatchHistory(targetMovie.id, Playback.FirstEpisode, Playback.Start, targetMovie.durationMillis, System.currentTimeMillis()),
                            )
                        },
                        onOpenBookmark = { bm -> playerBridge.jumpToMomentBookmark(bm) },
                        onSearchInApp = onSearchPerson,
                        onWriteDiary = { target ->
                            AiViewingDiaryStore.generateAndSave(context.applicationContext, target).fold(
                                onSuccess = { "已为《${it.movieTitle}》写好并保存观影日记啦，随时可以在「观影日记」里翻看。" },
                                onFailure = { it.message ?: "生成观影日记失败，请稍后重试。" },
                            )
                        },
                        playerBridge = playerBridge,
                    )
                }
                AiChatPane(
                    aiChat,
                    annualRepository = repository,
                    appToolHost = appToolHost,
                    onPlayMovieCard = { card ->
                        val target = repository.getMovie(card.movieId)
                        if (target != null && onSwitchMovie != null) {
                            onSwitchMovie(
                                target,
                                repository.historyFor(target.id)
                                    ?: WatchHistory(target.id, Playback.FirstEpisode, Playback.Start, target.durationMillis, System.currentTimeMillis()),
                            )
                        } else onSearchPerson?.invoke(card.title)
                    },
                    onJumpBookmarkCard = { card ->
                        bookmarkStore.bookmarks.firstOrNull { it.id == card.bookmarkId }?.let { bm ->
                            playerBridge.jumpToMomentBookmark(bm)
                        }
                    },
                    companionLabel = "陪看：${companionLevel.label}",
                    onCycleCompanion = {
                        val next = companionLevel.next()
                        AiCompanionPrefs.writeLevel(context.applicationContext, next)
                        feedback = GestureFeedback("陪看模式：${next.label}")
                    },
                    onOpenDiary = onOpenDiary?.let { open -> { open(displayMovie) } },
                    sceneLabelProvider = {
                        val time = AiScene(title, publishedEpisode, position, knownDuration).label
                        if (publishedEpisode == null) title.take(10) + " · " + time else time
                    },
                    scene = {
                        val inSync = loadedPlaybackKey == playbackKey && playbackSession.selection?.key == playbackKey
                        val now = if (inSync) controller.getPosition() else position
                        val subtitles = if (inSync) resolveDualSubtitleTexts(
                            externalSubtitle, secondarySubtitle, controller.activeEmbeddedCueText, now, subtitleStyle,
                        ).toList().filterNotNull().joinToString(" / ") else ""
                        val recentSubtitles = if (inSync) buildRecentSubtitleWindow(
                            primaryExternal = externalSubtitle,
                            secondaryExternal = secondarySubtitle,
                            embeddedHistory = embeddedSubtitleHistory.toList(),
                            currentSubtitleText = subtitles,
                            positionMillis = now,
                            style = subtitleStyle,
                        ) else ""
                        AiScene(title, publishedEpisode, now, knownDuration, subtitles, movieMeta, moviePremise, recentSubtitles)
                    },
                    capture = {
                        if (!active || !videoFrameReady || !surfaceVisible || castDevice != null || latestPlaybackKey != playbackKey)
                            throw AiProblem("当前画面不可用，请等视频开始或关闭「附画面」。")
                        frameCapturer.aiFrame()
                    },
                )
            },
        ) {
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
                orderedEpisodes = orderedEpisodes,
                nextPreloadedEpisodeNumber = nextPreloadedEpisodeNumber,
                castActive = castDevice != null,
                onOpenCast = openCast,
                bookmarkCount = movieBookmarks.size,
                onOpenBookmarks = { togglePanel(MomentBookmarkPanel) },
                onSearchPerson = onSearchPerson,
                modifier = Modifier.fillMaxSize(),
            )
        }
    }
    val sliderAnimateFlow = controller.isPlaying && !controller.isBuffering
    Box(Modifier.fillMaxSize()) {
    Column(Modifier.fillMaxSize()
        .background(if (fullscreen) Theme.Colors.Black else Theme.Colors.Transparent)
        .drawBehind {
            if (!fullscreen && !splitLayout) {
                // 克制的银幕边界环境光：上缘承接状态栏，下缘精确锚定实测视频底边收窄 48dp 渐隐，保持下方简介纯净阅读底色。
                val topAlpha = if (Theme.isDark) 0.18f else 0.09f
                val bottomAlpha = if (Theme.isDark) 0.16f else 0.08f
                val rawVideoH = size.width / videoAspect.coerceAtLeast(Theme.Size.MinPortraitVideoAspect)
                val fallbackBoundedH = if (windowLayout.isLargeScreen) minOf(rawVideoH, 380.dp.toPx()) else rawVideoH
                val videoBottomY = (if (portraitStageBottomPx > 1f) portraitStageBottomPx else (topInset.toPx() + fallbackBoundedH))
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
            Spacer(
                Modifier.fillMaxWidth()
                    .height(topInset)
                    .then(if (portraitBelowVideoDrawer) Modifier.background(Theme.Colors.Black) else Modifier),
            )
        }
        val videoStage: @Composable (Modifier) -> Unit = { stageModifier ->
        BoxWithConstraints(
            stageModifier.background(Theme.Colors.Black).clipToBounds()
                .onGloballyPositioned { coordinates ->
                    if (!fullscreen && !splitLayout) {
                        val bottomPx = coordinates.positionInParent().y + coordinates.size.height
                        if (bottomPx > 0f) portraitStageBottomPx = bottomPx
                    }
                    if (active && !fullscreen) onVideoStageBounds?.invoke(coordinates.boundsInRoot())
                },
        ) {
            val dockInsets = WindowInsets.displayCutout.asPaddingValues()
            val controlsWidth = maxWidth - Theme.Space.Medium * 4 -
                dockInsets.calculateLeftPadding(androidx.compose.ui.unit.LayoutDirection.Ltr) -
                dockInsets.calculateRightPadding(androidx.compose.ui.unit.LayoutDirection.Ltr)
            val compactFullscreenDock = fullscreen && resolvePlayerControlsLayoutMode(
                fullscreen = true,
                controlsWidthDp = controlsWidth.value,
                fontScale = playerDensity.fontScale,
            ) == PlayerControlsLayoutMode.FULLSCREEN_COMPACT_TWO_ROW
            val stagePosterBackdrop = rememberAmbientBackdrop()
            val stageCoverVisible = surfaceVisible && !heroOpeningActive && (!active || !videoFrameReady)
            val stageFallback = remember(stagePosterBackdrop, stageCoverVisible) {
                VideoStageFallbackBackdrop(stagePosterBackdrop, preferOverVideo = stageCoverVisible)
            }
            CompositionLocalProvider(
                LocalVideoBackdrop provides backdrop,
                LocalVideoStageFallbackBackdrop provides stageFallback,
            ) {
                val activeScale = scaleMode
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
            val videoBounds = Modifier.size(videoWidth, videoHeight).align(Alignment.Center)
            // 全屏时封面和调暗层只覆盖视频，四周保留舞台的纯黑底色。
            val mediaOverlay = if (fullscreen) videoBounds.clipToBounds() else Modifier.matchParentSize()
            if (surfaceVisible && (active || playbackSession.selection?.movieId == movie.id)) {
                movableVideoSurface(videoBounds, backdrop)
            }
            if (nightDimAlpha > 0.01f) {
                val dimColor = if (fullscreen) Color.Black else Color(0xFF0A0602)
                Box(mediaOverlay.background(dimColor.copy(alpha = nightDimAlpha)))
            }
            // 海报飞入前目标区域保持黑底，避免出现两张海报重叠；落地瞬间无缝切换为舞台海报并维持至视频首帧渲染完成。
            if (heroOpeningActive) {
                Box(Modifier.matchParentSize().background(Theme.Colors.Black))
            }
            androidx.compose.animation.AnimatedVisibility(
                visible = stageCoverVisible,
                modifier = mediaOverlay,
                enter = EnterTransition.None,
                exit = fadeOut(if (reducedMotion) snap() else tween(durationMillis = 280)),
            ) {
                // 将起播/切集/解析/缓冲期可见的封面图（或无海报时的影院径向光底）录进独立 GPU 层，让「正在缓冲…」等玻璃胶囊全程呈现真实液态玻璃折射。
                AmbientBackdropHost(stagePosterBackdrop, Modifier.fillMaxSize()) {
                    val stageCoverAsset = heroStageArtwork?.takeIf { it.isNotBlank() } ?: movie.poster
                    if (stageCoverAsset.isNotBlank()) {
                        AssetImage(
                            asset = stageCoverAsset,
                            description = movie.title,
                            modifier = Modifier.fillMaxSize(),
                            contentScale = ContentScale.Crop,
                            alignment = HeroPosterAlignment,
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
                    } else if (lockedHoldSpeed != null) {
                        val restore = movieSettings.speed
                        controller.setSpeed(restore)
                        lockedHoldSpeed = null
                        feedback = GestureFeedback("已恢复 ${restore}×", kind = GestureFeedbackKind.HOLD_SPEED)
                    } else if (showSpeed) {
                        showSpeed = false
                    } else if (panel == null) {
                        controlsVisible = !controlsVisible
                    }
                },
                onLockedTap = { tappedRight ->
                    lockButtonOnRight = tappedRight
                    lockButtonVisible = !lockButtonVisible
                },
                onSeek = ::seekTo,
                onActive = { gestureActive = it },
                onFeedback = { feedback = it },
                onHoldSpeedChanged = { holdSpeedActive = it },
                onLockHoldSpeed = { speed -> lockedHoldSpeed = speed },
                nightDimAlpha = nightDimAlpha,
                onNightDimChange = { nightDimAlpha = it },
                modifier = Modifier.matchParentSize(),
                onDoubleTap = {
                    if (controller.playbackRequested) { controller.pause(); saveProgress() } else playOrRetry()
                    controlsVisible = true
                    feedback = null
                },
                holdSpeed = holdSpeedPref,
                locked = fullscreen && locked,
                onPinchZoom = if (fullscreen) {
                    { zoomIn ->
                        selectScale(if (zoomIn) VideoScaleMode.FILL else VideoScaleMode.FIT)
                    }
                } else null,
            )
            var measuredDockHeight by remember(maxWidth, maxHeight, playerDensity.fontScale) { mutableIntStateOf(0) }
            val textFootprint = remember(playbackKey, maxWidth, maxHeight, playerDensity.fontScale) { mutableIntStateOf(0) }
            val drawerVisible = !portraitBelowVideoDrawer && active && !locked && panel != null
            val drawerSpan = minOf(maxWidth * Theme.Size.PlayerPanelFraction, drawerPanelWidth) + Theme.Space.Small
            val drawerSpace = if (drawerVisible && maxWidth - drawerSpan >= 240.dp) drawerSpan else 0.dp
            val error = effectiveResolutionError ?: controller.errorMessage.takeUnless { resolving }
            val showCenterPausePlay = shouldShowCenterPausePlay(
                active = active,
                locked = locked,
                playbackKey = playbackKey,
                loadedPlaybackKey = loadedPlaybackKey,
                sessionSelectionKey = playbackSession.selection?.key,
                playbackRequested = controller.playbackRequested,
                isBuffering = controller.isBuffering,
                resolving = resolving,
                hasError = error != null,
                hasUrl = currentUrl.isNotBlank(),
                hasOpenPanel = panel != null,
                showSpeed = showSpeed,
                hasFeedback = feedback != null,
                hasAutoNextCountdown = autoNextCountdown != null,
            )
            val occupied = with(playerDensity) { textFootprint.intValue.toDp() }
            val lift = (occupied + Theme.Size.CenterPlayButton / 2 + 8.dp - maxHeight / 2).coerceAtLeast(0.dp)
            val hasButtonRoom = maxHeight / 2 - lift >= Theme.Size.CenterPlayButton / 2 + 4.dp
            val centerButtonVisible = showCenterPausePlay && hasButtonRoom
            if (!heroOpeningActive && !pipMode) {
                val dockHeight = when {
                    !fullscreen || !playbackControlsVisible -> 0.dp
                    measuredDockHeight > 0 -> with(playerDensity) { measuredDockHeight.toDp() }
                    else -> Theme.Size.PlayerControlsHeight + if (compactFullscreenDock) 56.dp else 16.dp
                }
                key(playbackKey) {
                    VideoTextLayers(controller, position, active, externalSubtitle, secondarySubtitle, subtitleStyle,
                        danmakuTrack, danmakuConfig, dockHeight, drawerSpace, lift.takeIf { centerButtonVisible }, textFootprint)
                }
            }
            val bottomRightSlot = resolveBottomRightOverlay(
                hasError = error != null || (currentUrl.isBlank() && !resolving),
                showAutoNext = active && !locked && autoNextCountdown != null && nextEpisode != null && panel == null,
                showSpeed = playbackControlsVisible && showSpeed,
                showIntroSkip = active && !locked && panel == null && feedback == null && showIntroSkip,
            )
            if (active && !pipMode && castDevice != null && panel == null) {
                PlayerCastRemoteStage(
                    device = castDevice,
                    playbackInfo = castPlaybackInfo,
                    statusMessage = castStatus,
                    episodeName = currentEpisode?.name.orEmpty(),
                    onPlay = { runCastCommand("已发送电视播放指令", DlnaCastClient::play) },
                    onPause = { runCastCommand("已发送电视暂停指令", DlnaCastClient::pause) },
                    onSeekDelta = { delta ->
                        val maxDur = castPlaybackInfo?.durationMillis?.takeIf { it > Playback.Start }
                            ?: knownDuration.takeIf { it > Playback.Start } ?: Long.MAX_VALUE
                        val base = castPlaybackInfo?.positionMillis?.takeIf { it > 0L } ?: castPositionMillis
                        val target = (base + delta).coerceIn(Playback.Start, maxDur)
                        castPositionMillis = target
                        castPlaybackInfo = castPlaybackInfo?.copy(positionMillis = target)
                        runCastCommand("已定位至 ${formatTime(target)}") { tv -> DlnaCastClient.seek(tv, target) }
                    },
                    onOpenPanel = { togglePanel(CastPanel) },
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
            }
            PlayerCenterStatusOverlay(
                heroOpeningActive = heroOpeningActive,
                active = active,
                resolving = resolving,
                error = error,
                resolutionError = effectiveResolutionError,
                currentUrl = currentUrl,
                isBuffering = controller.isBuffering,
                bufferingBytesPerSecond = controller.bufferingBytesPerSecond,
                waitingForConnection = controller.waitingForConnection,
                reconnectAttempt = controller.reconnectAttempt,
                currentEngine = controller.engine,
                reducedMotion = reducedMotion,
                autoSwitching = autoSwitchingSource,
                onCancelAutoSwitch = {
                    autoSwitchingSource = false
                    autoSwitchCancelToken++
                    feedback = GestureFeedback("已取消自动换源")
                },
                onRetry = ::playOrRetry,
                onSwitchSource = if (movie.id.isDeviceMovieId()) null else ({ togglePanel("换源") }),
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
                engineStatusLabel = portraitEngineLabel,
                castDevice = castDevice,
                reducedMotion = reducedMotion,
                onOpenCastPanel = { togglePanel(CastPanel) },
                onBack = onBack,
                onOpenMoreSettings = { togglePanel(MoreSettingsPanel) },
                videoPlaying = controller.isPlaying,
                streamSpecBadge = portraitSpecBadge,
                highlightStreamSpec = highlightStreamSpec,
            )
            PlayerCenterPausePlayButton(
                visible = centerButtonVisible,
                lift = lift,
                reducedMotion = reducedMotion,
                onClick = ::playOrRetry,
            )
            val showLockButton = fullscreen && active && ((!locked && playbackControlsVisible && panel == null) || (locked && lockButtonVisible))
            PlayerScreenLockButton(
                visible = showLockButton,
                locked = locked,
                reducedMotion = reducedMotion,
                alignEnd = lockButtonOnRight,
                onToggleLock = {
                    locked = !locked
                    lockButtonVisible = locked
                    if (locked) {
                        lockButtonOnRight = false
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
            PlayerQuickCaptureButton(
                visible = fullscreen && active && !locked && playbackControlsVisible && panel == null && !showSpeed,
                capturing = capturingMoment,
                reducedMotion = reducedMotion,
                onCapture = { captureMomentNow() },
            )
            PlayerFullscreenTopBar(
                visible = fullscreen && playbackControlsVisible,
                landscape = windowLayout.isLandscape,
                cutoutTop = cutoutTop,
                movieTitle = movie.title,
                episodeName = currentEpisode?.name.orEmpty(),
                engineStatusLabel = fullscreenEngineLabel,
                isFavorite = isFavorite,
                onToggleFavorite = onToggleFavorite,
                castActive = castDevice != null,
                onOpenCast = openCast,
                onOpenMoreSettings = { togglePanel(MoreSettingsPanel) },
                onExitFullscreen = onFullscreen,
                reducedMotion = reducedMotion,
                streamSpecBadge = fullscreenSpecBadge,
                highlightStreamSpec = highlightStreamSpec,
            )
            PlayerFullscreenBottomDock(
                visible = fullscreen && playbackControlsVisible,
                onDockMeasured = { measuredDockHeight = it },
                moveExtrasToTop = windowLayout.isLandscape,
                showSeriesActions = !movie.id.isDeviceMovieId(),
                playbackKey = playbackKey,
                position = position,
                knownDuration = knownDuration,
                bufferedPosition = controller.bufferedPosition,
                playing = controller.playbackRequested,
                animateFlow = sliderAnimateFlow,
                canNext = nextEpisode != null,
                speed = controller.speed,
                muted = controller.isMuted,
                seekDetents = seekDetents,
                seekMarkers = seekMarkers,
                trackMarkers = seekTrackMarkers,
                onSeekPreview = { previewTime.value = it },
                onScrubPrecisionChange = { scrubPrecision = it },
                hasActiveSubtitle = hasActiveSubtitle,
                danmakuActive = danmakuActive,
                bookmarkCount = movieBookmarks.size,
                castActive = castDevice != null,
                reducedMotion = reducedMotion,
                onSeek = ::seekTo,
                onPlayPause = { if (controller.playbackRequested) { controller.pause(); saveProgress() } else playOrRetry() },
                onNext = { nextEpisode?.let { selectEpisode(it.number) } },
                onSpeed = { panel = null; controlsVisible = true; showSpeed = !showSpeed },
                onToggleMute = ::toggleMuteQuick,
                onEnterPip = onEnterPip,
                onOpenPanel = { togglePanel(it) },
                onToggleFullscreen = onFullscreen,
                onOpenSubtitle = { togglePanel(SubtitlePanel) },
                onOpenDanmaku = { togglePanel(DanmakuPanel) },
                onOpenBookmarks = { togglePanel(MomentBookmarkPanel) },
                onOpenCast = openCast,
                onOpenMoreSettings = { togglePanel(MoreSettingsPanel) },
            )
            PlayerAutoNextCard(
                visible = bottomRightSlot == BottomRightOverlaySlot.AUTO_NEXT,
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
                compactFullscreenDock = compactFullscreenDock,
            )
            val meaningfulNextBuffer = nextBufferLabel?.takeIf {
                it.startsWith("下一集已缓冲") || it.startsWith("下一集已缓存")
            }
            PlayerIntroSkipAndNextBufferOverlays(
                showSkipRow = bottomRightSlot == BottomRightOverlaySlot.INTRO_SKIP,
                showIntroSkip = showIntroSkip,
                fullscreen = fullscreen,
                playbackControlsVisible = playbackControlsVisible,
                showNextBufferPill = fullscreen && playbackControlsVisible && panel == null && !showSpeed && meaningfulNextBuffer != null,
                nextBufferLabel = meaningfulNextBuffer,
                reducedMotion = reducedMotion,
                onSkipIntro = ::skipIntro,
                onOpenIntroSettings = { togglePanel(IntroSettingsPanel) },
                compactFullscreenDock = compactFullscreenDock,
            )
            PlayerSpeedPickerOverlay(
                visible = bottomRightSlot == BottomRightOverlaySlot.SPEED_PICKER,
                fullscreen = fullscreen,
                currentSpeed = controller.speed,
                reducedMotion = reducedMotion,
                onSelectSpeed = { speed ->
                    lockedHoldSpeed = null
                    controller.setSpeed(speed)
                    // 只有手动确认的倍速才保存，长按临时加速不改写偏好。
                    if (controller.speed == speed) movieSettings.speed = speed
                    showSpeed = false
                },
                compactFullscreenDock = compactFullscreenDock,
            )
            AiCompanionBubble(
                aiName = aiPersonaNow.displayName,
                remark = if (active && !locked && panel == null && !filmReader.chatting) companionRemark else null,
                onReplyInChat = { remark ->
                    companionRemark = null
                    if (fullscreen) onFullscreen()
                    aiChat.draft = "关于你刚才说的「${remark.text.take(24)}」，展开聊聊"
                    filmReader.chatting = true
                },
                onWriteDiary = onOpenDiary?.let { open ->
                    {
                        companionRemark = null
                        if (fullscreen) onFullscreen()
                        open(displayMovie)
                    }
                },
                onDismiss = { companionRemark = null },
                compactPortrait = !fullscreen,
                modifier = Modifier
                    .align(Alignment.TopStart)
                    .padding(
                        start = when {
                            fullscreen -> Theme.Space.Medium
                            playbackControlsVisible || !controller.isPlaying -> 54.dp
                            else -> 8.dp
                        },
                        top = if (fullscreen) topInset + Theme.Space.Large else 6.dp,
                    ),
            )
            androidx.compose.animation.AnimatedVisibility(
                visible = active && !locked && lockedHoldSpeed != null && !holdSpeedActive && panel == null,
                modifier = Modifier.align(Alignment.TopCenter)
                    .padding(top = if (fullscreen) cutoutTop + Theme.Space.Small else Theme.Space.Small),
                enter = ColorOs17Motion.popupEnter(
                    reducedMotion,
                    initialScale = 0.90f,
                    transformOrigin = androidx.compose.ui.graphics.TransformOrigin(0.5f, 0f),
                ),
                exit = ColorOs17Motion.popupExit(
                    reducedMotion,
                    targetScale = 0.92f,
                    transformOrigin = androidx.compose.ui.graphics.TransformOrigin(0.5f, 0f),
                ),
            ) {
                lockedHoldSpeed?.let { sp ->
                    val spLabel = if (sp % 1f == 0f) "${sp.toInt()}×" else "${sp}×"
                    GlassSurface(
                        shape = RoundedCornerShape(Theme.Radius.Pill),
                        tint = Color(0xFF101622),
                        lightResponse = false,
                        style = CatalogGlassStyle.OSHIN_CONTROL,
                        shadow = { null },
                        suppressHighlight = true,
                        surfaceOverlay = { outline -> drawOutline(outline, Color.Black.copy(alpha = 0.14f)) },
                    ) {
                        Row(
                            Modifier.hapticClickable {
                                val restore = movieSettings.speed
                                controller.setSpeed(restore)
                                lockedHoldSpeed = null
                                feedback = GestureFeedback("已恢复 ${restore}×", kind = GestureFeedbackKind.HOLD_SPEED)
                            }.padding(horizontal = 10.dp, vertical = 5.dp),
                            verticalAlignment = Alignment.CenterVertically,
                            horizontalArrangement = Arrangement.spacedBy(5.dp),
                        ) {
                            AppIcon(Theme.IconPaths.Speed, Modifier.size(13.dp), tint = Theme.Colors.Accent)
                            AppText("$spLabel · 点按恢复", style = Theme.Type.NumericMicro, color = Theme.Colors.OnMedia, maxLines = 1)
                        }
                    }
                }
            }
            PlayerGestureFeedbackOverlay(
                visible = active && feedback != null,
                hud = displayedFeedback,
                holdSpeedActive = holdSpeedActive,
                gestureActive = gestureActive,
                fullscreen = fullscreen,
                cutoutTop = cutoutTop,
                reducedMotion = reducedMotion,
            )
            if (active && !pipMode && !locked && panel == null) {
                SeekPreview(
                    previewTime, playbackKey, castMediaUrl, castMediaHeaders, knownDuration,
                    Modifier.align(Alignment.Center),
                    currentPositionMillis = position,
                    precision = scrubPrecision,
                    trackMarkers = seekTrackMarkers,
                )
            }
            if (!portraitBelowVideoDrawer) {
                PlayerDrawerOverlay(
                    visible = drawerVisible,
                    measuredDockHeight = with(playerDensity) { measuredDockHeight.toDp() },
                    activePanelName = activePanelName,
                    fullscreen = fullscreen,
                    stageMaxWidth = maxWidth,
                    stageMaxHeight = maxHeight,
                    cutoutTop = cutoutTop,
                    panelWidth = drawerPanelWidth,
                    panelMaxHeight = drawerPanelMaxHeight,
                    canToggleEpisodeOrder = episodes.size > 1,
                    reverseEpisodes = reverseEpisodes,
                    reducedMotion = reducedMotion,
                    dismissInteractionSource = panelDismissInteractionSource,
                    onToggleReverseEpisodes = { reverseEpisodes = !reverseEpisodes },
                    onDismiss = { panel = null; controlsVisible = true },
                    compactFullscreenDock = compactFullscreenDock,
                    content = drawerContent,
                )
            }
        }
        }
        }
        val controlsBar: @Composable () -> Unit = {
            val barShape = RoundedCornerShape(20.dp)
            AmbientGlassSurface(
                Modifier.fillMaxWidth()
                    .padding(horizontal = Theme.Space.Small, vertical = Theme.Space.XSmall),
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
                    animateFlow = sliderAnimateFlow,
                    canNext = nextEpisode != null,
                    speed = controller.speed,
                    scaleModeLabel = scaleMode.label,
                    sleepTimerLabel = sleepTimerLabel,
                    detentFractions = seekDetents,
                    markerFractions = seekMarkers,
                    trackMarkers = seekTrackMarkers,
                    onSeekPreview = { previewTime.value = it },
                    onScrubPrecisionChange = { scrubPrecision = it },
                    onSeek = ::seekTo,
                    onPlayPause = { if (controller.playbackRequested) { controller.pause(); saveProgress() } else playOrRetry() },
                    onNext = { nextEpisode?.let { selectEpisode(it.number) } },
                    onSpeed = { panel = null; controlsVisible = true; showSpeed = !showSpeed },
                    onCycleScale = { selectScale(scaleMode.next()) },
                    onSleepTimer = if (onSelectSleepTimer != null) { { togglePanel(SleepTimerPanel) } } else null,
                    onEnterPip = onEnterPip,
                    onPanel = { togglePanel(it) },
                    onToggleFullscreen = onFullscreen,
                    onIntroSettings = { togglePanel(IntroSettingsPanel) },
                    onSubtitle = { togglePanel(SubtitlePanel) },
                    subtitleActive = hasActiveSubtitle,
                    onDanmaku = { togglePanel(DanmakuPanel) },
                    onToggleDanmaku = ::toggleDanmakuQuick,
                    danmakuActive = danmakuActive,
                    onBookmarks = { togglePanel(MomentBookmarkPanel) },
                    bookmarkCount = movieBookmarks.size,
                    onCast = openCast,
                    castActive = castDevice != null,
                    muted = controller.isMuted,
                    onToggleMute = ::toggleMuteQuick,
                    onMoreSettings = { togglePanel(MoreSettingsPanel) },
                )
            }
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
                    val singleRowControls = resolvePlayerControlsLayoutMode(
                        fullscreen = false,
                        controlsWidthDp = (paneMaxWidth - Theme.Space.Medium * 4).value,
                        fontScale = playerDensity.fontScale,
                    ) == PlayerControlsLayoutMode.PORTRAIT_WIDE_SINGLE_ROW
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
                if (!readingOverlay) details(Modifier.weight(Theme.Layout.PlayerSplitSideWeight).fillMaxHeight())
            }
        } else {
            val portraitStageModifier = when {
                fullscreen -> Modifier.fillMaxWidth().weight(Theme.Size.FullscreenWeight)
                chatKeyboard -> Modifier.fillMaxWidth().height(124.dp)
                windowLayout.isLargeScreen -> Modifier.fillMaxWidth()
                    .aspectRatio(videoAspect.coerceAtLeast(Theme.Size.MinPortraitVideoAspect))
                    .heightIn(max = 380.dp)
                else -> Modifier.fillMaxWidth().aspectRatio(videoAspect.coerceAtLeast(Theme.Size.MinPortraitVideoAspect))
            }
            videoStage(portraitStageModifier)
            if (!fullscreen) {
                Box(
                    Modifier.fillMaxWidth().onGloballyPositioned { coords ->
                        val bottomDp = with(playerDensity) { (coords.positionInParent().y + coords.size.height).toDp() }
                        if (bottomDp > 0.dp) portraitControlsBottomDp = bottomDp
                    },
                ) {
                    if (filmReader.chatting || (filmReader.browsing && !filmReader.expandedControls)) {
                        FilmCompactControls(
                            position = position, duration = knownDuration, playing = controller.playbackRequested,
                            onPlayPause = { if (controller.playbackRequested) { controller.pause(); saveProgress() } else playOrRetry() },
                            onSeek = ::seekTo, onExpand = { filmReader.expandedControls = true }, onFullscreen = onFullscreen,
                            showExpand = !filmReader.chatting,
                        )
                    } else controlsBar()
                }
            }
            if (!fullscreen && !readingOverlay) {
                details(Modifier.fillMaxWidth().weight(Theme.Size.Weight))
            }
        }
    }
    // 阅读时覆盖播放器，保留同一视频画布和会话，收起时无需重新解码。
    if (readingOverlay) {
        Box(Modifier.matchParentSize().background(Theme.Colors.Background.copy(alpha = 1f))
            .pointerInput(Unit) { awaitPointerEventScope { while (true) awaitPointerEvent() } }
            .padding(top = topInset)) {
            details(Modifier.fillMaxSize())
        }
    }
    if (portraitBelowVideoDrawer) {
        PlayerPortraitDrawerHost(
            visible = active && !locked && panel != null,
            activePanelName = activePanelName,
            canToggleEpisodeOrder = episodes.size > 1,
            reverseEpisodes = reverseEpisodes,
            topInset = topInset,
            controlsBottom = portraitControlsBottomDp,
            bottomPadding = bottomPadding,
            reducedMotion = reducedMotion,
            onToggleReverseEpisodes = { reverseEpisodes = !reverseEpisodes },
            onDismiss = { panel = null; controlsVisible = true },
        ) {
            drawerContent(false)
        }
    }
    }
}
