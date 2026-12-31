# Winoid 0.7.26

版本代码 63，包名 com.winoid。Minecraft 新增 Wrapper 通用 Vulkan 驱动导入和使用，继续兼容现有 Minecraft APE 1.0.3 与存档。覆盖安装 APK 即可。

## 使用

1. 打开 Minecraft 的“安装 / 管理 GPU 驱动”。
2. 导入 wrapper.tzst、wrapper-v2.tzst、wrapper-original.tzst 或 libvulkan_wrapper.tzst。支持 ZIP、TZST、TAR.ZST 内容识别；无需手工增加 meta.json，也无需先安装终端。
3. 驱动以 Vulkan Wrapper 和主库摘要前 12 位显示。选择后可以先点“验证所选驱动”，查看主机 GL 3.3 绘制和游戏侧 VirGL 绘制结果。
4. 点“使用所选驱动”，Minecraft 切到“Bionic Zink + 自定义驱动”，下次启动生效。Wrapper 使用手机系统 Vulkan。

预检失败会保留错误，不切换其他驱动。普通 Turnip / 自定义 Bionic Vulkan 驱动仍按含 meta.json 的现有格式导入。

## 实际调用链

glibc Minecraft → Mesa virpipe → VTEST → 独立 Bionic VirGL 服务 → OSMesa/Zink → Winoid Vulkan 分发 → 所选 Wrapper ICD → Android 系统 Vulkan。

这四个 Wrapper 主库导出 vk_icdGetInstanceProcAddr，不能当成普通的 libvulkan.so 直接查找两个公共分发符号。新增分支协商 ICD 接口（上限 5），使用 ICD 实例入口，并在真实实例的首次函数查询中取得设备入口。Zink 直接 dlsym 的 vkGetDeviceProcAddr 由共用分发层提供。系统 Vulkan 和普通自定义驱动保留原分支。

当前 Wrapper 模式未增加第二个底层驱动选择器：它包装手机系统 Vulkan；没有把另一个已导入的 Turnip 叠到 Wrapper 下方。它也保留了 VirGL、GPU 回读和 Android 纹理上传的成本。

## 共用实现与以后 Wine 的参考边界

- GpuDriverPackage：带界限的 ZIP/tar+zstd 解包、路径/链接/ABI 检查；识别平铺和 usr/lib 布局，按 ELF 导出判断 loader，生成摘要和依赖元数据。
- GpuDriverRepository / GpuDriverStore：不可变安装目录、选择、重启后恢复。主机预检、游戏侧预检与实际 GPU 服务共用同一份选择快照；运行中改选不会改变已启动服务的库路径。
- GpuDriverElf / GpuDriverDependencies：在 App 中读取 ELF 元数据，不执行驱动。按子进程的搜索次序检查实际 DT_NEEDED 闭包；缺库错误带库名和引用方。
- GpuDriverSupport：按摘要部署 17 个 Bionic 依赖，不依赖终端配置，不修改原来的 Termux 固定路径。依赖来源、摘要和许可随包保留。
- Arm64GpuService / vulkan-loader.c：Bionic 子进程负责驱动加载，glibc 游戏不直接 dlopen Bionic 库。项目修正后的 adrenotools 优先加载，避免使用测试包内旧 hook。系统 Vulkan 分支不会初始化私有 linker hook。
- 诊断：WINOID_GPU_CUSTOM_LOADER、WINOID_GPU_CUSTOM_DRIVER_ID、WINOID_GPU_CUSTOM_DRIVER_SHA256、WINOID_GPU_WRAPPER_ICD_INTERFACE、WINOID_GPU_VULKAN_SOURCE，以及 Minecraft 完整诊断的 activeCustomDriver。

以后 Wine 可参考相同的包管理、ABI 隔离、依赖准备与诊断方式。当前分发只服务于离屏 Zink；Wine 的 Khronos loader、DXVK/VKD3D、X11 WSI、surface/present、跨进程共享内存和同步需要分别接入和验证。本版没有内置或完成 Wine。

## 验证范围

四个提供的归档均通过真实导入，以及生产 Bionic 分发库的动态加载、ICD 协商和全局函数解析。其中 wrapper-v2.tzst 与 libvulkan_wrapper.tzst 的主库完全相同，共有三个不同版本的主库。

真实库加载测试没有创建 Vulkan 设备；构建环境缺少完整 Android linkerconfig，测试以不使用的 libandroid 占位库隔离平台 UI 依赖。libnativewindow、Bionic、Wrapper 主库和共享依赖使用真实库。因此这些结果不代表目标手机上的 Wrapper 游戏画面、帧率、温控或 Wine 兼容性。其余构建和回归结果见 VALIDATION_0.7.26.md。
