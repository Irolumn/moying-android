package com.moying.app

import androidx.compose.runtime.staticCompositionLocalOf
import androidx.window.core.layout.WindowSizeClass

/**
 * 输入：当前窗口可用宽高（dp）；
 * 输出：由窗口尺寸类派生的布局判断。断点沿用 androidx.window（600/840dp 宽、480/900dp 高），
 * 折叠屏、分屏、平板和手机横竖屏都用同一套窗口尺寸判断，不看设备型号。
 */
internal data class WindowLayout(
    val widthDp: Int,
    val heightDp: Int,
    val smallestWidthDp: Int = minOf(widthDp, heightDp),
) {
    private val sizeClass = WindowSizeClass.compute(widthDp.toFloat(), heightDp.toFloat())

    val isLandscape: Boolean get() = widthDp > heightDp
    val isWide: Boolean get() = sizeClass.isWidthAtLeastBreakpoint(WindowSizeClass.WIDTH_DP_MEDIUM_LOWER_BOUND)
    val isExpandedWidth: Boolean get() = sizeClass.isWidthAtLeastBreakpoint(WindowSizeClass.WIDTH_DP_EXPANDED_LOWER_BOUND)
    val hasCompactHeight: Boolean get() = !sizeClass.isHeightAtLeastBreakpoint(WindowSizeClass.HEIGHT_DP_MEDIUM_LOWER_BOUND)
    // 平板 / 折叠屏展开态 / 8寸小平板（smallestWidthDp >= 520dp）：允许全程自由横竖屏，横屏打开直出横屏不锁竖屏。
    val isTablet: Boolean get() = smallestWidthDp >= 520 || (isWide && !hasCompactHeight)
    // 宽屏大窗口：满足平板身份且当前窗口具备中/宽屏宽度，排除手机横屏（smallestWidth < 520 且高度紧凑）。
    val isLargeScreen: Boolean get() = isTablet && isWide
    // 平板横屏形态：左侧悬浮液态玻璃导航栏 + 影院分栏布局。
    val useTabletSideRail: Boolean get() = isLargeScreen && isLandscape
}

/** 首页、历史、播放页和面板共用同一个窗口尺寸实例。 */
internal val LocalWindowLayout = staticCompositionLocalOf { WindowLayout(411, 891) }
