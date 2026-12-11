package com.moying.app

import java.net.URI
import java.util.Base64
import javax.crypto.Cipher
import javax.crypto.spec.IvParameterSpec
import javax.crypto.spec.SecretKeySpec

/**
 * 纯 Kotlin TVBox 订阅文本规范化与解码器（无 Android 依赖，便于 JVM 单测）：
 * 1. 清理粘贴订阅链接时常见的中文/英文尾随标点，并支持多行批量订阅 URL 识别；
 * 2. 支持主流 TVBox 配置封装格式：`**<base64>`（含图床隐写后缀）与 `2423...` 十六进制 AES-128-CBC 加密配置；
 * 3. 字符串感知的 JSON5 清理：安全移除 JSON 内部任意位置的 `//`、`/* */` 注释及尾随逗号，不破坏引号内 `https://` 地址。
 */
internal object TvBoxConfigNormalizer {
    private val TrailingUrlPunctuation = setOf('，', '。', '；', '、', '！', '？', ',', ';')
    private val MediaExtensions = setOf(".m3u8", ".mp4", ".m4v", ".webm", ".mov", ".mp3", ".aac", ".ts", ".mkv", ".flv")

    fun cleanSingleUrlCandidate(raw: String): String {
        var text = raw.trim().trimStart('\uFEFF').trim()
        while (text.isNotEmpty() && text.last() in TrailingUrlPunctuation) {
            text = text.dropLast(1).trimEnd()
        }
        return text
    }

    /** 若多行粘贴内容全部为非直链媒体 HTTP(S) 订阅地址，返回逐行地址列表，避免被误判为普通 M3U/TXT 频道列表。 */
    fun extractMultiSubscriptionUrls(raw: String): List<String>? {
        val lines = raw.lineSequence()
            .map(::cleanSingleUrlCandidate)
            .filter { it.isNotEmpty() }
            .toList()
        if (lines.size < 2 || lines.size > 20) return null
        if (lines.any { line ->
                !isHttpUrl(line) || hasMediaExtension(line) || line.contains(',')
            }) return null
        return lines
    }

    /** 自动解码 TVBox 常见的 `**Base64`（含图片隐写后缀）及 `2423...` AES-128-CBC 十六进制配置。 */
    fun decodeObfuscatedConfig(raw: String): String {
        val trimmed = raw.trim().trimStart('\uFEFF').trim()
        if (trimmed.isEmpty()) return trimmed
        if (trimmed.startsWith("{") || trimmed.startsWith("[") || trimmed.startsWith("<") || trimmed.startsWith("#EXTM3U", true)) {
            return trimmed
        }
        // 1. 2423 ($#) 开头十六进制 AES-128-CBC TVBox 加密配置
        if (trimmed.length >= 64 && trimmed.startsWith("2423", ignoreCase = true) && isHexString(trimmed)) {
            decodeAes2423(trimmed)?.let { return it }
        }
        // 2. `**<base64>` 或图片隐写 `<header>**<base64>`
        val marker = trimmed.indexOf("**")
        if (marker in 0..8192) {
            val payload = trimmed.substring(marker + 2).replace(Regex("\\s+"), "")
            if (payload.length >= 16) {
                decodeBase64Text(payload)?.let { decoded ->
                    val candidate = decoded.trim().trimStart('\uFEFF').trim()
                    if (looksLikeStructuredConfig(candidate)) return candidate
                }
            }
        }
        return trimmed
    }

    /** 字符串感知地剥离 JSON 文本内任意位置的 // 与 /* */ 注释，以及对象/数组末尾多余的逗号。 */
    fun sanitizeTvBoxJson(raw: String): String {
        val stripped = stripCommentsPreservingStrings(raw)
        return stripTrailingCommasPreservingStrings(stripped).trim()
    }

    private fun stripCommentsPreservingStrings(text: String): String {
        val out = StringBuilder(text.length)
        var i = 0
        var inString = false
        var escaped = false
        while (i < text.length) {
            val ch = text[i]
            if (inString) {
                out.append(ch)
                if (escaped) {
                    escaped = false
                } else if (ch == '\\') {
                    escaped = true
                } else if (ch == '"') {
                    inString = false
                }
                i++
                continue
            }
            when {
                ch == '"' -> {
                    inString = true
                    out.append(ch)
                    i++
                }
                ch == '/' && i + 1 < text.length && text[i + 1] == '/' -> {
                    i += 2
                    while (i < text.length && text[i] != '\n' && text[i] != '\r') i++
                }
                ch == '/' && i + 1 < text.length && text[i + 1] == '*' -> {
                    val close = text.indexOf("*/", i + 2)
                    i = if (close < 0) text.length else close + 2
                }
                else -> {
                    out.append(ch)
                    i++
                }
            }
        }
        return out.toString()
    }

    private fun stripTrailingCommasPreservingStrings(text: String): String {
        val out = StringBuilder(text.length)
        var i = 0
        var inString = false
        var escaped = false
        while (i < text.length) {
            val ch = text[i]
            if (inString) {
                out.append(ch)
                if (escaped) {
                    escaped = false
                } else if (ch == '\\') {
                    escaped = true
                } else if (ch == '"') {
                    inString = false
                }
                i++
                continue
            }
            if (ch == '"') {
                inString = true
                out.append(ch)
                i++
                continue
            }
            if (ch == ',') {
                var lookahead = i + 1
                while (lookahead < text.length && text[lookahead].isWhitespace()) lookahead++
                if (lookahead < text.length && (text[lookahead] == '}' || text[lookahead] == ']')) {
                    i++
                    continue
                }
            }
            out.append(ch)
            i++
        }
        return out.toString()
    }

    private fun decodeAes2423(hex: String): String? = runCatching {
        val keyEnd = hex.indexOf("2324", startIndex = 4, ignoreCase = true)
        if (keyEnd <= 4 || hex.length < keyEnd + 4 + 26) return null
        val keyStr = String(hexToBytes(hex.substring(4, keyEnd)), Charsets.UTF_8)
        val ivHex = hex.substring(hex.length - 26)
        val ivStr = String(hexToBytes(ivHex), Charsets.UTF_8)
        val cipherHex = hex.substring(keyEnd + 4, hex.length - 26)
        val keyBytes = padRightZero16(keyStr.toByteArray(Charsets.UTF_8))
        val ivBytes = padRightZero16(ivStr.toByteArray(Charsets.UTF_8))
        val cipher = Cipher.getInstance("AES/CBC/PKCS5Padding")
        cipher.init(Cipher.DECRYPT_MODE, SecretKeySpec(keyBytes, "AES"), IvParameterSpec(ivBytes))
        val plain = String(cipher.doFinal(hexToBytes(cipherHex)), Charsets.UTF_8).trim().trimStart('\uFEFF').trim()
        plain.takeIf(::looksLikeStructuredConfig)
    }.getOrNull()

    private fun padRightZero16(raw: ByteArray): ByteArray {
        val out = ByteArray(16) { '0'.code.toByte() }
        val count = minOf(raw.size, 16)
        System.arraycopy(raw, 0, out, 0, count)
        return out
    }

    private fun decodeBase64Text(payload: String): String? = runCatching {
        val normalized = payload.replace('-', '+').replace('_', '/')
        val padded = when (normalized.length % 4) {
            2 -> "$normalized=="
            3 -> "$normalized="
            else -> normalized
        }
        String(Base64.getDecoder().decode(padded), Charsets.UTF_8)
    }.getOrNull()

    private fun looksLikeStructuredConfig(text: String): Boolean {
        val cleaned = stripCommentsPreservingStrings(text).trimStart()
        return cleaned.startsWith("{") || cleaned.startsWith("[")
    }

    private fun isHexString(text: String): Boolean =
        text.length % 2 == 0 && text.all { it in '0'..'9' || it in 'a'..'f' || it in 'A'..'F' }

    private fun hexToBytes(hex: String): ByteArray {
        val out = ByteArray(hex.length / 2)
        for (i in out.indices) {
            val hi = Character.digit(hex[i * 2], 16)
            val lo = Character.digit(hex[i * 2 + 1], 16)
            require(hi >= 0 && lo >= 0) { "Invalid hex" }
            out[i] = ((hi shl 4) or lo).toByte()
        }
        return out
    }

    private fun isHttpUrl(value: String): Boolean = runCatching {
        URI(value).let { it.scheme?.lowercase() in listOf("http", "https") && !it.host.isNullOrBlank() && it.userInfo == null }
    }.getOrDefault(false)

    private fun hasMediaExtension(value: String): Boolean = runCatching {
        val path = URI(value).path.orEmpty().lowercase()
        MediaExtensions.any { path.endsWith(it) }
    }.getOrDefault(false)
}
