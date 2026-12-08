package com.moying.app

import android.net.ConnectivityManager
import android.net.Network
import android.net.NetworkCapabilities
import android.os.Build
import android.os.Handler
import android.os.Looper
import androidx.activity.compose.BackHandler
import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.EnterTransition
import androidx.compose.animation.animateColorAsState
import androidx.compose.animation.core.snap
import androidx.compose.animation.core.tween
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.animation.scaleIn
import androidx.compose.animation.scaleOut
import androidx.compose.animation.slideInHorizontally
import androidx.compose.animation.slideInVertically
import androidx.compose.animation.slideOutHorizontally
import androidx.compose.animation.slideOutVertically
import androidx.compose.foundation.background
import androidx.compose.foundation.basicMarquee
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.lazy.grid.GridCells
import androidx.compose.foundation.lazy.grid.LazyVerticalGrid
import androidx.compose.foundation.lazy.grid.items
import androidx.compose.foundation.lazy.grid.rememberLazyGridState
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.BasicText
import androidx.compose.foundation.verticalScroll
import androidx.compose.runtime.*
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.alpha
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.clipToBounds
import androidx.compose.ui.draw.drawBehind
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Rect
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.TransformOrigin
import androidx.compose.ui.graphics.lerp
import androidx.compose.ui.input.nestedscroll.nestedScroll
import androidx.compose.ui.input.pointer.PointerEventPass
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.layout.boundsInRoot
import androidx.compose.ui.layout.onGloballyPositioned
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.LocalLayoutDirection
import androidx.compose.ui.platform.LocalView
import androidx.compose.ui.platform.LocalWindowInfo
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.LayoutDirection
import androidx.compose.ui.unit.dp
import kotlin.math.abs
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.delay
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

private val PlaybackToggleIconOffset = Theme.Size.PlayerIconInset - Theme.Size.PlayerRowShift
private const val IntroSettingsPanel = "片头设置"
private const val SleepTimerPanel = "定时关闭"
private const val ConfirmSwitchPanel = "确认目标集数"

private data class PendingEpisodeSwitch(
    val targetName: String,
    val episodes: List<Episode>,
    val suggestedNumber: Int,
    val onConfirm: (episodeNumber: Int, inheritPosition: Boolean) -> Unit,
)
private const val MinimumIntroEndMillis = 1_000L
private const val MinimumOutroMillis = 5_000L
private const val MaximumOutroMillis = 600_000L
private const val NextIntroWindowMillis = 120_000L
private const val EpisodeRangeThreshold = 30
private const val EpisodeRangeSize = 50

internal enum class VideoScaleMode(val label: String) {
    FIT("适应"),
    FILL("铺满"),
    RATIO_16_9("16:9"),
    STRETCH("拉伸");

    fun next(): VideoScaleMode = entries[(ordinal + 1) % entries.size]
}

internal fun isNearEpisodeEnd(positionMillis: Long, durationMillis: Long): Boolean =
    positionMillis > 0L && positionMillis < durationMillis &&
        durationMillis - positionMillis <= minOf(NextIntroWindowMillis, durationMillis / 4L)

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
    val routes = remember(movie.id, routesOverride) {
        routesOverride?.takeIf { it.isNotEmpty() } ?: repository.getPlaybackRoutes(movie.id).ifEmpty {
            listOf(PlaybackRoute("default", "默认线路", repository.getEpisodes(movie.id)))
        }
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
    var scaleMode by rememberSaveable { mutableStateOf(VideoScaleMode.FIT) }
    var reverseEpisodes by rememberSaveable(movie.id) { mutableStateOf(false) }
    var downloadMode by rememberSaveable(movie.id) { mutableStateOf(false) }
    var selectedRangeIndex by rememberSaveable(movie.id, routeId) { mutableIntStateOf(0) }
    var autoNextCountdown by remember { mutableStateOf<Int?>(null) }
    var autoNextFromOutro by remember { mutableStateOf(false) }
    var autoNextDismissedKey by remember { mutableStateOf<String?>(null) }
    var handledCompletionForKey by remember { mutableStateOf<String?>(null) }
    val panelDismissInteractionSource = remember { MutableInteractionSource() }
    var findingSources by remember { mutableStateOf(false) }
    var searchedSources by remember { mutableStateOf(false) }
    var sourceError by remember { mutableStateOf<String?>(null) }
    var switchNotice by remember { mutableStateOf<String?>(null) }
    var pendingSwitch by remember(movie.id) { mutableStateOf<PendingEpisodeSwitch?>(null) }
    var pendingSwitchInheritPos by remember(movie.id) { mutableStateOf(false) }
    var alternatives by remember(movie.id) { mutableStateOf(emptyList<Movie>()) }
    val scope = rememberCoroutineScope()
    val context = LocalContext.current
    val offlineCache = remember(context) { OfflineCacheManager.get(context.applicationContext) }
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
    val needsResolution = currentEpisode?.resolver != null
    val canResolve = !needsResolution || playbackSession.isForeground(playbackOwner)
    var resolutionAttempt by remember(playbackKey, currentEpisode) { mutableIntStateOf(0) }
    var resolutionError by remember(playbackKey, currentEpisode, resolutionAttempt) { mutableStateOf<String?>(null) }
    val resolving = needsResolution && loadedPlaybackKey != playbackKey && resolutionError == null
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
        controller.hasRenderedVideoFrame && controller.errorMessage == null && resolutionError == null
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
        !controller.playbackRequested ||
        controller.isBuffering ||
        resolving ||
        resolutionError != null ||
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

    // 进度条 10% 刻度与片头结束/片尾跳过触感点及视觉标记。
    val introEndMillis = if (introRule.endMillis > 0L) introRule.endMillis else (detectedIntro?.endMillis ?: 0L)
    val seekMarkers = remember(knownDuration, introEndMillis, introRule.outroSkipMillis) {
        if (knownDuration <= Playback.Start) emptyList() else buildList {
            if (introEndMillis in 1L until knownDuration) add((introEndMillis.toFloat() / knownDuration).coerceIn(0.01f, 0.99f))
            if (introRule.outroSkipMillis in 1L until knownDuration) {
                add(((knownDuration - introRule.outroSkipMillis).toFloat() / knownDuration).coerceIn(0.01f, 0.99f))
            }
        }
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
        if (!activeNow.value || resolving) return
        autoNextCountdown = null
        handledCompletionForKey = null
        if (resolutionError != null || (needsResolution && controller.errorMessage != null)) {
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
    fun selectEpisode(number: Int) {
        if (!activeNow.value) return
        autoNextCountdown = null
        autoNextDismissedKey = null
        handledCompletionForKey = null
        if (number != episode && episodes.any { it.number == number && it.url.isNotBlank() }) {
            saveProgress()
            loadedPlaybackKey = null
            position = Playback.Start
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
        while (true) {
            refreshProgress()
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
            if (System.currentTimeMillis() - lastSave >= Theme.Motion.HistorySaveMillis) {
                saveProgress(); lastSave = System.currentTimeMillis()
            }
            delay(Theme.Motion.PlayerPollMillis)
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
            VideoSurface(controller, surfaceModifier, surfaceBackdrop)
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
            CompositionLocalProvider(LocalVideoBackdrop provides backdrop) {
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
            val showPosterCover = surfaceVisible && movie.poster.isNotBlank() &&
                !heroOpeningActive && (!active || !videoFrameReady)
            androidx.compose.animation.AnimatedVisibility(
                visible = showPosterCover,
                modifier = Modifier.matchParentSize(),
                enter = EnterTransition.None,
                exit = fadeOut(if (reducedMotion) snap() else tween(durationMillis = 280)),
            ) {
                AssetImage(
                    asset = movie.poster,
                    description = movie.title,
                    modifier = Modifier.fillMaxSize(),
                    contentScale = ContentScale.Crop,
                )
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
                        val next = if (zoomIn) VideoScaleMode.FILL else VideoScaleMode.FIT
                        if (scaleMode != next) {
                            scaleMode = next
                            feedback = GestureFeedback("画面：${next.label}")
                        }
                    }
                } else null,
            )
            val error = resolutionError ?: controller.errorMessage.takeUnless { resolving }
            if (!heroOpeningActive) {
                Column(Modifier.align(Alignment.Center), horizontalAlignment = Alignment.CenterHorizontally, verticalArrangement = Arrangement.spacedBy(Theme.Space.Small)) {
                    val message = when {
                        resolving -> "正在解析播放地址…"
                        error != null -> error
                        currentUrl.isBlank() -> "暂无可播放地址"
                        controller.isBuffering -> if (controller.bufferingBytesPerSecond > 0L) {
                            "正在缓冲… ${formatSpeed(controller.bufferingBytesPerSecond)}"
                        } else "正在缓冲…"
                        else -> null
                    }
                    if (message != null) {
                        GlassSurface(
                            shape = RoundedCornerShape(Theme.Radius.Pill),
                            tint = Theme.Glass.VideoGlassTint,
                            lightResponse = false,
                            style = CatalogGlassStyle.SCROLL,
                        ) {
                            AppText(
                                message,
                                style = Theme.Type.Caption,
                                color = Theme.Colors.OnMedia,
                                modifier = Modifier.padding(horizontal = Theme.Space.Large, vertical = Theme.Space.Small),
                            )
                        }
                    }
                    if (active && error != null) {
                        Row(horizontalArrangement = Arrangement.spacedBy(Theme.Space.Small)) {
                            ActionButton("重试", ::playOrRetry)
                            ActionButton("换源", { togglePanel("换源") }, primary = false)
                        }
                        if (resolutionError == null && currentUrl.isNotBlank()) {
                            val fallbackEngine = if (controller.engine == PlaybackEngine.MEDIA3) {
                                PlaybackEngine.SYSTEM
                            } else PlaybackEngine.MEDIA3
                            val fallbackLabel = if (fallbackEngine == PlaybackEngine.SYSTEM) {
                                "切到系统内核并续播"
                            } else "切到 Media3 并续播"
                            ActionButton(
                                fallbackLabel,
                                {
                                    controller.switchEngine(fallbackEngine, persist = false)
                                    feedback = GestureFeedback("已切至${fallbackEngine.label}内核并续播")
                                },
                                primary = false,
                            )
                        }
                    }
                }
            }
            // 竖屏画面右上角微胶囊：随播放控件淡入淡出，展示当前生效的播放内核与硬解状态。
            androidx.compose.animation.AnimatedVisibility(
                visible = !fullscreen && active && playbackControlsVisible && !heroOpeningActive,
                modifier = Modifier.align(Alignment.TopEnd).padding(Theme.Space.Medium),
                enter = fadeIn(AppleMotion.floatSmooth(reducedMotion)),
                exit = fadeOut(AppleMotion.floatSnappy(reducedMotion)),
            ) {
                EngineStatusCapsule(engineStatusLabel)
            }
            // 显式暂停时在画面中央给出克制的玻璃播放按钮（弹簧缩放淡入淡出）。
            val showCenterPausePlay = active && !locked && !controller.playbackRequested && !controller.isBuffering &&
                !resolving && error == null && currentUrl.isNotBlank() && panel == null &&
                !showSpeed && feedback == null && autoNextCountdown == null
            androidx.compose.animation.AnimatedVisibility(
                visible = showCenterPausePlay,
                modifier = Modifier.align(Alignment.Center),
                enter = fadeIn(AppleMotion.floatSnappy(reducedMotion)) + scaleIn(initialScale = 0.80f, animationSpec = AppleMotion.floatBouncy(reducedMotion)),
                exit = fadeOut(AppleMotion.floatSnappy(reducedMotion)) + scaleOut(targetScale = 0.86f, animationSpec = AppleMotion.floatSnappy(reducedMotion)),
            ) {
                GlassSurface(
                    Modifier.size(Theme.Size.CenterPlayButton),
                    shape = RoundedCornerShape(Theme.Radius.Pill),
                    tint = Theme.Glass.VideoGlassTint,
                    style = CatalogGlassStyle.SCROLL,
                    pressDeformation = true,
                ) {
                    Box(
                        Modifier.fillMaxSize().hapticClickable(onClick = ::playOrRetry)
                            .semantics { contentDescription = "继续播放" },
                        contentAlignment = Alignment.Center,
                    ) {
                        AppIcon(
                            Theme.IconPaths.Play,
                            Modifier.offset(x = 1.5.dp).size(Theme.Size.CenterPlayIcon),
                            tint = Theme.Colors.OnMedia,
                            filled = true,
                        )
                    }
                }
            }
            // 全屏左侧防误触锁屏/解锁液态玻璃浮钮（支持实时视频折射、黑边镜面高光与弹性按压形变）。
            val showLockButton = fullscreen && active && ((!locked && playbackControlsVisible && panel == null) || (locked && lockButtonVisible))
            val leftCutoutInset = WindowInsets.displayCutout.asPaddingValues().calculateStartPadding(LocalLayoutDirection.current)
            androidx.compose.animation.AnimatedVisibility(
                visible = showLockButton,
                modifier = Modifier.align(Alignment.CenterStart).padding(start = maxOf(Theme.Space.Large, leftCutoutInset)),
                enter = fadeIn(AppleMotion.floatSmooth(reducedMotion)) +
                    slideInHorizontally(AppleMotion.offsetSmooth(reducedMotion)) { -it / 3 } +
                    scaleIn(initialScale = 0.92f, animationSpec = AppleMotion.floatSmooth(reducedMotion)),
                exit = fadeOut(AppleMotion.floatSmooth(reducedMotion)) +
                    slideOutHorizontally(AppleMotion.offsetSmooth(reducedMotion)) { -it / 3 },
            ) {
                GlassSurface(
                    Modifier.size(50.dp).appleFloatingShadow(RoundedCornerShape(Theme.Radius.Pill), 14.dp),
                    shape = RoundedCornerShape(Theme.Radius.Pill),
                    tint = if (locked) lerp(Theme.Glass.VideoGlassTint, Theme.Colors.Accent, .30f) else Theme.Glass.VideoGlassTint,
                    style = CatalogGlassStyle.SCROLL,
                    pressDeformation = true,
                ) {
                    Box(
                        Modifier.fillMaxSize()
                            .clip(RoundedCornerShape(Theme.Radius.Pill))
                            .hapticClickable {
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
                            }
                            .semantics { contentDescription = if (locked) "解锁屏幕" else "锁定屏幕" },
                        contentAlignment = Alignment.Center,
                    ) {
                        AnimatedSymbolIcon(
                            pathData = if (locked) Theme.IconPaths.Lock else Theme.IconPaths.Unlock,
                            tint = if (locked) Theme.Colors.Accent else Theme.Colors.OnMedia,
                        )
                    }
                }
            }
            androidx.compose.animation.AnimatedVisibility(
                visible = fullscreen && playbackControlsVisible,
                modifier = Modifier.align(Alignment.TopCenter).fillMaxWidth(),
                enter = fadeIn(AppleMotion.floatSmooth(reducedMotion)) +
                    slideInVertically(AppleMotion.offsetSmooth(reducedMotion)) { -it / 2 },
                exit = fadeOut(AppleMotion.floatSnappy(reducedMotion)) +
                    slideOutVertically(AppleMotion.offsetSnappy(reducedMotion)) { -it / 2 },
            ) {
                val landscape = windowLayout.isLandscape
                val titleInsets = if (landscape) WindowInsets.displayCutout.only(WindowInsetsSides.Top + WindowInsetsSides.End)
                    else WindowInsets.displayCutout
                val titleStart = if (landscape) fullscreenBackStartPadding(cutoutTop) else Theme.Space.XSmall
                Box(Modifier.fillMaxWidth()) {
                    PlayerStatusBar(
                        modifier = Modifier.windowInsetsPadding(WindowInsets.displayCutout)
                            .height(Theme.Size.Touch).padding(horizontal = Theme.Space.Page),
                        trailingActions = if (landscape) {
                            {
                                if (onToggleFavorite != null) {
                                    FavoriteButton(isFavorite, onToggleFavorite, title = movie.title)
                                }
                                PlayerChip(scaleMode.label, {
                                    scaleMode = scaleMode.next()
                                    feedback = GestureFeedback("画面：${scaleMode.label}")
                                })
                                if (onSelectSleepTimer != null) {
                                    PlayerChip(
                                        sleepTimerLabel ?: "定时",
                                        { togglePanel(SleepTimerPanel) },
                                        selected = sleepTimerLabel != null,
                                    )
                                }
                            }
                        } else null,
                    )
                    Row(
                        Modifier.windowInsetsPadding(titleInsets)
                            .padding(start = titleStart)
                            .fillMaxWidth(Theme.Size.PlayerTitleFraction)
                            .height(Theme.Size.Touch),
                        verticalAlignment = Alignment.CenterVertically,
                    ) {
                        IconAction("退出全屏", Theme.IconPaths.Back, onFullscreen,
                            iconOffsetX = if (landscape) PlaybackToggleIconOffset else Theme.Space.None)
                        val titleMarquee = if (reducedMotion) Modifier else Modifier.basicMarquee(initialDelayMillis = 1_500)
                        AppText(
                            "${movie.title} · ${currentEpisode?.name.orEmpty()}",
                            style = Theme.Type.Label,
                            maxLines = Playback.FirstEpisode,
                            modifier = Modifier.weight(Theme.Size.Weight).then(titleMarquee),
                        )
                        Spacer(Modifier.width(Theme.Space.XSmall))
                        EngineStatusCapsule(engineStatusLabel)
                    }
                }
            }
            androidx.compose.animation.AnimatedVisibility(
                visible = fullscreen && playbackControlsVisible,
                modifier = Modifier.align(Alignment.BottomCenter).fillMaxWidth().padding(Theme.Space.Small),
                enter = fadeIn(AppleMotion.floatSmooth(reducedMotion)) +
                    slideInVertically(AppleMotion.offsetSmooth(reducedMotion)) { it / 2 },
                exit = fadeOut(AppleMotion.floatSnappy(reducedMotion)) +
                    slideOutVertically(AppleMotion.offsetSnappy(reducedMotion)) { it / 2 },
            ) {
                val moveExtrasToTop = windowLayout.isLandscape
                PlaybackControls(
                    fullscreen = true,
                    playbackKey = playbackKey,
                    position = position,
                    knownDuration = knownDuration,
                    bufferedPosition = controller.bufferedPosition,
                    playing = controller.playbackRequested,
                    canNext = nextEpisode != null,
                    speed = controller.speed,
                    scaleModeLabel = if (moveExtrasToTop) null else scaleMode.label,
                    sleepTimerLabel = if (moveExtrasToTop) null else sleepTimerLabel,
                    detentFractions = seekDetents,
                    markerFractions = seekMarkers,
                    onSeek = ::seekTo,
                    onPlayPause = { if (controller.playbackRequested) { controller.pause(); saveProgress() } else playOrRetry() },
                    onNext = { nextEpisode?.let { selectEpisode(it.number) } },
                    onSpeed = { panel = null; controlsVisible = true; showSpeed = !showSpeed },
                    onCycleScale = if (moveExtrasToTop) null else {
                        {
                            scaleMode = scaleMode.next()
                            feedback = GestureFeedback("画面：${scaleMode.label}")
                        }
                    },
                    onSleepTimer = if (!moveExtrasToTop && onSelectSleepTimer != null) { { togglePanel(SleepTimerPanel) } } else null,
                    onEnterPip = onEnterPip,
                    onPanel = { togglePanel(it) },
                    onToggleFullscreen = onFullscreen,
                )
            }
            // 自动连播下一集 / 片尾跳过倒计时胶囊（带 RollingNumericText 数字滚动与弹簧进入）。
            val showAutoNext = active && !locked && autoNextCountdown != null && nextEpisode != null && panel == null
            androidx.compose.animation.AnimatedVisibility(
                visible = showAutoNext,
                modifier = Modifier.align(Alignment.BottomEnd).padding(
                    end = Theme.Space.Medium,
                    bottom = if (fullscreen && playbackControlsVisible) Theme.Size.PlayerControlsHeight + Theme.Space.Large else Theme.Space.Medium,
                ),
                enter = fadeIn(AppleMotion.floatSmooth(reducedMotion)) +
                    slideInVertically(AppleMotion.offsetSmooth(reducedMotion)) { it / 2 } +
                    scaleIn(initialScale = 0.94f, animationSpec = AppleMotion.floatSmooth(reducedMotion)),
                exit = fadeOut(AppleMotion.floatSmooth(reducedMotion)) +
                    slideOutVertically(AppleMotion.offsetSmooth(reducedMotion)) { it / 2 },
            ) {
                nextEpisode?.let { upcoming ->
                    GlassSurface(
                        Modifier.appleFloatingShadow(RoundedCornerShape(Theme.Radius.Card), 12.dp),
                        shape = RoundedCornerShape(Theme.Radius.Card),
                        tint = Theme.Glass.VideoGlassTint,
                        style = CatalogGlassStyle.SCROLL,
                    ) {
                        Row(
                            Modifier.padding(horizontal = Theme.Space.Medium, vertical = Theme.Space.Small),
                            verticalAlignment = Alignment.CenterVertically,
                            horizontalArrangement = Arrangement.spacedBy(Theme.Space.Small),
                        ) {
                            Column {
                                RollingNumericText(
                                    value = displayedCountdown,
                                    prefix = if (autoNextFromOutro) "跳过片尾 · " else "",
                                    suffix = if (autoNextFromOutro) "s 后连播" else "s 后自动播放下一集",
                                    style = Theme.Type.NumericMicro,
                                    color = Theme.Colors.MediaSecondary,
                                )
                                AppText(upcoming.name, style = Theme.Type.Label, color = Theme.Colors.OnMedia, maxLines = 1)
                            }
                            PlayerChip("取消", {
                                autoNextDismissedKey = playbackKey
                                autoNextCountdown = null
                            })
                            PlayerChip("立即播", {
                                autoNextCountdown = null
                                selectEpisode(upcoming.number)
                            }, selected = true)
                        }
                    }
                }
            }
            val showSkipRow = active && !locked && panel == null && !showSpeed && feedback == null && autoNextCountdown == null &&
                (showIntroSkip || (fullscreen && playbackControlsVisible))
            androidx.compose.animation.AnimatedVisibility(
                visible = showSkipRow,
                modifier = Modifier.align(Alignment.BottomEnd).padding(
                    end = Theme.Space.Small,
                    bottom = if (fullscreen && playbackControlsVisible)
                        Theme.Size.PlayerControlsHeight + Theme.Space.Large else Theme.Space.Small,
                ),
                enter = fadeIn(AppleMotion.floatSmooth(reducedMotion)) +
                    slideInHorizontally(AppleMotion.offsetSmooth(reducedMotion)) { it / 3 },
                exit = fadeOut(AppleMotion.floatSmooth(reducedMotion)) +
                    slideOutHorizontally(AppleMotion.offsetSmooth(reducedMotion)) { it / 3 },
            ) {
                Row(
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(Theme.Space.Small),
                ) {
                    if (showIntroSkip) IntroSkipButton(onClick = ::skipIntro)
                    if (fullscreen && playbackControlsVisible) GlassSurface(
                        Modifier.appleFloatingShadow(RoundedCornerShape(Theme.Radius.Pill), 12.dp),
                        shape = RoundedCornerShape(Theme.Radius.Pill),
                        tint = Theme.Glass.VideoGlassTint,
                        style = CatalogGlassStyle.SCROLL,
                        pressDeformation = true,
                    ) { PlayerChip(IntroSettingsPanel, { togglePanel(IntroSettingsPanel) }, jelly = false) }
                }
            }
            androidx.compose.animation.AnimatedVisibility(
                visible = fullscreen && playbackControlsVisible && panel == null && !showSpeed && nextBufferLabel != null,
                modifier = Modifier.align(Alignment.BottomStart)
                    .padding(start = Theme.Space.Page, bottom = Theme.Size.PlayerControlsHeight + Theme.Space.Large),
                enter = fadeIn(AppleMotion.floatSnappy(reducedMotion)),
                exit = fadeOut(AppleMotion.floatSnappy(reducedMotion)),
            ) {
                GlassSurface(
                    shape = RoundedCornerShape(Theme.Radius.Pill),
                    tint = Theme.Glass.VideoGlassTint,
                    lightResponse = false,
                    style = CatalogGlassStyle.SCROLL,
                ) {
                    AppText(
                        nextBufferLabel.orEmpty(),
                        style = Theme.Type.NumericMicro,
                        color = Theme.Colors.OnMedia,
                        modifier = Modifier.padding(horizontal = Theme.Space.Medium, vertical = Theme.Space.XSmall),
                    )
                }
            }
            androidx.compose.animation.AnimatedVisibility(
                visible = playbackControlsVisible && showSpeed,
                modifier = Modifier.align(Alignment.BottomEnd).padding(
                    end = Theme.Space.Small,
                    bottom = if (fullscreen) Theme.Size.PlayerControlsHeight + Theme.Space.Large else Theme.Space.Small,
                ),
                enter = fadeIn(AppleMotion.floatSmooth(reducedMotion)) +
                    scaleIn(initialScale = 0.92f, transformOrigin = TransformOrigin(1f, 1f), animationSpec = AppleMotion.floatSmooth(reducedMotion)),
                exit = fadeOut(AppleMotion.floatSmooth(reducedMotion)) +
                    scaleOut(targetScale = 0.94f, transformOrigin = TransformOrigin(1f, 1f), animationSpec = AppleMotion.floatSmooth(reducedMotion)),
            ) {
                GlassSurface(
                    Modifier.appleFloatingShadow(RoundedCornerShape(Theme.Radius.Pill), 12.dp),
                    shape = RoundedCornerShape(Theme.Radius.Pill),
                    tint = Theme.Glass.VideoGlassTint,
                    style = CatalogGlassStyle.SCROLL,
                ) {
                    Row(Modifier.height(Theme.Size.PlayerControlsRow).padding(horizontal = Theme.Space.Small), horizontalArrangement = Arrangement.spacedBy(Theme.Space.XSmall)) {
                        Playback.Speeds.forEach { speed -> PlayerChip("${speed}×", { controller.setSpeed(speed); showSpeed = false }, controller.speed == speed) }
                    }
                }
            }
            val activeHud = displayedFeedback
            val isHoldHud = activeHud != null && (holdSpeedActive || activeHud.kind == GestureFeedbackKind.HOLD_SPEED)
            val feedbackPlacement = if (isHoldHud) Modifier
                .padding(top = if (fullscreen) cutoutTop + Theme.Size.PlayerStatusHeight + Theme.Space.Small else Theme.Space.Small)
                else Modifier.padding(Theme.Space.Page)
            androidx.compose.animation.AnimatedVisibility(
                visible = active && feedback != null && activeHud != null,
                modifier = Modifier.align(if (isHoldHud) Alignment.TopCenter else Alignment.Center).then(feedbackPlacement),
                enter = fadeIn(AppleMotion.floatSmooth(reducedMotion)) +
                    scaleIn(initialScale = 0.92f, animationSpec = AppleMotion.floatSmooth(reducedMotion)),
                exit = fadeOut(AppleMotion.floatSmooth(reducedMotion)) +
                    scaleOut(targetScale = 0.95f, animationSpec = AppleMotion.floatSmooth(reducedMotion)),
            ) {
                activeHud?.let { hud ->
                    GlassSurface(
                        Modifier.appleFloatingShadow(RoundedCornerShape(if (isHoldHud) Theme.Radius.Pill else Theme.Radius.Card), 12.dp),
                        shape = RoundedCornerShape(if (isHoldHud) Theme.Radius.Pill else Theme.Radius.Card),
                        tint = Theme.Glass.VideoGlassTint, lightResponse = false, style = CatalogGlassStyle.SCROLL,
                    ) {
                        Column(
                            Modifier.padding(
                                horizontal = Theme.Space.Large,
                                vertical = if (isHoldHud) Theme.Space.Small else Theme.Space.Medium,
                            ),
                            horizontalAlignment = Alignment.CenterHorizontally,
                            verticalArrangement = Arrangement.spacedBy(Theme.Space.Small),
                        ) {
                            Row(
                                verticalAlignment = Alignment.CenterVertically,
                                horizontalArrangement = Arrangement.spacedBy(Theme.Space.Small),
                            ) {
                                when (hud.kind) {
                                    GestureFeedbackKind.BRIGHTNESS -> AppIcon(Theme.IconPaths.Brightness, Modifier.size(Theme.Size.SmallIcon), tint = Theme.Colors.OnMedia)
                                    GestureFeedbackKind.VOLUME -> AppIcon(Theme.IconPaths.Volume, Modifier.size(Theme.Size.SmallIcon), tint = Theme.Colors.OnMedia)
                                    else -> Unit
                                }
                                AppText(
                                    hud.text,
                                    style = Theme.Type.NumericLabel,
                                    color = if (hud.cancelled) Theme.Colors.BatteryLow else Theme.Colors.OnMedia,
                                )
                            }
                            hud.progress?.let { fraction ->
                                val barColor = if (hud.cancelled) Theme.Colors.BatteryLow else Theme.Colors.Accent
                                Box(
                                    Modifier.width(148.dp).height(4.dp)
                                        .clip(RoundedCornerShape(Theme.Radius.Pill))
                                        .background(Theme.Colors.OnMedia.copy(alpha = .24f)),
                                ) {
                                    Box(
                                        Modifier.fillMaxWidth(fraction.coerceIn(0f, 1f)).fillMaxHeight()
                                            .background(barColor),
                                    )
                                }
                                if (hud.kind == GestureFeedbackKind.SEEK && !hud.cancelled) {
                                    AppText("上滑可取消定位", style = Theme.Type.Micro, color = Theme.Colors.MediaSecondary)
                                }
                            }
                        }
                    }
                }
            }
            val panelControlsClearance = if (fullscreen)
                Theme.Size.PlayerControlsHeight + Theme.Space.Small + Theme.Space.Small + Theme.Space.Small
            else Theme.Space.Small
            if (active && !locked && panel != null) {
                Box(Modifier.align(Alignment.TopStart).fillMaxWidth().height((maxHeight - panelControlsClearance).coerceAtLeast(Theme.Space.None)).clickable(
                    interactionSource = panelDismissInteractionSource,
                    indication = null,
                ) { panel = null; controlsVisible = true })
            }
            androidx.compose.animation.AnimatedVisibility(
                visible = active && !locked && panel != null,
                modifier = Modifier.align(Alignment.BottomEnd).padding(end = Theme.Space.Small, bottom = panelControlsClearance),
                enter = fadeIn(AppleMotion.floatSmooth(reducedMotion)) +
                    scaleIn(initialScale = 0.94f, transformOrigin = TransformOrigin(1f, 1f), animationSpec = AppleMotion.floatSmooth(reducedMotion)) +
                    slideInVertically(AppleMotion.offsetSmooth(reducedMotion)) { 16 },
                exit = fadeOut(AppleMotion.floatSmooth(reducedMotion)) +
                    scaleOut(targetScale = 0.95f, transformOrigin = TransformOrigin(1f, 1f), animationSpec = AppleMotion.floatSmooth(reducedMotion)),
            ) {
                val activePanelName = panel ?: displayedPanel
                val topClearance = if (fullscreen) cutoutTop + Theme.Size.PlayerStatusHeight + Theme.Space.Small
                    else Theme.Size.Touch + Theme.Space.Small
                val panelHeight = minOf(panelMaxHeight, (maxHeight - panelControlsClearance - topClearance).coerceAtLeast(Theme.Space.None))
                val compactPanel = panelHeight < Theme.Size.PlayerPanelHeaderHeight + Theme.Size.Touch + Theme.Space.Small + Theme.Space.Small
                GlassSurface(Modifier.width(minOf(maxWidth * Theme.Size.PlayerPanelFraction, panelWidth)).height(panelHeight),
                    tint = Theme.Colors.PlayerControls, style = CatalogGlassStyle.OSHIN_PANEL) {
                    Column(Modifier.fillMaxSize().padding(if (compactPanel) Theme.Space.Tiny else Theme.Space.Small)) {
                        if (!compactPanel) Row(Modifier.fillMaxWidth().height(Theme.Size.PlayerPanelHeaderHeight), verticalAlignment = Alignment.CenterVertically) {
                            AppText(activePanelName.orEmpty(), style = Theme.Type.Section, modifier = Modifier.weight(Theme.Size.Weight))
                            if (activePanelName == "选集" && episodes.size > 1) {
                                PlayerChip(if (reverseEpisodes) "倒序" else "正序", { reverseEpisodes = !reverseEpisodes })
                            }
                            IconAction("关闭面板", Theme.IconPaths.Close, { panel = null; controlsVisible = true })
                        }
                        if (activePanelName == ConfirmSwitchPanel) {
                            val req = pendingSwitch
                            if (req != null) {
                                Column(Modifier.weight(Theme.Size.Weight), verticalArrangement = Arrangement.spacedBy(Theme.Space.Small)) {
                                    AppText(
                                        "「${req.targetName}」集数命名与当前线路不同，请先选定目标集再切换，避免串集：",
                                        style = Theme.Type.Caption,
                                        color = Theme.Colors.MediaSecondary,
                                    )
                                    Row(horizontalArrangement = Arrangement.spacedBy(Theme.Space.Small)) {
                                        PlayerChip(
                                            if (pendingSwitchInheritPos) "进度：继承当前 ${formatTime(position)}" else "进度：从头播放",
                                            { pendingSwitchInheritPos = !pendingSwitchInheritPos },
                                            selected = pendingSwitchInheritPos,
                                        )
                                    }
                                    LazyVerticalGrid(
                                        columns = GridCells.Fixed(panelColumns),
                                        modifier = Modifier.weight(Theme.Size.Weight),
                                        horizontalArrangement = Arrangement.spacedBy(Theme.Space.Small),
                                        verticalArrangement = Arrangement.spacedBy(Theme.Space.Small),
                                    ) {
                                        items(req.episodes, key = { it.number }) { track ->
                                            EpisodeCacheTile(
                                                label = track.name,
                                                selected = track.number == req.suggestedNumber,
                                                available = true,
                                                record = null,
                                                downloadMode = false,
                                                onPlay = { req.onConfirm(track.number, pendingSwitchInheritPos) },
                                                onDownloadAction = {},
                                                modifier = Modifier.heightIn(min = Theme.Size.Touch),
                                            )
                                        }
                                    }
                                }
                            }
                        } else if (activePanelName == SleepTimerPanel) {
                            SleepTimerPanelContent(
                                selectedMinutes = sleepTimerMinutes,
                                activeLabel = sleepTimerLabel,
                                onSelect = { minutes ->
                                    onSelectSleepTimer?.invoke(minutes)
                                    panel = null
                                    controlsVisible = true
                                },
                            )
                        } else if (activePanelName == IntroSettingsPanel) {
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
                                onClearOutro = {
                                    updateIntroRule(introRule.copy(outroSkipMillis = 0L))
                                },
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
                        } else if (activePanelName == "选集") {
                            switchNotice?.let {
                                AppText(it, style = Theme.Type.Micro, color = Theme.Colors.Accent, modifier = Modifier.padding(bottom = Theme.Space.XSmall))
                            }
                            if (episodeRanges.isNotEmpty()) {
                                EpisodeRangeTabs(
                                    ranges = episodeRanges,
                                    selectedIndex = selectedRangeIndex,
                                    onSelect = { selectedRangeIndex = it },
                                    modifier = Modifier.padding(bottom = Theme.Space.Small),
                                )
                            }
                            val visibleCurrentIndex = visibleEpisodes.indexOfFirst { it.number == episode }.coerceAtLeast(0)
                            val gridState = rememberLazyGridState(initialFirstVisibleItemIndex = visibleCurrentIndex)
                            LazyVerticalGrid(
                                columns = GridCells.Fixed(panelColumns),
                                modifier = Modifier.weight(Theme.Size.Weight),
                                state = gridState,
                                horizontalArrangement = Arrangement.spacedBy(Theme.Space.Small),
                                verticalArrangement = Arrangement.spacedBy(Theme.Space.Small),
                            ) {
                                items(visibleEpisodes, key = { it.number }) { track ->
                                    EpisodeCacheTile(
                                        label = track.name,
                                        selected = track.number == episode,
                                        available = track.url.isNotBlank(),
                                        record = recordFor(track),
                                        downloadMode = false,
                                        onPlay = { selectEpisode(track.number) },
                                        onDownloadAction = { toggleEpisodeDownload(track) },
                                        modifier = if (compactPanel) Modifier.height(Theme.Size.PlayerPanelHeaderHeight)
                                        else Modifier.heightIn(min = Theme.Size.Touch),
                                    )
                                }
                            }
                        } else {
                            val choices = remember(currentEpisode, routes) {
                                routes.map { target -> target to (currentEpisode?.let { matchRouteEpisode(it, listOf(target)) } != null) }
                                    .sortedByDescending { it.second }
                            }
                            val otherSources = remember(currentEpisode, alternatives, repository) {
                                alternatives.map { target -> target to (currentEpisode?.let {
                                    matchRouteEpisode(it, repository.getPlaybackRoutes(target.id))
                                } != null) }.sortedByDescending { it.second }
                            }
                            switchNotice?.let {
                                AppText(it, style = Theme.Type.Caption, color = Theme.Colors.MediaSecondary)
                            }
                            LazyColumn(
                                Modifier.weight(Theme.Size.Weight),
                                verticalArrangement = Arrangement.spacedBy(Theme.Space.Small),
                            ) {
                                item { AppText("播放线路", style = Theme.Type.Caption, color = Theme.Colors.Secondary) }
                                items(choices, key = { it.first.id }) { (item, matched) ->
                                    val selected = item.id == route.id
                                    val hasPlayable = item.episodes.any { it.url.isNotBlank() }
                                    PlayerChip(
                                        if (matched || selected) item.name else "${item.name} · 需选集",
                                        { selectRoute(item) },
                                        selected,
                                        enabled = hasPlayable || selected,
                                    )
                                }
                                if (onSwitchMovie != null) {
                                    item {
                                        ActionButton(if (findingSources) "正在查找…" else "查找同片其他源", {
                                            if (!findingSources) {
                                                findingSources = true; sourceError = null
                                                scope.launch {
                                                    try { alternatives = withContext(Dispatchers.IO) { repository.findAlternatives(movie.id) }; searchedSources = true }
                                                    catch (cancelled: CancellationException) { throw cancelled }
                                                    catch (error: Exception) { sourceError = "查找失败，请稍后重试" }
                                                    finally { findingSources = false }
                                                }
                                            }
                                        }, primary = false)
                                    }
                                    items(otherSources, key = { it.first.id }) { (target, matched) ->
                                        val name = target.sourceCredit.substringAfter("片源：").substringBefore('·').trim().ifBlank { target.title }
                                        val hasPlayable = repository.getPlaybackRoutes(target.id).any { r -> r.episodes.any { it.url.isNotBlank() } }
                                        PlayerChip(
                                            if (matched) name else "$name · 需选集",
                                            { selectSource(target) },
                                            enabled = hasPlayable,
                                        )
                                    }
                                    item {
                                        val message = sourceError ?: if (searchedSources && alternatives.isEmpty() && !findingSources) "暂未找到同名可播放片源" else null
                                        message?.let { AppText(it, style = Theme.Type.Micro, color = Theme.Colors.Secondary) }
                                    }
                                }
                            }
                        }
                    }
                }
            }
        }
        }
        }
        val controlsBar: @Composable () -> Unit = {
            AmbientGlassSurface(
                Modifier.fillMaxWidth()
                    .padding(horizontal = Theme.Space.Medium, vertical = Theme.Space.Small),
                shape = RoundedCornerShape(24.dp),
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
                )
            }
        }
        val details: @Composable (Modifier) -> Unit = { detailsModifier ->
            BoxWithConstraints(detailsModifier) {
                val sideInset = if (splitLayout) Theme.Space.Medium else Theme.Space.Page
                val cardContentWidth = maxWidth - sideInset * 2 - Theme.Space.Large * 2
                val tileWidth = Theme.Layout.EpisodeChipWidth * LocalDensity.current.fontScale.coerceAtLeast(1f)
                val episodeColumns = ((cardContentWidth + Theme.Space.Small) / (tileWidth + Theme.Space.Small))
                    .toInt().coerceIn(1, Theme.Layout.EpisodeColumnsMax)
                val detailsScrollMotion = rememberScrollGlassMotion()
                LazyColumn(
                    Modifier.fillMaxSize().nestedScroll(detailsScrollMotion.connection),
                    contentPadding = PaddingValues(
                        start = sideInset, top = Theme.Space.Small, end = sideInset,
                        bottom = if (splitLayout) Theme.Space.Page else bottomPadding + Theme.Space.Page,
                    ),
                    verticalArrangement = Arrangement.spacedBy(Theme.Space.Large),
                ) {
                    item(key = "player-meta-card") {
                        ScrollGlassContainer(Modifier.fillMaxWidth(), motion = detailsScrollMotion) {
                            Column(
                                Modifier.fillMaxWidth().padding(Theme.Space.Large),
                                verticalArrangement = Arrangement.spacedBy(Theme.Space.Small),
                            ) {
                                Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
                                    WallpaperText(movie.title, style = Theme.Type.PageTitle, modifier = Modifier.weight(Theme.Size.Weight))
                                    if (onToggleFavorite != null) FavoriteButton(isFavorite, onToggleFavorite)
                                    PlayerChip("换源", { togglePanel("换源") })
                                }
                                val metaLine = listOf(movie.year, movie.region, movie.genres).filter { it.isNotBlank() }.joinToString(" / ")
                                if (metaLine.isNotBlank()) {
                                    WallpaperText(metaLine, style = Theme.Type.Caption, color = Theme.Colors.Secondary)
                                }
                                val routeLine = listOfNotNull(route.name, nextBufferLabel).joinToString(" · ")
                                if (routeLine.isNotBlank()) {
                                    WallpaperText(routeLine, style = Theme.Type.Caption, color = Theme.Colors.Muted)
                                }
                                PlayerSynopsis(movie.id, movie.synopsis)
                            }
                        }
                    }
                    item(key = "player-episodes-card") {
                        val cacheable = episodes.filter { it.url.isNotBlank() }
                        val allCached = cacheable.isNotEmpty() && cacheable.all { recordFor(it)?.status == OfflineStatus.COMPLETED }
                        ScrollGlassContainer(Modifier.fillMaxWidth(), motion = detailsScrollMotion) {
                            Column(
                                Modifier.fillMaxWidth().padding(Theme.Space.Large),
                                verticalArrangement = Arrangement.spacedBy(Theme.Space.Medium),
                            ) {
                                Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(Theme.Space.XSmall)) {
                                    WallpaperText("选集", style = Theme.Type.Section)
                                    WallpaperText("${episodes.size} 集", style = Theme.Type.Caption, color = Theme.Colors.Muted, modifier = Modifier.weight(Theme.Size.Weight).padding(start = Theme.Space.Small))
                                    if (episodes.size > 1) {
                                        PlayerChip(if (reverseEpisodes) "倒序" else "正序", { reverseEpisodes = !reverseEpisodes })
                                    }
                                    PlayerChip(
                                        if (downloadMode) "完成" else "缓存",
                                        { downloadMode = !downloadMode },
                                        selected = downloadMode,
                                    )
                                    if (downloadMode) {
                                        PlayerChip(if (allCached) "已全缓" else "整剧", { if (!allCached) cacheEpisodes(cacheable) }, allCached)
                                    }
                                }
                                if (downloadMode) {
                                    AppText("点击剧集即可加入离线缓存、暂停或重试，点「完成」回到选集模式。", style = Theme.Type.Micro, color = Theme.Colors.Accent)
                                }
                                cacheNotice?.let { AppText(it, style = Theme.Type.Micro, color = Theme.Colors.Accent) }
                                if (episodeRanges.isNotEmpty()) {
                                    EpisodeRangeTabs(
                                        ranges = episodeRanges,
                                        selectedIndex = selectedRangeIndex,
                                        onSelect = { selectedRangeIndex = it },
                                    )
                                }
                                Column(verticalArrangement = Arrangement.spacedBy(Theme.Space.Small)) {
                                    visibleEpisodes.chunked(episodeColumns).forEach { row ->
                                        Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(Theme.Space.Small)) {
                                            row.forEach { track ->
                                                EpisodeCacheTile(
                                                    label = track.name,
                                                    selected = track.number == episode,
                                                    available = track.url.isNotBlank(),
                                                    record = recordFor(track),
                                                    downloadMode = downloadMode,
                                                    onPlay = { selectEpisode(track.number) },
                                                    onDownloadAction = { toggleEpisodeDownload(track) },
                                                    modifier = Modifier.weight(Theme.Size.Weight).heightIn(min = 52.dp),
                                                )
                                            }
                                            repeat(episodeColumns - row.size) { Spacer(Modifier.weight(Theme.Size.Weight)) }
                                        }
                                    }
                                }
                            }
                        }
                    }
                    if (movie.sourceCredit.isNotBlank()) item(key = "player-source-credit") {
                        PlayerDetailCaption(movie.sourceCredit, Modifier.padding(horizontal = Theme.Space.Small))
                    }
                }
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
                                .border(Theme.Space.Hairline, Theme.Glass.RimLight, stageShape),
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

private fun formatCacheSize(bytes: Long): String = java.lang.String.format(java.util.Locale.ROOT, "%.1f MB", bytes / (1024f * 1024f))

@Composable
private fun fullscreenBackStartPadding(top: Dp): Dp {
    val controlInset = Theme.Space.Small + Theme.Space.Medium
    val direction = LocalLayoutDirection.current
    val safeStart = WindowInsets.displayCutout.asPaddingValues().calculateStartPadding(direction)
    if (safeStart <= controlInset || Build.VERSION.SDK_INT < Build.VERSION_CODES.Q) {
        return maxOf(controlInset, safeStart)
    }
    val cutout = LocalView.current.rootWindowInsets?.displayCutout ?: return safeStart
    val left = direction == LayoutDirection.Ltr
    val sideCutout = if (left) cutout.boundingRectLeft else cutout.boundingRectRight
    return with(LocalDensity.current) {
        if (!sideCutout.isEmpty && sideCutout.bottom > top.roundToPx() &&
            sideCutout.top < (top + Theme.Size.Touch).roundToPx()) {
            safeStart
        } else if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.R) {
            val waterfall = cutout.waterfallInsets
            maxOf(controlInset, (if (left) waterfall.left else waterfall.right).toDp())
        } else controlInset
    }
}

@Composable
private fun EpisodeRangeTabs(
    ranges: List<List<Episode>>,
    selectedIndex: Int,
    onSelect: (Int) -> Unit,
    modifier: Modifier = Modifier,
) {
    Row(
        modifier.fillMaxWidth().horizontalScroll(rememberScrollState()),
        horizontalArrangement = Arrangement.spacedBy(Theme.Space.Small),
    ) {
        ranges.forEachIndexed { index, chunk ->
            val first = chunk.firstOrNull()?.number ?: (index * EpisodeRangeSize + 1)
            val last = chunk.lastOrNull()?.number ?: first
            val label = if (first == last) "$first" else "$first–$last"
            val active = index == selectedIndex
            Box(
                Modifier.heightIn(min = 34.dp)
                    .clip(RoundedCornerShape(Theme.Radius.Pill))
                    .background(if (active) Theme.Colors.AccentSurface else Theme.Glass.FieldFill.copy(alpha = .55f))
                    .hapticClickable { onSelect(index) }
                    .padding(horizontal = Theme.Space.Medium, vertical = Theme.Space.XSmall),
                contentAlignment = Alignment.Center,
            ) {
                AppText(label, style = Theme.Type.Caption, color = if (active) Theme.Colors.Accent else Theme.Colors.Secondary)
            }
        }
    }
}

@Composable
private fun SleepTimerPanelContent(
    selectedMinutes: Int?,
    activeLabel: String?,
    onSelect: (Int?) -> Unit,
) {
    val options = listOf(
        null to "关闭定时",
        0 to "播完本集自动暂停",
        15 to "15 分钟后暂停",
        30 to "30 分钟后暂停",
        60 to "60 分钟后暂停",
    )
    Column(
        Modifier.fillMaxWidth().verticalScroll(rememberScrollState()).padding(Theme.Space.Small),
        verticalArrangement = Arrangement.spacedBy(Theme.Space.Small),
    ) {
        if (!activeLabel.isNullOrBlank()) {
            AppText("当前定时：$activeLabel", style = Theme.Type.Caption, color = Theme.Colors.Accent)
        } else {
            AppText("到点后将自动暂停播放并保存当前进度。", style = Theme.Type.Caption, color = Theme.Colors.Secondary)
        }
        options.forEach { (minutes, title) ->
            val active = selectedMinutes == minutes
            PlayerChip(
                text = title,
                onClick = { onSelect(minutes) },
                selected = active,
                modifier = Modifier.fillMaxWidth(),
            )
        }
    }
}

@Composable
private fun PlaybackControls(
    fullscreen: Boolean,
    playbackKey: String,
    position: Long,
    knownDuration: Long,
    bufferedPosition: Long,
    playing: Boolean,
    canNext: Boolean,
    speed: Float,
    scaleModeLabel: String?,
    sleepTimerLabel: String?,
    detentFractions: List<Float> = emptyList(),
    markerFractions: List<Float> = emptyList(),
    onSeek: (Long) -> Unit,
    onPlayPause: () -> Unit,
    onNext: () -> Unit,
    onSpeed: () -> Unit,
    onCycleScale: (() -> Unit)?,
    onSleepTimer: (() -> Unit)?,
    onEnterPip: (() -> Unit)?,
    onPanel: (String) -> Unit,
    onToggleFullscreen: () -> Unit,
    modifier: Modifier = Modifier,
    onIntroSettings: (() -> Unit)? = null,
) {
    BoxWithConstraints(modifier.fillMaxWidth().padding(horizontal = Theme.Space.Medium, vertical = Theme.Space.XSmall)) {
    // 按实际控件容器宽度与字号决定单排还是双排：平板宽容器走单排大间距释放视频高度，手机竖屏走双排布局。
    val wideSingleRow = !fullscreen && maxWidth >= 560.dp && LocalDensity.current.fontScale <= 1.15f
    val portraitWindowGap = if (maxWidth >= 340.dp) Theme.Space.Medium else 9.dp
    Column(Modifier.fillMaxWidth()) {
        key(playbackKey) {
            SeekBar(
                position, knownDuration, onSeek,
                modifier = Modifier.height(Theme.Size.PlayerSeekHeight),
                bufferedPosition = bufferedPosition,
                trackOffset = Theme.Size.PlayerSeekLowerOffset,
                detentFractions = detentFractions,
                markerFractions = markerFractions,
            )
        }
        Row(Modifier.fillMaxWidth().height(Theme.Size.PlayerControlsRow), verticalAlignment = Alignment.CenterVertically) {
            Box(
                Modifier.size(if (fullscreen || wideSingleRow) Theme.Size.Touch else 44.dp)
                    .dampedJellyClickable(tier = JellyPressTier.LIGHT, cancelOnDrag = false, shape = RoundedCornerShape(Theme.Radius.Pill), onClick = onPlayPause)
                    .semantics { contentDescription = if (playing) "暂停播放" else "开始播放" },
                contentAlignment = Alignment.Center,
            ) {
                AnimatedSymbolIcon(
                    pathData = if (playing) Theme.IconPaths.Pause else Theme.IconPaths.Play,
                    modifier = Modifier.offset(x = PlaybackToggleIconOffset),
                    filled = !playing,
                )
            }
            if (fullscreen || wideSingleRow) {
                IconAction("下一集", Theme.IconPaths.Next, onNext, enabled = canNext,
                    iconOffsetX = -Theme.Size.PlayerIconInset - Theme.Size.PlayerRowShift, cancelOnDrag = false)
            } else {
                Box(
                    Modifier.size(44.dp)
                        .alpha(if (canNext) Theme.Size.FullFraction else Theme.Opacity.DisabledControl)
                        .dampedJellyClickable(tier = JellyPressTier.LIGHT, enabled = canNext, cancelOnDrag = false, shape = RoundedCornerShape(Theme.Radius.Pill), onClick = onNext)
                        .semantics { contentDescription = "下一集" },
                    contentAlignment = Alignment.Center,
                ) {
                    AppIcon(
                        Theme.IconPaths.Next,
                        modifier = Modifier.offset(x = -Theme.Size.PlayerIconInset - Theme.Size.PlayerRowShift),
                        tint = Theme.Colors.Text,
                        filled = true,
                    )
                }
            }
            var showRemainingTime by rememberSaveable { mutableStateOf(false) }
            val remainingMillis = (knownDuration - position).coerceAtLeast(0L)
            val totalOrRemaining = if (showRemainingTime && knownDuration > Playback.Start) {
                "-${formatTime(remainingMillis)}"
            } else {
                formatTime(knownDuration)
            }
            Box(
                Modifier.weight(Theme.Size.Weight)
                    .heightIn(min = Theme.Size.Touch)
                    .clip(RoundedCornerShape(Theme.Radius.Control))
                    .hapticClickable { showRemainingTime = !showRemainingTime }
                    .semantics {
                        contentDescription = if (showRemainingTime) {
                            "已播放 ${formatTime(position)}，剩余 ${formatTime(remainingMillis)}，点按切换总时长"
                        } else {
                            "已播放 ${formatTime(position)}，总时长 ${formatTime(knownDuration)}，点按切换剩余时长"
                        }
                    },
                contentAlignment = Alignment.CenterStart,
            ) {
                AppText(
                    "${formatTime(position)} / $totalOrRemaining",
                    style = Theme.Type.NumericCaption,
                    color = Theme.Colors.Secondary,
                    maxLines = 1,
                )
            }
            if (fullscreen || wideSingleRow) {
                PlayerChip("${speed}×", onSpeed)
                onIntroSettings?.let { PlayerChip("片头", it) }
                if (fullscreen) {
                    scaleModeLabel?.let { label -> onCycleScale?.let { PlayerChip(label, it) } }
                    onSleepTimer?.let { PlayerChip(sleepTimerLabel ?: "定时", it, selected = sleepTimerLabel != null) }
                    PlayerChip("选集", { onPanel("选集") })
                    PlayerChip("换源", { onPanel("换源") })
                } else {
                    onSleepTimer?.let { PlayerChip(sleepTimerLabel ?: "定时", it, selected = sleepTimerLabel != null) }
                }
                onEnterPip?.let {
                    Spacer(Modifier.width(Theme.Space.XSmall))
                    IconAction("小窗播放", Theme.IconPaths.Pip, it, tint = Theme.Colors.Secondary, cancelOnDrag = false)
                    Spacer(Modifier.width(Theme.Space.Medium))
                    Box(
                        Modifier.width(Theme.Space.Hairline)
                            .height(18.dp)
                            .background(Theme.Colors.Border.copy(alpha = 0.65f)),
                    )
                    Spacer(Modifier.width(Theme.Space.Medium))
                }
                IconAction(if (fullscreen) "退出全屏" else "全屏播放", Theme.IconPaths.Fullscreen, onToggleFullscreen, cancelOnDrag = false)
            } else {
                // 竖屏主行右侧将小窗与全屏归组同侧并保留宽裕安全间距 + 细分割线，既符合操作直觉又杜绝误触。
                onEnterPip?.let { enterPip ->
                    val pipTouch = rememberGlassTouchInteraction(enabled = true, tier = JellyPressTier.LIGHT)
                    val reducedMotion = LocalReducedMotion.current
                    Box(
                        Modifier.size(40.dp)
                            .observeGlassTouch(pipTouch, cancelOnDrag = false)
                            .liquidGlassJelly(pipTouch, tier = JellyPressTier.LIGHT, reducedMotion = reducedMotion)
                            .clip(RoundedCornerShape(Theme.Radius.Pill))
                            .background(Theme.Colors.Elevated.copy(alpha = if (Theme.isDark) 0.34f else 0.50f))
                            .hapticClickableWithTouch(touchOwner = pipTouch, onClick = enterPip)
                            .semantics { contentDescription = "小窗播放" },
                        contentAlignment = Alignment.Center,
                    ) {
                        AppIcon(Theme.IconPaths.Pip, Modifier.size(20.dp), tint = Theme.Colors.Secondary)
                    }
                    Spacer(Modifier.width(portraitWindowGap))
                    Box(
                        Modifier.width(Theme.Space.Hairline)
                            .height(18.dp)
                            .background(Theme.Colors.Border.copy(alpha = 0.55f)),
                    )
                    Spacer(Modifier.width(portraitWindowGap))
                }
                val fsTouch = rememberGlassTouchInteraction(enabled = true, tier = JellyPressTier.LIGHT)
                val reducedMotion = LocalReducedMotion.current
                Box(
                    Modifier.size(40.dp)
                        .observeGlassTouch(fsTouch, cancelOnDrag = false)
                        .liquidGlassJelly(fsTouch, tier = JellyPressTier.LIGHT, reducedMotion = reducedMotion)
                        .clip(RoundedCornerShape(Theme.Radius.Pill))
                        .background(Theme.Colors.Elevated.copy(alpha = if (Theme.isDark) 0.60f else 0.78f))
                        .border(Theme.Space.Hairline, Theme.Colors.Border.copy(alpha = 0.70f), RoundedCornerShape(Theme.Radius.Pill))
                        .hapticClickableWithTouch(touchOwner = fsTouch, onClick = onToggleFullscreen)
                        .semantics { contentDescription = "全屏播放" },
                    contentAlignment = Alignment.Center,
                ) {
                    AppIcon(Theme.IconPaths.Fullscreen, Modifier.size(20.dp), tint = Theme.Colors.Text)
                }
            }
        }
        if (!fullscreen && !wideSingleRow) {
            Box(
                Modifier.fillMaxWidth()
                    .padding(vertical = 4.dp)
                    .height(Theme.Space.Hairline)
                    .background(Theme.Colors.Border.copy(alpha = 0.45f)),
            )
            Row(
                Modifier.fillMaxWidth().height(36.dp),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(Theme.Space.Small),
            ) {
                val speedSelected = abs(speed - 1f) > 0.01f
                PortraitControlPill(
                    text = "倍速 ${speed}×",
                    selected = speedSelected,
                    onClick = onSpeed,
                    modifier = Modifier.weight(Theme.Size.Weight),
                )
                onIntroSettings?.let { introSettings ->
                    PortraitControlPill(
                        text = "片头",
                        selected = false,
                        onClick = introSettings,
                        modifier = Modifier.weight(Theme.Size.Weight),
                    )
                }
                onSleepTimer?.let { sleepTimer ->
                    PortraitControlPill(
                        text = sleepTimerLabel ?: "定时",
                        selected = sleepTimerLabel != null,
                        onClick = sleepTimer,
                        modifier = Modifier.weight(Theme.Size.Weight),
                    )
                }
            }
        }
    }
    }
}

@Composable
private fun PortraitControlPill(
    text: String,
    selected: Boolean,
    onClick: () -> Unit,
    modifier: Modifier = Modifier,
) {
    val pillTouch = rememberGlassTouchInteraction(enabled = true, tier = JellyPressTier.LIGHT)
    val reducedMotion = LocalReducedMotion.current
    Box(
        modifier
            .height(32.dp)
            .observeGlassTouch(pillTouch, cancelOnDrag = false)
            .liquidGlassJelly(pillTouch, tier = JellyPressTier.LIGHT, reducedMotion = reducedMotion)
            .clip(RoundedCornerShape(Theme.Radius.Pill))
            .background(
                if (selected) Theme.Colors.AccentSurface
                else Theme.Colors.Elevated.copy(alpha = if (Theme.isDark) 0.34f else 0.50f),
            )
            .hapticClickableWithTouch(touchOwner = pillTouch, onClick = onClick)
            .padding(horizontal = Theme.Space.Small),
        contentAlignment = Alignment.Center,
    ) {
        AppText(
            text = text,
            style = Theme.Type.Caption,
            color = if (selected) Theme.Colors.Accent else Theme.Colors.Secondary,
            maxLines = 1,
        )
    }
}

@Composable
private fun PlayerChip(text: String, onClick: () -> Unit, selected: Boolean = false, modifier: Modifier = Modifier, enabled: Boolean = true, jelly: Boolean = true) {
    val reducedMotion = LocalReducedMotion.current
    val chipTouch = if (jelly) rememberGlassTouchInteraction(enabled = enabled, tier = JellyPressTier.LIGHT) else null
    Box(
        modifier
            .heightIn(min = Theme.Size.Touch)
            .then(if (chipTouch != null && enabled) Modifier.observeGlassTouch(chipTouch, cancelOnDrag = true) else Modifier)
            .then(if (chipTouch != null && enabled && !reducedMotion) Modifier.liquidGlassJelly(chipTouch, tier = JellyPressTier.LIGHT) else Modifier)
            .clip(RoundedCornerShape(Theme.Radius.Pill))
            .background(if (selected) Theme.Colors.AccentSurface else Theme.Colors.Transparent)
            .then(
                if (chipTouch != null) Modifier.hapticClickableWithTouch(enabled = enabled, touchOwner = chipTouch, onClick = onClick)
                else Modifier.hapticClickable(enabled = enabled, pressScale = false, onClick = onClick),
            )
            .padding(horizontal = Theme.Space.Medium),
        contentAlignment = Alignment.Center,
    ) {
        AppText(text, style = Theme.Type.Caption, color = if (selected) Theme.Colors.Accent else if (enabled) Theme.Colors.Secondary else Theme.Colors.Muted,
            maxLines = if (enabled) 1 else 2)
    }
}

@Composable
private fun PlayerDetailCaption(text: String, modifier: Modifier = Modifier) {
    if (text.isBlank()) return
    WallpaperText(text, modifier, style = Theme.Type.Caption, color = Theme.Colors.Secondary)
}

@Composable
private fun PlayerSynopsis(movieId: String, synopsis: String) {
    if (synopsis.isBlank()) return
    var expanded by rememberSaveable(movieId, synopsis) { mutableStateOf(false) }
    var overflows by remember(synopsis) { mutableStateOf(false) }
    BasicText(
        text = synopsis,
        style = Theme.Type.Body.copy(color = Theme.Colors.Text.copy(alpha = .86f)),
        maxLines = if (expanded) Int.MAX_VALUE else 3,
        overflow = TextOverflow.Ellipsis,
        onTextLayout = { layout -> if (!expanded) overflows = layout.didOverflowHeight },
    )
    if (expanded || overflows) {
        AppText(if (expanded) "收起简介" else "展开简介", style = Theme.Type.Caption, color = Theme.Colors.Accent,
            modifier = Modifier.hapticClickable { expanded = !expanded }.padding(vertical = Theme.Space.XSmall))
    }
}

/** 选集与缓存操作解耦：普通态整格专心切集，缓存态整格点击下载/暂停/重试，彻底消除 22dp 误触。 */
@Composable
private fun EngineStatusCapsule(badge: String) {
    val shape = RoundedCornerShape(Theme.Radius.Pill)
    Row(
        Modifier.clip(shape)
            .background(Color(0x7A0B101A))
            .border(Theme.Space.Hairline, Theme.Colors.Accent.copy(alpha = 0.36f), shape)
            .padding(horizontal = Theme.Space.Small, vertical = 4.dp),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(5.dp),
    ) {
        Box(
            Modifier.size(5.dp)
                .clip(shape)
                .background(Theme.Colors.Accent),
        )
        AppText(badge, style = Theme.Type.Micro, color = Theme.Colors.OnMedia, maxLines = 1)
    }
}

@Composable
private fun EpisodeCacheTile(
    label: String,
    selected: Boolean,
    available: Boolean,
    record: OfflineRecord?,
    downloadMode: Boolean,
    onPlay: () -> Unit,
    onDownloadAction: () -> Unit,
    modifier: Modifier = Modifier,
) {
    val statusText = when (record?.status) {
        null -> if (available) (if (downloadMode) "点此缓存" else null) else "无地址"
        OfflineStatus.QUEUED -> "排队中"
        OfflineStatus.WAITING -> "等 Wi-Fi"
        OfflineStatus.DOWNLOADING -> record.downloadPercent?.let { "$it%" } ?: "下载中"
        OfflineStatus.PAUSED -> "已暂停"
        OfflineStatus.COMPLETED -> "已缓存"
        OfflineStatus.FAILED -> "重试"
    }
    val statusColor = when {
        record?.status == OfflineStatus.COMPLETED || record?.status == OfflineStatus.DOWNLOADING -> Theme.Colors.Accent
        record?.status == OfflineStatus.FAILED -> Theme.Colors.BatteryLow
        else -> Theme.Colors.Muted
    }
    val shape = RoundedCornerShape(16.dp)
    val tileBackground = when {
        downloadMode && record?.status == OfflineStatus.COMPLETED -> Theme.Colors.AccentSurface.copy(alpha = .72f)
        selected && !downloadMode -> Theme.Colors.AccentSurface.copy(alpha = .82f)
        else -> Theme.Colors.Surface.copy(alpha = if (Theme.isDark) .24f else .38f)
    }
    val tileBorder = when {
        selected && !downloadMode -> Theme.Colors.Accent.copy(alpha = .65f)
        downloadMode && record != null -> Theme.Colors.Accent.copy(alpha = .50f)
        else -> Theme.Glass.RimLight
    }
    val tileAction = if (downloadMode) onDownloadAction else onPlay
    val badgeIcon = when {
        record?.status == OfflineStatus.COMPLETED -> Theme.IconPaths.Check
        record?.status == OfflineStatus.DOWNLOADING || record?.status == OfflineStatus.QUEUED || record?.status == OfflineStatus.WAITING -> Theme.IconPaths.Pause
        downloadMode -> Theme.IconPaths.Download
        else -> null
    }
    val tileTouch = rememberGlassTouchInteraction(enabled = available, tier = JellyPressTier.LIGHT)
    val reducedMotion = LocalReducedMotion.current
    Column(
        modifier
            .then(if (available) Modifier.observeGlassTouch(tileTouch, cancelOnDrag = true) else Modifier)
            .then(if (available && !reducedMotion) Modifier.liquidGlassJelly(tileTouch, tier = JellyPressTier.LIGHT) else Modifier)
            .clip(shape)
            .background(tileBackground)
            .border(Theme.Space.Hairline, tileBorder, shape)
            .hapticClickableWithTouch(enabled = available, touchOwner = tileTouch, onClick = tileAction)
            .padding(horizontal = Theme.Space.Small, vertical = Theme.Space.XSmall),
        horizontalAlignment = Alignment.CenterHorizontally,
        verticalArrangement = Arrangement.Center,
    ) {
        Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(Theme.Space.XSmall)) {
            if (selected && !downloadMode) {
                Box(
                    Modifier.size(6.dp)
                        .clip(RoundedCornerShape(Theme.Radius.Pill))
                        .background(Theme.Colors.Accent),
                )
            }
            AppText(
                label,
                style = Theme.Type.NumericCaption,
                color = if (selected && !downloadMode) Theme.Colors.Accent else if (available) Theme.Colors.Text else Theme.Colors.Muted,
                maxLines = Playback.FirstEpisode,
                modifier = Modifier.weight(Theme.Size.Weight),
            )
            if (badgeIcon != null) {
                AppIcon(
                    badgeIcon,
                    Modifier.size(13.dp),
                    tint = if (record?.status == OfflineStatus.COMPLETED || record?.status == OfflineStatus.DOWNLOADING) Theme.Colors.Accent else Theme.Colors.Secondary,
                )
            }
        }
        statusText?.let {
            AppText(it, style = Theme.Type.Micro, color = statusColor, maxLines = Playback.FirstEpisode, modifier = Modifier.fillMaxWidth())
        }
    }
}
