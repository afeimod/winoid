# APK 内的 Wine 全局配置

新 Bionic APE 的构建与安装步骤见 ../../docs/BIONIC_ACTIONS.md。Bionic Wine 的系统
Vulkan 接入内置 X11 wrapper，自定义 Android 驱动经 wrapper 和 ADRENOTOOLS_DRIVER_*
加载；已有 X11 WSI 的 Bionic 驱动使用自身 ICD。共享 loader 保留 Bionic 路由。
下文关于 glibc 驱动桥的限制适用于此前已经发布的 glibc APE。

驱动选择与 OpenGL 传输现已独立：Mesa、系统和自定义选项均不强制切到 VirGL。DXVK / VKD3D 的 Vulkan ICD 可在全局配置单独设置；系统 / 自定义选择不再被覆盖为内置 Turnip。共享 `vulkan.sh` 同时供内置启动脚本和其他 Wine APE 的 loader 使用。ICD 路径使用 Linux 环境内的路径。

驱动管理器保留 glibc 与 Bionic ARM64 驱动原始二进制。glibc 自定义 ICD 绑定到 `/opt/winoid/wine-driver`，已有 ICD 的版本和功能字段保留；Bionic Zink 探针缺失不再禁止安装或选择 Wine 驱动。当前内置 Wine / Proton 是 glibc，Android 系统或 Bionic 驱动的直连仍需要匹配的桥接库；应用包可提供 `share/vulkan/icd.d/sysvk_icd.json`、`lib/sysvk_icd.json`，或设置明确的 ICD 路径。缺少桥接时报告真实 Vulkan 加载失败，不自动换回 Turnip，也不以无关的 OpenGL 探针阻止 GDI / Vulkan 应用启动。

APE 外窗及 X11 显示窗口按 Wine 固定分辨率初始化，超出桌面可用区域时等比缩小。X11 跟随窗口使用 `native fitwin` 握手，保持宿主尺寸并撑满 Wine 客户区，防止自动贴合再次把 RandR 钉成旧尺寸；显示层继续拉伸铺满。

2027-01-01 包修复：共享 loader 为其他 Wine APE 同样导入 dxvk.reg 的 105 项覆盖，并通过注册表标记保留后续用户修改；新音频模块为旧前缀补齐两种 PE 架构的 winepulse.drv。动态进度从创建前缀持续到各项图形探针结束。D/E 盘仅为软链接，清理前缀的外部数据保护有 shell 和 JVM 回归验证。

配套 Wine 11.0.0-8、Proton 10.0.0-3 包含 PulseAudio、管道混音输出和全部动态依赖；APK 的 WineAudioStream 将 48 kHz 双声道 PCM 写入 AudioTrack。Wine/Proton 的 WinMM 探针均验证了 PCM 到达 FIFO；这不代替 Android 播放验证。

窗口右上角菜单、标题栏右键菜单和任务栏窗口菜单中，窗口操作上方的「Wine 全局配置」打开同一个设置窗口。配置由 Android SharedPreferences 保存，供所有已安装的 Wine / Proton APE 使用。保存前需停止 Wine 会话，下一次启动应用配置；各 APE 的 Wine 前缀保持独立。

- opt/conf 提供 Wine、Mesa、同步和 Box64/Box86 参数及枚举选项。旧应用的绝对路径不导入；GL/Vulkan 驱动路径和 GL 版本由现有渲染选择管理。
- opt/locale.conf 提供默认 zh_CN.utf8。APK 附带中文、繁体中文、英文和日文的 glibc UTF-8 locale，并在 Wine 进程运行前设置 LOCPATH、LANG 和 LC_ALL。
- DXVK 和 WineD3D 互斥，支持所有参考包版本和 Wine 内置 WineD3D。默认 DXVK 2.5.3.1。切换时恢复之前备份的前缀 DLL，然后安装当前组件，避免残留混用。WINEDLLOVERRIDES 同步切换。
- VKD3D 默认 vkd3d-proton-3.0.1-0，可切换另一个参考版本或恢复 Wine 内置实现。
- FEXCore 和 WowBox64 互斥，默认使用共享的 FEXCore 2609，也可使用 APE 附带的 FEX。WowBox64 用于 i386，ARM64EC 的 x64 转译仍由 FEX 处理。启动前设置正确的 HODLL / HODLL64，并更新官方 Wine 使用的 Wow64 注册表项；同时保留用户参考中 HOLLD 的兼容环境变量。
- 中文字体补丁安装 TerminalCJK.ttf，字体族为 Sarasa Mono SC，并设置 Wine 字体替换。
- 分辨率支持跟随窗口、常见预设及自定义宽高，范围为宽 640–2560、高 360–1600；同时控制 X11 和 Android 原生显示。X11 固定分辨率使用拉伸铺满，窗口大小变化不改变所选渲染尺寸。
- Android 启动器将应用私有目录映射到 /dev/shm，并提供有效且持久的 machine-id；新配置默认关闭 WINEESYNC/WINEFSYNC，可在高级设置中调整。现有保存的环境参数继续保留。
- CNC-DDraw 暂不打包。

Gradle 的 packWineGlobal 在构建 APK 时调用 pack.py，把参考归档规范化成共享 DLL 资源和目录清单，并生成 locale 数据。构建主机需有 Python 3、zstd、localedef 和 /usr/share/i18n（Ubuntu 的 locales 包）。Android 在首次启动 Wine 时解包一次，后续按资源摘要复用。配置按每次启动生成快照，保存设置不会修改运行中的 Wine。

Wine 的原生 ELF 加载器及预加载器保持原样。安装后的 APE 启动脚本通过专用入口调用共享配置脚本；初始化前缀、安装 DLL、更新注册表后才运行目标 Windows 程序。Wine 子进程继承同一套环境。每个前缀使用文件锁防止并发修改，配置和组件摘要没有变化时跳过安装。

验证：

    python3 -m unittest discover -s tools/wine-global -p 'test_*.py' -v
    npx playwright test tests/wine-settings.spec.mjs tests/ape-linux.spec.mjs
    xvfb-run -a /usr/bin/python3 tools/wine-global/check_runtime.py build/wine-ec/<stage>/linux

最后一项使用真实的 ARM64EC Wine 执行 ARM64EC、x64、i386 探针，切换 FEX / WowBox64，并验证 DLL、中文 locale 和字体补丁。测试日志在 build/wine-global-runtime/。
