package com.moying.app

import android.net.Uri
import android.os.Environment
import java.io.File

internal fun String.isDeviceMediaUri() = startsWith("content://", true) || startsWith("file://", true)
internal fun String.isDeviceMovieId() = startsWith("device:")

/** 系统交给播放器的临时媒体。只保留本次打开的条目，不走订阅导入、历史或备份。 */
internal data class DeviceMedia(val movie: Movie, val route: PlaybackRoute) {
    companion object {
        fun open(title: String, address: String): DeviceMedia? {
            if (!address.isDeviceMediaUri()) return null
            val uri = Uri.parse(address).normalizeScheme()
            val source = when (uri.scheme) {
                "content" -> {
                    if (uri.authority.isNullOrBlank() || uri.authority == "com.moying.app.fileprovider") return null
                    uri
                }
                "file" -> {
                    if (!uri.authority.isNullOrBlank()) return null
                    val path = uri.path ?: return null
                    val file = runCatching {
                        val root = Environment.getExternalStorageDirectory().canonicalFile
                        File(path).canonicalFile.takeIf {
                            it.startsWith(root) && it.isFile && it.canRead()
                        }
                    }.getOrNull() ?: return null
                    Uri.fromFile(file)
                }
                else -> return null
            }
            val movie = Movie(
                id = "device:" + SourceImport.hash(source.toString()),
                title = title.trim().ifBlank { "本机视频" },
                category = "本机视频", year = "", region = "", genres = "", score = "",
                status = "", poster = "", backdrop = "", synopsis = "",
                episodeCount = 1, durationMillis = 0L,
            )
            return DeviceMedia(movie, PlaybackRoute("device", "本机视频", listOf(Episode(1, "正片", source.toString()))))
        }
    }
}
