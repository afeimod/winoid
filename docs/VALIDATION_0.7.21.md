# Winoid 0.7.21 验证记录

日期：2026-12-30。版本代码 58，包名 com.winoid。

- 298 项 JVM 测试通过，无失败、错误或跳过。包括 ZIP 回归、TZST 解包、路径越界、tar 链接、重复条目、超大条目及截断包清理。
- 使用用户提供的 adrenotools-Turnip_Gen8_V37.tzst 经实际 GpuDriverRepository 安装，校验 ARM64 Bionic ELF、13,896,584 字节库、名称、重建仓库后的持久化选择，以及安装另一驱动后重新选回。
- 浏览器主批次 47 项通过，跳过的完整 APE 用例随后单独通过；补测另包含 3 项已有用例，合计覆盖 48 个不同用例。检查驱动管理安装入口、选择、验证、游戏启动失败保留，以及现有 Minecraft APE 1.0.3 完整安装与重载。
- 共享 Linux ARM64 启动器 11 项测试通过，覆盖 native 和 proot 的 Android GPU GL 3.3 / GLSL 330 成对变量，以及独立 Zink 的环境清理。
- 生产 gpu-server.c 的 6 个启动环境用例通过：GLES、系统 Zink、自定义 Zink 的预检和正式服务入口。在驱动加载函数执行前验证成对变量、软件驱动变量清理、硬件要求保留；驱动与上下文函数使用 fixture。
- 游戏同一 glibc 加载器及 Mesa virpipe，经 GLES 和 Zink 服务端均通过 OpenGL 3.3、GLSL 330 着色器绘制和像素回读。服务端使用软件驱动 fixture，不代表 Android 厂商驱动已通过。
- GLES 版本协商与软件渲染器拒绝检查通过。Vulkan 包装库的系统、自定义和失败路径检查通过，保留系统驱动不加载私有 hook 的隔离检查；自定义注入使用 fixture。
- JavaScript 语法及项目资源检查通过。

发布构建、Lint 和 instrumentation 代码编译通过。Lint 无 Fatal / Error，报告保留 288 项 Warning。APK 的 2289 个源资源和 15 个相关原生库与当前构建一致，GPU 原生库 ELF 的 LOAD 对齐不低于 16 KiB；Android zstd JNI 打包校验通过。APK ZIP 对齐、v2 / v3 签名及与 0.7.20 的升级证书一致性检查通过。首次构建因没有为本地 AAPT2 包装脚本设置 ANDROID_SDK_SOURCE 失败，使用已有构建环境脚本修正后重新构建；未修改产品代码绕过资源处理。

APK：227002501 字节；SHA-256：ca89a933cb50bc0ef761ea205ecc77b7ba24f7145e44485f68b86a2c2379f106。交付目录 artifacts/0.7.21 含 APK、使用说明、验证记录、测试报告和 SHA-256 清单。

未执行 Android instrumentation 真机测试，未验证 Adreno 740 的厂商 Vulkan、完整游戏画面和自定义驱动注入。参考包元数据注明 a8xx，不能用安装成功推断它适配 Adreno 740。此次修改不改变已有 Minecraft APE、游戏数据或存档。

日志：build/0721-gradle-final.log、0721-browser.log、0721-browser-extra.log、0721-driver.log、0721-server-environment.log、0721-gles-guest.log、0721-zink-guest.log、0721-gles-backend.log、0721-runner.log、0721-project-check.log。
