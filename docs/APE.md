# Winoid 0.7.3 · APE 制作、安装与上架手册

## 0.7.3 快速安装

两款 APK 的包名都是 com.winoid，版本号都是 0.7.3，版本代码 40。选装其中一款即可。沿用旧版的签名才能覆盖安装。签名不一致时，先保留原应用和存档，避免直接卸载。

| 文件 | 用法 |
|---|---|
| Winoid-0.7.3-PVZ-Offline.apk | 打开 APE 应用商店 → 游戏 → 植物大战僵尸 → 安装。商店从 APK 中读取六个分卷。可断网使用。 |
| Winoid-0.7.3.apk | 常规版。打开商店 → 本地安装，选择下面的完整包。在线目录发布后也可下载。 |
| 植物大战僵尸-1.1.0.ape | 完整的 APE2 文件，可本地安装或上传网盘。请勿用同名的仓库首卷代替。 |
| 植物大战僵尸上架模板.link.json | 已填写完整文件的大小和 SHA-256。替换示例地址和提取码后用于外链上架。 |

从原签名 0.7、0.7.1 或 0.7.2 覆盖更新后，可直接启动已安装的植物大战僵尸 1.0.0 或 1.1.0。此修复只需更新 APK，APE 和玩家存档继续使用。请勿卸载游戏或清除应用数据。

首次打开植物大战僵尸时建议保留至少 1.5 GB 可用空间。等待校验、解压和游戏自身加载完成，点击开始。新建玩家时可点标题栏键盘图标输入英文或数字，点“输入”，再点游戏内“确认”。也可用悬浮球键盘。标题栏 ⛶ 切换全屏，默认画面拉伸。点种子包后再点草地种植。建议通过游戏菜单正常返回后再关闭窗口。

游戏工具栏默认选择“自动 GPU”，通过 Android 原生 EGL/GLES2 与 TextureView 显示，失败时自动重启为 CPU 兼容模式。也可手动选择 Android GPU 或 CPU；切换渲染方式会重新启动游戏。速度可实时选择 1×、1.5×、2×、3×，性能提示开关在下次启动生效，是否支持取决于 Android 系统。状态栏显示实际渲染模式、帧率和倍速；GPU 驱动和性能提示状态可查看提示文字。原生 GPU 路径及实际提升幅度仍需目标手机验证。

0.7.3 预先创建独立的 SurfaceTexture 和 Surface，修复加载提示完全遮住 TextureView 时等待显示回调、进而导致 GPU 启动超时的问题。键盘、全屏、渲染方式、倍速和性能提示移到标题栏，与最小化按钮同一行；窄窗口可从最小化按钮旁的 ☰ 菜单访问全部功能。全屏时右上角保留退出全屏和菜单。GPU 显示组件初始化失败会显示专门提示，不再误报为存储或执行权限问题。

桌面悬浮球在 Winoid 进入前台时回到右上角。可以拖动，重新进入前台和屏幕尺寸改变时重置。球菜单跟随 XP、Win12 浅色和深色。已开启的功能会点亮，开启减少动态效果后关闭弹出和旋转动画。

## 从零做第一个 APE

下文命令在项目根目录、Linux 或 macOS 的终端执行。使用 Node.js 22 与 npm，打包脚本只用 Node 内置模块。完整工程要运行自动化测试时再执行 npm ci。独立工具包可以直接用 node tools/pack-ape.mjs 代替 npm run ape:pack --，用 node tools/index-ape.mjs 代替 npm run ape:index。独立工具包内生成的是测试目录，正式发布请将应用文件拷回完整仓库再重建索引，避免用测试目录覆盖已有商品。

1. 新建 examples/ape/counter/，准备一张 PNG 图标，命名为 icon.png。可先复制 examples/ape/clock/icon.png 用于本地试打包。
2. 将下文的计数器 JSON 保存为 manifest.json，HTML 保存为 index.html。三个文件都放在 counter 目录下。ID 一旦发布就保持不变，后续升级增加 version。
3. 打包，复制完整包到手机 Download，在 Winoid 商店点“本地安装”。安装确认框里核对名称、ID、版本和来源。打开计数器，点几次，关闭再打开验证计数。直接双击源 HTML 不会注入 ape 接口。
4. 发布前在项目根目录运行以下命令。先检查生成的安装包，再决定是否加入正式目录。

~~~sh
node --version
npm run ape:pack -- examples/ape/counter
ls -lh examples/ape/counter/demo.counter.ape
sha256sum examples/ape/counter/demo.counter.ape
~~~

### 接入已有项目

- HTML 游戏先构建出可离线访问的单页，内联 CSS 和 JS。音频、图片等小文件可以用 data URL。普通脚本通过 ape.resources 读取在 manifest.json 中声明的文本资源。保存设置时调用 ape.save，建议每次保存完整对象。
- 二进制资源多的 WebAssembly 游戏可参考 examples/ape/pal/index.html 和 tools/pack-pal.mjs。用 Blob 分块存储，启动后按需解码。游戏循环中应记录按下和抬起两种事件，窗口失去焦点时释放按键。
- Android APK、Windows EXE、ARM64 Linux ELF 各自有不同的运行环境。改扩展名无法转换应用。普通 APE 运行在网页沙箱内，不能请求运行任意系统程序。植物大战僵尸使用本版本专用的固定运行组件。

## 使用

商店“本地安装”按文件名末尾的 .ape 筛选，大小写均可。若只看到 Winoid 文件夹，点“存储权限”进入资源管理器授权，重新打开选择窗口，进入手机共享存储的 Download 文件夹。复合后缀 .ape.1、.ape.zip 不会显示。文件管理器也可双击完整包，先看上方的读取进度，核对安装确认框后点“安装”。写入存储时显示动态进度条，完成卡片可直接打开应用。取消或安装失败不会显示成功提示。

- XP / Win12 桌面或开始菜单打开 **APE 应用商店**。在“发现”选择安装，或选“本地安装”选择 `.ape` 文件。在资源管理器的 C 盘或已授权手机存储 D 盘双击安装包也可以安装。
- 桌面双击图标运行。删除桌面图标只隐藏入口；在“已安装”中可以恢复图标、打开或卸载。相同 ID 替换时保留配置，卸载时删除该应用配置和插件。
- 时钟：开启“固定到桌面”，可拖动插件或拖右下角缩放。双击插件打开设置。1.2.0 版可直接点选样式和主题，点击色块在窗口内通过色板、RGB 滑块或十六进制值调色。数字与翻页共用一组时、分、秒颜色，指针单独保存一组。背景不透明度为 0 时文字、刻度和指针仍然可见。
- HTML 浏览器：1.3.0 启动时显示仓库根目录的 `五子棋.html`，可切换人机和双人模式。安装后默认关联 `.html` 和 `.htm`，卸载后恢复原有关联。旧版请在“发现”中选择“更换版本”。预览时可双指缩放，点百分比按钮恢复适应窗口。点“全屏”隐藏桌面和浏览器工具栏，点“退出全屏”或按返回键恢复，不重新加载页面。
- Android 选“打开项目”，在资源管理器进入 C 盘或已授权 D 盘，双击项目的入口 HTML。浏览器预览版也可选择整个文件夹，优先打开 `index.html`。“打开文件”仅导入单个文件，不自动授权相邻目录。源码修改仅用于预览，不回写文件。
- 资源管理器从入口文件所在目录向下解析静态引用，包括样式表、经典脚本、图片、音视频、CSS 的 `url()` 和 `@import`。资源最多 128 个、共 16 MiB，展开后数据 URL 总量不超过 48 MiB。项目脚本在独立沙箱内执行，不能直接访问桌面或原生接口。不支持联网、后端、动态文件请求或依赖本地模块解析的工程；此类工程需要先构建为静态页面。

## 网盘和直链下载

Android 版在商店点“链接下载”，粘贴 HTTP 或 HTTPS 地址。网盘分享页选“浏览器打开”，在内置 LinBrowser 完成登录、提取和下载。指向完整 APE 文件的地址可以选“直链下载”，由同一个下载器保存到本地。下载时保留 .ape 后缀。网页预览版可在下载后使用“本地安装”。

LinBrowser 下载完成的 .ape 会出现在商店“已下载”，关闭浏览器或重启后仍可读取。点“安装”先检查包格式并核对名称、来源和版本，确认后才写入桌面。删除或移动已下载的文件后可用“本地安装”重新选择。普通下载链接无需 GitHub 或商店目录，也没有目录提供的摘要校验，建议优先使用可信的 HTTPS 地址。

## 制作与上架

应用目录包含 `icon.png`（建议 96×96、低于 46 KiB）、`index.html` 和 `manifest.json`。以 [时钟源码](../examples/ape/clock) 为例。清单最小示例：

```json
{
  "id": "demo.counter",
  "name": "计数器",
  "version": "1.0.0",
  "category": "tools",
  "description": "点击计数，自动保存进度。"
}
```

```html
<!doctype html>
<meta charset="utf-8">
<button></button>
<script>
  const button = document.querySelector('button');
  let count = ape.state.count || 0;
  button.textContent = count;
  button.onclick = () => {
    button.textContent = ++count;
    ape.save({count});
  };
</script>
```

从仓库根目录执行（把目录名换成自己的）：

```sh
npm run ape:pack -- examples/ape/clock
npm run ape:pack -- examples/ape/clock --publish
```

第一条仅在源码目录生成 `winoid.clock.ape`。第二条写入 `apeshop/widgets/winoid.clock.ape` 并重新扫描生成 `apeshop/index.json`，**不会自动提交或推送**。发布更新时更改版本号，将目录和安装包一起推送到 `afeimod/winoid` 的 `main` 分支。Gradle 和 `npm run preview` 直接使用同一个目录。

也可以直接放入、移动或删除包，例如 `apeshop/tools/时钟.ape`、`apeshop/games/五子棋.ape`，然后运行 `npm run ape:index`。脚本从各分类包中提取图标、简介、版本和 ID，生成相对路径和 SHA-256；同一 ID 只保留一个包。商店只读取 JSON，不执行远程索引脚本。

`category` 指定一级分类目录：`widgets` 桌面插件、`tools` 实用工具（默认）、`games` 游戏。自定义分类以小写英文字母开头，只含小写字母、数字和短横线，最多 32 位。商店根据目录项 `file` 的第一段自动生成筛选按钮。调整分类时请从原目录移除旧包。

### 用网盘或直链上架

把完整的 .ape 上传到文件服务器或网盘。在 apeshop/games/ 下添加 demo.game.link.json，实用软件则放在 apeshop/tools/ 下。示例中的地址需要替换成自己的真实地址，ID 和版本要与包内一致。

~~~json
{
  "id": "demo.game",
  "name": "示例游戏",
  "description": "单机小游戏",
  "version": "1.0.0",
  "shareUrl": "https://cloud.example/share/123",
  "shareCode": "abcd",
  "downloadUrl": "https://cdn.example/demo.game.ape"
}
~~~

- shareUrl 是网盘分享页，shareCode 是可选的公开提取码。点“网盘下载”会打开 LinBrowser，按网页提示完成提取、登录和下载。
- downloadUrl 指向完整文件，允许带查询参数。点“直链下载”会加入 LinBrowser 队列。Android 版会随下载保留预期 ID 和版本，安装时检查。
- 两种 URL 至少填写一种，只接受 HTTP 或 HTTPS。可选填整包字节数 size、64 位小写十六进制 sha256 和图标 icon（图片 Data URL）。网盘文件会按包内 ID 和版本与当前目录匹配，匹配后核对已提供的大小和摘要。未匹配的文件按普通本地包处理，安装前请核对确认框里的应用和来源。
- 运行 npm run ape:index 生成目录。链接条目会写入在线目录和构建 APK 时使用的内置目录，无需把 .ape 上传到 GitHub。一个 ID 只能有一条记录，改用外链前先将该 ID 的原包和分段移出分类目录。已发布的 APK 通过在线目录获取新条目。
- 用源码打包时，也可直接在 manifest.json 填入这些 URL 和提取码，运行 npm run ape:pack -- 应用目录 --publish。脚本会把完整包写到源码目录，在分类目录生成含大小和 SHA-256 的 .link.json。上传该完整包后再发布目录。

## 桌面悬浮球与游戏按键

打开桌面悬浮球的虚拟手柄或键盘即可控制当前 APE 窗口。手柄按桌面设置映射到键盘事件，应用可以监听 keydown 和 keyup。切换或最小化窗口会释放原窗口的按键。已聚焦的文本框使用 WebView 原生按键编辑，桌面插件不接收转发的游戏输入。

## 在线游戏测试

`npm run ape:index` 同时更新在线目录 `apeshop/index.json` 和内置目录 `apeshop/bundled.json`。APK 和本地预览只内置时钟与 HTML 浏览器的完整安装包，另可附带外链条目。更新首页后运行 `npm run ape:pack -- examples/ape/browser --publish`。

`apeshop/games/仙剑奇侠传.ape` 使用 SDLPAL WebAssembly 引擎。1.3.0 包含六段原始 AVI 和 0–4 号 RPG 存档。游戏“旧的回忆”菜单显示 1–5 槽，1–4 号保持原位，第 5 槽初始使用 0 号档的副本。桌面 IndexedDB 里的玩家存档优先，覆盖安装保留进度，卸载删除存档。需要支持 WebAssembly 和 DecompressionStream 的 WebView。

默认画面拉伸填满窗口。左侧一体摇杆识别八个方向，斜向长按时交替发送两个相邻方向以适配引擎的四向移动。右侧是确定与菜单。桌面手柄的摇杆 WASD 和十字方向键都可以移动，J、Enter 或空格确认，K 或 Esc 打开菜单或返回。轻点即按下，短触会等游戏循环恢复后再松键，同键连续轻点按顺序处理。右上角“按键设置”中可分别拖动摇杆、菜单和确定键，调节整体大小与不透明度。点“隐藏按键”后点“完成”保存，仍可从右上角进入设置，点“显示按键”恢复。点“重置”会恢复默认布局并显示按键。全屏与窗口模式共用按比例保存的位置。

重打包：将 [SDLPAL Web 版本](https://github.com/sdlpal/demo/tree/c8ce7f1aba73f3c92709ff6a0d0c6b864c42e378) 的 `sdlpal.js` 和 `sdlpal.wasm`（本地命名 `api.wasm`）、[引擎源码](https://github.com/sdlpal/sdlpal/tree/df638445cbc14112a72e9d85ccbc0e43617caf7e) 的 `LICENSE` 和由 `pal/Logo.ico` 转换的 `icon.png` 放在同一目录，运行 `node tools/pack-pal.mjs <引擎目录> [游戏数据目录] [完整包路径]`。脚本校验引擎文件摘要并更新商店索引。引擎许可不涵盖游戏数据，公开推送前请确认有分发授权。

本地安装、网盘分享和直链请使用完整包，默认输出到 build/仙剑奇侠传.ape。商店仓库另存为 32 MiB 一段的文件，首段名为 仙剑奇侠传.ape，后续为 .ape.1、.ape.2 等。只下载首段无法安装。发布在线目录时需要同步目录、首段和全部后续段，商店会逐段校验并自动拼接。安装后可离线启动。

## GitHub 仓库上架实操

以下示例使用项目当前的 afeimod/winoid 仓库和 main 分支。执行 push 会公开发布到已配置的远程分支，先确认仓库、权限、资源分发许可和待提交文件。若仓库使用合并请求，按项目流程合并到 main 后再刷新商店。

### 普通工具、游戏和插件

清单中不填写外部地址。运行打包命令后，应用包和目录同一次提交。使用其他分类时替换 tools 路径。

~~~sh
npm run ape:pack -- examples/ape/counter --publish
npm run ape:index
git status --short
git add apeshop/tools/demo.counter.ape apeshop/index.json apeshop/bundled.json
git diff --cached --stat
git commit -m "上架计数器 1.0.0"
git push origin main
~~~

### 大型 APE2 游戏

植物大战僵尸在工作区已经生成六个分卷。若手上只有交付的完整包，可直接恢复分卷和目录，无需重新编译游戏。将完整包放在项目根目录的 build/ 下。命令的最后一个参数指定商店文件名，须保留 .ape 后缀。

~~~sh
node tools/stage-ape2.mjs build/植物大战僵尸-1.1.0.ape games 植物大战僵尸.ape
npm run ape:index
git add apeshop/games/植物大战僵尸.ape apeshop/games/植物大战僵尸.ape.[1-5] apeshop/index.json apeshop/bundled.json
git diff --cached --stat
git commit -m "上架植物大战僵尸 ARM64 1.1.0"
git push origin main
~~~

首卷与 .1 至 .5 必须全部上传。分卷工具对其他 APE2 也适用，按实际数量提交，删除旧版多出的尾卷。避免使用 Git LFS 指针替换分卷。上架后选择 GitHub 直连并刷新，检查“游戏”中的版本、安装、离线启动、升级保留存档。若使用自己的仓库，需要同时修改 app/src/main/assets/www/ape.js 的地址、index.html 的 connect-src 和 Android 的 ApeShop.kt 白名单，再重新编译 APK。

### 选择线路

点击商店顶部“下载线路”。自动模式按 GitHub Raw、GitHub API、jsDelivr、gh-proxy.com、ghproxy.net 顺序尝试。弱网可选国内代理 1 或 2，也能指定 GitHub 直连、API 或 CDN。选择会保存在当前桌面，切换后重新加载目录。优先线路失败会切换备用线路，底部状态栏显示实际来源，下载时显示平均速度，确认框显示包的来源。代理是第三方服务，连通性、缓存和速度随网络变化。它们只处理此公开商店的请求。网盘和普通外链单独交给 LinBrowser。

大包最多同时读取两个分卷，按原编号拼接。每个有摘要的分卷独立验证。代理和 CDN 返回的目录先与 APK 发布时的目录或另一条线路核对。旧目录缺少摘要时会额外核对包内容。SHA-256 可检查文件完整性，不能证明作者身份。离线 APK 含文件的版本会优先从本地安装植物大战僵尸。

### 用网盘代替仓库分卷

1. 在网盘上传完整的 植物大战僵尸-1.1.0.ape，分享给可访问的用户。也可以把同一文件放到 HTTPS 静态服务器。用未登录窗口核实分享页是否可提取，下载后检查文件名和大小。
2. 复制交付模板为 apeshop/games/植物大战僵尸.link.json。将 shareUrl 改成实际分享页地址，修改或删除 shareCode。直链可单独设置 downloadUrl，也可与网盘并存。模板中的 example.com 和 1234 仅作占位。公开目录不要写账号、Cookie、私密口令或长期访问令牌。
3. 先将原来的六个分卷移动到商店目录以外。保留备份，切勿同时发布同一 ID 的外链和仓库包。模板使用完整文件摘要。更换文件后用 wc -c 和 sha256sum 重新计算，不能照抄分卷索引的首卷摘要。
4. 重新扫描并发布。下面的路径限定在本款游戏及目录文件，其他应用不受影响。改用网盘后构建常规 APK，离线 APK 需要本地分卷。

~~~sh
mkdir -p build/previous-pvz
mv apeshop/games/植物大战僵尸.ape apeshop/games/植物大战僵尸.ape.[1-5] build/previous-pvz/
npm run ape:index
git add -A -- 'apeshop/games/植物大战僵尸*' apeshop/index.json apeshop/bundled.json
git diff --cached --stat
git commit -m "将植物大战僵尸改为外链下载"
git push origin main
~~~

5. 在商店刷新，点网盘下载，在内置浏览器完成提取。直链可以直接进入下载队列。下载完成后打开商店“已下载”，点安装。若浏览器保存成其他后缀，先核实文件是完整安装包，再恢复 .ape 扩展名并使用“本地安装”。

**完全不用 GitHub 的方式**　直接分享完整安装包或下载地址。收件人可以在商店点“链接下载”粘贴地址。也可把 .link.json 条目打入自己的 APK 内置目录，执行 npm run ape:index 后重新构建并分发新版 APK。已经发布的客户端要自动看到新条目，仍需更新它访问的在线索引。仅上传到网盘不会自动登记到其他人的商店。

## 植物大战僵尸 ARM64 制作和维护

本次输入为提供的 pvz/game/pvz-portable、main.pak、properties/、lib/ 和 pvz/pvz.png。脚本保留原程序、资源和所需动态库，忽略指向旧安装路径的外层启动脚本。原始 pvz/ 目录不进入 Git。打包过程没有加入已创建的测试玩家或测试存档。

在 ARM64 Ubuntu 24.04 环境使用 Python 3.12、GCC、binutils、ffmpeg、Node.js、dpkg-query、glibc、Mesa 和 EGL/GLES。脚本使用 /usr/lib/aarch64-linux-gnu 和本机的 swrast_dri.so。建议在配套打包机执行。只想恢复 GitHub 分卷时优先使用上一节的 stage-ape2.mjs。Windows 或 x86 电脑可用完整包重建分卷，无需在本机运行 Linux 游戏。

~~~sh
file pvz/game/pvz-portable
readelf -d pvz/game/pvz-portable
npm run ape:pvz
sha256sum build/植物大战僵尸.ape build/pvz.zip
cat app/src/main/assets/pvz.sha256
npm run ape:index
./gradlew :app:assembleRelease
./gradlew -PbundlePvz=true :app:assembleRelease
~~~

仅更新 APE 版本说明并保留已经固定校验的游戏 ZIP 时，使用 `npm run ape:pvz -- --reuse-archive`。该模式先核对现有 build/pvz.zip 与 APK 中的 pvz.sha256，再生成完整 APE、外链模板和六个分卷；不会重新压缩游戏数据，已有存档和解压缓存可继续使用。

两次 Gradle 构建写入同一个 app/build/outputs/apk/release/app-release-unsigned.apk。需要两个版本时先复制第一份再执行第二次。正式分发时使用自己的固定密钥签名，保管好密钥，不要提交密钥文件。仓库的手动 Android 工作流默认生成常规版。

1. tools/pack-pvz.py 编译 examples/ape/pvz/display.c，按 ELF 依赖收集库和许可说明。原程序采用 SDL2 离屏模式。APK 提供的显示组件将 GLES2 指令交给 Android 原生 GPU；CPU 兼容路径采用 Mesa softpipe 并按 640×480 输出 RGBA 图像。PCM 为 44100 Hz 立体声，键鼠事件经由输入管道送入游戏。
2. build/pvz-stage/ 压缩为 build/pvz.zip。脚本写入 APE2 头、pvz.zip 数据块和图标，生成 build/植物大战僵尸.ape、外链模板、商店分卷和目录。不要把 pvz.zip 直接当作安装包使用。
3. app/src/main/assets/pvz.sha256 保存的是内部 ZIP 的 SHA-256 和大小。PvzRuntime.kt 仅允许这个经过固定校验的运行包。初次启动按 512 KiB 分块接收，再验证并解压到应用私有目录。已解压的同版运行组件可复用。下载来源、文件名或应用 ID 都不能代替验证。不要将此入口改成任意命令执行器。
4. 游戏窗口由 ape-pvz.js 实现。MainActivity.kt 只接收可信桌面发来的运行消息，图像接口只回传相应会话的帧。玩家数据单独保存在私有目录 ape-pvz/profile。关闭窗口停止进程，同 ID 覆盖安装保留存档，在商店卸载会清理数据。
5. 更换游戏程序、库、压缩参数或显示组件都可能改变 ZIP 摘要。更新版本时同步修改打包脚本的版本号并重新生成 APK 和 APE。先发布兼容的 APK，再发布对应游戏目录。公开分发前确认游戏数据、程序、第三方库的许可与源码提供要求。

### Android 运行库更新

0.7.2 将公共运行环境放入 app/src/main/assets/arm64-linux/。glibc.zip 包含 Termux glibc 2.44 的 ARM64 加载器、动态库及字符转换组件，support.zip 包含 shell、SDL 依赖和 winoid-sdl.so。Arm64Environment.kt 按两个 SHA-256 命名运行目录，校验、解压完成后整体启用。游戏资源与独立 profile 目录继续保留。终端也可通过 winoid-arm64 命令使用公共环境；FEX、Wine 和 x86 根目录为另行安装的可选模块。

普通构建沿用项目内的压缩包。如果需要重新生成，在有 dpkg-deb 的环境下运行以下命令。打包脚本校验输入包的 SHA-256，所用的上游包和许可说明在 tools/pack-arm64-runtime.py 与 app/src/main/assets/licenses/arm64-glibc.txt 中。support.zip 应在配套 ARM64 打包环境生成。

~~~sh
curl -fLO https://packages.termux.dev/apt/termux-glibc/pool/stable/g/glibc/glibc_2.44_aarch64.deb
python3 tools/pack-arm64-runtime.py glibc_2.44_aarch64.deb
python3 tools/runtime/generate-gles-bridge.py
python3 tools/runtime/pack-support.py
~~~

### 排查

| 现象 | 检查方法 |
|---|---|
| 找不到游戏 | 常规版需在线目录已发布或本地安装。离线版确认 APK 名含 PVZ-Offline。 |
| 下载失败、进度重试 | 切换线路，刷新目录，确认分卷齐全，排除旧缓存或分享链接过期。 |
| Invalid APE | 检查是否只下载了首卷、保存为登录网页、头长度错误或资源块缺失。 |
| 新玩家无法输入 | 使用标题栏键盘或 ☰ 菜单输入英文字母或数字，随后点游戏里的确认。 |
| 启动提示包不匹配 | 对照 APK 与 APE 配套版本。原生包按内部 ZIP 校验，改文件名没有作用。 |
| 启动退出或黑屏 | 记录窗口显示的错误原因、退出码和帧数。确认设备为 ARM64、空间充足。系统禁止执行应用私有目录里的程序时，该机型可能不能运行此版本。 |
| duplicate ID | 清理同一 ID 遗留的旧包或外链描述，再重建索引。 |

## 格式与接口

安装包没有固定总大小上限，实际可用大小受设备存储、运行内存和 WebView 配额影响。v1 安装包是 UTF-8 JSON，含 `format: "ape/1"`、应用元数据、`icon`（PNG/JPEG/WebP 的 base64 Data URL）、`html`（整个 HTML 字符串）及可选的布尔值 `widget`。目录为 `{ "format": "ape/1", "apps": [...] }`，仓库文件条目包含相同的 ID、名称、版本、简介和图标，以及相对路径 `file`、字节数 `size` 和 `sha256`。目录最多 200 项、512 KiB。虚拟 C 盘普通文件导入仍限制为 3 MiB，较大的 APE 直接进入安装流程，不占用 C 盘。

v2 适合大型二进制资源。开头为 ASCII 字符 APE2，接 4 字节小端无符号 JSON 头长度、UTF-8 JSON 头，最后依序拼接各资源块。头中 format 为 ape/2，blocks 数组逐项声明唯一的 name 和字节数 size。资源块以 Blob 形式进入 ape.resources，包内脚本自行解码。分段目录中 size 是整包大小，sha256 对应首段，parts 按编号顺序列出其余各段的 size 和 sha256。大包建议使用 v2，避免将整个安装包编码成 JSON 字符串。

清单可用 `resources` 数组列出包内文本文件（HTML、CSS、JS、TXT、JSON）。运行时通过 `ape.resources[路径]` 获得字符串，应用负责渲染。参见 [浏览器示例](../examples/ape/browser)。

ID 为 2 至 63 位小写英文字母、数字、点或短横线，以字母开头。不要复用其他应用 ID；`winoid.html` 保留给本地 HTML 浏览器。名称、版本、简介上限分别为 48、24、240 个字符。

应用在独立的沙箱 iframe 中运行，无桌面 DOM 或原生桥访问权限。将 CSS 和 JavaScript 内联，图片、音频和字体使用 data URL。使用以下接口代替 localStorage：

APE 主窗口中的标准 `select`、颜色和日期时间输入由运行环境提供内嵌选择面板。应用可继续监听 `input`、`change`；点击取消或按返回键可关闭面板。文件选择仍由桌面文件管理器处理。

- `ape.lang`：`zh-CN` 或 `en`。`ape.state`：应用的 JSON 配置，初始 `{}`。`ape.save(object)` 全量替换，序列化后最多 65536 个字符。
- 清单中设置 `"widget": true` 后，主窗口可用 `ape.setWidget({enabled:true, x:400, y:30, width:260, height:130, opacity:90})`。支持部分更新；坐标和尺寸以桌面像素计，`opacity` 为 0–100 的背景不透明度，由插件自行绘制。`enabled:false` 移除插件。
- 插件复用同一 HTML，通过 `ape.widget` 判断是否为只读插件视图。`ape.layout` 为插件当前配置。监听 `window` 的 `apechange` 事件接收配置变化，`event.detail` 含变化的字段。
- `winoid.html` 在关联打开时通过 `ape.file` 收到 `{name, html, files}`，`files` 按相对路径保存文本或 `{base64}`。窗口复用时通过 `apechange` 接收新文件。
