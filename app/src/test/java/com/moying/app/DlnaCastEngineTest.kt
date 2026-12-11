package com.moying.app

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class DlnaCastEngineTest {

    @Test
    fun ssdpLocationParser_extractsCaseInsensitiveHttpUrl() {
        val response = """
            HTTP/1.1 200 OK
            CACHE-CONTROL: max-age=1800
            location: http://192.168.1.58:49152/description.xml
            ST: urn:schemas-upnp-org:service:AVTransport:1
        """.trimIndent()
        assertEquals("http://192.168.1.58:49152/description.xml", DlnaProtocol.parseSsdpLocation(response))
        assertNull(DlnaProtocol.parseSsdpLocation("HTTP/1.1 200 OK\r\nST: upnp:rootdevice\r\n"))
    }

    @Test
    fun deviceDescriptionParser_resolvesAvTransportControlUrlAndFriendlyName() {
        val xml = """
            <?xml version="1.0"?>
            <root xmlns="urn:schemas-upnp-org:device-1-0">
              <device>
                <friendlyName>客厅小米电视 &amp; 音响</friendlyName>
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
        assertEquals("http://192.168.1.58:49152/upnp/control/AVTransport1", device.controlUrl)
    }

    @Test
    fun soapBuilder_formatsTimeAndEscapesSpecialXmlCharacters() {
        assertEquals("00:00:00", DlnaProtocol.formatDlnaTime(-500L))
        assertEquals("01:02:05", DlnaProtocol.formatDlnaTime(3_725_999L))

        val setUri = DlnaProtocol.buildSetUriSoap(
            mediaUrl = "https://cdn.example.com/live/play.m3u8?a=1&b=2",
            title = "生化危机 <高清> & 测试",
        )
        assertTrue(setUri.contains("SetAVTransportURI"))
        assertTrue(setUri.contains("application/vnd.apple.mpegurl"))
        assertTrue(setUri.contains("a=1&amp;b=2"))
        assertTrue(setUri.contains("生化危机 &amp;lt;高清&amp;gt; &amp;amp; 测试"))

        val seek = DlnaProtocol.buildSeekSoap(95_000L)
        assertTrue(seek.contains("<Target>00:01:35</Target>"))
    }
}
