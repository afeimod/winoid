# Winoid 0.7.25 验证记录

日期：2026-12-30。包名 com.winoid，版本代码 62。

- Release 构建、300 项 JVM 测试、Lint 和 Android instrumentation 编译通过。Lint 无 Error / Fatal，保留 288 项 Warning、34 项 Hint。
- Minecraft、Linux 和 ARM64 面板浏览器回归 45 项通过，1 项可选完整 APE 安装测试跳过。JavaScript 语法、项目资源检查和 git diff --check 通过。
- GPU 队列 4 组边界回归通过：正常 FIFO 完成、超时保留所有权后恢复、等待失败、关闭约束的诊断对比。超时用例验证不把长等待直接当作设备丢失。
- GLFW 的 10 组真实 GL 回归通过，覆盖同步/异步、方向、尺寸、GL 状态恢复、共享槽/管道、限采集、慢消费者和持有全部共享槽后的恢复。使用软件 GL。
- 完整 Minecraft 1.21.11 使用供应 Mesa Zink + 软件 Vulkan 输出 815 帧、746 个音频包，进入世界后累计 60 帧，输入和 1920×1080 → 800×450 两次切换通过，退出后确认 All dimensions are saved。测试玩家被史莱姆击杀后注入过一次重生点击；这次测试与 Gradle/Lint 并发，只作功能验证，不能用其 FPS 比较性能。
- Android 回归新增真实悬浮球展开/收起时的窗口截图像素检查，以及新 SurfaceTexture 消费者、无新帧末帧恢复、隐藏/显示、暂停/恢复和分离状态关闭。已编译，没有设备执行结果。
- APK 中 2289 个可对应源资产和 19 个 ARM64 原生库与本次构建一致。11 个 GPU ELF 的 LOAD 段至少 16 KiB 对齐，Android zstd JNI 验证通过。
- APK 实际 Manifest 为 0.7.25 / 62；DEX 包含新的 EGL 调度、表面恢复和队列耗时字段。ZIP 对齐、v2/v3 签名、与 0.7.24 相同的升级证书校验通过。

## 共用队列的可复现对比

使用同一份 0.7.25 GLFW，通过 WINOID_MAX_QUEUED_FRAMES=0 / 3 关闭、开启队列约束。960×540、异步共享 RGBA、60 FPS 采集上限，每组约 3 秒；三轮中位数。第一、三轮先关闭再开启，第二轮反过来。测量时构建和完整游戏均已结束。每组逐帧核对像素。

这里的 GLES / Zink 都是构建机的软件 GPU 夹具，不是手机系统 GLES、系统 Vulkan 或自定义 Turnip 的硬件结果。输出帧/s 是已交付共享 RGBA 帧，不是 Android 屏幕 FPS。

| 软件夹具路径 | 关闭约束：输出帧/s | 开启约束：输出帧/s | 关闭：回读提交 ms/采集 | 开启：回读提交 ms/采集 |
|---|---:|---:|---:|---:|
| llvmpipe | 5.933 | 59.949 | 152.128 | 5.141 |
| virpipe → VirGL → 软件 GLES | 1.238 | 50.849 | 431.596 | 4.300 |
| virpipe → VirGL → Zink → 软件 Vulkan | 2.081 | 48.198 | 452.013 | 11.277 |

关闭约束时 swap/s 很高，但后续回读排在大量 GPU 工作后面。开启后 swap/s 降低，实际帧输出提高。这个结果支持修正共用队列，不能支持“手机所有驱动性能已经恢复”的结论。未消除 VirGL / Zink 转换、GPU 回读、共享帧复制和 Android 纹理上传。

原始 18 组结果：build/0725-benchmark.json。完整游戏结果：build/0725-game-result.json，其中记录了重生干预与并发负载边界。

当前没有连接的 ADB 设备，目标手机上的点击悬浮球黑屏、TextureView 真实恢复、温控和自定义驱动 FPS 尚未验证。

APK 字节数：226994309。

APK SHA-256：a7e1ba37093d4c964bcee3b0f13d685842f8dd8c3cdbc1e1f335120e687b54de。

主要日志：build/0725-gradle.log、0725-browser.log、0725-display.log、0725-queue.log、0725-game.log、0725-benchmark.log、0725-verification.log、0725-project-check.log、0725-apk-badging.log。

交付目录：artifacts/0.7.25。可覆盖安装，Minecraft APE 与存档继续沿用。
