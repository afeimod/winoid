# APE 开发、制作、测试与打包教程

本文以仓库中的 Winoid 0.7.24 实现为准，面向制作新应用的开发者。普通网页 APE、带二进制资源的 APE2、通用 Linux ARM64 应用都可以使用同一个打包工具。旧版植物大战僵尸安装说明和分发操作保留在 [0.7.3 历史手册](APE_LEGACY_0.7.3.md)。

## 1. 先选择运行方式

| 目标 | 选择 | 打包结果 | 运行环境 |
|---|---|---|---|
| 计数器、工具、单页游戏、桌面插件 | HTML + 内联 JS/CSS | APE v1，UTF-8 JSON | Android WebView 或桌面网页预览 |
| WebAssembly、大图片、音视频、二进制数据 | HTML + blocks | APE v2，APE2 二进制容器 | 同上，数据块以 Blob 提供 |
| 原生 Linux aarch64 ELF、Shell 脚本、X11 软件 | linux-arm64 启动清单 | APE v2，内含 linux.zip | Android 版共享 Ubuntu ARM64 环境 |
| 项目已有 Minecraft / PVZ 专用运行器 | 对应专用打包脚本 | 专用 APE2 | APK 与固定校验的游戏资源配套 |

APE 是 Winoid 的应用分发格式。给 APK、EXE 或 ZIP 改后缀不能转换程序。普通 HTML APE 不直接运行系统命令。Linux APE 安装时明确提示原生程序可以访问 Winoid 应用文件；它与网页 iframe 的隔离边界不同。

通用 Linux 启动清单当前支持 android、android-compat、zink、software 四种渲染选项。Minecraft 另外提供 gles-system、zink-system、zink-custom；这些 Bionic 选项不能直接填进通用 Linux 清单。Wine、FEX 需要另外安装并提供对应环境，不随 APE 格式自动获得。

## 2. 准备开发工具

只制作 HTML APE：Node.js 22 和终端即可，打包脚本只依赖 Node 内置模块。Linux APE 另需 Python 3；二进制程序需要开发者自己的 ARM64 Linux 编译工具。制作 APE 无需编译 Android APK。

~~~sh
node --version
python3 --version
node tools/pack-ape.mjs examples/ape/counter
~~~

以下命令均从仓库根目录执行。完整前端测试需要先执行 npm ci。离线资源应由开发者自己准备，并确认程序、字体、图片、音视频和游戏数据的分发许可。

可使用 tools/package-ape-sdk.py 生成只含工具、教程和四个入门示例的独立开发包。解压后直接用 node 命令，无需 npm 安装。它的 apeshop 是空的测试商店，不能覆盖正式目录。

主要文件：

| 文件 | 用途 |
|---|---|
| tools/pack-ape.mjs | HTML、二进制 blocks、通用 Linux 打包 |
| tools/index-ape.mjs | 扫描商店分类，生成在线和内置目录 |
| tools/stage-ape2.mjs | 把完整 APE2 分成 32 MiB 商店分卷 |
| examples/ape/counter/ | 最小可运行 HTML 示例 |
| examples/ape/clock/ | 桌面插件与配置同步示例 |
| examples/ape/binary/ | 可直接打包的二进制资源示例 |
| examples/ape/linux-probe/ | Linux 入口与图形自检示例 |
| app/src/main/assets/www/ape-runner.html | 注入接口、输入转发与沙箱运行实现 |
| app/src/main/assets/www/ape.js | 安装、保存、升级、窗口和商店实现 |

## 3. 从零制作第一个应用

创建目录：

~~~text
examples/ape/my-counter/
  manifest.json
  icon.png
  index.html
~~~

icon.png 必须是真实 PNG。建议 96×96，低于 46 KiB；最终 Data URL 不能超过 64000 个字符。试做时可以复制 examples/ape/clock/icon.png。

将下列内容保存为 manifest.json：

~~~json
{
  "id": "example.my-counter",
  "name": "我的计数器",
  "version": "1.0.0",
  "category": "tools",
  "description": "一个关闭后仍保留次数的离线应用。"
}
~~~

将下列内容保存为 index.html：

~~~html
<!doctype html>
<html lang="zh-CN">
<meta charset="utf-8">
<meta name="viewport" content="width=device-width,initial-scale=1">
<title>我的计数器</title>
<style>
  body { margin: 24px; font: 18px system-ui; }
  button { padding: 12px 24px; touch-action: manipulation; }
</style>
<h1>我的计数器</h1>
<p id="count" role="status"></p>
<button id="add">加一</button>
<script>
  const count = document.getElementById('count');
  const add = document.getElementById('add');
  let state = {count: Number(ape.state.count) || 0};
  const paint = () => { count.textContent = String(state.count); };
  add.onclick = () => {
    state.count++;
    paint();
    ape.save(state);
  };
  paint();
</script>
</html>
~~~

打包：

~~~sh
node tools/pack-ape.mjs examples/ape/my-counter
ls -lh examples/ape/my-counter/example.my-counter.ape
sha256sum examples/ape/my-counter/example.my-counter.ape
~~~

将生成的完整文件复制到手机 Download。打开 Winoid → APE 应用商店 → 本地安装 → 选择文件 → 核对名称、ID、版本 → 安装。双击桌面图标运行，点击几次，关闭窗口后重新打开，验证次数保留。

双击源 HTML 时没有 ape 接口。应通过商店安装包调试，或在自己的独立浏览器开发页面中显式提供模拟接口；不要将模拟保存逻辑带入正式包。

## 4. manifest.json 字段

| 字段 | 类型 / 默认值 | 约束与用途 |
|---|---|---|
| id | 必填字符串 | 2–63 字符，以小写字母开头，后续只能是小写字母、数字、点、短横线 |
| name | 必填字符串 | 非空，最多 48 字符 |
| version | 必填字符串 | 非空，最多 24 字符；建议使用 1.0.0 形式，工具不执行语义版本排序 |
| description | 必填字符串 | 非空，最多 240 字符 |
| category | tools | widgets、tools、games 或自定义分类 |
| widget | false | true 时允许创建桌面插件，不能与 Linux 启动器并用 |
| resources | 字符串数组 | 包内文本文件；支持 html/css/js/txt/json |
| blocks | 字符串数组 | 包内非空二进制文件路径；生成 APE2；不能与 launcher 并用 |
| launcher | 对象 | Linux 启动声明，见第 8 节 |
| shareUrl | 可选 HTTP(S) 地址 | 网盘分享页，用于 --publish 外链上架 |
| shareCode | 可选字符串 | 分享页的公开提取码，最多 64 字符，需要 shareUrl |
| downloadUrl | 可选 HTTP(S) 地址 | 完整 .ape 文件的下载直链 |

自定义 category 以小写英文字母开头，只含小写字母、数字和短横线，最多 32 字符。它决定发布目录，不是 HTML 中的文件路径。

应用发布后保持 ID 不变。覆盖同一 ID 会替换程序并保留配置和存档；版本字符串本身不会阻止用户安装旧版本。不要复用其他开发者 ID，winoid.html 是项目内置浏览器 ID。

resources 路径格式为 ASCII 字母、数字、下划线或短横线目录，加受支持扩展名的文件名。blocks 路径也使用相对路径，可用点分隔文件名，禁止绝对路径、反斜线、空目录段和 . / .. 段。不能重名，也不能与 resources 重名；打包工具读取普通非空文件，不把目录打成数据块。

## 5. HTML 运行限制与标准接口

HTML 在只允许脚本的沙箱 iframe 中执行，不能访问 Winoid 桌面 DOM、Android 原生桥或宿主的本地存储。应用默认离线；不要依赖 CDN、外部脚本、后端、远程字体或运行时网络请求。Vite、React、Vue 等工程应先构建，再将入口合并成可离线执行的页面。不要直接把开发服务器地址或未构建的源码打入包。

推荐内联 JS/CSS，小资源用 data URL。声明 resources/blocks 只会提供数据，运行器不会自动把普通相对 URL、fetch、动态 import 或 Emscripten 的资源地址重写为包内资源。图片和音视频可自行创建 Blob URL；Wasm 通常应直接读取 arrayBuffer 并传入 wasmBinary，数据文件交给引擎的虚拟文件系统。仅修改 locateFile 不会解除 fetch 的限制。

| 接口 | 含义 |
|---|---|
| ape.lang | zh-CN 或 en |
| ape.state | 初始 JSON 配置，默认空对象 |
| ape.save(object) | 全量替换保存，序列化后最多 65536 字符 |
| ape.resources[path] | 文本资源为字符串；APE2 数据块为 Blob |
| ape.widget | 当前是否为桌面插件视图 |
| ape.layout | 插件的位置、尺寸、不透明度等当前配置 |
| ape.setWidget(options) | 开关或更新插件布局 |
| ape.setFullscreen(boolean) | 当前仅内置 HTML 浏览器和 PAL 接受此请求；普通应用使用宿主窗口控制 |
| ape.explore() | 当前仅内置 winoid.html 浏览器接受此请求 |
| ape.saveGame(object) | PAL 专用接口，普通第三方 ID 不开放 |

ape.save 不会立即修改当前脚本持有的 ape.state 引用。应用维护自己的 state，并监听 apechange 接收宿主后续同步。它是异步消息接口，没有 Promise 或落盘确认返回值。不要在游戏渲染循环里每帧保存；在用户操作后或节流保存，并让应用正常关闭前有机会提交。

~~~js
window.addEventListener('apechange', event => {
  if (event.detail.state) {
    state = event.detail.state;
    paint();
  }
});
~~~

普通设置用 ape.save。目前 ape.saveGame 仅允许 winoid.pal，最多 10 个单数字 .rpg 文件，每个不超过 512 KiB；不能将该接口当作通用二进制存档 API，也不能通过冒用保留 ID 获得权限。普通第三方网页应用应将存档控制在 ape.save 的限制内；大存档原生应用可使用 Linux APE 的持久 HOME。不要把大二进制数组塞进 64 KiB 的设置字段。用户覆盖安装通常保留存档，商店卸载会删除该应用配置和存档；删除桌面快捷方式只隐藏入口。

标准 select、颜色和日期时间输入由宿主提供内嵌面板，应用仍监听 input/change。键盘和虚拟手柄通过 keydown/keyup 转发；游戏要处理按下、抬起和 blur，避免切换窗口后角色持续移动。插件视图不接收普通游戏输入。

## 6. 文本资源与二进制资源

### 文本资源：APE v1

例如把 help.txt 放在应用目录，清单添加：

~~~json
"resources": ["help.txt"]
~~~

应用中读取：

~~~js
document.querySelector('#help').textContent = ape.resources['help.txt'];
~~~

这是一段 manifest 对象中的字段，并非独立 JSON 文件。CSS 可以创建 style 标签并设置 textContent；JS 建议构建到入口 HTML。不要指望声明 resources 后 script src="app.js" 就能找到它。

### 二进制资源：APE2

0.7.24 打包工具增加通用 blocks 支持。例如：

~~~text
my-game/
  manifest.json
  icon.png
  index.html
  assets/
    engine.wasm
    data.bin
~~~

清单在普通字段外添加：

~~~json
"blocks": ["assets/engine.wasm", "assets/data.bin"]
~~~

然后照常执行 node tools/pack-ape.mjs my-game。工具按数组顺序流式追加文件，不将整块二进制转换为 base64。运行时示例：

~~~js
const wasmBlob = ape.resources['assets/engine.wasm'];
const dataBlob = ape.resources['assets/data.bin'];
const wasmBytes = await wasmBlob.arrayBuffer();
// imports 由引擎提供；WASI、文件系统和宿主函数不会自动注入。
const instance = await WebAssembly.instantiate(wasmBytes, imports);
const dataBytes = new Uint8Array(await dataBlob.arrayBuffer());
~~~

图片和音视频可使用 URL.createObjectURL(blob)，将 URL 交给相应元素，使用完调用 URL.revokeObjectURL(url)。当前沙箱 connect-src 回退为 default-src none，fetch 即使指向 Blob URL 也不能当作通用资源加载方式；应使用 Blob.arrayBuffer() / text()。脚本不允许 blob: 来源，建议内联；字体使用 data:。Wasm 的 imports、内存、虚拟文件系统、音频启动和存档对接仍由应用负责。音频一般需要先有用户交互；依赖 SharedArrayBuffer / 跨源隔离的多线程引擎也需要专门适配，不能仅打包文件后假设可用。

可直接验证仓库示例：

~~~sh
node tools/pack-ape.mjs examples/ape/binary
node tools/test-ape-pack.mjs
~~~

生成 examples/ape/binary/demo.binary.ape，安装后应显示数据块大小和 Hello 文本。

## 7. 桌面插件

清单设置 widget: true，窗口与插件复用同一 HTML。主窗口提供设置，插件根据 ape.widget 显示精简内容：

~~~js
if (ape.widget) {
  document.body.classList.add('widget');
} else {
  document.querySelector('#pin').onclick = () => ape.setWidget({
    enabled: true, x: 100, y: 50, width: 260, height: 130, opacity: 90
  });
}
~~~

坐标、尺寸以桌面 CSS 像素计。opacity 范围 0–100，是传给应用的背景透明度配置，应用自行绘制，不是让整个插件文字也一起变透明。enabled: false 移除插件，部分字段可单独更新。通过 apechange 同步设置。完整主题、调色、拖动与缩放行为可参考 examples/ape/clock。

## 8. 通用 Linux ARM64 应用

此方式需要包含共享 Linux 环境的 Android 版 Winoid。网页预览只能验证安装与启动器界面，不能执行 ELF。

目录：

~~~text
examples/ape/hello-linux/
  manifest.json
  icon.png
  linux/
    start.sh
    bin/
      hello
    lib/
      libexample.so
~~~

manifest.json：

~~~json
{
  "id": "example.hello-linux",
  "name": "Hello Linux",
  "version": "1.0.0",
  "category": "tools",
  "description": "共享 Ubuntu ARM64 上的原生程序示例。",
  "launcher": {
    "type": "linux-arm64",
    "entry": "start.sh",
    "args": [],
    "display": "terminal",
    "renderer": "android"
  }
}
~~~

linux/start.sh 使用 LF 换行：

~~~sh
#!/bin/sh
set -eu
cd /app
export LD_LIBRARY_PATH="/app/lib:$LD_LIBRARY_PATH"
printf 'Home: %s\n' "$HOME"
exec /app/bin/hello
~~~

entry 相对于 linux/，不能写成 /app/start.sh、linux/start.sh 或 ../start.sh。打包工具创建 linux.zip，自动计算 launcher 中的 size、unpackedSize、sha256、resource；不要手填这些派生字段。args 最多 128 项，每项最多 2048 字符，总计最多 8192 字符，按参数数组传递，不经过 Shell 字符串展开。

display 可选 terminal 或 x11。terminal 的标准输出和错误会显示在启动器日志中，当前界面不是交互式终端仿真器；需要图形窗口的应用选 x11，由宿主打开 X11 显示。Linux 应用程序的工作目录绑定为 /app，持久用户目录映射为 HOME；将存档放在 HOME，避免升级更换程序目录时覆盖存档。共享环境、模块安装与 HOME 绑定以 Arm64Environment / LinuxArm64Environment 为准。

程序必须匹配 aarch64 Linux/glibc 及共享环境的库版本。用 file 和 readelf 检查二进制、加载器及 NEEDED 依赖，不要将 Android/Bionic 的 .so 直接当成 glibc 库。依赖库可随包放入 linux/lib，并在入口中追加搜索目录。打包器把文件标为可执行，解包时再次设置权限；不会把 x86 程序重编译为 ARM64，也不会自动安装 apt 依赖。

~~~sh
file examples/ape/hello-linux/linux/bin/hello
readelf -h examples/ape/hello-linux/linux/bin/hello
readelf -d examples/ape/hello-linux/linux/bin/hello
node tools/pack-ape.mjs examples/ape/hello-linux
~~~

Linux APE 可省略 index.html，工具会写入占位 HTML；实际窗口由可信宿主启动器提供，自定义网页不能替换启动命令。首次启动会准备共享镜像和应用资源，后续按摘要复用。修改 payload 后重新打包即可改变摘要。运行器按 ID 保存用户目录；升级时保持 ID。

仓库另附可直接打包、无需编译器的 examples/ape/linux-hello：执行 node tools/pack-ape.mjs examples/ape/linux-hello，安装后输出系统信息并写入持久 HOME。

仓库的 linux-probe 还需要构建产生的 linux/bin/egl-probe，不能只复制清单就得到完整自检程序。制作自己的 Hello 示例时应提供自己的 bin/hello，或把 entry 指向一个只调用系统工具的 start.sh，去掉最后一行 hello 调用。

## 9. 本地调试和回归

先打包和检查，不加 --publish 不会改商店索引：

~~~sh
node tools/pack-ape.mjs examples/ape/counter
node tools/pack-ape.mjs examples/ape/binary
node tools/test-ape-pack.mjs
npm ci
npm run check
npm run preview
~~~

浏览器打开终端输出的本地预览地址，在商店安装完整 APE。预览服务器只直接提供已允许的内置商店条目，自制包通过“本地安装”选择；不需要将源码复制到宿主 www 目录。

前端回归：

~~~sh
npx playwright install chromium
npx playwright test tests/ape-linux.spec.mjs tests/ape-minecraft.spec.mjs
~~~

主要发布验收步骤：

1. 全新安装，离线启动，缩小窗口和全屏，检查布局与触摸。
2. 修改配置或存档，关闭、重新打开，再重启 Winoid，确认保存。
3. 保持 ID 升级到下一个版本，确认配置和存档可读；程序自己负责存档结构迁移。
4. 测试失焦、最小化、恢复、键盘和虚拟手柄按键释放。
5. 检查完整包字节数与 SHA-256；从最终发布地址重新下载并本地安装。
6. Linux、GPU 与原生专用游戏必须在目标 Android 手机上测试；浏览器 mock 或软件图形测试不能替代真机运行。

## 10. 发布、分卷与外链

### 分享完整安装包

把未加 --publish 生成的完整 .ape 交给用户即可，不依赖商店登记。文件名以 .ape 结尾；.ape.1、.ape.zip 不会作为普通本地安装包列出。

### 放入本仓库商店

~~~sh
node tools/pack-ape.mjs examples/ape/my-counter --publish
node tools/index-ape.mjs
git diff -- apeshop
~~~

没有外链地址时，--publish 写入 apeshop/<category>/<id>.ape 并重建索引。此时不再同时生成源码目录下的完整包；需要单独分享时再运行一次不带 --publish 的命令。

在线目录是 apeshop/index.json，内置目录是 apeshop/bundled.json。普通 APK 只带指定的内置应用和外链元数据，不会因为包进入 apeshop 就把所有大游戏打进 APK。发布时将包、全部分卷或外链描述，以及两份索引一起提交到客户端配置的商店分支。仅在本地运行打包命令不会公开发布。

### 大型 APE2 分卷

~~~sh
node tools/stage-ape2.mjs examples/ape/binary/demo.binary.ape tools demo.binary.ape
~~~

每卷最多 32 MiB，首卷为 demo.binary.ape，后续 demo.binary.ape.1、.2……；商店按索引校验和拼接。该工具也可用于大型 Linux APE2，不会重新编译应用。完整包必须保留在分类目录以外，不能拿首卷冒充完整包。

分卷索引的 size 是整包字节数，sha256 是首卷摘要，parts 按顺序记录后续卷的 size/sha256；它与外链条目的整包 sha256 含义不同。不要手工把整包摘要填到首卷字段。工具会替换同名旧卷并清除多出的尾卷。同一 ID 只能有一个商品记录；改文件名或改用外链时先把该 ID 的旧记录移出商店，防止 duplicate ID。

### 使用网盘和下载直链

清单添加真实 shareUrl / downloadUrl，再执行 --publish。工具会：

1. 在源码目录生成完整 <id>.ape。
2. 在 apeshop/<category>/ 生成 <id>.link.json，其中记录整包大小和 SHA-256。
3. 重建商店索引。

上传的是完整 .ape。shareCode 是公开提取码，不能放账户密码、Cookie 或访问令牌。至少有一个 HTTP(S) URL；发布前用最终下载文件验证元数据。网盘分享页交给 LinBrowser 打开，完整直链可直接下载，完成后在“已下载”安装。

也可自己创建 .link.json：

~~~json
{
  "id": "example.my-counter",
  "name": "我的计数器",
  "version": "1.0.0",
  "description": "离线计数器",
  "shareUrl": "https://cloud.example/share/replace-me",
  "shareCode": "abcd"
}
~~~

将其放到相应分类目录，再运行 node tools/index-ape.mjs。上面地址必须替换。可选添加 icon 图片 Data URL、整包 size 和 64 位小写十六进制 sha256。发布前移走同 ID 的旧 .ape / 分卷。完全不使用商店时，直接分享完整文件或下载地址即可；上传网盘本身不会自动登记到商店。

## 11. APE 格式规范

### v1

完整文件是 UTF-8 JSON：

~~~json
{
  "format": "ape/1",
  "id": "example.app",
  "name": "Example",
  "version": "1.0.0",
  "description": "Example application",
  "icon": "data:image/png;base64,...",
  "html": "<!doctype html><p>Hello</p>",
  "widget": false,
  "resources": {"help.txt": "Help text"}
}
~~~

icon 示例不是完整 PNG，实际由工具读取 icon.png 生成。清单和成品不同：category、下载地址用于目录，html 和 icon 在打包时嵌入，resources 数组变成名称到文本的对象。

### v2

~~~text
偏移 0：4 字节 ASCII "APE2"
偏移 4：4 字节无符号小端整数 N（JSON 头的 UTF-8 字节数）
偏移 8：N 字节 UTF-8 JSON
之后：依 blocks 顺序原样拼接资源字节，无额外填充
~~~

JSON 头与 v1 共用应用字段，但 format 为 ape/2，增加 blocks 数组：

~~~json
"blocks": [{"name":"assets/engine.wasm","size":12345}]
~~~

计算长度时按 UTF-8 字节数，不能用 JavaScript 字符串 length。块名唯一，大小必须为正的安全整数，不能与文本资源重名，包尾不能缺失数据或追加多余字节。浏览器将块切成 Blob，Linux 启动器还会核对 linux.zip 的摘要、压缩大小、解压大小、路径与入口。

格式没有统一固定的安装包总大小上限，实际受存储空间、WebView/IndexedDB 配额和内存限制。不要据此假设无限大包必然能装；避免 arrayBuffer() 同时加载所有大块。商店目录仍限制为 200 项、512 KiB，图标和简介也会占目录空间。

## 12. 专用 Minecraft、PVZ 与 APK 维护

普通 APE 不需要改 APK。Minecraft 和 PVZ 专用运行器按 APK 中的配置固定验证内部 ZIP，主要用于已有项目集成，不是任意原生程序入口。新原生应用优先使用第 8 节的通用 Linux 启动器。

~~~sh
python3 tools/pack-minecraft.py --help
sed -n '1,120p' tools/pack-pvz.py
~~~

调用前阅读脚本输入要求和 [Minecraft 示例说明](../examples/ape/minecraft/README.md)。脚本收集指定运行库、资源、许可证并生成 APE2。更换固定游戏 ZIP 后，必须同步 APK 的 pin 配置与 APE；只改包名、版本或外层 SHA-256 不能通过内部资源校验。不要把用户测试存档打进发行资源。

需要修改宿主时，项目使用 JDK 17 或兼容版本、Android SDK 36、Build Tools 35.0.0、NDK r26d，并要求相应原生构建依赖。以 Gradle 配置和 tools/ 下构建脚本为准：

~~~sh
./gradlew :app:testReleaseUnitTest :app:assembleRelease :app:lintRelease
~~~

release 默认未签名，输出 app/build/outputs/apk/release/app-release-unsigned.apk。正式发行用自己的固定签名密钥，密钥不要提交仓库。相同包名更新必须使用与旧版兼容的签名；先保存用户数据，不要通过卸载规避签名冲突。

Minecraft 的各驱动路径、性能指标和可复现测试命令见 [GPU 性能排查手册](GPU_PERFORMANCE.md)。

## 13. 常见问题

| 现象 | 检查与处理 |
|---|---|
| ape is not defined | 通过商店安装后运行，不能直接打开源 HTML |
| 资源 404 / fetch 失败 | 将脚本内联，通过 ape.resources 读取资源并交给引擎，确认离线依赖完整 |
| Wasm 无法启动 | 核对 Blob、imports、内存、wasmBinary / 虚拟文件系统和浏览器能力，避免依赖 fetch |
| 配置关闭后丢失 | 使用 ape.save 全量保存，检查 65536 字符限制和同步时机 |
| Invalid APE | 检查完整包、APE2 字节长度、块名、PNG 图标，排除只下载首卷或下载成网页 |
| duplicate ID | 移走该 ID 的旧包、旧分卷或旧外链，再生成索引 |
| 商店看不到新应用 | 检查索引、分类和线上分支是否发布，刷新商店并排除缓存 |
| 本地安装看不到文件 | 确认已授权目录、文件在 Download、后缀恰好为 .ape |
| Linux 找不到入口 | entry 相对 linux/，检查文件存在、LF 换行、shebang 与 ARM64 架构 |
| Linux 缺少动态库 | readelf 检查 NEEDED，随包提供兼容的 glibc 库并配置搜索目录 |
| 原生游戏包不匹配 | 核对 APK 的内部 ZIP pin 与 APE 配套版本，改外层文件名无效 |
| GPU 黑屏或低帧率 | 保存完整诊断，按性能手册区分渲染、回读、传输和显示，逐个后端复测 |
