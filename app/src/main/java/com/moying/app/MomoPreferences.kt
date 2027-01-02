package com.moying.app

import androidx.compose.foundation.layout.*
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.unit.dp

@Composable
internal fun MomoPreferences(
    store: AiKeyStore,
    onClearChat: (() -> Unit)? = null,
    onKeyChanged: (Boolean) -> Unit = {},
) {
    val appContext = LocalContext.current.applicationContext
    val persona = AiPersonaStore.rememberCurrent()
    val memorySnapshot = AiMemoryStore.rememberSnapshot()
    val pet = rememberMomoPetSettings()
    val aiName = persona.displayName
    var settings by remember { mutableStateOf(false) }
    var editingPersona by remember { mutableStateOf(false) }
    var viewingMemory by remember { mutableStateOf(false) }
    var confirm by remember { mutableStateOf(false) }
    var configured by remember(store) { mutableStateOf(store.configured) }

    if (settings) {
        AiKeyDialog(store, onChanged = {
            configured = store.configured
            onKeyChanged(configured)
            if (!configured) onClearChat?.invoke()
            settings = false
        }, onDismiss = { settings = false })
    }
    if (editingPersona) {
        AiPersonaDialog(
            initial = persona,
            onSave = {
                AiPersonaStore.save(appContext, it)
                editingPersona = false
            },
            onReset = {
                AiPersonaStore.reset(appContext)
                editingPersona = false
            },
            onDismiss = { editingPersona = false },
        )
    }
    if (viewingMemory) {
        AiMemoryDialog(
            aiName = aiName,
            snapshot = memorySnapshot,
            onToggleAuto = { AiMemoryStore.setAutoEnabled(appContext, it) },
            onAddManual = { cat, text -> AiMemoryStore.addManual(appContext, cat, text) },
            onDeleteItem = { AiMemoryStore.deleteItem(appContext, it) },
            onClearAll = {
                AiMemoryStore.clearAllMemories(appContext)
                onClearChat?.invoke()
            },
            onDismiss = { viewingMemory = false },
        )
    }

    Column(Modifier.fillMaxWidth().verticalScroll(rememberScrollState()).padding(12.dp),
        verticalArrangement = Arrangement.spacedBy(12.dp)) {
        AppearanceSection("观影搭子") {
            Row(
                Modifier.fillMaxWidth().padding(horizontal = Theme.Space.Large),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(Theme.Space.Medium),
            ) {
                MomoPixelAvatar(Modifier.size(44.dp), mood = if (pet.visible) MomoAvatarMood.WAVE else MomoAvatarMood.IDLE)
                Box(Modifier.weight(1f)) {
                    MoyingSwitch(
                        label = "像素少女桌宠",
                        subtitle = "轻点聊天，双击戳戳互动，拖到卡片顶边落脚，长按隐藏",
                        checked = pet.visible,
                        onCheckedChange = pet::show,
                        horizontalPadding = 0.dp,
                    )
                }
            }
            FilmDivider()
            MomoActionPreview()
            if (pet.visible) {
                FilmDivider()
                MoyingSwitch(
                    label = "自由玩耍",
                    subtitle = "感知点击、收藏、播放与时段作息，在栏位间跳来跳去、坐栏、扒边探头或深夜打盹。省电或减弱动态时暂停",
                    checked = pet.walk,
                    onCheckedChange = pet::setWalking,
                )
                if (pet.walk) {
                    FilmDivider()
                    Column(
                        Modifier.fillMaxWidth().padding(horizontal = Theme.Space.Large, vertical = Theme.Space.Medium),
                        verticalArrangement = Arrangement.spacedBy(Theme.Space.Small),
                    ) {
                        AppText("活跃度", style = Theme.Type.Label, color = Theme.Colors.Text)
                        MoyingSegmentedControl(
                            modifier = Modifier.heightIn(min = Theme.Size.Touch + 6.dp),
                            options = MomoActivityLevel.entries,
                            selected = pet.activityLevel,
                            labelOf = { it.label },
                            onSelect = pet::chooseActivityLevel,
                        )
                        AppText(
                            pet.activityLevel.subtitle,
                            style = Theme.Type.Caption,
                            color = Theme.Colors.Secondary,
                        )
                    }
                }
                FilmDivider()
                MoyingSwitch(
                    label = "桌宠微音效",
                    subtitle = "走媒体音量（适配蓝牙与有线耳机），起跳、落地、比心、戳戳、傲娇与惊喜均有专属音效（默认关闭）",
                    checked = pet.sfx,
                    onCheckedChange = { enabled ->
                        pet.enableSfx(enabled)
                        if (enabled) {
                            MomoSoundBank.warmUp(appContext)
                            MomoSoundBank.play(appContext, MomoSfx.EMOTE, enabled = true)
                        }
                    },
                )
                FilmDivider()
                MoyingSwitch(
                    label = "主动搭话",
                    subtitle = when {
                        !pet.allowHistory -> "已暂停，开启聊天里的「参考最近」后恢复"
                        !memorySnapshot.autoEnabled -> "已暂停，开启观影记忆后恢复"
                        else -> "根据最近观看聊剧情、推荐影片。间隔至少 20 分钟，每天最多 3 次"
                    },
                    checked = pet.talk,
                    onCheckedChange = pet::setTalking,
                )
                if (pet.talk) {
                    FilmDivider()
                    MoyingSwitch(
                        label = "DeepSeek 主动气泡",
                        subtitle = "开启后自动发送人设、近期片名与进度、候选影片和相关聊天记忆。每天最多 3 次，可能产生费用。未配置密钥时仅用本机内容",
                        checked = pet.cloud,
                        onCheckedChange = pet::useCloud,
                    )
                }
            }
            FilmDivider()
            SettingsNavigationRow("人设与称呼", "名字、语气与自定义提示词", aiName) { editingPersona = true }
            FilmDivider()
            SettingsNavigationRow("观影记忆", "查看、补充、删除或暂停记忆",
                if (memorySnapshot.autoEnabled) "${memorySnapshot.items.size} 条" else "已暂停") { viewingMemory = true }
            FilmDivider()
            SettingsNavigationRow("DeepSeek 密钥", "管理本机的 API 密钥",
                if (configured) "已配置" else "未配置") { settings = true }
        }
        MomoReplySizeSection()
        if (onClearChat != null) {
            AppearanceSection("本次对话") {
                SettingsNavigationRow(if (confirm) "确认清空当前对话" else "清空对话",
                    "不会删除观影历史和长期记忆", null) {
                    if (confirm) {
                        onClearChat()
                        confirm = false
                    } else confirm = true
                }
                if (confirm) SettingsNavigationRow("取消", "保留当前对话", null) { confirm = false }
            }
        }
        AppText("聊天时可单独关闭参考历史、联网搜索或附画面。发送前请留意输入框旁的选项。",
            Modifier.padding(horizontal = 8.dp), style = Theme.Type.Caption, color = Theme.Colors.Secondary)
    }
}
