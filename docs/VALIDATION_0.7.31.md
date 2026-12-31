# Winoid 0.7.31 验证记录

日期：2026-12-30。包名 com.winoid，版本代码 68。

## 已运行的回归

- tools/minecraft/test_zink_static_pipeline.py：8 组通过。普通驱动、其他驱动的 Wrapper、Qualcomm 系统、Qualcomm adrenotools 保留原路径；Qualcomm Wrapper 使用静态路径。5 组正常创建及 1 组首次 unknown 后恢复，各核对 84 帧，共 504 帧。使用与用户失败日志一致的四种顶点格式，交替 stride 20/24，循环 14 类状态并返回旧缓存项。分发器同时检查四种格式、四个静态 stride 及六项核心动态状态。持续 unknown 与 device-lost 验证错误退出、重试次数及静态绑定诊断。
- 初版静态路径在列表切换到条带时出现像素错误；定位为未启用动态拓扑时仍受 dynamicPrimitiveTopologyUnrestricted 属性合并缓存影响。补上实际 EDS 使用条件后，上述 84 帧回归通过。这是软件回归发现的静态路径问题，不是对用户原来的专有编译器错误的复现。
- 原 tools/minecraft/test_zink_vertex_input.py 七组及 test_zink_pipeline_failure.py 四组通过，使用最终主机 Zink；故障注入继续验证只重试一次、保持管线参数及失败终止。
- 实际 VirGL/VTEST → Zink → lavapipe 的 GL 3.3 / GLSL 330 绘制通过，threaded-eventfd 路径通过。
- 实际 Bionic OSMesa/Zink 三组初始化失败回归及生产 Vulkan 分发器测试通过；Vulkan 加载器使用夹具。
- 从固定摘要的 Mesa 归档重新提取受补丁影响的 11 个文件，顺序应用全部补丁，逐字节核对主机及 Android 构建源码。Android 保留专用 Vulkan 分发库加载改动。
- Release JVM：316 项中 314 项通过，0 失败、0 错误，2 项跳过。跳过的是依赖本地用户参考包的 Turnip 导入及四个外部 Wrapper 导入测试，运行时这些根目录参考包不可用；内置 Wrapper 注册、完整性和选择保持测试均通过。没有把跳过项计为通过。
- JavaScript / 项目资源检查、改动 Python 文件语法检查、git diff --check 通过。
- Release APK 构建成功；完整 lintRelease 通过，无 Error / Fatal，保留 288 项 Warning、34 项 Hint。最终补丁再次编入 APK 后，构建与检查任务成功；无需变更 Kotlin 逻辑。

## 日志及边界

汇总：build/0731-verification.json。详细日志：0731-host-zink.log、0731-static.log、0731-static-results.json、0731-vertex.log、0731-pipeline.log、0731-virgl-zink.log、0731-bionic-osmesa.log、0731-driver-info.log、0731-source-check.log、0731-project.log、0731-gradle.log、0731-gradle-final.log。

adb devices 无连接设备。本机没有用户的 Adreno 740；没有安装或操作用户手机，没有验证 Wrapper 进入世界、帧率或性能。驱动身份为测试分发器模拟，实际着色器编译与绘制使用 lavapipe。静态状态是兼容尝试，不能宣称已修复目标设备的 VK_ERROR_UNKNOWN。

## APK

artifacts/Winoid-0.7.31.apk，233414395 字节。

SHA-256：e955f80ae5c61f731b691c1dec36a64315ae708ccde7032b1b79040f5cc0f992。

签名 v2/v3、ZIP 对齐及与 build/0.7.30/Winoid-0.7.30.apk 的升级证书一致性通过。最初签名检查引用的 artifacts/0.7.30 文件缺失，改用已核对原发布 SHA-256 的构建目录副本完成校验。没有跳过证书比较。

Manifest 版本、网页资源、内置 Wrapper、Android zstd JNI 和包内原生库均与构建产物核对。APK 内确认存在静态管线、绑定 stride 及光栅状态诊断标记。签名与包校验记录：build/0731-signing.log、build/0.7.31/apk-verification.json。

Linux imageId 保持 41b40bcbf09281cba633；无需更新 Minecraft APE。已复制到 /mnt/data/Winoid-0.7.31.apk 和 /sdcard/Download/Winoid-0.7.31.apk，复制后核对 SHA-256。
