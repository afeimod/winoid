# Winoid 0.7.15 验证记录

日期：2026-12-30。交付目录 `artifacts/0.7.15`，APK、使用说明、测试报告及 SHA-256 清单已复制到 `/sdcard/Download` 与 `/mnt/data`，各副本摘要一致。

- 包名 `com.winoid`，版本 `0.7.15`，版本代码 52，APK 大小 209,737,032 字节。
- APK SHA-256：`3f3308f2800d8cb71975bdb775a0ee6c9caad485a269a2fd5ed9069612f55d10`。
- v2/v3 签名、ZIP 对齐、实际包清单及依赖校验通过，证书与 0.7.14 一致。签名包的 3591 个原始条目与最终未签名构建逐字节相同。
- `:app:assembleRelease :app:testReleaseUnitTest :app:lintRelease`：BUILD SUCCESSFUL；277 项 JVM 测试通过，无失败、错误或跳过。包含 4 项输入管道竞争回归及 5 项 Minecraft 诊断测试。
- 29 项浏览器回归最终通过。首次运行 22 项通过，6 项新增用例因错误使用原生 selectOption 操作自定义下拉按钮而失败，1 项完整 APE 检查未启用。修正为实际点击选项后，这 6 项及启用的完整 APE 安装重载检查全部通过。生产前端在这次测试修正期间没有改动。
- 同类 EGL 版本门槛实验复现常规配置创建 3.3 上下文返回 0x3009；兼容配置创建上下文成功并通过绘制回读。禁用的扩展仍报告缺失，实验使用软件 GLES，不代表 Android 硬件支持完整桌面 OpenGL 3.3。
- Lint 为 0 Error/Fatal、288 Warning、34 Hint；JavaScript/项目检查及 git diff --check 通过。

本轮没有安装到 Android 真机或运行设备端 instrumentation。修改范围为有条件的 GPU 兼容重试、退出输入处理及诊断；未修改 Android GPU 原生库、Mesa 镜像或 Minecraft APE 1.0.3。Adreno 740 的实际启动、模组与后续绘制仍需手机验证。日志及交付记录见 `build/linux-arm64/0.7.15`，使用步骤见 [0.7.15 说明](MINECRAFT_0.7.15.md)。
