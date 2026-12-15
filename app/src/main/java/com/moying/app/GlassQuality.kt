package com.moying.app

import androidx.compose.runtime.Immutable
import androidx.compose.runtime.staticCompositionLocalOf

internal enum class GlassQuality(val key: String, val label: String) {
    STANDARD("standard", "标准"),
    ULTRA("ultra", "极致"),
    CUSTOM("custom", "自定义");

    companion object {
        fun restore(key: String?, lowPower: Boolean): GlassQuality =
            entries.firstOrNull { it.key == key } ?: if (lowPower) STANDARD else ULTRA
    }

    fun resolve(custom: GlassFeatures): GlassFeatures = when (this) {
        STANDARD -> GlassFeatures(lowPower = true, textLens = false, joinButtons = false)
        ULTRA -> GlassFeatures()
        CUSTOM -> custom
    }
}

@Immutable
internal data class GlassFeatures(
    val lowPower: Boolean = false,
    val textLens: Boolean = true,
    val joinButtons: Boolean = true,
    val spreadingLight: Boolean = true,
)

internal val LocalGlassFeatures = staticCompositionLocalOf { GlassFeatures() }
