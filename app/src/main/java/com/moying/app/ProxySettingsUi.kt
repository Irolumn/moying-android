package com.moying.app

import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.horizontalScroll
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
import androidx.compose.ui.platform.LocalClipboardManager
import androidx.compose.ui.unit.dp
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale

/** 设置 → 网络与存储 → 代理加速（内置 Clash / Mihomo 内核 + 外部 HTTP/SOCKS5 代理）。 */
@Composable
internal fun ProxySettingsSubpage(manager: ProxyAcceleratorManager) {
    val config = manager.config
    val runtime = manager.runtime
    val clipboard = LocalClipboardManager.current
    var subDraft by remember(config.subscriptionUrl) { mutableStateOf(config.subscriptionUrl) }
    var hostDraft by remember(config.externalHost) { mutableStateOf(config.externalHost) }
    var portDraft by remember(config.externalPort) { mutableStateOf(config.externalPort.toString()) }

    val updatedText = remember(config.lastUpdatedAt) {
        if (config.lastUpdatedAt <= 0L) ""
        else "上次更新：" + SimpleDateFormat("MM-dd HH:mm", Locale.CHINA).format(Date(config.lastUpdatedAt))
    }

    Column(
        Modifier.fillMaxWidth().verticalScroll(rememberScrollState()).padding(Theme.Space.Large),
        verticalArrangement = Arrangement.spacedBy(Theme.Space.Large),
    ) {
        AppearanceSection("代理状态与模式") {
            MoyingSwitch(
                label = "开启片源代理加速",
                subtitle = runtime.statusText,
                checked = config.enabled,
                onCheckedChange = { wantEnable ->
                    if (wantEnable && config.mode == ProxyMode.BUILTIN_CLASH && subDraft.isNotBlank()) {
                        manager.saveAndStartClash(subDraft, forceRefreshSub = false)
                    } else if (wantEnable && config.mode != ProxyMode.BUILTIN_CLASH) {
                        manager.saveAndStartExternal(config.mode, hostDraft, portDraft.toIntOrNull() ?: 7890)
                    } else {
                        manager.setEnabled(wantEnable)
                    }
                },
            )
            SettingsDivider()
            Column(
                Modifier.fillMaxWidth().padding(horizontal = Theme.Space.Large, vertical = Theme.Space.Medium),
                verticalArrangement = Arrangement.spacedBy(Theme.Space.Small),
            ) {
                AppText("代理模式", style = Theme.Type.Caption, color = Theme.Colors.Secondary)
                Row(
                    Modifier.fillMaxWidth().horizontalScroll(rememberScrollState()),
                    horizontalArrangement = Arrangement.spacedBy(Theme.Space.XSmall),
                ) {
                    ProxyMode.entries.forEach { mode ->
                        PlayerChip(
                            text = mode.label,
                            selected = config.mode == mode,
                            onClick = { manager.updateMode(mode) },
                            glass = true,
                        )
                    }
                }
                AppText(config.mode.subtitle, style = Theme.Type.Micro, color = Theme.Colors.Muted)
            }
            SettingsDivider()
            Column(
                Modifier.fillMaxWidth().padding(horizontal = Theme.Space.Large, vertical = Theme.Space.Medium),
                verticalArrangement = Arrangement.spacedBy(Theme.Space.Small),
            ) {
                AppText("加速分流范围", style = Theme.Type.Caption, color = Theme.Colors.Secondary)
                Row(
                    Modifier.fillMaxWidth().horizontalScroll(rememberScrollState()),
                    horizontalArrangement = Arrangement.spacedBy(Theme.Space.XSmall),
                ) {
                    ProxyScope.entries.forEach { scopeOption ->
                        PlayerChip(
                            text = scopeOption.label,
                            selected = config.scope == scopeOption,
                            onClick = { manager.updateScope(scopeOption) },
                            glass = true,
                        )
                    }
                }
                AppText(config.scope.subtitle, style = Theme.Type.Micro, color = Theme.Colors.Muted)
            }
        }

        if (config.mode == ProxyMode.BUILTIN_CLASH) {
            AppearanceSection("Clash 订阅与节点配置") {
                Column(
                    Modifier.fillMaxWidth().padding(horizontal = Theme.Space.Large, vertical = Theme.Space.Medium),
                    verticalArrangement = Arrangement.spacedBy(Theme.Space.Small),
                ) {
                    Row(
                        Modifier.fillMaxWidth(),
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.SpaceBetween,
                    ) {
                        AppText("订阅链接或节点链接", style = Theme.Type.Label)
                        AppText(
                            "粘贴剪贴板",
                            style = Theme.Type.Caption,
                            color = Theme.Colors.Accent,
                            modifier = Modifier.hapticClickable {
                                val pasted = clipboard.getText()?.text?.trim().orEmpty()
                                if (pasted.isNotEmpty()) subDraft = pasted
                            }.padding(horizontal = 4.dp, vertical = 2.dp),
                        )
                    }
                    ProxyInputBox(
                        value = subDraft,
                        placeholder = "支持 Clash YAML / Base64 订阅链接，或直接粘贴 vmess / vless / ss / trojan / hy2 链接",
                        singleLine = false,
                        onValueChange = { subDraft = it },
                    )
                    if (config.trafficSummary.isNotBlank() || updatedText.isNotBlank()) {
                        AppText(
                            listOf(config.trafficSummary, updatedText).filter { it.isNotBlank() }.joinToString(" · "),
                            style = Theme.Type.Micro,
                            color = Theme.Colors.Secondary,
                        )
                    }
                    Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(Theme.Space.Small)) {
                        ActionButton(
                            label = if (runtime.starting) "启动中…" else if (runtime.running) "更新并重启" else "保存并启动加速",
                            onClick = { manager.saveAndStartClash(subDraft, forceRefreshSub = true) },
                            modifier = Modifier.weight(1f),
                            enabled = !runtime.starting && subDraft.isNotBlank() && runtime.coreAvailable,
                        )
                        if (runtime.running) {
                            ActionButton(
                                label = "停止",
                                onClick = { manager.setEnabled(false) },
                                modifier = Modifier.weight(0.42f),
                                primary = false,
                            )
                        }
                    }
                    if (!runtime.coreAvailable) {
                        AppText(
                            "当前设备架构不包含内置 Clash 内核（需 arm64-v8a），请切换到上方「HTTP 代理」或「SOCKS5」。",
                            style = Theme.Type.Caption,
                            color = Color(0xFFFF8A80),
                        )
                    }
                    if (!runtime.errorText.isNullOrBlank()) {
                        AppText(runtime.errorText, style = Theme.Type.Caption, color = Color(0xFFFF8A80))
                    }
                    AppText(
                        "内置 MetaCubeX/mihomo $MIHOMO_BUNDLED_VERSION · 仅代理墨映自身流量，无需 VPN 权限，不影响本机其他应用与局域网投屏",
                        style = Theme.Type.Micro,
                        color = Theme.Colors.Muted,
                    )
                }
            }

            if (runtime.running && runtime.nodes.isNotEmpty()) {
                val realCount = runtime.nodes.count { !it.isGroup }
                AppearanceSection("加速节点（共 $realCount 个）") {
                    Column(
                        Modifier.fillMaxWidth().padding(horizontal = Theme.Space.Large, vertical = Theme.Space.Medium),
                        verticalArrangement = Arrangement.spacedBy(Theme.Space.Small),
                    ) {
                        Row(
                            Modifier.fillMaxWidth(),
                            verticalAlignment = Alignment.CenterVertically,
                            horizontalArrangement = Arrangement.SpaceBetween,
                        ) {
                            val currentLabel = if (runtime.activeNode == ClashConfigBuilder.AUTO_GROUP && runtime.resolvedAutoNode.isNotBlank()) {
                                "自动测速 → ${runtime.resolvedAutoNode}"
                            } else {
                                runtime.activeNode.ifBlank { ClashConfigBuilder.AUTO_GROUP }
                            }
                            AppText(
                                "当前：$currentLabel",
                                style = Theme.Type.Caption,
                                color = Theme.Colors.Accent,
                                maxLines = 1,
                                modifier = Modifier.weight(1f),
                            )
                            ActionButton(
                                label = if (runtime.testingLatency) "测速中…" else "一键测速",
                                onClick = manager::testAllNodesLatency,
                                enabled = !runtime.testingLatency,
                                primary = false,
                            )
                        }
                        runtime.nodes.take(60).forEachIndexed { idx, node ->
                            if (idx > 0) SettingsDivider()
                            val selected = runtime.activeNode == node.name
                            val delayText = when {
                                node.isGroup && node.name == ClashConfigBuilder.AUTO_GROUP && runtime.resolvedAutoNode.isNotBlank() ->
                                    runtime.resolvedAutoNode
                                node.isGroup -> "策略组"
                                node.delayMs == null -> node.type.ifBlank { "节点" }
                                node.delayMs <= 0 -> "超时"
                                else -> "${node.delayMs} ms"
                            }
                            val delayColor = when {
                                node.isGroup -> Theme.Colors.Accent
                                node.delayMs == null -> Theme.Colors.Secondary
                                node.delayMs <= 0 -> Theme.Colors.Muted
                                node.delayMs < 180 -> if (Theme.isDark) Color(0xFF66E29B) else Color(0xFF15803D)
                                node.delayMs < 450 -> if (Theme.isDark) Color(0xFFFFC857) else Color(0xFFB45309)
                                else -> Color(0xFFFF8A80)
                            }
                            Row(
                                Modifier.fillMaxWidth()
                                    .heightIn(min = 46.dp)
                                    .clip(RoundedCornerShape(14.dp))
                                    .background(if (selected) Theme.Colors.AccentSurface else Color.Transparent)
                                    .hapticClickable { manager.selectNode(node.name) }
                                    .padding(horizontal = Theme.Space.Small, vertical = Theme.Space.Small),
                                verticalAlignment = Alignment.CenterVertically,
                                horizontalArrangement = Arrangement.spacedBy(Theme.Space.Small),
                            ) {
                                Box(
                                    Modifier.size(8.dp)
                                        .clip(RoundedCornerShape(Theme.Radius.Pill))
                                        .background(if (selected) Theme.Colors.Accent else Theme.Colors.Border),
                                )
                                AppText(
                                    node.name,
                                    style = if (selected) Theme.Type.Label else Theme.Type.Body,
                                    color = if (selected) Theme.Colors.Accent else Theme.Colors.Text,
                                    maxLines = 1,
                                    modifier = Modifier.weight(1f),
                                )
                                AppText(
                                    delayText,
                                    style = Theme.Type.NumericCaption,
                                    color = delayColor,
                                    maxLines = 1,
                                )
                            }
                        }
                    }
                }
            }
        } else {
            AppearanceSection("外部代理服务器") {
                Column(
                    Modifier.fillMaxWidth().padding(horizontal = Theme.Space.Large, vertical = Theme.Space.Medium),
                    verticalArrangement = Arrangement.spacedBy(Theme.Space.Small),
                ) {
                    Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(Theme.Space.Small)) {
                        Column(Modifier.weight(1.4f), verticalArrangement = Arrangement.spacedBy(4.dp)) {
                            AppText("主机地址", style = Theme.Type.Micro, color = Theme.Colors.Secondary)
                            ProxyInputBox(
                                value = hostDraft,
                                placeholder = "127.0.0.1",
                                singleLine = true,
                                onValueChange = { hostDraft = it },
                            )
                        }
                        Column(Modifier.weight(0.75f), verticalArrangement = Arrangement.spacedBy(4.dp)) {
                            AppText("端口", style = Theme.Type.Micro, color = Theme.Colors.Secondary)
                            ProxyInputBox(
                                value = portDraft,
                                placeholder = "7890",
                                singleLine = true,
                                onValueChange = { portDraft = it.filter(Char::isDigit).take(5) },
                            )
                        }
                    }
                    Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(Theme.Space.Small)) {
                        ActionButton(
                            label = "保存并启用",
                            onClick = {
                                manager.saveAndStartExternal(config.mode, hostDraft, portDraft.toIntOrNull() ?: 7890)
                            },
                            modifier = Modifier.weight(1f),
                            enabled = hostDraft.isNotBlank() && (portDraft.toIntOrNull() ?: 0) in 1..65535,
                        )
                        ActionButton(
                            label = if (runtime.testingLatency) "测速中…" else "测试连通",
                            onClick = {
                                manager.saveAndStartExternal(config.mode, hostDraft, portDraft.toIntOrNull() ?: 7890)
                                manager.testExternalConnectivity()
                            },
                            modifier = Modifier.weight(0.8f),
                            enabled = !runtime.testingLatency && hostDraft.isNotBlank() && (portDraft.toIntOrNull() ?: 0) in 1..65535,
                            primary = false,
                        )
                    }
                    if (!runtime.errorText.isNullOrBlank()) {
                        AppText(runtime.errorText, style = Theme.Type.Caption, color = Color(0xFFFF8A80))
                    }
                    AppText(
                        "适合手机已安装 Clash / FlClash / v2rayNG 的场景，直接填入本机回环或局域网代理端口即可加速片源。",
                        style = Theme.Type.Micro,
                        color = Theme.Colors.Muted,
                    )
                }
            }
        }
    }
}

@Composable
private fun ProxyInputBox(
    value: String,
    placeholder: String,
    singleLine: Boolean,
    onValueChange: (String) -> Unit,
) {
    val shape = RoundedCornerShape(Theme.Radius.Control)
    Box(
        Modifier.fillMaxWidth()
            .heightIn(min = if (singleLine) 42.dp else 72.dp)
            .clip(shape)
            .background(Theme.Glass.FieldFill)
            .border(Theme.Space.Hairline, Theme.Colors.Border, shape)
            .padding(horizontal = Theme.Space.Medium, vertical = Theme.Space.Small),
        contentAlignment = if (singleLine) Alignment.CenterStart else Alignment.TopStart,
    ) {
        if (value.isEmpty()) {
            AppText(placeholder, style = Theme.Type.Caption, color = Theme.Colors.Muted, maxLines = if (singleLine) 1 else 3)
        }
        BasicTextField(
            value = value,
            onValueChange = onValueChange,
            singleLine = singleLine,
            maxLines = if (singleLine) 1 else 4,
            textStyle = Theme.Type.Caption.copy(color = Theme.Colors.Text),
            cursorBrush = SolidColor(Theme.Colors.Accent),
            modifier = Modifier.fillMaxWidth(),
        )
    }
}
