package com.moying.app

import kotlin.random.Random

/** Standing-only accents. Keep this memory across turns, page transitions and short reactions.
 * Affection is a response to the viewer; it is never picked by the idle timer. */
internal class MomoIdleBeats(private val random: Random = Random.Default) {
    private var previous: MomoPetAction? = null
    private var rest = 1

    fun next(mood: MomoTimeMood, level: MomoActivityLevel, cinema: Boolean): MomoPetAction {
        if (rest > 0) {
            rest--
            return MomoPetAction.IDLE
        }
        val choices = when {
            cinema -> listOf(MomoPetAction.POPCORN, MomoPetAction.CURIOUS)
            mood == MomoTimeMood.LATE_NIGHT -> listOf(MomoPetAction.STRETCH, MomoPetAction.CURIOUS)
            mood == MomoTimeMood.MEALTIME -> listOf(MomoPetAction.POPCORN, MomoPetAction.CURIOUS, MomoPetAction.POPCORN)
            else -> listOf(MomoPetAction.CURIOUS, MomoPetAction.WAVE, MomoPetAction.STRETCH, MomoPetAction.CURIOUS)
        }
        val choice = choices.filterNot { it == previous }.random(random)
        previous = choice
        rest = when {
            cinema -> random.nextInt(1, 3)
            mood == MomoTimeMood.LATE_NIGHT -> random.nextInt(4, 8)
            level == MomoActivityLevel.LIVELY -> random.nextInt(1, 4)
            else -> random.nextInt(2, 5)
        }
        return choice
    }

    fun reacted(action: MomoPetAction) {
        previous = action
        rest = maxOf(rest, 2)
    }

    // Only the three closed-eye frames are short. Vary open-eye rests without
    // speeding up the original movement of the hair, clothes or shoulders.
    fun frameMillis(action: MomoPetAction, frame: Int): Long = when {
        action != MomoPetAction.IDLE -> action.frameDurationMs
        frame in 6..8 -> 50L
        frame == 0 || frame == 15 -> random.nextLong(165L, 420L)
        else -> action.frameDurationMs
    }
}

internal fun liftedMomoFrame(start: Int, steps: Int): Int {
    // 11 -> 0 has an abrupt horizontal swing. 10 -> 1 matches the direction of the sway.
    val count = MomoPetAction.LIFTED.frameCount - 2
    if (start == 0 && steps == 0) return 0
    return (start + steps - 1).mod(count) + 1
}
