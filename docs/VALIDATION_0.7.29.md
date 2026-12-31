# Winoid 0.7.29 验证记录

日期：2026-12-30。包名 com.winoid，版本代码 66。

- Release APK 构建成功；316 项 JVM 测试全部通过，无失败、错误或跳过。新增诊断回归覆盖原始世界渲染崩溃、持续管线失败、恢复成功、服务器初始化阶段及跨运行寄存器隔离。
- Minecraft 浏览器回归 41 项通过，1 项完整 APE 安装测试因未设置 MINECRAFT_APE 跳过。新增用例验证已有帧后的管线失败显示专门提示、保留 Vulkan 原因及 gpu-render 阶段，不自动切换后端。
- 实际打补丁后的 OSMesa/Zink 在 lavapipe 上完成四组故障注入：正常创建；首次 VK_ERROR_UNKNOWN 后关闭优化恢复；持续 VK_ERROR_UNKNOWN；VK_ERROR_DEVICE_LOST。恢复场景校验两帧绿/红像素，并核对重试只改变优化标志。持续失败明确终止，退出为 SIGABRT，未再发生空函数 SIGSEGV；设备丢失没有触发该重试。
- 使用真实 VirGL/VTEST、Zink 和 glibc 客户端的 OpenGL 3.3 / GLSL 330 绘制回归通过，threaded-eventfd 同步路径有效。
- 实际 Bionic OSMesa/Zink 的三组失败 Vulkan 初始化测试通过；生产 Vulkan 分发器的系统、自定义及 Wrapper ICD 测试通过。这些测试使用受控加载器，不是 Android GPU 硬件验收。
- 完整 lintRelease 通过，无 Error / Fatal；保留 288 项 Warning 和 34 项 Hint。JavaScript / 项目资源检查、Python 语法和 git diff --check 通过。
- 签名 v2/v3、ZIP 对齐、与 0.7.28 的升级证书一致性、Manifest 版本、网页资源、内置 Wrapper、Android zstd JNI 及包内原生库与最终构建产物的逐字节校验通过。随包 Zink 已核对包含重试与明确失败标记。Linux imageId 仍为 41b40bcbf09281cba633。

## 构建产物

APK：artifacts/Winoid-0.7.29.apk，233398011 字节。

SHA-256：b5fa9d2257bdc23400317602b7fae09b83469e32cad5fa0a46581f8c020355ea。

APK 已复制到 /mnt/data/Winoid-0.7.29.apk 和 /sdcard/Download/Winoid-0.7.29.apk，复制后核对 SHA-256。可覆盖安装，Minecraft APE 无需更新。

## 记录及边界

汇总：build/0729-verification.json。主要日志：0729-gradle-final.log、0729-browser.log、0729-pipeline-final.log、0729-virgl-zink.log、0729-bionic-osmesa.log、0729-driver-info.log、0729-lint.log、0729-signing.log、0729-verification.log。故障注入脚本为 tools/minecraft/test_zink_pipeline_failure.py，结果为 build/0729-pipeline-results.json。

已从 0.7.28 APK 重新提取 Zink，确认 Build ID 为 1d17e3e9285103083a70be5335fe79ab9c961f13，ELF 返回地址 0xcdeeb0 位于 update_gfx_pipeline，前一条指令是该失败分支的间接调用。

adb devices 无已连接设备。未安装或操作用户手机，未验证 Adreno 740 / Wrapper 的世界渲染或性能。关闭优化是 Vulkan 编译提示，可能仍无法绕过专有驱动的编译失败；若失败，将保留具体管线错误并结束 GPU 子进程，不跳过绘制或隐藏错误。
