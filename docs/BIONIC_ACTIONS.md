# GitHub Actions 构建 Bionic Wine / Mesa / Box64

0.7.41 的盘符、首次前缀与 VirGL 修复说明见
[前缀与 GPU 修复](WINE_PREFIX_GPU_2027-01-02.md)。新版工作流生成两个 bionic.3 APE；
Bionic VirGL 需要包含 virgl Gallium 驱动的新 Mesa，旧运行库不能只修改清单版本。

将本次修改提交到 GitHub，保留 .github/actions/bionic-host、tools/wine-arm64ec、
tools/wine-global、tools/pack-ape.mjs、tools/linux、third_party/linbox-bionic 和现有
app 资源的目录结构。工作流调用仓库内的配方与脚本，仅复制 yml 不够。
无需上传 linbox-main、build 或本地编译工具链。

## 直接安装测试 Wine

1. 在 GitHub 的 Actions 中选 **Wine Bionic + APE (manual)**，点 Run workflow。
2. flavor 默认 wine；proton10 构建 Proton，both 分别构建两套。Mesa 默认参考配方的
   mesa-26.2.1，可填写其他标签或分支。Wine 11.0 / Proton 10 源码归档使用固定摘要。
3. 构建成功后下载 Winoid-wine-arm64ec-bionic 或 Winoid-proton10-arm64ec-bionic。
   解压 GitHub artifact ZIP，安装里面的 .ape 文件。tar.zst 是运行库备份，不是 APE。
4. 同时使用包含本次驱动接入修改的 APK；可运行仓库的 Android APK (manual) 工作流。
   旧 glibc APE 需要换成新生成的 Bionic APE。

Wine APE 自动包含 Bionic Mesa、X11、音频及其依赖，无需先运行另外两个组件工作流。
有根目录 wfm.exe 时进入 WFM；未提供时进入 Wine 自带 explorer.exe。
包内保留 WGL、Vulkan surface、D3D9 像素测试程序，启动日志显示各项结果。
没有在 GitHub Ubuntu runner 上运行 Android GPU 游戏；真机结果由安装测试确认。

2027-01-02 显示与启动修复：配套 APK 为 0.7.40；Wine 和 Proton 的 APE 版本分别为
11.0.0-bionic.2、10.0.0-bionic.2。两个包恢复 Wine 图标及 X11 / Android 原生显示选择。
X11 模式启动时自动打开显示窗口，包括全局分辨率为“跟随窗口”时。
原生模式由内置 X 服务提供窗口系统，Bionic 的 winoid-wine-display 将画面写入
Android TextureView 的共享帧缓冲，并转发键鼠和剪贴板输入；该模式不自动弹出 X11 窗口。
所需 libXtst、libXdamage 与显示程序随运行库一起构建、检查和打包。

Android mksh 对长期打开的 9 号文件描述符设置 close-on-exec，原来的 flock -n 9
因此报 Bad file descriptor。共享 loader 改为通过标准输入传递同一锁描述符，仍保留
前缀的并发保护；升级 APK 时也会刷新指向原生 flock 程序的软链接。
此修复不需要删除 Wine 前缀或应用数据。已有 bionic.1 APE 的锁问题可由新 APK 修复；
恢复显示选项和 Wine 图标需重新运行 Wine 工作流（flavor=both），安装新生成的两个 APE。
旧运行库归档不含原生显示程序，不能仅修改清单冒充新版本；需重新构建运行库。

本地回归包括 Android /system/bin/sh 下的真实 loader 配置、两个 APE 的实际打包头和图标、
现有 X 服务上的真实共享帧与键盘输入、启动页显示选择及自动开窗。Xvfb 的验证不代表
手机 GPU、DXVK 游戏或 Android 音频已经实机通过。

## GPU 路径

| 启动页选项 | OpenGL / WineD3D | Vulkan / DXVK |
| --- | --- | --- |
| Mesa Freedreno · KGSL | Bionic Mesa KGSL + GLX/DRI3 | 所选 Vulkan ICD |
| Mesa Zink + Turnip | Bionic Zink → Turnip | 内置 Turnip ICD |
| Zink + 系统 Vulkan | Bionic Zink → X11 wrapper → Android Vulkan | 同一 wrapper ICD |
| Zink + 自定义驱动 | Bionic Zink → 所选驱动；Android 驱动经 X11 wrapper | 同一所选 ICD |
| CPU | softpipe | 使用明确配置的 Vulkan 路径 |

Wine 全局配置中的 Vulkan 来源可覆盖“跟随渲染器”。自定义驱动先在 GPU 驱动管理器中
安装并选中，Bionic Wine 校验其 Android ABI。Freedreno/Turnip 取决于设备支持；
系统和自定义路径已接入 wrapper，实际扩展支持与呈现结果以真机探针为准。
共享 Wine loader 重复加载配置时保留 Bionic 所选 ICD，避免覆盖成旧 glibc Turnip 路径。

参考：本地 linbox-main/rootfs/projects/mesa/build.sh、WrapperDriverSupport.kt、
WineEnvBuilder.kt；MiceWine 的 natsumerinchan/MiceWine-Application 快照
ed4e74c7e23431a37a24854cf4670d19d6b87526 中 core/EnvVars.kt 的
Turnip/Zink、Android/Zink 配置。这里沿用 Vulkan 驱动加 Zink 的接法。

## 独立组件

| 工作流 | 默认版本 | 产物 |
| --- | --- | --- |
| Mesa Bionic (manual) | mesa-26.2.1 | winoid-mesa-…-aarch64-bionic.tar.zst，含 GL/EGL/GBM、Zink、Freedreno、Turnip 和依赖 |
| Box64 Bionic (manual) | v0.4.4 | winoid-box64-…-aarch64-bionic.tar.zst，以及单独的 guest-libs 兼容库归档 |

组件归档采用 usr/ 布局，目标前缀固定为 /data/data/com.winoid/files/rootfs/usr，
不是其他 Android 包名可直接通用的包，也不是 APK 的驱动导入 ZIP 格式。
Box64 主程序使用 /system/bin/linker64，ARM64 dynarec；配方中的 x86 与 glibc
兼容库单独打包，不放进 Bionic 宿主库目录。Wine ARM64EC 默认使用 FEX PE 模块，
构建 Box64 不会自动把该 Wine 的 x64 转译器换成 Box64。

所有归档附带 SHA-256；组件内 build-info.json 记录所选 ref 和实际源码 commit。
检查器拒绝宿主 glibc ELF、错误架构、断链、缺失动态依赖与缺少的 GPU 组件。
三个工作流均上传独立的 logs artifact，失败时下载后提供其中日志即可继续修正。

构建机固定安装 Meson 1.12.1，并在下载 NDK、编译依赖前测试交叉链接。
Meson 1.13.1 会在此交叉构建中生成空的 `-Wl,-rpath,`，使 FreeType 链接报
`ld.lld: error: stray --end-group`；Wine / Proton 因此都会在 APE 打包前中止。
遇到该错误时需用修复后的提交重新运行工作流；诊断结果见 `meson-cross.log`。

本机是 ARM64，尚未在这里完成参考 x86_64 NDK 工具链的全量 Wine/Mesa/Box64 构建。
工作流校验与脚本回归通过不代表 GitHub 的首次完整构建或手机游戏运行已经通过。
