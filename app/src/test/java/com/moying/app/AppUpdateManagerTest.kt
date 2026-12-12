package com.moying.app

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertTrue
import org.junit.Test
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.awaitCancellation
import kotlinx.coroutines.runBlocking

class AppUpdateManagerTest {
    private val mirrors = listOf("old", "new").map { UpdateRouteCandidate(it, it, it) }

    @Test fun oldMirrorDoesNotHideANewerRelease() = runBlocking {
        val result = resolveUpdate(mirrors, "", staggerMillis = 0) { url ->
            when (url) {
                "old" -> """{"versionName":"2.2.19","apkUrl":"https://example.org/old.apk"}"""
                "new" -> """{"versionName":"2.2.22","apkUrl":"https://example.org/new.apk"}"""
                else -> null
            }
        }
        assertEquals("2.2.22", result?.first?.versionName)
        assertEquals("new", result?.second)
    }

    @Test fun officialReleaseCancelsStalledMirror() = runBlocking {
        val started = CompletableDeferred<Unit>()
        var cancelled = false
        val result = resolveUpdate(mirrors.take(1), "") { url ->
            if (url == "old") {
                started.complete(Unit)
                try { awaitCancellation() } finally { cancelled = true }
            }
            started.await()
            """{"tag_name":"v2.2.21","body":"版本编号：146","assets":[{"name":"app.apk","browser_download_url":"https://example.org/app.apk"}]}"""
        }
        assertEquals(146, result?.first?.versionCode)
        assertTrue(cancelled)
    }


    @Test
    fun versionComparison_handlesSemanticVersionsAndVersionCodeTieBreak() {
        assertTrue(AppUpdateProtocol.compareVersionNames("v2.2.19", "2.2.18") > 0)
        assertTrue(AppUpdateProtocol.compareVersionNames("2.10.0", "2.2.99") > 0)
        assertEquals(0, AppUpdateProtocol.compareVersionNames("v2.2.18", "2.2.18"))
        assertTrue(AppUpdateProtocol.compareVersionNames("2.2.17", "2.2.18") < 0)

        val sameNameNewCode = AppReleaseInfo("2.2.18", 144, "", "https://example.com/a.apk", 100L, "", "")
        assertTrue(AppUpdateProtocol.isNewerRelease(sameNameNewCode, "2.2.18", 143L))
        assertFalse(AppUpdateProtocol.isNewerRelease(sameNameNewCode.copy(versionCode = 143), "2.2.18", 143L))
    }

    @Test
    fun candidateRoutes_prioritizesCustomMirrorThenPreferredThenDefaultsThenDirect() {
        val routes = AppUpdateProtocol.buildCandidateRoutes(
            targetUrl = "https://github.com/Irolumn/moying-android/releases/download/v2.2.19/moying-2.2.19.apk",
            customMirrorPrefix = "https://my.mirror.cn",
            preferredMirrorPrefix = "https://ghfast.top/",
        )
        assertEquals("https://my.mirror.cn/https://github.com/Irolumn/moying-android/releases/download/v2.2.19/moying-2.2.19.apk", routes[0].url)
        assertEquals("https://ghfast.top/https://github.com/Irolumn/moying-android/releases/download/v2.2.19/moying-2.2.19.apk", routes[1].url)
        assertEquals("https://github.com/Irolumn/moying-android/releases/download/v2.2.19/moying-2.2.19.apk", routes.last().url)
        assertEquals(routes.size, routes.map { it.url }.distinct().size)
    }

    @Test
    fun parseUpdateJsonAndGithubRelease_extractsShaWithoutConfusingSigningCert() {
        val updateJson = """
            {
              "versionName": "2.2.19",
              "versionCode": 144,
              "apkSize": 5321086,
              "apkSha256": "ba3812a9cd8b0908307046a2d4c754ac10ea667e8ecb9cc404975913b9103834",
              "apkUrl": "https://github.com/Irolumn/moying-android/releases/download/v2.2.19/moying-2.2.19.apk",
              "htmlUrl": "https://github.com/Irolumn/moying-android/releases/tag/v2.2.19",
              "notes": "新增内置自动更新与 XBPQ 规则引擎"
            }
        """.trimIndent()
        val parsed = AppUpdateProtocol.parseUpdateJson(updateJson)
        assertNotNull(parsed)
        assertEquals("2.2.19", parsed!!.versionName)
        assertEquals(144, parsed.versionCode)
        assertEquals(5321086L, parsed.apkSize)
        assertEquals("ba3812a9cd8b0908307046a2d4c754ac10ea667e8ecb9cc404975913b9103834", parsed.apkSha256)

        val githubApiJson = """
            {
              "tag_name": "v2.2.18",
              "draft": false,
              "html_url": "https://github.com/Irolumn/moying-android/releases/tag/v2.2.18",
              "body": "### 构建校验\n- versionCode: 143\n- 分发签名证书 SHA-256: 6d4af550622f76eca753da11f804b01ddc4dde125e3370b467d81773defc0107\n- APK SHA-256: ba3812a9cd8b0908307046a2d4c754ac10ea667e8ecb9cc404975913b9103834",
              "assets": [
                {
                  "name": "moying-2.2.18.apk",
                  "size": 5271934,
                  "browser_download_url": "https://github.com/Irolumn/moying-android/releases/download/v2.2.18/moying-2.2.18.apk"
                }
              ]
            }
        """.trimIndent()
        val gh = AppUpdateProtocol.parseGithubLatestReleaseJson(githubApiJson)
        assertNotNull(gh)
        assertEquals("2.2.18", gh!!.versionName)
        assertEquals(143, gh.versionCode)
        assertEquals(5271934L, gh.apkSize)
        assertEquals("ba3812a9cd8b0908307046a2d4c754ac10ea667e8ecb9cc404975913b9103834", gh.apkSha256)
    }
}
