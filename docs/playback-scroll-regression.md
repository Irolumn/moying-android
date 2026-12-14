# 播放恢复与滑动回归

在空闲的 Android 模拟器上运行。建议使用 API 33 或更高版本以覆盖液态玻璃。脚本会覆盖安装调试包和测试包，需在 PATH 中提供 adb 与支持 libx264 的 FFmpeg。运行期间保持模拟器解锁，不操作页面。

```powershell
./scripts/check-playback-scroll.ps1 -Serial emulator-5554
```

使用 `adb devices` 显示的模拟器编号替换示例。已有同一提交的调试包和测试包时可用 `-SkipBuild`。测试使用合成视频、本机 HTTP 服务和固定片单，无需订阅。测试页面只在调试包中注册。

## 播放

分别对 Media3、系统播放器注入 HTTP 503，从第 4 秒开始请求播放，验证恢复供片后能从原进度继续。另测重连期间暂停、切换到第 1 秒开始的新集，以及 HTTP 404 是否直接显示状态码。网络切换、重复通知和进度停滞判定见 `PlaybackRecoveryTest`。回环服务保留设备的网络连接，弱网漫游仍需真机验证。

## 滑动

依次检查首页慢拖、历史慢拖、点底栏回首页、调整玻璃、覆盖页面后返回和快滑。拖动时跟踪同一批可见卡片的中位位移。约 55% 行程时应移动超过总行程的 15%，松手前应超过 55%。这两次取样都排除松手后的惯性位移。

- `fps` 是拖动窗口内收到的帧报告数除以实测秒数。`p95` 是绘制总耗时的第 95 百分位。
- `overBudget` 统计超过当帧期限的帧。API 31 以下按屏幕刷新周期估算。`reportsLost` 表示统计回调漏报的数量。
- 默认检查下限为 24 帧每秒，帧耗时 P95 上限为 150 毫秒，用于发现严重退化。固定机器建立基线后可用 `-MinFps 30 -MaxP95Ms 90` 收紧限制。对比时保持模拟器、渲染模式、分辨率和主机负载相近。固定片单不包含网络海报下载与解码负载。

## 技术选择

播放错误分类参考 [AndroidX Media](https://github.com/androidx/media)，复用项目已有的 Media3。滑动场景参考 [Now in Android](https://github.com/android/nowinandroid) 的信息流测试，帧耗时统计参考 [AndroidX JankStats](https://github.com/androidx/androidx/tree/androidx-main/metrics/metrics-performance)。三个项目均采用 Apache 2.0。沿用现有 Instrumentation 和系统 FrameMetrics，方便直接检查 Compose 列表在松手前的位置，无需新增运行时依赖。
