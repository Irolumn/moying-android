package com.moying.app

import android.graphics.Bitmap
import android.util.Base64
import androidx.compose.runtime.*
import androidx.compose.ui.platform.LocalContext
import java.io.ByteArrayOutputStream
import java.io.IOException
import java.net.SocketTimeoutException
import kotlinx.coroutines.*

private val deepSeek by lazy { DeepSeekClient() }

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
internal fun rememberAiConversation(id: String): AiConversation = key(id) {
    val context = LocalContext.current.applicationContext
    val scope = rememberCoroutineScope()
    remember { AiConversation(AiKeyStore(context), scope) }
}

// Owned above the tab so switching to details or fullscreen does not lose this episode's chat.
// Replacing the playback key disposes its scope, cancelling both frame capture and HTTP.
internal class AiConversation(
    val store: AiKeyStore,
    private val scope: CoroutineScope,
    private val client: () -> DeepSeekClient = { deepSeek },
) {
    var draft by mutableStateOf("")
    var includeFrame by mutableStateOf(false)
    var useHistory by mutableStateOf(true)
    var webSearch by mutableStateOf(true)
    var turns by mutableStateOf(listOf<AiTurn>())
        private set
    var pending by mutableStateOf<AiTurn?>(null)
        private set
    var searchingQuery by mutableStateOf<String?>(null)
        private set
    var error by mutableStateOf<String?>(null)
        private set
    private var job: Job? = null

    fun send(
        question: String,
        films: List<String>,
        scene: AiScene?,
        persona: AiPersonaProfile = AiPersonaProfile(),
        capture: suspend () -> String,
    ) {
        if (pending != null || question.isBlank()) return
        val turn = AiTurn(question.trim().take(600), "", scene, scene != null && includeFrame)
        val history = if (useHistory && scene == null) films else emptyList()
        val memory = aiMemory(turns, scene)
        val enableSearch = webSearch
        val aiName = persona.displayName
        error = null
        searchingQuery = null
        pending = turn
        draft = ""
        job = scope.launch {
            try {
                val frame = if (turn.withFrame) capture() else null
                val key = withContext(Dispatchers.IO) {
                    try { store.read() } catch (_: Exception) {
                        throw AiProblem("无法读取密钥，请重新设置 DeepSeek API Key。")
                    }
                }
                var reply = turn
                client().reply(
                    key = key,
                    question = turn.question,
                    films = history,
                    scene = scene,
                    frame = frame,
                    past = memory,
                    webSearch = enableSearch,
                    persona = persona,
                    onSearching = { q -> scope.launch { searchingQuery = q } },
                ).collect {
                    searchingQuery = null
                    reply = turn.copy(answer = it)
                    pending = reply
                }
                // A rewind starts a new branch. Do not feed future dialogue back into following turns.
                turns = (turns.filter { scene == null || (it.scene?.position ?: 0) <= scene.position } + reply).takeLast(16)
                searchingQuery = null
                pending = null
            } catch (cancelled: CancellationException) {
                searchingQuery = null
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
                pending = null
            }
        }
    }

    fun stop() {
        job?.cancel()
        draft = pending?.question ?: draft
        searchingQuery = null
        pending = null
    }

    fun clear() {
        stop()
        turns = emptyList()
        draft = ""
        error = null
    }
}
