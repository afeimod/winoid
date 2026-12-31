# Winoid 0.7.12：Android 解压与原生显示连接修复

版本代码 49，包名 com.winoid，沿用 0.7.11 的升级签名。覆盖安装本次 APK 即可；Minecraft APE 继续使用 1.0.3，无需重新安装 APE 或删除玩家目录。

用户报告的 ZstdInputStreamNoFinalizer / UnsatisfiedLinkError 发生在首次解压 Linux 镜像时。0.7.11 引入的是面向桌面 JVM 的 zstd JAR，缺少 Android Bionic 版 libzstd-jni-1.5.6-3.so。环境尚未完成解压，因而没有进入游戏、GPU 或显示初始化。此前 Linux JVM 上的解压通过不能证明 Android JNI 打包正确。

本版将主应用和 X11 模块统一为官方 zstd Android AAR，JVM 测试单独使用桌面 JAR。解压先显式加载原生库，将缺少库的问题转换为 linux_decoder_unavailable，避免静态初始化异常终止工作线程。签名前检查所有 APK ABI 中的 zstd 原生库、ELF 架构、Bionic 依赖、JNI 符号和 DEX 类；同一检查可复现并拒绝旧 0.7.11 APK。

“ARM64 运行环境”增加“打开原生 X11 显示”按钮，调用应用现有 X11 启动器和 Android LorieView 显示层。面板分别报告画面连接与 X13 套接字状态；打开请求本身不会冒充连接成功。Linux 启动器 APE 和终端共享同一个 Android X11 套接字目录，通用 ARM64 环境变量也补齐该目录，PRoot 将其映射至 Linux 的 /tmp/.X11-unix，DISPLAY 为 :13。

“GPU 绘制自检”现在可在 Ubuntu 镜像尚未解压时单独运行；它检查 Android EGL/GLES 驱动与像素回读。X11 显示连接和 GPU 加速是两个独立状态。Minecraft 仍沿用原来的游戏画面输出路径和共享 GLES 服务，本版不改变渲染器或游戏资源。

增加 Android 设备端回归入口：使用 debug APK 与测试 APK 运行 am instrument -w -e check linuxArm64 com.winoid.test/com.winoid.desktop.CameraPreviewInstrumentation，检查 Android JNI 加载、压缩流往返以及实际 Linux 镜像解压。该检查只写测试缓存目录，不删除用户环境或存档。设备端入口已构建不代表真机执行通过，实际执行范围见随包测试报告。
