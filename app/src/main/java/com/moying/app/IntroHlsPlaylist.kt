package com.moying.app

import java.io.IOException
import java.net.URL

internal object IntroHlsPlaylist {
    fun parse(base: String, text: String, durationUs: Long): Playlist {
        val lines = text.lineSequence().map(String::trim).filter(String::isNotEmpty).toList()
        return chooseVariant(base, lines)?.let(::VariantPlaylist) ?: mediaPrefix(base, lines, durationUs)
    }

    private data class KeyTag(val declaration: Int, val attributes: Map<String, String>)
    data class Encryption(val declaration: Int, val keyUrl: String, val ivHex: String)
    data class Resource(val url: String, val range: LongRange? = null, val encryption: Encryption? = null)
    private data class MapTag(val attributes: Map<String, String>, val keys: Map<String, KeyTag>)
    sealed interface Playlist
    data class MediaPrefix(val resources: List<Resource>, val initCount: Int, val coverage: IntroAudioScanCoverage) : Playlist
    data class VariantPlaylist(val url: String) : Playlist
    private data class Variant(val url: String, val audioGroup: String?, val bandwidth: Long)

    private fun chooseVariant(base: String, lines: List<String>): String? {
        val variants = lines.mapIndexedNotNull { index, line ->
            if (!line.startsWith("#EXT-X-STREAM-INF:")) return@mapIndexedNotNull null
            val uri = lines.getOrNull(index + 1)?.takeUnless { it.startsWith('#') } ?: return@mapIndexedNotNull null
            val attrs = attributes(line)
            Variant(resolve(base, uri), attrs["AUDIO"], attrs["AVERAGE-BANDWIDTH"]?.toLongOrNull()
                ?: attrs["BANDWIDTH"]?.toLongOrNull() ?: Long.MAX_VALUE)
        }
        if (variants.isEmpty()) return null
        val variant = variants.minBy { it.bandwidth }
        val audio = lines.asSequence().filter { it.startsWith("#EXT-X-MEDIA:") }.map(::attributes)
            .filter { it["TYPE"] == "AUDIO" && it["GROUP-ID"] == variant.audioGroup }.toList()
        val rendition = audio.firstOrNull { it["DEFAULT"] == "YES" } ?: audio.firstOrNull()
        return rendition?.get("URI")?.let { resolve(base, it) } ?: variant.url
    }

    private fun mediaPrefix(base: String, lines: List<String>, durationUs: Long): MediaPrefix {
        if ("#EXT-X-ENDLIST" !in lines) throw IntroAudioScanException("直播或未完结的 HLS 列表暂不支持片头识别。")
        if ("#EXT-X-I-FRAMES-ONLY" in lines) throw IntroAudioScanException("仅含关键帧的 HLS 列表暂不支持片头识别。")
        val prefix = mutableListOf<Resource>()
        val keys = mutableMapOf<String, KeyTag>()
        var init: Resource? = null
        var pendingMap: MapTag? = null
        var elapsedUs = 0L
        var segmentDurationUs = 0L
        var segmentCount = 0
        var mediaSequence = 0UL
        var pendingRange: String? = null
        var previous: Resource? = null
        fun result(coverage: IntroAudioScanCoverage) = MediaPrefix(prefix, if (init == null) 0 else 1, coverage)
        for ((lineIndex, line) in lines.withIndex()) {
            when {
                line.startsWith("#EXT-X-KEY:") -> {
                    val attrs = attributes(line)
                    when (attrs["METHOD"]) {
                        "NONE" -> keys.clear()
                        null -> throw invalidPlaylist()
                        else -> keys[attrs["KEYFORMAT"] ?: "identity"] = KeyTag(lineIndex, attrs)
                    }
                }
                line.startsWith("#EXT-X-MEDIA-SEQUENCE:") -> {
                    if (segmentCount > 0) throw invalidPlaylist()
                    mediaSequence = line.substringAfter(':').toULongOrNull() ?: throw invalidPlaylist()
                }
                line.startsWith("#EXT-X-MAP:") -> {
                    // Preserve the keys at the declaration. Resolve the map only if its segment is scanned.
                    pendingMap = MapTag(attributes(line), keys.toMap())
                }
                // The decoded timestamps are normalized once, at the start of the playlist.
                // Keep only media that can share that origin.
                line == "#EXT-X-DISCONTINUITY" && segmentCount > 0 -> return result(IntroAudioScanCoverage.TIMELINE_BOUNDARY)
                line == "#EXT-X-GAP" -> {
                    if (segmentCount == 0) throw IntroAudioScanException("这条 HLS 线路的首个分片缺失，无法定位片头。可以手动设置片头结束点。")
                    return result(IntroAudioScanCoverage.TIMELINE_BOUNDARY)
                }
                line.startsWith("#EXTINF:") -> {
                    val seconds = line.substringAfter(':').substringBefore(',').toDoubleOrNull()
                    if (seconds == null || !seconds.isFinite() || seconds <= 0.0) throw invalidPlaylist()
                    segmentDurationUs = (seconds.coerceAtMost(300.0) * 1_000_000).toLong()
                }
                line.startsWith("#EXT-X-BYTERANGE:") -> pendingRange = line.substringAfter(':')
                !line.startsWith('#') -> {
                    pendingMap?.let { tag ->
                        val nextInit = try {
                            val url = resolve(base, tag.attributes["URI"] ?: throw invalidPlaylist())
                            val range = tag.attributes["BYTERANGE"]?.let { byteRange(it, 0L) }
                            if (segmentCount > 0 && (init?.url != url || init?.range != range)) {
                                return result(IntroAudioScanCoverage.TIMELINE_BOUNDARY)
                            }
                            Resource(url, range, encryption(base, tag.keys, null))
                        } catch (failure: IOException) {
                            if (segmentCount > 0) return result(IntroAudioScanCoverage.TIMELINE_BOUNDARY)
                            throw failure
                        }
                        if (segmentCount > 0 && nextInit != init) return result(IntroAudioScanCoverage.TIMELINE_BOUNDARY)
                        init = nextInit
                        pendingMap = null
                    }
                    if (segmentDurationUs <= 0L) throw invalidPlaylist()
                    if (segmentCount == 0) init?.let(prefix::add)
                    val url = resolve(base, line)
                    val implicitOffset = previous?.takeIf { it.url == url }?.range?.last?.plus(1L)
                    val sequence = mediaSequence + segmentCount.toULong()
                    if (sequence < mediaSequence) throw invalidPlaylist()
                    val resource = Resource(url, pendingRange?.let { byteRange(it, implicitOffset) }, encryption(base, keys, sequence))
                    prefix += resource
                    previous = resource
                    pendingRange = null
                    elapsedUs += segmentDurationUs
                    segmentDurationUs = 0L
                    segmentCount++
                    if (elapsedUs >= durationUs || segmentCount >= SegmentLimit) break
                }
            }
        }
        if (segmentCount == 0) throw invalidPlaylist()
        return result(IntroAudioScanCoverage.FULL)
    }

    private fun encryption(base: String, keys: Map<String, KeyTag>, sequence: ULong?): Encryption? {
        if (keys.isEmpty()) return null
        val key = keys["identity"] ?: throw unsupportedEncryption()
        if (keys.values.any { it.attributes["METHOD"] != "AES-128" }) throw unsupportedEncryption()
        val versions = key.attributes["KEYFORMATVERSIONS"]?.split('/') ?: listOf("1")
        if ("1" !in versions) throw unsupportedEncryption()
        val keyUri = key.attributes["URI"]?.takeIf { it.isNotBlank() } ?: throw invalidKey()
        val keyUrl = try { resolve(base, keyUri) } catch (_: IOException) {
            throw invalidKey()
        }
        if (!keyUrl.startsWith("https://", true) && !keyUrl.startsWith("http://", true)) throw invalidKey()
        val explicit = key.attributes["IV"]
        val iv = if (explicit != null) {
            if (!HexIv.matches(explicit)) throw IntroAudioScanException("HLS 播放列表的 AES-128 IV 无效。")
            explicit.substring(2)
        } else {
            sequence?.toString(16) ?: throw IntroAudioScanException("加密 HLS 的初始化分片缺少 AES-128 IV。")
        }
        return Encryption(key.declaration, keyUrl, iv.lowercase().padStart(32, '0'))
    }

    private fun byteRange(value: String, implicitOffset: Long?): LongRange {
        val length = value.substringBefore('@').toLongOrNull() ?: throw invalidPlaylist()
        val offset = if ('@' in value) value.substringAfter('@').toLongOrNull() else implicitOffset
        if (offset == null || offset < 0L || length <= 0L || offset > Long.MAX_VALUE - length) throw invalidPlaylist()
        return offset until offset + length
    }

    private fun attributes(line: String): Map<String, String> = Attribute.findAll(line.substringAfter(':'))
        .associate { match -> match.groupValues[1] to match.groupValues[2].removeSurrounding("\"") }

    private fun invalidPlaylist() = IntroAudioScanException("HLS 播放列表格式无法识别。")
    private fun unsupportedEncryption() = IntroAudioScanException("这条 HLS 线路使用暂不支持的加密方式，无法识别片头。")
    private fun invalidKey() = IntroAudioScanException("HLS 播放列表的 AES-128 密钥地址无效。")

    private fun resolve(base: String, relative: String): String = URL(URL(base), relative).toString()

    private const val SegmentLimit = 120
    private val Attribute = Regex("([A-Z0-9-]+)=(\"[^\"]*\"|[^,]*)")
    private val HexIv = Regex("0[xX][0-9a-fA-F]{1,32}")
}
