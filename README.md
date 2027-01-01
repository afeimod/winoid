# winoid — Android 上的 Windows XP 风格桌面

Wine 可选模块的构建入口已修正为参考 LinBox 的 Bionic ARM64EC 配方，APK 0.7.38 增加直接启动路径。旧 Wine APE 仍是 glibc 产物，新 Bionic 运行时尚待 x86_64 构建机完成构建；详见 [Bionic 修正与验证范围](docs/WINE_BIONIC_2027-01-01.md)。

> 本项目是运行于 Android 的离线桌面体验，重现 Windows XP Luna 的视觉风格与常见桌面交互；**不是微软原版 Windows，也不是 Windows 虚拟机，不能运行 `.exe` 或 Win32 程序。** 部分系统能力由 Android 原生入口提供，具体范围见下文。

默认界面为简体中文，可从任务栏语言按钮切换 English。桌面采用经典 Bliss 云朵壁纸、XP 图标、开始菜单、任务栏、窗口控件与复古光标素材。

## APE 应用

**Winoid 0.7.33** 针对 0.7.32 在 Adreno 740 加载区块时仍然退出的问题，调整 Vulkan Wrapper 配合 Qualcomm 专有驱动时的着色器输入。软件测试已验证区块顶点属性、纹理、光照、雾和镂空材质。进世界仍需真机确认。见 [0.7.33 说明](docs/MINECRAFT_0.7.33.md)。

**Winoid 0.7.32** 修正 Qualcomm 专有驱动配合 Vulkan Wrapper 时 VirGL 生成的区块顶点输入类型。使用 Sodium 0.8.2 区块着色器和软件 Vulkan 复测，顶点输入类型校验错误从 18 次降至 0 次。Adreno 740 进世界仍需实机确认。见 [0.7.32 说明](docs/MINECRAFT_0.7.32.md)。

**Winoid 0.7.31** 为 Wrapper + Qualcomm 专有驱动试用 Zink 静态管线状态，覆盖动态 stride、深度/模板和拓扑；修复静态路径的拓扑缓存条件，增加与用户日志一致的四种顶点格式及状态切换绘制回归。0.7.30 的静态顶点格式没有解决真机进世界失败，本次仍需手机复测。见 [0.7.31 说明](docs/MINECRAFT_0.7.31.md)。

**Winoid 0.7.25** 修正 Minecraft 原生显示的表面重建：保留 GL 上下文和末帧图像，为 TextureView 的新消费者重建 EGL 窗口，交换失败可恢复。共用 GLFW 显示链增加 GPU 在途帧约束，避免离屏 pbuffer 无限提交未采集的游戏帧、拖慢后续回读。软件夹具复现和对比通过，悬浮球黑屏与自定义驱动的手机实测仍待完成。见 [0.7.25 说明](docs/MINECRAFT_0.7.25.md) 和 [GPU 性能排查](docs/GPU_PERFORMANCE.md)。

**Winoid 0.7.24** 恢复 Bionic VirGL 的共享上下文 fence 等待线程，使用 eventfd 通知替代服务端忙轮询；共享帧槽满时跳过无用回读，补充按采集次数计算的耗时和 Android 交换缓冲耗时。完整路径、测量方法与验证边界见 [GPU 性能排查](docs/GPU_PERFORMANCE.md)。真机帧率改善仍需目标设备复测。

开发者从 [APE 完整制作与打包教程](docs/APE.md) 开始，可直接制作 HTML、二进制 APE2、桌面插件和 Linux ARM64 应用。通用工具新增 manifest.blocks 流式打包；可执行 npm run ape:sdk 生成含四个入门示例的独立开发工具包，npm run ape:test 检查打包行为。

**Winoid 0.7.23** 修正 Minecraft 原生显示在纹理表面临时销毁后永久停止上传的问题，恢复时重用保留纹理。自定义 Vulkan 限定 adrenotools 与 hook 库的导出符号，修正 Android 命名空间函数与同名指针变量冲突；原 APK 的 Bionic 崩溃回归失败，修正版通过。用户设备上的完整游戏与驱动启动仍待复测。见 [0.7.23 说明](docs/MINECRAFT_0.7.23.md)。

**Winoid 0.7.22** 为 Minecraft GPU 预检明确请求 RGBA8 缓冲，修正系统 GLES 因 RGB565 颜色量化而被判绘制失败的问题。原生显示按屏幕刷新调度最新帧，显示 FPS 使用 TextureView 更新次数；自定义 Vulkan 增加崩溃指令、库映射和分步日志，其启动问题仍需真机定位。见 [0.7.22 说明](docs/MINECRAFT_0.7.22.md)。

**Winoid 0.7.21** 补齐默认 Android GPU 与 Bionic Zink 游戏端、服务端的 OpenGL 3.3 / GLSL 330 变量；自定义 Vulkan 驱动支持 ZIP、TZST、TAR.ZST 导入，并使用提供的 Turnip 包验证安装流程。保留着色器和像素回读自检，完整游戏启动仍需手机复测。兼容现有 Minecraft APE 1.0.3。见 [0.7.21 说明](docs/MINECRAFT_0.7.21.md)。

**Winoid 0.7.19** 修复显示传输与 ARM64 native 的 Mesa 加载：默认 PBO/fence 异步读回、共享帧槽与原生纹理显示，分开报告渲染和显示 FPS；新增 Bionic 系统 GLES / Vulkan、自定义 Vulkan 驱动 ZIP 导入和 libadrenotools 接入。Minecraft 提供“Android GPU（系统 GLES）”选项，游戏侧配套设置 OpenGL 3.3 / GLSL 330 覆盖变量；共享显示路径已去掉整帧中间拷贝。兼容现有 Minecraft APE 1.0.3。调用链和验证边界见 [0.7.19 说明](docs/MINECRAFT_0.7.19.md)。

**Winoid 0.7.18** 按提供的 minecraft/mesa、sm 和 sm1 接入 Linux ARM64 Mesa 24.3.4：默认直接 KGSL，可选择 Zink + Turnip；GPU 路径移除 virpipe/VTEST。兼容模式配套设置 GL 3.3 / GLSL 330，自动模式只在 KGSL 与 Zink 间切换。说明与验证边界见 [0.7.18 说明](docs/MINECRAFT_0.7.18.md)。

**Winoid 0.7.17** 修正 0.7.16 把 Android GPU 强制绑定到 Zink 的问题：默认由独立 Bionic 进程调用系统 EGL/GLES，Zink + 系统 Vulkan 独立可选，自检也可分别选择后端。新增实际驱动库、Vulkan 设备和 KGSL 节点诊断；未打包 Turnip 或自定义驱动加载。见 [0.7.17 说明](docs/MINECRAFT_0.7.17.md)。

**Winoid 0.7.14** 修复用户日志确认的 Ubuntu 解压硬链接被拒绝问题：系统拒绝或不支持硬链接时，复制源文件并保留执行权限。覆盖安装后重新准备即可，APE 与存档继续沿用。见 [0.7.14 说明](docs/MINECRAFT_0.7.14.md)。

**Winoid 0.7.13** 在打开应用时后台准备 Linux ARM64，Minecraft 启动前等待并显示解压进度。植物大战僵尸恢复独立的小型运行库，不依赖 Ubuntu 准备完成。Minecraft 启动卡片与标题栏提供明确的显示设置入口，两款游戏保留实际启动错误。覆盖安装即可，APE 与存档继续沿用。范围与验证边界见 [0.7.13 说明](docs/MINECRAFT_0.7.13.md)。

**Winoid 0.7.12** 修复 Linux 首次解压缺少 Android zstd JNI 库的问题，主应用与 X11 模块统一使用 Android AAR；ARM64 面板增加原生 X11 显示入口和实际连接状态，共用 Android 显示套接字。继续配套 Minecraft APE 1.0.3，覆盖安装 APK 即可，无需重装 APE。修复与验证范围见 [0.7.12 说明](docs/MINECRAFT_0.7.12.md)；共享 Ubuntu、Mesa 与游戏运行方式见 [0.7.11 说明](docs/MINECRAFT_0.7.11.md)。Wine/FEX 本体未内置，硬件加速仍需真机验证。

**Winoid 0.7.1** 更新了植物大战僵尸 ARM64 运行库，兼容原 1.0.0 APE，增加画面传输备用通道和退出诊断。悬浮球和手柄使用窗口实际像素定位，避免启动缩放造成偏移。

**Winoid 0.7** 新增下载线路选择，支持 GitHub 直连、API、CDN 和两条代理，选择会保留。悬浮球每次进入前台回到右上角，菜单适配 XP 和 Win12 浅色、深色及减少动效设置。

植物大战僵尸 1.1.0 配套 Winoid 0.7.3，支持 Android 原生 GLES GPU、CPU 兼容和 1–3 倍速，兼容已安装的 1.0.0 游戏与存档。0.7.3 修复加载层遮挡导致的 GPU 启动等待，游戏控制移至标题栏。常规 APK 可本地安装完整 APE，离线 APK 可直接在商店的游戏分类安装。用 ./gradlew -PbundlePvz=true :app:assembleRelease 构建离线版。完整流程见 [制作和上架手册](docs/APE.md)。

双击桌面的 **APE 应用商店**，或在资源管理器中打开 `.ape` 安装包。商店已取消安装包的固定大小上限。Android 版可用“链接下载”在内置 LinBrowser 中打开网盘分享页，或直接下载完整包，再到“已下载”中安装。确认安装后，应用会出现在桌面和开始菜单。商店从本仓库 `main` 分支的 [apeshop/index.json](apeshop/index.json) 读取分类目录。常规版离线目录内置桌面时钟和 HTML 浏览器，浏览器 1.3.0 首页使用根目录的 `五子棋.html`。仙剑奇侠传 1.3.0 可从在线目录的“游戏”分类或完整本地包安装，含六段动画和五个原存档。默认拉伸填满窗口，点右上角“按键设置”可调整或隐藏八向摇杆和按键。APE 应用支持桌面悬浮球的虚拟手柄与键盘，仙剑支持 WASD 或方向键移动、J 或 Enter 确定、K 或 Esc 返回。常规版不打入大型游戏数据。

HTML 浏览器支持适应窗口、双指缩放和全屏。XP 和 Win12 的任务栏会在窗口最大化、全屏或移至底部遮挡任务栏时自动隐藏。自制游戏或软件请看 [APE 打包说明](docs/APE.md)，将包或含网盘分享页、下载直链的 .link.json 放进分类文件夹后执行 `npm run ape:index` 即可更新目录。

## 预览

| Bliss 桌面 | XP 开始菜单 | 多窗口与系统设置 |
|---|---|---|
| ![简体中文桌面](docs/screenshots/desktop-zh.png) | ![XP 开始菜单](docs/screenshots/start-menu-zh.png) | ![桌面窗口](docs/screenshots/windows-zh.png) |

| 原版扫雷贴图 | 原始牌面纸牌重制 | 太空军校生球台重制 |
|---|---|---|
| ![扫雷](docs/screenshots/games-minesweeper.png) | ![纸牌](docs/screenshots/games-solitaire.png) | ![弹球](docs/screenshots/games-pinball.png) |

[六款游戏目录预览](docs/screenshots/games-catalog.png)

## 已实现功能

- **开机画面**随已应用的主题切换。XP 保留原有的旗帜、字标、进度动画和启动音，详见 [XP 开机资源记录](docs/XP_BOOT_ASSETS.md)。Windows 12 使用本项目制作的 3.6 秒静音动画，点击可跳过。安卓冷启动视频由桌面重启动画生成，安装 Playwright Chromium 和 FFmpeg 后可运行 `node tools/generate-win12-boot.mjs` 重新生成。
- **桌面与窗口**：XP 风格 Bliss 壁纸和图标、开始菜单、所有程序菜单、快速启动、系统托盘时钟/日历、虚拟音量与语言菜单；多窗口置顶、切换、最小化、最大化/还原、拖动、缩放、层叠和任务栏切换。打开桌面快捷方式时有图标启动反馈；应用启动期间显示鼠标忙碌转圈，覆盖桌面虚拟光标及浏览器/音乐的原生覆盖光标。
- **鼠标与触控**：桌面框选、图标拖放、右键上下文菜单；默认直接触摸使用双指轻点打开右键菜单，单指长按不触发右键。可切换直接触控和触控板模式；触控板模式以桌面唯一指针状态机支持轻点/双击、双指轻点右键、双指滚动、按住至少 600 毫秒后移动拖动，快速第二次触点移动不会直接进入拖动，静止长按不发送鼠标按下或激活按钮；弹球球台和发射控制区域是明确例外，按住立即进入持续按压，让挡板保持动作，松开或取消即释放；标题栏和八方向边框长按后移动即可拖动、松手结束。蓝色外边框也能启动缩放；窗口右键“改变大小”直接固定右下角跟随指针，单击/触控板抬手确认、Esc/右键取消，不显示尺寸输入框。每次拖动固定输入通道和手势标识；原生触点结束时兜底释放，并拒绝结束后迟到的按下。收尾记录实际 DOM 指针编号与捕获目标，漏掉原生 UP 时仍结束桌面拖动；浏览器内容区不再吞掉不属于自己的松开事件。桌面控件在系统支持并通过检测时使用完整的原生鼠标按钮事件；不支持时回退到桌面事件以保留点击和拖动。所有桌面滚动区域有可拖动、可点轨道的滚动条。浏览器内容区的真实触点也交给同一桌面逻辑，悬浮球与控制面板共用持久设置；边缘图像按实际像素方向校正，原生覆盖区仅镜像桌面指针。所有模式均不再把单指或鼠标按住转换成右键；窗口边缘和标题栏拖动使用对应 XP 功能光标。
- **内置应用**：资源管理器和本地虚拟文件系统、记事本、计算器、画图、扫雷、控制面板/显示设置、运行、命令提示符、搜索、帮助/关于、XP 风格本地网页门户和 XP 风格专用视频播放器。扫雷默认最大化铺满桌面，可手动还原、拖动缩放，棋盘随窗口可用空间缩放并保持正方格；高级难度在小窗口中可滚动访问全部格子。Android 上输入 HTTP(S) 地址后，网页显示在 XP 桌面 LinBrowser 窗口的内容区域内，支持多标签、前进/后退、书签和历史；网页使用受限 Android WebView，不提供 IE/Trident/ActiveX 兼容性。
- **经典游戏**：开始菜单 → 所有程序 → 游戏，包含扫雷、纸牌、空当接龙、红心大战、蜘蛛纸牌和三维弹球。扫雷使用原版格子、数字与表情贴图，支持难度、自定义雷区、问号、展开周围、计时与最佳纪录。纸牌支持抽一/三张、拖牌、撤销和归位；空当接龙使用原版 1–32000 号发牌算法；蜘蛛支持 1/2/4 花色及整组归位；红心大战支持换牌、跟花色、三位 AI、射月和百点结算。弹球使用原始 DAT 球台、美术、音效与地面碰撞数据，提供三球、双挡板、蓄力、得分及暂停；多层坡道、原版完整任务/军衔和精确原版计分尚未复刻。二进制提取、反汇编证据和实现范围见[游戏分析记录](docs/SYSGAME_ANALYSIS.md)。
- **本地文件**：文件夹、文本及图像保存在应用沙盒中的虚拟 C: 盘；支持复制、剪切、粘贴、拖放、重命名、回收站还原、桌面文件选择窗导入与保存导出。Android 安装版本的 **D:** 可在授予“所有文件访问”后直接管理手机共享存储，提供目录浏览、打开、新建文件夹、复制/剪切/粘贴、重命名与确认删除；未授权可明确选择应用文件夹；图片浏览器提供共享存储授权入口。常见音频、视频、图片和文本按格式优先交给桌面内应用，无法识别的格式显示桌面打开方式。Android/data、Android/obb 和其他应用私有目录仍受系统限制。C: 文件列表显示本地照片与视频缩略图；D: 目录支持原生照片缩略图、视频画面、有内嵌封面的音频和 PDF 首页。可见项目按需加载，缓存有容量限制；无法解码时保留文件图标，双击仍打开原文件。清除应用数据会移除此虚拟文件系统。
- **参考浏览器**：将 AnwindWeb 参考快照的 Compose 浏览器嵌入 XP LinBrowser 窗口内容槽，沿用原项目的 LinBrowser 名称及原始启动图标，保留多标签、导航、主页、UA、书签/历史、下载、文件选择、资源发现、手机输入法和手柄等模块；后退、前进固定在地址栏左侧，按当前标签真实历史启用/禁用；窄窗口将地址输入框换到第二行，标签栏统一置于窗口顶部。设置齿轮在 LinBrowser 窗口内部打开五类 Internet 选项：常规、内容、隐私与安全、兼容与 3D、工具，支持确定/取消/应用与草稿保留。主页、搜索引擎、UA/浏览模式、JavaScript、图片、DOM 存储、弹窗、媒体自动播放、文字缩放/编码、Cookie/第三方 Cookie、历史、混合内容及相机/麦克风/定位请求均接入实际偏好和浏览器行为。提供独立选择的历史/缓存/Cookie/网站存储清理，并保留 XP 桌面存储。工具页收纳标签、书签、历史、会话内下载任务、Flash、背景与资源工具。网页右键按页面、链接、图片、文字/编辑器及音视频提供导航、打开/另存、复制/剪切/粘贴、查找、源码和媒体控制；在可读取范围内尊重站点右键接管，跨来源 iframe 按平台命中信息降级。网页有相应方向溢出时，鼠标靠近右侧/下侧才显示对应 XP 滚动条，支持滑块拖动、轨道翻页和箭头步进。原生工具栏、设置和弹窗使用浏览器自身主题，外观设置保留经典/XP/Windows 7/10/11、深浅模式与强调色的独立选择；滚动条颜色同步自身主题，不修改桌面。菜单、弹窗与视频 custom view 仍随 XP 外层窗口裁剪。Ruffle 0.4.1 的官方运行资源已纳入，保留网页及本地 SWF 播放入口，并附带上游许可与来源记录。源码纳入不等于所有能力已通过真机验收，具体记录见 [移植记录](docs/XP_FEATURE_AUDIT.md)。
- **音乐与媒体**：将 `/root/AnWindMusic-main` 的 AnWind Music 1.4.3 音乐源码嵌入同一 Activity 的 XP 窗口，保留本地音频库、搜索源、播放队列、歌词、收藏/歌单、设置和下载。播放器内部恢复自身 Material 与自适应主题，保留各设置分区、原生滑动条和参数持久化；XP 样式用于外层桌面窗口。桌面歌词可在音乐设置开启，支持字号、当前行颜色、非当前歌词颜色和背景不透明度。双行模式固定成对显示：先高亮左上行，再在原位置高亮右下行，两行播完后切换下一对；多行模式按设置显示最多 15 行。当前行高亮并可启用桌面 KTV 进度，非高亮歌词及 KTV 未填充部分均使用所选颜色；桌面歌词不显示“播放中”等状态文案。拖动按实际桌面缩放换算并记忆位置，拖动期间使用合成变换，可拖到屏幕最底部并覆盖桌面任务栏。音乐设置中开启“锁定桌面歌词（点击穿透）”后，歌词保留显示，点击交给下方窗口；关闭该设置可重新拖动。最小化播放器后继续显示，关闭播放器时清理。桌面新增 AnWind 音乐入口，桌面、程序菜单和窗口使用原项目未经重编码的启动图标。音乐原生输入允许所属拖动在窗口外抬起，使用有效的 Android 指针编号，并在失焦、隐藏或布局失效时取消按压。音乐只在桌面内播放，不创建 Android 状态栏通知；点 X 停止并释放播放器，最小化保留当前播放。图片直接浏览授权存储；专用视频播放器在 Android 安装版使用 Android 平台 MediaPlayer、TextureView 和原生文件描述符播放视频，支持多选播放列表、播放/暂停/停止、定位、上下项、循环/随机/续播、A-B 循环、睡眠定时、外挂字幕（以当前控制器支持为准）、比例/亮度/音量/速度、全屏和后台音频选项；不把授权存储中的视频转成 WebView base64。最小化或切到后台时按设置暂停视频或尝试保留音频，解码失败显示实际错误；可播放格式取决于 Android 版本、设备厂商 codec、文件容器和内部编码、DRM 与文件完整性，不能承诺所有格式。MX Player Pro 2.12.6 只作为功能参考，没有移植其实现或资源。具体范围、未实现项及验证边界见 [视频播放器说明](docs/VIDEO_PLAYER.md) 和 [MX 功能参考](docs/MX_PLAYER_FUNCTIONAL_REFERENCE.md)。显示属性支持选择图片或静音循环视频背景，并保存私有副本。在线音源可用性、编解码和设备播放生命周期仍需真机验收，详见 [音乐移植记录](docs/ANWIND_MUSIC_PORT.md)。
- **Android 系统入口与网络边界**：XP 桌面的主 WebView 仅加载 APK 内资源并阻断网络。同一 Activity 内的 ComposeView 与远程 WebView 提供浏览器，远程网页没有桌面 JS bridge 或 SAF 文档树接口。摄像头/麦克风/定位须经 HTTPS 网站来源提示及 Android 权限授权，网页上传经 XP 桌面文件选择窗进行。
- **全桌面输入**：常驻悬浮球与手柄独立于浏览器窗口；键盘入口显式调用手机输入法，聚焦输入框不自动弹出，不渲染自制虚拟键盘；输入路由到当前桌面或前台浏览器，隐藏/关闭浏览器不移除输入层。透明输入层仅命中实际控件区域。悬浮球菜单按实际可用宽高分栏，以真实测量高度定位并限制在屏内；菜单外层与按钮间隙透明，移除整块灰色底板、外框及阴影；圆形按钮和短标签各有独立不透明底色，确保在网页或壁纸上清晰；横屏浏览器菜单的两栏独立滚动，以留白分隔、不画竖线；动作使用圆形图标按钮和单行短标签，按压时轻微缩放，避免按钮向下拉长，完整名称和开关状态保留在无障碍描述中。
- **虚拟手柄布局**：经典与简单预设默认只包含按键、摇杆或十字键，鼠标触控板由用户手动添加；删除触控板、删除最后一个元素或清空整个布局后，重新显示和重启均保留保存结果。编辑后立即关闭设置也会完成已经提交的配置写入；手动保存的触控板和自定义布局继续保留。
- **系统游戏模式识别**：应用默认声明为 Android 游戏类别，并提供旧版游戏标记，供系统游戏模式或厂商游戏空间识别。具体是否自动加入、是否启用游戏加速由设备系统决定。
- **显示与方向**：显示属性提供 75%–150% 全局 UI 缩放和独立的 85%–140% 字体缩放，保存后同步桌面窗口、控件、浏览器、音乐及全局手柄界面；可选择自动横屏、反向横屏、竖屏或跟随设备方向。相机根据传感器和当前显示方向分别处理取景与 JPEG 方向，180° 翻转也会更新取景变换。浏览器主页采用紧凑字号和控件；默认站点、自定义站点与添加按钮根据窗口实际可用宽度自动换行，窄窗和矮窗仍可纵向滚动访问全部快捷方式。远程网页保留各自网页及标签缩放。
- **设置**：新增 XP 分类/经典控制面板和 28 个目录项，包含鼠标、键盘、任务栏/开始菜单、用户显示、文件夹选项、日期时间、音量、辅助显示与屏保等属性页。语言、字体、鼠标等下拉选项，以及颜色、日期和时间选择器统一在 XP 桌面内显示；控制面板提供真实权限状态、单项申请及拒绝后的设置恢复入口。逐项行为和平台边界见 [XP 功能矩阵](docs/XP_FEATURE_MATRIX.md)。
- **首次启动授权**：首次进入桌面时集中显示相机、麦克风、音频资料库、定位、通讯录和日历的 Android 授权选择，然后打开共享存储授权页；Android 8–10 使用读写存储授权，Android 11 及以上使用“所有文件访问”。电话、短信、来电通知和默认拨号器角色在使用对应功能时申请。首次流程仅自动执行一次，拒绝后不会每次启动重复弹出，可在控制面板“权限管理”中重试。网页仍需独立获得站点来源授权，详见[权限申请策略](docs/PERMISSIONS.md)。
- **手机系统软件**：电话、短信、地址簿、日历和录音机在 XP 窗口内工作：访问真实联系人与日历并支持增删改，读取短信会话并在确认后发送、显示实际发送/送达状态；默认拨号器角色授权后通过 Telecom 拨出和控制实际通话；MediaRecorder/MediaPlayer 内部录音和播放；Camera2 取景、拍摄、前后镜和照片回看嵌入同一 Activity 的相机窗口。权限或设备能力不足会显示实际状态。邮件仍使用系统邮件界面。

LinBrowser 图标打开同一 XP 窗口内嵌的参考浏览器，网页使用 Android WebView，不模拟旧版 IE、Trident 或 ActiveX。纯 Web 预览无法承载 Android Compose 浏览器，会把 HTTPS 地址交给外部浏览器。Windows 网络共享、打印、真实系统音量/电源管理、Windows 登录账户及 Win32/EXE 兼容性均未模拟。参考源码来源、未打包资源和验证边界见 [浏览器移植记录](docs/XP_FEATURE_AUDIT.md)。

## 获取和运行

### 在 Android Studio 构建

要求 Android SDK Platform 36、Android Build Tools 35.0.0、JDK 17 及可用的 Android System WebView。打开仓库根目录并构建 `:app:assembleDebug`。

### 命令行构建

```bash
./gradlew :app:assembleDebug
```

Debug APK：`app/build/outputs/apk/debug/app-debug.apk`。Release 任务默认生成**未签名** APK；请使用自己的密钥签名后再安装或分发。项目不包含签名私钥。

### 重压 Linux 运行环境

普通 Gradle 构建直接打包现有的 `.tar.zst` 文件。要单独重压 `app/src/main/assets/linux-arm64/` 中的 Ubuntu 和图形库，可用 Python 3.11+ 和 zstd 执行 `python3 tools/runtime/pack-linux.py --recompress`。脚本使用 Zstd 22 级压缩，保留 4 MiB 解压窗口，核对解压后的 tar 内容后更新 `runtime.json` 中的大小和 SHA-256，保持镜像 ID 不变。完整重建镜像也使用相同的压缩参数。

### GitHub Actions

`.github/workflows/android.yml` 只有 `workflow_dispatch` 手动入口，可在 Actions 页面选择 `debug` 或 `release`。没有 push、pull request 或 schedule 自动构建触发器。工作流构建 APK、运行 Android Lint 并上传短期构建产物。

`.github/workflows/wine.yml` 手动构建 Wine 11 / Proton 10 Bionic ARM64EC，默认输出可安装的 APE 和运行库归档；可选择同时构建两套。另有 `mesa-bionic.yml`、`box64-bionic.yml` 构建独立 Bionic 组件。入口、产物和安装测试步骤见 [Bionic Actions 使用说明](docs/BIONIC_ACTIONS.md)。

窗口菜单中的「Wine 全局配置」为全部 Wine / Proton APE 共用，位于最小化等窗口操作上方。APK 打包 opt/ 中的语言、性能、DXVK / WineD3D、VKD3D、FEXCore / WowBox64 和中文字体配置；停止 Wine 后保存，下次启动生效。详见 [全局配置说明](tools/wine-global/README.md)。
配套测试 APK 和 Proton 10 ARM64EC APE 的安装步骤见 [2027-01-01 使用说明](docs/WINE_GLOBAL_2027-01-01.md)。

### 本地 Web 预览与测试

要求 Node.js 20+。

```bash
npm ci
npm run preview
# 浏览器打开 http://127.0.0.1:4173

npm run check
npm test
```

Playwright 回归测试覆盖桌面及菜单资源、鼠标标题栏拖动与八方向缩放、任务切换、文件保存与回收站、中英切换、键盘计算器、运行/CMD、窄屏布局、六款游戏入口与规则、原版空当接龙编号发牌、扫雷窗口缩放/最大化及难度切换、弹球双指挡板/取消/生命周期、旧桌面存储迁移、触控板拖动、默认直接触摸的双指右键及取消、原生浏览器桥的输入取消、系统菜单直接右下角缩放/取消及双指捕获回收、多 UI 缩放下边框拖动、XP 属性页持久设置、全局虚拟输入、Android 通信/相机和可写存储协议等。测试截图位于 `docs/screenshots/`；Android WebView、系统输入法与实体外设仍需设备实测。

## 技术说明

- Android 主体使用 Kotlin `WebView` 和 `WebViewAssetLoader`；桌面 WebView 只加载 APK 本地资源并阻断网络请求。
- 同一 Activity 的 XP LinBrowser 窗口内容槽显示参考 Compose 浏览器及其 WebView；菜单和弹窗保留在该槽内。远程网页没有桌面 JavaScript bridge 或 SAF 文档树接口；网页文件上传使用 XP 桌面文件选择窗，摄像头/麦克风/定位须经站点提示及 Android 权限授权；Internet 选项可进一步关闭对应请求。默认禁止混合内容与第三方 Cookie，用户可在隐私与安全页调整。
- 桌面层使用本地 HTML/CSS/JavaScript；应用状态与虚拟文件系统使用 WebView 本地存储。
- 内部源码目录及 namespace 统一为 `com.winoid.desktop`，桌面桥为 `WinoidNative`，项目名为 `winoid`；工作区根路径保持 `/root/windroid`。覆盖更新时，启动前兼容脚本将旧前缀桌面设置和虚拟 C: 盘复制到新前缀，不覆盖已有新值，并保留旧数据备份。Android applicationId 继续使用 `com.winoid`，原生偏好名称保持兼容。
- 桌面 JS ↔ Android bridge 只接受有界、明确列出的请求，包括浏览窗口的几何/导航/输入、用户选择的 SAF 文档操作、设备信息和列出的 Android 系统入口；不接受任意 Intent 或文件路径。
- 桌面默认横屏，支持显式切换方向；在适配视口的基础上应用用户选择的 UI 缩放，字体可独立调节。原生 Compose 窗口按桌面物理/逻辑宽度换算密度；缩放不等同于每款 Android 设备的逐像素 Windows 2001/XP 原生渲染。
- 源码版本配置为 winoid 0.3（versionCode 33，applicationId `com.winoid`，minSdk 26）。Android 应用窗口保持独立显示的画面比例，拖动缩放、最大化和旋转均按比例适配；返回、旋转、重试和键盘等操作集中在最小化按钮旁的菜单，移除内部工具栏和 Display 状态条。触控 MOVE 合并保留抬手、取消和按键顺序，旋转使用输入屏障；键盘出现时仅调整本 Activity 的 IME/导航栏避让，不修改手机全局显示大小或密度。配对成功或重新打开已配对但未连接的无线调试窗口时，自动发现连接端口并重连。保留 ZIP/7z 创建与 ZIP/RAR4/7z 解压、PE 内嵌 EXE/DLL 图标读取、Canvas 图片编辑、Android 11+ TLS 无线 ADB 配对控制台和桌面快捷方式管理。RAR5、分卷及加密归档不支持；无线调试需要用户在 Android 设置中开启并配对。本机 Android 应用窗口对照 OpalDesk 源码实现，使用 shell 窗口服务、每应用独立 VirtualDisplay 和原生 TextureView；默认应用画布保持 720×1280、240 dpi，窗口缩放只改变画面呈现，显式旋转才互换该虚拟显示的长短边。详见 [手机应用窗口架构与设备验收](docs/ANDROID_APP_WINDOWS.md)。桌面歌词拖动时以独立的轻量位移消息同步原生歌词绘制层。Debug APK 使用 Android Debug 签名；Release APK 默认未签名。最新自动化验证、APK 构建与真机验证边界见 [最新 APK 验证记录](docs/LATEST_APK_VALIDATION.md)。与 1.0.16 及更早的旧包 `com.windroid.desktop` 独立安装，不自动继承旧包私有文件、C: 设置、网页数据或权限。

## 资源版权与来源

Bliss 壁纸、Windows 图标/标志、头像、光标和启动音等素材仍归微软或相应权利人所有。它们来自可公开访问的资源库；本次新增的应用图标来自用户上传图片，游戏美术与音效来自用户提供的原始文件，提取依据见[游戏分析记录](docs/SYSGAME_ANALYSIS.md)。这些来源**并不表示已获得微软再分发授权，也不因上游仓库采用 MIT/GPL/Apache 而自动开源**。商用或再分发前请自行取得适当许可。每项资源的来源 URL、版本、哈希、处理方式和已核实许可边界记录于 [`docs/ASSETS.md`](docs/ASSETS.md) 与 [`sources.json`](app/src/main/assets/www/assets/sources.json)。

XP.css 的 MIT 许可和其配套字体许可分别记录于资源目录。受限的 XP 控件样式选择器、使用范围和许可副本均已随项目提供。

## English

winoid is a bilingual Android desktop experience inspired by Windows XP Luna. It includes a Bliss wallpaper, desktop icons, Start menu, taskbar, resizable windows, mouse/touch interactions, local apps, and a persistent virtual file system. The reference AnwindWeb Compose browser is embedded as LinBrowser with its original launcher icon inside an XP-style window in the same Activity, including its browser, storage, download and input modules. Android device validation is still required. Official Ruffle 0.4.1 runtime assets are bundled with upstream licenses and provenance records for webpage and local SWF playback; compatibility depends on Ruffle and the device WebView. The browser uses Android System WebView and does not provide Internet Explorer, Trident or ActiveX compatibility.

It is **not** Microsoft Windows or a virtual machine and does not run Windows executables. Android integration uses documented system entry points, explicit all-files access for shared storage, an app-folder fallback and user-selected documents. See the Chinese sections above for setup, build, features, and asset licensing details.
