package com.moying.app

import androidx.compose.animation.core.Animatable
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.aspectRatio
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.remember
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.role
import androidx.compose.ui.semantics.selected
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.unit.dp

@Composable
internal fun FavoriteButton(
    isFavorite: Boolean,
    onClick: () -> Unit,
    modifier: Modifier = Modifier,
    title: String = "",
    onPoster: Boolean = false,
) {
    val shape = RoundedCornerShape(Theme.Radius.Pill)
    val action = if (isFavorite) "取消收藏" else "收藏"
    val reduced = LocalReducedMotion.current
    val popScale = remember { Animatable(1f) }
    LaunchedEffect(isFavorite) {
        if (isFavorite && !reduced) {
            popScale.snapTo(0.76f)
            popScale.animateTo(1f, AppleMotion.bouncy())
        } else {
            popScale.snapTo(1f)
        }
    }
    Box(
        modifier.size(Theme.Size.Touch).clip(shape)
            .hapticClickable(onClick = onClick)
            .semantics {
                contentDescription = action + title
                role = Role.Button
                selected = isFavorite
            }
            .graphicsLayer {
                scaleX = popScale.value
                scaleY = popScale.value
            },
        contentAlignment = Alignment.Center,
    ) {
        val tint = when {
            isFavorite -> Theme.Colors.Accent
            onPoster -> Theme.Colors.OnMedia
            else -> Theme.Colors.Text
        }
        if (onPoster) {
            Box(
                Modifier.size(30.dp).clip(shape).background(Color(0xA6101824)),
                contentAlignment = Alignment.Center,
            ) {
                AnimatedSymbolIcon(Theme.IconPaths.Bookmark, tint = tint, filled = isFavorite, iconSize = 18.dp)
            }
        } else {
            AnimatedSymbolIcon(Theme.IconPaths.Bookmark, tint = tint, filled = isFavorite)
        }
    }
}
