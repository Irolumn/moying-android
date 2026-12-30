/*
 * Companion Watch Mode (主动陪看模式) for Momo (墨墨).
 * Supports 4 intensity levels (安静陪伴 · 偶尔搭话 · 一起吐槽 · 深度拉片),
 * auto-mutes during emotional climaxes and dense dialogue, detects familiar actors
 * from watch history, and offers post-episode / series-finale reflections.
 */
package com.moying.app

import android.content.Context
import android.os.Handler
import android.os.Looper
import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.animation.slideInVertically
import androidx.compose.animation.slideOutVertically
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.unit.dp

internal const val AI_COMPANION_PREFS = "moying-ai-companion"

internal enum class AiCompanionLevel(
    val key: String,
    val label: String,
    val cooldownMs: Long,
    val description: String,
) {
    QUIET("quiet", "安静陪伴", Long.MAX_VALUE, "不主动打扰，随时等你开口聊"),
    OCCASIONAL("occasional", "偶尔搭话", 260_000L, "节奏平缓、熟面孔或集末轻声冒一句"),
    BANTER("banter", "一起吐槽", 150_000L, "捕捉搞笑与槽点桥段，陪你同步吐槽"),
    DEEP("deep", "深度拉片", 130_000L, "关注伏笔、潜台词与表演细节，集末深度聊"),
    ;

    fun next(): AiCompanionLevel = entries[(ordinal + 1) % entries.size]

    companion object {
        fun fromKey(raw: String?): AiCompanionLevel =
            entries.firstOrNull { it.key.equals(raw?.trim(), ignoreCase = true) } ?: QUIET
    }
}

internal enum class AiCompanionTrigger(val label: String) {
    FAMILIAR_ACTOR("熟面孔提醒"),
    HUMOR_BANTER("同步吐槽"),
    FORESHADOW_DETAIL("伏笔与细节"),
    EPISODE_WRAP("单集小结"),
    SERIES_FINALE("完结观后感"),
}

@Immutable
internal data class AiCompanionRemark(
    val id: Long,
    val text: String,
    val trigger: AiCompanionTrigger,
    val showDiaryAction: Boolean = false,
)

internal object AiCompanionPrefs {
    private val mainHandler = Handler(Looper.getMainLooper())
    var revision by mutableIntStateOf(0)
        private set

    fun readLevel(context: Context): AiCompanionLevel {
        val prefs = context.applicationContext.getSharedPreferences(AI_COMPANION_PREFS, Context.MODE_PRIVATE)
        return AiCompanionLevel.fromKey(prefs.getString("level", null))
    }

    fun writeLevel(context: Context, level: AiCompanionLevel) {
        val prefs = context.applicationContext.getSharedPreferences(AI_COMPANION_PREFS, Context.MODE_PRIVATE)
        prefs.edit().putString("level", level.key).apply()
        if (Looper.myLooper() == Looper.getMainLooper()) revision++
        else mainHandler.post { revision++ }
    }

    @Composable
    fun rememberLevel(): AiCompanionLevel {
        val ctx = LocalContext.current.applicationContext
        val rev = revision
        return remember(ctx, rev) { readLevel(ctx) }
    }
}

/** Pure-Kotlin pacing, climax silence detection, familiar-actor matching, and prompt synthesis. */
internal object AiCompanionEngine {
    private val climaxQuietMarkers = listOf(
        "我爱你", "别死", "不要死", "求求你", "求你了", "对不起", "永别", "别走", "不要走",
        "真相是", "凶手是", "我一直", "原谅我", "快跑", "救命", "别开枪",
    )
    private val humorBanterMarkers = listOf(
        "哈哈", "离谱", "笑死", "笨蛋", "傻瓜", "误会", "装什么", "扯淡", "神经病",
        "大王", "怎么可能", "开玩笑", "骗鬼", "白痴", "糊涂", "惨了", "完了完了",
    )
    private val foreshadowMarkers = listOf(
        "原来", "早就", "难怪", "记得吗", "那时候", "那个人", "约定", "秘密", "线索",
        "当年", "其实", "伏笔", "一直都在", "骗了",
    )

    /** Stays strictly quiet during emotional climaxes or rapid intense dialogue. */
    fun shouldStayQuiet(recentSubtitles: String, currentSubtitle: String): Boolean {
        val lines = recentSubtitles.lineSequence().map { it.trim() }.filter { it.isNotEmpty() }.toList()
        // Very high dialogue density in the recent subtitle window usually means rapid intense confrontation.
        if (lines.size >= 11) return true
        val recentTail = (lines.takeLast(3).joinToString(" ") + " " + currentSubtitle).trim()
        if (climaxQuietMarkers.any { it in recentTail }) return true
        // Multiple exclamation marks in the active line indicate emotional peak
        if (currentSubtitle.count { it == '!' || it == '！' } >= 2) return true
        return false
    }

    /** Finds a cast member in [currentMovie] whom the viewer has previously watched in another work. */
    fun findFamiliarActorOverlap(currentMovie: Movie, watchedPool: List<Movie>): Pair<String, String>? {
        if (currentMovie.cast.isBlank() || currentMovie.id.isDeviceMovieId()) return null
        val currentActors = parseCreditNames(currentMovie.cast, limit = 8)
            .filter { it.length >= 2 }
        if (currentActors.isEmpty()) return null
        val currentKey = currentMovie.workKey()
        val currentTitleKey = currentMovie.recommendationTitleKey()
        for (other in watchedPool) {
            if (other.id.isDeviceMovieId() ||
                other.workKey() == currentKey ||
                other.recommendationTitleKey() == currentTitleKey ||
                other.title.equals(currentMovie.title, ignoreCase = true) ||
                other.cast.isBlank()
            ) continue
            val otherActors = parseCreditNames(other.cast, limit = 10).toSet()
            val shared = currentActors.firstOrNull { it in otherActors }
            if (shared != null) return shared to other.title
        }
        return null
    }

    fun selectTrigger(
        level: AiCompanionLevel,
        recentSubtitles: String,
        currentSubtitle: String,
        progressRatio: Float,
        isLastEpisode: Boolean,
        familiarActor: Pair<String, String>?,
        familiarActorAnnounced: Boolean,
        episodeWrapAnnounced: Boolean,
    ): AiCompanionTrigger? {
        if (level == AiCompanionLevel.QUIET) return null
        if (progressRatio >= 0.92f && !episodeWrapAnnounced) {
            return if (isLastEpisode) AiCompanionTrigger.SERIES_FINALE else AiCompanionTrigger.EPISODE_WRAP
        }
        if (shouldStayQuiet(recentSubtitles, currentSubtitle)) return null
        if (familiarActor != null && !familiarActorAnnounced && progressRatio in 0.04f..0.45f) {
            return AiCompanionTrigger.FAMILIAR_ACTOR
        }
        val combined = "$recentSubtitles\n$currentSubtitle"
        if (combined.length < 18) return null
        return when (level) {
            AiCompanionLevel.QUIET -> null
            AiCompanionLevel.OCCASIONAL -> when {
                humorBanterMarkers.any { it in combined } -> AiCompanionTrigger.HUMOR_BANTER
                foreshadowMarkers.any { it in combined } -> AiCompanionTrigger.FORESHADOW_DETAIL
                else -> null
            }
            AiCompanionLevel.BANTER -> when {
                humorBanterMarkers.any { it in combined } -> AiCompanionTrigger.HUMOR_BANTER
                foreshadowMarkers.any { it in combined } -> AiCompanionTrigger.FORESHADOW_DETAIL
                else -> AiCompanionTrigger.HUMOR_BANTER
            }
            AiCompanionLevel.DEEP -> when {
                foreshadowMarkers.any { it in combined } -> AiCompanionTrigger.FORESHADOW_DETAIL
                humorBanterMarkers.any { it in combined } -> AiCompanionTrigger.HUMOR_BANTER
                else -> AiCompanionTrigger.FORESHADOW_DETAIL
            }
        }
    }

    fun buildRemarkRequest(
        persona: AiPersonaProfile,
        level: AiCompanionLevel,
        trigger: AiCompanionTrigger,
        scene: AiScene,
        familiarActor: Pair<String, String>?,
        memories: List<AiMemoryItem>,
    ): Pair<String, String> {
        val name = persona.displayName
        val systemPrompt = aiCorePersonaPrompt(persona)
        val userPrompt = buildString {
            appendLine("【陪看模式主动搭话 · 当前档位：${level.label} · 触发点：${trigger.label}】")
            appendLine(scene.describe())
            if (familiarActor != null && trigger == AiCompanionTrigger.FAMILIAR_ACTOR) {
                appendLine("系统发现的熟面孔线索：本片演员「${familiarActor.first}」也演过观众之前看过的《${familiarActor.second}》。")
            }
            if (memories.isNotEmpty()) {
                appendLine("观众偏好记忆：" + memories.take(3).joinToString("；") { it.content })
            }
            appendLine()
            val task = when (trigger) {
                AiCompanionTrigger.FAMILIAR_ACTOR -> "用轻松的一两句话提醒观众这个熟面孔（点出演员和之前看过的那部片），别啰嗦。"
                AiCompanionTrigger.HUMOR_BANTER -> "结合刚刚的台词，用${name}自己的幽默口吻轻吐一句槽或接个梗，像坐在旁边看剧的朋友突然笑出声说了一句。"
                AiCompanionTrigger.FORESHADOW_DETAIL -> "结合刚刚的台词与剧情脉络，点出一个有意思的细节、潜台词或伏笔呼应（绝不剧透未到进度）。"
                AiCompanionTrigger.EPISODE_WRAP -> "这一集快看完啦，用自然温暖的一两句话聊聊刚才这集最抓人的点，顺便问一句要不要接着看下一集或聊两句。"
                AiCompanionTrigger.SERIES_FINALE -> "这部作品快大结局/看完了，写两三句走心的收尾观后感，顺便问问要不要把这份感受写成观影日记留作纪念。"
            }
            appendLine(task)
            appendLine("严格限制：1～2 句简短口语（最多 58 字），不要用 Markdown 符号，不要重复报时间戳，绝对不剧透后续。")
        }
        return systemPrompt to userPrompt
    }
}

@Composable
internal fun AiCompanionBubble(
    aiName: String,
    remark: AiCompanionRemark?,
    onReplyInChat: (AiCompanionRemark) -> Unit,
    onWriteDiary: (() -> Unit)?,
    onDismiss: () -> Unit,
    modifier: Modifier = Modifier,
) {
    val reduced = LocalReducedMotion.current
    AnimatedVisibility(
        visible = remark != null,
        modifier = modifier,
        enter = ColorOs17Motion.popupEnter(
            reduced = reduced,
            initialScale = 0.90f,
            transformOrigin = androidx.compose.ui.graphics.TransformOrigin(0.5f, 0f),
            slideOffsetY = { -it / 3 },
        ),
        exit = ColorOs17Motion.popupExit(
            reduced = reduced,
            targetScale = 0.92f,
            transformOrigin = androidx.compose.ui.graphics.TransformOrigin(0.5f, 0f),
            slideOffsetY = { -it / 3 },
        ),
    ) {
        val current = remark ?: return@AnimatedVisibility
        val shape = RoundedCornerShape(16.dp)
        Column(
            Modifier
                .widthIn(max = 310.dp)
                .clip(shape)
                .background(Color(0xD91A1816))
                .border(Theme.Space.Hairline, Theme.Colors.Accent.copy(alpha = 0.45f), shape)
                .padding(horizontal = 12.dp, vertical = 9.dp),
            verticalArrangement = Arrangement.spacedBy(6.dp),
        ) {
            Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                AppIcon(AiSpark, Modifier.size(13.dp), tint = Theme.Colors.Accent)
                AppText(
                    "$aiName · ${current.trigger.label}",
                    style = Theme.Type.Micro,
                    color = Theme.Colors.Accent,
                    modifier = Modifier.weight(1f),
                    maxLines = 1,
                )
                AppText(
                    "×",
                    Modifier.hapticClickable(onClick = onDismiss).padding(horizontal = 4.dp),
                    style = Theme.Type.Caption,
                    color = Color(0xCCFFFFFF),
                )
            }
            AppText(current.text, style = Theme.Type.Caption, color = Color(0xF2FFFFFF), maxLines = 3)
            Row(horizontalArrangement = Arrangement.spacedBy(10.dp)) {
                AppText(
                    "和${aiName}聊聊 ›",
                    Modifier.hapticClickable { onReplyInChat(current) }.padding(vertical = 2.dp),
                    style = Theme.Type.Micro,
                    color = Theme.Colors.Accent,
                )
                if (current.showDiaryAction && onWriteDiary != null) {
                    AppText(
                        "写观影日记 ›",
                        Modifier.hapticClickable { onWriteDiary() }.padding(vertical = 2.dp),
                        style = Theme.Type.Micro,
                        color = Color(0xE6FFD6A5),
                    )
                }
            }
        }
    }
}
