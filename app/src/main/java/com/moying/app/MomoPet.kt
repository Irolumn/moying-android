package com.moying.app

import android.content.Context
import android.content.SharedPreferences
import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.widget.Toast
import androidx.compose.animation.core.Animatable
import androidx.compose.animation.core.LinearEasing
import androidx.compose.animation.core.spring
import androidx.compose.animation.core.tween
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.ExperimentalFoundationApi
import androidx.compose.foundation.combinedClickable
import androidx.compose.foundation.gestures.detectDragGestures
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.layout.*
import androidx.compose.runtime.*
import androidx.compose.ui.AbsoluteAlignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.FilterQuality
import androidx.compose.ui.graphics.ImageBitmap
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.graphics.drawscope.withTransform
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.layout.boundsInRoot
import androidx.compose.ui.layout.onGloballyPositioned
import androidx.compose.ui.layout.positionInRoot
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.LocalWindowInfo
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.IntOffset
import androidx.compose.ui.unit.IntSize
import androidx.compose.ui.unit.dp
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.isActive
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.collectLatest
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import java.util.concurrent.ConcurrentHashMap
import kotlin.random.Random
import kotlin.math.roundToInt

internal const val MOMO_SHEET_CELL_PX = 128
internal const val MOMO_AVATAR_CELL_PX = 64
internal const val MOMO_FRAME_DURATION_MS = 125L
internal const val MOMO_AVATARS_ASSET_PATH = "momo/momo_avatars.webp"

/**
 * 墨墨二次元像素少女动作精灵表清单（128×128 统一脚底基线对齐，无损透明 WebP，Meowa Pixel V2 + Anim V2 精绘）。
 * 所有精灵表默认微侧朝右（金星发夹在左），贴手机左边缘时原向朝内看片，贴右边缘时零分配水平镜像朝内。
 */
internal enum class MomoPetAction(
    val assetPath: String,
    val frameCount: Int,
    val frameDurationMs: Long = MOMO_FRAME_DURATION_MS,
) {
    IDLE("momo/momo_idle.webp", 16),
    WAVE("momo/momo_wave.webp", 16),
    POPCORN("momo/momo_popcorn.webp", 16),
    LIFTED("momo/momo_lifted.webp", 12),
    WALK("momo/momo_walk.webp", 16, 95L),
}

/** 墨墨 64×64 二次元像素少女半身头像表情（供陪看气泡与设置页复用同一张无损精灵表）。 */
internal enum class MomoAvatarMood(val index: Int) {
    IDLE(0),
    WAVE(1),
    POPCORN(2),
    CLAPPER(3),
}

/** 待机日常行为编排：站立呼吸眨眼 → 开心招手 → 捧爆米花陪看，节奏舒缓自然不喧宾夺主。 */
internal val momoIdleRoutine: List<Pair<MomoPetAction, Int>> = listOf(
    MomoPetAction.IDLE to 2,
    MomoPetAction.WAVE to 1,
    MomoPetAction.IDLE to 2,
    MomoPetAction.POPCORN to 2,
    MomoPetAction.IDLE to 3,
    MomoPetAction.WAVE to 1,
)

/** 进程级懒加载无损精灵表缓存：仅在首次绘制时按需于 IO 线程解码，避免重复解包与主线程卡顿。 */
internal object MomoSpriteBank {
    private val sheets = ConcurrentHashMap<String, ImageBitmap>()

    fun cached(assetPath: String): ImageBitmap? = sheets[assetPath]

    suspend fun load(context: Context, assetPath: String): ImageBitmap? {
        sheets[assetPath]?.let { return it }
        return withContext(Dispatchers.IO) {
            sheets[assetPath] ?: runCatching {
                val opts = BitmapFactory.Options().apply {
                    inScaled = false
                    inPreferredConfig = Bitmap.Config.ARGB_8888
                }
                context.applicationContext.assets.open(assetPath).use { stream ->
                    BitmapFactory.decodeStream(stream, null, opts)?.asImageBitmap()
                }
            }.getOrNull()?.also { loaded ->
                sheets.putIfAbsent(assetPath, loaded)
            }
        }
    }
}

internal class MomoPetSettings(context: Context) {
    private val prefs = context.applicationContext.getSharedPreferences("moying-pixel-pet", Context.MODE_PRIVATE)
    var visible by mutableStateOf(prefs.getBoolean("visible", true))
        private set

    var walk by mutableStateOf(prefs.getBoolean("walk", true))
        private set
    var talk by mutableStateOf(prefs.getBoolean("talk", true))
        private set
    var cloud by mutableStateOf(prefs.getBoolean("cloud", false))
        private set
    var allowHistory by mutableStateOf(prefs.getBoolean("historyAllowed", true))
        private set

    fun setWalking(value: Boolean) {
        walk = value
        prefs.edit().putBoolean("walk", value).apply()
    }

    fun setTalking(value: Boolean) {
        talk = value
        prefs.edit().putBoolean("talk", value).apply()
    }

    fun useCloud(value: Boolean) {
        cloud = value
        prefs.edit().putBoolean("cloud", value).apply()
    }

    fun setHistoryAllowed(value: Boolean) {
        allowHistory = value
        prefs.edit().putBoolean("historyAllowed", value).apply()
    }

    fun schedule(prefix: String = "bubble") = PetSchedule(
        prefs.getLong(prefix + "At", 0L), prefs.getLong(prefix + "Day", -1L),
        prefs.getInt(prefix + "Count", 0), prefs.getString(prefix + "Key", null).orEmpty(),
    )

    // Both reservations run on Main. A cancelled HTTP call can still have been billed.
    fun reserveCloud(key: String) = record("request", key)
    fun markShown(key: String) = record("bubble", key)

    private fun record(prefix: String, key: String): Boolean {
        val next = schedule(prefix).afterShowing(key) ?: return false
        prefs.edit().putLong(prefix + "At", next.at).putLong(prefix + "Day", next.day)
            .putInt(prefix + "Count", next.count).putString(prefix + "Key", next.key).apply()
        return true
    }

    fun show(value: Boolean) {
        visible = value
        prefs.edit().putBoolean("visible", value).apply()
    }

    fun initial(width: Float, height: Float) = Offset(
        if (prefs.getBoolean("right", true)) width else 0f,
        height * prefs.getFloat("height", .82f).coerceIn(0f, 1f),
    )

    fun place(right: Boolean, height: Float) {
        prefs.edit().putBoolean("right", right).putFloat("height", height.coerceIn(0f, 1f)).apply()
    }

    @Composable
    fun ObserveVisibility() {
        DisposableEffect(prefs) {
            val listener = SharedPreferences.OnSharedPreferenceChangeListener { p, key ->
                when (key) {
                    "visible" -> visible = p.getBoolean(key, true)
                    "walk" -> walk = p.getBoolean(key, true)
                    "talk" -> talk = p.getBoolean(key, true)
                    "cloud" -> cloud = p.getBoolean(key, false)
                    "historyAllowed" -> allowHistory = p.getBoolean(key, true)
                }
            }
            prefs.registerOnSharedPreferenceChangeListener(listener)
            onDispose { prefs.unregisterOnSharedPreferenceChangeListener(listener) }
        }
    }
}

@Composable
internal fun rememberMomoPetSettings(): MomoPetSettings {
    val context = LocalContext.current.applicationContext
    val settings = remember(context) { MomoPetSettings(context) }
    settings.ObserveVisibility()
    return settings
}

/** 轻量 64×64 二次元像素少女头像（用于陪看气泡动态表情与「墨墨与隐私」设置预览）。 */
@Composable
internal fun MomoPixelAvatar(
    modifier: Modifier = Modifier,
    mood: MomoAvatarMood = MomoAvatarMood.IDLE,
    mirror: Boolean = false,
) {
    val context = LocalContext.current.applicationContext
    var sheet by remember { mutableStateOf(MomoSpriteBank.cached(MOMO_AVATARS_ASSET_PATH)) }
    LaunchedEffect(context) {
        if (sheet == null) sheet = MomoSpriteBank.load(context, MOMO_AVATARS_ASSET_PATH)
    }
    Canvas(modifier) {
        val dst = IntSize(size.width.roundToInt().coerceAtLeast(1), size.height.roundToInt().coerceAtLeast(1))
        val avatarSheet = sheet
        if (avatarSheet != null) {
            val srcOffset = IntOffset(mood.index * MOMO_AVATAR_CELL_PX, 0)
            val srcSize = IntSize(MOMO_AVATAR_CELL_PX, MOMO_AVATAR_CELL_PX)
            if (mirror) {
                withTransform({ scale(-1f, 1f, pivot = Offset(size.width * 0.5f, size.height * 0.5f)) }) {
                    drawImage(avatarSheet, srcOffset = srcOffset, srcSize = srcSize, dstSize = dst, filterQuality = FilterQuality.None)
                }
            } else {
                drawImage(avatarSheet, srcOffset = srcOffset, srcSize = srcSize, dstSize = dst, filterQuality = FilterQuality.None)
            }
        } else {
            val fallback = if (mirror) PetPose.IDLE.leftSprite else PetPose.IDLE.rightSprite
            drawImage(fallback, srcOffset = IntOffset(10, 0), srcSize = IntSize(32, 32), dstSize = dst, filterQuality = FilterQuality.None)
        }
    }
}

/** 滚动/切页等忙碌态仅暂停散步与气泡，不卸载桌宠本体；只有用户关闭开关或全屏/弹窗遮挡时才隐藏。 */
internal fun shouldPauseMomoAutonomousBehavior(
    isBusy: Boolean,
    windowFocused: Boolean,
    moving: Boolean,
    landingActive: Boolean,
    pressed: Boolean,
): Boolean = isBusy || !windowFocused || moving || landingActive || pressed

@OptIn(ExperimentalFoundationApi::class)
@Composable
internal fun BoxScope.MomoPet(
    bottomInset: Dp,
    modifier: Modifier = Modifier,
    repository: MovieRepository,
    home: HomeState,
    input: PetInput,
    busy: () -> Boolean,
    onFilm: (Movie) -> Unit,
    onOpen: (String?) -> Unit,
) {
    val settings = rememberMomoPetSettings()
    if (!settings.visible) return
    val windowFocused = LocalWindowInfo.current.isWindowFocused
    val latestBusy by rememberUpdatedState(busy)
    val isBusy by remember { derivedStateOf { latestBusy() } }
    val reduced = LocalReducedMotion.current || LocalGlassFeatures.current.lowPower
    val context = LocalContext.current
    val appContext = context.applicationContext
    val haptics = LocalInteractionHaptics.current
    val name = AiPersonaStore.rememberCurrent().displayName
    val side = 84.dp

    // 后台预解码 5 张无损透明像素精灵表（含 Meowa 720p 3D 骨骼走路循环），首帧解码前优雅回退。
    var walkSheet by remember { mutableStateOf(MomoSpriteBank.cached(MomoPetAction.WALK.assetPath)) }
    var idleSheet by remember { mutableStateOf(MomoSpriteBank.cached(MomoPetAction.IDLE.assetPath)) }
    var waveSheet by remember { mutableStateOf(MomoSpriteBank.cached(MomoPetAction.WAVE.assetPath)) }
    var popcornSheet by remember { mutableStateOf(MomoSpriteBank.cached(MomoPetAction.POPCORN.assetPath)) }
    var liftedSheet by remember { mutableStateOf(MomoSpriteBank.cached(MomoPetAction.LIFTED.assetPath)) }
    LaunchedEffect(appContext) {
        if (idleSheet == null) idleSheet = MomoSpriteBank.load(appContext, MomoPetAction.IDLE.assetPath)
        if (walkSheet == null) walkSheet = MomoSpriteBank.load(appContext, MomoPetAction.WALK.assetPath)
        if (waveSheet == null) waveSheet = MomoSpriteBank.load(appContext, MomoPetAction.WAVE.assetPath)
        if (popcornSheet == null) popcornSheet = MomoSpriteBank.load(appContext, MomoPetAction.POPCORN.assetPath)
        if (liftedSheet == null) liftedSheet = MomoSpriteBank.load(appContext, MomoPetAction.LIFTED.assetPath)
    }

    BoxWithConstraints(
        Modifier.fillMaxSize()
            .windowInsetsPadding(WindowInsets.safeDrawing.only(WindowInsetsSides.Horizontal + WindowInsetsSides.Top))
            .padding(start = 4.dp, top = 64.dp, end = 4.dp, bottom = bottomInset + 4.dp)
            .onGloballyPositioned { input.controls.origin = it.positionInRoot() },
        contentAlignment = AbsoluteAlignment.TopLeft,
    ) {
        if (maxWidth < side || maxHeight < side) return@BoxWithConstraints
        val pixels = with(LocalDensity.current) { side.roundToPx() }
        val width = (constraints.maxWidth - pixels).toFloat()
        val height = (constraints.maxHeight - pixels).toFloat()
        val scope = rememberCoroutineScope()
        // Automatic detours are temporary. Scrolling past a button must not overwrite
        // the height chosen by dragging or make subsequent walks drift vertically.
        var preferred by remember(width, height) { mutableStateOf(settings.initial(width, height)) }
        var position by remember(width, height) { mutableStateOf(preferred) }
        var dodging by remember { mutableStateOf(false) }
        var crowded by remember { mutableStateOf(false) }
        var moving by remember { mutableStateOf(false) }
        var settledTick by remember { mutableIntStateOf(0) }
        var landing by remember(width, height, reduced) { mutableStateOf<Job?>(null) }
        var walking by remember(width, height) { mutableStateOf(false) }
        var goingLeft by remember { mutableStateOf(false) }
        var stride by remember { mutableIntStateOf(0) }
        val canTalk = settings.talk && settings.allowHistory && maxWidth >= 244.dp && maxHeight >= 120.dp
        var bubble by remember(input.outside, canTalk, moving, width, height) { mutableStateOf<PetSuggestion?>(null) }
        DisposableEffect(width, height, reduced) {
            onDispose {
                landing?.cancel()
                input.target = androidx.compose.ui.geometry.Rect.Zero
            }
        }
        val right by remember(width, height) { derivedStateOf { position.x >= width * .5f } }

        fun clearSpot(anchor: Offset) =
            input.controls.restingSpot(anchor, width, height, pixels.toFloat())

        val canAdjust = !moving && !walking && landing == null && !input.pressed
        LaunchedEffect(width, height, canAdjust, reduced, isBusy) {
            if (!canAdjust) return@LaunchedEffect
            input.controls.changes.collectLatest {
                // Let layout finish and coalesce scroll/transition callbacks.
                if (isBusy) delay(90) else withFrameNanos { }
                val target = clearSpot(preferred)
                crowded = target == null
                if (target == null) {
                    input.target = androidx.compose.ui.geometry.Rect.Zero
                    bubble = null
                    return@collectLatest
                }
                if (target == position) return@collectLatest
                val from = position
                if (reduced) {
                    position = target
                    return@collectLatest
                }
                input.target = androidx.compose.ui.geometry.Rect.Zero
                dodging = true
                try {
                    Animatable(0f).animateTo(1f, tween(200)) {
                        position = from + (target - from) * value
                    }
                } finally {
                    position = target
                    dodging = false
                }
            }
        }

        fun settle() {
            moving = false
            val from = position
            preferred = from.copy(x = if (right) width else 0f)
            settings.place(right, from.y / height.coerceAtLeast(1f))
            val end = clearSpot(preferred) ?: preferred
            if (reduced) {
                position = end
            } else {
                landing = scope.launch {
                    Animatable(0f).animateTo(1f, spring(dampingRatio = .86f, stiffness = 390f)) {
                        position = from + (end - from) * value.coerceIn(0f, 1f)
                    }
                    settledTick++
                    landing = null
                }
            }
        }

        val canWalk = !reduced && settings.walk && width >= pixels
        val free = !shouldPauseMomoAutonomousBehavior(
            isBusy = isBusy,
            windowFocused = windowFocused,
            moving = moving,
            landingActive = landing != null || dodging || crowded,
            pressed = input.pressed,
        )
        LaunchedEffect(isBusy, windowFocused) {
            if (isBusy || !windowFocused) bubble = null
        }
        LaunchedEffect(bubble) {
            if (bubble == null) return@LaunchedEffect
            delay(7_000)
            // Let a press that began on this invitation finish before changing its destination.
            snapshotFlow { input.pressed }.first { !it }
            bubble = null
        }
        LaunchedEffect(free, input.outside, width, height, canWalk, canTalk, settings.cloud, AiMemoryStore.generation) {
            if (!free || (!canWalk && !canTalk)) return@LaunchedEffect
            var firstTrip = true
            while (isActive) {
                delay(if (firstTrip) Random.nextLong(8_000, 13_000) else Random.nextLong(62_000, 99_000))
                if (canWalk && bubble == null && android.os.SystemClock.uptimeMillis() >= input.nextWalk) {
                    val idle = idleSheet
                    if (walkSheet == null) {
                        walkSheet = MomoSpriteBank.load(appContext, MomoPetAction.WALK.assetPath)
                            ?: idle?.let { momoWalkingSheet(it) }
                    }
                    val activeWalk = walkSheet
                    val destination = preferred.copy(x = if (right) 0f else width)
                    val end = clearSpot(destination)
                    if (activeWalk != null && end != null && end.x == destination.x) {
                        val from = position
                        goingLeft = right
                        // Meowa 16 帧走路精灵表内置完整 2 组左右步态，按步幅匹配移动速度避免滑步。
                        val sheetFrames = (activeWalk.width / MOMO_SHEET_CELL_PX).coerceAtLeast(1)
                        val stepFrames = if (sheetFrames >= MomoPetAction.WALK.frameCount) MomoPetAction.WALK.frameCount else WALK_FRAMES
                        val cycles = if (stepFrames >= MomoPetAction.WALK.frameCount) {
                            (width / pixels * 0.72f).roundToInt().coerceIn(2, 10)
                        } else {
                            (width / pixels * 2.9f).roundToInt().coerceIn(3, 15)
                        }
                        val totalFrames = cycles * stepFrames
                        val frameDurationMs = if (stepFrames >= MomoPetAction.WALK.frameCount) {
                            MomoPetAction.WALK.frameDurationMs.toInt()
                        } else 95
                        stride = 0
                        input.target = androidx.compose.ui.geometry.Rect.Zero
                        input.nextWalk = android.os.SystemClock.uptimeMillis() + 60_000L
                        walking = true
                        try {
                            Animatable(0f).animateTo(1f, tween(totalFrames * frameDurationMs, easing = LinearEasing)) {
                                stride = (value * totalFrames).toInt() % stepFrames
                                position = from + (end - from) * value
                            }
                        } finally {
                            // A touch cancels the crossing. Never leave a clickable pet mid-list.
                            val landedRight = position.x >= width / 2f
                            preferred = preferred.copy(x = if (landedRight) width else 0f)
                            position = clearSpot(preferred) ?: preferred
                            settings.place(landedRight, preferred.y / height.coerceAtLeast(1f))
                            walking = false
                        }
                    }
                }
                if (canTalk) {
                    delay(if (firstTrip) 13_000L else 9_000L)
                    val topic = choosePetTopic(appContext, repository, home, settings, input.lastLines)
                    if (topic != null && !input.pressed && settings.markShown(topic.key)) {
                        input.lastLines = (input.lastLines + topic.text).takeLast(3)
                        bubble = topic
                    }
                }
                firstTrip = false
            }
        }

        val active = !walking && !crowded && !reduced && windowFocused
        var currentAction by remember { mutableStateOf(MomoPetAction.IDLE) }
        var frameIndex by remember { mutableIntStateOf(0) }

        LaunchedEffect(active, moving, settledTick, bubble) {
            if (bubble != null && active) {
                currentAction = MomoPetAction.WAVE
                for (f in 0 until MomoPetAction.WAVE.frameCount) {
                    frameIndex = f
                    delay(MomoPetAction.WAVE.frameDurationMs)
                }
                currentAction = MomoPetAction.IDLE
                frameIndex = 0
                return@LaunchedEffect
            }
            if (moving && !reduced) {
                currentAction = MomoPetAction.LIFTED
                frameIndex = 0
                while (true) {
                    delay(MomoPetAction.LIFTED.frameDurationMs)
                    frameIndex = (frameIndex + 1) % MomoPetAction.LIFTED.frameCount
                }
            }
            if (!active) {
                currentAction = MomoPetAction.IDLE
                frameIndex = 0
                return@LaunchedEffect
            }
            if (settledTick > 0 && !walking) {
                // 拖动拎起松手贴边后，开心招手一轮致意再切回日常待机循环。
                currentAction = MomoPetAction.WAVE
                for (f in 0 until MomoPetAction.WAVE.frameCount) {
                    frameIndex = f
                    delay(MomoPetAction.WAVE.frameDurationMs)
                }
            }
            while (true) {
                for ((action, loops) in momoIdleRoutine) {
                    currentAction = action
                    repeat(loops) {
                        for (f in 0 until action.frameCount) {
                            frameIndex = f
                            delay(action.frameDurationMs)
                        }
                    }
                }
            }
        }

        // Leave both the controls and their labels clear until an edge is free.
        if (crowded) return@BoxWithConstraints
        val invitation = bubble
        if (invitation != null) PetBubble(invitation, name, position, right)

        // Restrict the touch target to her figure. Walking sprites have no pointer handlers.
        val canTouch = !walking && !dodging
        val touch = if (!canTouch) Modifier else modifier
                .onGloballyPositioned { input.target = it.boundsInRoot() }
                .semantics { contentDescription = invitation?.text ?: "$name，二次元像素少女桌宠" }
                .pointerInput(width, height, reduced) {
                    detectDragGestures(
                        onDragStart = { landing?.cancel(); moving = true },
                        onDragCancel = { settle() },
                        onDragEnd = { settle() },
                    ) { change, shift ->
                        change.consume()
                        position = Offset(
                            (position.x + shift.x).coerceIn(0f, width),
                            (position.y + shift.y).coerceIn(0f, height),
                        )
                    }
                }
                .combinedClickable(
                    interactionSource = remember { MutableInteractionSource() },
                    indication = null,
                    role = Role.Button,
                    onClickLabel = if (invitation?.movie == null) "打开$name" else "查看影片详情",
                    onClick = {
                        haptics.tap()
                        val film = invitation?.movie
                        if (film != null) onFilm(film) else onOpen(invitation?.prompt?.replaceFirst("墨墨，", "$name，"))
                    },
                    onLongClickLabel = "隐藏桌宠",
                    onLongClick = {
                        haptics.hold()
                        settings.show(false)
                        Toast.makeText(context, "已隐藏桌宠，可在「墨墨与隐私」里重新开启", Toast.LENGTH_SHORT).show()
                    },
                )
        Box(
            Modifier.absoluteOffset { IntOffset(position.x.roundToInt(), position.y.roundToInt()) }.size(side)
        ) {
            if (canTouch) Box(Modifier.align(androidx.compose.ui.Alignment.Center).size(52.dp, 72.dp).then(touch))
            Canvas(Modifier.matchParentSize()) {
                val activeSheet = if (walking) walkSheet else when (currentAction) {
                    MomoPetAction.IDLE -> idleSheet
                    MomoPetAction.WAVE -> waveSheet ?: idleSheet
                    MomoPetAction.POPCORN -> popcornSheet ?: idleSheet
                    MomoPetAction.LIFTED -> liftedSheet ?: idleSheet
                    MomoPetAction.WALK -> walkSheet ?: idleSheet
                }
                val dst = IntSize(pixels, pixels)
                if (activeSheet != null) {
                    val maxFrames = (activeSheet.width / MOMO_SHEET_CELL_PX).coerceAtLeast(1)
                    val safeFrame = (if (walking) stride else frameIndex).coerceIn(0, maxFrames - 1)
                    val srcOffset = IntOffset(safeFrame * MOMO_SHEET_CELL_PX, 0)
                    val srcSize = IntSize(MOMO_SHEET_CELL_PX, MOMO_SHEET_CELL_PX)
                    // 精灵表默认微侧朝右：靠左边缘时原向朝右看片，靠右边缘时镜像朝左看片。
                    val mirror = if (walking) goingLeft else right
                    if (mirror) {
                        withTransform({ scale(-1f, 1f, pivot = Offset(pixels * 0.5f, pixels * 0.5f)) }) {
                            drawImage(activeSheet, srcOffset = srcOffset, srcSize = srcSize, dstSize = dst, filterQuality = FilterQuality.None)
                        }
                    } else {
                        drawImage(activeSheet, srcOffset = srcOffset, srcSize = srcSize, dstSize = dst, filterQuality = FilterQuality.None)
                    }
                } else {
                    val fallbackPose = when (currentAction) {
                        MomoPetAction.IDLE -> PetPose.IDLE
                        MomoPetAction.WAVE -> PetPose.WAVE
                        MomoPetAction.POPCORN -> PetPose.POPCORN
                        MomoPetAction.LIFTED -> PetPose.LIFTED
                        MomoPetAction.WALK -> PetPose.IDLE
                    }
                    val fallback = if (right) fallbackPose.rightSprite else fallbackPose.leftSprite
                    drawImage(fallback, dstSize = dst, filterQuality = FilterQuality.None)
                }
            }
        }
    }
}

internal const val PET_SPRITE_SIZE = 48

/** 轻量内置 48×48 程序化像素少女兜底帧（仅在精灵表首帧解码前或异常时回退使用）。 */
internal enum class PetPose {
    IDLE, INHALE, BLINK, GAZE, WAVE, HELLO, POPCORN, SPARKLE, SLEEPY, LIFTED;

    val rightSprite by lazy { sprite(false) }
    val leftSprite by lazy { sprite(true) }

    private fun sprite(mirror: Boolean) =
        Bitmap.createBitmap(petPixels(this, mirror), PET_SPRITE_SIZE, PET_SPRITE_SIZE, Bitmap.Config.ARGB_8888)
            .asImageBitmap()
}

private val petPalette = mapOf(
    '#' to 0xff1d1730.toInt(), 'x' to 0xff6e4a56.toInt(), 'D' to 0xff261f47.toInt(),
    'H' to 0xff3c326b.toInt(), 'h' to 0xff5d5199.toInt(), 'L' to 0xff9489d6.toInt(),
    'S' to 0xffd8d2ff.toInt(), 'f' to 0xfffff3ea.toInt(), 'F' to 0xfffde0ce.toInt(),
    's' to 0xffe6b6a0.toInt(), 'p' to 0xffff9eb8.toInt(), 'u' to 0xffd67a84.toInt(),
    'P' to 0xffec6082.toInt(), 'W' to 0xffffffff.toInt(), 'K' to 0xff1b1634.toInt(),
    'e' to 0xff265688.toInt(), 'E' to 0xff45d5cf.toInt(), 'c' to 0xffb8fff8.toInt(),
    'R' to 0xff9e2624.toInt(), 'r' to 0xffd94138.toInt(), 'q' to 0xfffa7b6b.toInt(),
    'Y' to 0xffe5aa3c.toInt(), 'y' to 0xffffe78a.toInt(), 'w' to 0xfffffdf7.toInt(),
    'g' to 0xffdcd4ca.toInt(), 'n' to 0xff272448.toInt(), 'N' to 0xff3f3c70.toInt(),
    'b' to 0xff6864a8.toInt(), 'm' to 0xff68e8dc.toInt(), 'o' to 0xfffff7ce.toInt(),
    'O' to 0xfff0c15e.toInt(), '_' to 0x3a1d1730,
)

internal fun petPixels(pose: PetPose, mirror: Boolean): IntArray {
    val n = PET_SPRITE_SIZE
    val pixels = IntArray(n * n)
    fun stamp(x: Int, y: Int, vararg art: String) {
        art.forEachIndexed { row, line ->
            val py = y + row
            if (py !in 0 until n) return@forEachIndexed
            line.forEachIndexed { col, token ->
                val px = x + col
                if (px !in 0 until n) return@forEachIndexed
                petPalette[token]?.let { pixels[py * n + px] = it }
            }
        }
    }

    val lifted = pose == PetPose.LIFTED
    val waving = pose == PetPose.WAVE || pose == PetPose.HELLO
    val breath = pose == PetPose.INHALE || pose == PetPose.WAVE || pose == PetPose.SPARKLE
    val y = if (lifted) -1 else if (breath) 0 else 1

    if (lifted) stamp(18, 46, "..________..", "____________")
    else stamp(15, 45, "...____________...", "__________________", "...____________...")

    if (lifted) {
        stamp(9, y + 21,
            "...########################...",
            "..#DHHHHHHHHHHHHHHHHHHHHHHHD#.",
            ".#DHhHDDDDDDDDDDDDDDDDDDHhHD#.",
            ".#DHHDDDDDDDDDDDDDDDDDDDDHHD#.",
            "#DHhHDDDDDDDDDDDDDDDDDDDDHhHD#",
            "#DHHh#DDDDDDDDDDDDDDDDDD#hHHD#",
            "#DHD#..################..#DHD#",
            ".#DD#....................#DD#.",
            "..##......................##..",
        )
    } else {
        stamp(10, y + 21,
            "..########################..",
            ".#DHHHHHHHHHHHHHHHHHHHHHHHD#",
            ".#DHhHDDDDDDDDDDDDDDDDDDHhHD#",
            ".#DHHDDDDDDDDDDDDDDDDDDDDHHD#",
            ".#DHhHDDDDDDDDDDDDDDDDDDHhHD#",
            "..#DHHDDDDDDDDDDDDDDDDDDHHD#",
            "..#DHhDDDDDDDDDDDDDDDDDDhHD#",
            "..#DHD#................#DHD#",
            "...#DD#................#DD#.",
            "....##..................##..",
        )
    }

    if (lifted) {
        stamp(16, y + 39,
            "..#Fs#......#sF#..",
            ".#Fss#......#ssF#.",
            ".#wg##......##gw#.",
            "#wwg#........#gww#",
            "#nnn#........#nnn#",
            ".###..........###.",
        )
    } else {
        stamp(18, y + 39,
            ".#Fs#..#sF#.",
            ".#Fs#..#sF#.",
            ".#wg#..#gw#.",
            ".#ww#..#ww#.",
            "#nnn#..#nnn#",
            ".####..####.",
        )
    }

    stamp(15, y + 33,
        "....##########....",
        "...#nNNbNNbNNn#...",
        "..#nNNbNNNNbNNn#..",
        ".#nNNbNNbbNNbNNn#.",
        ".#nmmwmmmmmmwmmn#.",
        ".#nnnnnnnnnnnnnn#.",
        "..##############..",
    )

    stamp(16, y + 25,
        ".....#ssss#.....",
        "...##wwggww##...",
        "..#NNw#rr#wNN#..",
        ".#NNbw#qr#wbNN#.",
        ".#NNb#RrR#wbNN#.",
        ".#NNb#rwwr#bNN#.",
        ".#NNb#wggw#bNN#.",
        "..#Nn#wwww#nN#..",
        "...##########...",
    )

    if (!waving && !lifted && pose != PetPose.POPCORN && pose != PetPose.SPARKLE) {
        stamp(14, y + 27,
            ".#NN#........#NN#.",
            "#NbN#........#NbN#",
            "#Nww#........#wwN#",
            ".#fF#........#Ff#.",
            "..##..........##..",
        )
    }

    when {
        waving || lifted || pose == PetPose.SPARKLE -> stamp(21, y, "..####.", ".#hLLh#", "#hH##..")
        breath -> stamp(22, y + 1, ".####.", "#hLh#.", "#H#...")
        else -> stamp(22, y + 1, "..###.", ".#hLh#", "#HH#..")
    }

    stamp(10, y + 3,
        "........############........",
        "......##HHhhHHHHhhHH##......",
        "....##HHhhLLLLLLLLhhHH##....",
        "...#HHhhLLSSLLLLSSLLhhHH#...",
        "..#HHhhLLhhHHHHHHhhLLhhHH#..",
        "..#HHhHHHhhHHHHHHhhHHHhHH#..",
        ".#DHhHHHHHhHHHHHHhHHHHHhHD#.",
        ".#DHHHHHHHhHHDHHhHHHHHHHHD#.",
        ".#DHHHHhHHDH#DH#HDHhHHHHHD#.",
        ".#DHHHD#hHD#sF#D#DHh#DHHHD#.",
        ".#DHHHD#s#fFssFf#s#f#DHHHD#.",
        ".#DHHHD#ffFFFFFFFFff#DHHHD#.",
        ".#DHHHD#FFFFFFFFFFFF#DHHHD#.",
        ".#DHHHD#FFFFFFFFFFFF#DHHHD#.",
        ".#DHHHD#FFFFFFFFFFFF#DHHHD#.",
        ".#DHHHD#FFFFFFFFFFFF#DHHHD#.",
        ".#DHHHD#FFFFFFFFFFFF#DHHHD#.",
        ".#DHHHD#sFFFFFFFFFFs#DHHHD#.",
        ".#DHHHDx#sFFFFFFFFs#xDHHHD#.",
        "..#DHHD.#xxFFFFFFxx#.DHHD#..",
        "..#DHH#...xxxxxxxx...#HHD#..",
        "...#DH#..............#HD#...",
    )
    stamp(16, y + 14, "s", "s", "s", "s", "s", "s")
    stamp(31, y + 14, "s", "s", "s", "s", "s", "s")

    stamp(30, y + 4,
        ".###...###.",
        "#qrr###rrq#",
        "#rqR#q#Rqr#",
        ".##Rr#rR##.",
        "...#r#r#...",
        "...#R.#R#..",
        "....#..##..",
    )
    stamp(13, y + 9, ".#y#.", "#yWy#", ".#Y#.")

    val gazeShift = if (pose == PetPose.GAZE) -1 else 0
    val lx = 18 + gazeShift
    val rx = 26 + gazeShift
    when (pose) {
        PetPose.BLINK -> {
            stamp(lx, y + 17, "KKKK", ".KK.")
            stamp(rx, y + 17, "KKKK", ".KK.")
        }
        PetPose.SLEEPY -> {
            stamp(lx, y + 16, "KKKK", "KeEK", ".cc.")
            stamp(rx, y + 16, "KKKK", "KeEK", ".cc.")
        }
        PetPose.WAVE -> {
            stamp(lx, y + 16, ".KK.", "K..K")
            stamp(rx, y + 16, ".KK.", "K..K")
        }
        PetPose.HELLO -> {
            stamp(lx, y + 15, "KKKK", "KWeK", "KeEK", "KEcW")
            stamp(rx, y + 16, ".KK.", "K..K")
        }
        PetPose.SPARKLE -> {
            stamp(lx, y + 15, "KKKK", "KWYK", "KyWK", "KYyK")
            stamp(rx, y + 15, "KKKK", "KWYK", "KyWK", "KYyK")
        }
        PetPose.LIFTED -> {
            stamp(lx, y + 15, "KKKK", "KWWK", "KeEK", "KccW")
            stamp(rx, y + 15, "KKKK", "KWWK", "KeEK", "KccW")
        }
        else -> {
            stamp(lx, y + 15, "KKKK", "KWeK", "KeEK", "KEcW")
            stamp(rx, y + 15, "KKKK", "KWeK", "KeEK", "KEcW")
        }
    }

    if (lifted || pose == PetPose.POPCORN || waving) stamp(17, y + 19, "ppp........ppp")
    else stamp(17, y + 19, "pp..........pp")

    when (pose) {
        PetPose.HELLO, PetPose.SPARKLE -> stamp(23, y + 20, "PP", "up")
        PetPose.WAVE -> stamp(23, y + 20, "PP")
        PetPose.LIFTED -> stamp(23, y + 20, "PP", "uu")
        PetPose.POPCORN -> stamp(23, y + 20, "Pu")
        else -> stamp(23, y + 20, "uu")
    }

    when (pose) {
        PetPose.WAVE -> {
            stamp(8, y + 20, ".###....", "#fFF#...", "#FFs#...", ".#wwN#..", "..#bNN#.", "...#NN#.", "....##..")
            stamp(30, y + 27, "#NN#.", "#NbN#", ".#ww#", ".#Ff#", "..##.")
        }
        PetPose.HELLO -> {
            stamp(7, y + 17, ".###.....", "#fFF#....", "#FFs#....", ".#wwN#...", "..#bNN#..", "...#bNN#.", "....#NN#.", ".....##..")
            stamp(30, y + 26, "#NN#..", ".#bNN#", "..#ww#", "..#Ff#", "...##.")
        }
        PetPose.LIFTED -> {
            stamp(8, y + 21, ".###....", "#fFF#...", "#wwN#...", ".#bNN#..", "..###...")
            stamp(32, y + 21, "....###.", "...#FFf#", "...#Nww#", "..#NNb#.", "...###..")
        }
        PetPose.SPARKLE -> {
            stamp(14, y + 27, ".#NN#........#NN#.", "#NbN#........#NbN#", ".#ww#fF#..#Ff#ww#.", "..##.########.##..")
        }
        PetPose.POPCORN -> {
            stamp(14, y + 27, ".#NN#........#NN#.", "#NbN#........#NbN#", ".#ww#........#ww#.")
            stamp(18, y + 24, "..###.###..", ".#ooO#Ooo#.", "#ooOooOoOo#", "#OoooOoooO#", "#rwrwrwrwr#", "#rwrwrwrwr#", ".#rwrwrwr#.", ".#RwrwrwR#.", "..#######..")
            stamp(16, y + 29, "#fF#........#Ff#", ".##..........##.")
            stamp(26, y + 22, "o")
        }
        else -> Unit
    }

    when (pose) {
        PetPose.WAVE -> stamp(4, y + 9, "..y..", ".yWy.", "yWWWy", ".yWy.", "..y..")
        PetPose.HELLO -> {
            stamp(3, y + 6, ".P.P.", "PPPPP", ".PPP.", "..P..")
            stamp(40, y + 15, ".y.", "yWy", ".y.")
        }
        PetPose.SPARKLE -> {
            stamp(4, y + 7, "..y..", ".yWy.", "yWWWy", ".yWy.", "..y..")
            stamp(40, y + 13, ".y.", "yWy", ".y.")
            stamp(6, y + 22, ".y.", "yWy", ".y.")
        }
        PetPose.SLEEPY -> {
            stamp(4, y + 7, "ccc", "..c", ".c.", "ccc")
            stamp(9, y + 3, "cc", ".c", "cc")
        }
        PetPose.LIFTED -> stamp(40, y + 14, ".c.", "cWc", "ccc", ".c.")
        else -> stamp(5, y + 9, ".y.", "yWy", ".y.")
    }

    if (mirror) {
        for (row in 0 until n) pixels.reverse(row * n, (row + 1) * n)
    }

    val outline = petPalette['#']!!
    val rim = 0xc4faf6ff.toInt()
    val snapshot = pixels.copyOf()
    for (py in 1 until n - 1) {
        val rowOffset = py * n
        for (px in 1 until n - 1) {
            val idx = rowOffset + px
            if (snapshot[idx] != 0) continue
            if (snapshot[idx - n] == outline || snapshot[idx + n] == outline ||
                snapshot[idx - 1] == outline || snapshot[idx + 1] == outline
            ) {
                pixels[idx] = rim
            }
        }
    }
    return pixels
}
