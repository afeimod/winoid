# v10 变更说明 —— /opt/prefix 注册表导入改安卓原生（注册到 wine 的两条正道）

对应提交诉求：`system` 和 `user` 注册表注册不应再走"拼文件 + 拉起
`wine regedit` 客户端"的旧链路 —— 设备实测**卡了几分钟都没成**（冻结
wineserver 使客户端永久阻塞在 socket 握手，180s 限时只是截断，注册表
一个键都没进去）。用户定稿："注册到 wine，可以用安卓原生注册，也可以
调用 wine 的注册表编辑器直接注册。"

## 一、病灶（旧链路 ④b，v3.3.40 ~ v9.x）

```
/opt/prefix/{user,system,fix-services}.reg
   → normalizeRegForBionic 规范化
   → 三文件拼成 <prefix>/.linbox-regtmp/opt-prefix-merged.reg
   → 拉起单个 `wine regedit /S merged.reg` 客户端进程（180s 限时）
```

- wineboot 刚结束时容器里常有**冻结/残留的 wineserver**（bionic 会话
  被 Android 冻结、tabtip 拖挂等的遗产）—— regedit 客户端 `connect()`
  成功后阻塞在握手 `receive_fd()` 上：无输出、无退出码；
- v8.3 的 180s 限时让构建链"能走下去"，但导入零键进入（超时强杀时
  server 还没处理到注册表写入），且每次构建白等 3 分钟；
- "三合一"拼接还引入格式耦合：三个文件的头行/编码差异要在拼接层
  抹平，任一文件异常污染整批。

## 二、新链路（v10，两条正道）

### 主通道：安卓原生注册（零 wine 进程，永无挂死面）

新增 `launcher/RegFileRegistry.kt` —— .reg 文件本机解析引擎：

| 能力 | 说明 |
| --- | --- |
| 三格式自适应 | `Windows Registry Editor Version 5.00` / `REGEDIT4`（绝对路径 `[HKEY_CURRENT_USER\…]`）与 `WINE REGISTRY Version 2`（相对路径 `[Software\\Wine\\…]` + `;; All keys relative to` 注释/文件名归属）逐段识别，无需整文件定格式 |
| 编码探测 | UTF-16LE(BOM/无 BOM) / UTF-8(BOM) / ANSI；UTF-16BE 拒绝（wine regedit 同款） |
| 值类型全量 | sz / expand_sz(`hex(2)`+`str(2)`) / multi_sz(`hex(7)`+`str(7)`) / dword / qword(`hex(b)`) / binary / none / `@=` 默认值 / `"名"=-` 删值 / 未知 `hex(N)` 按二进制保真 |
| 折行续行 | 奇数尾部反斜杠 = hex 续行（偶数 = 字符串转义反斜杠，不误拼） |
| 转义 | `\\`、`\"`、`\xHH`（wine server/registry.c 同源；中文多字节序列无损往返） |
| 段路由 | HKCU→user.reg；HKLM→system.reg；HKCR→system.reg(Software\Classes)；HKU\.Default→userdef.reg；HKU\S-1-…→user.reg(剥 SID)；HKCC→HKLM 硬件配置档；DYN_DATA 跳过记录 |
| 删段 | `[-HKEY…]` → 整棵键树删除（见三） |

解析产物即 [JsonRegistry] schema 的 JSON 编辑数组，汇成**一批**经
`JsonRegistry.apply` 单次直写前缀注册表（内部先收尾 wineserver 再
直写，与 App 全部既有注册表写入同通路）：

```
user.reg + system.reg + fix-services.reg
   → RegFileRegistry.parseToEdits（逐文件，互相隔离）
   → 合并为一批 JSON 编辑（顺序 user → system → fix-services，同 startwine）
   → JsonRegistry.apply 单次直写（一次 wineserver 收尾 + 一次落盘）
```

### 回退通道：直接调用 wine 的注册表编辑器（仅解析失败的文件）

`WineRegistry.regeditDirectImport` —— 逐文件 `wine regedit /S`：

1. **导入前先收尾 wineserver**（三段式 -k 优雅落盘 → -w 等锁 → 冻结
   守护按 pid SIGKILL 硬清）—— 旧链路挂死的直接载体就此根除，握手
   对象必然是全新健康的 server；
2. `WINEDEBUG=-all` 静默；90s 限时（异常可截断，绝不拖死构建链）；
3. 导入后再收尾一次 server（regedit 经 server 写入，内存缓存落盘）。

触发条件：文件本机解析失败（`failure != null`，如 UTF-16BE / 完全
无法识别的内容）或 JSON 直写异常 —— 正常生态包永远走主通道。

## 三、JsonRegistry.removeSection 子树语义

wine regedit 的 `[-HKEY\A]` 删的是**整棵键树**（A 及其全部子键）。
旧 removeSection 只删路径恰好等于 A 的段，子键段会残留成孤儿。
v10 起段路径等于 `A` 或以 `A\` 起始的段一并删除；既有调用点
（虚拟桌面 Desktops / 组件 CLSID 实例键）删除的键均无子键，行为不变。

## 四、终端侧脚本同步

`linbox-wine`（assets 与 rootfs 两份）的
`bootstrap_opt_prefix` 注册表导入补 `/S` —— 旧调用无 /S 时 wine
regedit 弹确认框（要 X 画面、等人点确认，无人值守即挂死）；
/S = 静默导入，与 App 侧同款语义。

## 五、验收口径

- 构建前缀窗口日志：
  - 主通道：`导入注册表(安卓原生): N 个文件 / X 段 / Y 值 → 前缀注册表直写 ✓（零 wine 进程）`
  - 回退通道：`regedit 直导: <文件名>（先收尾 wineserver，再 wine regedit /S 静默导入）`
- 效果：注册表导入从"3 分钟超时零键进入"变为毫秒级原生直写；不依赖
  wineserver 存活状态，冻结 server 不再阻塞构建链。

## 涉及文件

- `app/src/main/java/com/linbox/apps/containers/launcher/RegFileRegistry.kt`（新增）
- `app/src/main/java/com/linbox/apps/containers/launcher/WineRegistry.kt`
  （④b 重写 + regeditDirectImport + 类 KDoc）
- `app/src/main/java/com/linbox/apps/containers/launcher/JsonRegistry.kt`
  （removeSection 子树语义）
- `app/src/main/assets/linbox/scripts/linbox-wine`（regedit /S）
- `rootfs/projects/linbox-container/linbox-wine`（regedit /S）
