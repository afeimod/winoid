# Winoid 0.7.14 验证记录

日期：2026-12-30。交付目录为 `artifacts/0.7.14`，APK、使用说明、测试报告和 SHA-256 清单均已复制至 `/sdcard/Download` 与 `/mnt/data`，各副本摘要一致。

- 包名 `com.winoid`，版本 `0.7.14`，版本代码 51，APK 大小 209,737,032 字节。
- APK SHA-256：`d26b7efc3fabb73c853eb9b76024767a7c866fb98e1695734f79b1a3386d6184`。
- v2/v3 签名与 ZIP 对齐通过，证书与 0.7.13 一致。清单、关键资源与原生依赖均已核验；签名后 3591 个原始包内条目与最终构建逐字节一致。
- `:app:assembleRelease :app:testReleaseUnitTest :app:lintRelease :app:compileDebugAndroidTestKotlin`：BUILD SUCCESSFUL。
- JVM 共 271 项通过，0 失败、错误或跳过；其中解压器单元测试 8 项，生产镜像集成测试 1 项。
- 集成测试强制内置镜像的两次硬链接创建均抛出 AccessDeniedException，生产解压器仍完成 Ubuntu、图形库、glibc 和游戏运行库提取；Perl 两个路径的内容、执行权限以及 shell 和图形库检查通过。
- Lint：0 Error/Fatal，288 Warning、34 Hint。JavaScript/项目检查及 `git diff --check` 通过。

本轮依据用户提供的 Android 异常修复硬链接创建失败的分支，并在构建机模拟该拒绝进行回归；未执行手机安装或设备端 instrumentation。Minecraft APE 仍为 1.0.3，游戏包和 Linux 镜像内容未修改。

构建、签名、测试和交付日志保存在 `build/linux-arm64/0.7.14`。修复行为与重试步骤见 [0.7.14 使用说明](MINECRAFT_0.7.14.md)。
