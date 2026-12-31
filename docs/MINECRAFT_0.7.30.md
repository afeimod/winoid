# Winoid 0.7.30

版本代码 67，包名 com.winoid。覆盖安装，继续使用现有 Minecraft APE、Wrapper 选择和存档。

## 0.7.29 复测结论

用户日志确认所选 Wrapper 的摘要为 06d4b9457d63，底层设备为 Adreno 740 / QUALCOMM_PROPRIETARY。主机和游戏侧 GL 3.3 绘制预检均通过，显示已交付 343 帧。玩家进入世界后，三角形图形管线创建返回 VK_ERROR_UNKNOWN；添加 DISABLE_OPTIMIZATION 后仍返回同一错误。随后 GPU 服务明确报告 zink_graphics_pipeline_unavailable 并以 SIGABRT 退出，游戏因渲染连接中断而退出。

这说明 0.7.29 避免了原来的空函数调用，但编译优化提示没有解决该驱动的世界绘制失败。日志尚不能确定是哪个着色器或哪项状态触发。

## 顶点输入兼容尝试

仅在所选 loader 为 wrapper 且 Vulkan driverID 为 QUALCOMM_PROPRIETARY 时，关闭 Zink 内部的 EXT_vertex_input_dynamic_state 使用，改走其已有的静态顶点格式与布局路径。兼容处理在管线缓存键初始化前执行，使格式、绑定和偏移随已有缓存机制区分；没有在单条失败管线上临时替换状态。支持的动态 stride 仍由 Zink 原有机制管理。

该路径会记录 WINOID_GPU_ZINK_VERTEX_INPUT=static reason=wrapper-qualcomm-compat。其他设备身份及 loader 组合保留原路径。它是一项待目标手机验证的兼容尝试，并未证明动态顶点输入就是用户崩溃的原因。更多布局可能需要创建更多管线，实际性能影响也需要手机测量。

仍使用同一 Wrapper、系统 Vulkan、游戏着色器与 GL 功能；保留原来的单次关闭优化重试及最终错误处理。

## 失败诊断

持续创建失败时，完整 GPU 日志增加以下字段：

- WINOID_GPU_PIPELINE_STATE：顶点输入路径、绑定/属性数量、动态 stride、renderpass 和采样数。
- WINOID_GPU_PIPELINE_DYNAMIC：逐项动态状态名称。
- WINOID_GPU_PIPELINE_ATTRIBUTE：属性位置、绑定、Vulkan 格式和偏移。
- WINOID_GPU_PIPELINE_DEPTH / BLEND：实际请求的深度、模板、裁剪与颜色混合状态。

## 复测

覆盖安装后保持原来的 Wrapper 选择，进入同一世界。如仍退出，复制完整诊断，核对本版版本号、静态顶点输入标记和上述 PIPELINE 字段。无需更新 Minecraft APE。

软件 GPU 回归能够验证路径选择、布局缓存及像素，无法验证 Adreno 专有驱动编译器。构建与验收范围见 VALIDATION_0.7.30.md。
