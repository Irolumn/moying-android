package com.moying.app

import android.content.Context
import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.util.LruCache
import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.BasicTextField
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.ImageBitmap
import androidx.compose.ui.graphics.SolidColor
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.unit.dp
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import org.json.JSONArray
import org.json.JSONObject
import java.io.File
import java.io.FileOutputStream
import java.util.UUID

internal const val MOMENT_BOOKMARKS_STORE = "moying-moment-bookmarks"
internal const val MomentBookmarkPanel = "精彩书签"

@Immutable
internal data class MomentBookmark(
    val id: String,
    val movieId: String,
    val movieTitle: String,
    val routeId: String?,
    val episode: Int,
    val episodeName: String,
    val positionMillis: Long,
    val durationMillis: Long,
    val note: String,
    val thumbnailPath: String,
    val createdAt: Long,
)

/** 纯 Kotlin 精彩片段书签编解码与时间轴刻度计算（零 Android 依赖）。 */
internal object MomentBookmarksLogic {
    const val MaxBookmarks = 200
    const val MaxNoteLength = 40

    fun markerFractionsFor(
        bookmarks: List<MomentBookmark>,
        movieId: String,
        episode: Int,
        durationMillis: Long,
    ): List<Float> {
        if (durationMillis <= 0L) return emptyList()
        return bookmarks.asSequence()
            .filter { it.movieId == movieId && it.episode == episode && it.positionMillis > 0L }
            .map { (it.positionMillis.toFloat() / durationMillis.toFloat()).coerceIn(0.01f, 0.99f) }
            .distinct()
            .sorted()
            .toList()
    }

    fun encode(items: List<MomentBookmark>): String {
        val arr = JSONArray()
        items.take(MaxBookmarks).forEach { item ->
            arr.put(
                JSONObject()
                    .put("id", item.id)
                    .put("movieId", item.movieId)
                    .put("movieTitle", item.movieTitle)
                    .put("routeId", item.routeId.orEmpty())
                    .put("episode", item.episode)
                    .put("episodeName", item.episodeName)
                    .put("position", item.positionMillis)
                    .put("duration", item.durationMillis)
                    .put("note", item.note)
                    .put("thumb", item.thumbnailPath)
                    .put("createdAt", item.createdAt),
            )
        }
        return arr.toString()
    }

    fun decode(raw: String?): List<MomentBookmark> {
        if (raw.isNullOrBlank()) return emptyList()
        return runCatching {
            val arr = JSONArray(raw)
            buildList {
                for (i in 0 until arr.length()) {
                    val row = arr.optJSONObject(i) ?: continue
                    val id = row.optString("id").trim()
                    val movieId = row.optString("movieId").trim()
                    if (id.isBlank() || movieId.isBlank()) continue
                    add(
                        MomentBookmark(
                            id = id,
                            movieId = movieId,
                            movieTitle = row.optString("movieTitle").trim(),
                            routeId = row.optString("routeId").trim().ifBlank { null },
                            episode = row.optInt("episode", Playback.FirstEpisode),
                            episodeName = row.optString("episodeName").trim(),
                            positionMillis = row.optLong("position", 0L).coerceAtLeast(0L),
                            durationMillis = row.optLong("duration", 0L).coerceAtLeast(0L),
                            note = row.optString("note").trim().take(MaxNoteLength),
                            thumbnailPath = row.optString("thumb").trim(),
                            createdAt = row.optLong("createdAt", 0L),
                        ),
                    )
                }
            }.distinctBy { it.id }.sortedByDescending { it.createdAt }
        }.getOrDefault(emptyList())
    }
}

@Stable
internal class MomentBookmarksStore private constructor(context: Context) {
    private val appContext = context.applicationContext
    private val prefs = appContext.getSharedPreferences(MOMENT_BOOKMARKS_STORE, Context.MODE_PRIVATE)
    private val thumbDir = File(appContext.filesDir, "moment-thumbs").apply { mkdirs() }

    var bookmarks by mutableStateOf(MomentBookmarksLogic.decode(prefs.getString(KeyPayload, null)))
        private set

    @Synchronized
    fun reloadFromPreferences() {
        bookmarks = MomentBookmarksLogic.decode(prefs.getString(KeyPayload, null))
    }

    private fun commit(next: List<MomentBookmark>) {
        val trimmed = next.take(MomentBookmarksLogic.MaxBookmarks)
        bookmarks = trimmed
        prefs.edit().putString(KeyPayload, MomentBookmarksLogic.encode(trimmed)).apply()
    }

    fun saveMoment(
        movie: Movie,
        routeId: String?,
        episode: Int,
        episodeName: String,
        positionMillis: Long,
        durationMillis: Long,
        note: String,
        frameBitmap: Bitmap?,
    ): MomentBookmark {
        val id = "bm_" + UUID.randomUUID().toString().replace("-", "").take(12)
        val thumbPath = if (frameBitmap != null) {
            runCatching {
                thumbDir.mkdirs()
                val file = File(thumbDir, "$id.jpg")
                FileOutputStream(file).use { out ->
                    frameBitmap.compress(Bitmap.CompressFormat.JPEG, 82, out)
                }
                file.absolutePath
            }.getOrDefault("")
        } else ""
        val created = MomentBookmark(
            id = id,
            movieId = movie.id,
            movieTitle = movie.title,
            routeId = routeId,
            episode = episode,
            episodeName = episodeName.ifBlank { episodeLabel(movie, episode) },
            positionMillis = positionMillis.coerceAtLeast(0L),
            durationMillis = durationMillis.coerceAtLeast(0L),
            note = note.trim().take(MomentBookmarksLogic.MaxNoteLength),
            thumbnailPath = thumbPath,
            createdAt = System.currentTimeMillis(),
        )
        synchronized(this) {
            val combined = listOf(created) + bookmarks
            if (combined.size > MomentBookmarksLogic.MaxBookmarks) {
                combined.drop(MomentBookmarksLogic.MaxBookmarks).forEach { old ->
                    if (old.thumbnailPath.isNotBlank()) runCatching { File(old.thumbnailPath).delete() }
                }
            }
            commit(combined)
        }
        return created
    }

    @Synchronized
    fun deleteBookmark(id: String, keepFile: Boolean = false) {
        val target = bookmarks.firstOrNull { it.id == id } ?: return
        if (!keepFile && target.thumbnailPath.isNotBlank()) {
            MomentThumbCache.evict(target.thumbnailPath)
            runCatching { File(target.thumbnailPath).delete() }
        }
        commit(bookmarks.filterNot { it.id == id })
    }

    @Synchronized
    fun restoreBookmark(item: MomentBookmark) {
        if (bookmarks.any { it.id == item.id }) return
        commit((listOf(item) + bookmarks).sortedByDescending { it.createdAt })
    }

    @Synchronized
    fun updateNote(id: String, newNote: String) {
        val cleaned = newNote.trim().take(MomentBookmarksLogic.MaxNoteLength)
        val updated = bookmarks.map { if (it.id == id) it.copy(note = cleaned) else it }
        commit(updated)
    }

    fun forMovie(movieId: String): List<MomentBookmark> =
        bookmarks.filter { it.movieId == movieId }

    fun forEpisode(movieId: String, episode: Int): List<MomentBookmark> =
        bookmarks.filter { it.movieId == movieId && it.episode == episode }

    companion object {
        private const val KeyPayload = "payload"
        @Volatile private var instance: MomentBookmarksStore? = null

        fun get(context: Context): MomentBookmarksStore = instance ?: synchronized(this) {
            instance ?: MomentBookmarksStore(context.applicationContext).also { instance = it }
        }
    }
}

/** 播放舞台精彩片段书签抽屉：一键抓帧保存当前瞬间 + 缩略图时间点列表 + 点击秒跳。 */
@Composable
internal fun ColumnScope.MomentBookmarksPanelContent(
    movieId: String,
    currentEpisode: Int,
    currentPositionMillis: Long,
    allBookmarks: List<MomentBookmark>,
    capturing: Boolean,
    onCaptureMoment: (note: String) -> Unit,
    onJumpToMoment: (MomentBookmark) -> Unit,
    onDeleteMoment: (MomentBookmark) -> Unit,
    onUpdateNote: ((MomentBookmark, String) -> Unit)? = null,
) {
    var noteDraft by remember { mutableStateOf("") }
    var editingBookmarkId by remember { mutableStateOf<String?>(null) }
    var editingNoteDraft by remember { mutableStateOf("") }
    var scopeFilter by remember { mutableStateOf("MOVIE") } // "EPISODE" | "MOVIE" | "ALL"
    val shown = remember(allBookmarks, movieId, currentEpisode, scopeFilter) {
        when (scopeFilter) {
            "EPISODE" -> allBookmarks.filter { it.movieId == movieId && it.episode == currentEpisode }
            "MOVIE" -> allBookmarks.filter { it.movieId == movieId }
            else -> allBookmarks
        }
    }

    val onMedia = LocalVideoBackdrop.current != null
    val fieldFill = if (onMedia) VideoOverlayTokens.FieldFill else Theme.Glass.FieldFill
    val fieldBorder = if (onMedia) VideoOverlayTokens.FieldBorder else Theme.Colors.Border
    val primaryText = if (onMedia) VideoOverlayTokens.TextPrimary else Theme.Colors.Text
    val secondaryText = if (onMedia) VideoOverlayTokens.TextSecondary else Theme.Colors.Secondary
    Column(Modifier.weight(Theme.Size.Weight), verticalArrangement = Arrangement.spacedBy(Theme.Space.Small)) {
        val inputShape = RoundedCornerShape(Theme.Radius.Control)
        Box(
            Modifier.fillMaxWidth()
                .heightIn(min = 40.dp)
                .clip(inputShape)
                .background(fieldFill)
                .border(Theme.Space.Hairline, fieldBorder, inputShape)
                .padding(horizontal = Theme.Space.Medium, vertical = Theme.Space.XSmall),
            contentAlignment = Alignment.CenterStart,
        ) {
            if (noteDraft.isEmpty()) {
                AppText("给这个瞬间加个备注（可选，如：高能台词）", style = Theme.Type.Caption, color = secondaryText)
            }
            BasicTextField(
                value = noteDraft,
                onValueChange = { noteDraft = it.take(MomentBookmarksLogic.MaxNoteLength) },
                singleLine = true,
                textStyle = Theme.Type.Caption.copy(color = primaryText),
                cursorBrush = SolidColor(Theme.Colors.Accent),
                modifier = Modifier.fillMaxWidth(),
            )
        }
        ActionButton(
            label = if (capturing) "正在保存当前画面…" else "收藏当前画面 · ${formatTime(currentPositionMillis)}",
            onClick = {
                val note = noteDraft
                noteDraft = ""
                onCaptureMoment(note)
            },
            modifier = Modifier.fillMaxWidth(),
            enabled = !capturing && currentPositionMillis > 0L,
        )
        Row(horizontalArrangement = Arrangement.spacedBy(Theme.Space.XSmall)) {
            PlayerChip("本集", { scopeFilter = "EPISODE" }, selected = scopeFilter == "EPISODE")
            PlayerChip("本片", { scopeFilter = "MOVIE" }, selected = scopeFilter == "MOVIE")
            PlayerChip("全部 (${allBookmarks.size})", { scopeFilter = "ALL" }, selected = scopeFilter == "ALL")
        }
        if (shown.isEmpty()) {
            Box(
                Modifier.fillMaxWidth().weight(1f),
                contentAlignment = Alignment.Center,
            ) {
                AppText("暂无精彩片段书签，点上方按钮即可定格当前画面与时间点。", style = Theme.Type.Caption, color = Theme.Colors.Secondary)
            }
        } else {
            LazyColumn(
                Modifier.weight(1f),
                verticalArrangement = Arrangement.spacedBy(Theme.Space.Small),
            ) {
                items(shown, key = { it.id }) { item ->
                    val isEditingThis = editingBookmarkId == item.id
                    Column(verticalArrangement = Arrangement.spacedBy(Theme.Space.XSmall)) {
                        MomentBookmarkRow(
                            item = item,
                            showMovieTitle = scopeFilter == "ALL",
                            onJump = { onJumpToMoment(item) },
                            onEdit = if (onUpdateNote != null) {
                                {
                                    if (isEditingThis) {
                                        editingBookmarkId = null
                                    } else {
                                        editingBookmarkId = item.id
                                        editingNoteDraft = item.note
                                    }
                                }
                            } else null,
                            onDelete = {
                                if (isEditingThis) editingBookmarkId = null
                                onDeleteMoment(item)
                            },
                        )
                        if (isEditingThis && onUpdateNote != null) {
                            Row(
                                Modifier.fillMaxWidth().padding(horizontal = Theme.Space.XSmall),
                                verticalAlignment = Alignment.CenterVertically,
                                horizontalArrangement = Arrangement.spacedBy(Theme.Space.XSmall),
                            ) {
                                val editShape = RoundedCornerShape(Theme.Radius.Control)
                                Box(
                                    Modifier.weight(1f)
                                        .heightIn(min = 38.dp)
                                        .clip(editShape)
                                        .background(fieldFill)
                                        .border(Theme.Space.Hairline, Theme.Colors.Accent.copy(alpha = 0.5f), editShape)
                                        .padding(horizontal = Theme.Space.Small, vertical = Theme.Space.XSmall),
                                    contentAlignment = Alignment.CenterStart,
                                ) {
                                    if (editingNoteDraft.isEmpty()) {
                                        AppText("输入新的书签备注…", style = Theme.Type.Caption, color = secondaryText)
                                    }
                                    BasicTextField(
                                        value = editingNoteDraft,
                                        onValueChange = { editingNoteDraft = it.take(MomentBookmarksLogic.MaxNoteLength) },
                                        singleLine = true,
                                        textStyle = Theme.Type.Caption.copy(color = primaryText),
                                        cursorBrush = SolidColor(Theme.Colors.Accent),
                                        modifier = Modifier.fillMaxWidth(),
                                    )
                                }
                                PlayerChip("保存", {
                                    onUpdateNote(item, editingNoteDraft)
                                    editingBookmarkId = null
                                }, selected = true)
                            }
                        }
                    }
                }
            }
        }
    }
}

private object MomentThumbCache {
    private val cache = LruCache<String, ImageBitmap>(32)
    fun get(path: String): ImageBitmap? = cache.get(path)
    fun put(path: String, bmp: ImageBitmap) { cache.put(path, bmp) }
    fun evict(path: String) { cache.remove(path) }
}

@Composable
private fun MomentBookmarkRow(
    item: MomentBookmark,
    showMovieTitle: Boolean,
    onJump: () -> Unit,
    onEdit: (() -> Unit)? = null,
    onDelete: () -> Unit,
) {
    val thumb by produceState<ImageBitmap?>(
        initialValue = item.thumbnailPath.takeIf { it.isNotBlank() }?.let(MomentThumbCache::get),
        item.thumbnailPath,
    ) {
        if (value != null || item.thumbnailPath.isBlank()) return@produceState
        val decoded = withContext(Dispatchers.IO) {
            val f = File(item.thumbnailPath)
            if (f.isFile && f.length() > 0L) runCatching { BitmapFactory.decodeFile(f.absolutePath)?.asImageBitmap() }.getOrNull() else null
        }
        if (decoded != null) {
            MomentThumbCache.put(item.thumbnailPath, decoded)
            value = decoded
        }
    }
    val onMedia = LocalVideoBackdrop.current != null
    val rowBg = if (onMedia) VideoOverlayTokens.CardSurface else Theme.Colors.Surface.copy(alpha = if (Theme.isDark) 0.34f else 0.48f)
    val rowBorder = if (onMedia) VideoOverlayTokens.FieldBorder else Theme.Glass.RimLight
    val primaryText = if (onMedia) VideoOverlayTokens.TextPrimary else Theme.Colors.Text
    val secondaryText = if (onMedia) VideoOverlayTokens.TextSecondary else Theme.Colors.Secondary
    val dangerTint = if (onMedia) VideoOverlayTokens.Danger else Theme.Colors.Danger
    val rowShape = RoundedCornerShape(14.dp)
    Row(
        Modifier.fillMaxWidth()
            .clip(rowShape)
            .background(rowBg)
            .border(Theme.Space.Hairline, rowBorder, rowShape)
            .hapticClickable(onClick = onJump)
            .padding(Theme.Space.Small),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(Theme.Space.Small),
    ) {
        Box(
            Modifier.size(92.dp, 52.dp)
                .clip(RoundedCornerShape(10.dp))
                .background(Color(0xFF0E131D)),
            contentAlignment = Alignment.Center,
        ) {
            if (thumb != null) {
                Image(
                    thumb!!,
                    contentDescription = item.note.ifBlank { item.episodeName },
                    modifier = Modifier.fillMaxSize(),
                    contentScale = ContentScale.Crop,
                )
            } else {
                AppIcon(Theme.IconPaths.Play, Modifier.size(18.dp), tint = Theme.Colors.Accent)
            }
            Box(
                Modifier.align(Alignment.BottomEnd)
                    .padding(4.dp)
                    .clip(RoundedCornerShape(6.dp))
                    .background(Color(0xBD090D14))
                    .padding(horizontal = 5.dp, vertical = 1.dp),
            ) {
                AppText(formatTime(item.positionMillis), style = Theme.Type.NumericMicro, color = Color.White, maxLines = 1)
            }
        }
        Column(Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(2.dp)) {
            if (showMovieTitle && item.movieTitle.isNotBlank()) {
                AppText(item.movieTitle, style = Theme.Type.Caption, color = primaryText, maxLines = 1)
            }
            AppText(
                item.note.ifBlank { "${item.episodeName} · ${formatTime(item.positionMillis)}" },
                style = Theme.Type.Label,
                color = primaryText,
                maxLines = 2,
            )
            AppText(
                "${item.episodeName} · ${formatTime(item.positionMillis)}",
                style = Theme.Type.NumericMicro,
                color = secondaryText,
                maxLines = 1,
            )
        }
        if (onEdit != null) {
            PlayerChip("备注", onEdit)
        }
        IconAction("删除书签", Theme.IconPaths.Trash, onDelete, tint = dangerTint)
    }
}
