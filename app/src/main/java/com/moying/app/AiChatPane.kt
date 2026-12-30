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
import androidx.compose.ui.platform.LocalFocusManager
import androidx.compose.ui.semantics.*
import androidx.compose.ui.text.input.ImeAction
import androidx.compose.ui.unit.dp

internal const val AiSpark = "M10 3 Q11.5 11 19 12 Q11.5 13 10 21 Q8.5 13 1 12 Q8.5 11 10 3 Z M19 2 V8 M16 5 H22"

@Composable
private fun AiChip(text: String, selected: Boolean = false, enabled: Boolean = true, onClick: () -> Unit) {
    val pill = RoundedCornerShape(24.dp)
    val tint = if (selected) Theme.Colors.Accent else Theme.Colors.Secondary
    Box(Modifier.widthIn(max = 250.dp).heightIn(min = 38.dp).clip(pill)
        .background(if (selected) tint.copy(alpha = .1f) else Theme.Glass.FieldFill)
        .border(Theme.Space.Hairline, tint.copy(alpha = if (selected) .36f else .18f), pill)
        .hapticClickable(enabled = enabled, onClick = onClick)
        .semantics { role = Role.Button; this.selected = selected }
        .padding(horizontal = 12.dp, vertical = 7.dp), contentAlignment = Alignment.Center) {
        AppText(text, style = Theme.Type.Label, color = tint, maxLines = 1)
    }
}

@Composable
private fun AiExchange(turn: AiTurn, streaming: Boolean, searchTitle: ((String) -> Unit)?) {
    Column(Modifier.fillMaxWidth(), verticalArrangement = Arrangement.spacedBy(7.dp)) {
        Column(Modifier.align(Alignment.End).fillMaxWidth(.88f), horizontalAlignment = Alignment.End) {
            turn.scene?.let {
                AppText(it.label + if (turn.withFrame) " · 已附画面" else "",
                    style = Theme.Type.Micro, color = Theme.Colors.Secondary)
            }
            AppText(turn.question, Modifier.background(Theme.Colors.Accent.copy(alpha = .12f),
                RoundedCornerShape(15.dp, 15.dp, 4.dp, 15.dp)).padding(horizontal = 13.dp, vertical = 9.dp))
        }
        AppText("DeepSeek  ·  AI", style = Theme.Type.Caption, color = Theme.Colors.Accent)
        AppText(turn.answer.ifBlank { "正在想…" })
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
    searchTitle: ((String) -> Unit)? = null,
    sceneLabel: String = "",
    scene: (() -> AiScene)? = null,
    capture: suspend () -> String = { throw AiProblem("画面不可用") },
) {
    val watching = scene != null
    val focus = LocalFocusManager.current
    val scroll = rememberScrollState()
    var settings by remember { mutableStateOf(false) }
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
        chat.send(chat.draft, films, scene?.invoke(), capture)
    }
    if (settings) {
        AiKeyDialog(chat.store, onChanged = {
            configured = chat.store.configured
            if (!configured) chat.clear()
            settings = false
        }, onDismiss = { settings = false })
    }
    LaunchedEffect(pending?.question, chat.turns.size, chat.error) {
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
            AppText(if (watching) sceneLabel else "DeepSeek Flash", Modifier.weight(1f),
                style = Theme.Type.NumericLabel, maxLines = 1)
            if (chat.turns.isNotEmpty() && !busy) {
                AppText("清空", Modifier.hapticClickable { chat.clear() }.padding(9.dp),
                    style = Theme.Type.Caption, color = Theme.Colors.Secondary)
            }
            AppText(if (configured) "密钥" else "设置密钥",
                Modifier.hapticClickable(enabled = !busy) { focus.clearFocus(); settings = true }
                    .padding(horizontal = 4.dp, vertical = 13.dp),
                style = Theme.Type.Label, color = Theme.Colors.Accent)
        }
        FilmDivider()
        Column(Modifier.weight(1f).fillMaxWidth().verticalScroll(scroll).padding(vertical = 14.dp),
            verticalArrangement = Arrangement.spacedBy(13.dp)) {
            if (empty) {
                AppText(if (watching) "这一幕，你怎么看？" else "今晚想看点什么？", style = Theme.Type.Section)
                val hint = when {
                    watching -> "发送时带上片名、集数、进度和当前字幕。开启「附画面」后，每次再发一帧给 DeepSeek。AI 会尽量避开后续剧情。"
                    historyAvailable && chat.useHistory -> "发送时会把这些片名、年份和类型一起交给 DeepSeek。可关闭下方「参考最近」。"
                    else -> "说说喜欢的类型、今天的心情或想看的时长。当前只发送问题和本次对话。"
                }
                AppText(hint, style = Theme.Type.Body, color = Theme.Colors.Secondary)
                if (historyAvailable && chat.useHistory) {
                    AppText(films.joinToString("  ·  "), style = Theme.Type.Caption, color = Theme.Colors.Secondary)
                }
                val prompts = when {
                    watching -> listOf("聊聊刚才这个细节", "帮我理清人物关系", "像朋友一样吐槽这段")
                    historyAvailable && chat.useHistory -> listOf("按最近看的推荐三部", "换个口味，想看点轻松的", "找一部适合下饭的短剧")
                    else -> listOf("推荐三部轻松喜剧", "想看节奏快的悬疑片", "找一部适合下饭的短剧")
                }
                prompts.forEach { prompt -> AiChip(prompt) { chat.draft = prompt } }
            }
            chat.turns.forEach { AiExchange(it, false, searchTitle) }
            if (pending != null) AiExchange(pending, true, null)
            chat.error?.let { AppText(it, color = Theme.Colors.Danger, style = Theme.Type.Caption) }
        }
        Row(Modifier.fillMaxWidth().horizontalScroll(rememberScrollState()).padding(vertical = 6.dp),
            verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(10.dp)) {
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
            AppText(when {
                watching && chat.includeFrame -> "每次发送一帧 · 注意剧透"
                watching -> "有字幕时附带当前台词"
                !historyAvailable -> "暂无可用记录 · 可直接提问"
                chat.useHistory && chat.turns.isNotEmpty() -> "关闭将清空对话"
                else -> "AI 生成 · 点击推荐片名搜索"
            }, style = Theme.Type.Micro, color = Theme.Colors.Secondary)
        }
        val shape = RoundedCornerShape(22.dp)
        Row(Modifier.fillMaxWidth().background(Theme.Glass.FieldFill, shape)
            .border(Theme.Space.Hairline, Theme.Colors.Border, shape).padding(start = 14.dp, end = 5.dp),
            verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(5.dp)) {
            val placeholder = if (watching) "聊聊当前剧情…" else "告诉我你想看什么…"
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
