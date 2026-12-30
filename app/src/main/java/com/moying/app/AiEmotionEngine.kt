/*
 * On-device emotional appraisal, time-of-day companionship awareness, Author's Note anti-drift
 * style anchor, and watch-behavior preference signal extraction for Momo (墨墨).
 * Pure Kotlin so every rule is fast, offline, and directly unit-testable on the JVM.
 */
package com.moying.app

import java.util.Calendar
import java.util.Locale

internal enum class AiEmotionCue(val label: String) {
    EMPATHY_SAD("共情陪伴"),
    PLAYFUL_LAUGH("轻松接梗"),
    FRUSTRATED_RANT("吐槽同盟"),
    DEEP_ANALYSIS("深度拆解"),
    SPOILER_ASK("主动求剧透"),
    TIRED_CASUAL("放松下饭"),
    WARM_NATURAL("自然聊天"),
}

internal data class AiEmotionAssessment(
    val cue: AiEmotionCue,
    val guidance: String,
    val timePeriod: String,
)

internal data class AiMemoryContext(
    val relevantMemories: List<String> = emptyList(),
    val sessionSummary: String = "",
    val watchSignals: List<String> = emptyList(),
    val bondStage: String = "",
    val emotionAnchor: String = "",
    val filmDossier: String = "",
) {
    val isEmpty: Boolean
        get() = relevantMemories.isEmpty() &&
            sessionSummary.isBlank() &&
            watchSignals.isEmpty() &&
            bondStage.isBlank() &&
            emotionAnchor.isBlank() &&
            filmDossier.isBlank()
}

private val sadMarkers = listOf(
    "难受", "意难平", "哭死", "刀死", "太刀", "心疼", "破防", "泪目", "看哭",
    "emo", "难过", "心情不好", "崩溃", "委屈", "遗憾", "虐死", "好虐", "扎心",
)
private val laughMarkers = listOf(
    "哈哈", "笑死", "笑疯", "救命", "离谱", "抽象", "有病", "沙雕", "太逗", "乐死", "整活", "笑喷", "搞笑",
)
private val rantMarkers = listOf(
    "烂尾", "降智", "气死", "无语", "强行", "受不了", "什么鬼", "太水", "毁原著", "工具人", "尴尬死", "工业糖精",
)
private val deepMarkers = listOf(
    "展开说说", "详细讲讲", "深入分析", "深度分析", "拆解", "解析", "隐喻", "伏笔", "镜头语言",
    "运镜", "构图", "导演意图", "潜台词", "人物动机", "叙事结构", "原著", "为什么他", "为什么她", "拉片",
)
private val spoilerMarkers = listOf(
    "随便剧透", "不怕剧透", "不用怕剧透", "可以剧透", "直接剧透", "告诉我结局", "告诉我大结局",
    "讲讲结局", "讲讲大结局", "结局是", "结局怎么", "后面发生", "后面怎么", "凶手是谁", "谁是凶手",
    "最后死了吗", "死了没", "最后在一起", "求剧透", "剧透一下",
)
private val noSpoilers = Regex("""(别|不要|不想|禁止|拒绝|避免|不能|不可以|不许|无需|不用(?!怕)).{0,12}(剧透|结局|后面|后续|凶手|反转|身份)|无剧透|防剧透|只聊(到)?(现在|这里|当前)""")

internal fun asksForSpoilers(question: String): Boolean =
    !noSpoilers.containsMatchIn(question) && spoilerMarkers.any { it in question }
private val tiredMarkers = listOf(
    "下饭", "轻松", "解压", "不费脑", "放空", "睡前", "无聊", "不知道看什么", "片荒", "提提神", "下班", "好累", "太累", "累了",
)

internal fun describeTimeOfDay(hourOfDay: Int): String = when (hourOfDay.coerceIn(0, 23)) {
    in 0..4 -> "凌晨深夜（适合安静走心或深夜陪伴追剧，语气轻柔松弛，不必太吵闹）"
    in 5..8 -> "清晨"
    in 9..11 -> "上午"
    in 12..13 -> "中午午休时段（适合轻松下饭节奏）"
    in 14..17 -> "下午"
    in 18..20 -> "傍晚晚饭时段"
    else -> "夜晚黄金追剧时段"
}

internal fun currentHourOfDay(): Int =
    runCatching { Calendar.getInstance().get(Calendar.HOUR_OF_DAY) }.getOrDefault(20)

internal fun assessAiEmotion(
    question: String,
    recentTurnCount: Int,
    watching: Boolean,
    hourOfDay: Int = currentHourOfDay(),
): AiEmotionAssessment {
    val normalized = question.trim().lowercase(Locale.ROOT)
    val timePeriod = describeTimeOfDay(hourOfDay)
    val (cue, guidance) = when {
        noSpoilers.containsMatchIn(normalized) -> AiEmotionCue.WARM_NATURAL to
            "观众这次明确要求不剧透。只聊到当前进度，不要透露后续或暗示猜测是否正确。"
        asksForSpoilers(normalized) -> AiEmotionCue.SPOILER_ASK to
            "用户明确询问后续或允许剧透：爽快大方地如实讲清后续与伏笔，区分已播与后续，无需反复确认或卖关子。"
        deepMarkers.any { it in normalized } -> AiEmotionCue.DEEP_ANALYSIS to
            "用户想听深度讨论：请充分展开，结合具体情节、人物动机、潜台词或视听手法给出有层次、有独立观点的影评级拆解。"
        sadMarkers.any { it in normalized } -> AiEmotionCue.EMPATHY_SAD to
            "用户此刻情绪偏低或为角色意难平：先温柔自然地接住情绪、陪他一起感叹，不要急着讲大道理或冷冰冰分析技术细节。"
        rantMarkers.any { it in normalized } -> AiEmotionCue.FRUSTRATED_RANT to
            "用户正在吐槽剧情或编剧：别急着给编剧洗白，先顺着痛点一起犀利幽默地吐槽，有自己独立态度但不刻薄。"
        laughMarkers.any { it in normalized } -> AiEmotionCue.PLAYFUL_LAUGH to
            "用户正在开心吐槽或被逗乐：语气轻快机灵，顺势接梗或补一刀会心一笑的调侃，1～3 句见好就收，不要长篇大论。"
        tiredMarkers.any { it in normalized } -> AiEmotionCue.TIRED_CASUAL to
            "用户偏疲惫或想找下饭片：语气松弛暖心，优先兼顾轻松解压、不费脑子的节奏，像老友窝沙发里出主意。"
        else -> AiEmotionCue.WARM_NATURAL to if (watching) {
            "自然松弛地像老友在旁边一起追剧：随口聊就 1～4 句鲜活接话，聊深了再自然展开；禁止客服腔、说教感或机械复述问题。"
        } else {
            "自然亲切、有生活气息地聊天或真心安利：有自己独立审美与观点，禁止客服腔、公式化夸奖或硬凹提问结尾。"
        }
    }
    val driftGuard = if (recentTurnCount >= 4) {
        "（已连续聊了多轮，请牢记核心人格与前文语境，绝不退化成客套官方 AI 口吻，也不重复前面说过的话。）"
    } else ""
    return AiEmotionAssessment(
        cue = cue,
        guidance = guidance + driftGuard,
        timePeriod = timePeriod,
    )
}

internal fun buildAiEmotionAnchor(
    assessment: AiEmotionAssessment,
    aiName: String,
    customPersonaActive: Boolean,
): String = buildString {
    append("当前本地时段：").append(assessment.timePeriod).append('\n')
    append("此刻语气与共情锚点（仅作内部参考，不要在回复里直说这些词）：").append(assessment.guidance)
    if (!customPersonaActive) {
        append(" 始终保持「").append(aiName).append("」活泼灵动、温柔有观点、懂分寸的老友活人感。")
    }
}

private val unsafeAddressPattern = Regex("""(?i)(?:[a-z][a-z0-9+.-]*://|www\.|[/\\]|[?&](?:token|key|auth)=)""")

private fun String.cleanSignalText(limit: Int): String =
    trim().takeUnless { unsafeAddressPattern.containsMatchIn(it) }.orEmpty()
        .lineSequence().firstOrNull().orEmpty().take(limit)

/**
 * Extract implicit viewer taste clues from local WatchHistory & favorites:
 * distinguishes completed / actively bingeing / favorited works from quickly dropped ones.
 * Strictly filters out private device videos, live TV channels, and URLs.
 */
internal fun buildAiWatchBehaviorSignals(
    history: List<WatchHistory>,
    favorites: List<Movie>,
    nowMillis: Long = System.currentTimeMillis(),
    lookup: (String) -> Movie?,
): List<String> {
    val favoriteIds = favorites.asSequence()
        .filterNot { it.id.isDeviceMovieId() }
        .map { it.id }
        .toHashSet()
    val result = mutableListOf<String>()
    val seenKeys = hashSetOf<Pair<String, String>>()
    val sorted = history.asSequence()
        .sortedByDescending { it.watchedAt }
        .filterNot { it.movieId.isDeviceMovieId() }

    for (rec in sorted) {
        if (result.size >= 8) break
        val movie = lookup(rec.movieId) ?: continue
        val title = movie.title.cleanSignalText(42)
        if (title.isEmpty() || "直播" in movie.status) continue
        val dedupKey = recommendationIdentity(title, movie.year)
        if (!seenKeys.add(dedupKey)) continue

        val ratio = if (rec.durationMillis > 0L) {
            (rec.positionMillis.toDouble() / rec.durationMillis.toDouble()).coerceIn(0.0, 1.0)
        } else -1.0
        val ageDays = ((nowMillis - rec.watchedAt).coerceAtLeast(0L)) / (24L * 60L * 60L * 1000L)
        val statusTag = when {
            movie.episodeCount > 1 && rec.displayEpisode >= movie.episodeCount && ratio >= 0.80 -> "已追完"
            movie.episodeCount > 1 && rec.displayEpisode >= 3 -> "追至第${rec.displayEpisode}集"
            ratio >= 0.85 -> "已看完"
            ratio in 0.25..0.85 -> "正在看"
            ratio in 0.0..0.15 && ageDays >= 2L -> "仅看了开头暂放"
            else -> "近期看过"
        }
        val favTag = if (movie.id in favoriteIds) "·已收藏" else ""
        val genre = movie.genres.cleanSignalText(24).ifBlank { movie.category.cleanSignalText(18) }
        val meta = listOf(movie.year.cleanSignalText(4), genre).filter { it.isNotBlank() }.joinToString(" ")
        val line = buildString {
            append("《").append(title).append("》")
            if (meta.isNotBlank()) append("（").append(meta).append("）")
            append("：").append(statusTag).append(favTag)
        }
        result += line
    }

    // Add up to 3 favorites not already covered in recent watch history
    for (fav in favorites) {
        if (result.size >= 10) break
        if (fav.id.isDeviceMovieId() || "直播" in fav.status) continue
        val title = fav.title.cleanSignalText(42)
        if (title.isEmpty()) continue
        val dedupKey = recommendationIdentity(title, fav.year)
        if (!seenKeys.add(dedupKey)) continue
        val genre = fav.genres.cleanSignalText(24).ifBlank { fav.category.cleanSignalText(18) }
        val meta = listOf(fav.year.cleanSignalText(4), genre).filter { it.isNotBlank() }.joinToString(" ")
        result += buildString {
            append("《").append(title).append("》")
            if (meta.isNotBlank()) append("（").append(meta).append("）")
            append("：已收藏片单")
        }
    }
    return result
}
