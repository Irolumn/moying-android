<div align="center">

<img src="docs/assets/logo.svg" width="88" height="88" alt="墨映 Moying Logo" />

# 墨映 Moying

**Android 原生液态玻璃视频播放器 · Native Liquid Glass Video Player for Android**

简体中文 · [English](README_EN.md)

[![Release](https://img.shields.io/github/v/release/Irolumn/moying-android?style=flat-square&color=8FB8FF&labelColor=0D1728&label=Release)](https://github.com/Irolumn/moying-android/releases/latest)
[![Downloads](https://img.shields.io/github/downloads/Irolumn/moying-android/total?style=flat-square&color=5B9BFF&labelColor=0D1728&label=Downloads)](https://github.com/Irolumn/moying-android/releases)
[![Stars](https://img.shields.io/github/stars/Irolumn/moying-android?style=flat-square&color=F5C451&labelColor=0D1728&label=Stars)](https://github.com/Irolumn/moying-android/stargazers)
[![Android](https://img.shields.io/badge/Android-8.0%2B%20(Liquid%20Glass%2013%2B)-3DDC84?style=flat-square&labelColor=0D1728)](#快速安装与使用)
[![Kotlin & Compose](https://img.shields.io/badge/Kotlin%20%2B%20Compose-Native-7F52FF?style=flat-square&labelColor=0D1728)](#技术与液态玻璃实现)
[![License](https://img.shields.io/badge/License-PolyForm%20Noncommercial%201.0.0-D97706?style=flat-square&labelColor=0D1728)](LICENSE)

[**下载最新 APK**](https://github.com/Irolumn/moying-android/releases/latest) · [核心亮点](#核心亮点) · [界面演示](#界面演示) · [片源与播放](#片源与播放能力) · [技术实现](#技术与液态玻璃实现) · [源码构建](#源码构建)

<br />

<img src="docs/assets/social-preview.png" width="100%" alt="墨映 Moying 历史版本的图标与樱漫物语主题，展示首页、播放页和外观设置的清透液态玻璃效果" />

</div>

---

**墨映（Moying）** 是一款采用纯 **Kotlin + Jetpack Compose** 开发的原生 Android 视频播放器。它在 Android 13+ 上通过自研 **AGSL 实时光学折射着色器** 呈现真实的 **Liquid Glass（液态玻璃）** 质感，同时内置**端侧音频指纹跳过片头**、**可调大小的流体物理小窗**、**TVBox / AppleCMS / M3U8 多源聚合**与**离线整剧缓存**，全程无广告、无开屏、零追踪。

> 如果墨映的设计质感或播放体验对你有帮助，欢迎点亮右上角的 **Star** 支持持续更新。

## 核心亮点

**3.1.8 观影搭子「墨墨」完全体**　在搜索页点「问墨墨」按完播/收藏线索与长期口味找片，或在播放页「墨墨聊片」结合导演主演、60 秒连续台词流、可选抓帧画面与多站预研剧情深度拉片；支持**实时思考链路展示**、**全网多站自主联网检索与网页精读**（百度 / 360 / 豆瓣长评全文 / 猫眼 / 百科 / B 站 / Bangumi）、**纯端侧可控记忆库**、**自由自定义人设**与**灵活剧透尺度**。使用自己的 DeepSeek API Key，主动发送才调用云端服务。[设置、费用与数据说明](docs/deepseek.md)

**2.8.0 统一片库**　同一作品跨片源共享收藏、历史与逐集进度。已有记录在本机自动索引，继续兼容旧版备份。[匹配与恢复说明](docs/unified-library.md)

| 特性 | 说明 |
| --- | --- |
| **真·实时液态玻璃（AGSL）** | Android 13+ 使用 GPU `GraphicsLayer` + `RenderEffect` + 双透镜 AGSL 着色器实现实时光学折射、边缘色散、随动光照与按压形变；支持按区域微调玻璃参数，Android 8.0–12 自动优雅降级。 |
| **本地音频指纹跳过片头** | 纯端侧比对同一线路相邻两集的开场音频特征（兼容 MP4 / HLS 点播），支持自动跳过片头或手动设定固定片头时长，无需云端服务器。 |
| **可调大小流体物理小窗** | 除系统画中画（PiP）外，内置独立可缩放悬浮小窗，支持进度条拖动、切集、Apple 阻尼弹簧惯性抛掷与四边磁吸；切回桌面自动小窗默认关闭、按需开启。 |
| **自由片源与跨源换源** | 兼容 **TVBox 单仓/多仓订阅**、**AppleCMS JSON/XML**、**M3U / M3U8 直播**、TXT 与 HTTP(S) 视频直链；支持自定义请求头、跨源搜同片与多线路无缝续播。 |
| **沉浸手势与整剧离线缓存** | 支持左右亮度/音量、横滑快进、双击暂停、长按临时 3× 倍速、横屏防误触玻璃锁屏、定时关闭、单集/整剧断点离线缓存、观看历史与收藏管理。 |
| **Apple 风格流体交互** | 遵循 [DESIGN.md](DESIGN.md) 视觉与动效规范，临界阻尼弹簧动效、卡片长按同窗口玻璃菜单、面板 1:1 拖动手势收起与动态影院/时间主题。 |
| **本地个性化推荐** | 首页结合实际观看时长、完播、追剧与收藏混排。支持猜你喜欢、近期热门、冷门佳片、同类推荐。长按影片可选「不感兴趣」，5 秒内可撤销。 |

首页推荐在设备上计算。刷新和换一批时，「猜你喜欢」优先展示本次使用中还没出现的影片。热门排序使用片源提供的日、周点击量和更新时间，缺少这些数据时参考年份、连载状态与评分。

在非计费网络下，每批最多从当前 CMS 片源的两个分类补充影片，换批时轮换子分类和页码。有多个不同的 CMS 片源时，首页推荐区可开启「多源推荐」（默认关闭），每批最多增加两个其他片源的推荐目录。补充请求不附带搜索词、观看记录或收藏。其他片源的海报下方会标注来源，关闭开关后只显示当前片源。去重时会忽略常见清晰度和配音后缀，保留不同季和不同年份的版本。

## 界面演示

### v3.1.8 实机演示（墨映周刊 · 浅色液态玻璃）

| 墨映周刊首页与液态底栏 | 浅色液态玻璃设置面板 | 全局搜索「问墨墨」 | 「墨墨聊片」影评级回复 |
| :---: | :---: | :---: | :---: |
| <img src="docs/screenshots/v3.1.8/home-light.jpg" width="210" alt="墨映 v3.1.8 浅色墨映周刊首页与液态玻璃底栏"> | <img src="docs/screenshots/v3.1.8/settings-light.jpg" width="210" alt="墨映 v3.1.8 浅色液态玻璃外观与主题设置面板"> | <img src="docs/screenshots/v3.1.8/ask-momo-light.jpg" width="210" alt="墨映 v3.1.8 搜索页问墨墨悬浮玻璃面板"> | <img src="docs/screenshots/v3.1.8/momo-reply-light.jpg" width="210" alt="墨映 v3.1.8 播放页墨墨聊片回复与思考链路收纳态"> |

| 展开的实时思考链路与多站检索 | 端侧可控「墨墨的记忆库」 | 自由定制「观影搭子人设」 |
| :---: | :---: | :---: |
| <img src="docs/screenshots/v3.1.8/momo-thinking-light.jpg" width="210" alt="墨映 v3.1.8 实时思考链路卡片展示多轮跨站检索与记忆召回"> | <img src="docs/screenshots/v3.1.8/momo-memory-light.jpg" width="210" alt="墨映 v3.1.8 端侧自动记忆库与分类管理面板"> | <img src="docs/screenshots/v3.1.8/momo-persona-light.jpg" width="210" alt="墨映 v3.1.8 编辑观影搭子人设与一键风格模板"> |

[**2.7.0 播放器实测与改版记录**](docs/experience-review/playback-2.7.0.md) · 手势指南、双语字幕、弹幕避让和液态玻璃取样

**[墨映 2.6.0 体验评审与改版记录](docs/experience-review/README.md)** · [新旧对照](docs/experience-review/validation.md) · [64 项操作走查](docs/experience-review/walkthrough.md) · [组件索引](docs/experience-review/inventory.md)

| 影院首页 | 搜索与推荐 | 片库 | 离线空间 |
| :---: | :---: | :---: | :---: |
| ![影院首页](docs/experience-review/images/home.png) | ![搜索](docs/experience-review/images/search.png) | ![片库](docs/experience-review/images/library.png) | ![离线空间](docs/experience-review/images/offline.png) |

### 历史版本

当前版本提供六款[光影系列主题](docs/signature-themes.md)和七款经典主题。可在「设置 → 主题套装」试映封面、选择深浅模式，或保留自己的相册背景。

以下历史截图来自 Android 13 模拟器上运行的墨映 v2.2.20，使用浅色「樱漫物语」主题和全局「清透」玻璃预设。

| 首页与底栏液态玻璃 | 视频播放与控制 | 片库与观看进度 | 主题与外观设置 |
| :---: | :---: | :---: | :---: |
| <img src="docs/screenshots/home.jpg" width="210" alt="墨映首页液态玻璃底栏、分类胶囊与海报网格"> | <img src="docs/screenshots/player.jpg" width="210" alt="墨映播放页视频画面、进度控制、跳过片头与整剧缓存"> | <img src="docs/screenshots/history.jpg" width="210" alt="墨映观看历史与续播进度卡片"> | <img src="docs/screenshots/appearance.jpg" width="210" alt="墨映外观设置，选中樱漫物语主题"> |

演示影片为 Blender Foundation 的开放电影，包括《大雄兔》和《辛特尔》。[《辛特尔》预告片](https://media.w3.org/2010/05/sintel/trailer.webm) · [CC BY 3.0](https://creativecommons.org/licenses/by/3.0/)

## 快速安装与使用

1. **下载安装**：前往 [GitHub Releases 最新版本](https://github.com/Irolumn/moying-android/releases/latest) 下载 `moying-*.apk` 安装。
   - 系统要求：**Android 8.0（API 26）及以上**；完整实时液态玻璃折射需要 **Android 13（API 33）及以上**。
   - 覆盖升级：每个正式版沿用同一分发签名，新版本可直接覆盖安装，完整保留已有片源、收藏与观看进度。
2. **添加片源**：打开应用点击首页右上角 **「片源」**，粘贴 TVBox / AppleCMS / M3U 订阅链接或直链，也可导入本地 JSON / XML / M3U / M3U8 / TXT 文件。
3. **个性化外观**：点击首页右上角 **「外观」**，可自由切换深浅色模式、主题套装、自定义壁纸，并精细微调首页卡片、底栏、面板与缓存区的液态玻璃参数。

## 片源与播放能力

<details>
<summary>展开查看完整播放、片头识别与片源协议说明</summary>

- **流媒体与控制**：支持 MP4 与 HLS（M3U8）网络点播/直播，0.75×–2.0× 倍速与长按临时 3× 倍速，支持全屏软锁、剩余时长切换（`-MM:SS`）、硬件键盘快捷键与可选的 Wi-Fi 下一集预取。
- **片头音频指纹识别**：按需扫描同一线路相邻两集开场最多 3 分钟音频并做端侧指纹比对（思路参考 [Intro Skipper](https://github.com/intro-skipper/intro-skipper)），支持开启「临近看完时识别下一集」在非计费网络下后台提前识别。
- **片源协议与请求头**：支持带注释的 TVBox JSON 与 `lives` 直播目录；完整透传片源声明的 `User-Agent`、`Referer`、`Origin` 与 `Accept` 到播放、离线缓存和片头识别；支持 HTTP(S) JSON 按需解析线路。
- **离线缓存与空间管理**：支持单集或整剧下载、断点续传、暂停/重试与删除；手动下载不占用自动播放缓存上限，删除记录后自动回收磁盘空间。

</details>

## 技术与液态玻璃实现

如果你是 Android / Jetpack Compose 开发者，这个仓库或许能提供有意思的工程参考：

- **零第三方 UI 框架膨胀**：仅依赖官方 `AndroidX Core`、`Activity Compose` 与 `Compose BOM`，不引入笨重组件库，所有界面元素、排版刻度与玻璃材质均为原生自研。
- **双通道实时 AGSL 折射架构**：
  - **页面与浮层玻璃**（[PageBackdrop.kt](app/src/main/java/com/moying/app/PageBackdrop.kt)、[AmbientGlass.kt](app/src/main/java/com/moying/app/AmbientGlass.kt)、[NavLiquidGlass.kt](app/src/main/java/com/moying/app/NavLiquidGlass.kt)、[NavigationGlassEffect.kt](app/src/main/java/com/moying/app/NavigationGlassEffect.kt)）：共享 GPU `GraphicsLayer` → 窄条 `RenderEffect` → 解析 SDF 双透镜 AGSL 着色器，全程 GPU 路径无 CPU Bitmap 回读。
  - **视频画布玻璃**（[VideoBackdrop.kt](app/src/main/java/com/moying/app/VideoBackdrop.kt)、[VideoRefraction.kt](app/src/main/java/com/moying/app/VideoRefraction.kt)）：通过 `SurfaceView` `PixelCopy` 三缓冲采样视频平面驱动播放页悬浮玻璃，暂停态自动冻结单帧停止轮询以降低功耗。
- **物理弹簧与可中断手势**（[FloatingPlayerWindow.kt](app/src/main/java/com/moying/app/FloatingPlayerWindow.kt)、[CapsulePanel.kt](app/src/main/java/com/moying/app/CapsulePanel.kt)）：屏幕空间速度追踪、Apple 指数动量预测与 Choreographer 2D 独立临界阻尼弹簧，实现可随时打断的小窗抛掷贴边与面板跟手拖动。
- **工程文档导航**：[项目代码索引](GEMINI.md) · [设计规范 DESIGN.md](DESIGN.md) · [版本发布约定](AGENTS.md)

## 源码构建

| 组件 | 固定版本 |
| --- | --- |
| Kotlin / Compose Compiler Plugin | `2.2.21` |
| Android Gradle Plugin / Gradle | `8.7.3` / `8.9` |
| JDK / JVM Target | `17` |
| Compose BOM | `2024.12.01`（UI / Foundation / Runtime `1.7.6`） |
| `minSdk` / `compileSdk` / `targetSdk` | `26` / `35` / `35` |
| 墨映轻量内核（arm64-v8a） | 基于 [Clash.Meta · FlClash](https://github.com/chen08209/Clash.Meta/tree/fea29264f541cba170bb8b7dda84697aa1dbcc3b) · [定制源码](app/moying-core) |

内置 Clash 仅在本机为墨映提供代理，保留节点选择、自动测速和故障转移。混合订阅会跳过 EasyTier、ZeroTier、Tailscale 以及明确指定 gVisor 的节点。普通 WireGuard 仍使用上游默认协议栈。如需这些组网能力，可在外部客户端启用，再将墨映切到 HTTP 或 SOCKS5 代理。

首次构建请将 Go 1.21+ 加入 PATH，或用环境变量 `MOYING_GO` 指向 Go 可执行文件。Gradle 会获取固定提交的源码，使用 Go 1.27.5 交叉编译并校验 SHA-256。首次需要访问 GitHub 和 Go 模块源，后续会复用 Gradle 用户目录下的 `moying-flclash` 缓存。仅安装 APK 无需 Go 或其他客户端。详见[内核来源与许可](THIRD_PARTY_NOTICES.md)。

**Windows（支持中文路径自动 ASCII 映射）**

```powershell
# 构建 Debug APK
.\build-debug.ps1 -JdkPath 'C:\path\to\jdk-17' -SkipInstall

# 构建 Release APK
.\build-debug.ps1 -Task ':app:assembleRelease' -SkipInstall
```

**macOS / Linux（英文路径）**

```bash
./gradlew :app:assembleDebug
# 输出位于 app/build/outputs/apk/debug/app-debug.apk
```

## 更新日志、正版校验与开源许可

- **完整版本记录与正版核验**：所有官方正式版均唯一发布于 [GitHub Releases](https://github.com/Irolumn/moying-android/releases)，官方签名证书 SHA-256 指纹为 `6D:4A:F5:50:62:2F:76:EC:A7:53:DA:11:F8:04:B0:1D:DC:4D:DE:12:5E:33:70:B4:67:D8:17:73:DE:FC:01:07`（应用内「设置 → 存储 → 关于墨映」可直接查看正版签名校验结果）。墨映**永久免费、无广告**，请勿向任何第三方渠道付费购买。
- **非商业开源许可**：墨映自有源码、着色器与文档采用 [PolyForm Noncommercial License 1.0.0](LICENSE)——允许个人学习、研究、提 PR 与非商业自编译使用，**明确禁止任何形式的二创盈利、插广告重打包、收费倒卖与商业套壳分发**。
- **商标与品牌保留**：「墨映」「Moying」名称、Logo 及官方图标仅限官方未篡改版本使用，详见 [TRADEMARK.md](TRADEMARK.md)。
- **第三方开源组件**：项目内引用的第三方组件保持各自原开源协议（其中光学透镜算法移植自 Kyant Backdrop，保留 [Apache 2.0 许可证](app/src/main/assets/licenses/Kyant-Backdrop-Apache-2.0.txt)；独立代理进程 `libmihomo.so` 与定制补丁 [app/moying-core](app/moying-core) 采用 [GNU GPL v3](app/src/main/assets/licenses/Clash.Meta-GPL-3.0.txt)）。详情见 [第三方声明](THIRD_PARTY_NOTICES.md) 与 [资源说明](ASSETS.md)。

## 参与贡献与反馈

欢迎通过以下方式参与项目：

- 点亮右上角 **Star**，让更多喜欢原生 Android 与 Liquid Glass 设计的用户和开发者发现墨映；
- 发现 Bug 或有新功能建议，欢迎提交 [Issue](https://github.com/Irolumn/moying-android/issues) 或在 [Discussions](https://github.com/Irolumn/moying-android/discussions) 交流；
- 想提交代码改进，请先阅读 [贡献指南](CONTRIBUTING.md)。
