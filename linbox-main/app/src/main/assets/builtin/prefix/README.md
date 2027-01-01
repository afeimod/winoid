# builtin/prefix —— APK 内置前缀模板（v8 前缀架构四级来源之四）

此目录用于放置**内置前缀模板包** `prefix-pack.tar.zst`（骨架级或完整级）。
默认仓库**不携带**该二进制（App 端 `PrefixTemplateStore.locate` 探测到资产
缺失时自动跳过该来源，不影响任何功能）。

## 何时需要放

- 出厂即要求"首容器秒开"的发行版：放入 CI 产物（`build-prefix-pack`
  工作流的 `linbox-prefix-pack-*.tar.zst`，skeleton 级即可，约 1~5MB；
  full 级 30~80MB）。
- 体积敏感的发行版：不放。设备端会在首个容器 wineboot 成功后自动快照
  **设备黄金模板**（`rootfs/usr/opt/prefix-template/<指纹>/`），同 wine
  版本的后续容器全部秒开 —— 自举，无需内置。

## 包格式约定

```
prefix-pack.tar.zst（tar 路径相对前缀根）
├── system.reg / user.reg / userdef.reg   # WINE REGISTRY Version 2 头
├── .update-timestamp                      # wine.inf mtime（秒）；缺失=首启增量 wineboot
├── .prefix-pack-manifest.json             # {format,wineSlot,wineInfMtime,arch,mode,entries,...}
├── dosdevices/c:                          # 仅相对链接（z:/d:/e: 设备端按本机重建）
├── drive_c/…                              # 不含 system32/syswow64（设备端 LayerDllSync 现铺）
└── （禁止：.wineserver/ linboxmeta/ .linbox-regtmp/）
```

生成与校验：

```
python3 tools/prefix-pack/make_prefix_pack.py --wine-dir <槽位> --arch x86_64 --output prefix-pack.tar.zst --mode skeleton
python3 tools/prefix-pack/verify_prefix.py prefix-pack.tar.zst
```

完整架构说明见 `docs/prefix-architecture.md`。
