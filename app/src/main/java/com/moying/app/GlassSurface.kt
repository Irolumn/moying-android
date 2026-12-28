package com.moying.app

import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxScope
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.drawWithCache
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Rect
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.Outline
import androidx.compose.ui.graphics.Shape
import androidx.compose.ui.graphics.drawOutline
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.graphics.drawscope.DrawScope
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.graphics.drawscope.drawIntoCanvas
import androidx.compose.ui.graphics.nativeCanvas
import androidx.compose.ui.layout.onGloballyPositioned
import androidx.compose.ui.layout.LayoutCoordinates
import androidx.compose.ui.platform.LocalDensity

/**
 * 视频区在 API 33+ 使用实时视频背景折射；文字和按钮仍以原样绘制。
 * 无视频帧、旧版系统或驱动不支持时降级为透明底与边缘高光。
 * 视频与普通面板共用导航玻璃光学；视频节点不包含任何前景控件。
 */
@Composable
fun GlassSurface(
    modifier: Modifier = Modifier,
    shape: Shape = RoundedCornerShape(Theme.Radius.Card),
    tint: Color = Theme.Glass.Fill,
    lightResponse: Boolean = true,
    style: CatalogGlassStyle = CatalogGlassStyle.DEFAULT,
    materialProgress: Float? = null,
    pressDeformation: Boolean = false,
    pressTier: JellyPressTier = JellyPressTier.FULL,
    shadow: (() -> LiquidGlassShadow?)? = null,
    innerShadow: (() -> LiquidGlassInnerShadow?)? = null,
    highlight: (() -> LiquidGlassHighlight?)? = null,
    suppressHighlight: Boolean = false,
    surfaceOverlay: (DrawScope.(Outline) -> Unit)? = null,
    contentAlignment: Alignment = Alignment.TopStart,
    content: @Composable BoxScope.() -> Unit,
) {
    val backdrop = LocalVideoBackdrop.current
    val lowPower = LocalGlassPerformanceMode.current
    if (backdrop == null) {
        val resolvedShadow = shadow ?: defaultLiquidGlassShadow(style, Theme.isDark, lowPower)?.let { s -> { s } }
        val resolvedInnerShadow = if (lowPower) null else (innerShadow ?: defaultLiquidGlassInnerShadow(style, Theme.isDark, lowPower = false)?.let { s -> { s } })
        AmbientGlassSurface(
            modifier = modifier,
            shape = shape,
            tint = tint,
            lightResponse = lightResponse,
            style = style,
            materialProgress = materialProgress,
            pressDeformation = pressDeformation,
            pressTier = pressTier,
            shadow = resolvedShadow,
            innerShadow = resolvedInnerShadow,
            highlight = if (lowPower || suppressHighlight) null else highlight,
            suppressHighlight = suppressHighlight,
            disableDefaultShadow = resolvedShadow == null,
            surfaceOverlay = surfaceOverlay,
            contentAlignment = contentAlignment,
            content = content,
        )
        return
    }
    val resolvedVideoShadow = shadow ?: defaultLiquidGlassShadow(style, isDark = true, lowPower = lowPower)?.let { s -> { s } }
    val resolvedVideoInnerShadow = if (lowPower) null else innerShadow
    // 输入面板底色；输出默认深色视频玻璃，浅色主题下仍托住恒白的播放文字。
    val videoTint = when {
        tint == Theme.Glass.Fill || tint == Theme.Colors.PlayerControls ->
            if (style == CatalogGlassStyle.SCROLL || style == CatalogGlassStyle.OSHIN_CONTROL) Theme.Glass.VideoGlassTint
            else Theme.Glass.RefractedTint
        else -> tint
    }
    // 首帧未出、封面海报覆盖舞台（开播解析/起播缓冲/切集缓冲）时，直接折射海报 GPU 图层而非黑屏 SurfaceView，保留 LocalVideoBackdrop 以维持恒白前景。
    val stageFallback = LocalVideoStageFallbackBackdrop.current
    if (stageFallback != null && stageFallback.preferOverVideo) {
        CompositionLocalProvider(LocalAmbientBackdrop provides stageFallback.backdrop) {
            AmbientGlassSurface(
                modifier = modifier,
                shape = shape,
                tint = videoTint,
                lightResponse = lightResponse,
                style = style,
                materialProgress = materialProgress,
                pressDeformation = pressDeformation,
                pressTier = pressTier,
                shadow = resolvedVideoShadow,
                innerShadow = resolvedVideoInnerShadow,
                highlight = if (lowPower || suppressHighlight) null else highlight,
                suppressHighlight = suppressHighlight,
                disableDefaultShadow = resolvedVideoShadow == null,
                surfaceOverlay = surfaceOverlay,
                contentAlignment = contentAlignment,
                content = content,
            )
        }
        return
    }
    val density = LocalDensity.current.density
    val glassTuning = LocalGlassTuning.current
    val glassLight = LocalGlassLight.current
    val refraction = remember(backdrop, density, Theme.isDark, style) { createVideoRefractionRenderer(density, style) }
    DisposableEffect(refraction) { onDispose { refraction?.dispose() } }
    var surfaceBounds by remember { mutableStateOf(Rect.Zero) }
    var coordinates by remember { mutableStateOf<LayoutCoordinates?>(null, neverEqualPolicy()) }
    val touchInteraction = rememberGlassTouchInteraction(lightResponse, tier = pressTier)
    val spread = LocalGlassFeatures.current.spreadingLight && !LocalReducedMotion.current
    val touchSpotlight = remember(lightResponse) { if (lightResponse) LiquidTouchSpotlight() else null }

    val reducedMotion = LocalReducedMotion.current
    val response = if (lightResponse) Modifier.observeGlassTouch(touchInteraction) else Modifier
    val videoSwell = if (pressTier == JellyPressTier.FULL) 1.06f else 1.0f
    val deformation = if (pressDeformation) {
        Modifier.liquidGlassJelly(touchInteraction, tier = pressTier, swellScale = videoSwell, reducedMotion = reducedMotion)
    } else Modifier
    val shadowModifier = if (resolvedVideoShadow != null) Modifier.liquidGlassShadow({ shape }, resolvedVideoShadow) else Modifier
    val innerShadowModifier = if (resolvedVideoInnerShadow != null) Modifier.liquidGlassInnerShadow({ shape }, resolvedVideoInnerShadow) else Modifier
    val useVideoExternalHighlight = !suppressHighlight && !lowPower && highlight != null
    val highlightModifier = if (useVideoExternalHighlight) Modifier.liquidGlassHighlight({ shape }, highlight!!) else Modifier
    Box(modifier.then(response).then(deformation).then(shadowModifier).onGloballyPositioned {
        coordinates = it
        surfaceBounds = Rect(it.localToRoot(Offset.Zero), Size(it.size.width.toFloat(), it.size.height.toFloat()))
    }.clip(shape).then(highlightModifier).then(innerShadowModifier).drawWithCache {
        val outline = shape.createOutline(size, layoutDirection, this)
        val cornerRadii = if (outline is Outline.Rounded) floatArrayOf(
            outline.roundRect.topLeftCornerRadius.x,
            outline.roundRect.topRightCornerRadius.x,
            outline.roundRect.bottomRightCornerRadius.x,
            outline.roundRect.bottomLeftCornerRadius.x,
        ) else floatArrayOf(0f, 0f, 0f, 0f)
        val edge = Brush.linearGradient(
            colors = listOf(Color.White.copy(alpha = 0.16f), Color.White.copy(alpha = 0.05f), Color.Black.copy(alpha = 0.20f)),
            start = Offset.Zero,
            end = Offset(size.width, size.height),
        )
        onDrawWithContent {
            val tuning = if (style.isTunable) glassTuning.value else GlassTuning.Default
            val lightDirection = if (!lowPower && !suppressHighlight && style.isTunable && tuning.highlight > 0f) quantizeGlassLight(glassLight.value)
                else Offset(Theme.NavGlass.LightX, Theme.NavGlass.LightY)
            // 在 draw 阶段观察帧状态，只重绘玻璃，不随视频帧重组前景控件。
            val frame = backdrop?.frame
            val touchProgress = (materialProgress ?: touchInteraction.pressProgress).coerceIn(0f, Theme.NavGlass.MaxPress)
            // 输入当前图层变换；输出移动/膨胀滑块下实时投影，而非拖着旧背景一起走。
            val liveBounds = coordinates?.takeIf { it.isAttached }?.let { placed ->
                val origin = placed.localToRoot(Offset.Zero)
                val endX = placed.localToRoot(Offset(placed.size.width.toFloat(), 0f))
                val endY = placed.localToRoot(Offset(0f, placed.size.height.toFloat()))
                Rect(origin, Size((endX.x - origin.x).coerceAtLeast(1f), (endY.y - origin.y).coerceAtLeast(1f)))
            } ?: surfaceBounds
            var drewRefraction = false
            if (refraction != null) drawIntoCanvas { canvas ->
                drewRefraction = refraction.draw(canvas.nativeCanvas, frame, liveBounds, size, cornerRadii, tint = videoTint,
                    touch = touchInteraction.touch ?: Offset(size.width / 2f, size.height / 2f),
                    press = touchProgress, releaseProgress = touchInteraction.releaseProgress, tuning = tuning,
                    lightDirection = lightDirection, externalHighlight = useVideoExternalHighlight || suppressHighlight)
            }
            if (!drewRefraction) {
                // 首帧采样尚未到达或旧系统降级时使用与折射着色器一致的轻盈半透磨砂底，绝不套用浅色主题的 3dp 白环描边。
                val fill = if (style.isTunable) videoTint.copy(alpha = (opticalTintAlpha(style, tuning) * .85f).coerceIn(.10f, .28f))
                    else tint.copy(alpha = (tint.alpha * .45f).coerceIn(.10f, .28f))
                drawOutline(outline, fill)
                if (!suppressHighlight) {
                    drawOutline(outline, edge, style = Stroke(Theme.Glass.Edge.toPx()))
                }
            }
            surfaceOverlay?.invoke(this, outline)
            if (touchSpotlight != null) {
                touchSpotlight.draw(this, outline, touchProgress, touchInteraction.touch, true,
                    release = if (spread) touchInteraction.releaseProgress else 0f, intensity = tuning.highlight * 2f)
            }
            // 所有材质和光线先画；最后才绘制按钮、进度与文字，防止被玻璃盖住。
            drawContent()
        }
    }, contentAlignment = contentAlignment, content = if (pressDeformation) {
        {
            androidx.compose.runtime.CompositionLocalProvider(LocalGlassTouchInteraction provides touchInteraction) {
                content()
            }
        }
    } else content)
}
