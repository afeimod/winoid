# Winoid 0.7.22 验证记录

日期：2026-12-30。版本代码 59，包名 com.winoid。

- 300 项 JVM 测试通过，无失败、错误或跳过。新增测试确认主诊断保留 GPU 原生崩溃阶段、PC、映射，以及预检颜色格式和读回像素。
- 浏览器测试 40 项通过，1 项可选完整 APE 安装测试跳过；本次未修改 APE。JavaScript 语法与资源完整性检查通过。
- 实际 glibc Mesa virpipe 分别连接 GLES 和 Zink 软件测试服务，通过 OpenGL 3.3 上下文、GLSL 330 编译、绘制与像素读回。两条路径均明确取得 8,8,8,8 缓冲，读回 64,128,191,255；未放宽像素容差。该项不代表 Android 厂商驱动通过。
- 8 组显示传输测试通过，覆盖同步与 PBO/fence 异步读回、上下方向、共享槽、慢消费者、帧率限制、调整尺寸和 GL 状态恢复。此项使用软件 GL，不覆盖 Android TextureView 呈现。
- GLES 3.2/3.1 协商和软件渲染器拒绝测试通过；Linux 启动器 11 项测试通过。Vulkan 系统、自定义、注入失败路径与系统加载不触发私有 hook 的测试通过。
- 生产 gpu-server.c 的 6 种启动环境用例通过，另验证故障驱动产生的原生信号、映射日志和原有信号退出状态。
- 额外用实际构建的 Bionic GPU 可执行程序、Android linker 和故障 Vulkan 测试库执行测试：在 vkCreateInstance 内触发 SIGSEGV，日志保留有效 PC、LR、库映射，随后调用 Android 原有崩溃处理器。该测试不调用厂商 GPU。
- 发布构建、Lint 和 Android instrumentation 代码编译通过。Lint 无 Fatal / Error，保留 288 项 Warning、34 项 Hint。
- APK 的全部可对应源资源、相关原生库、Linux 镜像摘要、Android zstd JNI、GPU ELF 至少 16 KiB LOAD 对齐、ZIP 对齐及 v2/v3 签名通过校验。升级证书与 0.7.21 一致。

APK：227006597 字节。SHA-256：c771471cde2cdad5ca14c56f8f3bfdebeb8e818009feecae480544f45168f442。

用户提供的 turnip-26.2.0-b9.zip 已检查元数据、ARM64 Bionic ELF、依赖与 HMI 加载入口。构建环境无法访问 KGSL，没有连接的 ADB 测试设备，手机 Shell 工具未开启。因此未执行真机 instrumentation，未确认系统 GLES 的完整游戏启动、原生显示帧同步的实际流畅度，或 b9 自定义驱动崩溃根因。自定义驱动问题仍待真机崩溃栈定位，不能把新增诊断记为已修复。

日志：build/0722-gradle.log、0722-gles-guest.log、0722-zink-guest.log、0722-display.log、0722-gles-backend.log、0722-driver.log、0722-server-environment.log、0722-bionic-crash.log、0722-runner.log、0722-browser.log、0722-project-check.log、0722-signature.log。
