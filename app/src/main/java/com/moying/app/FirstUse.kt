package com.moying.app

import android.content.Context
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.unit.dp

/** Bundled sites and sample movies are available on day one. Their counts are not install markers. */
internal fun canOfferWelcome(installed: Long, updated: Long, hasSettings: Boolean, hasLibrary: Boolean) =
    installed > 0 && installed == updated && !hasSettings && !hasLibrary

internal fun isFirstOpen(context: Context): Boolean = runCatching {
    fun populated(name: String) = context.getSharedPreferences(name, Context.MODE_PRIVATE).all.isNotEmpty()
    if (populated("moying-appearance")) return false
    val app = context.packageManager.getPackageInfo(context.packageName, 0)
    canOfferWelcome(app.firstInstallTime, app.lastUpdateTime, false,
        populated("moying_tvbox_v1") || populated("moying_sources_v1") || populated(LIBRARY_COLLECTIONS_STORE))
}.getOrDefault(false)

internal data class FirstUseActions(
    val video: () -> Unit, val paste: () -> Unit, val document: () -> Unit, val skip: () -> Unit,
)

@Composable
internal fun FirstUseCard(actions: FirstUseActions, enabled: Boolean) {
    val shape = RoundedCornerShape(Theme.Radius.Card)
    Column(Modifier.fillMaxWidth().padding(top = Theme.Space.Large).clip(shape)
        .background(Theme.Colors.Surface).border(Theme.Space.Hairline, Theme.Colors.Border, shape)
        .padding(horizontal = 16.dp, vertical = 6.dp)) {
        Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
            AppText("从哪里开始看？", Modifier.weight(1f), style = Theme.Type.Section)
            AppText("先逛逛", Modifier.hapticClickable(onClick = actions.skip).padding(vertical = 14.dp),
                style = Theme.Type.Label, color = Theme.Colors.Accent)
        }
        FirstUseRow(Theme.IconPaths.Play, "播放手机里的视频", "只打开你选的视频", enabled, actions.video)
        FilmDivider()
        FirstUseRow(Theme.IconPaths.Search, "粘贴链接", "视频地址或订阅链接，确认后再打开", enabled, actions.paste)
        FilmDivider()
        FirstUseRow(Theme.IconPaths.Download, "从文件或备份导入", "可选片单、片源文件或墨映备份", enabled, actions.document)
    }
}

@Composable
private fun FirstUseRow(icon: String, title: String, hint: String, enabled: Boolean, click: () -> Unit) {
    Row(Modifier.fillMaxWidth().hapticClickable(enabled = enabled, onClick = click).padding(vertical = 11.dp),
        horizontalArrangement = Arrangement.spacedBy(12.dp), verticalAlignment = Alignment.CenterVertically) {
        Box(Modifier.size(36.dp).clip(RoundedCornerShape(12.dp)).background(Theme.Colors.AccentSurface),
            contentAlignment = Alignment.Center) {
            AppIcon(icon, Modifier.size(18.dp), tint = Theme.Colors.Accent)
        }
        Column(Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(3.dp)) {
            AppText(title, style = Theme.Type.Label)
            AppText(hint, style = Theme.Type.Caption, color = Theme.Colors.Secondary)
        }
        AppIcon(Theme.IconPaths.Chevron, Modifier.size(14.dp), tint = Theme.Colors.Muted)
    }
}
