# Winoid 0.7.19：显示传输、ARM64 Mesa 和 Bionic 驱动

版本代码 56，包名 com.winoid。覆盖安装 APK，继续使用 Minecraft APE 1.0.3 和已有存档。新的 GLFW 显示适配库由 APK 的共享 Linux 镜像提供，启动器明确加载该库，因此不用重新安装游戏 APE。

## 显示修复

0.7.18 的游戏已经直接调用 Mesa KGSL 或 Zink/Turnip，但输出仍是每帧同步 glReadPixels → CPU 翻转 → 整帧管道 → Java ByteArray → WebView 请求 → Canvas putImageData。这条输出链会同步 GPU 并多次搬运 RGBA。高分辨率下，显示传输可能先于 GPU 渲染达到瓶颈；这不能解释为“原生显示不能调用 Mesa”。实际手机上的 GPU、CPU、驱动或温控开销仍需分项测量。

0.7.19 默认使用三个 PBO 和 GL fence：检查已完成的读回，读取最新完成帧，提交下一帧；不使用 glFinish 或无限等待 fence。原生显示保留 OpenGL 的底部原点，由纹理坐标确定方向，去掉 CPU 翻转。帧写入三个共享 mmap 槽，通过小控制包通知 Android，使用 C 原子操作进行写入、就绪、读取和释放交接。Android 直接从映射 ByteBuffer 上传纹理，显示线程只保留最新待显示帧；显示端过慢时丢帧，避免建立无限队列。

这条路径消除了大帧管道、逐帧 Java 大数组及 JavaScript 传图。**仍存在 GPU 读回和 Android 纹理上传，不是 DMA-BUF / AHardwareBuffer 零拷贝。** PBO 的具体收益取决于驱动；保留“同步兼容读回”和“Canvas 兼容显示”，可在相同分辨率下分别比较。不能凭主机构建或软件 Vulkan 测试保证手机帧率已完全恢复。

续作进一步移除了共享显示路径的整帧中间拷贝：异步路径从已完成的 PBO 直接复制进空闲共享槽，同步路径直接读回到共享槽；槽满时丢帧，不等待显示端释放。GPU 与显示是独立阶段，原生显示不阻止游戏调用 Mesa。判断剩余瓶颈时要同时看渲染／读回／传输／显示帧率和耗时，不能仅用屏幕更新次数推断 GPU 性能。

同时修复 GLFW 补丁误把初始化阶段的内部 swapBuffers 也计作游戏首帧的问题。只在应用显式调用的 glfwSwapBuffers 中捕获帧。保持游戏的 pack buffer、行长度、跳行、跳像素、对齐和读帧缓冲状态；调整窗口尺寸时重建 pbuffer 和 PBO。

标题栏分别显示游戏交换帧率与原生呈现帧率。完整诊断包含 renderFps、readbackFps、transferFps、显示 fps、丢帧数、readbackSubmitMs、readbackMapMs、pipeWriteMs 和 captureCpuMs。共享内存异步模式的 readbackMapMs 包含 PBO 映射及复制进共享槽；同步模式在 readbackSubmitMs 内直接写共享槽，pipeWriteMs 记录槽发布及控制包通知。renderFps 是 glfwSwapBuffers 调用率，不是 GPU 时间戳或屏幕刷新率。

## 驱动选择

| 界面选择 | 实际调用 |
|---|---|
| Mesa KGSL | glibc 游戏 → 供应 Mesa Freedreno → KGSL |
| Zink + Turnip | glibc 游戏 → 供应 Mesa Zink → glibc Turnip → KGSL |
| Android GPU（系统 GLES） | glibc virpipe → 独立 Bionic VirGL 服务 → 系统 EGL/GLES |
| Bionic Zink + 系统 Vulkan | glibc virpipe → Bionic 服务的 Zink → Android 系统 Vulkan |
| Bionic Zink + 自定义驱动 | glibc virpipe → Bionic Zink → libadrenotools → 用户导入的 Android ARM64 Vulkan 驱动 |

自动 GPU 继续只在直接 KGSL 与直接 Zink/Turnip 之间重试；Bionic 模式由用户明确选择。Bionic 模式带有跨进程协议开销，不保证比直接 Mesa 更快，也不把 glibc 驱动加载进 Bionic。系统 GLES 模式受真实 OpenGL 转译能力限制，失败会保留上下文和驱动错误。

Minecraft 的“Android GPU（系统 GLES）”明确使用与植物大战僵尸同类的 Android 系统 GPU 方向，并在游戏侧的 glibc Mesa virpipe 中设置 `MESA_GL_VERSION_OVERRIDE=3.3`、`MESA_GLSL_VERSION_OVERRIDE=330`，绕过 Mesa 报告版本不足导致的上下文版本检查。这两个变量不传给 Bionic 厂商 GLES 驱动，也不补出缺失的扩展或着色器功能；覆盖值写入完整诊断。原有 `gles-system` 保存值继续有效，直接 KGSL、直接 Zink 和 Bionic Vulkan 模式不自动套用覆盖值。

进入“ARM64 运行环境”可分别执行上述后端的 GPU 绘制自检，并导入常见的带 meta.json / libraryName 的 Vulkan 驱动 ZIP。导入时检查目录穿越、重复条目、数量、解压体积、Android API 和 ARM64 ELF，拒绝可识别的 glibc 驱动；在私有目录完成暂存后才切换选择。没有附带新的第三方驱动二进制，没有从驱动 ZIP 执行脚本。自定义路径还检查预检进程的映射中确实存在所选驱动，防止 hook 失败后把系统驱动误报为自定义驱动。

libadrenotools 固定到 8fae8ce254dfc1344527e05301e43f37dea2df80，liblinkernsbypass 固定到 aa3975893d83ef1bc84c321ec60c65fbf1287887；源归档、SHA-256 和来源保存在 third_party/minecraft-gpu/adrenotools-sources.json。BSD-2-Clause 许可随 APK 打包。诊断与 Zink 使用相同的 Bionic Vulkan 调度入口。

## ARM64 终端

修复 winoid-arm64 native 缺少供应 Mesa 库目录、DRI / ICD 路径和渲染变量的问题。native、shell、run 的直接 GPU 模式使用同一供应 Mesa；native 保持显式 glibc 加载器，不经过 PRoot。选择新后端前清理旧的 CPU、ICD 和 GL/GLSL 覆盖变量；兼容模式同时设置 GL 3.3 和 GLSL 330。

新增独立 Bionic 入口，验证 ELF 的 /system/bin/linker64 解释器，清理 glibc 图形变量，使用应用原生库、Bionic 终端前缀及 Android 系统库。

    WINOID_LINUX_RENDERER=zink winoid-arm64 native /absolute/glibc-arm64-program
    WINOID_LINUX_RENDERER=android winoid-arm64 shell
    winoid-arm64 bionic-shell
    winoid-arm64 bionic /absolute/android-arm64-program

## 验证方式

- tools/linux/test_runner.py：启动器参数、环境隔离、Mesa 选择和进程退出。
- tools/minecraft/test_display.py：实际 GL 绘制，同步 / 异步读回、方向、缩放、GL 状态和共享槽慢消费者。使用软件 GL，不能代替 Android Surface 呈现测试。
- tools/minecraft/test_android_gles.py：使用实际 Mesa virpipe 与 VirGL 协议，通过游戏侧 GL 3.3 / GLSL 330 版本覆盖、着色器绘制和像素回读；服务端是软件 GLES 测试后端，不作为 Android 系统驱动通过的证据。
- tools/minecraft/test_mesa_reference.py：供应 Mesa 完整性、RTLD_NOW 加载、GLSL 330 和绘制；--hardware 要求可访问 KGSL 的主机。
- tools/test-minecraft.py：加载 APK 提供的新 GLFW，运行完整游戏、进入世界、输入、两次尺寸调整、音频及保存退出。软件 Vulkan 仅验证功能，不代表手机帧率。
- JVM 测试包含驱动 ZIP 的 ABI、路径、API 和失败清理；浏览器测试包含原生显示不请求 RGBA、独立帧率、显式 Bionic 选择及兼容显示设置。

设备 instrumentation 包含共享内存 JNI 交接检查。没有 Android 测试设备时，只编译这部分，不记为执行通过。构建结果见 VALIDATION_0.7.19.md。
