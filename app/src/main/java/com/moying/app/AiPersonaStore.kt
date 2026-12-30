/*
 * User-editable AI companion persona (name + custom personality/style) for Moying.
 * Stored locally in dedicated preferences separate from the encrypted DeepSeek API key.
 */
package com.moying.app

import android.content.Context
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
import androidx.compose.ui.graphics.SolidColor
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.role
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.unit.dp
import androidx.compose.ui.window.Dialog
import androidx.compose.ui.window.DialogProperties

internal const val AI_DEFAULT_NAME = "墨墨"
internal const val AI_PERSONA_PREFS = "moying-ai-persona"
internal const val AI_PERSONA_NAME_MAX = 12
internal const val AI_PERSONA_PROMPT_MAX = 400

internal data class AiPersonaProfile(
    val name: String = AI_DEFAULT_NAME,
    val customPrompt: String = "",
) {
    val displayName: String get() = name.trim().ifBlank { AI_DEFAULT_NAME }.take(AI_PERSONA_NAME_MAX)
    val isCustomized: Boolean get() = displayName != AI_DEFAULT_NAME || customPrompt.isNotBlank()
}

internal data class AiPersonaPreset(
    val label: String,
    val name: String,
    val prompt: String,
)

internal val AI_PERSONA_PRESETS = listOf(
    AiPersonaPreset(
        label = "默认墨墨",
        name = AI_DEFAULT_NAME,
        prompt = "",
    ),
    AiPersonaPreset(
        label = "犀利毒舌",
        name = AI_DEFAULT_NAME,
        prompt = "你说话犀利毒舌但眼光极准，敢把烂剧情、降智桥段和演技短板一针见血挑出来吐槽，但遇到真正牛的调度、台词和表演也会毫不吝啬地真心夸爆，金句频出、幽默不刻薄。",
    ),
    AiPersonaPreset(
        label = "温柔共情",
        name = AI_DEFAULT_NAME,
        prompt = "你语气松弛温柔、极其细腻共情，擅长读懂角色的委屈、克制与微妙情感暗涌，像深夜盖着同一条毯子陪朋友窝着追剧的贴心知己，娓娓道来、治愈暖心。",
    ),
    AiPersonaPreset(
        label = "硬核考据",
        name = AI_DEFAULT_NAME,
        prompt = "你是硬核电影学院派发烧友，聊片时重点拆解视听语言、构图运镜、打光色彩、剪辑节奏、导演作者风格、类型片谱系与幕后冷知识，专业扎实但说人话、不掉书袋。",
    ),
)

internal fun sanitizeAiPersonaProfile(rawName: String, rawPrompt: String): AiPersonaProfile {
    val cleanName = rawName
        .replace(Regex("""[\r\n\t]+"""), " ")
        .trim()
        .take(AI_PERSONA_NAME_MAX)
        .ifBlank { AI_DEFAULT_NAME }
    val cleanPrompt = rawPrompt
        .replace(Regex("""[\r\n]+"""), " ")
        .replace(Regex("""\s{2,}"""), " ")
        .trim()
        .take(AI_PERSONA_PROMPT_MAX)
    return AiPersonaProfile(name = cleanName, customPrompt = cleanPrompt)
}

internal object AiPersonaStore {
    private var revision by mutableIntStateOf(0)

    fun read(context: Context): AiPersonaProfile {
        val prefs = context.applicationContext.getSharedPreferences(AI_PERSONA_PREFS, Context.MODE_PRIVATE)
        val name = prefs.getString("name", AI_DEFAULT_NAME).orEmpty()
        val prompt = prefs.getString("prompt", "").orEmpty()
        return sanitizeAiPersonaProfile(name, prompt)
    }

    fun save(context: Context, profile: AiPersonaProfile): AiPersonaProfile {
        val clean = sanitizeAiPersonaProfile(profile.name, profile.customPrompt)
        val prefs = context.applicationContext.getSharedPreferences(AI_PERSONA_PREFS, Context.MODE_PRIVATE)
        prefs.edit()
            .putString("name", clean.displayName)
            .putString("prompt", clean.customPrompt)
            .apply()
        revision++
        return clean
    }

    fun reset(context: Context): AiPersonaProfile =
        save(context, AiPersonaProfile(AI_DEFAULT_NAME, ""))

    @Composable
    fun rememberCurrent(): AiPersonaProfile {
        val context = LocalContext.current.applicationContext
        val currentRevision = revision
        return remember(context, currentRevision) { read(context) }
    }
}

@Composable
internal fun AiPersonaDialog(
    initial: AiPersonaProfile,
    onSave: (AiPersonaProfile) -> Unit,
    onReset: () -> Unit,
    onDismiss: () -> Unit,
) {
    var name by remember(initial) { mutableStateOf(initial.displayName) }
    var prompt by remember(initial) { mutableStateOf(initial.customPrompt) }
    val fieldShape = RoundedCornerShape(14.dp)

    Dialog(
        onDismissRequest = onDismiss,
        properties = DialogProperties(usePlatformDefaultWidth = false),
    ) {
        Column(
            Modifier
                .fillMaxWidth()
                .padding(horizontal = 20.dp)
                .widthIn(max = 460.dp)
                .imePadding()
                .clip(RoundedCornerShape(24.dp))
                .background(Theme.Colors.Background)
                .border(Theme.Space.Hairline, Theme.Colors.Border, RoundedCornerShape(24.dp))
                .verticalScroll(rememberScrollState())
                .padding(20.dp),
            verticalArrangement = Arrangement.spacedBy(12.dp),
        ) {
            Row(
                Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.SpaceBetween,
                verticalAlignment = Alignment.CenterVertically,
            ) {
                AppText("编辑观影搭子人设", style = Theme.Type.Section)
                if (name.trim() != AI_DEFAULT_NAME || prompt.isNotBlank()) {
                    AppText(
                        "恢复默认",
                        Modifier
                            .clip(RoundedCornerShape(Theme.Radius.Pill))
                            .hapticClickable {
                                name = AI_DEFAULT_NAME
                                prompt = ""
                                onReset()
                            }
                            .padding(horizontal = 8.dp, vertical = 6.dp),
                        style = Theme.Type.Caption,
                        color = Theme.Colors.Accent,
                    )
                }
            }
            AppText(
                "可自由改名并定义性格、口吻与聊片偏好；保存后「问墨墨」和「墨墨聊片」立即生效。",
                style = Theme.Type.Caption,
                color = Theme.Colors.Secondary,
            )

            // 1. 昵称
            Column(verticalArrangement = Arrangement.spacedBy(6.dp)) {
                AppText("昵称", style = Theme.Type.Label, color = Theme.Colors.Secondary)
                BasicTextField(
                    value = name,
                    onValueChange = { if (it.length <= AI_PERSONA_NAME_MAX) name = it.replace("\n", "") },
                    singleLine = true,
                    modifier = Modifier
                        .fillMaxWidth()
                        .background(Theme.Glass.FieldFill, fieldShape)
                        .border(Theme.Space.Hairline, Theme.Colors.Border.copy(alpha = 0.6f), fieldShape)
                        .padding(horizontal = 14.dp, vertical = 12.dp)
                        .semantics { contentDescription = "AI 观影搭子昵称" },
                    textStyle = Theme.Type.Body.copy(color = Theme.Colors.Text),
                    cursorBrush = SolidColor(Theme.Colors.Accent),
                    decorationBox = { inner ->
                        Box {
                            if (name.isEmpty()) AppText(AI_DEFAULT_NAME, color = Theme.Colors.Secondary, maxLines = 1)
                            inner()
                        }
                    },
                )
            }

            // 2. 快捷风格模板
            Column(verticalArrangement = Arrangement.spacedBy(6.dp)) {
                AppText("一键风格模板（填入后可继续微调）", style = Theme.Type.Label, color = Theme.Colors.Secondary)
                Row(
                    Modifier.fillMaxWidth().horizontalScroll(rememberScrollState()),
                    horizontalArrangement = Arrangement.spacedBy(8.dp),
                ) {
                    AI_PERSONA_PRESETS.forEach { preset ->
                        val active = prompt.trim() == preset.prompt &&
                            (preset.prompt.isNotEmpty() || name.trim().ifBlank { AI_DEFAULT_NAME } == preset.name)
                        val pill = RoundedCornerShape(Theme.Radius.Pill)
                        val tint = if (active) Theme.Colors.Accent else Theme.Colors.Secondary
                        Box(
                            Modifier
                                .heightIn(min = 36.dp)
                                .clip(pill)
                                .background(if (active) tint.copy(alpha = 0.12f) else Theme.Glass.FieldFill)
                                .border(Theme.Space.Hairline, tint.copy(alpha = if (active) 0.40f else 0.20f), pill)
                                .hapticClickable {
                                    if (name.isBlank()) name = preset.name
                                    prompt = preset.prompt
                                }
                                .semantics { role = Role.Button }
                                .padding(horizontal = 12.dp, vertical = 6.dp),
                            contentAlignment = Alignment.Center,
                        ) {
                            AppText(preset.label, style = Theme.Type.Caption, color = tint, maxLines = 1)
                        }
                    }
                }
            }

            // 3. 性格与说话风格
            Column(verticalArrangement = Arrangement.spacedBy(6.dp)) {
                Row(
                    Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.SpaceBetween,
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    AppText("性格与说话风格", style = Theme.Type.Label, color = Theme.Colors.Secondary)
                    AppText(
                        "${prompt.length}/$AI_PERSONA_PROMPT_MAX",
                        style = Theme.Type.NumericMicro,
                        color = Theme.Colors.Muted,
                    )
                }
                BasicTextField(
                    value = prompt,
                    onValueChange = { if (it.length <= AI_PERSONA_PROMPT_MAX) prompt = it },
                    modifier = Modifier
                        .fillMaxWidth()
                        .heightIn(min = 112.dp, max = 188.dp)
                        .background(Theme.Glass.FieldFill, fieldShape)
                        .border(Theme.Space.Hairline, Theme.Colors.Border.copy(alpha = 0.6f), fieldShape)
                        .padding(14.dp)
                        .semantics { contentDescription = "自定义性格与说话风格" },
                    textStyle = Theme.Type.Body.copy(color = Theme.Colors.Text),
                    cursorBrush = SolidColor(Theme.Colors.Accent),
                    decorationBox = { inner ->
                        Box {
                            if (prompt.isEmpty()) {
                                AppText(
                                    "留空使用默认墨墨（爱拉片、懂电影、机灵风趣的毒舌暖心影迷搭子）。\n你也可以自由写，比如：用东北话吐槽、多聊导演运镜、像二次元老粉一样接梗…",
                                    style = Theme.Type.Caption,
                                    color = Theme.Colors.Secondary,
                                )
                            }
                            inner()
                        }
                    },
                )
            }

            Row(horizontalArrangement = Arrangement.spacedBy(10.dp)) {
                ActionButton("取消", onDismiss, Modifier.weight(1f), primary = false)
                ActionButton("保存人设", {
                    onSave(sanitizeAiPersonaProfile(name, prompt))
                }, Modifier.weight(1f))
            }
        }
    }
}
