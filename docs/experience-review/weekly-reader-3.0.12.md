# 边看边查与周刊实现说明

## 复用方案

实现前在 GitHub 核对了以下 Apache-2.0 项目。

- [Now in Android](https://github.com/android/nowinandroid) 仍活跃，[Tivi](https://github.com/chrisbanes/tivi) 已归档。借鉴前者的界面状态分离思路，复用墨映的 Compose 页面、统一作品标识、分集进度及播放器会话。周刊只读取现有收藏更新，不启动额外片源探测。Media3 播放链路和用户连播设置保持原样。
- [Mozilla Readability](https://github.com/mozilla/readability) 仍维护，适合提取文章正文，无法保证识别网页剧透。采用原有 WebView 和搜索状态，在本地按查询集号和关键词提示。没有注入脚本，也没有增加远程服务。站外搜索仍由用户提交。
- [kotlinx-datetime](https://github.com/Kotlin/kotlinx-datetime) 和 [Vico](https://github.com/patrykandpatrick/vico) 仍活跃。应用最低 API 26，已有 java.time、每日观影统计和 Compose 绘制能力。复用这些组件汇总自然周和七天柱形图。
- [Compose Screenshot](https://github.com/SmartToolFactory/Compose-Screenshot) 近期维护较少。周刊分享需要隔离私人数据，使用 Android Canvas 单独排版，经项目已有 FileProvider 调用系统分享面板。不截取界面。本次未引入新的库、模型或字体资源。

## 数据范围

- 周刊和票夹从本地周一统计到今天，保留周一至周日的完整日期范围。原观影报告的近七天逻辑独立保留。
- 收藏更新展示当前标记和可确认的集号。片源没有可靠未来排期时不预测上线日期。按时长筛选时仅采用已知的单片或当前集剩余时长，不以整剧时长估算单集。
- 分享图数据只含周一起始日期、活跃天数和票根数量。图片由用户主动生成，预览完成后另点分享才会写入缓存并打开系统选择器。
