# Winoid 0.7.20 验证记录

日期：2026-12-30。版本代码 57，包名 com.winoid。兼容已有 Minecraft APE 1.0.3 和存档。

- 发布构建、293 项 JVM 测试、Lint 及 Android instrumentation 代码编译通过；instrumentation 未在手机执行。
- 41 项浏览器测试全部通过，无失败或跳过；包括完整 APE 安装重载、驱动安装管理入口、切换选择、驱动验证和读回频率设置。
- 8 组真实 GL 读回测试通过：PBO / 同步、共享槽、像素方向、调整尺寸、GL 状态恢复、慢消费者和限频。
- GLES 3.2 → 3.1 协商、实际 GLSL 绘制、软件驱动拒绝通过。
- 游戏同一 glibc Mesa virpipe 通过 GLES 和 Zink 服务端的 GL 3.3 / GLSL 330 绘制与回读；服务端均为明确的软件驱动 fixture。
- 生产 Vulkan 包装库通过系统、自定义、失败不回退及不完整选择测试。令私有 hook 构造函数必定退出时，系统 Vulkan 仍通过，确认其不加载 adrenotools。自定义注入本身使用 fixture，不能替代 Android 真机验证。
- 通过环境可见的 Android linker 运行实际 Bionic 服务程序：系统 Vulkan 创建 VkInstance 成功；构建环境没有 KGSL 访问权限，设备枚举为 0。该项不代表 Adreno 绘制通过。
- APK 的 2289 个源资源及 11 个相关原生库与当前构建一致；供应库 ELF 的 LOAD 对齐不低于 16 KiB。
- 系统 Vulkan 包装库的 ELF 不依赖 libadrenotools 或私有 hook。APK ZIP 对齐、v2 / v3 签名及升级证书检查通过。
- APK：227002501 字节；SHA-256：2a2a9c58ea3e43f786ce1a55b52cedd56bf7ea406c5a9a2a3f00c7318480ce85。

仍待用户手机验证：系统 Vulkan 预检是否消除 139 退出、厂商 GLES / Vulkan 的完整游戏画面、自定义驱动 hook 与帧率。仍有 GPU 读回及纹理上传，未实现 AHardwareBuffer / DMA-BUF 零拷贝。

日志：build/0720-release-final.log、0720-browser-final.log、0720-display.log、0720-driver-final.log、0720-gles-backend.log、0720-gles-guest.log、0720-zink-guest.log、0720-bionic-isolated.log、0720-verification.log。
