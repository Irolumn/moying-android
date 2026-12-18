package com.moying.app

import android.Manifest
import android.app.PendingIntent
import android.app.PictureInPictureParams
import android.app.RemoteAction
import android.content.BroadcastReceiver
import android.content.ComponentCallbacks2
import android.content.Context
import android.content.Intent
import android.content.IntentFilter
import android.content.pm.PackageManager
import android.content.res.Configuration
import android.graphics.drawable.ColorDrawable
import android.graphics.drawable.Icon
import android.net.Uri
import android.os.Build
import android.os.Bundle
import android.os.SystemClock
import android.provider.OpenableColumns
import android.provider.Settings
import android.util.Rational
import android.view.KeyEvent
import android.view.WindowManager
import androidx.core.content.ContextCompat
import androidx.activity.ComponentActivity
import androidx.activity.SystemBarStyle
import androidx.activity.compose.BackHandler
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.compose.setContent
import androidx.activity.enableEdgeToEdge
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.animation.scaleIn
import androidx.compose.animation.scaleOut
import androidx.compose.animation.slideInVertically
import androidx.compose.animation.slideOutVertically
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.isSystemInDarkTheme
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.grid.rememberLazyGridState
import androidx.compose.foundation.pager.HorizontalPager
import androidx.compose.foundation.pager.rememberPagerState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.runtime.*
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.saveable.rememberSaveableStateHolder
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Rect
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.toArgb
import androidx.compose.ui.input.nestedscroll.nestedScroll
import androidx.compose.ui.platform.LocalConfiguration
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.LocalFocusManager
import androidx.compose.ui.platform.LocalSoftwareKeyboardController
import androidx.compose.ui.semantics.clearAndSetSemantics
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import androidx.core.view.WindowCompat
import androidx.core.view.WindowInsetsCompat
import androidx.core.view.WindowInsetsControllerCompat
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import kotlin.math.roundToInt

private const val ExtraReturnFromFloating = "com.moying.app.RETURN_FROM_FLOATING"
private const val ActionPipTogglePlay = "com.moying.app.PIP_TOGGLE_PLAY"
private const val ActionPipNext = "com.moying.app.PIP_NEXT"

class MainActivity : ComponentActivity() {
    private val playbackSession by lazy { PlaybackSession.get(applicationContext) }
    private val controller: PlayerController get() = playbackSession.controller
    private val playbackOwner = Any()
    private val repository by lazy { TvBoxMovieRepository(applicationContext) }
    private var catalogTrimRequested by mutableStateOf(false)
    private var hostStarted by mutableStateOf(false)
    private var playbackKeepsScreenOn = false
    private var windowBackgroundColor: Int? = null
    private var inPipMode by mutableStateOf(false)
    private var autoPipEnabled = false
    private var pipEligible = false
    private var suppressNextLeaveHint = false
    private var pipAspectRatio = Theme.Size.VideoAspect
    private var videoStageRect: Rect? = null
    private var floatingMovieId = ""
    private var floatingTitle = ""
    private var floatingAccentColor = 0xFF7EAEFF.toInt()
    private var openPlayerOnResume by mutableStateOf(false)
    private var pendingOpenMovieId by mutableStateOf<String?>(null)
    private var pendingExternalMediaUri by mutableStateOf<Pair<String, String>?>(null)
    private var pipNextSignal by mutableIntStateOf(0)
    private var returningFromFloating by mutableStateOf(false)
    private var hardwareKeyPlaybackActive = false
    private var pipReceiverRegistered = false

    private val pipActionReceiver = object : BroadcastReceiver() {
        override fun onReceive(context: Context?, intent: Intent?) {
            when (intent?.action) {
                ActionPipTogglePlay -> {
                    if (controller.playbackRequested) {
                        controller.pause()
                        playbackSession.saveProgress(repository)
                    } else {
                        controller.play()
                    }
                    refreshPipActionParams()
                }
                ActionPipNext -> {
                    pipNextSignal++
                }
            }
        }
    }

    private fun refreshPipActionParams() {
        if (!canUsePip()) return
        val systemAutoEnter = autoPipEnabled && pipEligible && !FloatingPlayerWindow.canDraw(this)
        runCatching { setPictureInPictureParams(buildPipParams(pipAspectRatio, autoEnter = systemAutoEnter)) }
    }

    private fun updateWindowBackground(backgroundColor: Int) {
        if (windowBackgroundColor != backgroundColor) {
            window.setBackgroundDrawable(ColorDrawable(backgroundColor))
            windowBackgroundColor = backgroundColor
        }
    }

    private fun buildPipParams(aspect: Float, autoEnter: Boolean): PictureInPictureParams {
        val safeAspect = aspect.takeIf { it.isFinite() && it > 0f }?.coerceIn(0.45f, 2.35f) ?: Theme.Size.VideoAspect
        val numerator = (safeAspect * 1000f).roundToInt().coerceAtLeast(450)
        val playing = controller.playbackRequested
        val playPauseIntent = PendingIntent.getBroadcast(
            this,
            101,
            Intent(ActionPipTogglePlay).setPackage(packageName),
            PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE,
        )
        val nextIntent = PendingIntent.getBroadcast(
            this,
            102,
            Intent(ActionPipNext).setPackage(packageName),
            PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE,
        )
        val playPauseAction = RemoteAction(
            Icon.createWithResource(this, if (playing) android.R.drawable.ic_media_pause else android.R.drawable.ic_media_play),
            if (playing) "暂停" else "播放",
            if (playing) "暂停播放" else "继续播放",
            playPauseIntent,
        )
        val nextAction = RemoteAction(
            Icon.createWithResource(this, android.R.drawable.ic_media_next),
            "下一集",
            "播放下一集",
            nextIntent,
        )
        val builder = PictureInPictureParams.Builder()
            .setAspectRatio(Rational(numerator, 1000))
            .setActions(listOf(playPauseAction, nextAction))
        videoStageRect?.takeIf { !it.isEmpty }?.let { rect ->
            builder.setSourceRectHint(
                android.graphics.Rect(
                    rect.left.roundToInt(),
                    rect.top.roundToInt(),
                    rect.right.roundToInt(),
                    rect.bottom.roundToInt(),
                ),
            )
        }
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.S) {
            builder.setAutoEnterEnabled(autoEnter)
            builder.setSeamlessResizeEnabled(true)
        }
        return builder.build()
    }

    private fun canUsePip(): Boolean =
        packageManager.hasSystemFeature(PackageManager.FEATURE_PICTURE_IN_PICTURE)

    private fun enterPipNow(): Boolean {
        if (!canUsePip() || isInPictureInPictureMode) return false
        return runCatching {
            enterPictureInPictureMode(buildPipParams(pipAspectRatio, autoEnter = false))
        }.getOrDefault(false)
    }

    private fun launchFloatingWindow(moveToBack: Boolean): Boolean {
        val activeMovieId = playbackSession.selection?.movieId?.takeIf { it.isNotBlank() } ?: floatingMovieId
        if (activeMovieId.isBlank() || !FloatingPlayerWindow.canDraw(this)) return false
        val shown = FloatingPlayerWindow.show(
            context = applicationContext,
            session = playbackSession,
            repository = repository,
            movieId = activeMovieId,
            title = floatingTitle,
            videoAspect = pipAspectRatio,
            accentColor = floatingAccentColor,
            onExpand = {
                val restoreIntent = Intent(applicationContext, MainActivity::class.java).apply {
                    addFlags(
                        Intent.FLAG_ACTIVITY_NEW_TASK or
                            Intent.FLAG_ACTIVITY_SINGLE_TOP or
                            Intent.FLAG_ACTIVITY_REORDER_TO_FRONT,
                    )
                    putExtra(ExtraReturnFromFloating, true)
                }
                applicationContext.startActivity(restoreIntent)
            },
        )
        if (shown && moveToBack) {
            suppressNextLeaveHint = true
            moveTaskToBack(true)
        }
        return shown
    }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        if (!pipReceiverRegistered) {
            val filter = IntentFilter().apply {
                addAction(ActionPipTogglePlay)
                addAction(ActionPipNext)
            }
            ContextCompat.registerReceiver(this, pipActionReceiver, filter, ContextCompat.RECEIVER_NOT_EXPORTED)
            pipReceiverRegistered = true
        }
        handleExternalOpenIntent(intent)
        enableEdgeToEdge(statusBarStyle = SystemBarStyle.dark(Color.Transparent.toArgb()), navigationBarStyle = SystemBarStyle.dark(Color.Transparent.toArgb()))
        setContent { MoyingApp() }
    }

    override fun onNewIntent(intent: Intent) {
        super.onNewIntent(intent)
        setIntent(intent)
        if (intent.getBooleanExtra(ExtraReturnFromFloating, false)) {
            openPlayerOnResume = true
        }
        handleExternalOpenIntent(intent)
    }

    private fun handleExternalOpenIntent(intent: Intent?) {
        val targetId = intent?.getStringExtra(ExtraOpenMovieId)?.takeIf { it.isNotBlank() }
        if (targetId != null) {
            pendingOpenMovieId = targetId
            return
        }
        if (intent?.action == Intent.ACTION_VIEW) {
            val uri = intent.data ?: return
            val scheme = uri.scheme?.lowercase().orEmpty()
            if (scheme !in setOf("content", "file", "http", "https")) return
            val displayName = resolveExternalUriTitle(uri)
            pendingExternalMediaUri = displayName to uri.toString()
        }
    }

    private fun resolveExternalUriTitle(uri: Uri): String {
        if (uri.scheme.equals("content", ignoreCase = true)) {
            runCatching {
                contentResolver.query(uri, arrayOf(OpenableColumns.DISPLAY_NAME), null, null, null)?.use { cursor ->
                    if (cursor.moveToFirst()) {
                        val name = cursor.getString(0)?.trim().orEmpty()
                        if (name.isNotBlank()) return name.substringBeforeLast('.')
                    }
                }
            }
        }
        val seg = uri.lastPathSegment?.substringAfterLast('/')?.substringBeforeLast('.')?.trim().orEmpty()
        return seg.ifBlank { "外部视频" }
    }

    override fun onUserLeaveHint() {
        super.onUserLeaveHint()
        if (suppressNextLeaveHint) {
            suppressNextLeaveHint = false
            return
        }
        if (!autoPipEnabled || !pipEligible || isInPictureInPictureMode || FloatingPlayerWindow.isShowing) return
        if (FloatingPlayerWindow.canDraw(this)) {
            launchFloatingWindow(moveToBack = false)
        } else if (canUsePip() && Build.VERSION.SDK_INT < Build.VERSION_CODES.S) {
            enterPipNow()
        }
    }

    override fun onPictureInPictureModeChanged(isInPictureInPictureMode: Boolean, newConfig: Configuration) {
        super.onPictureInPictureModeChanged(isInPictureInPictureMode, newConfig)
        inPipMode = isInPictureInPictureMode
    }

    override fun onKeyDown(keyCode: Int, event: KeyEvent?): Boolean {
        if (hardwareKeyPlaybackActive && !inPipMode && !FloatingPlayerWindow.isShowing) {
            when (keyCode) {
                KeyEvent.KEYCODE_SPACE, KeyEvent.KEYCODE_MEDIA_PLAY_PAUSE -> {
                    if (controller.playbackRequested) {
                        controller.pause()
                        playbackSession.saveProgress(repository)
                    } else {
                        controller.play()
                    }
                    return true
                }
                KeyEvent.KEYCODE_DPAD_LEFT, KeyEvent.KEYCODE_MEDIA_REWIND -> {
                    val duration = controller.getDuration()
                    if (duration > Playback.Start) {
                        controller.seek((controller.getPosition() - 10_000L).coerceIn(Playback.Start, duration))
                        playbackSession.saveProgress(repository)
                        return true
                    }
                }
                KeyEvent.KEYCODE_DPAD_RIGHT, KeyEvent.KEYCODE_MEDIA_FAST_FORWARD -> {
                    val duration = controller.getDuration()
                    if (duration > Playback.Start) {
                        controller.seek((controller.getPosition() + 10_000L).coerceIn(Playback.Start, duration))
                        playbackSession.saveProgress(repository)
                        return true
                    }
                }
            }
        }
        return super.onKeyDown(keyCode, event)
    }

    override fun onStart() {
        super.onStart()
        hostStarted = true
        suppressNextLeaveHint = false
        if (FloatingPlayerWindow.isShowing) {
            val activeMovieId = playbackSession.selection?.movieId?.takeIf { it.isNotBlank() } ?: floatingMovieId
            if (activeMovieId.isNotBlank()) {
                playbackSession.acquireHost(playbackOwner, activeMovieId)
            } else {
                playbackSession.setForeground(playbackOwner, true)
            }
            // 等主屏 SurfaceView 绑定接管后再移除悬浮小窗，避免旧 Surface 先解绑引起暂停与黑闪。
            returningFromFloating = true
            openPlayerOnResume = true
        } else {
            returningFromFloating = false
            playbackSession.setForeground(playbackOwner, true)
        }
        updateScreenAwake()
    }

    override fun onPause() {
        playbackSession.saveProgress(repository)
        super.onPause()
    }

    override fun onStop() {
        hostStarted = false
        WatchStatsStore.get(applicationContext).flushAsync()
        updateScreenAwake()
        playbackSession.saveProgress(repository)
        playbackSession.setForeground(playbackOwner, false)
        super.onStop()
    }

    override fun onDestroy() {
        hostStarted = false
        updateScreenAwake()
        if (pipReceiverRegistered) {
            runCatching { unregisterReceiver(pipActionReceiver) }
            pipReceiverRegistered = false
        }
        playbackSession.detachHost(playbackOwner)
        super.onDestroy()
    }

    private fun updateScreenAwake() {
        if (hostStarted && playbackKeepsScreenOn) window.addFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON)
        else window.clearFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON)
    }

    override fun onTrimMemory(level: Int) {
        super.onTrimMemory(level)
        catalogTrimRequested = true
        trimBackgroundMemory()
        PosterColorExtractor.trimMemory()
        PosterLoader.trimMemory(level)
        playbackSession.trimMemory(level)
    }

    override fun onLowMemory() {
        super.onLowMemory()
        catalogTrimRequested = true
        trimBackgroundMemory()
        PosterColorExtractor.trimMemory()
        PosterLoader.trimMemory(ComponentCallbacks2.TRIM_MEMORY_COMPLETE)
        playbackSession.trimMemory(ComponentCallbacks2.TRIM_MEMORY_COMPLETE)
    }

    @Composable
    private fun MoyingApp() {
        val configuration = LocalConfiguration.current
        val windowLayout = remember(configuration.screenWidthDp, configuration.screenHeightDp, configuration.smallestScreenWidthDp) {
            WindowLayout(configuration.screenWidthDp, configuration.screenHeightDp, configuration.smallestScreenWidthDp)
        }
        val appearance = rememberAppAppearance(applicationContext)
        val offlineCache = remember { OfflineCacheManager.get(applicationContext) }
        val collectionsStore = remember { LibraryCollectionsStore.get(applicationContext) }
        val watchStatsStore = remember { WatchStatsStore.get(applicationContext) }
        val recommendationFeedback = remember { RecommendationFeedbackStore.get(applicationContext) }
        val momentBookmarksStore = remember { MomentBookmarksStore.get(applicationContext) }
        val reducedMotion = rememberReducedMotion()
        val heroTransition = rememberHeroTransitionState()
        val density = LocalDensity.current
        val stageTopPx = maxOf(
            WindowInsets.statusBars.getTop(density),
            WindowInsets.displayCutout.getTop(density),
        ).toFloat()
        val estimatedVideoStageRect = remember(configuration.screenWidthDp, configuration.screenHeightDp, stageTopPx, density, windowLayout.useTabletSideRail) {
            val screenW = with(density) { configuration.screenWidthDp.dp.toPx() }
            val screenH = with(density) { configuration.screenHeightDp.dp.toPx() }
            if (windowLayout.useTabletSideRail) {
                val railStart = with(density) { (96.dp + Theme.Space.Large).toPx() }
                val contentW = (screenW - railStart - with(density) { Theme.Space.Medium.toPx() }).coerceAtLeast(1f)
                val paneW = contentW * Theme.Layout.PlayerSplitMainWeight /
                    (Theme.Layout.PlayerSplitMainWeight + Theme.Layout.PlayerSplitSideWeight)
                val stageH = (paneW / Theme.Size.VideoAspect).coerceAtMost((screenH - stageTopPx) * 0.68f)
                val stageW = stageH * Theme.Size.VideoAspect
                val left = railStart + (paneW - stageW) * 0.5f
                val top = stageTopPx + ((screenH - stageTopPx - stageH) * 0.42f).coerceAtLeast(0f)
                Rect(left, top, left + stageW, top + stageH)
            } else {
                val heightPx = screenW / Theme.Size.VideoAspect
                Rect(0f, stageTopPx, screenW, stageTopPx + heightPx)
            }
        }
        val systemDark = isSystemInDarkTheme()
        val dark = when (appearance.themeMode) {
            AppThemeMode.DARK -> true
            AppThemeMode.LIGHT -> false
            AppThemeMode.SYSTEM -> systemDark
        }
        val stylePack = appearance.stylePack
        val timeTheme = stylePack == AppStylePack.TIME
        val cinemaTheme = stylePack == AppStylePack.CINEMA
        val themeMinute = if (timeTheme) rememberLocalThemeMinute(this) else 0
        val scope = rememberCoroutineScope()
        val panels = rememberCapsulePanelState()
        val savedPanels = rememberSaveableStateHolder()
        val focusManager = LocalFocusManager.current
        val keyboard = LocalSoftwareKeyboardController.current
        var appearanceMessage by remember { mutableStateOf<String?>(null) }
        var backupStatus by remember { mutableStateOf<String?>(null) }
        var pendingRestoreBackup by remember { mutableStateOf<AppBackupSnapshot?>(null) }
        val toastHost = remember { ToastHostState() }
        val notificationPermissionLauncher = rememberLauncherForActivityResult(ActivityResultContracts.RequestPermission()) { granted ->
            if (!granted) toastHost.show("未授予通知权限，追剧更新将仅在应用内提醒")
        }
        LaunchedEffect(hostStarted, appearance.checkFavorites, appearance.seriesNotify) {
            if (hostStarted && appearance.checkFavorites && hasUnmeteredConnection()) {
                delay(2500L)
                repository.refreshFavorites(automatic = true)?.let { check ->
                    if (check.updated.isNotEmpty()) {
                        toastHost.show(check.message)
                        if (appearance.seriesNotify) {
                            val updatedMovies = check.updatedIds.mapNotNull { id ->
                                repository.favorites.firstOrNull { it.id == id } ?: repository.getMovie(id)
                            }
                            SeriesUpdateNotifier.notifyUpdates(
                                context = applicationContext,
                                updatedMovies = updatedMovies,
                                historyByMovieId = repository.history.associateBy { it.movieId },
                                highestEpisodeFor = repository.journal::highestEpisode,
                            )
                        }
                    }
                }
            }
        }
        val confirmDialogHost = remember { ConfirmDialogHostState() }
        var quickActionMovie by remember { mutableStateOf<Movie?>(null) }
        var details by remember { mutableStateOf<Movie?>(null) }
        var collectionPickerMovie by remember { mutableStateOf<Movie?>(null) }
        var collectionEditorState by remember { mutableStateOf<Pair<CustomCollection?, (String) -> Unit>?>(null) }
        var watchReportVisible by remember { mutableStateOf(false) }
        var lastBackPressAt by remember { mutableLongStateOf(0L) }
        val sleepTimer = rememberSaveable(saver = SleepTimerState.Saver) { SleepTimerState() }

        val imagePicker = rememberLauncherForActivityResult(ActivityResultContracts.OpenDocument()) { uri ->
            if (uri != null) {
                val previous = appearance.customImageUri
                appearance.setCustomImage(uri.toString())
                appearanceMessage = null
                if (previous.isNotBlank() && previous != uri.toString()) runCatching {
                    contentResolver.releasePersistableUriPermission(Uri.parse(previous), Intent.FLAG_GRANT_READ_URI_PERMISSION)
                }
            }
        }
        val backupExporter = rememberLauncherForActivityResult(ActivityResultContracts.CreateDocument("application/json")) { uri ->
            if (uri != null) {
                scope.launch {
                    val result = runCatching {
                        withContext(Dispatchers.IO) { AppBackupManager.exportToUri(applicationContext, repository, uri) }
                    }
                    result.onSuccess { summary ->
                        val msg = "已导出备份（${summary.describe()}）"
                        backupStatus = msg
                        toastHost.show("备份已导出")
                    }.onFailure { err ->
                        val msg = "导出失败：${err.message ?: "无法写入文件"}"
                        backupStatus = msg
                        toastHost.show(msg)
                    }
                }
            }
        }
        val backupImporter = rememberLauncherForActivityResult(ActivityResultContracts.OpenDocument()) { uri ->
            if (uri != null) {
                scope.launch {
                    val result = runCatching {
                        withContext(Dispatchers.IO) { AppBackupManager.readFromUri(applicationContext, uri) }
                    }
                    result.onSuccess { snapshot ->
                        pendingRestoreBackup = snapshot
                    }.onFailure { err ->
                        val msg = "读取备份失败：${err.message ?: "文件格式无效"}"
                        backupStatus = msg
                        toastHost.show(msg)
                    }
                }
            }
        }
        val pager = rememberPagerState(pageCount = { Theme.PagerMotion.PageCount })
        val pageNavigation = rememberScreenPagerState(pager)
        val needReport = watchReportVisible || pageNavigation.activePage == Theme.PagerMotion.HistoryPage
        val watchReport by produceState<WatchReport?>(null, needReport, if (needReport) watchStatsStore.revision else -1) {
            if (needReport) {
                value = withContext(Dispatchers.Default) { watchStatsStore.buildReport(repository = repository) }
            }
        }
        var playerReturnPage by rememberSaveable { mutableIntStateOf(Theme.PagerMotion.HomePage) }
        var playerReturnPanel by rememberSaveable { mutableStateOf<HomePanel?>(null) }
        var historyReturnIndex by rememberSaveable { mutableIntStateOf(0) }
        var historyReturnOffset by rememberSaveable { mutableIntStateOf(0) }
        var historyReturnOrder by remember { mutableStateOf<List<String>?>(null) }
        val screen = Theme.PagerMotion.PageNames[pageNavigation.targetPage]
        val playerActive = pageNavigation.activePage == Theme.PagerMotion.PlayerPage
        val playerSurfaceVisible = remember(pageNavigation) {
            derivedStateOf(structuralEqualityPolicy()) {
                val playerPage = Theme.PagerMotion.PlayerPage
                // 仅在播放页落位后或从播放页滑出前半程挂载 SurfaceView，避免切入播放页中途同步打洞重建画布拖慢平板滑页。
                if (!pageNavigation.navDragging && !pageNavigation.isTransitioning) {
                    pageNavigation.committedPage == playerPage
                } else {
                    pageNavigation.committedPage == playerPage &&
                        kotlin.math.abs(pageNavigation.position.value - playerPage) < .45f
                }
            }
        }
        LaunchedEffect(configuration.orientation, configuration.screenWidthDp) {
            pageNavigation.restorePosition()
        }
        val firstMovie = repository.fallbackMovie
        var movieId by rememberSaveable { mutableStateOf(playbackSession.selection?.movieId ?: repository.history.firstOrNull()?.movieId ?: "") }
        var offlineMode by rememberSaveable { mutableStateOf(false) }
        var offlineRouteId by rememberSaveable { mutableStateOf("") }
        var initialEpisode by rememberSaveable { mutableIntStateOf(repository.history.find { it.movieId == movieId }?.episode ?: Playback.FirstEpisode) }
        var initialRouteId by rememberSaveable { mutableStateOf(repository.history.find { it.movieId == movieId }?.routeId) }
        var initialPosition by rememberSaveable { mutableLongStateOf(repository.history.find { it.movieId == movieId }?.positionMillis ?: Playback.Start) }
        var playbackRequestId by rememberSaveable { mutableIntStateOf(0) }
        LaunchedEffect(windowLayout) {
            videoStageRect = null
            heroTransition.clearVideoStageBounds()
        }
        var immersive by remember { mutableStateOf(false) }
        var suppressAutoLandscape by remember { mutableStateOf(false) }
        var wasLandscape by remember { mutableStateOf(windowLayout.isLandscape) }
        val autoLandscapeFullscreen = !windowLayout.isTablet && windowLayout.isLandscape
        LaunchedEffect(windowLayout.isLandscape, windowLayout.isTablet) {
            if (!windowLayout.isLandscape) {
                suppressAutoLandscape = false
                if (!windowLayout.isTablet && wasLandscape) immersive = false
            }
            wasLandscape = windowLayout.isLandscape
        }
        val floatingActive = FloatingPlayerWindow.isShowing
        val rotation = rememberPlayerRotation(this@MainActivity, playerActive && !inPipMode && !floatingActive, windowLayout.isTablet)
        fun exitPlayerFullscreen() {
            immersive = false
            if (autoLandscapeFullscreen) suppressAutoLandscape = true
            rotation.exitFullscreen()
        }
        fun enterPlayerFullscreen() {
            suppressAutoLandscape = false
            immersive = true
            rotation.toggleFullscreen(false, controller.videoAspectRatio ?: Theme.Size.VideoAspect)
        }
        val overlayPermissionLauncher = rememberLauncherForActivityResult(ActivityResultContracts.StartActivityForResult()) {
            if (FloatingPlayerWindow.canDraw(this@MainActivity)) {
                exitPlayerFullscreen()
                if (!launchFloatingWindow(moveToBack = true)) {
                    toastHost.show("当前暂无可小窗播放的视频")
                }
            } else if (canUsePip()) {
                toastHost.show("未开启悬浮窗权限，已改用系统画中画")
                enterPipNow()
            } else {
                toastHost.show("未开启悬浮窗权限，无法打开小窗")
            }
        }
        fun openSmallWindow() {
            if (FloatingPlayerWindow.canDraw(this@MainActivity)) {
                exitPlayerFullscreen()
                if (!launchFloatingWindow(moveToBack = true) && canUsePip()) {
                    enterPipNow()
                }
            } else {
                suppressNextLeaveHint = true
                toastHost.show("请开启「显示在其他应用上层」以使用可调大小和滑块的小窗")
                val intent = Intent(Settings.ACTION_MANAGE_OVERLAY_PERMISSION, Uri.parse("package:$packageName"))
                runCatching { overlayPermissionLauncher.launch(intent) }.onFailure {
                    suppressNextLeaveHint = false
                    if (canUsePip()) enterPipNow()
                }
            }
        }
        val fullscreen = playerActive && (immersive || inPipMode || (autoLandscapeFullscreen && !suppressAutoLandscape))
        val movie = (if (offlineMode) offlineCache.movieFor(movieId) else null) ?: repository.getMovie(movieId) ?: firstMovie

        // 动态影院主题：从当前观看（或最近观看）影片海报提取低开销氛围主色。
        val seedPoster = movie?.poster?.takeIf { it.isNotBlank() }
            ?: repository.history.firstOrNull()?.let { repository.getMovie(it.movieId)?.poster }.orEmpty()
        var cinemaSeed by remember(seedPoster) { mutableStateOf(PosterColorExtractor.peek(seedPoster)) }
        LaunchedEffect(cinemaTheme, seedPoster) {
            if (cinemaTheme && seedPoster.isNotBlank()) {
                cinemaSeed = PosterColorExtractor.extract(applicationContext, seedPoster)
            }
        }
        SideEffect {
            Theme.applyAppearance(
                dark = dark,
                stylePack = stylePack,
                minuteOfDay = themeMinute,
                cinemaSeed = cinemaSeed,
                sliderSkin = appearance.effectiveSliderSkin,
                iconPack = appearance.effectiveIconPack,
            )
        }
        CompositionLocalProvider(LocalReducedMotion provides reducedMotion) {
            Theme.AnimatePaletteTransitions()
        }

        val background = appearance.background
        val windowColor = if (fullscreen || inPipMode) Theme.Colors.Black else Theme.Colors.Background
        val homeState = rememberHomeState(repository)
        LaunchedEffect(homeState) {
            snapshotFlow {
                if (homeState.loading || homeState.crossSourceRunning || homeState.catalogLoading || repository.catalogBusy) null
                else Triple(homeState.catalogKey, homeState.loadedPage, catalogTrimRequested)
            }.collect { settled ->
                if (settled == null) return@collect
                repository.compactCatalog(catalogTrimRequested) {
                    homeState.movies.mapTo(hashSetOf(movieId)) { it.id }.apply {
                        homeState.feed.extras.mapTo(this) { it.id }
                        homeState.crossSourceGroups.forEach { group -> group.matches.mapTo(this) { it.movie.id } }
                        quickActionMovie?.let { add(it.id) }
                        details?.let { add(it.id) }
                        playbackSession.selection?.let { add(it.movieId) }
                    }
                }
                catalogTrimRequested = false
            }
        }
        val historyGridState = rememberLazyGridState()
        val favoritesGridState = rememberLazyGridState()
        val offlineGridState = rememberLazyGridState()
        val libraryPager = rememberPagerState { LibrarySection.entries.size }
        val libraryGrid = when (LibrarySection.entries[libraryPager.currentPage]) {
            LibrarySection.HISTORY -> historyGridState
            LibrarySection.FAVORITES -> favoritesGridState
            LibrarySection.OFFLINE -> offlineGridState
        }
        val scrollNavigation = rememberScrollNavigationState(!fullscreen && !inPipMode, screen)
        val glassLight = rememberGlassLight(
            followTilt = appearance.glassFollowsTilt && !fullscreen && !inPipMode && Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU,
            fixedAngle = appearance.glassLightAngle,
        ) {
            scrollNavigation.isMoving || homeState.gridState.isScrollInProgress ||
                libraryGrid.isScrollInProgress || pageNavigation.isTransitioning
        }
        val navigationGlassEnabled = appearance.navigationGlassEnabled
        val navBarBottom = WindowInsets.navigationBars.asPaddingValues().calculateBottomPadding()
        val navigationContentPadding = Theme.Size.NavHeight + Theme.Space.Large + Theme.NavGlass.TetherUp + navBarBottom
        val showTabletRail = windowLayout.useTabletSideRail && !fullscreen && !inPipMode
        val pageBottomPadding = if (showTabletRail) navBarBottom + Theme.Space.Large else navigationContentPadding
        // 平板端平时免录整屏 PageBackdrop 省带宽；开启底栏玻璃或展开顶栏浮层面板时启用，确保面板变形实时折射首页海报。
        val pageBackdrop = rememberPageBackdrop(
            enabled = !fullscreen && !inPipMode && ((navigationGlassEnabled && !showTabletRail) || panels.presented != null),
            page = screen,
            shareRenderedPage = pageNavigation.activePage != Theme.PagerMotion.PlayerPage,
        )
        val ambientBackdrop = rememberAmbientBackdrop()
        val solidFlatBackground = background == AppBackgroundStyle.SOLID && !timeTheme && !cinemaTheme && stylePack.ambientMotif == AmbientMotif.NONE
        SideEffect { ambientBackdrop.flatSolid = solidFlatBackground }
        val interactionHaptics = rememberInteractionHaptics()
        val updateController = remember(applicationContext) {
            AppUpdateController(applicationContext, scope, toastHost::show)
        }
        LaunchedEffect(applicationContext) {
            withContext(Dispatchers.IO) { AppUpdateManager.cleanupStaleApks(applicationContext) }
            delay(3_500L)
            updateController.checkOnStartup()
        }
        PlaybackWindowBridge(
            controller = controller,
            playerActive = playerActive,
            autoPipOnLeave = appearance.autoPipOnLeave,
            floatingActive = floatingActive,
            panelsActive = panels.active != null,
            movieId = movie?.id.orEmpty(),
            movieTitle = movie?.title.orEmpty(),
            accentArgb = Theme.Colors.Accent.toArgb(),
            onSync = { keepAwake, wantAutoPip, aspect, mId, mTitle, accent, hwKeys ->
                playbackKeepsScreenOn = keepAwake
                updateScreenAwake()
                autoPipEnabled = appearance.autoPipOnLeave
                pipEligible = wantAutoPip
                pipAspectRatio = aspect
                floatingMovieId = mId
                floatingTitle = mTitle
                floatingAccentColor = accent
                hardwareKeyPlaybackActive = hwKeys
                if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.S && canUsePip()) {
                    // 已授权悬浮窗权限时交由 onUserLeaveHint 启动自绘悬浮小窗，关闭系统自动画中画避免双小窗。
                    val systemAutoEnter = wantAutoPip && !FloatingPlayerWindow.canDraw(this@MainActivity)
                    runCatching { setPictureInPictureParams(buildPipParams(aspect, autoEnter = systemAutoEnter)) }
                }
            },
        )
        LaunchedEffect(playerActive) {
            if (!playerActive) {
                immersive = false
                suppressAutoLandscape = false
            }
        }
        SleepTimerTicker(sleepTimer) {
            controller.pause()
            playbackSession.saveProgress(repository)
            toastHost.show("定时关闭已到达，已暂停播放")
        }

        fun selectSleepTimer(minutes: Int?) {
            sleepTimer.select(minutes)
            toastHost.show(
                when (minutes) {
                    null -> "已关闭定时停止"
                    0 -> "已设定：播完本集自动暂停"
                    else -> "已设定：${minutes} 分钟后自动暂停"
                },
            )
        }

        fun rememberPlayerOrigin() {
            val origin = pageNavigation.committedPage
            if (origin == Theme.PagerMotion.PlayerPage) return
            playerReturnPage = origin
            playerReturnPanel = panels.active
            if (origin == Theme.PagerMotion.HistoryPage) {
                if (historyReturnOrder == null) historyReturnOrder = repository.history.map { it.movieId }
                historyReturnIndex = historyGridState.firstVisibleItemIndex
                historyReturnOffset = historyGridState.firstVisibleItemScrollOffset
            }
        }
        fun dismissRecommendation(movie: Movie) {
            val before = homeState.feed.result
            val undo = recommendationFeedback.markNotInterested(movie)
            if (undo == null) toastHost.show("已设为不感兴趣")
            else toastHost.showUndo("已减少此类推荐") {
                undo()
                homeState.feed.restoreOrder(before, recommendationFeedback.snapshot)
            }
        }
        fun openMovie(selected: Movie, history: WatchHistory?) {
            rememberPlayerOrigin()
            panels.dismiss()
            focusManager.clearFocus()
            keyboard?.hide()
            if (!playerActive || movieId != selected.id) playbackRequestId++
            offlineMode = false
            movieId = selected.id
            initialEpisode = history?.episode ?: Playback.FirstEpisode
            initialRouteId = history?.routeId
            initialPosition = history?.positionMillis ?: Playback.Start
            val heroFallback = estimatedVideoStageRect
            val heroStageRadius = if (windowLayout.useTabletSideRail) 20.dp else 0.dp
            val launchedHero = !playerActive && heroTransition.launchOpen(selected, heroFallback, reducedMotion, targetCornerRadius = heroStageRadius)
            if (launchedHero) pageNavigation.showListPage(Theme.PagerMotion.PlayerPage)
            else pageNavigation.navigateTo(Theme.PagerMotion.PlayerPage)
        }

        fun openOfflineEpisode(targetMovieId: String, targetRouteId: String, targetEpisode: Int) {
            rememberPlayerOrigin()
            val record = repository.history.find { it.movieId == targetMovieId && it.episode == targetEpisode &&
                (it.routeId == null || it.routeId == targetRouteId) }
            panels.dismiss()
            focusManager.clearFocus()
            keyboard?.hide()
            if (!playerActive || movieId != targetMovieId) playbackRequestId++
            offlineMode = true
            offlineRouteId = targetRouteId
            initialRouteId = targetRouteId
            movieId = targetMovieId
            initialEpisode = targetEpisode
            initialPosition = record?.positionMillis ?: Playback.Start
            pageNavigation.navigateTo(Theme.PagerMotion.PlayerPage)
        }

        fun preparePlayerPage() {
            rememberPlayerOrigin()
            val target = resolvePlaybackPageTarget(
                PlaybackPageRequest(movieId, offlineMode, offlineRouteId, initialEpisode, initialPosition, initialRouteId),
                playbackSession.selection, controller.getPosition(), repository.history,
                repository::getMovie, offlineCache::movieFor, offlineCache::routesFor, repository.fallbackMovie,
            ) ?: return
            // 仅在影片或离线线路实际变更时才重置播放页组合键，保留 HorizontalPager 预组合好的 PlayerScreen，切入零重建卡顿。
            if (movieId != target.movie.id || offlineMode != target.offline ||
                (target.offline && offlineRouteId != target.offlineRouteId)) playbackRequestId++
            offlineMode = target.offline
            offlineRouteId = target.offlineRouteId.orEmpty()
            movieId = target.movie.id
            initialEpisode = target.episode
            initialRouteId = target.routeId
            initialPosition = target.positionMillis
        }

        fun navigateToPage(index: Int) {
            // 再次点击当前底栏页签：平滑滚回顶部；首页已在顶部则直接刷新片单。
            if (pageNavigation.activePage == index) {
                when (index) {
                    Theme.PagerMotion.HomePage -> {
                        if (homeState.gridState.firstVisibleItemIndex > 0 || homeState.gridState.firstVisibleItemScrollOffset > 0) {
                            scope.launch { homeState.gridState.animateScrollToItem(0) }
                        } else {
                            homeState.refresh()
                        }
                    }
                    Theme.PagerMotion.HistoryPage -> {
                        if (libraryGrid.firstVisibleItemIndex > 0 || libraryGrid.firstVisibleItemScrollOffset > 0) {
                            scope.launch { libraryGrid.animateScrollToItem(0) }
                        }
                    }
                }
                return
            }
            val currentOrigin = pageNavigation.targetPage
            if (index == Theme.PagerMotion.PlayerPage) {
                preparePlayerPage()
                pageNavigation.navigateTo(index)
            } else {
                historyReturnOrder = null
                // 与播放页相邻的切出（播放→首页 / 播放→片库）走连续滑动；首页↔片库跨页直达跳过中间播放页。
                if (kotlin.math.abs(index - currentOrigin) == 1) {
                    pageNavigation.navigateTo(index)
                } else {
                    pageNavigation.showListPage(index)
                }
            }
        }

        LaunchedEffect(openPlayerOnResume) {
            if (openPlayerOnResume) {
                openPlayerOnResume = false
                if (pageNavigation.committedPage != Theme.PagerMotion.PlayerPage) {
                    preparePlayerPage()
                    pageNavigation.showListPage(Theme.PagerMotion.PlayerPage)
                }
            }
        }
        LaunchedEffect(pendingOpenMovieId) {
            val targetId = pendingOpenMovieId ?: return@LaunchedEffect
            pendingOpenMovieId = null
            val targetMovie = repository.getMovie(targetId)
                ?: repository.favorites.firstOrNull { it.id == targetId }
                ?: offlineCache.movieFor(targetId)
            if (targetMovie != null) {
                val rec = repository.history.firstOrNull { it.movieId == targetMovie.id }
                openMovie(targetMovie, rec)
            }
        }
        LaunchedEffect(pendingExternalMediaUri) {
            val (extTitle, extUri) = pendingExternalMediaUri ?: return@LaunchedEffect
            pendingExternalMediaUri = null
            val added = repository.addExternalMediaUri(extTitle, extUri)
            if (added != null) {
                openMovie(added, repository.history.firstOrNull { it.movieId == added.id })
                toastHost.show("已打开「${added.title}」")
            } else {
                toastHost.show("暂不支持打开该视频地址")
            }
        }
        LaunchedEffect(inPipMode, controller.playbackRequested) {
            if (inPipMode) refreshPipActionParams()
        }
        LaunchedEffect(pipNextSignal) {
            if (pipNextSignal <= 0) return@LaunchedEffect
            val sel = playbackSession.selection ?: return@LaunchedEffect
            val routes = repository.getPlaybackRoutes(sel.movieId)
            val currentRoute = routes.firstOrNull { it.id == sel.routeId } ?: routes.firstOrNull() ?: return@LaunchedEffect
            val idx = currentRoute.episodes.indexOfFirst { it.number == sel.episode }
            val next = currentRoute.episodes.drop((idx + 1).coerceAtLeast(0))
                .firstOrNull { it.url.isNotBlank() && it.resolver == null } ?: return@LaunchedEffect
            playbackSession.saveProgress(repository)
            val targetMovie = repository.getMovie(sel.movieId) ?: return@LaunchedEffect
            openMovie(
                targetMovie,
                WatchHistory(targetMovie.id, next.number, Playback.Start, targetMovie.durationMillis, System.currentTimeMillis(), routeId = currentRoute.id),
            )
        }
        LaunchedEffect(returningFromFloating, controller.mainSurfaceAttached, controller.hasRenderedVideoFrame, controller.errorMessage) {
            if (!returningFromFloating) return@LaunchedEffect
            if (controller.mainSurfaceAttached && (controller.hasRenderedVideoFrame || controller.errorMessage != null)) {
                FloatingPlayerWindow.dismiss(keepPlayback = true)
                returningFromFloating = false
            } else {
                delay(320L)
                if (returningFromFloating) {
                    FloatingPlayerWindow.dismiss(keepPlayback = true)
                    returningFromFloating = false
                }
            }
        }

        SideEffect {
            updateWindowBackground(windowColor.toArgb())
            val portraitBlackStageTop = playerActive && !fullscreen && !(windowLayout.isLargeScreen && windowLayout.isLandscape)
            val insetsController = WindowCompat.getInsetsController(window, window.decorView)
            insetsController.isAppearanceLightStatusBars = !dark && !fullscreen && !inPipMode && !portraitBlackStageTop
            insetsController.isAppearanceLightNavigationBars = !dark && !fullscreen && !inPipMode
            insetsController.systemBarsBehavior = WindowInsetsControllerCompat.BEHAVIOR_SHOW_TRANSIENT_BARS_BY_SWIPE
            if (fullscreen || inPipMode) insetsController.hide(WindowInsetsCompat.Type.systemBars()) else insetsController.show(WindowInsetsCompat.Type.systemBars())
        }

        fun leavePlayerPage() {
            movie?.let {
                heroTransition.launchClose(
                    it,
                    reducedMotion,
                    sourceCornerRadius = if (windowLayout.useTabletSideRail) 20.dp else 0.dp,
                )
            }
            if (playerReturnPage == Theme.PagerMotion.HistoryPage) {
                historyGridState.requestScrollToItem(historyReturnIndex, historyReturnOffset)
            }
            pageNavigation.showListPage(playerReturnPage)
            playerReturnPanel?.let(panels::open)
            playerReturnPanel = null
        }

        // 首页返回二次确认防误退，其余页面正常返回上一级。
        BackHandler(enabled = !inPipMode) {
            if (fullscreen) {
                exitPlayerFullscreen()
            } else if (pageNavigation.committedPage == Theme.PagerMotion.PlayerPage || pager.targetPage == Theme.PagerMotion.PlayerPage) {
                leavePlayerPage()
            } else if (pageNavigation.isTransitioning || screen != "首页") {
                historyReturnOrder = null
                pageNavigation.showListPage(Theme.PagerMotion.HomePage)
            } else if (homeState.query.isNotBlank()) {
                homeState.setQuery("")
            } else {
                val now = SystemClock.uptimeMillis()
                if (now - lastBackPressAt <= 2_000L) {
                    finish()
                } else {
                    lastBackPressAt = now
                    toastHost.show("再按一次退出墨映")
                }
            }
        }

        CompositionLocalProvider(LocalPageBackdrop provides pageBackdrop,
            LocalAmbientBackdrop provides ambientBackdrop,
            LocalPhotoWallpaper provides (background == AppBackgroundStyle.CUSTOM || background == AppBackgroundStyle.BUILT_IN),
            LocalGlassTuning provides appearance.glassTuningState,
            LocalGlassLight provides glassLight,
            LocalWindowLayout provides windowLayout,
            LocalInteractionHaptics provides interactionHaptics,
            LocalReducedMotion provides reducedMotion,
            LocalGlassFeatures provides appearance.glassFeatures,
            LocalGlassPerformanceMode provides appearance.glassFeatures.lowPower,
            LocalConfirmDialogHost provides confirmDialogHost) {
        Box(Modifier.fillMaxSize().background(windowColor)) {
            PageBackdropHost(pageBackdrop, Modifier.fillMaxSize().nestedScroll(scrollNavigation.connection)
                .then(if (panels.active != null) Modifier.clearAndSetSemantics { } else Modifier)) {
                val modalOccludingBackground = panels.active != null || details != null || watchReportVisible ||
                    collectionPickerMovie != null || collectionEditorState != null
                AmbientBackdropHost(ambientBackdrop, Modifier.fillMaxSize()) {
                    AppBackground(
                        style = background,
                        customImageUri = appearance.customImageUri,
                        modifier = Modifier.fillMaxSize(),
                        builtInWallpaper = appearance.builtInWallpaper,
                        timeGradient = timeTheme,
                        cinemaGlow = cinemaTheme,
                        wallpaperSoftness = appearance.wallpaperSoftness,
                        ambientMotif = stylePack.ambientMotif,
                        animateAmbient = !fullscreen && !inPipMode && !modalOccludingBackground &&
                            pageNavigation.activePage != Theme.PagerMotion.PlayerPage,
                    )
                }
                val railContentInset = if (showTabletRail) {
                    Modifier.windowInsetsPadding(WindowInsets.safeDrawing.only(WindowInsetsSides.Start + WindowInsetsSides.End))
                        .padding(start = 96.dp)
                } else Modifier
                val landscapeSideInset = if (!showTabletRail && !fullscreen && !inPipMode && windowLayout.isLandscape) {
                    Modifier.windowInsetsPadding(WindowInsets.safeDrawing.only(WindowInsetsSides.Horizontal))
                } else Modifier
                HorizontalPager(
                    state = pager,
                    modifier = Modifier.fillMaxSize().then(railContentInset),
                    beyondViewportPageCount = Theme.PagerMotion.AdjacentPages,
                    userScrollEnabled = false,
                    // 主页切换由导航栏控制。禁用手滑本身并不会关闭 Pager 的嵌套预滚动。
                    pageNestedScrollConnection = NavigationOnlyPageConnection,
                    key = { Theme.PagerMotion.PageNames[it] },
                ) { index ->
                    when (index) {
                        Theme.PagerMotion.HomePage -> Box(Modifier.fillMaxSize().statusBarsPadding().then(landscapeSideInset)) {
                            CompositionLocalProvider(
                                LocalGlassTuning provides appearance.glassTuningState(GlassArea.CONTINUE),
                                LocalPageActive provides (pageNavigation.activePage == index && panels.active == null && quickActionMovie == null && details == null && collectionPickerMovie == null && collectionEditorState == null && !watchReportVisible),
                            ) {
                                HomeScreen(repository, homeState, ::openMovie, panels,
                                    cinemaHome = appearance.cinemaHome,
                                    onDetails = { details = it },
                                    recommendationFeedback = recommendationFeedback,
                                    posterGlass = appearance.glassTuningState(GlassArea.POSTER),
                                    panelGlass = appearance.glassTuningState(GlassArea.PANELS),
                                    bottomPadding = pageBottomPadding + Theme.Space.Section,
                                    heroState = heroTransition,
                                    onQuickActionMovie = { quickActionMovie = it })
                            }
                        }
                        Theme.PagerMotion.HistoryPage -> Box(Modifier.fillMaxSize().statusBarsPadding().then(landscapeSideInset)) {
                            CompositionLocalProvider(LocalGlassTuning provides appearance.glassTuningState(GlassArea.HISTORY)) {
                                HistoryScreen(
                                    repository = repository,
                                    onOpenMovie = ::openMovie,
                                    bottomPadding = pageBottomPadding + Theme.Space.Page,
                                    listState = historyGridState,
                                    sectionPager = libraryPager,
                                    favoritesGridState = favoritesGridState,
                                    offlineGridState = offlineGridState,
                                    returnOrder = historyReturnOrder,
                                    offlineCache = offlineCache,
                                    onOpenOfflineEpisode = ::openOfflineEpisode,
                                    heroState = heroTransition,
                                    switcherGlassEnabled = navigationGlassEnabled,
                                    switcherGlassTuning = appearance.glassTuningState(GlassArea.NAVIGATION),
                                    cacheGlassTuning = appearance.glassTuningState(GlassArea.CACHE),
                                    onHistoryDeleted = playbackSession::suppressHistoryForDeleted,
                                    collectionsStore = collectionsStore,
                                    watchReport = watchReport,
                                    onOpenWatchReport = { watchReportVisible = true },
                                    onManageMovieCollections = { collectionPickerMovie = it },
                                    onEditCollection = { editing, onCreated -> collectionEditorState = editing to onCreated },
                                    onOpenSettings = { panels.open(HomePanel.APPEARANCE) },
                                    onNotice = toastHost::show,
                                    onUndoNotice = toastHost::showUndo,
                                )
                            }
                        }
                        Theme.PagerMotion.PlayerPage -> movie?.let { selected ->
                            key(selected.id, playbackRequestId) {
                              CompositionLocalProvider(
                                  LocalGlassTuning provides appearance.glassTuningState(GlassArea.PLAYER),
                                  LocalPageActive provides (playerActive && !inPipMode),
                              ) {
                                PlayerScreen(
                                    movie = selected,
                                    initialHistory = WatchHistory(selected.id, initialEpisode, initialPosition, selected.durationMillis, System.currentTimeMillis(), routeId = initialRouteId),
                                    repository = repository,
                                    controller = controller,
                                    fullscreen = fullscreen,
                                    onFullscreen = {
                                        if (fullscreen) exitPlayerFullscreen() else enterPlayerFullscreen()
                                    },
                                    playbackSession = playbackSession,
                                    playbackOwner = playbackOwner,
                                    onSwitchMovie = { target, history -> openMovie(target, history) },
                                    bottomPadding = pageBottomPadding,
                                    active = playerActive,
                                    surfaceVisible = playerSurfaceVisible.value && (!floatingActive || returningFromFloating),
                                    routesOverride = if (offlineMode) {
                                        offlineCache.routesFor(selected.id).sortedBy { if (it.id == offlineRouteId) 0 else 1 }
                                    } else null,
                                    isFavorite = repository.isFavorite(selected.id),
                                    onToggleFavorite = if (repository.getPlaybackRoutes(selected.id).isNotEmpty() || selected.id.startsWith("xbpq:")) {
                                        { repository.setFavorite(repository.getMovie(selected.id) ?: selected, !repository.isFavorite(selected.id)) }
                                    } else null,
                                    onManageCollections = if (repository.getPlaybackRoutes(selected.id).isNotEmpty() || selected.id.startsWith("xbpq:")) {
                                        { collectionPickerMovie = repository.getMovie(selected.id) ?: selected }
                                    } else null,
                                    appearance = appearance,
                                    pipMode = inPipMode,
                                    onEnterPip = ::openSmallWindow,
                                    sleepTimerMinutes = sleepTimer.minutes,
                                    sleepTimerLabel = sleepTimer.label,
                                    onSelectSleepTimer = ::selectSleepTimer,
                                    onEpisodeCompletedForTimer = sleepTimer::clear,
                                    onVideoStageBounds = { bounds ->
                                        videoStageRect = bounds
                                        heroTransition.updateVideoStageBounds(bounds)
                                    },
                                    heroOpeningActive = heroTransition.isOpeningMovie(selected.id),
                                    onBack = ::leavePlayerPage,
                                )
                              }
                            }
                        }
                    }
                }
                if (!fullscreen && !inPipMode && !showTabletRail) {
                    BottomNavigationScrim(dark, Modifier.align(Alignment.BottomCenter).fillMaxWidth())
                }
            }
            if (!fullscreen && !inPipMode) {
                HeroPosterOverlay(heroTransition, Modifier.matchParentSize())
            }
            val isPlayingBackground = controller.isPlaying && !playerActive
            if (showTabletRail) {
                Box(
                    Modifier.align(Alignment.CenterStart)
                        .windowInsetsPadding(WindowInsets.safeDrawing.only(WindowInsetsSides.Start + WindowInsetsSides.Vertical))
                        .padding(start = Theme.Space.Medium)
                        .then(if (panels.active != null) Modifier.clearAndSetSemantics { } else Modifier),
                ) {
                    CompositionLocalProvider(LocalGlassTuning provides appearance.glassTuningState(GlassArea.NAVIGATION)) {
                        TabletNavigationRail(
                            selected = screen,
                            onNavigate = { destination ->
                                navigateToPage(Theme.PagerMotion.PageNames.indexOf(destination).coerceAtLeast(Theme.PagerMotion.HomePage))
                            },
                            linkedPosition = pageNavigation.position,
                            onPagerDragStart = pageNavigation::beginDrag,
                            onPagerDragPosition = pageNavigation::dragTo,
                            onPagerDragEnd = { target, velocity ->
                                if (target == Theme.PagerMotion.PlayerPage) preparePlayerPage()
                                else if (target != pageNavigation.committedPage) historyReturnOrder = null
                                pageNavigation.finishDrag(target, velocity)
                            },
                            onPagerDragCancel = pageNavigation::cancelDrag,
                            isPlayingBackground = isPlayingBackground,
                            onBrandClick = { navigateToPage(Theme.PagerMotion.HomePage) },
                            onOpenSearch = { panels.open(HomePanel.SEARCH) },
                            onOpenSettings = { panels.open(HomePanel.APPEARANCE) },
                        )
                    }
                }
            }
            val imeVisible = WindowInsets.ime.getBottom(LocalDensity.current) > 0
            if (!fullscreen && !inPipMode && !showTabletRail && !imeVisible) Box(Modifier.align(Alignment.BottomCenter).then(if (panels.active != null) Modifier.clearAndSetSemantics { } else Modifier)) {
                CompositionLocalProvider(LocalGlassTuning provides appearance.glassTuningState(GlassArea.NAVIGATION)) {
                    BottomNavigation(screen, onNavigate = { destination ->
                        navigateToPage(Theme.PagerMotion.PageNames.indexOf(destination).coerceAtLeast(Theme.PagerMotion.HomePage))
                    }, scrollState = scrollNavigation,
                        linkedPosition = pageNavigation.position,
                        onPagerDragStart = pageNavigation::beginDrag,
                        onPagerDragPosition = pageNavigation::dragTo,
                        onPagerDragEnd = { target, velocity ->
                            if (target == Theme.PagerMotion.PlayerPage) preparePlayerPage()
                            else if (target != pageNavigation.committedPage) historyReturnOrder = null
                            pageNavigation.finishDrag(target, velocity)
                        },
                        onPagerDragCancel = pageNavigation::cancelDrag,
                        glassEnabled = navigationGlassEnabled,
                        pageScrollState = if (panels.active == null) {
                            when (pageNavigation.committedPage) {
                                Theme.PagerMotion.HomePage -> homeState.gridState
                                Theme.PagerMotion.HistoryPage -> libraryGrid
                                else -> null
                            }
                        } else {
                            null
                        },
                        isPlayingBackground = isPlayingBackground,
                    )
                }
            }
            if (!fullscreen && !inPipMode) {
                val dismissPanel = {
                    val panel = panels.active
                    panel?.let { savedPanels.removeState(it.name) }
                    panels.dismiss()
                    if (panel == HomePanel.SEARCH || panel == HomePanel.SOURCES) {
                        focusManager.clearFocus()
                        keyboard?.hide()
                    }
                }
                val currentSourceLabel = repository.sources.find { it.id == homeState.sourceId }?.name ?: "片源"
                val currentSourceStatusColor = when {
                    homeState.loadError != null -> Theme.Colors.Danger
                    homeState.loading -> Theme.Colors.Warning
                    homeState.movies.isNotEmpty() -> Theme.Colors.Success
                    else -> Theme.Colors.Muted
                }
                CompositionLocalProvider(LocalGlassTuning provides appearance.glassTuningState(GlassArea.PANELS)) {
                  CapsulePanelHost(
                      panels,
                      savedPanels,
                      onDismiss = dismissPanel,
                      sourceLabel = currentSourceLabel,
                      sourceStatusColor = currentSourceStatusColor,
                  ) { panel, ready ->
                    when (panel) {
                        HomePanel.SOURCES -> SourceImportPanel(repository, homeState, appearance, ::openMovie, onDismiss = dismissPanel)
                        HomePanel.SEARCH -> SearchPanelContent(
                            state = homeState,
                            ready = ready,
                            onDismiss = dismissPanel,
                            onSearchOtherSources = if (repository.sources.any { it.id != homeState.sourceId }) {
                                { homeState.searchOtherSources(repository) }
                            } else null,
                            repository = repository,
                            onOpenLocalMovie = ::openMovie,
                        )
                        HomePanel.APPEARANCE -> AppearancePanelContent(
                            appearance = appearance,
                            message = appearanceMessage,
                            ready = ready,
                            onDismiss = dismissPanel,
                            onChooseImage = {
                                suppressNextLeaveHint = true
                                imagePicker.launch(arrayOf("image/*"))
                            },
                            onExportBackup = {
                                suppressNextLeaveHint = true
                                backupExporter.launch(AppBackupManager.suggestedFilename())
                            },
                            onImportBackup = {
                                suppressNextLeaveHint = true
                                backupImporter.launch(arrayOf("application/json", "text/plain", "*/*"))
                            },
                            backupStatus = backupStatus,
                            updateController = updateController,
                            onRequestNotificationPermission = {
                                if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU &&
                                    !SeriesUpdateNotifier.hasPermission(applicationContext)
                                ) {
                                    notificationPermissionLauncher.launch(Manifest.permission.POST_NOTIFICATIONS)
                                }
                            },
                            onClearNotInterested = {
                                recommendationFeedback.clearAll()
                                toastHost.show("已清空「不感兴趣」列表")
                            },
                            notInterestedCount = recommendationFeedback.snapshot.dismissedCount,
                            onReset = {
                                appearance.chooseCinemaHome(true)
                                appearance.setThemeMode(AppThemeMode.DARK)
                                appearance.setStylePack(AppStylePack.ORIGINAL)
                                appearance.setSliderSkin(SliderSkin.FOLLOW_THEME)
                                appearance.setIconPack(IconPack.FOLLOW_THEME)
                                appearance.setNavigationGlassEnabled(true)
                                appearance.chooseGlassQuality(GlassQuality.ULTRA)
                                appearance.saveCustomGlass(GlassFeatures())
                                appearance.setWallpaperSoftness(0f)
                                appearance.resetAllGlassTuning()
                                appearance.clearCustomImage()
                                appearance.setBackground(AppBackgroundStyle.SOLID)
                                appearanceMessage = "已恢复默认外观设置"
                            },
                        )
                    }
                  }
                }
            }
            LaunchedEffect(panels.active, pageNavigation.committedPage) {
                if (panels.active != null || pageNavigation.committedPage != Theme.PagerMotion.HomePage) {
                    quickActionMovie = null
                }
            }
            MovieQuickActionOverlay(
                quickActionMovie = quickActionMovie,
                fullscreen = fullscreen,
                inPipMode = inPipMode,
                reducedMotion = reducedMotion,
                appearance = appearance,
                repository = repository,
                homeState = homeState,
                onDismiss = { quickActionMovie = null },
                onPlay = { target -> openMovie(target, repository.history.find { it.movieId == target.id }) },
                onDetails = { target -> details = target },
                onManageCollections = { target -> collectionPickerMovie = target },
                onNotInterested = if (homeState.catalogKey.isRecommendation) ::dismissRecommendation else null,
                modifier = Modifier.matchParentSize(),
            )
            details?.takeIf { !inPipMode && !fullscreen }?.let { selected ->
                FilmDetails(
                    first = selected,
                    repository = repository,
                    state = homeState,
                    hero = heroTransition,
                    dismiss = { details = null },
                    play = { film ->
                        details = null
                        openMovie(film, repository.history.find { it.movieId == film.id })
                    },
                    onManageCollections = { film -> collectionPickerMovie = film },
                    onNotInterested = ::dismissRecommendation,
                    feedback = recommendationFeedback.snapshot,
                )
            }
            LibraryCollectionPickerOverlay(
                movie = collectionPickerMovie,
                history = collectionPickerMovie?.let { target -> repository.history.firstOrNull { it.movieId == target.id } },
                store = collectionsStore,
                repository = repository,
                appearance = appearance,
                reducedMotion = reducedMotion,
                onDismiss = { collectionPickerMovie = null },
                onNotice = toastHost::show,
                modifier = Modifier.matchParentSize(),
            )
            CollectionEditorOverlay(
                visible = collectionEditorState != null && !fullscreen && !inPipMode,
                editingCollection = collectionEditorState?.first,
                store = collectionsStore,
                appearance = appearance,
                reducedMotion = reducedMotion,
                onDismiss = { collectionEditorState = null },
                onSaved = { createdId ->
                    val onCreated = collectionEditorState?.second
                    collectionEditorState = null
                    if (createdId != null) onCreated?.invoke(createdId)
                },
                onNotice = toastHost::show,
                modifier = Modifier.matchParentSize(),
            )
            watchReport?.let { report -> WatchReportOverlay(
                visible = watchReportVisible && !fullscreen && !inPipMode,
                report = report,
                appearance = appearance,
                reducedMotion = reducedMotion,
                onDismiss = { watchReportVisible = false },
                onOpenMovieId = { targetId ->
                    watchReportVisible = false
                    pendingOpenMovieId = targetId
                },
                onClearStats = {
                    watchStatsStore.clearAll()
                    toastHost.show("已清空观影统计")
                },
                modifier = Modifier.matchParentSize(),
            ) }
            LiquidConfirmDialogOverlay(
                host = confirmDialogHost,
                reducedMotion = reducedMotion,
                appearance = appearance,
                modifier = Modifier.matchParentSize(),
            )
            AppUpdateDialogOverlay(
                controller = updateController,
                reducedMotion = reducedMotion,
                appearance = appearance,
                modifier = Modifier.matchParentSize(),
            )
            pendingRestoreBackup?.let { snapshot ->
                GlassConfirmDialog(
                    title = "恢复数据备份？",
                    body = "将从备份还原：${snapshot.summary.describe()}。当前片源、观看历史、收藏与设置将被覆盖，不影响已下载的离线剧集文件。",
                    confirmLabel = "确认恢复",
                    onDismiss = { pendingRestoreBackup = null },
                    onConfirm = {
                        pendingRestoreBackup = null
                        scope.launch {
                            runCatching {
                                withContext(Dispatchers.IO) {
                                    AppBackupManager.restoreToPreferences(applicationContext, snapshot)
                                }
                                repository.reloadFromPreferences()
                                appearance.reloadFromPreferences()
                                collectionsStore.reloadFromPreferences()
                                recommendationFeedback.reloadFromPreferences()
                                momentBookmarksStore.reloadFromPreferences()
                                ProxyAcceleratorManager.get(applicationContext).reloadFromPreferences()
                                ResumeWidgetUpdater.refreshIfActive(applicationContext, force = true)
                                homeState.reloadSearchHistory()
                                homeState.selectSource(repository.selectedSourceId)
                                controller.switchEngine(appearance.playbackEngine, persist = false)
                                withContext(Dispatchers.IO) {
                                    AppStorageCleaner.applyCacheLimit(applicationContext, appearance.cacheLimitMb)
                                }
                            }.onSuccess {
                                val msg = "已成功恢复：${snapshot.summary.describe()}"
                                backupStatus = msg
                                toastHost.show("备份恢复完成")
                            }.onFailure { err ->
                                val msg = "恢复失败：${err.message ?: "未知错误"}"
                                backupStatus = msg
                                toastHost.show(msg)
                            }
                        }
                    },
                )
            }
            AppToastOverlay(
                toastHost = toastHost,
                hidden = inPipMode,
                reducedMotion = reducedMotion,
                bottomPadding = if (fullscreen || showTabletRail) navBarBottom + Theme.Space.XXLarge else navigationContentPadding + Theme.Space.Medium,
                modifier = Modifier.align(Alignment.BottomCenter),
            )
        }
        }
    }
}
