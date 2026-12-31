# Winoid 0.7.21：GPU 版本变量与 TZST 驱动导入

版本代码 58，包名 com.winoid。继续使用现有 Minecraft APE 1.0.3 和存档。

用户的 0.7.20 日志已经成功创建系统 Vulkan 实例、枚举 Adreno 740；本次失败发生在 Bionic Zink 创建桌面 OpenGL 3.3 上下文时，错误为 zink_gl33_context。修复覆盖该上下文建立前的环境，实际厂商驱动能否完成绘制仍需手机复测。

OpenGL / GLSL 变量成对设置为 MESA_GL_VERSION_OVERRIDE=3.3、MESA_GLSL_VERSION_OVERRIDE=330：

- 默认直接 KGSL 的 Android GPU 模式，以及原有 android-compat 模式。
- 系统 GLES 的 virpipe 游戏进程。
- 系统 Vulkan、自定义 Vulkan 的 virpipe 游戏进程，以及独立 Bionic Zink 服务进程。服务的 --probe 和正式启动经过同一个入口，在加载 Vulkan 前设置变量，并将实际值写入 GPU 日志。
- 共享 winoid-arm64 启动器的 Android GPU 路径，包括 native 和 proot 两种启动方式。

保留现有 Zink + Turnip 直接模式的版本行为。所有 Bionic 路径仍要求着色器编译、绘制和像素回读成功；版本变量不代替能力验证。系统驱动与自定义驱动的加载隔离继续保留。

驱动安装原先只有 ZipInputStream，无法读取用户提供的 adrenotools-Turnip_Gen8_V37.tzst。本版按文件头识别 ZIP 与 tar+zstd，支持 .zip、.tzst、.tar.zst，无需手动重打包。文件选择器允许选取不同 MIME 类型的驱动包；管理面板同步显示支持格式。保留 ARM64 Bionic ELF、Android API、目录越界和大小限制，tar 额外拒绝链接、稀疏文件与特殊条目。失败清理暂存目录，已有驱动和选择不受影响。

参考包根目录包含 meta.json 与 libvulkan_freedreno.so，库大小 13,896,584 字节。元数据为 Turnip Gen8 V37，描述为“Turnip for a8xx”，minApi=28。该包用于检验安装、持久化选择与 ELF 校验；用户日志设备为 Adreno 740，安装通过不代表驱动适配该设备。参考包不随 APK 内置，也不替用户自动选择。

覆盖安装 APK 后，可先验证“Bionic Zink + 系统 Vulkan”；GPU 日志应出现 WINOID_GPU_MESA_GL_VERSION_OVERRIDE=3.3 和 WINOID_GPU_MESA_GLSL_VERSION_OVERRIDE=330。自定义驱动通过“安装 / 管理 GPU 驱动”导入，选择适配本机 GPU 的包后执行验证。无需重装 APE 或清空存档。
