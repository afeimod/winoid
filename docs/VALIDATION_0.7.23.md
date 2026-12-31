# Winoid 0.7.23 验证记录

日期：2026-12-30。版本代码 60，包名 com.winoid。

- 300 项 JVM 测试通过，无失败、错误或跳过。
- Minecraft 浏览器测试 33 项通过，1 项可选完整 APE 安装测试跳过。新增窗口失焦、遮挡、最小化恢复及输入释放回归通过。JavaScript 语法与项目资源检查通过。
- 使用实际 Bionic linker 与从 0.7.22 APK 提取的 libadrenotools.so，在模拟平台调用方的符号查找顺序中重现 SIGSEGV；解析地址落在 libadrenotools.so，末位为 0x7a0。修正版 adrenotools 与 hook_impl 均正确解析至模拟平台函数，并通过实际调用；六个库的导出边界检查通过。测试中 libandroid 是未使用的空桩，不覆盖 GPU。
- Vulkan 分发的系统、自定义和加载失败路径测试通过；系统 Vulkan 无私有 hook 依赖。GPU 服务 6 组启动环境与崩溃诊断回归通过；独立 Bionic GPU 可执行程序的信号、PC 和映射记录通过故障库验证。
- 发布构建和 Android 纹理恢复 instrumentation 编译通过。新增测试检查保留上一帧、两次真实 TextureView 拆卸重挂、新帧继续更新与拆卸后关闭。没有连接的 ADB 设备，本次没有执行此 instrumentation 或真机游戏测试。
- Lint 无 Fatal / Error，保留 288 项 Warning、34 项 Hint。
- APK 中 2289 个可对应源资产及全部相关原生库与本地构建一致，Linux 图形镜像摘要、Android zstd JNI、GPU ELF 至少 16 KiB LOAD 对齐、ZIP 对齐与 v2/v3 签名校验通过。升级证书与 0.7.22 相同。

APK：226990213 字节。SHA-256：ecf4c31585e59e7e8426774942b9bf9ddef089980776f939612f02532e41355b。

未验证用户设备上窗口外点击后的实际画面恢复，也未验证 Turnip 26.2.0-b9 在 Adreno 740 上的完整设备枚举与绘制。符号冲突回归通过不能代替真机驱动验收。保留原 Minecraft APE、驱动选择和存档。

日志：build/0723-gradle.log、0723-browser.log、0723-symbols-before.log、0723-symbols.log、0723-driver.log、0723-bionic-crash.log、0723-server-environment.log、0723-project-check.log、0723-signature.log。
