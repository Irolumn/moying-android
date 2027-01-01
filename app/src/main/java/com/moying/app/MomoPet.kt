package com.moying.app

import android.content.Context
import android.content.SharedPreferences
import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.widget.Toast
import androidx.compose.animation.core.Animatable
import androidx.compose.animation.core.FastOutSlowInEasing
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
import androidx.compose.ui.geometry.CornerRadius
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Rect
import androidx.compose.ui.geometry.RoundRect
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.ClipOp
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.FilterQuality
import androidx.compose.ui.graphics.ImageBitmap
import androidx.compose.ui.graphics.Path
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.graphics.drawscope.clipPath
import androidx.compose.ui.graphics.drawscope.withTransform
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.layout.boundsInRoot
import androidx.compose.ui.layout.onGloballyPositioned
import androidx.compose.ui.layout.positionInRoot
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.LocalLayoutDirection
import androidx.compose.ui.platform.LocalWindowInfo
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.IntOffset
import androidx.compose.ui.unit.IntSize
import androidx.compose.ui.unit.dp
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.collectLatest
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import java.util.concurrent.ConcurrentHashMap
import kotlin.math.abs
import kotlin.math.roundToInt
import kotlin.math.sin
import kotlin.random.Random

internal const val MOMO_SHEET_CELL_PX = 128
internal const val MOMO_AVATAR_CELL_PX = 64
internal const val MOMO_FRAME_DURATION_MS = 125L
internal const val MOMO_AVATARS_ASSET_PATH = "momo/momo_avatars.webp"

/**
 * 墨墨二次元像素少女动作精灵表清单（128×128 统一接触线对齐，无损透明 WebP，Meowa Pixel V2 + 720p 精绘）。
 * 所有精灵表默认微侧朝右（金星发夹在左），贴右边缘或向左行动时零分配水平镜像。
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
    JUMP("momo/momo_jump.webp", 16, 75L),
    SIT("momo/momo_sit.webp", 16, 130L),
    PEEK("momo/momo_peek.webp", 16, 130L),
    CLIMB("momo/momo_climb.webp", 16, 85L),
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
    var activityLevel by mutableStateOf(MomoActivityLevel.fromKey(prefs.getString("activityLevel", null)))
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

    fun chooseActivityLevel(level: MomoActivityLevel) {
        activityLevel = level
        prefs.edit().putString("activityLevel", level.key).apply()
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
                    "activityLevel" -> activityLevel = MomoActivityLevel.fromKey(p.getString(key, null))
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

/** 滚动/切页等忙碌态仅暂停自主决策与气泡，不卸载桌宠本体；只有用户关闭开关或全屏/弹窗遮挡时才隐藏。 */
internal fun shouldPauseMomoAutonomousBehavior(
    isBusy: Boolean,
    windowFocused: Boolean,
    moving: Boolean,
    landingActive: Boolean,
    pressed: Boolean,
): Boolean = isBusy || !windowFocused || moving || landingActive || pressed

private enum class MomoMode {
    EDGE_IDLE,
    LEDGE_IDLE,
    LEDGE_WALK,
    LEDGE_SIT,
    LEDGE_PEEK,
    CLIMBING,
    JUMPING,
    DRAGGING,
    DROPPING,
}

@OptIn(ExperimentalFoundationApi::class)
@Composable
internal fun BoxScope.MomoPet(
    bottomInset: Dp,
    modifier: Modifier = Modifier,
    safeStartInset: Dp = 0.dp,
    activePageId: String = MOMO_PAGE_HOME,
    repository: MovieRepository,
    home: HomeState,
    input: PetInput,
    scrollBusy: () -> Boolean = { false },
    busy: () -> Boolean,
    onFilm: (Movie) -> Unit,
    onOpen: (String?) -> Unit,
) {
    val settings = rememberMomoPetSettings()
    if (!settings.visible) return
    val windowFocused = LocalWindowInfo.current.isWindowFocused
    val latestScrollBusy by rememberUpdatedState(scrollBusy)
    val latestBusy by rememberUpdatedState(busy)
    val isScrolling by remember { derivedStateOf { latestScrollBusy() } }
    val isTransitionBusy by remember { derivedStateOf { latestBusy() } }
    val reduced = LocalReducedMotion.current || LocalGlassFeatures.current.lowPower
    val context = LocalContext.current
    val appContext = context.applicationContext
    val haptics = LocalInteractionHaptics.current
    val name = AiPersonaStore.rememberCurrent().displayName
    val side = 84.dp

    // 后台按需加载全部 9 套无损像素精灵表，首帧解码前优雅回退。
    var idleSheet by remember { mutableStateOf(MomoSpriteBank.cached(MomoPetAction.IDLE.assetPath)) }
    var walkSheet by remember { mutableStateOf(MomoSpriteBank.cached(MomoPetAction.WALK.assetPath)) }
    var jumpSheet by remember { mutableStateOf(MomoSpriteBank.cached(MomoPetAction.JUMP.assetPath)) }
    var sitSheet by remember { mutableStateOf(MomoSpriteBank.cached(MomoPetAction.SIT.assetPath)) }
    var peekSheet by remember { mutableStateOf(MomoSpriteBank.cached(MomoPetAction.PEEK.assetPath)) }
    var climbSheet by remember { mutableStateOf(MomoSpriteBank.cached(MomoPetAction.CLIMB.assetPath)) }
    var waveSheet by remember { mutableStateOf(MomoSpriteBank.cached(MomoPetAction.WAVE.assetPath)) }
    var popcornSheet by remember { mutableStateOf(MomoSpriteBank.cached(MomoPetAction.POPCORN.assetPath)) }
    var liftedSheet by remember { mutableStateOf(MomoSpriteBank.cached(MomoPetAction.LIFTED.assetPath)) }
    LaunchedEffect(appContext) {
        if (idleSheet == null) idleSheet = MomoSpriteBank.load(appContext, MomoPetAction.IDLE.assetPath)
        if (walkSheet == null) walkSheet = MomoSpriteBank.load(appContext, MomoPetAction.WALK.assetPath)
        if (jumpSheet == null) jumpSheet = MomoSpriteBank.load(appContext, MomoPetAction.JUMP.assetPath)
        if (sitSheet == null) sitSheet = MomoSpriteBank.load(appContext, MomoPetAction.SIT.assetPath)
        if (peekSheet == null) peekSheet = MomoSpriteBank.load(appContext, MomoPetAction.PEEK.assetPath)
        if (climbSheet == null) climbSheet = MomoSpriteBank.load(appContext, MomoPetAction.CLIMB.assetPath)
        if (waveSheet == null) waveSheet = MomoSpriteBank.load(appContext, MomoPetAction.WAVE.assetPath)
        if (popcornSheet == null) popcornSheet = MomoSpriteBank.load(appContext, MomoPetAction.POPCORN.assetPath)
        if (liftedSheet == null) liftedSheet = MomoSpriteBank.load(appContext, MomoPetAction.LIFTED.assetPath)
    }

    val density = LocalDensity.current
    val layoutDirection = LocalLayoutDirection.current
    val safeDrawing = WindowInsets.safeDrawing
    val safeTopPx = safeDrawing.getTop(density) + with(density) { 52.dp.toPx() }
    val safeBottomPadPx = safeDrawing.getBottom(density) + with(density) { 4.dp.toPx() }
    val safeLeftPx = safeDrawing.getLeft(density, layoutDirection) + with(density) { (safeStartInset + 4.dp).toPx() }
    val safeRightPadPx = safeDrawing.getRight(density, layoutDirection) + with(density) { 4.dp.toPx() }
    val edgeBottomInsetPx = with(density) { (bottomInset + 4.dp).toPx() }

    var rootOrigin by remember { mutableStateOf(Offset.Zero) }

    BoxWithConstraints(
        Modifier.fillMaxSize().onGloballyPositioned {
            rootOrigin = it.positionInRoot()
            input.controls.origin = rootOrigin
        },
        contentAlignment = AbsoluteAlignment.TopLeft,
    ) {
        val fullW = constraints.maxWidth.toFloat()
        val fullH = constraints.maxHeight.toFloat()
        val spritePx = with(density) { side.toPx() }
        val pixels = with(density) { side.roundToPx() }
        if (fullW < spritePx || fullH < spritePx) return@BoxWithConstraints

        val safeViewport = Rect(
            left = safeLeftPx.coerceIn(0f, (fullW - spritePx).coerceAtLeast(0f)),
            top = safeTopPx.coerceIn(0f, (fullH - spritePx).coerceAtLeast(0f)),
            right = (fullW - safeRightPadPx).coerceAtLeast(safeLeftPx + spritePx),
            bottom = (fullH - safeBottomPadPx).coerceAtLeast(safeTopPx + spritePx),
        )
        val edgeMinX = safeViewport.left + spritePx * 0.5f
        val edgeMaxX = (safeViewport.right - spritePx * 0.5f).coerceAtLeast(edgeMinX)
        val edgeMinY = (safeViewport.top + spritePx * 0.95f).coerceAtMost(safeViewport.bottom)
        val edgeMaxY = (fullH - edgeBottomInsetPx).coerceIn(edgeMinY, safeViewport.bottom)

        fun initialEdgeFoot(): Offset {
            val saved = settings.initial(edgeMaxX - edgeMinX, edgeMaxY - edgeMinY)
            return Offset(edgeMinX + saved.x, edgeMinY + saved.y)
        }

        val scope = rememberCoroutineScope()
        // 单一动作控制器：递增 actionToken 彻底杜绝旧协程被取消后在 finally 回写瞬移。
        var actionToken by remember(fullW, fullH) { mutableLongStateOf(0L) }
        var activeJob by remember(fullW, fullH) { mutableStateOf<Job?>(null) }

        var mode by remember(fullW, fullH) { mutableStateOf(MomoMode.EDGE_IDLE) }
        var worldFoot by remember(fullW, fullH) { mutableStateOf(initialEdgeFoot()) }
        var preferredEdgeFoot by remember(fullW, fullH) { mutableStateOf(worldFoot) }
        var facingLeft by remember(fullW, fullH) { mutableStateOf(worldFoot.x >= (edgeMinX + edgeMaxX) * 0.5f) }

        // 当前绑定平台（仅在 LEDGE_* / CLIMBING 态有效；偏移相对平台未裁切左边，保证横纵随卡片实时同帧联动）。
        var boundLedgeId by remember(fullW, fullH) { mutableStateOf<String?>(null) }
        var boundOffsetX by remember(fullW, fullH) { mutableFloatStateOf(0f) }

        // 动作播放期逐帧进度与精灵索引
        var motionFrame by remember { mutableIntStateOf(0) }
        var motionTiltDeg by remember { mutableFloatStateOf(0f) }
        var jumpElevationPx by remember { mutableFloatStateOf(0f) }
        var climbProgress by remember { mutableFloatStateOf(0f) }
        var peekSlidePx by remember { mutableFloatStateOf(0f) }
        var settledWaveTick by remember { mutableIntStateOf(0) }
        var idleAction by remember { mutableStateOf(MomoPetAction.IDLE) }
        var idleFrame by remember { mutableIntStateOf(0) }

        val canTalk = settings.talk && settings.allowHistory && maxWidth >= 244.dp && maxHeight >= 120.dp
        var bubble by remember(input.outside, canTalk, fullW, fullH) { mutableStateOf<PetSuggestion?>(null) }
        var pinnedBubble by remember { mutableStateOf<PetSuggestion?>(null) }

        DisposableEffect(fullW, fullH, reduced) {
            onDispose {
                actionToken++
                activeJob?.cancel()
                activeJob = null
                input.target = Rect.Zero
            }
        }

        fun cancelAction(): Long {
            val token = ++actionToken
            activeJob?.cancel()
            activeJob = null
            motionTiltDeg = 0f
            jumpElevationPx = 0f
            peekSlidePx = 0f
            return token
        }

        fun launchAction(block: suspend (token: Long) -> Unit) {
            val token = cancelAction()
            activeJob = scope.launch {
                try {
                    block(token)
                } catch (_: CancellationException) {
                    // 取消只停手，绝不回写旧目标位置。
                } finally {
                    if (actionToken == token) {
                        activeJob = null
                    }
                }
            }
        }

        /** 同帧解析绑定平台的最新几何坐标（转成相对于本 Box 的局部坐标）。 */
        fun resolveLedgeLocal(id: String): MomoLedgeSnapshot? {
            val snap = input.stage.resolve(id, activePageId) ?: return null
            if (rootOrigin == Offset.Zero) return snap
            return snap.copy(
                unclippedBounds = snap.unclippedBounds.translate(-rootOrigin),
                visibleBounds = snap.visibleBounds.translate(-rootOrigin),
            )
        }

        fun visibleLedgesLocal(): List<MomoLedgeSnapshot> {
            val rootSafe = if (rootOrigin == Offset.Zero) safeViewport else safeViewport.translate(rootOrigin)
            return input.stage.visibleLedges(activePageId, rootSafe, spritePx).map { snap ->
                if (rootOrigin == Offset.Zero) snap else snap.copy(
                    unclippedBounds = snap.unclippedBounds.translate(-rootOrigin),
                    visibleBounds = snap.visibleBounds.translate(-rootOrigin),
                )
            }
        }

        fun clearEdgeFoot(anchor: Offset): Offset {
            val raw = Offset(
                (anchor.x - spritePx * 0.5f - safeViewport.left).coerceIn(0f, (safeViewport.width - spritePx).coerceAtLeast(0f)),
                (anchor.y - spritePx * MomoAnchorGround.yFraction - safeViewport.top).coerceIn(0f, (edgeMaxY - edgeMinY).coerceAtLeast(0f)),
            )
            val obstacles = input.controls.restingSpot(
                preferred = raw,
                width = (safeViewport.width - spritePx).coerceAtLeast(0f),
                height = (edgeMaxY - edgeMinY).coerceAtLeast(0f),
                side = spritePx,
            )
            return if (obstacles != null) {
                Offset(
                    (safeViewport.left + obstacles.x + spritePx * 0.5f).coerceIn(edgeMinX, edgeMaxX),
                    (safeViewport.top + obstacles.y + spritePx * MomoAnchorGround.yFraction).coerceIn(edgeMinY, edgeMaxY),
                )
            } else {
                Offset(
                    if (anchor.x >= (edgeMinX + edgeMaxX) * 0.5f) edgeMaxX else edgeMinX,
                    anchor.y.coerceIn(edgeMinY, edgeMaxY),
                )
            }
        }

        // 实时绘制期同步：订阅 geometryRevision，在 120Hz 惯性滚动同帧锁死卡片真实顶边。
        val liveState by remember(activePageId, safeViewport, spritePx) {
            derivedStateOf {
                @Suppress("UNUSED_VARIABLE")
                val rev = input.stage.geometryRevision
                val ledgeId = boundLedgeId
                val ledgeBound = mode == MomoMode.LEDGE_IDLE ||
                    mode == MomoMode.LEDGE_WALK ||
                    mode == MomoMode.LEDGE_SIT ||
                    mode == MomoMode.LEDGE_PEEK ||
                    mode == MomoMode.CLIMBING
                val liveLedge = if (ledgeBound && ledgeId != null) resolveLedgeLocal(ledgeId) else null
                if (liveLedge != null && liveLedge.isTopExposed) {
                    val range = momoPatrolRange(liveLedge, safeViewport, spritePx)
                    val targetX = (liveLedge.unclippedBounds.left + boundOffsetX).let { rawX ->
                        if (range != null) rawX.coerceIn(range.start, range.endInclusive)
                        else rawX.coerceIn(liveLedge.flatLeft, liveLedge.flatRight)
                    }
                    val contact = Offset(targetX, liveLedge.topY + peekSlidePx)
                    val topOutOfBounds = liveLedge.topY < safeViewport.top + spritePx * 0.50f ||
                        liveLedge.topY > safeViewport.bottom + 2f
                    val peekInvalid = mode == MomoMode.LEDGE_PEEK && !liveLedge.canPeekBehind(spritePx)
                    Triple(contact, liveLedge, topOutOfBounds || peekInvalid)
                } else if (ledgeBound && ledgeId != null) {
                    // 平台被滚出视口或跨页卸载，保持最后安全坐标并立刻请求安全撤离。
                    val clamped = Offset(
                        worldFoot.x.coerceIn(safeViewport.left + spritePx * 0.3f, safeViewport.right - spritePx * 0.3f),
                        worldFoot.y.coerceIn(safeViewport.top + spritePx * 0.6f, safeViewport.bottom),
                    )
                    Triple(clamped, null, true)
                } else {
                    Triple(worldFoot, null, false)
                }
            }
        }

        val currentContact = liveState.first
        val currentLiveLedge = liveState.second
        val needsRetreat = liveState.third

        fun runJumpTo(
            from: Offset,
            targetLedgeId: String?,
            initialTargetFoot: Offset,
            afterLand: MomoMode = MomoMode.LEDGE_IDLE,
            durationMs: Int = 560,
        ) {
            launchAction { token ->
                val goingLeft = initialTargetFoot.x < from.x
                facingLeft = goingLeft
                boundLedgeId = null
                mode = MomoMode.JUMPING
                worldFoot = from
                jumpElevationPx = 0f
                motionTiltDeg = 0f
                input.target = Rect.Zero
                bubble = null

                // 1) 起跳前屈膝蓄力（看准目标栏位）
                val crouchFrames = 5
                for (f in 0 until crouchFrames) {
                    if (actionToken != token) return@launchAction
                    motionFrame = f
                    delay(28L)
                }

                // 2) 恒定重力抛物线腾空段（途中如目标卡片微移则小幅修正，若消失则切到安全落点）
                var activeTargetId = targetLedgeId
                var activeTarget = initialTargetFoot
                val anim = Animatable(0f)
                anim.animateTo(1f, tween(durationMs, easing = LinearEasing)) {
                    if (actionToken != token) return@animateTo
                    val t = value
                    if (activeTargetId != null && t < 0.72f) {
                        val updated = resolveLedgeLocal(activeTargetId!!)
                        if (updated != null && updated.isTopExposed &&
                            updated.topY in (safeViewport.top + spritePx * 0.52f)..safeViewport.bottom
                        ) {
                            val r = momoPatrolRange(updated, safeViewport, spritePx)
                            if (r != null) {
                                val nextX = activeTarget.x.coerceIn(r.start, r.endInclusive)
                                if (abs(updated.topY - activeTarget.y) < spritePx * 1.4f) {
                                    activeTarget = Offset(nextX, updated.topY)
                                }
                            }
                        } else {
                            // 目标滚走了，改落固定底栏或就近边缘
                            val retreat = pickMomoSafeRetreatLedge(activeTargetId, worldFoot, visibleLedgesLocal(), safeViewport, spritePx)
                            if (retreat != null) {
                                activeTargetId = retreat.first.id
                                activeTarget = Offset(retreat.second, retreat.first.topY)
                            } else {
                                activeTargetId = null
                                activeTarget = clearEdgeFoot(Offset(activeTarget.x, preferredEdgeFoot.y))
                            }
                        }
                    }
                    val arcPos = evaluateMomoJumpArc(from, activeTarget, t, safeViewport.top, spritePx)
                    worldFoot = arcPos
                    val baselineY = from.y + (activeTarget.y - from.y) * t
                    jumpElevationPx = (baselineY - arcPos.y).coerceAtLeast(0f)
                    motionTiltDeg = sin(t * Math.PI).toFloat() * (if (goingLeft) -6.5f else 6.5f)
                    motionFrame = (5 + (t * 5f).toInt()).coerceIn(5, 9)
                }
                if (actionToken != token) return@launchAction

                // 3) 落地前最终校验平台合法性，避免落空
                jumpElevationPx = 0f
                motionTiltDeg = 0f
                val finalLedge = activeTargetId?.let(::resolveLedgeLocal)?.takeIf {
                    it.isTopExposed && it.topY in (safeViewport.top + spritePx * 0.50f)..safeViewport.bottom
                }
                val landedFoot = if (finalLedge != null) {
                    val r = momoPatrolRange(finalLedge, safeViewport, spritePx)
                    val fx = if (r != null) activeTarget.x.coerceIn(r.start, r.endInclusive) else activeTarget.x
                    boundLedgeId = finalLedge.id
                    boundOffsetX = fx - finalLedge.unclippedBounds.left
                    Offset(fx, finalLedge.topY)
                } else {
                    boundLedgeId = null
                    clearEdgeFoot(activeTarget)
                }
                worldFoot = landedFoot

                // 4) 软着陆压膝缓冲（f10..f15）
                for (f in 10 until MomoPetAction.JUMP.frameCount) {
                    if (actionToken != token) return@launchAction
                    motionFrame = f
                    delay(32L)
                }
                if (actionToken != token) return@launchAction

                if (finalLedge != null) {
                    val resolvedMode = when (afterLand) {
                        MomoMode.LEDGE_PEEK -> if (finalLedge.canPeekBehind(spritePx)) MomoMode.LEDGE_PEEK else MomoMode.LEDGE_IDLE
                        MomoMode.LEDGE_SIT -> MomoMode.LEDGE_SIT
                        else -> MomoMode.LEDGE_IDLE
                    }
                    if (resolvedMode == MomoMode.LEDGE_PEEK) {
                        mode = MomoMode.LEDGE_PEEK
                        peekSlidePx = spritePx * 0.24f
                        Animatable(spritePx * 0.24f).animateTo(0f, tween(210, easing = FastOutSlowInEasing)) {
                            if (actionToken == token) peekSlidePx = value
                        }
                        if (actionToken == token) peekSlidePx = 0f
                    } else {
                        mode = resolvedMode
                    }
                } else {
                    val landedRight = landedFoot.x >= (edgeMinX + edgeMaxX) * 0.5f
                    facingLeft = landedRight
                    preferredEdgeFoot = landedFoot
                    mode = MomoMode.EDGE_IDLE
                }
            }
        }

        fun runClimbUpFromPeek() {
            val ledgeId = boundLedgeId ?: return
            launchAction { token ->
                val snap = resolveLedgeLocal(ledgeId) ?: run {
                    boundLedgeId = null
                    mode = MomoMode.EDGE_IDLE
                    return@launchAction
                }
                mode = MomoMode.CLIMBING
                climbProgress = 0f
                peekSlidePx = 0f
                input.target = Rect.Zero
                val totalFrames = MomoPetAction.CLIMB.frameCount
                for (f in 0 until totalFrames) {
                    if (actionToken != token) return@launchAction
                    motionFrame = f
                    climbProgress = f / (totalFrames - 1).coerceAtLeast(1).toFloat()
                    delay(MomoPetAction.CLIMB.frameDurationMs)
                }
                if (actionToken != token) return@launchAction
                climbProgress = 1f
                if (resolveLedgeLocal(ledgeId)?.isTopExposed == true) {
                    mode = MomoMode.LEDGE_IDLE
                } else {
                    boundLedgeId = null
                    worldFoot = clearEdgeFoot(Offset(snap.unclippedBounds.left + boundOffsetX, snap.topY))
                    mode = MomoMode.EDGE_IDLE
                }
            }
        }

        fun runDropAfterDrag(releaseFoot: Offset, cancelled: Boolean) {
            val ledges = visibleLedgesLocal()
            val drop = if (!cancelled) pickMomoDropTarget(releaseFoot, ledges, safeViewport, spritePx) else null
            launchAction { token ->
                mode = MomoMode.DROPPING
                boundLedgeId = null
                input.target = Rect.Zero
                val from = releaseFoot
                if (drop != null) {
                    val (targetLedge, targetX) = drop
                    val dest = Offset(targetX, targetLedge.topY)
                    val dist = abs(dest.y - from.y) + abs(dest.x - from.x) * 0.5f
                    val fallMs = (160 + dist * 0.55f).roundToInt().coerceIn(170, 380)
                    Animatable(0f).animateTo(1f, tween(fallMs, easing = FastOutSlowInEasing)) {
                        if (actionToken != token) return@animateTo
                        worldFoot = from + (dest - from) * value
                        motionFrame = (value * MomoPetAction.LIFTED.frameCount).toInt() % MomoPetAction.LIFTED.frameCount
                    }
                    if (actionToken != token) return@launchAction
                    val live = resolveLedgeLocal(targetLedge.id)
                    if (live != null && live.isTopExposed) {
                        val r = momoPatrolRange(live, safeViewport, spritePx)
                        val fx = if (r != null) targetX.coerceIn(r.start, r.endInclusive) else targetX
                        boundLedgeId = live.id
                        boundOffsetX = fx - live.unclippedBounds.left
                        worldFoot = Offset(fx, live.topY)
                        // 落到卡片顶后轻压膝缓冲，再开心招手
                        mode = MomoMode.JUMPING
                        for (f in 10 until MomoPetAction.JUMP.frameCount) {
                            if (actionToken != token) return@launchAction
                            motionFrame = f
                            delay(28L)
                        }
                        if (actionToken != token) return@launchAction
                        facingLeft = fx >= (safeViewport.left + safeViewport.right) * 0.5f
                        mode = MomoMode.LEDGE_IDLE
                        settledWaveTick++
                        return@launchAction
                    }
                }
                // 无下方平台或拖动取消：优雅贴回屏幕左右边缘并记录偏好高度
                val toRight = from.x >= (edgeMinX + edgeMaxX) * 0.5f
                val edgeTarget = clearEdgeFoot(Offset(if (toRight) edgeMaxX else edgeMinX, from.y))
                if (!cancelled) {
                    preferredEdgeFoot = edgeTarget
                    settings.place(toRight, (edgeTarget.y - edgeMinY) / (edgeMaxY - edgeMinY).coerceAtLeast(1f))
                }
                if (reduced) {
                    worldFoot = edgeTarget
                } else {
                    Animatable(0f).animateTo(1f, spring(dampingRatio = 0.86f, stiffness = 380f)) {
                        if (actionToken != token) return@animateTo
                        worldFoot = from + (edgeTarget - from) * value.coerceIn(0f, 1f)
                    }
                }
                if (actionToken != token) return@launchAction
                worldFoot = edgeTarget
                facingLeft = toRight
                mode = MomoMode.EDGE_IDLE
                settledWaveTick++
            }
        }

        // 紧急安全撤离：当前栖息卡片被滚出安全区、被顶部裁切或翻页切换时，立刻轻盈起跳换到固定底栏或安全边。
        LaunchedEffect(needsRetreat, activePageId, isTransitionBusy) {
            if (!needsRetreat && !(isTransitionBusy && boundLedgeId != null && currentLiveLedge?.isFixed != true)) {
                return@LaunchedEffect
            }
            if (mode == MomoMode.DRAGGING || mode == MomoMode.JUMPING || mode == MomoMode.DROPPING) return@LaunchedEffect
            val retreat = pickMomoSafeRetreatLedge(boundLedgeId, currentContact, visibleLedgesLocal(), safeViewport, spritePx)
            if (reduced) {
                cancelAction()
                if (retreat != null) {
                    boundLedgeId = retreat.first.id
                    boundOffsetX = retreat.second - retreat.first.unclippedBounds.left
                    worldFoot = Offset(retreat.second, retreat.first.topY)
                    mode = MomoMode.LEDGE_IDLE
                } else {
                    boundLedgeId = null
                    worldFoot = clearEdgeFoot(preferredEdgeFoot)
                    mode = MomoMode.EDGE_IDLE
                }
            } else if (retreat != null) {
                runJumpTo(
                    from = currentContact,
                    targetLedgeId = retreat.first.id,
                    initialTargetFoot = Offset(retreat.second, retreat.first.topY),
                    afterLand = MomoMode.LEDGE_IDLE,
                    durationMs = 380,
                )
            } else {
                val safeEdge = clearEdgeFoot(preferredEdgeFoot)
                runJumpTo(
                    from = currentContact,
                    targetLedgeId = null,
                    initialTargetFoot = safeEdge,
                    afterLand = MomoMode.EDGE_IDLE,
                    durationMs = 360,
                )
            }
        }

        // 边缘模式时避让搜索/刷新等按钮障碍物
        LaunchedEffect(fullW, fullH, mode, reduced, isScrolling, isTransitionBusy) {
            if (mode != MomoMode.EDGE_IDLE || isScrolling || isTransitionBusy) return@LaunchedEffect
            input.controls.changes.collectLatest {
                withFrameNanos { }
                if (mode != MomoMode.EDGE_IDLE || activeJob != null) return@collectLatest
                val target = clearEdgeFoot(preferredEdgeFoot)
                if (abs(target.x - worldFoot.x) < 1f && abs(target.y - worldFoot.y) < 1f) return@collectLatest
                if (reduced) {
                    worldFoot = target
                } else {
                    launchAction { token ->
                        val from = worldFoot
                        Animatable(0f).animateTo(1f, tween(200)) {
                            if (actionToken == token) worldFoot = from + (target - from) * value
                        }
                        if (actionToken == token) worldFoot = target
                    }
                }
            }
        }

        // 滚动或切页时收起主动气泡；非主动气泡超时收起前先等手势结束，防止点击目标漂移。
        LaunchedEffect(isScrolling, isTransitionBusy, windowFocused) {
            if (isScrolling || isTransitionBusy || !windowFocused) bubble = null
        }
        LaunchedEffect(bubble) {
            if (bubble == null) return@LaunchedEffect
            delay(7_000)
            snapshotFlow { input.pressed }.first { !it }
            bubble = null
        }

        // 自主生活行为调度器：按「自然悠闲 / 活泼好动」两档自然驱动跨栏跳、栏顶漫步、落坐晃脚与栏后趴边探头。
        val canAutonomous = !shouldPauseMomoAutonomousBehavior(
            isBusy = isScrolling || isTransitionBusy,
            windowFocused = windowFocused,
            moving = mode == MomoMode.DRAGGING || mode == MomoMode.DROPPING || mode == MomoMode.JUMPING ||
                mode == MomoMode.LEDGE_WALK || mode == MomoMode.CLIMBING,
            landingActive = activeJob != null,
            pressed = input.pressed,
        )
        val canPlay = !reduced && settings.walk
        LaunchedEffect(
            canAutonomous,
            input.outside,
            fullW,
            fullH,
            activePageId,
            canPlay,
            canTalk,
            settings.activityLevel,
            settings.cloud,
            AiMemoryStore.generation,
        ) {
            if (!canAutonomous || (!canPlay && !canTalk)) return@LaunchedEffect
            var firstBeat = true
            var comboRemaining = 0
            while (isActive) {
                val level = settings.activityLevel
                val waitMs = when {
                    comboRemaining > 0 -> Random.nextLong(1_400L, 2_800L)
                    firstBeat -> Random.nextLong(level.initialDelayRangeMs.first, level.initialDelayRangeMs.last)
                    else -> Random.nextLong(level.idleCooldownRangeMs.first, level.idleCooldownRangeMs.last)
                }
                delay(waitMs)
                if (!canAutonomous || bubble != null || input.pressed || activeJob != null) continue

                if (canPlay) {
                    val ledges = visibleLedgesLocal()
                    val currentLedge = boundLedgeId?.let(::resolveLedgeLocal)?.takeIf { it.isTopExposed }

                    when (mode) {
                        MomoMode.LEDGE_PEEK -> {
                            // 趴在栏后玩够了：大多数时候双手一撑翻爬上栏顶，偶尔沿顶边悄悄挪动探头。
                            val range = currentLedge?.let { momoPatrolRange(it, safeViewport, spritePx) }
                            val canShimmy = range != null && (range.endInclusive - range.start) > spritePx * 0.6f
                            if (canShimmy && Random.nextFloat() < 0.30f) {
                                val r = range!!
                                val targetX = r.start + (r.endInclusive - r.start) * (0.2f + Random.nextFloat() * 0.6f)
                                val startX = currentContact.x
                                launchAction { token ->
                                    facingLeft = targetX < startX
                                    val dur = (abs(targetX - startX) / spritePx * 420f).roundToInt().coerceIn(320, 900)
                                    Animatable(startX).animateTo(targetX, tween(dur, easing = FastOutSlowInEasing)) {
                                        if (actionToken == token) {
                                            val live = boundLedgeId?.let(::resolveLedgeLocal)
                                            if (live != null) boundOffsetX = value - live.unclippedBounds.left
                                        }
                                    }
                                }
                            } else {
                                runClimbUpFromPeek()
                                if (Random.nextFloat() < level.comboChance) comboRemaining = 1
                            }
                        }

                        MomoMode.LEDGE_SIT -> {
                            // 先自然起身站稳，再走下一步，杜绝坐姿瞬间切站姿走/跳的生硬感。
                            mode = MomoMode.LEDGE_IDLE
                            comboRemaining = 1
                        }

                        MomoMode.EDGE_IDLE, MomoMode.LEDGE_IDLE -> {
                            val roll = Random.nextFloat()
                            val jumpCut = level.jumpWeight
                            val sitCut = jumpCut + level.sitWeight
                            val patrolCut = sitCut + level.patrolWeight

                            var acted = false
                            if (roll < jumpCut && ledges.isNotEmpty()) {
                                val jumpPick = pickMomoNextJumpTarget(
                                    currentLedgeId = currentLedge?.id,
                                    currentFoot = currentContact,
                                    ledges = ledges,
                                    safeViewport = safeViewport,
                                    spritePx = spritePx,
                                )
                                if (jumpPick != null) {
                                    val (destLedge, destX) = jumpPick
                                    val nextPosture = when {
                                        destLedge.canPeekBehind(spritePx) && Random.nextFloat() < 0.26f -> MomoMode.LEDGE_PEEK
                                        Random.nextFloat() < 0.36f -> MomoMode.LEDGE_SIT
                                        else -> MomoMode.LEDGE_IDLE
                                    }
                                    runJumpTo(
                                        from = currentContact,
                                        targetLedgeId = destLedge.id,
                                        initialTargetFoot = Offset(destX, destLedge.topY),
                                        afterLand = nextPosture,
                                        durationMs = (460 + abs(destX - currentContact.x) * 0.22f).roundToInt().coerceIn(480, 680),
                                    )
                                    acted = true
                                }
                            } else if (roll < sitCut && currentLedge != null) {
                                mode = MomoMode.LEDGE_SIT
                                acted = true
                            } else if (roll < patrolCut && currentLedge != null) {
                                val range = momoPatrolRange(currentLedge, safeViewport, spritePx)
                                if (range != null && (range.endInclusive - range.start) >= spritePx * 0.55f) {
                                    val span = range.endInclusive - range.start
                                    val fromX = currentContact.x.coerceIn(range.start, range.endInclusive)
                                    val toRightHalf = fromX < (range.start + range.endInclusive) * 0.5f
                                    val destX = if (toRightHalf) {
                                        range.start + span * (0.62f + Random.nextFloat() * 0.32f)
                                    } else {
                                        range.start + span * (0.06f + Random.nextFloat() * 0.32f)
                                    }
                                    if (abs(destX - fromX) >= spritePx * 0.38f) {
                                        val activeWalk = walkSheet ?: MomoSpriteBank.load(appContext, MomoPetAction.WALK.assetPath)
                                            ?: idleSheet?.let { momoWalkingSheet(it) }
                                        if (activeWalk != null) {
                                            walkSheet = activeWalk
                                            launchAction { token ->
                                                mode = MomoMode.LEDGE_WALK
                                                facingLeft = destX < fromX
                                                input.target = Rect.Zero
                                                val sheetFrames = (activeWalk.width / MOMO_SHEET_CELL_PX).coerceAtLeast(1)
                                                val stepFrames = if (sheetFrames >= MomoPetAction.WALK.frameCount) {
                                                    MomoPetAction.WALK.frameCount
                                                } else WALK_FRAMES
                                                val dist = abs(destX - fromX)
                                                val cycles = (dist / spritePx * 0.72f).roundToInt().coerceIn(1, 8)
                                                val totalFrames = cycles * stepFrames
                                                val durMs = (totalFrames * MomoPetAction.WALK.frameDurationMs.toInt()).coerceIn(650, 3_600)
                                                Animatable(0f).animateTo(1f, tween(durMs, easing = LinearEasing)) {
                                                    if (actionToken != token) return@animateTo
                                                    motionFrame = (value * totalFrames).toInt() % stepFrames
                                                    val live = boundLedgeId?.let(::resolveLedgeLocal)
                                                    if (live != null && live.isTopExposed) {
                                                        val curX = fromX + (destX - fromX) * value
                                                        val r = momoPatrolRange(live, safeViewport, spritePx)
                                                        val safeX = if (r != null) curX.coerceIn(r.start, r.endInclusive) else curX
                                                        boundOffsetX = safeX - live.unclippedBounds.left
                                                    }
                                                }
                                                if (actionToken == token) {
                                                    mode = MomoMode.LEDGE_IDLE
                                                }
                                            }
                                            acted = true
                                        }
                                    }
                                }
                            } else {
                                // 尝试趴在当前卡片或附近可藏身的大卡片背后，像在悬崖边探头张望！
                                val peekTarget = currentLedge?.takeIf { it.canPeekBehind(spritePx) }
                                    ?: ledges.filter { it.canPeekBehind(spritePx) }.randomOrNull()
                                if (peekTarget != null) {
                                    if (peekTarget.id == currentLedge?.id) {
                                        launchAction { token ->
                                            mode = MomoMode.LEDGE_PEEK
                                            peekSlidePx = spritePx * 0.28f
                                            Animatable(spritePx * 0.28f).animateTo(0f, tween(230, easing = FastOutSlowInEasing)) {
                                                if (actionToken == token) peekSlidePx = value
                                            }
                                            if (actionToken == token) peekSlidePx = 0f
                                        }
                                        acted = true
                                    } else {
                                        val r = momoPatrolRange(peekTarget, safeViewport, spritePx)
                                        if (r != null) {
                                            val px = r.start + (r.endInclusive - r.start) * (0.25f + Random.nextFloat() * 0.50f)
                                            runJumpTo(
                                                from = currentContact,
                                                targetLedgeId = peekTarget.id,
                                                initialTargetFoot = Offset(px, peekTarget.topY),
                                                afterLand = MomoMode.LEDGE_PEEK,
                                            )
                                            acted = true
                                        }
                                    }
                                }
                            }

                            // 兜底：若当前未落到任何栏位上且有可见栏位，立刻跳上第一个栏顶安家！
                            if (!acted && ledges.isNotEmpty()) {
                                val pick = pickMomoNextJumpTarget(currentLedge?.id, currentContact, ledges, safeViewport, spritePx)
                                if (pick != null) {
                                    runJumpTo(
                                        from = currentContact,
                                        targetLedgeId = pick.first.id,
                                        initialTargetFoot = Offset(pick.second, pick.first.topY),
                                        afterLand = if (Random.nextFloat() < 0.4f) MomoMode.LEDGE_SIT else MomoMode.LEDGE_IDLE,
                                    )
                                    acted = true
                                }
                            }
                            if (acted && comboRemaining == 0 && Random.nextFloat() < level.comboChance) {
                                comboRemaining = 1
                            } else if (comboRemaining > 0) {
                                comboRemaining--
                            }
                        }

                        else -> Unit
                    }
                }

                if (canTalk && mode in setOf(MomoMode.EDGE_IDLE, MomoMode.LEDGE_IDLE, MomoMode.LEDGE_SIT, MomoMode.LEDGE_PEEK)) {
                    val topic = choosePetTopic(appContext, repository, home, settings, input.lastLines)
                    if (topic != null && !input.pressed && settings.markShown(topic.key)) {
                        input.lastLines = (input.lastLines + topic.text).takeLast(3)
                        bubble = topic
                    }
                }
                firstBeat = false
            }
        }

        // 静态/待机精灵循环（严格按姿势隔离，坐姿与趴边不会突兀切到站姿挥手/吃爆米花）
        val animateLoop = !reduced && windowFocused &&
            mode in setOf(MomoMode.EDGE_IDLE, MomoMode.LEDGE_IDLE, MomoMode.LEDGE_SIT, MomoMode.LEDGE_PEEK, MomoMode.DRAGGING)
        LaunchedEffect(animateLoop, mode, settledWaveTick, bubble) {
            if (!animateLoop) {
                idleAction = when (mode) {
                    MomoMode.LEDGE_SIT -> MomoPetAction.SIT
                    MomoMode.LEDGE_PEEK -> MomoPetAction.PEEK
                    MomoMode.DRAGGING -> MomoPetAction.LIFTED
                    else -> MomoPetAction.IDLE
                }
                idleFrame = 0
                return@LaunchedEffect
            }
            when (mode) {
                MomoMode.DRAGGING -> {
                    idleAction = MomoPetAction.LIFTED
                    idleFrame = 0
                    while (isActive) {
                        delay(MomoPetAction.LIFTED.frameDurationMs)
                        idleFrame = (idleFrame + 1) % MomoPetAction.LIFTED.frameCount
                    }
                }

                MomoMode.LEDGE_SIT -> {
                    idleAction = MomoPetAction.SIT
                    idleFrame = 0
                    while (isActive) {
                        delay(MomoPetAction.SIT.frameDurationMs)
                        idleFrame = (idleFrame + 1) % MomoPetAction.SIT.frameCount
                    }
                }

                MomoMode.LEDGE_PEEK -> {
                    idleAction = MomoPetAction.PEEK
                    idleFrame = 0
                    while (isActive) {
                        delay(MomoPetAction.PEEK.frameDurationMs)
                        idleFrame = (idleFrame + 1) % MomoPetAction.PEEK.frameCount
                    }
                }

                else -> {
                    if (bubble != null) {
                        idleAction = MomoPetAction.WAVE
                        for (f in 0 until MomoPetAction.WAVE.frameCount) {
                            idleFrame = f
                            delay(MomoPetAction.WAVE.frameDurationMs)
                        }
                        idleAction = MomoPetAction.IDLE
                        idleFrame = 0
                        return@LaunchedEffect
                    }
                    if (settledWaveTick > 0) {
                        idleAction = MomoPetAction.WAVE
                        for (f in 0 until MomoPetAction.WAVE.frameCount) {
                            idleFrame = f
                            delay(MomoPetAction.WAVE.frameDurationMs)
                        }
                    }
                    while (isActive) {
                        for ((action, loops) in momoIdleRoutine) {
                            idleAction = action
                            repeat(loops) {
                                for (f in 0 until action.frameCount) {
                                    idleFrame = f
                                    delay(action.frameDurationMs)
                                }
                            }
                        }
                    }
                }
            }
        }

        // 计算当前精灵动作、锚点与画布左上角
        val renderAction = when (mode) {
            MomoMode.LEDGE_WALK -> MomoPetAction.WALK
            MomoMode.JUMPING -> MomoPetAction.JUMP
            MomoMode.CLIMBING -> MomoPetAction.CLIMB
            MomoMode.DRAGGING, MomoMode.DROPPING -> MomoPetAction.LIFTED
            MomoMode.LEDGE_SIT -> MomoPetAction.SIT
            MomoMode.LEDGE_PEEK -> MomoPetAction.PEEK
            else -> idleAction
        }
        val renderFrame = when (mode) {
            MomoMode.LEDGE_WALK, MomoMode.JUMPING, MomoMode.CLIMBING, MomoMode.DROPPING -> motionFrame
            else -> idleFrame
        }
        val activeAnchor = when (mode) {
            MomoMode.LEDGE_SIT -> MomoAnchorSit
            MomoMode.LEDGE_PEEK -> MomoAnchorPeek
            else -> MomoAnchorGround
        }
        val spriteTopLeft = activeAnchor.canvasTopLeft(currentContact, spritePx, mirror = facingLeft)

        val invitation = bubble
        if (invitation != null) {
            val bubbleRight = currentContact.x >= (safeViewport.left + safeViewport.right) * 0.5f
            PetBubble(
                topic = invitation,
                name = name,
                position = Offset(
                    spriteTopLeft.x.coerceIn(0f, (fullW - spritePx).coerceAtLeast(0f)),
                    spriteTopLeft.y.coerceIn(safeViewport.top, (fullH - spritePx).coerceAtLeast(safeViewport.top)),
                ),
                right = bubbleRight,
            )
        }

        // 严格限定交互热区只覆盖卡片顶边之上的身体区域：
        // - 坐姿垂腿下方始终穿透到卡片，绝不抢影片点击；
        // - 跳跃/行走/翻爬/下落期间移除触摸节点。
        val canTouch = mode in setOf(MomoMode.EDGE_IDLE, MomoMode.LEDGE_IDLE, MomoMode.LEDGE_SIT, MomoMode.LEDGE_PEEK)
        val hitWidthDp = if (mode == MomoMode.LEDGE_PEEK) 56.dp else 52.dp
        val hitHeightDp = if (mode == MomoMode.LEDGE_PEEK) 44.dp else 62.dp
        val hitWidthPx = with(density) { hitWidthDp.toPx() }
        val hitHeightPx = with(density) { hitHeightDp.toPx() }
        val hitTopLeft = Offset(
            (currentContact.x - hitWidthPx * 0.5f).coerceIn(0f, (fullW - hitWidthPx).coerceAtLeast(0f)),
            (currentContact.y - hitHeightPx).coerceIn(0f, (fullH - hitHeightPx).coerceAtLeast(0f)),
        )

        if (!canTouch) {
            SideEffect { input.target = Rect.Zero }
        }

        // 1) 全屏零裁剪精灵画布（支持 ClipOp.Difference 栏后遮罩 + 柔和接触阴影）
        val behindMaskPath = remember { Path() }
        Canvas(Modifier.fillMaxSize()) {
            val activeSheet = when (renderAction) {
                MomoPetAction.IDLE -> idleSheet
                MomoPetAction.WAVE -> waveSheet ?: idleSheet
                MomoPetAction.POPCORN -> popcornSheet ?: idleSheet
                MomoPetAction.LIFTED -> liftedSheet ?: idleSheet
                MomoPetAction.WALK -> walkSheet ?: idleSheet
                MomoPetAction.JUMP -> jumpSheet ?: liftedSheet ?: idleSheet
                MomoPetAction.SIT -> sitSheet ?: idleSheet
                MomoPetAction.PEEK -> peekSheet ?: idleSheet
                MomoPetAction.CLIMB -> climbSheet ?: peekSheet ?: idleSheet
            }

            // 柔和接触阴影：贴在栏顶/脚下，随跳跃高度自然缩放淡出，赋予真实着地感
            val shadowAlpha = when (mode) {
                MomoMode.DRAGGING, MomoMode.DROPPING -> 0f
                MomoMode.JUMPING -> (0.20f * (1f - (jumpElevationPx / (spritePx * 1.4f)).coerceIn(0f, 0.85f)))
                MomoMode.LEDGE_PEEK -> 0.16f
                else -> 0.22f
            }
            if (shadowAlpha > 0.02f) {
                val shadowW = spritePx * (if (mode == MomoMode.LEDGE_PEEK) 0.44f else 0.36f) *
                    (if (mode == MomoMode.JUMPING) (1f - (jumpElevationPx / (spritePx * 2.2f)).coerceIn(0f, 0.45f)) else 1f)
                val shadowH = spritePx * 0.055f
                val shadowY = if (mode == MomoMode.JUMPING) currentContact.y + jumpElevationPx else currentContact.y
                drawOval(
                    brush = Brush.radialGradient(
                        colors = listOf(Color.Black.copy(alpha = shadowAlpha), Color.Transparent),
                        center = Offset(currentContact.x, shadowY),
                        radius = (shadowW * 0.5f).coerceAtLeast(1f),
                    ),
                    topLeft = Offset(currentContact.x - shadowW * 0.5f, shadowY - shadowH * 0.5f),
                    size = Size(shadowW, shadowH),
                )
            }

            fun drawMomoSprite() {
                val dst = IntSize(pixels, pixels)
                val pivot = Offset(spriteTopLeft.x + spritePx * 0.5f, spriteTopLeft.y + spritePx * 0.5f)
                withTransform({
                    if (motionTiltDeg != 0f) rotate(motionTiltDeg, pivot = pivot)
                    if (facingLeft) scale(-1f, 1f, pivot = pivot)
                    translate(left = spriteTopLeft.x, top = spriteTopLeft.y)
                }) {
                    if (activeSheet != null) {
                        val maxFrames = (activeSheet.width / MOMO_SHEET_CELL_PX).coerceAtLeast(1)
                        val safeFrame = renderFrame.coerceIn(0, maxFrames - 1)
                        drawImage(
                            image = activeSheet,
                            srcOffset = IntOffset(safeFrame * MOMO_SHEET_CELL_PX, 0),
                            srcSize = IntSize(MOMO_SHEET_CELL_PX, MOMO_SHEET_CELL_PX),
                            dstSize = dst,
                            filterQuality = FilterQuality.None,
                        )
                    } else {
                        val fallbackPose = when (renderAction) {
                            MomoPetAction.WAVE -> PetPose.WAVE
                            MomoPetAction.POPCORN -> PetPose.POPCORN
                            MomoPetAction.LIFTED, MomoPetAction.JUMP -> PetPose.LIFTED
                            else -> PetPose.IDLE
                        }
                        val fallback = if (facingLeft) fallbackPose.leftSprite else fallbackPose.rightSprite
                        drawImage(fallback, dstSize = dst, filterQuality = FilterQuality.None)
                    }
                }
            }

            val maskLedge = currentLiveLedge
            val applyBehindMask = maskLedge != null && (
                mode == MomoMode.LEDGE_PEEK || (mode == MomoMode.CLIMBING && climbProgress < 0.36f)
            )
            if (applyBehindMask) {
                // 留出顶边向下 ~5px 的扒边指尖带不被裁切，下方整个不透明卡片圆角区域及下方延伸全部反向遮罩，
                // 让墨墨身子自然藏在卡片背后且绝不从底边/侧角露馅。
                val fingerLipPx = spritePx * (6f / 128f)
                val maskTop = maskLedge.topY + fingerLipPx
                val r = maskLedge.cornerRadiusPx.coerceAtLeast(0f)
                behindMaskPath.rewind()
                behindMaskPath.addRoundRect(
                    RoundRect(
                        left = maskLedge.unclippedBounds.left,
                        top = maskTop,
                        right = maskLedge.unclippedBounds.right,
                        bottom = maxOf(maskLedge.unclippedBounds.bottom, spriteTopLeft.y + spritePx + 8f),
                        topLeftCornerRadius = CornerRadius(r * 0.45f, r * 0.45f),
                        topRightCornerRadius = CornerRadius(r * 0.45f, r * 0.45f),
                        bottomLeftCornerRadius = CornerRadius(r, r),
                        bottomRightCornerRadius = CornerRadius(r, r),
                    ),
                )
                clipPath(behindMaskPath, clipOp = ClipOp.Difference) {
                    drawMomoSprite()
                }
            } else {
                drawMomoSprite()
            }
        }

        // 2) 紧凑、同步的点击/长按/拖拽热区（仅位于接触点上方，完全不遮挡卡片正文）
        if (canTouch || mode == MomoMode.DRAGGING) {
            Box(
                Modifier
                    .absoluteOffset { IntOffset(hitTopLeft.x.roundToInt(), hitTopLeft.y.roundToInt()) }
                    .size(hitWidthDp, hitHeightDp)
                    .then(modifier)
                    .onGloballyPositioned { input.target = it.boundsInRoot() }
                    .semantics { contentDescription = invitation?.text ?: "$name，二次元像素少女桌宠" }
                    .pointerInput(fullW, fullH, reduced) {
                        var dragFoot = Offset.Zero
                        detectDragGestures(
                            onDragStart = {
                                cancelAction()
                                pinnedBubble = null
                                bubble = null
                                dragFoot = currentContact
                                boundLedgeId = null
                                worldFoot = dragFoot
                                mode = MomoMode.DRAGGING
                            },
                            onDragCancel = {
                                runDropAfterDrag(dragFoot, cancelled = true)
                            },
                            onDragEnd = {
                                runDropAfterDrag(dragFoot, cancelled = false)
                            },
                        ) { change, dragAmount ->
                            change.consume()
                            dragFoot = Offset(
                                (dragFoot.x + dragAmount.x).coerceIn(safeViewport.left + spritePx * 0.35f, safeViewport.right - spritePx * 0.35f),
                                (dragFoot.y + dragAmount.y).coerceIn(safeViewport.top + spritePx * 0.5f, safeViewport.bottom),
                            )
                            worldFoot = dragFoot
                        }
                    }
                    .combinedClickable(
                        interactionSource = remember { MutableInteractionSource() },
                        indication = null,
                        role = Role.Button,
                        onClickLabel = if (invitation?.movie == null) "打开$name" else "查看影片详情",
                        onClick = {
                            if (mode == MomoMode.DRAGGING) return@combinedClickable
                            haptics.tap()
                            val locked = pinnedBubble ?: invitation
                            pinnedBubble = null
                            val film = locked?.movie
                            if (film != null) onFilm(film)
                            else onOpen(locked?.prompt?.replaceFirst("墨墨，", "$name，"))
                        },
                        onLongClickLabel = "隐藏桌宠",
                        onLongClick = {
                            if (mode == MomoMode.DRAGGING) return@combinedClickable
                            haptics.hold()
                            settings.show(false)
                            Toast.makeText(context, "已隐藏桌宠，可在「墨墨与隐私」里重新开启", Toast.LENGTH_SHORT).show()
                        },
                    ),
            )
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
