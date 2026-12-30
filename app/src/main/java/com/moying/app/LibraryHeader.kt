package com.moying.app

import androidx.compose.foundation.layout.*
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
import androidx.compose.ui.focus.onFocusChanged
import androidx.compose.ui.graphics.SolidColor
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.LocalFocusManager
import androidx.compose.ui.platform.LocalSoftwareKeyboardController
import androidx.compose.ui.semantics.*
import androidx.compose.ui.text.input.ImeAction
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp

/** 紧凑与常规布局共用同一组操作。搜索与管理互斥，避免把整库操作误认成对搜索结果操作。 */
@Composable
internal fun LibraryHeader(
    section: LibrarySection,
    horizontalInset: Dp,
    hasEntries: Boolean,
    editing: Boolean,
    onToggleEditing: () -> Unit,
    onOpenSettings: (() -> Unit)?,
    settingsAnchorModifier: Modifier = Modifier,
    query: String?,
    onQueryChange: (String?) -> Unit,
    matchCount: Int,
    active: Boolean,
    switcher: @Composable () -> Unit,
) {
    val window = LocalWindowLayout.current
    val scale = LocalDensity.current.fontScale
    val inline = window.useCompactLibraryHeader && query == null && scale <= 1.35f
    val includeSearchLabel = !inline && window.contentWidthDp >= 332 && scale <= 1.25f
    Column(
        Modifier.fillMaxWidth()
            .padding(horizontal = horizontalInset)
            .padding(top = Theme.ScrollGlass.PageInset, bottom = Theme.Space.Small),
        verticalArrangement = Arrangement.spacedBy(Theme.Space.Medium),
        horizontalAlignment = Alignment.CenterHorizontally,
    ) {
        if (query != null) {
            LibrarySearchField(section, query, onQueryChange, matchCount, active)
        } else {
            Row(
                Modifier.fillMaxWidth().heightIn(min = Theme.Size.Touch),
                horizontalArrangement = Arrangement.spacedBy(Theme.Space.Small),
                verticalAlignment = Alignment.CenterVertically,
            ) {
                WallpaperText(
                    "片库", style = if (scale > 1.4f) Theme.Type.Title else Theme.Type.PageTitle,
                    modifier = if (inline) Modifier else Modifier.weight(1f), maxLines = 1,
                )
                if (inline) {
                    Box(Modifier.weight(1f), contentAlignment = Alignment.Center) { switcher() }
                }
                if (hasEntries && !editing && section != LibrarySection.OFFLINE) {
                    LibraryHeaderButton {
                        val label = "搜索${section.label}"
                        if (includeSearchLabel) {
                            Row(
                                Modifier.heightIn(min = Theme.Size.Touch)
                                    .hapticClickable(pressScale = false) { onQueryChange("") }
                                    .clearAndSetSemantics { contentDescription = label; role = Role.Button }
                                    .padding(horizontal = Theme.Space.Medium),
                                verticalAlignment = Alignment.CenterVertically,
                                horizontalArrangement = Arrangement.spacedBy(Theme.Space.XSmall),
                            ) {
                                AppIcon(Theme.IconPaths.Search, Modifier.size(17.dp))
                                AppText(if (section == LibrarySection.HISTORY) "搜历史" else "搜收藏", style = Theme.Type.Caption)
                            }
                        } else {
                            IconAction(label, Theme.IconPaths.Search, { onQueryChange("") }, jelly = false)
                        }
                    }
                }
                if (section == LibrarySection.HISTORY && hasEntries) {
                    LibraryHeaderButton {
                        Box(
                            Modifier.heightIn(min = Theme.Size.Touch)
                                .hapticClickable(pressScale = false, onClick = onToggleEditing)
                                .semantics { role = Role.Button }
                                .padding(horizontal = Theme.Space.Medium),
                            contentAlignment = Alignment.Center,
                        ) {
                            AppText(
                                if (editing) "完成" else "管理", style = Theme.Type.Label,
                                color = if (editing) Theme.Colors.Accent else Theme.Colors.Text,
                            )
                        }
                    }
                }
                if (onOpenSettings != null && !window.useTabletSideRail) {
                    LibraryHeaderButton(modifier = settingsAnchorModifier) {
                        IconAction("设置", Theme.IconPaths.Settings, onOpenSettings, jelly = false)
                    }
                }
            }
        }
        if (!inline) switcher()
    }
}

@Composable
private fun LibraryHeaderButton(
    modifier: Modifier = Modifier,
    content: @Composable BoxScope.() -> Unit,
) {
    AmbientGlassSurface(
        modifier = modifier,
        shape = RoundedCornerShape(Theme.Radius.Pill),
        style = CatalogGlassStyle.SCROLL,
        pressDeformation = true,
        pressTier = JellyPressTier.LIGHT,
        content = content,
    )
}

@Composable
private fun LibrarySearchField(
    section: LibrarySection,
    query: String,
    onChange: (String?) -> Unit,
    matchCount: Int,
    active: Boolean,
) {
    val focus = remember { FocusRequester() }
    val focusManager = LocalFocusManager.current
    val keyboard = LocalSoftwareKeyboardController.current
    var focused by remember { mutableStateOf(false) }
    val scopeHint = if (section == LibrarySection.HISTORY) "观看历史" else "全部收藏"
    LaunchedEffect(Unit) {
        if (active) focus.requestFocus()
    }
    LaunchedEffect(active) {
        if (!active && focused) {
            focusManager.clearFocus()
            keyboard?.hide()
        }
    }
    Column(Modifier.widthIn(max = 640.dp), verticalArrangement = Arrangement.spacedBy(Theme.Space.Small)) {
        Row(
            Modifier.fillMaxWidth(),
            horizontalArrangement = Arrangement.spacedBy(Theme.Space.Small),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            AmbientGlassSurface(
                modifier = Modifier.weight(1f),
                shape = RoundedCornerShape(Theme.Radius.Pill),
                style = CatalogGlassStyle.SCROLL,
            ) {
                Row(
                    Modifier.fillMaxWidth().heightIn(min = Theme.Size.Touch).padding(start = Theme.Space.Large),
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(Theme.Space.Small),
                ) {
                    AppIcon(Theme.IconPaths.Search, Modifier.size(18.dp), tint = Theme.Colors.Secondary)
                    BasicTextField(
                        value = query,
                        onValueChange = { onChange(it) },
                        singleLine = true,
                        textStyle = Theme.Type.Body,
                        cursorBrush = SolidColor(Theme.Colors.Accent),
                        keyboardOptions = KeyboardOptions(imeAction = ImeAction.Search),
                        keyboardActions = KeyboardActions(onSearch = { keyboard?.hide() }),
                        modifier = Modifier.weight(1f).focusRequester(focus).onFocusChanged { focused = it.isFocused }
                            .semantics { contentDescription = "搜索$scopeHint，输入片名、导演或演员" },
                        decorationBox = { input ->
                            Box(Modifier.heightIn(min = Theme.Size.Touch), contentAlignment = Alignment.CenterStart) {
                                if (query.isEmpty()) {
                                    AppText("搜$scopeHint", color = Theme.Colors.Muted, maxLines = 1)
                                }
                                input()
                            }
                        },
                    )
                    if (query.isNotEmpty()) {
                        IconAction("清空片库搜索词", Theme.IconPaths.Close, {
                            onChange("")
                            focus.requestFocus()
                            keyboard?.show()
                        })
                    }
                }
            }
            Box(
                Modifier.sizeIn(minWidth = Theme.Size.Touch, minHeight = Theme.Size.Touch)
                    .clip(RoundedCornerShape(Theme.Radius.Pill))
                    .hapticClickable {
                        focusManager.clearFocus()
                        keyboard?.hide()
                        onChange(null)
                    }
                    .semantics { role = Role.Button },
                contentAlignment = Alignment.Center,
            ) {
                WallpaperText("取消", style = Theme.Type.Label, color = Theme.Colors.Text)
            }
        }
        WallpaperText(
            if (query.isBlank()) "在${scopeHint}中查找" else "${scopeHint} · 匹配 $matchCount 部",
            modifier = Modifier.padding(start = Theme.Space.Small).semantics { liveRegion = LiveRegionMode.Polite },
            style = Theme.Type.NumericCaption, color = Theme.Colors.Secondary,
        )
    }
}
