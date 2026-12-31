# Winoid 0.7.24

版本代码 61，包名 com.winoid。签名延续 0.7.23，可覆盖更新。继续使用 Minecraft APE 1.0.3、驱动选择、配置和存档，无需重装 APE。

本版检查各渲染后端的额外成本，重点修正 Bionic GLES / Zink 系统和自定义 Vulkan 共用路径中的 fence 等待方式。

- 恢复 VirGL 共享上下文的等待线程，通过 eventfd 通知服务端；旧补丁关闭该线程后，无 poll fd 的阻塞等待会反复轮询 GL fence。日志中的 WINOID_GPU_FENCE_SYNC 报告实际建立的同步模式。
- 共享 RGBA 帧槽全满时，提前跳过新回读，减少 Android 消费端拥塞时的无用传输。同步与异步路径均受测试覆盖。
- 增加采集次数、回读提交次数、共享槽拥塞丢帧次数、按采集次数计算的耗时与 Android swapMs，保留旧指标兼容。采集时间仍是墙钟时间，不能直接当作 CPU 利用率。
- 增加可复现的 clear/readback 微基准，支持轮询/等待线程对比和多个后端；软件夹具结果不代表手机驱动性能。

Bionic 自定义驱动仍经过 virpipe、跨进程 VirGL、Zink、回读和 Android 纹理上传。修正同步方式不能消除这些层，也不能证明某个 Turnip 版本一定更快。当前没有连接的 ADB 设备，本版未完成目标手机的 Minecraft FPS、温控或自定义驱动硬件性能验证。具体路径和真机对比方法见 [GPU 性能排查](GPU_PERFORMANCE.md)。

开发者文档重写为 [APE 完整教程](APE.md)，覆盖 HTML、APE2、桌面插件、Linux ARM64、存档、测试、分卷、外链和 APK 配套。旧版说明保留在历史手册。通用打包工具新增 manifest.blocks，按块流式生成 APE2，附可运行的二进制资源和最小 Linux 示例。

独立工具包：artifacts/APE-Developer-Kit-0.7.24.zip。解压后可直接打包 counter、clock、binary、linux-hello 四个示例，不需要 npm 安装。--publish 仅更新工具包内的测试目录；正式上架应回到完整仓库重建索引。
