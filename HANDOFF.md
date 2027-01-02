# 墨映（Moying）开发交接文档 · HANDOFF

> **强制协作约定（所有开发者 / AI 代理必读）**：
> 1. **动手前先读本文件**，确认上一轮改动、已知红线与未完成事项，避免重复劳动或引入回归。
> 2. **每次修改本仓库代码并完成验证后，必须在下方「变更交接日志」最顶部追加一条记录**，写清楚：**日期、经手工具/人、版本号与提交、具体修改了哪些文件与功能、跑了哪些测试/实机验证、以及留给下一次交接的注意事项或待办**。
> 3. 本约定同步登记于 [AGENTS.md](AGENTS.md) 与 [GEMINI.md](GEMINI.md)。

---

## 不可触碰的设计与工程红线

1. **严禁破坏底栏实时液态玻璃折射（P0 红线）**：
   - `HomeScreen.kt` 的 `LazyVerticalGrid` 与 `HistoryScreen.kt` 的 `HorizontalPager` **绝不可使用外层 `Modifier.padding(bottom = ...)` 截断滚动视口**。必须保持全出血 `Modifier.fillMaxSize()`，仅通过内部 `contentPadding = PaddingValues(..., bottom = bottomPadding + ...)` 留出末排滚动安全距，这样海报与卡片才能流经悬浮底栏正下方供 `PageBackdrop` 实时折射。
   - `BottomNavigationScrim`（`AppShellOverlays.kt`）位于 `PageBackdropHost` 内部，必须保持极轻底部手势区羽化（`alpha <= 0.22f`、高度仅覆盖系统手势栏边缘），严禁再加覆盖整个底栏高度的高不透明纯色遮罩。
   - `Theme.NavGlass.ReadingVeil` 透明度必须保持清透（`<= 0.22f`，由 `PersonalCinemaTest.bottomDockReadingVeilStaysSheerForLiquidGlass` 单测守护），不要为了文字对比度糊厚纯色层，而应依靠轻柔文字微影与折射内棱保证 4.5:1+ 可读性。
   - 包含 `墨映周刊`（`JOURNAL`）在内的全部 13 款主题，底栏均统一采用真正的 AGSL 实时液态玻璃折射（周刊/纸媒主题仅保留其专属圆角、细腻纸墨描边与朱红透色选中胶囊，不再退化为实心方块）。
   - 底栏选中滑块内透镜的圆角必须与当前主题的 `Theme.Radius.Dock` 同心匹配（通过 `NAVIGATION_GLASS_SHADER` 的 `capsuleCornerRadius` uniform 与 `DOCK_CONTENT_SHADER` 的 `cornerRadius` uniform 同步传递，由 `PersonalCinemaTest.innerDockLensCornerMatchesPrintAndPillGeometry` 单测守护），严禁在着色器内硬编码 `capsuleHalf.y` 导致方圆角主题底栏方块底下透出椭圆形玻璃滑块。
2. **ColorOS 17 统一展开/收回物理动效**：
   - 全应用弹窗、搜索、设置、片源展开/收回统一遵循 `ColorOs17Motion` / `ColorOs17Dialog` 与单锚点形变协议（见 `v3.2.1` 提交 `1582a04`），切勿混回无阻尼生硬缩放或丢失 `CapsuleAnchorSlots`。
3. **发布与签名一致性**：
   - 详见 [AGENTS.md](AGENTS.md)，分发签名指纹必须保持 `6d4af550622f76eca753da11f804b01ddc4dde125e3370b467d81773defc0107`，切勿修改 `applicationId` 或丢失密钥库。

---

## 变更交接日志（按时间倒序，最新在最上）

### 2027-01-02 · Antigravity · 调轻桌宠微音效响度并移除拎起拖拽音效（`v3.6.3` · `versionCode = 227`）

**改动摘要**：
- 响应用户实机听感反馈（“声音小一些，提起来的时候那个声音有点烦”）：
  - [MomoSoul.kt](app/src/main/java/com/moying/app/MomoSoul.kt)：将 `MomoSfx` 全部 6 条音效增益从 `0.68–0.78` 统一下调约 7–8 dB 至 `0.28–0.34`（继续走 `USAGE_GAME` 媒体通道，戴耳机依旧清晰可听但柔和不刺耳）；
  - [MomoPet.kt](app/src/main/java/com/moying/app/MomoPet.kt) & [MomoActionPreview.kt](app/src/main/java/com/moying/app/MomoActionPreview.kt)：移除拎起墨墨（`onDragStart`）与动作预览 `LIFTED` 的音效触发，仅保留轻柔触觉与钟摆物理反馈；
  - [MomoPetTest.kt](app/src/test/java/com/moying/app/MomoPetTest.kt) & [app/build.gradle.kts](app/build.gradle.kts)：同步更新增益守卫区间（`0.22f..0.42f`），版本升至 `v3.6.3`（`versionCode = 227`）。

**验证记录**：
- `:app:testDebugUnitTest`（378/378 全通过）、`:app:compileDebugAndroidTestKotlin`、`:app:assembleRelease` 及 `scripts/release.ps1` 全链路核验通过。

---

### 2027-01-02 · Antigravity · 修复桌宠微音效戴耳机听不到问题 & 升级 6 条 Meowa 定制治愈风角色音效（`v3.6.2` · `versionCode = 226`）

**问题根因与修复**：
- 用户实机反馈「戴着耳机听不到桌宠音效，但系统录屏能录到」：
  1. 原 `MomoSoundBank` 使用 `AudioAttributes.USAGE_ASSISTANCE_SONIFICATION`，在 Android / ColorOS 下走系统按键音通道（`STREAM_SYSTEM`），手机静音/震动、关闭系统触摸音或蓝牙耳机只接管媒体流时会被耳机端静音，而系统内录直接抓取 `AudioFlinger` 混音因此可录到；
  2. 原离线合成音效仅 100–189ms 且在转码与 `SoundPool` 双重衰减后响度过低（约 -18 dB），易被蓝牙 A2DP 唤醒延迟吞掉；
  3. 首次打开设置开关时 `SoundPool` 异步加载未完成即调用 `play`，导致首声试听偶发丢失。

**本次修改的文件与具体改动**：
1. **Meowa 云端定制 6 条 44.1kHz 治愈/掌机风角色音效（共耗 14 积分，账号余 50 积分，画布 `proj_cf9d04317ac56165659001ff4ffc2fd4`，全部逐条听审验收）**：
   - [momo_jump.ogg](app/src/main/assets/momo/sfx/momo_jump.ogg)（马林巴轻盈起跳）、[momo_land.ogg](app/src/main/assets/momo/sfx/momo_land.ogg)（柔和木质轻落，原初版有杂音已重做并验收）、[momo_emote.ogg](app/src/main/assets/momo/sfx/momo_emote.ogg)（钢片琴/八音盒双音晶铃，用于比心/收藏/重逢与试听）、[momo_poke.ogg](app/src/main/assets/momo/sfx/momo_poke.ogg)（清脆气泡+卡林巴拨弦，用于戳戳/拎起）、[momo_pout.ogg](app/src/main/assets/momo/sfx/momo_pout.ogg)（木琴双音傲娇轻哼，新增）、[momo_surprise.ogg](app/src/main/assets/momo/sfx/momo_surprise.ogg)（钟琴上行惊喜叮咚，新增）；统一做去前导静音、`-1.5 dB` 真峰值限幅防蓝牙削波与平滑淡出，6 条总计约 72 KB。
2. **[MomoSoul.kt](app/src/main/java/com/moying/app/MomoSoul.kt)**
   - 将 `MomoSoundBank` 音频属性改为 `USAGE_GAME` + `CONTENT_TYPE_SONIFICATION`（走 `STREAM_MUSIC` 媒体通道，蓝牙/有线耳机与扬声器一致可听且不抢断视频焦点）；
   - 扩展 `MomoSfx` 为 6 态（新增 `POUT` / `SURPRISE`），消除双重音量衰减（统一 `0.68f–0.78f`）；
   - 新增 `pendingSfx` 机制：首次开启开关或刚冷启时若 `SoundPool` 尚未解码完，加载完成回调立即补播，彻底杜绝首声被吞。
3. **[MomoPet.kt](app/src/main/java/com/moying/app/MomoPet.kt)、[MomoActionPreview.kt](app/src/main/java/com/moying/app/MomoActionPreview.kt)、[MomoPreferences.kt](app/src/main/java/com/moying/app/MomoPreferences.kt) & [CinemaSettingsSearch.kt](app/src/main/java/com/moying/app/CinemaSettingsSearch.kt)**
   - 接入 6 态精细音效映射（抓起 `POKE`、傲娇 `POUT`、急滑/晃晕 `SURPRISE`、起跳 `JUMP`、落地 `LAND`、比心/收藏 `EMOTE`）；
   - 在设置「动作预览」中若已开启「桌宠微音效」，点播任意动作时同步试听对应专属音效；同步更新设置文案与搜索关键词（支持搜「耳机」「桌宠微音效」）。
4. **[MomoPetTest.kt](app/src/test/java/com/moying/app/MomoPetTest.kt) & [app/build.gradle.kts](app/build.gradle.kts)**
   - 校验全部 6 条 `MomoSfx` OGG 文件头与耳机可听增益区间（`0.55f..0.90f`）；版本升至 `v3.6.2`（`versionCode = 226`）。

**验证记录**：
- 6 条 Meowa 音效全部逐条人工听审，确认音色统一治愈、无杂音无爆音、真峰值留足蓝牙编码余量；
- `:app:testDebugUnitTest`（378/378 全部通过）、`:app:compileDebugAndroidTestKotlin`、`:app:assembleRelease` 与正式发布全链路核验通过。

**后续交接待办**：
- Meowa 账号当前余额 **50 积分**（画布 `https://meowa.ai/canvas?projectId=proj_cf9d04317ac56165659001ff4ffc2fd4`）。

---

### 2027-01-02 · Codex + Antigravity · 墨墨「动作衔接与物理灵动」：3 套 Meowa 720p 新微动作、脚步防滑、弹性钟摆与离线动作预览（`v3.6.1` · `versionCode = 225`）

**背景与接续说明**：
- Codex 在 `v3.6.0` 基础上用 Meowa 720p 补齐了「好奇歪头 / 打哈欠伸懒腰 / 双手比心」3 套动作（共耗 90 积分，账号余 64 积分），重构了步幅防滑、跳弧降重、待机呼吸眨眼节奏与设置内离线动作预览，但在逐帧收尾与测试发布前触达额度上限。
- Antigravity 接续完成全部 48 帧像素对齐与透明边缘人工质检，修复 `MomoIdleTest` 跨时段共享状态缺陷，并进一步落地 **120Hz 人偶物理弹性（挤压拉伸 + 拎起惯性钟摆 + 转身微重移）**、自然反应倍速、`STRETCH → SLEEP → STRETCH` 睡前三幕衔接、搜片/聊片探头弹簧探出及全量测试发布。

**本次修改的文件与具体改动**：
1. **Meowa 720p 新增 3 套无损像素动作（总计 15 套动作，账号余 64 积分，画布 `proj_cf9d04317ac56165659001ff4ffc2fd4`）**：
   - [momo_curious.webp](app/src/main/assets/momo/momo_curious.webp)（16 帧 128.4 KB，从 `IDLE` 起止无缝衔接：眨眼歪头指尖轻点脸颊，全部帧脚底严控 `y = 122`）
   - [momo_stretch.webp](app/src/main/assets/momo/momo_stretch.webp)（16 帧 114.8 KB，闭眼双臂高举舒展打哈欠伸懒腰并回到 `IDLE`）
   - [momo_heart.webp](app/src/main/assets/momo/momo_heart.webp)（16 帧 127.3 KB，眉眼弯弯双手胸前比心并柔和回正）
2. **[MomoIdle.kt](app/src/main/java/com/moying/app/MomoIdle.kt) & [MomoRhythm.kt](app/src/main/java/com/moying/app/MomoRhythm.kt)（新增）**
   - `MomoIdleBeats`：自然眨眼时长（闭眼 3 帧 50ms、睁眼随机停顿 165–420ms），按早/饭点/深夜/迷你播控影院态编排不重复待机小动作，且将「比心」严格保留给真实互动反馈；
   - `liftedMomoFrame`：拎起循环改走 `1..10` 帧避免 `11 → 0` 横向硬跳；`momoClimbFrames = (0..9) + 15` 跳过翻爬尾段 5 帧静态拖尾；`MomoRhythm` 防止切动作/滚动丢掉连动拍；
   - `MomoBounceImpulse` + `momoVolumePreservingScale`：脚底锚点体积守恒挤压/拉伸（起跳拉伸、落地缓冲挤压、拎起拉长、转身微重移）；
   - `MomoDragPendulum`：拎起拖拽 120Hz 阻尼谐振子钟摆（以衣领为支点随手指横移滞后摇摆、停手两拍内柔顺回正）。
3. **[MomoStage.kt](app/src/main/java/com/moying/app/MomoStage.kt) & [MomoPetInteraction.kt](app/src/main/java/com/moying/app/MomoPetInteraction.kt)**
   - 新增 `MomoWalkPlan` / `momoWalkPlan`（按实测半圈 26px 步幅与 450ms/步严格锁同步频与位移，消除走路脚滑）；
   - 优化 `evaluateMomoJumpArc`（扣除腾空帧内鞋底自抬高度，避免二次叠加过高弧线，且贴顶零越界）；`momoPatrolRange` 同步裁切祖先可见边界；`PetInput.handledReturnTick` 跨重建保留已问候场次。
4. **[MomoPet.kt](app/src/main/java/com/moying/app/MomoPet.kt)**
   - 接入 15 态精灵表、`transitionPeek` 双向翻爬无缝进出栏后（消除站立闪切探头）、120Hz 挤压拉伸与拎起惯性钟摆渲染；
   - 修复 `HEART / CURIOUS / POUT / SURPRISE / WAVE` 反应压缩过快问题，使收藏/重逢/首次双击戳戳均以自然节拍比心；深夜入睡前先播 `STRETCH`（打哈欠伸懒腰 + `💤`）再蜷身入睡，醒来再伸懒腰；
   - 搜片/聊片顶边 `MomoPanelPeek` 新增柔和弹簧探出动效，AI 回复完成切换 `HEART` 比心。
5. **[MomoActionPreview.kt](app/src/main/java/com/moying/app/MomoActionPreview.kt)（新增）、[MomoPreferences.kt](app/src/main/java/com/moying/app/MomoPreferences.kt) & [CinemaSettingsSearch.kt](app/src/main/java/com/moying/app/CinemaSettingsSearch.kt)**
   - 在「墨墨与隐私」新增可折叠离线「动作预览」卡（支持 15 套动作横向点选、参考落脚基准线与循环姿势两圈回正），并补充检索关键词。
6. **单测与版本**
   - [MomoIdleTest.kt](app/src/test/java/com/moying/app/MomoIdleTest.kt)、[MomoLandingTest.kt](app/src/test/java/com/moying/app/MomoLandingTest.kt)、[MomoRhythmTest.kt](app/src/test/java/com/moying/app/MomoRhythmTest.kt)（含体积守恒缩放与钟摆阻尼收敛测试）与 [MomoPetTest.kt](app/src/test/java/com/moying/app/MomoPetTest.kt)（15 套 WebP + 头像表 + 4 条 OGG 资产校验）；[app/build.gradle.kts](app/build.gradle.kts) 升至 `v3.6.1`（`versionCode = 225`）。

**验证记录**：
- 3 套新动作 48 帧全部通过 `curious_qa_all.png` / `stretch_qa_all.png` / `heart_qa_all.png` 人工逐帧质检（`y = 122` 全帧零偏移）。
- `:app:testDebugUnitTest`（378 项）、`:app:compileDebugAndroidTestKotlin`、`:app:assembleRelease` 与 `scripts/release.ps1` 全链路签名/Baseline Profile/回环 SHA-256 核验通过。

**后续交接待办**：
- Meowa 账号当前余额 **64 积分**（画布 `https://meowa.ai/canvas?projectId=proj_cf9d04317ac56165659001ff4ffc2fd4`），正好够再补 2 套 720p 动作；使用前记得先向用户确认动作方案与报价。
- 仍须严守 `MomoStageRegistry.geometryRevision` 不泄露至列表重组与液态玻璃底栏禁背面探头红线。

---

### 2027-01-02 · Antigravity · 墨墨「灵性进化」：操作因果、像素微情绪、生物钟、微音效与 3 套 Meowa 720p 新微表情（`v3.6.0` · `versionCode = 224`）

**背景与目标**：
- 用户在 `v3.5.0` 完成 UI 元素落脚点深度绑定后，希望进一步提升墨墨的“灵性”，并明确拍板一、二阶段全做：让动作从“随机计时器驱动”升级为**操作因果 + 注意力追随 + 傲娇小脾气 + 现实生物钟 + 熟片记忆共鸣 + 搜片/聊片探头合一**，同时补齐 `SLEEP / POUT / SURPRISE` 三套 720p 像素微表情与零积分 PlinkFX 像素微音效。

**本次修改的文件与具体改动**：
1. **Meowa 720p 新增 3 套无损像素微表情精灵表（共耗 120 积分，账号余 154 积分，画布 `proj_cf9d04317ac56165659001ff4ffc2fd4`）**：
   - [momo_sleep.webp](app/src/main/assets/momo/momo_sleep.webp)（16 帧 72.8 KB，`nano-banana-3` 原画 + `anim v2` 720p 循环，双手托腮蜷膝安睡轻点头，严丝合缝对齐 `y = 122`）
   - [momo_pout.webp](app/src/main/assets/momo/momo_pout.webp)（16 帧 121.4 KB，`nano-banana-3` 原画 + `anim v2` 720p 循环，双臂抱胸鼓嘴撇头轻跺脚，傲娇小脾气）
   - [momo_surprise.webp](app/src/main/assets/momo/momo_surprise.webp)（16 帧 118.8 KB，`nano-banana-3` 原画 + `anim v2` 720p 循环，瞪大眼睛张小嘴抬手呆毛直立微跳，惊吓/惊喜反应）
2. **免费离线 PlinkFX 像素微音效（0 积分，CC0，总计 16.8 KB）**：
   - 通过 `game-assets` 离线 `sfx/cli.mjs` 渲染并转码 4 条 22kHz 单声道 OGG：[momo_jump.ogg](app/src/main/assets/momo/sfx/momo_jump.ogg)、[momo_land.ogg](app/src/main/assets/momo/sfx/momo_land.ogg)、[momo_emote.ogg](app/src/main/assets/momo/sfx/momo_emote.ogg)、[momo_poke.ogg](app/src/main/assets/momo/sfx/momo_poke.ogg)，默认关闭，可在「墨墨与隐私」一键开启并即时试听。
3. **[MomoSoul.kt](app/src/main/java/com/moying/app/MomoSoul.kt)（新增）**
   - 实现现实生物钟 `MomoTimeMood` / `momoTimeMoodAt`（早/饭点/日间/深夜 23:30–05:59 自动放慢并偏爱蜷身打盹）；
   - 实现熟片亲和识别 `momoRecognizeLedgeAffinity`（收藏 `♥` / 聊过或观影日记 `✨` / 墨墨今日推荐 `🍿` / 悬疑推理 `🔍`）；
   - 实现双击连戳状态机 `MomoPokeTracker`（1 次开心招手 → 2 次俏皮闪星 → 3 次傲娇鼓嘴并躲到卡片背后玩躲猫猫）、拎起摇晃眩晕检测 `MomoDragShakeDetector`、48 小时久别重逢判定 `shouldTriggerMomoReunion`；
   - 实现 11 种 16×16 像素微情绪气泡 `MomoEmote`（`!`、`?`、`♥`、`💤`、`✨`、`💢`、`💫`、`♪`、`🍿`、`🎬`、`🔍`）与 `SoundPool` 节流微音效池 `MomoSoundBank`。
4. **[MomoPet.kt](app/src/main/java/com/moying/app/MomoPet.kt)、[MomoStage.kt](app/src/main/java/com/moying/app/MomoStage.kt)、[MomoPetInteraction.kt](app/src/main/java/com/moying/app/MomoPetInteraction.kt)**
   - 升级 `MomoPetAction` 为 12 态，新增 `LEDGE_SLEEP` / `REACTING` 模式与头顶无字像素微情绪浮层（有文本气泡时自动避让）；
   - `observePetInput` 在不消费任何触摸事件前提下增加点击坐标追踪与高速甩屏脉冲检测；
   - 落地全套操作因果与灵性行为：起跳前转头预判瞄准停顿（`!` / `?`）、点击追视线与 2.6 秒停留好奇凑近、高速甩屏站在卡片上慌张稳身（`SURPRISE`）、拎起摇晃落地小眩晕（`💫`）、双击戳戳互动与三连戳傲娇躲猫猫（`POUT` + `💢` → `LEDGE_PEEK`）、收藏即时比心庆祝、迷你播放器开播主动跳顶吃爆米花陪看、48 小时久别害羞探头重逢、看片返回温柔致意、以及观影里程碑场记板彩蛋；
   - 触感严格克制：仅在用户主动抓起/空投落定/双击戳戳/收藏等用户交互触发微触觉，自主玩耍期间绝不无故震动；
   - 导出轻量 `MomoPanelPeek` 组件供搜片与聊片面板顶边探头联动。
5. **UI 影片语义标注与搜片/聊片探头合一**：
   - [CinemaHome.kt](app/src/main/java/com/moying/app/CinemaHome.kt) & [HomeScreen.kt](app/src/main/java/com/moying/app/HomeScreen.kt)：为本周精选、续播大卡、续播条的 `momoLedge` 补充 `movieId / movieTitle / movieGenres`；
   - [MainActivity.kt](app/src/main/java/com/moying/app/MainActivity.kt)：向 `MomoPet` 传入 `miniPlayerPlaying`、`postPlayerReturnTick`、`milestoneCount` 与 `diaryMovieIds`；
   - [SearchPanel.kt](app/src/main/java/com/moying/app/SearchPanel.kt)：在搜片结果面板与墨墨个人影院顶边叠加 `MomoPanelPeek`（输入时 `?`、检出时 `✨`、思考时 `?`、搜源时 `🔍`、回复完成挥手比心 `♥`，不触碰顶行胶囊与 ColorOS 17 展开/收回几何）；
   - [MomoPreferences.kt](app/src/main/java/com/moying/app/MomoPreferences.kt) & [CinemaSettingsSearch.kt](app/src/main/java/com/moying/app/CinemaSettingsSearch.kt)：新增「像素微音效」开关与关键词检索，并更新双击戳戳手势说明。
6. **[MomoPetTest.kt](app/src/test/java/com/moying/app/MomoPetTest.kt) & [app/build.gradle.kts](app/build.gradle.kts)**
   - 新增 `soulfulnessClockPokeShakeAffinityEmotesAndSfxAssetsAreValid` 全面单测（含 12 套 WebP 精灵表、头像表与 4 条 OGG 音效头校验）；版本升至 `v3.6.0`（`versionCode = 224`）。

**验证记录**：
- 3 套新微表情动画 48 帧全部通过 `sleep_qa_all.png` / `pout_qa_all.png` / `surprise_qa_all.png` 人工逐帧质检（128×128 1:1 像素网格、透明底干净、`y = 122` 严丝合缝）。
- `:app:testDebugUnitTest`：**366/366 全部通过**（`failed=0, skipped=0`）；`:app:compileDebugAndroidTestKotlin` 与 `:app:assembleRelease` 正式签名包构建通过，经 `scripts/release.ps1` 完成 `aapt`、`apksigner`、Baseline Profile、远端标签、回环 SHA-256 与 `update.json` 全链路核验。

**后续交接待办**：
- `MomoPet` 中的点击/拖拽/双击热区与 `MomoStageRegistry` 零重组约束已继续严格保持，后续不要把 `geometryRevision` 泄露到列表 Composable；
- Meowa 账号当前余额 **154 积分**（画布 `https://meowa.ai/canvas?projectId=proj_cf9d04317ac56165659001ff4ffc2fd4`）。

---

### 2027-01-02 · Antigravity（联合 `gpt-6-astra xhigh` 架构评审）· 墨墨桌宠深度绑定 UI 平台系统 & 4 套 Meowa 720p 新动作（`v3.5.0` · `versionCode = 223`）

**背景与方案调研**：
- 用户需求：让墨墨桌宠与应用内 UI 元素深度绑定，实现跨栏抛物线跳跃、坐栏晃脚、栏顶漫步、钻到栏后像悬崖边趴着一样探头及翻爬上栏，同时提供「自然悠闲 / 活泼好动」两档活跃度设置。
- 开源与架构评审：调研了 GitHub 上的 `hushino/akimeji-shimeji-and-padorus`、`Kohei-SAWADA/floating-pet-android` 与 Compose `onGloballyPositioned` 无重组坐标追踪模式；经本地 `codex` MCP 调用 `gpt-6-astra`（`xhigh`）完成一次性架构评审，落地了以下关键护栏：
  1. 区分真实未裁切顶边（`localToRoot`）与祖先裁切可见区（`boundsInRoot`），杜绝滚过顶边时站到虚拟裁切线；
  2. 通过 `pageId + generation` 严格隔离 `HorizontalPager` 离屏页与复用节点；
  3. 拆离 `scrollBusy`（保持实时贴栏跟随、仅暂停新决策）与 `transitionBusy`（切页撤回固定底栏），不再将迷你播控条归入禁用条件，反而将其登记为可落脚平台；
  4. `allowPeekBehind` 默认关闭，仅在不透明、轴对齐、高度/平直宽度足够的大卡片启用（严禁在透明液态玻璃底栏、轮播拖动期、大圆角薄胶囊背后藏身）；
  5. 单一 `actionToken` 动作控制器彻底消灭旧 `finally` 回写瞬移，交互热区严格限定在接触点上方绝不抢卡片点击；
  6. 统一 128×128 接触锚点契约（`IDLE/WALK/JUMP/PEEK/CLIMB` 共享 `GROUND_Y = 122`，`SIT` 臀部接触线 `SEAT_Y = 108` 让双脚自然垂过栏顶 14px）。

**本次修改的文件与具体改动**：
1. **Meowa 720p 新增 4 套无损像素精灵表（共耗 154 积分，账号余 274 积分，画布 `proj_cf9d04317ac56165659001ff4ffc2fd4`）**：
   - [momo_jump.webp](app/src/main/assets/momo/momo_jump.webp)（16 帧 132 KB，`anim skeleton` `jump_8ccad0e1` 原地屈膝起跳/腾空/着陆缓冲，`SE` `chibi` 2.2）
   - [momo_sit.webp](app/src/main/assets/momo/momo_sit.webp)（16 帧 47 KB，`anim skeleton` `sit_idle` 3/4 坐姿双腿下垂，`SE` `chibi` 2.2）
   - [momo_peek.webp](app/src/main/assets/momo/momo_peek.webp)（16 帧 61 KB，`tools edit` `nano-banana-3` 精绘扒边原画 + `anim v2` 720p 循环，双手锁定 `y = 122` 顶边、指尖垂过前缘 4px、眨眼眯眼笑与呆毛轻晃）
   - [momo_climb.webp](app/src/main/assets/momo/momo_climb.webp)（16 帧 79 KB，`anim v2` 720p 首尾帧过渡 `peek_at_ground → master_at_ground`，双手撑边用力翻爬起身、零跳变落回 `y = 122` 站立）
2. **[MomoStage.kt](app/src/main/java/com/moying/app/MomoStage.kt)（新增）**
   - 实现 `MomoActivityLevel`（`RELAXED` / `LIVELY`）、`MomoLedgeKind`、`MomoLedgeSnapshot`、`MomoContactAnchor`、`MomoStageRegistry` 与轻量 `Modifier.momoLedge(...)`；
   - 实现 `C¹` 恒定重力抛物线 `evaluateMomoJumpArc`、圆角内缩漫步边界 `momoPatrolRange`、拖拽正下方吸附 `pickMomoDropTarget`、自主跨栏目标挑选 `pickMomoNextJumpTarget` 与滚动离屏撤离 `pickMomoSafeRetreatLedge`。
3. **[MomoPet.kt](app/src/main/java/com/moying/app/MomoPet.kt) & [MomoPetInteraction.kt](app/src/main/java/com/moying/app/MomoPetInteraction.kt)**
   - 升级 `MomoPetAction` 为完整 9 态精灵表；在 `MomoPetSettings` 持久化并监听 `activityLevel`；
   - 重写为根坐标系统一空间 + 单一 `actionToken` 控制器（`EDGE_IDLE / LEDGE_IDLE / LEDGE_WALK / LEDGE_SIT / LEDGE_PEEK / CLIMBING / JUMPING / DRAGGING / DROPPING`）；
   - 通过订阅 `stage.geometryRevision` 在绘制/偏移阶段实现 120Hz 同帧卡片跟随与自动安全跳伞，不触动首页/片库列表重组；
   - 绘制层对 `LEDGE_PEEK` 与早期 `CLIMBING`（`climbProgress < 0.36f`）采用圆角 `ClipOp.Difference` 反向遮罩（保留 `topY + 6/128` 扒边指尖带），并叠加随跳高淡出的柔和接触阴影；
   - 拖拽松手支持空投落到正下方任意可见栏顶；热区收缩在接触点上方，坐姿垂腿下方点卡片零误触。
4. **UI 平台挂接与设置入口**：
   - [MainActivity.kt](app/src/main/java/com/moying/app/MainActivity.kt)（提供 `LocalMomoStage` 与 `LocalMomoPageId`，全屏挂载 `MomoPet` 并拆分 `scrollBusy / busy`）、[Components.kt](app/src/main/java/com/moying/app/Components.kt)（`global-dock`）、[BottomGlassDock.kt](app/src/main/java/com/moying/app/BottomGlassDock.kt)（`global-mini-player`）、[HomeScreen.kt](app/src/main/java/com/moying/app/HomeScreen.kt)（分类栏、续播大卡、推荐分栏）、[CinemaHome.kt](app/src/main/java/com/moying/app/CinemaHome.kt)（本周精选、紧凑续播条）、[AiDailyPicks.kt](app/src/main/java/com/moying/app/AiDailyPicks.kt)（墨墨今日推荐）、[CinemaLibrary.kt](app/src/main/java/com/moying/app/CinemaLibrary.kt)（我的影院头卡）、[HistoryScreen.kt](app/src/main/java/com/moying/app/HistoryScreen.kt)（片库切换栏、统计卡与顶部 3 张历史卡）；均不改动 `PageBackdropHost` 与底栏液态玻璃 Z 轴。
   - [MomoPreferences.kt](app/src/main/java/com/moying/app/MomoPreferences.kt) & [CinemaSettingsSearch.kt](app/src/main/java/com/moying/app/CinemaSettingsSearch.kt)：新增「活跃度：自然悠闲 / 活泼好动」分段开关与检索关键词。
5. **[MomoPetTest.kt](app/src/test/java/com/moying/app/MomoPetTest.kt) & [app/build.gradle.kts](app/build.gradle.kts)**
   - 新增 `jumpArcStartsAndLandsExactlyOnTargetLedgesWhileRespectingSafeTop` 与 `ledgeClipGuardPeekEligibilityDropAndSafeRetreatBehaveStrictly` 单测，并自动校验全部 10 张 `assets/momo/*.webp` 无损精灵表；版本升至 `v3.5.0`（`versionCode = 223`）。

**验证记录**：
- `:app:testDebugUnitTest`：**365/365 全部通过**（`failed=0, skipped=0`）；`:app:compileDebugAndroidTestKotlin` 与 `:app:assembleRelease` 正式签名包构建通过，经 `scripts/release.ps1` 完成 `aapt`、`apksigner`、Baseline Profile、远端标签与回环 SHA-256 核验。
- 全部 4 套新动作已通过 `jump_qa_all.png` / `sit_qa_all.png` / `peek_qa_all.png` / `climb_qa_all.png` 逐帧人工质检，确认无绿边、无裁头、与 `y = 122` / `y = 108` 接触线严格对齐。本次无在线 ADB 设备，后续插机实测建议重点检查：120Hz 惯性滚动卡片跟手度、翻页切台、跳跃中拖起、点击坐姿垂腿下方打开卡片、以及液态玻璃底栏折射是否完全无损。

**后续交接待办**：
- `MomoStageRegistry` 严禁在 `HomeScreen` / `HistoryScreen` 组合阶段读取 `geometryRevision`（只允许 `MomoPet` 内部读取），避免滚屏触发整页重组。
- `allowPeekBehind = true` 仅可用于不透明大卡片；切勿在透明液态玻璃底栏或迷你播控胶囊上开启。
- Meowa 账号当前余额 **274 积分**（画布 `https://meowa.ai/canvas?projectId=proj_cf9d04317ac56165659001ff4ffc2fd4`）。

---

### 2027-01-02 · Codex · 墨墨图文回复、表情与可调字号（`v3.4.8` · `versionCode = 222`）

源码提交 `0abacf4bfd92cd697ce540ae052239cd3c1db500`，安装包 `moying-3.4.8.apk` 共 20237297 字节，SHA-256 为 `b071b7e65c6b2be543c8a54c23823adb58a3b7b7c36b64af8a6f17c51c675666`。沿用分发签名。更新入口与发布附件一致。

- `AiContext.kt`、`MomoPetVoice.kt`、`AiCompanionMode.kt` 允许按场景使用 emoji 或颜文字。聊天和看剧共享轻量排版提示，沿用用户自定义人设、剧透偏好与剧情依据要求。桌宠和画面短评继续使用简短纯文本。
- `AiChatPane.kt`、`AiConversation.kt`、`MomoReplyBlocks.kt`、`MomoReplyText.kt` 让流式回答和历史回答共用段落、标题、重点、引用、列表和片名高亮。长段落只在自然句尾分隔。保留原始对话和搜片提取，继续过滤工具标记。播放器空会话提供人物关系和时间线提问。
- `MomoAnswerDiagram.kt` 用 Compose 原生文本、布局和局部绘制显示时间线、人物关系和影片对比。标题单占一行，数据行用「- 标签｜说明」。长名字在窄屏或较大字号时竖排，不完整的数据保留为可读文字，不加载外部图像。
- `MomoPreferences.kt`、`MomoReplyStyle.kt`、`CinemaSettingsSearch.kt` 加入可搜索的「回复字号」和本地图示预览。提供紧凑 14/22、标准 16/26、大字 18/29 sp 三档字号与行高，跟随系统缩放。独立保存字号，不改用户人设。版本见 `app/build.gradle.kts`。
- 选型参考 GitHub 的 android/compose-samples、mikepenz/multiplatform-markdown-renderer 和 patrykandpatrick/vico。三者均为 Apache 2.0、近年有更新。这里只需有限的文本标记和非数值图示，复用现有 Compose AnnotatedString、Canvas 和 Layout 更适合实时对话，不引入完整 Markdown 引擎、图表库或额外网络服务，Media3 保持不变。
- 新增 `MomoReplyBlocksTest.kt`。连同 AiContextTest、MomoVoiceAndOpeningTest 共 32 项通过，正式构建、签名、GitHub 标签和附件回下载校验通过。PJA110 真机从 3.4.7 覆盖升级并打开「墨墨与隐私」的本地预览，确认三档字号即时切换、加粗、emoji 换行、人物关系图箭头和文字显示，已恢复默认标准档。没有使用模拟器。
- 下次注意同步维护提示词、解析规则和预览。不要把富文本标记写回历史副本，也不要让流式排版影响思考区。未调用真实 DeepSeek 验证模型遵循率。R8 的 Kotlin 元数据解析警告仍存在。

### 2027-01-01 · Codex · 搜索荐片、桌宠避让、聊片首屏与玻璃和开场优化（`v3.4.7` · `versionCode = 221`）

源码提交 `220a804fa6551c2b3d097019e6c44157ffbe5eac`，正式包 `moying-3.4.7.apk` 共 20219277 字节，SHA-256 为 `b2dc6533f650bed7198a4254b4b6cb92e74a8ce678de8cd86a2e5097e7f10a7f`。沿用原分发签名，更新入口与发布附件一致。

- `MomoPetClearance.kt`、`MomoPet.kt`、`MomoPetInteraction.kt`、`MainActivity.kt` 增加按窗口坐标避让的逻辑。`HomeScreen.kt`、`CinemaHome.kt`、`HistoryScreen.kt`、`AiDailyPicks.kt`、`SignatureThemes.kt` 在关键控件登记与释放边界。优先沿原边缘找最近空位，另一侧也放不下时暂时隐藏。自动避让不覆盖用户拖放的偏好，行走和避让中不接管点击。
- `HomeState.kt`、`SearchPanel.kt`、`MomoPetInteraction.kt`、`MainActivity.kt` 按片源和修订号保留最多 240 部未筛选的首页候选，搜索和分类不会冲掉它。没有首页快照时，打开墨墨才按需补一页，旧请求不能写入新片源。压缩影片缓存时保留候选 ID，仍过滤已看和负反馈。
- `InkOpening.kt`、`InkPigment.kt` 保留原相机、景深、立体倒角、六层光环及穿越播放孔。侧壁按转正角度递减重复绘制，天空和透明孔改为分区合成，AGSL 对孔内外明确区域跳过曲线交点计算。保留低版本 Canvas 路径。
- `AiChatPane.kt` 分离开场白和有消息的滚动状态。无消息从顶部显示，有消息才跟随流式回复。
- `NavigationGlassEffect.kt`、`NavLiquidGlass.kt`、`BottomGlassDock.kt`、`CinemaDock.kt` 为标签和迷你播放器局部做亮度校正，并保留低版本回退。继续使用 PageBackdrop、全出血滚动、原棱边与胶囊圆角，未提高 ReadingVeil 或底部遮罩透明度。
- `app/build.gradle.kts` 升版，`MomoPetTest.kt`、`MomoRecommendationPoolTest.kt`、`MomoVoiceAndOpeningTest.kt` 覆盖遮挡、片源切换、搜索后推荐及侧壁细分。调研了 GitHub 上的 android/compose-samples、android/nowinandroid、android/performance-samples 和 Kyant0/AndroidLiquidGlass（Apache 2.0）。沿用项目现有 Compose、Canvas 和 AGSL 实现，避免新增依赖与网络服务，Media3 版本不变。
- 验证结果为 44 项定向测试通过，正式 R8 构建、包名、版本、签名及 GitHub 草稿回下载校验通过，已核对公开附件。PJA110 真机后台用系统 RuntimeShader 编译本版玻璃与隧道 AGSL 并校验新增参数，通过后已清理临时检查包。手机前台在使用中，未覆盖安装、未做前台界面和帧间隔复测，未使用模拟器。3.4.6 曾在 90 Hz 下采得 192 个呈现间隔中有 14 个超过 18 ms，本版尚无同条件数据。
- 交接注意事项：新增边缘操作请沿用 `petObstacle()`。以后检查玻璃时用亮色海报在按钮下滚动，保持各主题的折射。开屏对比请单独采 SurfaceFlinger 的 BLAST 实际呈现时间，同刷新率下比较，避免同时录屏。R8 仍有旧版已有的 Kotlin 元数据解析警告，后续可在专门的构建工具升级中处理。

### 2027-01-01 · Antigravity · 修复开屏动画末段掉帧卡顿（AGSL 单通道隧道着色器 + 精准 6 平面裁切 + 120Hz 高刷保持 + 退场任务错峰，`v3.4.6` · `versionCode = 220`）

**背景与根因**：
用户反馈「开屏动画后面几帧有些卡」。按 60/120Hz 逐帧模拟 `InkOpening.kt` 几何尺度并结合主线程冷启动时序，定位到 4 处叠加瓶颈：
1. **末段 Skia 巨型曲边路径与粗描边爆炸**：`t = 0.78~0.985` 镜头加速穿越播放三角洞时，`face` 被 `matrix` 放大至 `6,000~16,000 px`，`edgeLight`/`innerLip` 等曲边描边随之放大到 `100~330 px`；同时 `passage()` 每帧重建 `wall`（全屏 `EVEN_ODD` 挖洞）并 `transform` 改写 6 个 `wallLine` 曲边路径 × 双描边（含 `38 px` 宽外晕），导致 Skia 路径缓存 0% 命中并触发 CPU 描边/软件遮罩回退。
2. **圆近似裁切过晚**：旧 `inkPastViewport` 按半径 `5.2` 估算内切圆，在竖屏 `1264×2780` 上直到 `scale = 293.6` 才退出，而实际三角洞在 `scale = 229.2` 已完全越出四角，导致末段多画 3~5 帧全离屏巨型路径，且 `star` 与外层 M 轮廓离屏后仍持续绘制。
3. **120Hz LTPO 降频与 VSync 排程抖动**：`InkSurface` 未调用 `Surface.setFrameRate` 保持无缝高刷，ColorOS 触控升频约 2 秒到期时容易在末段降到 60Hz；且 `frames.postFrameCallback` 在 `unlockCanvasAndPost` 之后才注册，贴近 VSync 边界易掉半帧。
4. **冷启动后台定时器与退场唤醒撞车**：`MainActivity.kt` 的 `delay(2000L)` 前台检查更新与 `delay(2500L)` 追剧刷新恰好落在开屏 `2.0~2.47s` 最后几帧；退场瞬间 `LocalPageActive`、`animateAmbient`、`GlassLight` 传感器循环与 `SurfaceView` 销毁同帧触发。

**本次修改的文件与具体改动**：
1. **[InkPigment.kt](app/src/main/java/com/moying/app/InkPigment.kt)**
   - 新增 `@RequiresApi(33)` 的 `InkTunnel` 单通道 AGSL `RuntimeShader`：采用严格解析的 3 线段 + 3 二次贝塞尔射线求交（0 误差匹配 `aperture` 原始路径），通过 `BlendMode.SRC` 一次 GPU `drawRect` 绘制 `sky`、隧道渐变壁、全部 6 层双晕光环、远端透明挖孔与青色光边，并在外层 M 轮廓离屏后接管 `bevel` 与 `enamel`/`edgeLight`/`innerLip` 前面层（末段完全零 `drawPath`、零全屏 `CLEAR`）；内部空洞像素早期剪枝（`dFar < -span * 0.035`）直接返回透明；并在首帧暗场预热编译 PSO，杜绝切入时编译卡顿。
2. **[InkOpening.kt](app/src/main/java/com/moying/app/InkOpening.kt)**
   - 新增精确 6 平面凸包内六边形裁切 `inkAperturePastViewport`、外层 M 轮廓离屏判定 `inkOuterFacePastViewport` 与星芒离屏判定 `inkStarPastViewport`（保留原 `inkPastViewport` 签名兼容单测）。
   - `InkSurface` 新增 API 30+/31+ 无缝高刷请求 `Surface.setFrameRate(..., CHANGE_FRAME_RATE_ONLY_IF_SEAMLESS)`、在 `lockHardwareCanvas` 前注册下一帧 VSync 回调，并通过 `surfaceLock` + `surfaceActive` 严格保护 `surfaceDestroyed` 不与正在提交的硬件画布竞态。
   - `drawStrands` 剔除完全离屏的流光线段；API < 33 回退路径改用稳定 `aperture` + `c.concat(matrix)` 与屏幕裁切洞 `frontCutout`，同样消除巨型外轮廓描边。
3. **[MainActivity.kt](app/src/main/java/com/moying/app/MainActivity.kt)**
   - 将追剧自动刷新、前台更新检查与启动旧包清理门控到 `!opening` 之后执行，避免在开屏最后 500ms 抢占 CPU/网络与触发首页重组。
   - 新增 `pageActiveReady` 错峰状态：开屏结束后延迟 2 帧再唤醒 `LocalPageActive`、`AppBackground` 氛围动画与 `GlassLight` 重力监听，随后依次挂载桌宠（+4 帧）与相邻页预加载（+8 帧），让 `SurfaceView` 退场帧完全轻载。
4. **[MomoVoiceAndOpeningTest.kt](app/src/test/java/com/moying/app/MomoVoiceAndOpeningTest.kt) & [app/build.gradle.kts](app/build.gradle.kts)**
   - 新增 `exactApertureAndOuterFaceCullingRetiresFinalFramesCleanly` 单测覆盖竖/横屏 6 平面裁切、描边余量、外轮廓 M 凹谷与星芒离屏判定；版本升至 `v3.4.6`（`versionCode = 220`）。

**验证记录**：
- `:app:testDebugUnitTest`：**352/352 全部通过**（`failed=0, skipped=0`）；`:app:compileDebugAndroidTestKotlin` 与 `:app:assembleRelease` 正式签名包构建通过，经 `scripts/release.ps1` 完成 `aapt`、`apksigner`、Baseline Profile、远端标签与回环 SHA-256 核验。
- Python 离线逐帧渲染校验 `ink_tunnel_preview.png` 核对了 `t = 0.87 / 0.925 / 0.955` 三帧与原 Canvas 渐变、圆角和光环一致，且逐行复核了 `TUNNEL_SHADER` 全部 `smoothstep` 参数顺序符合 Adreno SkSL 规范。本次仍无在线 ADB 设备，下次连上手机建议冷启动实测观察末段帧间隔。

**后续交接待办**：
- AGSL `TUNNEL_SHADER` 内所有 `smoothstep(edge0, edge1, x)` 必须严格保证 `edge0 < edge1`（Adreno GPU 对反向区间属于未定义行为），修改着色器后务必复核。

---

### 2027-01-01 · Antigravity · 修复滑屏一次桌宠消失 & Meowa 720p 3D 骨骼走路动画升级（`v3.4.5` · `versionCode = 219`）

**背景与根因**：
1. 用户反馈 `v3.4.4` 中「滑动一次页面墨墨桌宠就消失了」。排查定位到双叠加根因：
   - **致命 Compose 状态短路 Bug**：`ScrollNavigationState.isMoving` 原本读取非 Compose 状态的普通变量 `lastScrollAt` 与 `SystemClock.uptimeMillis()`，而 `MainActivity.kt` 中 `MomoPet` 的 `busy()` 将 `scrollNavigation.isMoving` 放在 `||` 首位。页面滑动一次触发重组时 `isMoving` 返回 `true` 并短路跳过 `dockGrid.isScrollInProgress` 等后续状态订阅，`MomoPet` 命中 `if (busy()) return` 提前返回；90ms 后滑动停止却无任何 Compose 状态通知触发重组，导致桌宠永久消失（同样也影响 `rememberGlassLight`）。
   - **滚动卸载体验问题**：`MomoPet` 在 `busy()` 时直接 `return` 卸载整只桌宠，导致滚动、翻页、弹轻提示或迷你播控存在时反复闪没。
2. 用户要求用 `meowa-skills` 优化走路动画，替代 `v3.4.3` 基于待机首帧切腿拼接的程序化步态。

**本次修改的文件与具体改动**：
1. **[ScrollNavigationState.kt](app/src/main/java/com/moying/app/ScrollNavigationState.kt)**
   - 将 `isMoving` 改为真正的 Compose 可观察状态 `mutableStateOf(false)`，滚动开始置 `true`，经 `CoroutineStart.LAZY` 启动的 `returnJob` 在静置 90ms 后（以及 `configure` / `dispose` / 同句柄 `finally` 中）无竞态地置回 `false`，彻底消除短路后永不重组的缺陷。
2. **[MomoPet.kt](app/src/main/java/com/moying/app/MomoPet.kt) & [MainActivity.kt](app/src/main/java/com/moying/app/MainActivity.kt)**
   - **滚动不消失、仅暂停自主散步与气泡**：移除 `MomoPet` 内 `if (busy() || !windowFocused) return` 的硬卸载逻辑；新增纯函数 `shouldPauseMomoAutonomousBehavior(...)`，在滚动、翻页、轻提示、迷你播控或失焦时保持墨墨稳稳停留在屏边，仅立即收起气泡与中止散步（若正走在屏幕中间则自动贴回就近边缘，绝不遮挡海报）；`dropOffCandidate` / `pendingRestoreBackup` / `showOverlayPermissionGuide` 三个模态遮挡条件移至 `MainActivity.kt` 外层显示判断；使用 `rememberUpdatedState(busy)` + `derivedStateOf` 确保切换首页/片库后始终追踪当前网格滚动状态。
   - **接入 Meowa 16 帧走路精灵表**：`MomoPetAction` 新增 `WALK("momo/momo_walk.webp", 16, 95L)`，优先加载 Meowa 渲染的 16 帧走路图集（`momoWalkingSheet` 退为异常兜底），按 16 帧内置 2 组完整步态匹配步幅与横向移动速度防滑步，散步抵达对侧边缘后同步持久化停靠边。
3. **[app/src/main/assets/momo/momo_walk.webp](app/src/main/assets/momo/momo_walk.webp)**
   - 使用 Meowa `anim skeleton`（`female_walk_a4b00b21`、2.2 头身 `chibi`、`side` 0°、`SE` 3/4 微侧视角、`720p` 像素模式 + `--remove-bg standard`，42 积分，账号余 68 积分）生成 16 帧透明走路动画，经 Pillow 按 `GROUND_Y = 122` 与 `momo_idle.webp` 实现单像素级脚底基线与 112px 高度对齐，无损压缩为 89 KB WebP（`2048×128`）。
4. **[MomoPetTest.kt](app/src/test/java/com/moying/app/MomoPetTest.kt) & [app/build.gradle.kts](app/build.gradle.kts)**
   - 新增 `scrollingOrBusyPausesAutonomousStrollWithoutUnmountingPet` 单测，`bundledMeowaLosslessSpriteSheetsAndAvatarsArePresentAndValid` 自动覆盖校验全部 6 张 `assets/momo/*.webp`；版本升至 `v3.4.5`（`versionCode = 219`）。

**验证记录**：
- `:app:testDebugUnitTest`：**351/351 全部通过**（`failed=0, skipped=0`）。
- `:app:compileDebugAndroidTestKotlin` & `:app:assembleRelease`：正式签名包构建通过（APK 20.2 MB，内含全部 6 张 `assets/momo/*.webp`），并由 `release.ps1` 完成 `aapt`、`apksigner`、Baseline Profile、远端标签与回下载校验。
- 像素质检：通过 `momo_walk_qa_all.png` 逐帧检查 16 帧透明边缘无绿边杂色，通过 `momo_walk_aligned_qa.png` 核对 `idle f0` 与 `walk f0/f1/f4` 同脚底红线对齐零跳变。本次无在线 ADB 设备，后续连接手机时可顺手实机观察一次滑屏留存与横穿散步速度。

**后续交接待办**：
- 新 Meowa 账号当前画布 `https://meowa.ai/canvas?projectId=proj_cf9d04317ac56165659001ff4ffc2fd4`，剩余 **68 积分**；如需继续扩展动作（如打瞌睡或拍场记板），直接复用 `01_output_0.png` 与 `GROUND_Y = 122` 对齐流程即可。
- 严禁再将非 Compose 状态的时钟/标志位直接读入 `busy()` 短路条件或用 `if (busy()) return` 卸载桌宠。

---

### 2027-01-01 · Codex · 个性化主动气泡与开场退场优化（`v3.4.4` · `versionCode = 218` · `01812d7`）

- `MomoPetVoice.kt`、`MomoPetSuggestions.kt` 和 `MomoPetInteraction.kt` 复用本机候选筛选，最多取 3 部近期作品和 4 条与话题有关的观影、口味及默契记忆，沿用 `aiCorePersonaPrompt`。不读取原始对话和生活心境，不发送媒体地址、字幕或画面。点击人物时接上这句气泡或查看本机选定的影片，模型不能执行操作。
- `MomoPet.kt`、`MomoPreferences.kt`、`CinemaSettingsSearch.kt`、`AiKeyDialog.kt` 增加默认关闭的「DeepSeek 主动气泡」及费用说明。请求前预约额度，取消和失败也计数，独立于展示频控，均为每天最多 3 次、间隔至少 20 分钟。暂停记忆或关闭参考最近时停止主动搭话。
- `DeepSeekClient.kt` 共享已有快速请求构造和响应解析，气泡使用 8 秒超时，手势中断或退出时取消请求。调研 GitHub 的 OkHttp（Apache-2.0）、aallam/openai-kotlin（MIT）、android/compose-samples 与 android/performance-samples（Apache-2.0）。沿用项目已有 OkHttp、Kotlin 协程和 Choreographer，减少额外依赖和请求，兼容现有 Compose 与 Media3。仅主动开启后访问原有 DeepSeek 端点。
- `InkOpening.kt` 在后段按实际帧时钟更新，正对镜头时直接缩放平移，三角形包住视口后裁去外层与多余光环，全透明时立即结束。`MainActivity.kt` 将桌宠和相邻页预加载分别错开 2 帧与 6 帧。`app/build.gradle.kts` 递增版本。
- 验证包括新增的 `MomoVoiceAndOpeningTest.kt` 与原有 3 组桌宠测试，共 11 项。Release 通过 aapt、apksigner、远端标签和 APK 回下载校验。SHA-256 为 `f270d9cadb1b524b384b16b3ea31b43fd124c7da6d13d7442790bca328e4122c`。R8 仍有 Kotlin 元数据解析警告，未改构建工具链。无在线实机，未启动模拟器，未使用私人密钥发起真实请求。下次有设备时关注冷启动最后 300 毫秒的帧间隔和实际生成的口吻。

---

### 2027-01-01 · Codex · 墨墨散步与主动搭话（`v3.4.3` · `versionCode = 217` · `adf320c`）

- 在 3.4.2 精灵表的基础上，`MomoWalk.kt` 后台按原画像素分层绘制并缓存八帧步态。`MomoPet.kt` 保留四套原动作、拖动吸边和长按隐藏，停手 8–13 秒后首次散步，两次出发间隔至少 60 秒，减少动态效果或低功耗时不走动。
- `MainActivity.kt` 和 `MomoPetInteraction.kt` 只在应用内观察手势。滑动、面板、键盘和播放时让开，行走和气泡均无点击处理器，站定后人物区域可点。主动搭话仅在前台空闲时展示约 7 秒，间隔至少 20 分钟，每天最多 3 次。本地只为去重记录日期、时间、计数和当天的短标识。
- `MomoPetSuggestions.kt` 从最近 30 天内的观看记录中选题，结合集数进度、题材、演员、记忆偏好和不感兴趣反馈，排除本机视频、直播和已看片的重复推荐。`SearchPanel.kt` 点击人物预填聊天或由主界面打开详情，不自动发送、播放或请求模型。
- `AiConversation.kt`、`AiChatPane.kt` 记住搜片聊天的「参考最近」开关。关闭参考最近或暂停观影记忆时不主动搭话。`MomoPreferences.kt` 和 `CinemaSettingsSearch.kt` 加入两个独立开关和搜索词。`app/build.gradle.kts` 递增版本。
- 调研 GitHub 的 android/compose-samples（Apache-2.0）、android/nowinandroid（Apache-2.0）、danmeyy/DesktopPet（MIT）和 SpriteView-KMP。优先沿用维护中的 Compose 原生协程与 Canvas、现有动画图集和本机推荐逻辑，减少常驻层和依赖，无新增联网、系统悬浮权限、运行库或媒体资源，不改动 Media3 和底栏玻璃。
- 已查看实际 Kotlin 像素算法的步态帧，定向运行 `MomoPetTest`、`MomoPetSuggestionsTest`、`PetScheduleTest`，共 8 项通过。正式包通过 aapt、apksigner、标签指向和远程下载校验，APK SHA-256 为 `d4eb93eb674ae2c0954bb564b317f549e20ffa0ba2cf4bfac3b58278d6b2cbc3`。ADB 未发现在线实机，按用户偏好未用模拟器。R8 仍报与 3.4.1 同类的 Kotlin 元数据解析警告，本次未变更工具链。下次有实机时优先看滚动避让、步幅和点击气泡旁人物的体验。更换少女原画时请同步检查 `MomoWalk.kt` 对应的衣袖、膝踝分层坐标。

---

### 2027-01-01 · Antigravity · 墨墨二次元像素少女（Meowa 精绘 4 态帧动画）、熟面孔去重轮换 & 竖屏精简透明陪看气泡（`v3.4.2` · `versionCode = 216`）

**背景与需求**：
1. 用户反馈陪看模式「熟面孔提醒」总是重复说同一个人；
2. 用户希望竖屏下陪看气泡更小、字号不变、更透明不遮挡视频内容；
3. 用户安装 `Meowa-AI/meowa-skills`（`game-assets` v2026.12.29.3）并授权使用免费试用积分，将 `v3.4.1` 的 32×32 像素墨滴升级为真正高精度的 **128×128 虚拟二次元像素少女「墨墨」** 及 4 套丝滑透明帧动画。

**本次修改的文件与具体改动**：
1. **[app/src/main/assets/momo/](app/src/main/assets/momo/)（5 张无损透明 WebP，共 ~517 KB）**
   - 使用 Meowa Pixel V2（`char_128_chibi_side`，20 积分）生成 4 套 128×128 同角色二次元像素少女母图（`0` 半透明脏边），再用 Meowa Anim V2（`--style-mode pixel --resolution 480p --frames 16 --remove-bg standard`，4×20=80 积分，余 10 积分）渲染 4 套透明动画，经 Pillow 统一脚底基线（`GROUND_Y = 122`）与朝向对齐并裁剪 `lifted` 为 12 帧纯悬空循环，压缩为无损 WebP 精灵表：`momo_idle.webp`（16 帧）、`momo_wave.webp`（16 帧）、`momo_popcorn.webp`（16 帧）、`momo_lifted.webp`（12 帧）及 `momo_avatars.webp`（4 张 64×64 动态表情半身像）。
2. **[MomoPet.kt](app/src/main/java/com/moying/app/MomoPet.kt)**
   - 升级桌宠为 `84.dp` 渲染的 128×128 二次元像素少女，新增 `MomoSpriteBank` 进程级 IO 线程懒加载缓存（`inScaled = false` 严守整数像素锐度 + `FilterQuality.None`），贴手机左/右边缘零分配水平镜像朝向片单；日常待机按 `IDLE → WAVE → POPCORN` 编排，拖动时即时切 `LIFTED` 悬空晃脚循环、松手吸边后开心招手一轮；保留 48×48 程序化像素少女兜底与 `LocalReducedMotion` / `lowPower` / 失焦静止省电策略。
   - 新增可复用的 `MomoPixelAvatar(mood = IDLE|WAVE|POPCORN|CLAPPER)`，供陪看气泡与「墨墨与隐私」设置页共用。
3. **[AiCompanionMode.kt](app/src/main/java/com/moying/app/AiCompanionMode.kt) & [PlayerScreen.kt](app/src/main/java/com/moying/app/PlayerScreen.kt)**
   - **修复熟面孔重复说同一个人**：在 `AiCompanionPrefs` 持久化「本作品已播报演员表（跨集/切屏/重进播放器不重置）」与「24 小时跨片演员冷却队列 + 轮换计数」；`AiCompanionEngine.findFamiliarActorOverlap` 新增 `franchiseBaseKey()` 过滤同系列续集/分季与粤语/国语同片不同源，收集全部不重复重合演员并按轮换种子切换（不再死锁在第一主演），全部在冷却期则静默返回 `null`；同时从 `PlayerScreen` 陪看协程 key 中移除 `AiMemoryStore.generation` 并将 `lastCompanionSpokeAt` 跨集保持，避免发聊天或切集重置陪看冷却。
   - **竖屏精简透明陪看气泡**：新增 `resolveCompanionBubbleSpec(compactPortrait)`，保持正文 `Theme.Type.Caption` 与标签 `Theme.Type.Micro` **字号完全不变**；竖屏下最大宽由 `310dp` 收窄至 `216dp`、内边距与行距收紧、正文最多 2 行、背景透明度由 `85%` 降至 **`42%`**（横屏 `56%`）并配柔和文字阴影防亮画面发虚，竖屏控件显出时自动右移避让左上返回键；气泡头像升级为随触发场景变表情的 `MomoPixelAvatar`。
4. **[MomoPreferences.kt](app/src/main/java/com/moying/app/MomoPreferences.kt) & [CinemaSettingsSearch.kt](app/src/main/java/com/moying/app/CinemaSettingsSearch.kt)**
   - 「墨墨与隐私 → 观影搭子」开关旁新增 44dp 像素少女头像预览，标题更新为「像素少女桌宠」，设置搜索同时兼容「像素桌宠 / 像素少女 / 二次元」。
5. **[MomoPetTest.kt](app/src/test/java/com/moying/app/MomoPetTest.kt) & [AiMomoAgentTest.kt](app/src/test/java/com/moying/app/AiMomoAgentTest.kt) & [.gitignore](.gitignore) & [app/build.gradle.kts](app/build.gradle.kts)**
   - 更新并新增资产头校验、熟面孔续集/音轨过滤与多演员轮换/冷却单测、竖屏精简透明气泡规格单测；`.gitignore` 新增 `.env` 防密钥误提交；版本升至 `v3.4.2`（`versionCode = 216`）。

**验证记录**：
- `:app:testDebugUnitTest`：**342/342 全部通过**（`failed=0, skipped=0`）。
- `:app:compileDebugAndroidTestKotlin` & `:app:assembleRelease`：正式签名构建通过，APK 内确认打包全部 5 张 `assets/momo/*.webp`（总计 ~517 KB，APK 20.1 MB）。
- **一加真机 `74a39eb6` 实测**：已覆盖安装 `v3.4.2` 并截屏确认：深色墨映周刊首页上 128×128 像素少女站立与用户实操拖动时的 `LIFTED` 悬空晃脚姿态均像素锐利、无绿边杂色、无闪退（`logcat` 零异常）；底栏液态玻璃与方圆角内透镜完全保持未受影响。

**后续交接待办**：
- Meowa 账号当前仍剩 **10 积分**试用额度，项目画布位于 `https://meowa.ai/canvas?projectId=proj_bf1690d9b88a5e26e207968977a4be25`；如需继续扩展第 5 套动画（如 `#4` 拍电影场记板或打瞌睡），直接基于该画布母图沿用 `128×128` 脚底对齐管线即可。

---

### 2027-01-01 · Codex · 墨流穿场与像素墨墨（v3.4.1，versionCode 215，源码提交 `2cfc6fb`）

- `InkOpening.kt` 改用透明 SurfaceView 与独立绘制线程，由 Choreographer 驱动。开场中的首页仍可取首屏数据，`MainActivity.kt` 暂停背后的主题调色、倾斜光效、补充请求和片库预取，保留退出、轻点跳过和系统减少动态效果。复用启动器轮廓，加厚投影侧壁，镜头对准播放三角后沿纵深绘制内壁、光环与光迹，远端透出真实首页。`InkPigment.kt` 在 Android 13 以上用随流场移动的纹理绘制墨流，低版本沿用原生矢量路径。
- `MomoPet.kt` 是原创 32×32 透明像素墨滴，7 个姿态，支持眨眼、招手、拖动吸边、记住位置和长按隐藏。只在墨映浏览页面出现，不需系统悬浮权限。`CapsulePanel.kt` 与 `MainActivity.kt` 为它保留独立的搜索面板锚点。`MomoPreferences.kt` 和 `CinemaSettingsSearch.kt` 提供「墨墨与隐私 → 观影搭子 → 像素桌宠」开关和设置搜索。
- `MomoMotion.kt`、`BottomGlassDock.kt`、`Components.kt` 让手机和平板上的墨墨入口使用琉璃光球与按压反馈，省电和失焦时停动，保留既有主题与液态玻璃采样。`app/build.gradle.kts` 更新版本。
- GitHub 调研 [Android 性能示例](https://github.com/android/performance-samples)、[Compose 样例](https://github.com/android/compose-samples)、[Filament](https://github.com/google/filament)（Apache 2.0）和 [DesktopPet](https://github.com/danmeyy/DesktopPet)（MIT），2026 年 12 月均有更新。用平台 Canvas、AGSL 及 Compose 手势，避免引入引擎、在线模型或系统悬浮服务。未更改 Media3 和播放器接管逻辑。
- `MomoPetTest` 2 项和 `PersonalCinemaTest` 10 项通过。OnePlus PJA110（Android 16）实机覆盖升级，在独立显示区域录屏。在 1080×2340 的 60 fps 上限录屏中，前 0.6 秒最大帧间隔从 3.4.0 的 94.6 ms 降至 53 ms，前 2.5 秒的 P95 从 33.7 ms 降至 25 ms。已检查墨流、图标、穿场、首页桌宠与光球。实机主屏随后打开墨映，独立显示区域的录屏没有捕获点击后的面板，未再打断主屏验证拖动和长按。帧间隔来自编码录像，不能等同于所有设备的渲染耗时。未跑模拟器或低版本设备回归。Release 构建、包名、签名、标签和 APK 回下载均已核验，19568644 字节，SHA-256 `4a1dc32c6148ed9c57d06ae398399fc8fe82d187f88a83d1aca6e6cab4f3d99d`。同步 `update.json`。

### 2027-01-01 · Codex · 墨流开场、小盒同步和墨墨助手（v3.4.0，versionCode 214，源码提交 `c83e7bc`）

- `DefaultSourceFeed.kt`、`SourceImport.kt`、`TvBoxMovieRepository.kt` 和 `SourceImportPanel.kt` 沿用小盒 /v1 到 vip.json 的映射。启动优先读成功缓存或 APK 的 34 个入口。前台延后 4.5 秒检查，成功后间隔 6 小时，失败至少间隔 15 分钟，自动拒绝不足上次三分之一的残缺清单。仅接收 CMS、受限 XBPQ 和直播地址。按地址合并，保留手动导入 ID 与删除记录，清空全部时暂停自动同步。后续注意小盒域名或直连路径变更仍需更新映射。
- `AiAppTools.kt`、`MomoShortcuts.kt`、`MomoCompanion.kt`、`AiChatPane.kt`、`AiConversation.kt`、`CinemaLobby.kt` 支持同步和查询片源、按《片名》操作、指定集数、按题材挑片、主动记住和查看口味、回顾当前片段。跨源搜片保留先返回的结果，暂停记忆时不写入。不配置 API 时，回顾只展示已有台词与同集进度前的问题。
- `InkOpening.kt`、`MainActivity.kt`、`AndroidManifest.xml`、`res/values/styles.xml`、`res/values-v31/launch.xml`、`res/drawable/ink_seed.xml` 复用启动器原始矢量轮廓。四股墨流、透视立体侧面和三角负形开场覆盖真实首页，支持轻点跳过和系统禁用动画。保留全出血视口及底栏实时折射。`app/build.gradle.kts` 更新版本。
- 参考 [Now in Android](https://github.com/android/nowinandroid) 的本地优先、[Compose Samples](https://github.com/android/compose-samples) 的绘制和 [Gallery](https://github.com/google-ai-edge/gallery) 的助手交互。以上项目为 Apache 2.0，近期有更新。评估 [Lottie Android](https://github.com/airbnb/lottie-android) 后采用原生 Canvas 投影，方便透出动态首页。沿用现有 Kotlin 协程和 Media3 接口，不新增运行库、模型或动画下载。
- `DefaultSourceFeedTest`、`AiMomoAgentTest` 与 `TvBoxConfigNormalizerTest` 共 18 项通过。实机 OnePlus PJA110（Android 16）覆盖安装，独立显示区域确认「我的片源」显示已同步、35 项含本地，开场用录屏核对。降低穿场重复绘制后，最终原速录屏 1.75–2.39 秒区间最大帧间隔约 33 毫秒，0.5 秒附近仍有一次 95 毫秒间隔。实机已从底栏打开墨墨，新快捷入口在墨墨首页下方。未做模拟器回归、付费模型调用或逐站播放。Release 构建、应用 ID、分发签名、GitHub 标签与 APK 回下载均已核验，附件 19556275 字节，SHA-256 `8c30b677175c4ee83ad0cfa81c1dd7f9ed560629129b347ec253a20e15c62f13`。发布后同步 `update.json`。

### 2027-01-01 · Codex · 小盒默认片源（v3.3.4，versionCode 213，源码提交 `f63d3e8`）

- `app/src/main/assets/TvBoxSources.json` 改用[小盒单仓](https://xh.159e.cn/v1)对应的 `https://xh.159e.cn/vip.json` 快照。火狐采集与豪华采集同址，合并后保留豪华采集。内置 25 个 CMS、8 个 XBPQ 规则地址和 1 个直播目录。西瓜资源排首位。沿用现有导入器和仓库的格式，未引入依赖或加载第三方 Jar。
- `app/build.gradle.kts` 更新版本。`xh-` 前缀用于区分新旧内置站和手动导入项，沿用按地址排除已删除站点、合并导入项和恢复选中的逻辑。未修改收藏、观看历史或导航栏。片源清单随 APK 更新，规则与直播内容仍从各自地址读取。
- `TvBoxConfigNormalizerTest` 3 项通过。23 个 CMS 返回列表，西瓜资源首页 20 项均有播放地址。7 个规则地址可读取，直播目录含 29 个分组。独播影院 404、芒果采集 500、艾旦采集 403，按用户给定清单保留，后续更新快照时复核。未连接 ADB 设备，未做逐站播放或模拟器回归。
- Release 构建成功，已核对应用 ID、版本、分发签名与 APK 内片源表。GitHub 标签指向源码提交，附件 19537722 字节，SHA-256 为 `184a294a13ee18baee136b36dea1757e0095b0bba96545e4bec344a59ee6ec46`。发布后同步 `update.json`。

### 2026-12-31 · Codex · 导航栏优化（v3.3.3，versionCode 212，源码提交 `605c6a8`）

- `CinemaDock.kt`、`Components.kt`、`BottomGlassDock.kt` 统一了手机底栏和平板侧栏页签。底栏按窗口可用宽度分配四个入口，宽屏居中。选中图标切换为实心，动漫图标保留原有图形。文字随滑块插值，支持回顶提示、减少动态效果和读屏操作。墨墨与搜索保留独立的展开锚点。
- `MainActivity.kt`、`HistoryScreen.kt` 让片库查找时底栏纵向拖动与回顶跟随当前结果网格，退出后保留原列表滚动位置。不可把临时网格写进浏览记录。
- `NavLiquidGlass.kt` 调整普通主题选中透镜的透色。保持 3.3.2 的滚动采样、遮罩、内外透镜同心圆角及周刊纸墨边框。`app/build.gradle.kts` 更新版本。
- 参考 UI UX Pro Max、[Now in Android](https://github.com/android/nowinandroid) 的导航状态组织和 [AndroidLiquidGlass](https://github.com/Kyant0/AndroidLiquidGlass) 的玻璃组件。两者使用 Apache-2.0 许可，均有近期维护。沿用项目既有 Compose 与 AGSL 实现，未引入新依赖或网络服务，未改播放器。
- `PersonalCinemaTest.kt`、`GlassDynamicsTest.kt` 和 `Moying3PolishTest` 的双页导航用例共 15 项通过。对比度覆盖 12 款主题的深浅基色和影院氛围的 HSV 色样，JVM 无法直接执行 Android 海报取色接口。动态海报的每帧对比度与平板硬件仍需另行抽查。
- 正式构建、签名及 GitHub 附件回读通过。APK 共 19,537,525 字节，SHA-256 为 `910b4b280bfd70c9d7f9d1a1e84941190473c2445ae482fa850c941bc72280b7`。真机覆盖安装后提取的 APK 与发布包校验值一致。手机正在使用，未接管前台进行交互验收。未运行模拟器。
- 后续调整时请保留双页签和两个独立操作的语义，优先核对窄屏、大字体、搜索退出位置和面板收回锚点。3.3.1 和 3.3.2 历史日志中的 APK 摘要与发布附件有差异，两版正式附件均与对应版本的 `update.json` 相符，历史校验以发布附件为准。

---

### 2026-12-31 · Antigravity · 修复方圆角主题底栏内透镜透出椭圆滑块（`v3.3.2` · `versionCode = 211`）

**背景与根因**：
用户在 `v3.3.1` 真机验收 `墨映周刊` 浅色主题时反馈 **「隐约能看到方块底下的椭圆形玻璃滑块」**。排查定位到两处着色器硬编码：
1. `NavigationGlassEffect.kt` 的 `NAVIGATION_GLASS_SHADER` 在 `if (capsuleRefraction > 0.0)` 选中透镜分支中将圆角硬编码为 `capsuleHalf.y`（完整半圆椭圆），导致静息态（`RestLensStrength = 0.46f`）与滑动时均在 `墨映周刊` / `胶片档案` / `票根` / `首映剧场` 的方圆角选中框底下折射出椭圆气泡与圆弧高光。
2. `DockContentLens.kt` 的 `DOCK_CONTENT_SHADER` 同样硬编码 `min(extent.x, extent.y)`，导致拖拽抬起时前景文字放大透镜按椭圆边界畸变。

**本次修改的文件与具体改动**：
1. **[NavigationGlassEffect.kt](app/src/main/java/com/moying/app/NavigationGlassEffect.kt)**
   - 新增 `resolveDockCapsuleCornerPx(...)` 与 `resolveShaderCapsuleCornerRadius(...)` 纯函数：9 款胶囊主题保持半圆胶囊，`墨映周刊`（5dp→3dp）、`胶片档案`（4dp→2dp）、`首映剧场`（15dp→13dp）、`票根`（17dp→15dp）严格同心贴合外框圆角。
   - 为 `NavigationGlassEffect.update(...)`、`Api33NavigationGlassEffect`（含 `previousCapsuleCornerRadius` 缓存判等）、`bindNavigationGlassUniforms(...)` 及 `NAVIGATION_GLASS_SHADER` 新增 `capsuleCornerRadius` uniform，将内透镜 `sdRoundedRect`、`catalogLens`、`catalogHighlight` 三处全部改为 `capRadius = min(capsuleCornerRadius, min(capsuleHalf.x, capsuleHalf.y))`。
2. **[DockContentLens.kt](app/src/main/java/com/moying/app/DockContentLens.kt)**
   - 为 `Modifier.dockContentLens`、`DockContentLens.effect` 与 `DOCK_CONTENT_SHADER` 新增 `cornerRadius` uniform 与通用圆角矩形 SDF/法线计算，胶囊主题数学等价不变，方圆角主题拖拽放大也严格沿方圆角贴合。
3. **[NavLiquidGlass.kt](app/src/main/java/com/moying/app/NavLiquidGlass.kt)**
   - 底栏外框圆角统一由 `Theme.Radius.Dock` 驱动（覆盖周刊/胶片档案/票根/首映剧场），并将 `sampleCapsuleCorner` 同步传入 `effect.update(..., capsuleCornerRadius = ...)` 及 `.dockContentLens(..., cornerRadius = ...)`。
4. **[PersonalCinemaTest.kt](app/src/test/java/com/moying/app/PersonalCinemaTest.kt)**
   - 新增 `innerDockLensCornerMatchesPrintAndPillGeometry` 单测，锁定方圆角主题同心收敛、胶囊主题静息/抬起不变形与合法裁剪边界。
5. **[app/build.gradle.kts](app/build.gradle.kts)**
   - 版本号递增至 `v3.3.2`（`versionCode = 211`）。

**验证记录**：
- `:app:testDebugUnitTest`：**327/327 全部通过**（`failed=0, skipped=0`）。
- `:app:compileDebugAndroidTestKotlin`：编译通过。
- `:app:assembleRelease`：正式签名包构建通过（APK SHA-256 `d79e1db2a683427d25290ebe5ad8f8bfd73382a9e2d6ff955750a6909cbc160e`），已覆盖安装至一加真机 `74a39eb6`：
  - `logcat` 零 `RuntimeShader` / `AGSL` 编译错误与崩溃；
  - 实机首页与片库 1:1 放大截图对比 `v3.3.1` 确认：方块底下的椭圆形玻璃滑块已 100% 消失，内层折射透镜与高光严丝合缝贴合 `3dp` 方圆角选中框，同时保留通透的实时液态玻璃折射。

**后续交接待办**：
- 若后续新增自定义圆角的风格主题，只需在 `Theme.Radius.Dock` 定义外框圆角，底栏外层与内层 AGSL 双透镜都会自动同心适配，无需额外改 Shader。

---

### 2026-12-31 · Antigravity · 底栏液态玻璃修复 & 墨映 3.3 验收补全（`v3.3.1` · `versionCode = 210`）

**背景与排查结论**：
复核 Codex 在 `v3.2.2`（`839ba60`）与 `v3.3.0`（`685af29`）中落地的「墨映 3.3 个人影院」全部改动，确认主体 7 大块已大部分实现，但定位到导致用户反馈 **「底栏背景遮挡导致液态玻璃效果几乎没有了」** 的 4 个叠加根因，以及若干细节缺口，本次一并修复补全。

**本次修改的文件与具体改动**：
1. **[HomeScreen.kt](app/src/main/java/com/moying/app/HomeScreen.kt)**
   - 移除 `LazyVerticalGrid` 外层 `.padding(bottom = (bottomPadding - Theme.Space.Section).coerceAtLeast(0.dp))` 视口裁剪，恢复全出血 `Modifier.fillMaxSize()` + `contentPadding(..., bottom = bottomPadding + Theme.Space.Medium)`，让首页海报与推荐卡片流畅滚过底栏下方触发实时折射，同时末排和「换一批」滚到底后完全避开底栏与搜索按钮触控区。
2. **[HistoryScreen.kt](app/src/main/java/com/moying/app/HistoryScreen.kt)**
   - 移除 `HorizontalPager` 外层 `.padding(bottom = (bottomPadding - Theme.Space.Page).coerceAtLeast(0.dp))` 视口裁剪，恢复全出血滚动；将 `HISTORY`、`FAVORITES`、`OFFLINE` 三个分页 `LazyVerticalGrid` 的 `contentPadding.bottom` 还原为 `bottomPadding + Theme.Space.Medium`（历史管理态保留 `+ 76.dp` 批量条空间）。
3. **[AppShellOverlays.kt](app/src/main/java/com/moying/app/AppShellOverlays.kt)**
   - 将 `BottomNavigationScrim` 从覆盖整个底栏高度的高不透明纯色遮罩（`52%–90%`）收缩为仅护住系统手势条底沿的极轻羽化（`navBottom + 28.dp`，深色 `0.22f` / 浅色 `0.16f`），不再提前糊死 `PageBackdrop` 采样的海报色彩。
4. **[Theme.kt](app/src/main/java/com/moying/app/Theme.kt)**
   - 将 `Theme.NavGlass.ReadingVeil` 从厚重的 `0.54f`（深）/ `0.64f`（浅）调清透至 `0.12f`（深）/ `0.16f`（浅），恢复晶莹通透的 AGSL 双透镜折射与边缘色散观感。
5. **[NavLiquidGlass.kt](app/src/main/java/com/moying/app/NavLiquidGlass.kt)**
   - 取消 `usesPrintNavigation`（墨映周刊 / 胶片档案 / 票根）对 AGSL 实时液态玻璃的短路禁用，全部 13 款主题底栏均启用真实实时折射；纸媒主题继续通过 `cornerRadii` 保留 `Theme.Radius.Dock` 精致圆角、细腻纸墨外框与朱红透色选中胶囊。
6. **[Components.kt](app/src/main/java/com/moying/app/Components.kt) & [BottomGlassDock.kt](app/src/main/java/com/moying/app/BottomGlassDock.kt)**
   - 统一底栏「首页 · 片库 · 墨墨 · 搜索」四个入口的图标尺寸（统一为 `Theme.BottomTabsGlass.IconSize`）、垂直间距与文字字号/基线，修复墨墨光球 `28dp` 导致标签基线偏低的问题；恢复克制的可读文字微影（深色 `0.36f` / 浅色 `0.72f`）；滚动收束 `dockScale` 从 `0.95f` 调整为更柔和稳定的 `0.98f`。
7. **[LibraryHeader.kt](app/src/main/java/com/moying/app/LibraryHeader.kt)**
   - 片库顶部搜索入口明确统一标注为「搜索片库」，与底部全局「搜索」清晰区分。
8. **[AppearancePanel.kt](app/src/main/java/com/moying/app/AppearancePanel.kt)**
   - 在「外观」设置页列表顶部增加独立的「墨墨与隐私」入口卡片（显示搭子称呼与本机记忆条数），与顶部快捷入口和设置搜索相互呼应。
9. **[PersonalCinemaTest.kt](app/src/test/java/com/moying/app/PersonalCinemaTest.kt)**
   - 新增 `bottomDockReadingVeilStaysSheerForLiquidGlass` 单测，防止后续改动再次给底栏液态玻璃叠厚遮罩。
10. **[HANDOFF.md](HANDOFF.md) · [AGENTS.md](AGENTS.md) · [GEMINI.md](GEMINI.md)**
    - 新建持久交接文档并写入强制交接规范。

**验证记录**：
- `:app:testDebugUnitTest`：**326/326 全部通过**（含新增 `PersonalCinemaTest.bottomDockReadingVeilStaysSheerForLiquidGlass`）。
- `:app:compileDebugAndroidTestKotlin`：编译通过。
- `:app:assembleRelease`：正式签名包构建通过（SHA-256 `b61e803b37a61d334e5f5593df99aac5ee4c668912f94d2202c2d21ff50c0f7c`），已覆盖安装至一加真机 `74a39eb6` 并实机截屏前后对比确认：
  - 首页与片库底部滚动海报完整流经悬浮底栏正下方，实时 AGSL 双透镜折射与边缘光学色散清晰可见，不再出现平截死底；
  - 底栏「首页 · 片库 · 墨墨 · 搜索」四项图标高度与文字基线像素级齐平；
  - 片库顶部搜索明确显示「搜索片库」。

**后续交接待办**：
- 若后续需要进一步增强首页顶部极简感，可在不破坏 `HomeGlassActions` ColorOS 17 展开锚点的前提下微调顶栏片源胶囊宽度与字重。
- 如调整任何页面的 `LazyVerticalGrid` / `HorizontalPager` 底部间距，务必遵守上方红线，只调 `contentPadding.bottom`，绝不加外层 `Modifier.padding(bottom = ...)`。

---

### 2026-12-31 · Codex · 墨映 3.3 个人影院（`v3.3.0` · `685af29` / `08d3bfa`）

**已落地功能（由 Antigravity 逐文件复核）**：
- **首页**：接着看卡片新增背景海报渐变并把 `1/5` 替换为圆点指示 `ResumePageDots`（`CinemaHome.kt` / `HomeScreen.kt`）；周刊轮播高度略微收紧；「墨墨今天想给你看」从文字列表升级为三张带海报卡片 `CinemaShelf`（点海报进影片、点片名看理由，`AiDailyPicks.kt` / `CinemaShelf.kt`）。
- **底栏**：整合为「首页 · 片库 · 墨墨 · 搜索」四入口并补齐文字标签与滚动微收束（`BottomGlassDock.kt` / `Components.kt`）；但外层 `padding(bottom = ...)` 裁剪造成了底栏液态玻璃失效（已在上方 `2026-12-31 Antigravity` 轮次修复）。
- **播放器**：画面顶部胶囊精简为仅显示清晰度（点按展开「更多」查内核、解码、缓冲、网速与下集预载，`PlayerStageOverlays.kt` / `PlayerScreen.kt` / `PlayerOverlayPanels.kt`）；控制区重构为三排且触控区统一 ≥48dp，音轨/弹幕设置/投屏等收入「更多」（`PlayerControls.kt`）；选集前置到「剧情与演职员」上方（`PlayerDetailSection.kt`）。
- **墨墨**：新增独立观影助手主页 `CinemaLobby.kt`（时段问候、三张可播放海报、5 大场景入口、底部输入框常驻）；顶部清空/记忆/人设/密钥收进 `MomoPreferences.kt`；`MomoOrb` 扩展为 6 态动效（待机/思考/搜索/回复扩散/陪看/减少动效，`MomoMotion.kt` / `AiChatPane.kt`）。
- **片库**：新增年度统计与横向票根/日记/年度报告入口 `CinemaLibrary.kt`；支持历史紧凑列表与海报墙切换（`HistoryScreen.kt`）；收藏夹升级为多海报叠放封面 `CollectionCover`（`CinemaShelf.kt`）；已看完记录隐藏进度条并高亮完成态（`ScrollGlassContainer.kt`）。
- **设置与搜索**：新增设置关键词搜索 `CinemaSettingsSearch.kt`、独立「墨墨与隐私」子页、高级设置分组默认折叠（`AppearancePanel.kt` / `AppearanceControls.kt`）；搜索页历史记录默认最多 2 行并支持展开/收起，扩大输入区并把历史芯片触控高度提升至 48dp（`SearchPanel.kt`）。

---

### 2026-12-30 · Codex · 墨墨入驻底栏与安全快捷操作（`v3.2.2` · `839ba60` / `ad18344`）

- 将墨墨入口接入底栏与侧轨，新增本地快捷操作 `MomoShortcuts.kt` 与动态光球基础实现 `MomoMotion.kt`，强化记忆库开关、自动推荐开关与跨源播放安全边界（含 `AiMomoAgentTest.kt`）。

---

### 2026-12-30 · Antigravity · ColorOS 17 展开收回物理动效统一（`v3.2.1` · `1582a04` / `6c33ae0`）

- 修复片库设置收回锚点错位与搜索按钮收回末帧变方问题，全应用弹窗与悬浮面板展开收回统一至 `ColorOs17Motion` / `ColorOs17Dialog` 零过冲物理弹簧，317/317 JVM 单测 + 一加实机 8x–10x 慢放逐帧验收通过。
