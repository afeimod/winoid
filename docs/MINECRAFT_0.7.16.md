# Winoid 0.7.16：Bionic Zink / 系统 Vulkan 后端

普通“Android GPU”现在采用这条启动链：

```text
ARM64 glibc Java / Minecraft
  → 随 Linux ARM64 镜像提供的 Mesa virpipe
  → VTEST Unix socket
  → 独立 ARM64 Bionic 进程 / VirGL
  → OSMesa 上下文 / Mesa Zink
  → Android 公共 libvulkan.so / 系统 GPU 驱动
```

用户提供的 0.7.15 日志已证明 glibc ARM64 Java 启动、Adreno GLES 着色器绘制和回读成功；游戏随后请求桌面 OpenGL 3.3 时返回 EGL_BAD_MATCH。运行库路径、GLES 自检和桌面 OpenGL 能力属于不同环节。补齐 Ubuntu 桌面或建立 X11 连接不能直接解决这个版本检查失败。游戏继续由镜像中的 glibc 加载器直接执行，Bionic 驱动由独立进程加载。

本版随 APK 编译 Mesa 24.3.4 的 Zink、GLSL/NIR/SPIR-V 和 OSMesa，只启用 Zink Gallium 驱动。OSMesa 用于管理离屏桌面 GL 上下文；该库没有编入 softpipe 或 llvmpipe。Vulkan 通过 Android 公共加载器选择系统驱动；Adreno 的底层 KGSL 访问交给系统驱动，本版没有另外打包 Turnip 驱动。

启动 Java 前，GPU 服务必须真正创建桌面 GL 3.3 core 上下文、编译 GLSL 330、绘制三角形并验证像素。检测到软件渲染器会失败。普通 Android GPU 不设置 GL 版本或扩展覆盖，也不自动重试旧版 GLES 兼容模式。旧“GPU 兼容（实验）”仍可手动选择；它保留原来的 GLES/VirGL 版本覆盖。自动模式仍可在游戏退出后回退 CPU，界面会显示回退状态；Zink 启动前的能力检查失败会直接展示诊断。

客户端诊断中的 LIBGL_ALWAYS_SOFTWARE=1 用于选择 Mesa 的 virpipe 离屏传输入口。这个变量没有传入 Bionic GPU 服务；服务使用 GALLIUM_DRIVER=zink 和系统 Vulkan。请结合 gpuBackend、WINOID_GPU_BACKEND、WINOID_GPU_RENDERER 和真实绘制检查判断驱动，不能单看客户端变量。

诊断新增 GPU 后端、游戏 ABI 与加载器记录。GPU 预检查失败时先清除上次游戏的上下文错误，保留本次完整驱动输出。ARM64 面板的 GPU 绘制自检也改用同一 Zink / GL 3.3 路径。

版本代码 53，包名 com.winoid。使用配套签名 APK 覆盖升级，保留原 Minecraft APE 1.0.3 和玩家数据。首次启动选择“Android GPU”，检查诊断中的 zink-system-vulkan、desktop_gl33_context_ready 和 zink_gl33_ready，再验证实际菜单、进入世界、画面与帧率。详细测试结果和真机验证边界见 [0.7.16 验证记录](VALIDATION_0.7.16.md)。

构建入口：tools/minecraft/build_gpu.py；Mesa 源码归档、固定摘要和补丁位于 third_party/minecraft-gpu。Python 构建额外需要 Mako、PyYAML、packaging、Bison 和 Flex。Linux 软件 Vulkan 回归为 build_host_zink.py 与 test_zink.py，它不能替代 Android 系统驱动测试。
