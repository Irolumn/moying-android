package com.moying.app

import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.core.Spring
import androidx.compose.animation.core.animateDpAsState
import androidx.compose.animation.core.snap
import androidx.compose.animation.core.spring
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.animation.slideInVertically
import androidx.compose.animation.slideOutVertically
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxScope
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ColumnScope
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.ime
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.remember
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.drawOutline
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.LocalFocusManager
import androidx.compose.ui.platform.LocalSoftwareKeyboardController
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp

/** 竖屏抽屉上下安全边距计算结果（dp）。 */
internal data class PortraitDrawerVerticalInsets(
    val topPaddingDp: Float,
    val bottomPaddingDp: Float,
)

/**
 * 计算竖屏播放抽屉的上下边距：
 * - 未弹出软键盘时锚定在控制栏正下方，让 16:9 视频舞台与玻璃控制栏 100% 可见，底部避让悬浮导航栏；
 * - 弹出软键盘时用键盘高度替代底栏占位（绝不叠加 `ime + navBottom` 导致双重挤压），并动态上移抽屉顶缘，
 *   确保弹幕链接/搜索、字幕台词搜索、书签备注等输入框始终拥有充裕可滚动展示空间。
 */
internal fun computePortraitDrawerVerticalInsets(
    totalHeightDp: Float,
    topInsetDp: Float,
    controlsBottomDp: Float,
    navBottomPaddingDp: Float,
    imeBottomDp: Float,
    minUsableHeightDp: Float = 320f,
    desiredKeyboardHeightDp: Float = 380f,
): PortraitDrawerVerticalInsets {
    val safeTotal = totalHeightDp.coerceAtLeast(1f)
    val safeTopInset = topInsetDp.coerceAtLeast(0f)
    val edgeGap = 8f
    val minTop = (safeTopInset + edgeGap).coerceAtMost(safeTotal)
    val anchorTop = (controlsBottomDp + 6f).coerceIn(minTop, safeTotal)
    if (imeBottomDp <= 1f) {
        val normalBottom = (navBottomPaddingDp + edgeGap).coerceAtLeast(edgeGap)
        val normalAvailable = safeTotal - anchorTop - normalBottom
        val resolvedTop = if (normalAvailable >= 180f) {
            anchorTop
        } else {
            (safeTotal - normalBottom - 220f).coerceIn(minTop, anchorTop)
        }
        return PortraitDrawerVerticalInsets(
            topPaddingDp = resolvedTop,
            bottomPaddingDp = normalBottom,
        )
    }
    val keyboardBottom = imeBottomDp + edgeGap
    val maxUsableAboveKeyboard = (safeTotal - minTop - keyboardBottom).coerceAtLeast(120f)
    val spaceBelowControls = safeTotal - anchorTop - keyboardBottom
    val resolvedTop = if (spaceBelowControls >= minUsableHeightDp) {
        anchorTop
    } else {
        val targetHeight = desiredKeyboardHeightDp.coerceAtMost(maxUsableAboveKeyboard)
        (safeTotal - keyboardBottom - targetHeight).coerceIn(minTop, anchorTop)
    }
    return PortraitDrawerVerticalInsets(
        topPaddingDp = resolvedTop,
        bottomPaddingDp = keyboardBottom,
    )
}

/**
 * 竖屏抽屉宿主（挂载于播放页根容器）：
 * 平时锚定在控制栏正下方，保持上方 16:9 视频舞台与控制栏 100% 可见；
 * 弹出软键盘时自动解除底栏重复占位并平滑上抬顶缘，彻底杜绝输入框折叠或不可见。
 */
@Composable
internal fun BoxScope.PlayerPortraitDrawerHost(
    visible: Boolean,
    activePanelName: String?,
    canToggleEpisodeOrder: Boolean,
    reverseEpisodes: Boolean,
    topInset: Dp,
    controlsBottom: Dp,
    bottomPadding: Dp,
    reducedMotion: Boolean,
    onToggleReverseEpisodes: () -> Unit,
    onDismiss: () -> Unit,
    content: @Composable ColumnScope.() -> Unit,
) {
    val density = LocalDensity.current
    val focusManager = LocalFocusManager.current
    val keyboard = LocalSoftwareKeyboardController.current
    val dismissAndHideKeyboard = {
        focusManager.clearFocus(force = true)
        keyboard?.hide()
        onDismiss()
    }
    val imeBottomDp = with(density) { WindowInsets.ime.getBottom(density).toDp() }
    val imeOpen = imeBottomDp > 1.dp
    val scrimInteraction = remember { MutableInteractionSource() }
    val panelInteraction = remember { MutableInteractionSource() }
    BoxWithConstraints(Modifier.matchParentSize()) {
        val insets = computePortraitDrawerVerticalInsets(
            totalHeightDp = maxHeight.value,
            topInsetDp = topInset.value,
            controlsBottomDp = controlsBottom.value,
            navBottomPaddingDp = bottomPadding.value,
            imeBottomDp = imeBottomDp.value,
        )
        val animatedTop by animateDpAsState(
            targetValue = insets.topPaddingDp.dp,
            animationSpec = if (reducedMotion) snap() else spring(Spring.DampingRatioNoBouncy, 520f),
            label = "portrait-drawer-top",
        )
        val scrimTop by animateDpAsState(
            targetValue = if (imeOpen) 0.dp else controlsBottom.coerceAtLeast(0.dp),
            animationSpec = if (reducedMotion) snap() else spring(Spring.DampingRatioNoBouncy, 520f),
            label = "portrait-drawer-scrim-top",
        )
        AnimatedVisibility(
            visible = visible,
            modifier = Modifier.matchParentSize().padding(top = scrimTop),
            enter = fadeIn(AppleMotion.floatSmooth(reducedMotion)),
            exit = fadeOut(AppleMotion.floatSnappy(reducedMotion)),
        ) {
            Box(
                Modifier.fillMaxSize()
                    .background(Theme.Appearance.PanelScrim.copy(alpha = if (Theme.isDark) 0.44f else 0.26f))
                    .clickable(
                        interactionSource = scrimInteraction,
                        indication = null,
                        onClick = dismissAndHideKeyboard,
                    ),
            )
        }
        AnimatedVisibility(
            visible = visible,
            modifier = Modifier.align(Alignment.BottomCenter)
                .fillMaxSize()
                .padding(
                    start = Theme.Space.Medium,
                    end = Theme.Space.Medium,
                    top = animatedTop,
                    bottom = insets.bottomPaddingDp.dp,
                ),
            enter = fadeIn(AppleMotion.floatSmooth(reducedMotion)) +
                slideInVertically(AppleMotion.offsetSmooth(reducedMotion)) { it / 3 },
            exit = fadeOut(AppleMotion.floatSnappy(reducedMotion)) +
                slideOutVertically(AppleMotion.offsetSnappy(reducedMotion)) { it / 3 },
        ) {
            val shape = RoundedCornerShape(24.dp)
            val panelWash = Theme.Colors.Surface.copy(alpha = if (Theme.isDark) 0.34f else 0.44f)
            AmbientGlassSurface(
                modifier = Modifier.fillMaxSize()
                    .clickable(
                        interactionSource = panelInteraction,
                        indication = null,
                        onClick = {},
                    ),
                shape = shape,
                lightResponse = false,
                style = CatalogGlassStyle.OSHIN_PANEL,
                surfaceOverlay = { outline -> drawOutline(outline, panelWash) },
            ) {
                Column(
                    Modifier.fillMaxSize().padding(Theme.Space.Medium),
                    verticalArrangement = Arrangement.spacedBy(Theme.Space.XSmall),
                ) {
                    Row(
                        Modifier.fillMaxWidth().height(Theme.Size.PlayerPanelHeaderHeight),
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.spacedBy(Theme.Space.XSmall),
                    ) {
                        AppText(
                            activePanelName.orEmpty(),
                            style = Theme.Type.Section,
                            modifier = Modifier.weight(Theme.Size.Weight),
                        )
                        if (activePanelName == "选集" && canToggleEpisodeOrder) {
                            PlayerChip(if (reverseEpisodes) "倒序" else "正序", onToggleReverseEpisodes, glass = true)
                        }
                        IconAction("关闭面板", Theme.IconPaths.Close, dismissAndHideKeyboard)
                    }
                    content()
                }
            }
        }
    }
}
