# 参与贡献 / Contributing to Moying

感谢你对 **墨映（Moying）** 的关注！无论是反馈问题、提出设计建议、优化液态玻璃着色器性能，还是提交 Pull Request，都非常欢迎。

## 反馈与讨论

- **发现问题**：请通过 [Bug 反馈模板](https://github.com/Irolumn/moying-android/issues/new?template=bug_report.yml) 提交，尽量注明应用版本、机型、Android 版本和复现步骤。
- **功能建议**：请通过 [功能建议模板](https://github.com/Irolumn/moying-android/issues/new?template=feature_request.yml) 描述你的使用场景。
- **自由交流**：欢迎前往 [GitHub Discussions](https://github.com/Irolumn/moying-android/discussions) 讨论。

## 提交代码（Pull Request）

1. **阅读约定文档**：
   - [DESIGN.md](DESIGN.md)：颜色对比度、字号层级、液态玻璃分层与流体物理动效规范。
   - [GEMINI.md](GEMINI.md)：核心源码目录与模块入口索引。
2. **保持轻量与原生**：
   - 尽量不引入非必要第三方 UI 或重型依赖；新增颜色、圆角、字号和间距请统一收口到 `Theme.kt`。
   - 涉及 `AmbientGlassSurface` 或 `RenderEffect` 的改动，请确保在 Android 13+ 保持零跨窗口崩溃，且在 Android 8.0–12 正常降级。
3. **本地构建验证**：
   - Windows 可直接运行 `.\build-debug.ps1 -SkipInstall`；macOS / Linux 运行 `./gradlew :app:assembleDebug`。
   - 请勿提交本机 `local.properties`、构建产物或私有签名文件。
4. **发起 PR**：
   - 简要说明改动动机、影响范围与验证方式；如涉及 UI 或动画调整，附上前后截图会非常方便评审。
