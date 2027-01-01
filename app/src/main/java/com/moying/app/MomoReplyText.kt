package com.moying.app

import androidx.compose.foundation.background
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.BasicText
import androidx.compose.runtime.Composable
import androidx.compose.runtime.remember
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.drawBehind
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.semantics.heading
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.AnnotatedString
import androidx.compose.ui.text.SpanStyle
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.buildAnnotatedString
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.LayoutDirection
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp

internal fun momoInlineText(text: String, accent: Color): AnnotatedString = buildAnnotatedString {
    var cursor = 0
    var bold = false
    while (cursor < text.length) {
        val mark = text.indexOf("**", cursor)
        val end = if (mark == -1) text.length else mark
        val from = length
        append(text, cursor, end)
        if (bold && length > from) addStyle(SpanStyle(fontWeight = FontWeight.Bold), from, length)
        bold = !bold
        cursor = end + 2
    }
    val plain = text.replace("**", "")
    var titleStart = -1
    for (i in plain.indices) {
        when (plain[i]) {
            '《' -> titleStart = i
            '》' -> if (titleStart >= 0) {
                addStyle(SpanStyle(color = accent, fontWeight = FontWeight.SemiBold), titleStart, i + 1)
                titleStart = -1
            }
        }
    }
}

@Composable
internal fun MomoInline(text: String, style: TextStyle, modifier: Modifier = Modifier) {
    val ink = if (LocalVideoBackdrop.current != null) Theme.Colors.OnMedia else style.color
    val accent = if (LocalVideoBackdrop.current != null) ink else Theme.Colors.Accent
    val rich = remember(text, accent) { momoInlineText(text, accent) }
    BasicText(rich, modifier, style = style.copy(color = ink))
}

@Composable
internal fun MomoReplyText(raw: String, body: TextStyle, streaming: Boolean = false) {
    val rows = remember(raw, streaming) { momoReplyBlocks(raw, streaming) }
    if (rows.isEmpty()) return
    Column(Modifier.fillMaxWidth()) {
        rows.forEachIndexed { i, block ->
            val before = rows.getOrNull(i - 1)
            val margin = when {
                before == null || block.index > 0 -> 0
                block.kind == ReplyKind.HEADING -> 16
                before.kind == ReplyKind.HEADING -> 6
                block.paragraph -> 12
                block.kind == ReplyKind.LIST && before.kind == ReplyKind.LIST -> 5
                else -> 8
            }
            if (margin > 0) Spacer(Modifier.height(margin.dp))
            MomoReplyRow(block, body, last = (rows.getOrNull(i + 1)?.index ?: 0) == 0)
        }
    }
}

@Composable
private fun MomoReplyRow(block: ReplyBlock, body: TextStyle, last: Boolean) {
    val accent = Theme.Colors.Accent
    when (block.kind) {
        ReplyKind.TEXT -> MomoInline(block.text, body)
        ReplyKind.HEADING -> MomoInline(
            block.text,
            Theme.Type.Section.copy(
                fontSize = (body.fontSize.value + 2f).sp,
                lineHeight = (body.lineHeight.value + 1f).sp,
                fontWeight = FontWeight.Bold,
            ),
            Modifier.semantics { heading() },
        )
        ReplyKind.LIST -> Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            AppText(
                if (block.label.isBlank()) "•" else block.label + ".",
                style = body.copy(fontWeight = FontWeight.SemiBold), color = accent,
            )
            MomoInline(block.text, body, Modifier.weight(1f))
        }
        ReplyKind.QUOTE -> MomoInline(
            block.text, body,
            Modifier.fillMaxWidth().background(accent.copy(alpha = .06f), RoundedCornerShape(9.dp))
                .drawBehind {
                    val x = if (layoutDirection == LayoutDirection.Ltr) 1.dp.toPx() else size.width - 1.dp.toPx()
                    drawLine(accent, Offset(x, 6.dp.toPx()), Offset(x, size.height - 6.dp.toPx()), 2.dp.toPx())
                }
                .padding(horizontal = 13.dp, vertical = 9.dp),
        )
        ReplyKind.DIAGRAM -> MomoDiagramRow(
            kind = requireNotNull(block.diagram), label = block.label, detail = block.text,
            index = block.index, first = block.index == 0, last = last, body = body,
        )
    }
}
