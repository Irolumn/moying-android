package com.moying.app

import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.Shadow

/**
 * 视频播放舞台浮层（全屏抽屉、弹幕/字幕/书签/投屏/片头面板）专属深色语义令牌。
 *
 * 无论应用处于浅色或深色主题，视频画布与全屏折射抽屉均为深暗光学介质；
 * 统一使用本色板避免浅色模式的白底输入框或暗主色泄漏进深色抽屉导致低对比度。
 */
internal object VideoOverlayTokens {
    val DrawerScrim = Color(0xCF080E18)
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

    /** 视频画布上方紧凑玻璃微胶囊的亮底可读性令牌：维持原有尺寸与玻璃质感，纯白/高亮帧上文字仍达 WCAG AA（≥ 4.5:1）。 */
    val CompactPillTint = Color(0xFF0A101B)
    val CompactPillScrim = Color(0xA3060A12)
    val CompactPillSeekForward = Color(0xFFA0FCD9)
    val CompactPillSeekBackward = Color(0xFFFFE694)
    val CompactPillBoostAccent = Color(0xFFFFE28A)
    val CompactPillDanger = Color(0xFFFFD6DA)
    val CompactPillTextShadow = Shadow(
        color = Color(0xD9000000),
        offset = Offset(0f, 1f),
        blurRadius = 3f,
    )
}
