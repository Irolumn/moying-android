package com.moying.app

import androidx.compose.animation.core.LinearEasing
import androidx.compose.animation.core.animateFloat
import androidx.compose.animation.core.infiniteRepeatable
import androidx.compose.animation.core.rememberInfiniteTransition
import androidx.compose.animation.core.tween
import androidx.compose.foundation.layout.Box
import androidx.compose.runtime.Composable
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.drawWithCache
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.Path
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.graphics.drawscope.rotate
import androidx.compose.ui.graphics.drawscope.scale
import androidx.compose.ui.graphics.lerp
import androidx.compose.ui.platform.LocalWindowInfo
import kotlin.math.PI
import kotlin.math.sin

/** Only the draw phase observes the clock. All brushes and paths survive each frame. */
@Composable
internal fun MomoOrb(modifier: Modifier, thinking: Boolean = false, animate: Boolean = true) {
    val accent = Theme.Colors.Accent
    val quiet = !animate || LocalReducedMotion.current || LocalGlassPerformanceMode.current ||
        !LocalWindowInfo.current.isWindowFocused
    val phase = if (quiet) null else rememberInfiniteTransition(label = "墨墨").animateFloat(
        initialValue = 0f, targetValue = 1f,
        animationSpec = infiniteRepeatable(tween(if (thinking) 2100 else 7800, easing = LinearEasing)),
        label = "流光",
    )
    Box(modifier.drawWithCache {
        val c = Offset(size.width / 2, size.height / 2)
        val r = size.minDimension * .405f
        val edge = lerp(accent, Color(0xFF281842), .32f)
        val light = lerp(accent, Color(0xFFFFD58C), .72f)
        val ink = Brush.radialGradient(listOf(lerp(light, Color.White, .40f), light, accent, edge),
            c - Offset(.48f * r, .54f * r), 1.66f * r)
        val halo = Brush.radialGradient(listOf(accent.copy(alpha = .4f), accent.copy(alpha = 0f)), c, r * 1.23f)
        val star = Path().apply {
            moveTo(c.x, c.y - r * .67f)
            quadraticTo(c.x + .08f * r, c.y - .1f * r, c.x + .58f * r, c.y)
            quadraticTo(c.x + .08f * r, c.y + .1f * r, c.x, c.y + .67f * r)
            quadraticTo(c.x - .08f * r, c.y + .1f * r, c.x - .58f * r, c.y)
            quadraticTo(c.x - .08f * r, c.y - .1f * r, c.x, c.y - .67f * r)
            close()
        }
        val line = Stroke(width = (r * .065f).coerceAtLeast(1f))
        onDrawBehind {
            val t = phase?.value ?: 0f
            val pulse = sin(t * PI * 2).toFloat()
            drawCircle(halo, r * 1.23f)
            rotate(t * 360f) { drawCircle(ink, r * .96f) }
            rotate(-25f + 12f * pulse) {
                drawOval(Color.White.copy(alpha = .54f), c - Offset(1.13f * r, .54f * r),
                    Size(2.26f * r, 1.08f * r), style = line)
                drawCircle(light, r * .145f, c + Offset(1.06f * r, -.16f * r))
            }
            scale(.96f + .09f * pulse) { drawPath(star, Color.White) }
        }
    })
}
