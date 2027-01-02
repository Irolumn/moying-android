package com.moying.app

import android.content.Context
import android.graphics.Bitmap
import android.media.AudioAttributes
import android.media.SoundPool
import androidx.compose.ui.graphics.ImageBitmap
import androidx.compose.ui.graphics.asImageBitmap
import java.time.LocalTime
import java.util.concurrent.ConcurrentHashMap

/** 墨墨生物钟时段：决定空闲节奏、打盹倾向与下饭陪看偏好。 */
internal enum class MomoTimeMood(
    val intervalMultiplier: Float,
    val sleepWeightBonus: Float,
    val popcornBonus: Float,
    val jumpScale: Float,
) {
    MORNING(intervalMultiplier = 1.0f, sleepWeightBonus = 0.04f, popcornBonus = 0.0f, jumpScale = 1.0f),
    MEALTIME(intervalMultiplier = 0.95f, sleepWeightBonus = 0.0f, popcornBonus = 0.35f, jumpScale = 1.05f),
    DAYTIME(intervalMultiplier = 1.0f, sleepWeightBonus = 0.02f, popcornBonus = 0.08f, jumpScale = 1.0f),
    LATE_NIGHT(intervalMultiplier = 1.65f, sleepWeightBonus = 0.42f, popcornBonus = 0.04f, jumpScale = 0.45f),
}

internal fun momoTimeMoodAt(
    hour: Int = LocalTime.now().hour,
    minute: Int = LocalTime.now().minute,
): MomoTimeMood {
    val totalMinutes = hour.coerceIn(0, 23) * 60 + minute.coerceIn(0, 59)
    return when {
        totalMinutes >= 23 * 60 + 30 || totalMinutes < 6 * 60 -> MomoTimeMood.LATE_NIGHT
        totalMinutes in (11 * 60 + 30)..(13 * 60 + 29) -> MomoTimeMood.MEALTIME
        totalMinutes in (17 * 60 + 30)..(20 * 60 + 29) -> MomoTimeMood.MEALTIME
        totalMinutes in (6 * 60)..(11 * 60 + 29) -> MomoTimeMood.MORNING
        else -> MomoTimeMood.DAYTIME
    }
}

/** 影片落脚点亲和类型：让墨墨认出收藏、聊过的熟片、自己的今日推荐或悬疑题材。 */
internal enum class MomoFilmAffinity {
    NONE,
    FAVORITE,
    MEMORY_DISCUSSED,
    DIARY_RECORDED,
    MOMO_DAILY_PICK,
    SUSPENSE_GENRE,
}

internal fun momoRecognizeLedgeAffinity(
    ledge: MomoLedgeSnapshot,
    favoriteIds: Set<String>,
    diaryMovieIds: Set<String>,
    memoryCorpus: String,
): MomoFilmAffinity {
    val id = ledge.movieId.trim()
    val title = ledge.movieTitle.ifBlank { ledge.label }.trim()
    if (id.isNotEmpty() && id in favoriteIds) return MomoFilmAffinity.FAVORITE
    if (id.isNotEmpty() && id in diaryMovieIds) return MomoFilmAffinity.DIARY_RECORDED
    if (title.length >= 2 && memoryCorpus.isNotEmpty() && title in memoryCorpus) {
        return MomoFilmAffinity.MEMORY_DISCUSSED
    }
    if (ledge.id == "home-daily-picks") return MomoFilmAffinity.MOMO_DAILY_PICK
    val genres = ledge.movieGenres
    if (genres.contains("悬疑") || genres.contains("推理") || genres.contains("犯罪")) {
        return MomoFilmAffinity.SUSPENSE_GENRE
    }
    return MomoFilmAffinity.NONE
}

internal fun momoAffinityEmote(affinity: MomoFilmAffinity): MomoEmote? = when (affinity) {
    MomoFilmAffinity.FAVORITE -> MomoEmote.HEART
    MomoFilmAffinity.MEMORY_DISCUSSED, MomoFilmAffinity.DIARY_RECORDED -> MomoEmote.SPARKLE
    MomoFilmAffinity.MOMO_DAILY_PICK -> MomoEmote.POPCORN
    MomoFilmAffinity.SUSPENSE_GENRE -> MomoEmote.MAGNIFIER
    MomoFilmAffinity.NONE -> null
}

/** 双击连戳情绪状态机：1 次开心 → 2 次俏皮 → 3+ 次傲娇鼓嘴并躲猫猫。 */
internal enum class MomoPokeReaction {
    HAPPY_WAVE,
    PLAYFUL_SPARKLE,
    POUT_AND_HIDE,
}

internal class MomoPokeTracker(
    private val burstWindowMs: Long = 12_000L,
) {
    private var burstCount: Int = 0
    private var lastPokeMs: Long = 0L

    fun registerPoke(nowMs: Long): MomoPokeReaction {
        burstCount = if (lastPokeMs > 0L && nowMs - lastPokeMs <= burstWindowMs) burstCount + 1 else 1
        lastPokeMs = nowMs
        return when {
            burstCount <= 1 -> MomoPokeReaction.HAPPY_WAVE
            burstCount == 2 -> MomoPokeReaction.PLAYFUL_SPARKLE
            else -> {
                burstCount = 0
                MomoPokeReaction.POUT_AND_HIDE
            }
        }
    }

    fun reset() {
        burstCount = 0
        lastPokeMs = 0L
    }
}

/** 拎起摇晃检测器：短时间内左右反复急转方向 >= 3 次触发小眩晕 💫。 */
internal class MomoDragShakeDetector(
    private val minStepPx: Float = 24f,
    private val windowMs: Long = 1_100L,
    private val reversalsToTrigger: Int = 3,
) {
    private var lastDir: Int = 0
    private var pendingDx: Float = 0f
    private var reversals: Int = 0
    private var windowStartMs: Long = 0L
    var dizzyTriggered: Boolean = false
        private set

    fun reset() {
        lastDir = 0
        pendingDx = 0f
        reversals = 0
        windowStartMs = 0L
        dizzyTriggered = false
    }

    fun onDragDelta(dx: Float, nowMs: Long): Boolean {
        if (windowStartMs > 0L && nowMs - windowStartMs > windowMs) {
            reversals = 0
            windowStartMs = nowMs
        }
        pendingDx += dx
        if (kotlin.math.abs(pendingDx) < minStepPx) return false
        val dir = if (pendingDx > 0f) 1 else -1
        pendingDx = 0f
        if (lastDir != 0 && dir != lastDir) {
            if (windowStartMs == 0L) windowStartMs = nowMs
            reversals++
            if (reversals >= reversalsToTrigger) {
                dizzyTriggered = true
                return true
            }
        }
        lastDir = dir
        return false
    }
}

/** 久别重逢阈值（48 小时未见触发害羞探头重逢演出）。 */
internal const val MOMO_REUNION_THRESHOLD_MS = 48L * 60L * 60L * 1_000L

internal fun shouldTriggerMomoReunion(lastSeenAtMs: Long, nowMs: Long): Boolean =
    lastSeenAtMs > 0L && nowMs - lastSeenAtMs >= MOMO_REUNION_THRESHOLD_MS

/** 16×16 像素微情绪气泡：一眼读懂墨墨当下小心思，克制不挡画面。 */
internal enum class MomoEmote {
    EXCLAMATION,
    QUESTION,
    HEART,
    SLEEP_Z,
    SPARKLE,
    ANGER,
    DIZZY,
    MUSIC,
    POPCORN,
    CLAPPER,
    MAGNIFIER,
}

internal const val MOMO_EMOTE_PX = 16

private val emotePalette = mapOf(
    '#' to 0xff221b38.toInt(),
    'W' to 0xfffffdf8.toInt(),
    'Y' to 0xffffcf4a.toInt(),
    'y' to 0xfffff2a6.toInt(),
    'O' to 0xffe68a2e.toInt(),
    'P' to 0xffff668d.toInt(),
    'p' to 0xffffb2c8.toInt(),
    'R' to 0xffe83c4c.toInt(),
    'C' to 0xff46d4d0.toInt(),
    'c' to 0xffbdf8f5.toInt(),
    'B' to 0xff5a66c8.toInt(),
    'b' to 0xffaeb8ff.toInt(),
    'G' to 0xffc8c2d6.toInt(),
)

private val emoteArt: Map<MomoEmote, List<String>> = mapOf(
    MomoEmote.EXCLAMATION to listOf(
        "......####......",
        ".....#yYYO#.....",
        ".....#yYYO#.....",
        ".....#YYYY#.....",
        ".....#YYYY#.....",
        ".....#YYYO#.....",
        "......#YO#......",
        "......#YO#......",
        "......####......",
        "................",
        ".....######.....",
        ".....#yYYO#.....",
        ".....#YYYO#.....",
        ".....######.....",
        "................",
        "................",
    ),
    MomoEmote.QUESTION to listOf(
        "....########....",
        "...#ccCCCC##....",
        "..#cCC##CCC#....",
        "..#CC#..#CC#....",
        "..####..#CC#....",
        ".......#CCC#....",
        "......#CCC#.....",
        "......#CC#......",
        "......####......",
        "................",
        ".....######.....",
        ".....#cCCC#.....",
        ".....#CCCC#.....",
        ".....######.....",
        "................",
        "................",
    ),
    MomoEmote.HEART to listOf(
        "................",
        "..####....####..",
        ".#ppPP#..#PPpp#.",
        "#pWPPPP##PPPPPP#",
        "#pPPPPPPPPPPPPP#",
        "#PPPPPPPPPPPPPP#",
        "#PPPPPPPPPPPPP#.",
        ".#PPPPPPPPPPP#..",
        "..#PPPPPPPPP#...",
        "...#PPPPPPP#....",
        "....#PPPPP#.....",
        ".....#PPP#......",
        "......#P#.......",
        ".......#........",
        "................",
        "................",
    ),
    MomoEmote.SLEEP_Z to listOf(
        ".......########.",
        ".......#bbBBBB#.",
        ".......####BB#..",
        "..........#B#...",
        ".........#BB#...",
        "........#BB####.",
        ".......#BBBBBB#.",
        ".......########.",
        ".######.........",
        ".#ccCC#.........",
        ".###C#..........",
        "...#C#..........",
        "..#C###.........",
        ".#CCCC#.........",
        ".######.........",
        "................",
    ),
    MomoEmote.SPARKLE to listOf(
        ".......##.......",
        "......#yY#......",
        "......#WW#......",
        ".....#yWWY#.....",
        "....#yWWWWY#....",
        ".####WWWWW####..",
        "#yYWWWWWWWWYYy#.",
        "#yYWWWWWWWWYYy#.",
        ".####WWWWW####..",
        "....#yWWWWY#....",
        ".....#yWWY#.....",
        "......#WW#......",
        "......#yY#...##.",
        ".......##...#yY#",
        "............#YY#",
        ".............##.",
    ),
    MomoEmote.ANGER to listOf(
        "....###..###....",
        "...#RR#..#RR#...",
        "....#RR##RR#....",
        ".###.#RRRR#.###.",
        "#RR#..####..#RR#",
        "#RRR#......#RRR#",
        ".###R#....#R###.",
        "....#R#..#R#....",
        ".###R#....#R###.",
        "#RRR#......#RRR#",
        "#RR#..####..#RR#",
        ".###.#RRRR#.###.",
        "....#RR##RR#....",
        "...#RR#..#RR#...",
        "....###..###....",
        "................",
    ),
    MomoEmote.DIZZY to listOf(
        "....########....",
        "..##yYYYYYY##...",
        ".#yY##....##Y#..",
        "#yY#..####..#Y#.",
        "#Y#..#yYY#...#Y#",
        "#Y#.#Y#..#Y#.#Y#",
        "#Y#.#Y#WW#Y#.#Y#",
        "#Y#.#Y#..#Y#.#Y#",
        "#Y#..#YYYY#..#Y#",
        ".#Y#..####..#Y#.",
        "..#Y##....##Y#..",
        "...##YYYYYY##...",
        ".....######.....",
        "................",
        "................",
        "................",
    ),
    MomoEmote.MUSIC to listOf(
        "......#########.",
        ".....#ccCCCCCC#.",
        ".....#CCCCCCCC#.",
        ".....#CC#####C#.",
        ".....#CC#...#C#.",
        ".....#CC#...#C#.",
        ".....#CC#...#C#.",
        ".....#CC#...#C#.",
        "..####CC#...#C#.",
        ".#cCCCCC#.###C#.",
        ".#CCCCCC##cCCC#.",
        ".#CCCCCC##CCCC#.",
        "..######.#CCCC#.",
        "..........####..",
        "................",
        "................",
    ),
    MomoEmote.POPCORN to listOf(
        "....###..###....",
        "...#yyW##Wyy#...",
        "..#yWyyWWyyWy#..",
        ".#WyyyWWWWyyyW#.",
        "..############..",
        "..#RWWRWWRWWR#..",
        "..#RWWRWWRWWR#..",
        "...#RWRWWRWR#...",
        "...#RWRWWRWR#...",
        "...#RWRWWRWR#...",
        "....#RWWRWR#....",
        "....#RWWRWR#....",
        "....#RWWRWR#....",
        "....########....",
        "................",
        "................",
    ),
    MomoEmote.CLAPPER to listOf(
        "................",
        "..############..",
        ".#WW##WW##WW##..",
        ".###WW##WW##WW#.",
        "..############..",
        "..#BBBBBBBBBB#..",
        "..#BBWWWWWWBB#..",
        "..#BBBBBBBBBB#..",
        "..#BBGGGGGGBB#..",
        "..#BBBBBBBBBB#..",
        "..#BBGGGGGGBB#..",
        "..#BBBBBBBBBB#..",
        "..############..",
        "................",
        "................",
        "................",
    ),
    MomoEmote.MAGNIFIER to listOf(
        "....######......",
        "..##cCCCCc##....",
        ".#cCWCCCCcCC#...",
        ".#CWCCCCCCcC#...",
        ".#CCCCCCCCCc#...",
        ".#cCCCCCCCCc#...",
        "..##cCCCCc##....",
        "....######Y#....",
        ".........#OY#...",
        "..........#OY#..",
        "...........#OY#.",
        "............#O#.",
        ".............##.",
        "................",
        "................",
        "................",
    ),
)

internal fun momoEmotePixels(emote: MomoEmote): IntArray {
    val out = IntArray(MOMO_EMOTE_PX * MOMO_EMOTE_PX)
    val rows = emoteArt[emote] ?: return out
    rows.forEachIndexed { y, row ->
        if (y !in 0 until MOMO_EMOTE_PX) return@forEachIndexed
        row.forEachIndexed { x, ch ->
            if (x !in 0 until MOMO_EMOTE_PX) return@forEachIndexed
            emotePalette[ch]?.let { out[y * MOMO_EMOTE_PX + x] = it }
        }
    }
    return out
}

internal object MomoEmoteBank {
    private val cache = ConcurrentHashMap<MomoEmote, ImageBitmap>()

    fun bitmap(emote: MomoEmote): ImageBitmap = cache.getOrPut(emote) {
        Bitmap.createBitmap(momoEmotePixels(emote), MOMO_EMOTE_PX, MOMO_EMOTE_PX, Bitmap.Config.ARGB_8888)
            .asImageBitmap()
    }
}

/** 专属桌宠微音效池：走 USAGE_GAME（媒体通道），蓝牙/有线耳机与扬声器一致可听且不抢视频焦点；默认关闭。 */
internal enum class MomoSfx(val assetPath: String, val gain: Float) {
    JUMP("momo/sfx/momo_jump.ogg", 0.30f),
    LAND("momo/sfx/momo_land.ogg", 0.28f),
    EMOTE("momo/sfx/momo_emote.ogg", 0.34f),
    POKE("momo/sfx/momo_poke.ogg", 0.30f),
    POUT("momo/sfx/momo_pout.ogg", 0.30f),
    SURPRISE("momo/sfx/momo_surprise.ogg", 0.32f),
}

internal object MomoSoundBank {
    private var pool: SoundPool? = null
    private val soundIds = ConcurrentHashMap<MomoSfx, Int>()
    private val loaded = ConcurrentHashMap<Int, Boolean>()
    @Volatile
    private var lastPlayAtMs: Long = 0L
    @Volatile
    private var pendingSfx: MomoSfx? = null
    @Volatile
    private var pendingPitch: Float = 1f
    @Volatile
    private var pendingQueuedAtMs: Long = 0L

    @Synchronized
    fun warmUp(context: Context) {
        if (pool != null) return
        val app = context.applicationContext
        val attrs = AudioAttributes.Builder()
            .setUsage(AudioAttributes.USAGE_GAME)
            .setContentType(AudioAttributes.CONTENT_TYPE_SONIFICATION)
            .build()
        val sp = SoundPool.Builder()
            .setMaxStreams(3)
            .setAudioAttributes(attrs)
            .build()
        sp.setOnLoadCompleteListener { soundPool, sampleId, status ->
            if (status == 0) {
                loaded[sampleId] = true
                val queued = pendingSfx
                if (queued != null && soundIds[queued] == sampleId) {
                    val now = android.os.SystemClock.uptimeMillis()
                    if (now - pendingQueuedAtMs <= 1_800L) {
                        val pitch = pendingPitch
                        pendingSfx = null
                        lastPlayAtMs = now
                        runCatching { soundPool.play(sampleId, queued.gain, queued.gain, 1, 0, pitch) }
                    } else {
                        pendingSfx = null
                    }
                }
            }
        }
        MomoSfx.entries.forEach { sfx ->
            runCatching {
                app.assets.openFd(sfx.assetPath).use { afd ->
                    soundIds[sfx] = sp.load(afd, 1)
                }
            }
        }
        pool = sp
    }

    fun play(context: Context, sfx: MomoSfx, enabled: Boolean, pitch: Float = 1f) {
        if (!enabled) return
        val now = android.os.SystemClock.uptimeMillis()
        if (now - lastPlayAtMs < 140L) return
        if (pool == null) warmUp(context)
        val sp = pool ?: return
        val id = soundIds[sfx] ?: return
        val safePitch = pitch.coerceIn(0.88f, 1.14f)
        if (loaded[id] != true) {
            pendingSfx = sfx
            pendingPitch = safePitch
            pendingQueuedAtMs = now
            return
        }
        pendingSfx = null
        lastPlayAtMs = now
        runCatching { sp.play(id, sfx.gain, sfx.gain, 1, 0, safePitch) }
    }
}
