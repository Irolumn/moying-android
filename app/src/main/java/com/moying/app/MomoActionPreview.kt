package com.moying.app

import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.core.MutableTransitionState
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.ExperimentalFoundationApi
import androidx.compose.foundation.background
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.relocation.BringIntoViewRequester
import androidx.compose.foundation.relocation.bringIntoViewRequester
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.rotate
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.FilterQuality
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalWindowInfo
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.role
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.unit.IntOffset
import androidx.compose.ui.unit.IntSize
import androidx.compose.ui.unit.dp
import kotlinx.coroutines.delay
import kotlin.math.roundToInt

private val previewActions = listOf(
    MomoPetAction.HEART to "比心",
    MomoPetAction.CURIOUS to "好奇歪头",
    MomoPetAction.STRETCH to "伸懒腰",
    MomoPetAction.WAVE to "招手",
    MomoPetAction.POUT to "鼓嘴",
    MomoPetAction.SURPRISE to "惊讶",
    MomoPetAction.POPCORN to "吃爆米花",
    MomoPetAction.PEEK to "探头",
    MomoPetAction.CLIMB to "翻上来",
    MomoPetAction.JUMP to "跳跃",
    MomoPetAction.WALK to "散步",
    MomoPetAction.LIFTED to "被拎起",
    MomoPetAction.SIT to "坐下",
    MomoPetAction.SLEEP to "打盹",
    MomoPetAction.IDLE to "眨眼",
)

/** 预览只读取本地精灵表，与桌宠开关、互动计数和音效相互独立。 */
@OptIn(ExperimentalFoundationApi::class)
@Composable
internal fun MomoActionPreview() {
    val reduced = LocalReducedMotion.current || LocalGlassFeatures.current.lowPower
    val open = remember { MutableTransitionState(false) }
    Row(
        Modifier.fillMaxWidth().heightIn(min = Theme.Size.Touch)
            .hapticClickable(pressScale = false) { open.targetState = !open.targetState }
            .semantics { role = Role.Button }
            .padding(horizontal = Theme.Space.Large, vertical = Theme.Space.Small),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(Theme.Space.Small),
    ) {
        AppText("动作预览", Modifier.weight(1f), style = Theme.Type.Body)
        AppText(if (open.targetState) "收起" else "展开", style = Theme.Type.Label, color = Theme.Colors.Accent)
        AppIcon(
            Theme.IconPaths.Chevron,
            Modifier.size(Theme.Size.SmallIcon).rotate(if (open.targetState) -90f else 90f),
            tint = Theme.Colors.Secondary,
        )
    }
    AnimatedVisibility(
        visibleState = open,
        enter = ColorOs17Motion.inlineExpandEnter(reduced),
        exit = ColorOs17Motion.inlineCollapseExit(reduced),
    ) {
        var selected by remember { mutableStateOf(previewActions.first()) }
        var playRequest by remember { mutableIntStateOf(0) }
        val (action, label) = selected
        val ready = open.currentState && open.targetState
        val preview = remember { BringIntoViewRequester() }
        LaunchedEffect(ready) {
            if (ready && !reduced) preview.bringIntoView()
        }
        Column(
            Modifier.fillMaxWidth().bringIntoViewRequester(preview)
                .padding(horizontal = Theme.Space.Large).padding(bottom = Theme.Space.Small),
            verticalArrangement = Arrangement.spacedBy(Theme.Space.XSmall),
        ) {
            Row(
                Modifier.fillMaxWidth()
                    .background(Theme.Colors.AccentSurface.copy(alpha = 0.42f), RoundedCornerShape(Theme.Radius.Card))
                    .hapticClickable(pressScale = false) { playRequest++ }
                    .semantics { role = Role.Button }
                    .padding(horizontal = Theme.Space.Small, vertical = Theme.Space.XSmall),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(Theme.Space.Small),
            ) {
                Box(Modifier.weight(0.4f), contentAlignment = Alignment.Center) {
                    MomoPreviewSprite(
                        action = action,
                        playRequest = playRequest,
                        ready = ready,
                        reduced = reduced,
                        modifier = Modifier.widthIn(max = 116.dp).aspectRatio(1f),
                    )
                }
                Column(Modifier.weight(0.6f), verticalArrangement = Arrangement.spacedBy(Theme.Space.XSmall)) {
                    AppText(label, style = Theme.Type.Section)
                    AppText("左右滑动挑选 ${previewActions.size} 个动作", style = Theme.Type.Caption, color = Theme.Colors.Secondary)
                    Row(verticalAlignment = Alignment.CenterVertically) {
                        AppIcon(Theme.IconPaths.Play, Modifier.size(Theme.Size.SmallIcon), tint = Theme.Colors.Accent, filled = true)
                        AppText("点按播放", style = Theme.Type.Label, color = Theme.Colors.Accent)
                    }
                }
            }
            Row(
                Modifier.fillMaxWidth().horizontalScroll(rememberScrollState()),
                horizontalArrangement = Arrangement.spacedBy(Theme.Space.Small),
            ) {
                previewActions.forEach { item ->
                    PlayerChip(
                        text = item.second,
                        selected = item == selected,
                        jelly = false,
                        onClick = {
                            selected = item
                            playRequest++
                        },
                    )
                }
            }
        }
    }
}

@Composable
private fun MomoPreviewSprite(
    action: MomoPetAction,
    playRequest: Int,
    ready: Boolean,
    reduced: Boolean,
    modifier: Modifier,
) {
    val context = LocalContext.current.applicationContext
    val petSettings = rememberMomoPetSettings()
    val window = LocalWindowInfo.current
    var image by remember(action) { mutableStateOf(MomoSpriteBank.cached(action.assetPath)) }
    var failed by remember(action) { mutableStateOf(false) }
    var frame by remember(action) { mutableIntStateOf(0) }
    LaunchedEffect(action, playRequest, ready) {
        if (!ready) return@LaunchedEffect
        frame = 0
        val sheet = image ?: MomoSpriteBank.load(context, action.assetPath)
        failed = sheet == null
        image = sheet
        if (sheet == null || (reduced && playRequest == 0)) return@LaunchedEffect
        if (playRequest > 0 && petSettings.sfx) {
            val previewSfx = when (action) {
                MomoPetAction.HEART, MomoPetAction.WAVE, MomoPetAction.POPCORN, MomoPetAction.STRETCH -> MomoSfx.EMOTE
                MomoPetAction.CURIOUS, MomoPetAction.LIFTED, MomoPetAction.PEEK -> MomoSfx.POKE
                MomoPetAction.POUT -> MomoSfx.POUT
                MomoPetAction.SURPRISE -> MomoSfx.SURPRISE
                MomoPetAction.JUMP -> MomoSfx.JUMP
                MomoPetAction.CLIMB, MomoPetAction.SIT, MomoPetAction.WALK -> MomoSfx.LAND
                MomoPetAction.IDLE, MomoPetAction.SLEEP -> null
            }
            if (previewSfx != null) MomoSoundBank.play(context, previewSfx, enabled = true)
        }
        val frames = when (action) {
            MomoPetAction.CLIMB -> momoClimbFrames
            MomoPetAction.LIFTED -> (0 until action.frameCount).map { step -> liftedMomoFrame(0, step) }
            else -> (0 until action.frameCount).toList()
        }
        val loops = when (action) {
            MomoPetAction.WALK, MomoPetAction.SIT, MomoPetAction.PEEK,
            MomoPetAction.SLEEP, MomoPetAction.LIFTED -> 2
            else -> 1
        }
        repeat(loops) {
            for (index in frames) {
                if (!window.isWindowFocused) break
                frame = index
                delay(action.frameDurationMs)
            }
        }
        if (window.isWindowFocused && loops > 1) frame = 0
    }
    if (failed) {
        Box(modifier, contentAlignment = Alignment.Center) {
            AppText("点按重试", style = Theme.Type.Caption, color = Theme.Colors.Secondary)
        }
    } else {
        val ledgeLineColor = Theme.Colors.Border.copy(alpha = 0.72f)
        Canvas(modifier) {
            val sheet = image ?: return@Canvas
            val side = size.minDimension.roundToInt()
            val ledgeRatio = when (action) {
                MomoPetAction.SIT -> MomoAnchorSit.yFraction
                else -> MomoAnchorGround.yFraction
            }
            val lineY = size.minDimension * ledgeRatio
            drawLine(
                color = ledgeLineColor,
                start = Offset(size.width * 0.14f, lineY),
                end = Offset(size.width * 0.86f, lineY),
                strokeWidth = 1.5.dp.toPx(),
            )
            drawImage(
                image = sheet,
                srcOffset = IntOffset(frame * MOMO_SHEET_CELL_PX, 0),
                srcSize = IntSize(MOMO_SHEET_CELL_PX, MOMO_SHEET_CELL_PX),
                dstSize = IntSize(side, side),
                filterQuality = FilterQuality.None,
            )
        }
    }
}
