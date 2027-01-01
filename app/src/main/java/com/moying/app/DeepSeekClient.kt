package com.moying.app

import java.io.IOException
import java.net.Proxy
import java.util.concurrent.TimeUnit
import kotlin.coroutines.resume
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.channels.awaitClose
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.callbackFlow
import kotlinx.coroutines.flow.conflate
import kotlinx.coroutines.flow.flowOn
import kotlinx.coroutines.launch
import kotlinx.coroutines.suspendCancellableCoroutine
import kotlinx.coroutines.withTimeoutOrNull
import okhttp3.Call
import okhttp3.Callback
import okhttp3.MediaType.Companion.toMediaType
import okhttp3.OkHttpClient
import okhttp3.Request
import okhttp3.RequestBody.Companion.toRequestBody
import okhttp3.Response
import okio.BufferedSource
import org.json.JSONArray
import org.json.JSONObject

internal class AiProblem(val hint: String) : IOException(hint)

internal fun aiHttpProblem(status: Int) = AiProblem(when (status) {
    401, 403 -> "密钥无效或没有访问权限，请检查 DeepSeek API Key。"
    402 -> "DeepSeek 账户余额不足，请在开放平台查看用量。"
    429 -> "请求太频繁，稍等一下再试。"
    400, 413, 422 -> "DeepSeek 未接受本次内容，请缩短问题或关闭画面再试。"
    in 500..599 -> "DeepSeek 服务繁忙，请稍后再试。"
    else -> "DeepSeek 请求失败（HTTP $status）。"
})

internal fun webSearchToolSpec(): JSONArray = JSONArray()
    .put(
        JSONObject()
            .put("type", "function")
            .put(
                "function",
                JSONObject()
                    .put("name", "web_search")
                    .put("description", "全网多源联网搜索（同时检索百度全网、360全网、豆瓣影视与长影评、百度百科、B站专栏与剧集库），获取分集剧情、具体桥段、名场面解析、角色对照、口碑评分或最新上映信息，返回多站摘要与可精读网页链接。")
                    .put(
                        "parameters",
                        JSONObject()
                            .put("type", "object")
                            .put(
                                "properties",
                                JSONObject().put(
                                    "query",
                                    JSONObject()
                                        .put("type", "string")
                                        .put("description", "简洁精准的中文或英文搜索关键词，例如：生化危机 爆发夜 剧情解析，或 狂飙 第5集 分集剧情"),
                                ),
                            )
                            .put("required", JSONArray().put("query")),
                    ),
            ),
    )
    .put(
        JSONObject()
            .put("type", "function")
            .put(
                "function",
                JSONObject()
                    .put("name", "read_webpage")
                    .put("description", "打开并读取 web_search 返回的公开网页正文全文，用于精读深度剧情梳理、完整分集剧情或长篇影评细节。")
                    .put(
                        "parameters",
                        JSONObject()
                            .put("type", "object")
                            .put(
                                "properties",
                                JSONObject().put(
                                    "url",
                                    JSONObject()
                                        .put("type", "string")
                                        .put("description", "从 web_search 结果中选出的公开 http/https 网页链接"),
                                ),
                            )
                            .put("required", JSONArray().put("url")),
                    ),
            ),
    )

internal fun aiRequestBody(
    question: String,
    films: List<String>,
    scene: AiScene?,
    frame: String?,
    past: List<AiTurn>,
    webSearch: Boolean = false,
    persona: AiPersonaProfile = AiPersonaProfile(),
    memory: AiMemoryContext = AiMemoryContext(),
    thinking: Boolean = false,
    appTools: Boolean = false,
): JSONObject {
    val messages = JSONArray()
    fun add(role: String, content: Any) {
        messages.put(JSONObject().put("role", role).put("content", content))
    }
    add("system", aiInstruction(scene != null, webSearch, persona, memory, appTools = appTools))
    for (turn in aiMemory(past, scene, through = 0L)) {
        // Previous images and captions are never uploaded again.
        add("user", (turn.scene?.label?.plus("\n") ?: "") + turn.question)
        add("assistant", turn.answer.take(1500))
    }
    val text = aiQuestion(question, films, scene)
    if (scene != null && frame != null) {
        val image = JSONObject().put("url", "data:image/jpeg;base64," + frame)
        add("user", JSONArray()
            .put(JSONObject().put("type", "text").put("text", text))
            .put(JSONObject().put("type", "image_url").put("image_url", image)))
    } else add("user", text)
    val toolsSpec = AiToolPolicy.buildToolsSpec(
        watching = scene != null,
        webSearch = webSearch,
        appTools = appTools,
    )
    return JSONObject()
        .put("model", "deepseek-flash")
        .put("thinking", JSONObject().put("type", if (thinking) "enabled" else "disabled"))
        .put("safety_check", JSONObject().put("level", "high"))
        .put("stream", true)
        .put("temperature", 0.65)
        .put("max_tokens", if (thinking) 4096 else 2400)
        .put("messages", messages)
        .apply { if (toolsSpec.length() > 0) put("tools", toolsSpec) }
}

private data class PendingToolCall(
    var id: String = "",
    var name: String = "",
    val arguments: StringBuilder = StringBuilder(),
)

private data class StreamRoundResult(
    val answer: String,
    val reasoning: String,
    val toolCalls: List<PendingToolCall>,
    val hadLeakedDsml: Boolean = false,
)

private val dsmlStartRegex = Regex("""<\s*/?\s*(?:[｜|]\s*){1,2}DSML\s*(?:[｜|]\s*){1,2}""", RegexOption.IGNORE_CASE)
private val dsmlPartialTailRegex = Regex("""<\s*/?\s*(?:[｜|]\s*){1,2}(?:D(?:S(?:M(?:L(?:\s*(?:[｜|]\s*){0,2})?)?)?)?)?$""", RegexOption.IGNORE_CASE)
private val dsmlInvokeRegex = Regex(
    """<\s*(?:[｜|]\s*){1,2}DSML\s*(?:[｜|]\s*){1,2}invoke\s+name="([^"]+)"\s*>([\s\S]*?)</\s*(?:[｜|]\s*){1,2}DSML\s*(?:[｜|]\s*){1,2}invoke\s*>""",
    RegexOption.IGNORE_CASE,
)
private val dsmlParamRegex = Regex(
    """<\s*(?:[｜|]\s*){1,2}DSML\s*(?:[｜|]\s*){1,2}parameter\s+name="([^"]+)"[^>]*>([\s\S]*?)</\s*(?:[｜|]\s*){1,2}DSML\s*(?:[｜|]\s*){1,2}parameter\s*>""",
    RegexOption.IGNORE_CASE,
)

internal fun stripLeakedDsml(text: String, hidePartialTail: Boolean = false): String {
    if (text.isEmpty()) return ""
    var cut = text
    val startMatch = dsmlStartRegex.find(cut)
    if (startMatch != null) {
        cut = cut.substring(0, startMatch.range.first)
    }
    if (hidePartialTail) {
        val tailMatch = dsmlPartialTailRegex.find(cut)
        if (tailMatch != null) {
            cut = cut.substring(0, tailMatch.range.first)
        }
    }
    return cut
}

internal fun parseLeakedDsmlToolCalls(text: String): List<Pair<String, Map<String, String>>> {
    if (!dsmlStartRegex.containsMatchIn(text)) return emptyList()
    val out = mutableListOf<Pair<String, Map<String, String>>>()
    for (m in dsmlInvokeRegex.findAll(text)) {
        val name = m.groupValues[1].trim()
        if (name.isBlank()) continue
        val body = m.groupValues[2]
        val params = LinkedHashMap<String, String>()
        for (pm in dsmlParamRegex.findAll(body)) {
            val k = pm.groupValues[1].trim()
            val v = pm.groupValues[2].trim()
            if (k.isNotBlank()) params[k] = v
        }
        out += name to params
    }
    return out
}

private fun buildArgsJsonString(params: Map<String, String>): String {
    val obj = JSONObject()
    params.forEach { (k, v) -> obj.put(k, v) }
    return obj.toString()
}

private fun readDeepSeekRound(
    source: BufferedSource,
    allowToolCalls: Boolean,
    allowEmptyAnswer: Boolean = false,
    aiName: String = AI_DEFAULT_NAME,
    onReasoning: (String) -> Unit = {},
    update: (String) -> Unit,
): StreamRoundResult {
    val answer = StringBuilder()
    val reasoning = StringBuilder()
    val toolCallsByIndex = linkedMapOf<Int, PendingToolCall>()
    var lastEmitted = ""
    var lastReasoningEmitted = ""
    var lastReasoningEmitAt = 0L
    fun buildFinalResult(): StreamRoundResult {
        val rawText = answer.toString()
        val rawReasoning = reasoning.toString()
        val hadDsml = dsmlStartRegex.containsMatchIn(rawText) || dsmlStartRegex.containsMatchIn(rawReasoning)
        val cleanAnswer = stripLeakedDsml(rawText, hidePartialTail = false).trim()
        val cleanReasoning = stripLeakedDsml(rawReasoning, hidePartialTail = false).trim()
        val structuredCalls = toolCallsByIndex.values.filter { it.id.isNotBlank() && it.name.isNotBlank() }
        val resolvedCalls = when {
            structuredCalls.isNotEmpty() && allowToolCalls -> structuredCalls
            allowToolCalls && hadDsml -> {
                val rescued = parseLeakedDsmlToolCalls(rawText).ifEmpty { parseLeakedDsmlToolCalls(rawReasoning) }
                rescued.mapIndexed { idx, (name, params) ->
                    PendingToolCall(
                        id = "dsml_call_$idx",
                        name = name,
                        arguments = StringBuilder(buildArgsJsonString(params)),
                    )
                }
            }
            else -> emptyList()
        }
        return StreamRoundResult(cleanAnswer, cleanReasoning, resolvedCalls, hadLeakedDsml = hadDsml)
    }

    while (!source.exhausted()) {
        val line = source.readUtf8LineStrict(64 * 1024L)
        if (!line.startsWith("data:")) continue
        val data = line.substring(5).trim()
        if (data == "[DONE]") {
            val res = buildFinalResult()
            if (res.toolCalls.isNotEmpty() && allowToolCalls) return res
            if (res.answer.isBlank() && !allowEmptyAnswer) {
                throw AiProblem("${aiName}刚刚走神了，没收到回复，换个问法试试。")
            }
            return res
        }
        if (data.isEmpty()) continue
        val event = JSONObject(data)
        if (event.has("error")) throw AiProblem("DeepSeek 暂时无法回答，请稍后再试。")
        val choice = event.optJSONArray("choices")?.optJSONObject(0) ?: continue
        val delta = choice.optJSONObject("delta")
        if (delta != null) {
            if (!delta.isNull("reasoning_content")) {
                val rChunk = delta.optString("reasoning_content")
                if (rChunk.isNotEmpty() && reasoning.length < 16384) {
                    reasoning.append(rChunk)
                    val nowMs = System.currentTimeMillis()
                    if (lastReasoningEmitAt == 0L || nowMs - lastReasoningEmitAt >= 16L) {
                        val visReason = stripLeakedDsml(reasoning.toString(), hidePartialTail = true)
                        if (visReason.isNotBlank() && visReason != lastReasoningEmitted) {
                            lastReasoningEmitted = visReason
                            lastReasoningEmitAt = nowMs
                            onReasoning(visReason)
                        }
                    }
                }
            }
            if (!delta.isNull("content")) {
                val chunk = delta.optString("content")
                if (chunk.isNotEmpty()) {
                    answer.append(chunk)
                    if (answer.length > 16384) throw AiProblem("回复过长，请换个问法。")
                    val visible = stripLeakedDsml(answer.toString(), hidePartialTail = true)
                    if (visible.isNotBlank() && visible != lastEmitted) {
                        lastEmitted = visible
                        update(visible)
                    }
                }
            }
            if (allowToolCalls) {
                val tcArr = delta.optJSONArray("tool_calls")
                if (tcArr != null) {
                    for (i in 0 until tcArr.length()) {
                        val item = tcArr.optJSONObject(i) ?: continue
                        val idx = item.optInt("index", i)
                        val slot = toolCallsByIndex.getOrPut(idx) { PendingToolCall() }
                        item.optString("id").takeIf { it.isNotBlank() }?.let { slot.id = it }
                        val fn = item.optJSONObject("function")
                        if (fn != null) {
                            fn.optString("name").takeIf { it.isNotBlank() }?.let { slot.name = it }
                            fn.optString("arguments").takeIf { it.isNotEmpty() }?.let { slot.arguments.append(it) }
                        }
                    }
                }
            }
        }
        when (choice.optString("finish_reason")) {
            "content_filter" -> throw AiProblem("这条内容无法回答，换个话题试试。")
            "length" -> if (answer.isBlank() && toolCallsByIndex.isEmpty()) {
                throw AiProblem("回答达到长度限制，请缩小问题范围。")
            }
            "insufficient_system_resource" -> throw AiProblem("DeepSeek 服务繁忙，请稍后再试。")
        }
    }
    val res = buildFinalResult()
    if (res.toolCalls.isNotEmpty() && allowToolCalls) return res
    throw AiProblem("回复中断，请检查网络后再发一次。")
}

// Dedicated direct client, independent of playback cookies, MoyingProxySelector / Clash source proxies and logging interceptors.
internal fun createDefaultDeepSeekHttpClient(): OkHttpClient = OkHttpClient.Builder()
    .proxy(Proxy.NO_PROXY)
    .followRedirects(false).followSslRedirects(false).retryOnConnectionFailure(false)
    .callTimeout(75, TimeUnit.SECONDS).readTimeout(40, TimeUnit.SECONDS).build()

internal class DeepSeekClient(
    private val http: OkHttpClient = createDefaultDeepSeekHttpClient(),
    private val webpageReader: suspend (String) -> String = { AiWebSearch.readWebpage(it) },
    private val webSearcher: suspend (String) -> List<AiWebSnippet> = { AiWebSearch.search(it) },
) {
    private val jsonMediaType = "application/json; charset=utf-8".toMediaType()

    private fun buildRequest(key: String, body: JSONObject): Request =
        Request.Builder()
            .url("https://api.deepseek.com/chat/completions")
            .header("Authorization", "Bearer $key")
            .header("Accept", "text/event-stream")
            .post(body.toString().toRequestBody(jsonMediaType))
            .build()

    fun reply(
        key: String,
        question: String,
        films: List<String>,
        scene: AiScene?,
        frame: String?,
        past: List<AiTurn>,
        webSearch: Boolean = false,
        persona: AiPersonaProfile = AiPersonaProfile(),
        memory: AiMemoryContext = AiMemoryContext(),
        thinking: Boolean = false,
        appToolHost: AiAppToolHost? = null,
        onConfirmTool: (suspend (AiPendingConfirmation) -> Boolean)? = null,
        onMovieCards: (List<AiMovieCard>) -> Unit = {},
        onBookmarkCards: (List<AiBookmarkCard>) -> Unit = {},
        onReasoning: (String) -> Unit = {},
        onStep: (String) -> Unit = {},
        onSearching: (String?) -> Unit = {},
    ): Flow<String> = callbackFlow {
        val aiName = persona.displayName
        val hasAppTools = appToolHost != null
        val toolsAllowed = webSearch || hasAppTools
        val maxToolRounds = if (hasAppTools) 3 else 2
        val activeCalls = mutableListOf<Call>()
        val job = launch(Dispatchers.IO) {
            try {
                val workingBody = aiRequestBody(
                    question = question,
                    films = films,
                    scene = scene,
                    frame = frame,
                    past = past,
                    webSearch = webSearch,
                    persona = persona,
                    memory = memory,
                    thinking = thinking,
                    appTools = hasAppTools,
                )
                val messages = workingBody.getJSONArray("messages")
                val gatheredNotes = mutableListOf<String>()
                var reasoningPrefix = ""
                fun emitRoundReasoning(currentRoundText: String) {
                    val combined = if (reasoningPrefix.isBlank()) currentRoundText
                    else "$reasoningPrefix\n\n$currentRoundText"
                    onReasoning(combined)
                }

                var roundResult = executeRound(
                    key = key,
                    body = workingBody,
                    allowToolCalls = toolsAllowed,
                    allowEmptyAnswer = false,
                    aiName = aiName,
                    activeCalls = activeCalls,
                    onReasoning = ::emitRoundReasoning,
                ) { text ->
                    trySend(text)
                }
                if (roundResult.reasoning.isNotBlank()) {
                    reasoningPrefix = roundResult.reasoning
                    onReasoning(reasoningPrefix)
                }

                // Agentic multi-round tool loop (web_search + read_webpage + MoYing app-control tools)
                var toolRound = 0
                while (toolsAllowed && roundResult.toolCalls.isNotEmpty() && toolRound < maxToolRounds) {
                    toolRound++
                    val callsToRun = roundResult.toolCalls
                        .filter { tc ->
                            (webSearch && (tc.name == "web_search" || tc.name == "read_webpage")) ||
                                (hasAppTools && AiToolPolicy.isAppTool(tc.name))
                        }
                        .take(3)
                    if (callsToRun.isEmpty()) {
                        if (roundResult.answer.isBlank()) throw AiProblem("${aiName}刚刚走神了，没收到回复，换个问法试试。")
                        break
                    }
                    val assistantToolCalls = JSONArray()
                    callsToRun.forEach { tc ->
                        assistantToolCalls.put(
                            JSONObject()
                                .put("id", tc.id)
                                .put("type", "function")
                                .put(
                                    "function",
                                    JSONObject()
                                        .put("name", tc.name)
                                        .put("arguments", tc.arguments.toString().ifBlank { "{}" }),
                                ),
                        )
                    }
                    // DeepSeek Thinking Mode requires passing reasoning_content back on intermediate assistant tool-call messages.
                    val assistantMsg = JSONObject()
                        .put("role", "assistant")
                        .put("content", roundResult.answer)
                        .put("tool_calls", assistantToolCalls)
                    if (thinking) {
                        assistantMsg.put("reasoning_content", roundResult.reasoning)
                    }
                    messages.put(assistantMsg)

                    val isLastRound = toolRound >= maxToolRounds
                    callsToRun.forEachIndexed { idx, tc ->
                        val toolOutput = when {
                            tc.name == "read_webpage" -> {
                                val parsedUrl = runCatching {
                                    JSONObject(tc.arguments.toString()).optString("url").trim()
                                }.getOrDefault("")
                                val hostLabel = AiWebSearch.extractHostLabel(parsedUrl).ifBlank { "网页" }
                                onSearching("精读网页（$hostLabel）")
                                val pageText = withTimeoutOrNull(9_500L) {
                                    runCatching { webpageReader(parsedUrl) }.getOrDefault("")
                                }.orEmpty().ifBlank { "该网页暂时无法读取，请换一个来源或结合其他结果作答。" }
                                onStep("精读网页正文（$hostLabel · ${pageText.length} 字）")
                                pageText
                            }
                            tc.name == "web_search" -> {
                                val parsedQuery = runCatching {
                                    JSONObject(tc.arguments.toString()).optString("query").trim()
                                }.getOrDefault("").ifBlank { question.trim().take(60) }
                                onSearching("全网搜：「${parsedQuery.take(22)}」")
                                val snippets = withTimeoutOrNull(9_500L) {
                                    runCatching { webSearcher(parsedQuery) }.getOrDefault(emptyList())
                                }.orEmpty()
                                val sites = snippets.mapNotNull { it.source.takeIf { s -> s.isNotBlank() } }.distinct().take(3)
                                val siteLabel = if (sites.isNotEmpty()) "（${sites.joinToString("/")}）" else ""
                                onStep("全网搜索「${parsedQuery.take(24)}」→ 命中 ${snippets.size} 条$siteLabel")
                                AiWebSearch.formatResultsForModel(parsedQuery, snippets)
                            }
                            hasAppTools && AiToolPolicy.isAppTool(tc.name) -> {
                                val parsedArgs = runCatching { JSONObject(tc.arguments.toString().ifBlank { "{}" }) }
                                    .getOrElse { JSONObject() }
                                appToolHost!!.toolSearchingLabel(tc.name, parsedArgs)?.let { onSearching(it) }
                                val outcome = runCatching {
                                    appToolHost.executeAppTool(tc.name, parsedArgs) { cfm ->
                                        onSearching("等待你确认：${cfm.title}")
                                        val ok = onConfirmTool?.invoke(cfm) ?: false
                                        onSearching(null)
                                        ok
                                    }
                                }.getOrElse { err ->
                                    AiToolOutcome("执行操作时出错：${err.message ?: "请稍后再试"}")
                                }
                                outcome.stepLabel?.takeIf { it.isNotBlank() }?.let { onStep(it) }
                                if (outcome.movieCards.isNotEmpty()) onMovieCards(outcome.movieCards)
                                if (outcome.bookmarkCards.isNotEmpty()) onBookmarkCards(outcome.bookmarkCards)
                                // Do not let the next model call guess on the viewer's behalf.
                                if (outcome.needsViewer) {
                                    onSearching(null)
                                    trySend(outcome.toolOutput)
                                    close()
                                    return@launch
                                }
                                outcome.toolOutput
                            }
                            else -> "暂不支持工具 ${tc.name}。"
                        }
                        gatheredNotes += toolOutput.take(2400)
                        val finalToolContent = if (isLastRound && idx == callsToRun.lastIndex) {
                            toolOutput + "\n\n【重要提醒】以上已是本轮全部工具执行结果，现在禁止再调用工具或输出任何 DSML 标签，请直接用自然流畅的中文回答观众。"
                        } else toolOutput
                        messages.put(
                            JSONObject()
                                .put("role", "tool")
                                .put("tool_call_id", tc.id)
                                .put("content", finalToolContent),
                        )
                    }
                    onSearching(null)
                    val nextBody = JSONObject(workingBody.toString()).apply {
                        put("messages", messages)
                        if (isLastRound) put("tool_choice", "none") else remove("tool_choice")
                    }
                    roundResult = executeRound(
                        key = key,
                        body = nextBody,
                        allowToolCalls = !isLastRound,
                        allowEmptyAnswer = isLastRound,
                        aiName = aiName,
                        activeCalls = activeCalls,
                        onReasoning = ::emitRoundReasoning,
                    ) { text ->
                        trySend(text)
                    }
                    if (roundResult.reasoning.isNotBlank()) {
                        reasoningPrefix = if (reasoningPrefix.isBlank()) roundResult.reasoning
                        else "$reasoningPrefix\n\n${roundResult.reasoning}"
                        onReasoning(reasoningPrefix)
                    }
                    // Layer 3 safety net: if final round leaked ONLY DSML tags with zero visible text,
                    // synthesize cleanly in a 100% tool-free request with all gathered research notes embedded!
                    if (isLastRound && roundResult.answer.isBlank()) {
                        onStep("已整合结果，切换纯净合成回答")
                        val mergedNotes = gatheredNotes.joinToString("\n\n").take(5000)
                        val fallbackMemory = memory.copy(
                            filmDossier = listOf(memory.filmDossier, mergedNotes)
                                .filter { it.isNotBlank() }
                                .joinToString("\n\n")
                                .take(5800),
                        )
                        val cleanBody = aiRequestBody(
                            question = question,
                            films = films,
                            scene = scene,
                            frame = frame,
                            past = past,
                            webSearch = false,
                            persona = persona,
                            memory = fallbackMemory,
                            thinking = false,
                            appTools = false,
                        )
                        executeRound(
                            key = key,
                            body = cleanBody,
                            allowToolCalls = false,
                            allowEmptyAnswer = false,
                            aiName = aiName,
                            activeCalls = activeCalls,
                        ) { text ->
                            trySend(text)
                        }
                    }
                }
                onSearching(null)
                close()
            } catch (e: Exception) {
                onSearching(null)
                close(e)
            }
        }
        awaitClose {
            job.cancel()
            synchronized(activeCalls) { activeCalls.forEach { it.cancel() } }
        }
    }.conflate().flowOn(Dispatchers.IO)

    private fun executeRound(
        key: String,
        body: JSONObject,
        allowToolCalls: Boolean,
        allowEmptyAnswer: Boolean = false,
        aiName: String,
        activeCalls: MutableList<Call>,
        onReasoning: (String) -> Unit = {},
        update: (String) -> Unit,
    ): StreamRoundResult {
        val call = http.newCall(buildRequest(key, body))
        synchronized(activeCalls) { activeCalls += call }
        call.execute().use { response ->
            if (!response.isSuccessful) throw aiHttpProblem(response.code)
            val responseBody = response.body ?: throw AiProblem("没有收到回答，请重试。")
            return readDeepSeekRound(responseBody.source(), allowToolCalls, allowEmptyAnswer, aiName, onReasoning, update)
        }
    }

    /** Non-streaming completion supporting both lightweight background tasks and rich persona letters/diaries. */
    fun completeQuick(
        key: String,
        prompt: String,
        maxTokens: Int = 420,
        jsonObject: Boolean = false,
        systemPrompt: String = "",
        temperature: Double = 0.25,
    ): String = quickCall(key, prompt, maxTokens, jsonObject, systemPrompt, temperature)
        .execute().use { quickText(it) }

    /** The invitation only makes sense while the same idle window is still visible. */
    suspend fun petLine(key: String, prompt: String, systemPrompt: String): String =
        suspendCancellableCoroutine { pending ->
            val call = quickCall(key, prompt, 112, false, systemPrompt, 1.05)
            call.timeout().timeout(8, TimeUnit.SECONDS)
            pending.invokeOnCancellation { call.cancel() }
            call.enqueue(object : Callback {
                override fun onFailure(call: Call, e: IOException) = pending.resume("")
                override fun onResponse(call: Call, response: Response) {
                    pending.resume(runCatching { response.use { quickText(it) } }.getOrDefault(""))
                }
            })
        }

    private fun quickCall(
        key: String,
        prompt: String,
        maxTokens: Int,
        jsonObject: Boolean,
        systemPrompt: String,
        temperature: Double,
    ): Call {
        val messages = JSONArray()
        if (systemPrompt.isNotBlank()) {
            messages.put(JSONObject().put("role", "system").put("content", systemPrompt))
        }
        messages.put(JSONObject().put("role", "user").put("content", prompt))
        val body = JSONObject()
            .put("model", "deepseek-flash")
            .put("thinking", JSONObject().put("type", "disabled"))
            .put("safety_check", JSONObject().put("level", "high"))
            .put("stream", false)
            .put("temperature", temperature)
            .put("max_tokens", maxTokens)
            .put("messages", messages)
            .apply {
                if (jsonObject) put("response_format", JSONObject().put("type", "json_object"))
            }
        val req = Request.Builder()
            .url("https://api.deepseek.com/chat/completions")
            .header("Authorization", "Bearer $key")
            .header("Accept", "application/json")
            .post(body.toString().toRequestBody(jsonMediaType))
            .build()
        return http.newCall(req)
    }

    private fun quickText(response: Response): String {
        if (!response.isSuccessful) return ""
        val raw = response.body?.string().orEmpty()
        if (raw.isBlank()) return ""
        return runCatching {
            JSONObject(raw).optJSONArray("choices")?.optJSONObject(0)
                ?.optJSONObject("message")?.optString("content", "").orEmpty().trim()
        }.getOrDefault("")
    }
}
