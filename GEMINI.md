# 墨映 Android 项目索引

| 内容 | 位置 |
| --- | --- |
| 项目介绍与安装说明 | [README.md](README.md) |
| **开发交接文档（每次改动必读必更）** | [HANDOFF.md](HANDOFF.md)（每次修改代码后必须在此记录改动详情与注意事项，便于跨工具交接） |
| Kotlin 源码与应用入口 | [源码目录](app/src/main/java/com/moying/app) · [MainActivity.kt](app/src/main/java/com/moying/app/MainActivity.kt) · [全局浮层](app/src/main/java/com/moying/app/AppShellOverlays.kt) |
| 页面与播放界面 | [首页](app/src/main/java/com/moying/app/HomeScreen.kt) · [搜索](app/src/main/java/com/moying/app/SearchPanel.kt) · [播放主舞台](app/src/main/java/com/moying/app/PlayerScreen.kt) · [舞台浮层](app/src/main/java/com/moying/app/PlayerStageOverlays.kt) · [抽屉面板](app/src/main/java/com/moying/app/PlayerOverlayPanels.kt) · [播放控件](app/src/main/java/com/moying/app/PlayerControls.kt) · [播放详情](app/src/main/java/com/moying/app/PlayerDetailSection.kt) · [观看历史](app/src/main/java/com/moying/app/HistoryScreen.kt) |
| 片源、字幕、投屏与备份 | [片源导入](app/src/main/java/com/moying/app/SourceImport.kt) · [订阅解码](app/src/main/java/com/moying/app/TvBoxConfigNormalizer.kt) · [XBPQ 规则引擎](app/src/main/java/com/moying/app/XbpqRuleEngine.kt) · [WebView 嗅探](app/src/main/java/com/moying/app/WebViewMediaSniffer.kt) · [片库数据](app/src/main/java/com/moying/app/TvBoxMovieRepository.kt) · [播放会话](app/src/main/java/com/moying/app/PlaybackSession.kt) · [字幕与音轨](app/src/main/java/com/moying/app/SubtitleEngine.kt) · [DLNA 投屏](app/src/main/java/com/moying/app/DlnaCastEngine.kt) · [投屏局域网代理](app/src/main/java/com/moying/app/DlnaLocalMediaServer.kt) · [离线缓存](app/src/main/java/com/moying/app/OfflineCacheManager.kt) · [备份与恢复](app/src/main/java/com/moying/app/AppBackupManager.kt) · [内置更新](app/src/main/java/com/moying/app/AppUpdateManager.kt) |
| 设置与外观面板 | [设置主框架](app/src/main/java/com/moying/app/AppearancePanel.kt) · [设置子页](app/src/main/java/com/moying/app/AppearanceSubpages.kt) · [设置控件](app/src/main/java/com/moying/app/AppearanceControls.kt) · [玻璃设置](app/src/main/java/com/moying/app/GlassSettingsPanel.kt) |
| 液态玻璃与动效 | [页面取样](app/src/main/java/com/moying/app/PageBackdrop.kt) · [底栏玻璃](app/src/main/java/com/moying/app/NavLiquidGlass.kt) · [悬链面拉丝](app/src/main/java/com/moying/app/LiquidMorphGlass.kt) · [倾斜光源](app/src/main/java/com/moying/app/GlassLight.kt) · [阻尼果冻](app/src/main/java/com/moying/app/GlassTouchInteraction.kt) |
| 资源与界面截图 | [Android 资源](app/src/main/res) · [应用资源文件](app/src/main/assets) · [界面截图](docs/screenshots) |
| 测试代码 | [JVM 单元测试](app/src/test/java/com/moying/app) · [Android 设备测试](app/src/androidTest/java/com/moying/app) |
| 构建与发布脚本 | [Windows 构建脚本](build-debug.ps1) · [自动化发布脚本](scripts/release.ps1) · [应用 Gradle 配置](app/build.gradle.kts) |
| 设计宪法与发布约定 | [DESIGN.md](DESIGN.md) · [AGENTS.md](AGENTS.md) · [GitHub Releases](https://github.com/Irolumn/moying-android/releases) |
