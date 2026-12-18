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

    @Test fun fastMirrorReturnsPromptlyWithoutWaitingForStalledGithubApi() = runBlocking {
        var stalledCancelled = false
        val startedAt = System.currentTimeMillis()
        val result = resolveUpdate(
            candidates = listOf(
                UpdateRouteCandidate("国内加速镜像 1", "https://gh-proxy.com/", "fast"),
                UpdateRouteCandidate("GitHub 直连", "", "blocked"),
            ),
            customMirror = "",
            timeoutMillis = 6_000L,
            staggerMillis = 0L,
            graceAfterValidMillis = 120L,
        ) { url ->
            when (url) {
                "fast" -> """{"versionName":"2.4.3","versionCode":175,"apkUrl":"https://example.org/app.apk"}"""
                else -> try { awaitCancellation() } finally { stalledCancelled = true }
            }
        }
        val elapsed = System.currentTimeMillis() - startedAt
        assertEquals("2.4.3", result?.first?.versionName)
        assertEquals("https://gh-proxy.com/", result?.second)
        assertTrue("Expected fast return well below 6s timeout, was ${elapsed}ms", elapsed < 1_500L)
        assertTrue(stalledCancelled)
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

    @Test
    fun mirrorRace_ranksFastestHealthyMirrorFirstAndKeepsFailedRoutesAsFallback() = runBlocking {
        val routes = listOf(
            UpdateRouteCandidate("香港加速镜像", UpdateMirrorPreset.HK.prefix, "${UpdateMirrorPreset.HK.prefix}a.apk"),
            UpdateRouteCandidate("国内加速镜像 1", "https://gh-proxy.com/", "https://gh-proxy.com/a.apk"),
            UpdateRouteCandidate("国内加速镜像 2", "https://gh-proxy.org/", "https://gh-proxy.org/a.apk"),
            UpdateRouteCandidate("GitHub 直连", "", "https://github.com/a.apk"),
        )
        // 香港节点拥堵（80 KB/s），国内节点 1 顺畅（2 MB/s），国内节点 2 失败
        val ranked = rankDownloadRoutesByRace(routes, raceTimeoutMillis = 1_500L, graceAfterFirstFastMillis = 120L) { route ->
            when (route.mirrorPrefix) {
                UpdateMirrorPreset.HK.prefix -> MirrorProbeResult(route, bytesRead = 16_384, elapsedMillis = 200L) // ~80 KB/s
                "https://gh-proxy.com/" -> MirrorProbeResult(route, bytesRead = 65_536, elapsedMillis = 32L)     // ~2 MB/s
                else -> null
            }
        }
        assertEquals("https://gh-proxy.com/", ranked[0].mirrorPrefix)
        assertEquals(UpdateMirrorPreset.HK.prefix, ranked[1].mirrorPrefix)
        assertEquals(4, ranked.size)
    }

    @Test
    fun mirrorRace_prefersHongKongWhenSpeedsAreCloseAndFast() = runBlocking {
        val routes = listOf(
            UpdateRouteCandidate("香港加速镜像", UpdateMirrorPreset.HK.prefix, "${UpdateMirrorPreset.HK.prefix}a.apk"),
            UpdateRouteCandidate("国内加速镜像 1", "https://gh-proxy.com/", "https://gh-proxy.com/a.apk"),
        )
        val ranked = rankDownloadRoutesByRace(routes, raceTimeoutMillis = 1_500L, graceAfterFirstFastMillis = 150L) { route ->
            when (route.mirrorPrefix) {
                UpdateMirrorPreset.HK.prefix -> MirrorProbeResult(route, bytesRead = 65_536, elapsedMillis = 65L) // ~1.0 MB/s
                "https://gh-proxy.com/" -> MirrorProbeResult(route, bytesRead = 65_536, elapsedMillis = 62L)    // ~1.05 MB/s
                else -> null
            }
        }
        assertEquals(UpdateMirrorPreset.HK.prefix, ranked[0].mirrorPrefix)
    }

    @Test
    fun cacheBustedUrl_appendsMinuteBucketQuerySafely() {
        val plain = AppUpdateProtocol.cacheBustedUrl("https://raw.githubusercontent.com/Irolumn/moying-android/main/update.json", nowMillis = 120_000L)
        assertEquals("https://raw.githubusercontent.com/Irolumn/moying-android/main/update.json?_=2", plain)
        val withQuery = AppUpdateProtocol.cacheBustedUrl("https://example.com/update.json?v=1", nowMillis = 180_000L)
        assertEquals("https://example.com/update.json?v=1&_=3", withQuery)
    }

    @Test
    fun lowSpeedWatchdog_ignoresWarmupAndTripsOnSustainedSlowTrickle() {
        val watchdog = LowSpeedWatchdog(
            startMillis = 0L,
            initialBytes = 0L,
            graceMillis = 3_500L,
            windowMillis = 5_000L,
            minBytesPerSecond = 120L * 1024L,
        )
        // 预热期不误判
        assertFalse(watchdog.isStalled(nowMillis = 2_000L, currentTotalBytes = 10_000L))
        // 第一个 5s 窗口顺畅（2 MB / 5s = 400 KB/s）不熔断
        assertFalse(watchdog.isStalled(nowMillis = 5_000L, currentTotalBytes = 2L * 1024L * 1024L))
        // 第二个 5s 窗口骤降到 20 KB/s -> 立即熔断
        assertTrue(watchdog.isStalled(nowMillis = 10_100L, currentTotalBytes = 2L * 1024L * 1024L + 100L * 1024L))
    }
}
