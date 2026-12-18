package com.moying.app

import androidx.compose.foundation.ExperimentalFoundationApi
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.combinedClickable
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.verticalScroll
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.BasicTextField
import androidx.compose.foundation.text.KeyboardActions
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.focus.focusRequester
import androidx.compose.ui.graphics.SolidColor
import androidx.compose.ui.platform.LocalSoftwareKeyboardController
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.TextRange
import androidx.compose.ui.text.input.ImeAction
import androidx.compose.ui.text.input.TextFieldValue
import androidx.compose.ui.unit.dp

@OptIn(ExperimentalFoundationApi::class)
@Composable
internal fun SearchPanelContent(
    state: HomeState,
    ready: Boolean,
    onDismiss: () -> Unit,
    onSearchOtherSources: (() -> Unit)? = null,
    repository: MovieRepository? = null,
    onOpenLocalMovie: ((Movie, WatchHistory?) -> Unit)? = null,
) {
    val focus = remember { FocusRequester() }
    val keyboard = LocalSoftwareKeyboardController.current
    var field by remember(state) { mutableStateOf(state.query.asSearchFieldValue()) }
    var submittedCandidate by remember(state) { mutableStateOf(false) }
    var managingHistory by remember { mutableStateOf(false) }
    val trimmedQuery = field.text.trim()
    val tvBoxRepo = repository as? TvBoxMovieRepository
    val localHits = remember(trimmedQuery, repository?.history?.size, tvBoxRepo?.favorites?.size) {
        if (trimmedQuery.isEmpty() || repository == null) emptyList()
        else {
            val seen = LinkedHashSet<String>()
            val result = mutableListOf<Triple<Movie, WatchHistory?, String>>()
            repository.history.forEach { rec ->
                val film = repository.getMovie(rec.movieId) ?: return@forEach
                if (film.title.contains(trimmedQuery, ignoreCase = true) && seen.add(film.id)) {
                    result += Triple(film, rec, "观看历史 · ${episodeLabel(film, rec.episode)}")
                }
            }
            tvBoxRepo?.favorites?.forEach { film ->
                if (film.title.contains(trimmedQuery, ignoreCase = true) && seen.add(film.id)) {
                    result += Triple(film, repository.history.firstOrNull { it.movieId == film.id }, "我的收藏")
                }
            }
            result.take(4)
        }
    }
    fun commitAndDismiss(searchAll: Boolean = false) {
        val keyword = field.text.trim()
        if (keyword.isNotEmpty()) {
            state.recordSearchHistory(keyword)
            if (state.query != keyword) state.setQuery(keyword)
        }
        onDismiss()
        if (searchAll && keyword.isNotEmpty()) onSearchOtherSources?.invoke()
    }
    LaunchedEffect(state.query) {
        val query = state.query
        if (field.text != query) field = query.asSearchFieldValue()
    }
    LaunchedEffect(ready) {
        if (ready) {
            field = field.copy(selection = TextRange(field.text.length))
            focus.requestFocus()
            withFrameNanos { }
            keyboard?.show()
        }
    }
    // The host draws the field and the separate cancel button on the same moving glass surface.
    Column(Modifier.fillMaxWidth()) {
        Row(
            Modifier.fillMaxWidth().height(Theme.Size.Touch)
                .padding(end = Theme.Size.Touch + Theme.Space.Small)
                .padding(horizontal = Theme.Space.Large),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(Theme.Space.Medium),
        ) {
            AppIcon(Theme.IconPaths.Search, tint = Theme.Colors.Secondary)
            Box(Modifier.weight(Theme.Size.Weight)) {
                if (field.text.isEmpty()) AppText("输入片名或关键词", color = Theme.Colors.Muted)
                BasicTextField(
                    value = field,
                    onValueChange = { edited ->
                        if (!submittedCandidate) {
                            val previousText = field.text
                            field = edited
                            if (edited.text != previousText) state.setQuery(edited.text)
                        }
                    },
                    textStyle = Theme.Type.Body, singleLine = true,
                    cursorBrush = SolidColor(Theme.Colors.Accent),
                    keyboardOptions = KeyboardOptions(imeAction = ImeAction.Search),
                    keyboardActions = KeyboardActions(onSearch = { commitAndDismiss() }),
                    modifier = Modifier.fillMaxWidth().focusRequester(focus).semantics { contentDescription = "搜索片名" },
                )
            }
            if (field.text.isNotEmpty()) {
                Box(
                    Modifier.size(36.dp).clip(RoundedCornerShape(Theme.Radius.Pill))
                        .hapticClickable {
                            field = "".asSearchFieldValue()
                            state.setQuery("")
                        }
                        .semantics { contentDescription = "清空搜索词" },
                    contentAlignment = Alignment.Center,
                ) {
                    AppIcon(Theme.IconPaths.Close, Modifier.size(Theme.Size.SmallIcon), tint = Theme.Colors.Secondary)
                }
            }
        }
        Spacer(Modifier.height(Theme.Space.Medium))
        AmbientGlassSurface(
            Modifier.fillMaxWidth(), shape = RoundedCornerShape(Theme.Appearance.PanelRadius),
            style = CatalogGlassStyle.OSHIN_PANEL, lightResponse = false,
        ) {
            Column(
                Modifier.fillMaxWidth().verticalScroll(rememberScrollState()).padding(Theme.Space.Page),
                verticalArrangement = Arrangement.spacedBy(Theme.Space.Large),
            ) {
                if (state.searchHistory.isNotEmpty()) {
                    Column(Modifier.fillMaxWidth(), verticalArrangement = Arrangement.spacedBy(Theme.Space.Small)) {
                        Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.SpaceBetween) {
                            AppText("最近搜索", style = Theme.Type.Caption, color = Theme.Colors.Secondary)
                            Row(horizontalArrangement = Arrangement.spacedBy(Theme.Space.XSmall), verticalAlignment = Alignment.CenterVertically) {
                                if (managingHistory) {
                                    Box(
                                        Modifier.heightIn(min = 36.dp).clip(RoundedCornerShape(Theme.Radius.Pill))
                                            .hapticClickable {
                                                state.clearSearchHistory()
                                                managingHistory = false
                                            }
                                            .padding(horizontal = Theme.Space.Small),
                                        contentAlignment = Alignment.Center,
                                    ) {
                                        AppText("清空全部", style = Theme.Type.Caption, color = Theme.Colors.Danger)
                                    }
                                }
                                Box(
                                    Modifier.heightIn(min = 36.dp).clip(RoundedCornerShape(Theme.Radius.Pill))
                                        .hapticClickable { managingHistory = !managingHistory }
                                        .padding(horizontal = Theme.Space.Small),
                                    contentAlignment = Alignment.Center,
                                ) {
                                    AppText(
                                        if (managingHistory) "完成" else "管理",
                                        style = Theme.Type.Caption,
                                        color = if (managingHistory) Theme.Colors.Accent else Theme.Colors.Muted,
                                    )
                                }
                            }
                        }
                        Row(
                            Modifier.fillMaxWidth().horizontalScroll(rememberScrollState()),
                            horizontalArrangement = Arrangement.spacedBy(Theme.Space.Small),
                        ) {
                            state.searchHistory.forEach { term ->
                                Row(
                                    Modifier.heightIn(min = 40.dp).widthIn(max = 180.dp)
                                        .clip(RoundedCornerShape(Theme.Radius.Pill))
                                        .background(Theme.Glass.FieldFill)
                                        .combinedClickable(
                                            onClick = {
                                                if (managingHistory) {
                                                    state.removeSearchHistory(term)
                                                } else {
                                                    submittedCandidate = true
                                                    state.recordSearchHistory(term)
                                                    state.setQuery(term)
                                                    onDismiss()
                                                }
                                            },
                                            onLongClick = { managingHistory = true },
                                        )
                                        .padding(
                                            start = Theme.Space.Medium,
                                            end = if (managingHistory) Theme.Space.XSmall else Theme.Space.Medium,
                                        ),
                                    verticalAlignment = Alignment.CenterVertically,
                                    horizontalArrangement = Arrangement.spacedBy(Theme.Space.Tiny),
                                ) {
                                    AppText(term, style = Theme.Type.Caption, color = Theme.Colors.Text, maxLines = 1, modifier = Modifier.weight(1f, fill = false))
                                    if (managingHistory) {
                                        Box(
                                            Modifier.size(28.dp).clip(RoundedCornerShape(Theme.Radius.Pill))
                                                .semantics { contentDescription = "删除历史 $term" },
                                            contentAlignment = Alignment.Center,
                                        ) {
                                            AppIcon(Theme.IconPaths.Close, Modifier.size(12.dp), tint = Theme.Colors.Danger)
                                        }
                                    }
                                }
                            }
                        }
                    }
                }
                if (localHits.isNotEmpty() && onOpenLocalMovie != null) {
                    Column(
                        Modifier.fillMaxWidth(),
                        verticalArrangement = Arrangement.spacedBy(Theme.Space.Small),
                    ) {
                        AppText("片库直达（历史与收藏）", style = Theme.Type.Caption, color = Theme.Colors.Accent)
                        localHits.forEach { (film, rec, badge) ->
                            SearchCandidateRow(
                                title = film.title,
                                sourceName = badge,
                                poster = film.poster,
                                trailingChevron = true,
                            ) {
                                submittedCandidate = true
                                state.recordSearchHistory(film.title)
                                onDismiss()
                                onOpenLocalMovie(film, rec)
                            }
                        }
                    }
                }
                if (state.searchSuggestions.isNotEmpty()) {
                    Column(
                        Modifier.fillMaxWidth(),
                        verticalArrangement = Arrangement.spacedBy(Theme.Space.Small),
                    ) {
                        AppText("当前片源匹配", style = Theme.Type.Caption, color = Theme.Colors.Secondary)
                        state.searchSuggestions.forEach { title ->
                            SearchCandidateRow(title, trailingChevron = true) {
                                submittedCandidate = true
                                state.recordSearchHistory(title)
                                state.setQuery(title)
                                onDismiss()
                            }
                        }
                    }
                } else if (field.text.trim().isNotEmpty()) {
                    AppText(
                        if (state.loading) "正在匹配当前片源…" else "当前片源暂无匹配项，可尝试搜索其他片源",
                        style = Theme.Type.Caption,
                        color = Theme.Colors.Muted,
                    )
                }
                Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(Theme.Space.Small)) {
                    if (onSearchOtherSources != null) {
                        ActionButton("搜其他源", { commitAndDismiss(searchAll = true) }, Modifier.weight(Theme.Size.Weight), primary = false, enabled = field.text.isNotBlank())
                    } else {
                        ActionButton("清空", {
                            field = "".asSearchFieldValue()
                            state.setQuery("")
                        }, Modifier.weight(Theme.Size.Weight), primary = false, enabled = field.text.isNotEmpty())
                    }
                    ActionButton("查看结果", { commitAndDismiss() }, Modifier.weight(Theme.Size.Weight), enabled = field.text.isNotBlank() || state.query.isNotBlank())
                }
            }
        }
    }
}

@OptIn(ExperimentalFoundationApi::class)
@Composable
internal fun SearchCandidateRow(
    title: String,
    sourceName: String? = null,
    poster: String? = null,
    badge: String? = null,
    trailingChevron: Boolean = false,
    onLongClick: (() -> Unit)? = null,
    onClick: () -> Unit,
) {
    val shape = RoundedCornerShape(18.dp)
    AmbientGlassSurface(
        Modifier.fillMaxWidth(), shape = shape,
        tint = Theme.Glass.FieldFill, style = CatalogGlassStyle.SCROLL,
    ) {
        val clickModifier = if (onLongClick != null) {
            Modifier.combinedClickable(onClick = onClick, onLongClick = onLongClick)
        } else {
            Modifier.hapticClickable(onClick = onClick)
        }
        Row(
            modifier = Modifier.fillMaxWidth()
                .clip(shape)
                .then(clickModifier)
                .sizeIn(minHeight = 56.dp)
                .padding(horizontal = Theme.Space.Large, vertical = Theme.Space.Medium),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(Theme.Space.Medium),
        ) {
            if (!poster.isNullOrBlank()) {
                AssetImage(
                    poster,
                    title,
                    Modifier.width(38.dp).aspectRatio(Theme.Size.CoverAspect).clip(RoundedCornerShape(Theme.Radius.Poster)),
                )
            }
            Column(Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(Theme.Space.Tiny)) {
                AppText(title, maxLines = 1)
                sourceName?.let {
                    AppText(it, style = Theme.Type.Caption, color = Theme.Colors.Secondary, maxLines = 1)
                }
            }
            if (!badge.isNullOrBlank()) {
                Box(
                    Modifier.clip(RoundedCornerShape(Theme.Radius.Pill))
                        .background(Theme.Colors.AccentSurface)
                        .padding(horizontal = Theme.Space.Small, vertical = 2.dp),
                ) {
                    AppText(badge, style = Theme.Type.Micro, color = Theme.Colors.Accent, maxLines = 1)
                }
            }
            if (trailingChevron) {
                AppIcon(Theme.IconPaths.Chevron, Modifier.size(16.dp), tint = Theme.Colors.Muted)
            }
        }
    }
}

private fun String.asSearchFieldValue() = TextFieldValue(this, selection = TextRange(length))
