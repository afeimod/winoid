# Minecraft APE / Winoid 0.7.6 重建版

手机 Download 内的 Winoid-0.7.6.apk 和 Minecraft-1.21.11-1.0.0.ape 为配套文件。本次重新构建替换早期仅有 CPU 渲染的同名文件；请同时安装本次 APK 和完整 APE。包名 com.winoid、版本代码 43，签名沿用本机 0.7.5，可覆盖更新。相同 APE ID 覆盖安装保留已有独立玩家目录和存档。

先覆盖安装 APK，再在 APE 应用商店选择“本地安装”，选中完整 .ape。需要 ARM64 设备，首次启动建议预留至少 4 GB；可用磁盘空间与 WebView 实际存储配额是不同条件。玩家名使用 1–16 位字母、数字或下划线，默认游戏堆内存 1536 MB，可调整。

本次修复：

- 标题栏提供自动 GPU、Android GPU、CPU 兼容选择，显示实际模式与驱动信息；文字输入、全屏和日志按钮也在标题栏。
- Android GPU 模式使用 Mesa virpipe → Android ARM64 VirGL 服务 → 手机原生 EGL/GLES 3.2。服务会检测驱动并拒绝软件渲染冒充硬件加速。自动模式初始化失败或启动早期异常时回退一次 CPU，并明确显示“已回退 CPU”；显式 GPU 模式失败时报告错误，可切换 CPU 重试。
- 默认游戏画面 960×540，窗口变化时同步 GLFW 窗口、EGL pbuffer 和游戏帧缓冲，支持 640–1280 × 360–960 范围。清除提供配置强制的 1024×768、全屏及旧 GUI 缩放设置，菜单按实际画面重新布局。
- 移除底部独立虚拟按键，使用桌面悬浮球的手柄和键盘。画面按比例适应窗口，输入坐标扣除留白。WASD 移动，拖动视角，左键破坏、右键放置。

包内使用提供的 Minecraft Java 1.21.11 / Fabric 0.18.4 客户端，保留原有模组、资源和三个存档；外层专用服务器资料保留在 extras/server/。APE2 使用与植物大战僵尸相同的二进制资源、512 KiB 上传、固定摘要校验和私有目录解压方式。首次运行将玩家资料复制到独立目录，后续读写该目录。音频通过 OpenAL loopback 和 Android AudioTrack 播放。

最终文件大小和 SHA-256 以 Download 内的 Minecraft-上架元数据.json、Winoid-0.7.6-SHA256.txt 为准。测试记录位于 Winoid-0.7.6-Minecraft-测试报告.json。GPU 协议链路的构建机测试使用 Linux ARM64 软件 GLES 后端，不能代替手机原生 GPU 验收；Android APK 内的 WebView、设备驱动和完整安装启动流程仍需手机端验证。

本次发布构建与 Lint 通过（0 错误，原有 283 警告、34 提示）。244 项 JVM、6 项 Minecraft 界面测试，以及完整 APE 安装/桌面重载、仙剑安装启动、时钟安装/重载/卸载三项浏览器回归通过。正式解压器校验最终包内 5,454 个文件一致。最终包内游戏通过 VirGL 协议进入存档，输出 700 帧、629 个音频包，其中 223 帧世界画面；移动、视角、960×540 → 800×450 运行中缩放和退出保存通过。完整 APE 浏览器安装使用 4 GiB 测试配额，该设置只作用于测试。

完整包仅保留本地和 Download，没有加入 apeshop、没有上传 GitHub、没有上架。上传本次完整 APE 后，将真实下载链接提供给助手，再按本次文件大小和 SHA-256 建立商店外链。无需分卷或再次打包。

构建复现：Python Meson、Ninja、NDK r26d；Linux ARM64 构建机需要 clang-19、lld-19、llvm-19。GPU 固定源码与许可在 third_party/minecraft-gpu/，Gradle 自动执行 tools/minecraft/build_gpu.py。游戏运行目录准备见 examples/ape/minecraft/README.md；重新准备用 python3 tools/pack-minecraft.py --stage-only，打包已准备目录用 python3 tools/pack-minecraft.py --reuse-stage，随后构建 APK，确保内置 minecraft-runtime.json 与最终 APE 一致。
