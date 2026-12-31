# Winoid 0.7.33 验证记录

## 区块绘制

在 ARM64 构建环境中使用本地 Sodium 0.8.2 与 Minecraft 1.21.11 对应的区块着色器。测试执行 guest virpipe、VTEST、VirGL 和 Zink，用 lavapipe 绘制并读取像素。模拟的驱动身份用于选择兼容分支。测试没有打开用户存档。

- 从 0.7.32 保留的主机 Zink 库执行新版测试，位置 3 的顶点输入在 2 个模块中被拆为 uvec2 和 uint，位置 1 的片元输入在 6 个模块中被拆为两个 vec2。旧版能绘制对照像素，但未通过新增的接口断言。日志见 build/0733-baseline.log。
- 运行 WINOID_TEST_VULKAN_LAYERS=$PWD/build/0732-validation/usr python3 tools/minecraft/test_zink_chunk.py。目标组合的 12 个模块通过 spirv-val，Khronos 验证层未报告错误。检查每个输入的位置、分量偏移和向量宽度，保留纹理坐标 UINT → SINT → UINT 类型切换，确认上述拆分消失。另两个加载器或驱动对照组合继续走原来的着色器路径。
- 三种组合各 16 帧，共 48 帧通过。探针使用不同的纹理和光照采样位置，检查区块 0 和 255 的淡入、雾、两种采样模式，以及相同 alpha 在不同材质参数下保留或丢弃。日志见 build/0733-chunk.log。
- 额外关闭 ZINK_DEBUG 并启用主机着色器缓存，在同一临时缓存目录启动两次目标组合，共 32 帧通过。日志见 build/0733-cache.log。

## 回归与范围

- Zink 静态状态、顶点输入和管线错误注入测试通过。持续失败时能看到两个阶段的 SPIR-V 统计。一次失败后恢复的场景不输出最终失败诊断。
- Android GLES 与 Zink 的 guest 测试、Bionic OSMesa 初始化失败、驱动分发和 GPU 服务环境测试均通过。13 个补丁涉及的源文件与固定源归档重新应用补丁后的结果一致，Android 加载器路径差异已计入比对。
- Gradle 单元测试 316 项，直接通过 314 项。2 项外部驱动包测试因默认目录无参考文件跳过。将下载目录现有参考包链接到临时测试目录后，单独运行 GpuDriverRepositoryTest，8 项全部通过，包括此前跳过的 2 项。项目检查和 git diff --check 通过。
- 本轮未运行 Adreno 740 专有驱动，无法确认进世界崩溃已消失。软件测试只验证生成的着色器接口和绘制结果。

## 构建和交付

Gradle 合并运行打包和 lint 时，打包任务报 Java heap space。改用单个 worker，分开执行 assembleRelease 与 lintRelease 后均成功。lint 有 288 个 Warning 和 34 个 Hint。记录见 build/0733-gradle-final.log。

签名 v2/v3、与 0.7.32 的证书一致性、ZIP 对齐、Manifest、包内 GPU 库、内置 Wrapper 和 Android zstd 校验通过。Linux 镜像仍为 41b40bcbf09281cba633。

Winoid-0.7.33.apk 共 233414395 字节。artifacts、/mnt/data 和 /sdcard/Download 中的副本 SHA-256 均为 6030747d60c3b94d08949fc11451083858e73289cc6766d9b4fdd073aa0f00bd。
