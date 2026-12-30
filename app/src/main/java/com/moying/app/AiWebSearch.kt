/*
 * Lightweight, zero-extra-API-key web search provider for Momo (墨墨) tool calling.
 * Uses direct Proxy.NO_PROXY HTTPS requests to mainland-accessible Bing CN with Douban film fallback.
 */
package com.moying.app

import java.net.Proxy
import java.net.URLEncoder
import java.util.concurrent.TimeUnit
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import okhttp3.OkHttpClient
import okhttp3.Request

internal data class AiWebSnippet(
    val title: String,
    val snippet: String,
    val source: String = "",
)

internal object AiWebSearch {
    private const val DESKTOP_UA =
        "Mozilla/5.0 (Windows NT 10.0; Win64; x64) AppleWebKit/537.36 (KHTML, like Gecko) Chrome/131.0.0.0 Safari/537.36"

    private val algoBlockPattern = Regex("""<li\s+class="b_algo"[^>]*>([\s\S]*?)</li>""", RegexOption.IGNORE_CASE)
    private val h2Pattern = Regex("""<h2[^>]*>([\s\S]*?)</h2>""", RegexOption.IGNORE_CASE)
    private val paragraphPattern = Regex("""<p[^>]*>([\s\S]*?)</p>""", RegexOption.IGNORE_CASE)
    private val captionPattern = Regex("""<div\s+class="b_caption"[^>]*>([\s\S]*?)</div>""", RegexOption.IGNORE_CASE)
    private val citePattern = Regex("""<cite[^>]*>([\s\S]*?)</cite>""", RegexOption.IGNORE_CASE)
    private val tagPattern = Regex("""<[^>]+>""")
    private val whitespacePattern = Regex("""\s+""")
    private val numericEntityPattern = Regex("""&#(x?[0-9a-fA-F]+);""")

    private val http: OkHttpClient by lazy {
        OkHttpClient.Builder()
            .proxy(Proxy.NO_PROXY)
            .connectTimeout(6, TimeUnit.SECONDS)
            .readTimeout(8, TimeUnit.SECONDS)
            .callTimeout(10, TimeUnit.SECONDS)
            .followRedirects(true)
            .build()
    }

    suspend fun search(query: String, limit: Int = 5): List<AiWebSnippet> = withContext(Dispatchers.IO) {
        val clean = query.trim().take(100)
        if (clean.isEmpty()) return@withContext emptyList()
        val safeLimit = limit.coerceIn(1, 8)
        val bing = runCatching { queryBing(clean, safeLimit) }.getOrDefault(emptyList())
        if (bing.isNotEmpty()) return@withContext bing
        runCatching {
            val douban = findFilmSubjects(clean, "")
            douban.choices.take(safeLimit).map { film ->
                val detail = listOfNotNull(
                    film.rating.takeIf { it.isNotBlank() }?.let { "豆瓣 $it" },
                    film.subtitle.takeIf { it.isNotBlank() },
                ).joinToString(" · ").ifBlank { film.title }
                AiWebSnippet(
                    title = listOf(film.title, film.year).filter { it.isNotBlank() }.joinToString(" "),
                    snippet = detail,
                    source = "豆瓣影视",
                )
            }
        }.getOrDefault(emptyList())
    }

    private fun queryBing(query: String, limit: Int): List<AiWebSnippet> {
        val encoded = URLEncoder.encode(query, "UTF-8")
        val url = "https://cn.bing.com/search?q=$encoded&setlang=zh-Hans&mkt=zh-CN"
        val request = Request.Builder()
            .url(url)
            .header("User-Agent", DESKTOP_UA)
            .header("Accept", "text/html,application/xhtml+xml,application/xml;q=0.9,*/*;q=0.8")
            .header("Accept-Language", "zh-CN,zh;q=0.9,en;q=0.7")
            .build()
        http.newCall(request).execute().use { response ->
            if (!response.isSuccessful) return emptyList()
            val html = response.body?.string().orEmpty()
            if (html.isEmpty()) return emptyList()
            return parseBingHtml(html, limit)
        }
    }

    internal fun parseBingHtml(html: String, limit: Int = 5): List<AiWebSnippet> {
        val results = mutableListOf<AiWebSnippet>()
        val seen = hashSetOf<String>()
        for (match in algoBlockPattern.findAll(html)) {
            if (results.size >= limit) break
            val block = match.groupValues[1]
            val title = h2Pattern.find(block)?.groupValues?.get(1)?.let(::cleanHtmlText).orEmpty().take(90)
            if (title.isBlank() || !seen.add(title.lowercase())) continue
            val rawSnippet = paragraphPattern.find(block)?.groupValues?.get(1)
                ?: captionPattern.find(block)?.groupValues?.get(1)
                ?: ""
            val snippet = cleanHtmlText(rawSnippet).take(220)
            if (snippet.isBlank()) continue
            val source = citePattern.find(block)?.groupValues?.get(1)?.let(::cleanHtmlText).orEmpty().take(60)
            results += AiWebSnippet(title = title, snippet = snippet, source = source)
        }
        return results
    }

    internal fun formatResultsForModel(query: String, snippets: List<AiWebSnippet>): String {
        if (snippets.isEmpty()) {
            return "联网搜索「$query」暂未返回有效结果，请结合自身影视知识诚实作答，不要编造具体细节。"
        }
        return buildString {
            appendLine("联网搜索「$query」摘要（仅供参考，聊剧情时默认不主动剧透，但观众主动问起后续或结局时可如实回答，且不要在回复里贴网址）：")
            snippets.forEachIndexed { idx, item ->
                append(idx + 1).append(". ").append(item.title)
                if (item.source.isNotBlank()) append(" [").append(item.source).append("]")
                appendLine()
                append("   ").appendLine(item.snippet)
            }
        }.trim().take(1500)
    }

    internal fun cleanHtmlText(raw: String): String {
        if (raw.isBlank()) return ""
        val stripped = tagPattern.replace(raw, " ")
        val decoded = decodeHtmlEntities(stripped)
        return whitespacePattern.replace(decoded, " ").trim()
    }

    private fun decodeHtmlEntities(input: String): String {
        val named = input
            .replace("&nbsp;", " ")
            .replace("&ensp;", " ")
            .replace("&emsp;", " ")
            .replace("&middot;", "·")
            .replace("&amp;", "&")
            .replace("&lt;", "<")
            .replace("&gt;", ">")
            .replace("&quot;", "\"")
            .replace("&apos;", "'")
            .replace("&#39;", "'")
            .replace("&hellip;", "…")
            .replace("&mdash;", "—")
            .replace("&ndash;", "–")
        return numericEntityPattern.replace(named) { m ->
            val token = m.groupValues[1]
            val code = if (token.startsWith("x", ignoreCase = true)) {
                token.substring(1).toIntOrNull(16)
            } else {
                token.toIntOrNull(10)
            }
            if (code != null && code in 32..0x10FFFF) {
                runCatching { String(Character.toChars(code)) }.getOrDefault(" ")
            } else " "
        }
    }
}
