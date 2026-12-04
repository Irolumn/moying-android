# 墨映 Android · Gemini 接手 README

从 **v1.9.57** 接手。墨映是 Kotlin + Jetpack Compose 编写的原生 Android 播放器，用户通常从首页找片，在播放页选集或换源，再从首页或历史续看。Gemini 接下来负责实现、验证和交付。与 Codex 接力时，用 Git 提交号、复现步骤和实际测试结果交接，方便双方在没有对方聊天记录的情况下继续工作。

## 从哪里开始

- **正式版基线**为 `v1.9.57`，源码提交 `d2689bef1c3c7add602d30fcb42d30a0b131c9c6`，`versionCode 106`，应用 ID 为 `com.moying.app`。开始新任务先看 `git status -sb` 和 `git log -5 --oneline --decorate`，以当前分支上的实际改动为准。[正式版与 APK](https://github.com/Irolumn/moying-android/releases/tag/v1.9.57)
- **本版已经交付**：从播放页返回原列表与位置、首页最近三部续看、当前源无结果时跨源搜索、同集换源、两行简介与展开、精简选集格、海报下缘渐暗及壁纸小字可读性调整。安装、功能和第三方来源分别见[项目 README](README.md) 与[第三方声明](THIRD_PARTY_NOTICES.md)。
- **最值得接着验证的是手机上的偶发慢拖**。用户反馈，平时流畅，点底栏切页、切玻璃样式或从其他应用切回后，首页海报和历史列表有时慢拖不动，快滑却可以。v1.9.56 修过切页时手势落到旧页面的问题。v1.9.57 交付时做了模拟器回归，当时手机未连接 ADB。真机复现仍是开放项。

## 按问题找源码

正式入口是 [MainActivity.kt](app/src/main/java/com/moying/app/MainActivity.kt)。主界面是单 Activity 下的首页、播放、历史三页。以下文件都在同一 Kotlin 包中。

| 要改什么 | 从哪里看 | 容易影响的行为 |
| --- | --- | --- |
| 返回、续看、底栏切页 | `MainActivity.kt`、`ScreenPagerState.kt`、`HistoryScreen.kt` | 点底栏到列表会立即就位，横滑切页保留动画。从历史开片再返回，应保留卡片顺序和滚动位置，同时显示最新进度。 |
| 找片、推荐、搜索 | `HomeScreen.kt`、`HomeState.kt`、`HomeRecommendations.kt`、`SearchPanel.kt` | 搜索候选竖排，再点输入框光标到末尾。跨源搜索由用户在空结果页发起，最多三站并发，保留关键词和当前源。 |
| 片源与线路 | `TvBoxMovieRepository.kt`、`SourceImport.kt`、`SourceAvailability.kt`、`PlaybackRouteMatching.kt` | 同名影片和站内 ID 可能跨源重复。换线路按发布集名匹配，顺序不同仍应接上同一集。目标缺集或匹配有歧义时要给出提示。 |
| 播放、片头、下载 | `PlayerScreen.kt`、`PlaybackSession.kt`、`AndroidPlayerController.kt`、`IntroRecognition.kt`、`OfflineCacheManager.kt`、`StreamingCacheProxy.kt` | 正式播放走平台 `MediaPlayer`。手动下载按可用空间留余量，自动播放缓存有独立上限。修改续播时兼容旧历史中缺失的 `routeId`。 |
| 壁纸、海报和玻璃 | `PageBackdrop.kt`、`NavLiquidGlass.kt`、`AmbientGlass.kt`、`PlaygroundMovieCard.kt`、`GlassSettingsPanel.kt` | 页面取样、视频帧取样、文字前景各有绘制路径。改海报先看卡片，改底栏先看页面取样和导航，完整折射效果在 Android 13+ 验证。 |

## 用户已经定下的设计

保留整页取样、拖动中的海报玻璃，以及现有调节滑杆的手感。海报默认模糊为 0，长片名左对齐并预留两行。图片壁纸应看得出原色，通过文字附近的明暗改善可读性。拖动时底栏应继续透出内容。界面偏好简洁，使用有作用的标题、状态和按钮，省去装饰性文案。对外演示使用实际联网加载的海报和播放画面。

## 构建和验证

在项目根目录用 PowerShell。安装 JDK 17、Android SDK Platform 35、Build Tools 35.0.0 和 Platform Tools。可设置 `JAVA_HOME` 与 `ANDROID_HOME`，或给[构建脚本](build-debug.ps1)传 `-JdkPath`、`-SdkPath`。脚本会处理中文路径。最低支持 Android 8.0。

```powershell
.\build-debug.ps1 -Task ':app:assembleDebug',':app:assembleDebugAndroidTest' -SkipInstall
adb devices -l
```

以下命令在测试模拟器上运行。将 `$serial` 设为上一步列出的模拟器序列号，确保 SDK 的 `platform-tools` 已加入 PATH。

```powershell
$serial = Read-Host '输入测试模拟器序列号'
adb -s $serial install -r app/build/outputs/apk/debug/app-debug.apk
adb -s $serial install -r app/build/outputs/apk/androidTest/debug/app-debug-androidTest.apk
adb -s $serial shell am instrument -w -e suite offline-playback com.moying.app.test/com.moying.app.SourceDeletionInstrumentation
```

v1.9.57 的 `offline-playback` 通过 7 个用例、22 项断言。改片源可跑 `source-requests` 或 `subscription-import`，改片头可跑 `intro-hls-playlist`。其他套件和参数见[测试入口](app/src/androidTest/java/com/moying/app/SourceDeletionInstrumentation.kt)。

| 场景 | 怎么验 |
| --- | --- |
| 真机慢拖 | 准备超过一屏的历史。首页→历史后立即按住卡片缓慢上拖，再从底栏区域起拖。切换「清透／雾面」后重复，再切到其他应用并返回。与同位置快速滑动对照，记录机型、样式、起点和列表实际位移；同时观察壁纸折射是否连续。 |
| 返回原位 | 在历史中滚到中段，记下一张卡片及其位置。打开影片、播放数秒、按系统返回，检查原卡位置和新进度。从搜索结果开片，则检查返回后关键词、结果和当前源。 |
| 跨源与换集 | 用两个提供同名影片、相同站内 ID、不同媒体地址的测试源，确认每行打开对应媒体。搜索中途改词，旧结果应消失。再用集序打乱和缺集的两条线路，确认前者能接续同集、后者显示缺集提示。 |

## 发布和下一次交接

每个新应用版本按 [AGENTS.md](AGENTS.md) 发布。递增 `versionName` 和 `versionCode`，从包含全部改动的干净提交构建正式包。示例命令如下。

```powershell
.\build-debug.ps1 -Task ':app:assembleRelease' -SkipInstall
```

产物是 `app/build/outputs/apk/release/app-release.apk`。用 `aapt` 核对应用 ID 和版本，用 `apksigner` 对照 AGENTS.md 中的分发证书指纹。将源码推到 GitHub `main`，让 `v<versionName>` 指向构建提交，把 `moying-<versionName>.apk` 上传到同标签的 Release 草稿。核对附件大小及 SHA-256 后发布，再验证公开下载。签名沿用发布机现有证书。

用户希望每版更新后自动装到手机。用 `adb devices -l` 确认真机序列号，对该设备执行 `adb -s <真机序列号> install -r app/build/outputs/apk/release/app-release.apk`。交付时分别记录 GitHub 下载链接、真机安装结果、实际验证的场景和仍待复测的问题。若交给 Codex 复核，再附上源码提交号和正在排查的具体操作路径。
