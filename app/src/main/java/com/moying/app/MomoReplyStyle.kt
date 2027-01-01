package com.moying.app

import android.content.Context
import androidx.compose.foundation.layout.*
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.semantics.stateDescription
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp

private const val ReplySizeKey = "reply_font_sp"
private const val SampleReply = "留意她的**第二次回头**，你发现了吗？👀"
private const val SampleDiagram = "\n\n### 人物关系\n- 小满 → 阿青｜悄悄把票留给了她\n- 阿青 ↔ 阿夏｜从小一起看电影的朋友"
private var replySizeRevision by mutableIntStateOf(0)

private enum class ReplySize(val label: String, val size: Int, val line: Int) {
    COMPACT("紧凑", 14, 22),
    STANDARD("标准", 16, 26),
    LARGE("大字", 18, 29);

    val style: TextStyle get() = Theme.Type.Body.copy(fontSize = size.sp, lineHeight = line.sp)
}

@Composable
private fun rememberReplySize(): ReplySize {
    val app = LocalContext.current.applicationContext
    return remember(app, replySizeRevision) {
        val saved = app.getSharedPreferences(AI_PERSONA_PREFS, Context.MODE_PRIVATE)
            .getInt(ReplySizeKey, ReplySize.STANDARD.size)
        ReplySize.entries.firstOrNull { it.size == saved } ?: ReplySize.STANDARD
    }
}

@Composable
internal fun rememberMomoReplyStyle(): TextStyle = rememberReplySize().style

@Composable
internal fun MomoReplySizeSection() {
    val app = LocalContext.current.applicationContext
    val selected = rememberReplySize()
    var expanded by rememberSaveable { mutableStateOf(false) }
    AppearanceSection("回复字号") {
        Column(Modifier.fillMaxWidth().padding(Theme.Space.Large)) {
            MoyingSegmentedControl(
                // The shared control insets its touch targets by 3 dp on each side.
                modifier = Modifier.heightIn(min = Theme.Size.Touch + 6.dp),
                options = ReplySize.entries,
                selected = selected,
                labelOf = { it.label },
                onSelect = { choice ->
                    app.getSharedPreferences(AI_PERSONA_PREFS, Context.MODE_PRIVATE)
                        .edit().putInt(ReplySizeKey, choice.size).apply()
                    replySizeRevision++
                },
            )
            Row(
                Modifier.fillMaxWidth().heightIn(min = Theme.Size.Touch)
                    .hapticClickable(pressScale = false) { expanded = !expanded }
                    .semantics { stateDescription = if (expanded) "已展开" else "已收起" },
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(Theme.Space.Small),
            ) {
                AppText("回复预览", Modifier.weight(1f), style = Theme.Type.Caption, color = Theme.Colors.Secondary)
                AppText(if (expanded) "收起图示" else "看看图示", style = Theme.Type.Label, color = Theme.Colors.Accent)
            }
            MomoReplyText(raw = if (expanded) SampleReply + SampleDiagram else SampleReply, body = selected.style)
        }
    }
}
