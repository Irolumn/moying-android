package com.moying.app

import android.os.Build
import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.animation.scaleIn
import androidx.compose.animation.scaleOut
import androidx.compose.animation.slideInVertically
import androidx.compose.animation.slideOutVertically
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxScope
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.offset
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.runtime.Composable
import androidx.compose.runtime.derivedStateOf
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.neverEqualPolicy
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.drawWithCache
import androidx.compose.ui.geometry.CornerRadius
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Rect
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.Shadow
import androidx.compose.ui.graphics.compositeOver
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.graphics.drawscope.clipRect
import androidx.compose.ui.graphics.drawscope.scale
import androidx.compose.ui.graphics.drawscope.translate
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.graphics.layer.GraphicsLayer
import androidx.compose.ui.graphics.layer.drawLayer
import androidx.compose.ui.graphics.rememberGraphicsLayer
import androidx.compose.ui.layout.LayoutCoordinates
import androidx.compose.ui.layout.onGloballyPositioned
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.LocalLayoutDirection
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.role
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.IntSize
import androidx.compose.ui.unit.LayoutDirection
import androidx.compose.ui.unit.dp
import kotlin.math.ceil

internal val MiniPlayerCapsuleHeight: Dp = 54.dp
internal val MiniPlayerDockGap: Dp = 10.dp

/** 判断是否应在底栏/侧轨上方呈现悬浮液态玻璃迷你播控胶囊。 */
internal fun shouldShowMiniPlayer(
    playerOpen: Boolean,
    fullscreen: Boolean,
    inPipMode: Boolean,
    imeVisible: Boolean,
    dismissed: Boolean,
    hasActiveSession: Boolean,
): Boolean = !playerOpen && !fullscreen && !inPipMode && !imeVisible && !dismissed && hasActiveSession

/** 计算首页/片库底部列表留白（当迷你播控胶囊浮出时自动追加安全距，确保末排海报完全滚入可视区）。 */
internal fun resolveBottomDockPaddingDp(
    showTabletRail: Boolean,
    navBarBottomDp: Float,
    navigationContentPaddingDp: Float,
    miniPlayerVisible: Boolean,
): Float {
    val base = if (showTabletRail) navBarBottomDp + 16f else navigationContentPaddingDp
    return if (miniPlayerVisible) base + MiniPlayerCapsuleHeight.value + MiniPlayerDockGap.value else base
}

/** 计算搜索栏展开后的目标纵坐标：从底部右侧搜索圆钮触发时优雅上滑至顶部安全区（避让软键盘），从顶栏触发则贴近原位。 */
internal fun resolveSearchBarTopPx(
    anchorCenterY: Float,
    barHeight: Float,
    containerHeight: Float,
    topMarginPx: Float,
): Float {
    val maxTop = (containerHeight - barHeight).coerceAtLeast(0f)
    return if (anchorCenterY > containerHeight * 0.45f) {
        topMarginPx.coerceIn(0f, maxTop)
    } else {
        (anchorCenterY - barHeight * 0.5f).coerceIn(0f, maxTop)
    }
}

/**
 * 与 `NavLiquidGlass` 同源的页面级实时液态玻璃载体（采样 `LocalPageBackdrop`，位于 `PageBackdropHost` 之外）：
 * 让底栏右侧独立圆形搜索钮与上方迷你播控胶囊同样拥有实时折射滚动海报的 3D 厚玻璃质感。
 */
@Composable
internal fun PageBackdropGlassSurface(
    modifier: Modifier = Modifier,
    cornerRadius: Dp = Theme.Radius.Pill,
    glassEnabled: Boolean = true,
    style: CatalogGlassStyle = CatalogGlassStyle.BOTTOM_TABS,
    reading: DockReading = DockReading.NONE,
    content: @Composable BoxScope.() -> Unit,
) {
    val tuningState = LocalGlassTuning.current
    val light = LocalGlassLight.current
    val lowPower = LocalGlassPerformanceMode.current
    val pageBackdrop = if (glassEnabled) LocalPageBackdrop.current else null
    val ambientBackdrop = if (glassEnabled) LocalAmbientBackdrop.current else null
    val density = LocalDensity.current
    val samplingScale = remember(tuningState, style) {
        derivedStateOf { glassSampleScale(catalogBlurRadius(style, 0f, tuningState.value)) }
    }
    val material by remember(density.density, Theme.isDark, style, reading) {
        lazy(LazyThreadSafetyMode.NONE) { createNavigationGlassEffect(density.density, style, reading) }
    }
    val blurredMaterial by remember(density.density, Theme.isDark, style, reading) {
        lazy(LazyThreadSafetyMode.NONE) { createNavigationGlassEffect(density.density * .5f, style, reading) }
    }
    val glassLayer = rememberGraphicsLayer()
    var coordinates by remember { mutableStateOf<LayoutCoordinates?>(null, neverEqualPolicy()) }
    val shape = RoundedCornerShape(cornerRadius)
    val isDark = Theme.isDark

    Box(
        modifier
            .liquidGlassShadow({ shape }) { defaultLiquidGlassShadow(style, isDark, lowPower) }
            .onGloballyPositioned { coordinates = it }
            .drawWithCache {
                val sampleRatio = samplingScale.value
                val padding = ceil(Theme.NavGlass.SamplePadding.toPx())
                val layerSize = IntSize(
                    ceil((size.width + padding * 2f) * sampleRatio).toInt().coerceAtLeast(1),
                    ceil((size.height + padding * 2f) * sampleRatio).toInt().coerceAtLeast(1),
                )
                val resolvedRadius = cornerRadius.toPx().coerceAtMost(size.minDimension * 0.5f)
                val radii = floatArrayOf(resolvedRadius, resolvedRadius, resolvedRadius, resolvedRadius)
                val outerStroke = Theme.NavGlass.OuterStroke.toPx()
                val outerRim = Brush.verticalGradient(listOf(Theme.NavGlass.TopRim, Theme.NavGlass.QuietRim, Theme.NavGlass.BottomRim))
                val drawFallbackInk = dockFallback(reading)
                var recordedLayer: GraphicsLayer? = null
                var recordedOffset = Offset.Unspecified
                var recordedScale = Size.Unspecified
                onDrawBehind {
                    val placed = coordinates?.takeIf { it.isAttached }
                    val usePage = pageBackdrop?.enabled == true && pageBackdrop.ready
                    val inputLayer = if (usePage) pageBackdrop?.pageLayer else ambientBackdrop?.takeIf { it.ready }?.layer
                    val inputBounds = if (usePage) pageBackdrop?.hostBounds else ambientBackdrop?.bounds
                    val effect = if (inputLayer != null && inputBounds != null && placed != null) {
                        if (sampleRatio == 1f) material else blurredMaterial
                    } else null
                    val tuning = tuningState.value
                    if (effect != null && inputLayer != null && inputBounds != null && placed != null) {
                        val origin = placed.localToRoot(Offset.Zero)
                        val endX = placed.localToRoot(Offset(size.width, 0f))
                        val endY = placed.localToRoot(Offset(0f, size.height))
                        val sx = ((endX.x - origin.x) / size.width.coerceAtLeast(1f)).coerceAtLeast(.01f)
                        val sy = ((endY.y - origin.y) / size.height.coerceAtLeast(1f)).coerceAtLeast(.01f)
                        val sampleRadii = if (sampleRatio == 1f) radii else FloatArray(4) { radii[it] * sampleRatio }
                        val resolvedLight = if (!lowPower && tuning.highlight > 0f) quantizeGlassLight(light.value)
                        else Offset(Theme.NavGlass.LightX, Theme.NavGlass.LightY)
                        effect.update(
                            size = size * sampleRatio,
                            padding = padding * sampleRatio,
                            capsule = Rect.Zero,
                            touch = Offset(size.width * 0.5f, size.height * 0.5f) * sampleRatio,
                            press = 0f,
                            cornerRadii = sampleRadii,
                            selectionLens = false,
                            surfaceTint = Theme.NavGlass.Tint,
                            tuning = tuning,
                            lightDirection = resolvedLight,
                        )
                        val renderEffect = effect.effect
                        if (glassLayer.renderEffect !== renderEffect) glassLayer.renderEffect = renderEffect
                        val sampleOffset = Offset(
                            padding + (inputBounds.left - origin.x) / sx,
                            padding + (inputBounds.top - origin.y) / sy,
                        ) * sampleRatio
                        val sampleScale = Size(sampleRatio / sx, sampleRatio / sy)
                        if (recordedLayer !== inputLayer || recordedOffset != sampleOffset || recordedScale != sampleScale) {
                            glassLayer.record(size = layerSize) {
                                clipRect(0f, 0f, layerSize.width.toFloat(), layerSize.height.toFloat()) {
                                    translate(sampleOffset.x, sampleOffset.y) {
                                        scale(sampleScale.width, sampleScale.height, pivot = Offset.Zero) {
                                            drawLayer(inputLayer)
                                        }
                                    }
                                }
                            }
                            recordedLayer = inputLayer
                            recordedOffset = sampleOffset
                            recordedScale = sampleScale
                        }
                        translate(-padding, -padding) {
                            scale(1f / sampleRatio, 1f / sampleRatio, pivot = Offset.Zero) { drawLayer(glassLayer) }
                        }
                    } else {
                        val fill = if (glassEnabled) Theme.NavGlass.FallbackFill.copy(alpha = tuning.translucentOpacity)
                        else Theme.NavGlass.FallbackFill
                        drawRoundRect(fill, cornerRadius = CornerRadius(resolvedRadius))
                        drawFallbackInk()
                        if (!glassEnabled || inputLayer != null || Build.VERSION.SDK_INT < Build.VERSION_CODES.TIRAMISU) {
                            drawRoundRect(
                                outerRim,
                                Offset(outerStroke / 2f, outerStroke / 2f),
                                Size(size.width - outerStroke, size.height - outerStroke),
                                CornerRadius(resolvedRadius),
                                alpha = if (glassEnabled) (tuning.highlight * 2f).coerceAtMost(1f) else 1f,
                                style = Stroke(outerStroke),
                            )
                        }
                    }
                }
            },
        content = content,
    )
}

/** iOS 26 风格底栏右侧独立悬浮液态玻璃搜索圆钮：单手拇指热区随手即搜，同步跟随滚动阻尼牵引。 */
@Composable
internal fun FloatingSearchGlassButton(
    onClick: () -> Unit,
    modifier: Modifier = Modifier,
    scrollState: ScrollNavigationState? = null,
    glassEnabled: Boolean = true,
    momoName: String? = null,
    actionWidth: androidx.compose.ui.unit.Dp = Theme.Size.NavHeight,
) {
    val pillShape = RoundedCornerShape(Theme.Radius.Dock)
    val labelStyle = dockLabelStyle()
    val orbTouch = if (momoName != null) rememberGlassTouchInteraction() else null
    PageBackdropGlassSurface(
        modifier = Modifier
            .graphicsLayer {
                translationY = scrollState?.offsetY ?: 0f
            }
            .then(modifier)
            .size(width = actionWidth, height = Theme.Size.NavHeight),
        cornerRadius = Theme.Radius.Dock,
        glassEnabled = glassEnabled,
        style = CatalogGlassStyle.BOTTOM_TABS,
        reading = DockReading.ACTION,
    ) {
        Box(
            Modifier.fillMaxSize()
                .clip(pillShape)
                .background(Theme.NavGlass.ReadingVeil)
                .then(
                    if (Theme.stylePack.usesPrintNavigation) {
                        Modifier.border(
                            1.dp,
                            Theme.Colors.Border.copy(alpha = if (Theme.isDark) .38f else .46f),
                            pillShape,
                        )
                    } else Modifier,
                )
                .then(
                    if (orbTouch != null) Modifier.momoOrbClickable(orbTouch, pillShape, onClick)
                    else Modifier.dampedJellyClickable(tier = JellyPressTier.FULL, shape = pillShape, onClick = onClick),
                )
                .semantics(mergeDescendants = true) {
                    contentDescription = if (momoName == null) "搜索影片" else "问$momoName，打开观影助手"
                    role = Role.Button
                },
            contentAlignment = Alignment.Center,
        ) {
            Column(
                horizontalAlignment = Alignment.CenterHorizontally,
                verticalArrangement = Arrangement.spacedBy(Theme.BottomTabsGlass.ContentGap, Alignment.CenterVertically),
            ) {
                Box(Modifier.size(Theme.BottomTabsGlass.IconSize), contentAlignment = Alignment.Center) {
                    if (momoName != null) MomoOrb(Modifier.size(Theme.BottomTabsGlass.IconSize), touch = orbTouch)
                    else AppIcon(Theme.IconPaths.Search, Modifier.fillMaxSize(), tint = dockInk(false))
                }
                AppText(
                    if (momoName == null) "搜索" else dockAssistantLabel(momoName, actionWidth),
                    style = labelStyle,
                    color = dockInk(false),
                    maxLines = 1,
                )
            }
        }
    }
}

/**
 * 附着于悬浮底栏上方的液态玻璃迷你播控胶囊（对标 Apple Music / Apple TV iOS 26 Mini-Player）：
 * 展示正在看/暂停中的海报、片名与集数进度，支持一键内联播停、关闭，或点击丝滑展开至沉浸播放舞台。
 */
@Composable
internal fun LiquidMiniPlayerBar(
    visible: Boolean,
    movie: Movie?,
    episodeLabel: String,
    positionMillis: Long,
    durationMillis: Long,
    playing: Boolean,
    glassEnabled: Boolean,
    reducedMotion: Boolean,
    scrollState: ScrollNavigationState? = null,
    onOpenPlayer: () -> Unit,
    onTogglePlayPause: () -> Unit,
    onDismiss: () -> Unit,
    modifier: Modifier = Modifier,
    bottomSpacing: Dp = 0.dp,
    heroState: HeroTransitionState? = null,
) {
    AnimatedVisibility(
        visible = visible && movie != null,
        modifier = modifier,
        enter = ColorOs17Motion.verticalBarEnter(reducedMotion, fromTop = false, withScale = true),
        exit = ColorOs17Motion.verticalBarExit(reducedMotion, toTop = false, withScale = true),
    ) {
        val currentMovie = movie ?: return@AnimatedVisibility
        val capsuleShape = RoundedCornerShape(Theme.Radius.Pill)
        val shadowRadius = with(LocalDensity.current) { 2.dp.toPx() }
        val shadowColor = if (Theme.isDark) Color.Black.copy(alpha = 0.72f) else Color.White.copy(alpha = 0.92f)
        val titleStyle = Theme.Type.Label.copy(
            fontWeight = FontWeight.SemiBold,
            shadow = Shadow(shadowColor, blurRadius = shadowRadius),
        )
        val subtitleStyle = Theme.Type.NumericMicro.copy(
            fontWeight = FontWeight.SemiBold,
            shadow = Shadow(shadowColor, blurRadius = shadowRadius),
        )
        val progress = if (durationMillis > 0L) {
            (positionMillis.toFloat() / durationMillis.toFloat()).coerceIn(0f, 1f)
        } else 0f
        val statusText = buildString {
            if (playing) append("正在播放 · ")
            if (episodeLabel.isNotBlank()) append(episodeLabel)
            if (positionMillis > 0L) {
                if (isNotEmpty()) append(" · ")
                append(formatTime(positionMillis))
                if (durationMillis > 0L) {
                    append(" / ")
                    append(formatTime(durationMillis))
                }
            }
        }.ifBlank { "点击继续观看" }

        PageBackdropGlassSurface(
            modifier = Modifier
                .padding(bottom = bottomSpacing)
                .widthIn(max = 420.dp)
                .fillMaxWidth()
                .height(MiniPlayerCapsuleHeight)
                .momoLedge(
                    id = "global-mini-player",
                    kind = MomoLedgeKind.MINI_PLAYER,
                    cornerRadius = Theme.Radius.Pill,
                    allowPeekBehind = false,
                    isFixed = true,
                    pageIdOverride = MOMO_PAGE_GLOBAL,
                    label = currentMovie.title,
                )
                .graphicsLayer {
                    translationY = (scrollState?.offsetY ?: 0f) * 0.75f
                },
            cornerRadius = Theme.Radius.Pill,
            glassEnabled = glassEnabled,
            style = CatalogGlassStyle.BOTTOM_TABS,
            reading = if (LocalLayoutDirection.current == LayoutDirection.Rtl) DockReading.MINI_RTL else DockReading.MINI,
        ) {
            val readabilityVeil = if (Theme.isDark) Color.Black.copy(alpha = .16f) else Color.White.copy(alpha = .20f)
            val limit = readabilityVeil.compositeOver(dockInkLimit(Theme.isDark))
            val subtitle = if (playing) Theme.Colors.Accent else Theme.Colors.Secondary
            val subtitleInk = remember(subtitle, limit) { ThemeContrast.readable(subtitle, limit, limit, limit) }
            Box(
                Modifier.fillMaxSize()
                    .clip(capsuleShape)
                    .background(readabilityVeil)
                    .hapticClickable {
                        heroState?.selectNextSlot("mini-player")
                        onOpenPlayer()
                    }
                    .semantics {
                        contentDescription = "正在播放 ${currentMovie.title}，点击展开播放器"
                        role = Role.Button
                    },
            ) {
                Row(
                    Modifier.fillMaxSize().padding(start = 9.dp, end = 8.dp),
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(10.dp),
                ) {
                    val thumbShape = RoundedCornerShape(12.dp)
                    Box(
                        Modifier.size(36.dp)
                            .heroPosterAnchor(heroState, currentMovie.id, slot = "mini-player", artwork = currentMovie.poster, cornerRadius = 12.dp)
                            .clip(thumbShape)
                            .background(Theme.Colors.PosterFallback)
                            .border(Theme.Space.Hairline, Color.White.copy(alpha = 0.24f), thumbShape),
                    ) {
                        if (currentMovie.poster.isNotBlank()) {
                            AssetImage(
                                asset = currentMovie.poster,
                                description = currentMovie.title,
                                modifier = Modifier.fillMaxSize(),
                            )
                        }
                    }
                    Column(
                        Modifier.weight(1f),
                        verticalArrangement = Arrangement.spacedBy(1.dp),
                    ) {
                        AppText(
                            currentMovie.title,
                            style = titleStyle,
                            color = Theme.Colors.Text,
                            maxLines = 1,
                        )
                        AppText(
                            statusText,
                            style = subtitleStyle,
                            color = subtitleInk,
                            maxLines = 1,
                        )
                    }
                    val playBtnShape = RoundedCornerShape(Theme.Radius.Pill)
                    Box(
                        Modifier.size(38.dp)
                            .clip(playBtnShape)
                            .background(
                                if (playing) Theme.Colors.AccentSurface.copy(alpha = if (Theme.isDark) 0.78f else 0.90f)
                                else Theme.Colors.Text.copy(alpha = if (Theme.isDark) 0.12f else 0.08f),
                            )
                            .hapticClickable(onClick = onTogglePlayPause)
                            .semantics {
                                contentDescription = if (playing) "暂停播放" else "继续播放"
                                role = Role.Button
                            },
                        contentAlignment = Alignment.Center,
                    ) {
                        AppIcon(
                            if (playing) Theme.IconPaths.Pause else Theme.IconPaths.Play,
                            Modifier.size(16.dp).offset(x = if (playing) 0.dp else 1.dp),
                            tint = if (playing) Theme.Colors.Accent else Theme.Colors.Text,
                            filled = true,
                        )
                    }
                    Box(
                        Modifier.size(34.dp)
                            .clip(playBtnShape)
                            .hapticClickable(onClick = onDismiss)
                            .semantics {
                                contentDescription = "关闭迷你播控条"
                                role = Role.Button
                            },
                        contentAlignment = Alignment.Center,
                    ) {
                        AppIcon(
                            Theme.IconPaths.Close,
                            Modifier.size(14.dp),
                            tint = Theme.Colors.Text,
                        )
                    }
                }
                if (progress > 0.005f) {
                    Box(
                        Modifier.align(Alignment.BottomCenter)
                            .fillMaxWidth()
                            .padding(horizontal = 24.dp)
                            .height(2.dp)
                            .clip(RoundedCornerShape(2.dp))
                            .background(Theme.Colors.Text.copy(alpha = 0.14f)),
                    ) {
                        Box(
                            Modifier.fillMaxWidth(progress)
                                .height(2.dp)
                                .background(Theme.Colors.Accent),
                        )
                    }
                }
            }
        }
    }
}
