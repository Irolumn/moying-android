/*
 * Companion Watch Mode (主动陪看模式) for Momo (墨墨).
 * Supports 4 intensity levels (安静陪伴 · 偶尔搭话 · 一起吐槽 · 深度拉片),
 * auto-mutes during emotional climaxes and dense dialogue, detects familiar actors
 * from watch history with cross-episode deduplication and multi-actor rotation,
 * and offers compact translucent portrait bubbles with Momo's pixel anime girl avatar.
 */
package com.moying.app

import android.content.Context
import android.os.Handler
import android.os.Looper
import androidx.compose.animation.AnimatedVisibility
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.Shadow
import androidx.compose.ui.graphics.TransformOrigin
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.unit.dp

internal const val AI_COMPANION_PREFS = "moying-ai-companion"
internal const val FAMILIAR_ACTOR_COOLDOWN_MS = 24L * 60L * 60L * 1000L

private const val KEY_FAMILIAR_WORK_ACTORS = "familiar_work_actors"
private const val KEY_FAMILIAR_RECENT_ACTORS = "familiar_recent_actors"
private const val KEY_FAMILIAR_ROTATION = "familiar_rotation_count"
private const val MAX_FAMILIAR_WORK_HISTORY = 80
private const val MAX_FAMILIAR_RECENT_ACTORS = 24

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

/** 竖屏与横屏陪看气泡的几何与透明度规格（保持正文/标签字号完全不变）。 */
internal data class CompanionBubbleStyleSpec(
    val maxWidthDp: Float,
    val cornerRadiusDp: Float,
    val horizontalPaddingDp: Float,
    val verticalPaddingDp: Float,
    val contentSpacingDp: Float,
    val bodyMaxLines: Int,
    val backgroundAlpha: Float,
    val borderAlpha: Float,
    val avatarSizeDp: Float,
)

internal fun resolveCompanionBubbleSpec(compactPortrait: Boolean): CompanionBubbleStyleSpec =
    if (compactPortrait) {
        CompanionBubbleStyleSpec(
            maxWidthDp = 216f,
            cornerRadiusDp = 12f,
            horizontalPaddingDp = 8f,
            verticalPaddingDp = 5f,
            contentSpacingDp = 3f,
            bodyMaxLines = 2,
            backgroundAlpha = 0.42f,
            borderAlpha = 0.28f,
            avatarSizeDp = 18f,
        )
    } else {
        CompanionBubbleStyleSpec(
            maxWidthDp = 288f,
            cornerRadiusDp = 14f,
            horizontalPaddingDp = 11f,
            verticalPaddingDp = 7f,
            contentSpacingDp = 5f,
            bodyMaxLines = 3,
            backgroundAlpha = 0.56f,
            borderAlpha = 0.34f,
            avatarSizeDp = 20f,
        )
    }

internal fun companionAvatarMoodForTrigger(trigger: AiCompanionTrigger): MomoAvatarMood = when (trigger) {
    AiCompanionTrigger.FAMILIAR_ACTOR -> MomoAvatarMood.CLAPPER
    AiCompanionTrigger.HUMOR_BANTER -> MomoAvatarMood.WAVE
    AiCompanionTrigger.FORESHADOW_DETAIL -> MomoAvatarMood.CLAPPER
    AiCompanionTrigger.EPISODE_WRAP -> MomoAvatarMood.POPCORN
    AiCompanionTrigger.SERIES_FINALE -> MomoAvatarMood.WAVE
}

internal object AiCompanionPrefs {
    private val mainHandler = Handler(Looper.getMainLooper())
    var revision by mutableIntStateOf(0)
        private set

    private fun prefs(context: Context) =
        context.applicationContext.getSharedPreferences(AI_COMPANION_PREFS, Context.MODE_PRIVATE)

    fun readLevel(context: Context): AiCompanionLevel =
        AiCompanionLevel.fromKey(prefs(context).getString("level", null))

    fun writeLevel(context: Context, level: AiCompanionLevel) {
        prefs(context).edit().putString("level", level.key).apply()
        if (Looper.myLooper() == Looper.getMainLooper()) revision++
        else mainHandler.post { revision++ }
    }

    /** 读取某部作品（含全剧各集）已提醒过的熟面孔演员集合（归一化键）。 */
    fun readAnnouncedActorsForWork(context: Context, workKey: String): Set<String> {
        val raw = prefs(context).getString(KEY_FAMILIAR_WORK_ACTORS, null).orEmpty()
        if (raw.isBlank() || workKey.isBlank()) return emptySet()
        return raw.lineSequence()
            .mapNotNull { line ->
                val sep = line.indexOf('\t')
                if (sep <= 0 || sep >= line.lastIndex) null
                else line.substring(0, sep) to line.substring(sep + 1)
            }
            .filter { (w, _) -> w == workKey }
            .map { (_, actor) -> actor }
            .toSet()
    }

    /** 读取 24 小时冷却期内跨片已提及过的演员，避免追多部同主演影片时反复复读同一个人。 */
    fun readRecentlyMentionedActors(context: Context, nowMs: Long = System.currentTimeMillis()): Set<String> {
        val raw = prefs(context).getString(KEY_FAMILIAR_RECENT_ACTORS, null).orEmpty()
        if (raw.isBlank()) return emptySet()
        return raw.lineSequence()
            .mapNotNull { line ->
                val sep = line.indexOf('\t')
                if (sep <= 0 || sep >= line.lastIndex) return@mapNotNull null
                val ts = line.substring(sep + 1).toLongOrNull() ?: return@mapNotNull null
                if (nowMs - ts in 0L..FAMILIAR_ACTOR_COOLDOWN_MS) line.substring(0, sep) else null
            }
            .toSet()
    }

    fun readFamiliarRotationCount(context: Context): Int =
        prefs(context).getInt(KEY_FAMILIAR_ROTATION, 0).coerceAtLeast(0)

    /** 持久化本次已播报的熟面孔，跨集、切后台、重进播放器与跨片冷却均生效。 */
    fun recordFamiliarActor(
        context: Context,
        workKey: String,
        actorName: String,
        nowMs: Long = System.currentTimeMillis(),
    ) {
        val normActor = AiCompanionEngine.normalizeActorKey(actorName)
        if (normActor.isEmpty() || workKey.isBlank()) return
        val sp = prefs(context)
        val existingWork = sp.getString(KEY_FAMILIAR_WORK_ACTORS, null).orEmpty()
            .lineSequence().filter { it.isNotBlank() }.toMutableList()
        val workEntry = "$workKey\t$normActor"
        existingWork.removeAll { it == workEntry }
        existingWork.add(workEntry)
        val trimmedWork = existingWork.takeLast(MAX_FAMILIAR_WORK_HISTORY)

        val existingRecent = sp.getString(KEY_FAMILIAR_RECENT_ACTORS, null).orEmpty()
            .lineSequence()
            .mapNotNull { line ->
                val sep = line.indexOf('\t')
                if (sep <= 0 || sep >= line.lastIndex) return@mapNotNull null
                val actor = line.substring(0, sep)
                val ts = line.substring(sep + 1).toLongOrNull() ?: return@mapNotNull null
                if (nowMs - ts in 0L..(FAMILIAR_ACTOR_COOLDOWN_MS * 2)) actor to ts else null
            }
            .filterNot { (actor, _) -> actor == normActor }
            .toMutableList()
        existingRecent.add(normActor to nowMs)
        val trimmedRecent = existingRecent.takeLast(MAX_FAMILIAR_RECENT_ACTORS)
        val nextRotation = (sp.getInt(KEY_FAMILIAR_ROTATION, 0) + 1) and 0x7FFF

        sp.edit()
            .putString(KEY_FAMILIAR_WORK_ACTORS, trimmedWork.joinToString("\n"))
            .putString(KEY_FAMILIAR_RECENT_ACTORS, trimmedRecent.joinToString("\n") { "${it.first}\t${it.second}" })
            .putInt(KEY_FAMILIAR_ROTATION, nextRotation)
            .apply()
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
    private val invalidActorLabels = setOf(
        "未知", "内详", "不详", "暂无", "无", "佚名", "演员", "主演", "群演", "其他", "等", "无名", "tba", "none", "unknown", "n/a",
    )
    private val sequelTailRegex = Regex(
        """(?i)(?:[\s·:：\-]*(?:第[0-9一二三四五六七八九十百]+[季部辑篇回]|season\s*\d+|part\s*\d+|s\d{1,2}|[ivx]{2,4})|(?<=[\u3400-\u9fff])[0-9]{1,2}|(?<=\s)[0-9]{1,2})$""",
    )

    internal fun normalizeActorKey(raw: String): String {
        val cleaned = raw.trim().lowercase().replace(Regex("""[\s·•・]+"""), "")
        return if (cleaned in invalidActorLabels || cleaned.all { it.isDigit() }) "" else cleaned
    }

    /** 剥离音轨标签与季/续集尾缀，避免把《大王别慌张2》与《大王别慌张》或同片粤/国语版误认成跨片熟面孔。 */
    internal fun franchiseBaseKey(movie: Movie): String {
        var base = movie.recommendationTitleKey().first.withoutAudioSuffix().trim()
        repeat(2) {
            val stripped = base.replace(sequelTailRegex, "").trim()
            if (stripped.length >= 2 && stripped != base) base = stripped
        }
        return base
    }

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

    /**
     * Finds a fresh cast member in [currentMovie] whom the viewer has previously watched in another distinct work.
     * Skips same-work versions, sequels/seasons of the same franchise, actors already announced for this work,
     * and actors mentioned recently across other films; rotates among multiple fresh candidates so Momo never
     * gets stuck repeating the exact same lead actor.
     */
    fun findFamiliarActorOverlap(
        currentMovie: Movie,
        watchedPool: List<Movie>,
        announcedInWork: Set<String> = emptySet(),
        recentlyMentionedActors: Set<String> = emptySet(),
        rotationSeed: Int = 0,
    ): Pair<String, String>? {
        if (currentMovie.cast.isBlank() || currentMovie.id.isDeviceMovieId()) return null
        val currentActors = parseCreditNames(currentMovie.cast, limit = 10)
            .filter { it.length >= 2 && normalizeActorKey(it).isNotEmpty() }
        if (currentActors.isEmpty()) return null

        val currentKey = currentMovie.workKey()
        val currentTitleBase = currentMovie.recommendationTitleKey().first.withoutAudioSuffix()
        val currentFranchise = franchiseBaseKey(currentMovie)
        val announcedKeys = announcedInWork.map { normalizeActorKey(it) }.filter { it.isNotEmpty() }.toSet()
        val recentKeys = recentlyMentionedActors.map { normalizeActorKey(it) }.filter { it.isNotEmpty() }.toSet()

        // 收集所有不重复的跨片熟面孔候选，避免永远锁死在最近看过第一部片 × 第一主演。
        val candidates = linkedMapOf<String, Pair<String, String>>()
        for (other in watchedPool) {
            if (other.id.isDeviceMovieId() || other.cast.isBlank()) continue
            val otherTitleBase = other.recommendationTitleKey().first.withoutAudioSuffix()
            val otherFranchise = franchiseBaseKey(other)
            if (other.workKey() == currentKey ||
                otherTitleBase == currentTitleBase ||
                (currentFranchise.length >= 2 && otherFranchise == currentFranchise) ||
                other.title.equals(currentMovie.title, ignoreCase = true)
            ) continue

            val otherActorKeys = parseCreditNames(other.cast, limit = 12)
                .map { normalizeActorKey(it) }
                .filter { it.isNotEmpty() }
                .toSet()
            for (actor in currentActors) {
                val key = normalizeActorKey(actor)
                if (key.isEmpty() || key !in otherActorKeys) continue
                if (key in announcedKeys || key in recentKeys) continue
                if (key !in candidates) {
                    candidates[key] = actor to other.title
                }
            }
        }
        if (candidates.isEmpty()) return null
        val list = candidates.values.toList()
        val pickIndex = Math.floorMod(rotationSeed, list.size)
        return list[pickIndex]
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
            appendLine("严格限制：1～2 句简短口语（最多 58 字），不要用 Markdown 符号，不要重复报时间戳，绝对不剧透后续。轻松时可以偶尔用一个贴切的 emoji 或短颜文字，别打断严肃场景。")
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
    compactPortrait: Boolean = false,
) {
    val reduced = LocalReducedMotion.current
    val spec = remember(compactPortrait) { resolveCompanionBubbleSpec(compactPortrait) }
    val textShadow = remember {
        Shadow(color = Color.Black.copy(alpha = 0.72f), offset = Offset(0f, 1f), blurRadius = 3.5f)
    }
    AnimatedVisibility(
        visible = remark != null,
        modifier = modifier,
        enter = ColorOs17Motion.popupEnter(
            reduced = reduced,
            initialScale = 0.90f,
            transformOrigin = TransformOrigin(0f, 0f),
            slideOffsetY = { -it / 3 },
        ),
        exit = ColorOs17Motion.popupExit(
            reduced = reduced,
            targetScale = 0.92f,
            transformOrigin = TransformOrigin(0f, 0f),
            slideOffsetY = { -it / 3 },
        ),
    ) {
        val current = remark ?: return@AnimatedVisibility
        val shape = RoundedCornerShape(spec.cornerRadiusDp.dp)
        // 保持正文（Theme.Type.Caption）与标签（Theme.Type.Micro）字号完全不变；
        // 竖屏下收窄宽度与留白并显著提高背景透明度，配合柔和文字投影不遮挡视频画面。
        val microStyle = Theme.Type.Micro.copy(shadow = textShadow)
        val captionStyle = Theme.Type.Caption.copy(shadow = textShadow)
        Column(
            Modifier
                .widthIn(max = spec.maxWidthDp.dp)
                .clip(shape)
                .background(Color(0xFF141210).copy(alpha = spec.backgroundAlpha))
                .border(Theme.Space.Hairline, Theme.Colors.Accent.copy(alpha = spec.borderAlpha), shape)
                .hapticClickable { onReplyInChat(current) }
                .padding(horizontal = spec.horizontalPaddingDp.dp, vertical = spec.verticalPaddingDp.dp),
            verticalArrangement = Arrangement.spacedBy(spec.contentSpacingDp.dp),
        ) {
            Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(5.dp)) {
                MomoPixelAvatar(
                    modifier = Modifier.size(spec.avatarSizeDp.dp),
                    mood = companionAvatarMoodForTrigger(current.trigger),
                )
                AppText(
                    "$aiName · ${current.trigger.label}",
                    style = microStyle,
                    color = Theme.Colors.Accent,
                    modifier = Modifier.weight(1f),
                    maxLines = 1,
                )
                AppText(
                    "×",
                    Modifier.hapticClickable(onClick = onDismiss).padding(horizontal = 3.dp),
                    style = captionStyle,
                    color = Color(0xE0FFFFFF),
                )
            }
            AppText(
                current.text,
                style = captionStyle,
                color = Color(0xFAFFFFFF),
                maxLines = spec.bodyMaxLines,
            )
            Row(horizontalArrangement = Arrangement.spacedBy(8.dp), verticalAlignment = Alignment.CenterVertically) {
                AppText(
                    if (compactPortrait) "聊聊 ›" else "和${aiName}聊聊 ›",
                    Modifier.hapticClickable { onReplyInChat(current) },
                    style = microStyle,
                    color = Theme.Colors.Accent,
                )
                if (current.showDiaryAction && onWriteDiary != null) {
                    AppText(
                        if (compactPortrait) "写日记 ›" else "写观影日记 ›",
                        Modifier.hapticClickable { onWriteDiary() },
                        style = microStyle,
                        color = Color(0xF0FFD6A5),
                    )
                }
            }
        }
    }
}
