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

@Composable
internal fun PlayerGestureGuide(appearance: AppAppearanceState, onMedia: Boolean) {
    var expanded by rememberSaveable { mutableStateOf(false) }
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
                AppText("双击任意位置暂停或播放", style = Theme.Type.Caption, color = detail)
            }
            AppText(if (expanded) "收起" else "展开", style = Theme.Type.Caption,
                color = if (onMedia) VideoOverlayTokens.Accent else Theme.Colors.Accent)
        }
        if (expanded) {
            Column(Modifier.padding(start = 12.dp, end = 12.dp, bottom = 14.dp),
                verticalArrangement = Arrangement.spacedBy(10.dp)) {
                AppText("单击显示或隐藏控制栏。\n左右滑动预览进度，向上滑再松手取消。\n左侧上下滑调亮度（拉到底进入暗夜护眼），右侧调音量（上滑超 100% 开启音量增强）。", style = Theme.Type.Caption, color = detail)
                AppText("长按临时 ${appearance.holdSpeed.toInt()}×，左右滑动调档，上滑松手锁定倍速。全屏时可双指缩放。", style = Theme.Type.Caption, color = detail)
            }
        }
    }
}
