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
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock

internal val deepSeek by lazy { DeepSeekClient() }
// Process-scoped background scope so tab switches or panel closes never kill in-flight memory saves.
private val aiMemoryBackgroundScope by lazy { CoroutineScope(SupervisorJob() + Dispatchers.Main.immediate) }
private val maintenanceLock = Mutex()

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
    val chat = remember { AiConversation(AiKeyStore(context), scope, appContext = context, persistKey = persistKey) }
    LaunchedEffect(chat, AiMemoryStore.generation) { chat.syncMemoryMode() }
    chat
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
    var useHistory by mutableStateOf(
        if (persistKey == "search" && appContext != null) MomoPetSettings(appContext).allowHistory else true
    )
    var webSearch by mutableStateOf(true)
    var deepThinking by mutableStateOf(true)
    var turns by mutableStateOf(listOf<AiTurn>())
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
    var pendingConfirmation by mutableStateOf<AiPendingConfirmation?>(null)
        private set
    var error by mutableStateOf<String?>(null)
        private set
    private var job: Job? = null
    private var confirmationDeferred: CompletableDeferred<Boolean>? = null
    private var generation = AiMemoryStore.generation
    private var request = 0L

    fun resolveConfirmation(approved: Boolean) {
        val waiter = confirmationDeferred
        confirmationDeferred = null
        pendingConfirmation = null
        waiter?.complete(approved)
    }

    init {
        turns = restoredSession()?.turns.orEmpty()
    }

    private fun restoredSession(): AiSessionState? {
        val ctx = appContext ?: return null
        val key = persistKey ?: return null
        if (!AiMemoryStore.readSnapshot(ctx).autoEnabled) return null
        return AiMemoryStore.loadSession(ctx, key)
    }

    fun syncMemoryMode() {
        if (generation == AiMemoryStore.generation) return
        generation = AiMemoryStore.generation
        stop()
        error = null
        turns = restoredSession()?.turns.orEmpty()
    }

    fun send(
        question: String,
        films: List<String>,
        scene: AiScene?,
        persona: AiPersonaProfile = AiPersonaProfile(),
        watchSignals: List<String> = emptyList(),
        appToolHost: AiAppToolHost? = null,
        capture: suspend () -> String,
    ) {
        syncMemoryMode()
        if (pending != null || question.isBlank()) return
        val ticket = ++request
        val epoch = generation
        fun current() = request == ticket && epoch == AiMemoryStore.generation
        val snapshot = appContext?.let { AiMemoryStore.readSnapshot(it) }?.takeIf { it.autoEnabled }
        val canSave = appContext != null && snapshot != null && scene?.title != "本机视频" && !persistKey.isNullOrBlank()
        val state = if (canSave) AiMemoryStore.loadSession(appContext, persistKey) else AiSessionState(turns)
        val turn = AiTurn(question.trim().take(600), "", scene, scene != null && includeFrame,
            sentYear = java.time.LocalDate.now().year,
            number = maxOf(state.through, state.turns.lastOrNull()?.number ?: 0L) + 1L)
        val history = if (useHistory && scene == null) films else emptyList()
        val signals = if (useHistory && scene == null) watchSignals else emptyList()
        val safe = state.canUseSummary(scene)
        val memory = aiMemory(state.turns, scene, if (canSave && safe) state.through else null)
        val enableSearch = webSearch
        val enableThinking = deepThinking
        val aiName = persona.displayName
        val spoilers = asksForSpoilers(turn.question)
        val currentSummary = if (safe || spoilers) state.summary else ""
        val retrieved = if (snapshot != null && snapshot.items.isNotEmpty()) {
            formatMemoriesForPrompt(
                retrieveRelevantMemories(
                    items = snapshot.items.filter { spoilers || it.visibleAt(scene) },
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
                if (!current()) return
                val current = pending ?: return
                pending = transform(current)
            }
            try {
                val frame = if (turn.withFrame) capture() else null
                ensureActive()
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
                    ensureActive()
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
                val collectedMovieCards = mutableListOf<AiMovieCard>()
                val collectedBookmarkCards = mutableListOf<AiBookmarkCard>()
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
                    appToolHost = appToolHost,
                    onConfirmTool = { cfm ->
                        withContext(Dispatchers.Main.immediate) {
                            if (!current() || pending == null) return@withContext false
                            val deferred = CompletableDeferred<Boolean>()
                            confirmationDeferred?.complete(false)
                            confirmationDeferred = deferred
                            pendingConfirmation = cfm
                            try {
                                deferred.await()
                            } catch (e: CancellationException) {
                                if (confirmationDeferred === deferred) {
                                    confirmationDeferred = null
                                    pendingConfirmation = null
                                }
                                throw e
                            }
                        }
                    },
                    onMovieCards = { cards ->
                        scope.launch {
                            if (!current() || pending == null) return@launch
                            cards.forEach { card ->
                                if (collectedMovieCards.none { it.movieId == card.movieId }) {
                                    collectedMovieCards += card
                                }
                            }
                            updatePending { it.copy(movieCards = collectedMovieCards.take(6)) }
                        }
                    },
                    onBookmarkCards = { cards ->
                        scope.launch {
                            if (!current() || pending == null) return@launch
                            cards.forEach { card ->
                                if (collectedBookmarkCards.none { it.bookmarkId == card.bookmarkId }) {
                                    collectedBookmarkCards += card
                                }
                            }
                            updatePending { it.copy(bookmarkCards = collectedBookmarkCards.take(5)) }
                        }
                    },
                    onReasoning = { r ->
                        // Sanitize on Dispatchers.IO so the Main thread never runs Regex during 60/120Hz frames.
                        latestRawReasoning.set(r)
                        val cleaned = formatAiDisplayText(r, streaming = true)
                        latestCleanReasoning.set(cleaned)
                        if (reasoningFlushJob?.isActive != true) {
                            reasoningFlushJob = scope.launch flush@{
                                if (!current() || pending == null) return@flush
                                val latest = latestCleanReasoning.getAndSet(null) ?: return@flush
                                if (latest.length >= liveReasoning.length) {
                                    liveReasoning = latest
                                }
                            }
                        }
                    },
                    onStep = { step ->
                        scope.launch {
                            if (current() && pending != null && step.isNotBlank() && step != initialSteps.lastOrNull()) {
                                initialSteps += step
                                updatePending { it.copy(steps = initialSteps.toList()) }
                            }
                        }
                    },
                    onSearching = { q -> scope.launch { if (current() && pending != null) searchingQuery = q } },
                ).collect { rawAns ->
                    if (!current()) return@collect
                    searchingQuery = null
                    latestRawAnswer = rawAns
                    val trailingReason = latestCleanReasoning.getAndSet(null)
                    if (trailingReason != null && trailingReason.length >= liveReasoning.length) {
                        liveReasoning = trailingReason
                    }
                    // Keep lightweight formatting until the reply renderer sees it. Reasoning and
                    // memory summaries still use their separate plain-text pipeline.
                    val cleanedAns = stripLeakedDsml(rawAns, hidePartialTail = true)
                    if (cleanedAns.isNotEmpty() && cleanedAns != liveAnswer) {
                        liveAnswer = cleanedAns
                    }
                }
                ensureActive()
                if (!current()) return@launch
                val finalReasonRaw = latestRawReasoning.get().orEmpty()
                val reply = (pending ?: turn).copy(
                    answer = latestRawAnswer,
                    reasoning = finalReasonRaw,
                    movieCards = collectedMovieCards.take(6),
                    bookmarkCards = collectedBookmarkCards.take(5),
                )
                // A summary may have completed while this answer was streaming.
                val latest = if (canSave) AiMemoryStore.loadSession(appContext, persistKey) else state
                // Saved answers are clipped for storage. Preserve the full text already on screen.
                val updated = latest.copy(turns = turns).append(reply)
                turns = updated.turns
                searchingQuery = null
                resolveConfirmation(false)
                liveReasoning = ""
                liveAnswer = ""
                pending = null

                if (canSave) {
                    AiMemoryStore.saveSession(appContext, persistKey, updated)
                    AiMemoryStore.recordChatTurn(appContext, scene?.title)
                    scheduleMemoryMaintenance(appContext, persistKey, key, reply, updated.threadId, epoch)
                }
            } catch (cancelled: CancellationException) {
                if (current()) {
                    searchingQuery = null
                    resolveConfirmation(false)
                    liveReasoning = ""
                    liveAnswer = ""
                    pending = null
                }
                throw cancelled
            } catch (e: Exception) {
                ensureActive()
                if (!current()) return@launch
                error = when (e) {
                    is AiProblem -> e.hint
                    is SocketTimeoutException -> "${aiName}等回复超时了，请稍后再发一次。"
                    is IOException -> "连接 DeepSeek 失败，请检查网络后再试。"
                    else -> "无法读取${aiName}回复，请稍后再试。"
                }
                if (draft.isBlank()) draft = turn.question
                searchingQuery = null
                resolveConfirmation(false)
                liveReasoning = ""
                liveAnswer = ""
                pending = null
            }
        }
    }

    private fun scheduleMemoryMaintenance(
        ctx: Context,
        pKey: String,
        apiKey: String,
        latestTurn: AiTurn,
        threadId: String,
        epoch: Int,
    ) {
        val currentClient = client()
        val edit = AiMemoryStore.manualRevision
        val scene = latestTurn.scene
        val title = scene?.title.orEmpty()
        val meta = scene?.meta.orEmpty()
        // Main owns all preference commits. Never hold a storage lock across an HTTP request.
        fun readCurrent(): AiSessionState? {
            if (epoch != AiMemoryStore.generation) return null
            return AiMemoryStore.loadSession(ctx, pKey).takeIf { it.threadId == threadId }
        }
        suspend fun complete(prompt: String, json: Boolean): String = withTimeoutOrNull(15_000L) {
            withContext(Dispatchers.IO) {
                currentClient.completeQuick(apiKey, prompt, if (json) 420 else 280, jsonObject = json)
            }
        }.orEmpty()

        aiMemoryBackgroundScope.launch {
            maintenanceLock.withLock {
                val state = readCurrent() ?: return@withLock
                val batch = state.pendingArchive()
                if (batch.isNotEmpty()) {
                    val prompt = buildRollingSummaryPrompt(state.summary, batch, title)
                    val summary = runCatching { complete(prompt, false) }.getOrDefault("")
                    val latest = readCurrent() ?: return@withLock
                    if (summary.isNotBlank() && latest.through == state.through) {
                        AiMemoryStore.saveSession(ctx, pKey, latest.withArchive(batch, summary))
                    }
                }
                if (edit != AiMemoryStore.manualRevision ||
                    !shouldExtractMemoriesForTurn(latestTurn.question, latestTurn.number)
                ) return@withLock
                val snapshot = AiMemoryStore.readSnapshot(ctx)
                if (!snapshot.autoEnabled) return@withLock
                val existing = snapshot.items.filter {
                    !it.manual && it.visibleAt(scene) &&
                        (scene == null || it.movieTitle.isBlank() || it.movieTitle.equals(title, true))
                }
                val recent = state.turns.filter { it.number <= latestTurn.number }.takeLast(4)
                if (recent.lastOrNull()?.number != latestTurn.number) return@withLock
                val prompt = buildMemoryExtractionPrompt(existing, recent, title, meta)
                val result = runCatching { complete(prompt, true) }.getOrDefault("")
                if (readCurrent() == null || edit != AiMemoryStore.manualRevision) return@withLock
                val operations = parseAiMemoryOpsJson(result).filter { op ->
                    op.op == "add" || existing.any { it.id == op.id }
                }.ifEmpty {
                    listOfNotNull(buildFallbackMovieMemoryOp(existing, title, meta, recent))
                }
                AiMemoryStore.applyOps(ctx, operations.map { it.copy(source = scene) })
            }
        }
    }

    fun stop() {
        request++
        resolveConfirmation(false)
        job?.cancel()
        if (draft.isBlank()) draft = pending?.question ?: draft
        searchingQuery = null
        liveReasoning = ""
        liveAnswer = ""
        pending = null
    }

    fun clear() {
        stop()
        turns = emptyList()
        draft = ""
        error = null
        val ctx = appContext
        val pKey = persistKey
        if (ctx != null && !pKey.isNullOrBlank() && AiMemoryStore.readSnapshot(ctx).autoEnabled) {
            AiMemoryStore.saveSession(ctx, pKey, AiSessionState())
        }
    }
}
