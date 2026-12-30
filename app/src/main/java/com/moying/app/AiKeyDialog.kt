package com.moying.app

import android.content.Intent
import android.net.Uri
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.BasicTextField
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.foundation.verticalScroll
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.SolidColor
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.text.input.PasswordVisualTransformation
import androidx.compose.ui.unit.dp
import androidx.compose.ui.window.Dialog
import androidx.compose.ui.window.DialogProperties
import androidx.compose.ui.window.SecureFlagPolicy
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

@Composable
internal fun AiKeyDialog(store: AiKeyStore, onChanged: () -> Unit, onDismiss: () -> Unit) {
    val context = LocalContext.current
    val scope = rememberCoroutineScope()
    val aiName = AiPersonaStore.rememberCurrent().displayName
    var text by remember { mutableStateOf("") }
    var saving by remember { mutableStateOf(false) }
    var error by remember { mutableStateOf<String?>(null) }
    var removing by remember { mutableStateOf(false) }
    val configured = store.configured
    fun update(remove: Boolean) {
        if (saving) return
        val value = text.trim()
        if (!remove && !validAiKey(value)) {
            error = "请输入以 sk- 开头的完整 API Key。"
            return
        }
        saving = true
        scope.launch {
            try {
                withContext(Dispatchers.IO) {
                    if (remove) store.remove() else store.save(value)
                }
                text = ""
                onChanged()
            } catch (e: CancellationException) {
                throw e
            } catch (_: Exception) {
                error = "本机密钥存储不可用，请稍后重试。"
            } finally { saving = false }
        }
    }
    ColorOs17Dialog(
        onDismissRequest = onDismiss,
        properties = DialogProperties(securePolicy = SecureFlagPolicy.SecureOn),
        onInterceptDismiss = { animateDismiss -> if (!saving) animateDismiss() },
    ) { animateDismiss ->
        Column(
            Modifier.fillMaxWidth().background(Theme.Colors.Background, RoundedCornerShape(24.dp))
                .verticalScroll(rememberScrollState()).padding(20.dp),
            verticalArrangement = Arrangement.spacedBy(12.dp),
        ) {
            AppText("唤醒$aiName · 连接 DeepSeek", style = Theme.Type.Section)
            AppText("使用自己的 API Key，按开放平台用量计费。密钥只在本机加密保存，换机需重新填写。",
                style = Theme.Type.Caption, color = Theme.Colors.Secondary)
            BasicTextField(
                value = text,
                onValueChange = { if (it.length <= 300) text = it.trim(); error = null; removing = false },
                enabled = !saving, singleLine = true,
                modifier = Modifier.fillMaxWidth().background(Theme.Glass.FieldFill, RoundedCornerShape(14.dp))
                    .padding(14.dp).semantics { contentDescription = "DeepSeek API Key" },
                textStyle = Theme.Type.Body.copy(color = Theme.Colors.Text),
                keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Password, autoCorrectEnabled = false),
                visualTransformation = PasswordVisualTransformation(),
                cursorBrush = SolidColor(Theme.Colors.Accent),
                decorationBox = { inner ->
                    Box {
                        if (text.isEmpty()) AppText(if (configured) "已保存，粘贴新密钥可替换" else "粘贴 API Key（sk-…）",
                            color = Theme.Colors.Secondary, maxLines = 1)
                        inner()
                    }
                },
            )
            error?.let { AppText(it, color = Theme.Colors.Danger, style = Theme.Type.Caption) }
            Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
                AppText("前往开放平台获取", Modifier.hapticClickable(enabled = !saving) {
                    runCatching {
                        context.startActivity(Intent(Intent.ACTION_VIEW, Uri.parse("https://platform.deepseek.com/api_keys")))
                    }.onFailure { error = "请在浏览器打开 platform.deepseek.com" }
                }.padding(vertical = 10.dp), style = Theme.Type.Label, color = Theme.Colors.Accent)
                Spacer(Modifier.weight(1f))
                if (configured) AppText(if (removing) "确认移除" else "移除密钥",
                    Modifier.hapticClickable(enabled = !saving) {
                        if (removing) update(true) else removing = true
                    }.padding(vertical = 10.dp), style = Theme.Type.Label, color = Theme.Colors.Danger)
            }
            AppText("仅在点击发送时，请求才会发往 DeepSeek。会附上最近几轮对话，以及你选择的观影记录或当前剧集、进度、字幕和可选画面。回答由 AI 生成，可能有误或含剧透。",
                style = Theme.Type.Caption, color = Theme.Colors.Secondary)
            Row(horizontalArrangement = Arrangement.spacedBy(10.dp)) {
                ActionButton("取消", animateDismiss, Modifier.weight(1f), primary = false, enabled = !saving)
                ActionButton(if (saving) "处理中" else "保存", { update(false) }, Modifier.weight(1f),
                    enabled = !saving && text.isNotBlank())
            }
        }
    }
}
