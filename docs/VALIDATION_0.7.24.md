# Winoid 0.7.24 验证记录

日期：2026-12-30。包名 com.winoid，版本代码 61。

- release 构建、300 项 JVM 测试、Lint 和 Android instrumentation 编译通过。没有执行真机 instrumentation。
- 相关浏览器测试 41 项通过，1 项可选完整 Minecraft APE 测试跳过。包括教程 binary 示例经实际打包后安装、沙箱 Blob 读取，以及现有 Linux / Minecraft 启动、窗口恢复和输入回归。
- 通用打包测试 12 项通过，检查 v1 兼容、APE2 顺序与原始字节、文本资源、重复块、非法路径、缺失/空文件、输出自引用和 Linux 混用拒绝。
- GLFW 显示测试 10 组通过，覆盖同步/异步、方向、尺寸变化、GL 状态恢复、限采集、慢消费和持有全部共享槽后恢复。共享槽满时提前跳过回读的计数实际增加。
- GLES 和 Zink 的 inline-poll / threaded-eventfd 四组跨进程 GL 3.3、GLSL 330、RGBA8 着色器与像素测试通过。使用软件 GPU 夹具，不能证明 Android 厂商驱动兼容性或性能。
- 生产 Bionic 库的符号边界、系统/自定义 Vulkan 分发和六组 GPU 启动环境回归通过。这些测试不覆盖自定义驱动的硬件执行。
- 独立 APE SDK 解压到临时目录后，counter、clock、binary、linux-hello 四个示例均可 --publish 打包，并生成四条测试目录记录。相同输入重复生成 ZIP 的字节一致。
- Lint 无 Fatal / Error，保留 288 项 Warning、34 项 Hint。
- APK 中 2289 个可对应源资产及相关原生库一致，11 个 GPU ELF 的 LOAD 段至少 16 KiB 对齐。Android zstd JNI、ZIP 对齐、v2/v3 签名校验通过，升级证书与 0.7.23 一致。

## 软件微基准

完成编译与浏览器回归后串行测量。960×540、异步共享 RGBA、60 FPS 采集上限，每组约 4 秒（至少 8 次 swap），三轮中位数。工作负载是红蓝 clear + 状态检查 + 回读，不是 Minecraft 世界。CPU 数值包含子进程启动/清理和其工作线程。显示端只校验共享帧，没有 Android TextureView。

| 后端 | thread-sync | swap/s | 已发送帧/s | 子进程 CPU ms/swap | 提交 ms/采集 | 映射 ms/采集 |
|---|---|---|---|---|---|---|
| software | — | 1039.851 | 7.446 | 3.499 | 121.012 | 0.443 |
| gles-system | 0 | 865.590 | 1.473 | 5.148 | 464.194 | 2.905 |
| gles-system | 1 | 1118.314 | 1.334 | 3.050 | 471.954 | 2.246 |
| zink-system | 0 | 588.540 | 0.979 | 4.759 | 634.035 | 1.764 |
| zink-system | 1 | 499.599 | 1.117 | 4.580 | 514.651 | 1.229 |

线程同步对该软件负载的收益不是单调的：GLES 的 CPU ms/swap 下降，Zink 的渲染 swap/s 中位数下降而已发送帧率提高。该结果不能支持“所有后端 FPS 提升”或“自定义 Turnip 性能已恢复”的结论。测试中的高 swap/s 也不代表 GPU 已完成或物理显示了相应数量的帧。

原始数据：build/minecraft-display/benchmark.json；脚本与解读见 GPU_PERFORMANCE.md。没有连接的 ADB 设备，未测试目标手机的硬件帧率、温控、自定义驱动表现和真实显示恢复。

APK 字节数：226994309。

APK SHA-256：c252c0696637c7929d75111131b0dca59de6db2bb795b0098c7e79a36351f53f。

主要日志：build/0724-gradle.log、0724-browser.log、0724-ape-browser.log、0724-ape-pack.log、0724-display.log、0724-gles-inline.log、0724-gles-threaded.log、0724-zink-inline.log、0724-zink-threaded.log、0724-benchmark.log、0724-symbols.log、0724-driver.log、0724-signature.log。
