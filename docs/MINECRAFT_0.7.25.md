# Winoid 0.7.25

版本代码 62，包名 com.winoid。继续兼容 Minecraft APE 1.0.3、现有驱动选择、配置和存档。覆盖安装 APK 后，共享 Linux 图形运行库会按新的摘要更新。

本版针对点击悬浮球后黑屏和各渲染后端的帧输出下降处理两条共用链路。

- 原生显示保留 GL 上下文和末帧纹理，在 TextureView 消费者重建后重新建立 EGL 窗口，不再把旧消费者直接塞回新视图。临时的交换或表面失败可重试，持续失败记录 EGL 错误码。
- 窗口隐藏、布局超时或 Activity 暂停后停止向隐藏的表面继续提交；恢复时即使游戏暂时没有新帧，也重绘末帧。上传取消额外的主线程 Choreographer 等待，由 EGL 交换提供节奏。
- 离屏 pbuffer 原来可以无限提交未采集帧，使 GPU 回读排在大量工作后面。本版在共用 GLFW swap 边界增加三个完成同步点，约束提交超前。覆盖系统 GLES、Bionic Zink + 系统/自定义 Vulkan，以及 KGSL、glibc Zink 和 CPU 路径。
- 完整诊断新增 gpuQueueMs、surfaceRecoveries、uploadRunning 和 visible，用于区分队列等待、回读、上传和表面恢复。

软件夹具已复现旧的“高 swap/s、低帧输出”问题，并验证队列约束后帧输出提高。该负载是 clear/readback，不是 Minecraft 世界，也不是手机驱动性能。数据和测试范围见 VALIDATION_0.7.25.md；排查方法见 GPU_PERFORMANCE.md。

Android 回归代码覆盖实际悬浮球展开/收起时的屏幕像素，以及 TextureView 销毁重建、无新帧恢复和暂停/关闭。目前没有连接的 ADB 设备，这些 UI/GLES 用例只完成编译。用户手机的黑屏与自定义驱动性能仍需安装此版复测。

Bionic 自定义路径仍经过 VirGL、跨进程传输、Zink、GPU 回读与 Android 上传，未改成零拷贝。队列修正不等于所有驱动已恢复原生应用的性能。
