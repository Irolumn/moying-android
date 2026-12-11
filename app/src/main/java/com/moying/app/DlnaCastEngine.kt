package com.moying.app

import android.content.Context
import android.net.wifi.WifiManager
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.runtime.Composable
import androidx.compose.runtime.Immutable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import okhttp3.MediaType.Companion.toMediaType
import okhttp3.OkHttpClient
import okhttp3.Request
import okhttp3.RequestBody.Companion.toRequestBody
import java.io.IOException
import java.net.DatagramPacket
import java.net.DatagramSocket
import java.net.InetAddress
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
)

/**
 * 零依赖纯 Kotlin DLNA / UPnP AVTransport 协议编解码器：
 * 支持 SSDP 局域网电视/盒子发现、设备 XML 解析以及标准 SOAP 投屏与遥控指令。
 */
internal object DlnaProtocol {
    const val SSDP_ADDRESS = "239.255.255.250"
    const val SSDP_PORT = 1900
    const val AV_TRANSPORT_SERVICE = "urn:schemas-upnp-org:service:AVTransport:1"
    const val MEDIA_RENDERER_DEVICE = "urn:schemas-upnp-org:device:MediaRenderer:1"

    private val LocationHeaderRegex = Regex("(?im)^LOCATION\\s*:\\s*(\\S+)")
    private val ServiceBlockRegex = Regex("(?is)<service\\b[^>]*>(.*?)</service>")

    fun buildMSearchRequest(searchTarget: String = AV_TRANSPORT_SERVICE): ByteArray =
        buildString {
            append("M-SEARCH * HTTP/1.1\r\n")
            append("HOST: $SSDP_ADDRESS:$SSDP_PORT\r\n")
            append("MAN: \"ssdp:discover\"\r\n")
            append("MX: 2\r\n")
            append("ST: $searchTarget\r\n")
            append("\r\n")
        }.toByteArray(Charsets.UTF_8)

    fun parseSsdpLocation(response: String): String? =
        LocationHeaderRegex.find(response)?.groupValues?.getOrNull(1)?.trim()?.takeIf {
            it.startsWith("http://", ignoreCase = true) || it.startsWith("https://", ignoreCase = true)
        }

    fun parseDeviceDescription(locationUrl: String, xml: String): DlnaDevice? {
        val baseUri = runCatching {
            val urlBase = extractXmlTag(xml, "URLBase")?.trim()?.takeIf { it.isNotEmpty() }
            URI(urlBase ?: locationUrl)
        }.getOrNull() ?: return null
        val friendlyName = extractXmlTag(xml, "friendlyName")?.let(::unescapeXml)?.trim()
            ?.takeIf { it.isNotEmpty() } ?: baseUri.host ?: "局域网电视"
        val udn = extractXmlTag(xml, "UDN")?.trim()?.takeIf { it.isNotEmpty() } ?: locationUrl

        for (match in ServiceBlockRegex.findAll(xml)) {
            val block = match.groupValues[1]
            val serviceType = extractXmlTag(block, "serviceType")?.trim().orEmpty()
            if (!serviceType.contains("AVTransport", ignoreCase = true)) continue
            val rawControl = extractXmlTag(block, "controlURL")?.trim().orEmpty()
            if (rawControl.isEmpty()) continue
            val resolvedControl = runCatching { baseUri.resolve(rawControl).toString() }.getOrNull() ?: continue
            return DlnaDevice(
                id = udn,
                name = friendlyName,
                host = baseUri.host.orEmpty(),
                controlUrl = resolvedControl,
                serviceType = serviceType,
            )
        }
        return null
    }

    fun formatDlnaTime(millis: Long): String {
        val totalSeconds = millis.coerceAtLeast(0L) / 1000L
        val h = totalSeconds / 3600L
        val m = (totalSeconds % 3600L) / 60L
        val s = totalSeconds % 60L
        return String.format(Locale.ROOT, "%02d:%02d:%02d", h, m, s)
    }

    fun buildSetUriSoap(
        mediaUrl: String,
        title: String,
        serviceType: String = AV_TRANSPORT_SERVICE,
    ): String {
        val lower = mediaUrl.lowercase(Locale.ROOT)
        val mime = when {
            lower.contains(".m3u8") -> "application/vnd.apple.mpegurl"
            lower.contains(".mkv") -> "video/x-matroska"
            else -> "video/mp4"
        }
        val didl = """<DIDL-Lite xmlns="urn:schemas-upnp-org:metadata-1-0/DIDL-Lite/" xmlns:dc="http://purl.org/dc/elements/1.1/" xmlns:upnp="urn:schemas-upnp-org:metadata-1-0/upnp/"><item id="0" parentID="-1" restricted="1"><dc:title>${escapeXml(title.ifBlank { "墨映投屏" })}</dc:title><upnp:class>object.item.videoItem</upnp:class><res protocolInfo="http-get:*:$mime:*">${escapeXml(mediaUrl)}</res></item></DIDL-Lite>"""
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

    private fun extractXmlTag(xml: String, tag: String): String? =
        Regex("(?is)<(?:[a-zA-Z0-9_-]+:)?$tag\\b[^>]*>(.*?)</(?:[a-zA-Z0-9_-]+:)?$tag>")
            .find(xml)?.groupValues?.getOrNull(1)
}

/** 局域网 DLNA 设备扫描与 SOAP 遥控客户端（全部方法须在 Dispatchers.IO 调用）。 */
internal object DlnaCastClient {
    private val xmlMediaType = "text/xml; charset=\"utf-8\"".toMediaType()
    private val http = OkHttpClient.Builder()
        .connectTimeout(4, TimeUnit.SECONDS)
        .readTimeout(5, TimeUnit.SECONDS)
        .writeTimeout(4, TimeUnit.SECONDS)
        .build()

    fun discover(context: Context, scanMillis: Long = 2_400L): List<DlnaDevice> {
        val wifi = context.applicationContext.getSystemService(Context.WIFI_SERVICE) as? WifiManager
        val lock = runCatching { wifi?.createMulticastLock("moying-dlna-scan")?.apply { setReferenceCounted(false); acquire() } }.getOrNull()
        val locations = LinkedHashSet<String>()
        try {
            val group = InetAddress.getByName(DlnaProtocol.SSDP_ADDRESS)
            DatagramSocket().use { socket ->
                socket.soTimeout = 350
                socket.broadcast = true
                for (st in listOf(DlnaProtocol.AV_TRANSPORT_SERVICE, DlnaProtocol.MEDIA_RENDERER_DEVICE)) {
                    val req = DlnaProtocol.buildMSearchRequest(st)
                    runCatching { socket.send(DatagramPacket(req, req.size, group, DlnaProtocol.SSDP_PORT)) }
                }
                val deadline = System.currentTimeMillis() + scanMillis
                val buf = ByteArray(4096)
                while (System.currentTimeMillis() < deadline) {
                    try {
                        val packet = DatagramPacket(buf, buf.size)
                        socket.receive(packet)
                        val text = String(packet.data, 0, packet.length, Charsets.UTF_8)
                        DlnaProtocol.parseSsdpLocation(text)?.let(locations::add)
                    } catch (_: SocketTimeoutException) {
                        // 继续等待至扫描窗口结束
                    }
                }
            }
        } catch (_: Exception) {
            // 局域网不可达时返回空列表交由界面友好提示
        } finally {
            runCatching { if (lock?.isHeld == true) lock.release() }
        }
        val devices = ArrayList<DlnaDevice>()
        val seenIds = HashSet<String>()
        for (location in locations) {
            val xml = runCatching {
                http.newCall(Request.Builder().url(location).get().build()).execute().use { resp ->
                    if (resp.isSuccessful) resp.body?.string() else null
                }
            }.getOrNull() ?: continue
            val device = DlnaProtocol.parseDeviceDescription(location, xml) ?: continue
            if (seenIds.add(device.id)) devices += device
        }
        return devices.sortedBy { it.name.lowercase(Locale.ROOT) }
    }

    fun castMedia(device: DlnaDevice, mediaUrl: String, title: String, startPositionMillis: Long = 0L) {
        if (!mediaUrl.startsWith("http://", ignoreCase = true) && !mediaUrl.startsWith("https://", ignoreCase = true)) {
            throw IllegalArgumentException("当前播放地址不是局域网电视可直接拉取的 HTTP(S) 链接")
        }
        runCatching { sendAction(device, "Stop", DlnaProtocol.buildStopSoap(device.serviceType)) }
        sendAction(device, "SetAVTransportURI", DlnaProtocol.buildSetUriSoap(mediaUrl, title, device.serviceType))
        sendAction(device, "Play", DlnaProtocol.buildPlaySoap(device.serviceType))
        if (startPositionMillis >= 5_000L) {
            runCatching { sendAction(device, "Seek", DlnaProtocol.buildSeekSoap(startPositionMillis, device.serviceType)) }
        }
    }

    fun play(device: DlnaDevice) = sendAction(device, "Play", DlnaProtocol.buildPlaySoap(device.serviceType))

    fun pause(device: DlnaDevice) = sendAction(device, "Pause", DlnaProtocol.buildPauseSoap(device.serviceType))

    fun stop(device: DlnaDevice) = sendAction(device, "Stop", DlnaProtocol.buildStopSoap(device.serviceType))

    fun seek(device: DlnaDevice, positionMillis: Long) =
        sendAction(device, "Seek", DlnaProtocol.buildSeekSoap(positionMillis, device.serviceType))

    private fun sendAction(device: DlnaDevice, action: String, soapXml: String) {
        val request = Request.Builder()
            .url(device.controlUrl)
            .header("SOAPAction", "\"${device.serviceType}#$action\"")
            .header("Content-Type", "text/xml; charset=\"utf-8\"")
            .post(soapXml.toRequestBody(xmlMediaType))
            .build()
        http.newCall(request).execute().use { response ->
            if (!response.isSuccessful) {
                throw IOException("电视响应异常（HTTP ${response.code}）")
            }
        }
    }
}

@Composable
internal fun DlnaCastPanelContent(
    devices: List<DlnaDevice>,
    scanning: Boolean,
    connectedDevice: DlnaDevice?,
    statusMessage: String?,
    canCastCurrent: Boolean,
    onRescan: () -> Unit,
    onSelectDevice: (DlnaDevice) -> Unit,
    onPlay: () -> Unit,
    onPause: () -> Unit,
    onSeekDelta: (Long) -> Unit,
    onSyncPosition: () -> Unit,
    onDisconnect: () -> Unit,
) {
    Column(
        Modifier.fillMaxWidth().verticalScroll(rememberScrollState()).padding(Theme.Space.Small),
        verticalArrangement = Arrangement.spacedBy(Theme.Space.Medium),
    ) {
        if (connectedDevice != null) {
            Column(verticalArrangement = Arrangement.spacedBy(Theme.Space.Small)) {
                AppText("正在投屏：${connectedDevice.name}", style = Theme.Type.Label, color = Theme.Colors.Accent)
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
                "当前片源尚未解析出网络直链，或为本地文件，暂不支持 DLNA 投屏。",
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
                color = Theme.Colors.Secondary,
            )
        } else {
            Column(verticalArrangement = Arrangement.spacedBy(Theme.Space.Small)) {
                devices.forEach { device ->
                    val active = connectedDevice?.id == device.id
                    PlayerChip(
                        text = if (device.host.isNotBlank()) "${device.name} (${device.host})" else device.name,
                        onClick = { onSelectDevice(device) },
                        selected = active,
                        enabled = canCastCurrent,
                        modifier = Modifier.fillMaxWidth(),
                    )
                }
            }
        }
    }
}
