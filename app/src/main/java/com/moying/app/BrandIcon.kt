package com.moying.app

import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.runtime.Composable
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.ColorFilter
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.res.colorResource
import androidx.compose.ui.res.painterResource

/** 原版套装沿用启动器冰蓝标识；其他主题套装自适应主题强调色，避免品牌色与壁纸冲突。 */
@Composable
internal fun BrandIcon(modifier: Modifier = Modifier, forceOriginal: Boolean = false) {
    val shape = RoundedCornerShape(Theme.Radius.Control)
    val useOriginal = forceOriginal || Theme.stylePack == AppStylePack.ORIGINAL
    if (useOriginal) {
        Box(modifier.clip(shape).background(colorResource(R.color.launcher_background))) {
            Image(
                painterResource(R.drawable.ic_launcher_foreground),
                contentDescription = null, // The adjacent brand name already supplies its label.
                modifier = Modifier.fillMaxSize().graphicsLayer {
                    scaleX = 1.5f
                    scaleY = 1.5f
                },
            )
        }
    } else {
        Box(
            modifier.clip(shape)
                .background(Theme.Colors.AccentSurface)
                .border(Theme.Space.Hairline, Theme.Colors.Accent.copy(alpha = .32f), shape),
        ) {
            Image(
                painterResource(R.drawable.ic_launcher_monochrome),
                contentDescription = null,
                colorFilter = ColorFilter.tint(Theme.Colors.Accent),
                modifier = Modifier.fillMaxSize().graphicsLayer {
                    scaleX = 1.5f
                    scaleY = 1.5f
                },
            )
        }
    }
}
