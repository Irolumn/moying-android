package com.moying.app

import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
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
import androidx.compose.ui.platform.LocalFocusManager
import androidx.compose.ui.text.TextRange
import androidx.compose.ui.text.input.ImeAction
import androidx.compose.ui.text.input.TextFieldValue
import androidx.compose.ui.unit.dp

internal fun filmQuery(input: String, title: String, episode: Int?, includeTitle: Boolean): String {
    val words = input.trim()
    if (!includeTitle || title.isBlank() || directFilmUrl(words) != null || words.contains(title, true)) return words
    val part = if (episode != null && !Regex("第[0-9一二三四五六七八九十百]+集").containsMatchIn(words)) " 第" + episode + "集" else ""
    return (title + part + " " + words).trim()
}

@Composable
private fun PanelTitle(title: String, close: () -> Unit) {
    Row(Modifier.fillMaxWidth().padding(start = 16.dp, end = 5.dp, top = 3.dp, bottom = 3.dp),
        verticalAlignment = Alignment.CenterVertically) {
        AppText(title, Modifier.weight(1f), style = Theme.Type.Section)
        BrowserBarIconButton(Theme.IconPaths.Close, "关闭$title", close)
    }
    FilmDivider()
}

@Composable
private fun SearchInput(
    words: String, hint: String, autoFocus: Boolean, submit: () -> Unit, change: (String) -> Unit,
) {
    val focus = remember { FocusRequester() }
    var field by remember { mutableStateOf(TextFieldValue(words, TextRange(words.length))) }
    val shape = RoundedCornerShape(15.dp)
    Row(Modifier.fillMaxWidth().padding(horizontal = 16.dp, vertical = 10.dp).clip(shape)
        .background(Theme.Colors.Surface).border(Theme.Space.Hairline, Theme.Colors.Border, shape)
        .padding(start = 13.dp, end = 4.dp), verticalAlignment = Alignment.CenterVertically) {
        AppIcon(Theme.IconPaths.Search, Modifier.size(18.dp), tint = Theme.Colors.Accent)
        BasicTextField(
            value = if (field.text == words) field else TextFieldValue(words, TextRange(words.length)),
            onValueChange = { field = it; change(it.text) },
            modifier = Modifier.weight(1f).focusRequester(focus).padding(horizontal = 10.dp, vertical = 15.dp),
            singleLine = true, textStyle = Theme.Type.Body.copy(color = Theme.Colors.Text),
            cursorBrush = SolidColor(Theme.Colors.Accent),
            keyboardOptions = KeyboardOptions(imeAction = ImeAction.Search),
            keyboardActions = KeyboardActions(onSearch = { submit() }),
            decorationBox = { inner ->
                Box {
                    if (words.isEmpty()) AppText(hint, color = Theme.Colors.Muted, maxLines = 1)
                    inner()
                }
            },
        )
        if (words.isNotEmpty()) BrowserBarIconButton(Theme.IconPaths.Close, "清空输入", { change(""); focus.requestFocus() })
    }
    LaunchedEffect(autoFocus) { if (autoFocus) focus.requestFocus() }
}

@Composable
internal fun FilmSearch(state: FilmReaderState) {
    val focus = LocalFocusManager.current
    val lockedEpisode = state.searchEpisode
    val words = state.activeSearchQuery()
    val direct = directFilmUrl(words) != null
    fun submit() {
        if (words.isBlank()) return
        focus.clearFocus()
        if (!direct) state.store.recordSearch(words)
        state.open(resolveBrowserInputUrl(words, state.engine))
    }
    Column(Modifier.fillMaxSize()) {
        PanelTitle("搜索影片资料") { state.closePanel() }
        SearchInput(state.query, "输入关键词或网址", true, ::submit) { state.query = it }
        LazyColumn(
            Modifier.weight(1f).fillMaxWidth(),
            contentPadding = PaddingValues(start = 16.dp, end = 16.dp, top = 4.dp, bottom = 8.dp),
        ) {
            if (!direct) item {
                Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    for (engine in listOf(BrowserSearchEngine.BING, BrowserSearchEngine.BAIDU, BrowserSearchEngine.DOUBAN)) {
                        FilmAction(engine.label, Modifier.weight(1f), primary = state.engine == engine) { state.engine = engine }
                    }
                }
                val includeLabel = when {
                    state.includeTitle -> "已带入本片 · " + filmQuery("", state.searchTitle, lockedEpisode, true)
                    state.isDeviceMedia && state.chosenTitle.isBlank() -> "带入本机文件名"
                    lockedEpisode != null -> "带入片名和当前集"
                    else -> "带入片名"
                }
                FilmLink(
                    includeLabel,
                    if (state.includeTitle) "移除" else "添加",
                    Theme.IconPaths.Play,
                ) { state.includeTitle = !state.includeTitle }
            }
            item {
                val actionLabel = when {
                    direct -> "打开网址"
                    words.isBlank() -> "输入关键词后搜索"
                    else -> "搜索  $words"
                }
                FilmAction(actionLabel, Modifier.fillMaxWidth().padding(vertical = 10.dp),
                    primary = true, icon = Theme.IconPaths.Search, onClick = ::submit)
                AppText("搜这部影片", Modifier.padding(top = 8.dp), style = Theme.Type.Label, color = Theme.Colors.Secondary)
                FilmLink("本片短评", "可能含剧透", Theme.IconPaths.Chevron) { state.showSubject(true) }
                for (term in listOf("配音与主创", "幕后制作", "背景音乐", "取景地", "结局解析")) {
                    FilmLink(term, if (term == "结局解析") "含剧透" else "") { state.applySearchShortcut(term) }
                }
            }
            if (state.store.searches.isNotEmpty()) item {
                AppText("最近搜索", Modifier.padding(top = 18.dp), style = Theme.Type.Label, color = Theme.Colors.Secondary)
            }
            items(state.store.searches) { query ->
                FilmLink(query, icon = Theme.IconPaths.History) { state.applySearchShortcut(query, withTitle = false) }
            }
        }
    }
}

@Composable
internal fun SubjectPicker(state: FilmReaderState) {
    val focus = LocalFocusManager.current
    var text by remember(state) { mutableStateOf(state.lookup) }
    fun submit() {
        if (!state.requestSubjectLookup(text)) return
        focus.clearFocus()
    }
    Column(Modifier.fillMaxSize()) {
        PanelTitle("选择豆瓣条目") { state.closePanel() }
        SearchInput(text, "输入片名或别名", false, ::submit) { text = it }
        val matches = state.matches
        LazyColumn(
            Modifier.weight(1f).fillMaxWidth(),
            contentPadding = PaddingValues(start = 16.dp, end = 16.dp, bottom = 8.dp),
        ) {
            item {
                FilmAction("查找条目", Modifier.fillMaxWidth(), primary = true, onClick = ::submit)
                AppText(when {
                    state.lookupLoading -> "正在查找条目…"
                    matches == null && state.isDeviceMedia -> "本机视频默认不上传文件名，请输入片名后点「查找条目」。"
                    matches == null && state.lookup.isBlank() -> "请输入片名或别名后点「查找条目」。"
                    matches == null -> "正在查找条目…"
                    matches.choices.isEmpty() -> "暂时没有结果，可修改片名重试，或打开豆瓣搜索。"
                    else -> "请核对片名和年份，选中的条目将用于这部影片。"
                }, Modifier.padding(vertical = 15.dp), style = Theme.Type.Label, color = Theme.Colors.Secondary)
            }
            items(matches?.choices.orEmpty(), key = { it.id }) { film ->
                Column(Modifier.fillMaxWidth().hapticClickable { state.choose(film) }.padding(vertical = 12.dp)) {
                    AppText(listOf(film.title, film.year).filter { it.isNotBlank() }.joinToString("  ·  "),
                        style = Theme.Type.Section, color = if (state.subject?.id == film.id) Theme.Colors.Accent else Theme.Colors.Text)
                    if (film.subtitle.isNotBlank()) AppText(film.subtitle, Modifier.padding(top = 4.dp),
                        style = Theme.Type.Caption, color = Theme.Colors.Secondary, maxLines = 2)
                }
                FilmDivider()
            }
            item { FilmLink("在豆瓣网页搜索", "打开原页") { state.open(buildDoubanSearchUrl(text)) } }
        }
    }
}

@Composable
internal fun FilmSavedPages(state: FilmReaderState, episodeNumber: Int? = null) {
    val store = state.store
    var confirm by remember { mutableStateOf(false) }
    Column(Modifier.fillMaxSize()) {
        PanelTitle("本片收藏与历史") { state.closePanel() }
        LazyColumn(Modifier.weight(1f).fillMaxWidth(), contentPadding = PaddingValues(horizontal = 16.dp, vertical = 8.dp)) {
            item {
                AppText("网页收藏", Modifier.padding(vertical = 8.dp), style = Theme.Type.Label, color = Theme.Colors.Accent)
                if (store.bookmarks.isEmpty()) AppText("打开网页后点书签，就能保存在这里。", color = Theme.Colors.Secondary)
            }
            items(store.bookmarks) { page ->
                Row(verticalAlignment = Alignment.CenterVertically) {
                    Box(Modifier.weight(1f)) {
                        FilmLink(page.title, icon = Theme.IconPaths.Bookmark) { state.open(page.url, page.scrollY) }
                    }
                    BrowserBarIconButton(Theme.IconPaths.Close, "取消收藏" + page.title, { store.removeBookmark(page.url) })
                }
            }
            item {
                AppText("浏览历史", Modifier.padding(top = 16.dp, bottom = 8.dp), style = Theme.Type.Label, color = Theme.Colors.Accent)
                if (store.history.isEmpty()) AppText("还没有浏览记录", color = Theme.Colors.Secondary)
            }
            items(store.history) { page ->
                FilmLink(page.title, icon = Theme.IconPaths.History) { state.open(page.url, page.scrollY) }
            }
            if (store.searches.isNotEmpty()) {
                item { AppText("搜索历史", Modifier.padding(vertical = 12.dp), style = Theme.Type.Label, color = Theme.Colors.Accent) }
                items(store.searches) { query ->
                    FilmLink(query) { state.search(query, withTitle = false, episode = episodeNumber) }
                }
            }
            if (store.history.isNotEmpty() || store.searches.isNotEmpty()) item {
                FilmAction(if (confirm) "确认清空历史，保留网页收藏" else "清空本片浏览和搜索历史",
                    Modifier.fillMaxWidth().padding(vertical = 14.dp)) {
                    if (confirm) {
                        state.clearHistory()
                        confirm = false
                    } else confirm = true
                }
            }
        }
    }
}
