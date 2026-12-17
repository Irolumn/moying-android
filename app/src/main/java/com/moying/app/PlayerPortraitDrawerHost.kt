package com.moying.app

import androidx.compose.animation.AnimatedVisibility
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
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ColumnScope
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.imePadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.runtime.Composable
import androidx.compose.runtime.remember
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.drawOutline
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp

/**
 * 竖屏下方抽屉宿主：当竖屏非分栏打开选集 / 换源 / 字幕 / 弹幕 / 书签 / 投屏 / 片头 / 定时时，
 * 抽屉自详情区平滑滑出覆盖下方详情卡片，上方 16:9 视频舞台与玻璃控制栏全程保持 100% 可见，
 * 彻底告别在 ~200dp 视频小窗内挤压面板或丢失关闭按钮的体验断层。
 */
@Composable
internal fun BoxScope.PlayerPortraitDrawerHost(
    visible: Boolean,
    activePanelName: String?,
    canToggleEpisodeOrder: Boolean,
    reverseEpisodes: Boolean,
    bottomPadding: Dp,
    reducedMotion: Boolean,
    onToggleReverseEpisodes: () -> Unit,
    onDismiss: () -> Unit,
    content: @Composable ColumnScope.() -> Unit,
) {
    val scrimInteraction = remember { MutableInteractionSource() }
    val panelInteraction = remember { MutableInteractionSource() }
    AnimatedVisibility(
        visible = visible,
        modifier = Modifier.matchParentSize(),
        enter = fadeIn(AppleMotion.floatSmooth(reducedMotion)),
        exit = fadeOut(AppleMotion.floatSnappy(reducedMotion)),
    ) {
        Box(
            Modifier.fillMaxSize()
                .background(Theme.Appearance.PanelScrim.copy(alpha = if (Theme.isDark) 0.42f else 0.24f))
                .clickable(
                    interactionSource = scrimInteraction,
                    indication = null,
                    onClick = onDismiss,
                ),
        )
    }
    AnimatedVisibility(
        visible = visible,
        modifier = Modifier.align(Alignment.BottomCenter)
            .fillMaxSize()
            .imePadding()
            .padding(
                start = Theme.Space.Medium,
                end = Theme.Space.Medium,
                top = Theme.Space.Small,
                bottom = bottomPadding + Theme.Space.Small,
            ),
        enter = fadeIn(AppleMotion.floatSmooth(reducedMotion)) +
            slideInVertically(AppleMotion.offsetSmooth(reducedMotion)) { it / 3 },
        exit = fadeOut(AppleMotion.floatSnappy(reducedMotion)) +
            slideOutVertically(AppleMotion.offsetSnappy(reducedMotion)) { it / 3 },
    ) {
        val shape = RoundedCornerShape(24.dp)
        val panelWash = Theme.Colors.Surface.copy(alpha = if (Theme.isDark) 0.64f else 0.78f)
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
                    IconAction("关闭面板", Theme.IconPaths.Close, onDismiss)
                }
                content()
            }
        }
    }
}
