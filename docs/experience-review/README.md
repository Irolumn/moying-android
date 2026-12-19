# 墨映 2.6.0 · UI 美术深度评审、全组件用户习惯模拟与重塑方案

[继续阅读 2.7.0 播放器专项，含手势、字幕弹幕与液态玻璃验证](playback-2.7.0.md)

[新旧界面对照和验证记录](validation.md) · [按任务阅读 64 项走查](walkthrough.md) · [查找组件与实现](inventory.md) · [下载本版](https://github.com/Irolumn/moying-android/releases/tag/v2.6.0)

评审基线为 `21dc186`，源码标签为 `v2.5.0`，版本代码 176。将日常使用拆成找片、决定要不要看、安心观看、下次接着看四段。完整组件走查、设计取舍和验证记录见下文。模拟指基于界面和实现的认知走查，不能推断真实用户比例。

## 设计判断

墨映最有价值的视觉记忆是海报向舞台展开时的连续性，以及可调玻璃让观众知道自己仍在同一部片、同一个片库中。首页聚光灯、多主题、续播横滑、细拖进度、换源续播和离线是产品资产。短板集中在从一个状态走到下一个状态的瞬间。输入中的片名和已提交的搜索可能混在一起，空片库让人停在一句提示，选集抽屉用局部分段代表全剧，控制条里最常找的动作落在滚动末尾。叠加亮色壁纸、长标题和大字时，玻璃的层级需要有稳定的明暗依据。

本次以“海报先被看见，下一步容易做，失败后有去处”为标准。保留两大目的地、底栏玻璃、手势与海报转场。用一致的分层文字、安静的衬底、少量跟随主题的强调色和一个明确的主动作整理信息。常规触控目标按 48dp 设计，紧凑控件检查热区与读屏语义。所有核心操作都应有手势之外的入口。浅色和深色使用同一信息顺序。

## 产品执行决策

|优先级|使用情境与依据|交付方向|验收|
|---|---|---|---|
|P0 播放|追长剧时跨段找离线集。PlayerOverlayPanels.kt 第 193–200 行只看 visibleEpisodes，换段时筛选会失真。PlayerControls.kt 第 375–391 行把选集、换源放到横滑末尾|选集按全剧聚合已完成缓存，区分当前与可播放状态，排序与切段保持定位。让高频控制优先，长片时间码可读|跨段、倒序、空缓存、完成状态变化有测试，避免触发错误剧集|
|P0 发现|首页满屏海报与聚光灯同时争抢注意力，加载失败只给点击重试。HomeScreen.kt 第 335–348、800–813 行|聚光灯和续播视觉重排，海报信息降噪，空页与失败提供真实恢复动作，保留各主题与原有浏览方式|无图、长片名、单片、无结果、刷新失败均可继续浏览|
|P0 片库|历史、收藏、离线都可能空白。HistoryScreen.kt 第 513、727、758、909 行。老用户回找一条记录不应逐屏滚动|统一空态插画与入口，增加片库内快速筛选，保留分组、多选、撤销和离线管理|空态可转场，有结果可定位，过滤不改变底层记录，清除可恢复|
|P0 全局与搜索|搜索词、已加载结果、跨源检索有多个状态持有者。SearchPanel.kt 第 121–193 行。Theme.kt 第 355 行依赖深浅模式决定强调色上的文字|统一输入状态边界、搜索反馈和主题对比度，补齐基础控件可访问性，抽出独立可测的策略|连续编辑、中文输入、清空、切源、深浅色均不显示假结果或悄悄丢失选择|
|P1 与后续|字幕、弹幕、片头识别、投屏、系统小窗、桌面组件、备份等依赖真实素材或外部设备|保留已有行为，逐项记录风险和复测要求。独立验证后再调整底层协议与解码|不将模拟写成端到端实测|

## 从评审到 2.6.0

**优先修正可重复的操作错误。** 在旧版空片库按“缓存”，内容实际停在“收藏”。通用分页器只认识首页与片库两个位置，片库内却需要三页。现在边界取自当前分页器本身。另一个问题出在系统“用墨映打开”，文件和媒体库地址经过网络订阅解析会被过滤。为此增加一个只保留当前文件的入口，不扩大订阅接受的协议范围。

**让两个首页任务各自清晰。** 有观看记录时优先让人认出上一集。没有记录时，聚光灯提供一部有海报、有片名的候选，推荐分区只显示一次选项。保留精选轮播但允许暂停。底栏、搜索框和播放器优先保证前景清楚。视觉模糊不能承担全部的文字保护，视频之上另加暗色衬底。没有海报时使用程序绘制的远山与落日，保留卡片比例。

**按变化原因拆分代码。**

|职责|实现位置|验证边界|
|---|---|---|
|发现与检索|HomeDiscovery、SearchDiscovery、SearchResults|推荐优先级、去重、搜索草稿和已提交结果，展示层不持有网络请求|
|从详情到正片|DetailPlaybackTarget、DeviceMedia|播放和缓存使用同一目标。临时系统授权只用于当前播放，不进入可备份的直链列表|
|控制与长剧定位|PlaybackClock、PlayerEpisodeGuide|控件按可用宽度与字体安排时间，选集按片名标识、线路和真实集号筛选|
|片库与进度|LibraryHeader、LibraryFilters、LibraryEmptyState、EpisodeProgress|筛选只改变显示，删除与撤销经仓库完成，防止旧进度覆盖新的观看记录|
|视觉基础|ThemeContrast、CinemaStandIn、NavLiquidGlass|把色彩可读性、缺图绘制与玻璃表现分开验证。保留原有主题、触觉和减弱动效设置|

**本次不做的部分。** 维持 Media3 与系统播放器双内核，不改变订阅格式、网络弹幕授权或数据库格式。投屏兼容、字幕对齐、低端设备上的玻璃耗电，需要真实设备或专门素材。后续先依照走查表组织任务测试，按失败次数和影响范围排期。代码中 MainActivity 与 PlayerScreen 仍负责较多协调工作，下一步可将面板导航和投屏会话各自提取，先覆盖生命周期，再移动状态。

## 开源参考与选择

已在 GitHub 检索并核对以下活跃项目，查询时均未归档，最近推送均在 2026 年 12 月。星数为本次查询近似值，仅用作筛选线索。

|项目|许可与规模|如何使用|
|---|---|---|
|[Now in Android](https://github.com/android/nowinandroid)、[Compose Samples](https://github.com/android/compose-samples)|Apache-2.0，约 2.2 万和 2.4 万星|借鉴 Kotlin 状态提升、派生 UI 状态和按屏幕分解。复用现有 Compose 1.7.6 与 JUnit，不迁入整套依赖注入或 Material 组件|
|[AndroidX Media](https://github.com/androidx/media)|Apache-2.0，约 3100 星|参考控件状态与播放控制器分离，复用现有 [DefaultDataSource](https://github.com/androidx/media/blob/release/libraries/datasource/src/main/java/androidx/media3/datasource/DefaultDataSource.java) 的本机 URI 支持，保留 Media3 1.5.1 和系统内核门面，避免单次视觉更新同时更换播放器|
|[Next Player](https://github.com/anilbeesetti/nextplayer)、[Jellyfin Android](https://github.com/jellyfin/jellyfin-android)|GPL-3.0 与 GPL-2.0，约 4900 和 2900 星|参考本地播放与媒体库任务分工，后者依赖服务端。只评估产品模式，无移植代码或资源|

保留项目 Kotlin、Compose Foundation 和自绘 AGSL 方案。以上参考不增加运行时网络依赖、SDK 或第三方二进制体积，APK 净变化需用发布产物比对。设计依据包括 [Android 触控与语义](https://developer.android.com/develop/ui/compose/accessibility/api-defaults)、[Apple 材质层级](https://developer.apple.com/design/human-interface-guidelines/materials)、[布局与渐进披露](https://developer.apple.com/design/human-interface-guidelines/layout)及 [Media3 控件分层](https://developer.android.com/media/media3/ui/compose-customization)。使用 Android 导航和返回习惯，玻璃的浓度、形状与动态表现遵守本项目 DESIGN.md。
