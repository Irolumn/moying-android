package com.moying.app

import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.EnterTransition
import androidx.compose.animation.core.tween
import androidx.compose.animation.shrinkVertically
import androidx.compose.foundation.interaction.collectIsDraggedAsState
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Job
import kotlinx.coroutines.launch
import kotlinx.coroutines.flow.collectLatest
import kotlinx.coroutines.flow.first
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.BasicTextField
import androidx.compose.foundation.text.KeyboardActions
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.foundation.verticalScroll
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.focus.onFocusChanged
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.SolidColor
import androidx.compose.ui.graphics.compositeOver
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalFocusManager
import androidx.compose.ui.semantics.*
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.input.ImeAction
import androidx.compose.ui.unit.dp
import kotlin.math.ceil
import kotlin.math.exp

internal const val AiSpark = "M10 3 Q11.5 11 19 12 Q11.5 13 10 21 Q8.5 13 1 12 Q8.5 11 10 3 Z M19 2 V8 M16 5 H22"

private val markdownHeadingPattern = Regex("""(?m)^\s{0,3}#{1,6}\s+""")
private val markdownRulePattern = Regex("""(?m)^\s*[-_*]{3,}\s*$""")
private val streamingTrailingMarkdownPattern = Regex("""(?:\*{1,2}|#{1,6}|[-_]{2,})$""")

/**
 * Clean stray Markdown symbols (**bold**, ### heading, ---) and any leaked DSML tags.
 * When [streaming] is true, also hides dangling partial syntax tails (* / ### / --) so symbols
 * never flash briefly before disappearing on the next token.
 */
internal fun formatAiDisplayText(raw: String, streaming: Boolean = false): String {
    if (raw.isBlank()) return raw
    var out = stripLeakedDsml(raw, hidePartialTail = streaming)
        .replace("**", "")
        .let { markdownHeadingPattern.replace(it, "") }
        .let { markdownRulePattern.replace(it, "") }
        .replace(Regex("""\n{3,}"""), "\n\n")
    if (streaming) {
        out = streamingTrailingMarkdownPattern.replace(out, "")
    }
    return out.trim()
}

/**
 * Adaptive VSync character reveal step for silky 60/120Hz streaming display.
 * Keeps gentle output steady and proportionally accelerates through fast DeepSeek bursts so text
 * flows smoothly frame-by-frame without low-FPS chunk teleporting or falling behind.
 */
internal fun computeStreamingRevealStep(
    backlogChars: Int,
    deltaSeconds: Float,
): Int {
    if (backlogChars <= 0) return 0
    val dt = deltaSeconds.coerceIn(0.004f, 0.05f)
    val charsPerSec = 78f + backlogChars * 4.8f
    return ceil(charsPerSec * dt).toInt().coerceIn(1, backlogChars)
}

/**
 * Frame-rate independent smooth scroll delta toward ScrollState.maxValue.
 * Guards against Compose's initial unmeasured maxValue (Int.MAX_VALUE) to prevent Frame-0 blank flashes.
 */
internal fun computeSmoothScrollStep(
    currentValue: Int,
    maxValue: Int,
    deltaSeconds: Float,
): Int {
    if (maxValue <= 0 || maxValue == Int.MAX_VALUE) return 0
    val gap = maxValue - currentValue
    if (gap <= 0) return 0
    if (gap <= 3) return gap
    val dt = deltaSeconds.coerceIn(0.004f, 0.05f)
    val factor = (1f - exp(-18f * dt)).coerceIn(0.12f, 0.65f)
    return ceil(gap * factor).toInt().coerceIn(1, gap)
}

@Composable
internal fun AiChip(text: String, selected: Boolean = false, enabled: Boolean = true, onClick: () -> Unit) {
    val pill = RoundedCornerShape(Theme.Radius.Pill)
    val tint = if (selected) Theme.Colors.Accent else Theme.Colors.Secondary
    Box(Modifier.widthIn(max = 260.dp).heightIn(min = Theme.Size.Touch).clip(pill)
        .background(if (selected) tint.copy(alpha = .1f) else Theme.Glass.FieldFill)
        .border(Theme.Space.Hairline, tint.copy(alpha = if (selected) .36f else .18f), pill)
        .hapticClickable(enabled = enabled, onClick = onClick)
        .semantics { role = Role.Button; this.selected = selected }
        .padding(horizontal = 12.dp, vertical = 7.dp), contentAlignment = Alignment.Center) {
        AppText(text, style = Theme.Type.Label, color = tint, maxLines = 1)
    }
}

/**
 * Leaf composable that isolates high-frequency VSync reasoning updates and smooth scrolling,
 * preventing full-pane recompositions, Frame-0 Int.MAX_VALUE flashes, and 15 FPS chunk stutters.
 */
@Composable
private fun AiThinkingReasoningViewport(
    reasoningProvider: () -> String,
    activelyThinking: Boolean,
    liveLayout: Boolean,
) {
    val thinkingScroll = rememberScrollState()
    var autoFollow by remember { mutableStateOf(true) }
    var displayedText by remember {
        val init = reasoningProvider()
        mutableStateOf(init)
    }
    val latestProvider by rememberUpdatedState(reasoningProvider)

    val userDragging by thinkingScroll.interactionSource.collectIsDraggedAsState()
    LaunchedEffect(thinkingScroll) {
        snapshotFlow { Triple(userDragging, thinkingScroll.value, thinkingScroll.maxValue) }
            .collect { (dragging, pos, max) ->
                if (max in 1 until Int.MAX_VALUE) {
                    if (dragging && pos < max - 28) autoFollow = false
                    else if (pos >= max - 12) autoFollow = true
                }
            }
    }

    LaunchedEffect(activelyThinking) {
        if (!activelyThinking) return@LaunchedEffect
        autoFollow = true
        var shownLen = displayedText.length
        var lastFrameNanos = 0L
        var frameDt = 0.016f
        while (true) {
            withFrameNanos { nowNanos ->
                val dt = if (lastFrameNanos == 0L) 0.016f else ((nowNanos - lastFrameNanos) / 1_000_000_000f)
                lastFrameNanos = nowNanos
                frameDt = dt
                val target = latestProvider()
                if (target.length < shownLen || (target.length == shownLen && target != displayedText)) {
                    shownLen = target.length
                    displayedText = target
                } else if (target.length > shownLen) {
                    var nextLen = (shownLen + computeStreamingRevealStep(target.length - shownLen, dt))
                        .coerceAtMost(target.length)
                    // Never split a UTF-16 surrogate pair (e.g. emoji) across frames.
                    if (nextLen in 1 until target.length && Character.isHighSurrogate(target[nextLen - 1])) {
                        nextLen = (nextLen + 1).coerceAtMost(target.length)
                    }
                    shownLen = nextLen
                    displayedText = if (nextLen == target.length) target else target.substring(0, nextLen)
                }
            }
            if (autoFollow && !thinkingScroll.isScrollInProgress) {
                val max = thinkingScroll.maxValue
                val cur = thinkingScroll.value
                val step = computeSmoothScrollStep(cur, max, frameDt)
                if (step > 0) {
                    thinkingScroll.scrollTo((cur + step).coerceAtMost(max))
                }
            }
        }
    }

    // Freeze the last visible frame while shrinking. The final buffer can be many lines ahead.
    val text = if (liveLayout) displayedText else reasoningProvider()
    if (text.isBlank() && !liveLayout) return

    val fadeTopColor = Theme.Glass.FieldFill.compositeOver(Theme.Colors.Background)
    val showTopFade by remember(thinkingScroll) { derivedStateOf { thinkingScroll.value > 6 } }

    Box(
        Modifier
            .fillMaxWidth()
            .then(if (liveLayout) Modifier.height(150.dp) else Modifier.heightIn(max = 340.dp)),
    ) {
        Row(
            Modifier
                .fillMaxWidth()
                .verticalScroll(thinkingScroll)
                .padding(start = 12.dp, end = 12.dp, top = 2.dp, bottom = 10.dp),
            horizontalArrangement = Arrangement.spacedBy(8.dp),
        ) {
            Box(
                Modifier
                    .width(2.dp)
                    .heightIn(min = 16.dp)
                    .background(Theme.Colors.Accent.copy(alpha = 0.35f), RoundedCornerShape(1.dp)),
            )
            AppText(
                text = text.ifBlank { "正在推演思路…" },
                modifier = Modifier.weight(1f),
                style = Theme.Type.Caption,
                color = Theme.Colors.Secondary,
            )
        }
        if (showTopFade) {
            Box(
                Modifier
                    .fillMaxWidth()
                    .height(18.dp)
                    .align(Alignment.TopCenter)
                    .background(Brush.verticalGradient(listOf(fadeTopColor, Color.Transparent))),
            )
        }
    }
}

@Composable
private fun AiThinkingCard(
    reasoningProvider: () -> String,
    hasReasoning: Boolean,
    steps: List<String>,
    streaming: Boolean,
    hasAnswer: Boolean,
    expectThinking: Boolean = false,
) {
    if (!hasReasoning && steps.isEmpty() && !(streaming && expectThinking && !hasAnswer)) return
    // Auto-expand while actively thinking/searching before the answer starts, then allow toggle anytime
    var userToggled by remember { mutableStateOf<Boolean?>(null) }
    val activelyThinking = streaming && !hasAnswer
    val expanded = userToggled ?: activelyThinking
    val cardShape = RoundedCornerShape(14.dp)
    val headerText = when {
        activelyThinking -> if (steps.isNotEmpty()) "思考与检索中 · 已执行 ${steps.size} 步" else "正在深度思考…"
        steps.isNotEmpty() && hasReasoning -> "思考链路 · 检索 ${steps.size} 步"
        steps.isNotEmpty() -> "检索链路 · ${steps.size} 步"
        else -> "思考链路"
    }
    Column(
        Modifier
            .fillMaxWidth()
            .clip(cardShape)
            .background(Theme.Glass.FieldFill)
            .border(Theme.Space.Hairline, Theme.Colors.Border.copy(alpha = 0.45f), cardShape),
    ) {
        Row(
            Modifier
                .fillMaxWidth()
                .hapticClickable { userToggled = !expanded }
                .semantics {
                    role = Role.Button
                    contentDescription = if (expanded) "收起思考链路" else "展开思考链路"
                }
                .padding(horizontal = 11.dp, vertical = 8.dp),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.SpaceBetween,
        ) {
            Row(
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(6.dp),
                modifier = Modifier.weight(1f),
            ) {
                MomoOrb(Modifier.size(16.dp), thinking = activelyThinking, animate = activelyThinking)
                AppText(headerText, style = Theme.Type.Micro, color = Theme.Colors.Secondary, maxLines = 1)
            }
            AppText(
                if (expanded) "收起" else "展开",
                style = Theme.Type.Micro,
                color = Theme.Colors.Accent,
            )
        }
        val reduced = LocalReducedMotion.current
        AnimatedVisibility(
            visible = expanded,
            enter = EnterTransition.None,
            exit = ColorOs17Motion.inlineCollapseExit(reduced, shrinkTowards = Alignment.Top),
        ) {
            // Keep the live geometry through the exit. Show all steps on manual expansion.
            val liveLayout = remember { activelyThinking } && (activelyThinking || !expanded)
            Column {
                if (!liveLayout && steps.isNotEmpty()) {
                    Column(
                        Modifier
                            .fillMaxWidth()
                            .padding(start = 12.dp, end = 12.dp, bottom = if (hasReasoning) 6.dp else 10.dp),
                        verticalArrangement = Arrangement.spacedBy(3.dp),
                    ) {
                        steps.forEach { step ->
                            AppText("· $step", style = Theme.Type.Micro, color = Theme.Colors.Secondary, maxLines = 2)
                        }
                    }
                }
                AiThinkingReasoningViewport(
                    reasoningProvider = reasoningProvider,
                    activelyThinking = activelyThinking,
                    liveLayout = liveLayout,
                )
            }
        }
    }
}

@Composable
private fun AiStreamingAnswerText(
    body: TextStyle,
    answerProvider: () -> String,
    searchingQueryProvider: () -> String?,
    hasReasoning: Boolean,
    withFrame: Boolean,
    hasScene: Boolean,
    latestStep: String?,
) {
    val liveAns = answerProvider()
    if (liveAns.isNotBlank()) {
        MomoReplyText(liveAns, body, streaming = true)
        return
    }
    val sq = searchingQueryProvider()
    val thinkingFallback = when {
        !sq.isNullOrBlank() && sq.startsWith("等待你确认") -> sq.take(36)
        !sq.isNullOrBlank() && (
            sq.startsWith("翻看") ||
                sq.startsWith("全网搜") ||
                sq.startsWith("精读网页") ||
                sq.startsWith("翻片库") ||
                sq.startsWith("准备打开") ||
                sq.startsWith("查找") ||
                sq.startsWith("更新") ||
                sq.startsWith("整理") ||
                sq.startsWith("设置") ||
                sq.startsWith("控制") ||
                sq.startsWith("保存") ||
                sq.startsWith("翻找")
            ) -> "正在${sq.take(30)}…"
        !sq.isNullOrBlank() -> "正在全网查资料：「${sq.take(22)}」…"
        !latestStep.isNullOrBlank() -> latestStep
        hasReasoning -> "正在整理思路准备回复…"
        withFrame -> "正结合剧情盯着这一帧琢磨…"
        hasScene -> "正在翻看影片线索…"
        else -> "正在帮你翻片单…"
    }
    // Single-line status prevents 1-line <-> 2-line height toggling from bouncing the thinking card above.
    AppText(thinkingFallback, color = Theme.Colors.Secondary, style = Theme.Type.Caption, maxLines = 1)
}

@Composable
private fun AiConfirmationCard(
    confirmation: AiPendingConfirmation,
    onDecision: (Boolean) -> Unit,
) {
    val cardShape = RoundedCornerShape(14.dp)
    val accent = if (confirmation.destructive) Theme.Colors.Danger else Theme.Colors.Accent
    Column(
        Modifier
            .fillMaxWidth()
            .clip(cardShape)
            .background(accent.copy(alpha = 0.08f))
            .border(Theme.Space.Hairline, accent.copy(alpha = 0.36f), cardShape)
            .padding(12.dp),
        verticalArrangement = Arrangement.spacedBy(8.dp),
    ) {
        AppText(confirmation.title, style = Theme.Type.Label, color = Theme.Colors.Text)
        if (confirmation.detail.isNotBlank()) {
            AppText(confirmation.detail, style = Theme.Type.Caption, color = Theme.Colors.Secondary)
        }
        Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            Box(
                Modifier
                    .weight(1f)
                    .heightIn(min = 38.dp)
                    .clip(RoundedCornerShape(12.dp))
                    .background(Theme.Glass.FieldFill)
                    .border(Theme.Space.Hairline, Theme.Colors.Border, RoundedCornerShape(12.dp))
                    .hapticClickable { onDecision(false) }
                    .padding(horizontal = 12.dp, vertical = 8.dp),
                contentAlignment = Alignment.Center,
            ) {
                AppText("取消", style = Theme.Type.Label, color = Theme.Colors.Secondary)
            }
            Box(
                Modifier
                    .weight(1f)
                    .heightIn(min = 38.dp)
                    .clip(RoundedCornerShape(12.dp))
                    .background(accent)
                    .hapticClickable { onDecision(true) }
                    .padding(horizontal = 12.dp, vertical = 8.dp),
                contentAlignment = Alignment.Center,
            ) {
                AppText(confirmation.confirmLabel, style = Theme.Type.Label, color = Theme.Colors.OnAccent)
            }
        }
    }
}

@Composable
private fun AiMovieActionCard(
    card: AiMovieCard,
    onPlay: ((AiMovieCard) -> Unit)?,
    library: TvBoxMovieRepository?,
    fallbackSearch: ((String) -> Unit)?,
) {
    val fav = library?.isFavorite(card.movieId) ?: card.isFavorite
    val scope = rememberCoroutineScope()
    val context = LocalContext.current
    var saving by remember(card.movieId) { mutableStateOf(false) }
    val shape = RoundedCornerShape(14.dp)
    Row(
        Modifier
            .fillMaxWidth()
            .clip(shape)
            .background(Theme.Glass.FieldFill)
            .border(Theme.Space.Hairline, Theme.Colors.Border.copy(alpha = 0.45f), shape)
            .hapticClickable(enabled = onPlay != null || fallbackSearch != null) {
                if (onPlay != null) onPlay(card) else fallbackSearch?.invoke(card.title)
            }
            .padding(horizontal = 12.dp, vertical = 10.dp),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(10.dp),
    ) {
        AppIcon(Theme.IconPaths.Play, Modifier.size(16.dp), tint = Theme.Colors.Accent)
        Column(Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(2.dp)) {
            AppText(card.title, style = Theme.Type.Label, maxLines = 1)
            val meta = listOf(card.subtitle, card.sourceName, card.resumeLabel)
                .filter { it.isNotBlank() }
                .joinToString(" · ")
            if (meta.isNotBlank()) {
                AppText(meta, style = Theme.Type.Micro, color = Theme.Colors.Secondary, maxLines = 1)
            }
        }
        if (library != null) {
            AppText(
                if (saving) "稍候" else if (fav) "已藏" else "收藏",
                Modifier
                    .clip(RoundedCornerShape(10.dp))
                    .background(if (fav) Theme.Colors.Accent.copy(alpha = 0.14f) else Theme.Colors.Surface.copy(alpha = 0.6f))
                    .sizeIn(minWidth = 48.dp, minHeight = 48.dp)
                    .hapticClickable(enabled = !saving) {
                        val target = !fav
                        saving = true
                        scope.launch {
                            try {
                                val movie = library.getMovie(card.movieId)
                                if (movie == null || !library.changeMomoFavorite(movie, target)) {
                                    android.widget.Toast.makeText(context, "更新收藏失败，请检查片源", android.widget.Toast.LENGTH_SHORT).show()
                                }
                            } finally {
                                saving = false
                            }
                        }
                    }
                    .semantics { role = Role.Button; contentDescription = if (fav) "取消收藏" else "收藏影片" }
                    .padding(horizontal = 12.dp, vertical = 16.dp),
                style = Theme.Type.Caption,
                color = if (fav) Theme.Colors.Accent else Theme.Colors.Secondary,
            )
        }
        AppText(
            if (card.resumeLabel.isNotBlank()) "续播" else "播放",
            Modifier
                .clip(RoundedCornerShape(10.dp))
                .background(Theme.Colors.Accent.copy(alpha = 0.14f))
                .padding(horizontal = 9.dp, vertical = 5.dp),
            style = Theme.Type.Micro,
            color = Theme.Colors.Accent,
        )
    }
}

@Composable
private fun AiBookmarkActionCard(
    card: AiBookmarkCard,
    onJump: ((AiBookmarkCard) -> Unit)?,
) {
    val shape = RoundedCornerShape(14.dp)
    Row(
        Modifier
            .fillMaxWidth()
            .clip(shape)
            .background(Theme.Glass.FieldFill)
            .border(Theme.Space.Hairline, Theme.Colors.Accent.copy(alpha = 0.28f), shape)
            .hapticClickable(enabled = onJump != null) { onJump?.invoke(card) }
            .padding(horizontal = 12.dp, vertical = 10.dp),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(9.dp),
    ) {
        AppIcon(Theme.IconPaths.Bookmark, Modifier.size(15.dp), tint = Theme.Colors.Accent)
        Column(Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(2.dp)) {
            AppText("《${card.movieTitle}》 · ${formatTime(card.positionMillis)}", style = Theme.Type.Label, maxLines = 1)
            val detail = listOf(card.episodeName, card.note).filter { it.isNotBlank() }.joinToString(" · ")
            if (detail.isNotBlank()) {
                AppText(detail, style = Theme.Type.Micro, color = Theme.Colors.Secondary, maxLines = 2)
            }
        }
        if (onJump != null) {
            AppText("跳转", style = Theme.Type.Caption, color = Theme.Colors.Accent)
        }
    }
}

@Composable
private fun AiExchange(
    turn: AiTurn,
    replyStyle: TextStyle,
    streaming: Boolean,
    chat: AiConversation? = null,
    searchTitle: ((String) -> Unit)?,
    onPlayMovieCard: ((AiMovieCard) -> Unit)? = null,
    library: TvBoxMovieRepository? = null,
    onJumpBookmarkCard: ((AiBookmarkCard) -> Unit)? = null,
    aiName: String = AI_DEFAULT_NAME,
) {
    Column(Modifier.fillMaxWidth(), verticalArrangement = Arrangement.spacedBy(7.dp)) {
        Column(Modifier.align(Alignment.End).fillMaxWidth(.88f), horizontalAlignment = Alignment.End) {
            turn.scene?.let {
                AppText(it.label + if (turn.withFrame) " · 已附画面" else "",
                    style = Theme.Type.Micro, color = Theme.Colors.Secondary)
            }
            AppText(turn.question, Modifier.background(Theme.Colors.Accent.copy(alpha = .12f),
                RoundedCornerShape(15.dp, 15.dp, 4.dp, 15.dp)).padding(horizontal = 13.dp, vertical = 9.dp))
        }
        AppText(aiName, style = Theme.Type.Caption, color = Theme.Colors.Accent)
        val displayReasoning = remember(turn.reasoning) { formatAiDisplayText(turn.reasoning) }
        val hasLiveReasoning by remember(chat) { derivedStateOf { !chat?.liveReasoning.isNullOrEmpty() } }
        val hasLiveAnswer by remember(chat) { derivedStateOf { !chat?.liveAnswer.isNullOrEmpty() } }
        // Same call site and turn key before and after completion, including manual expansion.
        AiThinkingCard(
            reasoningProvider = { if (streaming && chat != null) chat.liveReasoning else displayReasoning },
            hasReasoning = if (streaming) hasLiveReasoning else displayReasoning.isNotBlank(),
            steps = turn.steps,
            streaming = streaming,
            hasAnswer = if (streaming) hasLiveAnswer else turn.answer.isNotBlank(),
            expectThinking = chat?.deepThinking == true,
        )
        if (streaming && chat != null) {
            chat.pendingConfirmation?.let { cfm ->
                AiConfirmationCard(cfm) { approved -> chat.resolveConfirmation(approved) }
            }
            AiStreamingAnswerText(
                body = replyStyle,
                answerProvider = { chat.liveAnswer },
                searchingQueryProvider = { chat.searchingQuery },
                hasReasoning = hasLiveReasoning,
                withFrame = turn.withFrame,
                hasScene = turn.scene != null,
                latestStep = turn.steps.lastOrNull(),
            )
        } else {
            MomoReplyText(turn.answer, replyStyle)
        }
        if (turn.movieCards.isNotEmpty()) {
            turn.movieCards.take(6).forEach { card ->
                AiMovieActionCard(
                    card = card,
                    onPlay = onPlayMovieCard,
                    library = library,
                    fallbackSearch = searchTitle,
                )
            }
        }
        if (turn.bookmarkCards.isNotEmpty()) {
            turn.bookmarkCards.forEach { bm ->
                AiBookmarkActionCard(card = bm, onJump = onJumpBookmarkCard)
            }
        }
        if (!streaming && searchTitle != null && turn.movieCards.isEmpty()) {
            val titles = remember(turn.answer) { recommendedTitles(turn.answer) }
            titles.forEach { title ->
                Row(Modifier.fillMaxWidth().heightIn(min = 42.dp)
                    .clip(RoundedCornerShape(13.dp)).background(Theme.Glass.FieldFill)
                    .hapticClickable { searchTitle(title) }.padding(horizontal = 12.dp),
                    verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(9.dp)) {
                    AppIcon(Theme.IconPaths.Search, Modifier.size(15.dp), tint = Theme.Colors.Accent)
                    AppText(title, Modifier.weight(1f), style = Theme.Type.Label, maxLines = 1)
                    AppText("搜片", style = Theme.Type.Caption, color = Theme.Colors.Accent)
                }
            }
        }
    }
}

@Composable
private fun AiHeaderSceneTitle(
    aiName: String,
    watching: Boolean,
    sceneLabel: String,
    sceneLabelProvider: (() -> String)?,
    modifier: Modifier = Modifier,
) {
    val label = if (watching) {
        val current = sceneLabelProvider?.invoke() ?: sceneLabel
        "$aiName · $current"
    } else "$aiName · 私人观影搭子"
    AppText(label, modifier, style = Theme.Type.NumericLabel, maxLines = 1)
}

@Composable
private fun MomoActionBar(watching: Boolean, enabled: Boolean, canRefresh: Boolean, run: (MomoShortcut) -> Unit) {
    val items = if (watching) listOf(
        Triple("回顾这段", AiSpark, "回顾这段"),
        Triple("记下这幕", Theme.IconPaths.Camera, "记下这幕"),
        Triple("退 10 秒", Theme.IconPaths.History, "快退10秒"),
        Triple("定时30分", Theme.IconPaths.Timer, "定时30分钟"),
    ) else listOf(
        Triple(if (canRefresh) "换一部" else "挑一部", if (canRefresh) Theme.IconPaths.Refresh else AiSpark, "帮我挑一部"),
        Triple("接着看", Theme.IconPaths.Play, "接着看"),
        Triple("找书签", Theme.IconPaths.Bookmark, "最近书签"),
    )
    val shape = RoundedCornerShape(16.dp)
    Row(Modifier.fillMaxWidth().padding(top = 8.dp), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
        items.forEachIndexed { index, (label, icon, command) ->
            val primary = index == 0
            val ink = if (primary) Theme.Colors.OnAccent else Theme.Colors.Text
            Column(Modifier.weight(1f).heightIn(min = 56.dp).clip(shape)
                .background(if (primary) Theme.Colors.Accent else Theme.Glass.FieldFill)
                .hapticClickable(enabled = enabled) { momoShortcut(command, watching)?.let(run) }
                .semantics(mergeDescendants = true) { role = Role.Button; if (!enabled) disabled() }
                .padding(vertical = 8.dp),
                horizontalAlignment = Alignment.CenterHorizontally,
                verticalArrangement = Arrangement.spacedBy(4.dp, Alignment.CenterVertically)) {
                val tint = ink.copy(alpha = if (enabled) 1f else .58f)
                AppIcon(icon, Modifier.size(18.dp), tint = tint)
                AppText(label, style = Theme.Type.Caption, color = tint, maxLines = 1)
            }
        }
    }
}

@Composable
internal fun AiChatPane(
    chat: AiConversation,
    films: List<String> = emptyList(),
    watchSignals: List<String> = emptyList(),
    searchTitle: ((String) -> Unit)? = null,
    annualRepository: MovieRepository? = null,
    openAnnualMovie: ((String) -> Unit)? = null,
    appToolHost: AiAppToolHost? = null,
    onPlayMovieCard: ((AiMovieCard) -> Unit)? = null,
    catalog: List<Movie> = emptyList(),
    startAtHome: Boolean = false,
    onJumpBookmarkCard: ((AiBookmarkCard) -> Unit)? = null,
    companionLabel: String? = null,
    onCycleCompanion: (() -> Unit)? = null,
    onOpenDiary: (() -> Unit)? = null,
    sceneLabel: String = "",
    sceneLabelProvider: (() -> String)? = null,
    scene: (() -> AiScene)? = null,
    capture: suspend () -> String = { throw AiProblem("画面不可用") },
) {
    val watching = scene != null
    val appContext = LocalContext.current.applicationContext
    val focus = LocalFocusManager.current
    // A greeting has no latest reply to follow. Never reuse the last turn's offset
    // after clearing a thread or returning from full screen.
    val hasMessages = chat.turns.isNotEmpty() || chat.pending != null
    val scroll = key(chat, hasMessages) { rememberScrollState() }
    val persona = AiPersonaStore.rememberCurrent()
    var lobby by remember(chat) { mutableStateOf(!watching && startAtHome && chat.pending == null) }
    val aiName = persona.displayName
    var settings by remember { mutableStateOf(false) }
    var preferences by remember { mutableStateOf(false) }
    var annualYear by remember(chat) { mutableStateOf<Int?>(null) }
    var configured by remember { mutableStateOf(chat.store.configured) }
    val pending = chat.pending
    val localScope = rememberCoroutineScope()
    var localJob by remember(chat) { mutableStateOf<Job?>(null) }
    var shortcutResult by remember(chat, AiMemoryStore.generation) { mutableStateOf<AiToolOutcome?>(null) }
    var pickIndex by remember(chat) { mutableIntStateOf(0) }
    var pickGenre by remember(chat) { mutableStateOf("") }
    val busy = pending != null || localJob?.isActive == true
    val empty = chat.turns.isEmpty() && !busy
    fun perform(command: MomoShortcut) {
        val host = appToolHost ?: return
        if (busy) return
        focus.clearFocus()
        shortcutResult = null
        if (command.tool == "scene_recap" && chat.store.configured) {
            val now = scene?.invoke() ?: return
            val draft = chat.draft
            chat.send(MOMO_RECAP_QUESTION, films, now, persona, watchSignals, appToolHost, capture)
            if (draft.isNotBlank()) chat.draft = draft
            return
        }
        val epoch = AiMemoryStore.generation
        localJob = localScope.launch {
            val result = try {
                when (command.tool) {
                    "pick_local" -> {
                        if (pickGenre != command.query) {
                            pickGenre = command.query
                            pickIndex = 0
                        }
                        pickMomoMovie(appContext, annualRepository, catalog, pickIndex++, chat.useHistory, pickGenre)
                    }
                    "remember_taste", "show_tastes" -> momoTasteAction(appContext, command, scene?.invoke())
                    "scene_recap" -> AiToolOutcome(momoLocalRecap(requireNotNull(scene).invoke(), chat.turns))
                    else -> host.executeAppTool(command.tool, command.arguments()) { false }
                }
            } catch (e: CancellationException) {
                throw e
            } catch (_: Exception) {
                AiToolOutcome("这次操作没完成，请稍后再试。")
            }
            if (epoch == AiMemoryStore.generation) shortcutResult = result
            localJob = null
        }
    }
    val historyAvailable = !watching && films.isNotEmpty()
    fun send() {
        if (busy) return
        focus.clearFocus()
        lobby = false
        if (annualRepository != null) {
            annualReportRequest(chat.draft)?.let {
                annualYear = it
                chat.draft = ""
                return
            }
        }
        if (appToolHost != null) momoShortcut(chat.draft, watching)?.let { command ->
            val repeatPick = chat.draft.trim().trimEnd('。', '！', '!') == "换一部"
            chat.draft = ""
            perform(if (repeatPick) command.copy(query = pickGenre) else command)
            return
        }
        if (!chat.store.configured) {
            settings = true
            return
        }
        shortcutResult = null
        chat.send(chat.draft, films, scene?.invoke(), persona, watchSignals, appToolHost, capture)
    }
    if (annualRepository != null) annualYear?.let { year ->
        AnnualReportDialog(
            repository = annualRepository,
            initialYear = year,
            onMovie = openAnnualMovie,
            onSearch = searchTitle,
            onDismiss = { annualYear = null; configured = chat.store.configured },
        )
    }
    if (settings) {
        AiKeyDialog(chat.store, onChanged = {
            configured = chat.store.configured
            if (!configured) chat.clear()
            settings = false
        }, onDismiss = { settings = false })
    }
    if (preferences) {
        androidx.activity.compose.BackHandler { preferences = false }
        Column(Modifier.fillMaxSize()) {
            Row(Modifier.fillMaxWidth().padding(horizontal = 8.dp), verticalAlignment = Alignment.CenterVertically) {
                IconAction("返回", Theme.IconPaths.Back, { preferences = false }, jelly = false)
                AppText("墨墨与隐私", style = Theme.Type.Section)
            }
            MomoPreferences(chat.store, onClearChat = {
                chat.clear()
                shortcutResult = null
                preferences = false
            }, onKeyChanged = { configured = it })
        }
        return
    }
    if (startAtHome && !watching && !lobby && !busy && shortcutResult == null) {
        androidx.activity.compose.BackHandler { focus.clearFocus(); lobby = true }
    }
    fun toggleHistory() {
        shortcutResult = null
        chat.useHistory = !chat.useHistory
        if (!watching) MomoPetSettings(appContext).setHistoryAllowed(chat.useHistory)
        if (!chat.useHistory) {
            val draft = chat.draft
            chat.clear()
            chat.draft = draft
        }
    }
    // One scroll owner. Only a real drag opts out, never an animation or a height change.
    val dragging by scroll.interactionSource.collectIsDraggedAsState()
    LaunchedEffect(chat, scroll, hasMessages) {
        if (!hasMessages) {
            scroll.scrollTo(0)
            return@LaunchedEffect
        }
        var follow = true
        var wasDragged = false
        var previousTurn: Long? = null
        var initial = true
        snapshotFlow { Triple(chat.pending?.number, dragging, scroll.maxValue) }
            .collectLatest { (sending, touching, limit) ->
                if (limit !in 0 until Int.MAX_VALUE) return@collectLatest
                if (sending != null && sending != previousTurn) {
                    follow = true
                    wasDragged = false
                }
                previousTurn = sending
                if (touching) {
                    wasDragged = true
                    return@collectLatest
                }
                if (wasDragged) {
                    snapshotFlow { scroll.isScrollInProgress }.first { !it }
                    follow = scroll.value >= scroll.maxValue - 24
                    wasDragged = false
                }
                if (!follow) return@collectLatest
                if (initial) {
                    initial = false
                    if (limit > 0 && !scroll.isScrollInProgress) scroll.scrollTo(limit)
                    return@collectLatest
                }
                var last = 0L
                while (!dragging && !scroll.isScrollInProgress) {
                    val now = withFrameNanos { it }
                    val dt = if (last == 0L) 0.016f else (now - last) / 1_000_000_000f
                    last = now
                    val step = computeSmoothScrollStep(scroll.value, scroll.maxValue, dt)
                    if (step <= 0 || dragging) break
                    scroll.scrollTo(scroll.value + step)
                }
            }
    }
    Column(Modifier.fillMaxSize().padding(horizontal = 14.dp).padding(bottom = 8.dp)) {
        Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(6.dp)) {
            if (watching) MomoOrb(Modifier.size(24.dp), thinking = busy, searching = chat.searchingQuery != null,
                reply = chat.turns.lastOrNull()?.number ?: 0L, companion = true)
            AiHeaderSceneTitle(
                aiName = aiName,
                watching = watching,
                sceneLabel = sceneLabel,
                sceneLabelProvider = sceneLabelProvider,
                modifier = Modifier.weight(1f),
            )
            if (!watching && !busy) {
                AppText(if (lobby) "去聊天" else "墨墨首页",
                    Modifier.hapticClickable { focus.clearFocus(); shortcutResult = null; lobby = !lobby }
                        .padding(horizontal = 8.dp, vertical = 16.dp),
                    style = Theme.Type.Label, color = Theme.Colors.Accent, maxLines = 1)
            }
            IconAction("墨墨与隐私", Theme.IconPaths.Settings, {
                focus.clearFocus()
                preferences = true
            }, enabled = !busy, jelly = false)
        }
        FilmDivider()
        if ((!lobby || shortcutResult != null) && appToolHost != null && WindowInsets.ime.getBottom(androidx.compose.ui.platform.LocalDensity.current) == 0) {
            val anotherPick = shortcutResult?.movieCards?.isNotEmpty() == true
            MomoActionBar(watching, !busy, anotherPick) {
                perform(if (anotherPick && it.tool == "pick_local") it.copy(query = pickGenre) else it)
            }
        }
        val local = shortcutResult
        if (local != null || localJob?.isActive == true) {
            androidx.activity.compose.BackHandler {
                localJob?.cancel()
                localJob = null
                shortcutResult = null
            }
            key(local) {
                Column(Modifier.weight(1f).fillMaxWidth().verticalScroll(rememberScrollState()).padding(vertical = 8.dp),
                    verticalArrangement = Arrangement.spacedBy(8.dp)) {
                    Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
                        AppText(if (local == null) "正在处理…" else "墨映快捷操作 · 未调用 AI",
                            Modifier.weight(1f).semantics { liveRegion = LiveRegionMode.Polite },
                            style = Theme.Type.Caption, color = Theme.Colors.Secondary)
                        if (local != null) AppText(if (lobby) "回到墨墨" else "回到聊天", Modifier.hapticClickable { shortcutResult = null }
                            .padding(horizontal = 8.dp, vertical = 14.dp), color = Theme.Colors.Accent, style = Theme.Type.Label)
                    }
                    if (local != null) {
                        val message = when {
                            local.bookmarkCards.isNotEmpty() -> local.stepLabel ?: local.toolOutput
                            local.movieCards.isNotEmpty() && local.stepLabel != null -> local.stepLabel
                            else -> local.toolOutput
                        }
                        AppText(message, style = Theme.Type.Body)
                        local.movieCards.forEach { card ->
                            AiMovieActionCard(card, onPlayMovieCard, annualRepository as? TvBoxMovieRepository, searchTitle)
                        }
                        local.bookmarkCards.forEach { card -> AiBookmarkActionCard(card, onJumpBookmarkCard) }
                    }
                }
            }
        } else if (lobby && !watching) {
            Column(Modifier.weight(1f).fillMaxWidth().verticalScroll(rememberScrollState()).padding(vertical = 8.dp),
                verticalArrangement = Arrangement.spacedBy(8.dp)) {
                CinemaLobby(catalog, annualRepository, chat.useHistory, historyAvailable, ::toggleHistory,
                    chat.turns.isNotEmpty(), { lobby = false }, onOpenDiary,
                    { annualYear = java.time.LocalDate.now().year }, ::perform) { movie ->
                    if (onPlayMovieCard != null) onPlayMovieCard(AiMovieCard(movie.id, movie.title, ""))
                    else searchTitle?.invoke(movie.title)
                }
            }
        } else Column(Modifier.weight(1f).fillMaxWidth().verticalScroll(scroll).padding(vertical = 14.dp),
            verticalArrangement = Arrangement.spacedBy(13.dp)) {
            if (empty) {
                AppText(
                    if (watching) "嘿，我是$aiName，这一幕你怎么看？" else "嘿，我是$aiName，今晚想看点什么？",
                    style = Theme.Type.Section,
                )
                val hint = when {
                    watching -> "点「回顾这段」重温刚才的台词。想聊画面，可以勾选「附画面」。也能直接说「换源」或「收藏这部」。"
                    else -> "不用密钥也能说「播放《大王别慌张》第3集」「收藏《大王别慌张》」或「记住：我喜欢喜剧」。"
                }
                AppText(hint, style = Theme.Type.Body, color = Theme.Colors.Secondary)
                if (historyAvailable && chat.useHistory) {
                    AppText(films.joinToString("  ·  "), style = Theme.Type.Caption, color = Theme.Colors.Secondary)
                }
                val prompts = when {
                    watching -> listOf("刚才那句台词有什么暗示？", "画一张人物关系图", "按时间线梳理看到这里的剧情")
                    historyAvailable && chat.useHistory -> listOf("找一部像最近口味的搞笑短剧", "上次存的搞笑片段在哪？")
                    else -> listOf("推荐一部喜剧", "最近有什么高分新片？")
                }
                prompts.forEach { prompt -> AiChip(prompt) { chat.draft = prompt } }
            }
            val replyStyle = rememberMomoReplyStyle()
            val exchanges = if (pending == null) chat.turns else chat.turns + pending
            exchanges.forEach { turn ->
                key(turn.number) {
                    val live = turn === pending
                    AiExchange(
                        turn = turn,
                        replyStyle = replyStyle,
                        streaming = live,
                        chat = if (live) chat else null,
                        searchTitle = if (live) null else searchTitle,
                        onPlayMovieCard = onPlayMovieCard,
                        library = annualRepository as? TvBoxMovieRepository,
                        onJumpBookmarkCard = onJumpBookmarkCard,
                        aiName = aiName,
                    )
                }
            }
            chat.error?.let { AppText(it, color = Theme.Colors.Danger, style = Theme.Type.Caption) }
        }
        if (!lobby || local != null) Row(Modifier.fillMaxWidth().horizontalScroll(rememberScrollState()).padding(vertical = 6.dp),
            verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            if (watching) {
                AiChip(if (chat.includeFrame) "✓ 附画面" else "＋ 附画面", chat.includeFrame, !busy) {
                    chat.includeFrame = !chat.includeFrame
                }
                if (appToolHost != null) AiChip("换源", enabled = !busy) {
                    perform(MomoShortcut("control_player", "switch_source"))
                }
            } else if (historyAvailable) {
                AiChip(if (chat.useHistory) "✓ 参考最近 " + films.size + " 部" else "＋ 参考最近 " + films.size + " 部",
                    chat.useHistory, !busy, ::toggleHistory)
            }
            if (companionLabel != null && onCycleCompanion != null) {
                AiChip(companionLabel, selected = !companionLabel.contains("安静"), enabled = !busy) {
                    onCycleCompanion()
                }
            }
            if (appToolHost != null) {
                AiChip("更新片源", enabled = !busy) { perform(MomoShortcut("refresh_sources")) }
                AiChip("我的口味", enabled = !busy) { perform(MomoShortcut("show_tastes")) }
            }
            if (onOpenDiary != null) {
                AiChip("观影日记", enabled = !busy) {
                    focus.clearFocus()
                    onOpenDiary()
                }
            }
            if (annualRepository != null) {
                AiChip("年度报告", enabled = !busy) {
                    focus.clearFocus()
                    annualYear = java.time.LocalDate.now().year
                }
            }
            AiChip(if (chat.webSearch) "✓ 联网搜索" else "＋ 联网搜索", chat.webSearch, !busy) {
                chat.webSearch = !chat.webSearch
            }
            AiChip(if (chat.deepThinking) "✓ 深度思考" else "＋ 深度思考", chat.deepThinking, !busy) {
                chat.deepThinking = !chat.deepThinking
            }
            AppText(when {
                watching && chat.includeFrame -> "抓一帧发给$aiName"
                watching && chat.webSearch -> "可联网查彩蛋 · 主动问才剧透"
                watching -> "结合片源资料 · 主动问才剧透"
                chat.webSearch -> "可联网查新片与口碑"
                else -> "点击推荐片名可直接搜片"
            }, style = Theme.Type.Micro, color = Theme.Colors.Secondary)
        }
        val shape = RoundedCornerShape(22.dp)
        Row(Modifier.fillMaxWidth().background(Theme.Glass.FieldFill, shape)
            .border(Theme.Space.Hairline, Theme.Colors.Border, shape).padding(start = 14.dp, end = 5.dp),
            verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(5.dp)) {
            val placeholder = if (watching) "和${aiName}聊聊这一幕…" else "告诉${aiName}今晚想看什么…"
            BasicTextField(
                value = chat.draft, onValueChange = { chat.draft = it.take(600) },
                modifier = Modifier.weight(1f).heightIn(min = 50.dp).onFocusChanged { if (it.isFocused) lobby = false }
                    .semantics { contentDescription = placeholder },
                enabled = !busy, maxLines = 2, textStyle = Theme.Type.Body.copy(color = Theme.Colors.Text),
                cursorBrush = SolidColor(Theme.Colors.Accent),
                keyboardOptions = KeyboardOptions(imeAction = ImeAction.Send),
                keyboardActions = KeyboardActions(onSend = { send() }),
                decorationBox = { inner ->
                    Box(Modifier.padding(vertical = 8.dp), contentAlignment = Alignment.CenterStart) {
                        if (chat.draft.isEmpty()) AppText(placeholder, color = Theme.Colors.Secondary, maxLines = 1)
                        inner()
                    }
                },
            )
            val enabled = busy || !configured || chat.draft.isNotBlank()
            Box(Modifier.clip(shape).background(Theme.Colors.Accent.copy(alpha = if (enabled) 1f else .36f))
                .hapticClickable(enabled = enabled) {
                    when {
                        localJob?.isActive == true -> { localJob?.cancel(); localJob = null }
                        busy -> chat.stop()
                        else -> send()
                    }
                }
                .heightIn(min = 48.dp).padding(horizontal = 14.dp), contentAlignment = Alignment.Center) {
                AppText(if (busy) "停止" else if (!configured && annualReportRequest(chat.draft) == null && momoShortcut(chat.draft, watching) == null) "配置" else "发送",
                    style = Theme.Type.Label, color = Theme.Colors.OnAccent)
            }
        }
    }
}
