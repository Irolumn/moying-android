package com.moying.app

import androidx.compose.foundation.Canvas
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.runtime.Composable
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.drawBehind
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.ui.layout.Layout
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.semantics.text
import androidx.compose.ui.text.AnnotatedString
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.LayoutDirection
import androidx.compose.ui.unit.dp

internal enum class MomoDiagram { TIMELINE, RELATION, COMPARE }

/** Each datum stays real, wrapping text. No fixed-height canvas or nested scrolling region. */
@Composable
internal fun MomoDiagramRow(
    kind: MomoDiagram,
    label: String,
    detail: String,
    index: Int,
    first: Boolean,
    last: Boolean,
    body: TextStyle,
) {
    val accent = Theme.Colors.Accent
    val title = body.copy(fontWeight = FontWeight.SemiBold)
    val number = title.copy(fontFamily = Theme.Type.NumericLabel.fontFamily, fontFeatureSettings = "tnum")
    val row = Modifier.fillMaxWidth().semantics(mergeDescendants = true) {}
    val surface = when (kind) {
        MomoDiagram.TIMELINE -> {
            val lineHeight = body.lineHeight.takeIf { it.isSp } ?: Theme.Type.Body.lineHeight
            row.drawBehind {
                val inset = 7.dp.toPx()
                val x = if (layoutDirection == LayoutDirection.Ltr) inset else size.width - inset
                val y = 4.dp.toPx() + lineHeight.toPx() / 2f
                val rail = accent.copy(alpha = .38f)
                val radius = 5.dp.toPx()
                if (!first) drawLine(rail, Offset(x, 0f), Offset(x, y - radius), 1.5.dp.toPx())
                if (!last) drawLine(rail, Offset(x, y + radius), Offset(x, size.height), 1.5.dp.toPx())
                drawCircle(accent.copy(alpha = .18f), radius, Offset(x, y))
                drawCircle(accent, 3.dp.toPx(), Offset(x, y))
            }.padding(start = 22.dp, top = 4.dp, bottom = if (last) 4.dp else 9.dp)
        }
        MomoDiagram.RELATION -> row.padding(top = 4.dp, bottom = if (last) 4.dp else 9.dp)
        MomoDiagram.COMPARE -> {
            val outer = minOf(Theme.Radius.Card, 14.dp)
            val inner = minOf(outer, 4.dp)
            val top = if (first) outer else inner
            val bottom = if (last) outer else inner
            row.padding(bottom = if (last) 0.dp else 3.dp)
                .background(Theme.Glass.FieldFill, RoundedCornerShape(top, top, bottom, bottom))
                .padding(horizontal = 12.dp, vertical = 9.dp)
        }
    }
    Column(surface, verticalArrangement = Arrangement.spacedBy(4.dp)) {
        when (kind) {
            MomoDiagram.TIMELINE -> AppText(label, style = number, color = accent)
            MomoDiagram.RELATION -> RelationLabels(label, title, accent)
            MomoDiagram.COMPARE -> Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                AppText((index + 1).toString().padStart(2, '0'), style = number, color = accent)
                AppText(label, style = title)
            }
        }
        if (detail.isNotBlank()) MomoInline(detail, body)
    }
}

@Composable
private fun RelationLabels(label: String, title: TextStyle, accent: Color) {
    val arrow = label.indexOfFirst { it == '→' || it == '↔' || it == '←' }
    if (arrow <= 0 || arrow == label.lastIndex) {
        AppText(label, style = title)
        return
    }
    val direction = label[arrow]
    val chip = Modifier.background(accent.copy(alpha = .10f), RoundedCornerShape(Theme.Radius.Control))
        .padding(horizontal = 9.dp, vertical = 3.dp)
    // Measure the actual labels, including the system font scale. When they don't fit,
    // rotate the connector and stack the names instead of orphaning an arrow on a new line.
    Layout(content = {
        AppText(label.substring(0, arrow).trim(), chip, style = title)
        Canvas(Modifier.size(28.dp).semantics {
            text = AnnotatedString(when (direction) { '↔' -> "双向关联"; '←' -> "指向前者"; else -> "指向" })
        }) {
            val start = Offset(4.dp.toPx(), center.y)
            val end = Offset(size.width - start.x, center.y)
            val line = 1.6.dp.toPx()
            drawLine(accent, start, end, line, StrokeCap.Round)
            fun tip(point: Offset, dx: Float) {
                drawLine(accent, point, point + Offset(dx, 4.dp.toPx()), line, StrokeCap.Round)
                drawLine(accent, point, point + Offset(dx, -4.dp.toPx()), line, StrokeCap.Round)
            }
            if (direction != '←') tip(end, -4.dp.toPx())
            if (direction != '→') tip(start, 4.dp.toPx())
        }
        AppText(label.substring(arrow + 1).trim(), chip, style = title)
    }) { children, constraints ->
        val loose = constraints.copy(minWidth = 0, minHeight = 0)
        val (a, link, b) = children.map { it.measure(loose) }
        val width = a.width + link.width + b.width
        if (width <= constraints.maxWidth) {
            val height = maxOf(a.height, link.height, b.height)
            layout(width, height) {
                a.place(0, (height - a.height) / 2)
                link.place(a.width, (height - link.height) / 2)
                b.place(a.width + link.width, (height - b.height) / 2)
            }
        } else {
            val stackWidth = maxOf(a.width, link.width, b.width)
            layout(stackWidth, a.height + link.height + b.height) {
                a.place((stackWidth - a.width) / 2, 0)
                link.placeWithLayer((stackWidth - link.width) / 2, a.height) { rotationZ = 90f }
                b.place((stackWidth - b.width) / 2, a.height + link.height)
            }
        }
    }
}
