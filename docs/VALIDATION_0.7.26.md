# Winoid 0.7.26 验证记录

日期：2026-12-30。包名 com.winoid，版本代码 63。

- Release 构建、306 项 JVM 测试、Lint 和 Android instrumentation 代码编译通过。JVM 无失败或跳过；包括四个本地 Wrapper 包及原有 Turnip 包的真实导入、选择和恢复。Lint 无 Error / Fatal，保留原有 288 项 Warning、34 项 Hint。
- Minecraft、ARM64 和 Linux 面板浏览器回归 46 项通过，1 项可选完整 APE 安装测试跳过。新增用例验证 Wrapper 管理入口、调用链提示、选中后保存 zink-custom 并用于实际启动请求。JavaScript、项目资源检查和 git diff --check 通过。
- Vulkan 分发夹具的 15 个用例通过：系统路径不加载私有 hook、普通自定义驱动、ICD 专有入口、接口协商失败、加载失败、无效 loader、缺少选择，以及 Zink 不通过 GIPA 请求 GDPA 时的设备函数绑定。
- 四个用户提供的真实 Wrapper 库均通过生产 Bionic 分发库加载、ICD interface 5 协商、vkCreateInstance 和 vkEnumerateInstanceExtensionProperties 的函数地址解析。没有调用 vkCreateInstance，也没有创建 Vulkan 设备或测试游戏绘制。
- 真实加载测试使用实际 Wrapper、Bionic、libnativewindow 和打包依赖；只用未调用的 libandroid 占位库隔离构建环境缺少完整 linkerconfig 的平台 UI 依赖。结果不能外推为目标手机上的驱动、GPU、显示或 Wine WSI 已通过。
- 原有 VirGL → Bionic OSMesa/Zink 的 GL 3.3 / GLSL 330 绘制回归通过，使用软件 Vulkan 夹具。Bionic 崩溃日志、adrenotools 符号边界及 GPU 服务环境回归通过。本次没有重跑完整 Minecraft 世界。
- 最终 APK 中 Wrapper 新类、activeCustomDriver 和缺库诊断字段存在；17 个共享依赖的摘要全部匹配，ELF LOAD 对齐至少 16 KiB。Wrapper 资产、许可和原生库与构建输出逐字节一致。Android zstd JNI 打包校验通过。
- APK 实际 Manifest 为 0.7.26 / 63，ZIP 对齐、v2/v3 签名通过，与 0.7.25 使用相同升级证书。

## 真实包主库

| 用户提供的包 | 主库字节数 | SHA-256 |
|---|---:|---|
| wrapper.tzst | 27317184 | 18f69d95c14b09615b3eba1cf7b2670fdb4fdcfaaf133a3da933853bb19b1207 |
| wrapper-v2.tzst | 18454184 | 06d4b9457d633b5f9eb1e10c90e14ddbe9bf727cc3f24a42e1ac4d1a3726f99b |
| wrapper-original.tzst | 19148032 | 4a278617c5286c7cda892212886f8568a9b24e543351864e9fb1474adb7cc959 |
| libvulkan_wrapper.tzst | 18454184 | 06d4b9457d633b5f9eb1e10c90e14ddbe9bf727cc3f24a42e1ac4d1a3726f99b |

wrapper-v2 与平铺包的主库相同。四个包均保留为独立安装项，运行中的旧选择不会被新安装删除。

APK 字节数：227970657。

APK SHA-256：894c373caf9f8272f6fe2f309b6b9792910407cd454c67e48c909fbf3f3946bf。

主要日志：build/0726-gradle.log、0726-driver-jvm.log、0726-browser.log、0726-dispatch.log、0726-wrapper-load.log、0726-zink-regression.log、0726-symbols.log、0726-server.log、0726-bionic-crash.log、0726-verification.log。

真实库加载结果：build/0726-wrapper-results.json。交付目录：artifacts/0.7.26。

目标手机上的 Wrapper 设备创建、GL 3.3 预检、完整游戏画面、FPS、悬浮球显示恢复、温控，以及未来 Wine 的 loader / X11 WSI / DXVK / VKD3D 仍需实测。本版不将软件夹具或库加载结果当作硬件兼容性、性能结果。
