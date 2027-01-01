# Wine / Proton Bionic ARM64EC

Android 构建入口现已固定使用用户提供的 LinBox Bionic 配方：
third_party/linbox-bionic/projects/hangover-wine/build.sh。
Unix 侧使用 Android NDK 编译为 aarch64 Bionic，Windows 侧为 ARM64EC/aarch64/i386。

    bash tools/wine-arm64ec/build-runtime.sh arm64ec
    WINE_SKIP_RUNTIME_BUILD=1 bash tools/wine-arm64ec/build.sh

Proton 在命令前设置 WINE_FLAVOR=proton10。参考工具链使用 Linux x86_64 主机，
先安装参考 host-deps.sh 所需工具并准备 /data/data/com.winoid 的可写构建前缀。
运行时归档在 build/wine-dist，APE 在 build/wine-bionic/<flavor>。
APE 打包默认使用 Wine 自带 explorer.exe；根目录有用户提供的 wfm.exe 时优先使用，
DX9 示例目录存在时一并打包。GitHub Actions 的完整使用步骤见
../../docs/BIONIC_ACTIONS.md。

构建校验 Android ELF 解释器、动态依赖闭包、ARM64X CHPE、i386 模块、FEX PE、
音频模块与中文翻译（aarch64/i386 的 shell32.dll、winecfg.exe 内嵌 zh_CN
资源；po/*.mo 仅是构建输入，不要求运行时安装独立 wine.mo）。
旧的 Ubuntu glibc Wine 安装树不能作为此入口的输入。

配套 APK 0.7.38 直接执行显式声明 libc=bionic 的 X11 APE，安装参考 Bionic
依赖目录，不依赖 Ubuntu/PRoot。运行库以摘要验证，前缀与旧 glibc 包分开保存。
更新 APK 不会把已安装的 glibc Wine 自动转换为 Bionic。

本次 ARM64 开发主机尚未完成参考 x86_64 工具链上的完整 Wine 构建，旧 APE
仍为 glibc 产物。架构校验、APK 编译和模拟桥测试不能代表手机游戏已验证。
完整说明及限制见 ../../docs/WINE_BIONIC_2027-01-01.md。
