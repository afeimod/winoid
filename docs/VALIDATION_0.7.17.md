# Winoid 0.7.17 验证记录

日期：2026-12-30。版本代码 54，包名 com.winoid，APK 大小 213,935,600 字节。

- 完整发布构建、JVM 测试、Lint 和设备测试代码编译：BUILD SUCCESSFUL。
- 280 项 JVM 测试通过，33 项浏览器测试通过，无失败或跳过；覆盖完整 APE 安装/重载、独立渲染选择及两种 GPU 自检入口。
- Lint：0 Error/Fatal，288 Warning，34 Hint；项目检查与 git diff --check 通过。
- 宿主 GLES 和 Zink/VirGL 的绘制回读通过，要求硬件时拒绝软件设备；Vulkan 诊断的四种模拟加载器分支通过。
- Android AArch64 原生库、Bionic 依赖、打包来源、v2/v3 签名和 ZIP 对齐通过检查。证书与 0.7.16 一致，签名包 3593 个原始条目与未签名 APK 逐字节相同。
- SHA-256：2afd874db06ab85f12c44c4ea8b3a1ec2aacb0674fc6bacecb71665b23c0c1d1。

修复内容是恢复默认系统 EGL/GLES、Zink 独立可选及真实驱动诊断。本次未新增完整桌面 GL 到 GLES 功能实现，先前游戏请求 OpenGL 3.3 的 EGL_BAD_MATCH 仍可能出现。未打包 Turnip、未实现自定义驱动导入或 libadrenotools，KGSL 节点检测仅作诊断。

本次没有安装或操控 Android 真机，未执行设备 instrumentation。不能把软件 GLES/Vulkan 的绘制成功算作 Adreno 上游戏成功。保留 Minecraft APE 1.0.3 与玩家存档，覆盖升级后可分别测试 Android GPU 和 Zink。

日志位于 build/linux-arm64/0.7.17，交付位于 artifacts/0.7.17，并复制到 /sdcard/Download 与 /mnt/data。各副本均校验 SHA-256。使用说明见 [0.7.17](MINECRAFT_0.7.17.md)。
