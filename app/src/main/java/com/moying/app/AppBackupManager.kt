package com.moying.app

import android.content.Context
import android.net.Uri
import java.io.IOException
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale

internal sealed interface BackupValue {
    data class Text(val value: String) : BackupValue
    data class IntNum(val value: Int) : BackupValue
    data class LongNum(val value: Long) : BackupValue
    data class FloatNum(val value: Float) : BackupValue
    data class Bool(val value: Boolean) : BackupValue
    data class TextSet(val values: List<String>) : BackupValue
}

internal data class BackupSummary(
    val sourceCount: Int,
    val historyCount: Int,
    val favoriteCount: Int,
    val introRuleCount: Int,
    val preferenceStoreCount: Int,
) {
    fun describe(): String {
        val parts = buildList {
            if (sourceCount > 0) add("$sourceCount 个片源")
            if (historyCount > 0) add("$historyCount 条观看历史")
            if (favoriteCount > 0) add("$favoriteCount 部收藏")
            if (introRuleCount > 0) add("$introRuleCount 条片头规则")
            add("外观与播放设置")
        }
        return parts.joinToString("、")
    }
}

internal data class AppBackupSnapshot(
    val version: Int = AppBackupCodec.CURRENT_VERSION,
    val exportedAtMillis: Long,
    val summary: BackupSummary,
    val stores: Map<String, Map<String, BackupValue>>,
)

internal const val PROGRESS_STORE = "moying-last-progress"

/**
 * 纯 Kotlin 零依赖 JSON 备份编解码器（同时支持 Android 与 JVM 单元测试）：
 * 无损保留 SharedPreferences 的 String / Int / Long / Float / Boolean / StringSet 六种类型，
 * 并在跨设备导入时自动剥离依赖旧机 SAF 权限的本地相册壁纸 URI。
 */
internal object AppBackupCodec {
    const val FORMAT = "moying-backup"
    const val CURRENT_VERSION = 1
    const val MAX_BACKUP_BYTES = 16 * 1024 * 1024

    val SUPPORTED_STORES = listOf(
        "moying_tvbox_v1",
        PROGRESS_STORE,
        EPISODE_STORE,
        LIBRARY_COLLECTIONS_STORE,
        WATCH_STATS_STORE,
        RECOMMENDATION_FEEDBACK_STORE,
        MOMENT_BOOKMARKS_STORE,
        TICKET_STORE,
        DANMAKU_PREFS_STORE,
        PROXY_PREFS_STORE,
        "moying-appearance",
        "moying-playback",
        "moying-intro-skip",
        "moying_sources_v1",
        "moying-search-history",
    )

    fun sanitizeStoreForPortability(
        storeName: String,
        entries: Map<String, BackupValue>,
    ): Map<String, BackupValue> {
        if (storeName != "moying-appearance") return entries
        val out = LinkedHashMap(entries)
        val removedUri = out.remove("background-image") != null
        val style = (out["background-style"] as? BackupValue.Text)?.value
        if (removedUri || style == AppBackgroundStyle.CUSTOM.name) {
            if (style == AppBackgroundStyle.CUSTOM.name) {
                out["background-style"] = BackupValue.Text(AppBackgroundStyle.SOLID.name)
            }
        }
        return out
    }

    fun encode(snapshot: AppBackupSnapshot): String = buildString(2048) {
        append('{')
        appendKey("format"); appendJsonString(FORMAT); append(',')
        appendKey("version"); append(snapshot.version); append(',')
        appendKey("exportedAt"); append(snapshot.exportedAtMillis); append(',')
        appendKey("summary"); append('{')
        appendKey("sources"); append(snapshot.summary.sourceCount); append(',')
        appendKey("history"); append(snapshot.summary.historyCount); append(',')
        appendKey("favorites"); append(snapshot.summary.favoriteCount); append(',')
        appendKey("introRules"); append(snapshot.summary.introRuleCount); append(',')
        appendKey("stores"); append(snapshot.summary.preferenceStoreCount)
        append("},")
        appendKey("stores"); append('{')
        var firstStore = true
        for ((storeName, map) in snapshot.stores) {
            if (!firstStore) append(',')
            firstStore = false
            appendKey(storeName)
            append('{')
            var firstEntry = true
            for ((key, value) in map) {
                if (!firstEntry) append(',')
                firstEntry = false
                appendKey(key)
                append('{')
                when (value) {
                    is BackupValue.Text -> {
                        appendKey("t"); appendJsonString("s"); append(',')
                        appendKey("v"); appendJsonString(value.value)
                    }
                    is BackupValue.IntNum -> {
                        appendKey("t"); appendJsonString("i"); append(',')
                        appendKey("v"); append(value.value)
                    }
                    is BackupValue.LongNum -> {
                        appendKey("t"); appendJsonString("l"); append(',')
                        appendKey("v"); append(value.value)
                    }
                    is BackupValue.FloatNum -> {
                        appendKey("t"); appendJsonString("f"); append(',')
                        appendKey("v"); append(if (value.value.isFinite()) value.value else 0f)
                    }
                    is BackupValue.Bool -> {
                        appendKey("t"); appendJsonString("b"); append(',')
                        appendKey("v"); append(if (value.value) "true" else "false")
                    }
                    is BackupValue.TextSet -> {
                        appendKey("t"); appendJsonString("ss"); append(',')
                        appendKey("v"); append('[')
                        value.values.forEachIndexed { idx, item ->
                            if (idx > 0) append(',')
                            appendJsonString(item)
                        }
                        append(']')
                    }
                }
                append('}')
            }
            append('}')
        }
        append("}}")
    }

    fun decode(raw: String): AppBackupSnapshot {
        if (raw.length > MAX_BACKUP_BYTES) {
            throw IllegalArgumentException("备份文件过大，已拒绝导入")
        }
        val root = JsonReader(raw).readRootObject()
        val format = root["format"] as? String
        if (format != FORMAT) {
            throw IllegalArgumentException("不是有效的墨映备份文件")
        }
        val version = (root["version"] as? Number)?.toInt()
            ?: throw IllegalArgumentException("备份版本号缺失")
        if (version !in 1..CURRENT_VERSION) {
            throw IllegalArgumentException("暂不支持的备份版本（v$version），请更新应用")
        }
        val exportedAt = (root["exportedAt"] as? Number)?.toLong() ?: 0L
        @Suppress("UNCHECKED_CAST")
        val rawStores = root["stores"] as? Map<String, Any?>
            ?: throw IllegalArgumentException("备份文件缺少数据主体")
        val stores = LinkedHashMap<String, Map<String, BackupValue>>()
        for ((storeName, storePayload) in rawStores) {
            if (storeName !in SUPPORTED_STORES) continue
            @Suppress("UNCHECKED_CAST")
            val entryObj = storePayload as? Map<String, Any?> ?: continue
            val parsedEntries = LinkedHashMap<String, BackupValue>()
            for ((key, typedVal) in entryObj) {
                @Suppress("UNCHECKED_CAST")
                val wrapper = typedVal as? Map<String, Any?> ?: continue
                val type = wrapper["t"] as? String ?: continue
                val rawVal = wrapper["v"]
                val decoded = when (type) {
                    "s" -> (rawVal as? String)?.let(BackupValue::Text)
                    "i" -> (rawVal as? Number)?.toInt()?.let(BackupValue::IntNum)
                    "l" -> (rawVal as? Number)?.toLong()?.let(BackupValue::LongNum)
                    "f" -> (rawVal as? Number)?.toFloat()?.takeIf { it.isFinite() }?.let(BackupValue::FloatNum)
                    "b" -> (rawVal as? Boolean)?.let(BackupValue::Bool)
                    "ss" -> (rawVal as? List<*>)?.mapNotNull { it as? String }?.let(BackupValue::TextSet)
                    else -> null
                }
                if (decoded != null) parsedEntries[key] = decoded
            }
            stores[storeName] = sanitizeStoreForPortability(storeName, parsedEntries)
        }
        if (stores.isEmpty()) {
            throw IllegalArgumentException("备份文件中没有可恢复的数据")
        }
        @Suppress("UNCHECKED_CAST")
        val summaryObj = root["summary"] as? Map<String, Any?>
        val summary = BackupSummary(
            sourceCount = (summaryObj?.get("sources") as? Number)?.toInt()?.coerceAtLeast(0) ?: 0,
            historyCount = (summaryObj?.get("history") as? Number)?.toInt()?.coerceAtLeast(0) ?: 0,
            favoriteCount = (summaryObj?.get("favorites") as? Number)?.toInt()?.coerceAtLeast(0) ?: 0,
            introRuleCount = (summaryObj?.get("introRules") as? Number)?.toInt()?.coerceAtLeast(0) ?: 0,
            preferenceStoreCount = stores.size,
        )
        return AppBackupSnapshot(
            version = version,
            exportedAtMillis = exportedAt,
            summary = summary,
            stores = stores,
        )
    }

    private fun StringBuilder.appendKey(key: String) {
        appendJsonString(key)
        append(':')
    }

    private fun StringBuilder.appendJsonString(value: String) {
        append('"')
        for (ch in value) {
            when (ch) {
                '"' -> append("\\\"")
                '\\' -> append("\\\\")
                '\b' -> append("\\b")
                '\u000C' -> append("\\f")
                '\n' -> append("\\n")
                '\r' -> append("\\r")
                '\t' -> append("\\t")
                else -> if (ch.code < 0x20) {
                    append("\\u")
                    append(ch.code.toString(16).padStart(4, '0'))
                } else {
                    append(ch)
                }
            }
        }
        append('"')
    }

    private class JsonReader(private val input: String) {
        private var pos = 0

        fun readRootObject(): Map<String, Any?> {
            skipWhitespace()
            val obj = readObject()
            skipWhitespace()
            if (pos != input.length) throw IllegalArgumentException("备份文件 JSON 格式尾部多余字符")
            return obj
        }

        private fun readValue(): Any? {
            skipWhitespace()
            if (pos >= input.length) throw IllegalArgumentException("备份文件意外截断")
            return when (input[pos]) {
                '{' -> readObject()
                '[' -> readArray()
                '"' -> readString()
                't' -> { expectLiteral("true"); true }
                'f' -> { expectLiteral("false"); false }
                'n' -> { expectLiteral("null"); null }
                '-', in '0'..'9' -> readNumber()
                else -> throw IllegalArgumentException("无法解析的 JSON 字符: '${input[pos]}'")
            }
        }

        private fun readObject(): Map<String, Any?> {
            expectChar('{')
            skipWhitespace()
            val map = LinkedHashMap<String, Any?>()
            if (peek('}')) { pos++; return map }
            while (true) {
                skipWhitespace()
                val key = readString()
                skipWhitespace()
                expectChar(':')
                map[key] = readValue()
                skipWhitespace()
                when {
                    peek(',') -> pos++
                    peek('}') -> { pos++; return map }
                    else -> throw IllegalArgumentException("JSON 对象缺少逗号或右括号")
                }
            }
        }

        private fun readArray(): List<Any?> {
            expectChar('[')
            skipWhitespace()
            val list = ArrayList<Any?>()
            if (peek(']')) { pos++; return list }
            while (true) {
                list.add(readValue())
                skipWhitespace()
                when {
                    peek(',') -> pos++
                    peek(']') -> { pos++; return list }
                    else -> throw IllegalArgumentException("JSON 数组缺少逗号或右方括号")
                }
            }
        }

        private fun readString(): String {
            expectChar('"')
            val out = StringBuilder()
            while (pos < input.length) {
                val ch = input[pos++]
                when (ch) {
                    '"' -> return out.toString()
                    '\\' -> {
                        if (pos >= input.length) throw IllegalArgumentException("未闭合的字符串转义")
                        when (val esc = input[pos++]) {
                            '"' -> out.append('"')
                            '\\' -> out.append('\\')
                            '/' -> out.append('/')
                            'b' -> out.append('\b')
                            'f' -> out.append('\u000C')
                            'n' -> out.append('\n')
                            'r' -> out.append('\r')
                            't' -> out.append('\t')
                            'u' -> {
                                if (pos + 4 > input.length) throw IllegalArgumentException("非法 Unicode 转义")
                                val hex = input.substring(pos, pos + 4)
                                pos += 4
                                out.append(hex.toInt(16).toChar())
                            }
                            else -> throw IllegalArgumentException("未知转义符: \\$esc")
                        }
                    }
                    else -> out.append(ch)
                }
            }
            throw IllegalArgumentException("未闭合的 JSON 字符串")
        }

        private fun readNumber(): Number {
            val start = pos
            if (peek('-')) pos++
            while (pos < input.length && input[pos] in '0'..'9') pos++
            var isFloat = false
            if (peek('.')) {
                isFloat = true
                pos++
                while (pos < input.length && input[pos] in '0'..'9') pos++
            }
            if (peek('e') || peek('E')) {
                isFloat = true
                pos++
                if (peek('+') || peek('-')) pos++
                while (pos < input.length && input[pos] in '0'..'9') pos++
            }
            val token = input.substring(start, pos)
            return if (isFloat) {
                token.toDoubleOrNull() ?: throw IllegalArgumentException("非法浮点数: $token")
            } else {
                token.toLongOrNull() ?: token.toDoubleOrNull() ?: throw IllegalArgumentException("非法整数: $token")
            }
        }

        private fun skipWhitespace() {
            while (pos < input.length && input[pos].isWhitespace()) pos++
        }

        private fun peek(expected: Char): Boolean = pos < input.length && input[pos] == expected

        private fun expectChar(expected: Char) {
            if (pos >= input.length || input[pos] != expected) {
                throw IllegalArgumentException("期望字符 '$expected'")
            }
            pos++
        }

        private fun expectLiteral(literal: String) {
            if (!input.startsWith(literal, pos)) {
                throw IllegalArgumentException("期望字面量 '$literal'")
            }
            pos += literal.length
        }
    }
}

/** 面向设置页的数据导出与恢复执行器（通过 Android SAF 读写用户选择的 JSON 文件，零存储权限依赖）。 */
internal object AppBackupManager {

    fun suggestedFilename(nowMillis: Long = System.currentTimeMillis()): String {
        val stamp = SimpleDateFormat("yyyyMMdd-HHmm", Locale.US).format(Date(nowMillis))
        return "moying-backup-$stamp.json"
    }

    fun capture(context: Context, repository: TvBoxMovieRepository): AppBackupSnapshot {
        val app = context.applicationContext
        WatchStatsStore.get(app).flushForBackup()
        val stores = LinkedHashMap<String, Map<String, BackupValue>>()
        var introRuleCount = 0
        for (storeName in AppBackupCodec.SUPPORTED_STORES) {
            val prefs = app.getSharedPreferences(storeName, Context.MODE_PRIVATE)
            val converted = LinkedHashMap<String, BackupValue>()
            for ((key, raw) in prefs.all) {
                val entry = when (raw) {
                    is String -> BackupValue.Text(raw)
                    is Int -> BackupValue.IntNum(raw)
                    is Long -> BackupValue.LongNum(raw)
                    is Float -> BackupValue.FloatNum(raw)
                    is Boolean -> BackupValue.Bool(raw)
                    is Set<*> -> BackupValue.TextSet(raw.mapNotNull { it as? String }.sorted())
                    else -> null
                }
                if (entry != null) converted[key] = entry
            }
            if (storeName == "moying-intro-skip") {
                introRuleCount = converted.keys.count { it.endsWith(":end") || it.endsWith(":outro") }
            }
            stores[storeName] = AppBackupCodec.sanitizeStoreForPortability(storeName, converted)
        }
        val summary = BackupSummary(
            sourceCount = repository.sources.count { it.id != "local" },
            historyCount = repository.history.size,
            favoriteCount = repository.favorites.size,
            introRuleCount = introRuleCount,
            preferenceStoreCount = stores.size,
        )
        return AppBackupSnapshot(
            exportedAtMillis = System.currentTimeMillis(),
            summary = summary,
            stores = stores,
        )
    }

    fun exportToUri(context: Context, repository: TvBoxMovieRepository, uri: Uri): BackupSummary {
        val snapshot = capture(context, repository)
        val payload = AppBackupCodec.encode(snapshot)
        val stream = context.applicationContext.contentResolver.openOutputStream(uri, "wt")
            ?: throw IOException("无法写入所选文件")
        stream.bufferedWriter(Charsets.UTF_8).use { it.write(payload) }
        return snapshot.summary
    }

    fun readFromUri(context: Context, uri: Uri): AppBackupSnapshot {
        val stream = context.applicationContext.contentResolver.openInputStream(uri)
            ?: throw IOException("无法读取所选文件")
        val raw = stream.bufferedReader(Charsets.UTF_8).use { reader ->
            val buf = StringBuilder()
            val chunk = CharArray(8192)
            while (true) {
                val read = reader.read(chunk)
                if (read < 0) break
                if (buf.length + read > AppBackupCodec.MAX_BACKUP_BYTES) {
                    throw IllegalArgumentException("备份文件过大，超过 16 MB 限制")
                }
                buf.append(chunk, 0, read)
            }
            buf.toString()
        }
        return AppBackupCodec.decode(raw)
    }

    fun restoreToPreferences(context: Context, snapshot: AppBackupSnapshot) {
        val app = context.applicationContext
        // 旧版备份只包含完整历史，恢复时不能混入本机的增量进度。
        if ("moying_tvbox_v1" in snapshot.stores && PROGRESS_STORE !in snapshot.stores) {
            app.getSharedPreferences(PROGRESS_STORE, Context.MODE_PRIVATE).edit().clear().commit()
        }
        if ("moying_tvbox_v1" in snapshot.stores && EPISODE_STORE !in snapshot.stores) {
            app.getSharedPreferences(EPISODE_STORE, Context.MODE_PRIVATE).edit().clear().commit()
        }
        for (storeName in AppBackupCodec.SUPPORTED_STORES) {
            val entries = snapshot.stores[storeName] ?: continue
            val sanitized = AppBackupCodec.sanitizeStoreForPortability(storeName, entries)
            val editor = app.getSharedPreferences(storeName, Context.MODE_PRIVATE).edit().clear()
            for ((key, value) in sanitized) {
                when (value) {
                    is BackupValue.Text -> editor.putString(key, value.value)
                    is BackupValue.IntNum -> editor.putInt(key, value.value)
                    is BackupValue.LongNum -> editor.putLong(key, value.value)
                    is BackupValue.FloatNum -> editor.putFloat(key, value.value)
                    is BackupValue.Bool -> editor.putBoolean(key, value.value)
                    is BackupValue.TextSet -> editor.putStringSet(key, LinkedHashSet(value.values))
                }
            }
            if (storeName == WATCH_STATS_STORE) {
                WatchStatsStore.get(app).restore { editor.commit() }
            } else editor.commit()
        }
    }
}
