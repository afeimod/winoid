# Wine 全局配置与 Proton 10 ARM64EC

此构建在 APK 中加入所有 Wine / Proton APE 共用的配置和组件。窗口右上角菜单、标题栏右键菜单、任务栏窗口菜单中的「Wine 全局配置」位于最小化等窗口操作上方。先停止 Wine 会话，再保存；下次启动时应用。

## 安装

1. 覆盖安装 `Winoid-0.7.37-Wine-Global.apk`。它沿用项目本地调试证书、`com.winoid` 包名及 0.7.37 / 74 版本号。
2. 在 APE 应用商店选择本地安装，导入 `Proton-10-ARM64EC-10.0.0-1.ape`。
3. 打开 Proton 10 ARM64EC，选择 X11 或原生显示、渲染后端，再启动应用。默认打开 WFM 文件管理器。
4. 已安装的 Wine ARM64EC APE 也会在下次启动时应用共享配置，无须为了配置重装 APE。

Wine 和 Proton 的前缀各自独立，分别使用 `.winoid-wine-arm64ec` 和 `.winoid-proton10-arm64ec`。首次解包和创建前缀需要额外存储空间。

## 配置范围

- 语言在运行 Wine 前设置，默认 `zh_CN.utf8`，另含繁体中文、英文、日文和 C.UTF-8。
- DXVK 与 WineD3D 二选一，默认 DXVK 2.5.3.1；切换时恢复前缀原 DLL 后安装所选实现。
- VKD3D 默认 `vkd3d-proton-3.0.1-0`，可切换参考版本或使用 Wine 内置实现。
- x86 转译可选择 APE 自带 FEX、共享 FEXCore 或 WowBox64。WowBox64 用于 32 位程序，ARM64EC 的 x64 转译保留 FEX。
- 中文字体补丁安装 TerminalCJK.ttf，并设置 Wine 字体替换。
- 高级选项包含 `opt/conf` 中的 Wine、同步、Mesa 和 Box64 参数。
- 显示设置提供跟随窗口、常见预设与自定义分辨率（宽 640–2560、高 360–1600），同时作用于 X11 和 Android 原生显示。X11 画面随窗口拉伸铺满；原生显示保持所选渲染尺寸并等比缩放。保存后重新启动 Wine 生效，已安装的 APE 启动脚本会自动适配。
- CNC-DDraw 暂未集成。

Proton 使用固定的 Valve `proton_10.0` 源码提交，ARM64X / ARM64EC 与 i386 模块一起打包。默认 OpenGL 通过 VirGL，支持 CPU 兼容；未移植 Wine 11 的 KGSL EGL 直连补丁，未启用音频。Windows Vulkan 仍通过 glibc 驱动运行。

Android 沙箱启动修复：Linux 启动器使用应用私有的 `/dev/shm` 映射，并提供持久的有效 machine-id，针对 `shm_open: Permission denied`、esync 映射失败和 machine-id 无效导致的启动问题。新配置默认关闭 esync/fsync；已有高级设置保留，可手动将 `WINEESYNC`、`WINEFSYNC` 设为 `0` 后重启。无需删除现有 Wine 前缀。

## 构建和验证入口

固定的 Proton 源码另外应用 `proton10-arm64-wineboot.patch`，补齐 ARM64 分支中缺失的 x86 XSAVE 初始化空实现；`proton10-arm64-wdscore.patch` 将 wdscore 的旧 x86 C++ 导出限定到 i386。构建脚本会自动应用，补丁随构建资料提供。

共享配置打包、组件切换和真实 Wine 探针见 [全局配置说明](../tools/wine-global/README.md)。Proton 构建和运行时架构检查见 [Wine / Proton 构建说明](../tools/wine-arm64ec/README.md)。宿主测试不能替代手机上的 Android PRoot、TextureView、触摸和 GPU 实测。
