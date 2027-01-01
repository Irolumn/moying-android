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
import androidx.compose.animation.EnterTransition
import androidx.compose.animation.ExitTransition
import androidx.compose.animation.core.Spring
import androidx.compose.animation.core.animateDpAsState
import androidx.compose.animation.core.snap
import androidx.compose.animation.core.spring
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
import androidx.compose.foundation.lazy.grid.LazyGridState
import androidx.compose.foundation.lazy.grid.rememberLazyGridState
import androidx.compose.foundation.pager.HorizontalPager
import androidx.compose.foundation.pager.rememberPagerState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.runtime.*
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.saveable.rememberSaveableStateHolder
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.input.key.onPreviewKeyEvent
import androidx.compose.ui.draw.BlurredEdgeTreatment
import androidx.compose.ui.draw.blur
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.drawBehind
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Rect
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.asAndroidBitmap
import androidx.compose.ui.graphics.layer.drawLayer
import androidx.compose.ui.graphics.toArgb
import androidx.compose.ui.input.nestedscroll.nestedScroll
import androidx.compose.ui.layout.onSizeChanged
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
private const val ActionPipForward10 = "com.moying.app.PIP_FORWARD_10"
private const val ActionPipNext = "com.moying.app.PIP_NEXT"

class MainActivity : ComponentActivity() {
    private val playbackSession by lazy { PlaybackSession.get(applicationContext) }
    private val controller: PlayerController get() = playbackSession.controller
    private val playbackOwner = Any()
    private val repository by lazy { TvBoxMovieRepository(applicationContext) }
    private var catalogTrimRequested by mutableStateOf(false)
    private var hostStarted by mutableStateOf(false)
    private var opening by mutableStateOf(false)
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
    private var pendingExternalMediaUri by mutableStateOf<Uri?>(null)
    private var pipNextSignal by mutableIntStateOf(0)
    private var returningFromFloating by mutableStateOf(false)
    private var hardwareKeyPlaybackActive = false
    private var pipReceiverRegistered = false
    private var mediaSessionController: PlaybackMediaSessionController? = null

    private fun seekByDeltaFromSystem(deltaMillis: Long) {
        val duration = controller.getDuration()
        if (duration <= Playback.Start) return
        val target = (controller.getPosition() + deltaMillis).coerceIn(Playback.Start, duration)
        playbackSession.recordSeekIntent(target)
        playbackSession.saveProgress(repository)
    }

    private fun ensureMediaSession(): PlaybackMediaSessionController =
        mediaSessionController ?: PlaybackMediaSessionController(
            context = applicationContext,
            onPlay = {
                controller.play()
                refreshPipActionParams()
            },
            onPause = {
                controller.pause()
                playbackSession.saveProgress(repository)
                refreshPipActionParams()
            },
            onSeekTo = { position ->
                val duration = controller.getDuration()
                val target = if (duration > Playback.Start) position.coerceIn(Playback.Start, duration) else position.coerceAtLeast(Playback.Start)
                playbackSession.recordSeekIntent(target)
                playbackSession.saveProgress(repository)
            },
            onSeekBy = ::seekByDeltaFromSystem,
            onSkipNext = {
                pipNextSignal++
            },
        ).also { mediaSessionController = it }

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
                ActionPipForward10 -> {
                    seekByDeltaFromSystem(10_000L)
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
        val forwardIntent = PendingIntent.getBroadcast(
            this,
            103,
            Intent(ActionPipForward10).setPackage(packageName),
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
        val forwardAction = RemoteAction(
            Icon.createWithResource(this, android.R.drawable.ic_media_ff),
            "快进10秒",
            "快进 10 秒",
            forwardIntent,
        )
        val nextAction = RemoteAction(
            Icon.createWithResource(this, android.R.drawable.ic_media_next),
            "下一集",
            "播放下一集",
            nextIntent,
        )
        val builder = PictureInPictureParams.Builder()
            .setAspectRatio(Rational(numerator, 1000))
            .setActions(listOf(playPauseAction, forwardAction, nextAction))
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
                addAction(ActionPipForward10)
                addAction(ActionPipNext)
            }
            ContextCompat.registerReceiver(this, pipActionReceiver, filter, ContextCompat.RECEIVER_NOT_EXPORTED)
            pipReceiverRegistered = true
        }
        handleExternalOpenIntent(intent)
        opening = savedInstanceState == null && intent.action == Intent.ACTION_MAIN &&
            !intent.getBooleanExtra(ExtraReturnFromFloating, false) && !FloatingPlayerWindow.isShowing
        enableEdgeToEdge(statusBarStyle = SystemBarStyle.dark(Color.Transparent.toArgb()), navigationBarStyle = SystemBarStyle.dark(Color.Transparent.toArgb()))
        setContent { MoyingApp() }
    }

    override fun onNewIntent(intent: Intent) {
        super.onNewIntent(intent)
        opening = false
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
            if (scheme == "content" && checkUriPermission(
                    uri, android.os.Process.myPid(), android.os.Process.myUid(), Intent.FLAG_GRANT_READ_URI_PERMISSION
                ) != android.content.pm.PackageManager.PERMISSION_GRANTED
            ) {
                android.widget.Toast.makeText(this, "请从文件管理器授权读取视频后重试", android.widget.Toast.LENGTH_SHORT).show()
                return
            }
            pendingExternalMediaUri = uri
        }
    }

    private fun resolveExternalUriTitle(uri: Uri): String {
        if (uri.scheme.equals("content", ignoreCase = true)) {
            val title = applicationContext.documentName(uri).substringBeforeLast('.').trim()
            if (title.isNotBlank()) return title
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
        opening = false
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
        mediaSessionController?.release()
        mediaSessionController = null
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
        PosterColorExtractor.trimMemory()
        PosterLoader.trimMemory(level)
        playbackSession.trimMemory(level)
    }

    override fun onLowMemory() {
        super.onLowMemory()
        catalogTrimRequested = true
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
        // Evaluate before the appearance initializer records the new-install theme.
        var firstUse by rememberSaveable { mutableStateOf(isFirstOpen(applicationContext)) }
        val appearance = rememberAppAppearance(applicationContext)
        val offlineCache = remember { OfflineCacheManager.get(applicationContext) }
        val collectionsStore = remember { LibraryCollectionsStore.get(applicationContext) }
        val watchStatsStore = remember { WatchStatsStore.get(applicationContext) }
        val recommendationFeedback = remember { RecommendationFeedbackStore.get(applicationContext) }
        val momentBookmarksStore = remember { MomentBookmarksStore.get(applicationContext) }
        val reducedMotion = rememberReducedMotion()
        // Don't compose the library, wake ambient/sensor loops, decode the pet and retire the SurfaceView in one frame.
        var pageActiveReady by remember { mutableStateOf(!opening) }
        var showCompanion by remember { mutableStateOf(!opening) }
        var prefetchPages by remember { mutableStateOf(!opening) }
        LaunchedEffect(opening) {
            if (opening) return@LaunchedEffect
            if (!pageActiveReady) {
                repeat(2) { withFrameNanos { } }
                pageActiveReady = true
            }
            if (!showCompanion) {
                repeat(2) { withFrameNanos { } }
                showCompanion = true
            }
            if (!prefetchPages) {
                repeat(4) { withFrameNanos { } }
                prefetchPages = true
            }
        }
        val heroTransition = rememberHeroTransitionState()
        var closingSnapshotProvider by remember { mutableStateOf<(() -> androidx.compose.ui.graphics.ImageBitmap?)?>(null) }
        val density = LocalDensity.current
        val stageTopPx = maxOf(
            WindowInsets.statusBars.getTop(density),
            WindowInsets.displayCutout.getTop(density),
        ).toFloat()
        val estimatedVideoStageRect = remember(configuration.screenWidthDp, configuration.screenHeightDp, stageTopPx, density, windowLayout.useSplitPlayerLayout) {
            val screenW = with(density) { configuration.screenWidthDp.dp.toPx() }
            val screenH = with(density) { configuration.screenHeightDp.dp.toPx() }
            if (windowLayout.useSplitPlayerLayout) {
                val stageStart = with(density) { Theme.Space.Large.toPx() }
                val contentW = (screenW - stageStart - with(density) { Theme.Space.Medium.toPx() }).coerceAtLeast(1f)
                val paneW = contentW * Theme.Layout.PlayerSplitMainWeight /
                    (Theme.Layout.PlayerSplitMainWeight + Theme.Layout.PlayerSplitSideWeight)
                val stageH = (paneW / Theme.Size.VideoAspect).coerceAtMost((screenH - stageTopPx) * 0.68f)
                val stageW = stageH * Theme.Size.VideoAspect
                val left = stageStart + (paneW - stageW) * 0.5f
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
        val petInput = remember { PetInput() }
        var petPrompt by remember { mutableStateOf<String?>(null) }
        val savedPanels = rememberSaveableStateHolder()
        val focusManager = LocalFocusManager.current
        val keyboard = LocalSoftwareKeyboardController.current
        var appearanceMessage by remember { mutableStateOf<String?>(null) }
        var backupStatus by remember { mutableStateOf<String?>(null) }
        var pendingRestoreBackup by remember { mutableStateOf<AppBackupSnapshot?>(null) }
        val toastHost = remember { ToastHostState() }
        LaunchedEffect(hostStarted, repository.defaultFeed.enabled) {
            if (hostStarted && repository.defaultFeed.enabled) {
                delay(4_500L)
                while (true) {
                    repository.refreshDefaultSites(force = false)
                    delay(15 * 60_000L)
                }
            }
        }
        val notificationPermissionLauncher = rememberLauncherForActivityResult(ActivityResultContracts.RequestPermission()) { granted ->
            if (!granted) toastHost.show("未授予通知权限，追剧更新将仅在应用内提醒")
        }
        LaunchedEffect(hostStarted, opening, appearance.checkFavorites, appearance.seriesNotify) {
            if (hostStarted && !opening && appearance.checkFavorites && hasUnmeteredConnection()) {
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
                                updatedMovies = updatedMovies.distinctBy { it.workKey() },
                                historyByMovieId = repository.favorites.mapNotNull { movie -> repository.historyFor(movie.id)?.let { movie.id to it } }.toMap(),
                                routesFor = repository::getPlaybackRoutes,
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
        var annualVisible by remember { mutableStateOf(false) }
        var diaryVisible by remember { mutableStateOf(false) }
        var diaryFocusMovie by remember { mutableStateOf<Movie?>(null) }
        var playerOpenedAt by remember { mutableLongStateOf(0L) }
        var postPlayerReturnTick by remember { mutableIntStateOf(0) }
        var dropOffCandidate by remember { mutableStateOf<AiDropOffCandidate?>(null) }
        val diaryEntries = AiViewingDiaryStore.rememberAll()
        val tickets = playbackSession.tickets
        var ticketVisible by rememberSaveable { mutableStateOf(false) }
        var newTicketWork by rememberSaveable { mutableStateOf<String?>(null) }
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
        var playerOpen by rememberSaveable { mutableStateOf(false) }
        var hasEnteredPlayer by rememberSaveable { mutableStateOf(false) }
        var miniPlayerDismissed by rememberSaveable { mutableStateOf(false) }
        val needReport = watchReportVisible || (!playerOpen && pageNavigation.activePage == Theme.PagerMotion.HistoryPage)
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
        val playerActive = playerOpen
        LaunchedEffect(configuration.orientation, configuration.screenWidthDp) {
            pageNavigation.restorePosition()
        }
        val firstMovie = repository.fallbackMovie
        var movieId by rememberSaveable { mutableStateOf(playbackSession.selection?.movieId ?: repository.history.firstOrNull()?.movieId ?: "") }
        var offlineMode by rememberSaveable { mutableStateOf(false) }
        var offlineRouteId by rememberSaveable { mutableStateOf("") }
        var initialEpisode by rememberSaveable { mutableIntStateOf(repository.historyFor(movieId)?.episode ?: Playback.FirstEpisode) }
        var initialRouteId by rememberSaveable { mutableStateOf(repository.historyFor(movieId)?.routeId) }
        var initialPosition by rememberSaveable { mutableLongStateOf(repository.historyFor(movieId)?.positionMillis ?: Playback.Start) }
        var playbackRequestId by rememberSaveable { mutableIntStateOf(playbackSession.selection?.requestId ?: 0) }
        var replay by rememberSaveable { mutableStateOf(playbackSession.selection?.replay == true) }
        var mealVisible by rememberSaveable { mutableStateOf(false) }
        var issueVisible by rememberSaveable { mutableStateOf(false) }
        var mealTimer by rememberSaveable { mutableStateOf(false) }
        var pendingMealMinutes by rememberSaveable { mutableStateOf<Int?>(null) }
        var showUpdates by remember { mutableStateOf(false) }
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
        var showOverlayPermissionGuide by remember { mutableStateOf(false) }
        fun requestOverlayPermissionFlow() {
            suppressNextLeaveHint = true
            val intent = Intent(Settings.ACTION_MANAGE_OVERLAY_PERMISSION, Uri.parse("package:$packageName"))
            runCatching { overlayPermissionLauncher.launch(intent) }.onFailure {
                suppressNextLeaveHint = false
                if (canUsePip()) enterPipNow()
                else toastHost.show("无法打开悬浮窗权限页面")
            }
        }
        fun openSmallWindow() {
            if (FloatingPlayerWindow.canDraw(this@MainActivity)) {
                exitPlayerFullscreen()
                if (!launchFloatingWindow(moveToBack = true) && canUsePip()) {
                    enterPipNow()
                }
            } else {
                showOverlayPermissionGuide = true
            }
        }
        val fullscreen = playerActive && (immersive || inPipMode || (autoLandscapeFullscreen && !suppressAutoLandscape))
        val movie = (if (offlineMode) offlineCache.movieFor(movieId) else null) ?: repository.getMovie(movieId) ?: firstMovie
        val retainedSelection = playbackSession.selection
        val miniMovie = remember(retainedSelection?.movieId, movieId, offlineMode, hasEnteredPlayer, repository.history.size) {
            val targetId = retainedSelection?.movieId
                ?: movieId.takeIf { hasEnteredPlayer && it.isNotBlank() }
                ?: return@remember null
            (if (offlineMode) offlineCache.movieFor(targetId) else null)
                ?: repository.getMovie(targetId)
                ?: offlineCache.movieFor(targetId)
        }
        val imeVisible = WindowInsets.ime.getBottom(LocalDensity.current) > 0
        val miniPlayerVisible = shouldShowMiniPlayer(
            playerOpen = playerOpen,
            fullscreen = fullscreen,
            inPipMode = inPipMode,
            imeVisible = imeVisible,
            dismissed = miniPlayerDismissed,
            hasActiveSession = miniMovie != null && (retainedSelection != null || hasEnteredPlayer),
        )
        val miniEpisodeNumber = retainedSelection?.episode
            ?: miniMovie?.let { repository.historyFor(it.id) }?.episode
            ?: initialEpisode
        val miniEpisodeLabel = miniMovie?.let {
            val route = retainedSelection?.routeId ?: repository.historyFor(it.id)?.routeId
            val published = repository.getPlaybackRoutes(it.id).firstOrNull { line -> line.id == route }
                ?.item(miniEpisodeNumber)?.publishedIndex()
            episodeLabel(it, published ?: miniEpisodeNumber)
        }.orEmpty()
        var miniPositionMillis by remember(miniMovie?.id, miniEpisodeNumber) {
            mutableLongStateOf(
                retainedSelection?.let {
                    controller.getPosition().takeIf { pos -> pos > Playback.Start } ?: playbackSession.confirmedPositionMillis
                }
                    ?: miniMovie?.let { repository.historyFor(it.id) }?.positionMillis
                    ?: initialPosition,
            )
        }
        var miniDurationMillis by remember(miniMovie?.id, miniEpisodeNumber) {
            mutableLongStateOf(
                controller.getDuration().takeIf { retainedSelection != null && it > Playback.Start }
                    ?: miniMovie?.let { repository.historyFor(it.id) }?.durationMillis?.takeIf { it > Playback.Start }
                    ?: miniMovie?.durationMillis?.coerceAtLeast(Playback.Start)
                    ?: Playback.Start,
            )
        }
        LaunchedEffect(miniPlayerVisible, controller.isCompleted, retainedSelection?.key) {
            if (miniPlayerVisible && controller.isCompleted) playbackSession.onBackgroundEnd(repository)
        }
        LaunchedEffect(miniPlayerVisible, controller.isPlaying, retainedSelection?.key, miniMovie?.id) {
            if (!miniPlayerVisible) return@LaunchedEffect
            fun syncMiniProgress() {
                val sel = playbackSession.selection
                if (sel != null && sel.movieId == miniMovie?.id) {
                    val pos = controller.getPosition().coerceAtLeast(Playback.Start)
                    miniPositionMillis = if (pos > Playback.Start || playbackSession.confirmedPositionMillis == Playback.Start) {
                        pos
                    } else {
                        playbackSession.confirmedPositionMillis
                    }
                    controller.getDuration().takeIf { it > Playback.Start }?.let { miniDurationMillis = it }
                } else {
                    miniMovie?.let { repository.historyFor(it.id) }?.let { rec ->
                        miniPositionMillis = rec.positionMillis
                        if (rec.durationMillis > Playback.Start) miniDurationMillis = rec.durationMillis
                    }
                }
            }
            syncMiniProgress()
            while (controller.isPlaying) {
                delay(1_000L)
                syncMiniProgress()
            }
        }

        // 动态影院主题：从当前观看（或最近观看）影片海报提取低开销氛围主色。
        val seedPoster = movie?.poster?.takeIf { it.isNotBlank() }
            ?: repository.history.firstOrNull()?.let { repository.getMovie(it.movieId)?.poster }.orEmpty()
        var cinemaSeed by remember(seedPoster) { mutableStateOf(PosterColorExtractor.peek(seedPoster)) }
        LaunchedEffect(stylePack.tracksPoster, seedPoster) {
            if (stylePack.tracksPoster && seedPoster.isNotBlank()) {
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
        // Do not tween the entire hidden UI from the default palette to the saved theme at boot.
        CompositionLocalProvider(LocalReducedMotion provides (reducedMotion || opening)) {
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
                        homeState.recommendationCatalog.mapTo(this) { it.id }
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
        val librarySearchGrid = remember { mutableStateOf<LazyGridState?>(null) }
        val libraryGrid = librarySearchGrid.value ?: when (LibrarySection.entries[libraryPager.currentPage]) {
            LibrarySection.HISTORY -> historyGridState
            LibrarySection.FAVORITES -> favoritesGridState
            LibrarySection.OFFLINE -> offlineGridState
        }
        val dockGrid = if (pageNavigation.committedPage == Theme.PagerMotion.HomePage) homeState.gridState else libraryGrid
        val showDockReturn by remember(dockGrid) {
            derivedStateOf {
                dockShowsReturn(dockGrid.firstVisibleItemIndex, dockGrid.firstVisibleItemScrollOffset,
                    dockGrid.layoutInfo.viewportSize.height)
            }
        }
        val scrollNavigation = rememberScrollNavigationState(!fullscreen && !inPipMode && !playerOpen, screen)
        val glassLight = rememberGlassLight(
            followTilt = appearance.glassFollowsTilt && !appearance.glassFeatures.lowPower &&
                !fullscreen && !inPipMode && Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU,
            fixedAngle = appearance.glassLightAngle,
        ) {
            !pageActiveReady || scrollNavigation.isMoving || homeState.gridState.isScrollInProgress ||
                libraryGrid.isScrollInProgress || pageNavigation.isTransitioning
        }
        val navigationGlassEnabled = appearance.navigationGlassEnabled
        val navBarBottom = WindowInsets.navigationBars.asPaddingValues().calculateBottomPadding()
        val navigationContentPadding = Theme.Size.NavHeight + Theme.Space.Large + Theme.NavGlass.TetherUp + navBarBottom
        val showTabletRail = windowLayout.useTabletSideRail && !fullscreen && !inPipMode && !playerOpen
        val pageBottomPadding = resolveBottomDockPaddingDp(
            showTabletRail = showTabletRail,
            navBarBottomDp = navBarBottom.value,
            navigationContentPaddingDp = navigationContentPadding.value,
            miniPlayerVisible = miniPlayerVisible,
        ).dp
        val playerBottomPadding = navBarBottom + Theme.Space.Large
        // 播放页已独立为全屏沉浸舞台，观影期间无需录制首页/片库 PageBackdrop 节省 GPU 带宽；浏览态为底栏/搜钮/迷你播控/顶栏面板提供实时折射。
        val pageBackdrop = rememberPageBackdrop(
            enabled = !fullscreen && !inPipMode && !playerOpen &&
                ((navigationGlassEnabled && !showTabletRail) || panels.presented != null || miniPlayerVisible || toastHost.current != null),
            page = screen,
            shareRenderedPage = !playerOpen,
        )
        val ambientBackdrop = rememberAmbientBackdrop()
        val solidFlatBackground = background == AppBackgroundStyle.SOLID && !timeTheme && !cinemaTheme && stylePack.ambientMotif == AmbientMotif.NONE
        SideEffect { ambientBackdrop.flatSolid = solidFlatBackground }
        val interactionHaptics = rememberInteractionHaptics()
        val updateController = remember(applicationContext) {
            AppUpdateController(applicationContext, scope, toastHost::show)
        }
        var startupUpdateChecked by remember { mutableStateOf(false) }
        LaunchedEffect(applicationContext, opening) {
            if (opening || startupUpdateChecked) return@LaunchedEffect
            startupUpdateChecked = true
            withContext(Dispatchers.IO) { AppUpdateManager.cleanupStaleApks(applicationContext) }
            delay(1_500L)
            updateController.checkOnStartup()
        }
        LaunchedEffect(hostStarted, opening) {
            if (hostStarted && !opening) {
                delay(2_000L)
                updateController.checkOnForegroundResume()
            }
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

        LaunchedEffect(pendingMealMinutes, retainedSelection, controller.isPlaying) {
            val minutes = pendingMealMinutes ?: return@LaunchedEffect
            if (controller.isPlaying && retainedSelection?.requestId == playbackRequestId && retainedSelection.movieId == movieId) {
                sleepTimer.select(minutes)
                pendingMealMinutes = null
                toastHost.show(if (minutes == 0) "本集播完自动暂停" else "$minutes 分钟后自动暂停")
            }
        }
        fun clearMealTimer() {
            if (mealTimer) sleepTimer.clear()
            pendingMealMinutes = null
            mealTimer = false
        }

        fun selectSleepTimer(minutes: Int?) {
            clearMealTimer()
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
            if (playerOpen) return
            val origin = pageNavigation.committedPage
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
        fun startMovie(selected: Movie, history: WatchHistory?, rewatch: Boolean) {
            firstUse = false
            rememberPlayerOrigin()
            panels.dismiss()
            focusManager.clearFocus()
            keyboard?.hide()
            if (!playerOpen || movieId != selected.id || offlineMode || replay != rewatch ||
                (history != null && history.episode != playbackSession.selection?.episode)) playbackRequestId++
            replay = rewatch
            offlineMode = false
            movieId = selected.id
            initialEpisode = history?.episode ?: Playback.FirstEpisode
            initialRouteId = history?.routeId
            initialPosition = history?.positionMillis ?: Playback.Start
            hasEnteredPlayer = true
            playerOpenedAt = System.currentTimeMillis()
            dropOffCandidate = null
            miniPlayerDismissed = false
            val heroFallback = estimatedVideoStageRect
            val heroStageRadius = if (windowLayout.useSplitPlayerLayout) 20.dp else 0.dp
            if (!playerOpen) {
                heroTransition.launchOpen(selected, heroFallback, reducedMotion, targetCornerRadius = heroStageRadius)
            }
            playerOpen = true
        }

        fun openMovie(selected: Movie, history: WatchHistory?) {
            clearMealTimer()
            startMovie(selected, history, false)
        }

        val entry = rememberMediaEntry(
            applicationContext, repository, homeState, firstUse,
            beforePicker = { suppressNextLeaveHint = true },
            onError = { suppressNextLeaveHint = false; toastHost.show(it) },
            onBackup = { snapshot ->
                panels.dismiss()
                pendingRestoreBackup = snapshot
            },
            onVideo = { uri -> pendingExternalMediaUri = uri },
            onPlay = { film ->
                if (!playerOpen && panels.active == HomePanel.SOURCES) openMovie(film, repository.historyFor(film.id))
                else toastHost.show("已添加到本地片单")
            },
            onImported = { result ->
                if (firstUse && !playerOpen) {
                    if (result.addedSources > 0) {
                        repository.sources.filterNot { it.id == "local" }.takeLast(result.addedSources).firstOrNull()?.let {
                            repository.selectSource(it.id)
                            homeState.selectSource(it.id)
                        }
                    }
                    firstUse = false
                    if (panels.active == HomePanel.SOURCES) panels.dismiss()
                }
            },
        )
        @Suppress("DEPRECATION")
        val clipboard = androidx.compose.ui.platform.LocalClipboardManager.current
        val firstUseActions = if (!firstUse) null else FirstUseActions(
            video = entry.video,
            paste = {
                val text = runCatching { clipboard.getText()?.text?.trim() }.getOrNull()
                if (!text.isNullOrBlank()) homeState.importText = text
                panels.open(HomePanel.SOURCES)
            },
            document = entry.document,
            skip = { firstUse = false },
        )
        fun openSearchResult(film: Movie, history: WatchHistory?) {
            val intent = homeState.filmQuery
            if (intent.episode == null) return openMovie(film, history)
            val target = intent.episodeTarget(film, repository.getPlaybackRoutes(film.id), history)
            if (target == null) {
                details = film
                toastHost.show("未确认对应版本的第 ${intent.episode} 集，请手动选集")
            } else openMovie(film, target)
        }

        fun openOfflineEpisode(targetMovieId: String, targetRouteId: String, targetEpisode: Int) {
            clearMealTimer()
            replay = false
            rememberPlayerOrigin()
            offlineCache.movieFor(targetMovieId)?.let {
                repository.attachOfflineMovie(it, offlineCache.routesFor(targetMovieId))
            }
            val record = repository.historyFor(targetMovieId)?.takeIf { it.episode == targetEpisode &&
                (it.routeId == null || it.routeId == targetRouteId) }
            panels.dismiss()
            focusManager.clearFocus()
            keyboard?.hide()
            if (!playerOpen || movieId != targetMovieId || !offlineMode || offlineRouteId != targetRouteId) playbackRequestId++
            offlineMode = true
            offlineRouteId = targetRouteId
            initialRouteId = targetRouteId
            movieId = targetMovieId
            initialEpisode = targetEpisode
            initialPosition = record?.positionMillis ?: repository.episodeProgress(targetMovieId, targetRouteId, targetEpisode)?.resumeAt ?: Playback.Start
            hasEnteredPlayer = true
            playerOpenedAt = System.currentTimeMillis()
            dropOffCandidate = null
            miniPlayerDismissed = false
            playerOpen = true
        }

        fun preparePlayerPage() {
            rememberPlayerOrigin()
            val target = resolvePlaybackPageTarget(
                PlaybackPageRequest(movieId, offlineMode, offlineRouteId, initialEpisode, initialPosition, initialRouteId),
                playbackSession.selection, controller.getPosition(), listOfNotNull(repository.historyFor(movieId)) + repository.history,
                repository::getMovie, offlineCache::movieFor, offlineCache::routesFor, repository.fallbackMovie,
            ) ?: return
            if (movieId != target.movie.id || offlineMode != target.offline ||
                (target.offline && offlineRouteId != target.offlineRouteId)) playbackRequestId++
            offlineMode = target.offline
            offlineRouteId = target.offlineRouteId.orEmpty()
            movieId = target.movie.id
            initialEpisode = target.episode
            initialRouteId = target.routeId
            initialPosition = target.positionMillis
        }

        fun openFromMiniPlayer() {
            panels.dismiss()
            focusManager.clearFocus()
            keyboard?.hide()
            preparePlayerPage()
            val targetMovie = (if (offlineMode) offlineCache.movieFor(movieId) else null) ?: repository.getMovie(movieId) ?: firstMovie
            if (!playerOpen && targetMovie != null) {
                val heroStageRadius = if (windowLayout.useSplitPlayerLayout) 20.dp else 0.dp
                heroTransition.launchOpen(
                    targetMovie,
                    estimatedVideoStageRect,
                    reducedMotion,
                    targetCornerRadius = heroStageRadius,
                    preferredSlot = "mini-player",
                )
            }
            hasEnteredPlayer = true
            playerOpenedAt = System.currentTimeMillis()
            dropOffCandidate = null
            miniPlayerDismissed = false
            playerOpen = true
        }

        fun navigateToPage(index: Int) {
            val target = index.coerceIn(Theme.PagerMotion.HomePage, Theme.PagerMotion.HistoryPage)
            if (playerOpen) playerOpen = false
            // 再次点击当前底栏页签：平滑滚回顶部；首页已在顶部则直接刷新片单。
            if (pageNavigation.activePage == target) {
                when (target) {
                    Theme.PagerMotion.HomePage -> {
                        if (homeState.gridState.firstVisibleItemIndex > 0 || homeState.gridState.firstVisibleItemScrollOffset > 0) {
                            scope.launch {
                                if (reducedMotion) homeState.gridState.scrollToItem(0)
                                else homeState.gridState.animateScrollToItem(0)
                            }
                        } else {
                            homeState.refresh()
                        }
                    }
                    Theme.PagerMotion.HistoryPage -> {
                        if (libraryGrid.firstVisibleItemIndex > 0 || libraryGrid.firstVisibleItemScrollOffset > 0) {
                            scope.launch {
                                if (reducedMotion) libraryGrid.scrollToItem(0) else libraryGrid.animateScrollToItem(0)
                            }
                        }
                    }
                }
                return
            }
            historyReturnOrder = null
            pageNavigation.navigateTo(target)
        }

        LaunchedEffect(openPlayerOnResume) {
            if (openPlayerOnResume) {
                openPlayerOnResume = false
                if (!playerOpen) {
                    preparePlayerPage()
                    hasEnteredPlayer = true
                    miniPlayerDismissed = false
                    playerOpen = true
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
                val rec = repository.historyFor(targetMovie.id)
                openMovie(targetMovie, repository.seriesResume(targetMovie, rec))
            }
        }
        LaunchedEffect(pendingExternalMediaUri) {
            val uri = pendingExternalMediaUri ?: return@LaunchedEffect
            val title = withContext(Dispatchers.IO) { resolveExternalUriTitle(uri) }
            if (pendingExternalMediaUri != uri) return@LaunchedEffect
            pendingExternalMediaUri = null
            val added = repository.addExternalMediaUri(title, uri.toString())
            if (added != null) {
                details = null
                quickActionMovie = null
                collectionPickerMovie = null
                openMovie(added, repository.historyFor(added.id))
                toastHost.show("已打开「${added.title}」")
            } else {
                toastHost.show("暂不支持打开该视频地址")
            }
        }
        LaunchedEffect(
            retainedSelection?.key,
            movie?.id,
            controller.isPlaying,
            controller.isBuffering,
            controller.errorMessage,
            controller.speed,
            playerActive,
            floatingActive,
            inPipMode,
            miniPlayerVisible,
        ) {
            val sel = retainedSelection
            val sessionMovie = sel?.let { s -> repository.getMovie(s.movieId) ?: offlineCache.movieFor(s.movieId) }
                ?: movie?.takeIf { playerActive }
            val sessionActive = sel != null && sessionMovie != null &&
                (playerActive || floatingActive || inPipMode || controller.isPlaying || controller.isBuffering)
            if (!sessionActive) {
                mediaSessionController?.update(
                    active = false,
                    title = "",
                    subtitle = "",
                    artworkKey = "",
                    artworkBitmap = null,
                    durationMillis = 0L,
                    positionMillis = 0L,
                    bufferedPositionMillis = 0L,
                    isPlaying = false,
                    isBuffering = false,
                    hasError = false,
                    speed = 1f,
                    canSkipNext = false,
                    showNotification = false,
                )
                return@LaunchedEffect
            }
            val activeMovie = sessionMovie!!
            val activeSel = sel!!
            val routes = repository.getPlaybackRoutes(activeSel.movieId)
            val route = routes.firstOrNull { it.id == activeSel.routeId } ?: routes.firstOrNull()
            val currentIdx = route?.episodes?.indexOfFirst { it.number == activeSel.episode } ?: -1
            val hasNextEpisode = route != null && currentIdx >= 0 &&
                route.episodes.drop(currentIdx + 1).any { it.url.isNotBlank() && it.resolver == null }
            val subtitle = buildString {
                append(episodeLabel(activeMovie, activeSel.episode))
                val routeName = route?.name?.takeIf { it.isNotBlank() }
                if (routeName != null) append(" · ").append(routeName)
            }
            val artBitmap = runCatching { PosterLoader.peek(activeMovie.poster)?.asAndroidBitmap() }.getOrNull()
            val mediaSession = ensureMediaSession()
            fun pushMediaSessionState() {
                mediaSession.update(
                    active = true,
                    title = activeMovie.title,
                    subtitle = subtitle,
                    artworkKey = activeMovie.poster,
                    artworkBitmap = artBitmap,
                    durationMillis = controller.getDuration(),
                    positionMillis = controller.getPosition(),
                    bufferedPositionMillis = controller.bufferedPosition,
                    isPlaying = controller.isPlaying,
                    isBuffering = controller.isBuffering,
                    hasError = !controller.errorMessage.isNullOrBlank(),
                    speed = controller.speed,
                    canSkipNext = hasNextEpisode,
                    showNotification = floatingActive || inPipMode || controller.isPlaying || controller.isBuffering,
                )
            }
            pushMediaSessionState()
            while (controller.isPlaying) {
                delay(2_500L)
                pushMediaSessionState()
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
            startMovie(
                targetMovie,
                WatchHistory(targetMovie.id, next.number, Playback.Start, targetMovie.durationMillis, System.currentTimeMillis(), routeId = currentRoute.id),
                sel.replay,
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
            val portraitBlackStageTop = playerActive && !fullscreen && !windowLayout.useSplitPlayerLayout
            val insetsController = WindowCompat.getInsetsController(window, window.decorView)
            insetsController.isAppearanceLightStatusBars = !dark && !fullscreen && !inPipMode && !portraitBlackStageTop && details == null
            insetsController.isAppearanceLightNavigationBars = !dark && !fullscreen && !inPipMode
            insetsController.systemBarsBehavior = WindowInsetsControllerCompat.BEHAVIOR_SHOW_TRANSIENT_BARS_BY_SWIPE
            if (fullscreen || inPipMode) insetsController.hide(WindowInsetsCompat.Type.systemBars()) else insetsController.show(WindowInsetsCompat.Type.systemBars())
        }

        fun openBookmarkInPlayer(bm: MomentBookmark) {
            val target = repository.getMovie(bm.movieId) ?: return
            openMovie(
                target,
                WatchHistory(
                    movieId = target.id,
                    episode = bm.episode,
                    positionMillis = bm.positionMillis,
                    durationMillis = bm.durationMillis,
                    watchedAt = System.currentTimeMillis(),
                    routeId = bm.routeId,
                ),
            )
        }

        fun leavePlayerPage() {
            playbackSession.saveProgress(repository)
            val exitingMovie = movie
            val exitPos = controller.getPosition().coerceAtLeast(0L)
            val exitDur = controller.getDuration().coerceAtLeast(exitingMovie?.durationMillis ?: 0L)
            val sessionWatchSec = if (playerOpenedAt > 0L) ((System.currentTimeMillis() - playerOpenedAt) / 1000L).coerceAtLeast(0L) else 0L
            if (sessionWatchSec >= 180L) postPlayerReturnTick++
            val nowMs = System.currentTimeMillis()
            if (exitingMovie != null && AiDailyPicksLogic.shouldAskDropOffFeedback(
                    movie = exitingMovie,
                    positionMillis = exitPos,
                    durationMillis = exitDur,
                    sessionWatchSeconds = sessionWatchSec,
                    lastPromptedAt = AiDailyPicksStore.lastDropOffPromptAt(applicationContext),
                    nowMillis = nowMs,
                )
            ) {
                AiDailyPicksStore.markDropOffPrompted(applicationContext, nowMs)
                dropOffCandidate = AiDropOffCandidate(exitingMovie, exitPos, exitDur)
            }
            val closingFrame = if (!fullscreen) closingSnapshotProvider?.invoke() else null
            if (fullscreen) exitPlayerFullscreen()
            movie?.let {
                heroTransition.launchClose(
                    it,
                    reducedMotion,
                    sourceCornerRadius = if (windowLayout.useSplitPlayerLayout) 20.dp else 0.dp,
                    closingFrame = closingFrame,
                )
            }
            playerOpen = false
            miniPlayerDismissed = false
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
            } else if (playerOpen) {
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
            LocalPetControls provides petInput.controls,
            LocalMomoStage provides petInput.stage,
            LocalAmbientBackdrop provides ambientBackdrop,
            LocalPhotoWallpaper provides (background == AppBackgroundStyle.CUSTOM),
            LocalGlassTuning provides appearance.glassTuningState,
            LocalGlassLight provides glassLight,
            LocalWindowLayout provides windowLayout,
            LocalInteractionHaptics provides interactionHaptics,
            LocalReducedMotion provides reducedMotion,
            LocalGlassFeatures provides appearance.glassFeatures,
            LocalGlassPerformanceMode provides appearance.glassFeatures.lowPower,
            LocalConfirmDialogHost provides confirmDialogHost) {
        val confirmDepthBlurActive = !fullscreen && !inPipMode && !reducedMotion &&
            Build.VERSION.SDK_INT >= Build.VERSION_CODES.S &&
            confirmDialogHost.active != null
        val contextDepthBlurActive = confirmDepthBlurActive || (
            !fullscreen && !inPipMode && !reducedMotion &&
                Build.VERSION.SDK_INT >= Build.VERSION_CODES.S &&
                quickActionMovie != null
            )
        val contextBlurDp by animateDpAsState(
            targetValue = if (contextDepthBlurActive) 12.dp else 0.dp,
            animationSpec = if (reducedMotion) snap() else spring(Spring.DampingRatioNoBouncy, 420f),
            label = "context-depth-blur",
        )
        val confirmBlurDp by animateDpAsState(
            targetValue = if (confirmDepthBlurActive) 12.dp else 0.dp,
            animationSpec = if (reducedMotion) snap() else spring(Spring.DampingRatioNoBouncy, 420f),
            label = "confirm-depth-blur",
        )
        val depthBlurModifier = if (contextBlurDp > 0.2.dp && Build.VERSION.SDK_INT >= Build.VERSION_CODES.S) {
            Modifier.blur(contextBlurDp, BlurredEdgeTreatment.Unbounded)
        } else Modifier
        val confirmBlurModifier = if (confirmBlurDp > 0.2.dp && Build.VERSION.SDK_INT >= Build.VERSION_CODES.S) {
            Modifier.blur(confirmBlurDp, BlurredEdgeTreatment.Unbounded)
        } else Modifier
        Box(
            Modifier.fillMaxSize()
                .background(windowColor)
                .observePetInput(petInput)
                .onPreviewKeyEvent { event ->
                    // 输入法可能在提交搜索后继续派发同一个回车。退场时不能让它按到底层刚获得焦点的按钮。
                    panels.presented == HomePanel.SEARCH && panels.active == null &&
                        event.nativeKeyEvent.keyCode.let { it == KeyEvent.KEYCODE_ENTER || it == KeyEvent.KEYCODE_NUMPAD_ENTER }
                }
                .onSizeChanged {
                    val viewport = Size(it.width.toFloat(), it.height.toFloat())
                    heroTransition.updateViewportSize(viewport)
                    panels.updateViewportSize(viewport)
                },
        ) {
            PageBackdropHost(pageBackdrop, Modifier.fillMaxSize().then(depthBlurModifier).nestedScroll(scrollNavigation.connection)
                .then(if (panels.active != null || playerOpen || details != null) Modifier.clearAndSetSemantics { } else Modifier)) {
                val modalOccludingBackground = panels.active != null || details != null || watchReportVisible ||
                    collectionPickerMovie != null || collectionEditorState != null
                AmbientBackdropHost(ambientBackdrop, Modifier.fillMaxSize()) {
                    AppBackground(
                        style = background,
                        customImageUri = appearance.customImageUri,
                        modifier = Modifier.fillMaxSize(),
                        timeGradient = timeTheme,
                        cinemaGlow = cinemaTheme,
                        wallpaperSoftness = appearance.wallpaperSoftness,
                        ambientMotif = stylePack.ambientMotif,
                        animateAmbient = pageActiveReady && !fullscreen && !inPipMode && !modalOccludingBackground && !playerOpen,
                    )
                }
                val railContentInset = if (showTabletRail) {
                    Modifier.windowInsetsPadding(WindowInsets.safeDrawing.only(WindowInsetsSides.Start + WindowInsetsSides.End))
                        .padding(start = windowLayout.railOuterWidthDp.dp)
                } else Modifier
                val landscapeSideInset = if (!showTabletRail && !fullscreen && !inPipMode && windowLayout.isLandscape) {
                    Modifier.windowInsetsPadding(WindowInsets.safeDrawing.only(WindowInsetsSides.Horizontal))
                } else Modifier
                HorizontalPager(
                    state = pager,
                    modifier = Modifier.fillMaxSize().then(railContentInset),
                    beyondViewportPageCount = if (prefetchPages) Theme.PagerMotion.AdjacentPages else 0,
                    userScrollEnabled = false,
                    // 主页切换由导航栏控制。禁用手滑本身并不会关闭 Pager 的嵌套预滚动。
                    pageNestedScrollConnection = NavigationOnlyPageConnection,
                    key = { Theme.PagerMotion.PageNames[it] },
                ) { index ->
                    when (index) {
                        Theme.PagerMotion.HomePage -> Box(Modifier.fillMaxSize().statusBarsPadding().then(landscapeSideInset)) {
                            CompositionLocalProvider(
                                LocalMomoPageId provides MOMO_PAGE_HOME,
                                LocalGlassTuning provides appearance.glassTuningState(GlassArea.CONTINUE),
                                LocalPageActive provides (pageActiveReady && pageNavigation.activePage == index && !playerOpen && panels.active == null && quickActionMovie == null && details == null && collectionPickerMovie == null && collectionEditorState == null && !watchReportVisible && !ticketVisible && !issueVisible),
                            ) {
                                HomeScreen(repository, homeState, ::openSearchResult, panels,
                                    firstUse = firstUseActions,
                                    onMeal = { mealVisible = true },
                                    onOpenIssue = { issueVisible = true },
                                    onShowUpdates = {
                                        showUpdates = true
                                        navigateToPage(Theme.PagerMotion.HistoryPage)
                                    },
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
                            CompositionLocalProvider(
                                LocalMomoPageId provides MOMO_PAGE_LIBRARY,
                                LocalGlassTuning provides appearance.glassTuningState(GlassArea.HISTORY),
                            ) {
                                HistoryScreen(
                                    repository = repository,
                                    onOpenMovie = ::openMovie,
                                    bottomPadding = pageBottomPadding + Theme.Space.Page,
                                    onBrowse = { navigateToPage(Theme.PagerMotion.HomePage) },
                                    openUpdates = showUpdates,
                                    onUpdatesOpened = { showUpdates = false },
                                    isLibraryActive = pageNavigation.activePage == index && !playerOpen && !inPipMode &&
                                        panels.active == null && quickActionMovie == null && details == null &&
                                        collectionPickerMovie == null && collectionEditorState == null &&
                                        !watchReportVisible && confirmDialogHost.active == null,
                                    listState = historyGridState,
                            searchGridForDock = librarySearchGrid,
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
                                    onAnnual = { annualVisible = true },
                                    diaryCount = diaryEntries.size,
                                    onOpenDiary = { diaryFocusMovie = null; diaryVisible = true },
                                    ticketCount = tickets.items.size,
                                    ticketItems = tickets.items,
                                    onOpenTickets = { newTicketWork = null; ticketVisible = true },
                                    onManageMovieCollections = { collectionPickerMovie = it },
                                    onEditCollection = { editing, onCreated -> collectionEditorState = editing to onCreated },
                                    onOpenSettings = { panels.open(HomePanel.APPEARANCE, slot = CapsuleAnchorSlots.LibraryHeader) },
                                    settingsAnchorModifier = Modifier.capsuleAnchor(panels, HomePanel.APPEARANCE, slot = CapsuleAnchorSlots.LibraryHeader),
                                    onNotice = toastHost::show,
                                    onUndoNotice = toastHost::showUndo,
                                    downloadConcurrencyLabel = appearance.downloadConcurrency.label,
                                    cacheLimitMb = appearance.cacheLimitMb,
                                )
                            }
                        }
                    }
                }
                if (!fullscreen && !inPipMode && !playerOpen && !showTabletRail) {
                    BottomNavigationScrim(dark, Modifier.align(Alignment.BottomCenter).fillMaxWidth())
                }
            }
            // 独立沉浸式全出血播放舞台：彻底与底部导航栏及首页/片库分页解耦，观影空间拉满且切页零黑屏闪动。
            val playerLandscapeSideInset = if (!fullscreen && !inPipMode && windowLayout.isLandscape) {
                Modifier.windowInsetsPadding(WindowInsets.safeDrawing.only(WindowInsetsSides.Horizontal))
            } else Modifier
            val activeHeroOpening = movie != null && heroTransition.isOpeningMovie(movie.id)
            val activeHeroClosing = heroTransition.activeFlight?.opening == false
            AnimatedVisibility(
                visible = playerOpen && movie != null,
                modifier = Modifier.fillMaxSize(),
                enter = if (activeHeroOpening) EnterTransition.None else ColorOs17Motion.pageOverlayEnter(reducedMotion),
                exit = if (activeHeroClosing) ExitTransition.None else ColorOs17Motion.pageOverlayExit(reducedMotion),
            ) {
                movie?.let { selected ->
                    val stageTouchBlocker = remember { MutableInteractionSource() }
                    Box(
                        Modifier.fillMaxSize()
                            .background(if (fullscreen) Theme.Colors.Black else Theme.Colors.Background)
                            .drawBehind {
                                if (!fullscreen && Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU && ambientBackdrop.ready) {
                                    drawLayer(ambientBackdrop.layer)
                                }
                            }
                            .clickable(interactionSource = stageTouchBlocker, indication = null, onClick = {})
                            .then(playerLandscapeSideInset),
                    ) {
                        if (!fullscreen && Build.VERSION.SDK_INT < Build.VERSION_CODES.TIRAMISU && background != AppBackgroundStyle.SOLID) {
                            AppBackground(
                                style = background,
                                customImageUri = appearance.customImageUri,
                                modifier = Modifier.fillMaxSize(),
                                timeGradient = timeTheme,
                                cinemaGlow = cinemaTheme,
                                wallpaperSoftness = appearance.wallpaperSoftness,
                                ambientMotif = stylePack.ambientMotif,
                                animateAmbient = false,
                            )
                        }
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
                                    replay = replay,
                                    requestId = playbackRequestId,
                                    onSwitchMovie = { target, history -> startMovie(target, history, replay) },
                                    bottomPadding = playerBottomPadding,
                                    active = playerActive,
                                    surfaceVisible = playerOpen && (!floatingActive || returningFromFloating),
                                    routesOverride = if (offlineMode) {
                                        offlineCache.routesFor(selected.id).sortedBy { if (it.id == offlineRouteId) 0 else 1 }
                                    } else null,
                                    isFavorite = repository.isFavorite(selected.id),
                                    onToggleFavorite = if (!selected.id.isDeviceMovieId() && (repository.getPlaybackRoutes(selected.id).isNotEmpty() || selected.id.startsWith("xbpq:"))) {
                                        { repository.setFavorite(repository.getMovie(selected.id) ?: selected, !repository.isFavorite(selected.id)) }
                                    } else null,
                                    onManageCollections = if (!selected.id.isDeviceMovieId() && (repository.getPlaybackRoutes(selected.id).isNotEmpty() || selected.id.startsWith("xbpq:"))) {
                                        { collectionPickerMovie = repository.getMovie(selected.id) ?: selected }
                                    } else null,
                                    appearance = appearance,
                                    pipMode = inPipMode,
                                    onEnterPip = ::openSmallWindow,
                                    sleepTimerMinutes = sleepTimer.minutes,
                                    sleepTimerLabel = sleepTimer.label,
                                    onSelectSleepTimer = ::selectSleepTimer,
                                    onEpisodeCompletedForTimer = sleepTimer::clear,
                                    onTicket = { newTicketWork = it; ticketVisible = true },
                                    onVideoStageBounds = { bounds ->
                                        videoStageRect = bounds
                                        heroTransition.updateVideoStageBounds(bounds)
                                    },
                                    heroOpeningActive = heroTransition.isOpeningMovie(selected.id),
                                    heroStageArtwork = heroTransition.openedArtworkFor(selected.id),
                                    onRegisterClosingSnapshot = { closingSnapshotProvider = it },
                                    onBack = ::leavePlayerPage,
                                    onUndoNotice = toastHost::showUndo,
                                    onOpenDiary = { target ->
                                        diaryFocusMovie = target
                                        diaryVisible = true
                                    },
                                    onSearchPerson = { personName ->
                                        leavePlayerPage()
                                        homeState.searchPerson(personName, repository)
                                        pageNavigation.showListPage(Theme.PagerMotion.HomePage)
                                    },
                                )
                            }
                        }
                    }
                }
            }
            if (!fullscreen && !inPipMode) {
                HeroPosterOverlay(heroTransition, Modifier.matchParentSize())
            }
            val onToggleMiniPlayPause: () -> Unit = {
                if (controller.playbackRequested) {
                    playbackSession.setMiniPlayerActive(playbackOwner, false)
                    playbackSession.saveProgress(repository)
                } else if (playbackSession.selection?.url?.isNotBlank() == true) {
                    playbackSession.setMiniPlayerActive(playbackOwner, true)
                } else {
                    openFromMiniPlayer()
                }
            }
            val onDismissMiniPlayer: () -> Unit = {
                playbackSession.setMiniPlayerActive(playbackOwner, false)
                playbackSession.saveProgress(repository)
                miniPlayerDismissed = true
            }
            if (showTabletRail) {
                Box(
                    Modifier.align(Alignment.CenterStart)
                        .then(depthBlurModifier)
                        .windowInsetsPadding(WindowInsets.safeDrawing.only(WindowInsetsSides.Start + WindowInsetsSides.Vertical))
                        .padding(start = Theme.Space.Medium)
                        .then(if (panels.active != null || details != null) Modifier.clearAndSetSemantics { } else Modifier),
                ) {
                    CompositionLocalProvider(LocalGlassTuning provides appearance.glassTuningState(GlassArea.NAVIGATION)) {
                        TabletNavigationRail(
                            selected = screen,
                            showReturn = showDockReturn && pageNavigation.activePage != null,
                            onNavigate = { destination ->
                                navigateToPage(Theme.PagerMotion.PageNames.indexOf(destination).coerceAtLeast(Theme.PagerMotion.HomePage))
                            },
                            linkedPosition = pageNavigation.position,
                            onPagerDragStart = pageNavigation::beginDrag,
                            onPagerDragPosition = pageNavigation::dragTo,
                            onPagerDragEnd = { target, velocity ->
                                if (target != pageNavigation.committedPage) historyReturnOrder = null
                                pageNavigation.finishDrag(target, velocity)
                            },
                            onPagerDragCancel = pageNavigation::cancelDrag,
                            onBrandClick = { navigateToPage(Theme.PagerMotion.HomePage) },
                            onOpenSearch = { panels.open(HomePanel.SEARCH, slot = CapsuleAnchorSlots.TabletRail) },
                            onOpenMomo = { panels.open(HomePanel.SEARCH, slot = CapsuleAnchorSlots.MomoRail) },
                            momoAnchorModifier = Modifier.capsuleAnchor(panels, HomePanel.SEARCH, slot = CapsuleAnchorSlots.MomoRail),
                            searchAnchorModifier = Modifier.capsuleAnchor(panels, HomePanel.SEARCH, slot = CapsuleAnchorSlots.TabletRail),
                            onOpenSettings = { panels.open(HomePanel.APPEARANCE, slot = CapsuleAnchorSlots.TabletRail) },
                            settingsAnchorModifier = Modifier.capsuleAnchor(panels, HomePanel.APPEARANCE, slot = CapsuleAnchorSlots.TabletRail),
                        )
                    }
                }
                Box(
                    Modifier.align(Alignment.BottomCenter)
                        .then(depthBlurModifier)
                        .navigationBarsPadding()
                        .padding(start = (windowLayout.railOuterWidthDp + 16).dp, end = 24.dp, bottom = Theme.Space.Medium)
                        .then(if (panels.active != null || details != null) Modifier.clearAndSetSemantics { } else Modifier),
                ) {
                    CompositionLocalProvider(LocalGlassTuning provides appearance.glassTuningState(GlassArea.NAVIGATION)) {
                        LiquidMiniPlayerBar(
                            visible = miniPlayerVisible,
                            movie = miniMovie,
                            episodeLabel = miniEpisodeLabel,
                            positionMillis = miniPositionMillis,
                            durationMillis = miniDurationMillis,
                            playing = controller.playbackRequested,
                            glassEnabled = navigationGlassEnabled,
                            reducedMotion = reducedMotion,
                            scrollState = null,
                            onOpenPlayer = ::openFromMiniPlayer,
                            onTogglePlayPause = onToggleMiniPlayPause,
                            onDismiss = onDismissMiniPlayer,
                            heroState = heroTransition,
                        )
                    }
                }
            }
            if (!fullscreen && !inPipMode && !playerOpen && !showTabletRail && !imeVisible) {
                val phoneDockSideInset = if (windowLayout.isLandscape) {
                    Modifier.windowInsetsPadding(WindowInsets.safeDrawing.only(WindowInsetsSides.Horizontal))
                } else Modifier
                Column(
                    Modifier.align(Alignment.BottomCenter)
                        .then(depthBlurModifier)
                        .then(phoneDockSideInset)
                        .then(if (panels.active != null || details != null) Modifier.clearAndSetSemantics { } else Modifier),
                    horizontalAlignment = Alignment.CenterHorizontally,
                ) {
                    CompositionLocalProvider(LocalGlassTuning provides appearance.glassTuningState(GlassArea.NAVIGATION)) {
                        LiquidMiniPlayerBar(
                            visible = miniPlayerVisible,
                            movie = miniMovie,
                            episodeLabel = miniEpisodeLabel,
                            positionMillis = miniPositionMillis,
                            durationMillis = miniDurationMillis,
                            playing = controller.playbackRequested,
                            glassEnabled = navigationGlassEnabled,
                            reducedMotion = reducedMotion,
                            scrollState = scrollNavigation,
                            onOpenPlayer = ::openFromMiniPlayer,
                            onTogglePlayPause = onToggleMiniPlayPause,
                            onDismiss = onDismissMiniPlayer,
                            modifier = Modifier.padding(horizontal = 28.dp),
                            bottomSpacing = MiniPlayerDockGap / 2,
                            heroState = heroTransition,
                        )
                        BottomNavigation(
                            selected = screen,
                            showReturn = showDockReturn && pageNavigation.activePage != null,
                            onNavigate = { destination ->
                                navigateToPage(Theme.PagerMotion.PageNames.indexOf(destination).coerceAtLeast(Theme.PagerMotion.HomePage))
                            },
                            scrollState = scrollNavigation,
                            linkedPosition = pageNavigation.position,
                            onPagerDragStart = pageNavigation::beginDrag,
                            onPagerDragPosition = pageNavigation::dragTo,
                            onPagerDragEnd = { target, velocity ->
                                if (target != pageNavigation.committedPage) historyReturnOrder = null
                                pageNavigation.finishDrag(target, velocity)
                            },
                            onPagerDragCancel = pageNavigation::cancelDrag,
                            glassEnabled = navigationGlassEnabled,
                            pageScrollState = if (panels.active == null) dockGrid else null,
                            onOpenSearch = { panels.open(HomePanel.SEARCH, slot = CapsuleAnchorSlots.BottomDock) },
                            onOpenMomo = { panels.open(HomePanel.SEARCH, slot = CapsuleAnchorSlots.MomoDock) },
                            momoAnchorModifier = Modifier.capsuleAnchor(panels, HomePanel.SEARCH, slot = CapsuleAnchorSlots.MomoDock),
                            searchAnchorModifier = Modifier.capsuleAnchor(panels, HomePanel.SEARCH, slot = CapsuleAnchorSlots.BottomDock),
                        )
                    }
                }
            }
            if (hostStarted && showCompanion && !opening && !fullscreen && !playerOpen && !inPipMode && !floatingActive &&
                !imeVisible && panels.presented == null && quickActionMovie == null && details == null &&
                collectionPickerMovie == null && collectionEditorState == null && heroTransition.activeFlight == null &&
                !watchReportVisible && !annualVisible && !diaryVisible && !ticketVisible && !issueVisible &&
                !mealVisible && !showUpdates && confirmDialogHost.active == null &&
                dropOffCandidate == null && pendingRestoreBackup == null && !showOverlayPermissionGuide
            ) {
                val activePetPage = if (pageNavigation.committedPage == Theme.PagerMotion.HomePage) {
                    MOMO_PAGE_HOME
                } else MOMO_PAGE_LIBRARY
                val diaryMovieIdSet = remember(diaryEntries) { diaryEntries.mapTo(hashSetOf()) { it.movieId } }
                Box(Modifier.matchParentSize()) {
                    MomoPet(
                        bottomInset = pageBottomPadding,
                        safeStartInset = if (showTabletRail) windowLayout.railOuterWidthDp.dp else 0.dp,
                        activePageId = activePetPage,
                        miniPlayerPlaying = miniPlayerVisible && controller.playbackRequested,
                        postPlayerReturnTick = postPlayerReturnTick,
                        milestoneCount = tickets.items.size + diaryEntries.size + repository.history.size / 3,
                        diaryMovieIds = diaryMovieIdSet,
                        modifier = Modifier.capsuleAnchor(panels, HomePanel.SEARCH, CapsuleAnchorSlots.MomoPet),
                        repository = repository,
                        home = homeState,
                        input = petInput,
                        scrollBusy = { scrollNavigation.isMoving || dockGrid.isScrollInProgress },
                        busy = { pageNavigation.isTransitioning || toastHost.current != null },
                        onFilm = { details = it },
                    ) { prompt ->
                        petPrompt = prompt
                        panels.open(HomePanel.SEARCH, slot = CapsuleAnchorSlots.MomoPet)
                    }
                }
            }
            Box(Modifier.matchParentSize().then(confirmBlurModifier)) {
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
                        HomePanel.SOURCES -> SourceImportPanel(repository, homeState, appearance, ::openMovie, entry, firstUse, onDismiss = dismissPanel)
                        HomePanel.SEARCH -> SearchPanelContent(
                            state = homeState,
                            onViewResults = {
                                // 搜索从片库或侧轨唤起时，也要把结果交给实际承载它的首页。
                                if (pageNavigation.activePage != Theme.PagerMotion.HomePage) {
                                    navigateToPage(Theme.PagerMotion.HomePage)
                                }
                                scope.launch { homeState.gridState.scrollToItem(0) }
                            },
                            ready = ready,
                            onDismiss = dismissPanel,
                            onSearchOtherSources = if (repository.sources.any { it.id != homeState.sourceId }) {
                                { homeState.searchOtherSources(repository) }
                            } else null,
                            repository = repository,
                            collectionsStore = collectionsStore,
                            bookmarkStore = momentBookmarksStore,
                            sleepTimer = sleepTimer,
                            onSelectSleepTimer = ::selectSleepTimer,
                            onOpenLocalMovie = ::openSearchResult,
                            onOpenAiMovie = ::openMovie,
                            startWithMomo = panels.openMomo,
                            petPrompt = if (panels.openMomo) petPrompt else null,
                            onPetPromptUsed = { petPrompt = null },
                            onOpenBookmark = ::openBookmarkInPlayer,
                            onOpenAnnualMovie = { pendingOpenMovieId = it },
                            onOpenDiary = {
                                dismissPanel()
                                diaryFocusMovie = null
                                diaryVisible = true
                            },
                            onQuickActionMovie = { selectedMovie ->
                                dismissPanel()
                                quickActionMovie = selectedMovie
                            },
                        )
                        HomePanel.APPEARANCE -> AppearancePanelContent(
                            appearance = appearance,
                            message = appearanceMessage,
                            previewMovie = miniMovie ?: repository.history.firstOrNull()?.let { repository.getMovie(it.movieId) }
                                ?: repository.favorites.firstOrNull() ?: homeState.movies.firstOrNull(),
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
                            onOpenSources = { panels.open(HomePanel.SOURCES) },
                            onReset = {
                                appearance.chooseCinemaHome(true)
                                appearance.resetStylePack()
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
                onPlay = { target -> openMovie(target, repository.historyFor(target.id)) },
                onDetails = { target -> details = target },
                onManageCollections = { target -> collectionPickerMovie = target },
                onNotInterested = if (homeState.catalogKey.isRecommendation) ::dismissRecommendation else null,
                modifier = Modifier.matchParentSize(),
            )
            var displayedDetails by remember { mutableStateOf<Movie?>(null) }
            LaunchedEffect(details) { if (details != null) displayedDetails = details }
            val detailsVisible = details != null && displayedDetails != null && !inPipMode && !fullscreen
            AnimatedVisibility(
                visible = detailsVisible,
                modifier = Modifier.matchParentSize(),
                enter = ColorOs17Motion.pageOverlayEnter(reducedMotion),
                exit = ColorOs17Motion.pageOverlayExit(reducedMotion),
            ) {
                (details ?: displayedDetails)?.let { selected ->
                    FilmDetails(
                        first = selected,
                        repository = repository,
                        state = homeState,
                        hero = heroTransition,
                        dismiss = { details = null },
                        play = { film ->
                            details = null
                            openMovie(film, repository.historyFor(film.id))
                        },
                        playEpisode = { film, episodeNumber, routeId ->
                            details = null
                            val existing = repository.historyFor(film.id)
                            val targetHistory = if (existing != null && existing.episode == episodeNumber &&
                                (routeId == null || existing.routeId == routeId)
                            ) {
                                existing
                            } else {
                                WatchHistory(
                                    movieId = film.id,
                                    episode = episodeNumber,
                                    positionMillis = routeId?.let { repository.episodeProgress(film.id, it, episodeNumber)?.resumeAt } ?: Playback.Start,
                                    durationMillis = film.durationMillis,
                                    watchedAt = System.currentTimeMillis(),
                                    routeId = routeId,
                                )
                            }
                            openMovie(film, targetHistory)
                        },
                        onManageCollections = { film -> collectionPickerMovie = film },
                        onNotInterested = ::dismissRecommendation,
                        onSearchPerson = { personName ->
                            details = null
                            homeState.searchPerson(personName, repository)
                            pageNavigation.showListPage(Theme.PagerMotion.HomePage)
                        },
                        onSearchOtherSources = if (repository.sources.any { it.id != homeState.sourceId }) {
                            { film ->
                                details = null
                                homeState.recordSearchHistory(film.title)
                                homeState.setQuery(film.title)
                                pageNavigation.showListPage(Theme.PagerMotion.HomePage)
                                homeState.searchOtherSources(repository)
                            }
                        } else null,
                        offlineCache = offlineCache,
                        onNotice = toastHost::show,
                        feedback = recommendationFeedback.snapshot,
                    )
                }
            }
            if (issueVisible && !inPipMode) {
                WeeklyDialog(repository, collectionsStore, tickets, watchStatsStore, { issueVisible = false }) { row ->
                    issueVisible = false
                    if (row.chooseEpisode) details = row.film else openMovie(row.film, row.resume)
                }
            }
            if (mealVisible) {
                MealDialog(repository, collectionsStore, homeState.movies.toList(), { mealVisible = false }) { pick, minutes ->
                    mealVisible = false
                    sleepTimer.clear()
                    mealTimer = true
                    pendingMealMinutes = minutes
                    startMovie(pick.movie, pick.record, pick.replay)
                }
            }
            LibraryCollectionPickerOverlay(
                movie = collectionPickerMovie,
                history = collectionPickerMovie?.let { target -> repository.historyFor(target.id) },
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
            if (ticketVisible && !inPipMode) {
                TicketDialog(tickets, newTicketWork) { ticketVisible = false; newTicketWork = null }
            }
            if (annualVisible && !fullscreen && !inPipMode) {
                AnnualReportDialog(
                    repository = repository,
                    onDismiss = { annualVisible = false },
                    onMovie = { id -> pendingOpenMovieId = id },
                    onSearch = { title ->
                        homeState.recordSearchHistory(title)
                        homeState.setQuery(title)
                        pageNavigation.showListPage(Theme.PagerMotion.HomePage)
                        panels.open(HomePanel.SEARCH)
                    },
                )
            }
            if (diaryVisible && !fullscreen && !inPipMode) {
                AiViewingDiaryDialog(
                    repository = repository,
                    focusMovie = diaryFocusMovie,
                    onOpenMovie = { id -> pendingOpenMovieId = id },
                    onDismiss = { diaryVisible = false; diaryFocusMovie = null },
                )
            }
            var displayedDropOff by remember { mutableStateOf<AiDropOffCandidate?>(null) }
            LaunchedEffect(dropOffCandidate) { if (dropOffCandidate != null) displayedDropOff = dropOffCandidate }
            val dropOffVisible = dropOffCandidate != null && displayedDropOff != null &&
                !playerOpen && !fullscreen && !inPipMode && panels.active == null
            AnimatedVisibility(
                visible = dropOffVisible,
                modifier = Modifier
                    .align(Alignment.BottomCenter)
                    .padding(bottom = pageBottomPadding + 78.dp),
                enter = ColorOs17Motion.verticalBarEnter(reducedMotion, fromTop = false, withScale = true),
                exit = ColorOs17Motion.verticalBarExit(reducedMotion, toTop = false, withScale = true),
            ) {
                val activeDropOff = dropOffCandidate ?: displayedDropOff ?: return@AnimatedVisibility
                val dropAiName = AiPersonaStore.rememberCurrent().displayName
                AiDropOffCheckInBanner(
                    aiName = dropAiName,
                    candidate = activeDropOff,
                    onPlotDislike = {
                        recommendationFeedback.markNotInterested(activeDropOff.movie)
                        AiMemoryStore.recordDropOffReason(
                            applicationContext,
                            activeDropOff.movie.title,
                            activeDropOff.movie.genres,
                            plotDisliked = true,
                        )
                        dropOffCandidate = null
                        toastHost.show("${dropAiName}记下了，以后少推这类口味")
                    },
                    onSourceLag = {
                        AiMemoryStore.recordDropOffReason(
                            applicationContext,
                            activeDropOff.movie.title,
                            activeDropOff.movie.genres,
                            plotDisliked = false,
                        )
                        dropOffCandidate = null
                        toastHost.show("${dropAiName}懂了，不扣它的分，下次帮你换流畅线路")
                    },
                    onDismiss = { dropOffCandidate = null },
                )
            }
            watchReport?.let { report -> WatchReportOverlay(
                visible = watchReportVisible && !fullscreen && !inPipMode,
                report = report,
                appearance = appearance,
                reducedMotion = reducedMotion,
                onDismiss = { watchReportVisible = false },
                onAnnual = { watchReportVisible = false; annualVisible = true },
                onOpenMovieId = { targetId ->
                    watchReportVisible = false
                    pendingOpenMovieId = targetId
                },
                onClearStats = {
                    watchStatsStore.clearAll()
                    toastHost.show("已清空观影统计")
                },
                onNotice = toastHost::show,
                modifier = Modifier.matchParentSize(),
            ) }
            }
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
            if (showOverlayPermissionGuide) {
                val pipSupported = canUsePip()
                GlassConfirmDialog(
                    title = "开启自由悬浮小窗",
                    body = "授予「显示在其他应用上层」权限后，可使用可自由缩放、内嵌字幕、进度拖动与贴边听剧的液态玻璃悬浮小窗。",
                    secondaryNote = if (pipSupported) "如暂不想授权，也可以直接改用系统画中画继续观看。" else null,
                    confirmLabel = "去授权悬浮窗",
                    dismissLabel = if (pipSupported) "改用系统画中画" else "暂不开启",
                    onDismiss = { showOverlayPermissionGuide = false },
                    onDismissButton = {
                        showOverlayPermissionGuide = false
                        if (pipSupported) enterPipNow()
                    },
                    onConfirm = {
                        showOverlayPermissionGuide = false
                        requestOverlayPermissionFlow()
                    },
                )
            }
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
                                playbackSession.suppressHistoryForDeleted(null)
                                withContext(Dispatchers.IO) {
                                    AppBackupManager.restoreToPreferences(applicationContext, snapshot)
                                }
                                firstUse = false
                                repository.reloadFromPreferences()
                                appearance.reloadFromPreferences()
                                collectionsStore.reloadFromPreferences()
                                recommendationFeedback.reloadFromPreferences()
                                momentBookmarksStore.reloadFromPreferences()
                                tickets.reload()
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
            val integrityReport by produceState(
                initialValue = AppIntegrityReport(AppIntegrityStatus.COMMUNITY_BUILD),
                key1 = applicationContext,
            ) {
                value = withContext(Dispatchers.IO) { AppIntegrityGuard.verify(applicationContext) }
            }
            var tamperDialogDismissed by rememberSaveable { mutableStateOf(false) }
            if (!fullscreen && !inPipMode && integrityReport.status == AppIntegrityStatus.TAMPERED) {
                TamperedBuildWarningBanner(
                    report = integrityReport,
                    modifier = Modifier.align(Alignment.TopCenter),
                )
                if (!tamperDialogDismissed) {
                    GlassConfirmDialog(
                        title = "检测到非官方篡改安装包",
                        body = "当前安装包未通过正版签名校验（${integrityReport.reasons.joinToString("；")}），可能被第三方植入了广告、付费弹窗或恶意代码。",
                        secondaryNote = "墨映（Moying）永久免费无广告、遵循 PolyForm Noncommercial 1.0.0 非商业协议，官方唯一发布仓库：github.com/Irolumn/moying-android。切勿向任何渠道付费购买！",
                        confirmLabel = "我已知晓风险",
                        dismissLabel = "退出应用",
                        onDismiss = { tamperDialogDismissed = true },
                        onDismissButton = { finish() },
                        onConfirm = { tamperDialogDismissed = true },
                    )
                }
            }
            AppToastOverlay(
                toastHost = toastHost,
                hidden = inPipMode,
                reducedMotion = reducedMotion,
                bottomPadding = if (fullscreen || playerOpen) navBarBottom + Theme.Space.XXLarge else pageBottomPadding + Theme.Space.Medium,
                modifier = Modifier.align(Alignment.BottomCenter),
                glassEnabled = !fullscreen,
            )
            if (opening && !inPipMode && !playerOpen) {
                InkOpening(reducedMotion) { opening = false }
            }
        }
        }
    }
}
