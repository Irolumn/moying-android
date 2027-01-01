package com.moying.app

import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.remember
import androidx.compose.runtime.staticCompositionLocalOf
import androidx.compose.ui.Modifier
import androidx.compose.ui.composed
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Rect
import androidx.compose.ui.layout.boundsInRoot
import androidx.compose.ui.layout.onGloballyPositioned
import kotlinx.coroutines.flow.MutableStateFlow
import kotlin.math.abs

internal val LocalPetControls = staticCompositionLocalOf<PetControls?> { null }

/** Layout callbacks and placement both run on Main. Never subscribe the grid or pet
 * composition to scrolling coordinates. Only re-evaluate after positions settle. */
internal class PetControls {
    private val controls = mutableMapOf<Any, Rect>()
    val changes = MutableStateFlow(0L)
    var origin = Offset.Zero
        set(value) {
            if (field == value) return
            field = value
            changes.value++
        }

    fun update(id: Any, bounds: Rect?) {
        if (bounds == null || bounds.isEmpty) {
            if (controls.remove(id) == null) return
        } else if (controls.put(id, bounds) == bounds) return
        changes.value++
    }

    fun restingSpot(preferred: Offset, width: Float, height: Float, side: Float): Offset? {
        val visible = controls.values.map { it.translate(-origin) }
        return petRestingSpot(preferred, width, height, side, visible)
    }
}

internal fun Modifier.petObstacle(): Modifier = composed {
    val controls = LocalPetControls.current ?: return@composed Modifier
    val id = remember { Any() }
    DisposableEffect(controls, id) { onDispose { controls.update(id, null) } }
    Modifier.onGloballyPositioned { controls.update(id, it.boundsInRoot()) }
}

/** Width and height are the legal ranges of the top left of the sprite. A free
 * interval's closest point is the user's preferred height or a control edge. */
internal fun petRestingSpot(
    preferred: Offset,
    width: Float,
    height: Float,
    side: Float,
    obstacles: List<Rect>,
): Offset? {
    val gap = side / 21f
    val near = if (preferred.x >= width / 2) width else 0f
    for (x in listOf(near, width - near)) {
        val blockers = obstacles.filter { !it.isEmpty && it.left < x + side + gap && it.right > x - gap }
        val candidates = buildList {
            add(preferred.y.coerceIn(0f, height))
            for (rect in blockers) {
                add(rect.top - gap - side)
                add(rect.bottom + gap)
            }
        }
        val y = candidates.filter { top ->
            top in 0f..height && blockers.none { top > it.top - gap - side && top < it.bottom + gap }
        }.minByOrNull { abs(it - preferred.y) }
        if (y != null) return Offset(x, y)
    }
    return null
}
