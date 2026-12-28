package com.moying.app

import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class RetiredWallpaperMigrationTest {
    private fun migrate(values: Map<String, Any>): Map<String, Any> = values.toMutableMap().apply {
        for ((key, value) in retiredWallpaperEdits(values)) {
            if (value == null) remove(key) else put(key, value)
        }
    }

    @Test fun upgradeAndSubsequentLegacyRestoreAlwaysMigrateByValue() {
        val replacements = mapOf(
            "INK_BAMBOO" to AppStylePack.JOURNAL,
            "ABYSS_JELLY" to AppStylePack.RADIO,
            "NEKO_STARLIGHT" to AppStylePack.RADIO,
            "CYBER_POP" to AppStylePack.CONTACT,
            "SAKURA_ANIME" to AppStylePack.THEATRE,
            "GOAT_AND_WOLF" to AppStylePack.THEATRE,
        )
        for ((old, new) in replacements) {
            val legacy = mapOf(
                "style-pack" to old, "theme-mode" to "SYSTEM",
                "background-style" to "BUILT_IN", "built-in-wallpaper" to old,
            )
            val expected = mapOf(
                "style-pack" to new.name, "theme-mode" to "SYSTEM",
                new.modeKey to "SYSTEM", "background-style" to "SOLID",
            )
            assertEquals(expected, migrate(legacy))
            assertTrue(retiredWallpaperEdits(expected).isEmpty())
            assertEquals(expected, migrate(expected + legacy))
        }
    }

    @Test fun independentBackgroundAndExistingSignatureOverridesSurvive() {
        for (background in listOf("CUSTOM", "BLUE", "SAND", "SOLID")) {
            val before = mapOf(
                "style-pack" to "INK_BAMBOO", "theme-mode" to "DARK",
                "theme-mode-JOURNAL" to "LIGHT", "built-in-wallpaper" to "SKIPPED",
                "background-style" to background, "background-image" to "content://example/42",
                "wallpaper-softness" to .35f, "slider-skin" to "INK_RIPPLE", "icon-pack" to "ANIME",
            )
            assertEquals((before - "built-in-wallpaper") + ("style-pack" to "JOURNAL"), migrate(before))
        }
    }

    @Test fun standaloneWallpaperRemovalLeavesTheChosenPackAndModeUntouched() {
        val before = mapOf(
            "style-pack" to "ADMISSION", "theme-mode-ADMISSION" to "LIGHT",
            "background-style" to "BUILT_IN", "built-in-wallpaper" to "INK_BAMBOO",
        )
        assertEquals((before - "built-in-wallpaper") + ("background-style" to "SOLID"), migrate(before))
        assertTrue(retiredWallpaperEdits(emptyMap<String, Any>()).isEmpty())
    }

    @Test fun missingOrInvalidModeUsesTheNewPackDefault() {
        assertEquals(mapOf("style-pack" to "CONTACT"),
            retiredWallpaperEdits(mapOf("style-pack" to "CYBER_POP", "theme-mode" to "INVALID")))
        assertEquals(AppThemeMode.LIGHT, AppStylePack.CONTACT.preferredMode)
        assertEquals(AppThemeMode.DARK, AppStylePack.RADIO.preferredMode)
    }
}
