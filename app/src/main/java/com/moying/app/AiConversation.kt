package com.moying.app

import android.content.Context
import android.graphics.Bitmap
import android.util.Base64
import androidx.compose.runtime.*
import androidx.compose.ui.platform.LocalContext
import java.io.ByteArrayOutputStream
import java.io.IOException
import java.net.SocketTimeoutException
import kotlinx.coroutines.*

private val deepSeek by lazy { DeepSeekClient() }
// Process-scoped background scope so tab switches or panel closes never kill in-flight memory saves.
private val aiMemoryBackgroundScope by lazy { CoroutineScope(SupervisorJob() + Dispatchers.IO) }

internal suspend fun VideoFrameCapturer.aiFrame(): String {
    val failed = AiProblem("没有取到这一帧，请等画面稳定后重试，或关闭「附画面」。")
    val bitmap = withTimeoutOrNull(1800) { captureFrame(896, 504) } ?: throw failed
    return try {
        withContext(Dispatchers.Default) {
            val output = ByteArrayOutputStream()
            if (!bitmap.compress(Bitmap.CompressFormat.JPEG, 80, output)) throw failed
            Base64.encodeToString(output.toByteArray(), Base64.NO_WRAP)
        }
    } finally {
        bitmap.recycle()
    }
}

@Composable
internal fun rememberAiConversation(id: String, persistKey: String? = null): AiConversation = key(id, persistKey) {
    val context = LocalContext.current.applicationContext
    val scope = rememberCoroutineScope()
    remember { AiConversation(AiKeyStore(context), scope, appContext = context, persistKey = persistKey) }
}

// Owned above the tab so switching to details or fullscreen does not lose this episode's chat.
// Replacing the playback key disposes its scope, cancelling both frame capture and HTTP.
internal class AiConversation(
    val store: AiKeyStore,
    private val scope: CoroutineScope,
    private val appContext: Context? = null,
    private val persistKey: String? = null,
    private val client: () -> DeepSeekClient = { deepSeek },
) {
    var draft by mutableStateOf("")
    var includeFrame by mutableStateOf(false)
    var useHistory by mutableStateOf(true)
    var webSearch by mutableStateOf(true)
    var deepThinking by mutableStateOf(true)
    var turns by mutableStateOf(listOf<AiTurn>())
        private set
    var sessionSummary by mutableStateOf("")
        private set
    var pending by mutableStateOf<AiTurn?>(null)
        private set
    // Isolated high-frequency streaming channels so 60/120Hz text updates never recompose AiChatPane or historical turns.
    var liveReasoning by mutableStateOf("")
        private set
    var liveAnswer by mutableStateOf("")
        private set
    var searchingQuery by mutableStateOf<String?>(null)
        private set
    var error by mutableStateOf<String?>(null)
        private set
    private var job: Job? = null
    private var maintenanceJob: Job? = null
    private var summarizedTurnCount = 0

    init {
        val ctx = appContext
        val key = persistKey
        if (ctx != null && !key.isNullOrBlank()) {
            val saved = AiMemoryStore.loadSession(ctx, key)
            if (saved.turns.isNotEmpty() || saved.summary.isNotBlank()) {
                turns = saved.turns
                sessionSummary = saved.summary
                summarizedTurnCount = (saved.turns.size - 4).coerceAtLeast(0)
            }
        }
    }

    fun send(
        question: String,
        films: List<String>,
        scene: AiScene?,
        persona: AiPersonaProfile = AiPersonaProfile(),
        watchSignals: List<String> = emptyList(),
        capture: suspend () -> String,
    ) {
        if (pending != null || question.isBlank()) return
        val turn = AiTurn(question.trim().take(600), "", scene, scene != null && includeFrame)
        val history = if (useHistory && scene == null) films else emptyList()
        val signals = if (useHistory && scene == null) watchSignals else emptyList()
        val memory = aiMemory(turns, scene)
        val enableSearch = webSearch
        val enableThinking = deepThinking
        val aiName = persona.displayName
        val currentSummary = sessionSummary
        val snapshot = appContext?.let { AiMemoryStore.readSnapshot(it) }
        val retrieved = if (snapshot != null && snapshot.items.isNotEmpty()) {
            formatMemoriesForPrompt(
                retrieveRelevantMemories(
                    items = snapshot.items,
                    query = turn.question,
                    currentMovieTitle = scene?.title.orEmpty(),
                    currentMovieMeta = scene?.meta.orEmpty(),
                    limit = 8,
                ),
            )
        } else emptyList()
        val assessment = assessAiEmotion(
            question = turn.question,
            recentTurnCount = memory.size,
            watching = scene != null,
        )
        val initialSteps = mutableListOf<String>()
        if (retrieved.isNotEmpty()) {
            initialSteps += "召回 ${retrieved.size} 条长期记忆 · 情绪判定：${assessment.cue.label}"
        }
        val canPrewarmDossier = appContext != null &&
            enableSearch &&
            scene != null &&
            scene.title.isNotBlank() &&
            scene.title != "本机视频"
        val cachedDossier = if (canPrewarmDossier) {
            AiWebSearch.peekCachedFilmDossier(
                rawTitle = scene!!.title,
                episode = scene.episode,
                metaHint = scene.meta,
            )
        } else null
        if (cachedDossier != null && cachedDossier.summaryText.isNotBlank()) {
            val shortTitle = scene!!.title.take(12)
            val epSuffix = scene.episode?.let { "第${it}集" }.orEmpty()
            initialSteps += "跨站预研《$shortTitle》${epSuffix}剧情与角色资料（${cachedDossier.summaryText.length} 字）"
        }
        val baseMemoryContext = AiMemoryContext(
            relevantMemories = retrieved,
            sessionSummary = currentSummary,
            watchSignals = signals,
            bondStage = snapshot?.bond?.describeStage().orEmpty(),
            emotionAnchor = buildAiEmotionAnchor(
                assessment = assessment,
                aiName = aiName,
                customPersonaActive = persona.customPrompt.isNotBlank(),
            ),
        )
        error = null
        searchingQuery = null
        liveReasoning = ""
        liveAnswer = ""
        pending = turn.copy(steps = initialSteps.toList())
        draft = ""
        job = scope.launch {
            fun updatePending(transform: (AiTurn) -> AiTurn) {
                val current = pending ?: return
                pending = transform(current)
            }
            try {
                val frame = if (turn.withFrame) capture() else null
                if (frame != null) {
                    initialSteps += "已截取当前播放画面帧"
                    updatePending { it.copy(steps = initialSteps.toList()) }
                }
                val key = withContext(Dispatchers.IO) {
                    try { store.read() } catch (_: Exception) {
                        throw AiProblem("无法读取密钥，请重新设置 DeepSeek API Key。")
                    }
                }
                val filmDossierText = if (cachedDossier != null) {
                    cachedDossier.summaryText
                } else if (canPrewarmDossier) {
                    val shortTitle = scene!!.title.take(12)
                    val epSuffix = scene.episode?.let { "第${it}集" }.orEmpty()
                    searchingQuery = "翻看《$shortTitle》${epSuffix}剧情与角色资料"
                    val fetched = runCatching {
                        AiWebSearch.fetchFilmDossier(
                            rawTitle = scene.title,
                            episode = scene.episode,
                            metaHint = scene.meta,
                        )
                    }.getOrNull()
                    searchingQuery = null
                    if (fetched != null && fetched.summaryText.isNotBlank()) {
                        initialSteps += "跨站预研《$shortTitle》${epSuffix}剧情与角色资料（${fetched.summaryText.length} 字）"
                        updatePending { it.copy(steps = initialSteps.toList()) }
                    }
                    fetched?.summaryText.orEmpty()
                } else ""
                val memoryContext = baseMemoryContext.copy(filmDossier = filmDossierText)
                val latestRawReasoning = java.util.concurrent.atomic.AtomicReference("")
                val latestCleanReasoning = java.util.concurrent.atomic.AtomicReference<String?>(null)
                var reasoningFlushJob: Job? = null
                var latestRawAnswer = ""
                client().reply(
                    key = key,
                    question = turn.question,
                    films = history,
                    scene = scene,
                    frame = frame,
                    past = memory,
                    webSearch = enableSearch,
                    persona = persona,
                    memory = memoryContext,
                    thinking = enableThinking,
                    onReasoning = { r ->
                        // Sanitize on Dispatchers.IO so the Main thread never runs Regex during 60/120Hz frames.
                        latestRawReasoning.set(r)
                        val cleaned = formatAiDisplayText(r, streaming = true)
                        latestCleanReasoning.set(cleaned)
                        if (reasoningFlushJob?.isActive != true) {
                            reasoningFlushJob = scope.launch {
                                val latest = latestCleanReasoning.getAndSet(null) ?: return@launch
                                if (latest.length >= liveReasoning.length) {
                                    liveReasoning = latest
                                }
                            }
                        }
                    },
                    onStep = { step ->
                        scope.launch {
                            if (step.isNotBlank() && step != initialSteps.lastOrNull()) {
                                initialSteps += step
                                updatePending { it.copy(steps = initialSteps.toList()) }
                            }
                        }
                    },
                    onSearching = { q -> scope.launch { searchingQuery = q } },
                ).collect { rawAns ->
                    searchingQuery = null
                    latestRawAnswer = rawAns
                    val trailingReason = latestCleanReasoning.getAndSet(null)
                    if (trailingReason != null && trailingReason.length >= liveReasoning.length) {
                        liveReasoning = trailingReason
                    }
                    val cleanedAns = formatAiDisplayText(rawAns, streaming = true)
                    if (cleanedAns.isNotEmpty() && cleanedAns != liveAnswer) {
                        liveAnswer = cleanedAns
                    }
                }
                val finalReasonRaw = latestRawReasoning.get().orEmpty()
                val reply = (pending ?: turn).copy(
                    answer = latestRawAnswer,
                    reasoning = finalReasonRaw,
                )
                // A rewind starts a new branch. Do not feed future dialogue back into following turns.
                val updatedTurns = (turns.filter { scene == null || (it.scene?.position ?: 0) <= scene.position } + reply).takeLast(16)
                turns = updatedTurns
                searchingQuery = null
                liveReasoning = ""
                liveAnswer = ""
                pending = null

                val ctx = appContext
                val pKey = persistKey
                val isPrivateLocalVideo = scene?.title == "本机视频" || pKey == null
                if (ctx != null && !pKey.isNullOrBlank()) {
                    AiMemoryStore.saveSession(ctx, pKey, updatedTurns, sessionSummary)
                }
                if (ctx != null && !isPrivateLocalVideo) {
                    AiMemoryStore.recordChatTurn(ctx, scene?.title)
                    scheduleMemoryMaintenance(
                        ctx = ctx,
                        pKey = pKey,
                        apiKey = key,
                        latestTurn = reply,
                        allTurns = updatedTurns,
                        movieTitle = scene?.title.orEmpty(),
                        movieMeta = scene?.meta.orEmpty(),
                    )
                }
            } catch (cancelled: CancellationException) {
                searchingQuery = null
                liveReasoning = ""
                liveAnswer = ""
                throw cancelled
            } catch (e: Exception) {
                ensureActive()
                error = when (e) {
                    is AiProblem -> e.hint
                    is SocketTimeoutException -> "${aiName}等回复超时了，请稍后再发一次。"
                    is IOException -> "连接 DeepSeek 失败，请检查网络后再试。"
                    else -> "无法读取${aiName}回复，请稍后再试。"
                }
                draft = turn.question
                searchingQuery = null
                liveReasoning = ""
                liveAnswer = ""
                pending = null
            }
        }
    }

    private fun scheduleMemoryMaintenance(
        ctx: Context,
        pKey: String?,
        apiKey: String,
        latestTurn: AiTurn,
        allTurns: List<AiTurn>,
        movieTitle: String,
        movieMeta: String,
    ) {
        val currentClient = client()
        val prevSummary = sessionSummary
        val prevSummarizedCount = summarizedTurnCount
        maintenanceJob = aiMemoryBackgroundScope.launch {
            runCatching {
                val snapshot = AiMemoryStore.readSnapshot(ctx)
                // 1. Fold older turns beyond the 4-turn verbatim window into a rolling summary
                val olderCount = (allTurns.size - 4).coerceAtLeast(0)
                if (olderCount > prevSummarizedCount && (olderCount - prevSummarizedCount >= 2 || prevSummary.isBlank())) {
                    val dropped = allTurns.subList(prevSummarizedCount.coerceAtMost(olderCount), olderCount)
                    if (dropped.isNotEmpty()) {
                        val prompt = buildRollingSummaryPrompt(prevSummary, dropped, movieTitle)
                        val newSummary = withTimeoutOrNull(15_000L) {
                            currentClient.completeQuick(apiKey, prompt, maxTokens = 280, jsonObject = false)
                        }.orEmpty().trim().take(AI_SESSION_SUMMARY_MAX)
                        if (newSummary.isNotBlank()) {
                            summarizedTurnCount = olderCount
                            withContext(Dispatchers.Main.immediate) {
                                sessionSummary = newSummary
                            }
                            if (!pKey.isNullOrBlank()) {
                                AiMemoryStore.saveSession(ctx, pKey, allTurns, newSummary)
                            }
                        }
                    }
                }
                // 2. Mem0-style asynchronous long-term fact extraction (uses recent 4-turn window + JSON mode)
                if (snapshot.autoEnabled && shouldExtractMemoriesForTurn(latestTurn.question, allTurns.size)) {
                    val extractPrompt = buildMemoryExtractionPrompt(
                        existing = snapshot.items,
                        recentTurns = allTurns.takeLast(4),
                        movieTitle = movieTitle,
                        movieMeta = movieMeta,
                    )
                    val rawJson = withTimeoutOrNull(15_000L) {
                        currentClient.completeQuick(apiKey, extractPrompt, maxTokens = 420, jsonObject = true)
                    }.orEmpty()
                    val ops = parseAiMemoryOpsJson(rawJson)
                    if (ops.isNotEmpty()) {
                        AiMemoryStore.applyOps(ctx, ops)
                    } else {
                        // Fallback: ensure multi-turn movie discussions leave a baseline film memory
                        buildFallbackMovieMemoryOp(snapshot.items, movieTitle, movieMeta, allTurns)?.let { fallbackOp ->
                            AiMemoryStore.applyOps(ctx, listOf(fallbackOp))
                        }
                    }
                }
            }
        }
    }

    fun stop() {
        job?.cancel()
        draft = pending?.question ?: draft
        searchingQuery = null
        liveReasoning = ""
        liveAnswer = ""
        pending = null
    }

    fun clear() {
        stop()
        maintenanceJob?.cancel()
        turns = emptyList()
        sessionSummary = ""
        summarizedTurnCount = 0
        draft = ""
        error = null
        val ctx = appContext
        val pKey = persistKey
        if (ctx != null && !pKey.isNullOrBlank()) {
            AiMemoryStore.saveSession(ctx, pKey, emptyList(), "")
        }
    }
}
