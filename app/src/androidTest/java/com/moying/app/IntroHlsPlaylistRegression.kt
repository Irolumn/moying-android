package com.moying.app

import android.os.Bundle

internal object IntroHlsPlaylistRegression {
    private const val Base = "https://example.test/video/index.m3u8"
    private const val DurationUs = 180_000_000L

    fun run(): Bundle {
        val master = """
            #EXTM3U
            #EXT-X-MEDIA:TYPE=AUDIO,GROUP-ID="high",DEFAULT=YES,URI="high/audio.m3u8"
            #EXT-X-MEDIA:TYPE=AUDIO,GROUP-ID="low",DEFAULT=NO,URI="low/alternate.m3u8"
            #EXT-X-MEDIA:TYPE=AUDIO,GROUP-ID="low",DEFAULT=YES,URI="low/default.m3u8"
            #EXT-X-STREAM-INF:BANDWIDTH=600,AVERAGE-BANDWIDTH=550,AUDIO="high"
            high/index.m3u8
            #EXT-X-STREAM-INF:BANDWIDTH=800,AVERAGE-BANDWIDTH=450,AUDIO="low"
            low/index.m3u8
        """.trimIndent()
        check(IntroHlsPlaylist.parse(Base, master, DurationUs) ==
            IntroHlsPlaylist.VariantPlaylist("https://example.test/video/low/default.m3u8")) {
            "Select the default audio in the variant group with the lowest average bandwidth"
        }

        val ranges = """
            #EXTM3U
            #EXTINF:4,
            #EXT-X-BYTERANGE:12@100
            shared.mp4
            #EXTINF:4,
            #EXT-X-BYTERANGE:8
            shared.mp4
            #EXT-X-ENDLIST
        """.trimIndent()
        val prefix = IntroHlsPlaylist.parse(Base, ranges, DurationUs) as IntroHlsPlaylist.MediaPrefix
        check(prefix.resources.map { it.range } == listOf(100L..111L, 112L..119L)) {
            "An implicit byte range starts after the previous range on the same resource"
        }
        val differentResource = ranges.replace("8\nshared.mp4", "8\nother.mp4")
        val failure = runCatching { IntroHlsPlaylist.parse(Base, differentResource, DurationUs) }.exceptionOrNull()
        check(failure is IntroAudioScanException) { "Reject an implicit offset on a different resource" }

        val encrypted = """
            #EXTM3U
            #EXT-X-KEY:METHOD=AES-128,URI="init.key",IV=0xAB
            #EXT-X-MAP:URI="init.mp4"
            #EXT-X-KEY:METHOD=AES-128,URI="segment.key"
            #EXT-X-MEDIA-SEQUENCE:42
            #EXTINF:4,
            segment.m4s
            #EXT-X-ENDLIST
        """.trimIndent()
        val initPrefix = IntroHlsPlaylist.parse(Base, encrypted, DurationUs) as IntroHlsPlaylist.MediaPrefix
        val (init, segment) = initPrefix.resources
        val initEncryption = checkNotNull(init.encryption)
        val segmentEncryption = checkNotNull(segment.encryption)
        check(initPrefix.initCount == 1 &&
            initEncryption.keyUrl == "https://example.test/video/init.key" &&
            initEncryption.ivHex == "ab".padStart(32, '0')) {
            "The initialization segment keeps the key and explicit IV set at its declaration"
        }
        check(segmentEncryption.keyUrl == "https://example.test/video/segment.key" &&
            segmentEncryption.ivHex == "2a".padStart(32, '0')) {
            "The media segment uses the rotated key and its media sequence IV"
        }
        return Bundle().apply { putString("intro-hls-playlist", "passed") }
    }
}
