package com.moying.app

import androidx.compose.runtime.staticCompositionLocalOf
import androidx.window.core.layout.WindowSizeClass

/** 响应式窗口宽度分级（沿用 AndroidX WindowSizeClass：COMPACT < 600 / MEDIUM 600–839 / EXPANDED >= 840）。 */
internal enum class WindowWidthTier {
    COMPACT,
    MEDIUM,
    EXPANDED,
}

/** 响应式窗口高度分级（沿用 AndroidX WindowSizeClass：COMPACT < 480 / MEDIUM 480–899 / EXPANDED >= 900）。 */
internal enum class WindowHeightTier {
    COMPACT,
    MEDIUM,
    EXPANDED,
}

/**
 * 输入：当前窗口可用宽高（dp）与最小屏幕宽度；
 * 输出：全应用唯一的响应式布局断点源。
 * 折叠屏展开态、平板横竖屏、多窗分屏和手机横竖屏全部由此派生，不再在业务页面分散硬编码宽度阈值。
 */
internal data class WindowLayout(
    val widthDp: Int,
    val heightDp: Int,
    val smallestWidthDp: Int = minOf(widthDp, heightDp),
) {
    private val sizeClass = WindowSizeClass.compute(widthDp.toFloat(), heightDp.toFloat())

    val widthTier: WindowWidthTier
        get() = when {
            sizeClass.isWidthAtLeastBreakpoint(WindowSizeClass.WIDTH_DP_EXPANDED_LOWER_BOUND) -> WindowWidthTier.EXPANDED
            sizeClass.isWidthAtLeastBreakpoint(WindowSizeClass.WIDTH_DP_MEDIUM_LOWER_BOUND) -> WindowWidthTier.MEDIUM
            else -> WindowWidthTier.COMPACT
        }

    val heightTier: WindowHeightTier
        get() = when {
            sizeClass.isHeightAtLeastBreakpoint(WindowSizeClass.HEIGHT_DP_EXPANDED_LOWER_BOUND) -> WindowHeightTier.EXPANDED
            sizeClass.isHeightAtLeastBreakpoint(WindowSizeClass.HEIGHT_DP_MEDIUM_LOWER_BOUND) -> WindowHeightTier.MEDIUM
            else -> WindowHeightTier.COMPACT
        }

    val isLandscape: Boolean get() = widthDp > heightDp
    val isWide: Boolean get() = widthTier != WindowWidthTier.COMPACT
    val isExpandedWidth: Boolean get() = widthTier == WindowWidthTier.EXPANDED
    val hasCompactHeight: Boolean get() = heightTier == WindowHeightTier.COMPACT

    // 平板 / 折叠屏展开态 / 8寸小平板（smallestWidthDp >= 520dp）：允许全程自由横竖屏，横屏打开直出横屏不锁竖屏。
    val isTablet: Boolean get() = smallestWidthDp >= 520 || (isWide && !hasCompactHeight)

    // 宽屏大窗口：满足平板/折叠屏大窗身份且当前宽度 >= 600dp（自动排除手机横屏与平板窄分屏半窗）。
    val isLargeScreen: Boolean get() = isTablet && isWide

    // 左侧悬浮液态玻璃侧边导航轨：覆盖平板横竖屏与折叠屏展开态，手机横屏与窄分屏自动退回底栏。
    val useTabletSideRail: Boolean get() = isLargeScreen

    // 侧栏实际占用宽度（16dp 外边距 + 80dp 侧轨 + 4dp 呼吸间距），用于统一推导真实内容区净宽。
    val railOuterWidthDp: Int get() = if (useTabletSideRail) 100 else 0

    // 扣除侧边导航轨后的内容区净宽（dp），消除“开侧栏后 600–775dp 折叠屏退化布局”的历史错位。
    val contentWidthDp: Int get() = (widthDp - railOuterWidthDp).coerceAtLeast(300)

    // 播放器左右分栏（左 16:9 影院舞台 + 右选集简介）：需大屏横屏或 Expanded 宽窗，避免竖屏折叠屏过度挤压画面。
    val useSplitPlayerLayout: Boolean get() = isLargeScreen && (isLandscape || isExpandedWidth)

    // 首页影院聚光灯与续播卡同排 1.6 : 1 并列：要求内容净宽 >= 640dp，窄折叠屏优雅收敛为限高单栏避免挤压。
    val useSideBySideHomeHero: Boolean get() = isWide && contentWidthDp >= 640

    // 片库单排集成顶栏（左标题 + 中三段玻璃切换 + 右管理）：需侧轨态且净宽充裕，防止窄折叠屏标题与切换条碰撞。
    val useCompactLibraryHeader: Boolean get() = useTabletSideRail && contentWidthDp >= 640

    // 双列宽卡布局（如离线缓存片单）：统一依据内容区净宽，杜绝散落硬编码 maxWidth >= 680.dp。
    val useTwoColumnCards: Boolean get() = contentWidthDp >= 600

    // 浅高度分屏/多窗保护：高度不足 540dp 时侧栏自动收紧纵向间距，绝不裁切底部快捷钮。
    val useCompactRailSpacing: Boolean get() = heightDp < 540

    /** 按窗口宽度分级和容器实际净宽计算均衡的海报列数（3–6 列）。 */
    fun posterColumnsFor(availableWidthDp: Float): Int {
        val stepDp = when (widthTier) {
            WindowWidthTier.COMPACT -> Theme.Layout.PosterColumnStep.value
            WindowWidthTier.MEDIUM -> 156f
            WindowWidthTier.EXPANDED -> 172f
        }
        return (availableWidthDp / stepDp).toInt()
            .coerceIn(Theme.Layout.PosterColumnsMin, Theme.Layout.PosterColumnsMax)
    }
}

/** 首页、片库、播放页和面板共用同一个窗口尺寸实例。 */
internal val LocalWindowLayout = staticCompositionLocalOf { WindowLayout(411, 891) }
