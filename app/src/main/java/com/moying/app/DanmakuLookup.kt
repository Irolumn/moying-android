package com.moying.app

import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeoutOrNull

/** A single lookup belongs to one playback key. Late results cannot replace a newer selection. */
internal class DanmakuLookup(private val scope: CoroutineScope) {
    private var pending: Job? = null
    var notice by mutableStateOf<String?>(null)
        private set
    var searching by mutableStateOf(false)
        private set
    var candidates by mutableStateOf<List<DanmakuEpisodeCandidate>>(emptyList())
        private set

    fun reset() {
        pending?.cancel()
        pending = null
        searching = false
        notice = null
        candidates = emptyList()
    }

    private fun start(message: String, work: suspend () -> Unit) {
        pending?.cancel()
        searching = true
        notice = message
        pending = scope.launch {
            try {
                work()
            } catch (cancelled: CancellationException) {
                throw cancelled
            } catch (_: Exception) {
                currentCoroutineContext().ensureActive()
                notice = if (candidates.isEmpty()) "未能获取弹幕，请检查地址、片名或网络"
                    else "该条目暂无可用弹幕，请试试其他来源"
            } finally {
                if (currentCoroutineContext()[Job]?.isActive == true) searching = false
            }
        }
    }

    private fun deliver(track: DanmakuTrack, loaded: (DanmakuTrack) -> Unit) {
        notice = "已加载「${track.title}」· ${track.items.size} 条弹幕"
        loaded(track)
    }

    fun select(loaded: (DanmakuTrack) -> Unit, fetch: suspend () -> DanmakuTrack) {
        start("正在加载弹幕…") {
            val track = withContext(Dispatchers.IO) { fetch() }
            deliver(track, loaded)
        }
    }

    fun search(
        preset: DanmakuSourcePreset, servers: String, target: DanmakuTarget,
        includeCustom: Boolean, auto: Boolean, loaded: (DanmakuTrack) -> Unit,
    ) {
        reset()
        start("正在搜索${preset.label}…") {
            val list = withContext(Dispatchers.IO) {
                DanmakuSourceClient.searchEpisodes(preset, servers, target, includeCustom)
            }
            candidates = list
            val matches = list.count { it.autoMatch }
            notice = when {
                list.isEmpty() -> "未搜到弹幕，可精简片名或切换来源"
                !auto -> "请选择与当前视频一致的版本和集数"
                matches == 0 -> "未找到可靠的同集结果，请手动选择"
                else -> "正在匹配第 ${target.episode} 集…"
            }
            if (!auto || matches == 0) return@start
            val best = withTimeoutOrNull(35_000L) {
                withContext(Dispatchers.IO) {
                    DanmakuMatching.loadBest(list, target.durationMs, DanmakuSourceClient::fetchEpisodeComments)
                }
            }
            if (best != null) deliver(best, loaded)
            else notice = "没找到可用且时长相符的弹幕，可手动选集或切换来源"
        }
    }
}
