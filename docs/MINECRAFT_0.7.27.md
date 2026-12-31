# Winoid 0.7.27

版本代码 64，包名 com.winoid。覆盖安装后，在 Minecraft 的“安装 / 管理 GPU 驱动”中可直接选择“Vulkan Wrapper · 内置”，点击“使用所选驱动”。已有导入驱动、选择和存档保留。

## 修复

0.7.26 的诊断中，GPU 服务已收到 MESA_GL_VERSION_OVERRIDE=3.3 和 MESA_GLSL_VERSION_OVERRIDE=330。所提供的崩溃地址对应 Bionic Mesa 的 st_api_create_context，实际是 Zink screen 创建失败后的空指针访问；Vulkan 诊断阶段没有在销毁完成后更新，导致日志停留在 destroy_diagnostic_instance。

四个实际 Wrapper ICD 都没有提供 vkEnumerateInstanceLayerProperties。这是 loader 的 layer 枚举接口，直接加载 ICD 时需要分发层提供。Zink 缺少该接口会在创建实例前返回失败。0.7.27 在 Wrapper 分支返回空 layer 列表，支持数量和列表查询；系统 Vulkan 和普通自定义驱动继续使用各自 loader 的真实结果。这里没有实现外部 Vulkan layer 加载。

OSMesa 对失败的 screen 增加检查，返回明确的 zink_screen_unavailable 错误；补充 diagnostic_instance_destroyed、zink_load、zink_create_context 和 zink_make_current 阶段，便于区分 Vulkan 诊断、GL 上下文与绘制失败。

此前 APK 内置的是 Wrapper 依赖，没有驱动本体。此版将用户提供的 wrapper-v2.tzst 固定为内置驱动，校验归档和主库摘要，首次查询时自动注册到驱动列表。注册使用固定版本 ID，重复查询不会重复解包，不修改已有选择。界面标记“内置”，仍可继续导入其他版本。

GL 3.3 / GLSL 330 变量、实际 shader 编译和像素回读预检继续保留。预检失败仍保留错误，不自动切换其他驱动。

## 验证边界

构建环境可加载真实 Bionic Wrapper 和生产分发库，可验证缺失 layer 接口的修复，以及生产 OSMesa 在 Vulkan 初始化失败时不再崩溃。构建环境没有目标 Adreno GPU，完整游戏启动、硬件绘制、帧率和温控需要目标手机复测。详细结果见 VALIDATION_0.7.27.md。
