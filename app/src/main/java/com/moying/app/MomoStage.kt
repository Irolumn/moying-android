package com.moying.app

import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableLongStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.runtime.staticCompositionLocalOf
import androidx.compose.ui.Modifier
import androidx.compose.ui.composed
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Rect
import androidx.compose.ui.layout.LayoutCoordinates
import androidx.compose.ui.layout.boundsInRoot
import androidx.compose.ui.layout.onGloballyPositioned
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import kotlinx.coroutines.flow.MutableStateFlow
import kotlin.math.abs
import kotlin.math.min
import kotlin.math.sqrt
import kotlin.random.Random

internal const val MOMO_PAGE_HOME = "home"
internal const val MOMO_PAGE_LIBRARY = "library"
internal const val MOMO_PAGE_GLOBAL = "global"

internal val LocalMomoStage = staticCompositionLocalOf<MomoStageRegistry?> { null }
internal val LocalMomoPageId = staticCompositionLocalOf { MOMO_PAGE_GLOBAL }

/** 墨墨自主活跃度档位：只调整等待间隔、动作权重与连动概率，不改变精灵帧率；省电/减弱动态优先级最高。 */
internal enum class MomoActivityLevel(
    val key: String,
    val label: String,
    val subtitle: String,
    val initialDelayRangeMs: LongRange,
    val idleCooldownRangeMs: LongRange,
    val jumpWeight: Float,
    val sitWeight: Float,
    val patrolWeight: Float,
    val peekWeight: Float,
    val comboChance: Float,
) {
    RELAXED(
        key = "relaxed",
        label = "自然悠闲",
        subtitle = "静静陪你看片，偶尔跳上栏顶坐着晃脚或趴边探头",
        initialDelayRangeMs = 6_000L..10_000L,
        idleCooldownRangeMs = 13_000L..24_000L,
        jumpWeight = 0.28f,
        sitWeight = 0.30f,
        patrolWeight = 0.22f,
        peekWeight = 0.20f,
        comboChance = 0.18f,
    ),
    LIVELY(
        key = "lively",
        label = "活泼好动",
        subtitle = "爱在卡片与栏位间跳来跳去、栏顶溜达、钻栏后躲猫猫",
        initialDelayRangeMs = 2_800L..5_500L,
        idleCooldownRangeMs = 5_000L..10_500L,
        jumpWeight = 0.34f,
        sitWeight = 0.22f,
        patrolWeight = 0.22f,
        peekWeight = 0.22f,
        comboChance = 0.48f,
    );

    companion object {
        fun fromKey(raw: String?): MomoActivityLevel =
            entries.firstOrNull { it.key == raw } ?: RELAXED
    }
}

internal enum class MomoLedgeKind(val priority: Int) {
    HERO_CARD(9),
    DOCK(8),
    MINI_PLAYER(8),
    CARD(7),
    BAR(5),
}

/** 单个 UI 栖息平台在根坐标系下的实时快照：严格区分未裁切真实顶边与祖先裁切后的可见区。 */
internal data class MomoLedgeSnapshot(
    val id: String,
    val pageId: String,
    val kind: MomoLedgeKind,
    val unclippedBounds: Rect,
    val visibleBounds: Rect,
    val cornerRadiusPx: Float,
    val allowPeekBehind: Boolean,
    val isFixed: Boolean,
    val label: String = "",
    val movieId: String = "",
    val movieTitle: String = "",
    val movieGenres: String = "",
) {
    /** 除去左右圆角弧段后的平直可站立区间，避免脚底悬空在大圆角外。 */
    val flatLeft: Float
        get() = unclippedBounds.left + cornerRadiusPx.coerceAtMost(unclippedBounds.width * 0.24f)

    val flatRight: Float
        get() = unclippedBounds.right - cornerRadiusPx.coerceAtMost(unclippedBounds.width * 0.24f)

    val flatWidth: Float
        get() = (flatRight - flatLeft).coerceAtLeast(0f)

    val topY: Float
        get() = unclippedBounds.top

    /** 仅当真实顶边未被滚动容器顶部裁切且水平可见度充足时才允许落脚。 */
    val isTopExposed: Boolean
        get() = !visibleBounds.isEmpty &&
            unclippedBounds.width > 0f &&
            unclippedBounds.height > 0f &&
            visibleBounds.top <= unclippedBounds.top + 3.5f &&
            visibleBounds.width >= flatWidth * 0.45f

    /** 仅不透明、足够高且水平宽度充足的大卡片才允许栏后趴边，防止下半身从底边或侧圆角穿帮露出。 */
    fun canPeekBehind(spritePx: Float): Boolean =
        allowPeekBehind &&
            isTopExposed &&
            unclippedBounds.height >= spritePx * 0.68f &&
            visibleBounds.height >= spritePx * 0.56f &&
            flatWidth >= spritePx * 0.96f
}

/**
 * 统一像素精灵接触锚点契约（基于 128×128 无损单元比例坐标）：
 * `canvasTopLeft = worldContactPoint - Offset(spritePx * anchorX, spritePx * anchorY)`
 * 镜像时同步翻转 `anchorX -> 1f - anchorX`，确保脚底/臀部/手掌接触线严丝合缝。
 */
internal data class MomoContactAnchor(
    val xFraction: Float = 0.5f,
    val yFraction: Float = 122f / 128f,
) {
    fun canvasTopLeft(worldContact: Offset, spritePx: Float, mirror: Boolean = false): Offset {
        val ax = if (mirror) 1f - xFraction else xFraction
        return Offset(
            worldContact.x - spritePx * ax,
            worldContact.y - spritePx * yFraction,
        )
    }
}

internal val MomoAnchorGround = MomoContactAnchor(0.5f, 122f / 128f)
internal val MomoAnchorCenter = MomoContactAnchor(0.5f, 0.5f)
internal val MomoAnchorSit = MomoContactAnchor(0.5f, 108f / 128f)
internal val MomoAnchorPeek = MomoContactAnchor(0.5f, 122f / 128f)

/**
 * 仅在主线程操作的 UI 平台注册表。
 * - `geometryRevision` 只由 `MomoPet` 绘制/定位读取，绝不触发首页或片库列表重组；
 * - 实时从已挂载 `LayoutCoordinates` 采样真实未裁切顶边，消除 120Hz 惯性滚动滞后；
 * - 按 `pageId + generation` 严格隔离 `HorizontalPager` 离屏页与复用节点。
 */
internal class MomoStageRegistry {
    private class Entry(
        val id: String,
        val pageId: String,
        val generation: Long,
        var kind: MomoLedgeKind,
        var cornerRadiusPx: Float,
        var allowPeekBehind: Boolean,
        var isFixed: Boolean,
        var label: String,
        var movieId: String,
        var movieTitle: String,
        var movieGenres: String,
        var coordinates: LayoutCoordinates? = null,
    )

    private val entries = LinkedHashMap<String, Entry>()
    private var nextGeneration = 1L

    /** 仅由 MomoPet 绘制/偏移 lambda 订阅，随滚动同帧刷新接触点。 */
    var geometryRevision by mutableLongStateOf(0L)
        private set

    /** 仅在平台增删或结构变更时通知，供自主决策重评。 */
    val topologyChanges = MutableStateFlow(0L)

    fun allocateGeneration(): Long = nextGeneration++

    fun update(
        id: String,
        pageId: String,
        generation: Long,
        kind: MomoLedgeKind,
        cornerRadiusPx: Float,
        allowPeekBehind: Boolean,
        isFixed: Boolean,
        label: String,
        movieId: String = "",
        movieTitle: String = "",
        movieGenres: String = "",
        coordinates: LayoutCoordinates?,
    ) {
        val existing = entries[id]
        if (coordinates == null || !coordinates.isAttached) {
            if (existing != null && existing.generation == generation) {
                entries.remove(id)
                geometryRevision++
                topologyChanges.value++
            }
            return
        }
        if (existing != null && existing.generation > generation) return
        val structural = existing == null ||
            existing.pageId != pageId ||
            existing.kind != kind ||
            existing.allowPeekBehind != allowPeekBehind ||
            existing.isFixed != isFixed ||
            existing.movieId != movieId
        if (existing == null || existing.generation != generation) {
            entries[id] = Entry(
                id, pageId, generation, kind, cornerRadiusPx, allowPeekBehind, isFixed,
                label, movieId, movieTitle, movieGenres, coordinates,
            )
        } else {
            existing.kind = kind
            existing.cornerRadiusPx = cornerRadiusPx
            existing.allowPeekBehind = allowPeekBehind
            existing.isFixed = isFixed
            existing.label = label
            existing.movieId = movieId
            existing.movieTitle = movieTitle
            existing.movieGenres = movieGenres
            existing.coordinates = coordinates
        }
        geometryRevision++
        if (structural) topologyChanges.value++
    }

    fun remove(id: String, generation: Long) {
        val existing = entries[id] ?: return
        if (existing.generation != generation) return
        entries.remove(id)
        geometryRevision++
        topologyChanges.value++
    }

    private fun snapshotOf(entry: Entry): MomoLedgeSnapshot? {
        val coords = entry.coordinates?.takeIf { it.isAttached } ?: return null
        val size = coords.size
        if (size.width <= 0 || size.height <= 0) return null
        val topLeft = coords.localToRoot(Offset.Zero)
        val bottomRight = coords.localToRoot(Offset(size.width.toFloat(), size.height.toFloat()))
        val unclipped = Rect(
            left = min(topLeft.x, bottomRight.x),
            top = min(topLeft.y, bottomRight.y),
            right = maxOf(topLeft.x, bottomRight.x),
            bottom = maxOf(topLeft.y, bottomRight.y),
        )
        val visible = coords.boundsInRoot()
        return MomoLedgeSnapshot(
            id = entry.id,
            pageId = entry.pageId,
            kind = entry.kind,
            unclippedBounds = unclipped,
            visibleBounds = visible,
            cornerRadiusPx = entry.cornerRadiusPx,
            allowPeekBehind = entry.allowPeekBehind,
            isFixed = entry.isFixed,
            label = entry.label,
            movieId = entry.movieId,
            movieTitle = entry.movieTitle,
            movieGenres = entry.movieGenres,
        )
    }

    /** 同帧查询指定平台的最新几何快照；跨页、卸载或被顶边裁切后立即返回 null。 */
    fun resolve(id: String, activePageId: String): MomoLedgeSnapshot? {
        val entry = entries[id] ?: return null
        if (entry.pageId != activePageId && entry.pageId != MOMO_PAGE_GLOBAL) return null
        return snapshotOf(entry)
    }

    /** 返回当前活跃页面 + 全局固定底栏上所有顶边真实可见、宽度足够的栖息平台。 */
    fun visibleLedges(
        activePageId: String,
        safeViewport: Rect,
        spritePx: Float,
        minFlatWidthPx: Float = spritePx * 0.65f,
    ): List<MomoLedgeSnapshot> {
        val minTopY = safeViewport.top + spritePx * 0.56f
        val maxTopY = safeViewport.bottom
        return entries.values.mapNotNull { entry ->
            if (entry.pageId != activePageId && entry.pageId != MOMO_PAGE_GLOBAL) return@mapNotNull null
            val snap = snapshotOf(entry) ?: return@mapNotNull null
            if (!snap.isTopExposed) return@mapNotNull null
            if (snap.topY < minTopY || snap.topY > maxTopY) return@mapNotNull null
            if (snap.flatWidth < minFlatWidthPx) return@mapNotNull null
            if (snap.flatRight <= safeViewport.left + spritePx * 0.25f ||
                snap.flatLeft >= safeViewport.right - spritePx * 0.25f
            ) return@mapNotNull null
            snap
        }
    }
}

/**
 * 极轻量平台登记修饰符：只写入主线程 `MomoStageRegistry`，不触发宿主卡片或列表重组。
 * `allowPeekBehind` 默认关闭，仅在确认不透明、轴对齐的大卡片上显式开启。
 */
internal fun Modifier.momoLedge(
    id: String,
    kind: MomoLedgeKind = MomoLedgeKind.CARD,
    cornerRadius: Dp = 16.dp,
    allowPeekBehind: Boolean = false,
    isFixed: Boolean = false,
    pageIdOverride: String? = null,
    label: String = "",
    movieId: String = "",
    movieTitle: String = "",
    movieGenres: String = "",
): Modifier = composed {
    val stage = LocalMomoStage.current ?: return@composed Modifier
    val pageId = pageIdOverride ?: LocalMomoPageId.current
    val cornerPx = with(LocalDensity.current) { cornerRadius.toPx() }
    val generation = remember(stage, id, pageId) { stage.allocateGeneration() }
    DisposableEffect(stage, id, generation) {
        onDispose { stage.remove(id, generation) }
    }
    Modifier.onGloballyPositioned { coords ->
        stage.update(
            id = id,
            pageId = pageId,
            generation = generation,
            kind = kind,
            cornerRadiusPx = cornerPx,
            allowPeekBehind = allowPeekBehind,
            isFixed = isFixed,
            label = label,
            movieId = movieId,
            movieTitle = movieTitle,
            movieGenres = movieGenres,
            coordinates = coords,
        )
    }
}

/**
 * 恒定重力抛物线求解器（C¹ 连续、起止点精确落顶）：
 * 上跳时上升段耗时更长、下跳时下落段耗时更长，顶点自动受安全视口顶边保护不撞状态栏。
 */
internal fun evaluateMomoJumpArc(
    from: Offset,
    to: Offset,
    progress: Float,
    safeTopY: Float,
    spritePx: Float,
): Offset {
    val t = progress.coerceIn(0f, 1f)
    val dx = to.x - from.x
    val dy = abs(to.y - from.y)
    val dist = sqrt(dx * dx + dy * dy)
    val desiredBoost = (spritePx * 0.48f + dist * 0.16f).coerceIn(spritePx * 0.42f, spritePx * 1.45f)
    val minApexY = safeTopY + spritePx * 0.62f
    val apexY = (min(from.y, to.y) - desiredBoost).coerceAtLeast(minApexY)
    val hRise = (from.y - apexY).coerceAtLeast(6f)
    val hFall = (to.y - apexY).coerceAtLeast(6f)
    val sRise = sqrt(hRise)
    val sFall = sqrt(hFall)
    val tPeak = (sRise / (sRise + sFall)).coerceIn(0.18f, 0.82f)
    val y = if (t <= tPeak) {
        val u = (tPeak - t) / tPeak
        apexY + hRise * u * u
    } else {
        val u = (t - tPeak) / (1f - tPeak)
        apexY + hFall * u * u
    }
    return Offset(from.x + dx * t, y)
}

/** 计算给定平台上的合法漫步横坐标区间（自动内缩足宽、圆角与安全视口边距）。 */
internal fun momoPatrolRange(
    ledge: MomoLedgeSnapshot,
    safeViewport: Rect,
    spritePx: Float,
): ClosedFloatingPointRange<Float>? {
    val footPad = spritePx * 0.24f
    val minX = maxOf(ledge.flatLeft + footPad, safeViewport.left + footPad)
    val maxX = minOf(ledge.flatRight - footPad, safeViewport.right - footPad)
    return if (maxX >= minX) minX..maxX else null
}

/**
 * 拖拽松手落点选择：沿脚底正下方搜索距离最近的可见平台，仅当水平在平台顶边内且垂直落距合理时吸附，
 * 避免强行跨半屏吸到遥远栏位。
 */
internal fun pickMomoDropTarget(
    footPoint: Offset,
    ledges: List<MomoLedgeSnapshot>,
    safeViewport: Rect,
    spritePx: Float,
): Pair<MomoLedgeSnapshot, Float>? {
    val horizontalGrace = spritePx * 0.22f
    val minTopY = footPoint.y - spritePx * 0.36f
    val maxTopY = footPoint.y + spritePx * 2.15f
    var best: Pair<MomoLedgeSnapshot, Float>? = null
    var bestScore = Float.MAX_VALUE
    for (ledge in ledges) {
        val range = momoPatrolRange(ledge, safeViewport, spritePx) ?: continue
        if (footPoint.x < range.start - horizontalGrace || footPoint.x > range.endInclusive + horizontalGrace) continue
        if (ledge.topY < minTopY || ledge.topY > maxTopY) continue
        val clampedX = footPoint.x.coerceIn(range.start, range.endInclusive)
        val verticalDist = abs(ledge.topY - footPoint.y)
        val horizontalDist = abs(clampedX - footPoint.x)
        val score = verticalDist + horizontalDist * 0.45f
        if (score < bestScore) {
            bestScore = score
            best = ledge to clampedX
        }
    }
    return best
}

/**
 * 从当前可见平台中挑选下一个跳跃目标：优先换到不同平台，偏好可达距离内的大卡与底栏。
 */
internal fun pickMomoNextJumpTarget(
    currentLedgeId: String?,
    currentFoot: Offset,
    ledges: List<MomoLedgeSnapshot>,
    safeViewport: Rect,
    spritePx: Float,
    preferredLedgeIds: Set<String> = emptySet(),
    random: Random = Random.Default,
): Pair<MomoLedgeSnapshot, Float>? {
    val candidates = ledges.mapNotNull { ledge ->
        if (ledge.id == currentLedgeId) return@mapNotNull null
        val range = momoPatrolRange(ledge, safeViewport, spritePx) ?: return@mapNotNull null
        val span = range.endInclusive - range.start
        val targetX = if (span > spritePx * 0.25f) {
            range.start + span * (0.18f + random.nextFloat() * 0.64f)
        } else {
            (range.start + range.endInclusive) * 0.5f
        }
        val dist = sqrt((targetX - currentFoot.x).let { it * it } + (ledge.topY - currentFoot.y).let { it * it })
        if (dist < spritePx * 0.65f || dist > safeViewport.height * 0.85f) return@mapNotNull null
        val affinityBoost = if (ledge.id in preferredLedgeIds) 2.2f else 1f
        val weight = ledge.kind.priority.toFloat() * (if (ledge.allowPeekBehind) 1.25f else 1f) * affinityBoost
        Triple(ledge, targetX, weight)
    }
    if (candidates.isEmpty()) return null
    val totalWeight = candidates.sumOf { it.third.toDouble() }.toFloat().coerceAtLeast(1e-4f)
    var pick = random.nextFloat() * totalWeight
    for ((ledge, x, w) in candidates) {
        pick -= w
        if (pick <= 0f) return ledge to x
    }
    val last = candidates.last()
    return last.first to last.second
}

/** 根据用户点击/停留点定位对应可见卡片平台，供好奇凑近或目光跟随使用。 */
internal fun findMomoLedgeForPoint(
    point: Offset,
    ledges: List<MomoLedgeSnapshot>,
    safeViewport: Rect,
    spritePx: Float,
): Pair<MomoLedgeSnapshot, Float>? {
    val hit = ledges
        .filter { it.visibleBounds.contains(point) }
        .maxByOrNull { it.kind.priority }
        ?: return null
    val range = momoPatrolRange(hit, safeViewport, spritePx) ?: return null
    return hit to point.x.coerceIn(range.start, range.endInclusive)
}

/** 滚动把当前栖息卡片推向安全区边缘时，挑选紧急撤离落点（优先固定底栏/迷你播控，其次屏内稳定大卡）。 */
internal fun pickMomoSafeRetreatLedge(
    excludeId: String?,
    currentFoot: Offset,
    ledges: List<MomoLedgeSnapshot>,
    safeViewport: Rect,
    spritePx: Float,
): Pair<MomoLedgeSnapshot, Float>? {
    val safeMargin = spritePx * 0.35f
    val viable = ledges.filter {
        it.id != excludeId &&
            it.topY >= safeViewport.top + spritePx * 0.72f &&
            it.topY <= safeViewport.bottom - safeMargin * 0.2f
    }
    val chosen = viable.sortedWith(
        compareByDescending<MomoLedgeSnapshot> { it.isFixed }
            .thenByDescending { it.kind.priority }
            .thenBy { abs(it.topY - currentFoot.y) },
    ).firstOrNull() ?: return null
    val range = momoPatrolRange(chosen, safeViewport, spritePx) ?: return null
    val x = currentFoot.x.coerceIn(range.start, range.endInclusive)
    return chosen to x
}
