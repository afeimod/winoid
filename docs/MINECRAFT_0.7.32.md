# Winoid 0.7.32

包名 com.winoid，版本代码 69。覆盖安装后保留已有 Minecraft APE、驱动选择和存档。无需清缓存或修改模组。

## 进世界时的顶点类型

0.7.31 的日志显示静态管线已启用，四个绑定的 stride 都是 20。玩家加入世界后，创建三角形管线及关闭优化重试都返回 VK_ERROR_UNKNOWN，随后 GPU 服务终止，客户端断开。先前直接调用 Zink 的回归使用了类型正确的 GLSL，未覆盖 VirGL 翻译。

本次用本地 Sodium 0.8.2 的区块着色器，经打包的 Mesa virpipe、VTEST、VirGL 和 Zink 绘制，检查生成的 SPIR-V。旧版 VirGL 在这个渲染器上默认把整型顶点属性声明为浮点输入。以下是复现中不透明区块使用的类型。

| 位置 | Vulkan 格式 | 旧版输入 | 新版输入 |
| --- | --- | --- | --- |
| 0 | R32G32_UINT | float | uint |
| 1 | R8G8B8A8_UNORM | float | float |
| 2 | R16G16_UINT | float | uint |
| 3 | R8G8B8A8_UINT | float | uint |

补丁只对 Wrapper 加载且 Zink 报告 QUALCOMM_PROPRIETARY 的桌面 GL 路径启用。创建顶点布局时记录纯整数属性的符号类型，绘制时交给 VirGL 现有的顶点着色器变体选择逻辑。切换布局时，类型掩码变化会触发重新选择着色器。归一化颜色继续使用浮点输入。保留原来的片元输出策略、静态管线、失败重试和错误报告。

## 实机复测

使用内置 Vulkan Wrapper 和原来的世界，观察出生区块、移动后新加载的地形、透明及镂空方块。若仍退出，保留完整 gpuLog，核对 hostVersion 为 0.7.32 和 WINOID_GPU_VIRGL_VERTEX_INPUT=typed 标记。软件验证已确认修复了具体的管线输入错误，专有驱动仍可能有其他失败原因。

验证细节见 [验证记录](VALIDATION_0.7.32.md)。
