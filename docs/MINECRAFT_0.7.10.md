# Winoid 0.7.10 / Minecraft APE 1.0.2

本次只更新宿主 APK，包名 com.winoid，版本代码 47，沿用原升级签名。已安装 Minecraft APE 1.0.2 的用户只需覆盖安装 Winoid-0.7.10.apk，不需要重新安装或解压 APE。玩家目录、模组和存档继续使用原目录。若仍是 APE 1.0.1，应更新到 1.0.2；资源摘要为 6b1088fd32f10a83f9ad823760b7e983e96b605d074a5180fb6f021fe0e2c96d。

0.7.9 真机日志确认创建 OpenGL 3.3 核心上下文返回 EGL_BAD_MATCH（0x3009），去掉可选 no-error 等属性后仍失败。TinyFD 消息框适配已生效，此次正常报告窗口创建失败。诊断附带的 hs_err_pid17041.log 是 2026 年 12 月 29 日 13:51 的旧文件，不是这次启动新产生的崩溃。

渲染方式增加“GPU 兼容（实验）”：

- “Android GPU”保持原始能力检测，不使用版本覆盖。
- “GPU 兼容（实验）”继续通过 VirGL 使用 Android GLES 服务，仅在游戏客户端设置 MESA_GL_VERSION_OVERRIDE=3.3，以尝试通过 Mesa 的上下文版本检查。它不实现或补齐驱动缺失的 OpenGL 扩展，也不表示设备符合完整 OpenGL 3.3 标准。部分模组、资源包和光影仍可能报错、渲染异常或退出。
- “自动 GPU”先尝试原始 GPU 模式。仅在输出首帧之前，进程已退出且日志包含 WINOID_EGL_CONTEXT_RETRY_RESULT=0x3009 时，尝试一次 GPU 兼容模式；再次失败则回退 CPU。普通 GPU 服务初始化失败直接回退 CPU，不尝试版本覆盖。手动选择 GPU 模式时不自动回退 CPU。
- 标题栏显示正在使用的 GPU、GPU 兼容或 CPU 回退状态。

建议先选择“GPU 兼容（实验）”直接验证本次修复。若仍失败，标题栏“≡”→“复制完整诊断”。新诊断记录 lastRendererMode、glVersionOverride、launchStartedAt 和 previousGameLog。jvmCrash 仅包含不早于本次启动时间的新崩溃；较旧文件名放在 previousJvmCrashFile，原文件保留。

本次继续补齐 ARM64 环境：APK 和 ARM64 游戏回归从同一份 minecraft-renderers.json 读取 CPU、GPU 和 GPU 兼容配置，诊断增加实际展开后的 rendererEnvironment。测试修正为同时校验、展开 glibc.zip 与 support.zip，使用与 Arm64Environment 一致的双摘要版本目录；此前测试只展开 glibc，公共支持库未参与加载。Mesa 着色器磁盘缓存改存可写的私有 cache/mesa 目录，配置缓存大小为 256M，升级资源包时无需修改固定资源目录。LIBGL_ALWAYS_SOFTWARE=1 在 VirGL 客户端用于选择不依赖 DRM 的 virpipe；是否走硬件取决于独立 Android 服务的实际驱动，不能用这个客户端变量判断 GPU 是否启用。

“ARM64 运行环境”新增“GPU 绘制自检”。它使用与 Minecraft 相同的 Android GLES 后端，实际编译着色器、绘制三角形和回读像素，报告驱动、GLSL 和关键扩展；不启动 Java、不修改存档，也不占用正在运行的游戏 socket。游戏 GPU 服务自身也会先执行该绘制检查。自检通过只证明 Android GLES 绘制链路可用，Minecraft 的桌面 OpenGL 3.3 翻译能力仍以游戏启动结果为准。

回归覆盖：禁用软件 GLES 的 depth_clamp、blend_func_extended 和 robustness 扩展，复现原始 3.3 上下文 EGL_BAD_MATCH，再验证版本覆盖可以创建上下文且缺失扩展仍然缺失。这个实验说明了可复现的一类失败，并不能证明 Adreno 真机具体缺少哪项能力。完整游戏回归、界面测试、单元测试和签名校验的实际结果见随包测试报告。

Adreno 740 的实机启动仍待用户确认。构建机的软件渲染结果不能代替 Android 原生硬件驱动验证。没有上传或上架本次文件。
