# Winoid 0.7.23

版本代码 60，包名 com.winoid。覆盖安装即可，继续使用 Minecraft APE 1.0.3、已有驱动选择、配置和存档。

本版针对用户反馈的窗口外点击后黑屏，以及 Bionic Zink + 自定义 Vulkan 在设备枚举阶段崩溃。

## 原生显示恢复

旧的 Minecraft 原生显示在 TextureView 的 SurfaceTexture 销毁回调中永久关闭上传器，随后表面恢复仍复用已停止的上传器。临时隐藏、布局失效、Activity 暂停或视图重新挂载可能经过这条路径，造成恢复后没有新画面。

现在表面临时销毁时保留上传线程和 SurfaceTexture，恢复时重新绑定原纹理并更新缓冲尺寸，保留上一帧。关闭游戏会释放纹理和共享帧，并使等待中的上传线程退出。displayMetrics 新增 surfaceAvailable 和 surfaceAttachments，便于核对表面是否发生重建。

浏览器回归覆盖点击桌面后失焦、其他窗口部分遮挡、最小化后恢复，确认布局可见性与输入释放。另新增真实 Android TextureView 的保留帧、两次拆卸重新挂载、新帧更新及后台关闭测试，入口为 instrumentation 参数 check=minecraftDisplay。后者本次仅编译，没有连接的 ADB 设备，未执行真机测试；尚不能确认用户设备上的黑屏已完全解决。

## 自定义 Vulkan 的符号冲突

用户提供的 0.7.22 日志显示 vkCreateInstance 成功，随后在 enumerate_device_count 阶段收到 SIGSEGV。PC 位于 libadrenotools.so 的 rw-p 数据页，页内偏移为 0x7a0，LR 位于系统 libvndksupport.so。

检查原 APK：libadrenotools.so 将 android_get_exported_namespace 作为 GLOBAL OBJECT 导出，符号虚拟地址为 0x667a0，与该数据页内偏移一致。liblinkernsbypass 将 Android 入口保存在同名函数指针变量中；这些变量被当成共享库公开符号后，可能遮蔽平台的同名函数，使系统调用跳入不可执行的数据页。

本版为 adrenotools、hook_impl、三个 hook 库和 Vulkan 分发库逐一限定导出入口，其他符号在各库内部解析。保留自定义驱动所需的公开函数与有意使用的 hook；系统 Vulkan 继续不依赖私有加载器 hook。

新增测试使用 Android Bionic linker、生产 DSO 和模拟平台调用方，按受影响的查找顺序调用命名空间函数。0.7.22 APK 中提取的旧库触发 SIGSEGV；修正后的 libadrenotools.so 与 libhook_impl.so 均通过，六个库的导出边界检查通过。测试的 libandroid 依赖为空桩，不涉及 GPU，也不证明 Turnip b9 已在 Adreno 740 上完成枚举和绘制。

覆盖安装后可分别复测 Android GPU（系统 GLES）的窗口外点击与最小化恢复，以及 Bionic Zink + 自定义 Vulkan 的原驱动。无需重新安装 APE 或删除存档。如仍失败，保留完整诊断中的阶段、GPU 日志和 displayMetrics。
