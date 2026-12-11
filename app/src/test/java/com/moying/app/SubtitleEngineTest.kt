package com.moying.app

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test
import java.nio.charset.Charset

class SubtitleEngineTest {

    @Test
    fun srtParser_parsesMultiLineStripsHtmlAndResolvesBinarySearchWithOffset() {
        val srt = """
            1
            00:00:01,500 --> 00:00:04,000
            <i>第一行字幕</i>
            第二行 <b>强调</b>

            2
            00:00:05.200 --> 00:00:08.000
            第二句字幕 &amp; 测试
        """.trimIndent()

        val track = SubtitleParser.parseText(srt, "movie.srt")
        assertEquals(2, track.cues.size)
        assertEquals("第一行字幕\n第二行 强调", track.activeTextAt(2_000L))
        assertNull(track.activeTextAt(4_500L))
        assertEquals("第二句字幕 & 测试", track.activeTextAt(6_000L))
        // 偏移 +1000ms 后，原本 4500ms 提前命中 5200..8000ms
        assertEquals("第二句字幕 & 测试", track.activeTextAt(4_500L, offsetMillis = 1_000L))
    }

    @Test
    fun vttParser_parsesShortAndLongTimestamps() {
        val vtt = """
            WEBVTT

            cue-1
            00:02.500 --> 00:05.000
            <c.yellow>WebVTT 短时间戳</c>

            01:00:00.000 --> 01:00:03.250
            一小时处字幕
        """.trimIndent()

        val track = SubtitleParser.parseText(vtt, "demo.vtt")
        assertEquals(2, track.cues.size)
        assertEquals("WebVTT 短时间戳", track.activeTextAt(3_000L))
        assertEquals("一小时处字幕", track.activeTextAt(3_601_000L))
    }

    @Test
    fun assParser_respectsDynamicFormatColumnsAndStripsOverrideTags() {
        val ass = """
            [Script Info]
            Title: Test

            [Events]
            Format: Layer, Start, End, Style, Text
            Dialogue: 0,0:00:10.50,0:00:14.25,Default,{\an8\fs24}上行\N下行\h留空，带逗号
        """.trimIndent()

        val track = SubtitleParser.parseText(ass, "anime.ass")
        assertEquals(1, track.cues.size)
        assertEquals(10_500L, track.cues[0].startMillis)
        assertEquals(14_250L, track.cues[0].endMillis)
        assertEquals("上行\n下行 留空，带逗号", track.activeTextAt(12_000L))
    }

    @Test
    fun decoder_fallsBackToGb18030ForChineseSubtitleFiles() {
        val gb = Charset.forName("GB18030")
        val content = "1\n00:00:01,000 --> 00:00:03,000\n中文国标编码测试\n"
        val track = SubtitleParser.parse(content.toByteArray(gb), "cn.srt")
        assertEquals("中文国标编码测试", track.activeTextAt(2_000L))
    }
}
