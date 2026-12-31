# Winoid 0.7.18 验证记录

日期：2026-12-30。版本代码 55，包名 com.winoid。APK 225,695,216 字节。

- 发布构建、完整 JVM 测试、Lint 和设备测试代码编译成功；没有执行设备 instrumentation。
- 281 项 JVM 测试、38 项浏览器测试、8 项 Linux 启动器测试通过，无失败或跳过。浏览器测试包括完整 Minecraft APE 1.0.3 安装、重载和硬件路径失败时不启动 CPU。
- Lint：0 Error/Fatal，288 Warning，34 Hint；项目检查与 git diff --check 通过。
- 供应 Mesa 38 个库逐一校验 SHA-256；EGL、GLX、Gallium、Turnip、KGSL/Zink DRI 入口通过 RTLD_NOW 加载检查。补齐 Wayland 与 XCB ABI，XCB 库已移除构建目录 RUNPATH。
- 供应 Zink 在显式软件 Vulkan 测试中，通过 GL 3.3 core 上下文、GLSL 330 编译、三角形绘制和像素回读。未覆盖版本和 GL=3.3 / GLSL=330 两种配置均通过；后者实际报告 GL 3.3 / GLSL 3.30。
- 完整游戏集成直接使用供应 Mesa 24.3.4 / Zink，无 VTEST，使用 G1GC。累计 700 帧、世界画面 227 帧、音频包 613 个，移动输入、1920×1080 与 800×450 调整通过，退出时完成世界保存。
- APK 资产和 Android 原生库与源文件匹配，v2/v3 签名、ZIP 对齐和与 0.7.17 一致的升级证书通过校验。
- APK SHA-256：0bd5f4c9e0eae9948cbc46f7b8c29dccbb65f5afa752ab78c02ab29bb9e17502。
- Minecraft APE 1.0.3 已从固定摘要的游戏 ZIP 重新封装，与原包字节一致；ZIP CRC、展开大小和 APK 内资源摘要匹配。APE 773,831,390 字节，SHA-256：911b9638e519559c9f0ad48a21de823c479befb0c48bb0d63718dbc027939cf0。

构建环境没有可访问的 KGSL 设备。生产 KGSL、兼容 KGSL 和 Turnip 路径的尝试均在 EGL 初始化处失败，并未切换到 CPU。通过的绘制与游戏集成使用显式软件 Vulkan 测试后端，不能代表 Adreno 真机成功或手机帧率；仍需在手机上选择 Mesa KGSL / Zink + Turnip 验证。

使用现有 Minecraft APE 1.0.3，不修改或重置玩家存档。构建日志位于 build/linux-arm64/mesa-*.log，交付位于 artifacts/0.7.18、/sdcard/Download 和 /mnt/data。
