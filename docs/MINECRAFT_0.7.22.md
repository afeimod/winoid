# Winoid 0.7.22

版本代码 59，包名 com.winoid。覆盖安装后继续使用 Minecraft APE 1.0.3、现有游戏配置与存档。Linux 图形镜像随 APK 更新；首次准备新镜像需要额外空间。

用户提供的系统 GLES 日志已通过厂商 GLES 绘制、VirGL 游戏侧 OpenGL 3.3 上下文和 GLSL 330 编译。失败发生在像素比较：读回 57,125,189,255，符合 RGB565 颜色量化；预检期待 64,128,191,255，容差为 2。旧预检没有限定 EGL 颜色位数，允许驱动选择低精度缓冲。

现在预检明确请求至少每通道 8 位的 RGBA 缓冲，与 GLFW 默认窗口颜色要求一致，并记录 PROBE_COLOR_BITS。继续要求着色器编译、链接、绘制和像素校验成功，未放宽容差。游戏侧 GLES 与 Zink 的软件测试后端均通过实际绘制验证，手机上的完整启动仍需复测。

原生纹理显示改为 Choreographer 每次刷新最多上传一张最新待显示帧。替换的共享帧立即释放，队列保持有界。原先显示 FPS 来自 eglSwapBuffers 提交次数；现在 displayMetrics.fps 来自 TextureView.onSurfaceTextureUpdated，submitFps 单独保留提交速度，surfaceFrames 记录纹理更新次数，pacing 为 choreographer-latest。这些数据用于区分游戏渲染、读回、提交和纹理更新，不代表直接测量物理屏幕扫描。GPU 回读和纹理上传仍存在；真机流畅度尚待验证。

turnip-26.2.0-b9 的日志在 VkInstance 创建成功之后以 139 退出。仅凭旧日志无法判定是实例函数解析、设备枚举还是驱动内执行崩溃。本版在各阶段记录日志，原生崩溃处理还保留信号、故障地址、PC、LR 和所在映射，随后交还 Android 原有崩溃处理器。主诊断保留上述信息，避免只显示 preflight_exit_139。系统 Vulkan 仍不加载私有 linker hook；自定义路径继续要求所选驱动确实映射且绘制预检成功。

用户提供的 b9 ZIP 已用于 ELF、依赖和导出入口检查；其 Vulkan 加载入口为 Android HMI，没有独立的 vkGetInstanceProcAddr 导出，继续通过 adrenotools 和 Android Vulkan loader 加载。构建环境没有 KGSL 访问，也没有可连接的 ADB 设备；未确认 b9 在 Adreno 740 上的崩溃根因，未声称此驱动已修复。该驱动不会打入 APK，也不会自动切换后端。

覆盖安装后，先复测 Android GPU（系统 GLES）的启动，再复测 Bionic Zink + 系统 Vulkan 的显示。如果自定义驱动仍失败，新 GPU 日志中的 WINOID_GPU_VULKAN_STAGE 和 WINOID_GPU_CRASH_ 字段可用于定位到具体指令。
