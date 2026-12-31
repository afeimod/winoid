# Winoid 0.7.9 / Minecraft APE 1.0.2

配套文件为 Winoid-0.7.9.apk 与 Minecraft-1.21.11-1.0.2.ape。先覆盖安装 APK，再从 APE 商店“本地安装”覆盖更新完整 APE；保持相同 APE ID，保留独立玩家目录和存档。包名 com.winoid，版本代码 46，签名沿用原版。首次解压新资源建议预留至少 4 GB。

0.7.8 的真机调用栈确认：GLFW 在创建 EGL 窗口/上下文时先报错，错误回调进入 TinyFD 消息框；TinyFD 使用 popen 探测桌面工具后将空 FILE 指针传给 fgets，发生二次崩溃，掩盖最初的 EGL 错误。Adreno 740 的 Android EGL/GLES 服务及 VirGL 协议已经完成初始化。

本次更新：

- 固定运行库的 TinyFD 消息框通过 JNI 适配层写入启动日志，返回取消，不再调用桌面 shell。原 JNI 依赖保留，用于其余接口。更新包内对应原生库和 LWJGL 摘要元数据，保持匹配校验。
- GLFW 在调用 Java 错误回调前记录 WINOID_GLFW_ERROR，保留错误码和原始描述。消息框内容记录为 WINOID_DIALOG_MESSAGE。
- VirGL 模式创建 EGL 上下文时，遇到 EGL_BAD_ATTRIBUTE 或 EGL_BAD_MATCH 且请求了可选属性，最多重试一次，去除 no-error、调试和 robustness 可选标志及重置策略。保持请求的 OpenGL 版本、核心模式和共享上下文，不伪造驱动能力，也不降低游戏最低图形要求。内存分配失败等错误直接上报。
- 记录上下文请求属性、原始 EGL 错误、是否重试及其结果，便于继续定位设备差异。0.7.8 的崩溃文件头尾诊断保留。

本次已确认并修复 TinyFD 二次崩溃路径；EGL 可选属性兼容重试仍需 Adreno 真机安装验证。如果仍无法创建上下文，标题栏“≡”→“复制完整诊断”会包含实际 EGL 失败原因。构建机的软件 GLES 测试不能代替原生硬件驱动验证。

原生回归入口为 python3 tools/minecraft/test_compat.py：模拟 EGL 属性不支持/内存分配失败，检查重试边界；通过真实 Java 21 与 LWJGL JNI 调用错误消息框，并用拦截器禁止 popen，确认不依赖桌面 shell。完整游戏验证仍使用 tools/test-minecraft.py；结果见随包测试报告。

本地打包用 python3 tools/pack-minecraft.py；复用 stage 时先重新执行脚本内的 glfw() 与 dialogs()，再使用 --reuse-stage，随后构建 APK，保证内置摘要与完整 APE 对应。完整包没有上传或上架。
