package com.moying.app

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class AppBackupManagerTest {

    @Test
    fun backupCodec_roundTripsAllPreferenceTypesAndEscapedText() {
        val original = AppBackupSnapshot(
            version = AppBackupCodec.CURRENT_VERSION,
            exportedAtMillis = 1796990123456L,
            summary = BackupSummary(
                sourceCount = 5,
                historyCount = 12,
                favoriteCount = 4,
                introRuleCount = 2,
                preferenceStoreCount = 3,
            ),
            stores = mapOf(
                "moying_tvbox_v1" to mapOf(
                    "source" to BackupValue.Text("site_\"alpha\"\nline2\\path"),
                    "deletedSourceKeys" to BackupValue.TextSet(listOf("https://a.example", "https://b.example")),
                ),
                "moying-playback" to mapOf(
                    "wifi-only-precache" to BackupValue.Bool(true),
                    "hold-speed" to BackupValue.FloatNum(2.5f),
                    "temp-cache-limit-mb" to BackupValue.IntNum(512),
                ),
                "moying-intro-skip" to mapOf(
                    "rule:end" to BackupValue.LongNum(95_000L),
                ),
            ),
        )

        val encoded = AppBackupCodec.encode(original)
        val decoded = AppBackupCodec.decode(encoded)

        assertEquals(original.version, decoded.version)
        assertEquals(original.exportedAtMillis, decoded.exportedAtMillis)
        assertEquals(original.summary, decoded.summary)
        assertEquals(
            BackupValue.Text("site_\"alpha\"\nline2\\path"),
            decoded.stores["moying_tvbox_v1"]?.get("source"),
        )
        assertEquals(
            BackupValue.TextSet(listOf("https://a.example", "https://b.example")),
            decoded.stores["moying_tvbox_v1"]?.get("deletedSourceKeys"),
        )
        assertEquals(BackupValue.Bool(true), decoded.stores["moying-playback"]?.get("wifi-only-precache"))
        assertEquals(BackupValue.IntNum(512), decoded.stores["moying-playback"]?.get("temp-cache-limit-mb"))
        assertEquals(BackupValue.LongNum(95_000L), decoded.stores["moying-intro-skip"]?.get("rule:end"))
        val restoredSpeed = (decoded.stores["moying-playback"]?.get("hold-speed") as BackupValue.FloatNum).value
        assertEquals(2.5f, restoredSpeed, 1e-5f)
    }

    @Test
    fun backupCodec_stripsUnportableCustomWallpaperUriAndResetsCustomBackground() {
        val raw = AppBackupSnapshot(
            exportedAtMillis = 123L,
            summary = BackupSummary(0, 0, 0, 0, 1),
            stores = mapOf(
                "moying-appearance" to mapOf(
                    "background-image" to BackupValue.Text("content://com.android.providers.media/item/42"),
                    "background-style" to BackupValue.Text(AppBackgroundStyle.CUSTOM.name),
                    "theme-mode" to BackupValue.Text(AppThemeMode.LIGHT.name),
                ),
            ),
        )
        val decoded = AppBackupCodec.decode(AppBackupCodec.encode(raw))
        val appearance = requireNotNull(decoded.stores["moying-appearance"])
        assertFalse(appearance.containsKey("background-image"))
        assertEquals(BackupValue.Text(AppBackgroundStyle.SOLID.name), appearance["background-style"])
        assertEquals(BackupValue.Text(AppThemeMode.LIGHT.name), appearance["theme-mode"])
    }

    @Test(expected = IllegalArgumentException::class)
    fun backupCodec_rejectsInvalidFormat() {
        AppBackupCodec.decode("""{"format":"other-app","version":1,"stores":{}}""")
    }

    @Test(expected = IllegalArgumentException::class)
    fun backupCodec_rejectsUnsupportedFutureVersion() {
        AppBackupCodec.decode("""{"format":"moying-backup","version":99,"stores":{"moying-playback":{}}}""")
    }

    @Test
    fun backupSummary_describesNonZeroCategoriesCleanly() {
        val summary = BackupSummary(sourceCount = 3, historyCount = 0, favoriteCount = 2, introRuleCount = 1, preferenceStoreCount = 4)
        val text = summary.describe()
        assertTrue(text.contains("3 个片源"))
        assertFalse(text.contains("观看历史"))
        assertTrue(text.contains("2 部收藏"))
        assertTrue(text.contains("1 条片头规则"))
        assertTrue(text.contains("外观与播放设置"))
    }
}
