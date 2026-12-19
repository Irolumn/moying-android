# 墨映 2.7.0 · 让观众看得清台词，也看得懂手势

[回到 2.6.0 深度评审](README.md) · [64 项任务走查](walkthrough.md) · [安装包](https://github.com/Irolumn/moying-android/releases/tag/v2.7.0)

本轮从 [v2.6.0](https://github.com/Irolumn/moying-android/tree/v2.6.0) 出发，优先解决 A07、C04–06、C12–13 中能用本地视频稳定复现的问题。保留左右分区手势、长按倍速、横屏侧栏、双语字幕和液态玻璃。所有截图来自 Android 13 模拟器，使用自制时间码、亮色测试图和本地文字。以下为任务推演与工程实测，未组织用户访谈。

![暂停时字幕、弹幕和底栏的相对位置](images/v2.7/stage.png)

## 播放时的四个动作

|操作|之前可能遇到的问题|本版反馈与边界|
|---|---|---|
|第一次双击，或想把 10 秒换成 15 秒|猜不出分区，离开播放页才知道有哪些选项|播放器「更多设置 → 手势指南」按需展开。5、10、15、30 秒与全局设置同步。关闭跳转时双击任意区域可暂停或继续，重开保留步长|
|临近片尾连续双击，也可能改用长拖|剩余时间短于步长，提示仍显得跳了完整一步。跳转结束还可能出现取消提示|同方向短时间内合并实际位移，反向重新计数，同时显示落点。缺少有效时长时不给出虚假定位。上滑取消提示只在拖动期间出现|
|暂停读双语台词，打开横屏设置|暂停键盖住第一行，抽屉或底栏盖住译文|按实际底栏和字幕高度安排台词与播放键。横屏侧栏左侧至少剩 240 dp 时让出侧栏宽度。空间不足时限制行数和字号，极长内容可能省略，可收起面板再读|
|打开弹幕并反复拖动，随后切集|滚动、顶部和底部弹幕可能相撞，标题和字幕出现时行位突变，旧导入可能迟到|按物理行避让，已有弹幕遇遮挡暂隐，退出遮挡后沿原轨迹显示。入场时无空位则跳过。切集后旧导入结果失效，本地 XML 不自动接续在线匹配|

![侧栏打开时字幕移至可读区域，手势指南显示各区用途](images/v2.7/guide.png)

![密集字幕和弹幕下双击右侧，出现 15 秒与目标时间](images/v2.7/seek.png)

## 字幕与弹幕共用画面

|外置主副字幕|双语样式预览|本地弹幕|
|---|---|---|
|![两个字幕文件](images/v2.7/dual.png)|![样式面板](images/v2.7/preview.png)|![本地弹幕文件](images/v2.7/comments.png)|

- 字幕源、音轨、台词和样式沿用原有入口。主、副字幕与弹幕各自提供「提前」「延后」「归零」，避免正负号歧义。明暗渐变的样式预览使用与播放相同的字幕组件。
- 外置字幕按开始时刻生效，到结束时刻消失。连续句不在边界重复显示，长句跨越多条短句仍可找回。主副内容完全相同时只画一份。播放时按倍速和下一次文本变更唤醒，再读取媒体时钟，暂停时直接按当前时间求值。
- 弹幕按媒体时间运动，空白段查找下一条后休眠。字幕、播放器控件和暂停键只改变可画范围。字幕框与底栏以实际测量值参与排版，密集时优先显示对白。

## 液态玻璃的取舍

视频表面继续使用 PixelCopy 与原有着色器。未播放、缓冲、失去焦点或没有可见使用者时，停止高频取样。暂停定位后保留短暂补采窗口，让静止的玻璃能同步到新画面。仅剩环境光时约每 720 毫秒取一次小图。减少动态效果或性能模式下走低频路径。

普通播放每次最多发出一个拷贝请求。连续 3 次回调接近或超过预算，目标间隔从 33 毫秒逐档变成 50、66 毫秒。连续 20 次回调不超过 18 毫秒才升一档。慢回调后留出调度时间，不追赶已过期的帧。这个策略仅控制玻璃纹理的更新频率。视频解码、滑动定位和屏幕刷新各自独立。

大面积视频玻璃的模糊与折射在较小的离屏图层上完成。随屏幕密度保留至少一半边长，坐标、圆角和模糊半径一起换算。文字、图标和触摸区域维持原尺寸。小按钮、细条和接近透明的材质不降低分辨率。

|实现职责|源码|
|---|---|
|手势选择、定位和提示|[PlayerGestureGuide](../../app/src/main/java/com/moying/app/PlayerGestureGuide.kt)、[PlayerSeekPolicy](../../app/src/main/java/com/moying/app/PlayerSeekPolicy.kt)、[PlayerStageOverlays](../../app/src/main/java/com/moying/app/PlayerStageOverlays.kt)|
|文本时钟、排版、弹幕调度|[VideoTextLayers](../../app/src/main/java/com/moying/app/VideoTextLayers.kt)、[SubtitleEngine](../../app/src/main/java/com/moying/app/SubtitleEngine.kt)、[DanmakuLayout](../../app/src/main/java/com/moying/app/DanmakuLayout.kt)|
|取样决策与执行|[VideoGlassCadence](../../app/src/main/java/com/moying/app/VideoGlassCadence.kt)、[VideoBackdrop](../../app/src/main/java/com/moying/app/VideoBackdrop.kt)、[VideoRefraction](../../app/src/main/java/com/moying/app/VideoRefraction.kt)|

## 技术选型

在 GitHub 比较过下列实现。视频折射继续使用项目已适配的 [AndroidLiquidGlass](https://github.com/Kyant0/AndroidLiquidGlass) 光学模型，保留原有 Apache-2.0 声明。保留项目已打包的 Compose 1.7.6 与 Media3 1.5.1，本轮未引入新的运行库、网络服务或权限。新增代码和资源仍可能改变 APK 体积。

|项目|与本次目标的关系|决定|
|---|---|---|
|[AndroidX Media](https://github.com/androidx/media) 和 [Compose Samples](https://github.com/android/compose-samples)，Apache-2.0，持续维护|现有播放器与声明式界面可直接使用，设备上可离线工作|继续沿用现有媒体时钟、状态和绘制层，避免在交互迭代中同时升级解码依赖|
|[Next Player](https://github.com/anilbeesetti/nextplayer)，GPL-3.0，持续维护|Kotlin 播放器的手势分区和轨道入口可供产品比较|只参考交互习惯，不合并其源码或引入另一个播放器|
|[DanmakuFlameMaster](https://github.com/bilibili/DanmakuFlameMaster)，Apache-2.0，维护较少|成熟的 Android 弹幕实践，主要面向 View|保留现有 Compose Canvas 与本地 XML 解析，避免额外的渲染层和包体开销|
|[Haze](https://github.com/chrisbanes/haze)，Apache-2.0，持续维护|支持 Compose 背景效果，视频 Surface 仍需单独获取画面|借鉴按需更新的思路，复用现有视频取样，避免两套模糊管线同时工作|

## 验证记录

在专用 Android 13 模拟器上用 90 秒本地 H.264 样片操作。样片含时间码、内嵌文字与两条带语言标记的静音 AAC 轨道。通过系统文件选择器导入两份 SRT 和 450 条 XML 弹幕，检查偏移、归零、横竖屏、音轨选择状态和双击跳转。选 15 秒后，上图中控制条从 00:00 移至 00:15，提示与控制条一致。静音样片只能验证音轨状态，不能据此判断音质。

- [单元用例](../../app/src/test/java/com/moying/app/PlaybackExperienceTest.kt)覆盖了边界定位、系统手势保留区、字幕重叠及去重、偏移、弹幕稳定性、遮挡恢复和玻璃频率切换。全项目 213 项通过，未跳过。
- [字幕像素回归](../../app/src/androidTest/java/com/moying/app/CaptionStageRegression.kt)通过 PixelCopy 获取实际绘制结果。320 × 362 dp 测试区域内，常规字号弹幕末行与主字幕首行的屏幕纵坐标分别为 1022、1077 px。改为 1.3 倍字号并加入 94 dp 模拟底栏后，弹幕末行、主字幕首行、译文末行、底栏起点分别为 804、871、1079、1118 px。独立弹幕回归中被跟踪的文字纵坐标从 187 到 187 px。
- 设备套件覆盖默认数据与片源、离线导航、弹幕行位、字幕布局、原生播放、双内核恢复、请求取消、海报加载、玻璃静止与动态切换、滚动帧。六种滚动场景的平均帧率在 56.0 至 60.3 fps 之间，单次场景的 P95 为 18.7 至 37.0 毫秒。恢复测试用本机 HTTP 服务模拟故障及 404。原生播放和恢复用的 45 秒视频生成参数见 [回归脚本](../../scripts/check-playback-scroll.ps1)。
- 正式包对照采用同一台模拟器、同一段本地视频，在横屏播放时重复五次显示和隐藏控件，采集 Android gfxinfo 的应用绘制帧统计。该指标包括动画、调度与模拟器负载，不能换算成视频丢帧率。实际高刷屏、长时间温升、在线匹配准确性、投屏与不同厂商的手势导航仍需独立验证。
