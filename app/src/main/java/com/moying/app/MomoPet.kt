package com.moying.app

import android.content.Context
import android.content.SharedPreferences
import android.graphics.Bitmap
import android.widget.Toast
import androidx.compose.animation.core.Animatable
import androidx.compose.animation.core.spring
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.ExperimentalFoundationApi
import androidx.compose.foundation.combinedClickable
import androidx.compose.foundation.gestures.detectDragGestures
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.layout.*
import androidx.compose.runtime.*
import androidx.compose.ui.AbsoluteAlignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.FilterQuality
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.LocalWindowInfo
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.IntOffset
import androidx.compose.ui.unit.IntSize
import androidx.compose.ui.unit.dp
import kotlinx.coroutines.Job
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlin.math.roundToInt

internal class MomoPetSettings(context: Context) {
    private val prefs = context.applicationContext.getSharedPreferences("moying-pixel-pet", Context.MODE_PRIVATE)
    var visible by mutableStateOf(prefs.getBoolean("visible", true))
        private set

    fun show(value: Boolean) {
        visible = value
        prefs.edit().putBoolean("visible", value).apply()
    }

    fun initial(width: Float, height: Float) = Offset(
        if (prefs.getBoolean("right", true)) width else 0f,
        height * prefs.getFloat("height", .82f).coerceIn(0f, 1f),
    )

    fun place(right: Boolean, height: Float) {
        prefs.edit().putBoolean("right", right).putFloat("height", height.coerceIn(0f, 1f)).apply()
    }

    @Composable
    fun ObserveVisibility() {
        DisposableEffect(prefs) {
            val listener = SharedPreferences.OnSharedPreferenceChangeListener { p, key ->
                if (key == "visible") visible = p.getBoolean("visible", true)
            }
            prefs.registerOnSharedPreferenceChangeListener(listener)
            onDispose { prefs.unregisterOnSharedPreferenceChangeListener(listener) }
        }
    }
}

@Composable
internal fun rememberMomoPetSettings(): MomoPetSettings {
    val context = LocalContext.current.applicationContext
    val settings = remember(context) { MomoPetSettings(context) }
    settings.ObserveVisibility()
    return settings
}

@OptIn(ExperimentalFoundationApi::class)
@Composable
internal fun BoxScope.MomoPet(bottomInset: Dp, modifier: Modifier = Modifier, onOpen: () -> Unit) {
    val settings = rememberMomoPetSettings()
    if (!settings.visible) return
    val reduced = LocalReducedMotion.current || LocalGlassFeatures.current.lowPower
    val context = LocalContext.current
    val haptics = LocalInteractionHaptics.current
    val name = AiPersonaStore.rememberCurrent().displayName
    val side = 60.dp
    BoxWithConstraints(Modifier.fillMaxSize()
        .windowInsetsPadding(WindowInsets.safeDrawing.only(WindowInsetsSides.Horizontal + WindowInsetsSides.Top))
        .padding(start = 6.dp, top = 64.dp, end = 6.dp, bottom = bottomInset + 6.dp),
        contentAlignment = AbsoluteAlignment.TopLeft,
    ) {
        if (maxWidth < side || maxHeight < side) return@BoxWithConstraints
        val pixels = with(LocalDensity.current) { side.roundToPx() }
        val width = (constraints.maxWidth - pixels).toFloat()
        val height = (constraints.maxHeight - pixels).toFloat()
        val scope = rememberCoroutineScope()
        var position by remember(width, height) { mutableStateOf(settings.initial(width, height)) }
        var moving by remember { mutableStateOf(false) }
        var landing by remember { mutableStateOf<Job?>(null) }
        DisposableEffect(width, height, reduced) {
            onDispose { landing?.cancel() }
        }
        val right by remember(width, height) { derivedStateOf { position.x >= width * .5f } }

        fun settle() {
            moving = false
            val from = position
            val end = if (right) width else 0f
            settings.place(right, from.y / height.coerceAtLeast(1f))
            if (reduced) position = from.copy(x = end)
            else landing = scope.launch {
                Animatable(from.x).animateTo(end, spring(dampingRatio = .86f, stiffness = 390f)) {
                    position = from.copy(x = value.coerceIn(0f, width))
                }
            }
        }

        val active = LocalWindowInfo.current.isWindowFocused && !reduced
        var pose by remember { mutableStateOf(PetPose.IDLE) }
        LaunchedEffect(active, moving) {
            pose = if (moving && !reduced) PetPose.LIFTED else PetPose.IDLE
            if (!active || moving) return@LaunchedEffect
            while (true) {
                for ((frame, millis) in petCycle) {
                    pose = frame
                    delay(millis)
                }
            }
        }
        Canvas(Modifier.absoluteOffset { IntOffset(position.x.roundToInt(), position.y.roundToInt()) }
            .size(side).then(modifier)
            .semantics { contentDescription = "$name，像素桌宠" }
            .pointerInput(width, height, reduced) {
                detectDragGestures(
                    onDragStart = { landing?.cancel(); moving = true },
                    onDragCancel = { settle() },
                    onDragEnd = { settle() },
                ) { change, shift ->
                    change.consume()
                    position = Offset((position.x + shift.x).coerceIn(0f, width), (position.y + shift.y).coerceIn(0f, height))
                }
            }
            .combinedClickable(
                interactionSource = remember { MutableInteractionSource() }, indication = null, role = Role.Button,
                onClickLabel = "打开$name", onClick = { haptics.tap(); onOpen() },
                onLongClickLabel = "隐藏桌宠",
                onLongClick = {
                    haptics.hold()
                    settings.show(false)
                    Toast.makeText(context, "已隐藏桌宠，可在「墨墨与隐私」里重新开启", Toast.LENGTH_SHORT).show()
                },
            )) {
            val image = if (right) pose.rightSprite else pose.leftSprite
            drawImage(image, dstSize = IntSize(pixels, pixels), filterQuality = FilterQuality.None)
        }
    }
}

internal enum class PetPose {
    IDLE, INHALE, BLINK, GAZE, WAVE, HELLO, LIFTED;

    // Shared across panel transitions. Build each 4 KiB frame only if it is actually drawn.
    val rightSprite by lazy { sprite(false) }
    val leftSprite by lazy { sprite(true) }

    private fun sprite(mirror: Boolean) =
        Bitmap.createBitmap(petPixels(this, mirror), 32, 32, Bitmap.Config.ARGB_8888).asImageBitmap()
}

// The sprite sleeps between key poses. Only its isolated draw layer observes the frame.
private val petCycle = listOf(
    PetPose.IDLE to 1150L, PetPose.INHALE to 900L, PetPose.BLINK to 125L,
    PetPose.IDLE to 1550L, PetPose.GAZE to 1200L, PetPose.INHALE to 820L,
    PetPose.IDLE to 1500L, PetPose.BLINK to 115L, PetPose.IDLE to 1650L,
    PetPose.INHALE to 1150L, PetPose.WAVE to 205L, PetPose.HELLO to 220L,
    PetPose.WAVE to 210L, PetPose.HELLO to 205L, PetPose.INHALE to 850L,
    PetPose.GAZE to 1450L, PetPose.IDLE to 1150L, PetPose.BLINK to 120L,
)

private val petPalette = mapOf(
    '#' to 0xff181531.toInt(), 'd' to 0xff2b235b.toInt(), 'v' to 0xff5941a2.toInt(),
    'b' to 0xff7764cf.toInt(), 'l' to 0xffb6a7ff.toInt(), 's' to 0xffd7dbff.toInt(),
    'm' to 0xff66e9d8.toInt(), 'c' to 0xffa4fff2.toInt(), 'w' to 0xfffffdf7.toInt(),
    'r' to 0xffff93b9.toInt(), 'y' to 0xffffe897.toInt(), 't' to 0xff4284ba.toInt(),
    '_' to 0x47201d47,
)

internal fun petPixels(pose: PetPose, mirror: Boolean): IntArray {
    val pixels = IntArray(32 * 32)
    fun stamp(x: Int, y: Int, vararg art: String) {
        art.forEachIndexed { row, line ->
            line.forEachIndexed { col, token ->
                petPalette[token]?.let { pixels[(y + row) * 32 + x + col] = it }
            }
        }
    }

    val lifted = pose == PetPose.LIFTED
    val waving = pose == PetPose.WAVE || pose == PetPose.HELLO
    val y = if (lifted) 0 else if (pose == PetPose.INHALE || waving) 1 else 2
    stamp(6, 28, "...______________...", "____________________", "...______________...")
    stamp(8, if (lifted) 24 else 25, ".####......####.", "#bbvd#....#bvvv#", "#vvvd#....#vvvd#", ".####......####.")

    // Moonlit ink body, curled brush tip and reflected mint light.
    stamp(4, y,
        ".............#####......",
        "...........##lbbvd#.....",
        "..........#lsbbdd##.....",
        ".........#lsbvd##.......",
        ".......##lsbvvv##.......",
        ".....##lsbbvvvvvb##.....",
        "....#lsbbbbbvvvvvvb#....",
        "...#lwslbbbbbvvvvvvv#...",
        "..#lwwlbbvvvvvvvddvvv#..",
        ".#lsslbbvvvddddddddvvb#.",
        ".#sllbvdddddddddddddvv#.",
        "#lbvvdd############ddvb#",
        "#bvvdd##############ddv#",
        "#vvdd################dv#",
        "#vddd################dt#",
        "#vddd################dt#",
        "#vddd################dt#",
        "#vddd################dt#",
        ".#ddd###############dd#.",
        ".#dddd#############ddt#.",
        "..#ddddd#########dddt#..",
        "...#vddddddddddddddt#...",
        "....#bvddddddddddtt#....",
        ".....##bbbbvvvttt##.....",
        ".......##########.......",
    )
    val offset = if (pose == PetPose.GAZE) -1 else 0
    for (x in listOf(9, 18)) {
        when {
            pose == PetPose.BLINK -> stamp(x, y + 15, "cccc")
            pose == PetPose.HELLO -> stamp(x, y + 14, ".ww.", "c..c")
            else -> stamp(x + offset, y + 12, ".ww.", "wwww", "wwcw", "ccmc", ".mm.")
        }
    }
    stamp(8 + offset, y + 17, "rrr.........rrr")
    if (lifted) stamp(14, y + 17, ".rr.", ".rr.")
    else stamp(14 + offset, y + 17, "c..c", ".mm.")
    stamp(23, y + 19, "..##.", ".#bb#", "#bvv#", "#dd#.", ".##..")
    when (pose) {
        PetPose.HELLO -> stamp(1, y + 11, ".##...", "#ll#..", "#blb#.", "#bbb#.", ".#vvv#", "..#vd#", "...###")
        PetPose.WAVE, PetPose.LIFTED -> stamp(0, y + 15, ".####..", "#llbb#.", "#bbvvv#", ".#vvdd#", "..####.")
        else -> stamp(4, y + 19, ".###.", "#lbv#", "#bvv#", ".#dd#", "..##.")
    }
    if (waving || lifted) stamp(23, y, "..y..", ".ywy.", "ywwwy", ".ywy.", "..y..")
    else stamp(24, y + 1, ".y.", "ywy", ".y.")
    // Face the room on either edge without reversing the playback mark.
    if (mirror) for (i in 0..31) pixels.reverse(i * 32, (i + 1) * 32)
    stamp(8, y + 20, "......mwmm......", "tmtmtmwwwmtmtmtm", ".ttttmwwwwttttt.", ".....mwwwm......", "......mwmm......")
    // One-pixel keyline keeps the silhouette readable over dark posters without a tile.
    for (i in pixels.indices) {
        if (pixels[i] != 0 || i < 32 || i >= pixels.size - 32) continue
        if (pixels[i-32] == petPalette['#'] || pixels[i+32] == petPalette['#'] ||
            (i%32 > 0 && pixels[i-1] == petPalette['#']) || (i%32 < 31 && pixels[i+1] == petPalette['#'])
        ) pixels[i] = 0xfff6f0ff.toInt()
    }
    return pixels
}
