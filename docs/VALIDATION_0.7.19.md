# Winoid 0.7.19 验证记录

日期：2026-12-30。版本代码 56，包名 com.winoid。APK 226,994,309 字节。兼容现有 Minecraft APE 1.0.3，无需重装 APE 或清除存档。

- 发布构建、287 项 JVM 测试、Lint、Android instrumentation 代码编译通过。设备 instrumentation 未执行。
- Minecraft 与 ARM64 面板共 37 项浏览器测试全部通过，无失败或跳过，包含完整 APE 安装及重载、Android GPU 选项保存和显式失败不切 CPU。
- Linux 启动器 11 项测试通过，覆盖 Mesa native 路径、驱动环境隔离和 Bionic 入口。
- 6 组真实 GL 显示链测试通过：同步／异步、共享槽／管道、像素方向、调整尺寸、GL 状态恢复和慢消费者。共享槽直接接收读回结果，移除中间整帧复制。
- Android GPU 的游戏侧 Mesa virpipe 在 GL 3.3／GLSL 330 覆盖下成功创建上下文、编译着色器、绘制并回读像素；服务端是显式软件 GLES 测试后端。
- 供应 Mesa 的 38 个库摘要校验、RTLD_NOW 加载及 GLSL 330 绘制／回读通过。直接 KGSL／Turnip 在本机无可访问 KGSL 设备，未记为硬件通过。
- 完整游戏以供应 Mesa 24.3.4 Zink 和显式软件 Vulkan 累计输出 700 帧，其中世界画面 225 帧、音频包 625 个；移动输入、1920×1080 和 800×450 两次尺寸调整通过，退出后确认完成世界保存。
- Lint 无 Error／Fatal，288 Warning、34 Hint；项目检查与 git diff --check 通过。
- APK 内资源及 Android 原生库与源文件匹配，ZIP 对齐、v2／v3 签名和与 0.7.18 相同的升级证书校验通过。
- APK SHA-256：0488b88053fe08598a24a89ac384daef551b12b28b65c662ddbb20283cd744b6。

**以上软件测试不代表手机帧率、Android Surface 呈现、Bionic 厂商驱动或自定义驱动已经真机验证。仍有 GPU 读回及纹理上传，并非零拷贝；版本覆盖不能补齐缺失的扩展。**

交付位置：artifacts/0.7.19、/sdcard/Download、/mnt/data。完整测试日志保存在 build/0719-*.log。
