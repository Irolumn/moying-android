package com.moying.app

import java.io.IOException
import java.net.Proxy
import java.util.concurrent.TimeUnit
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.channels.awaitClose
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.callbackFlow
import kotlinx.coroutines.flow.conflate
import kotlinx.coroutines.flow.flowOn
import kotlinx.coroutines.launch
import kotlinx.coroutines.withTimeoutOrNull
import okhttp3.Call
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
): JSONObject {
    val messages = JSONArray()
    fun add(role: String, content: Any) {
        messages.put(JSONObject().put("role", role).put("content", content))
    }
    add("system", aiInstruction(scene != null, webSearch, persona, memory))
    for (turn in aiMemory(past, scene)) {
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
    return JSONObject()
        .put("model", "deepseek-flash")
        .put("thinking", JSONObject().put("type", "disabled"))
        .put("safety_check", JSONObject().put("level", "high"))
        .put("stream", true)
        .put("temperature", 0.65)
        .put("max_tokens", 2400)
        .put("messages", messages)
        .apply { if (webSearch) put("tools", webSearchToolSpec()) }
}

private data class PendingToolCall(
    var id: String = "",
    var name: String = "",
    val arguments: StringBuilder = StringBuilder(),
)

private data class StreamRoundResult(
    val answer: String,
    val toolCalls: List<PendingToolCall>,
)

private fun readDeepSeekRound(
    source: BufferedSource,
    allowToolCalls: Boolean,
    aiName: String = AI_DEFAULT_NAME,
    update: (String) -> Unit,
): StreamRoundResult {
    val answer = StringBuilder()
    val toolCallsByIndex = linkedMapOf<Int, PendingToolCall>()
    while (!source.exhausted()) {
        val line = source.readUtf8LineStrict(64 * 1024L)
        if (!line.startsWith("data:")) continue
        val data = line.substring(5).trim()
        if (data == "[DONE]") {
            val calls = toolCallsByIndex.values.filter { it.id.isNotBlank() && it.name.isNotBlank() }
            if (calls.isNotEmpty() && allowToolCalls) {
                return StreamRoundResult(answer.toString(), calls)
            }
            if (answer.isBlank()) throw AiProblem("${aiName}刚刚走神了，没收到回复，换个问法试试。")
            return StreamRoundResult(answer.toString(), emptyList())
        }
        if (data.isEmpty()) continue
        val event = JSONObject(data)
        if (event.has("error")) throw AiProblem("DeepSeek 暂时无法回答，请稍后再试。")
        val choice = event.optJSONArray("choices")?.optJSONObject(0) ?: continue
        val delta = choice.optJSONObject("delta")
        if (delta != null) {
            if (!delta.isNull("content")) {
                val chunk = delta.optString("content")
                if (chunk.isNotEmpty()) {
                    answer.append(chunk)
                    if (answer.length > 16384) throw AiProblem("回复过长，请换个问法。")
                    update(answer.toString())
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
    val calls = toolCallsByIndex.values.filter { it.id.isNotBlank() && it.name.isNotBlank() }
    if (calls.isNotEmpty() && allowToolCalls) return StreamRoundResult(answer.toString(), calls)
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
        onSearching: (String?) -> Unit = {},
    ): Flow<String> = callbackFlow {
        val aiName = persona.displayName
        val activeCalls = mutableListOf<Call>()
        val job = launch(Dispatchers.IO) {
            try {
                val workingBody = aiRequestBody(question, films, scene, frame, past, webSearch = webSearch, persona = persona, memory = memory)
                val messages = workingBody.getJSONArray("messages")
                var roundResult = executeRound(key, workingBody, allowToolCalls = webSearch, aiName = aiName, activeCalls = activeCalls) { text ->
                    trySend(text)
                }

                // Agentic multi-round research loop (up to 2 autonomous tool rounds: search -> read_webpage / refine search -> final answer)
                var toolRound = 0
                while (webSearch && roundResult.toolCalls.isNotEmpty() && toolRound < 2) {
                    toolRound++
                    val callsToRun = roundResult.toolCalls
                        .filter { it.name == "web_search" || it.name == "read_webpage" }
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
                    messages.put(
                        JSONObject()
                            .put("role", "assistant")
                            .put("content", roundResult.answer)
                            .put("tool_calls", assistantToolCalls),
                    )
                    for (tc in callsToRun) {
                        val toolOutput = when (tc.name) {
                            "read_webpage" -> {
                                val parsedUrl = runCatching {
                                    JSONObject(tc.arguments.toString()).optString("url").trim()
                                }.getOrDefault("")
                                val hostLabel = AiWebSearch.extractHostLabel(parsedUrl).ifBlank { "网页" }
                                onSearching("精读网页（$hostLabel）")
                                withTimeoutOrNull(9_500L) {
                                    runCatching { webpageReader(parsedUrl) }.getOrDefault("")
                                }.orEmpty().ifBlank { "该网页暂时无法读取，请换一个来源或结合其他结果作答。" }
                            }
                            else -> {
                                val parsedQuery = runCatching {
                                    JSONObject(tc.arguments.toString()).optString("query").trim()
                                }.getOrDefault("").ifBlank { question.trim().take(60) }
                                onSearching("全网搜：「${parsedQuery.take(22)}」")
                                val snippets = withTimeoutOrNull(9_500L) {
                                    runCatching { webSearcher(parsedQuery) }.getOrDefault(emptyList())
                                }.orEmpty()
                                AiWebSearch.formatResultsForModel(parsedQuery, snippets)
                            }
                        }
                        messages.put(
                            JSONObject()
                                .put("role", "tool")
                                .put("tool_call_id", tc.id)
                                .put("content", toolOutput),
                        )
                    }
                    onSearching(null)
                    val isLastRound = toolRound >= 2
                    // Always keep tools schema in body (with tool_choice="none" on final round) so DeepSeek-V4.1-Flash never leaks DSML tags.
                    val nextBody = JSONObject(workingBody.toString()).apply {
                        put("messages", messages)
                        if (isLastRound) put("tool_choice", "none") else remove("tool_choice")
                    }
                    roundResult = executeRound(key, nextBody, allowToolCalls = !isLastRound, aiName = aiName, activeCalls = activeCalls) { text ->
                        trySend(text)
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
        aiName: String,
        activeCalls: MutableList<Call>,
        update: (String) -> Unit,
    ): StreamRoundResult {
        val call = http.newCall(buildRequest(key, body))
        synchronized(activeCalls) { activeCalls += call }
        call.execute().use { response ->
            if (!response.isSuccessful) throw aiHttpProblem(response.code)
            val responseBody = response.body ?: throw AiProblem("没有收到回答，请重试。")
            return readDeepSeekRound(responseBody.source(), allowToolCalls, aiName, update)
        }
    }

    /** Lightweight non-streaming call for background rolling summaries and Mem0-style fact extraction. */
    fun completeQuick(
        key: String,
        prompt: String,
        maxTokens: Int = 320,
    ): String {
        val body = JSONObject()
            .put("model", "deepseek-flash")
            .put("thinking", JSONObject().put("type", "disabled"))
            .put("safety_check", JSONObject().put("level", "high"))
            .put("stream", false)
            .put("temperature", 0.2)
            .put("max_tokens", maxTokens)
            .put(
                "messages",
                JSONArray().put(JSONObject().put("role", "user").put("content", prompt)),
            )
        val req = Request.Builder()
            .url("https://api.deepseek.com/chat/completions")
            .header("Authorization", "Bearer $key")
            .header("Accept", "application/json")
            .post(body.toString().toRequestBody(jsonMediaType))
            .build()
        http.newCall(req).execute().use { response ->
            if (!response.isSuccessful) return ""
            val raw = response.body?.string().orEmpty()
            if (raw.isBlank()) return ""
            return runCatching {
                JSONObject(raw)
                    .optJSONArray("choices")
                    ?.optJSONObject(0)
                    ?.optJSONObject("message")
                    ?.optString("content", "")
                    .orEmpty()
                    .trim()
            }.getOrDefault("")
        }
    }
}
