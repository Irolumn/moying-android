package com.moying.app

import android.app.Instrumentation
import android.content.Intent
import android.graphics.BitmapFactory
import android.graphics.Color
import android.os.Bundle
import android.util.Base64
import java.util.UUID
import java.util.concurrent.TimeUnit
import kotlinx.coroutines.*
import kotlinx.coroutines.flow.last
import okhttp3.OkHttpClient
import okhttp3.Protocol
import okhttp3.Response
import okhttp3.ResponseBody.Companion.toResponseBody
import okio.Buffer
import org.json.JSONObject

/** Local-only DeepSeek protocol test. No API account, real video or network connection involved. */
internal object AiRegression {
    fun run(test: Instrumentation): Bundle = runBlocking {
        val name = "test-ai-" + UUID.randomUUID()
        val store = AiKeyStore(test.targetContext, name)
        val key = "sk-" + UUID.randomUUID()
        try {
            store.save(key)
            check(store.configured && AiKeyStore(test.targetContext, name).read() == key)
            check(!test.targetContext.getSharedPreferences(name, 0).all.toString().contains(key))
            val frame = capture(test)
            val at = AiScene("测试影片", 14, 1030000, 1232000, "当前的一行字幕")
            val past = listOf(AiTurn("上一问", "上一答", at.copy(subtitle = "旧字幕"), true))
            var request = ""
            var status = 200
            var event = """
                : keep-alive

                data: {"choices":[{"delta":{"reasoning_content":"隐藏"}}]}

                data: {"choices":[{"delta":{"content":"你看"}}]}

                data: {"choices":[{"delta":{"content":"这里。"},"finish_reason":"stop"}]}

                data: {"choices":[],"usage":{}}

                data: [DONE]
            """.trimIndent() + "\n\n"
            val http = OkHttpClient.Builder().addInterceptor { chain ->
                val outgoing = chain.request()
                check(outgoing.url.toString() == "https://api.deepseek.com/chat/completions")
                check(outgoing.header("Authorization") == "Bearer $key")
                request = Buffer().also { outgoing.body!!.writeTo(it) }.readUtf8()
                Response.Builder().request(outgoing).protocol(Protocol.HTTP_2).code(status)
                    .message("fixture").body(event.toResponseBody()).build()
            }.build()
            val client = DeepSeekClient(http)
            val reply = client.reply(key, "看到了吗", listOf("不应出现"), at, frame, past).last()
            check(reply == "你看这里。")
            val body = JSONObject(request)
            check(body.getString("model") == "deepseek-flash" && body.getBoolean("stream"))
            val exchange = body.getJSONArray("messages")
            check(exchange.length() == 4 && exchange.getJSONObject(1).getString("role") == "user")
            val parts = exchange.getJSONObject(3).getJSONArray("content")
            val question = parts.getJSONObject(0).getString("text")
            check(question.contains("17:10") && question.contains("当前的一行字幕"))
            check(!request.contains("旧字幕") && !request.contains("不应出现") && !request.contains(key))
            val image = parts.getJSONObject(1).getJSONObject("image_url").getString("url")
            check(image == "data:image/jpeg;base64,$frame")
            client.reply(key, "推荐", listOf("最近看过的片"), null, null, past).last()
            check(request.contains("最近看过的片") && !request.contains("image_url") && !request.contains("上一答"))
            event = "data: {\"choices\":[{\"delta\":{\"content\":\"未完成\"}}]}\n\n"
            val cut = runCatching { client.reply(key, "a", emptyList(), at, null, past).last() }.exceptionOrNull()
            check(cut is AiProblem && "中断" in cut.hint)
            status = 401
            event = "never expose this $key"
            val failed = runCatching { client.reply(key, "b", emptyList(), null, null, past).last() }.exceptionOrNull()
            check(failed is AiProblem && "密钥" in failed.hint && key !in failed.hint)

            // Verify 2-round web_search tool calling loop with local mocked searcher
            var toolRound = 0
            val toolQueries = mutableListOf<String>()
            val toolHttp = OkHttpClient.Builder().addInterceptor { chain ->
                val outReq = chain.request()
                toolRound++
                val bodyStr = Buffer().also { outReq.body!!.writeTo(it) }.readUtf8()
                val sse = if (toolRound == 1) {
                    check("web_search" in bodyStr)
                    "data: {\"choices\":[{\"delta\":{\"tool_calls\":[{\"index\":0,\"id\":\"call_1\",\"type\":\"function\",\"function\":{\"name\":\"web_search\",\"arguments\":\"{\\\"query\\\":\\\"测试新片\\\"}\"}}]},\"finish_reason\":\"tool_calls\"}]}\n\n" +
                        "data: [DONE]\n\n"
                } else {
                    check("\"role\":\"tool\"" in bodyStr && "豆瓣8.5" in bodyStr)
                    "data: {\"choices\":[{\"delta\":{\"content\":\"墨墨查到了，口碑很稳。\"},\"finish_reason\":\"stop\"}]}\n\n" +
                        "data: [DONE]\n\n"
                }
                Response.Builder().request(outReq).protocol(Protocol.HTTP_2).code(200)
                    .message("ok").body(sse.toResponseBody()).build()
            }.build()
            val searchClient = DeepSeekClient(toolHttp) { q ->
                toolQueries += q
                listOf(AiWebSnippet("测试新片", "豆瓣8.5高分好评", "douban"))
            }
            val searchReply = searchClient.reply(key, "查查新片", emptyList(), null, null, emptyList(), webSearch = true).last()
            check(toolRound == 2 && toolQueries == listOf("测试新片") && searchReply == "墨墨查到了，口碑很稳。")

            val conversation = AiConversation(store, this) { client }
            conversation.includeFrame = true
            val waiting = CompletableDeferred<Unit>()
            conversation.send("取消", emptyList(), at) { waiting.complete(Unit); awaitCancellation() }
            waiting.await()
            conversation.stop()
            check(conversation.pending == null && conversation.draft == "取消")
            conversation.send("重试", emptyList(), at) { throw AiProblem("未取到画面") }
            yield()
            check(conversation.error == "未取到画面" && conversation.draft == "重试")
            Bundle().apply { putString("ai", "Keystore, PixelCopy JPEG, text, image, stream, errors, cancellation passed") }
        } finally {
            store.remove()
            check(!store.configured)
            test.targetContext.deleteSharedPreferences(name)
        }
    }

    private suspend fun capture(test: Instrumentation): String {
        val host = test.startActivitySync(Intent(test.targetContext, DebugPlaybackActivity::class.java)
            .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)) as DebugPlaybackActivity
        try {
            check(host.surfaceReady.await(6, TimeUnit.SECONDS))
            val capture = VideoFrameCapturer()
            val frame = withContext(Dispatchers.Main) {
                val view = host.surfaceView
                val canvas = view.holder.lockCanvas()
                canvas.drawColor(Color.BLUE)
                view.holder.unlockCanvasAndPost(canvas)
                capture.bind(view)
                delay(160)
                capture.aiFrame()
            }
            val jpeg = Base64.decode(frame, Base64.NO_WRAP)
            val bitmap = BitmapFactory.decodeByteArray(jpeg, 0, jpeg.size)
            check(bitmap.width <= 896 && bitmap.height <= 504)
            check(Color.blue(bitmap.getPixel(bitmap.width / 2, bitmap.height / 2)) > 230)
            bitmap.recycle()
            return frame
        } finally {
            test.runOnMainSync { host.finish() }
        }
    }
}
