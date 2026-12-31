# Winoid 0.7.31

版本代码 68，包名 com.winoid。覆盖安装，保留现有 Minecraft APE、Wrapper 选择及存档；无需更新 APE。

## 0.7.30 复测结论

用户日志确认静态顶点格式已启用，游戏完成资源加载并进入世界。GPU 服务随后创建三角形管线失败：VK_ERROR_UNKNOWN，关闭优化重试仍失败。游戏因 GPU 服务退出而失去渲染连接。网络、系统信息读取及朗读库错误出现在更早阶段，日志中的直接退出链是图形管线创建失败。

失败管线仍使用动态 stride 及 EDS1/2 深度、模板、拓扑等状态，共 23 项动态状态。它的四种顶点格式为 R32G32_UINT、R8G8B8A8_UNORM、R16G16_UINT 和 R8G8B8A8_UINT。静态顶点格式本身并没有解决该设备的问题；日志仍不足以确定专有编译器拒绝的是着色器还是哪项状态。

## 静态管线状态兼容尝试

仅在 loader 为 wrapper 且 Vulkan driverID 为 QUALCOMM_PROPRIETARY 时，在创建上下文及缓存前禁用 Zink 对 EDS1/2/3、动态顶点输入、动态颜色写入和动态反馈循环控制的使用，并关闭 Shader Object / GPL 路径。使用 Zink 已有的静态 stride、深度/模板、剔除、拓扑和混合状态及对应缓存键；仍保留核心动态 viewport、scissor、line width、depth bias、blend constants 和 stencil reference。支持位仍有值时，明确关闭 full-DS3 缓存选择，避免遗漏静态输出状态。

新增标记：WINOID_GPU_ZINK_PIPELINE=static reason=wrapper-qualcomm-compat。

回归中发现并修复一处缓存错误：Mesa 24.3.4 根据 dynamicPrimitiveTopologyUnrestricted 属性合并管线，但未同时检查是否实际使用动态拓扑。禁用 EDS 后，三角形列表与条带会复用错误管线。现在只有实际使用 EDS 才允许该合并。该错误已在软件 Vulkan 像素测试中复现并验证修正；它不能证明用户原来的专有驱动创建失败来自这个缓存问题。

此兼容尝试仍需 Adreno 740 真机验证。更多静态状态组合可能增加管线编译次数，性能影响尚未测量。

## 绘制回归及诊断

新增测试使用与用户日志相同的四种顶点格式，交替 20/24 字节 stride，循环切换深度比较、深度写入、颜色写入、剔除与正面方向、混合、列表/条带拓扑、光栅丢弃、模板及裁剪。每次成功运行核对 84 帧像素，并回到旧的 stride 和状态组合验证缓存。测试分发器检查目标组合只保留六项核心动态状态、四种格式正确、静态绑定 stride 有效。驱动身份模拟，实际编译与绘制使用 lavapipe。

保留单次关闭优化重试、持续失败的明确错误及进程终止。失败时增加 WINOID_GPU_PIPELINE_BINDING 和 WINOID_GPU_PIPELINE_RASTER，记录绑定 stride、输入速率及具体拓扑、重启、剔除和视口状态。

## 复测

覆盖安装后，继续选用同一个 Vulkan Wrapper 并进入同一世界。如仍退出，复制完整诊断，确认 hostVersion 为 0.7.31、新的静态管线标记、stride_dynamic:0 以及 PIPELINE_BINDING / RASTER 字段。

构建、软件回归与验证边界见 VALIDATION_0.7.31.md。
