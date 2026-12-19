package com.moying.app

import androidx.compose.animation.core.spring
import androidx.compose.foundation.MutatePriority
import androidx.compose.foundation.gestures.Orientation
import androidx.compose.foundation.gestures.stopScroll
import androidx.compose.foundation.pager.PagerDefaults
import androidx.compose.foundation.pager.PagerState
import androidx.compose.runtime.*
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.input.nestedscroll.NestedScrollConnection
import androidx.compose.ui.input.nestedscroll.NestedScrollSource
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.CoroutineStart
import kotlinx.coroutines.Job
import kotlinx.coroutines.launch
import kotlin.math.abs

internal object NavigationOnlyPageConnection : NestedScrollConnection

/** Foundation 1.7.6 的横向 Pager 偏离整页时，默认预滚动会连同子列表的 Y 位移一起消费。 */
internal class HorizontalPageConnection(
    private val delegate: NestedScrollConnection,
) : NestedScrollConnection by delegate {
    override fun onPreScroll(available: Offset, source: NestedScrollSource): Offset {
        if (available.x == 0f) return Offset.Zero
        val consumed = delegate.onPreScroll(Offset(available.x, 0f), source)
        return Offset(consumed.x, 0f)
    }
}

@Composable
internal fun rememberHorizontalPageConnection(pager: PagerState): NestedScrollConnection {
    val connection = PagerDefaults.pageNestedScrollConnection(pager, Orientation.Horizontal)
    return remember(connection) { HorizontalPageConnection(connection) }
}

/** 主页为两页，片库为三页。边界始终从当前 Pager 读取，切换、拖动和旋转恢复共用。 */
internal fun pagerTarget(page: Int, count: Int) = page.coerceIn(0, (count - 1).coerceAtLeast(0))

internal fun pagerPosition(value: Float, count: Int) =
    value.coerceIn(0f, (count - 1).coerceAtLeast(0).toFloat())

/** 底栏和片库分段各自共享对应 Pager 的连续位置。 */
@Stable
internal class ScreenPagerState(val pager: PagerState, private val scope: CoroutineScope) {
    val position: State<Float> = derivedStateOf { pager.currentPage + pager.currentPageOffsetFraction }
    var committedPage by mutableIntStateOf(pager.currentPage)
        private set
    /** 用户已锁定/即将抵达的目标页；点击导航瞬间立刻更新，消除侧栏/底栏延迟高亮。 */
    var targetPage by mutableIntStateOf(pager.currentPage)
        private set
    var navDragging by mutableStateOf(false)
        private set
    private var settling by mutableStateOf(false)
    var reduceMotion = false
    private var dragOriginPage = pager.currentPage
    private var generation = 0L
    private var latestDesired = position.value
    private var beginJob: Job? = null
    private var settleJob: Job? = null

    val isTransitioning: Boolean get() = navDragging || settling || pager.isScrollInProgress
    // 滑页动画期间（约 220ms）保持非活跃，避免首帧在主线程同步创建 ExoPlayer/SurfaceView 卡住滑页；落地即刻激活播放。
    val activePage: Int? get() = if (navDragging || settling) null else committedPage

    /** 输入：开始拖动；输出：取消旧吸附，停止自动滚动后接管实际分页位置。 */
    fun beginDrag() {
        generation++
        dragOriginPage = pager.currentPage
        navDragging = true
        settling = false
        settleJob?.cancel()
        beginJob?.cancel()
        latestDesired = position.value
        val token = generation
        beginJob = scope.launch(start = CoroutineStart.UNDISPATCHED) {
            pager.stopScroll(MutatePriority.UserInput)
            if (token == generation && navDragging) applyDesiredPosition()
        }
    }

    /** 输入：底栏/侧栏的连续逻辑页码；输出：同一帧移动页面，不为每个 MOVE 排协程。 */
    fun dragTo(value: Float) {
        if (!navDragging || !value.isFinite()) return
        latestDesired = pagerPosition(value, pager.pageCount)
        if (beginJob?.isActive != true) applyDesiredPosition()
    }

    private fun applyDesiredPosition() {
        val pagePixels = pager.layoutInfo.pageSize + pager.layoutInfo.pageSpacing
        if (pagePixels > 0) pager.dispatchRawDelta((latestDesired - position.value) * pagePixels)
    }

    /** 输入：松手目标与速度（页/秒）；输出：连续位置弹性吸附，快速切换取消旧任务。 */
    fun finishDrag(target: Int, velocity: Float) = settleTo(target, velocity)
    fun cancelDrag() {
        if (navDragging) navigateTo(dragOriginPage)
    }
    fun navigateTo(page: Int) = settleTo(page, Theme.Size.EmptyFraction)

    /** 无动画直达指定主浏览页（用于深链或返回恢复列表位置）。 */
    fun showListPage(page: Int) = settleTo(page, Theme.Size.EmptyFraction, animate = false)

    private fun settleTo(page: Int, velocity: Float, animate: Boolean = true) {
        val target = pagerTarget(page, pager.pageCount)
        val token = ++generation
        navDragging = false
        targetPage = target
        beginJob?.cancel()
        settleJob?.cancel()
        settling = true
        settleJob = scope.launch(start = CoroutineStart.UNDISPATCHED) {
            try {
                if (animate && !reduceMotion) {
                    val speed = abs(velocity).takeIf { it.isFinite() }?.coerceAtMost(Theme.NavGlass.MaxSwipeVelocity) ?: 0f
                    // 弹簧控制动效，落位时再消除舍入偏差，避免留下不足一页千分之一的偏移。
                    pager.animateScrollToPage(target, animationSpec = spring(
                        dampingRatio = Theme.PagerMotion.SettleDamping,
                        stiffness = Theme.PagerMotion.SettleStiffness + speed * Theme.PagerMotion.VelocityStiffness,
                        visibilityThreshold = Theme.PagerMotion.SettleVisibilityThresholdPx,
                    ))
                    if (token == generation && !pager.isScrollInProgress &&
                        pager.currentPage == target && pager.currentPageOffsetFraction != 0f
                    ) {
                        pager.scrollToPage(target)
                    }
                } else {
                    pager.scrollToPage(target)
                }
                if (token == generation) committedPage = target
            } finally {
                if (token == generation) settling = false
            }
        }
    }

    /** 输入：恢复后的分页状态；输出：消除旋转/重建中保存的半页，避免停在中缝。 */
    fun restorePosition() {
        if (!isTransitioning && pager.currentPageOffsetFraction != 0f) {
            settleTo(pager.currentPage, Theme.Size.EmptyFraction, animate = false)
        }
    }

    fun dispose() {
        generation++
        beginJob?.cancel()
        settleJob?.cancel()
    }
}

@Composable
internal fun rememberScreenPagerState(pager: PagerState): ScreenPagerState {
    val scope = rememberCoroutineScope()
    val state = remember(pager, scope) { ScreenPagerState(pager, scope) }
    val reduced = LocalReducedMotion.current
    SideEffect { state.reduceMotion = reduced }
    LaunchedEffect(state) { state.restorePosition() }
    DisposableEffect(state) { onDispose { state.dispose() } }
    return state
}
