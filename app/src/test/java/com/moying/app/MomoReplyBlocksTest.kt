package com.moying.app

import androidx.compose.ui.graphics.Color
import androidx.compose.ui.text.font.FontWeight
import org.junit.Assert.*
import org.junit.Test

class MomoReplyBlocksTest {
    @Test fun ordinaryChatKeepsEmojiEmoticonsAndLiteralSymbols() {
        val sample = "等一下 👩🏻‍🎨，这里是 1.5 倍速吗？( •̀ᴗ•́ )و  (*´▽｀*)"
        assertEquals(listOf(ReplyBlock(sample)), momoReplyBlocks(sample))
        assertEquals(sample, momoInlineText(sample, Color.Blue).text)
        assertEquals("她在看", momoReplyBlocks("她在看\uD83D", streaming = true).single().text)
        assertEquals("她在看👀", momoReplyBlocks("她在看👀", streaming = true).single().text)
    }

    @Test fun headingsListsQuotesAndNestedMovieNamesStayReadable() {
        val raw = "### 看这里\n\n1. **留意《蓝：夜》** 👀\n- 等到第二次回头\n> 再见。\n---"
        val rows = momoReplyBlocks(raw)
        assertEquals(listOf(ReplyKind.HEADING, ReplyKind.LIST, ReplyKind.LIST, ReplyKind.QUOTE), rows.map { it.kind })
        assertTrue(rows[1].paragraph)
        assertEquals("1", rows[1].label)
        val rich = momoInlineText(rows[1].text, Color.Cyan)
        assertEquals("留意《蓝：夜》 👀", rich.text)
        assertTrue(rich.spanStyles.any { it.item.fontWeight == FontWeight.Bold })
        val title = rich.spanStyles.single { it.item.color == Color.Cyan }
        assertEquals("《蓝：夜》", rich.text.substring(title.start, title.end))
        assertEquals(listOf("蓝：夜"), recommendedTitles(raw))
        assertEquals("再见。", rows.last().text)
    }

    @Test fun compactVisualRowsRespectTitlePunctuationAndClockSeparators() {
        val raw = "### 剧情时间线\n- 07:30｜门开了\n- 10:12：门关上了\n\n" +
            "### 人物关系\n- 甲 → 乙｜借伞\n- 乙 ↔ 丙｜好友\n" +
            "### 影片对比\n- **《蓝：夜》**｜有点慢热\n- 《日出：清晨》：轻松"
        val rows = momoReplyBlocks(raw).filter { it.diagram != null }
        assertEquals(listOf("07:30", "10:12", "甲 → 乙", "乙 ↔ 丙", "《蓝：夜》", "《日出：清晨》"), rows.map { it.label })
        assertEquals(listOf(0, 1, 0, 1, 0, 1), rows.map { it.index })
        assertEquals(listOf(MomoDiagram.TIMELINE, MomoDiagram.RELATION, MomoDiagram.COMPARE),
            rows.map { it.diagram }.distinct())
        assertEquals("轻松", rows.last().text)
        assertEquals(momoReplyBlocks(raw), momoReplyBlocks(raw, streaming = true))
    }

    @Test fun malformedRowsAndUnfinishedMarkupNeverLoseTextOrLeakToolCalls() {
        val rows = momoReplyBlocks("### 人物关系\n- 名字还不知道｜她在门外\n看 **这里**\n<｜DSML｜invoke name=\"x\">秘密")
        assertEquals("名字还不知道｜她在门外", rows[1].text)
        assertEquals(ReplyKind.LIST, rows[1].kind)
        assertEquals(3, rows.size)
        assertTrue(momoReplyBlocks("###", true).isEmpty())
        assertEquals("刚才", momoReplyBlocks("刚才<｜DS", true).single().text)
        assertEquals("看这里", momoInlineText("看**这里", Color.Cyan).text)
        assertEquals("刚才", momoReplyBlocks("刚才**", true).single().text)
        assertEquals("普通文本｜保持原样", momoReplyBlocks("普通文本｜保持原样").single().text)
    }

    @Test fun longStoredTextBreaksOnlyAtNaturalBoundaries() {
        val first = "想起那个夏天".repeat(16) + "。”"
        val second = "再看一遍 👀"
        assertEquals(listOf(first, second), momoReplyBlocks(first + second).map { it.text })
        val uninterrupted = "《" + "她是谁？".repeat(42) + "》"
        assertEquals(uninterrupted, momoReplyBlocks(uninterrupted).single().text)
    }

    @Test fun chatAndSearchKeepCustomVoiceAndOfferNativeIllustrations() {
        for (watch in listOf(true, false)) {
            val system = aiInstruction(chat = watch, persona = sanitizeAiPersonaProfile("阿墨", "我偏爱安静的聊天"))
            assertTrue(system.contains("我偏爱安静的聊天"))
            assertTrue(system.contains("emoji") && system.contains("颜文字"))
            assertTrue(system.contains("### 剧情时间线") && system.contains("### 人物关系") && system.contains("### 影片对比"))
            assertFalse(system.contains("按纯文本气泡渲染"))
        }
    }
}
