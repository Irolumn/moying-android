package com.moying.app

import android.content.Context

internal data class IntroSkipRule(
    val endMillis: Long = 0L,
    val automatic: Boolean = false,
    val autoDetectNext: Boolean = false,
    val outroSkipMillis: Long = 0L,
) {
    fun canSkip(position: Long, duration: Long): Boolean = position < endMillis && endMillis in 1L until duration

    fun shouldSkipOutro(position: Long, duration: Long): Boolean =
        outroSkipMillis > 0L && duration > outroSkipMillis + 10_000L && position >= duration - outroSkipMillis
}

internal data class DetectedIntro(val startMillis: Long, val endMillis: Long) {
    fun canSkip(position: Long, duration: Long): Boolean =
        startMillis >= 0L && position in startMillis until endMillis && endMillis < duration
}

/** Different playback routes can have different edits of the same series. */
internal class IntroSkipPreferences(context: Context, movieId: String, routeId: String) {
    private val appContext = context.applicationContext
    private val preferences = appContext.getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE)
    private val key = "${movieId.length}:$movieId$routeId"
    private val endKey = "$key:end"
    private val autoKey = "$key:auto"
    private val autoDetectNextKey = "$key:auto-detect-next"
    private val outroKey = "$key:outro"

    fun read(): IntroSkipRule = IntroSkipRule(
        endMillis = preferences.getLong(endKey, 0L),
        automatic = if (preferences.contains(autoKey)) {
            preferences.getBoolean(autoKey, false)
        } else {
            readGlobalAutoSkip(appContext)
        },
        autoDetectNext = if (preferences.contains(autoDetectNextKey)) {
            preferences.getBoolean(autoDetectNextKey, false)
        } else {
            readGlobalAutoDetectNext(appContext)
        },
        outroSkipMillis = preferences.getLong(outroKey, 0L).coerceAtLeast(0L),
    )

    fun write(rule: IntroSkipRule) {
        val editor = preferences.edit()
        if (rule.endMillis > 0L) editor.putLong(endKey, rule.endMillis) else editor.remove(endKey)
        editor.putBoolean(autoKey, rule.automatic)
        editor.putBoolean(autoDetectNextKey, rule.autoDetectNext)
        if (rule.outroSkipMillis > 0L) editor.putLong(outroKey, rule.outroSkipMillis) else editor.remove(outroKey)
        editor.apply()
    }

    companion object {
        private const val PREFS_NAME = "moying-intro-skip"
        private const val GLOBAL_AUTO_SKIP_KEY = "global:auto-skip"
        private const val GLOBAL_AUTO_DETECT_NEXT_KEY = "global:auto-detect-next"

        fun readGlobalAutoSkip(context: Context): Boolean =
            context.applicationContext.getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE)
                .getBoolean(GLOBAL_AUTO_SKIP_KEY, false)

        fun writeGlobalAutoSkip(context: Context, enabled: Boolean) {
            context.applicationContext.getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE)
                .edit().putBoolean(GLOBAL_AUTO_SKIP_KEY, enabled).apply()
        }

        fun readGlobalAutoDetectNext(context: Context): Boolean =
            context.applicationContext.getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE)
                .getBoolean(GLOBAL_AUTO_DETECT_NEXT_KEY, false)

        fun writeGlobalAutoDetectNext(context: Context, enabled: Boolean) {
            context.applicationContext.getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE)
                .edit().putBoolean(GLOBAL_AUTO_DETECT_NEXT_KEY, enabled).apply()
        }
    }

    fun readDetection(episode: Episode): DetectedIntro? {
        val fields = preferences.getString(episodeKey(episode), null)?.split('|') ?: return null
        if (fields.size != 3 || fields[0] != SourceImport.hash(episode.url)) return null
        val start = fields[1].toLongOrNull() ?: return null
        val end = fields[2].toLongOrNull() ?: return null
        return DetectedIntro(start, end).takeIf { start >= 0L && end > start }
    }

    fun saveDetections(current: Episode, range: DetectedIntro, reference: Episode, referenceRange: DetectedIntro) {
        preferences.edit()
            .putString(episodeKey(current), encode(current, range))
            .putString(episodeKey(reference), encode(reference, referenceRange))
            .apply()
    }

    fun saveDetection(episode: Episode, range: DetectedIntro) {
        preferences.edit().putString(episodeKey(episode), encode(episode, range)).apply()
    }

    fun clearDetection(episode: Episode) {
        preferences.edit().remove(episodeKey(episode)).apply()
    }

    private fun episodeKey(episode: Episode) = "$key:episode:${episode.number}"
    private fun encode(episode: Episode, range: DetectedIntro) =
        "${SourceImport.hash(episode.url)}|${range.startMillis}|${range.endMillis}"
}
