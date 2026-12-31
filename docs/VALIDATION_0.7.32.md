# Winoid 0.7.32 验证记录

## 区块着色器回归

运行 tools/minecraft/test_zink_chunk.py 使用构建目录中现有的 Sodium 0.8.2 + Minecraft 1.21.11 JAR。测试读取着色器和 include，使用自建顶点、纹理和淡入数据，无需载入用户存档。依赖已准备好的 host-test、主机 Zink、软件 Vulkan 和 SPIRV-Tools。设置 WINOID_TEST_VULKAN_LAYERS 为包含 share/vulkan/explicit_layer.d 和 lib/aarch64-linux-gnu 的目录可在目标组合启用 Khronos 验证层。

- 同一套 guest → VirGL → Zink → lavapipe 测试，分别链接归档中的原始 vrend_renderer.c 和应用补丁的版本。使用模拟 Qualcomm 身份和 wrapper 加载器。验证层 1.3.275，测试分发器不提供 legacy_vertex_attributes、maintenance7 和 dynamic_rendering_local_read，避免依赖宽松输入规则或旧验证层无法识别的扩展结构。生产驱动的扩展列表未改动。
- 仅用日志中的四种格式，原始版本出现 12 条 VUID-VkGraphicsPipelineCreateInfo-Input-08733。增加纹理坐标 UINT → SINT → UINT 切换后，完整对照为旧版 18 条、新版 0 条。新版目标组合未出现其他验证层错误。记录在 build/0732-before/host.log 和 build/0732-after-validation.log。
- 新版目标组合的 12 个 SPIR-V 模块经 spirv-val --target-env vulkan1.3 --scalar-block-layout 检查。反汇编核对无符号和有符号变体。每组绘制不透明和镂空材质，切换采样模式，并读取区块 0 和 255 的淡入结果。目标组合、其他驱动的 Wrapper 和模拟 Qualcomm 的 adrenotools 共 24 帧像素通过。两个非目标组合只做绘制及路径边界检查。
- 软件 Vulkan 旧版也能画出正确像素。类型错误通过验证层和反汇编确认。构建环境的 Bionic 探针枚举到 0 个 Vulkan 设备，ADB 无连接，未在 Adreno 740 专有驱动上验证进入世界。

## 构建和交付

- Android GLES / Zink guest、GPU 启动环境、Zink 静态管线、Bionic OSMesa 初始化失败和分发器回归通过。项目检查和 git diff --check 通过。
- Release 构建及 lintRelease 成功，288 个 Warning、34 个 Hint。JVM 316 项中通过 314 项，缺少用户提供的外部驱动参考包而跳过 2 项。日志见 build/0732-gradle.log。
- 包名 com.winoid，版本代码 69。ZIP 对齐、签名 v2/v3、与 0.7.31 证书一致性、Manifest、原生库及 Android zstd 校验通过。运行时镜像保持 41b40bcbf09281cba633。
- Winoid-0.7.32.apk 共 233414395 字节。artifacts、/mnt/data 和 /sdcard/Download 中的副本 SHA-256 均为 efda85b4b5eb53182d8efb18da2c1a48169aa590bcf3adda7ef92470869747f5。
