# Winoid 0.7.13 打包验证

日期：2026-12-30。安装包为 `artifacts/0.7.13/Winoid-0.7.13.apk`，并已复制至 `/sdcard/Download` 和 `/mnt/data`。使用说明、测试报告、显示设置预览截图及 SHA-256 清单在同目录。

- 包名 `com.winoid`，versionName `0.7.13`，versionCode `50`，minSdk `26`。已直接读取 APK 清单核验。
- APK 大小：209,737,032 字节。SHA-256：`f2890dd3b894e3dcbf07fc186609765e20679bd4ed1be81f35016eb7c178ea38`。
- v2/v3 签名与 ZIP 对齐检查通过，证书 SHA-256 为 `420035471bb0d9627e6e213c9b36c8c472c02bdd137c53cf04480f0c2440a33d`，与 0.7.12 一致，可覆盖升级并保留应用数据。
- 包内 Linux 镜像、游戏运行库、前端改动及 ARM64 原生库与构建输入一致。四个 ABI 的 zstd JNI 库均通过 ELF 架构、Bionic 依赖及 JNI 符号检查。

最终构建执行 `bash build/gradle07.sh :app:assembleRelease :app:testReleaseUnitTest :app:lintRelease :app:compileDebugAndroidTestKotlin`，结果为 **BUILD SUCCESSFUL**。日志保存在 `build/linux-arm64/0.7.13/final-build.log`。

- JVM：266 项通过，无失败、错误或跳过，包含 4 项共享准备任务回归。
- 浏览器：Minecraft/Linux/ARM64/桥接相关 27 项通过，植物大战僵尸相关 12 项通过。
- Lint：0 Error/Fatal，288 Warning、34 Hint。
- 项目与 JavaScript 检查、`git diff --check` 通过。
- 生产 Linux 镜像提取器在构建机 JVM 上解压成功；植物大战僵尸使用独立小型运行库、无需 Ubuntu，在构建机输出连续 3 帧 640×480 画面。

本次交付完成 Linux 后台准备、Minecraft 准备进度和显示设置、植物大战僵尸独立运行库及启动诊断的构建与打包。Minecraft APE 沿用 1.0.3，现有 APE 与存档无需重装。

未执行 Android 真机安装或 instrumentation。Android PRoot、原生 X11、硬件 GPU 和用户报告的具体手机异常仍需设备验证；显示设置截图来自 Web 桌面预览。
