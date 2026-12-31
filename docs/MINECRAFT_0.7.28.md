# Winoid 0.7.28

版本代码 65，包名 com.winoid。覆盖安装 APK，继续使用已有 Minecraft APE、驱动选择和存档。

## 虚拟按键与视角拖动

旧代码将 canvas 的 pointercancel、lostpointercapture 都连接到“释放全部键”。正常触摸抬手也会自动产生 lostpointercapture，因此视角拖动结束时，仍由另一只手按住的 WASD 会在游戏中被释放，而原生手柄仍认为按键处于按下状态，无法再次发出 DOWN。

现在按 pointerId 结束对应手势，只释放该手势实际按下的鼠标键。正常抬手后的捕获丢失、无关触点的取消和捕获丢失都不会释放键盘状态。真正失焦、隐藏、关闭和运行失败仍执行全部释放。

## 回读效率与显示帧率

“异步读回”改为“自动优化读回”，保留旧设置值和同步兼容选项。直连 Mesa KGSL、glibc Zink 和 CPU GL 继续使用 PBO；系统 GLES、Bionic Zink 系统/自定义 Vulkan（包括 Wrapper）通过 VTEST 转发，自动直接读入交付缓冲，避免 PBO 的额外资源复制和同步查询。

VTEST 的 fence 完成判断依赖整个提交流的 busy 状态，不能可靠代表单个旧 PBO 已完成。继续渲染时，回读结果可能迟迟无法通过非阻塞检查。直接读回仍使用同一个已选 GPU 与驱动，保持共享槽所有权、采集限帧、尺寸变化和 GL 状态恢复；没有切换渲染后端。GPU 在途提交约束保留，防止离屏渲染无限排队。

启动日志新增 WINOID_DISPLAY_READBACK_POLICY。自动 VTEST 路径为 vtest-direct，本地 PBO 路径为 pbo-fence-ring，显式同步为 explicit-sync。开发微基准可使用 --readback force-pbo 对比旧 PBO 路径；不作为正式界面选项。

原生纹理显示不再创建无用的浏览器 2D 绘图上下文；仅在帧尺寸改变时调整 Canvas 尺寸，避免每 100 毫秒重置像素缓冲；布局租约仍由独立的 150 毫秒心跳维护，移除轮询中的重复布局发送。

## 验证边界

浏览器回归覆盖按住 W+A 连续拖动、抬手、取消、无关触点、重新按键、失焦释放，以及 Chromium 真实触摸捕获自动结束。原生帧稳定尺寸不再重复写 Canvas 属性，也不创建 2D 上下文。

GL 回归和微基准使用实际 GLFW、VirGL、Zink 和软件 GPU，检查像素与有效回读策略；这些结果可以验证管线实现，不能作为手机 Wrapper/Adreno 的性能数据。显示 FPS 仍取 TextureView 更新回调，没有以渲染 FPS 替代它。当前保留 GPU 回读和 Android 纹理上传，仍然不是 GPU 零拷贝。

详细构建、回归与包校验记录见 VALIDATION_0.7.28.md。
