# Winoid 0.7.17：系统 GPU 默认路径与独立 Zink 选项

0.7.16 错把普通 Android GPU 和 ARM64 绘制自检绑定到 Zink。用户日志显示 Java 尚未启动就被 zink_gl33_context 预检查拦住；它没有证明系统 EGL/GLES 不可用，也没有确定 Vulkan 的具体失败原因。

包名 com.winoid，版本代码 54，沿用升级签名。覆盖安装即可，继续使用 Minecraft APE 1.0.3 和现有存档。

- Android GPU：glibc ARM64 Java / Mesa virpipe → VTEST → 独立 Bionic VirGL 进程 → 手机系统 EGL/GLES 驱动。不会加载 Zink 或执行 Zink 预检查，客户端不覆盖 GL 版本。
- Zink + 系统 Vulkan：必须手动选择。通过 Bionic 进程中的 Zink 把桌面 GL 转为 Vulkan，由系统 libvulkan.so 加载驱动。失败不自动换到 CPU。
- GPU 兼容（实验）：同一系统 EGL/GLES 路径，客户端尝试 MESA_GL_VERSION_OVERRIDE=3.3，不补齐缺失功能。
- 自动 GPU：先用系统 EGL/GLES，失败时显示 CPU 回退状态，不自动尝试 Zink。
- CPU 兼容：保留 llvmpipe 路径。

系统 GLES 绘制可用，与 VirGL 能否提供游戏要求的完整桌面 OpenGL 3.3，是两个验证环节。本版修正选择和诊断，没有新增完整的桌面 GL 到 GLES 功能实现。因此原来的 EGL_BAD_MATCH 0x3009 仍可能出现，不能据 GLES 自检通过宣称游戏已可运行。

ARM64 面板新增 GPU 自检后端选择，默认系统 EGL/GLES，可手动切换 Zink。输出记录 EGL 厂商、GL/GLSL 和实际加载的系统驱动库；Zink 额外记录 Vulkan 实例返回值、设备名称、版本和关键功能。诊断 gpuSystemDriver 区分 android-system-egl-gles 和 android-system-vulkan。

KGSL 节点是否存在和可访问单独记录；节点检测不代表已加载 Turnip。本版未打包 Turnip，未实现自定义驱动导入或 libadrenotools 加载，因此不提供尚未实现的 Turnip/KGSL 选项。自定义驱动还需独立处理加载、命名空间、ABI 和桌面 GL 转译。

宿主软件 GLES/Vulkan 回归与 Android 真机验证分开记录，详见配套验证记录。
