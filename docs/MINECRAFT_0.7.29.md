# Winoid 0.7.29

版本代码 66，包名 com.winoid。覆盖安装 APK，继续使用现有 Minecraft APE、Wrapper 选择和存档。

## Wrapper 进入世界失败

0.7.28 的用户日志确认 Wrapper 已加载、OpenGL 3.3 预检通过并输出 461 帧。进入世界后，vkCreateGraphicsPipelines 返回 VK_ERROR_UNKNOWN；随后 GPU 子进程出现 PC=0 的 SIGSEGV，游戏失去渲染连接退出。

按原 APK 的 ELF 段布局还原地址：映射文件偏移 0x6c1000，加返回地址相对映射偏移 0x619eb0，得到文件位置 0xcdaeb0；加可执行段虚拟地址与文件偏移之差 0x4000，得到 ELF 地址 0xcdeeb0。它位于 update_gfx_pipeline 的 vkCmdBindShadersEXT 调用返回点。Mesa 24.3.4 将常规管线创建失败误当作 Shader Object 路径，调用了未提供的函数。Zink 的错误分支现已按程序实际 uses_shobj 状态分流，持续失败时明确记录 zink_graphics_pipeline_unavailable 并结束隔离的 GPU 子进程，避免空调用或沿用旧管线继续绘制。

针对首次 VK_ERROR_UNKNOWN，常规图形管线增加一次重试，仅添加 Vulkan 的 DISABLE_OPTIMIZATION 提示，保持相同着色器、渲染状态及驱动。成功后继续绘制；重试仍失败时保留实际 Vulkan 结果、拓扑、着色器阶段数、标志和动态状态数量。设备丢失等其他错误不走这次重试。

这个重试是对驱动编译器的恢复尝试，不代表已经验证 Adreno 740 的世界渲染。缺少 line_rasterization 的驱动能力警告仍然有效；本次没有伪造该扩展。

## 诊断

运行时状态开始读取 GPU 日志，管线失败显示专门的错误提示。primaryFailure 保留 native_signal 之前的 Mesa 管线错误，已就绪服务器内的失败归为 gpu-render；新服务器初始化不会继承上一次预检服务器的就绪阶段。不同服务器运行的崩溃寄存器也不会混入同一摘要。

## 复测

覆盖安装后，继续选用原来的 Vulkan Wrapper，进入同一世界。如仍退出，复制完整诊断，重点核对 WINOID_GPU_PIPELINE_RETRY、WINOID_GPU_PIPELINE_RETRY_RESULT 以及 primaryFailure。无需重新安装 Minecraft APE。

构建和测试记录见 VALIDATION_0.7.29.md。软件 Vulkan 故障注入与 VirGL 绘制通过，不能替代手机上的世界渲染验收。
