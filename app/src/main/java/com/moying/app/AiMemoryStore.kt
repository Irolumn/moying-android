/*
 * On-device Mem0-inspired persistent memory bank, cross-session chat storage with rolling
 * summaries, hybrid relevance retrieval, and viewer-controllable memory management UI for Momo.
 * Strictly isolated from encrypted DeepSeek API key storage and excludes private device videos.
 */
package com.moying.app

import android.content.Context
import android.os.Handler
import android.os.Looper
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.BasicTextField
import androidx.compose.foundation.verticalScroll
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.SolidColor
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.role
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.unit.dp
import androidx.compose.ui.window.Dialog
import androidx.compose.ui.window.DialogProperties
import java.util.Locale
import org.json.JSONArray
import org.json.JSONObject

internal const val AI_MEMORY_PREFS = "moying-ai-memory"
internal const val AI_SESSIONS_PREFS = "moying-ai-sessions"
internal const val AI_MEMORY_MAX_ITEMS = 40
internal const val AI_MEMORY_CONTENT_MAX = 120
internal const val AI_SESSION_MAX_THREADS = 20
internal const val AI_SESSION_SUMMARY_MAX = 420

internal enum class AiMemoryCategory(val code: String, val label: String) {
    TASTE("TASTE", "口味偏好"),
    MOVIE("MOVIE", "观影记忆"),
    BOND("BOND", "默契与梗"),
    NOTE("NOTE", "生活心境");

    companion object {
        fun fromCode(raw: String): AiMemoryCategory =
            entries.firstOrNull { it.code.equals(raw.trim(), ignoreCase = true) } ?: TASTE
    }
}

internal data class AiMemoryItem(
    val id: String,
    val category: AiMemoryCategory,
    val content: String,
    val movieTitle: String = "",
    val updatedAt: Long = 0L,
    val sourceTitle: String = "",
    val episode: Int? = null,
    val position: Long? = null,
    val manual: Boolean = false,
)

internal data class AiBondStats(
    val totalChats: Int = 0,
    val watchedTogether: List<String> = emptyList(),
    val firstChatAt: Long = 0L,
    val lastChatAt: Long = 0L,
) {
    fun describeStage(): String = when {
        totalChats <= 2 -> ""
        totalChats in 3..10 -> "熟悉度：刚熟络起来的追剧搭子（已一起聊过 ${totalChats} 轮${if (watchedTogether.isNotEmpty()) "，陪看过 ${watchedTogether.size} 部作品" else ""}），语气亲切自然即可，不要刻意装熟。"
        totalChats in 11..35 -> "熟悉度：经常一起刷片的默契搭子（已聊过 ${totalChats} 轮${if (watchedTogether.isNotEmpty()) "，一起看过 ${watchedTogether.size} 部作品" else ""}），可以更松弛俏皮，自然呼应之前的共同记忆。"
        else -> "熟悉度：认识很久的资深观影老友（已聊过 ${totalChats} 轮${if (watchedTogether.isNotEmpty()) "，一起刷过 ${watchedTogether.size} 部作品" else ""}），说话像老朋友一样默契自在，有默契但不油腻。"
    }
}

internal data class AiMemorySnapshot(
    val autoEnabled: Boolean = true,
    val items: List<AiMemoryItem> = emptyList(),
    val bond: AiBondStats = AiBondStats(),
) {
    // The management screen still lists saved entries when recall is paused.
    val recalled: List<AiMemoryItem> get() = if (autoEnabled) items else emptyList()
}

internal data class AiMemoryOp(
    val op: String, // "add" | "update" | "delete"
    val id: String = "",
    val category: AiMemoryCategory = AiMemoryCategory.TASTE,
    val content: String = "",
    val movieTitle: String = "",
    val source: AiScene? = null,
    val manual: Boolean = false,
)

internal data class AiSessionState(
    val turns: List<AiTurn> = emptyList(),
    val summary: String = "",
    val updatedAt: Long = 0L,
    val through: Long = 0L,
    val summaryPosition: Long? = null,
    val threadId: String = java.util.UUID.randomUUID().toString(),
    val summaryYear: Int = 0,
) {
    fun inYear(year: Int): AiSessionState = copy(
        turns = turns.filter { it.sentYear == year && year > 0 },
        summary = if (summaryYear == year && year > 0) summary else "",
    )

    // A sliding window's size cannot tell us which turns have been summarized.
    fun pendingArchive(): List<AiTurn> {
        val older = turns.dropLast(4).filter { it.number > through }
        return if (older.size >= 2 || summary.isBlank()) older else emptyList()
    }

    fun canUseSummary(scene: AiScene?): Boolean =
        summary.isBlank() || scene == null || (summaryPosition != null && summaryPosition <= scene.position)

    fun append(reply: AiTurn): AiSessionState {
        val scene = reply.scene
        val kept = turns.filter { scene == null || (it.scene?.position ?: 0) <= scene.position }
        val safe = canUseSummary(scene)
        val rewound = kept.size != turns.size || (!safe && summary.isNotBlank())
        return copy(
            turns = (kept + reply).takeLast(16),
            summary = if (safe) summary else "",
            through = if (safe) through else 0L,
            summaryPosition = if (safe) summaryPosition else null,
            summaryYear = if (safe) summaryYear else 0,
            threadId = if (rewound) java.util.UUID.randomUUID().toString() else threadId,
        )
    }

    fun withArchive(batch: List<AiTurn>, text: String): AiSessionState {
        if (text.isBlank() || batch.isEmpty() || batch.last().number <= through) return this
        return copy(
            summary = text.trim().take(AI_SESSION_SUMMARY_MAX),
            // An incremental summary can span years. Only a wholly dated one can enter a letter.
            summaryYear = batch.first().sentYear.takeIf { year ->
                year > 0 && (summary.isBlank() || summaryYear == year) && batch.all { it.sentYear == year }
            } ?: 0,
            through = batch.last().number,
            summaryPosition = listOfNotNull(summaryPosition, batch.mapNotNull { it.scene?.position }.maxOrNull()).maxOrNull(),
        )
    }
}

private val memorySecretOrUrlPattern = Regex("""(?i)(?:sk-[a-z0-9_-]{8,}|[a-z][a-z0-9+.-]*://|www\.)""")

internal fun sanitizeMemoryContent(raw: String): String {
    val clean = raw
        .replace(Regex("""[\r\n\t]+"""), " ")
        .replace(Regex("""\s{2,}"""), " ")
        .trim()
    if (clean.length < 3 || memorySecretOrUrlPattern.containsMatchIn(clean)) return ""
    return clean.take(AI_MEMORY_CONTENT_MAX)
}

internal fun sanitizeMemoryMovieTitle(raw: String): String {
    val clean = raw
        .replace("《", "")
        .replace("》", "")
        .replace(Regex("""[\r\n\t]+"""), " ")
        .trim()
    if (clean.isBlank() || memorySecretOrUrlPattern.containsMatchIn(clean)) return ""
    return clean.take(40)
}

private fun extractBigrams(text: String): Set<String> {
    val clean = text.lowercase(Locale.ROOT)
        .replace(Regex("""[^\p{L}\p{N}]"""), "")
    if (clean.isEmpty()) return emptySet()
    if (clean.length == 1) return setOf(clean)
    val set = HashSet<String>(clean.length)
    for (i in 0 until clean.length - 1) {
        set += clean.substring(i, i + 2)
    }
    return set
}

internal fun memorySimilarity(a: String, b: String): Double {
    val setA = extractBigrams(a)
    val setB = extractBigrams(b)
    if (setA.isEmpty() || setB.isEmpty()) return 0.0
    var inter = 0
    for (token in setA) if (token in setB) inter++
    val union = setA.size + setB.size - inter
    return if (union <= 0) 0.0 else inter.toDouble() / union.toDouble()
}

/**
 * Pure Kotlin Mem0-style merge: applies add / update / delete ops, deduplicates near-identical
 * facts via character-bigram similarity, and keeps the memory bank bounded to AI_MEMORY_MAX_ITEMS.
 */
internal fun mergeAiMemoryOps(
    existing: List<AiMemoryItem>,
    ops: List<AiMemoryOp>,
    nowMillis: Long = System.currentTimeMillis(),
): List<AiMemoryItem> {
    if (ops.isEmpty()) return existing
    val list = existing.toMutableList()
    for (op in ops) {
        val action = op.op.lowercase(Locale.ROOT)
        val target = list.indexOfFirst { it.id == op.id }
        if (action == "delete") {
            if (target >= 0 && (!list[target].manual || op.manual)) list.removeAt(target)
            continue
        }
        if (action != "add" && action != "update") continue
        if (action == "update" && target < 0) continue // Deleted while extraction was running.
        val content = sanitizeMemoryContent(op.content)
        if (content.isBlank()) continue
        val source = op.source
        val movie = sanitizeMemoryMovieTitle(
            if (op.category == AiMemoryCategory.MOVIE && source != null) source.title else op.movieTitle,
        )
        if (op.category == AiMemoryCategory.MOVIE && movie.isBlank() && !op.manual) continue
        fun compatible(item: AiMemoryItem): Boolean =
            item.category == op.category && item.movieTitle.equals(movie, ignoreCase = true) &&
                item.manual == op.manual
        val idx = if (action == "update" && compatible(list[target])) target else list.indexOfFirst {
            compatible(it) && (it.content == content || memorySimilarity(it.content, content) >= 0.62)
        }
        val previous = list.getOrNull(idx)
        val item = AiMemoryItem(
            id = previous?.id ?: java.util.UUID.randomUUID().toString(),
            category = op.category, content = content, movieTitle = movie, updatedAt = nowMillis,
            sourceTitle = sanitizeMemoryMovieTitle(source?.title.orEmpty()),
            episode = source?.episode, position = source?.position, manual = op.manual,
        )
        if (idx < 0) list += item else list[idx] = item
    }

    return list
        .sortedByDescending { it.updatedAt }
        .take(AI_MEMORY_MAX_ITEMS)
}

internal fun AiMemoryItem.visibleAt(scene: AiScene?): Boolean {
    if (scene == null || manual) return true
    val title = sanitizeMemoryMovieTitle(scene.title)
    val fromHere = sourceTitle.equals(title, true)
    if (!fromHere && !movieTitle.equals(title, true) && title !in content) return true
    // Older releases saved no playhead. Do not guess a safe point for a film-specific fact.
    if (!fromHere || position == null) return false
    if (episode == scene.episode) return position <= scene.position
    return episode != null && scene.episode != null && episode < scene.episode
}

internal fun retrieveRelevantMemories(
    items: List<AiMemoryItem>,
    query: String,
    currentMovieTitle: String = "",
    currentMovieMeta: String = "",
    limit: Int = 8,
): List<AiMemoryItem> {
    if (items.isEmpty() || limit <= 0) return emptyList()
    val cleanTitle = sanitizeMemoryMovieTitle(currentMovieTitle)
    val queryText = listOf(query, cleanTitle, currentMovieMeta).filter { it.isNotBlank() }.joinToString(" ")
    val queryBigrams = extractBigrams(queryText)
    val newestTime = items.maxOfOrNull { it.updatedAt } ?: 0L

    val recommendation = cleanTitle.isEmpty() && listOf("推荐", "片荒", "看什么", "口味", "喜好", "想看", "找片", "类似").any { it in query }
    val scored = items.mapNotNull { item ->
        var score = 0.0
        // 1. Category priors: bond & taste are always helpful anchors
        score += when (item.category) {
            AiMemoryCategory.BOND -> 4.2
            AiMemoryCategory.TASTE -> 3.4
            AiMemoryCategory.NOTE -> 2.2
            AiMemoryCategory.MOVIE -> 1.6
        }
        // 2. Direct match on current film title
        val sameFilm = cleanTitle.isNotEmpty() && (item.movieTitle.equals(cleanTitle, ignoreCase = true) || cleanTitle in item.content)
        val namedFilm = item.movieTitle.isNotBlank() && query.contains(item.movieTitle, ignoreCase = true)
        if (sameFilm || namedFilm) score += 10.0
        var matches = 0
        // 3. Bigram relevance against query + movie metadata
        if (queryBigrams.isNotEmpty()) {
            val itemBigrams = extractBigrams(item.content + " " + item.movieTitle)
            if (itemBigrams.isNotEmpty()) {
                var hits = 0
                for (bg in itemBigrams) if (bg in queryBigrams) hits++
                matches = hits
                score += (hits.toDouble() / kotlin.math.sqrt(itemBigrams.size.toDouble())) * 4.5
            }
        }
        // Recency alone must never fill the prompt with unrelated memories.
        val eligible = when (item.category) {
            AiMemoryCategory.MOVIE -> sameFilm || namedFilm || (cleanTitle.isEmpty() && matches >= 2)
            AiMemoryCategory.BOND -> matches > 0 || "叫" in item.content || "称呼" in item.content
            AiMemoryCategory.TASTE -> matches > 0 || recommendation
            AiMemoryCategory.NOTE -> matches > 0
        }
        if (!eligible) return@mapNotNull null
        // 4. Gentle recency tie-breaker (0..1.2)
        if (newestTime > 0L && item.updatedAt > 0L) {
            val ageDays = ((newestTime - item.updatedAt).coerceAtLeast(0L)) / (24.0 * 3600.0 * 1000.0)
            score += 1.2 / (1.0 + ageDays / 14.0)
        }
        item to score
    }

    return scored
        .sortedByDescending { it.second }
        .let { ranked ->
            val anchors = ranked.filter { it.first.category == AiMemoryCategory.BOND }.take(2)
            ranked.filter { it.first.category != AiMemoryCategory.BOND || it in anchors }
        }
        .take(limit)
        .map { it.first }
}

internal fun formatMemoriesForPrompt(items: List<AiMemoryItem>): List<String> =
    items.map { item ->
        buildString {
            append("[").append(item.category.label).append("] ")
            if (item.movieTitle.isNotBlank() && item.movieTitle !in item.content) {
                append("《").append(item.movieTitle).append("》：")
            }
            append(item.content)
        }
    }

/**
 * Pure Kotlin parser for model-generated Mem0 JSON output, tolerant of markdown code fences
 * and runnable in JVM unit tests without Android org.json stubs.
 */
internal fun parseAiMemoryOpsJson(rawText: String): List<AiMemoryOp> {
    val trimmed = rawText.trim()
        .removePrefix("```json").removePrefix("```JSON").removePrefix("```")
        .removeSuffix("```").trim()
    val opsIdx = trimmed.indexOf("\"ops\"")
    if (opsIdx < 0) return emptyList()
    val arrStart = trimmed.indexOf('[', opsIdx)
    if (arrStart < 0) return emptyList()
    val ops = mutableListOf<AiMemoryOp>()

    // Scan top-level JSON objects inside ops array safely respecting string escaping
    var i = arrStart + 1
    var depth = 0
    var inStr = false
    var escaped = false
    var objStart = -1
    while (i < trimmed.length) {
        val ch = trimmed[i]
        if (inStr) {
            if (escaped) escaped = false
            else if (ch == '\\') escaped = true
            else if (ch == '"') inStr = false
        } else {
            when (ch) {
                '"' -> inStr = true
                '{' -> {
                    if (depth == 0) objStart = i
                    depth++
                }
                '}' -> {
                    depth--
                    if (depth == 0 && objStart >= 0) {
                        parseSingleMemoryOpObject(trimmed.substring(objStart, i + 1))?.let { ops += it }
                        objStart = -1
                    }
                }
                ']' -> if (depth == 0) break
            }
        }
        i++
    }
    return ops.take(4)
}

private fun extractJsonStringField(obj: String, key: String): String {
    val marker = "\"$key\""
    var idx = obj.indexOf(marker)
    while (idx >= 0) {
        var pos = idx + marker.length
        while (pos < obj.length && obj[pos].isWhitespace()) pos++
        if (pos < obj.length && obj[pos] == ':') {
            pos++
            while (pos < obj.length && obj[pos].isWhitespace()) pos++
            if (pos < obj.length && obj[pos] == '"') {
                pos++
                val sb = StringBuilder()
                var esc = false
                while (pos < obj.length) {
                    val c = obj[pos]
                    if (esc) {
                        when (c) {
                            'n' -> sb.append(' ')
                            'r' -> {}
                            't' -> sb.append(' ')
                            '"', '\\', '/' -> sb.append(c)
                            'u' -> if (pos + 4 < obj.length) {
                                obj.substring(pos + 1, pos + 5).toIntOrNull(16)?.let { sb.append(it.toChar()) }
                                pos += 4
                            }
                            else -> sb.append(c)
                        }
                        esc = false
                    } else if (c == '\\') {
                        esc = true
                    } else if (c == '"') {
                        return sb.toString()
                    } else {
                        sb.append(c)
                    }
                    pos++
                }
            }
            return ""
        }
        idx = obj.indexOf(marker, idx + marker.length)
    }
    return ""
}

private fun parseSingleMemoryOpObject(obj: String): AiMemoryOp? {
    val op = extractJsonStringField(obj, "op").trim().lowercase(Locale.ROOT)
    if (op != "add" && op != "update" && op != "delete") return null
    val id = extractJsonStringField(obj, "id").trim()
    val category = AiMemoryCategory.fromCode(extractJsonStringField(obj, "category"))
    val content = extractJsonStringField(obj, "content").trim()
    val movie = extractJsonStringField(obj, "movie").trim()
    if (op == "delete" && id.isBlank()) return null
    if (op != "delete" && sanitizeMemoryContent(content).isEmpty()) return null
    return AiMemoryOp(op = op, id = id, category = category, content = content, movieTitle = movie)
}

private val memoryTriggerHints = listOf(
    "喜欢", "讨厌", "最爱", "偏爱", "雷点", "受不了", "叫我", "我是", "名字", "平时",
    "经常", "下班", "熬夜", "烂尾", "神作", "好看", "难看", "封神", "意难平", "哭死",
    "觉得", "推荐", "以后", "记住", "别剧透", "随便剧透", "二刷", "重刷", "最讨厌",
)

internal fun shouldExtractMemoriesForTurn(question: String, totalTurnsInSession: Long): Boolean {
    val q = question.trim()
    if (q.length < 2) return false
    if (memoryTriggerHints.any { it in q }) return true
    return totalTurnsInSession >= 2 && totalTurnsInSession % 2L == 0L && q.length >= 4
}

internal fun buildMemoryExtractionPrompt(
    existing: List<AiMemoryItem>,
    recentTurns: List<AiTurn>,
    movieTitle: String,
    movieMeta: String = "",
): String = buildString {
    appendLine("你是墨映观影搭子「墨墨」的长期记忆整理器。请像一个细心的老朋友一样，从下面最近的观影对话里，提炼 1～2 条值得本机长期记住的观众特点、口味倾向、观影经历或聊天习惯。")
    appendLine("哪些值得记：")
    appendLine("- 口味与题材倾向（如：爱看丧尸/惊悚/港片喜剧/悬疑，或讨厌拖沓/烂尾/强行煽情）")
    appendLine("- 聊片习惯与剧透偏好（如：喜欢听完整细致的剧情梳理、爱追问伏笔与顺序、不介意剧透/严防剧透）")
    appendLine("- 一起看过的影片印象（如：一起看过《片名》，对某角色/某场戏印象深或觉得有槽点）")
    appendLine("- 称呼、个人梗、作息与情绪习惯（如：希望叫自己什么、爱熬夜追剧等）")
    appendLine("哪怕观众没有直白说出“我喜欢XX”，也可以根据他正在看的影片类型和追问方式温和准确地提炼（不要编造对话里没有的私事）。只有在已有记忆已完整覆盖、完全没有新增量时才返回 {\"ops\":[]}。")
    appendLine("严格只输出合法 JSON 对象，格式如下：")
    appendLine("""{"ops":[{"op":"add","category":"TASTE|MOVIE|BOND|NOTE","content":"15~55字自然简洁的中文记忆","movie":"相关片名或空"},{"op":"update","id":"已有id","category":"...","content":"合并更新后的记忆","movie":""},{"op":"delete","id":"已有id"}]}""")
    appendLine("本次的剧透许可只限本次。不要把剧情反转、结局或推测写成长期喜好，不跨影片修改记忆。")
    if (existing.isNotEmpty()) {
        appendLine("\n已有记忆（若新内容与旧记忆同类或有补充，优先用 update 合并，避免重复 add）：")
        existing.take(24).forEach {
            append("- id=").append(it.id).append(" [").append(it.category.code).append("] ")
            if (it.movieTitle.isNotBlank()) append("《").append(it.movieTitle).append("》 ")
            appendLine(it.content)
        }
    }
    appendLine("\n最近对话片段：")
    if (movieTitle.isNotBlank()) {
        append("当前正在看：《").append(movieTitle).append("》")
        if (movieMeta.isNotBlank()) append("（").append(movieMeta.take(90)).append("）")
        appendLine()
    }
    recentTurns.takeLast(4).forEach { t ->
        append("观众：").appendLine(t.question.take(300))
        append("墨墨：").appendLine(t.answer.take(360))
    }
}

internal fun buildMemoryExtractionPrompt(
    existing: List<AiMemoryItem>,
    question: String,
    answer: String,
    movieTitle: String,
): String = buildMemoryExtractionPrompt(
    existing = existing,
    recentTurns = listOf(AiTurn(question, answer)),
    movieTitle = movieTitle,
)

/** Local zero-network fallback memory when the viewer has chatted multiple turns about a movie. */
internal fun buildFallbackMovieMemoryOp(
    existing: List<AiMemoryItem>,
    movieTitle: String,
    movieMeta: String,
    recentTurns: List<AiTurn>,
): AiMemoryOp? {
    val cleanTitle = sanitizeMemoryMovieTitle(movieTitle)
    if (cleanTitle.isBlank() || cleanTitle == "本机视频" || recentTurns.size < 2) return null
    if (existing.any { it.category == AiMemoryCategory.MOVIE && it.movieTitle.equals(cleanTitle, ignoreCase = true) }) {
        return null
    }
    val wantsDetail = recentTurns.any { q ->
        listOf("详细讲", "仔细分析", "展开说", "深入分析").any { it in q.question }
    }
    val genreHint = movieMeta.split("·").map { it.trim() }.firstOrNull { it.length in 2..14 && !it.all(Char::isDigit) }.orEmpty()
    val detailText = buildString {
        append("一起看过并聊过《").append(cleanTitle).append("》")
        if (genreHint.isNotBlank()) append("（").append(genreHint).append("）")
        append(if (wantsDetail) "，喜欢深挖细致完整的剧情脉络与细节" else "，边看边聊过片中情节")
    }
    return AiMemoryOp(
        op = "add",
        category = AiMemoryCategory.MOVIE,
        content = detailText,
        movieTitle = cleanTitle,
    )
}

internal fun buildRollingSummaryPrompt(
    previousSummary: String,
    droppedTurns: List<AiTurn>,
    movieTitle: String,
): String = buildString {
    appendLine("请把下面这段早期观影对话压缩成一份简洁的中文备忘摘要（不超过 220 字，纯文本一段即可），用于后续继续连贯聊天。")
    appendLine("重点保留：聊过的核心角色/剧情猜测、观众的情绪态度、以及双方达成的有意思的吐槽或梗。")
    appendLine("不要保留未来情节或把单次剧透要求当成永久许可。")
    if (movieTitle.isNotBlank()) appendLine("影片：《$movieTitle》")
    if (previousSummary.isNotBlank()) appendLine("已有早期摘要：$previousSummary")
    appendLine("新增需要归档的早期对话：")
    droppedTurns.forEach { t ->
        append("观众：").appendLine(t.question.take(200))
        append("墨墨：").appendLine(t.answer.take(260))
    }
}

internal object AiMemoryStore {
    private var revision by mutableIntStateOf(0)
    // Changed on Main, like all commits below. Invalidates every open tab and in-flight worker.
    var generation by mutableIntStateOf(0)
        private set
    var manualRevision = 0
        private set
    private val mainHandler by lazy { Handler(Looper.getMainLooper()) }

    private fun notifyChanged() {
        if (Looper.myLooper() == Looper.getMainLooper()) {
            revision++
        } else {
            mainHandler.post { revision++ }
        }
    }

    fun readSnapshot(context: Context): AiMemorySnapshot {
        val prefs = context.applicationContext.getSharedPreferences(AI_MEMORY_PREFS, Context.MODE_PRIVATE)
        val autoEnabled = prefs.getBoolean("auto_enabled", true)
        val items = parseStoredItems(prefs.getString("items_json", "").orEmpty())
        val bond = AiBondStats(
            totalChats = prefs.getInt("bond_chats", 0).coerceAtLeast(0),
            watchedTogether = parseStringList(prefs.getString("bond_titles", "").orEmpty()),
            firstChatAt = prefs.getLong("bond_first_at", 0L).coerceAtLeast(0L),
            lastChatAt = prefs.getLong("bond_last_at", 0L).coerceAtLeast(0L),
        )
        return AiMemorySnapshot(autoEnabled = autoEnabled, items = items, bond = bond)
    }

    fun setAutoEnabled(context: Context, enabled: Boolean) {
        val prefs = context.applicationContext.getSharedPreferences(AI_MEMORY_PREFS, Context.MODE_PRIVATE)
        if (enabled == prefs.getBoolean("auto_enabled", true)) return
        prefs.edit().putBoolean("auto_enabled", enabled).apply()
        AiDailyPicksStore.clearReasons(context)
        generation++
        notifyChanged()
    }

    fun addManual(
        context: Context,
        category: AiMemoryCategory,
        rawContent: String,
        rawMovie: String = "",
    ): Boolean {
        val clean = sanitizeMemoryContent(rawContent)
        if (clean.isEmpty()) return false
        manualRevision++
        applyOps(
            context,
            listOf(AiMemoryOp("add", category = category, content = clean, movieTitle = rawMovie, manual = true)),
        )
        return true
    }

    fun deleteItem(context: Context, id: String) {
        manualRevision++
        applyOps(context, listOf(AiMemoryOp("delete", id = id, manual = true)))
    }

    fun applyOps(context: Context, ops: List<AiMemoryOp>, nowMillis: Long = System.currentTimeMillis()) {
        if (ops.isEmpty()) return
        val prefs = context.applicationContext.getSharedPreferences(AI_MEMORY_PREFS, Context.MODE_PRIVATE)
        synchronized(this) {
            val current = parseStoredItems(prefs.getString("items_json", "").orEmpty())
            val merged = mergeAiMemoryOps(current, ops, nowMillis)
            prefs.edit().putString("items_json", encodeItems(merged)).apply()
        }
        notifyChanged()
    }

    fun recordChatTurn(context: Context, movieTitle: String?, nowMillis: Long = System.currentTimeMillis()) {
        val prefs = context.applicationContext.getSharedPreferences(AI_MEMORY_PREFS, Context.MODE_PRIVATE)
        synchronized(this) {
            val chats = prefs.getInt("bond_chats", 0) + 1
            val firstAt = prefs.getLong("bond_first_at", 0L).let { if (it <= 0L) nowMillis else it }
            val titles = parseStringList(prefs.getString("bond_titles", "").orEmpty()).toMutableList()
            val cleanTitle = movieTitle?.let(::sanitizeMemoryMovieTitle).orEmpty()
            if (cleanTitle.isNotEmpty() && cleanTitle != "本机视频") {
                titles.removeAll { it.equals(cleanTitle, ignoreCase = true) }
                titles.add(0, cleanTitle)
            }
            prefs.edit()
                .putInt("bond_chats", chats)
                .putLong("bond_first_at", firstAt)
                .putLong("bond_last_at", nowMillis)
                .putString("bond_titles", encodeStringList(titles.take(30)))
                .apply()
        }
        notifyChanged()
    }

    fun clearAllMemories(context: Context) {
        generation++
        AiDailyPicksStore.clearReasons(context)
        val prefs = context.applicationContext.getSharedPreferences(AI_MEMORY_PREFS, Context.MODE_PRIVATE)
        synchronized(this) {
            prefs.edit()
                .remove("items_json")
                .remove("bond_chats")
                .remove("bond_titles")
                .remove("bond_first_at")
                .remove("bond_last_at")
                .apply()
        }
        val sessionPrefs = context.applicationContext.getSharedPreferences(AI_SESSIONS_PREFS, Context.MODE_PRIVATE)
        sessionPrefs.edit().clear().apply()
        notifyChanged()
    }

    // ---- Cross-session thread persistence (turns + rolling summary) ----

    fun loadSession(context: Context, sessionKey: String): AiSessionState {
        if (sessionKey.isBlank()) return AiSessionState()
        val prefs = context.applicationContext.getSharedPreferences(AI_SESSIONS_PREFS, Context.MODE_PRIVATE)
        val raw = prefs.getString("t_$sessionKey", "").orEmpty()
        if (raw.isBlank()) return AiSessionState()
        return runCatching {
            val obj = JSONObject(raw)
            val summary = obj.optString("summary", "").take(AI_SESSION_SUMMARY_MAX)
            val updatedAt = obj.optLong("updatedAt", 0L)
            val arr = obj.optJSONArray("turns") ?: JSONArray()
            val turns = buildList {
                for (i in 0 until arr.length()) {
                    val t = arr.optJSONObject(i) ?: continue
                    val q = t.optString("q", "").trim()
                    val a = t.optString("a", "").trim()
                    if (q.isEmpty() || a.isEmpty()) continue
                    val sObj = t.optJSONObject("s")
                    val scene = sObj?.let {
                        AiScene(
                            title = it.optString("t", ""),
                            episode = if (it.has("e") && !it.isNull("e")) it.optInt("e") else null,
                            position = it.optLong("p", 0L),
                            duration = it.optLong("d", 0L),
                        )
                    }
                    val stepsArr = t.optJSONArray("st")
                    val steps = buildList {
                        if (stepsArr != null) {
                            for (si in 0 until stepsArr.length()) {
                                stepsArr.optString(si, "").takeIf { it.isNotBlank() }?.let(::add)
                            }
                        }
                    }
                    add(
                        AiTurn(
                            number = t.optLong("n", i + 1L),
                            sentYear = t.optInt("year", 0),
                            question = q,
                            answer = a,
                            scene = scene,
                            withFrame = t.optBoolean("f", false),
                            reasoning = t.optString("r", "").take(1800),
                            steps = steps.take(8),
                        ),
                    )
                }
            }
            AiSessionState(
                turns = turns.takeLast(16), summary = summary, updatedAt = updatedAt,
                summaryYear = obj.optInt("summaryYear", 0),
                through = if (summary.isNotBlank()) obj.optLong("through", 0L) else 0L,
                summaryPosition = if (obj.has("summaryPosition")) obj.optLong("summaryPosition") else null,
                threadId = obj.optString("thread", "").ifBlank { java.util.UUID.randomUUID().toString() },
            )
        }.getOrDefault(AiSessionState())
    }

    fun saveSession(context: Context, sessionKey: String, state: AiSessionState) {
        val turns = state.turns
        val summary = state.summary
        if (sessionKey.isBlank()) return
        val prefs = context.applicationContext.getSharedPreferences(AI_SESSIONS_PREFS, Context.MODE_PRIVATE)
        synchronized(this) {
            if (turns.isEmpty() && summary.isBlank()) {
                prefs.edit().remove("t_$sessionKey").apply()
                return
            }
            val now = System.currentTimeMillis()
            val arr = JSONArray()
            turns.takeLast(16).forEach { turn ->
                val obj = JSONObject()
                    .put("n", turn.number)
                    .put("year", turn.sentYear)
                    .put("q", turn.question.take(600))
                    .put("a", turn.answer.take(2400))
                    .put("f", turn.withFrame)
                if (turn.reasoning.isNotBlank()) obj.put("r", turn.reasoning.take(1800))
                if (turn.steps.isNotEmpty()) {
                    val sArr = JSONArray()
                    turn.steps.take(8).forEach { sArr.put(it.take(120)) }
                    obj.put("st", sArr)
                }
                turn.scene?.let { sc ->
                    val sObj = JSONObject()
                        .put("t", sc.title.take(60))
                        .put("p", sc.position)
                        .put("d", sc.duration)
                    if (sc.episode != null) sObj.put("e", sc.episode)
                    obj.put("s", sObj)
                }
                arr.put(obj)
            }
            val payload = JSONObject()
                .put("thread", state.threadId)
                .put("through", state.through)
                .put("summaryYear", state.summaryYear)
                .put("summaryPosition", state.summaryPosition)
                .put("updatedAt", now)
                .put("summary", summary.trim().take(AI_SESSION_SUMMARY_MAX))
                .put("turns", arr)

            // Maintain an LRU index so session storage stays bounded to AI_SESSION_MAX_THREADS
            val index = parseStringList(prefs.getString("_index", "").orEmpty()).toMutableList()
            index.remove(sessionKey)
            index.add(0, sessionKey)
            val editor = prefs.edit().putString("t_$sessionKey", payload.toString())
            while (index.size > AI_SESSION_MAX_THREADS) {
                val evicted = index.removeAt(index.lastIndex)
                editor.remove("t_$evicted")
            }
            editor.putString("_index", encodeStringList(index)).apply()
        }
    }

    @Composable
    fun rememberSnapshot(): AiMemorySnapshot {
        val context = LocalContext.current.applicationContext
        val currentRevision = revision
        return remember(context, currentRevision) { readSnapshot(context) }
    }

    /** Reads all persisted non-private chat sessions (newest first) for annual letters & AI viewing diaries. */
    fun readAllSavedSessions(context: Context): List<Pair<String, AiSessionState>> {
        val prefs = context.applicationContext.getSharedPreferences(AI_SESSIONS_PREFS, Context.MODE_PRIVATE)
        val keys = parseStringList(prefs.getString("_index", "").orEmpty())
        return keys.mapNotNull { key ->
            val state = loadSession(context, key)
            val safeTurns = state.turns.filter { it.scene?.title != "本机视频" }
            if (safeTurns.isEmpty() && state.summary.isBlank()) null
            else key to state.copy(turns = safeTurns)
        }
    }

    /** Builds a sanitized digest of long-term memories + real chat highlights for Momo's annual letter. */
    fun collectAnnualPersonalContext(
        context: Context,
        year: Int,
        diarySnippets: List<String> = emptyList(),
    ): AnnualPersonalContext {
        val snapshot = readSnapshot(context)
        if (!snapshot.autoEnabled) return AnnualPersonalContext()
        val zone = java.time.ZoneId.systemDefault()
        val sessions = readAllSavedSessions(context)
        val highlights = buildList {
            for ((sessionKey, saved) in sessions) {
                val state = saved.inYear(year)
                if (state.turns.isEmpty() && state.summary.isBlank()) continue
                val filmTitle = state.turns.firstOrNull { !it.scene?.title.isNullOrBlank() }?.scene?.title.orEmpty()
                val header = if (filmTitle.isNotBlank()) "聊《$filmTitle》" else if (sessionKey == "search") "找片闲聊" else "观影聊天"
                if (state.summary.isNotBlank()) {
                    val clean = sanitizeMemoryContent(state.summary)
                    if (clean.isNotBlank()) add("【$header·要点】$clean")
                }
                state.turns.takeLast(3).forEach { turn ->
                    val q = turn.question.replace(Regex("""\s+"""), " ").trim().take(72)
                    val a = formatAiDisplayText(turn.answer).replace(Regex("""\s+"""), " ").trim().take(100)
                    if (q.isNotBlank() && a.isNotBlank() && !memorySecretOrUrlPattern.containsMatchIn(q + a)) {
                        add("【$header】观众说：「$q」；回复摘录：「$a」")
                    }
                }
                if (size >= 14) break
            }
        }
        val cleanMemories = snapshot.items.filter { item ->
            item.updatedAt > 0L && java.time.Instant.ofEpochMilli(item.updatedAt).atZone(zone).year == year &&
                item.movieTitle != "本机视频" &&
                item.sourceTitle != "本机视频" &&
                !memorySecretOrUrlPattern.containsMatchIn(item.content)
        }
        return AnnualPersonalContext(
            memories = cleanMemories,
            bond = snapshot.bond.takeIf { it.firstChatAt > 0L &&
                java.time.Instant.ofEpochMilli(it.firstChatAt).atZone(zone).year == year &&
                java.time.Instant.ofEpochMilli(it.lastChatAt).atZone(zone).year == year
            } ?: AiBondStats(),
            chatHighlights = highlights.take(14),
            diarySnippets = diarySnippets.take(6),
        )
    }

    /** Collects real chat turns & summaries for a specific work so Momo can write an authentic viewing diary. */
    fun collectMovieChatDigest(context: Context, movieTitle: String, workKey: String = ""): List<String> {
        if (!readSnapshot(context).autoEnabled) return emptyList()
        val cleanTitle = sanitizeMemoryMovieTitle(movieTitle)
        if (cleanTitle.isBlank() || cleanTitle == "本机视频") return emptyList()
        val sessions = readAllSavedSessions(context)
        val out = mutableListOf<String>()
        for ((sessionKey, state) in sessions) {
            val sameWork = if (workKey.isNotBlank()) sessionKey.startsWith("film:$workKey:")
                else state.turns.any { it.scene?.title.equals(cleanTitle, ignoreCase = true) }
            val related = if (sameWork) state.turns else state.turns.filter { "《$cleanTitle》" in it.question }
            if (sameWork && state.summary.isNotBlank()) {
                out += "阶段回顾：${state.summary.take(260)}"
            }
            related.takeLast(8).forEach { turn ->
                val epLabel = turn.scene?.label?.takeIf { it.isNotBlank() }?.let { "($it) " }.orEmpty()
                val q = turn.question.replace(Regex("""\s+"""), " ").trim().take(120)
                val a = formatAiDisplayText(turn.answer).replace(Regex("""\s+"""), " ").trim().take(180)
                if (q.isNotBlank() && a.isNotBlank() && !memorySecretOrUrlPattern.containsMatchIn(q + a)) {
                    out += "${epLabel}观众：「$q」 -> 搭子：「$a」"
                }
            }
        }
        return out.take(14)
    }

    fun loadAnnualLetter(context: Context, year: Int): String? {
        val prefs = context.applicationContext.getSharedPreferences(AI_MEMORY_PREFS, Context.MODE_PRIVATE)
        return prefs.getString("annual_letter_$year", null)?.takeIf { it.isNotBlank() }
    }

    fun saveAnnualLetter(context: Context, year: Int, letter: String) {
        val trimmed = letter.trim()
        if (trimmed.isBlank()) return
        val prefs = context.applicationContext.getSharedPreferences(AI_MEMORY_PREFS, Context.MODE_PRIVATE)
        prefs.edit().putString("annual_letter_$year", trimmed.take(12000)).apply()
    }

    /** Records viewer's drop-off reason without confusing source lag with plot dislike. */
    fun recordDropOffReason(context: Context, movieTitle: String, genres: String, plotDisliked: Boolean) {
        if (!readSnapshot(context).autoEnabled) return
        val title = sanitizeMemoryMovieTitle(movieTitle)
        if (title.isBlank() || title == "本机视频") return
        val genreHint = genres.trim().take(24).let { if (it.isNotBlank()) "（$it）" else "" }
        val text = if (plotDisliked) {
            "中途退出《$title》$genreHint，觉得剧情不太对胃口"
        } else {
            "之前看《$title》时播放源比较卡顿才退出，并非不喜欢这部片"
        }
        val cat = if (plotDisliked) AiMemoryCategory.TASTE else AiMemoryCategory.MOVIE
        addManual(context, cat, text)
    }

    private fun parseStoredItems(raw: String): List<AiMemoryItem> {
        if (raw.isBlank()) return emptyList()
        return runCatching {
            val arr = JSONArray(raw)
            buildList {
                for (i in 0 until arr.length()) {
                    val o = arr.optJSONObject(i) ?: continue
                    val id = o.optString("id", "").trim()
                    val content = sanitizeMemoryContent(o.optString("content", ""))
                    if (id.isEmpty() || content.isEmpty()) continue
                    add(
                        AiMemoryItem(
                            id = id,
                            category = AiMemoryCategory.fromCode(o.optString("cat", "TASTE")),
                            content = content,
                            movieTitle = sanitizeMemoryMovieTitle(o.optString("movie", "")),
                            updatedAt = o.optLong("at", 0L),
                            sourceTitle = o.optString("source", ""),
                            episode = if (o.has("episode")) o.optInt("episode") else null,
                            position = if (o.has("position")) o.optLong("position") else null,
                            manual = o.optBoolean("manual", false),
                        ),
                    )
                }
            }
        }.getOrDefault(emptyList())
    }

    private fun encodeItems(items: List<AiMemoryItem>): String {
        val arr = JSONArray()
        items.forEach { item ->
            arr.put(
                JSONObject()
                    .put("id", item.id)
                    .put("cat", item.category.code)
                    .put("content", item.content)
                    .put("movie", item.movieTitle)
                    .put("source", item.sourceTitle)
                    .put("episode", item.episode)
                    .put("position", item.position)
                    .put("manual", item.manual)
                    .put("at", item.updatedAt),
            )
        }
        return arr.toString()
    }

    private fun parseStringList(raw: String): List<String> {
        if (raw.isBlank()) return emptyList()
        return runCatching {
            val arr = JSONArray(raw)
            buildList {
                for (i in 0 until arr.length()) {
                    arr.optString(i, "").takeIf { it.isNotBlank() }?.let(::add)
                }
            }
        }.getOrDefault(emptyList())
    }

    private fun encodeStringList(items: List<String>): String {
        val arr = JSONArray()
        items.forEach { arr.put(it) }
        return arr.toString()
    }
}

@Composable
internal fun AiMemoryDialog(
    aiName: String,
    snapshot: AiMemorySnapshot,
    onToggleAuto: (Boolean) -> Unit,
    onAddManual: (AiMemoryCategory, String) -> Unit,
    onDeleteItem: (String) -> Unit,
    onClearAll: () -> Unit,
    onDismiss: () -> Unit,
) {
    var draft by remember { mutableStateOf("") }
    var selectedCategory by remember { mutableStateOf(AiMemoryCategory.TASTE) }
    var confirmingClear by remember { mutableStateOf(false) }
    val fieldShape = RoundedCornerShape(14.dp)

    ColorOs17Dialog(
        onDismissRequest = onDismiss,
        properties = DialogProperties(usePlatformDefaultWidth = false),
    ) { animateDismiss ->
        Column(
            Modifier
                .fillMaxWidth()
                .padding(horizontal = 20.dp)
                .widthIn(max = 460.dp)
                .heightIn(max = 640.dp)
                .imePadding()
                .clip(RoundedCornerShape(24.dp))
                .background(Theme.Colors.Background)
                .border(Theme.Space.Hairline, Theme.Colors.Border, RoundedCornerShape(24.dp))
                .padding(20.dp),
            verticalArrangement = Arrangement.spacedBy(12.dp),
        ) {
            Row(
                Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.SpaceBetween,
                verticalAlignment = Alignment.CenterVertically,
            ) {
                AppText("${aiName}的记忆库", style = Theme.Type.Section)
                if (snapshot.items.isNotEmpty() || snapshot.bond.totalChats > 0) {
                    AppText(
                        if (confirmingClear) "确认清空全部" else "清空全部",
                        Modifier
                            .clip(RoundedCornerShape(Theme.Radius.Pill))
                            .hapticClickable {
                                if (confirmingClear) {
                                    confirmingClear = false
                                    onClearAll()
                                } else {
                                    confirmingClear = true
                                }
                            }
                            .padding(horizontal = 8.dp, vertical = 6.dp),
                        style = Theme.Type.Caption,
                        color = if (confirmingClear) Theme.Colors.Danger else Theme.Colors.Secondary,
                    )
                }
            }

            // Bond summary + auto-memory switch
            Row(
                Modifier
                    .fillMaxWidth()
                    .clip(RoundedCornerShape(14.dp))
                    .background(Theme.Glass.FieldFill)
                    .padding(horizontal = 12.dp, vertical = 10.dp),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(10.dp),
            ) {
                Column(Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(2.dp)) {
                    AppText(
                        if (snapshot.autoEnabled) "自动记忆与跨集续聊：已开启" else "已暂停记忆 · 仅保留本次临时对话",
                        style = Theme.Type.Label,
                    )
                    AppText(
                        "共聊过 ${snapshot.bond.totalChats} 轮 · 陪看 ${snapshot.bond.watchedTogether.size} 部 · 记住 ${snapshot.items.size}/$AI_MEMORY_MAX_ITEMS 条（仅存本机，不记本地隐私视频）",
                        style = Theme.Type.Micro,
                        color = Theme.Colors.Secondary,
                    )
                }
                val togglePill = RoundedCornerShape(Theme.Radius.Pill)
                val toggleColor = if (snapshot.autoEnabled) Theme.Colors.Accent else Theme.Colors.Secondary
                Box(
                    Modifier
                        .heightIn(min = 34.dp)
                        .clip(togglePill)
                        .background(toggleColor.copy(alpha = if (snapshot.autoEnabled) 0.14f else 0.08f))
                        .border(Theme.Space.Hairline, toggleColor.copy(alpha = 0.36f), togglePill)
                        .hapticClickable { onToggleAuto(!snapshot.autoEnabled) }
                        .semantics { role = Role.Switch }
                        .padding(horizontal = 12.dp, vertical = 6.dp),
                    contentAlignment = Alignment.Center,
                ) {
                    AppText(
                        if (snapshot.autoEnabled) "已开" else "已关",
                        style = Theme.Type.Caption,
                        color = toggleColor,
                    )
                }
            }

            MomoDailyReasonSetting(snapshot.autoEnabled)
            // Quick manual memory input
            Column(verticalArrangement = Arrangement.spacedBy(6.dp)) {
                Row(
                    Modifier.fillMaxWidth().horizontalScroll(rememberScrollState()),
                    horizontalArrangement = Arrangement.spacedBy(6.dp),
                ) {
                    AiMemoryCategory.entries.forEach { cat ->
                        val active = selectedCategory == cat
                        val pill = RoundedCornerShape(Theme.Radius.Pill)
                        val tint = if (active) Theme.Colors.Accent else Theme.Colors.Secondary
                        Box(
                            Modifier
                                .heightIn(min = 32.dp)
                                .clip(pill)
                                .background(if (active) tint.copy(alpha = 0.12f) else Theme.Glass.FieldFill)
                                .border(Theme.Space.Hairline, tint.copy(alpha = if (active) 0.38f else 0.18f), pill)
                                .hapticClickable { selectedCategory = cat }
                                .padding(horizontal = 10.dp, vertical = 4.dp),
                            contentAlignment = Alignment.Center,
                        ) {
                            AppText(cat.label, style = Theme.Type.Micro, color = tint, maxLines = 1)
                        }
                    }
                }
                Row(
                    Modifier.fillMaxWidth(),
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(8.dp),
                ) {
                    BasicTextField(
                        value = draft,
                        onValueChange = { if (it.length <= AI_MEMORY_CONTENT_MAX) draft = it.replace("\n", " ") },
                        singleLine = true,
                        modifier = Modifier
                            .weight(1f)
                            .background(Theme.Glass.FieldFill, fieldShape)
                            .border(Theme.Space.Hairline, Theme.Colors.Border.copy(alpha = 0.6f), fieldShape)
                            .padding(horizontal = 12.dp, vertical = 10.dp)
                            .semantics { contentDescription = "手动添加一条记忆" },
                        textStyle = Theme.Type.Body.copy(color = Theme.Colors.Text),
                        cursorBrush = SolidColor(Theme.Colors.Accent),
                        decorationBox = { inner ->
                            Box {
                                if (draft.isEmpty()) {
                                    AppText(
                                        "手动告诉${aiName}：如「叫我阿浩，爱看悬疑和港片喜剧」",
                                        style = Theme.Type.Caption,
                                        color = Theme.Colors.Secondary,
                                        maxLines = 1,
                                    )
                                }
                                inner()
                            }
                        },
                    )
                    val canAdd = sanitizeMemoryContent(draft).isNotEmpty()
                    Box(
                        Modifier
                            .heightIn(min = 40.dp)
                            .clip(fieldShape)
                            .background(Theme.Colors.Accent.copy(alpha = if (canAdd) 1f else 0.32f))
                            .hapticClickable(enabled = canAdd) {
                                onAddManual(selectedCategory, draft)
                                draft = ""
                                confirmingClear = false
                            }
                            .padding(horizontal = 14.dp),
                        contentAlignment = Alignment.Center,
                    ) {
                        AppText("记住", style = Theme.Type.Label, color = Theme.Colors.OnAccent)
                    }
                }
            }

            // Saved memory list
            Column(
                Modifier
                    .fillMaxWidth()
                    .weight(1f, fill = false)
                    .heightIn(min = 96.dp, max = 280.dp)
                    .verticalScroll(rememberScrollState()),
                verticalArrangement = Arrangement.spacedBy(8.dp),
            ) {
                if (snapshot.items.isEmpty()) {
                    AppText(
                        "还没有存下长期记忆。多和${aiName}聊几次电影、偏好或槽点，她会在本机默默记住你的口味与默契，你随时可以在这里查看或删掉。",
                        style = Theme.Type.Caption,
                        color = Theme.Colors.Secondary,
                        modifier = Modifier.padding(vertical = 8.dp),
                    )
                } else {
                    snapshot.items.forEach { item ->
                        Row(
                            Modifier
                                .fillMaxWidth()
                                .clip(RoundedCornerShape(14.dp))
                                .background(Theme.Glass.FieldFill)
                                .border(Theme.Space.Hairline, Theme.Colors.Border.copy(alpha = 0.45f), RoundedCornerShape(14.dp))
                                .padding(horizontal = 12.dp, vertical = 10.dp),
                            verticalAlignment = Alignment.Top,
                            horizontalArrangement = Arrangement.spacedBy(8.dp),
                        ) {
                            Column(Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(3.dp)) {
                                Row(
                                    horizontalArrangement = Arrangement.spacedBy(6.dp),
                                    verticalAlignment = Alignment.CenterVertically,
                                ) {
                                    AppText(
                                        item.category.label,
                                        style = Theme.Type.Micro,
                                        color = Theme.Colors.Accent,
                                    )
                                    if (item.movieTitle.isNotBlank()) {
                                        AppText(
                                            "《${item.movieTitle}》",
                                            style = Theme.Type.Micro,
                                            color = Theme.Colors.Secondary,
                                            maxLines = 1,
                                        )
                                    }
                                }
                                AppText(item.content, style = Theme.Type.Caption)
                            }
                            AppText(
                                "忘记",
                                Modifier
                                    .clip(RoundedCornerShape(Theme.Radius.Pill))
                                    .hapticClickable {
                                        confirmingClear = false
                                        onDeleteItem(item.id)
                                    }
                                    .padding(horizontal = 6.dp, vertical = 4.dp),
                                style = Theme.Type.Micro,
                                color = Theme.Colors.Secondary,
                            )
                        }
                    }
                }
            }

            ActionButton("完成", animateDismiss, Modifier.fillMaxWidth())
        }
    }
}
