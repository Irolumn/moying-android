package com.moying.app

import java.net.URI
import java.net.URLDecoder

/**
 * 清洗影片来源文案（`Movie.sourceCredit`），防止原始 `content://`、`file://`
 * 或含鉴权查询参数的原始直链直接裸露到播放页用户界面。
 */
internal object SourceCreditFormatter {
    fun formatForDisplay(raw: String, sourceName: String = ""): String {
        val trimmed = raw.trim()
        if (trimmed.isEmpty()) return sourceName.trim()

        // 处理 Android SAF content:// 或本地文件路径
        if (trimmed.startsWith("content://", ignoreCase = true) || trimmed.startsWith("file://", ignoreCase = true)) {
            val decoded = runCatching { URLDecoder.decode(trimmed, "UTF-8") }.getOrDefault(trimmed)
            val fileName = decoded
                .substringAfterLast('/')
                .substringAfterLast(':')
                .substringBefore('?')
                .trim()
            val ext = fileName.substringAfterLast('.', "").lowercase()
            return when {
                ext in setOf("m3u", "m3u8", "txt", "json", "xml") && fileName.length in 3..42 ->
                    "本地片单 · $fileName"
                fileName.isNotBlank() && fileName.length <= 42 && !fileName.contains("%") ->
                    "本地文件 · $fileName"
                sourceName.isNotBlank() -> "片源 · ${sourceName.trim()}"
                else -> "本地导入片源"
            }
        }

        // 处理 HTTP(S) 链接：仅提取干净域名，剥离路径和查询参数中的敏感 token
        if (trimmed.startsWith("http://", ignoreCase = true) || trimmed.startsWith("https://", ignoreCase = true)) {
            val host = runCatching { URI(trimmed).host }.getOrNull()?.removePrefix("www.")?.trim().orEmpty()
            return when {
                sourceName.isNotBlank() && host.isNotBlank() -> "${sourceName.trim()} · $host"
                host.isNotBlank() -> "网络片源 · $host"
                sourceName.isNotBlank() -> "片源 · ${sourceName.trim()}"
                else -> "网络片源"
            }
        }

        // 已是可读中文/品牌文案（如开源片源署名），限制极端超长截断
        return if (trimmed.length > 96) trimmed.take(95).trimEnd() + "…" else trimmed
    }
}
