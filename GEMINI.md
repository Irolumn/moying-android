# 墨映 Android 项目索引

| 内容 | 位置 |
| --- | --- |
| 项目介绍与安装说明 | [README.md](README.md) |
| Kotlin 源码与应用入口 | [源码目录](app/src/main/java/com/moying/app) · [MainActivity.kt](app/src/main/java/com/moying/app/MainActivity.kt) |
| 页面 | [首页](app/src/main/java/com/moying/app/HomeScreen.kt) · [搜索](app/src/main/java/com/moying/app/SearchPanel.kt) · [播放](app/src/main/java/com/moying/app/PlayerScreen.kt) · [观看历史](app/src/main/java/com/moying/app/HistoryScreen.kt) |
| 片源与播放逻辑 | [片源导入](app/src/main/java/com/moying/app/SourceImport.kt) · [片库数据](app/src/main/java/com/moying/app/TvBoxMovieRepository.kt) · [播放会话](app/src/main/java/com/moying/app/PlaybackSession.kt) · [离线缓存](app/src/main/java/com/moying/app/OfflineCacheManager.kt) |
| 外观与液态玻璃 | [外观面板](app/src/main/java/com/moying/app/AppearancePanel.kt) · [玻璃设置](app/src/main/java/com/moying/app/GlassSettingsPanel.kt) · [页面取样](app/src/main/java/com/moying/app/PageBackdrop.kt) · [底栏玻璃](app/src/main/java/com/moying/app/NavLiquidGlass.kt) |
| 资源与界面截图 | [Android 资源](app/src/main/res) · [应用资源文件](app/src/main/assets) · [界面截图](docs/screenshots) |
| 测试代码 | [Android 设备测试](app/src/androidTest/java/com/moying/app) |
| 构建与版本配置 | [Windows 构建脚本](build-debug.ps1) · [应用 Gradle 配置](app/build.gradle.kts) |
| 设计宪法与发布约定 | [DESIGN.md](DESIGN.md) · [AGENTS.md](AGENTS.md) · [GitHub Releases](https://github.com/Irolumn/moying-android/releases) |
