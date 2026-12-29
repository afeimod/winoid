# Winoid APE v1

APE 是 Winoid 内部的单页 HTML 应用格式，不是 Android APK、Windows EXE 或同名音频格式。安装只影响当前 Winoid 桌面。仅安装可信的包，尤其要留意同 ID 覆盖安装和浏览器文件关联。

## 使用

- XP / Win12 桌面或开始菜单打开 **APE 应用商店**。在“发现”选择安装，或选“本地安装”选择 `.ape` 文件。在资源管理器的 C 盘或已授权手机存储 D 盘双击安装包也可以安装。
- 桌面双击图标运行。删除桌面图标只隐藏入口；在“已安装”中可以恢复图标、打开或卸载。相同 ID 替换时保留配置，卸载时删除该应用配置和插件。
- 时钟：开启“固定到桌面”，可拖动插件或拖右下角缩放。双击插件打开设置。1.2.0 版可直接点选样式和主题，点击色块在窗口内通过色板、RGB 滑块或十六进制值调色。数字与翻页共用一组时、分、秒颜色，指针单独保存一组。背景不透明度为 0 时文字、刻度和指针仍然可见。
- HTML 浏览器：1.3.0 启动时显示仓库根目录的 `五子棋.html`，可切换人机和双人模式。安装后默认关联 `.html` 和 `.htm`，卸载后恢复原有关联。旧版请在“发现”中选择“更换版本”。预览时可双指缩放，点百分比按钮恢复适应窗口。点“全屏”隐藏桌面和浏览器工具栏，点“退出全屏”或按返回键恢复，不重新加载页面。
- Android 选“打开项目”，在资源管理器进入 C 盘或已授权 D 盘，双击项目的入口 HTML。浏览器预览版也可选择整个文件夹，优先打开 `index.html`。“打开文件”仅导入单个文件，不自动授权相邻目录。源码修改仅用于预览，不回写文件。
- 资源管理器从入口文件所在目录向下解析静态引用，包括样式表、经典脚本、图片、音视频、CSS 的 `url()` 和 `@import`。资源最多 128 个、共 16 MiB，展开后数据 URL 总量不超过 48 MiB。项目脚本在独立沙箱内执行，不能直接访问桌面或原生接口。不支持联网、后端、动态文件请求或依赖本地模块解析的工程；此类工程需要先构建为静态页面。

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

## 在线游戏测试

`npm run ape:index` 同时更新在线目录 `apeshop/index.json` 和内置目录 `apeshop/bundled.json`。APK 和本地预览只内置时钟与 HTML 浏览器。更新首页后运行 `npm run ape:pack -- examples/ape/browser --publish`。

`apeshop/games/仙剑奇侠传.ape` 使用 SDLPAL WebAssembly 引擎和本地 `pal/` 中的 MKF、M.msg、Word.dat，不执行 Linux ARM 文件，不含 AVI 或原有个人存档。支持方向键、Enter 确定、Esc 菜单及屏幕按键。存档由桌面保存到 IndexedDB，卸载游戏会删除存档。需要支持 WebAssembly、DecompressionStream 的 WebView。

重打包：将 [SDLPAL Web 版本](https://github.com/sdlpal/demo/tree/c8ce7f1aba73f3c92709ff6a0d0c6b864c42e378) 的 `sdlpal.js` 和 `sdlpal.wasm`（本地命名 `api.wasm`）、[引擎源码](https://github.com/sdlpal/sdlpal/tree/df638445cbc14112a72e9d85ccbc0e43617caf7e) 的 `LICENSE` 和由 `pal/Logo.ico` 转换的 `icon.png` 放在同一目录，运行 `node tools/pack-pal.mjs <该目录>`。脚本校验引擎文件摘要并更新商店索引。引擎许可不涵盖游戏数据，公开推送前请确认有分发授权。

测试在线安装时，把 `apeshop/index.json` 和对应分类中的包一起用 Git 推送到 `main`，无需提交原始 `pal/`。刷新商店，确认状态不是“离线”，选择“游戏”并安装。安装后断网也可从桌面打开。

## 网络与校验

商店按 GitHub Raw、GitHub API、jsDelivr、gh-proxy.com 的顺序尝试获取目录，均不可用时回退到内置目录。状态栏标明目录来源，安装确认框标明包来源。第三方线路只请求此公开仓库的商店文件，不发送登录凭据。镜像可能有缓存延迟。

打包工具自动在目录项写入 `sha256`。下载后会核对摘要和元数据，不一致则换线。若目录也来自第三方，或旧目录没有摘要，单个镜像不能独立确认包内容，需要第二个来源提供相同的包或直接从官方或内置来源获取。摘要不是作者签名。

## 格式与接口

安装包是 UTF-8 JSON（编码后最大 100 MiB），含 `format: "ape/1"`、应用元数据、`icon`（PNG/JPEG/WebP 的 base64 Data URL）、`html`（整个 HTML 字符串）及可选的布尔值 `widget`。目录为 `{ "format": "ape/1", "apps": [...] }`，每项包含相同的 ID、名称、版本、简介和图标，以及相对路径 `file`、字节数 `size` 和 `sha256`。目录最多 200 项、512 KiB。虚拟 C 盘普通文件导入仍限制为 3 MiB，较大的 APE 直接进入安装流程，不占用 C 盘。

清单可用 `resources` 数组列出包内文本文件（HTML、CSS、JS、TXT、JSON）。运行时通过 `ape.resources[路径]` 获得字符串，应用负责渲染。参见 [浏览器示例](../examples/ape/browser)。

ID 为 2 至 63 位小写英文字母、数字、点或短横线，以字母开头。不要复用其他应用 ID；`winoid.html` 保留给本地 HTML 浏览器。名称、版本、简介上限分别为 48、24、240 个字符。

应用在独立的沙箱 iframe 中运行，无桌面 DOM 或原生桥访问权限。将 CSS 和 JavaScript 内联，图片、音频和字体使用 data URL。使用以下接口代替 localStorage：

APE 主窗口中的标准 `select`、颜色和日期时间输入由运行环境提供内嵌选择面板。应用可继续监听 `input`、`change`；点击取消或按返回键可关闭面板。文件选择仍由桌面文件管理器处理。

- `ape.lang`：`zh-CN` 或 `en`。`ape.state`：应用的 JSON 配置，初始 `{}`。`ape.save(object)` 全量替换，序列化后最多 65536 个字符。
- 清单中设置 `"widget": true` 后，主窗口可用 `ape.setWidget({enabled:true, x:400, y:30, width:260, height:130, opacity:90})`。支持部分更新；坐标和尺寸以桌面像素计，`opacity` 为 0–100 的背景不透明度，由插件自行绘制。`enabled:false` 移除插件。
- 插件复用同一 HTML，通过 `ape.widget` 判断是否为只读插件视图。`ape.layout` 为插件当前配置。监听 `window` 的 `apechange` 事件接收配置变化，`event.detail` 含变化的字段。
- `winoid.html` 在关联打开时通过 `ape.file` 收到 `{name, html, files}`，`files` 按相对路径保存文本或 `{base64}`。窗口复用时通过 `apechange` 接收新文件。
