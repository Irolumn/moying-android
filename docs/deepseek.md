# 用 DeepSeek 找片、聊剧情

在搜索框点「问 AI」，或在播放器的「影片资料」右边点「聊剧情」。首次使用时，点「设置密钥」，从 [DeepSeek 开放平台](https://platform.deepseek.com/api_keys) 获取自己的 API Key，粘贴后保存。保存只检查格式。发送问题才会调用接口，费用由该账号按 [DeepSeek 用量](https://api-docs.deepseek.com/zh-cn/quick_start/pricing/) 结算。点「密钥」可替换或移除。

## 找片

- 有观看记录时，默认显示本次参考的最近六部作品，去重并跳过直播和本机临时视频。发送时附片名、年份和类型。点「参考最近」可关闭并清空本轮对话。
- 可以点一句示例，再修改成自己的问题，例如“按最近看的口味，找一部每集二十分钟左右的轻喜剧”。示例只填入输入框，点发送才会提交。
- 回复里标出的《片名》会列成可点击的搜索项。点击后按片名进入普通搜索，可再切到全源聚合。模型推荐的作品不保证在已导入的片源上可用。

## 边看边聊

- 聊剧情时会附上当前片名、集号（如有）、发送时的播放进度、总时长和该时刻的可用字幕。外部打开的本机视频使用「本机视频」代替文件名。
- 「附画面」默认关闭。开启后，每次发送时从视频表面提取一帧，压缩为 JPEG 后随本次请求发送。播放控件、弹幕、其他应用和系统界面不会进入截图。取帧失败会保留问题，可以稍后重试或关闭此项。没有画面或字幕时，建议补充角色和情节线索。
- 不会连续上传视频或录音。AI 会尝试避开后续剧情，但回答仍可能有误或涉及剧透。切换影片、线路或剧集会重开会话。往回拖动后，晚于当前进度的对话不会带进新的请求。

## 数据与实现

密钥由 [Android Keystore](https://developer.android.com/privacy-and-security/keystore) 中的密钥加密，保存在应用私有存储，排除在墨映导出备份之外。聊天内容仅在进程内保留。每次请求最多附四轮近期文字，历史图片不会重复发送。停止生成会取消客户端请求，已发送的内容无法撤回。普通搜索和首页推荐不调用 DeepSeek。

使用 [Chat Completions](https://api-docs.deepseek.com/zh-cn/api/create-chat-completion/) 和 [图像理解](https://api-docs.deepseek.com/zh-cn/guides/vision/) 接口，模型为 `deepseek-flash`。客户端仅请求官方 HTTPS 地址，不复用片源 Cookie 或请求头，不跟随重定向。没有内置共享 API Key，也无需自建中转服务器。

### 选型

调研了持续维护的 [RikkaHub](https://github.com/rikkahub/rikkahub)（AGPL-3.0）与 [openai-kotlin](https://github.com/aallam/openai-kotlin)（MIT）。前者是完整的 Compose 客户端，仅参考会话状态的组织方式，不移植代码。后者提供多平台能力，但另需 Ktor 引擎。首版只连接一个服务，沿用项目已有的 [OkHttp](https://github.com/square/okhttp) 和 [Media3](https://github.com/androidx/media)（均为 Apache-2.0），结合平台 PixelCopy、Android Keystore 与 Compose。未新增运行时依赖、权限或第二个解码器。

### 回归

`AiContextTest` 检查历史去重、限量、回退进度、跨集隔离和片名提取。调试包和测试包安装后，可在模拟器运行以下命令。测试使用隔离的临时密钥、合成画面和本地 OkHttp 拦截器，不访问外部模型。

```sh
adb shell am instrument -w -e suite ai com.moying.app.test/com.moying.app.SourceDeletionInstrumentation
```
