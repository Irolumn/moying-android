/*
 * AI Viewing Diary (AI 观影日记) for Momo (墨墨).
 * Synthesizes personal viewing diaries from real watch chats, saved moment bookmarks,
 * and Momo's long-term memories. Excludes private local device videos.
 */
package com.moying.app

import android.content.Context
import android.os.Handler
import android.os.Looper
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.unit.dp
import androidx.compose.ui.window.Dialog
import androidx.compose.ui.window.DialogProperties
import java.time.Instant
import java.time.LocalDate
import java.time.ZoneId
import java.util.UUID
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import org.json.JSONArray
import org.json.JSONObject

internal const val AI_DIARIES_PREFS = "moying-ai-diaries"
internal const val AI_DIARY_MAX_ENTRIES = 60

@Immutable
internal data class AiViewingDiaryEntry(
    val id: String,
    val movieId: String,
    val workKey: String,
    val movieTitle: String,
    val movieMeta: String = "",
    val watchedDate: String = LocalDate.now().toString(),
    val body: String,
    val createdAt: Long = System.currentTimeMillis(),
    val updatedAt: Long = System.currentTimeMillis(),
)

/** Pure-Kotlin codec and prompt builder for AI Viewing Diaries (unit-testable). */
internal object AiViewingDiaryLogic {
    fun encode(entries: List<AiViewingDiaryEntry>): String {
        val arr = JSONArray()
        entries.take(AI_DIARY_MAX_ENTRIES).forEach { e ->
            arr.put(
                JSONObject()
                    .put("id", e.id)
                    .put("movieId", e.movieId)
                    .put("workKey", e.workKey)
                    .put("title", e.movieTitle)
                    .put("meta", e.movieMeta)
                    .put("date", e.watchedDate)
                    .put("body", e.body.take(4800))
                    .put("createdAt", e.createdAt)
                    .put("updatedAt", e.updatedAt),
            )
        }
        return arr.toString()
    }

    fun decode(raw: String?): List<AiViewingDiaryEntry> {
        if (raw.isNullOrBlank()) return emptyList()
        return runCatching {
            val arr = JSONArray(raw)
            buildList {
                for (i in 0 until arr.length()) {
                    val o = arr.optJSONObject(i) ?: continue
                    val id = o.optString("id").trim()
                    val title = o.optString("title").trim()
                    val body = o.optString("body").trim()
                    if (id.isBlank() || title.isBlank() || body.isBlank() || title == "本机视频") continue
                    add(
                        AiViewingDiaryEntry(
                            id = id,
                            movieId = o.optString("movieId").trim(),
                            workKey = o.optString("workKey").trim().ifBlank { title },
                            movieTitle = title,
                            movieMeta = o.optString("meta").trim(),
                            watchedDate = o.optString("date").trim().ifBlank { LocalDate.now().toString() },
                            body = body,
                            createdAt = o.optLong("createdAt", 0L),
                            updatedAt = o.optLong("updatedAt", 0L),
                        ),
                    )
                }
            }.distinctBy { it.id }.sortedByDescending { it.updatedAt }
        }.getOrDefault(emptyList())
    }

    fun buildDiaryRequest(
        persona: AiPersonaProfile,
        movieTitle: String,
        movieMeta: String,
        chatDigest: List<String>,
        bookmarks: List<MomentBookmark>,
        memories: List<AiMemoryItem>,
        watchedDate: String = LocalDate.now().toString(),
    ): Pair<String, String> {
        val name = persona.displayName
        val systemPrompt = aiCorePersonaPrompt(persona)
        val userPrompt = buildString {
            appendLine("${name}，请帮观众为《$movieTitle》整理一篇属于你们的个人观影日记（日期：$watchedDate）。")
            if (movieMeta.isNotBlank()) appendLine("影片资料：$movieMeta")
            appendLine()
            if (chatDigest.isNotEmpty()) {
                appendLine("【你们看这部片时真实聊过的内容】")
                chatDigest.take(12).forEach { appendLine("- $it") }
                appendLine()
            }
            if (bookmarks.isNotEmpty()) {
                appendLine("【观众保存过的精彩瞬间书签】")
                bookmarks.take(8).forEach { bm ->
                    appendLine("- ${bm.episodeName} ${formatTime(bm.positionMillis)}：「${bm.note.ifBlank { "精彩片段" }}」")
                }
                appendLine()
            }
            if (memories.isNotEmpty()) {
                appendLine("【与这部片或观众口味相关的真实记忆】")
                memories.take(8).forEach { m -> appendLine("- ${m.content}") }
                appendLine()
            }
            appendLine("写作要求：")
            appendLine("1. 自然融进：观众最喜欢的角色、印象深刻的场景或书签时刻、他当时的吐槽与感受、你自己对这部作品的真实看法，以及你们聊过的有趣话题。")
            appendLine("2. 严格只使用以上真实留存的记录；如果没有聊到某个维度（比如没聊过最喜欢的角色），不要凭空编造“你当时说最喜欢某某”，可以改为分享你自己的观察或留白。")
            appendLine("3. 语气像老朋友手写的一页观影手账，温柔真诚带点俏皮，自然分段，不要使用 **加粗**、### 标题、--- 分隔线等 Markdown 符号，末尾用「——$name」落款。")
        }
        return systemPrompt to userPrompt
    }
}

internal object AiViewingDiaryStore {
    private val mainHandler = Handler(Looper.getMainLooper())
    var revision by mutableIntStateOf(0)
        private set

    private fun notifyChanged() {
        if (Looper.myLooper() == Looper.getMainLooper()) revision++
        else mainHandler.post { revision++ }
    }

    fun readAll(context: Context): List<AiViewingDiaryEntry> {
        val prefs = context.applicationContext.getSharedPreferences(AI_DIARIES_PREFS, Context.MODE_PRIVATE)
        return AiViewingDiaryLogic.decode(prefs.getString("entries", null))
    }

    @Composable
    fun rememberAll(): List<AiViewingDiaryEntry> {
        val ctx = LocalContext.current.applicationContext
        val rev = revision
        return remember(ctx, rev) { readAll(ctx) }
    }

    fun saveEntry(context: Context, entry: AiViewingDiaryEntry) {
        if (entry.movieTitle.isBlank() || entry.movieTitle == "本机视频" || entry.body.isBlank()) return
        val prefs = context.applicationContext.getSharedPreferences(AI_DIARIES_PREFS, Context.MODE_PRIVATE)
        synchronized(this) {
            val current = AiViewingDiaryLogic.decode(prefs.getString("entries", null))
            val existing = current.firstOrNull {
                it.workKey.equals(entry.workKey, ignoreCase = true) ||
                    it.movieTitle.equals(entry.movieTitle, ignoreCase = true)
            }
            val merged = if (existing != null) {
                entry.copy(id = existing.id, createdAt = existing.createdAt, updatedAt = System.currentTimeMillis())
            } else entry
            val next = (listOf(merged) + current.filterNot { it.id == merged.id }).take(AI_DIARY_MAX_ENTRIES)
            prefs.edit().putString("entries", AiViewingDiaryLogic.encode(next)).apply()
        }
        notifyChanged()
    }

    fun deleteEntry(context: Context, id: String) {
        val prefs = context.applicationContext.getSharedPreferences(AI_DIARIES_PREFS, Context.MODE_PRIVATE)
        synchronized(this) {
            val next = AiViewingDiaryLogic.decode(prefs.getString("entries", null)).filterNot { it.id == id }
            prefs.edit().putString("entries", AiViewingDiaryLogic.encode(next)).apply()
        }
        notifyChanged()
    }

    fun annualSnippets(context: Context, year: Int): List<String> {
        if (!AiMemoryStore.readSnapshot(context).autoEnabled) return emptyList()
        val zone = ZoneId.systemDefault()
        return readAll(context)
            .filter { entry ->
                val y = entry.watchedDate.take(4).toIntOrNull()
                    ?: if (entry.updatedAt > 0L) Instant.ofEpochMilli(entry.updatedAt).atZone(zone).year else 0
                y == year
            }
            .take(6)
            .map { e -> "《${e.movieTitle}》（${e.watchedDate}）：${e.body.replace('\n', ' ').take(110)}" }
    }

    /** Generates and saves an AI Viewing Diary for [movie] using DeepSeek + full Momo persona. */
    suspend fun generateAndSave(
        context: Context,
        movie: Movie,
        persona: AiPersonaProfile = AiPersonaStore.read(context),
    ): Result<AiViewingDiaryEntry> = withContext(Dispatchers.IO) {
        if (movie.id.isDeviceMovieId() || movie.title == "本机视频") {
            return@withContext Result.failure(AiProblem("本机私密视频不生成在线观影日记。"))
        }
        val keyStore = AiKeyStore(context.applicationContext)
        if (!keyStore.configured) {
            return@withContext Result.failure(AiProblem("还没有配置 DeepSeek API Key，请先在墨墨聊天右上角设置密钥。"))
        }
        val apiKey = runCatching { keyStore.read() }.getOrNull().orEmpty()
        if (apiKey.isBlank()) {
            return@withContext Result.failure(AiProblem("无法读取密钥，请重新设置 DeepSeek API Key。"))
        }
        val workKey = movie.workKey()
        val meta = buildAiMovieMeta(movie)
        val memSnapshot = AiMemoryStore.readSnapshot(context)
        val chatDigest = if (memSnapshot.autoEnabled) AiMemoryStore.collectMovieChatDigest(context, movie.title, workKey) else emptyList()
        val bookmarks = MomentBookmarksStore.get(context).bookmarks
            .filter { it.movieId == movie.id || it.movieTitle.equals(movie.title, ignoreCase = true) }
        val relevantMemories = if (memSnapshot.autoEnabled) {
            retrieveRelevantMemories(memSnapshot.items, movie.title, movie.title, meta, limit = 8)
        } else emptyList()
        val todayStr = LocalDate.now().toString()
        val (sysPrompt, userPrompt) = AiViewingDiaryLogic.buildDiaryRequest(
            persona = persona,
            movieTitle = movie.title,
            movieMeta = meta,
            chatDigest = chatDigest,
            bookmarks = bookmarks,
            memories = relevantMemories,
            watchedDate = todayStr,
        )
        val raw = runCatching {
            deepSeek.completeQuick(
                key = apiKey,
                prompt = userPrompt,
                maxTokens = 1600,
                jsonObject = false,
                systemPrompt = sysPrompt,
                temperature = 0.76,
            )
        }.getOrDefault("")
        val clean = formatAiDisplayText(raw)
        if (clean.isBlank()) {
            return@withContext Result.failure(AiProblem("这次没收到${persona.displayName}的回信，请检查网络或密钥后重试。"))
        }
        val entry = AiViewingDiaryEntry(
            id = "diary_" + UUID.randomUUID().toString().replace("-", "").take(10),
            movieId = movie.id,
            workKey = workKey,
            movieTitle = movie.title,
            movieMeta = meta,
            watchedDate = todayStr,
            body = clean,
        )
        saveEntry(context, entry)
        Result.success(entry)
    }
}

@Composable
internal fun AiViewingDiaryLink(count: Int, onOpen: () -> Unit) {
    val accent = Theme.Colors.Accent
    val aiName = AiPersonaStore.rememberCurrent().displayName
    val shape = RoundedCornerShape(18.dp)
    Row(
        Modifier
            .fillMaxWidth()
            .clip(shape)
            .background(Theme.Colors.Surface)
            .background(Brush.horizontalGradient(listOf(accent.copy(alpha = .08f), accent.copy(alpha = .01f))))
            .border(Theme.Space.Hairline, Theme.Colors.Border.copy(alpha = .55f), shape)
            .hapticClickable(onClick = onOpen)
            .padding(horizontal = 16.dp, vertical = 12.dp),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(10.dp),
    ) {
        AppIcon(Theme.IconPaths.Bookmark, Modifier.size(19.dp), tint = accent)
        Column(Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(2.dp)) {
            AppText("${aiName}的观影日记", style = Theme.Type.Section)
            AppText(
                if (count > 0) "已沉淀 $count 篇观影回忆，随时重温聊过的角色与桥段"
                else "看完一部片后，让${aiName}把你们聊过的感动和吐槽写成日记",
                style = Theme.Type.Caption,
                color = Theme.Colors.Secondary,
                maxLines = 1,
            )
        }
        AppText(if (count > 0) "$count 篇" else "写一篇", style = Theme.Type.Label, color = accent)
        AppIcon(Theme.IconPaths.Chevron, Modifier.size(15.dp), tint = accent)
    }
}

@Composable
internal fun AiViewingDiaryDialog(
    repository: MovieRepository?,
    focusMovie: Movie? = null,
    onOpenMovie: ((String) -> Unit)? = null,
    onDismiss: () -> Unit,
) {
    val context = LocalContext.current.applicationContext
    val scope = rememberCoroutineScope()
    val entries = AiViewingDiaryStore.rememberAll()
    val persona = AiPersonaStore.rememberCurrent()
    val aiName = persona.displayName
    var selectedId by remember {
        mutableStateOf(
            focusMovie?.let { fm ->
                entries.firstOrNull {
                    it.workKey.equals(fm.workKey(), ignoreCase = true) ||
                        it.movieTitle.equals(fm.title, ignoreCase = true)
                }?.id
            },
        )
    }
    var generatingTitle by remember { mutableStateOf<String?>(null) }
    var errorText by remember { mutableStateOf<String?>(null) }
    var confirmDeleteId by remember { mutableStateOf<String?>(null) }

    val candidateMovie = remember(focusMovie, repository) {
        focusMovie?.takeUnless { it.id.isDeviceMovieId() }
            ?: repository?.history
                ?.filterNot { it.movieId.isDeviceMovieId() }
                ?.sortedByDescending { it.watchedAt }
                ?.firstNotNullOfOrNull { repository.getMovie(it.movieId) }
    }

    fun writeFor(target: Movie) {
        if (generatingTitle != null) return
        generatingTitle = target.title
        errorText = null
        scope.launch {
            try {
                val res = AiViewingDiaryStore.generateAndSave(context, target, persona)
                res.onSuccess { saved -> selectedId = saved.id }
                    .onFailure { err -> errorText = err.message ?: "生成失败，请稍后重试。" }
            } catch (c: CancellationException) {
                throw c
            } finally {
                generatingTitle = null
            }
        }
    }

    ColorOs17Dialog(onDismissRequest = onDismiss, properties = DialogProperties(usePlatformDefaultWidth = false)) { animateDismiss ->
        CompositionLocalProvider(LocalVideoBackdrop provides null, LocalAmbientBackdrop provides null) {
            val shape = RoundedCornerShape(26.dp)
            val selected = entries.firstOrNull { it.id == selectedId }
            Column(
                Modifier
                    .padding(horizontal = 14.dp, vertical = 18.dp)
                    .widthIn(max = 510.dp)
                    .fillMaxWidth()
                    .fillMaxHeight(.88f)
                    .clip(shape)
                    .background(Theme.Colors.Background)
                    .border(Theme.Space.Hairline, Theme.Colors.Border, shape),
            ) {
                Row(
                    Modifier.fillMaxWidth().padding(start = 20.dp, end = 8.dp, top = 10.dp, bottom = 6.dp),
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    if (selected != null) {
                        AppText(
                            "‹ 全部",
                            Modifier.hapticClickable { selectedId = null }.padding(end = 10.dp, top = 6.dp, bottom = 6.dp),
                            style = Theme.Type.Label,
                            color = Theme.Colors.Accent,
                        )
                    }
                    AppText(
                        selected?.let { "《${it.movieTitle}》" } ?: "${aiName}的观影日记",
                        Modifier.weight(1f),
                        style = Theme.Type.Title,
                        maxLines = 1,
                    )
                    IconAction("关闭观影日记", Theme.IconPaths.Close, animateDismiss)
                }
                FilmDivider()
                Column(
                    Modifier.weight(1f).fillMaxWidth().verticalScroll(rememberScrollState()).padding(18.dp),
                    verticalArrangement = Arrangement.spacedBy(14.dp),
                ) {
                    errorText?.let {
                        AppText(it, style = Theme.Type.Caption, color = Theme.Colors.Danger)
                    }
                    if (selected != null) {
                        AppText(
                            listOf(selected.watchedDate, selected.movieMeta).filter { it.isNotBlank() }.joinToString(" · "),
                            style = Theme.Type.Caption,
                            color = Theme.Colors.Secondary,
                        )
                        AppText(selected.body, style = Theme.Type.Body)
                        Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                            val movieObj = repository?.getMovie(selected.movieId)
                                ?: focusMovie?.takeIf { it.title == selected.movieTitle }
                            if (movieObj != null) {
                                ActionButton(
                                    if (generatingTitle != null) "正在重写…" else "重新润色",
                                    { writeFor(movieObj) },
                                    Modifier.weight(1f),
                                    primary = false,
                                    enabled = generatingTitle == null,
                                )
                            }
                            if (onOpenMovie != null && selected.movieId.isNotBlank() && repository?.getMovie(selected.movieId) != null) {
                                ActionButton("重温影片", { onDismiss(); onOpenMovie(selected.movieId) }, Modifier.weight(1f))
                            }
                        }
                        if (confirmDeleteId == selected.id) {
                            Row(
                                Modifier
                                    .fillMaxWidth()
                                    .clip(RoundedCornerShape(14.dp))
                                    .background(Theme.Colors.Danger.copy(alpha = 0.08f))
                                    .padding(12.dp),
                                verticalAlignment = Alignment.CenterVertically,
                                horizontalArrangement = Arrangement.SpaceBetween,
                            ) {
                                AppText("确认删除这篇观影日记？", style = Theme.Type.Caption, color = Theme.Colors.Danger)
                                Row(horizontalArrangement = Arrangement.spacedBy(10.dp)) {
                                    AppText("取消", Modifier.hapticClickable { confirmDeleteId = null }.padding(6.dp),
                                        style = Theme.Type.Label, color = Theme.Colors.Secondary)
                                    AppText("删除", Modifier.hapticClickable {
                                        AiViewingDiaryStore.deleteEntry(context, selected.id)
                                        confirmDeleteId = null
                                        selectedId = null
                                    }.padding(6.dp), style = Theme.Type.Label, color = Theme.Colors.Danger)
                                }
                            }
                        } else {
                            AppText(
                                "删除这篇日记",
                                Modifier.hapticClickable { confirmDeleteId = selected.id }.padding(vertical = 6.dp),
                                style = Theme.Type.Caption,
                                color = Theme.Colors.Secondary,
                            )
                        }
                    } else {
                        if (candidateMovie != null) {
                            val alreadyHas = entries.any { it.movieTitle.equals(candidateMovie.title, ignoreCase = true) }
                            ActionButton(
                                label = when {
                                    generatingTitle != null -> "${aiName}正在写《${generatingTitle!!.take(10)}》…"
                                    alreadyHas -> "更新《${candidateMovie.title.take(12)}》的观影日记"
                                    else -> "为《${candidateMovie.title.take(12)}》写一篇观影日记"
                                },
                                onClick = { writeFor(candidateMovie) },
                                modifier = Modifier.fillMaxWidth(),
                                enabled = generatingTitle == null,
                            )
                        }
                        if (entries.isEmpty()) {
                            Column(
                                Modifier.fillMaxWidth().padding(vertical = 28.dp),
                                horizontalAlignment = Alignment.CenterHorizontally,
                                verticalArrangement = Arrangement.spacedBy(8.dp),
                            ) {
                                AppIcon(AiSpark, Modifier.size(28.dp), tint = Theme.Colors.Accent)
                                AppText("日记本还是空的", style = Theme.Type.Section)
                                AppText(
                                    "看完一部作品，或在播放页跟${aiName}聊完剧情后，点上方按钮或对${aiName}说「写一篇观影日记」，它会把你喜欢的角色、吐槽与感动都记下来。",
                                    style = Theme.Type.Caption,
                                    color = Theme.Colors.Secondary,
                                )
                            }
                        } else {
                            entries.forEach { entry ->
                                val cardShape = RoundedCornerShape(16.dp)
                                Column(
                                    Modifier
                                        .fillMaxWidth()
                                        .clip(cardShape)
                                        .background(Theme.Glass.FieldFill)
                                        .border(Theme.Space.Hairline, Theme.Colors.Border.copy(alpha = 0.45f), cardShape)
                                        .hapticClickable { selectedId = entry.id }
                                        .padding(14.dp),
                                    verticalArrangement = Arrangement.spacedBy(6.dp),
                                ) {
                                    Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.SpaceBetween, verticalAlignment = Alignment.CenterVertically) {
                                        AppText("《${entry.movieTitle}》", style = Theme.Type.Section, maxLines = 1, modifier = Modifier.weight(1f))
                                        AppText(entry.watchedDate, style = Theme.Type.Micro, color = Theme.Colors.Secondary)
                                    }
                                    AppText(
                                        entry.body.replace('\n', ' '),
                                        style = Theme.Type.Caption,
                                        color = Theme.Colors.Secondary,
                                        maxLines = 3,
                                    )
                                }
                            }
                        }
                    }
                }
            }
        }
    }
}
