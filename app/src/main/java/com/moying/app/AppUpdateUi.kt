package com.moying.app

import android.content.Context
import androidx.activity.compose.BackHandler
import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.animation.scaleIn
import androidx.compose.animation.scaleOut
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.safeDrawingPadding
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.BasicTextField
import androidx.compose.foundation.verticalScroll
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.Stable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.SolidColor
import androidx.compose.ui.graphics.drawOutline
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.unit.dp
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import java.io.File
import java.util.Locale

@Stable
class AppUpdateController(
    private val appContext: Context,
    private val scope: CoroutineScope,
    private val onToast: (String) -> Unit,
) {
    val currentVersionName: String
    val currentVersionCode: Long

    init {
        val (name, code) = AppUpdateManager.currentVersion(appContext)
        currentVersionName = name
        currentVersionCode = code
    }

    var checking by mutableStateOf(false)
        private set
    var statusText by mutableStateOf<String?>(null)
        private set
    var dialogRelease by mutableStateOf<AppReleaseInfo?>(null)
        private set
    var matchedMirrorPrefix by mutableStateOf("")
        private set
    var matchedRouteLabel by mutableStateOf("")
        private set
    var downloading by mutableStateOf(false)
        private set
    var downloadProgress by mutableStateOf<UpdateDownloadProgress?>(null)
        private set
    var downloadedApk by mutableStateOf<File?>(null)
        private set
    var errorText by mutableStateOf<String?>(null)
        private set
    var needsInstallPermissionHint by mutableStateOf(false)
        private set
    var autoCheckEnabled by mutableStateOf(AppUpdatePreferences.isAutoCheckEnabled(appContext))
        private set
    var mirrorPreset by mutableStateOf(AppUpdatePreferences.readMirrorPreset(appContext))
        private set
    var customMirrorPrefix by mutableStateOf(AppUpdatePreferences.readCustomMirror(appContext))
        private set
    var ignoredVersion by mutableStateOf(AppUpdatePreferences.readIgnoredVersion(appContext))
        private set

    fun mirrorStrategySummary(): String = when {
        customMirrorPrefix.isNotBlank() -> "自定义镜像"
        else -> mirrorPreset.label
    }

    fun clearIgnoredVersion() {
        AppUpdatePreferences.clearIgnoredVersion(appContext)
        ignoredVersion = ""
        statusText = "已清除忽略版本记录，将恢复提示新版本"
        onToast("已重置已忽略版本")
    }

    private var downloadJob: Job? = null
    private var lastAutoCheckAtMillis: Long = 0L

    fun setAutoCheck(enabled: Boolean) {
        autoCheckEnabled = enabled
        AppUpdatePreferences.setAutoCheckEnabled(appContext, enabled)
    }

    fun selectMirrorPreset(preset: UpdateMirrorPreset) {
        mirrorPreset = preset
        AppUpdatePreferences.writeMirrorPreset(appContext, preset)
        statusText = when (preset) {
            UpdateMirrorPreset.AUTO -> "已切换为自动竞速：起跑测速选最快节点，低速自动熔断切换"
            else -> "已设为优先使用${preset.label}（拥堵或失效仍自动切换备用节点）"
        }
    }

    fun saveCustomMirror(raw: String) {
        val trimmed = raw.trim()
        if (trimmed.isNotEmpty() && AppUpdateProtocol.normalizeMirrorPrefix(trimmed).isEmpty()) {
            statusText = "加速前缀须以 http:// 或 https:// 开头"
            return
        }
        AppUpdatePreferences.writeCustomMirror(appContext, trimmed)
        customMirrorPrefix = AppUpdatePreferences.readCustomMirror(appContext)
        statusText = if (customMirrorPrefix.isEmpty()) "已恢复使用内置国内加速节点" else "已保存自定义加速前缀"
    }

    fun checkOnStartup() {
        if (!autoCheckEnabled) return
        lastAutoCheckAtMillis = android.os.SystemClock.elapsedRealtime()
        checkNow(manual = false)
    }

    /** 应用从后台切回前台且距上次自动检测超过 10 分钟时静默复查一次，避免常驻后台漏掉新版本。 */
    fun checkOnForegroundResume() {
        if (!autoCheckEnabled || checking || downloading || dialogRelease != null) return
        val now = android.os.SystemClock.elapsedRealtime()
        if (lastAutoCheckAtMillis > 0L && now - lastAutoCheckAtMillis < 10L * 60_000L) return
        lastAutoCheckAtMillis = now
        checkNow(manual = false)
    }

    fun checkNow(manual: Boolean) {
        if (checking || downloading) return
        checking = true
        if (manual) statusText = "正在通过国内加速节点检查更新…"
        scope.launch {
            val outcome = withContext(Dispatchers.IO) {
                AppUpdateManager.checkForUpdate(appContext, manual = manual)
            }
            checking = false
            when (outcome) {
                is UpdateCheckOutcome.UpdateAvailable -> {
                    matchedMirrorPrefix = outcome.matchedMirrorPrefix
                    matchedRouteLabel = outcome.routeLabel
                    downloadedApk = null
                    downloadProgress = null
                    errorText = null
                    needsInstallPermissionHint = false
                    dialogRelease = outcome.info
                    statusText = "发现新版本 v${outcome.info.versionName}（${outcome.routeLabel}）"
                }
                is UpdateCheckOutcome.UpToDate -> {
                    if (manual) {
                        statusText = "当前已是最新版本 v${outcome.currentVersionName}"
                        onToast("当前已是最新版本")
                    }
                }
                is UpdateCheckOutcome.Failed -> {
                    if (manual) {
                        statusText = outcome.message
                        onToast("检查更新失败")
                    }
                }
            }
        }
    }

    fun startDownload() {
        val release = dialogRelease ?: return
        if (downloading) return
        downloading = true
        errorText = null
        needsInstallPermissionHint = false
        downloadedApk = null
        val initialRouteLabel = when {
            customMirrorPrefix.isNotBlank() -> "自定义加速镜像"
            mirrorPreset == UpdateMirrorPreset.AUTO -> "自动测速选路"
            else -> mirrorPreset.label
        }
        downloadProgress = UpdateDownloadProgress(0L, release.apkSize, 0L, initialRouteLabel)
        downloadJob = scope.launch {
            try {
                val apkFile = withContext(Dispatchers.IO) {
                    AppUpdateManager.downloadAndVerifyApk(
                        context = appContext,
                        info = release,
                        preferredMirrorPrefix = matchedMirrorPrefix,
                        onProgress = { progress ->
                            scope.launch(Dispatchers.Main.immediate) {
                                downloadProgress = progress
                            }
                        },
                    )
                }
                downloadedApk = apkFile
                downloading = false
                if (dialogRelease == null) dialogRelease = release
                statusText = "v${release.versionName} 已校验就绪"
                installReadyApk()
            } catch (cancelled: CancellationException) {
                downloading = false
                downloadProgress = null
                throw cancelled
            } catch (error: Exception) {
                downloading = false
                if (dialogRelease == null) dialogRelease = release
                errorText = error.message ?: "下载失败，可尝试通过浏览器打开下载"
            }
        }
    }

    fun cancelDownload() {
        downloadJob?.cancel()
        downloadJob = null
        downloading = false
        downloadProgress = null
        errorText = "已取消下载"
    }

    fun installReadyApk() {
        val apk = downloadedApk ?: return
        if (!apk.exists()) {
            downloadedApk = null
            errorText = "安装包缓存已失效，请重新下载"
            return
        }
        if (!AppUpdateManager.canRequestPackageInstalls(appContext)) {
            needsInstallPermissionHint = true
            AppUpdateManager.openUnknownSourcesSettings(appContext)
            onToast("请允许「安装未知应用」后返回点击立即安装")
            return
        }
        needsInstallPermissionHint = false
        runCatching { AppUpdateManager.launchApkInstall(appContext, apk) }
            .onFailure { err -> errorText = "无法拉起系统安装器：${err.message ?: "请通过浏览器下载安装"}" }
    }

    fun ignoreCurrentRelease() {
        val release = dialogRelease ?: return
        cancelDownload()
        AppUpdatePreferences.ignoreVersion(appContext, release.versionName)
        ignoredVersion = AppUpdatePreferences.readIgnoredVersion(appContext)
        dialogRelease = null
        statusText = "已忽略版本 v${release.versionName}"
        onToast("已忽略 v${release.versionName}")
    }

    fun openReleaseInBrowser() {
        val release = dialogRelease
        AppUpdateManager.openInBrowser(appContext, release?.htmlUrl ?: AppUpdateProtocol.GITHUB_RELEASES_URL)
    }

    fun dismissDialog() {
        val wasDownloading = downloading
        dialogRelease = null
        if (wasDownloading) {
            onToast("已转入后台下载，完成后自动提示安装")
        } else {
            errorText = null
            needsInstallPermissionHint = false
        }
    }
}

/** 设置页「存储与关于」的内置应用更新区：主列表保持简洁，加速镜像与自定义前缀折叠进「高级下载源」子页。 */
@Composable
internal fun AppUpdateSettingsSection(
    controller: AppUpdateController,
    onOpenAdvancedMirrors: (() -> Unit)? = null,
) {
    var inlineAdvancedExpanded by remember { mutableStateOf(false) }
    val versionSummary = if (controller.currentVersionCode > 0L) {
        "v${controller.currentVersionName} (${controller.currentVersionCode})"
    } else "v${controller.currentVersionName}"

    AppearanceSection("应用更新") {
        SettingsNavigationRow(
            title = if (controller.checking) "正在检查更新…" else "检查新版本",
            subtitle = "国内免梯子并发测速 + 低速自动切源续传，安装前强制 SHA-256 与签名校验",
            value = versionSummary,
            onClick = { controller.checkNow(manual = true) },
        )
        SettingsDivider()
        MoyingSwitch(
            label = "启动自动检查更新",
            subtitle = "每次启动与切回前台时静默复查新版本",
            checked = controller.autoCheckEnabled,
            onCheckedChange = controller::setAutoCheck,
        )
        SettingsDivider()
        SettingsNavigationRow(
            title = "高级下载源与镜像加速",
            subtitle = "选择首选国内加速节点或配置自定义镜像前缀",
            value = controller.mirrorStrategySummary(),
            onClick = {
                if (onOpenAdvancedMirrors != null) onOpenAdvancedMirrors()
                else inlineAdvancedExpanded = !inlineAdvancedExpanded
            },
        )
        if (controller.ignoredVersion.isNotBlank()) {
            SettingsDivider()
            SettingsNavigationRow(
                title = "重置已忽略版本",
                subtitle = "已忽略 v${controller.ignoredVersion}，点击后将恢复推送提醒",
                value = "恢复提示",
                onClick = controller::clearIgnoredVersion,
            )
        }
        if (onOpenAdvancedMirrors == null && inlineAdvancedExpanded) {
            SettingsDivider()
            UpdateMirrorsFormContent(controller)
        }
        if (!controller.statusText.isNullOrBlank()) {
            SettingsDivider()
            AppText(
                controller.statusText.orEmpty(),
                modifier = Modifier.padding(horizontal = Theme.Space.Large, vertical = Theme.Space.Small),
                style = Theme.Type.Caption,
                color = Theme.Colors.Accent,
            )
        }
    }
}

/** 独立「高级下载源」子页：集中配置更新加速节点预设与自定义镜像前缀。 */
@Composable
internal fun UpdateMirrorsSubpage(controller: AppUpdateController) {
    Column(
        Modifier.fillMaxWidth().verticalScroll(rememberScrollState()).padding(Theme.Space.Large),
        verticalArrangement = Arrangement.spacedBy(Theme.Space.Large),
    ) {
        AppearanceSection("下载加速策略") {
            UpdateMirrorsFormContent(controller)
        }
    }
}

@OptIn(ExperimentalLayoutApi::class)
@Composable
private fun UpdateMirrorsFormContent(controller: AppUpdateController) {
    var mirrorDraft by remember(controller.customMirrorPrefix) { mutableStateOf(controller.customMirrorPrefix) }
    Column(
        Modifier.fillMaxWidth().padding(horizontal = Theme.Space.Large, vertical = Theme.Space.Medium),
        verticalArrangement = Arrangement.spacedBy(Theme.Space.Small),
    ) {
        AppText("下载加速节点", style = Theme.Type.Caption, color = Theme.Colors.Secondary)
        FlowRow(
            horizontalArrangement = Arrangement.spacedBy(Theme.Space.XSmall),
            verticalArrangement = Arrangement.spacedBy(Theme.Space.XSmall),
        ) {
            UpdateMirrorPreset.entries.forEach { preset ->
                PlayerChip(
                    text = preset.label,
                    selected = controller.customMirrorPrefix.isBlank() && controller.mirrorPreset == preset,
                    onClick = { controller.selectMirrorPreset(preset) },
                    glass = true,
                )
            }
        }
        AppText(
            when {
                controller.customMirrorPrefix.isNotBlank() -> "当前优先使用下方自定义加速前缀"
                controller.mirrorPreset == UpdateMirrorPreset.AUTO -> "起跑并发测速自动挑选最快节点（优先香港），下载持续低于 120 KB/s 自动无缝续传切源"
                else -> "优先使用${controller.mirrorPreset.label}，遇拥堵低速或故障自动无缝切换其他备用节点"
            },
            style = Theme.Type.Micro,
            color = Theme.Colors.Muted,
        )
        AppText("自定义加速前缀（可选）", style = Theme.Type.Caption, color = Theme.Colors.Secondary)
        val mirrorShape = RoundedCornerShape(14.dp)
        Box(
            Modifier.fillMaxWidth()
                .heightIn(min = 44.dp)
                .clip(mirrorShape)
                .background(Theme.Glass.FieldFill)
                .border(Theme.Space.Hairline, Theme.Colors.Border, mirrorShape)
                .padding(horizontal = Theme.Space.Medium, vertical = Theme.Space.Small),
            contentAlignment = Alignment.CenterStart,
        ) {
            if (mirrorDraft.isEmpty()) {
                AppText(
                    "留空按上方策略自动加速（默认自动竞速，优先香港节点）",
                    style = Theme.Type.Caption,
                    color = Theme.Colors.Muted,
                    maxLines = 1,
                )
            }
            BasicTextField(
                value = mirrorDraft,
                onValueChange = { mirrorDraft = it },
                textStyle = Theme.Type.Caption.copy(color = Theme.Colors.Text),
                cursorBrush = SolidColor(Theme.Colors.Accent),
                singleLine = true,
                modifier = Modifier.fillMaxWidth().semantics { contentDescription = "自定义国内加速前缀" },
            )
        }
        Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(Theme.Space.Small)) {
            ActionButton("保存前缀", { controller.saveCustomMirror(mirrorDraft) }, Modifier.weight(1f), primary = false)
            if (controller.customMirrorPrefix.isNotEmpty() || mirrorDraft.isNotEmpty()) {
                ActionButton("恢复默认", {
                    mirrorDraft = ""
                    controller.saveCustomMirror("")
                }, Modifier.weight(1f), primary = false)
            }
        }
        if (!controller.statusText.isNullOrBlank()) {
            AppText(
                controller.statusText.orEmpty(),
                style = Theme.Type.Caption,
                color = Theme.Colors.Accent,
            )
        }
    }
}

/** 同窗液态玻璃新版本更新弹窗：实时进度条、路线提示、校验状态与一键拉起覆盖安装。 */
@Composable
internal fun AppUpdateDialogOverlay(
    controller: AppUpdateController,
    reducedMotion: Boolean,
    appearance: AppAppearanceState,
    modifier: Modifier = Modifier,
) {
    val release = controller.dialogRelease
    var displayedRelease by remember { mutableStateOf<AppReleaseInfo?>(null) }
    LaunchedEffect(release) { if (release != null) displayedRelease = release }
    BackHandler(enabled = release != null) { controller.dismissDialog() }
    AnimatedVisibility(
        visible = release != null && displayedRelease != null,
        modifier = modifier,
        enter = ColorOs17Motion.scrimEnter(reducedMotion),
        exit = ColorOs17Motion.scrimExit(reducedMotion),
    ) {
        val info = release ?: displayedRelease ?: return@AnimatedVisibility
        val scrimInteraction = remember { MutableInteractionSource() }
        val cardInteraction = remember { MutableInteractionSource() }
        val dialogWash = Theme.Colors.Surface.copy(alpha = if (Theme.isDark) 0.54f else 0.72f)
        Box(
            Modifier.fillMaxSize()
                .background(Theme.Appearance.PanelScrim)
                .clickable(interactionSource = scrimInteraction, indication = null) {
                    controller.dismissDialog()
                }
                .safeDrawingPadding()
                .padding(horizontal = Theme.Space.XLarge),
            contentAlignment = Alignment.Center,
        ) {
            CompositionLocalProvider(LocalGlassTuning provides appearance.glassTuningState(GlassArea.PANELS)) {
                AmbientGlassSurface(
                    Modifier.widthIn(max = 420.dp)
                        .fillMaxWidth()
                        .animateEnterExit(
                            enter = ColorOs17Motion.dialogCardEnter(reducedMotion),
                            exit = ColorOs17Motion.dialogCardExit(reducedMotion),
                        )
                        .clickable(interactionSource = cardInteraction, indication = null) {},
                    shape = RoundedCornerShape(Theme.Appearance.PanelRadius),
                    lightResponse = false,
                    style = CatalogGlassStyle.OSHIN_PANEL,
                    surfaceOverlay = { outline -> drawOutline(outline, dialogWash) },
                ) {
                    Column(
                        Modifier.padding(Theme.Space.XLarge),
                        verticalArrangement = Arrangement.spacedBy(Theme.Space.Medium),
                    ) {
                        Column(verticalArrangement = Arrangement.spacedBy(Theme.Space.Tiny)) {
                            AppText("发现新版本 v${info.versionName}", style = Theme.Type.Section)
                            val sizeLabel = if (info.apkSize > 0L) {
                                String.format(Locale.ROOT, "%.2f MB", info.apkSize / (1024f * 1024f))
                            } else "未知大小"
                            AppText(
                                "当前 v${controller.currentVersionName} → v${info.versionName} · $sizeLabel",
                                style = Theme.Type.Caption,
                                color = Theme.Colors.Accent,
                            )
                        }
                        if (info.notes.isNotBlank()) {
                            Box(
                                Modifier.fillMaxWidth()
                                    .heightIn(max = 200.dp)
                                    .clip(RoundedCornerShape(14.dp))
                                    .background(Theme.Glass.FieldFill.copy(alpha = 0.55f))
                                    .verticalScroll(rememberScrollState())
                                    .padding(Theme.Space.Medium),
                            ) {
                                AppText(
                                    info.notes,
                                    style = Theme.Type.Caption,
                                    color = Theme.Colors.Secondary,
                                )
                            }
                        }

                        val progress = controller.downloadProgress
                        if (controller.downloading && progress != null) {
                            Column(verticalArrangement = Arrangement.spacedBy(Theme.Space.XSmall)) {
                                Row(
                                    Modifier.fillMaxWidth(),
                                    horizontalArrangement = Arrangement.SpaceBetween,
                                    verticalAlignment = Alignment.CenterVertically,
                                ) {
                                    AppText(
                                        "正在通过 ${progress.routeLabel} 下载…",
                                        style = Theme.Type.Caption,
                                        color = Theme.Colors.Text,
                                    )
                                    val pct = (progress.fraction * 100f).toInt().coerceIn(0, 100)
                                    val speedLabel = if (progress.bytesPerSecond > 0L) " · ${formatSpeed(progress.bytesPerSecond)}" else ""
                                    AppText("$pct%$speedLabel", style = Theme.Type.NumericMicro, color = Theme.Colors.Accent)
                                }
                                Box(
                                    Modifier.fillMaxWidth()
                                        .height(6.dp)
                                        .clip(RoundedCornerShape(Theme.Radius.Pill))
                                        .background(Theme.Colors.Border.copy(alpha = 0.45f)),
                                ) {
                                    Box(
                                        Modifier.fillMaxWidth(progress.fraction.coerceIn(0.02f, 1f))
                                            .fillMaxHeight()
                                            .background(Theme.Colors.Accent),
                                    )
                                }
                            }
                        } else if (controller.downloadedApk != null) {
                            AppText(
                                if (controller.needsInstallPermissionHint) {
                                    "已通过 SHA-256 与签名校验。请在系统页面允许「安装未知应用」后点击下方立即安装。"
                                } else {
                                    "安装包已通过 SHA-256 与签名证书双重校验，可安全覆盖升级（保留片源与观看记录）。"
                                },
                                style = Theme.Type.Caption,
                                color = Theme.Colors.Accent,
                            )
                        }

                        if (!controller.errorText.isNullOrBlank()) {
                            AppText(
                                controller.errorText.orEmpty(),
                                style = Theme.Type.Caption,
                                color = Theme.Colors.Danger,
                            )
                        }

                        when {
                            controller.downloading -> {
                                Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(Theme.Space.Small)) {
                                    ActionButton("后台下载", controller::dismissDialog, Modifier.weight(1f), primary = false)
                                    ActionButton("取消下载", controller::cancelDownload, Modifier.weight(1f), primary = false)
                                }
                            }
                            controller.downloadedApk != null -> {
                                Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(Theme.Space.Small)) {
                                    ActionButton("稍后", controller::dismissDialog, Modifier.weight(1f), primary = false)
                                    ActionButton(
                                        if (controller.needsInstallPermissionHint) "去开启 / 立即安装" else "立即安装",
                                        controller::installReadyApk,
                                        Modifier.weight(1.4f),
                                    )
                                }
                            }
                            else -> {
                                ActionButton(
                                    if (controller.errorText != null) "重试加速下载" else "立即更新",
                                    controller::startDownload,
                                    Modifier.fillMaxWidth(),
                                )
                                Row(
                                    Modifier.fillMaxWidth(),
                                    horizontalArrangement = Arrangement.SpaceEvenly,
                                    verticalAlignment = Alignment.CenterVertically,
                                ) {
                                    UpdateSecondaryAction("忽略此版", controller::ignoreCurrentRelease)
                                    UpdateSecondaryAction("浏览器下载", controller::openReleaseInBrowser)
                                    UpdateSecondaryAction("稍后", controller::dismissDialog)
                                }
                            }
                        }
                    }
                }
            }
        }
    }
}

@Composable
private fun UpdateSecondaryAction(label: String, onClick: () -> Unit) {
    Box(
        Modifier.heightIn(min = 42.dp)
            .clip(RoundedCornerShape(Theme.Radius.Pill))
            .hapticClickable(onClick = onClick)
            .padding(horizontal = Theme.Space.Medium),
        contentAlignment = Alignment.Center,
    ) {
        AppText(label, style = Theme.Type.Caption, color = Theme.Colors.Secondary, maxLines = 1)
    }
}
