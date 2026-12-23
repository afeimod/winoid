# Winoid 终端移植

源：`/root/linbox` 的 TerminalApp、BootstrapInstaller、TermuxSessionController、terminal-emulator/view、PTY/FIFO JNI、18 个终端脚本及离线 aarch64 bootstrap。应用 ID 固定 `com.winoid`；主命名空间 `com.winoid.desktop`。终端包为 `com.winoid.desktop.apps.terminal`、模拟器包为 `com.winoid.desktop.termux`。共用现有 `com.linbox.LinBoxApp` 的 SettingsStore/themeManager；未引入整个 Linbox UI。

## 功能

- 真实 PTY login shell、VT 终端模拟、ANSI/OSC、UTF-8/CJK 字体、文本选择/复制/粘贴、滚动、鼠标追踪与双指字号缩放。
- 两排快捷键、Ctrl/Alt 单次粘滞与长按锁定、方向键按住连发、可切换符号层。
- 点击终端正文会先令宿主窗口可接收 IME，再显式请求系统输入法；终端快捷键按钮使用相同的可见性切换逻辑。主 Activity 保持 `adjustNothing`，输入法 inset 只作用于终端 Compose 内容区，避免 XP 整桌面跟着缩放。需要在设备上确认厂商输入法的实际 inset / 焦点行为。
- 进程内持久 shell、显式新建/结束会话、前台通知服务、可选 CPU 唤醒锁。原版为共享单会话，`newSession` 会结束旧 shell；UI 离开组合只卸载视图。
- 安装进度/错误/重试、bootstrap SHA-256、staging 解压、符号链接、权限、增强组件修订迁移、离线救援库、apt 源修复。
- dpkg 三层包装器、apt Pre-Install/Post-Invoke、官方 deb 重打包、等长原生 reprefix、缓存幂等、dpkg 自升级候选自检。缺少 reprefix 或存在残留路径时拒绝包安装，不把失败标记为完成。
- `theme/start/apps/open/winver` FIFO 桥、glibc-runner、镜像/包修复/tarxz 导入工具；终端内介绍使用“Winoid 终端”，应用自有命令优先提供 `winoid-*` 名称（如 `winoid-x11`、`winoid-x11-stop`、`winoid-container`），旧 `linbox-*` 文件名保留为兼容符号链接。
- 独立可见终端设置：6 个背景色、自定义色、SAF 图片、纯色恢复、透明度、语言、后台 CPU 唤醒。沿用已有偏好存储。
- X11 CLI、XKB 离线数据、APK/native library 环境定位、显示分辨率握手。X11 renderer/input/settings 由独立 X11 模块提供。
- 保留可选 rootfs/DXVK 资产部署和容器 CLI 脚本，使用独立归档适配器；不带容器管理 UI 和 Wine 实际发行二进制。

## 前缀安全

实测 `com.winoid`、`com.linbox`、`com.termux` 都是 **10 ASCII 字节**。最初对长度的人工判断被 C `_Static_assert` 拦截，最终使用标准 `/data/data/com.winoid`，没有重复斜杠。Kotlin 和 C 都只把完整 `data/data/com.termux`、`data/data/com.linbox` 路径按等长字节替换为 `data/data/com.winoid`；不把 ELF 解码成文本，也不改合法 `com.termux.x11.CmdEntryPoint` 类名。目录名通过 filesystem rename 改名。Java/Kotlin/JNI 包名独立重命名为 `com.winoid.desktop.*`。

完整私有目录可执行文件需要 **targetSdk 28**，target>=29 的 Android W^X/SELinux 限制不能通过声明权限解决。安装器遇到错误 target 会给出明确失败。当前离线 bootstrap 只有 aarch64；JNI/reprefix 构建覆盖 4 ABI，但不能声称其他 ABI 有离线运行环境。主 Android 用户可用；次用户路径会显式拒绝，需要针对对应用户路径重建 bootstrap。

## lead 集成

1. 主 Gradle `applicationId="com.winoid"`、`namespace="com.winoid.desktop"`、targetSdk=28。应用现有 Compose/coroutines/commons-compress/xz 已足够；可选 tzst 加 `com.github.luben:zstd-jni:1.5.6-3`。
2. `apply(from="terminal-native.gradle.kts")` 注册 Exec native task；主 Gradle jniLibs srcDir 指向 `build/terminal-native`，`packaging.jniLibs.useLegacyPackaging=true`，noCompress `zip/gz/tgz/xz/tzst/zst`。脚本不改既有 assets sourceSets。
3. Manifest 注册 `com.winoid.desktop.apps.terminal.TerminalKeepAliveService`，exported=false，foregroundServiceType=specialUse，specialUse property 为 terminal session；权限 WAKE_LOCK、FOREGROUND_SERVICE、FOREGROUND_SERVICE_SPECIAL_USE。
4. 入口：`TerminalHost.initialize(applicationContext) { command, args -> ... }`。回调供桌面处理 theme/start/open/apps/winver。无回调时保留 theme/open/log fallback。初始化仅迁移已有安装，不提前解压 bootstrap。
5. 显示 `TerminalScreen(onBack={...})`；设置 `TerminalSettingsScreen(onBack={...})`。真实终端安装在 UI 组合后按需启动。
6. 快捷操作 `TerminalQuickBus.dispatch(action)`：`newSession/recreate`、`keyboard/toggleKeyboard`、`copy`（复制整个 transcript，精确文本选择仍由长按菜单）、`paste`、`fontDecrease`、`fontIncrease`、`toggleSymbolLayer`。返回 false 表示视图未就绪。settings 由宿主切换组合。
7. `TermuxTerminalHolder.hasLiveSession()`，`newSession(context)`，`closeSession(context)`；`TerminalHost.closeSession()` 显式停止。UI 卸载不关 shell。桌面 sessionId 可在 recreate 时保持不变。
8. 状态 `TermuxBootstrapInstaller.state` 和 `extrasReady`；ready 要求 `(Installed 或 isInstalled(context)) && extrasReady`，Failed(message) 与 Installing(progress,message) 应转发桌面。
9. X11 路径 `TermuxEnvironment.prefixPath(context)`，保持 `.linbox-x11-res`、`.linbox-x11-screen` 握手协议。refreshX11Env 写入 LINBOX_APK_PATH、LINBOX_NATIVE_DIR、LINBOX_X11_NATIVE_DIR、TERMUX_X11_OVERRIDE_PACKAGE=com.winoid、CLASSPATH。XKB 包双载体已保留并由 installer 部署。

## 构建与验证

`python3 tools/terminal/build_native.py`：发现 ANDROID_NDK_HOME/ANDROID_NDK_ROOT 或 Android SDK/cache NDK。支持 x86_64 NDK clang 和 Linux ARM64 本机 clang-19/ld.lld-19 + NDK sysroot/compiler-rt；默认 4 ABI，产出每 ABI 的 libtermux.so 和可执行 liblinbox_reprefix.so，链接 16KB pages。

当前宿主 aarch64，使用 `/usr/bin/clang-19`、NDK r26d `26.3.11579264` sysroot 在 4 ABI 均成功构建。NDK 位于 `/root/.cache/windroid-build/android-ndk-r26d`；只解压了本机跨编译需要的 sysroot/compiler-rt，不依赖 x86 ndk-build。

`python3 tools/terminal/verify_port.py` 结果写入 `artifacts/terminal-port-verification.json`：

- bootstrap SHA-256 `2b542b38a1808b6d2dd58b10f77076439a4a441bba7020408965bdbeab50b13d` 匹配。
- 全部 292 ELF 的文件长度、ELF header、program-header table、section-header table逐字节不变；572 文件发生路径重写；无旧完整路径残留。
- readelf 成功读取重写后 bash；XKB 内置成员存在；合法 X11 类名保留；符号链接和只读权限保持。
- 真实 dpkg-deb 创建包（含 bootstrap ARM64 ELF/配置/维护脚本），运行实际 debfix 脚本，重新解包断言路径/内容/ELF正确；二次幂等；缺少引擎拒绝且原 deb SHA 不变。
- 18 终端脚本 bash -n 通过。

未做设备实跑：Android PTY、bootstrap 首装、前台服务、输入法、pkg/apt 网络事务、glibc/Wine 执行、X11 服务与画面。以上为源码/原生编译/离线数据结构与真实宿主包工具链验证，不等于已完成设备运行验证。

## 来源许可证

终端模拟器/view/PTY 来源 Termux v0.118.0（Apache-2.0）；Linbox UI/installer/CLI（MIT）。许可证放 APK `assets/terminal-licenses/`；bootstrap 中软件包各有许可证元数据。移植修改文件包含包名/JNI/resource 变更说明。
