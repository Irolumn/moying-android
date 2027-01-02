package com.moying.app

import android.content.Context
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.gestures.awaitEachGesture
import androidx.compose.foundation.gestures.awaitFirstDown
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.runtime.*
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.shadow
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Rect
import androidx.compose.ui.input.pointer.PointerEventPass
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.layout.layout
import androidx.compose.ui.unit.dp
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import java.time.LocalDate
import kotlin.math.roundToInt

internal data class PetSchedule(val at: Long, val day: Long, val count: Int, val key: String) {
    // At most three opaque tokens for the current local day, in display order.
    fun shown(today: Long = LocalDate.now().toEpochDay()): Set<String> =
        if (today != day || key.isBlank()) emptySet() else key.split('|').toSet()

    fun permits(now: Long = System.currentTimeMillis(), today: Long = LocalDate.now().toEpochDay()) =
        (at == 0L || now - at >= 20 * 60_000L) && (today > day || today == day && count < 3)

    fun afterShowing(
        next: String,
        now: Long = System.currentTimeMillis(),
        today: Long = LocalDate.now().toEpochDay(),
    ): PetSchedule? {
        if (!permits(now, today) || next.isBlank() || next in shown(today)) return null
        return PetSchedule(now, today, if (today == day) count + 1 else 1, (shown(today) + next).joinToString("|"))
    }
}

/** Observe the existing root's input pass. Never consume a press or add a full-screen touch target. */
internal class PetInput {
    val controls = PetControls()
    val stage = MomoStageRegistry()
    var lastLines = emptyList<String>()
    var nextWalk = 0L
    var target = Rect.Zero
    var pressed by mutableStateOf(false)
    var outside by mutableIntStateOf(0)
    var lastTouchRoot by mutableStateOf<Offset?>(null)
    var lastTouchAtMs by mutableLongStateOf(0L)
    var fastScrollTick by mutableIntStateOf(0)
    var lastFastScrollAtMs: Long = 0L
    // 播放时桌宠离开组合，已问候的场次随宿主保留。
    var handledReturnTick = 0
}

internal fun Modifier.observePetInput(input: PetInput) = pointerInput(input) {
    awaitEachGesture {
        val down = awaitFirstDown(requireUnconsumed = false, pass = PointerEventPass.Initial)
        val downPos = down.position
        val outsidePet = !input.target.contains(downPos)
        if (outsidePet) {
            input.outside++
            input.lastTouchRoot = downPos
            input.lastTouchAtMs = android.os.SystemClock.uptimeMillis()
        }
        input.pressed = true
        var prevY = downPos.y
        var prevTime = down.uptimeMillis
        try {
            do {
                val event = awaitPointerEvent(PointerEventPass.Initial)
                val primary = event.changes.firstOrNull { it.pressed }
                if (primary != null && outsidePet) {
                    val dt = (primary.uptimeMillis - prevTime).coerceAtLeast(1L)
                    val dy = kotlin.math.abs(primary.position.y - prevY)
                    if (dt <= 45L && dy >= 42f && dy / dt.toFloat() >= 1.85f) {
                        val now = android.os.SystemClock.uptimeMillis()
                        if (now - input.lastFastScrollAtMs >= 1_800L) {
                            input.lastFastScrollAtMs = now
                            input.fastScrollTick++
                        }
                    }
                    prevY = primary.position.y
                    prevTime = primary.uptimeMillis
                }
            } while (event.changes.any { it.pressed })
        } finally {
            input.pressed = false
        }
    }
}

internal suspend fun choosePetTopic(
    app: Context,
    repository: MovieRepository,
    home: HomeState,
    settings: MomoPetSettings,
    previousLines: List<String>,
): PetSuggestion? {
    val schedule = settings.schedule()
    if (!schedule.permits()) return null
    val requests = if (settings.cloud && AiKeyStore(app).configured) settings.schedule("request") else null
    if (requests != null && !requests.permits()) return null
    val last = if (requests != null && requests.at > schedule.at) requests else schedule
    val revision = AiMemoryStore.manualRevision
    val memory = AiMemoryStore.readSnapshot(app)
    if (!memory.autoEnabled) return null
    // Take copies of UI-owned lists before ranking off the main thread.
    val history = repository.history.mapNotNull { item ->
        if (item.movieId.isDeviceMovieId()) null
        else repository.getMovie(item.movieId)?.let { item to it }
    }
    if (history.isEmpty()) return null
    val catalog = home.recommendationCatalog
    val feedback = RecommendationFeedbackStore.get(app).snapshot
    val topic = withContext(Dispatchers.Default) {
        petSuggestion(
            history.sortedByDescending { it.first.watchedAt }, catalog, memory.recalled, feedback,
            preferFilm = last.key.substringAfterLast('|').startsWith("chat:"),
            previous = schedule.shown() + requests?.shown().orEmpty(),
            seed = (System.currentTimeMillis() / 60_000L).toInt(),
        )
    } ?: return null
    if (revision != AiMemoryStore.manualRevision) return null
    return topic.withVoice(app, settings, memory.recalled, previousLines)
}

/** Text only. Touching the surface still scrolls or selects the underlying film. */
@Composable
internal fun PetBubble(topic: PetSuggestion, name: String, position: Offset, right: Boolean) {
    val shape = RoundedCornerShape(
        topStart = 16.dp, topEnd = 16.dp,
        bottomStart = if (right) 16.dp else 4.dp, bottomEnd = if (right) 4.dp else 16.dp,
    )
    Column(
        Modifier.layout { measurable, constraints ->
            val max = (constraints.maxWidth - 84.dp.roundToPx()).coerceIn(1, 216.dp.roundToPx())
            val bubble = measurable.measure(constraints.copy(maxWidth = max))
            layout(constraints.maxWidth, constraints.maxHeight) {
                val left = if (right) position.x + 6.dp.toPx() - bubble.width else position.x + 78.dp.toPx()
                val top = position.y + (84.dp.toPx() - bubble.height) / 2
                bubble.place(left.roundToInt().coerceIn(0, constraints.maxWidth - bubble.width),
                    top.roundToInt().coerceIn(0, constraints.maxHeight - bubble.height))
            }
        }
            .shadow(5.dp, shape)
            .background(Theme.Colors.Elevated.copy(alpha = .97f), shape)
            .border(1.dp, Theme.Colors.Border, shape)
            .padding(horizontal = 12.dp, vertical = 8.dp),
        verticalArrangement = Arrangement.spacedBy(3.dp),
    ) {
        AppText(topic.text, style = Theme.Type.Caption, color = Theme.Colors.Text, maxLines = 3)
        AppText(if (topic.movie == null) "点${name}聊聊" else "点${name}看影片详情",
            style = Theme.Type.Micro, color = Theme.Colors.Accent, maxLines = 1)
    }
}
