package com.moying.app

import android.os.SystemClock
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.rememberUpdatedState
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.delay
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.launch
import kotlinx.coroutines.withTimeoutOrNull

internal enum class RecoveryReason(val label: String) {
    ERROR("线路失效"), STALL("持续卡顿")
}

internal fun recoveryReason(
    resolvingError: Boolean, engineError: Boolean, requested: Boolean, buffering: Boolean,
    playing: Boolean, offline: Boolean, retry: Int,
): RecoveryReason? = when {
    offline || retry != 0 -> null
    resolvingError -> RecoveryReason.ERROR
    !requested || playing -> null
    engineError -> RecoveryReason.ERROR
    buffering -> RecoveryReason.STALL
    else -> null
}

/** A seek in either direction resets the stall window. A growing buffer is still progress. */
internal data class PlaybackSample(val position: Long, val buffered: Long) {
    fun stalledSince(start: PlaybackSample): Boolean =
        position >= start.position && position - start.position <= 500L && buffered <= start.buffered
}

private fun PlayerController.sample() = PlaybackSample(getPosition(), bufferedPosition)

internal data class PlaybackAlternative(val movie: Movie, val route: PlaybackRoute, val episode: Episode)

/** Finish on the first compatible route. Cancellation of a child alone must also release the waiter. */
internal suspend fun firstAlternative(
    search: suspend ((List<Movie>) -> Unit) -> Unit,
    choose: (List<Movie>) -> PlaybackAlternative?,
): PlaybackAlternative? = withTimeoutOrNull(25_000L) {
    coroutineScope {
        val answer = CompletableDeferred<PlaybackAlternative?>()
        val job = launch {
            try {
                search { batch ->
                    if (!answer.isCompleted) choose(batch)?.let { answer.complete(it) }
                }
            } catch (cancelled: CancellationException) {
                throw cancelled
            } catch (_: Exception) {
                // A failed source search leaves the current item available for manual retry.
            } finally {
                answer.complete(null)
            }
        }
        try { answer.await() } finally { job.cancel() }
    }
}

@Composable
internal fun PlaybackFailoverEffects(
    controller: PlayerController, tracker: AutoSourceFailoverTracker, repository: MovieRepository,
    movie: Movie, routeId: String, episode: Episode?, routes: List<PlaybackRoute>, playbackKey: String,
    active: Boolean, enabled: Boolean, resolving: Boolean, resolutionError: String?,
    cancelled: Boolean, allowOtherMovies: Boolean,
    stillCurrent: () -> Boolean, onHealthy: () -> Unit, onSearching: (Boolean) -> Unit,
    onUnavailable: () -> Unit, onSwitch: (PlaybackAlternative, RecoveryReason) -> Unit,
) {
    val engineError = controller.errorMessage
    val healthy = active && controller.isPlaying && !controller.isBuffering && engineError == null && resolutionError == null
    LaunchedEffect(playbackKey, healthy) {
        if (healthy) {
            delay(AutoSourceFailoverTracker.HealthyResetMillis)
            if (controller.isPlaying && !controller.isBuffering) {
                tracker.markPlaybackHealthy(movie.id, routeId)
                onHealthy()
            }
        }
    }
    val isCurrent by rememberUpdatedState(stillCurrent)
    val switch by rememberUpdatedState(onSwitch)
    fun cause(): RecoveryReason? = recoveryReason(
        resolutionError != null, controller.errorMessage != null, controller.playbackRequested,
        controller.isBuffering, controller.isPlaying, controller.waitingForConnection, controller.reconnectAttempt,
    )
    val reason = if (active && enabled && !cancelled && !resolving && episode != null) cause() else null
    LaunchedEffect(playbackKey, episode, reason, resolutionError, engineError, controller.engine, allowOtherMovies) {
        if (reason == null || episode == null) return@LaunchedEffect
        fun valid() = isCurrent() && cause() == reason
        val interval = if (reason == RecoveryReason.ERROR) AutoSourceFailoverTracker.ErrorTriggerDelayMillis
            else AutoSourceFailoverTracker.StallThresholdMillis
        var start = controller.sample()
        while (true) {
            delay(maxOf(interval, tracker.remainingCooldown(SystemClock.elapsedRealtime())))
            if (!valid()) return@LaunchedEffect
            if (reason == RecoveryReason.ERROR) break
            val now = controller.sample()
            if (now.stalledSince(start)) break
            start = now
        }

        val now = SystemClock.elapsedRealtime()
        if (!tracker.canTrigger(now)) return@LaunchedEffect
        tracker.markCurrentTried(movie.id, routeId)
        val sameMovie = tracker.selectFallbackRoute(episode, routes)
        if (sameMovie != null) {
            tracker.recordAttempt(now)
            switch(PlaybackAlternative(movie, sameMovie.route, sameMovie.episode), reason)
            return@LaunchedEffect
        }
        if (!allowOtherMovies) return@LaunchedEffect
        tracker.recordAttempt(now)
        onSearching(true)
        try {
            val beforeSearch = controller.sample()
            val pick = firstAlternative({ report -> repository.findAlternatives(movie.id, report) }) { batch ->
                tracker.selectFallbackMovie(episode, batch, repository::getPlaybackRoutes)?.let { (film, route, track) ->
                    PlaybackAlternative(film, route, track)
                }
            }
            currentCoroutineContext().ensureActive()
            if (!valid()) return@LaunchedEffect
            if (reason == RecoveryReason.STALL && !controller.sample().stalledSince(beforeSearch)) return@LaunchedEffect
            if (pick == null) onUnavailable() else switch(pick, reason)
        } finally {
            onSearching(false)
        }
    }
}
