package com.moying.app

import android.os.Build
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.mutableStateListOf
import androidx.compose.runtime.remember
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.drawWithCache
import androidx.compose.ui.geometry.CornerRadius
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Rect
import androidx.compose.ui.geometry.RoundRect
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.Outline
import androidx.compose.ui.layout.onGloballyPositioned
import androidx.compose.ui.layout.positionInParent
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.unit.toSize

private val phoneHeaderActions = listOf(HomePanel.SOURCES, HomePanel.APPEARANCE)
private val tabletRailHeaderActions = listOf(HomePanel.SOURCES)

/** Share only the optical layer. Each button retains its original input, semantics and panel anchor. */
@Composable
internal fun HomeGlassActions(panels: CapsulePanelState, sourceName: String, sourceStatusColor: Color? = null) {
    val useTabletRail = LocalWindowLayout.current.useTabletSideRail
    val headerActions = if (useTabletRail) tabletRailHeaderActions else phoneHeaderActions
    val features = LocalGlassFeatures.current
    val joined = headerActions.size > 1 && features.joinButtons && !LocalReducedMotion.current &&
        Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU
    val spacing = Arrangement.spacedBy(Theme.Space.XSmall)
    if (!joined) {
        Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = spacing) {
            for (action in headerActions) {
                AmbientGlassSurface(
                    Modifier.then(
                        if (!useTabletRail && action == HomePanel.SOURCES) Modifier.weight(1f, fill = false) else Modifier,
                    ).capsuleAnchor(panels, action, slot = CapsuleAnchorSlots.HomeHeader),
                    shape = RoundedCornerShape(Theme.Radius.Pill),
                    style = CatalogGlassStyle.SCROLL,
                    pressDeformation = true,
                    pressTier = JellyPressTier.FULL,
                ) { HeaderAction(action, panels, sourceName, sourceStatusColor) }
            }
        }
        return
    }

    val density = LocalDensity.current.density
    val tuning = LocalGlassTuning.current
    val bounds = remember { mutableStateListOf(Rect.Zero, Rect.Zero) }
    val touches = listOf(rememberGlassTouchInteraction(), rememberGlassTouchInteraction())
    val geometry = remember { LiquidMorphGeometry(buttonRow = true) }
    Box {
        LiquidMorphGlassSurface(
            geometry = geometry,
            modifier = Modifier.matchParentSize(),
            beforeDraw = {
                // 仅在首页顶栏自身触发的面板展开期间让出对应胶囊槽位，避免在片库或紧凑栏打开设置时误隐首页按钮。
                fun isHidden(i: Int) = panels.isHidingAnchor(headerActions[i], CapsuleAnchorSlots.HomeHeader)
                fun amount(i: Int) = if (isHidden(i)) 0f else touches[i].pressProgress.coerceIn(0f, 1f)
                fun capsule(i: Int, pressure: Float): Rect {
                    val rect = bounds[i]
                    if (isHidden(i) || rect.isEmpty) return Rect.Zero
                    return rect.inflate(pressure * 2.4f * density)
                }
                val left = amount(0)
                val right = amount(1)
                geometry.anchorLocal = capsule(0, left)
                geometry.panelLocal = capsule(1, right)
                geometry.thirdLocal = Rect.Zero
                geometry.anchorRadiusPx = geometry.anchorLocal.height * .5f
                geometry.panelRadiusPx = geometry.panelLocal.height * .5f
                geometry.overlapFilletPx = maxOf(left, right) * 16f * density
                geometry.thirdFilletPx = 0f
                geometry.active = true
            },
        )
        Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = spacing) {
            for ((i, action) in headerActions.withIndex()) {
                val touch = touches[i]
                val spot = remember { LiquidTouchSpotlight() }
                Box(
                    Modifier.then(
                        if (action == HomePanel.SOURCES) Modifier.weight(1f, fill = false) else Modifier,
                    ).onGloballyPositioned {
                        val rect = Rect(it.positionInParent(), it.size.toSize())
                        if (bounds[i] != rect) bounds[i] = rect
                    }.capsuleAnchor(panels, action, slot = CapsuleAnchorSlots.HomeHeader)
                        .observeGlassTouch(touch, cancelOnDrag = true)
                        .liquidGlassJelly(touch)
                        .drawWithCache {
                            val outline = Outline.Rounded(RoundRect(Rect(Offset.Zero, size), CornerRadius(size.height / 2f)))
                            onDrawBehind {
                                spot.draw(this, outline, touch.pressProgress, touch.touch, Theme.isDark,
                                    release = if (features.spreadingLight) touch.releaseProgress else 0f,
                                    intensity = tuning.value.highlight * 2f)
                            }
                        },
                ) {
                    CompositionLocalProvider(LocalGlassTouchInteraction provides touch) {
                        HeaderAction(action, panels, sourceName, sourceStatusColor)
                    }
                }
            }
        }
    }
}

@Composable
private fun HeaderAction(action: HomePanel, panels: CapsulePanelState, sourceName: String, sourceStatusColor: Color?) {
    val open = { panels.open(action, slot = CapsuleAnchorSlots.HomeHeader) }
    when (action) {
        HomePanel.SOURCES -> SourceCapsuleLabel(sourceName, statusColor = sourceStatusColor, onClick = open)
        HomePanel.SEARCH -> IconAction("搜索影片", Theme.IconPaths.Search, open, jelly = false)
        HomePanel.APPEARANCE -> IconAction("设置", Theme.IconPaths.Settings, open, jelly = false)
    }
}
