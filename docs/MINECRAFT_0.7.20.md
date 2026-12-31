# Winoid 0.7.20：系统 Vulkan 加载隔离与驱动管理

版本代码 57，包名 com.winoid。兼容原有 Minecraft APE 1.0.3 和已有存档。

用户提供的 0.7.19 诊断显示：最后请求 zink-system，Bionic 预检在 KGSL 可访问性输出后以 139 退出，还没有 Vulkan 实例枚举结果。gameLog 却保留上一次 gles-system 的内容，其中已经识别 virgl (Adreno 740) 并进入资源加载。不能把旧游戏日志中的网络、narrator 或 CPU 信息警告当成这次 Vulkan 崩溃的原因。

0.7.19 的 libwinoid_vulkan.so 强链接 libadrenotools.so，使系统 Vulkan 路径也会执行 liblinkernsbypass 的私有 linker 初始化。0.7.20 移除这项 ELF 动态依赖，只在明确选择自定义驱动后 dlopen libadrenotools。构建检查动态依赖，回归测试令私有 hook 初始化必定退出，确认系统 Vulkan 路径仍可枚举 fixture 设备。该证据确认加载隔离生效；尚不能单独证明用户手机上的 139 已解决。

同时修复固定版本 liblinkernsbypass 对局部函数指针变量取地址、进而对栈页执行 mprotect 的错误，改为目标代码页；检查 mprotect 的结果，对 ARM64 指令扫描设置函数返回及页边界限制，无法识别时返回错误。SONAME 前缀缓冲区为三位数字保留结尾 NUL。修改记录在 third_party/minecraft-gpu/linkernsbypass-android.patch，原始源码与摘要固定值不变。自定义驱动的 hook 信息同步写入服务日志。

## 选择与安装

游戏启动页的“安装 / 管理 GPU 驱动”和 ARM64 环境的“GPU 驱动管理”打开同一面板，可安装兼容本机 GPU 的 Android ARM64 Vulkan 驱动 ZIP（根目录含 meta.json、libraryName 指向驱动），切换已安装驱动并执行验证。libadrenotools 随 APK 内置，不需要用户另外安装它的 .so。面板检查 Android 9+ 和所需原生库，显示实际缺失项。旧版本已安装的驱动选择继续有效。

| 调用链 | 实际底层 |
|---|---|
| OpenGL → Mesa Freedreno → KGSL | 供应的 glibc Freedreno OpenGL 驱动 |
| OpenGL → Zink → Turnip → KGSL | 供应的 glibc Mesa Vulkan 驱动 |
| OpenGL → VirGL → 系统 EGL/GLES | 手机的 Bionic 系统 GLES 驱动 |
| OpenGL → VirGL → Bionic Zink → 系统 Vulkan | 手机的 Bionic 系统 Vulkan 驱动 |
| OpenGL → VirGL → Bionic Zink → libadrenotools → 自定义 Vulkan | 用户选中的 Android Vulkan 驱动 |

Zink 是 OpenGL 到 Vulkan 的转译层，实际 Vulkan 驱动仍需加载。Freedreno OpenGL 不经过 Zink。本版没有把供应的 glibc Freedreno 当作 Bionic 库加载，也没有新增一份 Bionic Freedreno 驱动。游戏显示所选调用链；自定义模式的预检要求所选库实际出现在进程映射中。

## 自检与日志

Bionic 自检先检查服务端上下文、着色器和像素，再启动独立测试服务，使用游戏同一 glibc 加载器、Mesa virpipe 和渲染环境创建 OpenGL 3.3、编译 GLSL 330、绘制和回读。验证后销毁测试服务，游戏使用新的服务和套接字。自检是基础能力检查，不能保证完整游戏或所有扩展正确。

系统 GLES 从 3.2 开始协商可用版本，不再因第一个版本请求失败直接终止；协商失败不写成成功。GLES 预检错误、Vulkan 预检错误和直接 KGSL 错误分别保留。每次新启动先更新日志及请求模式，在 Bionic 预检前写入当前环境。修复清理 GPU 日志时误指向父目录的问题；完整诊断把 GPU 预检错误纳入 primaryFailure，记录预检退出码。

## 性能

游戏继续按自身节奏渲染，默认按屏幕刷新率提交读回；另可选择 30 FPS 或“每帧传输（对比测试）”。跳过多余的 GL 状态查询、glReadPixels、fence 和内存搬运，保留真实游戏 swap 计数。8 组 GL 测试覆盖同步、PBO、共享槽、缩放、像素方向、状态恢复及慢消费者。15 FPS 限频测试的 80 次换帧只导出约 25～28 帧。

仍然存在 GPU 读回与 Android 纹理上传，尚未实现 AHardwareBuffer / DMA-BUF 零拷贝。Bionic 路径另有 VirGL 跨进程成本。限频减少多余工作，不代表手机性能已经达到预期；真实收益与驱动画面正确性仍需真机验证。
