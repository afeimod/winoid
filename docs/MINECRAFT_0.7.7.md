# Minecraft 兼容性更新 / Winoid 0.7.7

配套文件为 Winoid-0.7.7.apk 与 Minecraft-1.21.11-1.0.1.ape。先覆盖安装 APK，再从 APE 应用商店的“本地安装”覆盖安装完整 APE。沿用 com.winoid 包名和原签名，版本代码 44；相同 APE ID 更新保留独立玩家目录与存档。需要 ARM64，首次启动建议预留 4 GB 可用空间。

本次针对 0.7.6 的 GPU 启动、字体放大模糊和菜单无法触控滚动更新：

- GPU 服务参照植物大战僵尸的原生路径，使用 eglGetDisplay、eglChooseConfig、eglCreateContext、eglCreatePbufferSurface 显式建立 Android GLES 上下文，由 VirGL 回调使用。避免请求桌面 OpenGL 4.x 上下文，关闭该路径的 VirGL 跨线程同步。保留硬件驱动检测、自动模式失败后一次 CPU 回退与显式 GPU 错误报告。
- 默认“原生清晰”按窗口尺寸与设备像素比确定帧缓冲，最高 2560×1600；可在标题栏切换 75% 或 50%。GLFW 窗口、EGL pbuffer 与游戏帧缓冲同步缩放，Canvas 使用像素采样，避免固定低分辨率的平滑放大。
- 首次使用新版时清除旧包强制的 GUI 缩放，恢复自动适配；以后保留玩家自行设置的 GUI 比例。每次启动仍解除旧的固定窗口尺寸和全屏覆盖。
- 未锁定视角的菜单里，触控上下滑动发送鼠标滚轮事件，鼠标位置同步到所滑动的选项区域。点按选择、横向滑块拖动和游戏中的拖动视角继续保留。
- 启动日志增加 GPU 初始化阶段与“复制完整诊断”，包含 GPU 服务、游戏 JVM 和最近崩溃记录。自动回退时保留 GPU 错误日志。

本次构建机的 GPU 协议验证使用同一 EGL 回调后端和软件 GLES 驱动；这不能证明 Adreno 等手机原生驱动已经通过验证。真机启动失败时，打开标题栏日志并复制完整诊断，便于确定最后完成的初始化阶段。

完整 APE 仅在本地交付，没有上架或上传；上架元数据不含下载 URL。构建与测试结果见随包的 Winoid-0.7.7-Minecraft-测试报告.json，文件摘要见 Winoid-0.7.7-SHA256.txt。

复现：按 build/gradle07.sh 指定 NDK 与 SDK；python3 tools/pack-minecraft.py 准备并打包完整运行目录，再构建 release APK。若复用 stage，先重建修改过的 GLFW，再使用 --reuse-stage 打包，确保 APK 中 minecraft-runtime.json 与最终 APE 配套。GPU 源码固定于 third_party/minecraft-gpu/，Gradle 自动执行离线构建。所有生成物位于 build/minecraft/。
