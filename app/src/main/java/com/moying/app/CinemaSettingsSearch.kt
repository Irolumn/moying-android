package com.moying.app

import androidx.compose.foundation.background
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.BasicTextField
import androidx.compose.foundation.verticalScroll
import androidx.compose.runtime.*
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.focus.focusRequester
import androidx.compose.ui.graphics.SolidColor
import androidx.compose.ui.platform.LocalFocusManager
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.unit.dp

internal val LocalSettingsGroup = compositionLocalOf<String?> { null }
internal val advancedSettingGroups = setOf("解码与内核", "离线下载并发", "在线播放预缓", "片头跳过偏好")

internal data class CinemaSetting(
    val title: String,
    val keywords: String,
    val tab: SettingsTab,
    val page: SettingsSubpage? = null,
)

private val settingIndex = buildList {
    fun addEntry(tab: SettingsTab, title: String, tags: String, page: SettingsSubpage? = null) {
        add(CinemaSetting(title, tags, tab, page))
    }
    with(SettingsTab.APPEARANCE) {
        addEntry(this, "墨墨与隐私", "AI 人设 记忆 密钥 DeepSeek API 观影搭子 像素桌宠 像素少女 二次元 悬浮 宠物 动作预览 比心 好奇 歪头 伸懒腰 自由散步 自由玩耍 活泼好动 自然悠闲 活跃度 跳栏 趴边 打盹 傲娇 像素微音效 桌宠微音效 音效 耳机 主动搭话 聊天 DeepSeek 主动气泡 推荐影片 回复字号 字体大小 大字", SettingsSubpage.MOMO)
        addEntry(this, "主题套装", "皮肤 光影 经典 颜色 配色 " + AppStylePack.entries.joinToString(" ") { it.label }, SettingsSubpage.STYLE_PACKS)
        addEntry(this, "显示模式", "深色 浅色 跟随系统 夜间 暗色")
        addEntry(this, "个性化定制", "首页 轮播 海报 推荐 大图")
        addEntry(this, "背景与壁纸", "相册 自定义 图片", SettingsSubpage.BACKGROUND)
        addEntry(this, "滑块与图标", "进度条 样式 皮肤", SettingsSubpage.SKIN)
        addEntry(this, "液态玻璃", "透明 模糊 底栏 折射 预设", SettingsSubpage.GLASS)
    }
    with(SettingsTab.PLAYBACK) {
        addEntry(this, "播放行为", "自动换源 切集 下一集 连播 追剧 收藏 更新通知 画中画 小窗")
        addEntry(this, "片头跳过偏好", "自动识别 跳过片头")
        addEntry(this, "智能推荐偏好", "清空 不感兴趣")
        addEntry(this, "手势操控", "长按 亮度 音量 倍速 快进")
        addEntry(this, "解码与内核", "播放器 硬解 软解 Media3")
    }
    with(SettingsTab.SOURCES_NETWORK) {
        addEntry(this, "片源管理", "线路 接口 订阅 导入")
        addEntry(this, "网络加速", "代理 节点 Proxy", SettingsSubpage.PROXY)
        addEntry(this, "在线播放预缓", "缓冲 缓存 预加载")
        addEntry(this, "离线下载并发", "同时下载 任务数")
    }
    with(SettingsTab.STORAGE_ABOUT) {
        addEntry(this, "存储与缓存", "清理 空间 上限")
        addEntry(this, "数据备份与迁移", "导入 导出 还原 恢复 换机 JSON")
        addEntry(this, "应用更新", "检查更新 升级 新版")
        addEntry(this, "高级下载源", "更新 镜像 加速", SettingsSubpage.UPDATE_MIRRORS)
        addEntry(this, "关于墨映", "版本 签名 真伪")
    }
}

internal fun matchCinemaSettings(query: String, updates: Boolean) = settingIndex.filter { entry ->
    (updates || (entry.page != SettingsSubpage.UPDATE_MIRRORS && entry.title != "应用更新")) &&
        query.trim().split(' ').all { word ->
            "${entry.tab.label} ${entry.title} ${entry.keywords}".contains(word, ignoreCase = true)
        }
}

@Composable
internal fun CinemaSettingsSearch(updates: Boolean, open: (CinemaSetting) -> Unit) {
    var query by rememberSaveable { mutableStateOf("") }
    val focus = remember { FocusRequester() }
    val manager = LocalFocusManager.current
    val results = remember(query, updates) { matchCinemaSettings(query, updates) }
    LaunchedEffect(Unit) { focus.requestFocus() }
    Column(Modifier.fillMaxWidth().padding(horizontal = 16.dp, vertical = 8.dp)) {
        Row(Modifier.fillMaxWidth().heightIn(min = Theme.Size.Touch)
            .background(Theme.Glass.FieldFill, RoundedCornerShape(Theme.Radius.Pill)).padding(start = 16.dp),
            verticalAlignment = Alignment.CenterVertically) {
            AppIcon(Theme.IconPaths.Search, Modifier.size(20.dp), tint = Theme.Colors.Secondary)
            BasicTextField(query, { query = it.take(48) },
                Modifier.weight(1f).focusRequester(focus).semantics { contentDescription = "搜索设置" }.padding(12.dp),
                singleLine = true, cursorBrush = SolidColor(Theme.Colors.Accent),
                textStyle = Theme.Type.Body.copy(color = Theme.Colors.Text),
                decorationBox = { inner ->
                    Box {
                        if (query.isEmpty()) AppText("试试「记忆」「换源」「备份」", style = Theme.Type.Body, color = Theme.Colors.Secondary)
                        inner()
                    }
                })
            if (query.isNotEmpty()) IconAction("清空", Theme.IconPaths.Close, { query = "" }, jelly = false)
        }
        key(query) {
            Column(Modifier.fillMaxWidth().verticalScroll(rememberScrollState())) {
                if (results.isEmpty()) AppText("没有找到相关设置，试试更短的关键词。", Modifier.padding(16.dp))
                results.forEach {
                    SettingsNavigationRow(it.title, it.keywords, it.tab.label) {
                        manager.clearFocus()
                        open(it)
                    }
                }
            }
        }
    }
}
