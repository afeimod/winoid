# Minecraft / APE GPU 性能排查

适用 Winoid 0.7.28。本文区分代码中能确认的额外开销、软件测试结果与待真机测量的驱动性能。没有使用目标手机的数据，不能给出各驱动在该手机上的性能排名或声称已恢复多少 FPS。

## 各后端实际经过什么

| 启动器选项 / mode | 游戏到驱动的路径 | 主要额外成本 |
|---|---|---|
| Mesa KGSL / android | glibc 游戏 → Mesa Freedreno KGSL → KGSL | 驱动编译、GPU 工作、回读和原生纹理上传 |
| GPU 兼容 / android-compat | 同上，GL 3.3 / GLSL 330 配对覆盖 | 当前也走 KGSL；不是另一个厂商驱动 |
| Zink + Turnip / zink | glibc 游戏 → Zink → glibc Turnip → KGSL | GL→Vulkan 转换、管线编译、回读上传 |
| Android GPU（系统 GLES）/ gles-system | glibc Mesa virpipe → VTEST socket → Bionic VirGL → 系统 EGL/GLES | 跨进程命令与资源转发、GL 转译、同步及回读上传 |
| Bionic Zink + 系统 Vulkan / zink-system | virpipe → VTEST → VirGL → Bionic OSMesa/Zink → Android 公共 Vulkan loader | 在 VirGL 之上叠加 Zink，更多状态、着色器和同步转换 |
| Bionic Zink + 自定义驱动 / zink-custom | 同上，Vulkan 由 adrenotools 加载明确选择的 Bionic 驱动 | 同样的多层转换，加上具体驱动的兼容性、编译及执行差异 |
| CPU 兼容 / software | glibc llvmpipe → 回读 → Android 纹理上传 | CPU 光栅化与内存带宽 |

选择自定义 Turnip 并不会绕过 VirGL、VTEST、回读和 Android 上传。因此它不能按“同一个 Vulkan 驱动应该与原生应用同速”来判断。GLibc 程序也不会直接 dlopen Android/Bionic 驱动。自定义路径没有通过预检时应保留错误，而不是静默使用 CPU 或其他 GPU 后端。

Minecraft 当前默认共享帧显示仍不是 GPU 零拷贝：GPU 回读至 PBO → CPU 复制到共享 RGBA 帧槽 → Android glTexSubImage2D 上传 → TextureView 合成。共享内存去掉的是整帧管道传输与 Java 中间复制，并未消除 GPU↔CPU 往返。

## 本次确认与修正

### 0.7.28：VTEST 的 PBO 完成判断与多余 Canvas 工作

自动优化回读在本地 GL 上保留 PBO，在 VirGL/VTEST 上改为直接读入交付缓冲。VTEST 的 fence 查询检查整个提交流是否 busy，而不是独立 PBO 的完成状态；新游戏工作可令已提交的旧 PBO 迟迟无法通过查询。PBO 转发还增加资源复制和传输。该分支覆盖系统 GLES、Bionic Zink 系统 Vulkan，以及自定义 Turnip/Wrapper；不改变所选 GPU 后端。

WINOID_DISPLAY_READBACK_POLICY=vtest-direct 表示该优化已生效。显式同步为 explicit-sync，本地 PBO 为 pbo-fence-ring。同步直接读回的 map 指标为零，应同时看 readbackSubmitPerCaptureMs、readbackFps 和显示 FPS，不能只凭 map 变零判断变快。

原生显示的浏览器 Canvas 只负责命中和尺寸，不再创建 2D 绘图上下文，也不再每 100 毫秒重复写 width/height。原生布局仍有独立 150 毫秒心跳，删除了状态轮询中的第二路重复发送。TextureView 的真实更新计数保留。

微基准支持 --readback async force-pbo sync，输出 effectiveReadback 并核对实际启动日志。async 是保留的设置协议值，当前含义为自动优化。软件测试不能代表目标手机的实际提升。

### 离屏渲染无限提交，回读落后于游戏 swap

0.7.24 只限制每秒采集次数和共享帧槽占用。游戏使用的 EGL pbuffer 没有手机屏幕的消费节奏：未采集的帧依然可以继续提交 GL 指令，排在下一次 readback 前面。软件夹具上可复现 swap/s 超过 1000、帧输出却不足 2/s 的情况，不能把前者当作已完成的游戏帧率。

0.7.25 在共用 GLFW 的 swap 边界维护三个 GPU 完成同步点；复用最老的位置前等待其完成，并及时 flush。该约束覆盖 KGSL、glibc Zink、系统 GLES、Bionic Zink 系统/自定义 Vulkan 和 CPU 路径。它约束 CPU 提交超前，独立于采集 FPS，不会把采集上限直接作为游戏帧率上限。它不是 Vulkan 驱动内部的队列长度计数。

等待使用非零超时；一次等待达到一秒后保留 fence 并返回事件循环，不因长编译直接判定 GPU 丢失。等待失败才记录 gpu_queue_wait_failed。日志显示 WINOID_DISPLAY_MAX_QUEUED_FRAMES=3，开发微基准可用 --queue-depth 0 对比旧的无约束行为。

新增 frameMetrics.gpuQueueMs，表示每次 swap 在该队列约束阶段花费的平均墙钟毫秒，包含 fence、flush 和等待。它不计入原有 readback 提交/映射字段，也不是 CPU 利用率。修正后 swap/s 可能下降而帧输出升高；需要同时查看实际帧输出与 Android 显示指标。

### TextureView 消费者重建与悬浮菜单恢复

0.7.23–0.7.24 将 SurfaceTexture 跨视图重挂接保留，并让生产线程继续使用原 EGL 窗口；交换/表面查询失败会结束整个上传线程。0.7.25 改为让 TextureView 释放旧消费者，上传线程仅重建 EGL 窗口。独立的 1×1 pbuffer 保留 GL 上下文、RGBA 纹理和末帧，重挂接后可在没有新游戏帧时重绘。临时的表面错误最多重试三次，持续错误保留 EGL 错误码供诊断。

窗口隐藏、布局租约超时和 Activity 暂停时停止继续向隐藏的消费端提交；重新可见时重绘。上传节奏由 EGL 交换负责，移除上传前额外等待主线程 Choreographer 的阶段，减少输入菜单动画繁忙时对提交的影响。

Android 回归代码已加入实际悬浮球展开/收起和窗口截图像素检查，并覆盖销毁重建、无新帧恢复、隐藏/显示、暂停/恢复、关闭时解除等待。当前只有编译验证，没有连接的 ADB 设备，不能据此声称用户手机的黑屏已经复测解决。

### Bionic fence 等待线程被关闭

旧的 android-surfaceless.patch 在替换 EGL 上下文回调时，同时清除了 VIRGL_RENDERER_THREAD_SYNC。上游 vtest_resource_busy_wait 在没有 poll fd 时，会反复调用 virgl_renderer_poll；该路径以超时 0 检查 GL fence，阻塞等待期间反复消耗服务线程 CPU。

现在保留线程同步标志。系统 GLES 和 OSMesa/Zink 均使用已有的共享上下文回调创建同步上下文；VirGL 等待线程负责阻塞 fence 等待，通过 eventfd 唤醒服务端。日志新增：

~~~text
WINOID_GPU_FENCE_SYNC=threaded-eventfd
~~~

该字段来自 virgl_renderer_get_poll_fd 的实际返回值，不是仅报告请求的配置。创建线程或同步对象失败时可能仍显示 inline-poll，应保留完整 GPU 日志。开发测试可设置 WINOID_GPU_THREAD_SYNC=0 复现旧的轮询行为；正式 Android 启动器默认不设置该回退变量。

这一修正覆盖三个 Bionic 后端，不能移除 VirGL/Zink 的固有转换成本，也不能保证某个自定义驱动一定变快。

### Android 消费端堵塞时仍回读

旧逻辑即使三个共享帧槽都还在使用，也继续提交 PBO 回读，再丢弃无法交付的结果。现在在触碰 GL 回读状态前检查槽是否全满，全满就跳过该次采集，同时记录 backpressureDrops。不会覆盖消费者拥有的槽，消费者释放后继续发送新帧。

所有使用共享帧的后端都受益，包括直连 Mesa、Bionic 和 CPU。管道兼容路径保留原行为。回归测试实际持有三个帧槽再释放，验证回读暂停、恢复、像素正确、尺寸改变和 GL 状态恢复。

### 指标分母和纹理交换等待

原 readbackSubmitMs / readbackMapMs 以游戏 swap 次数为分母。开启“跟随屏幕刷新率”后，游戏可能渲染很多帧而只采集少数帧，这两个平均值会显得很小。现在另外提供按实际采集次数计算的指标，并单独记录 Android eglSwapBuffers 的耗时。

## 怎样读诊断

运行固定场景 30–60 秒，打开 Minecraft 显示设置 / 日志，复制完整诊断。尽量在游戏持续运行、低帧率正在发生时采集。保留 APK 版本、手机/GPU/Android 版本、自定义驱动文件和版本、分辨率、游戏距离设置、温度状态以及实际 renderer。

| 字段 | 含义 / 判断方式 |
|---|---|
| fps / frameMetrics.renderFps | GLFW swap 次数每秒，近似游戏渲染速度；不是显示 FPS |
| frameMetrics.readbackFps | 已发送 RGBA 帧每秒；限帧或丢帧时低于 renderFps |
| transferFps | Android 从流中接收的帧率 |
| displayMetrics.submitFps | 纹理上传器提交速度 |
| displayMetrics.fps | TextureView.onSurfaceTextureUpdated 更新速度；仍不等于物理扫描输出 |
| frameMetrics.captureCalls | 本统计窗口实际进入采集阶段的次数 |
| frameMetrics.readbackSubmissions | 实际 glReadPixels 提交次数 |
| frameMetrics.backpressureDrops | 共享槽全满、提前跳过的次数 |
| readbackSubmitPerCaptureMs | 回读提交耗时 / 采集次数，VirGL 转发或驱动等待可能在这里体现 |
| readbackMapPerCaptureMs | PBO 完成检查、映射和复制阶段耗时 / 采集次数 |
| pipeWritePerFrameMs | 交付消息/像素耗时 / 已发送帧数；共享路径主要是小消息 |
| captureCpuMs | 历史字段名，实际上是采集墙钟耗时 / swap，包含等待，不能当作 CPU 利用率 |
| gpuQueueMs | GPU 提交约束阶段墙钟耗时 / swap，含完成等待、fence 创建和 flush；不属于回读耗时 |
| displayMetrics.uploadMs | CPU 纹理上传与绘制指令提交的墙钟耗时，不是 GPU timer query |
| displayMetrics.swapMs | Android 交换缓冲的墙钟耗时，包含可能的排队/同步等待 |
| displayMetrics.dropped | 最新帧替换待显示帧的累计次数；不必然表示肉眼卡顿 |
| surfaceAvailable / surfaceAttachments / surfaceRecoveries / uploadRunning / visible / issue | 排查消费者重建、交换重试、上传线程及可见性；issue 含持续失败的 EGL 错误码 |
| gpuLog / rendererEnvironment / customDriver | 核实实际后端、驱动和环境，不能只看选择框 |

新增的计数器按约一秒统计窗口重置。renderFps 高而 displayMetrics.fps 低时，先检查传输和显示；renderFps 本身很低且提交/映射耗时高时，检查回读与跨进程同步；第一次出现材质时卡顿、随后缓解时，再对照着色器缓存与编译日志。这些是定位线索，不能仅凭单个平均数断言瓶颈。

## 真机可比测试步骤

1. 使用同一 APK、同一世界、同一位置和视角，固定画质、视距、模拟距离、模组和窗口尺寸。先等区块加载完成。
2. 各后端都选原生纹理显示、自动优化读回和相同的传输上限。不要同时切换驱动、分辨率和画质。VTEST 自动使用直接读回，本地 GL 使用 PBO，应同时记录实际回读策略。
3. 每个后端先预热，再测 30–60 秒，至少三轮。交替测试顺序，记录温度、充电状态、性能模式与后台任务，避免顺序性温控偏差。
4. 分别测 100%、75%、50% 分辨率。50% 宽高约为四分之一像素量；若速度明显变化，继续分离 GPU 像素工作与回读/上传带宽。
5. 单独比较“跟随屏幕刷新率”“30 FPS”“每帧传输（对比测试）”。限传输不应被理解为限制游戏逻辑 FPS。
6. 仅为定位问题再比较同步读回和 Canvas 显示。记录完整指标，不能用不同设置的 FPS 直接给驱动排名。
7. 系统 Vulkan 与自定义 Vulkan 用同一 Bionic Zink 路径对比；同时保留所选驱动摘要/名称、预检结果和实际映射库。不要把 glibc Zink 与 Bionic 自定义路径差值全部归因于驱动本身。

建议记录表：

| 后端 / 驱动 | 像素尺寸 | 回读 / 传输上限 | 渲染 FPS | 回读 FPS | TextureView FPS | 提交 / 映射 ms | upload / swap ms | 温度 / 备注 |
|---|---|---|---|---|---|---|---|---|
| 每次复制一行，填实际值 | | | | | | | | |

## 开发机回归与微基准

这些脚本需要项目现有的 ARM64 Linux 图形测试构建和固定源码资产。单独执行脚本不能代替准备运行库或目标 GPU。

~~~sh
python3 tools/runtime/pack-linux.py
python3 tools/minecraft/test_gpu_queue.py
python3 tools/minecraft/test_display.py
python3 tools/minecraft/test_android_gles.py --backend gles --thread-sync 0
python3 tools/minecraft/test_android_gles.py --backend gles --thread-sync 1
python3 tools/minecraft/test_android_gles.py --backend zink --thread-sync 0
python3 tools/minecraft/test_android_gles.py --backend zink --thread-sync 1
~~~

test_display 覆盖同步/异步、上下方向、普通管道/共享内存、15 FPS 限采集、慢消费者与持有全部共享槽。test_android_gles 使用真正 VirGL 命令流验证 GL 3.3、GLSL 330、RGBA8 和绘制像素，并核对线程模式；宿主 GPU 为软件 GLES 或 Zink + 软件 Vulkan。

微基准：

~~~sh
python3 tools/minecraft/benchmark_display.py --seconds 4 --repeat 3 \
  --backends software gles-system zink-system \
  --thread-sync 0 1 --readback async \
  --queue-depth 3 \
  --width 960 --height 540 --capture-fps 60 \
  --output build/minecraft-display/benchmark.json
~~~

负载是红蓝半屏 clear、状态检查与完整采集管线，逐帧校验像素。它报告渲染/回读速度、采集阶段耗时和子进程 CPU 时间。不是 Minecraft 场景，也不覆盖 Android 的 TextureView。为了让 PBO 管线输出结果，每组至少执行 8 次 swap，因此极慢路径实际用时可能超过指定秒数。每组有超时保护，失败保留错误；JSON 逐组写入，可看到已完成数据。

用相同参数分别运行 --queue-depth 0 与 --queue-depth 3，并保留不同 --output 文件，可验证在途帧约束的影响。--glfw 可指定带 libglfw.so.3 的独立 GLFW 库目录，用于与旧构建对比；不要把旧版日志缺少的新指标填成真实测量。

在有 KGSL 权限的实际 ARM64 环境可显式选择 android、android-compat 或 zink 测直连路径；不要在无设备节点的构建机上把失败改成软件回退。自定义 Bionic 驱动必须在 Android 上通过实际启动器测，当前开发机微基准不会模拟它的硬件性能。

比较绝对数值前应停止 Gradle、浏览器回归和其他负载。软件夹具的吞吐量和 CPU 时间只帮助发现实现回退或死锁，不能作为 Adreno/Turnip 的 FPS 结论。

## 后续仍存在的成本

本版保留 PBO 到共享 RGBA 的复制及 Android 纹理上传。要进一步消除 GPU 回读，需要设计真正跨进程共享的 GPU 图像、明确同步所有权，并验证系统 GLES、系统 Vulkan和不同自定义驱动的导入能力。当前实现不能标为零拷贝。

如果新日志仍显示 Bionic 自定义路径明显慢，先对比 threaded-eventfd 是否建立、同分辨率的提交/映射耗时和系统 Vulkan 的对应结果。没有这些测量，无法确认是 Turnip 本身、VirGL/Zink 转换、驱动同步还是最终显示造成。
