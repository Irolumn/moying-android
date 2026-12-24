package com.moying.app

import androidx.compose.animation.core.Animatable
import androidx.compose.animation.core.spring
import androidx.compose.foundation.*
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.runtime.*
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.semantics.*
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.window.Dialog
import androidx.compose.ui.window.DialogProperties

@Composable
internal fun TicketShelfLink(count: Int, open: () -> Unit) {
    Row(Modifier.fillMaxWidth().clip(StubShape(Theme.Radius.Card)).background(Theme.Colors.Surface)
        .hapticClickable { open() }.heightIn(min = 56.dp).padding(horizontal = 18.dp, vertical = 10.dp),
        verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(12.dp)) {
        Barcode(Theme.Colors.Accent, Modifier.size(31.dp, 20.dp))
        AppText("散场票根", Modifier.weight(1f), Theme.Type.Section, maxLines = 1)
        AppText(if (count == 0) "票夹" else "$count 张", style = Theme.Type.NumericLabel, color = Theme.Colors.Accent)
        AppIcon(Theme.IconPaths.Chevron, Modifier.size(16.dp), tint = Theme.Colors.Accent)
    }
}

@Composable
private fun TicketAction(text: String, primary: Boolean = false, action: () -> Unit) {
    val shape = RoundedCornerShape(when (Theme.stylePack) {
        AppStylePack.JOURNAL -> 2.dp
        AppStylePack.ADMISSION -> 9.dp
        else -> 24.dp
    })
    Box(Modifier.fillMaxWidth().heightIn(min = 48.dp).clip(shape)
        .background(if (primary) Theme.Colors.Accent else Color.Transparent)
        .hapticClickable { action() }.padding(10.dp), contentAlignment = Alignment.Center) {
        AppText(text, style = Theme.Type.Label, color = if (primary) Theme.Colors.OnAccent else Theme.Colors.Secondary)
    }
}

@Composable
internal fun TicketDialog(store: ScreeningTickets, initialWork: String?, dismiss: () -> Unit) {
    var work by rememberSaveable(initialWork) { mutableStateOf(initialWork) }
    val ticket = store.items[work]
    var deleting by remember(ticket?.work) { mutableStateOf(false) }
    val close: () -> Unit = {
        when {
            deleting -> deleting = false
            work != null && initialWork == null -> work = null
            else -> dismiss()
        }
    }
    Dialog(onDismissRequest = close, properties = DialogProperties(usePlatformDefaultWidth = false)) {
        BoxWithConstraints(Modifier.fillMaxSize().background(Color.Black.copy(alpha = .52f))
            .systemBarsPadding().padding(horizontal = 14.dp, vertical = 12.dp), contentAlignment = Alignment.Center) {
            val height = maxHeight
            Column(Modifier.widthIn(max = 460.dp).fillMaxWidth().heightIn(max = height)
                .clip(RoundedCornerShape(22.dp)).background(Theme.Colors.Background)
                .padding(horizontal = 16.dp, vertical = 10.dp)) {
                Row(verticalAlignment = Alignment.CenterVertically) {
                    AppText(if (ticket == null) "我的票夹" else "散场票根", Modifier.weight(1f), Theme.Type.Title)
                    IconAction("关闭票根", Theme.IconPaths.Close, close)
                }
                if (deleting) {
                    AppText(if (ticket != null) "删除「${ticket.title}」的票根和印章？" else "清空全部票根和印章？",
                        Modifier.padding(vertical = 12.dp))
                    TicketAction("确认删除", true) {
                        if (ticket == null) store.clear() else store.remove(ticket.work)
                        deleting = false
                        if (initialWork != null) dismiss() else work = null
                    }
                    TicketAction("取消") { deleting = false }
                } else if (ticket == null) {
                    val ordered = remember(store.items) { store.items.values.sortedByDescending { it.number } }
                    LazyColumn(Modifier.weight(1f, fill = false), verticalArrangement = Arrangement.spacedBy(10.dp)) {
                        item {
                            MoyingSwitch("自动收票", store.enabled, store::enable, horizontalPadding = 0.dp,
                                subtitle = "电影或末集播完后，每部作品留一张。票根单独保存，删除历史不会删除票根。")
                        }
                        if (ordered.isEmpty()) item {
                            AppText("这里还没有票根。", Modifier.padding(vertical = 24.dp), color = Theme.Colors.Secondary)
                        }
                        items(ordered, key = { it.work }) { entry ->
                            Row(Modifier.fillMaxWidth().clip(StubShape(12.dp)).background(Theme.Colors.Surface)
                                .hapticClickable { work = entry.work }.padding(16.dp),
                                verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(10.dp)) {
                                Column(Modifier.weight(1f)) {
                                    AppText(entry.title, style = Theme.Type.Section, maxLines = 2)
                                    AppText(listOf(entry.date.toString(), entry.year).filter { it.isNotBlank() }.joinToString("  /  "),
                                        style = Theme.Type.NumericCaption,
                                        color = Theme.Colors.Secondary)
                                }
                                AppText(entry.stamp?.label ?: "盖章", style = Theme.Type.Label, color = Theme.Colors.Accent)
                            }
                        }
                        if (ordered.isNotEmpty()) item { TicketAction("清空票夹") { deleting = true } }
                    }
                } else key(ticket.work) {
                    Column(Modifier.weight(1f, fill = false).verticalScroll(rememberScrollState())) {
                        TicketFace(ticket)
                        AppText("给这次观看盖个章", Modifier.padding(top = 18.dp, bottom = 8.dp), Theme.Type.Label)
                        Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                            Impression.entries.forEach { item ->
                                val active = ticket.stamp == item
                                val shape = RoundedCornerShape(Theme.Radius.Poster)
                                Box(Modifier.weight(1f).heightIn(min = 48.dp).clip(shape)
                                    .background(if (active) Theme.Colors.AccentSurface else Theme.Colors.Surface)
                                    .border(1.dp, if (active) Theme.Colors.Accent else Theme.Colors.Border, shape)
                                    .hapticClickable { store.stamp(ticket.work, item.takeUnless { active }) }
                                    .semantics { selected = active; role = Role.Button }.padding(5.dp),
                                    contentAlignment = Alignment.Center) {
                                    AppText(item.label, style = Theme.Type.Label, color = if (active) Theme.Colors.Accent else Theme.Colors.Text)
                                }
                            }
                        }
                        Spacer(Modifier.height(14.dp))
                        TicketAction(if (initialWork == null) "返回票夹" else "收进片库", true, close)
                        TicketAction("删除这张票根") { deleting = true }
                    }
                }
            }
        }
    }
}

@Composable
private fun TicketFace(ticket: ScreeningTicket) {
    val stub = Theme.stylePack == AppStylePack.ADMISSION
    val paper = Theme.stylePack == AppStylePack.JOURNAL
    val ink = if (stub) Color(0xFF123334) else Theme.Colors.Text
    val stamp = if (stub) Color(0xFF07594A) else Theme.Colors.Accent
    val stock = if (stub) Color(0xFFDBF0DF) else Theme.Colors.Surface
    val art = ticket.backdrop.ifBlank { ticket.poster }
    val reduced = LocalReducedMotion.current
    val scale = remember { Animatable(1f) }
    LaunchedEffect(ticket.stamp, reduced) {
        if (ticket.stamp == null || reduced) scale.snapTo(1f) else {
            scale.snapTo(1.24f)
            scale.animateTo(1f, spring(dampingRatio = .66f, stiffness = 480f))
        }
    }
    val foot = 90.dp
    Column(Modifier.fillMaxWidth().clip(StubShape(if (paper) 2.dp else 12.dp, foot)).background(stock)) {
        Row(Modifier.fillMaxWidth().padding(14.dp), verticalAlignment = Alignment.CenterVertically) {
            AppText(when { paper -> "私人场刊"; stub -> "观影存根"; else -> "映后留念" },
                Modifier.weight(1f), Theme.Type.Label, ink)
            AppText("NO. " + ticket.number.toString().padStart(5, '0'), style = Theme.Type.NumericCaption, color = ink)
        }
        Box(Modifier.fillMaxWidth().height(155.dp).background(ink.copy(alpha = .08f)), contentAlignment = Alignment.Center) {
            AssetImage(art, "", Modifier.fillMaxSize(), contentScale = if (ticket.backdrop.isBlank()) ContentScale.Fit else ContentScale.Crop,
                placeholder = { AppText("墨 映", style = Theme.Type.Hero.copy(fontFamily = FontFamily.Serif), color = stamp) })
        }
        Column(Modifier.padding(16.dp)) {
            AppText(ticket.title, style = Theme.Type.PageTitle, color = ink, maxLines = 3)
            val meta = listOf(ticket.year, ticket.genre).filter { it.isNotBlank() }.joinToString("  /  ")
            if (meta.isNotBlank()) AppText(meta, style = Theme.Type.Caption, color = ink, maxLines = 1)
        }
        Perforation(ink.copy(alpha = .4f))
        Row(Modifier.fillMaxWidth().height(foot).padding(horizontal = 17.dp), verticalAlignment = Alignment.CenterVertically) {
            Column(Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(8.dp)) {
                AppText(ticket.date.toString().replace('-', '.'), style = Theme.Type.NumericLabel, color = ink, maxLines = 1)
                Barcode(ink, Modifier.widthIn(max = 100.dp).fillMaxWidth().height(19.dp))
            }
            Spacer(Modifier.width(8.dp))
            val seal = RoundedCornerShape(if (stub) 48.dp else 2.dp)
            Column(Modifier.graphicsLayer { rotationZ = -8f; scaleX = scale.value; scaleY = scale.value }
                .border(1.dp, stamp, seal).padding(3.dp).border(1.5.dp, stamp, seal)
                .padding(horizontal = 10.dp, vertical = 6.dp), horizontalAlignment = Alignment.CenterHorizontally) {
                AppText(ticket.stamp?.label ?: "已观影", style = Theme.Type.Label.copy(fontFamily = FontFamily.Serif,
                    fontWeight = FontWeight.Bold), color = stamp)
                AppText("MOYING", style = Theme.Type.Micro, color = stamp)
            }
        }
    }
}
