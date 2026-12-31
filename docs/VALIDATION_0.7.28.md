# Winoid 0.7.28 验证记录

日期：2026-12-30。包名 com.winoid，版本代码 65。

- Release APK 构建、311 项 JVM 测试、Android instrumentation 代码编译通过。JVM 无失败、错误或跳过。
- Minecraft、ARM64 和 Linux 面板浏览器回归 53 项通过，1 项完整 APE 安装测试因未设置 MINECRAFT_APE 跳过。另单独通过收紧后的 Canvas 检查：从启动前统计上下文创建，原生模式不创建 2D 上下文，稳定帧尺寸不再重复修改属性。
- 新输入回归覆盖锁定/非锁定视角、触摸/鼠标共四种组合，按住 W+A 连续拖动六次，交替抬手和取消，验证无关触点取消、松开再按 W、最终抬键和失焦释放。Chromium 的实际触摸序列重复四次，也验证正常自动释放指针捕获不会抬起 W。
- GLFW 真实 GL 回归 10 组通过，覆盖同步/PBO、上下方向、共享/管道传输、尺寸变化、限帧、慢消费者、持有全部共享槽及释放恢复，并校验像素和 GL 状态恢复。GPU 提交队列的四组所有权/超时/失败/诊断关闭回归通过。
- JavaScript / 项目资源检查和 git diff --check 通过。
- 完整 lintRelease 通过，无 Error / Fatal，保留原有 288 项 Warning、34 项 Hint。
- APK Manifest 为 0.7.28 / 65；ZIP 对齐、v2/v3 签名和与 0.7.27 升级证书一致性校验通过。网页资源、运行时归档、原生库和内置 Wrapper 与构建来源匹配，Android zstd JNI 打包校验通过。
- 从 APK 所含 graphics.tar.zst 核对实际 GLFW 二进制与本次构建一致，含 vtest-direct 策略；随包 GLFW 源码中的 readback.h 也与当前源码一致。运行时 imageId 为 41b40bcbf09281cba633。

## 回读微基准

独立于 Gradle 和浏览器测试运行，每组 3 秒、重复三轮，960×540，共享帧、采集目标 60 FPS、在途深度 3、threaded-eventfd。负载是红蓝半屏 clear 与采集，使用软件 GPU，通过实际 VirGL/VTEST 和 Zink；没有 Android TextureView 或目标手机 GPU。表中为三轮中位数，不是 Minecraft 或手机 FPS。

| 软件夹具后端 | 回读策略 | 渲染提交 / 秒 | 回读输出 / 秒 | 提交 ms / 采集 |
|---|---|---:|---:|---:|
| VirGL GLES | 旧 PBO，诊断强制 | 237.08 | 51.41 | 6.19 |
| VirGL GLES | 自动直接读回 | 271.95 | 60.86 | 5.41 |
| VirGL Zink | 旧 PBO，诊断强制 | 72.46 | 47.14 | 16.80 |
| VirGL Zink | 自动直接读回 | 107.88 | 59.42 | 13.74 |

12 组均校验像素，并核对实际 WINOID_DISPLAY_READBACK：默认自动在 VTEST 上为 synchronous，force-pbo 为 pbo-fence-ring。性能仍受负载、预热和温度影响，不能外推手机提升比例或驱动性能排名。

运行命令：

~~~sh
python3 tools/minecraft/benchmark_display.py --seconds 3 --repeat 3 \
  --backends gles-system zink-system --thread-sync 1 \
  --readback force-pbo async --queue-depth 3 \
  --output build/0728-benchmark.json
~~~

## 交付与边界

APK：artifacts/Winoid-0.7.28.apk。大小 233406203 字节。

SHA-256：5fdda46d4e7828e0bd37a91a7f97377afbbe3e78bfbe4d3a9e3881adde08ae11。

主要日志：build/0728-gradle.log、0728-browser-final.log、0728-browser-canvas.log、0728-display.log、0728-queue.log、0728-benchmark.log、0728-signing.log、0728-lint-final.log、0728-verification.log。微基准原始结果在 build/0728-benchmark.json，最终包校验在 build/0728-verification.json。

当前 adb devices 无已连接设备。未安装或操作用户手机，未执行真机 Minecraft、Wrapper / Turnip 性能、温控及 Android 多指手柄验收。显示计数仍为 TextureView 回调，未将渲染提交计数替代显示 FPS。
