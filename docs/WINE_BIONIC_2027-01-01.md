# Bionic Wine ARM64EC 修正

先前 Wine 11 / Proton 10 的 Unix 侧是 Ubuntu glibc，FEX Unix 插件也来自 Ubuntu deb。
这没有实现用户要求的 LinBox Bionic 构建。原先生成的 APE 仍是 glibc 包，更新 APK
不会将这些二进制转换为 Bionic，需要重新构建并安装新的 Bionic APE。

当前构建入口固定使用提供的 linbox-main/rootfs 的 hangover-wine 配方。
参考快照位于 third_party/linbox-bionic，原始文件摘要在 UPSTREAM.json，保留 GPL-3.0
许可。Wine 11.0 和 Proton 10 的源码归档沿用已固定的 SHA-256，不取浮动分支。

- Unix：NDK r29、Android API 28、aarch64 Bionic，解释器必须是 /system/bin/linker64。
- PE：arm64ec、aarch64、i386，同时校验 ARM64X 的 CHPE 元数据；不允许架构降级。
- 依赖：按参考配方构建 X11、Mesa/Turnip/Zink、PulseAudio/ALSA、GStreamer/FFmpeg、
  GnuTLS、字体库与 libandroid-shmem，并保留 Android 堆标记、locale、同步和 noexec 补丁。
- 产物检查：拒绝 glibc ELF、错误 Unix 架构、缺失 DT_NEEDED、缺失 PE/FEX/音频/中文资源。

APK 0.7.38 增加显式 libc=bionic 的 APE 声明。此分支直接运行 Android shell 和
Bionic Wine，安装前校验归档摘要、大小及 Wine ELF 解释器，不准备 Ubuntu，不经过 PRoot。
运行库安装到 /data/data/com.winoid/files/rootfs/usr，连接内置 X11 :13。
全局组件配置、字体、分辨率与 D/E 盘使用真实 Android 路径。音频由参考配方的
Bionic PulseAudio 和 OpenSL ES sink 输出。补充原生 flock 工具，避免依赖 Android
系统是否包含该命令。运行期间禁止替换另一套 Bionic Wine 的共享依赖目录。

当前 Bionic 声明只支持 X11。旧版基于 glibc Xvfb 的“原生显示”不会用于 Bionic 包。
默认图形路径为参考 Mesa 的 Zink + Turnip；CPU OpenGL 使用 softpipe。
系统 Vulkan 通过 APK 内置 X11 wrapper 接入；自定义 Android 驱动通过 wrapper 与
ADRENOTOOLS_DRIVER_PATH/NAME 接入，已有 X11 WSI 的 Bionic 驱动使用自己的 ICD。
Zink 与 DXVK 使用同一个所选 ICD。启动页同时提供这些 GPU 模式和驱动管理入口。
旧 glibc 包继续使用它们原来的独立启动路径。

构建主机使用 Linux x86_64，与参考的 NDK/llvm-mingw 宿主一致：

    sudo -E bash third_party/linbox-bionic/host-deps.sh
    sudo mkdir -p /data/data/com.winoid/files/rootfs/usr /data/data/com.winoid/files/usr/tmp/.X11-unix
    sudo chown -R "$(id -u):$(id -g)" /data/data/com.winoid
    bash tools/wine-arm64ec/build-runtime.sh arm64ec
    WINE_SKIP_RUNTIME_BUILD=1 bash tools/wine-arm64ec/build.sh

Proton 使用 WINE_FLAVOR=proton10。归档输出到 build/wine-dist/*-arm64ec-bionic.tar.zst，
APE 输出到 build/wine-bionic/<flavor>/。GitHub 手动工作流为 Wine Bionic + APE (manual)，
默认生成可安装的 APE；没有 wfm.exe 时使用 Wine 自带 explorer.exe。
另有 Mesa Bionic、Box64 Bionic 独立工作流，使用步骤见 BIONIC_ACTIONS.md。

本次开发主机为 ARM64，运行构建入口会明确报告参考工具链需要 x86_64，不再退回
宿主 glibc 编译。因此本机尚未产出新 Bionic Wine 运行时/APE。APK 编译、JVM/浏览器
回归和 ELF 校验器测试的结果与完整 Wine 构建、Android 真机游戏测试必须分别记录。
