# Minecraft APE 原生入口

输入为工作区提供的 minecraft/。客户端为 .minecraft/ 内的 Java 1.21.11、Fabric 0.18.4 与原有模组、资源和三个存档。外层 mc 脚本启动专用服务器，不作为客户端入口；服务器文件保留在包内 extras/server/。

包采用植物大战僵尸相同的 APE2 大文件资源块、512 KiB 上传、SHA-256 固定校验、私有目录首次解压和独立玩家数据目录。Android 宿主只启动配套固定组件；不会执行包内 HTML 提供的任意命令。

Java 21 由打包机 OpenJDK 的 jlink 生成，使用 APK 现有 ARM64 glibc。修改的 GLFW 3.4 以 EGL pbuffer 输出 RGBA，默认按窗口和设备像素比确定清晰度，支持 640–2560 × 360–1600 内随窗口调整；重建 pbuffer 后同步窗口和帧缓冲回调，清除原配置里强制的 1024×768 和全屏设置。首次迁移恢复自动 GUI 比例，后续保留玩家自行选择的比例。

Android GPU 模式通过 Mesa virpipe 将 OpenGL 指令交给独立的 Android ARM64 VirGL 服务，再调用手机原生 EGL/GLES 3.2 驱动。0.7.7 参照植物大战僵尸使用显式 GLES pbuffer 上下文回调，并关闭该路径的 VirGL 跨线程同步。GPU 服务先检测实际驱动并拒绝软件驱动；自动模式初始化失败或启动早期异常退出时尝试一次 CPU 兼容，并在标题栏显示回退。显式 Android GPU 模式失败时直接报告错误。GPU 服务和依赖从 third_party/minecraft-gpu 的固定源码离线构建，不需要 root。手机驱动兼容性仍需真机验证。CPU 模式使用 llvmpipe，LLVM generic 避免 Android 内核禁用 SVE 时异常退出。

底部不再放置游戏按键，使用桌面悬浮球的虚拟手柄/键盘。渲染选择、分辨率、文字输入、全屏与日志均在窗口标题栏。画面按比例适应窗口，鼠标坐标扣除留白；菜单触控上下滑动滚动选项、横向拖动滑块，游戏中拖动调整视角。提供 C.utf8 locale 以正确处理中文路径。OpenAL Soft 的 loopback 输出 44100 Hz 双声道 PCM，由 Android AudioTrack 播放。

打包前将 GLFW 3.4 原始源码归档放在 build/minecraft/glfw-3.4.tar.gz。脚本验证 SHA-256 c038d34200234d071fae9345bc455e4a8f2f544ab60150765d7704e08f3dac01，来源为 glfw/glfw 的 3.4 标签。完整修改后的 GLFW 源码、补丁源文件、运行库许可进入 notices/。

0.7.9 / APE 1.0.2 针对真实调用栈修复错误处理：TinyFD 的消息框改由固定 JNI 适配层记录到启动日志，原 JNI 重命名为依赖保留，相关 LWJGL 原生摘要同步更新。GLFW 记录原始错误，在 VirGL 的 EGL 属性不匹配时仅去除可选标志重试一次，保留请求的 GL 版本与核心模式。原生回归工具为 tools/minecraft/test_compat.py。手机硬件上下文是否可用仍需真机验证。

0.7.10 继续使用 APE 1.0.2，新增宿主侧“GPU 兼容（实验）”。该模式仅在客户端设置 MESA_GL_VERSION_OVERRIDE=3.3，不增加扩展支持；自动模式仅在首帧之前的 EGL_BAD_MATCH 上尝试一次。手动 Android GPU 仍使用原始能力检查，具体限制和验证范围见 docs/MINECRAFT_0.7.10.md。tools/minecraft/EglProbe.c 用于检查打包的 Mesa 运行库能否创建 3.3 上下文及其实际扩展。

0.7.11 / APE 1.0.3 将 Linux 环境提升为项目共享环境。Linux 启动器 APE 使用 Ubuntu/PRoot；Minecraft 直接使用该镜像中的显式 glibc 加载器和共享 Mesa，保持快速文件访问。游戏输出实时 FPS，诊断记录 Linux 镜像与图形目录。Wine/FEX 本体未内置。详见 docs/MINECRAFT_0.7.11.md。

先运行 python3 tools/runtime/pack-linux.py 准备共享 Linux 图形镜像，再运行 python3 tools/pack-minecraft.py。仅准备运行目录用 --stage-only；对已测试目录生成包用 --reuse-stage。打包会移除与共享图形目录字节完全一致的重复库，保留游戏音频适配库。输出在 build/minecraft/，不写入 apeshop、不分卷、不发布。Minecraft-上架元数据.json 暂不含 URL，待完整 APE 上传后再添加真实链接并生成商店条目。

测试工具为 tools/test-minecraft.py；MC_GAME 可以指向由 Android 同一解压器解包后的目录。它使用 APK 相同加载器与启动参数，捕获实际画面、音频和鼠标状态，通过菜单进入提供的世界，发送移动/视角输入，正常关闭游戏。测试资料在单独的 test-profile/，不回写输入和待分发包。

渲染环境的共同来源为 app/src/main/assets/minecraft-renderers.json；Android 的 MinecraftRendererConfig 与 Python 的 tools/minecraft/renderer_config.py 均展开该文件。GPU 模式必须提供 VTEST socket，CPU 模式不会携带 socket 或 GL 版本覆盖。着色器缓存放在独立的可写目录，完整诊断保留实际渲染环境。原生 GLES 绘制自检和软件驱动拒绝回归见 tools/minecraft/test_gpu_backend.py。

测试通过 tools/minecraft/runtime_config.py 同时校验、展开 APK 的 glibc.zip 与 support.zip，按两个摘要生成与 Arm64Environment 一致的运行库目录名，避免遗漏公共库或混入上次测试的旧文件。

0.7.18 改为直接加载用户提供的 Mesa KGSL / Zink + Turnip，移除 Minecraft 的 virpipe/VTEST 路径。兼容模式配套 GL 3.3 / GLSL 330；自动模式只切换硬件路径，CPU 由用户明确选择。sm / sm1 参数迁移、依赖与自检见 docs/MINECRAFT_0.7.18.md。

0.7.24 同时支持 glibc 直连 KGSL/Zink 与显式选择的 Bionic VirGL GLES/Zink 后端；上文 0.7.18 的移除说明只描述该历史版本。当前驱动路径、fence 等待线程、显示指标及复测步骤见 [GPU 性能手册](../../../docs/GPU_PERFORMANCE.md)，通用 APE 制作见 [开发教程](../../../docs/APE.md)。
