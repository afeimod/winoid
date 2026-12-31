# Winoid 0.7.11 / Minecraft APE 1.0.3

本次交付 Winoid 0.7.11（com.winoid，版本代码 48）和 Minecraft Java 1.21.11 / Fabric APE 1.0.3。APK 沿用之前安装包的升级签名；APE 保持 winoid.minecraft 应用标识。先覆盖安装 APK，再直接安装新版 APE 更新，保留原有玩家目录、模组和存档。请勿先卸载旧应用或旧 APE，卸载会删除其数据。

## Linux ARM64 环境

APK 内置干净的 Ubuntu Base 24.04.5 ARM64 镜像，包含 Bash、apt、dpkg，提供独立用户目录和模块目录。镜像来自固定摘要的公开 Ubuntu Base，不包含构建机的用户目录、凭据或系统配置。首次准备需要解压，建议预留至少 4 GB 空闲空间供 Linux、游戏安装与缓存使用；另需存放下载的 APE。

声明 launcher.type=linux-arm64 的 APE 通过 PRoot 使用 Ubuntu 环境，连接 Android GLES、X11 与音频；其他 APE 沿用原有入口。Linux APE 的运行目录、参数、图形模式和资源摘要随包保存。原生程序具有 Winoid 的文件访问权限，仅安装可信来源的包。

Minecraft 共用 Linux 镜像中的 glibc 快速运行库、Mesa 与 Android GLES 服务。游戏通过显式加载器直接启动 ARM64 Java，避免为每次文件操作增加 PRoot 转译。APE 1.0.3 移除了与共享镜像完全相同的 44 个图形库，需配套 0.7.11；游戏资源、原有模组和初始存档仍在 APE 中。

“ARM64 运行环境”可准备环境、运行 Linux 自检与 GPU 绘制自检。终端提供 winoid-arm64 shell、run、native、fex、exe 入口。Wine、FEX 和 x86 根文件系统本体尚未随包提供，本版仅建立模块目录和启动接口。

另附 Linux-ARM64-自检-1.0.0.ape，它使用通用 Linux APE 启动器检查发行版、包管理器、共享 OpenGL 上下文和像素回读。它默认要求 Android GPU；如果设备不支持 OpenGL 3.3，日志会明确显示上下文失败，这不等同于 Linux 环境准备失败。

## 渲染与诊断

Minecraft 提供自动 GPU、Android GPU、GPU 兼容（实验）与 CPU 兼容模式。自动模式在首次输出画面前遇到特定 EGL_BAD_MATCH 错误时尝试一次实验性兼容模式，失败后回退 CPU，并在标题栏显示当前模式。手动 GPU 模式失败时直接报告。兼容模式只覆盖 Mesa 版本协商，不补齐驱动缺失扩展。

标题栏增加实时游戏输出 FPS。累计帧数不能当作每秒帧数；构建环境的软件 GLES 测试也不能代表手机的硬件加速速度。诊断会记录 Linux 镜像、图形目录、渲染环境、当前 FPS、当前与上次启动日志，并区分旧 JVM 崩溃文件。

完整测试结果、实际帧率、文件摘要和验证范围见随包测试报告。Android PRoot 全流程、X11 界面和 Adreno 原生硬件加速仍需真机验证；Wine 尚未安装。本次文件未上传或上架。
