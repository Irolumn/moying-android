package com.moying.app

import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.text.BasicText
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.clearAndSetSemantics
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.role
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.rememberTextMeasurer
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp

internal const val UnknownDurationPlaceholder = "--:--"

internal fun hasKnownDuration(durationMillis: Long): Boolean = durationMillis > Playback.Start

internal fun formatDurationOrPlaceholder(durationMillis: Long): String =
    if (hasKnownDuration(durationMillis)) formatTime(durationMillis) else UnknownDurationPlaceholder

internal fun formatSeekAccessibilityState(
    positionMillis: Long,
    durationMillis: Long,
    fraction: Float,
): String = if (hasKnownDuration(durationMillis)) {
    val safeFraction = if (fraction.isFinite()) fraction.coerceIn(0f, 1f) else 0f
    val value = (durationMillis.toDouble() * safeFraction).toLong().coerceIn(Playback.Start, durationMillis)
    "${formatTime(value)}，总时长 ${formatTime(durationMillis)}"
} else {
    "${formatTime(positionMillis.coerceAtLeast(Playback.Start))}，总时长未知"
}

internal enum class ClockLayout { INLINE, STACKED, SINGLE }

/** 优先完整并排，其次分层。极大字号仅保留一项，仍可点按查看剩余时间。 */
internal fun resolveClockLayout(
    availableWidth: Int,
    availableHeight: Int,
    pairWidth: Int,
    pairHeight: Int,
): ClockLayout = when {
    pairWidth <= availableWidth -> ClockLayout.INLINE
    pairHeight <= availableHeight -> ClockLayout.STACKED
    else -> ClockLayout.SINGLE
}

@Composable
internal fun PlaybackClock(
    position: Long,
    duration: Long,
    modifier: Modifier = Modifier,
) {
    var preferRemaining by rememberSaveable { mutableStateOf(false) }
    val known = hasKnownDuration(duration)
    val remaining = (duration - position.coerceAtLeast(0L)).coerceAtLeast(0L)
    val elapsedLabel = remember(position / 1_000L) { formatTime(position) }
    val durationLabel = remember(known, duration / 1_000L) { formatDurationOrPlaceholder(duration) }
    val remainingLabel = remember(remaining / 1_000L) { formatTime(remaining) }
    val showRemaining = preferRemaining && known
    val secondaryLabel = if (showRemaining) "-$remainingLabel" else durationLabel
    val onVideo = LocalVideoBackdrop.current != null
    val primary = Theme.Type.PlayerStatus.copy(
        color = if (onVideo) VideoOverlayTokens.TextPrimary else Theme.Colors.Text,
        lineHeight = 16.sp,
    )
    val secondary = Theme.Type.NumericCaption.copy(
        color = if (onVideo) VideoOverlayTokens.TextSecondary else Theme.Colors.Secondary,
        lineHeight = 16.sp,
    )
    val measurer = rememberTextMeasurer()
    // 测量最大位数，预留负号。跨整点、倒计时或点按切换时不改变布局。
    val pattern = if (durationLabel.length >= elapsedLabel.length) durationLabel else elapsedLabel
    val (pairWidth, pairHeight) = remember(measurer, pattern.length, primary, secondary) {
        val left = measurer.measure(pattern, style = primary).size
        val right = measurer.measure(" / -$pattern", style = secondary).size
        left.width + right.width to left.height + right.height
    }
    BoxWithConstraints(
        modifier.fillMaxHeight()
            .semantics {
                role = Role.Button
                contentDescription = when {
                    !known -> "已播放 $elapsedLabel，总时长未知"
                    showRemaining -> "已播放 $elapsedLabel，剩余 $remainingLabel，点按切换已播时间和总时长"
                    else -> "已播放 $elapsedLabel，总时长 $durationLabel，点按查看剩余时间"
                }
            }
            .hapticClickable(enabled = known) { preferRemaining = !preferRemaining }
            .padding(end = 2.dp),
        contentAlignment = Alignment.CenterStart,
    ) {
        val text = Modifier.clearAndSetSemantics { }
        when (resolveClockLayout(constraints.maxWidth, constraints.maxHeight, pairWidth, pairHeight)) {
            ClockLayout.INLINE -> Row(verticalAlignment = Alignment.CenterVertically) {
                BasicText(elapsedLabel, text, style = primary, maxLines = 1)
                BasicText(" / $secondaryLabel", text, style = secondary, maxLines = 1)
            }
            ClockLayout.STACKED -> Column {
                BasicText(elapsedLabel, text, style = primary, maxLines = 1)
                BasicText(secondaryLabel, text, style = secondary, maxLines = 1)
            }
            ClockLayout.SINGLE -> BasicText(
                if (showRemaining) secondaryLabel else elapsedLabel,
                text,
                style = primary,
                maxLines = 1,
            )
        }
    }
}
