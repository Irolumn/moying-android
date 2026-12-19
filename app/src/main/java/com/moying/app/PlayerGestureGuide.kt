package com.moying.app

import androidx.compose.foundation.background
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.runtime.*
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.semantics.stateDescription
import androidx.compose.ui.unit.dp

/** 在播放页就地调整。与全局手势设置共用一个状态，关闭双击跳转后仍保留原步长。 */
@OptIn(ExperimentalLayoutApi::class)
@Composable
internal fun PlayerGestureGuide(appearance: AppAppearanceState, onMedia: Boolean) {
    var expanded by rememberSaveable { mutableStateOf(false) }
    val enabled = appearance.doubleTapSeekEnabled
    val step = appearance.doubleTapStepSeconds
    val ink = if (onMedia) VideoOverlayTokens.TextPrimary else Theme.Colors.Text
    val detail = if (onMedia) VideoOverlayTokens.TextSecondary else Theme.Colors.Secondary
    val surface = if (onMedia) Color.Black.copy(alpha = .38f) else Theme.Colors.Surface
    Column(Modifier.fillMaxWidth().clip(RoundedCornerShape(20.dp)).background(surface)) {
        Row(
            Modifier.fillMaxWidth().heightIn(min = 52.dp)
                .semantics { stateDescription = if (expanded) "已展开" else "已收起" }
                .hapticClickable { expanded = !expanded }
                .padding(horizontal = 14.dp, vertical = 8.dp),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            Column(Modifier.weight(1f)) {
                AppText("手势指南", style = Theme.Type.Label, color = ink)
                AppText(if (enabled) "双击两侧跳转 ${step} 秒" else "双击暂停或播放", style = Theme.Type.Caption, color = detail)
            }
            AppText(if (expanded) "收起" else "调整", style = Theme.Type.Caption,
                color = if (onMedia) VideoOverlayTokens.Accent else Theme.Colors.Accent)
        }
        if (expanded) {
            Column(Modifier.padding(start = 12.dp, end = 12.dp, bottom = 14.dp),
                verticalArrangement = Arrangement.spacedBy(10.dp)) {
                FlowRow(horizontalArrangement = Arrangement.spacedBy(4.dp), verticalArrangement = Arrangement.spacedBy(4.dp)) {
                    PlayerChip("关闭", { appearance.setDoubleTapSeekEnabled(false) }, !enabled, glass = !onMedia)
                    PlayerSeekPolicy.seconds.forEach { value ->
                        PlayerChip("${value}秒", {
                            appearance.setDoubleTapStep(value)
                            if (!enabled) appearance.setDoubleTapSeekEnabled(true)
                        }, enabled && step == value, glass = !onMedia)
                    }
                }
                Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(4.dp)) {
                    val zones = if (enabled) listOf("快退", "暂停 / 播放", "快进") else listOf("双击任意位置暂停 / 播放")
                    zones.forEachIndexed { i, label ->
                        Box(Modifier.weight(if (i == 1) 1.45f else 1f).heightIn(min = 46.dp)
                            .background(ink.copy(alpha = .09f), RoundedCornerShape(12.dp)).padding(4.dp),
                            contentAlignment = Alignment.Center) {
                            AppText(label, style = Theme.Type.Caption, color = ink)
                        }
                    }
                }
                AppText("左右滑动预览进度，向上滑再松手取消。\n左侧上下滑调亮度，右侧调音量。", style = Theme.Type.Caption, color = detail)
                AppText("长按临时 ${appearance.holdSpeed.toInt()}×，左右滑动调档，上滑松手锁定倍速。全屏时可双指缩放。", style = Theme.Type.Caption, color = detail)
            }
        }
    }
}
