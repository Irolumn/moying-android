package com.moying.app

import android.content.Context
import android.net.Uri
import android.provider.OpenableColumns
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.rememberUpdatedState
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.withContext
import java.io.ByteArrayOutputStream

internal class MediaEntry(
    val video: () -> Unit,
    val document: () -> Unit,
    val submit: (String) -> Unit,
)

internal fun isVideoDocument(name: String, mime: String): Boolean {
    val ext = name.substringAfterLast('.', "").lowercase()
    if (ext in setOf("json", "txt", "xml", "m3u", "m3u8") || mime.contains("mpegurl", true)) return false
    return mime.startsWith("video/", true) || ext in setOf("mp4", "m4v", "mkv", "mov", "webm", "avi", "ts", "flv", "3gp")
}

private val backupMarker = Regex(""""format"\s*:\s*"moying-backup"""")
internal fun isBackupDocument(raw: String): Boolean =
    raw.trimStart().startsWith("{") && backupMarker.containsMatchIn(raw)

internal fun Context.documentName(uri: Uri): String = runCatching {
    contentResolver.query(uri, arrayOf(OpenableColumns.DISPLAY_NAME), null, null, null)?.use { cursor ->
        if (cursor.moveToFirst()) cursor.getString(0)?.trim() else null
    }
}.getOrNull().orEmpty()

/** The larger cap applies only to app backups. Regular imports retain their parser limit. */
private suspend fun Context.readEntry(uri: Uri): String {
    val text = contentResolver.openInputStream(uri)?.use { input ->
        val out = ByteArrayOutputStream()
        val buffer = ByteArray(8192)
        while (true) {
            currentCoroutineContext().ensureActive()
            val count = input.read(buffer)
            if (count < 0) break
            require(out.size() + count <= AppBackupCodec.MAX_BACKUP_BYTES) { "文件过大，请选择片源文件或墨映备份" }
            out.write(buffer, 0, count)
        }
        out.toString(Charsets.UTF_8.name()).trimStart('\uFEFF')
    } ?: error("无法读取所选文件，请重新选择")
    require(text.isNotBlank()) { "所选文件内容为空" }
    return text
}

private sealed interface MediaInput {
    data class Backup(val data: AppBackupSnapshot) : MediaInput
    data class Video(val uri: Uri) : MediaInput
    data class Link(val url: String) : MediaInput
    data class Catalog(val result: SourceImportResult) : MediaInput
}

private suspend fun resolveEntry(
    context: Context, repository: TvBoxMovieRepository, uri: Uri?, text: String, quick: Boolean,
): MediaInput {
    if (uri != null) {
        val type = runCatching { context.contentResolver.getType(uri) }.getOrNull().orEmpty()
        if (isVideoDocument(context.documentName(uri), type)) return MediaInput.Video(uri)
    }
    val raw = uri?.let { context.readEntry(it) } ?: text.trim().trimStart('\uFEFF')
    currentCoroutineContext().ensureActive()
    // A backup must never enter the subscription parser, even when its version is unsupported.
    if (isBackupDocument(raw)) return MediaInput.Backup(AppBackupCodec.decode(raw))
    require(raw.toByteArray().size <= SourceImport.MAX_BYTES) { "片源文件不能超过 4 MiB" }
    val batch = SourceImport.parse(raw, uri?.toString().orEmpty())
    currentCoroutineContext().ensureActive()
    if (quick && uri == null && batch.sources.isEmpty()) {
        val url = TvBoxConfigNormalizer.cleanSingleUrlCandidate(raw)
        // A .m3u8 can also be a channel catalogue. Never autoplay the first channel.
        if (SourceImport.mediaUrl(url) && batch.movies.singleOrNull()?.optString("id") == "user:" + SourceImport.hash(url)) {
            return MediaInput.Link(url)
        }
    }
    return MediaInput.Catalog(repository.importParsed(batch))
}

/** Activity-owned launchers survive closing the source sheet and system picker recreation. */
@Composable
internal fun rememberMediaEntry(
    context: Context, repository: TvBoxMovieRepository, state: HomeState, firstUse: Boolean,
    beforePicker: () -> Unit, onError: (String) -> Unit, onBackup: (AppBackupSnapshot) -> Unit,
    onVideo: (Uri) -> Unit, onPlay: (Movie) -> Unit, onImported: (SourceImportResult) -> Unit,
): MediaEntry {
    val latestPlay by rememberUpdatedState(onPlay)
    val latestImported by rememberUpdatedState(onImported)
    val latestBackup by rememberUpdatedState(onBackup)
    fun receive(uri: Uri?, text: String = "") {
        state.importSources {
            val input = withContext(Dispatchers.IO) { resolveEntry(context, repository, uri, text, firstUse) }
            when (input) {
                is MediaInput.Video -> onVideo(input.uri)
                is MediaInput.Backup -> latestBackup(input.data)
                is MediaInput.Link -> {
                    val added = repository.addSource(SourceImport.titleFromUrl(input.url), input.url)
                        ?: error("无法添加视频，请检查链接或本地片单容量")
                    state.importText = ""
                    latestPlay(added)
                }
                is MediaInput.Catalog -> {
                    if (input.result.addedSources > 0 || input.result.addedMovies > 0) latestImported(input.result)
                    return@importSources input.result
                }
            }
            SourceImportResult(0, 0, 0, "")
        }
    }
    val video = rememberLauncherForActivityResult(ActivityResultContracts.OpenDocument()) { uri ->
        if (uri != null) onVideo(uri)
    }
    val document = rememberLauncherForActivityResult(ActivityResultContracts.OpenDocument()) { uri ->
        if (uri != null) receive(uri)
    }
    fun launch(videoOnly: Boolean) {
        try {
            beforePicker()
            if (videoOnly) video.launch(arrayOf("video/*")) else document.launch(arrayOf("*/*"))
        } catch (_: android.content.ActivityNotFoundException) {
            onError("未找到系统文件选择器，请尝试粘贴链接")
        } catch (_: SecurityException) {
            onError("无法访问系统文件选择器，请重新选择文件")
        }
    }
    return MediaEntry({ launch(true) }, { launch(false) }, { receive(null, it) })
}
