/*
 * Home "墨墨今天想给你看" (3 daily personalized picks with Momo-voiced reasons)
 * and gentle early drop-off check-in ("是剧情没意思，还是这个播放源太卡了？").
 */
package com.moying.app

import android.content.Context
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.unit.dp
import java.time.LocalDate
import java.time.LocalTime
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import org.json.JSONArray
import org.json.JSONObject

internal const val AI_DAILY_PICKS_PREFS = "moying-ai-daily-picks"

@Immutable
internal data class AiDailyPick(
    val movieId: String,
    val title: String,
    val meta: String,
    val reason: String,
    val aiEnhanced: Boolean = false,
)

@Immutable
internal data class AiDropOffCandidate(
    val movie: Movie,
    val positionMillis: Long,
    val durationMillis: Long,
)

/** Pure-Kotlin selection, time-of-day rationale, AI reason JSON parser, and drop-off heuristic. */
internal object AiDailyPicksLogic {
    fun selectThreeCandidates(
        catalog: List<Movie>,
        watchedIds: Set<String>,
        watchedTitleKeys: Set<Pair<String, String>>,
        favoriteMovies: List<Movie>,
        feedback: RecommendationFeedbackSnapshot,
        memories: List<AiMemoryItem>,
        hourOfDay: Int = LocalTime.now().hour,
        refreshOffset: Int = 0,
    ): List<Movie> {
        val lateNight = hourOfDay >= 22 || hourOfDay < 5
        val preferredGenres = mutableMapOf<String, Int>()
        favoriteMovies.forEach { m ->
            metadataValues(m.genres).forEach { g -> preferredGenres[g] = (preferredGenres[g] ?: 0) + 4 }
        }
        val memoryText = memories.joinToString(" ") { it.content }
        val pool = catalog.asSequence()
            .filterNot { it.id.isDeviceMovieId() || "直播" in it.status }
            .filterNot { it.id in watchedIds || it.recommendationTitleKey() in watchedTitleKeys }
            .filterNot { feedback.isDismissed(it) }
            .distinctBy { it.workKey() }
            .map { m ->
                val genres = metadataValues(m.genres)
                val genreHit = genres.maxOfOrNull { preferredGenres[it] ?: 0 } ?: 0
                val memHit = genres.count { it.length >= 2 && it in memoryText } * 3
                val penalty = genres.maxOfOrNull { feedback.dislikedGenres[it] ?: 0 } ?: 0
                val scoreNum = parseMovieScore(m.score)
                val scoreBonus = when {
                    scoreNum >= 7.5f -> (scoreNum * 1.6f).toInt()
                    scoreNum in 0.1f..5.4f -> -5
                    else -> (scoreNum * 1.2f).toInt()
                }
                val lateBonus = if (lateNight && m.episodeCount <= 1) 4 else if (lateNight && m.episodeCount >= 24) -3 else 0
                m to (genreHit * 2 + memHit + scoreBonus + lateBonus - penalty * 4)
            }
            .sortedByDescending { it.second }
            .map { it.first }
            .toList()
        if (pool.size <= 3) return pool
        val start = ((refreshOffset.coerceAtLeast(0)) * 3) % pool.size
        return List(3) { idx -> pool[(start + idx) % pool.size] }.distinctBy { it.workKey() }
    }

    fun fallbackReason(
        movie: Movie,
        favoriteMovies: List<Movie>,
        memories: List<AiMemoryItem>,
        hourOfDay: Int = LocalTime.now().hour,
    ): String {
        val lateNight = hourOfDay >= 22 || hourOfDay < 5
        val genres = metadataValues(movie.genres)
        val matchedFav = favoriteMovies.firstOrNull { fav ->
            val fg = metadataValues(fav.genres).toSet()
            genres.any { it in fg }
        }
        val matchedMem = memories.firstOrNull { mem ->
            genres.any { g -> g.length >= 2 && g in mem.content }
        }
        val scoreNum = parseMovieScore(movie.score)
        return when {
            matchedMem != null && lateNight && movie.episodeCount <= 1 ->
                "记得你偏爱这一口，今晚就看部电影收尾吧，省得你又追剧追到凌晨。"
            matchedFav != null ->
                "看你收藏了《${matchedFav.title}》，这部同样带点${genres.firstOrNull() ?: movie.category}味儿${if (scoreNum >= 7.5f) "，口碑也稳在 ${movie.score} 分" else ""}，应该挺合你胃口。"
            lateNight && movie.episodeCount <= 1 ->
                "这个点别开长剧坑啦，选了部节奏利落的片子陪你放松一下。"
            scoreNum >= 8.0f ->
                "片库里口碑很能打的一部（${movie.score} 分），${genres.take(2).joinToString(" / ").ifBlank { movie.category }}题材，值得今晚点开试试。"
            else ->
                "顺着你最近的观看轨迹挑出来的，${genres.take(2).joinToString(" / ").ifBlank { movie.category }}风味，今晚正好换换口味。"
        }
    }

    fun buildReasonsPrompt(
        persona: AiPersonaProfile,
        candidates: List<Movie>,
        recentWatched: List<String>,
        memories: List<AiMemoryItem>,
        hourOfDay: Int = LocalTime.now().hour,
    ): Pair<String, String> {
        val sys = aiCorePersonaPrompt(persona)
        val timeNote = when {
            hourOfDay in 5..10 -> "早晨"
            hourOfDay in 11..13 -> "午饭时间"
            hourOfDay in 14..18 -> "下午"
            hourOfDay in 19..21 -> "晚上黄金观影时段"
            else -> "深夜（可以贴心提醒别熬太晚）"
        }
        val user = buildString {
            appendLine("现在是$timeNote。请你为首页「${persona.displayName}今天想给你看」这 3 部片库里真实可播的候选作品，各写一句走心、具体、像老朋友真心安利的推荐理由（每句 22～58 字，不要复读简介，不要用 Markdown 符号）。")
            if (recentWatched.isNotEmpty()) {
                appendLine("观众最近真实看过：" + recentWatched.take(6).joinToString("、"))
            }
            if (memories.isNotEmpty()) {
                appendLine("观众长期口味记忆：" + memories.take(8).joinToString("；") { it.content })
            }
            appendLine("今日候选 3 部作品：")
            candidates.forEachIndexed { idx, m ->
                val ep = if (m.episodeCount > 1) "${m.episodeCount}集" else "电影"
                appendLine("${idx + 1}. id=\"${m.id}\" 《${m.title}》（${m.year} · ${m.genres.ifBlank { m.category }} · $ep · 评分:${m.score.ifBlank { "未知" }}）简介：${m.synopsis.take(80)}")
            }
            appendLine()
            appendLine("请严格返回 JSON 对象：{\"picks\":[{\"id\":\"...\",\"reason\":\"...\"}]}，仅包含上面 3 个 id。")
        }
        return sys to user
    }

    fun parseReasonsJson(raw: String, candidates: List<Movie>): Map<String, String> {
        if (raw.isBlank()) return emptyMap()
        val start = raw.indexOf('{')
        val end = raw.lastIndexOf('}')
        if (start < 0 || end <= start) return emptyMap()
        return runCatching {
            val root = JSONObject(raw.substring(start, end + 1))
            val arr = root.optJSONArray("picks") ?: return@runCatching emptyMap()
            val out = LinkedHashMap<String, String>()
            val validIds = candidates.mapTo(hashSetOf()) { it.id }
            for (i in 0 until arr.length()) {
                val row = arr.optJSONObject(i) ?: continue
                val id = row.optString("id").trim()
                val reason = formatAiDisplayText(row.optString("reason")).replace('\n', ' ').trim().take(90)
                if (id in validIds && reason.length >= 8) out[id] = reason
            }
            out
        }.getOrDefault(emptyMap())
    }

    /**
     * Triggers an occasional gentle check-in when the user exits an online title early
     * (watched >= 45s, progress between 2% and 28%, at most once per 30 minutes).
     */
    fun shouldAskDropOffFeedback(
        movie: Movie,
        positionMillis: Long,
        durationMillis: Long,
        sessionWatchSeconds: Long,
        lastPromptedAt: Long,
        nowMillis: Long,
    ): Boolean {
        if (movie.id.isDeviceMovieId() || "直播" in movie.status) return false
        if (durationMillis < 5 * 60_000L || sessionWatchSeconds < 45L) return false
        val ratio = positionMillis.toFloat() / durationMillis.toFloat()
        if (ratio < 0.02f || ratio > 0.28f) return false
        if (lastPromptedAt > 0L && nowMillis - lastPromptedAt < 30 * 60_000L) return false
        return true
    }
}

internal object AiDailyPicksStore {
    private var revision by mutableIntStateOf(0)

    fun automatic(context: Context): Boolean = context.applicationContext
        .getSharedPreferences(AI_DAILY_PICKS_PREFS, Context.MODE_PRIVATE).getBoolean("auto_reasons", false)

    @Composable
    fun rememberAutomatic(): Boolean {
        val context = androidx.compose.ui.platform.LocalContext.current
        return remember(context, revision) { automatic(context) }
    }

    fun setAutomatic(context: Context, enabled: Boolean) {
        context.applicationContext.getSharedPreferences(AI_DAILY_PICKS_PREFS, Context.MODE_PRIVATE)
            .edit().putBoolean("auto_reasons", enabled).apply()
        clearReasons(context)
    }

    fun clearReasons(context: Context) {
        context.applicationContext.getSharedPreferences(AI_DAILY_PICKS_PREFS, Context.MODE_PRIVATE)
            .edit().remove("cache_key").remove("picks_json").apply()
        revision++
    }

    internal fun canRequest(automatic: Boolean, memory: Boolean, previous: String?, today: String) =
        automatic && memory && previous != today

    // Mark before dispatch so returning to the tab or a failed request cannot spend twice.
    @Synchronized
    private fun reserveToday(context: Context, day: String): Boolean {
        val prefs = context.applicationContext.getSharedPreferences(AI_DAILY_PICKS_PREFS, Context.MODE_PRIVATE)
        if (!canRequest(automatic(context), AiMemoryStore.readSnapshot(context).autoEnabled,
                prefs.getString("last_auto_day", null), day)) return false
        prefs.edit().putString("last_auto_day", day).apply()
        return true
    }

    fun loadCached(context: Context, dayKey: String, sourceId: String, offset: Int): List<AiDailyPick>? {
        val prefs = context.applicationContext.getSharedPreferences(AI_DAILY_PICKS_PREFS, Context.MODE_PRIVATE)
        if (prefs.getString("cache_key", "") != "$dayKey|$sourceId|$offset") return null
        val raw = prefs.getString("picks_json", null) ?: return null
        return runCatching {
            val arr = JSONArray(raw)
            buildList {
                for (i in 0 until arr.length()) {
                    val o = arr.optJSONObject(i) ?: continue
                    val id = o.optString("id").trim()
                    val title = o.optString("title").trim()
                    val reason = o.optString("reason").trim()
                    if (id.isNotBlank() && title.isNotBlank() && reason.isNotBlank()) {
                        add(AiDailyPick(id, title, o.optString("meta").trim(), reason, o.optBoolean("ai", false)))
                    }
                }
            }.takeIf { it.isNotEmpty() }
        }.getOrNull()
    }

    fun saveCached(context: Context, dayKey: String, sourceId: String, offset: Int, picks: List<AiDailyPick>) {
        val arr = JSONArray()
        picks.forEach { p ->
            arr.put(
                JSONObject()
                    .put("id", p.movieId)
                    .put("title", p.title)
                    .put("meta", p.meta)
                    .put("reason", p.reason)
                    .put("ai", p.aiEnhanced),
            )
        }
        val prefs = context.applicationContext.getSharedPreferences(AI_DAILY_PICKS_PREFS, Context.MODE_PRIVATE)
        prefs.edit()
            .putString("cache_key", "$dayKey|$sourceId|$offset")
            .putString("picks_json", arr.toString())
            .apply()
    }

    fun lastDropOffPromptAt(context: Context): Long =
        context.applicationContext.getSharedPreferences(AI_DAILY_PICKS_PREFS, Context.MODE_PRIVATE)
            .getLong("last_dropoff_at", 0L)

    fun markDropOffPrompted(context: Context, nowMillis: Long = System.currentTimeMillis()) {
        context.applicationContext.getSharedPreferences(AI_DAILY_PICKS_PREFS, Context.MODE_PRIVATE)
            .edit().putLong("last_dropoff_at", nowMillis).apply()
    }

    suspend fun enhanceWithMomo(
        context: Context,
        candidates: List<Movie>,
        recentWatched: List<String>,
        memories: List<AiMemoryItem>,
        persona: AiPersonaProfile,
    ): Map<String, String> = withContext(Dispatchers.IO) {
        val keyStore = AiKeyStore(context.applicationContext)
        if (!keyStore.configured || candidates.isEmpty()) return@withContext emptyMap()
        val apiKey = runCatching { keyStore.read() }.getOrNull().orEmpty()
        if (apiKey.isBlank()) return@withContext emptyMap()
        if (!reserveToday(context, LocalDate.now().toString())) return@withContext emptyMap()
        val (sys, user) = AiDailyPicksLogic.buildReasonsPrompt(persona, candidates, recentWatched, memories)
        val raw = runCatching {
            deepSeek.completeQuick(
                key = apiKey,
                prompt = user,
                maxTokens = 480,
                jsonObject = true,
                systemPrompt = sys,
                temperature = 0.78,
            )
        }.getOrDefault("")
        AiDailyPicksLogic.parseReasonsJson(raw, candidates)
    }
}

@Composable
internal fun MomoDailyReasonSetting(allowRecall: Boolean) {
    val context = androidx.compose.ui.platform.LocalContext.current
    val enabled = AiDailyPicksStore.rememberAutomatic()
    Column(Modifier.fillMaxWidth().clip(RoundedCornerShape(14.dp)).background(Theme.Glass.FieldFill)
        .padding(12.dp), verticalArrangement = Arrangement.spacedBy(5.dp)) {
        Row(verticalAlignment = Alignment.CenterVertically) {
            AppText("首页自动生成 AI 荐片理由", Modifier.weight(1f), style = Theme.Type.Label)
            AppText(if (enabled) "已开" else "已关", Modifier.clip(RoundedCornerShape(24.dp))
                .background(Theme.Colors.Accent.copy(alpha = .1f))
                .hapticClickable { AiDailyPicksStore.setAutomatic(context, !enabled) }
                .padding(horizontal = 14.dp, vertical = 14.dp), style = Theme.Type.Label, color = Theme.Colors.Accent)
        }
        AppText(if (!allowRecall) "记忆已暂停，首页只显示本机推荐。" else
            "默认关闭。开启后每天最多请求一次 DeepSeek，会发送候选片、最近片名和偏好记忆，可能产生费用。",
            style = Theme.Type.Caption, color = Theme.Colors.Secondary)
    }
}

@Composable
internal fun MomoDailyPicksSection(
    aiName: String,
    picks: List<AiDailyPick>,
    onOpenMovieId: (String) -> Unit,
    onRefresh: () -> Unit,
    onDismissPick: ((String) -> Unit)? = null,
) {
    if (picks.isEmpty()) return
    val accent = Theme.Colors.Accent
    val containerShape = RoundedCornerShape(20.dp)
    Column(
        Modifier
            .fillMaxWidth()
            .clip(containerShape)
            .background(Theme.Colors.Surface.copy(alpha = 0.88f))
            .background(Brush.verticalGradient(listOf(accent.copy(alpha = 0.09f), accent.copy(alpha = 0.01f))))
            .border(Theme.Space.Hairline, accent.copy(alpha = 0.22f), containerShape)
            .padding(14.dp),
        verticalArrangement = Arrangement.spacedBy(10.dp),
    ) {
        Row(
            Modifier.fillMaxWidth(),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(7.dp),
        ) {
            MomoOrb(Modifier.size(24.dp), animate = false)
            AppText("${aiName}今天想给你看", style = Theme.Type.Section, modifier = Modifier.weight(1f), maxLines = 1)
            AppText(
                "换三部",
                Modifier.hapticClickable(onClick = onRefresh).padding(horizontal = 6.dp, vertical = 4.dp),
                style = Theme.Type.Caption,
                color = accent,
            )
        }
        picks.forEach { pick ->
            val itemShape = RoundedCornerShape(14.dp)
            Column(
                Modifier
                    .fillMaxWidth()
                    .clip(itemShape)
                    .background(Theme.Glass.FieldFill)
                    .border(Theme.Space.Hairline, Theme.Colors.Border.copy(alpha = 0.4f), itemShape)
                    .hapticClickable { onOpenMovieId(pick.movieId) }
                    .padding(horizontal = 12.dp, vertical = 10.dp),
                verticalArrangement = Arrangement.spacedBy(4.dp),
            ) {
                Row(
                    Modifier.fillMaxWidth(),
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(6.dp),
                ) {
                    AppText("《${pick.title}》", style = Theme.Type.Label, modifier = Modifier.weight(1f), maxLines = 1)
                    if (pick.meta.isNotBlank()) {
                        AppText(pick.meta, style = Theme.Type.Micro, color = Theme.Colors.Secondary, maxLines = 1)
                    }
                    if (onDismissPick != null) {
                        AppText(
                            "×",
                            Modifier.hapticClickable { onDismissPick(pick.movieId) }.padding(horizontal = 4.dp),
                            style = Theme.Type.Micro,
                            color = Theme.Colors.Muted,
                        )
                    }
                }
                AppText(pick.reason, style = Theme.Type.Caption, color = Theme.Colors.Secondary, maxLines = 3)
            }
        }
    }
}

@Composable
internal fun AiDropOffCheckInBanner(
    aiName: String,
    candidate: AiDropOffCandidate,
    onPlotDislike: () -> Unit,
    onSourceLag: () -> Unit,
    onDismiss: () -> Unit,
    modifier: Modifier = Modifier,
) {
    val shape = RoundedCornerShape(20.dp)
    val accent = Theme.Colors.Accent
    Column(
        modifier
            .fillMaxWidth()
            .padding(horizontal = 16.dp, vertical = 10.dp)
            .clip(shape)
            .background(Theme.Colors.Surface)
            .border(Theme.Space.Hairline, accent.copy(alpha = 0.35f), shape)
            .padding(14.dp),
        verticalArrangement = Arrangement.spacedBy(10.dp),
    ) {
        Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(7.dp)) {
            AppIcon(AiSpark, Modifier.size(16.dp), tint = accent)
            AppText("${aiName}随口问一句", style = Theme.Type.Label, color = accent, modifier = Modifier.weight(1f))
            AppText("忽略", Modifier.hapticClickable(onClick = onDismiss).padding(horizontal = 6.dp, vertical = 2.dp),
                style = Theme.Type.Micro, color = Theme.Colors.Secondary)
        }
        AppText(
            "刚才看《${candidate.movie.title}》没多久就退出啦，是剧情没对上胃口，还是这个播放源太卡了？",
            style = Theme.Type.Caption,
        )
        Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            Box(
                Modifier
                    .weight(1f)
                    .heightIn(min = 38.dp)
                    .clip(RoundedCornerShape(12.dp))
                    .background(Theme.Glass.FieldFill)
                    .border(Theme.Space.Hairline, Theme.Colors.Border, RoundedCornerShape(12.dp))
                    .hapticClickable(onClick = onPlotDislike)
                    .padding(horizontal = 8.dp, vertical = 7.dp),
                contentAlignment = Alignment.Center,
            ) {
                AppText("剧情没意思", style = Theme.Type.Caption, color = Theme.Colors.Text)
            }
            Box(
                Modifier
                    .weight(1f)
                    .heightIn(min = 38.dp)
                    .clip(RoundedCornerShape(12.dp))
                    .background(accent.copy(alpha = 0.14f))
                    .border(Theme.Space.Hairline, accent.copy(alpha = 0.38f), RoundedCornerShape(12.dp))
                    .hapticClickable(onClick = onSourceLag)
                    .padding(horizontal = 8.dp, vertical = 7.dp),
                contentAlignment = Alignment.Center,
            ) {
                AppText("播放源太卡了", style = Theme.Type.Caption, color = accent)
            }
        }
    }
}
