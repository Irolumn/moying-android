# 用 DeepSeek 找片、聊剧情

在搜索框点「问 AI」，或在播放器的「影片资料」右边点「聊剧情」。首次使用时，点「设置密钥」，从 [DeepSeek 开放平台](https://platform.deepseek.com/api_keys) 获取自己的 API Key，粘贴后保存。保存只检查格式。发送问题才会调用接口，费用由该账号按 [DeepSeek 用量](https://api-docs.deepseek.com/zh-cn/quick_start/pricing/) 结算。点「密钥」可替换或移除。

## 年度观影报告

在「片库 → 历史」点「年度观影报告」，或在搜索、播放页的墨墨聊天框说“帮我生成去年的观影报告”“我今年看了多少部电影”。切换年份后，点月份可以看到当月记录。片库和搜索页支持从榜单重温影片，也可以搜索荐片结果。

- 基础报告在本机计算，无需密钥。实测时长来自播放计时，观看历史补充片单和最近观看日期。收藏数按当前收藏状态计算。本机视频不计入年报。
- 从 3.1.12 起，按自然年保留当年和前两年的每日统计。升级前已经淘汰的计时不能还原。清空观影统计仍保留观看历史，清空历史也不会删除独立的观影统计。
- 点击「写年度来信」或「按口味荐片」才会为年报调用 DeepSeek，发送统计摘要、至多三个代表片名和人设。年报请求不附原始历史、播放链接、截图、字幕或聊天记录。关闭报告后不保留生成的来信。分享长图会带上作品榜和已生成的来信。

## 找片

- 有观看记录时，默认显示本次参考的最近六部作品，去重并跳过直播和本机临时视频。发送时附片名、年份和类型。点「参考最近」可关闭并清空本轮对话。
- 可以点一句示例，再修改成自己的问题，例如“按最近看的口味，找一部每集二十分钟左右的轻喜剧”。示例只填入输入框，点发送才会提交。
- 回复里标出的《片名》会列成可点击的搜索项。点击后按片名进入普通搜索，可再切到全源聚合。模型推荐的作品不保证在已导入的片源上可用。

## 边看边聊

- 聊剧情时会附上当前片名、集号（如有）、发送时的播放进度、总时长和该时刻的可用字幕。外部打开的本机视频使用「本机视频」代替文件名。
- 「附画面」默认关闭。开启后，每次发送时从视频表面提取一帧，压缩为 JPEG 后随本次请求发送。播放控件、弹幕、其他应用和系统界面不会进入截图。取帧失败会保留问题，可以稍后重试或关闭此项。没有画面或字幕时，建议补充角色和情节线索。
- 不会连续上传视频或录音。AI 会尝试避开后续剧情，但回答仍可能有误或涉及剧透。切换影片、线路或剧集会重开会话。往回拖动后，晚于当前进度的对话不会带进新的请求。

## 数据与实现

密钥由 [Android Keystore](https://developer.android.com/privacy-and-security/keystore) 中的密钥加密，保存在应用私有存储，排除在墨映导出备份之外。开启自动记忆后，墨映在本机保存最近的对话和滚动摘要，并可调用 DeepSeek 整理记忆。普通聊天会参考近期对话和等待归档的文字，不会重复发送历史图片。暂停记忆后使用临时会话。停止生成会取消客户端请求，已发送的内容无法撤回。普通搜索和首页推荐不调用 DeepSeek。

使用 [Chat Completions](https://api-docs.deepseek.com/zh-cn/api/create-chat-completion/) 和 [图像理解](https://api-docs.deepseek.com/zh-cn/guides/vision/) 接口，模型为 `deepseek-flash`。客户端仅请求官方 HTTPS 地址，不复用片源 Cookie 或请求头，不跟随重定向。没有内置共享 API Key，也无需自建中转服务器。

### 选型

年度报告参考了 [Compose 官方示例](https://github.com/android/compose-samples) 的状态管理方式，也评估了 [Vico](https://github.com/patrykandpatrick/vico) 图表库。两个项目均采用 Apache 2.0 许可。年报只需展示十二个可点选的月份，因此沿用现有的 Compose 布局、Android Canvas 与长图分享功能，无需引入额外依赖、网络服务或更改 Media3 播放流程。

调研了持续维护的 [RikkaHub](https://github.com/rikkahub/rikkahub)（AGPL-3.0）与 [openai-kotlin](https://github.com/aallam/openai-kotlin)（MIT）。前者是完整的 Compose 客户端，仅参考会话状态的组织方式，不移植代码。后者提供多平台能力，但另需 Ktor 引擎。首版只连接一个服务，沿用项目已有的 [OkHttp](https://github.com/square/okhttp) 和 [Media3](https://github.com/androidx/media)（均为 Apache-2.0），结合平台 PixelCopy、Android Keystore 与 Compose。未新增运行时依赖、权限或第二个解码器。

### 回归

`AiContextTest` 检查历史去重、限量、回退进度、跨集隔离和片名提取。调试包和测试包安装后，可在模拟器运行以下命令。测试使用隔离的临时密钥、合成画面和本地 OkHttp 拦截器，不访问外部模型。

```sh
adb shell am instrument -w -e suite ai com.moying.app.test/com.moying.app.SourceDeletionInstrumentation
```
