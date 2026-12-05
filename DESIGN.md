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
- **字号底线**：移动端最小字号不低于 `11sp`（禁止 `10sp` 及更小字号用于可读信息）。
- **触控热区**：常规按钮 ≥ `48dp`（`Theme.Size.Touch`），紧凑图标按钮热区底线 ≥ `32dp`（绝对不得低于 `28dp`），且纯图标按钮必须具备 `semantics { contentDescription = ... }`。
- **玻璃材质一致性**：新建任何玻璃控件时显式指定可调参 `CatalogGlassStyle`（优先 `SCROLL` 或 `OSHIN_PANEL`），且明确 `LocalGlassTuning` 所属 `GlassArea`。
