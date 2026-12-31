# Winoid 0.7.16 验证记录

日期：2026-12-30。完整发布构建、签名与交付已完成。

- 包名 `com.winoid`，版本 `0.7.16`，版本代码 `53`，APK 大小 213,931,504 字节。
- APK SHA-256：`bf6081dd582ab9cfbe6425603011ebceafaf164dd219f7ce9c54a212a6a95e4c`。
- `bash build/gradle07.sh :app:assembleRelease :app:testReleaseUnitTest :app:lintRelease :app:compileDebugAndroidTestKotlin`：BUILD SUCCESSFUL。
- 279 项 JVM 测试通过；31 项浏览器测试通过，无失败或跳过，包含完整 Minecraft APE 1.0.3 安装与重载。JavaScript/项目检查与 `git diff --check` 通过。
- Lint 为 0 Error/Fatal、288 Warning、34 Hint。设备端 instrumentation 已编译，未在真机执行。
- APK 的 Zink、VirGL、libepoxy 与 GPU 服务逐字节匹配本次构建输出；ELF 为 Android AArch64，依赖均由 APK 或 Android 系统提供。Zink 导出的 OSMesa API 与动态加载 `libvulkan.so` 入口通过检查。
- v2/v3 签名与 ZIP 对齐通过，证书和 0.7.15 一致；签名包的 3593 个原始条目与最终未签名 APK 逐字节一致。

上个阶段已完成宿主 Zink 软件 Vulkan 回归：桌面 GL 3.3 着色器绘制和回读通过，要求硬件时能拒绝软件设备；Minecraft 累计 700 帧、世界画面 233 帧、音频 654 包，并验证输入与分辨率切换。本次保留这些已有日志及其来源，未把它们计作 Android 硬件验证。

本次未安装或操控 Android 真机。系统 Vulkan / Adreno 的实际启动、进入世界和帧率仍需设备验证。保持 Minecraft APE 1.0.3 和玩家存档，使用同签名 APK 覆盖升级后选择“Android GPU”。

构建和核验日志：`build/linux-arm64/0.7.16`。交付目录：`artifacts/0.7.16`，并复制到 `/sdcard/Download` 和 `/mnt/data`，所有副本均校验 SHA-256。使用步骤见 [0.7.16 说明](MINECRAFT_0.7.16.md)。
