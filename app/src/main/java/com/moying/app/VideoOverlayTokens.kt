package com.moying.app

import androidx.compose.ui.graphics.Color

/**
 * 视频播放舞台浮层（全屏抽屉、弹幕/字幕/书签/投屏/片头面板）专属深色语义令牌。
 *
 * 无论应用处于浅色或深色主题，视频画布与全屏折射抽屉均为深暗光学介质；
 * 统一使用本色板避免浅色模式的白底输入框或暗主色泄漏进深色抽屉导致低对比度。
 */
internal object VideoOverlayTokens {
    val DrawerScrim = Color(0x52000000)
    val CardSurface = Color(0x30FFFFFF)
    val CardSurfaceSubtle = Color(0x1EFFFFFF)
    val SelectedSurface = Color(0x424B8BFF)
    val SelectedBorder = Color(0x998BB8FF)
    val FieldFill = Color(0x28080D16)
    val FieldBorder = Color(0x3DFFFFFF)
    val Divider = Color(0x26FFFFFF)
    val TextPrimary = Color(0xFFF7F9FF)
    val TextSecondary = Color(0xFFD3DAE5)
    val TextMuted = Color(0xFFA8B4C6)
    val Accent = Color(0xFF8BB8FF)
    val OnAccent = Color(0xFF0A111E)
    val Danger = Color(0xFFFF7B84)
    val BookmarkMarker = Color(0xFFFFCA6B)
    val IntroMarker = Color(0xFF6DD49B)
}
