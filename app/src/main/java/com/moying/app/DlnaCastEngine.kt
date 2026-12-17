package com.moying.app

import android.content.Context
import android.net.wifi.WifiManager
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.runtime.Composable
import androidx.compose.runtime.Immutable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.unit.dp
import okhttp3.MediaType.Companion.toMediaType
import okhttp3.OkHttpClient
import okhttp3.Request
import okhttp3.RequestBody.Companion.toRequestBody
import java.io.File
import java.io.IOException
import java.net.BindException
import java.net.DatagramPacket
import java.net.InetAddress
import java.net.InetSocketAddress
import java.net.MulticastSocket
import java.net.SocketTimeoutException
import java.net.URI
import java.util.Locale
import java.util.concurrent.TimeUnit

@Immutable
internal data class DlnaDevice(
    val id: String,
    val name: String,
    val host: String,
    val controlUrl: String,
    val serviceType: String = DlnaProtocol.AV_TRANSPORT_SERVICE,
    val manufacturer: String = "",
    val modelName: String = "",
    val renderingControlUrl: String? = null,
    val renderingServiceType: String = DlnaProtocol.RENDERING_CONTROL_SERVICE,
) {
    val subtitle: String
        get() = listOf(manufacturer, modelName, host)
            .map { it.trim() }
            .filter { it.isNotEmpty() && !it.equals("Unknown", ignoreCase = true) }
            .distinct()
            .joinToString(" · ")
}

@Immutable
internal data class DlnaCastOptions(
    val subtitleUri: String? = null,
    val subtitleMimeType: String = "text/srt",
    val mimeType: String? = null,
)

@Immutable
internal data class DlnaPlaybackInfo(
    val positionMillis: Long = 0L,
    val durationMillis: Long = 0L,
    val transportState: String? = null,
) {
    val stateLabel: String
        get() = when (transportState?.uppercase(Locale.ROOT)) {
            "PLAYING" -> "电视播放中"
            "PAUSED_PLAYBACK" -> "电视已暂停"
            "TRANSITIONING" -> "电视缓冲中"
            "STOPPED" -> "电视已停止"
            "NO_MEDIA_PRESENT" -> "等待载入媒体"
            else -> "已连接电视"
        }
}

internal data class PreparedCastMedia(
    val castUrl: String,
    val options: DlnaCastOptions,
    val modeLabel: String?,
)

/**
 * 纯 Kotlin DLNA / UPnP AVTransport + RenderingControl 协议栈：
 * 协议编解码、多目标 SSDP 发现、DIDL-Lite 字幕扩展与 RenderingControl 音量控制借鉴自 MIT 开源项目 yinnho/UPnPCast，
 * 零第三方 UI/服务器依赖，完整支持局域网电视发现、播放控制、实时进度/状态回读、音量与静音控制。
 */
internal object DlnaProtocol {
    const val SSDP_ADDRESS = "239.255.255.250"
    const val SSDP_PORT = 1900
    const val AV_TRANSPORT_SERVICE = "urn:schemas-upnp-org:service:AVTransport:1"
    const val RENDERING_CONTROL_SERVICE = "urn:schemas-upnp-org:service:RenderingControl:1"
    const val MEDIA_RENDERER_DEVICE = "urn:schemas-upnp-org:device:MediaRenderer:1"

    val SSDP_SEARCH_TARGETS = listOf(
        "upnp:rootdevice",
        MEDIA_RENDERER_DEVICE,
        AV_TRANSPORT_SERVICE,
        "ssdp:all",
    )

    private val LocationHeaderRegex = Regex("(?im)^LOCATION\\s*:\\s*(\\S+)")
    private val NtsHeaderRegex = Regex("(?im)^NTS\\s*:\\s*(\\S+)")
    private val ServiceBlockRegex = Regex("(?is)<service\\b[^>]*>(.*?)</service>")

    fun buildMSearchRequest(searchTarget: String = AV_TRANSPORT_SERVICE): ByteArray =
        buildString {
            append("M-SEARCH * HTTP/1.1\r\n")
            append("HOST: $SSDP_ADDRESS:$SSDP_PORT\r\n")
            append("MAN: \"ssdp:discover\"\r\n")
            append("MX: 2\r\n")
            append("ST: $searchTarget\r\n")
            append("USER-AGENT: Moying-DLNA/1.0\r\n")
            append("\r\n")
        }.toByteArray(Charsets.UTF_8)

    fun parseSsdpLocation(response: String): String? {
        if (response.startsWith("NOTIFY", ignoreCase = true)) {
            val nts = NtsHeaderRegex.find(response)?.groupValues?.getOrNull(1)?.trim()
            if (nts.equals("ssdp:byebye", ignoreCase = true)) return null
        }
        return LocationHeaderRegex.find(response)?.groupValues?.getOrNull(1)?.trim()?.takeIf {
            it.startsWith("http://", ignoreCase = true) || it.startsWith("https://", ignoreCase = true)
        }
    }

    fun parseDeviceDescription(locationUrl: String, xml: String): DlnaDevice? {
        val baseUri = runCatching {
            val urlBase = extractXmlTag(xml, "URLBase")?.trim()?.takeIf { it.isNotEmpty() }
            URI(urlBase ?: locationUrl)
        }.getOrNull() ?: return null
        val friendlyName = extractXmlTag(xml, "friendlyName")?.let(::unescapeXml)?.trim()
            ?.takeIf { it.isNotEmpty() } ?: baseUri.host ?: "局域网电视"
        val manufacturer = extractXmlTag(xml, "manufacturer")?.let(::unescapeXml)?.trim().orEmpty()
        val modelName = extractXmlTag(xml, "modelName")?.let(::unescapeXml)?.trim().orEmpty()
        val udn = extractXmlTag(xml, "UDN")?.trim()?.takeIf { it.isNotEmpty() } ?: locationUrl

        var avControlUrl: String? = null
        var avServiceType = AV_TRANSPORT_SERVICE
        var rcControlUrl: String? = null
        var rcServiceType = RENDERING_CONTROL_SERVICE

        for (match in ServiceBlockRegex.findAll(xml)) {
            val block = match.groupValues[1]
            val serviceType = extractXmlTag(block, "serviceType")?.trim().orEmpty()
            val rawControl = extractXmlTag(block, "controlURL")?.trim().orEmpty()
            if (rawControl.isEmpty()) continue
            val resolvedControl = runCatching { baseUri.resolve(rawControl).toString() }.getOrNull() ?: continue
            when {
                avControlUrl == null && serviceType.contains("AVTransport", ignoreCase = true) -> {
                    avControlUrl = resolvedControl
                    avServiceType = serviceType
                }
                rcControlUrl == null && serviceType.contains("RenderingControl", ignoreCase = true) -> {
                    rcControlUrl = resolvedControl
                    rcServiceType = serviceType
                }
            }
        }
        val finalAvControl = avControlUrl ?: return null
        return DlnaDevice(
            id = udn,
            name = friendlyName,
            host = baseUri.host.orEmpty(),
            controlUrl = finalAvControl,
            serviceType = avServiceType,
            manufacturer = manufacturer,
            modelName = modelName,
            renderingControlUrl = rcControlUrl,
            renderingServiceType = rcServiceType,
        )
    }

    fun formatDlnaTime(millis: Long): String {
        val totalSeconds = millis.coerceAtLeast(0L) / 1000L
        val h = totalSeconds / 3600L
        val m = (totalSeconds % 3600L) / 60L
        val s = totalSeconds % 60L
        return String.format(Locale.ROOT, "%02d:%02d:%02d", h, m, s)
    }

    fun parseDlnaTimeToMillis(raw: String?): Long {
        val text = raw?.trim().orEmpty()
        if (text.isEmpty() || text.equals("NOT_IMPLEMENTED", ignoreCase = true)) return 0L
        val parts = text.split(':')
        if (parts.size != 3) return 0L
        val h = parts[0].toLongOrNull() ?: return 0L
        val m = parts[1].toLongOrNull() ?: return 0L
        val s = parts[2].toDoubleOrNull() ?: return 0L
        return ((h * 3600.0 + m * 60.0 + s) * 1000.0).toLong().coerceAtLeast(0L)
    }

    fun buildDidlMetadata(
        mediaUrl: String,
        title: String,
        options: DlnaCastOptions = DlnaCastOptions(),
    ): String {
        val mime = options.mimeType ?: DlnaLocalMediaHelper.detectMimeType(mediaUrl).substringBefore(';')
        val upnpClass = if (mime.startsWith("audio/")) "object.item.audioItem.musicTrack" else "object.item.videoItem"
        val safeSub = options.subtitleUri?.takeIf { it.isNotBlank() }?.let(::escapeXml)
        val secNs = if (safeSub != null) """ xmlns:sec="http://www.samsung.com/sec/"""" else ""
        val subElem = safeSub?.let { "<sec:SubtitleUri>$it</sec:SubtitleUri>" }.orEmpty()
        val subRes = safeSub?.let { """<res protocolInfo="http-get:*:${options.subtitleMimeType}:*">$it</res>""" }.orEmpty()
        return """<DIDL-Lite xmlns="urn:schemas-upnp-org:metadata-1-0/DIDL-Lite/" xmlns:dc="http://purl.org/dc/elements/1.1/" xmlns:upnp="urn:schemas-upnp-org:metadata-1-0/upnp/"$secNs><item id="1" parentID="0" restricted="1"><dc:title>${escapeXml(title.ifBlank { "墨映投屏" })}</dc:title><upnp:class>$upnpClass</upnp:class>$subElem<res protocolInfo="http-get:*:$mime:*">${escapeXml(mediaUrl)}</res>$subRes</item></DIDL-Lite>"""
    }

    fun buildSetUriSoap(
        mediaUrl: String,
        title: String,
        serviceType: String = AV_TRANSPORT_SERVICE,
        options: DlnaCastOptions = DlnaCastOptions(),
    ): String {
        val didl = buildDidlMetadata(mediaUrl, title, options)
        return wrapSoap(
            serviceType = serviceType,
            action = "SetAVTransportURI",
            body = "<InstanceID>0</InstanceID><CurrentURI>${escapeXml(mediaUrl)}</CurrentURI><CurrentURIMetaData>${escapeXml(didl)}</CurrentURIMetaData>",
        )
    }

    fun buildPlaySoap(serviceType: String = AV_TRANSPORT_SERVICE): String = wrapSoap(
        serviceType = serviceType,
        action = "Play",
        body = "<InstanceID>0</InstanceID><Speed>1</Speed>",
    )

    fun buildPauseSoap(serviceType: String = AV_TRANSPORT_SERVICE): String = wrapSoap(
        serviceType = serviceType,
        action = "Pause",
        body = "<InstanceID>0</InstanceID>",
    )

    fun buildStopSoap(serviceType: String = AV_TRANSPORT_SERVICE): String = wrapSoap(
        serviceType = serviceType,
        action = "Stop",
        body = "<InstanceID>0</InstanceID>",
    )

    fun buildSeekSoap(positionMillis: Long, serviceType: String = AV_TRANSPORT_SERVICE): String = wrapSoap(
        serviceType = serviceType,
        action = "Seek",
        body = "<InstanceID>0</InstanceID><Unit>REL_TIME</Unit><Target>${formatDlnaTime(positionMillis)}</Target>",
    )

    fun buildGetPositionInfoSoap(serviceType: String = AV_TRANSPORT_SERVICE): String = wrapSoap(
        serviceType = serviceType,
        action = "GetPositionInfo",
        body = "<InstanceID>0</InstanceID>",
    )

    fun buildGetTransportInfoSoap(serviceType: String = AV_TRANSPORT_SERVICE): String = wrapSoap(
        serviceType = serviceType,
        action = "GetTransportInfo",
        body = "<InstanceID>0</InstanceID>",
    )

    fun buildGetVolumeSoap(serviceType: String = RENDERING_CONTROL_SERVICE): String = wrapSoap(
        serviceType = serviceType,
        action = "GetVolume",
        body = "<InstanceID>0</InstanceID><Channel>Master</Channel>",
    )

    fun buildSetVolumeSoap(volume: Int, serviceType: String = RENDERING_CONTROL_SERVICE): String = wrapSoap(
        serviceType = serviceType,
        action = "SetVolume",
        body = "<InstanceID>0</InstanceID><Channel>Master</Channel><DesiredVolume>${volume.coerceIn(0, 100)}</DesiredVolume>",
    )

    fun buildGetMuteSoap(serviceType: String = RENDERING_CONTROL_SERVICE): String = wrapSoap(
        serviceType = serviceType,
        action = "GetMute",
        body = "<InstanceID>0</InstanceID><Channel>Master</Channel>",
    )

    fun buildSetMuteSoap(muted: Boolean, serviceType: String = RENDERING_CONTROL_SERVICE): String = wrapSoap(
        serviceType = serviceType,
        action = "SetMute",
        body = "<InstanceID>0</InstanceID><Channel>Master</Channel><DesiredMute>${if (muted) 1 else 0}</DesiredMute>",
    )

    fun parsePositionInfo(xml: String): Pair<Long, Long>? {
        val rel = extractXmlTag(xml, "RelTime")
        val dur = extractXmlTag(xml, "TrackDuration")
        if (rel == null && dur == null) return null
        return parseDlnaTimeToMillis(rel) to parseDlnaTimeToMillis(dur)
    }

    fun parseTransportState(xml: String): String? =
        extractXmlTag(xml, "CurrentTransportState")?.trim()?.takeIf { it.isNotEmpty() }

    fun parseVolume(xml: String): Int? =
        extractXmlTag(xml, "CurrentVolume")?.trim()?.toIntOrNull()?.coerceIn(0, 100)

    fun parseMute(xml: String): Boolean? =
        when (extractXmlTag(xml, "CurrentMute")?.trim()?.lowercase(Locale.ROOT)) {
            "1", "true", "on" -> true
            "0", "false", "off" -> false
            else -> null
        }

    private fun wrapSoap(serviceType: String, action: String, body: String): String =
        """<?xml version="1.0" encoding="utf-8"?><s:Envelope xmlns:s="http://schemas.xmlsoap.org/soap/envelope/" s:encodingStyle="http://schemas.xmlsoap.org/soap/encoding/"><s:Body><u:$action xmlns:u="$serviceType">$body</u:$action></s:Body></s:Envelope>"""

    internal fun escapeXml(raw: String): String = buildString(raw.length + 16) {
        for (ch in raw) {
            when (ch) {
                '&' -> append("&amp;")
                '<' -> append("&lt;")
                '>' -> append("&gt;")
                '"' -> append("&quot;")
                '\'' -> append("&apos;")
                else -> append(ch)
            }
        }
    }

    private fun unescapeXml(raw: String): String = raw
        .replace("&amp;", "&")
        .replace("&lt;", "<")
        .replace("&gt;", ">")
        .replace("&quot;", "\"")
        .replace("&apos;", "'")

    internal fun extractXmlTag(xml: String, tag: String): String? =
        Regex("(?is)<(?:[a-zA-Z0-9_-]+:)?$tag\\b[^>]*>(.*?)</(?:[a-zA-Z0-9_-]+:)?$tag>")
            .find(xml)?.groupValues?.getOrNull(1)
}

/** 局域网 DLNA 设备发现、中继准备与全功能 SOAP 遥控客户端（全部网络方法须在 Dispatchers.IO 调用）。 */
internal object DlnaCastClient {
    private val xmlMediaType = "text/xml; charset=\"utf-8\"".toMediaType()
    private val http = OkHttpClient.Builder()
        .connectTimeout(4, TimeUnit.SECONDS)
        .readTimeout(5, TimeUnit.SECONDS)
        .writeTimeout(4, TimeUnit.SECONDS)
        .build()

    fun discover(context: Context, scanMillis: Long = 2_600L): List<DlnaDevice> {
        val wifi = context.applicationContext.getSystemService(Context.WIFI_SERVICE) as? WifiManager
        val lock = runCatching { wifi?.createMulticastLock("moying-dlna-scan")?.apply { setReferenceCounted(false); acquire() } }.getOrNull()
        val locations = LinkedHashSet<String>()
        try {
            val groupAddr = InetAddress.getByName(DlnaProtocol.SSDP_ADDRESS)
            val groupSocket = InetSocketAddress(groupAddr, DlnaProtocol.SSDP_PORT)
            val socket = MulticastSocket(null)
            try {
                socket.reuseAddress = true
                try {
                    socket.bind(InetSocketAddress(DlnaProtocol.SSDP_PORT))
                } catch (_: BindException) {
                    socket.bind(InetSocketAddress(0))
                }
                socket.timeToLive = 4
                runCatching { socket.joinGroup(groupSocket, null) }
                socket.soTimeout = 350
                for (st in DlnaProtocol.SSDP_SEARCH_TARGETS) {
                    val req = DlnaProtocol.buildMSearchRequest(st)
                    runCatching { socket.send(DatagramPacket(req, req.size, groupAddr, DlnaProtocol.SSDP_PORT)) }
                }
                val deadline = System.currentTimeMillis() + scanMillis
                val buf = ByteArray(4096)
                while (System.currentTimeMillis() < deadline) {
                    try {
                        val packet = DatagramPacket(buf, buf.size)
                        socket.receive(packet)
                        val text = String(packet.data, 0, packet.length, Charsets.UTF_8)
                        if (text.startsWith("HTTP/", ignoreCase = true) || text.startsWith("NOTIFY", ignoreCase = true)) {
                            DlnaProtocol.parseSsdpLocation(text)?.let(locations::add)
                        }
                    } catch (_: SocketTimeoutException) {
                        // 继续等待至扫描窗口结束
                    }
                }
            } finally {
                runCatching { socket.leaveGroup(groupSocket, null) }
                runCatching { socket.close() }
            }
        } catch (_: Exception) {
            // 局域网不可达时返回空列表交由界面友好提示
        } finally {
            runCatching { if (lock?.isHeld == true) lock.release() }
        }
        val devices = ArrayList<DlnaDevice>()
        val seenIds = HashSet<String>()
        for (location in locations) {
            val xml = fetchXmlWithRetry(location) ?: continue
            val device = DlnaProtocol.parseDeviceDescription(location, xml) ?: continue
            if (seenIds.add(device.id)) devices += device
        }
        return devices.sortedBy { it.name.lowercase(Locale.ROOT) }
    }

    private fun fetchXmlWithRetry(location: String): String? {
        repeat(2) {
            val xml = runCatching {
                http.newCall(Request.Builder().url(location).get().build()).execute().use { resp ->
                    if (resp.isSuccessful) resp.body?.string() else null
                }
            }.getOrNull()
            if (!xml.isNullOrBlank()) return xml
        }
        return null
    }

    /**
     * 智能准备待投屏媒体地址：
     * - 本地 `file://` 文件：经 DlnaLocalMediaServer 局域网 Range 直推；
     * - 已完成离线缓存的剧集：复用 StreamingCacheProxy 本地磁盘缓存经局域网中继推送；
     * - 含自定义请求头（Referer/Cookie/UA）的片源：经局域网中继附带请求头推送；
     * - 普通直链：零中继直连电视；
     * - 若已加载外挂字幕，自动托管为 UTF-8 `.srt` 附带至 DIDL-Lite。
     */
    fun prepareCastMedia(
        context: Context,
        rawUrl: String,
        contentKey: String,
        headers: Map<String, String>,
        externalSubtitle: SubtitleTrack?,
        subtitleOffsetMillis: Long,
    ): PreparedCastMedia {
        val trimmed = rawUrl.trim()
        require(trimmed.isNotBlank()) { "当前片源暂无可投屏地址" }
        val subtitleUri = externalSubtitle?.let { DlnaLocalMediaServer.registerSubtitle(it, subtitleOffsetMillis) }
        val mime = DlnaLocalMediaHelper.detectMimeType(trimmed).substringBefore(';')

        if (trimmed.startsWith("file://", ignoreCase = true) || trimmed.startsWith("/")) {
            val path = if (trimmed.startsWith("file://", ignoreCase = true)) {
                runCatching { URI(trimmed).path }.getOrNull().orEmpty()
            } else trimmed
            val lanUrl = DlnaLocalMediaServer.registerFile(File(path), mime)
                ?: throw IOException("无法启动局域网文件服务，请确认已连接 Wi-Fi 且文件可读")
            return PreparedCastMedia(
                castUrl = lanUrl,
                options = DlnaCastOptions(subtitleUri = subtitleUri, mimeType = mime),
                modeLabel = if (subtitleUri != null) "本地文件局域网直推 · 含外挂字幕" else "本地文件局域网直推",
            )
        }

        if (!trimmed.startsWith("http://", ignoreCase = true) && !trimmed.startsWith("https://", ignoreCase = true)) {
            throw IllegalArgumentException("当前播放地址暂不支持 DLNA 投屏")
        }

        val cacheProxy = StreamingCacheProxy.get(context.applicationContext)
        val offlineCached = contentKey.isNotBlank() && cacheProxy.offlineReady(trimmed, contentKey, headers)
        if (offlineCached) {
            val loopback = cacheProxy.proxyUrl(trimmed, contentKey, headers)
            val lanUrl = DlnaLocalMediaServer.registerHttpRelay(loopback, emptyMap(), mime)
            if (lanUrl != null) {
                return PreparedCastMedia(
                    castUrl = lanUrl,
                    options = DlnaCastOptions(subtitleUri = subtitleUri, mimeType = mime),
                    modeLabel = if (subtitleUri != null) "离线缓存局域网直推 · 含外挂字幕" else "离线缓存局域网直推",
                )
            }
        }

        if (headers.isNotEmpty()) {
            val lanUrl = DlnaLocalMediaServer.registerHttpRelay(trimmed, headers, mime)
                ?: throw IOException("无法启动局域网鉴权中继，请确认手机已连接 Wi-Fi")
            return PreparedCastMedia(
                castUrl = lanUrl,
                options = DlnaCastOptions(subtitleUri = subtitleUri, mimeType = mime),
                modeLabel = if (subtitleUri != null) "局域网代理鉴权直推 · 含外挂字幕" else "局域网代理鉴权直推",
            )
        }

        return PreparedCastMedia(
            castUrl = trimmed,
            options = DlnaCastOptions(subtitleUri = subtitleUri, mimeType = mime),
            modeLabel = if (subtitleUri != null) "直链投屏 · 含外挂字幕" else null,
        )
    }

    fun castMedia(
        device: DlnaDevice,
        mediaUrl: String,
        title: String,
        startPositionMillis: Long = 0L,
        options: DlnaCastOptions = DlnaCastOptions(),
    ) {
        if (!mediaUrl.startsWith("http://", ignoreCase = true) && !mediaUrl.startsWith("https://", ignoreCase = true)) {
            throw IllegalArgumentException("当前播放地址不是局域网电视可直接拉取的 HTTP(S) 链接")
        }
        runCatching { sendSoap(device.controlUrl, device.serviceType, "Stop", DlnaProtocol.buildStopSoap(device.serviceType)) }
        sendSoap(device.controlUrl, device.serviceType, "SetAVTransportURI", DlnaProtocol.buildSetUriSoap(mediaUrl, title, device.serviceType, options))
        sendSoap(device.controlUrl, device.serviceType, "Play", DlnaProtocol.buildPlaySoap(device.serviceType))
        if (startPositionMillis >= 5_000L) {
            // 借鉴 UPnPCast：等待电视端完成起播状态切换后再发 Seek，显著提高起播定位成功率。
            runCatching { Thread.sleep(1_000L) }
            runCatching { sendSoap(device.controlUrl, device.serviceType, "Seek", DlnaProtocol.buildSeekSoap(startPositionMillis, device.serviceType)) }
        }
    }

    fun play(device: DlnaDevice) = sendSoap(device.controlUrl, device.serviceType, "Play", DlnaProtocol.buildPlaySoap(device.serviceType))

    fun pause(device: DlnaDevice) = sendSoap(device.controlUrl, device.serviceType, "Pause", DlnaProtocol.buildPauseSoap(device.serviceType))

    fun stop(device: DlnaDevice) = sendSoap(device.controlUrl, device.serviceType, "Stop", DlnaProtocol.buildStopSoap(device.serviceType))

    fun seek(device: DlnaDevice, positionMillis: Long) =
        sendSoap(device.controlUrl, device.serviceType, "Seek", DlnaProtocol.buildSeekSoap(positionMillis, device.serviceType))

    fun queryPlaybackInfo(device: DlnaDevice): DlnaPlaybackInfo? {
        val posXml = runCatching {
            sendSoap(device.controlUrl, device.serviceType, "GetPositionInfo", DlnaProtocol.buildGetPositionInfoSoap(device.serviceType))
        }.getOrNull()
        val stateXml = runCatching {
            sendSoap(device.controlUrl, device.serviceType, "GetTransportInfo", DlnaProtocol.buildGetTransportInfoSoap(device.serviceType))
        }.getOrNull()
        val posPair = posXml?.let(DlnaProtocol::parsePositionInfo)
        val state = stateXml?.let(DlnaProtocol::parseTransportState)
        if (posPair == null && state == null) return null
        return DlnaPlaybackInfo(
            positionMillis = posPair?.first ?: 0L,
            durationMillis = posPair?.second ?: 0L,
            transportState = state,
        )
    }

    fun getVolume(device: DlnaDevice): Int? {
        val url = device.renderingControlUrl ?: return null
        return runCatching {
            DlnaProtocol.parseVolume(sendSoap(url, device.renderingServiceType, "GetVolume", DlnaProtocol.buildGetVolumeSoap(device.renderingServiceType)))
        }.getOrNull()
    }

    fun setVolume(device: DlnaDevice, volume: Int) {
        val url = device.renderingControlUrl ?: throw IOException("当前电视未声明音量控制服务")
        sendSoap(url, device.renderingServiceType, "SetVolume", DlnaProtocol.buildSetVolumeSoap(volume, device.renderingServiceType))
    }

    fun getMute(device: DlnaDevice): Boolean? {
        val url = device.renderingControlUrl ?: return null
        return runCatching {
            DlnaProtocol.parseMute(sendSoap(url, device.renderingServiceType, "GetMute", DlnaProtocol.buildGetMuteSoap(device.renderingServiceType)))
        }.getOrNull()
    }

    fun setMute(device: DlnaDevice, muted: Boolean) {
        val url = device.renderingControlUrl ?: throw IOException("当前电视未声明静音控制服务")
        sendSoap(url, device.renderingServiceType, "SetMute", DlnaProtocol.buildSetMuteSoap(muted, device.renderingServiceType))
    }

    private fun sendSoap(url: String, serviceType: String, action: String, soapXml: String): String {
        val request = Request.Builder()
            .url(url)
            .header("SOAPAction", "\"$serviceType#$action\"")
            .header("Content-Type", "text/xml; charset=\"utf-8\"")
            .post(soapXml.toRequestBody(xmlMediaType))
            .build()
        http.newCall(request).execute().use { response ->
            val body = response.body?.string().orEmpty()
            if (!response.isSuccessful) {
                throw IOException("电视响应异常（HTTP ${response.code}）")
            }
            return body
        }
    }
}

@Composable
internal fun DlnaCastPanelContent(
    devices: List<DlnaDevice>,
    scanning: Boolean,
    connectedDevice: DlnaDevice?,
    playbackInfo: DlnaPlaybackInfo?,
    castModeLabel: String?,
    tvVolume: Int?,
    tvMuted: Boolean,
    statusMessage: String?,
    canCastCurrent: Boolean,
    onRescan: () -> Unit,
    onSelectDevice: (DlnaDevice) -> Unit,
    onPlay: () -> Unit,
    onPause: () -> Unit,
    onSeekTo: (Long) -> Unit,
    onSeekDelta: (Long) -> Unit,
    onSyncPosition: () -> Unit,
    onVolumeDelta: (Int) -> Unit,
    onToggleMute: () -> Unit,
    onDisconnect: () -> Unit,
) {
    val onMedia = LocalVideoBackdrop.current != null
    val primaryText = if (onMedia) VideoOverlayTokens.TextPrimary else Theme.Colors.Text
    val secondaryText = if (onMedia) VideoOverlayTokens.TextSecondary else Theme.Colors.Secondary
    val cardBg = if (onMedia) VideoOverlayTokens.CardSurface else Theme.Colors.Surface.copy(alpha = if (Theme.isDark) 0.34f else 0.48f)
    val cardBorder = if (onMedia) VideoOverlayTokens.FieldBorder else Theme.Glass.RimLight
    Column(
        Modifier.fillMaxWidth().verticalScroll(rememberScrollState()).padding(Theme.Space.Small),
        verticalArrangement = Arrangement.spacedBy(Theme.Space.Medium),
    ) {
        if (connectedDevice != null) {
            val tvPos = playbackInfo?.positionMillis ?: 0L
            val tvDur = playbackInfo?.durationMillis ?: 0L
            Column(verticalArrangement = Arrangement.spacedBy(Theme.Space.Small)) {
                Row(
                    Modifier.fillMaxWidth(),
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.SpaceBetween,
                ) {
                    AppText(
                        "正在投屏：${connectedDevice.name}",
                        style = Theme.Type.Label,
                        color = Theme.Colors.Accent,
                        maxLines = 1,
                        modifier = Modifier.weight(1f),
                    )
                    AppText(
                        playbackInfo?.stateLabel ?: "已连接",
                        style = Theme.Type.Micro,
                        color = Theme.Colors.Secondary,
                    )
                }
                if (!castModeLabel.isNullOrBlank()) {
                    AppText(castModeLabel, style = Theme.Type.Micro, color = Theme.Colors.Secondary)
                }
                if (tvDur > 0L) {
                    Row(
                        Modifier.fillMaxWidth(),
                        horizontalArrangement = Arrangement.SpaceBetween,
                        verticalAlignment = Alignment.CenterVertically,
                    ) {
                        AppText("电视进度", style = Theme.Type.Micro, color = Theme.Colors.Secondary)
                        AppText("${formatTime(tvPos)} / ${formatTime(tvDur)}", style = Theme.Type.NumericMicro, color = Theme.Colors.Text)
                    }
                    SeekBar(
                        position = tvPos,
                        duration = tvDur,
                        onSeek = onSeekTo,
                        modifier = Modifier.fillMaxWidth().height(28.dp),
                    )
                }
                if (!statusMessage.isNullOrBlank()) {
                    AppText(statusMessage, style = Theme.Type.Caption, color = Theme.Colors.Secondary)
                }
                Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(Theme.Space.Small)) {
                    ActionButton("电视播放", onPlay, Modifier.weight(1f))
                    ActionButton("电视暂停", onPause, Modifier.weight(1f), primary = false)
                }
                Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(Theme.Space.Small)) {
                    PlayerChip("-15s", { onSeekDelta(-15_000L) }, modifier = Modifier.weight(1f))
                    PlayerChip("同步进度", onSyncPosition, modifier = Modifier.weight(1f))
                    PlayerChip("+15s", { onSeekDelta(15_000L) }, modifier = Modifier.weight(1f))
                }
                if (connectedDevice.renderingControlUrl != null) {
                    Row(
                        Modifier.fillMaxWidth(),
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.spacedBy(Theme.Space.Small),
                    ) {
                        PlayerChip("音量 -", { onVolumeDelta(-5) }, modifier = Modifier.weight(1f))
                        PlayerChip(
                            if (tvMuted) "已静音" else "音量 ${tvVolume?.let { "$it%" } ?: "--"}",
                            onToggleMute,
                            selected = tvMuted,
                            modifier = Modifier.weight(1.2f),
                        )
                        PlayerChip("音量 +", { onVolumeDelta(5) }, modifier = Modifier.weight(1f))
                    }
                }
                ActionButton("退出投屏", onDisconnect, Modifier.fillMaxWidth(), primary = false)
            }
        }

        Row(
            Modifier.fillMaxWidth(),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.SpaceBetween,
        ) {
            AppText(
                if (scanning) "正在搜索局域网电视…" else "可用投屏设备（${devices.size}）",
                style = Theme.Type.Label,
            )
            PlayerChip(if (scanning) "搜索中" else "重新搜索", onRescan, enabled = !scanning)
        }

        if (!canCastCurrent) {
            AppText(
                "当前片源尚未解析出播放地址，请等待解析完成后投屏。",
                style = Theme.Type.Caption,
                color = Theme.Colors.BatteryLow,
            )
        }
        if (!statusMessage.isNullOrBlank() && connectedDevice == null) {
            AppText(statusMessage, style = Theme.Type.Caption, color = Theme.Colors.Secondary)
        }
        if (devices.isEmpty() && !scanning) {
            AppText(
                "暂未发现支持 DLNA 的电视或电视盒子。请确认手机与电视连接在同一 Wi-Fi，且电视端已开启投屏接收。",
                style = Theme.Type.Caption,
                color = secondaryText,
            )
        } else {
            Column(verticalArrangement = Arrangement.spacedBy(Theme.Space.Small)) {
                devices.forEach { device ->
                    val active = connectedDevice?.id == device.id
                    val shape = RoundedCornerShape(14.dp)
                    Column(
                        Modifier.fillMaxWidth()
                            .heightIn(min = 48.dp)
                            .clip(shape)
                            .background(if (active) Theme.Colors.AccentSurface.copy(alpha = if (onMedia) 0.36f else 0.78f) else cardBg)
                            .border(Theme.Space.Hairline, if (active) Theme.Colors.Accent else cardBorder, shape)
                            .hapticClickable(enabled = canCastCurrent) { onSelectDevice(device) }
                            .padding(horizontal = Theme.Space.Medium, vertical = Theme.Space.Small),
                        verticalArrangement = Arrangement.spacedBy(2.dp),
                    ) {
                        AppText(
                            device.name,
                            style = Theme.Type.Label,
                            color = if (active) Theme.Colors.Accent else primaryText,
                            maxLines = 2,
                        )
                        if (device.subtitle.isNotBlank()) {
                            AppText(
                                device.subtitle,
                                style = Theme.Type.Micro,
                                color = secondaryText,
                                maxLines = 1,
                            )
                        }
                    }
                }
            }
        }
    }
}
