# 墨映 3.3 · 个人影院

首页保留经典和轮播两种布局。三张推荐海报共用同一套交互，点片名看理由、点海报进影片。片库用年度报告相同的统计口径，点年度概览查看详情。未开启计时的年份不会把播放进度当成观看时长。

竖屏播放常用工具为倍速、字幕、弹幕和更多。点清晰度或更多可查解码、缓冲和其他控制项。选集在简介与演职员之前。具体可用操作随播放内核和来源变化。

底栏可打开[墨墨](deepseek.md)，推荐和快捷操作沿用本机片库与授权开关。设置可按关键词查找功能，单独查看命中分组或跳到子页。保留全部 13 款主题、原有主题标识和历史存储格式。

## 实现取舍

按 UI UX Pro Max 的触控、层级、滚动与减少动态效果建议审核。参考 [Compose 示例](https://github.com/android/compose-samples)、[Now in Android](https://github.com/android/nowinandroid) 和 [Media3](https://github.com/androidx/media) 的原生布局、界面状态与播放控制。这三个 Apache-2.0 项目仍有维护，适合现有 Kotlin 工程。选择复用现有播放器、图片缓存、骨架卡和绘制层。评估过 [Compose Shimmer](https://github.com/valentinilk/compose-shimmer) 的占位动效，项目已有对应能力。未引入新的运行库、网络服务或动效素材包。
