package com.moying.app

import android.content.Context
import androidx.activity.compose.BackHandler
import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.BasicTextField
import androidx.compose.foundation.verticalScroll
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.SolidColor
import androidx.compose.ui.graphics.drawOutline
import androidx.compose.ui.unit.dp
import org.json.JSONArray
import org.json.JSONObject
import java.util.UUID

internal const val LIBRARY_COLLECTIONS_STORE = "moying-library-groups"

/** 片库观影状态分组：想看、在看、已看完。 */
internal enum class WatchStatusGroup(val key: String, val label: String) {
    WANT("want", "想看"),
    WATCHING("watching", "在看"),
    COMPLETED("completed", "已看完"),
    ;

    companion object {
        fun fromKey(raw: String?): WatchStatusGroup? = entries.firstOrNull { it.key == raw || it.name == raw }
    }
}

@Immutable
internal data class CustomCollection(
    val id: String,
    val name: String,
    val movieIds: List<String>,
    val createdAt: Long,
)

@Immutable
internal data class LibraryCollectionsSnapshot(
    val statusByMovie: Map<String, WatchStatusGroup> = emptyMap(),
    val collections: List<CustomCollection> = emptyList(),
)

/**
 * 纯 Kotlin 片库分组编解码与自动归类规则（参考 Mihon Categories 架构，零 Android 依赖）：
 * 支持「想看 / 在看 / 已看完」智能默认归类 + 手动覆盖 + 无限自定义收藏夹。
 */
internal object LibraryCollectionsLogic {
    const val MaxCustomCollections = 24
    const val MaxCollectionNameLength = 20

    fun effectiveStatus(
        movie: Movie,
        history: WatchHistory?,
        explicit: WatchStatusGroup?,
        highestWatchedEpisode: Int = 0,
    ): WatchStatusGroup {
        if (explicit != null) return explicit
        if (history == null && highestWatchedEpisode <= 0) return WatchStatusGroup.WANT
        val total = movie.episodeCount.coerceAtLeast(1)
        val reachedEnd = when {
            history != null && history.displayEpisode >= total && isHistoryWatched(history) -> true
            highestWatchedEpisode >= total && history != null && isHistoryWatched(history) -> true
            else -> false
        }
        return if (reachedEnd) WatchStatusGroup.COMPLETED else WatchStatusGroup.WATCHING
    }

    fun normalizeName(raw: String): String =
        raw.trim().replace(Regex("\\s+"), " ").take(MaxCollectionNameLength)

    fun encode(snapshot: LibraryCollectionsSnapshot): String {
        val root = JSONObject()
        val statusObj = JSONObject()
        snapshot.statusByMovie.forEach { (movieId, group) ->
            if (movieId.isNotBlank()) statusObj.put(movieId, group.key)
        }
        root.put("statuses", statusObj)
        val arr = JSONArray()
        snapshot.collections.forEach { col ->
            val ids = JSONArray()
            col.movieIds.distinct().forEach { ids.put(it) }
            arr.put(
                JSONObject()
                    .put("id", col.id)
                    .put("name", col.name)
                    .put("createdAt", col.createdAt)
                    .put("movieIds", ids),
            )
        }
        root.put("collections", arr)
        return root.toString()
    }

    fun decode(raw: String?): LibraryCollectionsSnapshot {
        if (raw.isNullOrBlank()) return LibraryCollectionsSnapshot()
        return runCatching {
            val root = JSONObject(raw)
            val statuses = LinkedHashMap<String, WatchStatusGroup>()
            root.optJSONObject("statuses")?.let { obj ->
                val keys = obj.keys()
                while (keys.hasNext()) {
                    val movieId = keys.next()
                    val group = WatchStatusGroup.fromKey(obj.optString(movieId))
                    if (movieId.isNotBlank() && group != null) statuses[movieId] = group
                }
            }
            val collections = mutableListOf<CustomCollection>()
            val arr = root.optJSONArray("collections")
            if (arr != null) {
                for (i in 0 until arr.length()) {
                    val row = arr.optJSONObject(i) ?: continue
                    val id = row.optString("id").trim()
                    val name = normalizeName(row.optString("name"))
                    if (id.isBlank() || name.isBlank()) continue
                    val idsArr = row.optJSONArray("movieIds")
                    val movieIds = buildList {
                        if (idsArr != null) {
                            for (j in 0 until idsArr.length()) {
                                val mid = idsArr.optString(j).trim()
                                if (mid.isNotEmpty()) add(mid)
                            }
                        }
                    }.distinct()
                    collections += CustomCollection(
                        id = id,
                        name = name,
                        movieIds = movieIds,
                        createdAt = row.optLong("createdAt", 0L),
                    )
                }
            }
            LibraryCollectionsSnapshot(statuses, collections.distinctBy { it.id })
        }.getOrDefault(LibraryCollectionsSnapshot())
    }
}

internal fun TvBoxMovieRepository.unifiedCollections(raw: LibraryCollectionsSnapshot): LibraryCollectionsSnapshot {
    val statuses = linkedMapOf<String, WatchStatusGroup>()
    for ((id, status) in raw.statusByMovie) {
        val representative = favoriteId(id) ?: id
        if (id == representative || representative !in statuses) statuses[representative] = status
    }
    return LibraryCollectionsSnapshot(statuses, raw.collections.map { col ->
        col.copy(movieIds = col.movieIds.map { favoriteId(it) ?: it }.distinct())
    })
}

@Stable
internal class LibraryCollectionsStore private constructor(context: Context) {
    private val prefs = context.applicationContext.getSharedPreferences(LIBRARY_COLLECTIONS_STORE, Context.MODE_PRIVATE)
    var snapshot by mutableStateOf(load())
        private set

    private fun load(): LibraryCollectionsSnapshot =
        LibraryCollectionsLogic.decode(prefs.getString(KeyPayload, null))

    @Synchronized
    fun reloadFromPreferences() {
        snapshot = load()
    }

    private fun commit(next: LibraryCollectionsSnapshot) {
        snapshot = next
        prefs.edit().putString(KeyPayload, LibraryCollectionsLogic.encode(next)).apply()
    }

    fun explicitStatus(movieId: String): WatchStatusGroup? = snapshot.statusByMovie[movieId]

    fun effectiveStatus(movie: Movie, history: WatchHistory?, highestWatchedEpisode: Int = 0): WatchStatusGroup =
        LibraryCollectionsLogic.effectiveStatus(movie, history, snapshot.statusByMovie[movie.id], highestWatchedEpisode)

    @Synchronized
    fun setWatchStatus(movieId: String, status: WatchStatusGroup?, aliases: Set<String> = setOf(movieId)) {
        if (movieId.isBlank()) return
        val nextMap = LinkedHashMap(snapshot.statusByMovie)
        nextMap.keys.removeAll(aliases)
        if (status != null) nextMap[movieId] = status
        commit(snapshot.copy(statusByMovie = nextMap))
    }

    fun collectionsContaining(movieId: String): List<CustomCollection> =
        snapshot.collections.filter { movieId in it.movieIds }

    @Synchronized
    fun createCollection(rawName: String): CustomCollection? {
        val name = LibraryCollectionsLogic.normalizeName(rawName)
        if (name.isBlank() || snapshot.collections.size >= LibraryCollectionsLogic.MaxCustomCollections) return null
        if (snapshot.collections.any { it.name.equals(name, ignoreCase = true) }) return null
        val created = CustomCollection(
            id = "col_" + UUID.randomUUID().toString().replace("-", "").take(10),
            name = name,
            movieIds = emptyList(),
            createdAt = System.currentTimeMillis(),
        )
        commit(snapshot.copy(collections = snapshot.collections + created))
        return created
    }

    @Synchronized
    fun renameCollection(collectionId: String, rawName: String): Boolean {
        val name = LibraryCollectionsLogic.normalizeName(rawName)
        if (name.isBlank()) return false
        if (snapshot.collections.any { it.id != collectionId && it.name.equals(name, ignoreCase = true) }) return false
        var changed = false
        val updated = snapshot.collections.map { col ->
            if (col.id == collectionId) {
                changed = true
                col.copy(name = name)
            } else col
        }
        if (changed) commit(snapshot.copy(collections = updated))
        return changed
    }

    @Synchronized
    fun deleteCollection(collectionId: String) {
        val next = snapshot.collections.filterNot { it.id == collectionId }
        if (next.size != snapshot.collections.size) commit(snapshot.copy(collections = next))
    }

    @Synchronized
    fun toggleMovieInCollection(collectionId: String, movieId: String, aliases: Set<String> = setOf(movieId)): Boolean {
        if (movieId.isBlank()) return false
        var nowIncluded = false
        val updated = snapshot.collections.map { col ->
            if (col.id != collectionId) col
            else if (col.movieIds.any { it in aliases }) {
                nowIncluded = false
                col.copy(movieIds = col.movieIds.filterNot { it in aliases })
            } else {
                nowIncluded = true
                col.copy(movieIds = listOf(movieId) + col.movieIds)
            }
        }
        commit(snapshot.copy(collections = updated))
        return nowIncluded
    }

    @Synchronized
    fun removeMovieFromAll(movieId: String) {
        val nextMap = LinkedHashMap(snapshot.statusByMovie).apply { remove(movieId) }
        val nextCols = snapshot.collections.map { it.copy(movieIds = it.movieIds.filterNot { id -> id == movieId }) }
        commit(LibraryCollectionsSnapshot(nextMap, nextCols))
    }

    companion object {
        private const val KeyPayload = "payload"
        @Volatile private var instance: LibraryCollectionsStore? = null

        fun get(context: Context): LibraryCollectionsStore = instance ?: synchronized(this) {
            instance ?: LibraryCollectionsStore(context.applicationContext).also { instance = it }
        }
    }
}

/** 液态玻璃片库分组弹窗：一键切换「想看 / 在看 / 已看完」并管理自定义收藏夹。 */
@OptIn(ExperimentalLayoutApi::class)
@Composable
internal fun LibraryCollectionPickerOverlay(
    movie: Movie?,
    history: WatchHistory?,
    store: LibraryCollectionsStore,
    repository: TvBoxMovieRepository,
    appearance: AppAppearanceState,
    reducedMotion: Boolean,
    onDismiss: () -> Unit,
    onNotice: (String) -> Unit,
    modifier: Modifier = Modifier,
) {
    var displayed by remember { mutableStateOf<Movie?>(null) }
    LaunchedEffect(movie) { if (movie != null) displayed = movie }
    BackHandler(enabled = movie != null, onBack = onDismiss)
    val visible = movie != null && displayed != null
    AnimatedVisibility(
        visible = visible,
        modifier = modifier,
        enter = fadeIn(AppleMotion.floatSmooth(reducedMotion)),
        exit = fadeOut(AppleMotion.floatSnappy(reducedMotion)),
    ) {
        val target = movie ?: displayed ?: return@AnimatedVisibility
        val aliases = repository.aliases(target.id)
        val savedId = repository.favoriteId(target.id) ?: target.id
        val snap = repository.unifiedCollections(store.snapshot)
        val explicitStatus = snap.statusByMovie[savedId]
        val currentStatus = LibraryCollectionsLogic.effectiveStatus(target, history, explicitStatus,
            aliases.maxOfOrNull(repository.journal::highestEpisode) ?: 0)
        var newFolderName by remember(target.id) { mutableStateOf("") }
        val scrimInteraction = remember { MutableInteractionSource() }
        val cardInteraction = remember { MutableInteractionSource() }
        val shape = RoundedCornerShape(Theme.Appearance.PanelRadius)
        val wash = if (Theme.isDark) Color(0xFF141822).copy(alpha = 0.34f) else Color(0xFFFAFAFA).copy(alpha = 0.50f)
        Box(
            Modifier.fillMaxSize()
                .background(Theme.Appearance.PanelScrim)
                .clickable(interactionSource = scrimInteraction, indication = null, onClick = onDismiss)
                .safeDrawingPadding()
                .imePadding()
                .padding(horizontal = Theme.Space.XLarge, vertical = Theme.Space.Large),
            contentAlignment = Alignment.Center,
        ) {
            CompositionLocalProvider(LocalGlassTuning provides appearance.glassTuningState(GlassArea.PANELS)) {
                AmbientGlassSurface(
                    Modifier.widthIn(max = 420.dp).fillMaxWidth()
                        .clickable(interactionSource = cardInteraction, indication = null) {},
                    shape = shape,
                    lightResponse = false,
                    style = CatalogGlassStyle.OSHIN_PANEL,
                    surfaceOverlay = { outline -> drawOutline(outline, wash) },
                ) {
                    Column(
                        Modifier.fillMaxWidth()
                            .heightIn(max = 520.dp)
                            .verticalScroll(rememberScrollState())
                            .padding(Theme.Space.XLarge),
                        verticalArrangement = Arrangement.spacedBy(Theme.Space.Medium),
                    ) {
                        Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
                            Column(Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(2.dp)) {
                                AppText("片库分组", style = Theme.Type.Section)
                                AppText(target.title, style = Theme.Type.Caption, color = Theme.Colors.Secondary, maxLines = 1)
                            }
                            IconAction("关闭分组面板", Theme.IconPaths.Close, onDismiss)
                        }
                        Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.SpaceBetween) {
                            AppText(
                                if (explicitStatus != null) "观影状态（已手动指定）" else "观影状态（自动推断）",
                                style = Theme.Type.Label,
                                color = Theme.Colors.Secondary,
                            )
                            if (explicitStatus != null) {
                                AppText(
                                    "恢复自动",
                                    style = Theme.Type.Caption,
                                    color = Theme.Colors.Accent,
                                    modifier = Modifier.clip(RoundedCornerShape(Theme.Radius.Pill))
                                        .hapticClickable {
                                            store.setWatchStatus(savedId, null, aliases)
                                            onNotice("已恢复自动推断观影状态")
                                        }
                                        .padding(horizontal = Theme.Space.Small, vertical = Theme.Space.XSmall),
                                )
                            }
                        }
                        Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(Theme.Space.Small)) {
                            WatchStatusGroup.entries.forEach { group ->
                                val active = currentStatus == group
                                PlayerChip(
                                    text = group.label,
                                    selected = active,
                                    onClick = {
                                        if (!repository.isFavorite(target.id)) {
                                            repository.setFavorite(target, true)
                                        }
                                        store.setWatchStatus(savedId, group, aliases)
                                        onNotice("已归入「${group.label}」")
                                    },
                                    modifier = Modifier.weight(1f),
                                )
                            }
                        }
                        SettingsDivider()
                        AppText("自定义收藏夹", style = Theme.Type.Label, color = Theme.Colors.Secondary)
                        if (snap.collections.isEmpty()) {
                            AppText("还没有自定义收藏夹，在下方输入名称即可创建。", style = Theme.Type.Caption, color = Theme.Colors.Muted)
                        } else {
                            FlowRow(
                                horizontalArrangement = Arrangement.spacedBy(Theme.Space.Small),
                                verticalArrangement = Arrangement.spacedBy(Theme.Space.Small),
                            ) {
                                snap.collections.forEach { col ->
                                    val included = savedId in col.movieIds
                                    PlayerChip(
                                        text = if (included) "✓ ${col.name}" else col.name,
                                        selected = included,
                                        onClick = {
                                            if (!included && !repository.isFavorite(target.id)) {
                                                repository.setFavorite(target, true)
                                            }
                                            val added = store.toggleMovieInCollection(col.id, savedId, aliases)
                                            onNotice(if (added) "已加入收藏夹「${col.name}」" else "已移出收藏夹「${col.name}」")
                                        },
                                    )
                                }
                            }
                        }
                        Row(
                            Modifier.fillMaxWidth(),
                            verticalAlignment = Alignment.CenterVertically,
                            horizontalArrangement = Arrangement.spacedBy(Theme.Space.Small),
                        ) {
                            val inputShape = RoundedCornerShape(Theme.Radius.Control)
                            Box(
                                Modifier.weight(1f)
                                    .heightIn(min = 44.dp)
                                    .clip(inputShape)
                                    .background(Theme.Glass.FieldFill)
                                    .border(Theme.Space.Hairline, Theme.Colors.Border, inputShape)
                                    .padding(horizontal = Theme.Space.Medium, vertical = Theme.Space.Small),
                                contentAlignment = Alignment.CenterStart,
                            ) {
                                if (newFolderName.isEmpty()) {
                                    AppText("新建收藏夹（如：周末补番）", style = Theme.Type.Caption, color = Theme.Colors.Muted)
                                }
                                BasicTextField(
                                    value = newFolderName,
                                    onValueChange = { newFolderName = it.take(LibraryCollectionsLogic.MaxCollectionNameLength) },
                                    singleLine = true,
                                    textStyle = Theme.Type.Body.copy(color = Theme.Colors.Text),
                                    cursorBrush = SolidColor(Theme.Colors.Accent),
                                    modifier = Modifier.fillMaxWidth(),
                                )
                            }
                            ActionButton(
                                label = "创建",
                                onClick = {
                                    val created = store.createCollection(newFolderName)
                                    if (created != null) {
                                        if (!repository.isFavorite(target.id)) repository.setFavorite(target, true)
                                        store.toggleMovieInCollection(created.id, savedId, aliases)
                                        newFolderName = ""
                                        onNotice("已创建并加入「${created.name}」")
                                    } else if (snap.collections.size >= LibraryCollectionsLogic.MaxCustomCollections) {
                                        onNotice("最多可创建 ${LibraryCollectionsLogic.MaxCustomCollections} 个自定义收藏夹")
                                    } else {
                                        onNotice("请输入不重复的收藏夹名称")
                                    }
                                },
                                enabled = newFolderName.isNotBlank(),
                            )
                        }
                    }
                }
            }
        }
    }
}

/** 根级悬浮液态玻璃收藏夹新建/重命名弹窗：位于底栏之上、完整覆盖状态栏、响应返回键并拦截空白点击穿透。 */
@Composable
internal fun CollectionEditorOverlay(
    visible: Boolean,
    editingCollection: CustomCollection?,
    store: LibraryCollectionsStore,
    appearance: AppAppearanceState,
    reducedMotion: Boolean,
    onDismiss: () -> Unit,
    onSaved: (createdId: String?) -> Unit,
    onNotice: (String) -> Unit,
    modifier: Modifier = Modifier,
) {
    BackHandler(enabled = visible, onBack = onDismiss)
    AnimatedVisibility(
        visible = visible,
        modifier = modifier,
        enter = fadeIn(AppleMotion.floatSmooth(reducedMotion)),
        exit = fadeOut(AppleMotion.floatSnappy(reducedMotion)),
    ) {
        var draft by remember(editingCollection?.id, visible) { mutableStateOf(editingCollection?.name.orEmpty()) }
        val title = if (editingCollection != null) "重命名收藏夹" else "新建收藏夹"
        val dialogShape = RoundedCornerShape(Theme.Appearance.PanelRadius)
        val scrimInteraction = remember { MutableInteractionSource() }
        val cardInteraction = remember { MutableInteractionSource() }
        val wash = if (Theme.isDark) Color(0xFF141822).copy(alpha = 0.36f) else Color(0xFFFAFAFA).copy(alpha = 0.52f)
        Box(
            Modifier.fillMaxSize()
                .background(Theme.Appearance.PanelScrim)
                .clickable(interactionSource = scrimInteraction, indication = null, onClick = onDismiss)
                .safeDrawingPadding()
                .imePadding()
                .padding(horizontal = Theme.Space.XXLarge),
            contentAlignment = Alignment.Center,
        ) {
            CompositionLocalProvider(LocalGlassTuning provides appearance.glassTuningState(GlassArea.PANELS)) {
                AmbientGlassSurface(
                    Modifier.widthIn(max = 380.dp).fillMaxWidth()
                        .clickable(interactionSource = cardInteraction, indication = null) {},
                    shape = dialogShape,
                    lightResponse = false,
                    style = CatalogGlassStyle.OSHIN_PANEL,
                    surfaceOverlay = { outline -> drawOutline(outline, wash) },
                ) {
                    Column(Modifier.padding(Theme.Space.XLarge), verticalArrangement = Arrangement.spacedBy(Theme.Space.Medium)) {
                        AppText(title, style = Theme.Type.Section)
                        val inputShape = RoundedCornerShape(Theme.Radius.Control)
                        Box(
                            Modifier.fillMaxWidth().heightIn(min = 46.dp)
                                .clip(inputShape)
                                .background(Theme.Glass.FieldFill)
                                .border(Theme.Space.Hairline, Theme.Colors.Border, inputShape)
                                .padding(horizontal = Theme.Space.Medium, vertical = Theme.Space.Small),
                            contentAlignment = Alignment.CenterStart,
                        ) {
                            if (draft.isEmpty()) {
                                AppText("输入收藏夹名称（如：经典必看）", style = Theme.Type.Caption, color = Theme.Colors.Muted)
                            }
                            BasicTextField(
                                value = draft,
                                onValueChange = { draft = it.take(LibraryCollectionsLogic.MaxCollectionNameLength) },
                                singleLine = true,
                                textStyle = Theme.Type.Body.copy(color = Theme.Colors.Text),
                                cursorBrush = SolidColor(Theme.Colors.Accent),
                                modifier = Modifier.fillMaxWidth(),
                            )
                        }
                        Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(Theme.Space.Small)) {
                            ActionButton("取消", onDismiss, Modifier.weight(1f), primary = false)
                            ActionButton(if (editingCollection != null) "保存" else "创建", {
                                if (editingCollection != null) {
                                    if (store.renameCollection(editingCollection.id, draft)) {
                                        onNotice("已重命名为「${draft.trim()}」")
                                        onSaved(null)
                                    } else {
                                        onNotice("名称无效或已存在")
                                    }
                                } else {
                                    val created = store.createCollection(draft)
                                    if (created != null) {
                                        onNotice("已创建收藏夹「${created.name}」")
                                        onSaved(created.id)
                                    } else if (store.snapshot.collections.size >= LibraryCollectionsLogic.MaxCustomCollections) {
                                        onNotice("最多可创建 ${LibraryCollectionsLogic.MaxCustomCollections} 个自定义收藏夹")
                                    } else {
                                        onNotice("名称无效或已存在")
                                    }
                                }
                            }, Modifier.weight(1f), enabled = draft.isNotBlank())
                        }
                    }
                }
            }
        }
    }
}
