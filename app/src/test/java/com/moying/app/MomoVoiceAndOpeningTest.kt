package com.moying.app

import org.junit.Assert.*
import org.junit.Test

class MomoVoiceAndOpeningTest {
    private val topic = PetSuggestion("本地开场", "原有话题", key = "chat:abc",
        recent = listOf(PetViewing("春日谜案", "悬疑", 4, 1_030_000)))

    @Test fun usesPersonaAndOnlySafeMemoriesAtCurrentProgress() {
        val memories = listOf(
            AiMemoryItem("1", AiMemoryCategory.BOND, "观众喜欢被叫作小栗子"),
            AiMemoryItem("2", AiMemoryCategory.MOVIE, "最喜欢天台戏", "春日谜案",
                sourceTitle = "春日谜案", episode = 4, position = 3000),
            AiMemoryItem("3", AiMemoryCategory.MOVIE, "不能带上结局", "春日谜案",
                sourceTitle = "春日谜案", episode = 5, position = 0),
            AiMemoryItem("4", AiMemoryCategory.NOTE, "春日谜案和生活隐私"),
            AiMemoryItem("5", AiMemoryCategory.TASTE, "悬疑片联系 18800000000"),
        )
        val request = topic.voicePrompt(AiPersonaProfile("小墨", "喜欢用轻快的短句"), memories, 0)
        assertTrue("小墨" in request.system && "轻快的短句" in request.system)
        assertTrue("第4集 17:10" in request.user && "悬疑" in request.user)
        assertTrue("小栗子" in request.user && "天台戏" in request.user)
        assertFalse("结局" in request.user || "隐私" in request.user || "188" in request.user)
        assertFalse(topic.text in request.user)
    }

    @Test fun replyContinuesTheSameInvitationWithoutChangingItsDestination() {
        val line = "小栗子，《春日谜案》里你还惦记那场天台戏吗？"
        val answer = requireNotNull(topic.spoken(line, emptyList()))
        assertEquals(line, answer.text)
        assertEquals(topic.key, answer.key)
        assertTrue(line in answer.prompt && "17:10" in answer.prompt)
        assertNull(topic.spoken("SKIP", emptyList()))
        assertSame(topic, topic.spoken(line, listOf(line)))
        assertSame(topic, topic.spoken("快来看看《随便编的片名》吧", emptyList()))
        assertSame(topic, topic.spoken("http://invalid.example/", emptyList()))
        assertSame(topic, topic.spoken("", emptyList()))
    }

    @Test fun keepEarlyInkButDoNotStretchTheExitOrCullTheFarApertureTooSoon() {
        assertEquals(40_000_000L, advanceInkClock(0L, 90_000_000L))
        assertEquals(2_290_000_000L, advanceInkClock(2_200_000_000L, 90_000_000L))
        assertEquals(INK_DURATION_NS, advanceInkClock(2_420_000_000L, 100_000_000L))
        assertTrue(inkPastViewport(300f, 11.8f, 1000f))
        assertFalse(inkPastViewport(300f, 219.8f, 1000f))
        assertTrue(inkPastViewport(1000f / 1.54f, 219.8f, 1000f))
    }
}
