#!/usr/bin/env python3
# -*- coding: utf-8 -*-
"""
LinBox 前缀模板包校验器（v8.3 · CI / 本地）
============================================

校验 make_prefix_pack.py（或设备端 PrefixPackWriter）产出的
prefix-pack.tar.zst / .tar.xz：

  1. 压缩流可解（魔数自适应：zstd / xz / gzip；不信任扩展名）+
     tar 条目全部可读；
  2. MANIFEST 可解析、mode ∈ {full, skeleton, component}；
  3. full 模式：三个注册表 hive 存在且以 "WINE REGISTRY" 头开始；
     skeleton 模式：hive 允许为最小占位；
     component 模式：drive_c.tar.xz + system.reg.xz/user.reg.xz 存在
     （directx.tar.xz 可选 —— arm64ec 设备端自动跳过）；
  4. 无 .wineserver / linboxmeta / .linbox-regtmp 运行时残留；
  5. full 模式 dosdevices 仅含相对 c:（z:/d:/e: 由设备端按本机环境重建）；
  6. full 模式 drive_c 内不含 system32 / syswow64（设备端 LayerDllSync
     现铺）；
  7. 体积与条目数报告。

用法：python3 tools/prefix-pack/verify_prefix.py <pack.tar.zst|pack.tar.xz>
退出码：0 通过 / 1 失败。
"""

import io
import json
import shutil
import subprocess
import sys
import tarfile

MANIFEST_NAME = ".prefix-pack-manifest.json"
FORBIDDEN_TOP = {".wineserver", "linboxmeta", ".linbox-regtmp"}
FORBIDDEN_DRIVE_C = {"system32", "syswow64"}
COMPONENT_HIVES = ("system.reg.xz", "user.reg.xz")


def sniff(path):
    with open(path, "rb") as fh:
        head = fh.read(6)
    if head[:6] == b"\xfd7zXZ\x00":
        return "xz"
    if head[:4] == b"\x28\xb5/\xfd":
        return "zstd"
    if head[:2] == b"\x1f\x8b":
        return "gzip"
    return "plain"


def open_pack_stream(pack):
    """魔数自适应打开压缩流（xz 内置 / zstd 三级回退 / gzip 内置）。"""
    kind = sniff(pack)
    if kind == "xz":
        import lzma
        return lzma.LZMAFile(open(pack, "rb"), "rb")
    if kind == "gzip":
        import gzip
        return gzip.open(pack, "rb")
    if kind == "plain":
        return open(pack, "rb")
    # zstd：zstandard 库 → ctypes libzstd → zstd CLI
    try:
        import zstandard
        dctx = zstandard.ZstdDecompressor()
        return dctx.stream_reader(open(pack, "rb"))
    except ImportError:
        pass
    try:
        import ctypes
        lib = ctypes.CDLL("libzstd.so.1")
        lib.ZSTD_getFrameContentSize.argtypes = [ctypes.c_void_p, ctypes.c_size_t]
        lib.ZSTD_getFrameContentSize.restype = ctypes.c_ulonglong
        lib.ZSTD_decompress.argtypes = [ctypes.c_void_p, ctypes.c_size_t, ctypes.c_void_p, ctypes.c_size_t]
        lib.ZSTD_decompress.restype = ctypes.c_size_t
        lib.ZSTD_isError.argtypes = [ctypes.c_size_t]
        lib.ZSTD_isError.restype = ctypes.c_uint
        raw = open(pack, "rb").read()
        src = ctypes.create_string_buffer(raw)
        size = lib.ZSTD_getFrameContentSize(src, len(raw))
        if size in (0xFFFFFFFFFFFFFFFF, 0xFFFFFFFFFFFFFFFE) or lib.ZSTD_isError(size):
            raise RuntimeError(f"zstd 帧大小未知（{size:#x}）—— pip install zstandard 后重试")
        dst = ctypes.create_string_buffer(int(size))
        rc = lib.ZSTD_decompress(dst, int(size), src, len(raw))
        if lib.ZSTD_isError(rc):
            raise RuntimeError(f"libzstd 解压失败（rc={rc}）")
        return io.BytesIO(dst.raw[:rc])
    except OSError:
        if not shutil.which("zstd"):
            raise RuntimeError("zstd 包需要 zstandard 库 / libzstd.so.1 / zstd CLI 之一")
        proc = subprocess.Popen(["zstd", "-dc", pack], stdout=subprocess.PIPE)
        return proc.stdout


def fail(msg):
    print(f"[verify_prefix] FAIL: {msg}")
    sys.exit(1)


def main():
    if len(sys.argv) != 2:
        print(__doc__)
        sys.exit(2)
    pack = sys.argv[1]

    try:
        zfh = open_pack_stream(pack)
        with tarfile.open(fileobj=zfh, mode="r|") as tar:
            names = []
            manifests = {}
            hives = {}
            while True:
                ti = tar.next()
                if ti is None:
                    break
                names.append(ti.name)
                if ti.name == MANIFEST_NAME:
                    manifests[ti.name] = tar.extractfile(ti).read().decode("utf-8")
                elif ti.name in ("user.reg", "system.reg", "userdef.reg"):
                    hives[ti.name] = tar.extractfile(ti).read(64).decode("utf-8", "replace")
    except Exception as e:  # noqa: BLE001
        fail(f"包不可读（{e}）")

    print(f"[verify_prefix] 条目总数：{len(names)}")

    # MANIFEST
    if MANIFEST_NAME not in manifests:
        fail(f"缺 {MANIFEST_NAME}")
    try:
        mf = json.loads(manifests[MANIFEST_NAME])
    except Exception as e:  # noqa: BLE001
        fail(f"MANIFEST 非合法 JSON：{e}")
    if mf.get("mode") not in ("full", "skeleton", "component"):
        fail(f"MANIFEST.mode 非法：{mf.get('mode')}")
    print(f"[verify_prefix] MANIFEST：mode={mf.get('mode')} wineSlot={mf.get('wineSlot')} "
          f"arch={mf.get('arch')} entries={mf.get('entries')}")

    # 运行时残留
    for n in names:
        top = n.split("/")[0]
        if top in FORBIDDEN_TOP:
            fail(f"包含运行时残留目录：{n}")

    mode = mf.get("mode")

    if mode == "component":
        # component 布局：drive_c.tar.xz + hive .xz；directx.tar.xz 可选
        for required in ("drive_c.tar.xz",) + COMPONENT_HIVES:
            if required not in names:
                fail(f"component 布局缺 {required}")
        extras = [n for n in names if not n.endswith((".tar.xz", ".reg.xz", MANIFEST_NAME))]
        if extras:
            fail(f"component 布局含未识别条目：{extras}")
        print(f"[verify_prefix] component 布局校验通过（{len(names)} 条目；"
              f"directx.tar.xz {'在包内（arm64ec 设备端自动跳过）' if 'directx.tar.xz' in names else '不在包内'}）")
        print(f"[verify_prefix] hive 头校验跳过（.xz 压缩态，设备端 PrefixAssetInflater 解压后即 hive）")
        return

    # full / skeleton：hive 校验
    for hive in ("user.reg", "system.reg"):
        if hive not in hives:
            if mode == "full":
                fail(f"full 模式缺 {hive}")
            else:
                print(f"[verify_prefix] WARN: skeleton 模式缺 {hive}（设备端补全）")
                continue
        if not hives[hive].startswith("WINE REGISTRY"):
            fail(f"{hive} 头不是 WINE REGISTRY：{hives[hive][:24]!r}")
    print(f"[verify_prefix] hive 头校验通过（{sorted(hives.keys())}）")

    # dosdevices
    dd = [n for n in names if n.startswith("dosdevices/") and n != "dosdevices/"]
    bad = [n for n in dd if n != "dosdevices/c:"]
    if bad:
        fail(f"dosdevices 含设备端应自建的条目：{bad}")
    if dd:
        print("[verify_prefix] dosdevices 校验通过（仅相对 c:）")

    # drive_c 内不应包含设备端现铺目录
    for n in names:
        top = n.split("/")[0]
        if top == "drive_c":
            second = n.split("/")[1] if "/" in n else ""
            if second in FORBIDDEN_DRIVE_C:
                fail(f"drive_c 内包含设备端现铺目录：{n}")

    print("[verify_prefix] 全部校验通过 ✓")


if __name__ == "__main__":
    main()
