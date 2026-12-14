package com.moying.app

import android.content.Context
import android.net.ConnectivityManager
import android.net.Network
import android.net.NetworkCapabilities
import android.os.Handler
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.media3.common.PlaybackException
import androidx.media3.datasource.HttpDataSource
import okhttp3.HttpUrl.Companion.toHttpUrlOrNull
import java.io.FileNotFoundException
import javax.net.ssl.SSLHandshakeException
import javax.net.ssl.SSLPeerUnverifiedException

/** Registration reports the current network immediately. Only a transition should reopen a stream. */
internal class DefaultNetworkChanges<T : Any>(initial: T?) {
    private var current = initial
    private var previous = initial
    private var validated = false
    private var lost = initial == null
    val offline: Boolean get() = current == null

    fun available(network: T) {
        if (network == current) return
        current = network
        validated = false
    }

    fun lost(network: T) {
        if (current != network) return
        current = null
        previous = null
        validated = false
        lost = true
    }

    fun capabilities(network: T, valid: Boolean, internet: Boolean = valid): Boolean {
        if (current != network) return false
        // Some private networks never validate. Permit one attempt after a hard disconnect.
        if (!valid && lost && internet && !validated && previous == null) {
            previous = network
            lost = false
            return true
        }
        if (!valid) {
            if (validated) lost = true
            validated = false
            return false
        }
        val restored = lost || previous != network
        validated = true
        previous = network
        lost = false
        return restored
    }
}

/** All callbacks, including recovery and cancellation, run on the player's looper. */
internal class PlaybackNetworkMonitor(
    context: Context,
    private val handler: Handler,
    private val onRestored: () -> Unit,
) {
    private val manager = context.applicationContext.getSystemService(ConnectivityManager::class.java)
    private var callback: ConnectivityManager.NetworkCallback? = null
    var offline by mutableStateOf(false)
        private set

    fun start() {
        val connectivity = manager ?: return
        if (callback != null) return
        runCatching {
            val changes = DefaultNetworkChanges(connectivity.activeNetwork)
            val listener = object : ConnectivityManager.NetworkCallback() {
                override fun onAvailable(network: Network) {
                    if (callback !== this) return
                    changes.available(network)
                    // Wait for usable capabilities on a newly restored network.
                }
                override fun onLost(network: Network) {
                    if (callback !== this) return
                    changes.lost(network)
                    offline = changes.offline
                }
                override fun onCapabilitiesChanged(network: Network, capabilities: NetworkCapabilities) {
                    if (callback !== this) return
                    val internet = capabilities.hasCapability(NetworkCapabilities.NET_CAPABILITY_INTERNET)
                    val validated = internet && capabilities.hasCapability(NetworkCapabilities.NET_CAPABILITY_VALIDATED)
                    val restored = changes.capabilities(network, validated, internet)
                    if (restored) {
                        offline = false
                        onRestored()
                    }
                }
            }
            connectivity.registerDefaultNetworkCallback(listener, handler)
            callback = listener
            offline = changes.offline
        }
    }

    fun stop() {
        val old = callback ?: return
        callback = null
        offline = false
        runCatching { manager?.unregisterNetworkCallback(old) }
    }
}

internal fun isNetworkStream(url: String): Boolean {
    val host = url.toHttpUrlOrNull()?.host ?: return false
    return host != "localhost" && host != "::1" && !host.startsWith("127.")
}

internal fun retryablePlaybackStatus(status: Int): Boolean =
    status == 408 || status == 425 || status == 429 || status in 500..599

internal fun retryablePlaybackError(code: Int, cause: Throwable?): Boolean {
    for (error in generateSequence(cause) { it.cause }.take(10)) {
        when (error) {
            is HttpDataSource.InvalidResponseCodeException ->
                return retryablePlaybackStatus(error.responseCode)
            is SSLHandshakeException, is SSLPeerUnverifiedException, is FileNotFoundException -> return false
        }
    }
    return code == PlaybackException.ERROR_CODE_IO_NETWORK_CONNECTION_FAILED ||
        code == PlaybackException.ERROR_CODE_IO_NETWORK_CONNECTION_TIMEOUT ||
        code == PlaybackException.ERROR_CODE_IO_UNSPECIFIED ||
        code == PlaybackException.ERROR_CODE_TIMEOUT
}

/** Time with no media progress. During loading, newly buffered media counts as progress too. */
internal class PlaybackStallClock(private val thresholdMs: Long = 20_000L) {
    private var since = -1L
    private var position = 0L
    private var buffered = 0L
    private var loading = false

    fun reset() { since = -1L }

    fun stalled(now: Long, positionMs: Long, bufferedMs: Long, buffering: Boolean): Boolean {
        if (since < 0 || loading != buffering || positionMs != position || (buffering && bufferedMs > buffered)) {
            since = now
            position = positionMs
            buffered = bufferedMs
            loading = buffering
        }
        return now - since >= thresholdMs
    }
}
