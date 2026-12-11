package com.moying.app

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class DlnaCastEngineTest {

    @Test
    fun ssdpLocationParser_extractsAliveLocationAndIgnoresByebye() {
        val response = """
            HTTP/1.1 200 OK
            CACHE-CONTROL: max-age=1800
            location: http://192.168.1.58:49152/description.xml
            ST: urn:schemas-upnp-org:service:AVTransport:1
        """.trimIndent()
        assertEquals("http://192.168.1.58:49152/description.xml", DlnaProtocol.parseSsdpLocation(response))
        assertNull(DlnaProtocol.parseSsdpLocation("HTTP/1.1 200 OK\r\nST: upnp:rootdevice\r\n"))

        val byebye = """
            NOTIFY * HTTP/1.1
            LOCATION: http://192.168.1.58:49152/description.xml
            NTS: ssdp:byebye
        """.trimIndent()
        assertNull(DlnaProtocol.parseSsdpLocation(byebye))
    }

    @Test
    fun deviceDescriptionParser_extractsAvTransportRenderingControlAndMetadata() {
        val xml = """
            <?xml version="1.0"?>
            <root xmlns="urn:schemas-upnp-org:device-1-0">
              <device>
                <friendlyName>客厅小米电视 &amp; 音响</friendlyName>
                <manufacturer>Xiaomi</manufacturer>
                <modelName>MiTV-AX1</modelName>
                <UDN>uuid:tv-living-room-01</UDN>
                <serviceList>
                  <service>
                    <serviceType>urn:schemas-upnp-org:service:RenderingControl:1</serviceType>
                    <controlURL>/ctrl/render</controlURL>
                  </service>
                  <service>
                    <serviceType>urn:schemas-upnp-org:service:AVTransport:1</serviceType>
                    <controlURL>/upnp/control/AVTransport1</controlURL>
                  </service>
                </serviceList>
              </device>
            </root>
        """.trimIndent()
        val device = DlnaProtocol.parseDeviceDescription("http://192.168.1.58:49152/desc/root.xml", xml)
        assertNotNull(device)
        assertEquals("客厅小米电视 & 音响", device!!.name)
        assertEquals("uuid:tv-living-room-01", device.id)
        assertEquals("192.168.1.58", device.host)
        assertEquals("Xiaomi", device.manufacturer)
        assertEquals("MiTV-AX1", device.modelName)
        assertEquals("http://192.168.1.58:49152/upnp/control/AVTransport1", device.controlUrl)
        assertEquals("http://192.168.1.58:49152/ctrl/render", device.renderingControlUrl)
        assertEquals("Xiaomi · MiTV-AX1 · 192.168.1.58", device.subtitle)
    }

    @Test
    fun soapBuilderAndParsers_coverPositionTransportVolumeMuteAndSubtitles() {
        assertEquals("00:00:00", DlnaProtocol.formatDlnaTime(-500L))
        assertEquals("01:02:05", DlnaProtocol.formatDlnaTime(3_725_999L))
        assertEquals(3_725_500L, DlnaProtocol.parseDlnaTimeToMillis("01:02:05.5"))
        assertEquals(0L, DlnaProtocol.parseDlnaTimeToMillis("NOT_IMPLEMENTED"))

        val setUri = DlnaProtocol.buildSetUriSoap(
            mediaUrl = "https://cdn.example.com/live/play.m3u8?a=1&b=2",
            title = "生化危机 <高清> & 测试",
            options = DlnaCastOptions(subtitleUri = "http://192.168.1.20:8088/media/sub.srt"),
        )
        assertTrue(setUri.contains("SetAVTransportURI"))
        assertTrue(setUri.contains("application/vnd.apple.mpegurl"))
        assertTrue(setUri.contains("a=1&amp;b=2"))
        assertTrue(setUri.contains("生化危机 &amp;lt;高清&amp;gt; &amp;amp; 测试"))
        assertTrue(setUri.contains("sec:SubtitleUri"))
        assertTrue(setUri.contains("http://192.168.1.20:8088/media/sub.srt"))

        val posResp = "<s:Envelope><s:Body><u:GetPositionInfoResponse><TrackDuration>01:30:00</TrackDuration><RelTime>00:12:34</RelTime></u:GetPositionInfoResponse></s:Body></s:Envelope>"
        assertEquals(754_000L to 5_400_000L, DlnaProtocol.parsePositionInfo(posResp))

        val stateResp = "<u:GetTransportInfoResponse><CurrentTransportState>PAUSED_PLAYBACK</CurrentTransportState></u:GetTransportInfoResponse>"
        assertEquals("PAUSED_PLAYBACK", DlnaProtocol.parseTransportState(stateResp))

        val volResp = "<u:GetVolumeResponse><CurrentVolume>42</CurrentVolume></u:GetVolumeResponse>"
        assertEquals(42, DlnaProtocol.parseVolume(volResp))

        assertEquals(true, DlnaProtocol.parseMute("<CurrentMute>1</CurrentMute>"))
        assertEquals(false, DlnaProtocol.parseMute("<CurrentMute>0</CurrentMute>"))
    }

    @Test
    fun localMediaHelper_parsesByteRangesRewritesM3u8SerializesSrtAndPicksLanIp() {
        assertEquals(DlnaByteRange.Full, DlnaLocalMediaHelper.parseByteRange(null, 1000L))
        assertEquals(DlnaByteRange.Partial(100L, 199L), DlnaLocalMediaHelper.parseByteRange("bytes=100-199", 1000L))
        assertEquals(DlnaByteRange.Partial(500L, 999L), DlnaLocalMediaHelper.parseByteRange("bytes=500-", 1000L))
        assertEquals(DlnaByteRange.Partial(900L, 999L), DlnaLocalMediaHelper.parseByteRange("bytes=-100", 1000L))
        assertEquals(DlnaByteRange.Unsatisfiable, DlnaLocalMediaHelper.parseByteRange("bytes=1500-2000", 1000L))

        val track = SubtitleTrack(
            name = "demo.ass",
            cues = listOf(SubtitleCue(1_500L, 4_250L, "你好\n世界")),
        )
        val srt = DlnaLocalMediaHelper.serializeSubtitleToSrt(track, offsetMillis = 500L)
        assertTrue(srt.contains("00:00:01,000 --> 00:00:03,750"))
        assertTrue(srt.contains("你好\r\n世界"))

        val m3u8 = """
            #EXTM3U
            #EXT-X-KEY:METHOD=AES-128,URI="key/enc.key"
            #EXTINF:6.0,
            seg_001.ts
        """.trimIndent()
        val rewritten = DlnaLocalMediaHelper.rewriteM3u8ForRelay(m3u8, "https://video.example.com/hls/index.m3u8") { u ->
            "http://192.168.1.9:9000/proxy?u=$u"
        }
        assertTrue(rewritten.contains("""URI="http://192.168.1.9:9000/proxy?u=https://video.example.com/hls/key/enc.key""""))
        assertTrue(rewritten.contains("http://192.168.1.9:9000/proxy?u=https://video.example.com/hls/seg_001.ts"))

        val picked = DlnaLocalMediaHelper.selectPreferredLanIpv4(
            listOf(
                "rmnet_data0" to "10.12.34.56",
                "tun0" to "198.18.0.1",
                "wlan0" to "192.168.31.88",
            ),
        )
        assertEquals("192.168.31.88", picked)
        assertFalse(DlnaLocalMediaHelper.detectMimeType("movie.m3u8").isBlank())
    }
}
