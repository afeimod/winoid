# Winoid 0.7.30 验证记录

日期：2026-12-30。包名 com.winoid，版本代码 67。

## 已运行的回归

- 316 项 Release JVM 测试通过，无失败、错误或跳过。
- tools/minecraft/test_zink_vertex_input.py 共 7 组通过，使用实际打补丁的 Zink 和 lavapipe，驱动身份通过受控 Vulkan 分发器模拟。普通驱动、其他驱动的 Wrapper、Qualcomm 系统、Qualcomm adrenotools 均保留动态输入；Qualcomm Wrapper 在 EDS3 和 EDS2 配置下均使用静态布局。每组成功场景交替浮点与规范化短整型位置格式及 stride，使用整数实例属性、索引绘制、深度和混合，逐帧核对 6 帧红/绿像素。静态路径创建两个不同布局的管线，返回旧布局后仍正确绘制。
- 第 7 组在 Qualcomm Wrapper 的静态布局下持续注入 VK_ERROR_UNKNOWN。确认只作一次关闭优化重试，随后 SIGABRT；日志保留两个顶点属性的具体格式、动态状态、深度和混合参数，未假报绘制成功。
- tools/minecraft/test_zink_pipeline_failure.py 四组通过：正常创建、首次 unknown 后恢复、持续 unknown、device-lost。检查恢复像素和重试状态不变性；失败分支保留新增状态诊断。
- 真实 VirGL/VTEST → Zink → lavapipe 的 GL 3.3 / GLSL 330 绘制通过，threaded-eventfd 路径通过。
- 实际 Bionic OSMesa/Zink 的三组初始化失败回归通过；生产 Vulkan 分发的系统、自定义和 Wrapper ICD 回归通过。Vulkan 加载器使用测试夹具。
- 项目资源和 JavaScript 检查、改动 Python 文件的语法检查、git diff --check 通过。
- Release APK 构建成功；完整 lintRelease 通过，无 Error / Fatal，保留 288 项 Warning、34 项 Hint。

## 记录

汇总：build/0730-verification.json。日志：0730-host-zink.log、0730-vertex.log、0730-vertex-results.json、0730-pipeline.log、0730-virgl-zink.log、0730-bionic-osmesa.log、0730-driver-info.log、0730-project.log、0730-gradle-final.log。

## 验证边界

adb devices 无连接设备。本环境没有用户的 Adreno 740；没有安装或操作用户手机，没有验证 Wrapper 的世界着色器、帧率或性能。静态顶点输入是对驱动编译失败的兼容尝试，用户日志不能证明原故障一定来自动态顶点输入。保留失败诊断，以便真机继续定位。

首次 APK 构建因 AAPT2 启动脚本未设置 Android SDK 来源路径而失败；补全本机构建环境后重新构建。未修改应用代码来规避资源检查。

## APK

artifacts/Winoid-0.7.30.apk，233402107 字节。

SHA-256：5893579e7f2b17b1c724bd0580b9b907164241eadf0aba6db3296b349951d9cf。

签名 v2/v3、ZIP 对齐及与 0.7.29 的升级证书一致性通过。Manifest 版本、网页资源、内置 Wrapper、Android zstd JNI 和包内原生库均与构建产物核对；最终 APK 内 Zink 的兼容标记、诊断标记和重试标记已核对。签名与包校验记录为 build/0730-signing.log、build/0.7.30/apk-verification.json。Linux imageId 保持 41b40bcbf09281cba633，无需重装 Minecraft APE。

已复制到 /mnt/data/Winoid-0.7.30.apk 和 /sdcard/Download/Winoid-0.7.30.apk，复制后核对 SHA-256。
