package com.moying.app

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
import androidx.compose.ui.graphics.SolidColor
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalFocusManager
import androidx.compose.ui.semantics.*
import androidx.compose.ui.text.input.ImeAction
import androidx.compose.ui.unit.dp

internal const val AiSpark = "M10 3 Q11.5 11 19 12 Q11.5 13 10 21 Q8.5 13 1 12 Q8.5 11 10 3 Z M19 2 V8 M16 5 H22"

private val markdownHeadingPattern = Regex("""(?m)^\s{0,3}#{1,6}\s+""")
private val markdownRulePattern = Regex("""(?m)^\s*[-_*]{3,}\s*$""")

/** Clean stray Markdown symbols (**bold**, ### heading, ---) and any leaked DSML tags without mid-stream reflow flicker. */
internal fun formatAiDisplayText(raw: String): String {
    if (raw.isBlank()) return raw
    return stripLeakedDsml(raw, hidePartialTail = false)
        .replace("**", "")
        .let { markdownHeadingPattern.replace(it, "") }
        .let { markdownRulePattern.replace(it, "") }
        .replace(Regex("""\n{3,}"""), "\n\n")
        .trim()
}

@Composable
private fun AiChip(text: String, selected: Boolean = false, enabled: Boolean = true, onClick: () -> Unit) {
    val pill = RoundedCornerShape(24.dp)
    val tint = if (selected) Theme.Colors.Accent else Theme.Colors.Secondary
    Box(Modifier.widthIn(max = 260.dp).heightIn(min = 38.dp).clip(pill)
        .background(if (selected) tint.copy(alpha = .1f) else Theme.Glass.FieldFill)
        .border(Theme.Space.Hairline, tint.copy(alpha = if (selected) .36f else .18f), pill)
        .hapticClickable(enabled = enabled, onClick = onClick)
        .semantics { role = Role.Button; this.selected = selected }
        .padding(horizontal = 12.dp, vertical = 7.dp), contentAlignment = Alignment.Center) {
        AppText(text, style = Theme.Type.Label, color = tint, maxLines = 1)
    }
}

@Composable
private fun AiThinkingCard(
    reasoning: String,
    steps: List<String>,
    streaming: Boolean,
    hasAnswer: Boolean,
) {
    val cleanReasoning = remember(reasoning) { formatAiDisplayText(reasoning) }
    if (cleanReasoning.isBlank() && steps.isEmpty()) return
    // Auto-expand while actively thinking/searching before the answer starts, then allow toggle anytime
    var userToggled by remember { mutableStateOf<Boolean?>(null) }
    val expanded = userToggled ?: (streaming && !hasAnswer)
    val cardShape = RoundedCornerShape(14.dp)
    val headerText = when {
        streaming && !hasAnswer -> if (steps.isNotEmpty()) "思考与检索中 · 已执行 ${steps.size} 步" else "正在深度思考…"
        steps.isNotEmpty() && cleanReasoning.isNotBlank() -> "思考链路 · 检索 ${steps.size} 步"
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
                AppIcon(AiSpark, Modifier.size(13.dp), tint = Theme.Colors.Accent.copy(alpha = 0.85f))
                AppText(headerText, style = Theme.Type.Micro, color = Theme.Colors.Secondary, maxLines = 1)
            }
            AppText(
                if (expanded) "收起" else "展开",
                style = Theme.Type.Micro,
                color = Theme.Colors.Accent,
            )
        }
        if (expanded) {
            val thinkingScroll = rememberScrollState()
            val activelyThinking = streaming && !hasAnswer
            LaunchedEffect(activelyThinking, cleanReasoning.length, steps.size) {
                if (activelyThinking && !thinkingScroll.isScrollInProgress) {
                    thinkingScroll.scrollTo(thinkingScroll.maxValue)
                }
            }
            Row(
                Modifier
                    .fillMaxWidth()
                    .heightIn(max = if (activelyThinking) 220.dp else 360.dp)
                    .verticalScroll(thinkingScroll)
                    .padding(start = 12.dp, end = 12.dp, bottom = 10.dp),
                horizontalArrangement = Arrangement.spacedBy(8.dp),
            ) {
                Box(
                    Modifier
                        .width(2.dp)
                        .heightIn(min = 18.dp)
                        .background(Theme.Colors.Accent.copy(alpha = 0.35f), RoundedCornerShape(1.dp)),
                )
                Column(
                    Modifier.weight(1f),
                    verticalArrangement = Arrangement.spacedBy(5.dp),
                ) {
                    steps.forEach { step ->
                        AppText("· $step", style = Theme.Type.Micro, color = Theme.Colors.Secondary)
                    }
                    if (cleanReasoning.isNotBlank()) {
                        AppText(cleanReasoning, style = Theme.Type.Caption, color = Theme.Colors.Secondary)
                    }
                }
            }
        }
    }
}

@Composable
private fun AiExchange(
    turn: AiTurn,
    streaming: Boolean,
    searchingQuery: String?,
    searchTitle: ((String) -> Unit)?,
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
        val displayAnswer = remember(turn.answer) { formatAiDisplayText(turn.answer) }
        if (turn.reasoning.isNotBlank() || turn.steps.isNotEmpty()) {
            AiThinkingCard(
                reasoning = turn.reasoning,
                steps = turn.steps,
                streaming = streaming,
                hasAnswer = displayAnswer.isNotBlank(),
            )
        }
        val thinkingFallback = when {
            !searchingQuery.isNullOrBlank() && (
                searchingQuery.startsWith("翻看") ||
                    searchingQuery.startsWith("全网搜") ||
                    searchingQuery.startsWith("精读网页")
                ) -> "正在${searchingQuery.take(34)}…"
            !searchingQuery.isNullOrBlank() -> "正在全网查资料：「${searchingQuery.take(26)}」…"
            turn.reasoning.isNotBlank() -> "正在整理思路准备回复…"
            turn.withFrame -> "正结合剧情盯着这一帧琢磨…"
            turn.scene != null -> "正在翻看影片线索…"
            else -> "正在帮你翻片单…"
        }
        if (displayAnswer.isNotBlank() || streaming) {
            AppText(displayAnswer.ifBlank { thinkingFallback })
        }
        if (!streaming && searchTitle != null) {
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
internal fun AiChatPane(
    chat: AiConversation,
    films: List<String> = emptyList(),
    watchSignals: List<String> = emptyList(),
    searchTitle: ((String) -> Unit)? = null,
    sceneLabel: String = "",
    scene: (() -> AiScene)? = null,
    capture: suspend () -> String = { throw AiProblem("画面不可用") },
) {
    val watching = scene != null
    val appContext = LocalContext.current.applicationContext
    val focus = LocalFocusManager.current
    val scroll = rememberScrollState()
    val persona = AiPersonaStore.rememberCurrent()
    val memorySnapshot = AiMemoryStore.rememberSnapshot()
    val aiName = persona.displayName
    var settings by remember { mutableStateOf(false) }
    var editingPersona by remember { mutableStateOf(false) }
    var viewingMemory by remember { mutableStateOf(false) }
    var configured by remember { mutableStateOf(chat.store.configured) }
    val pending = chat.pending
    val busy = pending != null
    val empty = chat.turns.isEmpty() && !busy
    val historyAvailable = !watching && films.isNotEmpty()
    fun send() {
        if (busy) return
        focus.clearFocus()
        if (!chat.store.configured) {
            settings = true
            return
        }
        chat.send(chat.draft, films, scene?.invoke(), persona, watchSignals, capture)
    }
    if (settings) {
        AiKeyDialog(chat.store, onChanged = {
            configured = chat.store.configured
            if (!configured) chat.clear()
            settings = false
        }, onDismiss = { settings = false })
    }
    if (editingPersona) {
        AiPersonaDialog(
            initial = persona,
            onSave = {
                AiPersonaStore.save(appContext, it)
                editingPersona = false
            },
            onReset = {
                AiPersonaStore.reset(appContext)
                editingPersona = false
            },
            onDismiss = { editingPersona = false },
        )
    }
    if (viewingMemory) {
        AiMemoryDialog(
            aiName = aiName,
            snapshot = memorySnapshot,
            onToggleAuto = { AiMemoryStore.setAutoEnabled(appContext, it) },
            onAddManual = { cat, text -> AiMemoryStore.addManual(appContext, cat, text) },
            onDeleteItem = { AiMemoryStore.deleteItem(appContext, it) },
            onClearAll = {
                AiMemoryStore.clearAllMemories(appContext)
                chat.clear()
            },
            onDismiss = { viewingMemory = false },
        )
    }
    LaunchedEffect(pending?.question, chat.turns.size, chat.error, chat.searchingQuery) {
        withFrameNanos { }
        scroll.scrollTo(if (empty && chat.error == null) 0 else scroll.maxValue)
    }
    LaunchedEffect(busy) {
        if (busy) {
            var previous = scroll.maxValue
            snapshotFlow { scroll.maxValue }.collect { limit ->
                if (scroll.value >= previous - 8 && !scroll.isScrollInProgress) scroll.scrollTo(limit)
                previous = limit
            }
        }
    }
    Column(Modifier.fillMaxSize().padding(horizontal = 14.dp).padding(bottom = 8.dp)) {
        Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(6.dp)) {
            AppIcon(AiSpark, Modifier.size(18.dp), tint = Theme.Colors.Accent)
            AppText(if (watching) "$aiName · $sceneLabel" else "$aiName · 私人观影搭子", Modifier.weight(1f),
                style = Theme.Type.NumericLabel, maxLines = 1)
            if (chat.turns.isNotEmpty() && !busy) {
                AppText("清空", Modifier.hapticClickable { chat.clear() }.padding(horizontal = 4.dp, vertical = 9.dp),
                    style = Theme.Type.Caption, color = Theme.Colors.Secondary)
            }
            AppText(
                if (memorySnapshot.items.isNotEmpty()) "记忆·" else "记忆",
                Modifier.hapticClickable(enabled = !busy) { focus.clearFocus(); viewingMemory = true }
                    .semantics { contentDescription = "查看和管理观影搭子的记忆" }
                    .padding(horizontal = 3.dp, vertical = 13.dp),
                style = Theme.Type.Label,
                color = if (memorySnapshot.items.isNotEmpty()) Theme.Colors.Accent else Theme.Colors.Secondary,
                maxLines = 1,
            )
            AppText(
                if (persona.isCustomized) "人设·" else "人设",
                Modifier.hapticClickable(enabled = !busy) { focus.clearFocus(); editingPersona = true }
                    .semantics { contentDescription = "编辑观影搭子人设" }
                    .padding(horizontal = 3.dp, vertical = 13.dp),
                style = Theme.Type.Label,
                color = if (persona.isCustomized) Theme.Colors.Accent else Theme.Colors.Secondary,
                maxLines = 1,
            )
            AppText(if (configured) "密钥" else "设置密钥",
                Modifier.hapticClickable(enabled = !busy) { focus.clearFocus(); settings = true }
                    .padding(horizontal = 3.dp, vertical = 13.dp),
                style = Theme.Type.Label, color = Theme.Colors.Accent)
        }
        FilmDivider()
        Column(Modifier.weight(1f).fillMaxWidth().verticalScroll(scroll).padding(vertical = 14.dp),
            verticalArrangement = Arrangement.spacedBy(13.dp)) {
            if (empty) {
                AppText(
                    if (watching) "嘿，我是$aiName，这一幕你怎么看？" else "嘿，我是$aiName，今晚想看点什么？",
                    style = Theme.Type.Section,
                )
                val hint = when {
                    watching -> "我会结合影片资料、最近一分钟连续台词与你的口味记忆陪你拉片；开启「附画面」还能直接看这一帧，点右上角「记忆」「人设」随时查看或定制。"
                    historyAvailable && chat.useHistory -> "我会结合你的完播/收藏线索与长期记忆帮你挑片，也能联网挖新片口碑；点右上角「记忆」「人设」可随时管理我记住的内容与性格。"
                    else -> "说说你今晚的心情、偏爱的导演或风格，我还能联网帮你挖最新上映与口碑佳片；点右上角「记忆」「人设」可自由定制。"
                }
                AppText(hint, style = Theme.Type.Body, color = Theme.Colors.Secondary)
                if (historyAvailable && chat.useHistory) {
                    AppText(films.joinToString("  ·  "), style = Theme.Type.Caption, color = Theme.Colors.Secondary)
                }
                val prompts = when {
                    watching -> listOf("拉片聊聊这一幕的细节", "结合电影拆解人物关系", "按这部片的风格犀利吐槽这段")
                    historyAvailable && chat.useHistory -> listOf("顺着我最近口味挖三部宝藏片", "联网看看最近有什么高分新片", "找一部节奏爽快适合下饭的")
                    else -> listOf("联网看看最近有什么高分新片", "推三部口碑炸裂的悬疑片", "找一部轻松解压的下饭好片")
                }
                prompts.forEach { prompt -> AiChip(prompt) { chat.draft = prompt } }
            }
            chat.turns.forEach { AiExchange(it, false, null, searchTitle, aiName = aiName) }
            if (pending != null) AiExchange(pending, true, chat.searchingQuery, null, aiName = aiName)
            chat.error?.let { AppText(it, color = Theme.Colors.Danger, style = Theme.Type.Caption) }
        }
        Row(Modifier.fillMaxWidth().horizontalScroll(rememberScrollState()).padding(vertical = 6.dp),
            verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            if (watching) {
                AiChip(if (chat.includeFrame) "✓ 附画面" else "＋ 附画面", chat.includeFrame, !busy) {
                    chat.includeFrame = !chat.includeFrame
                }
            } else if (historyAvailable) {
                AiChip(if (chat.useHistory) "✓ 参考最近 " + films.size + " 部" else "＋ 参考最近 " + films.size + " 部",
                    chat.useHistory, !busy) {
                    chat.useHistory = !chat.useHistory
                    if (!chat.useHistory) {
                        val draft = chat.draft
                        chat.clear()
                        chat.draft = draft
                    }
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
                modifier = Modifier.weight(1f).heightIn(min = 50.dp).semantics { contentDescription = placeholder },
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
                .hapticClickable(enabled = enabled) { if (busy) chat.stop() else send() }
                .heightIn(min = 40.dp).padding(horizontal = 14.dp), contentAlignment = Alignment.Center) {
                AppText(if (busy) "停止" else if (!configured) "配置" else "发送",
                    style = Theme.Type.Label, color = Theme.Colors.OnAccent)
            }
        }
    }
}
