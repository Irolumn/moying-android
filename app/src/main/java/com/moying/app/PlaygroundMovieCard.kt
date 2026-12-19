/*
 * Copyright 2025 Kyant
 * Licensed under the Apache License, Version 2.0.
 * http://www.apache.org/licenses/LICENSE-2.0.
 * Full license: assets/licenses/Kyant-Backdrop-Apache-2.0.txt.
 *
 * Modified 2026-11-03 for Moying. Glass Playground's clear depth lens and
 * InteractiveHighlight's local press light are adapted for a movie grid.
 * Reference: Kyant0/AndroidLiquidGlass @65ab177e90e5c1d8c62e70cf7755841982da65f6.
 */
package com.moying.app

import androidx.compose.animation.core.Animatable
import androidx.compose.animation.core.FastOutSlowInEasing
import androidx.compose.animation.core.spring
import androidx.compose.animation.core.tween
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.gestures.awaitEachGesture
import androidx.compose.foundation.gestures.awaitFirstDown
import androidx.compose.runtime.withFrameNanos
import androidx.compose.ui.input.pointer.PointerEventPass
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.aspectRatio
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.SideEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.drawWithCache
import androidx.compose.ui.draw.drawWithContent
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.BlendMode
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.drawscope.scale
import androidx.compose.ui.graphics.drawscope.translate
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.graphics.layer.drawLayer
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.layout.LayoutCoordinates
import androidx.compose.ui.layout.findRootCoordinates
import androidx.compose.ui.layout.onGloballyPositioned
import androidx.compose.ui.layout.onSizeChanged
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.clearAndSetSemantics
import androidx.compose.ui.semantics.onClick
import androidx.compose.ui.semantics.onLongClick
import androidx.compose.ui.semantics.stateDescription
import androidx.compose.ui.semantics.role
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.unit.IntSize
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp

private val PosterStatusGradient = Brush.verticalGradient(
    0f to Color.Transparent,
    .45f to Color(0x78091018),
    1f to Color(0xCC091018),
)

/** 按列数与批次内局部序号计算轻量交错延迟，确保续页卡片始终按行自左向右、自上而下渐入且不超 126ms。 */
internal fun computePosterStaggerMillis(localIndex: Int, columns: Int): Long {
    val safeCols = columns.coerceAtLeast(1)
    val safeIndex = localIndex.coerceAtLeast(0)
    val maxSlots = (safeCols * 2).coerceAtMost(8)
    return (safeIndex % maxSlots) * 18L
}

/**
 * 纯净影院画框海报：画框内只留极简评分与状态，片名与年份类型置外减少遮挡；
 * 去掉右上角常驻收藏圈（已收藏仅留极克制强调色小角标），长按带蓄力上浮手感并弹 iOS 上下文菜单。
 */
@Composable
internal fun PlaygroundMovieCard(
    movie: Movie,
    loadingDeferred: Boolean,
    animateEntrance: Boolean,
    staggerIndex: Int = 0,
    columns: Int = 3,
    heroState: HeroTransitionState? = null,
    isFavorite: Boolean = false,
    watchProgress: Float? = null,
    recommendationReason: String? = null,
    onLongClick: (() -> Unit)? = null,
    modifier: Modifier = Modifier,
    onClick: () -> Unit,
) {
    val poster = movie.poster.ifBlank { movie.backdrop }
    val parentBackdrop = LocalAmbientBackdrop.current
    val lowPower = LocalGlassPerformanceMode.current
    val needsBackdropMargin = !lowPower && parentBackdrop != null && !parentBackdrop.flatSolid
    val posterBackdrop = if (lowPower) null else rememberAmbientBackdrop()
    val density = LocalDensity.current.density
    val reducedMotion = LocalReducedMotion.current
    val posterMaterial = if (lowPower) null else remember(density) {
        createNavigationGlassEffect(density, CatalogGlassStyle.OSHIN_POSTER)
    }
    val marginSample = remember(parentBackdrop, lowPower) { if (lowPower) null else PosterMarginSample() }
    SideEffect {
        if (needsBackdropMargin && !loadingDeferred) marginSample?.refresh(parentBackdrop)
    }
    val interaction = rememberGlassTouchInteraction(enabled = !loadingDeferred)
    val feedback = LocalInteractionHaptics.current
    val latestOnClick by rememberUpdatedState(onClick)
    val latestOnLongClick by rememberUpdatedState(onLongClick)
    val entrance = remember(movie.id) {
        Animatable(if (animateEntrance && !reducedMotion) Theme.Size.EmptyFraction else Theme.Size.FullFraction)
    }
    val holdCharge = remember(movie.id) { Animatable(0f) }
    var cardSize by remember { mutableStateOf(IntSize.Zero) }

    LaunchedEffect(movie.id, reducedMotion) {
        if (entrance.value < Theme.Size.FullFraction) {
            if (reducedMotion) {
                entrance.snapTo(Theme.Size.FullFraction)
            } else {
                val staggerMillis = computePosterStaggerMillis(staggerIndex, columns)
                if (staggerMillis > 0L) delay(staggerMillis)
                entrance.animateTo(Theme.Size.FullFraction, AppleMotion.snappy())
            }
        }
    }
    val hiddenByHero = heroState?.isHidingAnchor(movie.id, slot = "grid") == true

    Column(
        modifier
            .fillMaxWidth()
            .onSizeChanged { cardSize = it }
            .semantics(mergeDescendants = true) {
                role = Role.Button
                if (isFavorite || (watchProgress ?: 0f) > 0f) {
                    stateDescription = listOfNotNull(
                        "已收藏".takeIf { isFavorite },
                        watchProgress?.takeIf { it > 0f }?.let { "已看 ${(it * 100).toInt()}%" },
                    ).joinToString("，")
                }
                onClick { heroState?.selectNextSlot("grid"); latestOnClick(); true }
                if (latestOnLongClick != null) {
                    onLongClick(label = "快捷菜单") { latestOnLongClick?.invoke(); true }
                }
            }
            .pointerInput(movie.id, reducedMotion) {
                coroutineScope {
                    awaitEachGesture {
                        val down = awaitFirstDown()
                        down.consume()
                        interaction.contact(down.position)
                        val slop = viewConfiguration.touchSlop
                        // 长按位移容错保底 10dp，避免高分屏拇指微颤误取消长按上下文菜单。
                        val holdTolerance = maxOf(slop, 10.dp.toPx())
                        val holdMillis = viewConfiguration.longPressTimeoutMillis.coerceAtLeast(500L)
                        var held = false
                        var tapped = false
                        var moved = false
                        val chargeJob = if (latestOnLongClick == null || reducedMotion) null else launch {
                            delay(110L)
                            holdCharge.animateTo(
                                targetValue = 1f,
                                animationSpec = tween(durationMillis = (holdMillis - 120L).toInt().coerceAtLeast(220), easing = FastOutSlowInEasing),
                            )
                        }
                        val hold = if (latestOnLongClick == null) null else launch {
                            delay(holdMillis)
                            // 切页后首帧可能繁忙，先让本帧排队的移动事件有机会取消长按。
                            withFrameNanos { }
                            latestOnLongClick?.let { action ->
                                held = true
                                feedback.hold()
                                action()
                            }
                        }
                        try {
                            while (true) {
                                val change = awaitPointerEvent().changes.singleOrNull() ?: break
                                if (change.id != down.id || change.isConsumed) break
                                val travel = (change.position - down.position).getDistance()
                                if (!moved && travel > holdTolerance) {
                                    moved = true
                                    hold?.cancel()
                                    chargeJob?.cancel()
                                    launch { holdCharge.animateTo(0f, spring(dampingRatio = 0.85f, stiffness = 560f)) }
                                }
                                if (travel > maxOf(slop, holdTolerance)) break
                                if (!change.pressed) {
                                    change.consume()
                                    if (!held && latestOnLongClick != null && change.uptimeMillis - down.uptimeMillis >= holdMillis) {
                                        if (!moved) {
                                            feedback.hold()
                                            latestOnLongClick?.invoke()
                                        }
                                    } else tapped = !held
                                    break
                                }
                                if (awaitPointerEvent(PointerEventPass.Final).changes.any { it.isConsumed }) break
                            }
                        } finally {
                            hold?.cancel()
                            chargeJob?.cancel()
                            if (holdCharge.value > 0f) {
                                launch { holdCharge.animateTo(0f, spring(dampingRatio = 0.76f, stiffness = 520f)) }
                            }
                            if (tapped) interaction.end(ripple = true) else interaction.reset()
                        }
                        if (tapped) {
                            feedback.tap()
                            heroState?.selectNextSlot("grid")
                            latestOnClick()
                        }
                    }
                }
            }
            .graphicsLayer {
                val pressure = interaction.pressProgress.coerceIn(Theme.Size.EmptyFraction, Theme.Size.FullFraction)
                val entry = entrance.value
                val contact = interaction.touch
                val normalizedX = if (contact != null && cardSize.width > 0)
                    ((contact.x / cardSize.width - Theme.Size.CenterFraction) / Theme.Size.CenterFraction)
                        .coerceIn(-Theme.Size.FullFraction, Theme.Size.FullFraction)
                else Theme.Size.EmptyFraction
                val normalizedY = if (contact != null && cardSize.height > 0)
                    ((contact.y / cardSize.height - Theme.Size.CenterFraction) / Theme.Size.CenterFraction)
                        .coerceIn(-Theme.Size.FullFraction, Theme.Size.FullFraction)
                else Theme.Size.EmptyFraction
                val entryScale = Theme.PlaygroundGlass.EnterScale +
                    (Theme.Size.FullFraction - Theme.PlaygroundGlass.EnterScale) * entry
                // 海报卡片接入与玻璃按钮同源的 Q 弹双轴果冻形变 + 长按蓄力轻浮缩放（Peek & Pop 预期反馈）
                val jellyX = if (reducedMotion) 1f else (1f - (interaction.jellyScaleX - 1f) * 0.42f)
                val jellyY = if (reducedMotion) 1f else (1f - (interaction.jellyScaleY - 1f) * 0.62f)
                val chargeLift = if (reducedMotion) 0f else holdCharge.value * 0.045f
                scaleX = (entryScale * jellyX + chargeLift).coerceIn(0.90f, 1.08f)
                scaleY = (entryScale * jellyY + chargeLift).coerceIn(0.88f, 1.08f)
                rotationX = -normalizedY * Theme.PlaygroundGlass.TiltDegrees * pressure
                rotationY = normalizedX * Theme.PlaygroundGlass.TiltDegrees * pressure
                translationY = (Theme.Size.FullFraction - entry) * Theme.PlaygroundGlass.EnterLift.toPx()
                cameraDistance = Theme.PlaygroundGlass.CameraDistance * density
                alpha = if (hiddenByHero) 0f else entry
            },
        verticalArrangement = Arrangement.spacedBy(Theme.Space.XSmall),
    ) {
        val posterOverlay: @Composable () -> Unit = {
            Box(Modifier.fillMaxSize()) {
                Box(Modifier.matchParentSize().drawWithCache {
                    onDrawBehind {
                        val pressure = interaction.pressProgress
                        if (pressure > Theme.Size.EmptyFraction) {
                            val point = interaction.touch ?: Offset(
                                size.width * Theme.Size.CenterFraction,
                                size.height * Theme.Size.CenterFraction,
                            )
                            val contact = Offset(
                                point.x.coerceIn(Theme.Size.EmptyFraction, size.width),
                                point.y.coerceIn(Theme.Size.EmptyFraction, size.height),
                            )
                            drawRect(Theme.Colors.OnMedia.copy(alpha = Theme.PlaygroundGlass.PressWash * pressure), blendMode = BlendMode.Plus)
                            drawRect(
                                Brush.radialGradient(
                                    listOf(Theme.Colors.OnMedia.copy(alpha = Theme.PlaygroundGlass.PressSpotlight * pressure), Color.Transparent),
                                    center = contact,
                                    radius = size.minDimension * Theme.PlaygroundGlass.TouchRadius,
                                ),
                                blendMode = BlendMode.Plus,
                            )
                        }
                    }
                })
                val displayScore = remember(movie.score) { homePosterScore(movie.score) }
                // 避免大字体时评分挤到右上收藏标记。
                val compactBadges = cardSize.width / density < 92f * LocalDensity.current.fontScale
                if (displayScore.isNotBlank() && (!isFavorite || !compactBadges)) {
                    val numericScore = displayScore.toFloatOrNull() ?: 0f
                    val highScore = numericScore >= 7.5f
                    val starColor = if (highScore) Color(0xFFFFD166) else Theme.Colors.OnMedia
                    val scoreShape = RoundedCornerShape(Theme.Radius.Pill)
                    Row(
                        modifier = Modifier.align(Alignment.TopStart).padding(Theme.Space.Small)
                            .clip(scoreShape)
                            .background(Theme.PlaygroundGlass.ScoreTint)
                            .border(
                                Theme.Space.Hairline,
                                if (highScore) Color(0x66FFD166) else Color.White.copy(alpha = 0.22f),
                                scoreShape,
                            )
                            .padding(horizontal = Theme.PlaygroundGlass.ScoreHorizontal, vertical = Theme.PlaygroundGlass.ScoreVertical),
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.spacedBy(2.dp),
                    ) {
                        AppText("★", style = Theme.Type.Micro, color = starColor, maxLines = 1)
                        AppText(
                            displayScore,
                            style = Theme.Type.NumericMicro,
                            color = Theme.Colors.OnMedia,
                            maxLines = Theme.Size.SingleLine,
                        )
                    }
                }
                if (isFavorite) {
                    Box(
                        Modifier.align(Alignment.TopEnd).padding(Theme.Space.Small)
                            .size(22.dp).clip(RoundedCornerShape(Theme.Radius.Pill))
                            .background(Theme.PlaygroundGlass.ScoreTint),
                        contentAlignment = Alignment.Center,
                    ) {
                        AppIcon(Theme.IconPaths.Bookmark, Modifier.size(12.dp), tint = Theme.Colors.Accent, filled = true)
                    }
                }
                val displayStatus = remember(movie.status) { homePosterStatus(movie.status) }
                if (displayStatus.isNotBlank()) {
                    Box(
                        Modifier.align(Alignment.BottomStart).fillMaxWidth()
                            .background(PosterStatusGradient)
                            .padding(
                                start = Theme.Space.Small,
                                end = Theme.Space.Small,
                                top = Theme.Space.Large,
                                bottom = if (watchProgress != null && watchProgress > 0.01f) Theme.Space.Small + 3.dp else Theme.Space.Small,
                            ),
                    ) {
                        AppText(
                            displayStatus,
                            style = Theme.Type.Micro,
                            color = Theme.Colors.OnMedia,
                            maxLines = Theme.Size.SingleLine,
                        )
                    }
                }
                if (watchProgress != null && watchProgress > 0.01f) {
                    val clamped = watchProgress.coerceIn(0f, 1f)
                    Box(
                        Modifier.align(Alignment.BottomStart)
                            .fillMaxWidth()
                            .height(2.5.dp)
                            .background(Color.Black.copy(alpha = 0.36f)),
                    ) {
                        Box(
                            Modifier.fillMaxWidth(clamped)
                                .height(2.5.dp)
                                .background(Theme.Colors.Accent),
                        )
                    }
                }
            }
        }
        Box(
            Modifier.fillMaxWidth().aspectRatio(Theme.Size.CoverAspect)
                .heroPosterAnchor(heroState, movie.id, slot = "grid", artwork = poster, cornerRadius = Theme.PlaygroundGlass.PosterRadius)
                .clip(RoundedCornerShape(Theme.PlaygroundGlass.PosterRadius)),
        ) {
            if (lowPower || posterBackdrop == null) {
                // 流畅性能模式：跳过单卡离屏 Backdrop 录制与 OSHIN_POSTER 着色器，整屏海报墙立省 20+ 离屏图层。
                AssetImage(
                    poster,
                    movie.title,
                    Modifier.fillMaxSize().clearAndSetSemantics { },
                    alignment = HeroPosterAlignment,
                    loadingDeferred = loadingDeferred,
                    placeholder = { CinemaStandIn(movie.id) },
                )
                posterOverlay()
            } else {
                AmbientBackdropHost(
                    posterBackdrop,
                    Modifier.matchParentSize().then(
                        if (needsBackdropMargin && marginSample != null) {
                            Modifier.onGloballyPositioned { coordinates ->
                                marginSample.coordinates = coordinates
                                if (!loadingDeferred || marginSample.projection == null) marginSample.refresh(parentBackdrop)
                            }
                        } else Modifier
                    ),
                    trackPosition = false,
                    captureOnly = posterMaterial != null,
                ) {
                    Box(Modifier.fillMaxSize().drawWithContent {
                        drawRect(Theme.Colors.Background)
                        if (needsBackdropMargin) {
                            val projection = marginSample?.projection
                            if (parentBackdrop.ready && projection != null) {
                                translate(projection.origin.x, projection.origin.y) {
                                    scale(projection.scaleX, projection.scaleY, pivot = Offset.Zero) { drawLayer(parentBackdrop.layer) }
                                }
                            }
                        }
                        drawContent()
                    }) {
                        AssetImage(
                            poster,
                            movie.title,
                            Modifier.fillMaxSize().clearAndSetSemantics { }.padding(Theme.PlaygroundGlass.MaskInset)
                                .clip(RoundedCornerShape(Theme.PlaygroundGlass.PanelRadius)),
                            alignment = HeroPosterAlignment,
                            loadingDeferred = loadingDeferred,
                            placeholder = { CinemaStandIn(movie.id) },
                        )
                    }
                }
                CompositionLocalProvider(LocalAmbientBackdrop provides posterBackdrop) {
                    AmbientGlassSurface(
                        modifier = Modifier.matchParentSize(),
                        shape = RoundedCornerShape(Theme.PlaygroundGlass.PosterRadius),
                        lightResponse = false,
                        style = CatalogGlassStyle.OSHIN_POSTER,
                        posterMaterial = posterMaterial,
                        materialProgressProvider = remember(interaction) { { interaction.pressProgress } },
                    ) {
                        posterOverlay()
                    }
                }
            }
        }
        WallpaperText(
            movie.title,
            style = Theme.Type.Label.copy(lineHeight = 18.sp),
            color = Theme.Colors.Text,
            maxLines = 2,
            minLines = 2,
        )
        val subtitle = listOf(movie.year, recommendationReason?.takeIf { it.isNotBlank() } ?: movie.genres)
            .filter { it.isNotBlank() }.distinct().joinToString(" · ")
        // 统一预留一行副标题高度，避免同行三张卡片因个别缺年份/题材而底部高低错位。
        WallpaperText(
            subtitle.ifBlank { " " },
            style = Theme.Type.Micro,
            color = Theme.Colors.Muted,
            maxLines = Theme.Size.SingleLine,
            minLines = 1,
        )
    }
}

private data class PosterMarginProjection(val origin: Offset, val scaleX: Float, val scaleY: Float)

private class PosterMarginSample {
    var coordinates: LayoutCoordinates? = null
    var projection by mutableStateOf<PosterMarginProjection?>(null)
        private set

    fun refresh(backdrop: AmbientBackdrop?) {
        val target = coordinates?.takeIf { it.isAttached } ?: return
        val source = backdrop?.coordinates?.takeIf { it.isAttached } ?: return
        if (source.size.width <= 0 || source.size.height <= 0) return
        if (target.findRootCoordinates() !== source.findRootCoordinates()) return
        val origin = target.localPositionOf(source, Offset.Zero)
        val x = target.localPositionOf(source, Offset(source.size.width.toFloat(), 0f))
        val y = target.localPositionOf(source, Offset(0f, source.size.height.toFloat()))
        val next = PosterMarginProjection(origin, (x.x - origin.x) / source.size.width, (y.y - origin.y) / source.size.height)
        val prev = projection
        if (prev != null &&
            kotlin.math.abs(prev.origin.x - next.origin.x) < 0.5f &&
            kotlin.math.abs(prev.origin.y - next.origin.y) < 0.5f &&
            kotlin.math.abs(prev.scaleX - next.scaleX) < 0.001f &&
            kotlin.math.abs(prev.scaleY - next.scaleY) < 0.001f
        ) return
        projection = next
    }
}
