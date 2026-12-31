package com.moying.app

import android.content.Context
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import java.net.URI
import java.time.Instant
import java.time.ZoneId
import java.time.format.DateTimeFormatter
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.withContext
import org.json.JSONArray
import org.json.JSONObject

internal const val DEFAULT_FEED_ENTRY = "https://xh.159e.cn/v1"
private const val CHECK_INTERVAL = 6 * 60 * 60_000L
private const val RETRY_INTERVAL = 15 * 60_000L

internal fun shouldCheckFeed(now: Long, success: Long, attempt: Long) =
    (success <= 0 || now - success !in 0 until CHECK_INTERVAL) &&
        (attempt <= 0 || now - attempt !in 0 until RETRY_INTERVAL)

// Disallow literal IPs, local names, embedded credentials and non-web protocols in the feed.
internal fun defaultSiteAddress(value: String, origin: String, rule: Boolean = false): String? = runCatching {
    require(value.isNotBlank() && value.length <= 2048)
    val uri = URI(origin).resolve(value.trim()).normalize()
    val host = requireNotNull(uri.host).lowercase()
    require(uri.scheme in listOf("http", "https") && uri.rawUserInfo == null && uri.rawFragment == null)
    require(uri.port in listOf(-1, 80, 443) && host.matches(Regex("[a-z0-9.-]+[.][a-z]{2,}")))
    require(host.substringAfterLast('.') !in setOf("local", "localhost", "internal", "lan", "home", "arpa"))
    if (rule) require(uri.scheme == "https" && host == URI(origin).host && uri.path.endsWith(".json", true))
    uri.toASCIIString()
}.getOrNull()

internal fun mergeDefaultSites(
    defaults: List<TvBoxSource>, imported: List<TvBoxSource>, deleted: Set<String>,
    key: (String) -> String = SourceImport::sourceKey,
): List<TvBoxSource> {
    val merged = linkedMapOf<String, TvBoxSource>()
    for (site in defaults + imported) {
        val address = key(site.api)
        if (address !in deleted) merged[address] = site
    }
    return merged.values.toList()
}

/** Flatten only the same three data formats that ship in the APK. No downloaded code,
 * nested subscriptions, arbitrary request headers, resolver scripts or wallpaper. */
internal fun normalizeDefaultSites(text: String, bundled: List<TvBoxSource>): JSONArray {
    val origin = requireNotNull(SourceImport.directSubscriptionAddress(DEFAULT_FEED_ENTRY))
    val root = JSONObject(TvBoxConfigNormalizer.sanitizeTvBoxJson(text.removePrefix("\uFEFF")))
    val sites = root.getJSONArray("sites")
    val lives = root.optJSONArray("lives") ?: JSONArray()
    require(sites.length() in 1..500 && lives.length() <= 100)
    val known = bundled.associateBy { SourceImport.sourceKey(it.api) }
    val result = linkedMapOf<String, JSONObject>()
    fun add(row: JSONObject, live: Boolean) {
        val type = row.optInt("type", if (live) 0 else -1)
        val rule = !live && type == 3 && row.optString("api").equals("csp_XBPQ", true)
        if (!rule && type !in 0..1) return
        val raw = row.optString(if (live) "url" else if (rule) "ext" else "api")
        if (!live && !rule && !SourceImport.validUrl(raw)) return
        if ((live || rule) && !raw.startsWith("./") && !raw.startsWith("/") && !SourceImport.validUrl(raw)) return
        val api = defaultSiteAddress(raw, origin, rule) ?: return
        val address = SourceImport.sourceKey(api)
        if (address in result) return
        val previous = known[address]
        val label = SourceImport.clean(row.optString("name").take(128)).removePrefix("🅱️").trim().take(40)
        val name = if (live && label.equals("live", true)) "小盒直播" else label.ifBlank { URI(api).host }
        val id = previous?.id ?: "xh-" + SourceImport.hash(address)
        val out = JSONObject().put("key", id).put("name", name).put("api", api).put("type", type).put("config", origin)
        if (live) out.put("format", "m3u")
        if (rule) out.put("format", "xbpq").put("playbackHeaders", JSONObject().put("User-Agent", "okhttp/3.15"))
        result[address] = out
    }
    for (i in 0 until sites.length()) sites.optJSONObject(i)?.let { add(it, false) }
    require(result.values.any { !it.has("format") }) // Reject an error response or an all-plugin warehouse.
    for (i in 0 until lives.length()) lives.optJSONObject(i)?.let { add(it, true) }
    require(result.size in 1..SourceImport.MAX_SOURCES)
    val first = result.values.firstOrNull { it.getString("key") == "xh-xigua" }
        ?: result.values.first { !it.has("format") }
    return JSONArray().put(first).apply { result.values.filterNot { it === first }.forEach { put(it) } }
}

internal class DefaultSourceFeed(context: Context) {
    private val prefs = context.getSharedPreferences("moying-default-feed", Context.MODE_PRIVATE)
    private val lock = Mutex()
    private var checked by mutableStateOf(prefs.getLong("checked", 0))
    var enabled by mutableStateOf(prefs.getBoolean("enabled", true))
        private set
    var busy by mutableStateOf(false)
        private set
    var message by mutableStateOf("")
        private set

    val status: String get() {
        val time = if (checked > 0) Instant.ofEpochMilli(checked).atZone(ZoneId.systemDefault())
            .format(DateTimeFormatter.ofPattern("MM-dd HH:mm")) + " 已同步" else "使用内置清单"
        return if (busy) "正在更新小盒片源…" else message.ifBlank { time }
    }

    fun auto(value: Boolean) {
        enabled = value
        prefs.edit().putBoolean("enabled", value).apply()
    }

    fun cached(): JSONArray? = runCatching {
        JSONArray(prefs.getString("sites", "[]")).takeIf { it.length() in 1..SourceImport.MAX_SOURCES }
    }.getOrNull()

    suspend fun refresh(force: Boolean, bundled: List<TvBoxSource>, publish: (JSONArray) -> String): String {
        if (!lock.tryLock()) return "已在同步小盒片源，请稍等。"
        try {
            val now = System.currentTimeMillis()
            if (!force && (!enabled || !shouldCheckFeed(now, checked, prefs.getLong("attempt", 0)))) return status
            busy = true
            prefs.edit().putLong("attempt", now).apply()
            val data = withContext(Dispatchers.IO) {
                val text = SourceRequests.run { SourceImport.downloadDefaults(DEFAULT_FEED_ENTRY) }
                normalizeDefaultSites(text, bundled)
            }
            currentCoroutineContext().ensureActive()
            if (!force && !enabled) return "自动同步已暂停"
            val previous = cached()?.length() ?: bundled.size
            if (!force && data.length() * 3 < previous) {
                message = "清单异常缩减，已保留旧版。可手动同步"
                return message
            }
            val result = publish(data)
            checked = System.currentTimeMillis()
            prefs.edit().putString("sites", data.toString()).putLong("checked", checked).apply()
            message = result
            return result
        } catch (e: CancellationException) {
            throw e
        } catch (_: Exception) {
            message = "小盒暂时无法同步，已保留上次清单"
            return message
        } finally {
            busy = false
            lock.unlock()
        }
    }
}
