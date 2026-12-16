package com.moying.app

import okhttp3.HttpUrl.Companion.toHttpUrlOrNull

/** Addresses stay on the device. A candidate belongs to the exact server that issued the ID. */
internal object DanmakuServers {
    const val Limit = 6

    fun addresses(raw: String): List<String> = raw.lineSequence()
        .map { it.trim() }.filter { it.isNotEmpty() }
        .map { address ->
            val url = address.toHttpUrlOrNull()
            require(url != null && url.username.isEmpty() && url.password.isEmpty() &&
                url.query == null && url.fragment == null && !DanmakuSourceClient.isDirectDanmakuUrl(address)) {
                "请每行填写一个服务根地址，直链请单独加载"
            }
            url.toString().trimEnd('/').removeSuffix("/api/v2")
        }.distinct().take(Limit + 1).toList()
        .also { require(it.size <= Limit) { "最多添加 $Limit 个自定义弹幕源" } }

    fun direct(raw: String): Boolean =
        raw.trim().let { '\n' !in it && DanmakuSourceClient.isDirectDanmakuUrl(it) }

    /** Only forward a public episode page explicitly pasted by the user, never a playback URL. */
    fun platformPage(raw: String): String? {
        val url = raw.trim().toHttpUrlOrNull() ?: return null
        val host = url.host
        if (host !in setOf("v.youku.com", "www.mgtv.com", "m.mgtv.com") ||
            url.username.isNotEmpty() || url.password.isNotEmpty() || url.port !in setOf(80, 443)) return null
        val path = url.encodedPath
        if (host == "v.youku.com") {
            if (!path.startsWith("/v_show/id_") || !path.endsWith(".html")) return null
        } else if (!path.startsWith("/b/") || !path.endsWith(".html")) return null
        return "https://$host$path"
    }
}
