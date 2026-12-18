package com.moying.app

import android.Manifest
import android.app.Notification
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.content.IntentFilter
import android.content.pm.PackageManager
import android.graphics.Bitmap
import android.graphics.drawable.Icon
import android.media.MediaMetadata
import android.media.session.MediaSession
import android.media.session.PlaybackState
import android.os.Build
import android.os.Handler
import android.os.Looper
import androidx.core.content.ContextCompat

internal const val ActionMediaTogglePlay = "com.moying.app.MEDIA_TOGGLE_PLAY"
internal const val ActionMediaForward10 = "com.moying.app.MEDIA_FORWARD_10"
internal const val ActionMediaNext = "com.moying.app.MEDIA_NEXT"

private const val MediaChannelId = "moying-media-playback"
private const val MediaNotificationId = 4102

/** 将播放器实时状态映射为系统 MediaSession 的 PlaybackState 状态码，便于单元测试与锁屏精准同步。 */
internal fun resolveMediaSessionPlaybackStateCode(
    isPlaying: Boolean,
    isBuffering: Boolean,
    hasError: Boolean,
): Int = when {
    hasError -> PlaybackState.STATE_ERROR
    isBuffering -> PlaybackState.STATE_BUFFERING
    isPlaying -> PlaybackState.STATE_PLAYING
    else -> PlaybackState.STATE_PAUSED
}

/** 计算 MediaSession 暴露的播控能力位掩码（有下一集时开放蓝牙双击/锁屏切集）。 */
internal fun resolveMediaSessionActions(canSkipNext: Boolean): Long {
    var actions = PlaybackState.ACTION_PLAY_PAUSE or
        PlaybackState.ACTION_PLAY or
        PlaybackState.ACTION_PAUSE or
        PlaybackState.ACTION_STOP or
        PlaybackState.ACTION_SEEK_TO or
        PlaybackState.ACTION_FAST_FORWARD or
        PlaybackState.ACTION_REWIND
    if (canSkipNext) {
        actions = actions or PlaybackState.ACTION_SKIP_TO_NEXT
    }
    return actions
}

/**
 * 原生系统媒体会话桥接（零第三方库增量，API 26+ 原生支持）：
 * - 接管锁屏媒体卡片、下拉快捷播控、蓝牙耳机/车机按键（播放/暂停/快进快退/下一集/进度拖拽）；
 * - 在具备通知权限时同步推送静默 MediaStyle 通知，让用户熄屏、切后台或贴边听剧时随时控播。
 */
internal class PlaybackMediaSessionController(
    context: Context,
    private val onPlay: () -> Unit,
    private val onPause: () -> Unit,
    private val onSeekTo: (Long) -> Unit,
    private val onSeekBy: (Long) -> Unit,
    private val onSkipNext: () -> Unit,
) {
    private val appContext = context.applicationContext
    private val mainHandler = Handler(Looper.getMainLooper())
    private val notificationManager = appContext.getSystemService(Context.NOTIFICATION_SERVICE) as? NotificationManager
    private val session = MediaSession(appContext, "MoyingPlayback")
    private var receiverRegistered = false
    private var released = false

    private var lastMetaTitle = ""
    private var lastMetaSubtitle = ""
    private var lastMetaDuration = -1L
    private var lastMetaArtworkKey = ""
    private var lastNotificationActive = false
    private var lastNotifiedPlaying: Boolean? = null
    private var lastNotifiedCanSkip: Boolean? = null
    private var lastNotifiedTitle = ""
    private var lastNotifiedSubtitle = ""

    private val actionReceiver = object : BroadcastReceiver() {
        override fun onReceive(context: Context?, intent: Intent?) {
            if (released) return
            when (intent?.action) {
                ActionMediaTogglePlay -> {
                    val isPlayingNow = session.controller?.playbackState?.state == PlaybackState.STATE_PLAYING
                    if (isPlayingNow) onPause() else onPlay()
                }
                ActionMediaForward10 -> onSeekBy(10_000L)
                ActionMediaNext -> onSkipNext()
            }
        }
    }

    init {
        ensureNotificationChannel()
        session.setCallback(
            object : MediaSession.Callback() {
                override fun onPlay() {
                    if (!released) this@PlaybackMediaSessionController.onPlay()
                }

                override fun onPause() {
                    if (!released) this@PlaybackMediaSessionController.onPause()
                }

                override fun onStop() {
                    if (!released) this@PlaybackMediaSessionController.onPause()
                }

                override fun onSeekTo(pos: Long) {
                    if (!released) this@PlaybackMediaSessionController.onSeekTo(pos.coerceAtLeast(0L))
                }

                override fun onFastForward() {
                    if (!released) this@PlaybackMediaSessionController.onSeekBy(10_000L)
                }

                override fun onRewind() {
                    if (!released) this@PlaybackMediaSessionController.onSeekBy(-10_000L)
                }

                override fun onSkipToNext() {
                    if (!released) this@PlaybackMediaSessionController.onSkipNext()
                }
            },
            mainHandler,
        )
        runCatching {
            val filter = IntentFilter().apply {
                addAction(ActionMediaTogglePlay)
                addAction(ActionMediaForward10)
                addAction(ActionMediaNext)
            }
            ContextCompat.registerReceiver(appContext, actionReceiver, filter, ContextCompat.RECEIVER_NOT_EXPORTED)
            receiverRegistered = true
        }
    }

    private fun ensureNotificationChannel() {
        val manager = notificationManager ?: return
        runCatching {
            val existing = manager.getNotificationChannel(MediaChannelId)
            if (existing == null) {
                val channel = NotificationChannel(
                    MediaChannelId,
                    "播放控制",
                    NotificationManager.IMPORTANCE_LOW,
                ).apply {
                    description = "锁屏、状态栏及蓝牙媒体播放控制"
                    setShowBadge(false)
                    setSound(null, null)
                    enableVibration(false)
                }
                manager.createNotificationChannel(channel)
            }
        }
    }

    private fun canPostNotification(): Boolean {
        if (notificationManager == null) return false
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
            val granted = ContextCompat.checkSelfPermission(
                appContext,
                Manifest.permission.POST_NOTIFICATIONS,
            ) == PackageManager.PERMISSION_GRANTED
            if (!granted) return false
        }
        return true
    }

    fun update(
        active: Boolean,
        title: String,
        subtitle: String,
        artworkKey: String,
        artworkBitmap: Bitmap?,
        durationMillis: Long,
        positionMillis: Long,
        bufferedPositionMillis: Long,
        isPlaying: Boolean,
        isBuffering: Boolean,
        hasError: Boolean,
        speed: Float,
        canSkipNext: Boolean,
        showNotification: Boolean,
    ) {
        if (released) return
        if (!active || title.isBlank()) {
            if (session.isActive) session.isActive = false
            cancelNotification()
            return
        }
        val safeDuration = durationMillis.coerceAtLeast(0L)
        val safePosition = positionMillis.coerceIn(0L, if (safeDuration > 0L) safeDuration else Long.MAX_VALUE)
        val safeBuffered = bufferedPositionMillis.coerceIn(0L, if (safeDuration > 0L) safeDuration else Long.MAX_VALUE)

        if (title != lastMetaTitle ||
            subtitle != lastMetaSubtitle ||
            safeDuration != lastMetaDuration ||
            artworkKey != lastMetaArtworkKey
        ) {
            lastMetaTitle = title
            lastMetaSubtitle = subtitle
            lastMetaDuration = safeDuration
            lastMetaArtworkKey = artworkKey
            val meta = MediaMetadata.Builder()
                .putString(MediaMetadata.METADATA_KEY_TITLE, title)
                .putString(MediaMetadata.METADATA_KEY_ARTIST, subtitle.ifBlank { "墨映" })
                .putString(MediaMetadata.METADATA_KEY_ALBUM, "墨映")
                .apply {
                    if (safeDuration > 0L) putLong(MediaMetadata.METADATA_KEY_DURATION, safeDuration)
                    if (artworkBitmap != null && !artworkBitmap.isRecycled) {
                        putBitmap(MediaMetadata.METADATA_KEY_ALBUM_ART, artworkBitmap)
                    }
                }
                .build()
            session.setMetadata(meta)
        }

        val stateCode = resolveMediaSessionPlaybackStateCode(isPlaying, isBuffering, hasError)
        val playbackSpeed = if (stateCode == PlaybackState.STATE_PLAYING) speed.coerceIn(0.25f, 4f) else 0f
        val state = PlaybackState.Builder()
            .setActions(resolveMediaSessionActions(canSkipNext))
            .setState(stateCode, safePosition, playbackSpeed)
            .setBufferedPosition(safeBuffered)
            .build()
        session.setPlaybackState(state)
        if (!session.isActive) session.isActive = true

        if (showNotification && canPostNotification()) {
            val needNotify = !lastNotificationActive ||
                lastNotifiedPlaying != (isPlaying || isBuffering) ||
                lastNotifiedCanSkip != canSkipNext ||
                lastNotifiedTitle != title ||
                lastNotifiedSubtitle != subtitle
            if (needNotify) {
                postMediaNotification(
                    title = title,
                    subtitle = subtitle,
                    artworkBitmap = artworkBitmap,
                    playing = isPlaying || isBuffering,
                    canSkipNext = canSkipNext,
                )
            }
        } else {
            cancelNotification()
        }
    }

    private fun postMediaNotification(
        title: String,
        subtitle: String,
        artworkBitmap: Bitmap?,
        playing: Boolean,
        canSkipNext: Boolean,
    ) {
        val manager = notificationManager ?: return
        runCatching {
            val openAppIntent = PendingIntent.getActivity(
                appContext,
                401,
                Intent(appContext, MainActivity::class.java).apply {
                    addFlags(Intent.FLAG_ACTIVITY_SINGLE_TOP or Intent.FLAG_ACTIVITY_REORDER_TO_FRONT)
                },
                PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE,
            )
            val toggleIntent = PendingIntent.getBroadcast(
                appContext,
                402,
                Intent(ActionMediaTogglePlay).setPackage(appContext.packageName),
                PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE,
            )
            val forwardIntent = PendingIntent.getBroadcast(
                appContext,
                403,
                Intent(ActionMediaForward10).setPackage(appContext.packageName),
                PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE,
            )
            val nextIntent = PendingIntent.getBroadcast(
                appContext,
                404,
                Intent(ActionMediaNext).setPackage(appContext.packageName),
                PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE,
            )

            val toggleAction = Notification.Action.Builder(
                Icon.createWithResource(
                    appContext,
                    if (playing) android.R.drawable.ic_media_pause else android.R.drawable.ic_media_play,
                ),
                if (playing) "暂停" else "播放",
                toggleIntent,
            ).build()
            val forwardAction = Notification.Action.Builder(
                Icon.createWithResource(appContext, android.R.drawable.ic_media_ff),
                "快进10秒",
                forwardIntent,
            ).build()

            val style = Notification.MediaStyle()
                .setMediaSession(session.sessionToken)
                .apply {
                    if (canSkipNext) setShowActionsInCompactView(0, 1, 2)
                    else setShowActionsInCompactView(0, 1)
                }

            val builder = Notification.Builder(appContext, MediaChannelId)
                .setSmallIcon(if (playing) android.R.drawable.ic_media_play else android.R.drawable.ic_media_pause)
                .setContentTitle(title)
                .setContentText(subtitle.ifBlank { "墨映播放中" })
                .setContentIntent(openAppIntent)
                .setOnlyAlertOnce(true)
                .setOngoing(playing)
                .setVisibility(Notification.VISIBILITY_PUBLIC)
                .setStyle(style)
                .addAction(toggleAction)
                .addAction(forwardAction)
            if (canSkipNext) {
                val nextAction = Notification.Action.Builder(
                    Icon.createWithResource(appContext, android.R.drawable.ic_media_next),
                    "下一集",
                    nextIntent,
                ).build()
                builder.addAction(nextAction)
            }
            if (artworkBitmap != null && !artworkBitmap.isRecycled) {
                builder.setLargeIcon(artworkBitmap)
            }
            manager.notify(MediaNotificationId, builder.build())
            lastNotificationActive = true
            lastNotifiedPlaying = playing
            lastNotifiedCanSkip = canSkipNext
            lastNotifiedTitle = title
            lastNotifiedSubtitle = subtitle
        }
    }

    private fun cancelNotification() {
        if (!lastNotificationActive) return
        lastNotificationActive = false
        lastNotifiedPlaying = null
        lastNotifiedCanSkip = null
        runCatching { notificationManager?.cancel(MediaNotificationId) }
    }

    fun release() {
        if (released) return
        released = true
        cancelNotification()
        if (receiverRegistered) {
            runCatching { appContext.unregisterReceiver(actionReceiver) }
            receiverRegistered = false
        }
        runCatching {
            session.isActive = false
            session.release()
        }
    }
}
