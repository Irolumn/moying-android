package com.moying.app

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.unit.dp

@Composable
internal fun IntroSkipButton(onClick: () -> Unit, modifier: Modifier = Modifier) {
    GlassSurface(
        modifier = modifier,
        shape = RoundedCornerShape(Theme.Radius.Pill),
        tint = Theme.Glass.VideoGlassTint,
        style = CatalogGlassStyle.SCROLL,
        pressDeformation = true,
    ) {
        Box(
            Modifier.heightIn(min = Theme.Size.Touch)
                .hapticClickable(onClick = onClick)
                .padding(horizontal = Theme.Space.Large),
            contentAlignment = Alignment.Center,
        ) {
            AppText("跳过片头", style = Theme.Type.Label, color = Theme.Colors.OnMedia)
        }
    }
}

@Composable
internal fun IntroSkipSettings(
    manualEndMillis: Long?,
    outroSkipMillis: Long,
    detected: DetectedIntro?,
    autoSkip: Boolean,
    autoDetectNext: Boolean,
    canAutoDetectNext: Boolean,
    currentMillis: Long,
    remainingMillis: Long,
    canSetEnd: Boolean,
    canSetOutro: Boolean,
    canDetect: Boolean,
    detecting: Boolean,
    playing: Boolean,
    detectionMessage: String?,
    nextDetectionMessage: String?,
    onDetect: () -> Unit,
    onSetEnd: () -> Unit,
    onSetEndMillis: ((Long) -> Unit)? = null,
    onSetOutro: () -> Unit,
    onSetOutroMillis: ((Long) -> Unit)? = null,
    onClearOutro: () -> Unit,
    onAutoSkipChange: (Boolean) -> Unit,
    onAutoDetectNextChange: (Boolean) -> Unit,
    onClear: () -> Unit,
) {
    val hasIntro = manualEndMillis != null || detected != null
    val onMedia = LocalVideoBackdrop.current != null
    val secondaryText = if (onMedia) VideoOverlayTokens.TextSecondary else Theme.Colors.Secondary
    Column(
        Modifier.fillMaxWidth().verticalScroll(rememberScrollState())
            .padding(horizontal = Theme.Space.Large, vertical = Theme.Space.Small),
        verticalArrangement = Arrangement.spacedBy(Theme.Space.Small),
    ) {
        AppText(
            when {
                manualEndMillis != null -> "当前线路的手动片头结束点为 ${formatTime(manualEndMillis)}"
                detected != null -> "本集识别到片头 ${formatTime(detected.startMillis)}–${formatTime(detected.endMillis)}"
                canDetect -> "识别片头会比较同一线路的相邻两集，也可以手动设置结束点。"
                else -> "当前线路没有可比对的相邻集，可以手动设置片头结束点。"
            },
            style = Theme.Type.Caption,
            color = secondaryText,
        )
        if (canDetect || detecting) {
            ActionButton(
                when {
                    detecting -> "停止识别"
                    playing -> "暂停并识别片头"
                    else -> "识别片头"
                },
                onDetect,
                modifier = Modifier.fillMaxWidth(),
                primary = false,
            )
        }
        if (detecting || detectionMessage != null) {
            AppText(
                if (detecting) "正在比较两集开场的音频…" else detectionMessage.orEmpty(),
                style = Theme.Type.Caption,
                color = Theme.Colors.Secondary,
            )
        }
        if (onSetEndMillis != null) {
            val baseIntro = manualEndMillis ?: detected?.endMillis ?: 0L
            Row(
                Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.spacedBy(Theme.Space.XSmall),
            ) {
                listOf(60_000L to "1分", 90_000L to "1.5分", 120_000L to "2分").forEach { (ms, tag) ->
                    PlayerChip(
                        text = tag,
                        selected = manualEndMillis == ms,
                        onClick = { onSetEndMillis(ms) },
                        enabled = !detecting,
                        modifier = Modifier.weight(1f),
                    )
                }
                PlayerChip(
                    text = "-5s",
                    onClick = { onSetEndMillis((baseIntro - 5_000L).coerceAtLeast(MinimumIntroEndMillis)) },
                    enabled = !detecting && baseIntro > MinimumIntroEndMillis,
                    modifier = Modifier.weight(0.8f),
                )
                PlayerChip(
                    text = "+5s",
                    onClick = { onSetEndMillis((baseIntro + 5_000L).coerceAtMost(600_000L)) },
                    enabled = !detecting,
                    modifier = Modifier.weight(0.8f),
                )
            }
        }
        ActionButton(
            "将 ${formatTime(currentMillis)} 设为片头结束",
            onSetEnd,
            modifier = Modifier.fillMaxWidth(),
            primary = false,
            enabled = canSetEnd && !detecting,
        )
        MoyingSwitch(
            label = "自动跳过片头",
            checked = hasIntro && autoSkip,
            onCheckedChange = onAutoSkipChange,
            enabled = hasIntro,
            horizontalPadding = Theme.Space.XSmall,
            verticalPadding = Theme.Space.XSmall,
        )
        MoyingSwitch(
            label = "临近看完时识别下一集",
            subtitle = "仅在非计费网络播放时运行",
            checked = autoDetectNext,
            onCheckedChange = onAutoDetectNextChange,
            enabled = canAutoDetectNext,
            horizontalPadding = Theme.Space.XSmall,
            verticalPadding = Theme.Space.XSmall,
        )
        if (nextDetectionMessage != null) {
            AppText(
                nextDetectionMessage,
                style = Theme.Type.Caption,
                color = Theme.Colors.Secondary,
            )
        }
        if (hasIntro) {
            ActionButton(
                if (manualEndMillis != null) "清除手动结束点" else "清除本集识别结果",
                onClear,
                modifier = Modifier.fillMaxWidth(),
                primary = false,
                enabled = !detecting,
            )
        }
        SettingsDivider()
        AppText(
            if (outroSkipMillis > 0L) "当前线路将在片尾剩余 ${formatTime(outroSkipMillis)} 时自动切下一集"
            else "可设定片尾跳过时长，播到片尾自动倒计时连播下一集。",
            style = Theme.Type.Caption,
            color = secondaryText,
        )
        if (onSetOutroMillis != null) {
            Row(
                Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.spacedBy(Theme.Space.XSmall),
            ) {
                listOf(30_000L to "30s", 60_000L to "1分", 90_000L to "1.5分", 120_000L to "2分").forEach { (ms, tag) ->
                    PlayerChip(
                        text = tag,
                        selected = outroSkipMillis == ms,
                        onClick = { onSetOutroMillis(ms) },
                        enabled = !detecting,
                        modifier = Modifier.weight(1f),
                    )
                }
            }
            Row(
                Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.spacedBy(Theme.Space.XSmall),
            ) {
                PlayerChip(
                    text = "片尾 -5s",
                    onClick = { onSetOutroMillis((outroSkipMillis - 5_000L).coerceAtLeast(MinimumOutroMillis)) },
                    enabled = !detecting && outroSkipMillis > MinimumOutroMillis,
                    modifier = Modifier.weight(1f),
                )
                PlayerChip(
                    text = "片尾 +5s",
                    onClick = { onSetOutroMillis((outroSkipMillis + 5_000L).coerceIn(MinimumOutroMillis, MaximumOutroMillis)) },
                    enabled = !detecting,
                    modifier = Modifier.weight(1f),
                )
            }
        }
        ActionButton(
            if (canSetOutro) "将当前剩余 ${formatTime(remainingMillis)} 设为片尾跳过" else "播放到片尾附近可按当前进度设点",
            onSetOutro,
            modifier = Modifier.fillMaxWidth(),
            primary = false,
            enabled = canSetOutro && !detecting,
        )
        if (outroSkipMillis > 0L) {
            ActionButton(
                "清除片尾跳过",
                onClearOutro,
                modifier = Modifier.fillMaxWidth(),
                primary = false,
                enabled = !detecting,
            )
        }
    }
}
