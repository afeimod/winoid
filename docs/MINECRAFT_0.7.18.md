# Winoid 0.7.18：按提供的 Mesa / sm / sm1 接入直接 KGSL

版本代码 55，包名 com.winoid。覆盖升级 APK，继续使用现有 Minecraft APE 1.0.3 和玩家存档。

本次实际使用 minecraft/mesa 中的 ARM64 glibc Mesa 24.3.4 二进制，包括 libEGL_mesa、libGLX_mesa、libgallium、kgsl_dri.so、zink_dri.so 和 libvulkan_freedreno。游戏仍是 glibc ARM64 Java，GPU 驱动在游戏进程内直接加载。Minecraft 和 Linux 启动器不再启动 VTEST 服务，不设置 GALLIUM_DRIVER=virpipe。

| 渲染选择 | 实际路径 |
|---|---|
| Mesa KGSL | Mesa EGL / Freedreno → /dev/kgsl-3d0 |
| Zink + Turnip | Mesa Zink → 提供的 Freedreno Vulkan ICD / Turnip → KGSL |
| GPU 兼容（实验） | 直接 KGSL，配套 MESA_GL_VERSION_OVERRIDE=3.3 与 MESA_GLSL_VERSION_OVERRIDE=330 |
| 自动 GPU | 先 KGSL；首帧前初始化失败时尝试一次 Zink；两者失败后显示错误 |
| CPU 兼容 | 仅用户明确选择时使用 llvmpipe |

参考 sm 的 MESA_LOADER_DRIVER_OVERRIDE、LIBGL_DRIVERS_PATH、LD_LIBRARY_PATH、VK_ICD_FILENAMES、XDG_RUNTIME_DIR 和 TU_DEBUG=noconform。路径迁移到应用私有、随镜像摘要更新的 graphics/mesa 目录；Vulkan ICD 中原来的 /opt/minecraft 绝对路径改为相对清单路径。GLVND 入口保留在 graphics/lib，供应 Mesa 的库目录在 GPU 进程的查找顺序中优先，CPU 模式使用独立的原 Mesa 库目录。没有通过把环境变量写为 virgl 来伪装驱动切换。

参考 sm1 继续使用 Fabric KnotClient、1.21.11 游戏和对应资源索引；使用 G1GC，并设置实际窗口宽高参数。最大堆内存继续由界面选项控制，不照搬 -Xms4G / -Xmx8G。游戏参数不直接执行参考脚本中的 shell 展开或 %U。

供应 Mesa 需要比原构建环境更新的 Wayland / XCB ABI。新增固定摘要的 Wayland 1.23.1、XCB 1.17.0 和 xcb-proto 1.17.0 源归档并在构建时编译，将匹配的依赖与 Mesa 一起打包；编译生成的 XCB 库移除构建目录 RUNPATH。RTLD_NOW 自检逐一解析 EGL、GLX、Gallium、Turnip 和 DRI 入口，避免仅因延迟绑定而漏报缺失符号。依赖来源、SHA-256 和 sm/sm1 摘要写入 mesa/provenance.json。

ARM64 环境面板的 GPU 绘制自检使用与 Minecraft 相同的 glibc 加载器、Mesa 和变量，可选择 KGSL、Zink + Turnip 或配套版本覆盖。探针创建 GL 3.3 core 上下文、编译 GLSL 330 顶点及片段着色器、绘制三角形并回读像素；输出真实 GL/GLSL/renderer 及加载的图形库路径。复制完整诊断也包括驱动来源、KGSL 节点可读写情况和展开后的环境变量。

版本覆盖可以解除 Mesa 的上下文或语言版本限制，但不会实现缺少的功能。最终能否运行以本机绘制自检、Minecraft 菜单和进入世界的结果为准。构建环境的软件 Vulkan 绘制不能替代 Adreno 真机验证。

构建：python3 tools/runtime/pack-linux.py；直接 Mesa 回归：python3 tools/minecraft/test_mesa_reference.py。后者明确用软件 Vulkan 测试供应 Zink；在可访问 KGSL 的 ARM64 主机上加 --hardware 才要求生产 KGSL / Zink 绘制通过。实际构建和测试结果见 [验证记录](VALIDATION_0.7.18.md)。

Linux ARM64 构建依赖包含 GCC、Meson Python 模块、Ninja、Make、pkg-config、libffi / Expat / Xau / Xdmcp 开发文件、patchelf 和 zstd。
