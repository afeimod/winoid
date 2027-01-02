# Wine / Proton 前缀与 GPU 修复（0.7.41）

Wine 和 Proton 共用修复后的启动链，保留各自独立的前缀。

- Bionic 启动前将 Android Download、exagear 的宿主路径传给盘符脚本，分别创建
  dosdevices/d:、dosdevices/e:。已有前缀在下次启动时补齐，无需删除前缀。
- 映射脚本只替换链接本身；遇到同名真实目录会停止并保留内容。卸载 APE 使用
  LinuxRuntimeImage.deleteTree，不跟随目录软链接，D/E、Z:/ 和工具目录的目标不被删除。
- wineserver 启动前先创建前缀目录，消除首次启动时与 loader 创建目录的竞态。
  首次 wineboot 使用 -i，并检查内置 cmd 和 C:/windows 后才继续组件安装；
  不把尚未落盘的 system.reg 当作唯一就绪信号。修复旧 dosdevices 中缺失的 C:/Z:，
  失败时保留前缀，且不写配置完成标记。
- APK 的全局资源包含 Bionic 启动脚本；已有两个 Bionic APE 在启动时自动更新脚本。
- Bionic 和 glibc Wine 启动页均可独立选择 GPU 驱动和 OpenGL 传输（直连 / VirGL）。
  Android 系统 GLES 通过 VirGL 提供 Wine 桌面 OpenGL；直连系统驱动使用 Zink + 系统 Vulkan。
  GPU 驱动管理器增加 Android 原生驱动，无需导入文件即可选择；切换不会删除已装驱动。
- VirGL 的宿主可选系统 GLES、系统 Vulkan、自定义 Vulkan，以及已有 glibc Mesa 路径。
  系统 GLES/Vulkan 和自定义 Android 驱动的宿主无需 Ubuntu；选择 glibc Mesa 宿主时
  才准备共享 glibc 环境。Wine 本身仍使用其清单声明的 libc。
- DXVK / VKD3D 的 Vulkan ICD 继续独立设置，自动模式在 GPU 解析后生成对应配置。

APK 更新即可补齐盘符和启动脚本。Bionic VirGL 客户端需要重建 Mesa 与两个 Wine APE：
工作流 flavor=both，生成 11.0.0-bionic.3、10.0.0-bionic.3。构建工作目录的 Mesa
增加 gallium-drivers=virgl；校验器拒绝缺少 virpipe 的 Wine 运行库。旧运行库不能仅靠
更改清单版本取得 VirGL 功能。参考源码目录保持不变。

验证范围：脚本回归覆盖全新/残缺前缀、初始化失败、两种显示和两个 Wine flavor、
重复加载图形配置、D/E 映射及外部文件保留；JVM 测试使用实际不跟随链接的删除实现，
另覆盖 Z:/、断链、脚本升级及系统驱动切换；浏览器回归验证选项与启动清单传递。
本机为 ARM64，完整 Bionic Wine/Mesa 参考交叉构建仍需 x86_64 工作流。
这些测试不代表已在 Android 真机验证首次创建前缀及各 GPU 的实际呈现结果。
