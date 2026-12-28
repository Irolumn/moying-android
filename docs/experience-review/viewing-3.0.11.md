# 追剧、找片与下饭模式实现说明

## 选型

在 GitHub 检查了四个 Apache-2.0 项目。[Now in Android](https://github.com/android/nowinandroid) 和 [Media3](https://github.com/androidx/media) 仍在维护，沿用现有 Compose 状态管理、播放器会话和定时停止逻辑。[Tivi](https://github.com/chrisbanes/tivi) 已归档，参考它的剧集组织思路。墨映原有统一作品标识和线路映射可以处理跨源续看，无需引入外部账号和同步服务。

[TinyPinyin](https://github.com/promeG/TinyPinyin) 是可接入 Kotlin 的 Java 方案，近期维护少。首字母只用于已载入的片单，采用 [Android ICU](https://developer.android.com/reference/android/icu/text/Transliterator) 和旧系统常用汉字区位回退，在后台计算并限制缓存。多音字和生僻字可能漏匹配，候选由用户选择。以上实现没有添加第三方运行库、内置拼音词典或新的云端服务。搜索片源仍需联网。

## 行为边界

- 以同一作品、同一线路的可识别正片标签判断更新。列表下标只用于定位播放器，同一集号冲突、季数混杂或缺集时不自动跨过。新集标记与进度分开，不按进度差显示本次更新数量。
- 文字搜索将剧名交给原片源查询，季、集和语种用于本机匹配。无法确认指定集号时打开详情。剪贴板入口仅在点击时读取，识别分享链接和书名号后先确认片名。
- 下饭模式按原速剩余时长挑选。缺少合适候选时仍可按时暂停。经典重温使用独立的分集进度表，随对应历史一起删除和撤销。切换播放方式不会改写自动连播、倍速等偏好。
