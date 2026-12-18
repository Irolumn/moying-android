package com.moying.app

import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.BasicTextField
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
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

/** 设置 → 网络与存储 → 网络加速（首选应用内 Hosts/DoH 零中转加速，同时内置 Clash / 外部代理）。 */
@Composable
internal fun ProxySettingsSubpage(manager: ProxyAcceleratorManager) {
    val config = manager.config
    val runtime = manager.runtime
    // Keep the draft when the configuration item scrolls out of composition.
    val subscription = remember(config.subscriptionUrl) { mutableStateOf(config.subscriptionUrl) }
    var query by remember(runtime.controllerPort) { mutableStateOf("") }
    val sections = remember(runtime.nodes, query) { proxyNodeSections(runtime.nodes, query) }
    LazyColumn(
        Modifier.fillMaxWidth(),
        contentPadding = PaddingValues(Theme.Space.Large),
        verticalArrangement = Arrangement.spacedBy(Theme.Space.Large),
    ) {
        item(key = "configuration") { ProxyConfiguration(manager, subscription) }
        if (config.mode == ProxyMode.BUILTIN_CLASH && runtime.running && runtime.nodes.isNotEmpty()) {
            item(key = "node-controls") {
                ProxyNodeControls(manager, query, sections.sumOf { it.size }) { query = it }
            }
            items(sections, contentType = { "nodes" }) { section ->
                AppearanceSection { ProxyNodeRows(manager, section) }
            }
        }
    }
}

@Composable
private fun ProxyConfiguration(manager: ProxyAcceleratorManager, subscription: MutableState<String>) {
    val config = manager.config
    val runtime = manager.runtime
    val clipboard = LocalClipboardManager.current
    var dohDraft by remember(config.dohEnabled) { mutableStateOf(config.dohEnabled) }
    var customHostsDraft by remember(config.customHostsText) { mutableStateOf(config.customHostsText) }
    var hostsSubDraft by remember(config.hostsSubscriptionUrl) { mutableStateOf(config.hostsSubscriptionUrl) }
    var probeHostDraft by remember { mutableStateOf("bfzyapi.com") }
    var subDraft by subscription
    var hostDraft by remember(config.externalHost) { mutableStateOf(config.externalHost) }
    var portDraft by remember(config.externalPort) { mutableStateOf(config.externalPort.toString()) }
    var nodeFilter by remember { mutableStateOf("") }

    val updatedText = remember(config.lastUpdatedAt) {
        if (config.lastUpdatedAt <= 0L) ""
        else "上次更新：" + SimpleDateFormat("MM-dd HH:mm", Locale.CHINA).format(Date(config.lastUpdatedAt))
    }
    val hostsUpdatedText = remember(config.hostsUpdatedAt) {
        if (config.hostsUpdatedAt <= 0L) ""
        else "远端 Hosts 更新：" + SimpleDateFormat("MM-dd HH:mm", Locale.CHINA).format(Date(config.hostsUpdatedAt))
    }

    Column(
        Modifier.fillMaxWidth(),
        verticalArrangement = Arrangement.spacedBy(Theme.Space.Large),
    ) {
        AppearanceSection("加速状态与方式") {
            MoyingSwitch(
                label = "开启片源网络加速",
                subtitle = runtime.statusText,
                checked = config.enabled,
                onCheckedChange = { wantEnable ->
                    if (!wantEnable) {
                        manager.setEnabled(false)
                    } else when (config.mode) {
                        ProxyMode.HOSTS_DOH -> manager.saveAndStartHosts(dohDraft, customHostsDraft, hostsSubDraft, forceRefreshRemote = false)
                        ProxyMode.BUILTIN_CLASH -> if (subDraft.isNotBlank()) {
                            manager.saveAndStartClash(subDraft, forceRefreshSub = false)
                        } else {
                            manager.setEnabled(true)
                        }
                        ProxyMode.EXTERNAL_HTTP, ProxyMode.EXTERNAL_SOCKS -> manager.saveAndStartExternal(
                            config.mode, hostDraft, portDraft.toIntOrNull() ?: 7890
                        )
                    }
                },
            )
            SettingsDivider()
            Column(
                Modifier.fillMaxWidth().padding(horizontal = Theme.Space.Large, vertical = Theme.Space.Medium),
                verticalArrangement = Arrangement.spacedBy(Theme.Space.Small),
            ) {
                AppText("加速方式（推荐首选 Hosts / DoH）", style = Theme.Type.Caption, color = Theme.Colors.Secondary)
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
            if (config.mode != ProxyMode.HOSTS_DOH) {
                SettingsDivider()
                Column(
                    Modifier.fillMaxWidth().padding(horizontal = Theme.Space.Large, vertical = Theme.Space.Medium),
                    verticalArrangement = Arrangement.spacedBy(Theme.Space.Small),
                ) {
                    AppText("代理分流范围", style = Theme.Type.Caption, color = Theme.Colors.Secondary)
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
        }

        when (config.mode) {
            ProxyMode.HOSTS_DOH -> {
                AppearanceSection("应用内 Hosts 与 DoH 加速（免 Root）") {
                    MoyingSwitch(
                        label = "启用加密 DoH 抗 DNS 污染",
                        subtitle = "优先经 AliDNS / DNSPod 加密解析，自动过滤假 IP（如 28.0.0.25）",
                        checked = dohDraft,
                        onCheckedChange = { checked ->
                            dohDraft = checked
                            if (config.enabled) {
                                manager.saveAndStartHosts(checked, customHostsDraft, hostsSubDraft, forceRefreshRemote = false)
                            } else {
                                manager.saveHostsDraft(checked, customHostsDraft, hostsSubDraft)
                            }
                        },
                    )
                    SettingsDivider()
                    Column(
                        Modifier.fillMaxWidth().padding(horizontal = Theme.Space.Large, vertical = Theme.Space.Medium),
                        verticalArrangement = Arrangement.spacedBy(Theme.Space.Small),
                    ) {
                        Row(
                            Modifier.fillMaxWidth(),
                            verticalAlignment = Alignment.CenterVertically,
                            horizontalArrangement = Arrangement.spacedBy(Theme.Space.Small),
                        ) {
                            AppText("远端 Hosts 订阅链接（可选）", style = Theme.Type.Label, modifier = Modifier.weight(1f))
                            PlayerChip(
                                text = "一键填入 GitHub520",
                                selected = hostsSubDraft.trim() == GITHUB520_HOSTS_URL,
                                onClick = {
                                    hostsSubDraft = GITHUB520_HOSTS_URL
                                    manager.saveAndStartHosts(dohDraft, customHostsDraft, GITHUB520_HOSTS_URL, forceRefreshRemote = true)
                                },
                                glass = true,
                            )
                        }
                        ProxyInputBox(
                            value = hostsSubDraft,
                            placeholder = "如 https://raw.hellogithub.com/hosts 或自定义片源优选 IP Hosts 地址",
                            singleLine = true,
                            onValueChange = { hostsSubDraft = it },
                        )
                        if (hostsUpdatedText.isNotBlank()) {
                            AppText(hostsUpdatedText, style = Theme.Type.Micro, color = Theme.Colors.Secondary)
                        }
                        Row(
                            Modifier.fillMaxWidth().padding(top = Theme.Space.XSmall),
                            verticalAlignment = Alignment.CenterVertically,
                            horizontalArrangement = Arrangement.spacedBy(Theme.Space.Small),
                        ) {
                            AppText("自定义 Hosts 规则（支持通配符 *.域名）", style = Theme.Type.Label, modifier = Modifier.weight(1f))
                            Box(
                                Modifier.heightIn(min = 40.dp)
                                    .clip(RoundedCornerShape(Theme.Radius.Pill))
                                    .hapticClickable {
                                        val pasted = clipboard.getText()?.text?.trim().orEmpty()
                                        if (pasted.isNotEmpty()) {
                                            customHostsDraft = if (customHostsDraft.isBlank()) pasted else "$customHostsDraft\n$pasted"
                                        }
                                    }
                                    .padding(horizontal = Theme.Space.Small),
                                contentAlignment = Alignment.Center,
                            ) {
                                AppText("粘贴", style = Theme.Type.Caption, color = Theme.Colors.Accent)
                            }
                        }
                        ProxyInputBox(
                            value = customHostsDraft,
                            placeholder = "每行一条「IP 域名」，例如：\n104.18.1.1 bfzyapi.com\n104.18.1.1 *.suoniapi.com",
                            singleLine = false,
                            onValueChange = { customHostsDraft = it },
                        )
                        Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(Theme.Space.Small)) {
                            ActionButton(
                                label = if (runtime.starting) "应用中…" else "保存并启用加速",
                                onClick = {
                                    manager.saveAndStartHosts(dohDraft, customHostsDraft, hostsSubDraft, forceRefreshRemote = true)
                                },
                                modifier = Modifier.weight(1f),
                                enabled = !runtime.starting,
                            )
                            if (runtime.running) {
                                ActionButton(
                                    label = "关闭",
                                    onClick = { manager.setEnabled(false) },
                                    modifier = Modifier.weight(0.42f),
                                    primary = false,
                                )
                            }
                        }
                        if (!runtime.errorText.isNullOrBlank()) {
                            AppText(runtime.errorText, style = Theme.Type.Caption, color = Theme.Colors.Danger)
                        }
                        AppText(
                            "仅作用于墨映内部（含片源检索、Media3 播放流、海报与更新），保留原始 TLS SNI，无需 Root 或 VPN；若遇 SNI 阻断站点，请切换到「内置 Clash」。",
                            style = Theme.Type.Micro,
                            color = Theme.Colors.Muted,
                        )
                    }
                }

                AppearanceSection("解析与连通性诊断") {
                    Column(
                        Modifier.fillMaxWidth().padding(horizontal = Theme.Space.Large, vertical = Theme.Space.Medium),
                        verticalArrangement = Arrangement.spacedBy(Theme.Space.Small),
                    ) {
                        Row(
                            Modifier.fillMaxWidth(),
                            verticalAlignment = Alignment.CenterVertically,
                            horizontalArrangement = Arrangement.spacedBy(Theme.Space.Small),
                        ) {
                            Box(Modifier.weight(1f)) {
                                ProxyInputBox(
                                    value = probeHostDraft,
                                    placeholder = "输入域名，如 bfzyapi.com 或 github.com",
                                    singleLine = true,
                                    onValueChange = { probeHostDraft = it },
                                )
                            }
                            ActionButton(
                                label = if (runtime.probingHost) "测速中…" else "验证解析",
                                onClick = { manager.probeHostsDomain(probeHostDraft) },
                                enabled = !runtime.probingHost && probeHostDraft.isNotBlank(),
                                primary = false,
                            )
                        }
                        runtime.probeResult?.let { probe ->
                            val ipLine = if (probe.ips.isEmpty()) "未解析到 IP" else probe.ips.take(3).joinToString("、")
                            val msLine = probe.tcpLatencyMs?.let { " · TCP 握手 ${it} ms" } ?: " · TCP 连接超时"
                            AppText(
                                "${probe.host} → [${probe.sourceLabel}] $ipLine$msLine",
                                style = Theme.Type.NumericCaption,
                                color = if (probe.tcpLatencyMs != null) Theme.Colors.Accent else Theme.Colors.Danger,
                            )
                        }
                    }
                }
            }

            ProxyMode.BUILTIN_CLASH -> {
                AppearanceSection("Clash 订阅与节点配置") {
                    Column(
                        Modifier.fillMaxWidth().padding(horizontal = Theme.Space.Large, vertical = Theme.Space.Medium),
                        verticalArrangement = Arrangement.spacedBy(Theme.Space.Small),
                    ) {
                        Row(
                            Modifier.fillMaxWidth(),
                            verticalAlignment = Alignment.CenterVertically,
                            horizontalArrangement = Arrangement.spacedBy(Theme.Space.Small),
                        ) {
                            AppText("订阅链接或节点链接", style = Theme.Type.Label, modifier = Modifier.weight(1f))
                            Box(
                                Modifier.heightIn(min = 40.dp)
                                    .clip(RoundedCornerShape(Theme.Radius.Pill))
                                    .hapticClickable {
                                        val pasted = clipboard.getText()?.text?.trim().orEmpty()
                                        if (pasted.isNotEmpty()) subDraft = pasted
                                    }
                                    .padding(horizontal = Theme.Space.Small),
                                contentAlignment = Alignment.Center,
                            ) {
                                AppText("粘贴剪贴板", style = Theme.Type.Caption, color = Theme.Colors.Accent)
                            }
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
                                "当前设备架构不包含内置 Clash 内核（需 arm64-v8a），请切换到「Hosts / DoH」或外部代理。",
                                style = Theme.Type.Caption,
                                color = Theme.Colors.Danger,
                            )
                        }
                        if (!runtime.errorText.isNullOrBlank()) {
                            AppText(runtime.errorText, style = Theme.Type.Caption, color = Theme.Colors.Danger)
                        }
                        AppText(
                            "墨映轻量内核 · 基于 FlClash，仅加速墨映，无需 VPN 权限。自动跳过 EasyTier、ZeroTier、Tailscale 和指定 gVisor 的节点。",
                            style = Theme.Type.Micro,
                            color = Theme.Colors.Muted,
                        )
                    }
                }
            }

            ProxyMode.EXTERNAL_HTTP, ProxyMode.EXTERNAL_SOCKS -> {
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
                                    manager.testExternalConnectivity(
                                        mode = config.mode,
                                        host = hostDraft,
                                        port = portDraft.toIntOrNull() ?: 7890,
                                    )
                                },
                                modifier = Modifier.weight(0.8f),
                                enabled = !runtime.testingLatency && hostDraft.isNotBlank() && (portDraft.toIntOrNull() ?: 0) in 1..65535,
                                primary = false,
                            )
                        }
                        if (!runtime.errorText.isNullOrBlank()) {
                            AppText(runtime.errorText, style = Theme.Type.Caption, color = Theme.Colors.Danger)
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
}

@Composable
private fun ProxyNodeControls(
    manager: ProxyAcceleratorManager, query: String, matchCount: Int, onQuery: (String) -> Unit,
) {
    val runtime = manager.runtime
    val total = runtime.nodes.count { !it.isGroup }
    AppearanceSection("加速节点（共 $total 个）") {
        Column(
            Modifier.fillMaxWidth().padding(horizontal = Theme.Space.Large, vertical = Theme.Space.Medium),
            verticalArrangement = Arrangement.spacedBy(Theme.Space.Small),
        ) {
            Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
                val current = if (runtime.activeNode == ClashConfigBuilder.AUTO_GROUP && runtime.resolvedAutoNode.isNotBlank()) {
                    "自动测速 → ${runtime.resolvedAutoNode}"
                } else runtime.activeNode.ifBlank { ClashConfigBuilder.AUTO_GROUP }
                AppText(
                    "当前：$current", style = Theme.Type.Caption, color = Theme.Colors.Accent,
                    maxLines = 2, modifier = Modifier.weight(1f),
                )
                ActionButton(
                    label = if (runtime.testingLatency) "停止测速" else "一键测速",
                    onClick = { if (runtime.testingLatency) manager.cancelNodeTest() else manager.testAllNodesLatency() },
                    enabled = !runtime.starting,
                    primary = false,
                )
            }
            runtime.latencyMessage?.let { AppText(it, style = Theme.Type.Caption, color = Theme.Colors.Secondary) }
            if (total > 12 || query.isNotEmpty()) {
                ProxyInputBox(query, "搜索节点名称或协议", singleLine = true, onValueChange = onQuery)
                if (query.isNotBlank()) {
                    Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
                        AppText(
                            if (matchCount == 0) "没有匹配的节点" else "匹配 $matchCount 个节点",
                            style = Theme.Type.Caption, modifier = Modifier.weight(1f),
                        )
                        ActionButton("清空", { onQuery("") }, primary = false)
                    }
                }
            }
        }
        ProxyNodeRows(manager, runtime.nodes.filter { it.isGroup })
    }
}

@Composable
private fun ProxyNodeRows(manager: ProxyAcceleratorManager, nodes: List<ProxyNodeInfo>) {
    val runtime = manager.runtime
    Column(
        Modifier.fillMaxWidth().padding(horizontal = Theme.Space.Large, vertical = Theme.Space.Small),
        verticalArrangement = Arrangement.spacedBy(Theme.Space.Small),
    ) {
        nodes.forEachIndexed { idx, node ->
            if (idx > 0) SettingsDivider()
            val selected = runtime.activeNode == node.name
            val delayText = when {
                node.isGroup && node.name == ClashConfigBuilder.AUTO_GROUP && runtime.resolvedAutoNode.isNotBlank() ->
                    runtime.resolvedAutoNode
                node.isGroup -> "策略组"
                node.probeFailure != null -> node.probeFailure.label
                node.delayMs == null && runtime.testingLatency -> "待测"
                node.delayMs == null && runtime.latencyMessage != null -> "未测速"
                node.delayMs == null -> node.type.ifBlank { "未测速" }
                else -> "${node.delayMs} ms"
            }
            val delayColor = when {
                node.isGroup -> Theme.Colors.Accent
                node.probeFailure != null -> Theme.Colors.Muted
                node.delayMs == null -> Theme.Colors.Secondary
                node.delayMs < 300 -> Theme.Colors.Success
                node.delayMs < 700 -> Theme.Colors.Warning
                else -> Theme.Colors.Danger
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
            .heightIn(min = if (singleLine) 42.dp else 80.dp)
            .clip(shape)
            .background(Theme.Glass.FieldFill)
            .border(Theme.Space.Hairline, Theme.Colors.Border, shape)
            .padding(horizontal = Theme.Space.Medium, vertical = Theme.Space.Small),
        contentAlignment = if (singleLine) Alignment.CenterStart else Alignment.TopStart,
    ) {
        if (value.isEmpty()) {
            AppText(placeholder, style = Theme.Type.Caption, color = Theme.Colors.Muted, maxLines = if (singleLine) 1 else 4)
        }
        BasicTextField(
            value = value,
            onValueChange = onValueChange,
            singleLine = singleLine,
            maxLines = if (singleLine) 1 else 6,
            textStyle = Theme.Type.Caption.copy(color = Theme.Colors.Text),
            cursorBrush = SolidColor(Theme.Colors.Accent),
            modifier = Modifier.fillMaxWidth(),
        )
    }
}
