# 墨映 Android 设计宪法（DESIGN.md）

本文档结合全局 `apple-design` 技能（Apple HIG）与墨映 Android 的实际产品气质，定义本项目的视觉与交互底线。凡是新增页面、重构卡片或微调动效前，均先对照本清单自检。

## 1. 产品设计主张（Thesis）
- **核心定位**：把追剧与观影体验做成「有光学纵深、有物理弹性、零黑屏割裂」的现代 Android 影音空间。
- **标志性语言**：以实时 AGSL 液态玻璃折射（底栏滑块、片库切换器、悬浮控制与玻璃卡片）和物理弹簧转场为记忆点；内容海报与视频画面始终是视觉主角。

## 2. 墨映对 Apple HIG 的定制取舍（项目优先规则）
`apple-design` 提供了严谨的无障碍、层级、排版、动效与视频交互基准，但在以下 4 点以墨映产品偏好为准：
1. **液态玻璃丰满度**：Apple 原版 HIG 偏保守地建议少用玻璃；墨映允许在卡片、片库切换器、全屏锁屏/暂停浮钮等核心控件上充分呈现 `CatalogGlassStyle.SCROLL` 液态玻璃质感，前提是**全应用统一可调参**（接入 `GlassArea` 高级微调），禁止残留不可调参的 `CatalogGlassStyle.DEFAULT` 灰块。
2. **避免大长宽比扁矩形**：避免 > 5:1 的细长扁条卡片或通栏扁按钮；优先使用饱满圆角卡片（`20–32dp`）、胶囊按钮（`Theme.Radius.Pill`）与舒适留白。
3. **无跳变与零黑屏转场**：海报放大进播放页时，目标区先黑底承接、落地瞬间接管海报并维持至视频首帧渲染完成再淡出；面板收起还原锚点时禁止闪回默认占位文案（如「片源」）。
4. **Android 平台原生习惯优先**：允许应用内深浅模式与主题套装切换；切回桌面自动小窗默认关闭、按需开启；悬浮小窗优先走自绘可调大小且带进度滑块的悬浮窗（未授权时平滑回退系统画中画）。

## 3. Apple HIG ↔ 墨映 Jetpack Compose 映射

| Apple HIG 概念 | 墨映 Compose 实现 | 备注 |
| --- | --- | --- |
| Liquid Glass (Regular) | `AmbientGlassSurface` / `ScrollGlassContainer` (`CatalogGlassStyle.SCROLL`) | 采样 `LocalAmbientBackdrop`，由 `GlassArea` 分区控制 |
| Liquid Glass (Clear over media) | `GlassSurface` (`CatalogGlassStyle.SCROLL` + `Theme.Glass.VideoGlassTint`) | 采样 `LocalVideoBackdrop`，黑边区域仍保留完整着色与镜面高光 |
| Floating Tab Bar / Segmented | `NavLiquidGlass`（底栏 `usePageBackdrop = true`，页内 `usePageBackdrop = false`） | 与 `HorizontalPager` + `ScreenPagerState` 1:1 联动 |
| Spring Motion & Reduce Motion | `AppleMotion` + `LocalReducedMotion` | 所有动效可打断，减弱动画时降级为短淡入或瞬时切换 |
| Haptics | `LocalInteractionHaptics` + `Modifier.hapticClickable` | 离散档位用 `detent()`，确认动作用 `confirm()` |
| Dynamic Type / Safe Area | `Theme.Type`（`sp`）+ `WindowInsets.statusBars / navigationBars / displayCutout` | 大字号不重叠、不裁切核心操作 |

## 4. 不可妥协的工程底线（每次改 UI 必查）
- **对比度（WCAG AA）**：正文及 `< 18sp` 文本 ≥ `4.5:1`，大字/加粗 ≥ `3.0:1`；特别核对 `OnAccent on Accent`（主按钮文字）、`Muted` 辅助字在深浅模式下的实测值。
- **字号底线与光学字距**：移动端最小字号不低于 `11sp`（禁止 `10sp` 及更小字号用于可读信息）；大标题收紧负字距，正文保持 `0sp`，小字号与数字时间码补轻微正字距（`0.15–0.2sp`）提升可读性。
- **触控热区**：常规按钮 ≥ `48dp`（`Theme.Size.Touch`），紧凑图标按钮热区底线 ≥ `32dp`（绝对不得低于 `28dp`），且纯图标按钮必须具备 `semantics { contentDescription = ... }`。
- **玻璃材质一致性**：新建任何玻璃控件时显式指定可调参 `CatalogGlassStyle`（优先 `SCROLL` 或 `OSHIN_PANEL`），且明确 `LocalGlassTuning` 所属 `GlassArea`。

## 5. 流体物理动效原则（吸收自 WWDC Designing Fluid Interfaces / `apple-fluid-motion`）
- **零延迟按下反馈**：交互反馈发生在按下瞬间（`pointer-down`），而非松手才开始动画。
- **阻尼分级**：纯点击浮层、菜单与面板使用**临界阻尼（`damping = 1.0`，零过冲）**保持克制沉稳；仅给拖拽松手、轻甩、滑块切页和弹性图标等带物理动量的动作保留轻微回弹（`damping ≈ 0.8`）。
- **可打断与真实速度交接**：所有位移动画必须可随时打断，并从屏幕当前实际位置继续，松手时将手指真实速度交接给独立 X/Y 弹簧；使用苹果指数衰减公式 `projected = current + (v / 1000) * d / (1 - d)` 决定甩动落点。
- **软边界橡皮筋**：拖动越界使用渐进阻力 `rubberband(overshoot, dim, 0.55)`，绝不生硬撞墙。
- **减弱动画必有优雅降级**：`LocalReducedMotion` 开启时，所有位移动画与弹簧切换为瞬时或柔和淡入淡出。

## 6. 商业旗舰视觉、二次元动效与双内核约定（v1.9.71 – v2.1.0）
- **二次元与年轻潮酷主题体系**：内置 3 套原创二次元动画主题壁纸——「樱漫物语（新海诚式透明春空樱花）」「电音赛博（深靛夜空配青 `#3BF5FF` 与玫红 `#FF4FD8` 霓虹天台）」「星夜喵电台（Lo-Fi 紫调星空与屋顶微笑黑猫）」，并升级 2 套年轻无壁纸潮色「极光汽水（冰青薄荷）」与「日落蜜桃（珊瑚莓紫）」，保留升级键兼容与 WCAG 对比度底线。
- **可替换动画滑块与全局星萌图标**：`LiquidSlider` 支持 5 款皮肤（液态玻璃、旋转樱花风车、随拖动速度倾角与竖耳的萌喵星耳、星轨彗星、电音棱镜），配固定 6 槽位轻量拖尾微粒子；`Theme.IconPaths` 支持在「二次元星萌」与「极简原版」间全局热切换；`MoyingSwitch` 滑钮同步呈现迷你主题徽标；外观面板内置实时可拖动预览盒。
- **超轻氛围背景粒子**：首页与观看记录页按主题以 30Hz 单层 Canvas 渲染最多 8 颗飘落樱瓣、电音光尘、微闪星点或极光气泡，全屏播放与 `LocalReducedMotion` 开启时自动释放零耗电。
- **首页 2.1:1 电影银幕 Hero 卡**：顶部续播卡片采用 2.1:1 宽画幅与 24dp 圆角，优先呈现横版剧照（Backdrop），配四段式暗罩、等宽数字进度文案、3dp 强调色进度轨与右下 46dp 液态玻璃播放圆钮。
- **进度条触觉与视觉协同**：`LiquidSlider` 拖动期间轨道平滑膨胀至 `1.55×`，指尖上方浮出防越界毛玻璃时间气泡（目标时间 + 相对差值 `±MM:SS`），并保持松手确认与真实速度形变。
- **播放双内核平滑演进**：`PlaybackSession` 通过稳定门面 `SwitchablePlayerController` 默认驱动次世代 Media3 (`ExoPlayer`) 内核，并与 `StreamingCacheProxy` 共享本地缓存与下一集预取；设置页支持一键热切换至系统原生 `MediaPlayer`，播放报错时在画面直接提供「切到系统内核并续播」无损接力，顶栏微胶囊随控件淡入淡出实时标识「Media3 · 硬解 / 软解 / 系统内核」。
