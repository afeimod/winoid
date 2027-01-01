# LinBox v8 前缀架构（bionic wine 前缀构建与启动逻辑重制）

> 重制范围：**前缀构建**（`com.linbox.apps.containers.prefix`）与**启动逻辑**
> （`com.linbox.apps.containers.launch`）。参考 Bannerlator（Winlator 系）的
> prefixPack 模板模型，按 LinBox 的 bionic rootfs / 多槽位 wine / X11 显示栈
> 重新设计。旧实现（RootfsLauncher 2235 行单体 launch() + WineRegistry 2119 行
> + WineEnvironment 1511 行）全部退役。

---

## 1. 为什么重制

旧链路的前缀"构建"= 设备上现场跑完整 `wineboot -i/-u`：

| 旧链路问题 | 表现 |
| --- | --- |
| 分钟级构建 | 新容器首启 3~15 分钟，mono/gecko 弹窗等待用户确认 |
| 挂死面大 | 冻结的 wineserver 让客户端阻塞在 socket 握手；历史上堆了 4/8 分钟看门狗、暖启动探测、自动恢复等补丁 |
| 重复劳动 | 每个新容器、每次重装 wine 都从零跑一遍 wineboot，产出的前缀内容 99% 相同 |
| 单体不可维护 | 1600 行 launch() 内 20 个编号步骤互相穿插，v3.1.6~v7.0 的补丁注释层层叠叠 |

Bannerlator（The412Banner/Winlator 系 fork）验证了另一条路：**前缀模板
（prefixPack）解压即用** + `.update-timestamp` 与 `wine.inf` mtime 比对驱动
的**增量维护** —— 新容器秒开，wine 槽位变更才跑一次有界 wineboot。

## 2. 新架构总览

```
┌────────────────────────── 启动管线 LaunchPipeline（launch/） ──────────────────────────┐
│ Preflight → DriverPack → Environment → Display → Audio → ServerHygiene → Prefix →     │
│ Command → Exec                                                                          │
│ （每阶段独立文件、单一职责、决策行进会话日志；世代令牌防并发串扰）                          │
└────────────────────────────────────────────────────────────────────────────────────────┘
                                    │
                     PrefixStage ──► PrefixFactory.ensurePrefix
                                    │
┌────────────────────────── 前缀供给 prefix/ ────────────────────────────────────────────┐
│ ① 前缀就绪？──► .update-timestamp == wine.inf mtime ──► READY（零 wineboot，秒开）      │
│    │ 不一致 ──► PrefixMaintainer.updateIfStale：有界 wineboot -u（≤180s）              │
│    │                                                                                    │
│ ② 前缀缺失 ──► PrefixTemplateStore.locate（四级来源，先到先得）                          │
│    │   1. <wineDir>/prefix-pack.tar.zst          wine 槽位自带（用户打包随包）            │
│    │   2. 设备黄金模板 <WINE_OPT>/prefix-template/<指纹>/  本机 wineboot 成功后自动快照  │
│    │   3. /opt/prefix/pack/*.tar.zst             生态包通道（用户/发行版放入）            │
│    │   4. APK assets builtin/prefix/             内置兜底                                │
│    │   └─► 实例化：清场解压 → PrefixAssetInflater（组件化资产自解：drive_c/directx xz +
│    │        system/user 注册表 hive；arm64ec 跳过 directx）→ LayerDllSync（wine 层 PE 铺 system32/syswow64）           │
│    │        → PrefixLayout（dosdevices 盘符矩阵）→ 种子（EnableLUA 等）                 │
│    │        → mode=full：INSTANTIATED（免 wineboot）                                    │
│    │        → mode=skeleton：一次有界增量 wineboot 补全                                 │
│    │                                                                                    │
│ ③ 无模板 ──► PrefixFallbackBuilder：有界 wineboot（冒烟测试 + 2×15min + 静默看门狗     │
│              + 退出码解读）── 成功即 PrefixPackWriter 快照设备黄金模板                    │
│              （同 wine 指纹的下一个容器起免 wineboot —— 每个 wine 版本全量构建最多一次）  │
└────────────────────────────────────────────────────────────────────────────────────────┘
```

### 2.1 关键机制（Bannerlator 语义移植）

| 机制 | 来源语义 | LinBox 实现 |
| --- | --- | --- |
| `.update-timestamp` 戳 | wineboot 的 update_timestamp() 同款判定：文件记录 wine.inf mtime（秒），"disable" 可整体退出 | `PrefixMaintainer.readStamp/writeStamp` |
| 有界增量更新 | wineboot -h + ntdll 内建 --init 派生（180s + wineserver 自行退出刷注册表 30s + mscoree=d 尾部追加压 Mono 弹窗） | `PrefixMaintainer.updateIfStale`（LinBox 用标准 `wineboot -u` 直跑，不依赖定制 wine） |
| wine 层 PE 铺设 | copyLayerDlls：arm64ec←aarch64-windows→system32、其余←x86_64-windows、i386→syswow64；创建期跳过已存在 / 刷新期仅覆盖 "Wine builtin DLL" 内置桩；跳 tabtip.exe、icu.dll | `LayerDllSync`（指纹标记幂等） |
| 前缀模板包 | prefixPack.txz 随 wine 层分发 | `prefix-pack.tar.zst` + `.prefix-pack-manifest.json`（四级来源；v8.3 组件化布局：包内 drive_c.tar.xz/directx.tar.xz/注册表 hive.xz，实例化后 PrefixAssetInflater 自动解压，arm64ec 跳过 directx） |
| 设备侧差异化 | xuser-<id> 软链切换 | LinBox 沿用每容器独立 WINEPREFIX（容器目录即隔离），dosdevices/注册表种子在实例化与每次启动时幂等落位 |

### 2.2 启动管线九阶段（与旧链路步骤对照）

| 阶段 | 职责 | 旧步骤 |
| --- | --- | --- |
| `PreflightStage` | conf 统一源、wine 解析（含布局自愈/探测补丁）、补丁状态指引、home 乱码隔离 | 0 / 1 / 3.5 |
| `DriverPackStage` | 驱动 tar 物化（zink/wined3d/dxvk/fexcore/vkd3d12/d7d8）、wrapper/turnip 槽位安装与**激活计划验证**（glibc/非 ELF/缺依赖逐条点名回退 Mesa） | 0 / 0.2 / 0.5 / 6a |
| `EnvironmentStage` | **WineEnvBuilder 分层装配**（层序即优先级，每层一行日志） | 2 / 3 / 6 / 6b / 6c |
| `DisplayStage` | X11 就绪 + 显示模式握手 | 4 / 7.5 |
| `AudioStage` | pulse / alsa 桥 / off | 7 |
| `ServerHygieneStage` | wineserver 暖启动探测 + 三段式清理 | 5 |
| `PrefixStage` | wine 本地化 → **PrefixFactory 供给** → postChain（生态资产/注册表卫生/布局种子/DXVK/函数库）→ -f 虚拟桌面注册表 → tabtip 快路径净化 → 尾部环境层（tuning+user 恒最后） | 3.6 / 7.6 / 8-11 |
| `CommandStage` | 外部存储零拷贝直读、仙剑四兼容、命令特判（wine/wineserver/wineboot/包桌）、taskset 亲和、工作目录 | 12 |
| `ExecStage` | 直 exec、前缀会话滚动静默看门狗（4min 取证 / 8min 自动恢复）、tabtip 扫杀、F5、onExit 续链 | 12b / 13 |

环境层序（`WineEnvBuilder.SESSION_LAYERS`）：

```
base（rootfs 白名单 + WINEPREFIX）
→ gpu（Mesa/gallium auto 分层探测）
→ vulkan-icd（用户驱动激活：ICD + LD_LIBRARY_PATH 前插 + adrenotools 四件套 + zink 联动）
→ box64（DYNAREC 四档 + x86_64-bionic 闭包路径）
→ wine-compat（WINEESYNC/WINELOADERNOEXEC/WRITEWATCH + HODLL/HODLL64）
→ fex-preset（arm64ec 线 FEX_* + ~/.fex-emu/Config.json 双通道）
→ perf-baseline（mailbox 呈现 + DXVK 异步 + WINEDEBUG=-all，全 putIfAbsent）
→ dxvk（D3D/DXGI 全家 native,builtin）
→ opt-conf（/opt 生态 source 语义 + MIDI 音色库）
[PrefixStage 尾部] → tuning+user（帧率/Unity/MangoHud/核心集 + 用户 env= 恒最高优先）
```

### 2.3 模块对照表（旧 → 新）

| 旧（launcher/） | 新 | 说明 |
| --- | --- | --- |
| `RootfsLauncher.kt`（2235 行） | `launch/LaunchPipeline.kt` + `launch/WineSessionManager.kt` + `launch/stages/*`（9 文件）+ 稳定门面 `launcher/RootfsLauncher.kt`（薄层） | 门面保持全部公开 API，12+ UI 调用点零改动 |
| `WineEnvironment.kt`（1511 行） | `launch/env/EnvSupport.kt`（基础层内容）+ `launch/env/WineEnvBuilder.kt`（层序编排） | 外部 6 文件调用点已改指 EnvSupport |
| `WineRegistry.kt`（2119 行） | `prefix/PrefixRegistrySeeder`（种子：modeset/VD/DllOverrides/Audio/EnableLUA/现代化外观/tabtip）<br>`prefix/PrefixMaintainer`（戳管理 + 增量更新 + 注册表卫生 + AppDefaults 清洗）<br>`prefix/PrefixImport`（regedit 直导回退）<br>`prefix/OptPrefixAssets`（/opt/prefix 生态注入） | 拆分后单一职责；零外部代码引用残留 |
| （新增） | `prefix/PrefixTemplateStore` / `PrefixLayout` / `LayerDllSync` / `PrefixFallbackBuilder` / `PrefixPackWriter` / `PrefixFactory` | 模板化供给核心 |

## 3. 模板包制作（v8.4：CI 三件套构建 + 用户自打包双通道）

> v8.2 的 CI 现场 wineboot 构建链曾于 v8.3 退役（实测 arm64ec 产物 0KB）。
> **v8.4 已修复根因并恢复 CI 构建**（接口断裂 / arm64ec 加载链 / 无头
> wineboot / binfmt 自检逐项修复，见 `V8.4-CHANGES.md`），工具拆为三件套
> 各司其职：

```text
tools/prefix-pack/
├── build_prefix.py          # 构建：无头 wineboot -u + 环境组装（设备端
│                             # EnvSupport 同源：rootfs usr/lib → wine lib
│                             # → /system/lib64）+ 布局修复 + 产物验收
├── make_prefix_pack.py      # 打包：full / component 布局（零 wineboot）
├── verify_prefix.py         # 校验：三 mode 契约 + 魔数自适应解流
└── extract_android_system.py # CI 辅件：Android API29 镜像提取真 bionic
                              # 运行时（linker64 + /system/lib64 + /apex）
```

**通道 A —— CI 一键构建**（`build-prefix-pack.yml`，默认 both 双布局）：
下载 wine / rootfs 发行包 → Android 镜像提 bionic → qemu 冒烟硬门禁 →
`build_prefix.py` 无头 wineboot（arm64ec 经 qemu-aarch64-static，x86_64
原生）→ `make_prefix_pack.py` 打 full（`--keep-stamp` 秒开）+ component
（arm64ec 不带 directx）→ `verify_prefix.py` → 三布局发行产物。

**通道 B —— 用户自打包现成前缀**（设备黄金模板 / 手工前缀）：

```bash
# full 布局（推荐：前缀树整包，秒开模板）
python3 tools/prefix-pack/make_prefix_pack.py \
    --prefix /path/to/a/working/prefix \
    --wine-slot wine-10.10-x86_64 --arch x86_64 \
    --output out/prefix-pack.tar.zst

# component 布局（两个 xz + 注册表 hive；arm64ec 设备端自动跳过 directx）
python3 tools/prefix-pack/make_prefix_pack.py \
    --prefix /path/to/a/working/prefix \
    --layout component --directx /opt/prefix/directx.tar.xz \
    --wine-slot hangover-arm64ec --arch aarch64 \
    --output out/prefix-pack.tar.zst

python3 tools/prefix-pack/verify_prefix.py out/prefix-pack.tar.zst
```

- 排除规则与设备端 `PrefixPackWriter` 逐字对齐（.wineserver/linboxmeta/
  regtmp、drive_c 的 system32/syswow64、arm64ec-skip 标记不进模板）；
- 输出 `.tar.zst`（zstandard 库或 zstd CLI）或 `.tar.xz`（内置 lzma 零依赖）；
- 组件化布局 = 用户定稿格式（"那两个 xz 和 system 以及 user 注册表"）；
- 分发落位（任选）：wine 槽位根 `prefix-pack.tar.zst` / 解压到
  `rootfs/opt/prefix/pack/` / 设备黄金模板目录。

设备端自举（无需打包）：首个容器 wineboot 成功 → `PrefixPackWriter` 自动
快照设备黄金模板 → 同 wine 指纹的后续容器全部秒开。

## 4. 行为兼容性

- **会话日志格式**：会话头/决策行/退出码行与旧版对齐（前缀窗口、UI 无感）。
- **前缀语义**：容器目录布局、dosdevices 盘符矩阵（z:→rootfs 红线）、
  /opt 生态、DXVK/函数库/本地化种子链全部保留，仅执行顺序按管线整理。
- **门面 API**：`RootfsLauncher` 全部公开符号保留（@Deprecated 引导新调用方）。
- **回退兜底**：模板四级全缺时走与旧版同防线的 wineboot 回退（冒烟/看门狗/
  重试/退出码解读），失败不硬中止（wine 首进程内建初始化 + postChain 重跑
  双兜底 —— 与旧链路一致）。

## 5. 目录导览

```
app/src/main/java/com/linbox/apps/containers/
├── launch/
│   ├── LaunchPipeline.kt        # 管线编排 + PipelineContext + 阶段接口
│   ├── WineSessionManager.kt    # 会话簿记（世代令牌/日志环形/前缀构建流）
│   ├── env/
│   │   ├── EnvSupport.kt        # 基础环境内容（原 WineEnvironment 基础设施）
│   │   └── WineEnvBuilder.kt    # 分层装配器 + 11 个环境层
│   └── stages/                  # 九阶段（每文件一阶段）
└── prefix/
    ├── PrefixFactory.kt         # 供给编排（三级：就绪/模板/回退）
    ├── PrefixTemplateStore.kt   # 四级模板来源 + 指纹 + 清单
    ├── PrefixAssetInflater.kt   # 组件化资产自解（两个 xz + 注册表 hive；arm64ec 跳过 directx）
    ├── PrefixMaintainer.kt      # .update-timestamp 戳 + 增量 wineboot + 注册表卫生
    ├── PrefixLayout.kt          # dosdevices 盘符矩阵 + 目录骨架
    ├── LayerDllSync.kt          # wine 层 PE 铺设（Bannerlator copyLayerDlls 语义）
    ├── PrefixRegistrySeeder.kt  # 注册表种子（JSON 直写，零 wine 进程）
    ├── PrefixFallbackBuilder.kt # 无头 wineboot 回退 + 冒烟 + 挂死取证（v8.3 零 X11）
    ├── PrefixPackWriter.kt      # 设备黄金模板快照（tar.zst）
    ├── PrefixImport.kt          # regedit 直导回退通道
    └── OptPrefixAssets.kt       # /opt/prefix 生态资产注入（arm64ec 仅跳 directx）
```
