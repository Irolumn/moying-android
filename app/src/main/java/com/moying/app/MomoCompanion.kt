package com.moying.app

import android.content.Context

private val sensitivePreference = Regex(
    """(?i)(?:密钥|密码|验证码|身份证|手机号|[0-9]{11,}|api[ _-]?key|bearer\s|password|token\s*[:=])""",
)

internal fun momoPreferenceText(raw: String): String {
    if (raw.length > AI_MEMORY_CONTENT_MAX || sensitivePreference.containsMatchIn(raw)) return ""
    return sanitizeMemoryContent(raw)
}

internal fun momoTasteAction(context: Context, command: MomoShortcut, scene: AiScene?): AiToolOutcome {
    val snapshot = AiMemoryStore.readSnapshot(context)
    if (!snapshot.autoEnabled) return AiToolOutcome("记忆已暂停。可以在「墨墨与隐私」中开启记忆，再告诉我你的口味。")
    if (command.tool == "remember_taste") {
        if (scene?.title == "本机视频") return AiToolOutcome("看本机视频时不会写入长期记忆。")
        val value = momoPreferenceText(command.query)
        if (value.isEmpty()) return AiToolOutcome("这条没保存。请写 3 到 120 字的观影偏好，别包含密钥、网址或联系方式。")
        if (AiMemoryStore.addManual(context, AiMemoryCategory.TASTE, value)) {
            return AiToolOutcome("记住啦。说「我的口味」可以查看，在「墨墨与隐私」的「观影记忆」里可以删除。")
        }
        return AiToolOutcome("这条偏好没能保存。")
    }
    val items = snapshot.recalled.filter { it.category == AiMemoryCategory.TASTE && it.visibleAt(scene) }
        .distinctBy { it.content }.take(6)
    return AiToolOutcome(buildString {
        if (items.isEmpty()) append("还没记下你的观影偏好。")
        else {
            append("最近记下的观影偏好")
            items.forEach { append("\n· ").append(it.content) }
        }
        append("\n\n想补充时，可以直接说「记住：我喜欢科幻，不看恐怖片」。")
    })
}

// A negative match should never earn a positive genre bonus just because it names that genre.
private val tasteClause = Regex("""[，。,；;、\n]""")
private val avoidGenre = Regex("""(?:不喜欢|讨厌|不爱|不看|不要|不想看|不太喜欢|拒绝|避开|别推荐|少推|不感兴趣)[的看推荐再]*$""")
internal fun momoTastePool(catalog: List<Movie>, memories: List<AiMemoryItem>, genre: String = ""): List<Movie> {
    val clauses = memories.asSequence().filter { it.category == AiMemoryCategory.TASTE }
        .sortedByDescending { it.updatedAt }.flatMap { it.content.split(tasteClause).asSequence() }
        .map { it.replace(" ", "") }.toList()
    val exclusions = mutableMapOf<String, Boolean>()
    return catalog.filter { movie ->
        val matches = when (genre) {
            "" -> true
            "轻松" -> movie.isLightCinemaPick()
            else -> genre in movie.category || genre in movie.genres
        }
        matches && (clauses.isEmpty() || metadataValues(movie.genres).none { tag ->
            tag.length >= 2 && exclusions.getOrPut(tag) {
                val clause = clauses.firstOrNull { tag in it }
                clause != null && avoidGenre.containsMatchIn(clause.substringBefore(tag))
            }
        })
    }
}

internal const val MOMO_RECAP_QUESTION = "刚才这一分钟发生了什么？结合我们这集聊过的内容，帮我找出最关键的一句台词或一个动作，讲到这里就好。"

/** Without an API key, quote only text actually available at this playhead. */
internal fun momoLocalRecap(scene: AiScene, turns: List<AiTurn>): String = buildString {
    append("《").append(scene.title).append("》 · ").append(scene.label)
    val lines = scene.recentSubtitles.trim().takeLast(560)
    val current = scene.subtitle.trim().take(320)
    if (lines.isNotEmpty()) append("\n\n最近一分钟的台词\n").append(lines)
    if (current.isNotEmpty() && current !in lines) append("\n\n当前字幕\n").append(current)
    if (lines.isEmpty() && current.isEmpty()) append("\n\n这段没有可读取的字幕。可以先加载字幕，或点「退 10 秒」重看。")
    aiMemory(turns, scene).lastOrNull { it.question != MOMO_RECAP_QUESTION }?.let {
        append("\n\n这集你在 ").append(formatTime(requireNotNull(it.scene).position)).append(" 问过\n")
        append(it.question.take(100))
    }
    append("\n\n配置 DeepSeek 后，我还能结合这一幕帮你梳理剧情。")
}
