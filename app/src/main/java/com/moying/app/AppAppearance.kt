package com.moying.app

import android.app.ActivityManager
import android.content.Context
import android.content.Intent
import android.net.Uri
import androidx.compose.runtime.Composable
import androidx.compose.runtime.Stable
import androidx.compose.runtime.derivedStateOf
import androidx.compose.runtime.State
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableFloatStateOf
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue

private const val GlassFollowsTiltKey = "glass-light-follows-tilt"
private const val GlassLightAngleKey = "glass-light-angle"
private const val GlassPerformanceModeKey = "glass-performance-mode"
private const val GlassQualityKey = "glass-quality"
private const val GlassTextLensKey = "glass-text-lens"
private const val GlassJoinKey = "glass-join-buttons"
private const val GlassSpreadKey = "glass-spreading-light"
private const val DefaultGlassLightAngle = 235f
internal const val MaxGlassLightAngle = 359L

/** 临时缓存总上限预算拆解（在线播放缓存 + 海报缩略图缓存之和不超过用户所选上限）。 */
internal data class CacheBudgetAllocation(
    val totalMaxBytes: Long,
    val playbackBudgetBytes: Long,
    val posterBudgetBytes: Long,
    val posterTrimTargetBytes: Long,
)

internal object CacheLimitTuning {
    val OptionsMb = listOf(128, 256, 512, 1024, 2048)
    const val DefaultLimitMb = 256
    private const val MiB = 1024L * 1024L

    fun normalizeLimitMb(limitMb: Int): Int =
        OptionsMb.minByOrNull { kotlin.math.abs(it - limitMb) } ?: DefaultLimitMb

    fun indexForLimitMb(limitMb: Int): Int =
        OptionsMb.indexOf(normalizeLimitMb(limitMb)).coerceAtLeast(0)

    fun limitMbForIndex(index: Int): Int =
        OptionsMb[index.coerceIn(0, OptionsMb.lastIndex)]

    fun formatLimitLabel(limitMb: Int): String =
        if (limitMb >= 1024 && limitMb % 1024 == 0) "${limitMb / 1024} GB" else "$limitMb MB"

    fun allocateCacheBudget(limitMb: Int): CacheBudgetAllocation {
        val safeMb = limitMb.coerceIn(OptionsMb.first(), OptionsMb.last())
        val total = safeMb.toLong() * MiB
        val poster = (total / 4L).coerceIn(32L * MiB, 256L * MiB)
        val playback = (total - poster).coerceAtLeast(64L * MiB)
        val posterTrim = (poster * 85L) / 100L
        return CacheBudgetAllocation(
            totalMaxBytes = total,
            playbackBudgetBytes = playback,
            posterBudgetBytes = poster,
            posterTrimTargetBytes = posterTrim,
        )
    }
}

enum class AppThemeMode(val label: String) {
    DARK("深色"), LIGHT("浅色"), SYSTEM("跟随系统")
}

enum class AppBackgroundStyle(val label: String) {
    SOLID("纯色"), BLUE("雾蓝"), SAND("暖砂"), CUSTOM("自选图片"), BUILT_IN("内置壁纸")
}

enum class BuiltInWallpaper(val label: String, val asset: String) {
    INK_BAMBOO("青绿墨韵", "wallpapers/ink-bamboo.webp"),
    ABYSS_JELLY("深海浮鲸", "wallpapers/abyss-jelly.webp"),
    SAKURA_ANIME("樱漫物语", "wallpapers/sakura-anime.webp"),
    CYBER_POP("电音赛博", "wallpapers/cyber-pop.webp"),
    NEKO_STARLIGHT("星夜喵电台", "wallpapers/neko-starlight.webp"),
    GOAT_AND_WOLF("喜羊羊与灰太狼", "wallpapers/goat-and-wolf.webp"),
}

/** 可自由替换的动画进度滑块皮肤：默认跟随主题自动联动，也可在设置里任意混搭。 */
enum class SliderSkin(val label: String, val tag: String) {
    FOLLOW_THEME("跟随主题", "自动"),
    SAKURA_PINWHEEL("樱花风车", "旋转"),
    NEKO_EARS("萌喵星耳", "动感"),
    STAR_COMET("星轨彗星", "星尘"),
    CYBER_PRISM("电音棱镜", "霓虹"),
    INK_RIPPLE("墨韵涟漪", "水墨"),
    JELLY_GLOW("荧光海月", "水母"),
    FILM_REEL("电影胶盘", "胶片"),
    LIQUID_GLASS("液态玻璃", "经典"),
}

/** 全应用图标风格：在极简几何与二次元星萌之间一键切换。 */
enum class IconPack(val label: String) {
    FOLLOW_THEME("跟随主题"),
    ANIME("二次元星萌"),
    MINIMAL("极简原版"),
}

/** 首页与记录页背景轻动画氛围（全屏与减弱动画时自动释放）。 */
enum class AmbientMotif {
    NONE,
    SAKURA,
    CYBER_MOTES,
    STARLIGHT,
    CINEMA_LIGHT,
    TIME_LIGHT,
    AURORA_BUBBLES,
    SUNSET_ORBS,
    BAMBOO_LEAVES,
    DEEP_BUBBLES,
    FILM_GRAIN_LIGHT,
    AURORA_RIBBON,
}

enum class AppStylePack(val label: String, val wallpaper: BuiltInWallpaper?) {
    ORIGINAL("原版", null),
    // 保留旧枚举名兼容升级持久化：对应纯色「汽水」与「蜜桃」。
    OBSIDIAN("汽水", null),
    WARM_PAPER("蜜桃", null),
    SAKURA_ANIME("樱漫物语", BuiltInWallpaper.SAKURA_ANIME),
    CYBER_POP("电音赛博", BuiltInWallpaper.CYBER_POP),
    NEKO_STARLIGHT("星夜喵电台", BuiltInWallpaper.NEKO_STARLIGHT),
    CINEMA("影院氛围", null),
    TIME("时间主题", null),
    GOAT_AND_WOLF("喜羊羊与灰太狼", BuiltInWallpaper.GOAT_AND_WOLF),
    INK_BAMBOO("青绿墨韵", BuiltInWallpaper.INK_BAMBOO),
    ABYSS_JELLY("深海浮鲸", BuiltInWallpaper.ABYSS_JELLY),
    VINYL_FILM("黑胶胶片", null),
    PRISM_AURORA("琉璃极光", null),
    DARKROOM("暗场", null),
    JOURNAL("场刊", null),
    ADMISSION("票根", null),
    ;

    val isSignature: Boolean get() = this == DARKROOM || this == JOURNAL || this == ADMISSION
    val tracksPoster: Boolean get() = this == DARKROOM || this == CINEMA
    val modeKey: String get() = if (isSignature) "theme-mode-$name" else "theme-mode"
    val preferredMode: AppThemeMode get() = if (this == JOURNAL) AppThemeMode.LIGHT else AppThemeMode.DARK

    val wallpaperAsset: String? get() = wallpaper?.asset

    val defaultSliderSkin: SliderSkin
        get() = when (this) {
            SAKURA_ANIME -> SliderSkin.SAKURA_PINWHEEL
            CYBER_POP -> SliderSkin.CYBER_PRISM
            NEKO_STARLIGHT, GOAT_AND_WOLF -> SliderSkin.NEKO_EARS
            INK_BAMBOO -> SliderSkin.INK_RIPPLE
            ABYSS_JELLY -> SliderSkin.JELLY_GLOW
            VINYL_FILM, ADMISSION -> SliderSkin.FILM_REEL
            OBSIDIAN, CINEMA, TIME, PRISM_AURORA -> SliderSkin.STAR_COMET
            else -> SliderSkin.LIQUID_GLASS
        }

    val defaultIconPack: IconPack
        get() = when (this) {
            SAKURA_ANIME, CYBER_POP, NEKO_STARLIGHT, GOAT_AND_WOLF, ABYSS_JELLY -> IconPack.ANIME
            else -> IconPack.MINIMAL
        }

    val ambientMotif: AmbientMotif
        get() = when (this) {
            SAKURA_ANIME -> AmbientMotif.SAKURA
            CYBER_POP -> AmbientMotif.CYBER_MOTES
            NEKO_STARLIGHT -> AmbientMotif.STARLIGHT
            INK_BAMBOO -> AmbientMotif.BAMBOO_LEAVES
            ABYSS_JELLY -> AmbientMotif.DEEP_BUBBLES
            VINYL_FILM -> AmbientMotif.FILM_GRAIN_LIGHT
            PRISM_AURORA -> AmbientMotif.AURORA_RIBBON
            CINEMA -> AmbientMotif.CINEMA_LIGHT
            TIME -> AmbientMotif.TIME_LIGHT
            OBSIDIAN -> AmbientMotif.AURORA_BUBBLES
            WARM_PAPER -> AmbientMotif.SUNSET_ORBS
            else -> AmbientMotif.NONE
        }
}

/** 可热切换的播放内核：默认使用次世代 Media3 (ExoPlayer)，随时可一键回退系统原生 MediaPlayer。 */
enum class PlaybackEngine(val label: String, val subtitle: String) {
    MEDIA3("Media3", "次世代 ExoPlayer 内核 · 精准 Seek 与 HLS 强兼容（推荐）"),
    SYSTEM("系统原生", "系统 MediaPlayer 兼容回退内核"),
}

/** 离线下载并行加速档位：同时作用于 MP4 多分段（IDM 动态窃取）与 HLS 多分片流水线。 */
enum class DownloadConcurrencyMode(
    val label: String,
    val subtitle: String,
    val initialConcurrency: Int,
    val maxConcurrency: Int,
) {
    ADAPTIVE("自适应", "智能 12→16 路持久连接复用，遇限流自动阶梯降档（推荐）", 12, 16),
    FAST("极速 16路", "满载 16 路持久连接并发拉取，跑满高速宽带与稳定源站", 16, 16),
    STANDARD("标准 8路", "稳妥 8 路持久连接并发，低功耗低限流风险", 8, 8),
}

/** 输入：应用上下文；输出：播放缓存与预取的流量开关（设置页与缓存代理共用）。 */
internal object PlaybackNetworkPreferences {
    private const val FileName = "moying-playback"
    private const val WifiOnlyKey = "wifi-only-precache"
    private const val NextEpisodeKey = "next-episode-prefetch"
    private const val AutoPlayNextKey = "auto-play-next"
    private const val HoldSpeedKey = "hold-speed"
    private const val DoubleTapSeekKey = "double-tap-seek"
    private const val DoubleTapStepKey = "double-tap-step-seconds"
    private const val AutoPipOnLeaveKey = "auto-pip-on-leave"
    private const val PlaybackEngineKey = "playback-engine"
    private const val DownloadConcurrencyKey = "download-concurrency"
    private const val MultiStreamBufferKey = "multi-stream-buffer"
    private const val CacheLimitMbKey = "temp-cache-limit-mb"
    private const val AutoSwitchSourceKey = "auto-switch-source"
    private const val SeriesNotifyKey = "series-system-notify"

    /** 默认仅 Wi-Fi 预缓存，移动数据下只按播放进度缓存当前集。 */
    fun read(context: Context): Boolean =
        context.getSharedPreferences(FileName, Context.MODE_PRIVATE).getBoolean(WifiOnlyKey, true)

    fun write(context: Context, value: Boolean) {
        context.getSharedPreferences(FileName, Context.MODE_PRIVATE).edit().putBoolean(WifiOnlyKey, value).apply()
    }

    /** 下一集预取需要用户显式开启，默认关闭。 */
    fun readNextEpisode(context: Context): Boolean =
        context.getSharedPreferences(FileName, Context.MODE_PRIVATE).getBoolean(NextEpisodeKey, false)

    fun writeNextEpisode(context: Context, value: Boolean) {
        context.getSharedPreferences(FileName, Context.MODE_PRIVATE).edit().putBoolean(NextEpisodeKey, value).apply()
    }

    fun readAutoPlayNext(context: Context): Boolean =
        context.getSharedPreferences(FileName, Context.MODE_PRIVATE).getBoolean(AutoPlayNextKey, true)

    fun writeAutoPlayNext(context: Context, value: Boolean) {
        context.getSharedPreferences(FileName, Context.MODE_PRIVATE).edit().putBoolean(AutoPlayNextKey, value).apply()
    }

    fun readHoldSpeed(context: Context): Float =
        context.getSharedPreferences(FileName, Context.MODE_PRIVATE).getFloat(HoldSpeedKey, Playback.HoldSpeed)
            .takeIf { it in Playback.HoldSpeedOptions } ?: Playback.HoldSpeed

    fun writeHoldSpeed(context: Context, value: Float) {
        val safe = value.takeIf { it in Playback.HoldSpeedOptions } ?: Playback.HoldSpeed
        context.getSharedPreferences(FileName, Context.MODE_PRIVATE).edit().putFloat(HoldSpeedKey, safe).apply()
    }

    fun readDoubleTapStep(context: Context): Int = PlayerSeekPolicy.normalize(
        context.getSharedPreferences(FileName, Context.MODE_PRIVATE).getInt(DoubleTapStepKey, 10)
    )

    fun writeDoubleTapStep(context: Context, value: Int) {
        context.getSharedPreferences(FileName, Context.MODE_PRIVATE).edit()
            .putInt(DoubleTapStepKey, PlayerSeekPolicy.normalize(value)).apply()
    }

    fun readDoubleTapSeek(context: Context): Boolean =
        context.getSharedPreferences(FileName, Context.MODE_PRIVATE).getBoolean(DoubleTapSeekKey, true)

    fun writeDoubleTapSeek(context: Context, value: Boolean) {
        context.getSharedPreferences(FileName, Context.MODE_PRIVATE).edit().putBoolean(DoubleTapSeekKey, value).apply()
    }

    /** 切回桌面自动小窗默认关闭，由用户按需在设置中手动开启。 */
    fun readAutoPipOnLeave(context: Context): Boolean =
        context.getSharedPreferences(FileName, Context.MODE_PRIVATE).getBoolean(AutoPipOnLeaveKey, false)

    fun writeAutoPipOnLeave(context: Context, value: Boolean) {
        context.getSharedPreferences(FileName, Context.MODE_PRIVATE).edit().putBoolean(AutoPipOnLeaveKey, value).apply()
    }

    /** 默认启用 Media3 内核；老版本升级或用户手动切换时均可无缝读写。 */
    fun readPlaybackEngine(context: Context): PlaybackEngine {
        val raw = context.getSharedPreferences(FileName, Context.MODE_PRIVATE).getString(PlaybackEngineKey, null)
        return PlaybackEngine.entries.firstOrNull { it.name == raw } ?: PlaybackEngine.MEDIA3
    }

    fun writePlaybackEngine(context: Context, engine: PlaybackEngine) {
        context.getSharedPreferences(FileName, Context.MODE_PRIVATE).edit().putString(PlaybackEngineKey, engine.name).apply()
    }

    fun readDownloadConcurrency(context: Context): DownloadConcurrencyMode {
        val raw = context.getSharedPreferences(FileName, Context.MODE_PRIVATE).getString(DownloadConcurrencyKey, null)
        return DownloadConcurrencyMode.entries.firstOrNull { it.name == raw } ?: DownloadConcurrencyMode.ADAPTIVE
    }

    fun writeDownloadConcurrency(context: Context, mode: DownloadConcurrencyMode) {
        context.getSharedPreferences(FileName, Context.MODE_PRIVATE).edit().putString(DownloadConcurrencyKey, mode.name).apply()
    }

    /** 在线播放多路并行缓冲：默认开启，Wi-Fi 下并发预缓冲多片 HLS / MP4 分块以减少卡顿。 */
    fun readMultiStreamBuffer(context: Context): Boolean =
        context.getSharedPreferences(FileName, Context.MODE_PRIVATE).getBoolean(MultiStreamBufferKey, true)

    fun writeMultiStreamBuffer(context: Context, enabled: Boolean) {
        context.getSharedPreferences(FileName, Context.MODE_PRIVATE).edit().putBoolean(MultiStreamBufferKey, enabled).apply()
    }

    /** 临时缓存总上限（MB），默认 256 MB，超额时自动淘汰最旧缓存。 */
    fun readCacheLimitMb(context: Context): Int {
        val raw = context.getSharedPreferences(FileName, Context.MODE_PRIVATE)
            .getInt(CacheLimitMbKey, CacheLimitTuning.DefaultLimitMb)
        return CacheLimitTuning.normalizeLimitMb(raw)
    }

    fun writeCacheLimitMb(context: Context, limitMb: Int) {
        val safe = CacheLimitTuning.normalizeLimitMb(limitMb)
        context.getSharedPreferences(FileName, Context.MODE_PRIVATE).edit().putInt(CacheLimitMbKey, safe).apply()
    }

    /** 播放持续卡顿或线路失效时自动切换可用源并恢复进度（默认开启）。 */
    fun readAutoSwitchSource(context: Context): Boolean =
        context.getSharedPreferences(FileName, Context.MODE_PRIVATE).getBoolean(AutoSwitchSourceKey, true)

    fun writeAutoSwitchSource(context: Context, enabled: Boolean) {
        context.getSharedPreferences(FileName, Context.MODE_PRIVATE).edit().putBoolean(AutoSwitchSourceKey, enabled).apply()
    }

    /** 收藏追剧更新时推送系统本地通知（默认开启，Android 13+ 需授权通知权限）。 */
    fun readSeriesNotify(context: Context): Boolean =
        context.getSharedPreferences(FileName, Context.MODE_PRIVATE).getBoolean(SeriesNotifyKey, true)

    fun writeSeriesNotify(context: Context, enabled: Boolean) {
        context.getSharedPreferences(FileName, Context.MODE_PRIVATE).edit().putBoolean(SeriesNotifyKey, enabled).apply()
    }
}

/** 输入：应用上下文；输出：同一页面树共用、重启后恢复的外观状态。 */
@Composable
fun rememberAppAppearance(context: Context): AppAppearanceState =
    remember(context.applicationContext) { AppAppearanceState(context.applicationContext) }

@Stable
class AppAppearanceState internal constructor(private val context: Context) {
    private val preferences = context.getSharedPreferences("moying-appearance", Context.MODE_PRIVATE)
    var cinemaHome by mutableStateOf(preferences.getBoolean("cinema-home", true))
        private set
    var checkFavorites by mutableStateOf(preferences.getBoolean("check-favorites", true))
        private set
    fun chooseFavoriteChecks(enabled: Boolean) {
        checkFavorites = enabled
        preferences.edit().putBoolean("check-favorites", enabled).apply()
    }

    fun chooseCinemaHome(enabled: Boolean) {
        cinemaHome = enabled
        preferences.edit().putBoolean("cinema-home", enabled).apply()
    }
    private val tuning = mutableStateOf(readGlassTuning("glass"))
    private var selectedGlassFollowsTilt by mutableStateOf(preferences.getBoolean(GlassFollowsTiltKey, false))
    val glassFollowsTilt: Boolean get() = selectedGlassFollowsTilt
    private var selectedGlassLightAngle by mutableFloatStateOf(
        preferences.getFloat(GlassLightAngleKey, DefaultGlassLightAngle)
            .takeIf { it.isFinite() }?.coerceIn(0f, MaxGlassLightAngle.toFloat()) ?: DefaultGlassLightAngle,
    )
    val glassLightAngle: Float get() = selectedGlassLightAngle
    private val glassOverrides = GlassArea.entries.associateWith { area ->
        val prefix = glassPreferencePrefix(area)
        mutableStateOf(if (preferences.getBoolean("$prefix-custom", false)) readGlassTuning(prefix) else null)
    }
    private val effectiveGlassTuning = glassOverrides.mapValues { (area, override) ->
        derivedStateOf { override.value ?: area.inheritedTuning(tuning.value) }
    }
    internal val glassTuningState: State<GlassTuning> get() = tuning

    internal fun glassTuningState(area: GlassArea?): State<GlassTuning> =
        if (area == null) tuning else effectiveGlassTuning.getValue(area)

    internal fun hasGlassOverride(area: GlassArea): Boolean = glassOverrides.getValue(area).value != null

    private fun glassPreferencePrefix(area: GlassArea) = "glass-area-" + area.preferenceKey

    private fun readGlassLevel(key: String, default: Float): Float =
        preferences.getFloat(key, default).takeIf { it.isFinite() }?.coerceIn(0f, 1f) ?: default

    private fun readGlassTuning(prefix: String): GlassTuning = GlassTuning(
        transparency = readGlassLevel("$prefix-transparency", GlassTuning.Default.transparency),
        blur = readGlassLevel("$prefix-blur", GlassTuning.Default.blur),
        refraction = readGlassLevel("$prefix-refraction", GlassTuning.Default.refraction),
        highlight = readGlassLevel("$prefix-highlight", GlassTuning.Default.highlight),
        saturation = readGlassLevel("$prefix-saturation", GlassTuning.Default.saturation),
    )

    internal fun setGlassTuning(value: GlassTuning, area: GlassArea? = null) {
        val state = if (area == null) null else glassOverrides.getValue(area)
        if (area == null) {
            if (tuning.value == value) return
            tuning.value = value
        } else {
            if (state?.value == value) return
            state?.value = value
        }
        val prefix = if (area == null) "glass" else glassPreferencePrefix(area)
        val editor = preferences.edit()
        if (area != null) editor.putBoolean("$prefix-custom", true)
        editor.putFloat("$prefix-transparency", value.transparency)
            .putFloat("$prefix-blur", value.blur)
            .putFloat("$prefix-refraction", value.refraction)
            .putFloat("$prefix-highlight", value.highlight)
            .putFloat("$prefix-saturation", value.saturation)
            .apply()
    }

    internal fun followGlobalGlass(area: GlassArea) {
        val state = glassOverrides.getValue(area)
        if (state.value == null) return
        state.value = null
        val prefix = glassPreferencePrefix(area)
        preferences.edit().remove("$prefix-custom")
            .remove("$prefix-transparency").remove("$prefix-blur").remove("$prefix-refraction")
            .remove("$prefix-highlight").remove("$prefix-saturation").apply()
    }

    internal fun clearGlassOverrides() = GlassArea.entries.forEach(::followGlobalGlass)

    fun setGlassFollowsTilt(enabled: Boolean) {
        if (selectedGlassFollowsTilt == enabled) return
        selectedGlassFollowsTilt = enabled
        preferences.edit().putBoolean(GlassFollowsTiltKey, enabled).apply()
    }

    fun setGlassLightAngle(angle: Float) {
        if (!angle.isFinite()) return
        val bounded = angle.coerceIn(0f, MaxGlassLightAngle.toFloat())
        if (selectedGlassLightAngle == bounded) return
        selectedGlassLightAngle = bounded
        preferences.edit().putFloat(GlassLightAngleKey, bounded).apply()
    }

    internal fun resetGlobalGlassTuning() {
        setGlassTuning(GlassTuning.Default)
        setGlassFollowsTilt(false)
        setGlassLightAngle(DefaultGlassLightAngle)
    }

    internal fun resetAllGlassTuning() {
        resetGlobalGlassTuning()
        clearGlassOverrides()
    }

    private fun readPack(initial: Boolean): AppStylePack {
        val saved = runCatching { preferences.getString("style-pack", null) }.getOrNull()
        AppStylePack.entries.firstOrNull { it.name == saved }?.let { return it }
        // Old installations often never touched the original pack. Never reinterpret that as an opt-in.
        if (initial && preferences.all.isEmpty() && runCatching {
                val info = context.packageManager.getPackageInfo(context.packageName, 0)
                info.firstInstallTime == info.lastUpdateTime
            }.getOrDefault(false)
        ) {
            preferences.edit().putString("style-pack", AppStylePack.DARKROOM.name).apply()
            return AppStylePack.DARKROOM
        }
        return AppStylePack.ORIGINAL
    }

    private fun readMode(pack: AppStylePack): AppThemeMode {
        val saved = runCatching { preferences.getString(pack.modeKey, null) }.getOrNull()
        return AppThemeMode.entries.firstOrNull { it.name == saved } ?: pack.preferredMode
    }

    private var selectedStylePack by mutableStateOf(readPack(initial = true))
    private var selectedThemeMode by mutableStateOf(readMode(selectedStylePack))
    val themeMode: AppThemeMode get() = selectedThemeMode
    val stylePack: AppStylePack get() = selectedStylePack
    private var selectedSliderSkin by mutableStateOf(runCatching {
        SliderSkin.valueOf(preferences.getString("slider-skin", null).orEmpty())
    }.getOrDefault(SliderSkin.FOLLOW_THEME))
    val sliderSkin: SliderSkin get() = selectedSliderSkin
    val effectiveSliderSkin: SliderSkin
        get() = if (selectedSliderSkin == SliderSkin.FOLLOW_THEME) selectedStylePack.defaultSliderSkin else selectedSliderSkin
    private var selectedIconPack by mutableStateOf(runCatching {
        IconPack.valueOf(preferences.getString("icon-pack", null).orEmpty())
    }.getOrDefault(IconPack.FOLLOW_THEME))
    val iconPack: IconPack get() = selectedIconPack
    val effectiveIconPack: IconPack
        get() = if (selectedIconPack == IconPack.FOLLOW_THEME) selectedStylePack.defaultIconPack else selectedIconPack
    private var selectedNavigationGlassEnabled by mutableStateOf(preferences.getBoolean("navigation-glass-enabled", true))
    val navigationGlassEnabled: Boolean get() = selectedNavigationGlassEnabled
    private val defaultLowPowerGlass = runCatching {
        (context.getSystemService(Context.ACTIVITY_SERVICE) as? ActivityManager)?.isLowRamDevice == true
    }.getOrDefault(false)
    private fun readCustomGlass() = GlassFeatures(
        lowPower = preferences.getBoolean(GlassPerformanceModeKey, defaultLowPowerGlass),
        textLens = preferences.getBoolean(GlassTextLensKey, true),
        joinButtons = preferences.getBoolean(GlassJoinKey, true),
        spreadingLight = preferences.getBoolean(GlassSpreadKey, true),
    )
    internal var customGlass by mutableStateOf(readCustomGlass())
        private set
    internal var glassQuality by mutableStateOf(GlassQuality.restore(
        preferences.getString(GlassQualityKey, null), customGlass.lowPower,
    ))
        private set
    internal val glassFeatures get() = glassQuality.resolve(customGlass)
    var customImageUri by mutableStateOf(preferences.getString("background-image", "").orEmpty())
        private set
    private var selectedBackground by mutableStateOf(readBackground())
    val background: AppBackgroundStyle get() = selectedBackground
    private var selectedWallpaper by mutableStateOf(runCatching {
        BuiltInWallpaper.valueOf(preferences.getString("built-in-wallpaper", null).orEmpty())
    }.getOrDefault(BuiltInWallpaper.SAKURA_ANIME))
    val builtInWallpaper: BuiltInWallpaper? get() = selectedWallpaper.takeIf { background == AppBackgroundStyle.BUILT_IN }
    private var selectedWifiOnlyPrecache by mutableStateOf(PlaybackNetworkPreferences.read(context))
    val wifiOnlyPrecache: Boolean get() = selectedWifiOnlyPrecache
    private var selectedNextEpisodePrefetch by mutableStateOf(PlaybackNetworkPreferences.readNextEpisode(context))
    val nextEpisodePrefetch: Boolean get() = selectedNextEpisodePrefetch
    private var selectedAutoPlayNext by mutableStateOf(PlaybackNetworkPreferences.readAutoPlayNext(context))
    val autoPlayNext: Boolean get() = selectedAutoPlayNext
    private var selectedHoldSpeed by mutableFloatStateOf(PlaybackNetworkPreferences.readHoldSpeed(context))
    val holdSpeed: Float get() = selectedHoldSpeed
    private var selectedDoubleTapSeek by mutableStateOf(PlaybackNetworkPreferences.readDoubleTapSeek(context))
    val doubleTapSeekEnabled: Boolean get() = selectedDoubleTapSeek
    private var selectedDoubleTapStep by mutableStateOf(PlaybackNetworkPreferences.readDoubleTapStep(context))
    val doubleTapStepSeconds: Int get() = selectedDoubleTapStep

    fun setDoubleTapStep(seconds: Int) {
        selectedDoubleTapStep = PlayerSeekPolicy.normalize(seconds)
        PlaybackNetworkPreferences.writeDoubleTapStep(context, selectedDoubleTapStep)
    }
    private var selectedAutoPipOnLeave by mutableStateOf(PlaybackNetworkPreferences.readAutoPipOnLeave(context))
    val autoPipOnLeave: Boolean get() = selectedAutoPipOnLeave
    private var selectedPlaybackEngine by mutableStateOf(PlaybackNetworkPreferences.readPlaybackEngine(context))
    val playbackEngine: PlaybackEngine get() = selectedPlaybackEngine
    private var selectedDownloadConcurrency by mutableStateOf(PlaybackNetworkPreferences.readDownloadConcurrency(context))
    val downloadConcurrency: DownloadConcurrencyMode get() = selectedDownloadConcurrency
    private var selectedMultiStreamBuffer by mutableStateOf(PlaybackNetworkPreferences.readMultiStreamBuffer(context))
    val multiStreamBuffer: Boolean get() = selectedMultiStreamBuffer
    private var selectedCacheLimitMb by mutableIntStateOf(PlaybackNetworkPreferences.readCacheLimitMb(context))
    val cacheLimitMb: Int get() = selectedCacheLimitMb
    private var selectedAutoSwitchSource by mutableStateOf(PlaybackNetworkPreferences.readAutoSwitchSource(context))
    val autoSwitchSource: Boolean get() = selectedAutoSwitchSource
    private var selectedSeriesNotify by mutableStateOf(PlaybackNetworkPreferences.readSeriesNotify(context))
    val seriesNotify: Boolean get() = selectedSeriesNotify
    private var selectedWallpaperSoftness by mutableFloatStateOf(
        preferences.getFloat("wallpaper-softness", 0f).takeIf { it.isFinite() }?.coerceIn(0f, 1f) ?: 0f,
    )
    val wallpaperSoftness: Float get() = selectedWallpaperSoftness

    private fun readBackground(): AppBackgroundStyle {
        val saved = runCatching { preferences.getString("background-style", null) }.getOrNull()
        if (saved == "DESKTOP") {
            preferences.edit().putString("background-style", AppBackgroundStyle.SOLID.name).apply()
        }
        return AppBackgroundStyle.entries.firstOrNull { it.name == saved } ?: AppBackgroundStyle.SOLID
    }

    /** 输入：是否仅 Wi-Fi 预缓存；输出：立即更新 UI 并持久化，播放链路下一轮采样即生效。 */
    fun setWifiOnlyPrecache(enabled: Boolean) {
        selectedWifiOnlyPrecache = enabled
        PlaybackNetworkPreferences.write(context, enabled)
    }

    /** 输入：是否预取下一集；输出：立即更新 UI 并持久化，缓存代理下一轮采样即生效。 */
    fun setNextEpisodePrefetch(enabled: Boolean) {
        selectedNextEpisodePrefetch = enabled
        PlaybackNetworkPreferences.writeNextEpisode(context, enabled)
    }

    fun setAutoPlayNext(enabled: Boolean) {
        selectedAutoPlayNext = enabled
        PlaybackNetworkPreferences.writeAutoPlayNext(context, enabled)
    }

    fun setHoldSpeed(speed: Float) {
        val safe = speed.takeIf { it in Playback.HoldSpeedOptions } ?: Playback.HoldSpeed
        selectedHoldSpeed = safe
        PlaybackNetworkPreferences.writeHoldSpeed(context, safe)
    }

    fun setDoubleTapSeekEnabled(enabled: Boolean) {
        selectedDoubleTapSeek = enabled
        PlaybackNetworkPreferences.writeDoubleTapSeek(context, enabled)
    }

    fun setAutoPipOnLeave(enabled: Boolean) {
        selectedAutoPipOnLeave = enabled
        PlaybackNetworkPreferences.writeAutoPipOnLeave(context, enabled)
    }

    fun setPlaybackEngine(engine: PlaybackEngine) {
        if (selectedPlaybackEngine == engine) return
        selectedPlaybackEngine = engine
        PlaybackNetworkPreferences.writePlaybackEngine(context, engine)
    }

    fun setDownloadConcurrency(mode: DownloadConcurrencyMode) {
        if (selectedDownloadConcurrency == mode) return
        selectedDownloadConcurrency = mode
        PlaybackNetworkPreferences.writeDownloadConcurrency(context, mode)
    }

    fun setMultiStreamBuffer(enabled: Boolean) {
        if (selectedMultiStreamBuffer == enabled) return
        selectedMultiStreamBuffer = enabled
        PlaybackNetworkPreferences.writeMultiStreamBuffer(context, enabled)
    }

    fun setCacheLimitMb(limitMb: Int) {
        val safe = CacheLimitTuning.normalizeLimitMb(limitMb)
        if (selectedCacheLimitMb == safe) return
        selectedCacheLimitMb = safe
        PlaybackNetworkPreferences.writeCacheLimitMb(context, safe)
    }

    fun setAutoSwitchSource(enabled: Boolean) {
        selectedAutoSwitchSource = enabled
        PlaybackNetworkPreferences.writeAutoSwitchSource(context, enabled)
    }

    fun setSeriesNotify(enabled: Boolean) {
        selectedSeriesNotify = enabled
        PlaybackNetworkPreferences.writeSeriesNotify(context, enabled)
    }

    internal fun chooseGlassQuality(value: GlassQuality) {
        glassQuality = value
        preferences.edit().putString(GlassQualityKey, value.key).apply()
    }

    internal fun saveCustomGlass(value: GlassFeatures) {
        customGlass = value
        preferences.edit().putBoolean(GlassPerformanceModeKey, value.lowPower)
            .putBoolean(GlassTextLensKey, value.textLens)
            .putBoolean(GlassJoinKey, value.joinButtons)
            .putBoolean(GlassSpreadKey, value.spreadingLight).apply()
    }

    fun setWallpaperSoftness(value: Float) {
        if (!value.isFinite()) return
        val bounded = value.coerceIn(0f, 1f)
        if (selectedWallpaperSoftness == bounded) return
        selectedWallpaperSoftness = bounded
        preferences.edit().putFloat("wallpaper-softness", bounded).apply()
    }

    /** 输入：深浅/系统选项；输出：立即更新 UI 并异步保存偏好。 */
    fun setThemeMode(mode: AppThemeMode) {
        selectedThemeMode = mode
        preferences.edit().putString(stylePack.modeKey, mode.name).apply()
    }

    internal fun resetStylePack() {
        val editor = preferences.edit().remove("theme-mode")
        AppStylePack.entries.filter { it.isSignature }.forEach { editor.remove(it.modeKey) }
        editor.apply()
        setStylePack(AppStylePack.DARKROOM)
    }

    fun setStylePack(pack: AppStylePack) {
        selectedStylePack = pack
        selectedThemeMode = readMode(pack)
        val wallpaper = pack.wallpaper
        val editor = preferences.edit().putString("style-pack", pack.name)
        if (wallpaper != null) {
            selectedWallpaper = wallpaper
            selectedBackground = AppBackgroundStyle.BUILT_IN
            editor.putString("built-in-wallpaper", wallpaper.name)
        } else if (background == AppBackgroundStyle.BUILT_IN) {
            selectedBackground = AppBackgroundStyle.SOLID
        }
        editor.putString("background-style", background.name).apply()
    }

    fun setBuiltInWallpaper(wallpaper: BuiltInWallpaper) {
        selectedWallpaper = wallpaper
        selectedBackground = AppBackgroundStyle.BUILT_IN
        preferences.edit().putString("built-in-wallpaper", wallpaper.name)
            .putString("background-style", background.name).apply()
    }

    fun setSliderSkin(skin: SliderSkin) {
        if (selectedSliderSkin == skin) return
        selectedSliderSkin = skin
        preferences.edit().putString("slider-skin", skin.name).apply()
    }

    fun setIconPack(pack: IconPack) {
        if (selectedIconPack == pack) return
        selectedIconPack = pack
        preferences.edit().putString("icon-pack", pack.name).apply()
    }

    fun setNavigationGlassEnabled(enabled: Boolean) {
        selectedNavigationGlassEnabled = enabled
        preferences.edit().putBoolean("navigation-glass-enabled", enabled).apply()
    }

    /** 输入：背景选项；输出：切换现有背景；未选择图片时保持纯色。 */
    fun setBackground(style: AppBackgroundStyle) {
        selectedBackground = if (style == AppBackgroundStyle.CUSTOM && customImageUri.isBlank()) AppBackgroundStyle.SOLID else style
        preferences.edit().putString("background-style", background.name).apply()
    }

    /** 输入：系统文档选择器返回的 URI；输出：保存读权限、设置图片并自动选中自定义背景。 */
    fun setCustomImage(uri: String) {
        if (uri.isBlank()) return
        runCatching {
            context.contentResolver.takePersistableUriPermission(Uri.parse(uri), Intent.FLAG_GRANT_READ_URI_PERMISSION)
        }
        customImageUri = uri
        selectedBackground = AppBackgroundStyle.CUSTOM
        preferences.edit()
            .putString("background-image", uri)
            .putString("background-style", background.name)
            .apply()
    }

    fun setCustomImage(uri: Uri) = setCustomImage(uri.toString())

    /** 输入：无；输出：清除已选图片，当前使用图片时回到纯色。 */
    fun clearCustomImage() {
        val previous = customImageUri
        customImageUri = ""
        if (background == AppBackgroundStyle.CUSTOM) selectedBackground = AppBackgroundStyle.SOLID
        preferences.edit().remove("background-image").putString("background-style", background.name).apply()
        if (previous.isNotBlank()) runCatching {
            context.contentResolver.releasePersistableUriPermission(Uri.parse(previous), Intent.FLAG_GRANT_READ_URI_PERMISSION)
        }
    }

    /** 备份导入后立刻从 SharedPreferences 热重载外观、玻璃与播放设置，无需重启应用。 */
    fun reloadFromPreferences() {
        cinemaHome = preferences.getBoolean("cinema-home", true)
        checkFavorites = preferences.getBoolean("check-favorites", true)
        tuning.value = readGlassTuning("glass")
        selectedGlassFollowsTilt = preferences.getBoolean(GlassFollowsTiltKey, false)
        selectedGlassLightAngle = preferences.getFloat(GlassLightAngleKey, DefaultGlassLightAngle)
            .takeIf { it.isFinite() }?.coerceIn(0f, MaxGlassLightAngle.toFloat()) ?: DefaultGlassLightAngle
        GlassArea.entries.forEach { area ->
            val prefix = glassPreferencePrefix(area)
            glassOverrides.getValue(area).value = if (preferences.getBoolean("$prefix-custom", false)) {
                readGlassTuning(prefix)
            } else null
        }
        selectedStylePack = readPack(initial = false)
        selectedThemeMode = readMode(selectedStylePack)
        selectedSliderSkin = runCatching {
            SliderSkin.valueOf(preferences.getString("slider-skin", null).orEmpty())
        }.getOrDefault(SliderSkin.FOLLOW_THEME)
        selectedIconPack = runCatching {
            IconPack.valueOf(preferences.getString("icon-pack", null).orEmpty())
        }.getOrDefault(IconPack.FOLLOW_THEME)
        selectedNavigationGlassEnabled = preferences.getBoolean("navigation-glass-enabled", true)
        customGlass = readCustomGlass()
        glassQuality = GlassQuality.restore(preferences.getString(GlassQualityKey, null), customGlass.lowPower)
        customImageUri = preferences.getString("background-image", "").orEmpty()
        selectedBackground = readBackground()
        selectedWallpaper = runCatching {
            BuiltInWallpaper.valueOf(preferences.getString("built-in-wallpaper", null).orEmpty())
        }.getOrDefault(BuiltInWallpaper.SAKURA_ANIME)
        selectedWallpaperSoftness = preferences.getFloat("wallpaper-softness", 0f)
            .takeIf { it.isFinite() }?.coerceIn(0f, 1f) ?: 0f
        selectedWifiOnlyPrecache = PlaybackNetworkPreferences.read(context)
        selectedNextEpisodePrefetch = PlaybackNetworkPreferences.readNextEpisode(context)
        selectedAutoPlayNext = PlaybackNetworkPreferences.readAutoPlayNext(context)
        selectedHoldSpeed = PlaybackNetworkPreferences.readHoldSpeed(context)
        selectedDoubleTapSeek = PlaybackNetworkPreferences.readDoubleTapSeek(context)
        selectedDoubleTapStep = PlaybackNetworkPreferences.readDoubleTapStep(context)
        selectedAutoPipOnLeave = PlaybackNetworkPreferences.readAutoPipOnLeave(context)
        selectedPlaybackEngine = PlaybackNetworkPreferences.readPlaybackEngine(context)
        selectedDownloadConcurrency = PlaybackNetworkPreferences.readDownloadConcurrency(context)
        selectedMultiStreamBuffer = PlaybackNetworkPreferences.readMultiStreamBuffer(context)
        selectedCacheLimitMb = PlaybackNetworkPreferences.readCacheLimitMb(context)
        selectedAutoSwitchSource = PlaybackNetworkPreferences.readAutoSwitchSource(context)
        selectedSeriesNotify = PlaybackNetworkPreferences.readSeriesNotify(context)
    }
}
