package com.moying.app

import androidx.compose.foundation.background
import androidx.compose.foundation.gestures.awaitEachGesture
import androidx.compose.foundation.gestures.awaitFirstDown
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
import androidx.compose.ui.input.pointer.PointerEventPass
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.platform.LocalSoftwareKeyboardController
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.TextRange
import androidx.compose.ui.text.input.ImeAction
import androidx.compose.ui.text.input.TextFieldValue
import androidx.compose.ui.unit.dp

@Composable
internal fun SearchPanelContent(
    state: HomeState,
    ready: Boolean,
    onDismiss: () -> Unit,
    onSearchOtherSources: (() -> Unit)? = null,
) {
    val focus = remember { FocusRequester() }
    val keyboard = LocalSoftwareKeyboardController.current
    var field by remember(state) { mutableStateOf(state.query.asSearchFieldValue()) }
    var submittedCandidate by remember(state) { mutableStateOf(false) }
    val moveCursorToEnd = remember(state, focus, keyboard) {
        {
            field = field.copy(selection = TextRange(field.text.length))
            focus.requestFocus()
            keyboard?.show()
            Unit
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
                .onSearchFieldTap(moveCursorToEnd)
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
                            Box(
                                Modifier.heightIn(min = 36.dp).clip(RoundedCornerShape(Theme.Radius.Pill))
                                    .hapticClickable { state.clearSearchHistory() }
                                    .padding(horizontal = Theme.Space.Small),
                                contentAlignment = Alignment.Center,
                            ) {
                                AppText("清空历史", style = Theme.Type.Caption, color = Theme.Colors.Muted)
                            }
                        }
                        Row(
                            Modifier.fillMaxWidth().horizontalScroll(rememberScrollState()),
                            horizontalArrangement = Arrangement.spacedBy(Theme.Space.Small),
                        ) {
                            state.searchHistory.forEach { term ->
                                Row(
                                    Modifier.heightIn(min = 40.dp)
                                        .clip(RoundedCornerShape(Theme.Radius.Pill))
                                        .background(Theme.Glass.FieldFill)
                                        .hapticClickable {
                                            submittedCandidate = true
                                            state.recordSearchHistory(term)
                                            state.setQuery(term)
                                            onDismiss()
                                        }
                                        .padding(start = Theme.Space.Medium, end = Theme.Space.XSmall),
                                    verticalAlignment = Alignment.CenterVertically,
                                    horizontalArrangement = Arrangement.spacedBy(Theme.Space.Tiny),
                                ) {
                                    AppText(term, style = Theme.Type.Caption, color = Theme.Colors.Text, maxLines = 1)
                                    Box(
                                        Modifier.size(32.dp).clip(RoundedCornerShape(Theme.Radius.Pill))
                                            .hapticClickable { state.removeSearchHistory(term) }
                                            .semantics { contentDescription = "删除历史 $term" },
                                        contentAlignment = Alignment.Center,
                                    ) {
                                        AppIcon(Theme.IconPaths.Close, Modifier.size(13.dp), tint = Theme.Colors.Muted)
                                    }
                                }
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
                            SearchCandidateRow(title) {
                                submittedCandidate = true
                                state.recordSearchHistory(title)
                                state.setQuery(title)
                                onDismiss()
                            }
                        }
                    }
                }
                Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(Theme.Space.Small)) {
                    if (onSearchOtherSources != null && field.text.isNotBlank()) {
                        ActionButton("搜其他源", { commitAndDismiss(searchAll = true) }, Modifier.weight(Theme.Size.Weight), primary = false)
                    } else {
                        ActionButton("清空", {
                            field = "".asSearchFieldValue()
                            state.setQuery("")
                        }, Modifier.weight(Theme.Size.Weight), primary = false, enabled = field.text.isNotEmpty())
                    }
                    ActionButton("查看结果", { commitAndDismiss() }, Modifier.weight(Theme.Size.Weight))
                }
            }
        }
    }
}

@Composable
internal fun SearchCandidateRow(title: String, sourceName: String? = null, onClick: () -> Unit) {
    val shape = RoundedCornerShape(18.dp)
    AmbientGlassSurface(
        Modifier.fillMaxWidth(), shape = shape,
        tint = Theme.Glass.FieldFill, style = CatalogGlassStyle.SCROLL,
    ) {
        Box(
            modifier = Modifier.fillMaxWidth()
                .clip(shape)
                .hapticClickable(onClick = onClick)
                .sizeIn(minHeight = 56.dp)
                .padding(horizontal = Theme.Space.Large, vertical = Theme.Space.Medium),
            contentAlignment = Alignment.CenterStart,
        ) {
            Column {
                AppText(title, maxLines = 1)
                sourceName?.let {
                    AppText(it, style = Theme.Type.Caption, color = Theme.Colors.Secondary, maxLines = 1)
                }
            }
        }
    }
}

private fun String.asSearchFieldValue() = TextFieldValue(this, selection = TextRange(length))

private fun Modifier.onSearchFieldTap(onTap: () -> Unit) = pointerInput(onTap) {
    awaitEachGesture {
        val down = awaitFirstDown(requireUnconsumed = false, pass = PointerEventPass.Final)
        var change = down
        do {
            val event = awaitPointerEvent(PointerEventPass.Final)
            change = event.changes.firstOrNull { it.id == down.id } ?: return@awaitEachGesture
            if (event.changes.size != 1 ||
                (change.position - down.position).getDistance() > viewConfiguration.touchSlop
            ) {
                return@awaitEachGesture
            }
        } while (change.pressed)
        if (change.uptimeMillis - down.uptimeMillis < viewConfiguration.longPressTimeoutMillis) onTap()
    }
}
