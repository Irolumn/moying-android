package com.moying.app

import androidx.compose.foundation.layout.*
import androidx.compose.foundation.gestures.awaitEachGesture
import androidx.compose.foundation.gestures.awaitFirstDown
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.BasicTextField
import androidx.compose.foundation.text.KeyboardActions
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.focus.focusRequester
import androidx.compose.ui.graphics.SolidColor
import androidx.compose.ui.draw.clip
import androidx.compose.ui.input.pointer.PointerEventPass
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.platform.LocalSoftwareKeyboardController
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.input.ImeAction
import androidx.compose.ui.text.input.TextFieldValue
import androidx.compose.ui.text.TextRange

@Composable
internal fun SearchPanelContent(state: HomeState, ready: Boolean, onDismiss: () -> Unit) {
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
    Column(Modifier.fillMaxWidth().padding(Theme.Space.Page), verticalArrangement = Arrangement.spacedBy(Theme.Space.Large)) {
        Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
            AppText("搜索", style = Theme.Type.PageTitle, modifier = Modifier.weight(Theme.Size.Weight))
            IconAction("关闭搜索", Theme.IconPaths.Close, onDismiss)
        }
        AmbientGlassSurface(Modifier.fillMaxWidth(), shape = RoundedCornerShape(Theme.Radius.Card),
            tint = Theme.Glass.FieldFill, style = CatalogGlassStyle.OSHIN_CONTROL) {
            Row(
                Modifier.fillMaxWidth()
                    .onSearchFieldTap(moveCursorToEnd)
                    .padding(Theme.Space.Large),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(Theme.Space.Medium),
            ) {
                AppIcon(Theme.IconPaths.Search, tint = Theme.Colors.Secondary)
                Box(Modifier.weight(Theme.Size.Weight)) {
                    if (field.text.isEmpty()) AppText("输入片名", color = Theme.Colors.Muted)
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
                        keyboardActions = KeyboardActions(onSearch = { onDismiss() }),
                        modifier = Modifier.fillMaxWidth().focusRequester(focus).semantics { contentDescription = "搜索片名" },
                    )
                }
            }
        }
        if (state.searchSuggestions.isNotEmpty()) {
            Row(
                Modifier.fillMaxWidth().horizontalScroll(rememberScrollState()),
                horizontalArrangement = Arrangement.spacedBy(Theme.Space.Small),
            ) {
                state.searchSuggestions.forEach { title ->
                    val shape = RoundedCornerShape(Theme.Radius.Card)
                    AmbientGlassSurface(shape = shape, tint = Theme.Glass.FieldFill, style = CatalogGlassStyle.OSHIN_CONTROL) {
                        Box(
                            modifier = Modifier.widthIn(max = Theme.PanelMotion.MaxWidth / 2)
                                .clip(shape)
                                .hapticClickable {
                                    // Losing focus can send a final edit from the IME.
                                    submittedCandidate = true
                                    state.setQuery(title)
                                    onDismiss()
                                }
                                .sizeIn(minHeight = Theme.Size.Touch)
                                .padding(horizontal = Theme.Space.Medium, vertical = Theme.Space.Small),
                            contentAlignment = Alignment.Center,
                        ) {
                            AppText(title, maxLines = 1)
                        }
                    }
                }
            }
        }
        Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(Theme.Space.Small)) {
            ActionButton("清空", {
                field = "".asSearchFieldValue()
                state.setQuery("")
            }, Modifier.weight(Theme.Size.Weight), primary = false, enabled = field.text.isNotEmpty())
            ActionButton("查看结果", onDismiss, Modifier.weight(Theme.Size.Weight))
        }
    }
}

private fun String.asSearchFieldValue() = TextFieldValue(this, selection = TextRange(length))

// Observe taps after the text field has placed its cursor. Leave drag and long-press selection to Compose.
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
