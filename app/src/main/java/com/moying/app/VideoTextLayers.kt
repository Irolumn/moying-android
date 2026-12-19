package com.moying.app

import androidx.compose.foundation.background
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.BasicText
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.drawWithContent
import androidx.compose.ui.graphics.drawscope.clipRect
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.Shadow
import androidx.compose.ui.layout.onSizeChanged
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import kotlinx.coroutines.delay
import java.util.Locale

internal fun subtitleWakeDelay(untilMs: Long?, speed: Float): Long {
    val rate = speed.takeIf { it.isFinite() && it > 0f } ?: 1f
    return if (untilMs == null) 500L else (untilMs / rate).toLong().coerceIn(16L, 500L)
}

/** 仅外置字幕按下一条的开始或结束时刻唤醒。重读媒体时钟以处理暂停、跳转和变速。 */
@Composable
private fun currentCue(track: SubtitleTrack?, offset: Long, position: Long, controller: PlayerController, running: Boolean): String? {
    if (track == null) return null
    if (!running) return track.activeTextAt(position, offset)
    val speed = controller.speed
    val cue by produceState(track.activeTextAt(position, offset), track, offset, position, speed) {
        var cursor = position
        while (true) {
            val sample = track.sampleAt(cursor, offset)
            value = sample.text
            val until = sample.untilChangeMillis ?: break
            delay(subtitleWakeDelay(until, speed))
            cursor = controller.getPosition()
        }
    }
    return cue
}

@Composable
internal fun BoxScope.VideoTextLayers(
    controller: PlayerController,
    position: Long,
    active: Boolean,
    primary: SubtitleTrack?,
    secondary: SubtitleTrack?,
    style: SubtitleStyleConfig,
    comments: DanmakuTrack?,
    config: DanmakuConfig,
    dockHeight: Dp,
    drawerSpace: Dp,
    playButtonLift: Dp?,
    textFootprint: MutableIntState,
) {
    val running = active && controller.isPlaying && !controller.isBuffering
    val (first, second) = combineSubtitleTexts(
        primary != null, secondary != null,
        currentCue(primary, style.offsetMillis, position, controller, running),
        currentCue(secondary, style.secondaryOffsetMillis, position, controller, running),
        controller.activeEmbeddedCueText, style,
    )
    val density = LocalDensity.current
    val textHeight = textFootprint.intValue
    val visible = !first.isNullOrBlank() || !second.isNullOrBlank()
    val commentArea = if (drawerSpace <= 0.dp) Modifier.matchParentSize() else Modifier.matchParentSize().drawWithContent {
        clipRect(right = size.width - drawerSpace.toPx()) { this@drawWithContent.drawContent() }
    }
    DanmakuOverlay(track = comments, config = config, positionMillis = position,
        isPlaying = running, active = active, modifier = commentArea,
        playButtonLiftPx = with(density) { playButtonLift?.toPx() },
        playbackSpeed = controller.speed, hasSubtitle = visible,
        reservedBottomPx = with(density) {
            if (visible && textHeight > 0) textHeight + 6.dp.toPx()
            else dockHeight.toPx() + if (visible) 76.dp.toPx() else 8.dp.toPx()
        },
        reservedTopPx = with(density) { if (dockHeight > 0.dp) 56.dp.toPx() else 0f },
    )
    if (visible) {
        SubtitleOverlay(first, second, style, dockHeight, Modifier.align(Alignment.BottomCenter)
            .padding(end = drawerSpace).onSizeChanged { textFootprint.intValue = it.height })
    } else {
        SideEffect { textFootprint.intValue = 0 }
    }
}

internal data class SubtitleSpace(val primaryLines: Int, val secondaryLines: Int)

internal fun subtitleSpace(heightSp: Float, primarySize: Float, secondarySize: Float, dual: Boolean): SubtitleSpace {
    val main = primarySize.coerceAtLeast(11f) * 1.32f
    val sub = secondarySize.coerceAtLeast(11f) * 1.30f
    if (!dual) return SubtitleSpace((heightSp / main).toInt().coerceIn(1, 5), 0)
    val pairs = (heightSp / (main + sub)).toInt().coerceIn(1, 3)
    val extra = if (heightSp - pairs * (main + sub) >= main && pairs < 3) 1 else 0
    return SubtitleSpace(pairs + extra, pairs)
}

@Composable
internal fun SubtitleOverlay(
    primary: String?, secondary: String?, style: SubtitleStyleConfig,
    dockHeight: Dp, modifier: Modifier = Modifier,
) {
    val dual = !primary.isNullOrBlank() && !secondary.isNullOrBlank()
    val density = LocalDensity.current
    val margin = if (dockHeight > 0.dp) 8.dp else style.bottomMarginDp.dp
    val shadow = if (style.outlineEnabled) Shadow(Color.Black, Offset(0f, 1.5f), 4f) else null
    BoxWithConstraints(
        modifier.fillMaxWidth().padding(start = 14.dp, end = 14.dp, bottom = margin + dockHeight),
        contentAlignment = Alignment.BottomCenter,
    ) {
        val topAllowance = if (dockHeight > 0.dp) 60.dp else 0.dp
        val available = with(density) { (maxHeight - topAllowance - 16.dp).coerceAtLeast(1.dp).toSp().value }
        val mainSize = style.fontSizeSp.coerceAtMost(available / if (dual) 2.7f else 1.35f).coerceAtLeast(11f)
        val subSize = (mainSize * style.secondaryScale).coerceIn(11f, 28f)
        val space = subtitleSpace(available, mainSize, subSize, dual)
        val alpha = when {
            style.backgroundAlpha <= 0f -> 0f
            style.backgroundAlpha < .55f -> .60f
            else -> style.backgroundAlpha
        }
        Column(Modifier.clip(RoundedCornerShape(10.dp)).background(Color.Black.copy(alpha = alpha))
            .padding(horizontal = 10.dp, vertical = 5.dp),
            horizontalAlignment = Alignment.CenterHorizontally, verticalArrangement = Arrangement.spacedBy(3.dp)) {
            if (!primary.isNullOrBlank()) {
                BasicText(primary, style = TextStyle(color = style.textColor, fontSize = mainSize.sp,
                    lineHeight = (mainSize * 1.32f).sp, fontWeight = FontWeight.Medium,
                    textAlign = TextAlign.Center, shadow = shadow),
                    maxLines = space.primaryLines, overflow = TextOverflow.Ellipsis)
            }
            if (!secondary.isNullOrBlank()) {
                BasicText(secondary, style = TextStyle(color = style.secondaryTextColor, fontSize = subSize.sp,
                    lineHeight = (subSize * 1.30f).sp, textAlign = TextAlign.Center, shadow = shadow),
                    maxLines = if (dual) space.secondaryLines else space.primaryLines, overflow = TextOverflow.Ellipsis)
            }
        }
    }
}

@Composable
internal fun SubtitleStylePreview(style: SubtitleStyleConfig) {
    val sky = remember { Brush.linearGradient(listOf(Color(0xFF172941), Color(0xFF567591), Color(0xFFFFD6A1))) }
    Box(Modifier.fillMaxWidth().height(138.dp).clip(RoundedCornerShape(20.dp)).background(sky)) {
        AppText("双语预览", style = Theme.Type.Caption, color = Color.White, modifier = Modifier.padding(12.dp))
        SubtitleOverlay("在夜色中启程", "Into the night", style, 0.dp, Modifier.align(Alignment.BottomCenter))
    }
}

internal fun syncLabel(offset: Long): String = if (offset == 0L) "无偏移" else
    (if (offset > 0L) "提前 " else "延后 ") + String.format(Locale.ROOT, "%.1f 秒", kotlin.math.abs(offset) / 1000f)

@OptIn(ExperimentalLayoutApi::class)
@Composable
internal fun SyncOffsetControl(
    label: String, offset: Long, limit: Long, fine: Long, coarse: Long, onChange: (Long) -> Unit,
) {
    val ink = if (LocalVideoBackdrop.current != null) VideoOverlayTokens.TextSecondary else Theme.Colors.Secondary
    Column(verticalArrangement = Arrangement.spacedBy(6.dp)) {
        Row(Modifier.fillMaxWidth().heightIn(min = 40.dp), verticalAlignment = Alignment.CenterVertically) {
            AppText("$label · ${syncLabel(offset)}", style = Theme.Type.Caption, color = ink, modifier = Modifier.weight(1f))
            PlayerChip("归零", { onChange(0L) }, enabled = offset != 0L)
        }
        FlowRow(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(4.dp), verticalArrangement = Arrangement.spacedBy(4.dp)) {
            listOf(-coarse, -fine, fine, coarse).forEach { delta ->
                PlayerChip(syncLabel(delta).replace(" ", ""), { onChange((offset + delta).coerceIn(-limit, limit)) })
            }
        }
    }
}
