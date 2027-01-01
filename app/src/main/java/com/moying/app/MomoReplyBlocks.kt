package com.moying.app

internal enum class ReplyKind { TEXT, HEADING, QUOTE, LIST, DIAGRAM }

internal data class ReplyBlock(
    val text: String,
    val kind: ReplyKind = ReplyKind.TEXT,
    val label: String = "",
    val diagram: MomoDiagram? = null,
    val index: Int = 0,
    val paragraph: Boolean = false,
)

private val heading = Regex("""^#{1,6}[ \t]+""")
private val listItem = Regex("""^(?:[-*+•·] +|(\d{1,3})(?:\.(?!\d)|[)）、．])\s*)""")
private val rule = Regex("""^(?:-{3,}|\*{3,}|_{3,})$""")
private val trailingSyntax = Regex("""(?:\*{1,2}|^#{1,6}|^[-_]{1,})$""")
private val diagramSeparator = Regex("""：|:(?=\s)""")
private val timeLabel = Regex("""(?:\d{1,2}:)?\d{1,3}:[0-5]\d|第[零一二三四五六七八九十百\d]+[集幕回季]""")

private fun diagramHeading(title: String): MomoDiagram? = when {
    "时间线" in title || "时间轴" in title -> MomoDiagram.TIMELINE
    "人物关系" in title || "角色关系" in title -> MomoDiagram.RELATION
    "影片对比" in title || "选片对比" in title || "片单对比" in title -> MomoDiagram.COMPARE
    else -> null
}

private fun diagramRow(line: String, section: MomoDiagram?, bullet: Boolean): ReplyBlock? {
    if (!bullet && section == null) return null
    val pipe = line.indexOfAny(charArrayOf('｜', '|'))
    val divider = if (pipe >= 0) pipe else {
        if (!bullet) return null
        val titleEnd = if (line.trimStart('*').startsWith('《')) line.indexOf('》') else -1
        diagramSeparator.find(line, titleEnd + 1)?.range?.first ?: return null
    }
    if (divider !in 1..70) return null
    val name = line.substring(0, divider).replace("**", "").trim()
    val detail = line.substring(divider + 1).trim()
    if (name.isEmpty()) return null
    val arrow = name.indexOfAny(charArrayOf('→', '↔', '←'))
    val kind = section ?: when {
        arrow in 1 until name.lastIndex -> MomoDiagram.RELATION
        name.startsWith("《") && name.endsWith("》") -> MomoDiagram.COMPARE
        timeLabel.matches(name) -> MomoDiagram.TIMELINE
        else -> return null
    }
    if (kind == MomoDiagram.RELATION && arrow !in 1 until name.lastIndex) return null
    return ReplyBlock(detail, ReplyKind.DIAGRAM, name, kind)
}

/** The model only supplies text. No HTML, remote images or executable diagram markup.
 * Keep the persisted answer verbatim for memory, tool cards and one-tap title search. */
internal fun momoReplyBlocks(raw: String, streaming: Boolean = false): List<ReplyBlock> {
    val safe = stripLeakedDsml(raw, hidePartialTail = streaming).trimEnd()
    if (safe.isEmpty()) return emptyList()
    val blocks = ArrayList<ReplyBlock>()
    var section: MomoDiagram? = null
    var gap = false
    fun add(block: ReplyBlock) {
        blocks += if (gap) block.copy(paragraph = true) else block
        gap = false
    }
    var start = 0
    while (start < safe.length) {
        val end = safe.indexOf('\n', start).let { if (it < 0) safe.length else it }
        var line = safe.substring(start, end).trim()
        start = end + 1
        if (streaming && end == safe.length) {
            if (line.lastOrNull()?.isHighSurrogate() == true) line = line.dropLast(1)
            line = trailingSyntax.replace(line, "").trimEnd()
            if (line == ">") break
        }
        if (line.isBlank() || rule.matches(line)) {
            gap = true
            continue
        }
        val titleStart = heading.find(line)
        val title = if (titleStart == null) line else line.substring(titleStart.value.length).trim()
        val diagram = if (title.length < 32 && !title.contains('｜') && !title.contains('|') &&
            (titleStart != null || title.trim('*', '：', ':', ' ') in plainSectionNames)
        ) diagramHeading(title) else null
        if (titleStart != null || diagram != null) {
            section = diagram
            add(ReplyBlock(title, ReplyKind.HEADING))
            continue
        }
        val marker = listItem.find(line)
        val text = if (marker == null) line else line.substring(marker.value.length).trimStart()
        val row = diagramRow(text, section, marker != null)
        if (row != null) {
            val prior = blocks.lastOrNull()
            val nextIndex = if (prior != null && prior.diagram == row.diagram) prior.index + 1 else 0
            add(row.copy(index = nextIndex))
            continue
        }
        if (marker != null) {
            add(ReplyBlock(text, ReplyKind.LIST, marker.groupValues[1]))
            continue
        }
        section = null
        if (text.startsWith("> ")) {
            add(ReplyBlock(text.drop(2).trim(), ReplyKind.QUOTE))
            continue
        }
        // Also give long unformatted replies from existing conversations breathing room.
        // Never break at a fixed character count, in the middle of a word or emoji.
        var cut = 0
        var inTitle = false
        var inBold = false
        var i = 0
        while (i < text.length) {
            val c = text[i++]
            if (c == '《') inTitle = true else if (c == '》') inTitle = false
            if (c == '*' && text.getOrNull(i) == '*') {
                inBold = !inBold
                i++
            }
            if (i - cut >= 90 && !inTitle && !inBold && c in "。！？") {
                while (i < text.length && text[i] in "。！？”’」』】）") i++
                add(ReplyBlock(text.substring(cut, i)))
                cut = i
            }
        }
        if (cut < text.length) add(ReplyBlock(text.substring(cut).trimStart()))
    }
    return blocks
}

private val plainSectionNames = setOf("剧情时间线", "时间线", "时间轴", "人物关系", "角色关系", "人物关系图", "影片对比", "选片对比", "片单对比")
