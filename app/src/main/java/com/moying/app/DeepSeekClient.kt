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

internal fun aiRequestBody(
    question: String, films: List<String>, scene: AiScene?, frame: String?, past: List<AiTurn>,
): JSONObject {
    val messages = JSONArray()
    fun add(role: String, content: Any) {
        messages.put(JSONObject().put("role", role).put("content", content))
    }
    add("system", aiInstruction(scene != null))
    for (turn in aiMemory(past, scene)) {
        // Previous images and captions are never uploaded again.
        add("user", (turn.scene?.label?.plus("\n") ?: "") + turn.question)
        add("assistant", turn.answer.take(1200))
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
        .put("max_tokens", if (scene == null) 900 else 640)
        .put("messages", messages)
}

private fun readDeepSeek(source: BufferedSource, update: (String) -> Unit) {
    val answer = StringBuilder()
    while (!source.exhausted()) {
        val line = source.readUtf8LineStrict(64 * 1024L)
        if (!line.startsWith("data:")) continue
        val data = line.substring(5).trim()
        if (data == "[DONE]") {
            if (answer.isBlank()) throw AiProblem("没有收到回答，换个问法试试。")
            return
        }
        if (data.isEmpty()) continue
        val event = JSONObject(data)
        if (event.has("error")) throw AiProblem("DeepSeek 暂时无法回答，请稍后再试。")
        val choice = event.optJSONArray("choices")?.optJSONObject(0) ?: continue
        val delta = choice.optJSONObject("delta")
        if (delta != null && !delta.isNull("content")) {
            val chunk = delta.optString("content")
            if (chunk.isNotEmpty()) {
                answer.append(chunk)
                if (answer.length > 8192) throw AiProblem("回复过长，请换个问法。")
                update(answer.toString())
            }
        }
        when (choice.optString("finish_reason")) {
            "content_filter" -> throw AiProblem("这条内容无法回答，换个话题试试。")
            "length" -> if (answer.isBlank()) throw AiProblem("回答达到长度限制，请缩小问题范围。")
            "insufficient_system_resource" -> throw AiProblem("DeepSeek 服务繁忙，请稍后再试。")
        }
    }
    throw AiProblem("回复中断，请检查网络后再发一次。")
}

// Dedicated direct client, independent of playback cookies, MoyingProxySelector / Clash source proxies and logging interceptors.
internal fun createDefaultDeepSeekHttpClient(): OkHttpClient = OkHttpClient.Builder()
    .proxy(Proxy.NO_PROXY)
    .followRedirects(false).followSslRedirects(false).retryOnConnectionFailure(false)
    .callTimeout(75, TimeUnit.SECONDS).readTimeout(40, TimeUnit.SECONDS).build()

internal class DeepSeekClient(private val http: OkHttpClient = createDefaultDeepSeekHttpClient()) {
    fun reply(
        key: String, question: String, films: List<String>, scene: AiScene?, frame: String?, past: List<AiTurn>,
    ): Flow<String> = callbackFlow {
        val json = aiRequestBody(question, films, scene, frame, past)
        val request = Request.Builder().url("https://api.deepseek.com/chat/completions")
            .header("Authorization", "Bearer $key")
            .header("Accept", "text/event-stream")
            .post(json.toString().toRequestBody("application/json; charset=utf-8".toMediaType())).build()
        val call = http.newCall(request)
        call.enqueue(object : Callback {
            override fun onFailure(call: Call, e: IOException) { close(e) }
            override fun onResponse(call: Call, response: Response) {
                try {
                    response.use {
                        if (!it.isSuccessful) throw aiHttpProblem(it.code)
                        val body = it.body ?: throw AiProblem("没有收到回答，请重试。")
                        readDeepSeek(body.source()) { text -> trySend(text) }
                    }
                    close()
                } catch (e: Exception) {
                    close(e)
                }
            }
        })
        awaitClose { call.cancel() }
    }.conflate().flowOn(Dispatchers.IO)
}
