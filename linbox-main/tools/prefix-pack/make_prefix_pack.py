#!/usr/bin/env python3
# -*- coding: utf-8 -*-
r"""
LinBox 前缀模板包打包器（v8.3 重制 · 零 wineboot / 零 X11 / 零 qemu）
======================================================================

v8.3 定稿（用户："构建前缀模板包为何还是老的构建方式啊，后面不用了，
我自己打进模板包就行了"）—— **不再在 CI/本机上现场跑 wineboot 构建前缀**
（v8.2 的 qemu + Android 系统镜像 + wineboot 全链退役），改为把一个
**现成的可用前缀**（设备黄金模板 / 用户自己跑好的前缀）直接打包：

  * full 布局（默认）—— 前缀目录树整包 tar.zst（排除规则与设备端
    PrefixPackWriter 逐字对齐：.wineserver/linboxmeta/regtmp 排除、
    drive_c 的 system32/syswow64 排除 —— 设备端 LayerDllSync 从 wine
    层现铺、dosdevices 符号链接保真），附 .prefix-pack-manifest.json；
  * component 布局 —— 用户描述的组件化格式（"那两个 xz 和 system
    以及 user 注册表"）：包内是
      drive_c.tar.xz / directx.tar.xz / system.reg.xz / user.reg.xz
    （+ 可选 userdef.reg.xz）。设备端 PrefixAssetInflater 在模板实例化
    后自动解压（arm64ec 形态自动跳过 directx.tar.xz —— x86 预置件）。

两种布局设备端 (App v8.3) 均可直接消费：放进 wine 槽位根、
rootfs/opt/prefix/pack/、或设备黄金模板目录皆可（见
PrefixTemplateStore.locate 四级来源）。

用法：
  # full 布局（推荐：秒开模板）
  python3 tools/prefix-pack/make_prefix_pack.py \
      --prefix /path/to/a/working/prefix \
      --wine-slot wine-10.10-x86_64 --arch x86_64 \
      --output out/prefix-pack.tar.zst

  # component 布局（两个 xz + 注册表 hive）
  python3 tools/prefix-pack/make_prefix_pack.py \
      --prefix /path/to/a/working/prefix \
      --layout component --directx /opt/prefix/directx.tar.xz \
      --wine-slot hangover-arm64ec --arch aarch64 \
      --output out/prefix-pack.tar.zst

依赖：zstandard（pip install zstandard）或 zstd CLI（--output *.tar.zst）；
      *.tar.xz 输出用 Python 内置 lzma，零外部依赖。
校验：python3 tools/prefix-pack/verify_prefix.py <pack>
"""

import argparse
import io
import json
import lzma
import os
import shutil
import subprocess
import sys
import tarfile
import time

MANIFEST_NAME = ".prefix-pack-manifest.json"
STAMP_NAME = ".update-timestamp"

# 打包排除（与设备端 PrefixPackWriter / v8.2 CI 版逐字对齐）
EXCLUDE_TOP = {
    ".wineserver", "linboxmeta", ".linbox-regtmp", "system.reg.lock",
    ".linbox-staged-apk-pack.tar.zst", MANIFEST_NAME, STAMP_NAME,
}
EXCLUDE_DRIVE_C = {"system32", "syswow64"}  # 设备端 LayerDllSync 从 wine 层现铺

# arm64ec 跳过标记（与设备端 PrefixAssetInflater.ARM64EC_SKIP_SUFFIX 一致）
ARM64EC_SKIP_SUFFIX = ".arm64ec-skip"


def log(msg):
    print(f"[make_prefix_pack] {msg}", flush=True)


def die(msg):
    print(f"[make_prefix_pack] FAIL: {msg}", flush=True)
    sys.exit(1)


# ----------------------------------------------------------------------
# 压缩流：zstandard 库 → zstd CLI → 报错（xz 走内置 lzma）
# ----------------------------------------------------------------------

class _ZstdLibStream:
    """zstandard 库流（优先）。"""

    def __init__(self, path, level):
        import zstandard as zstd  # noqa: PLC0415
        self.fh = open(path, "wb")
        self.cctx = zstd.ZstdCompressor(level=level)
        self.writer = None

    def __enter__(self):
        self.writer = self.cctx.stream_writer(self.fh)
        return self.writer.__enter__()

    def __exit__(self, *exc):
        rc = self.writer.__exit__(*exc)
        self.fh.close()
        return rc


class _ZstdCliStream:
    """zstd CLI 流（zstandard 库缺失时兑底；退出时等进程收尾防截断）。"""

    def __init__(self, path, level):
        zstd_cli = shutil.which("zstd")
        if not zstd_cli:
            die("需要 zstandard 库（pip install zstandard）或 zstd CLI 才能 output *.tar.zst")
        self.proc = subprocess.Popen(
            [zstd_cli, "-", f"-{level}", "-T0", "-o", path],
            stdin=subprocess.PIPE,
        )

    def __enter__(self):
        return self.proc.stdin

    def __exit__(self, *exc):
        self.proc.stdin.close()
        rc = self.proc.wait()
        if rc != 0:
            die(f"zstd CLI 退出码 {rc}（输出可能不完整）")
        return False


class _XzStream:
    """内置 lzma 流（零外部依赖）。"""

    def __init__(self, path, preset=6):
        import lzma  # noqa: PLC0415
        self.fh = open(path, "wb")
        self.xz = lzma.LZMAFile(self.fh, "wb", preset=preset)

    def __enter__(self):
        return self.xz

    def __exit__(self, *exc):
        rc = self.xz.__exit__(*exc)
        self.fh.close()
        return rc


def open_stream_for(path, level):
    if path.endswith((".tar.xz", ".txz")):
        return _XzStream(path)
    try:
        return _ZstdLibStream(path, level)
    except ImportError:
        return _ZstdCliStream(path, level)


# ----------------------------------------------------------------------
# full 布局：前缀目录树整包
# ----------------------------------------------------------------------

def build_full(prefix_dir, output, zstd_level, wine_slot, arch, wine_inf,
              keep_stamp=False):
    exclude_top = set(EXCLUDE_TOP)
    if keep_stamp:
        # CI 产物：保留 .update-timestamp（tar 保真 mtime —— 与同源 wine
        # 槽位配对安装时设备端 PrefixMaintainer 判定戳一致，跳过增量
        # wineboot，真秒开；wine 换代安装则照常走增量补全，两全）。
        exclude_top.discard(STAMP_NAME)
    entries = 0
    with open_stream_for(output, zstd_level) as comp:
        with tarfile.open(fileobj=comp, mode="w|", format=tarfile.GNU_FORMAT) as tar:
            def walk(dir_path, base):
                nonlocal entries
                for name in sorted(os.listdir(dir_path)):
                    if base == "" and name in exclude_top:
                        continue
                    if base == "drive_c/" and name in EXCLUDE_DRIVE_C:
                        continue
                    if name.endswith(ARM64EC_SKIP_SUFFIX):
                        continue  # arm64ec 跳过标记不进模板
                    full = os.path.join(dir_path, name)
                    arc = base + name
                    if os.path.islink(full):
                        ti = tarfile.TarInfo(arc)
                        ti.type = tarfile.SYMTYPE
                        ti.linkname = os.readlink(full)
                        ti.mtime = int(os.lstat(full).st_mtime)
                        tar.addfile(ti)
                        entries += 1
                    elif os.path.isdir(full):
                        ti = tarfile.TarInfo(arc + "/")
                        ti.type = tarfile.DIRTYPE
                        ti.mode = 0o755
                        ti.mtime = int(os.lstat(full).st_mtime)
                        tar.addfile(ti)
                        walk(full, arc + "/")
                    elif os.path.isfile(full):
                        tar.add(full, arcname=arc, recursive=False)
                        entries += 1

            walk(prefix_dir, "")

            # MANIFEST（mode 判定：双 hive 齐 = full，否则 skeleton）
            mode = "full" if (
                os.path.isfile(os.path.join(prefix_dir, "system.reg")) and
                os.path.isfile(os.path.join(prefix_dir, "user.reg"))
            ) else "skeleton"
            mf = {
                "format": 1,
                "wineSlot": wine_slot,
                "wineInfMtime": (int(os.path.getmtime(wine_inf))
                                 if wine_inf and os.path.isfile(wine_inf) else 0),
                "arch": arch,
                "mode": mode,
                "createdAt": int(time.time() * 1000),
                "appVersion": "ci-make-prefix-pack-v8.3",
                "entries": entries,
                "source": "packed-existing-prefix",
            }
            ti = tarfile.TarInfo(MANIFEST_NAME)
            data = json.dumps(mf, ensure_ascii=False, indent=2).encode("utf-8")
            ti.size = len(data)
            ti.mtime = int(time.time())
            tar.addfile(ti, io.BytesIO(data))
    log(f"full 布局打包完成：{entries} 个条目 → {output}（mode={mf['mode']}）")
    return 0


# ----------------------------------------------------------------------
# component 布局：两个 xz + 注册表 hive
# ----------------------------------------------------------------------

def xz_compress_bytes(data, preset=6):
    return lzma.compress(data, preset=preset)


def build_component(prefix_dir, output, zstd_level, wine_slot, arch, wine_inf,
                    directx_path):
    # ① drive_c.tar.xz（drive_c 树 - system32/syswow64）
    drive_c = os.path.join(prefix_dir, "drive_c")
    if not os.path.isdir(drive_c):
        die(f"前缀缺 drive_c 目录：{drive_c}")
    buf = io.BytesIO()
    n_entries = 0
    with tarfile.open(fileobj=buf, mode="w|", format=tarfile.GNU_FORMAT) as tar:
        def walk(dir_path, base):
            nonlocal n_entries
            for name in sorted(os.listdir(dir_path)):
                if name in EXCLUDE_DRIVE_C and base == "":
                    continue
                full = os.path.join(dir_path, name)
                arc = base + name
                if os.path.islink(full):
                    ti = tarfile.TarInfo(arc)
                    ti.type = tarfile.SYMTYPE
                    ti.linkname = os.readlink(full)
                    ti.mtime = int(os.lstat(full).st_mtime)
                    tar.addfile(ti)
                    n_entries += 1
                elif os.path.isdir(full):
                    ti = tarfile.TarInfo(arc + "/")
                    ti.type = tarfile.DIRTYPE
                    ti.mode = 0o755
                    ti.mtime = int(os.lstat(full).st_mtime)
                    tar.addfile(ti)
                    walk(full, arc + "/")
                elif os.path.isfile(full):
                    tar.add(full, arcname=arc, recursive=False)
                    n_entries += 1

        walk(drive_c, "")
    drive_c_xz = xz_compress_bytes(buf.getvalue())
    log(f"drive_c.tar.xz 生成：{n_entries} 条目，{len(drive_c_xz) / 1048576:.1f}MiB")

    # ② directx.tar.xz（可选：--directx 指定现成归档或目录）
    directx_xz = None
    if directx_path:
        if os.path.isfile(directx_path):
            with open(directx_path, "rb") as fh:
                directx_xz = fh.read()
            log(f"directx 归档内嵌：{directx_path}（{len(directx_xz) / 1048576:.1f}MiB）")
        elif os.path.isdir(directx_path):
            buf2 = io.BytesIO()
            with tarfile.open(fileobj=buf2, mode="w|", format=tarfile.GNU_FORMAT) as tar:
                for name in sorted(os.listdir(directx_path)):
                    full = os.path.join(directx_path, name)
                    if os.path.isfile(full):
                        tar.add(full, arcname=name, recursive=False)
            directx_xz = xz_compress_bytes(buf2.getvalue())
            log(f"directx.tar.xz 生成：{len(directx_xz) / 1048576:.1f}MiB")

    # ③ 注册表 hive xz
    hives = {}
    for hive in ("system.reg", "user.reg", "userdef.reg"):
        p = os.path.join(prefix_dir, hive)
        if os.path.isfile(p):
            with open(p, "rb") as fh:
                hives[hive] = xz_compress_bytes(fh.read())
            log(f"{hive}.xz 生成：{len(hives[hive]) / 1024:.0f}KiB")
    if "system.reg" not in hives or "user.reg" not in hives:
        die("前缀缺 system.reg / user.reg（component 布局要求双 hive 齐）")

    # ④ 外层 tar（zstd 或 xz 按扩展名）+ MANIFEST
    mf = {
        "format": 1,
        "wineSlot": wine_slot,
        "wineInfMtime": (int(os.path.getmtime(wine_inf))
                         if wine_inf and os.path.isfile(wine_inf) else 0),
        "arch": arch,
        "mode": "component",
        "createdAt": int(time.time() * 1000),
        "appVersion": "ci-make-prefix-pack-v8.3",
        "componentFiles": ["drive_c.tar.xz"] +
                          (["directx.tar.xz"] if directx_xz else []) +
                          [f"{k}.xz" for k in ("system.reg", "user.reg", "userdef.reg")
                           if k in hives],
        "source": "packed-existing-prefix",
    }
    with open_stream_for(output, zstd_level) as comp:
        with tarfile.open(fileobj=comp, mode="w|", format=tarfile.GNU_FORMAT) as tar:
            def add_bytes(name, data):
                ti = tarfile.TarInfo(name)
                ti.size = len(data)
                ti.mtime = int(time.time())
                tar.addfile(ti, io.BytesIO(data))

            add_bytes("drive_c.tar.xz", drive_c_xz)
            if directx_xz:
                add_bytes("directx.tar.xz", directx_xz)
            for hive, data in hives.items():
                add_bytes(f"{hive}.xz", data)
            add_bytes(MANIFEST_NAME, json.dumps(mf, ensure_ascii=False, indent=2).encode("utf-8"))
    log(f"component 布局打包完成 → {output}（"
        f"drive_c.xz + {'directx.xz + ' if directx_xz else ''}{len(hives)} 个注册表 hive）")
    log("设备端：模板实例化后 PrefixAssetInflater 自动解压（arm64ec 自动跳过 directx.tar.xz）")
    return 0


# ----------------------------------------------------------------------
# main
# ----------------------------------------------------------------------

def main():
    ap = argparse.ArgumentParser(
        description="LinBox 前缀模板包打包器（v8.3：打包现成前缀，零 wineboot）",
        formatter_class=argparse.RawDescriptionHelpFormatter,
        epilog=__doc__,
    )
    ap.add_argument("--prefix", required=True,
                    help="现成可用前缀目录（含 system.reg/user.reg/drive_c）")
    ap.add_argument("--wine-slot", default="",
                    help="wine 槽位名（写进 MANIFEST，如 wine-10.10-x86_64 / hangover-arm64ec）")
    ap.add_argument("--arch", default="auto", choices=["auto", "x86_64", "aarch64"],
                    help="目标架构（auto = 按槽位名/前缀 userdef 探测）")
    ap.add_argument("--wine-inf", default=None,
                    help="wine.inf 路径（mtime 写进 MANIFEST；默认不写）")
    ap.add_argument("--layout", default="full", choices=["full", "component"],
                    help="full=前缀树整包（默认）；component=两个 xz + 注册表 hive")
    ap.add_argument("--directx", default=None,
                    help="component 布局的 directx 内容（现成 tar.xz 文件或目录；省略则包内无 directx.tar.xz）")
    ap.add_argument("--output", required=True,
                    help="输出包路径（.tar.zst 或 .tar.xz）")
    ap.add_argument("--zstd-level", type=int, default=10,
                    help="zstd 压缩级别（默认 10）")
    ap.add_argument("--keep-stamp", action="store_true",
                    help="full 布局保留 .update-timestamp（默认排除，与设备端"
                         "PrefixPackWriter 对齐；CI 配对发行建议开启）")
    args = ap.parse_args()

    if not os.path.isdir(args.prefix):
        die(f"--prefix 目录不存在：{args.prefix}")
    if not os.path.isfile(os.path.join(args.prefix, "system.reg")):
        die(f"前缀缺 system.reg（不是可用前缀）：{args.prefix}")

    arch = args.arch
    if arch == "auto":
        slot = (args.wine_slot or "").lower()
        if "arm64" in slot or "aarch64" in slot or "hangover" in slot:
            arch = "aarch64"
        else:
            arch = "x86_64"
        log(f"arch=auto → {arch}（按槽位名推断；可用 --arch 显式指定）")

    if args.layout == "full":
        sys.exit(build_full(args.prefix, args.output, args.zstd_level,
                            args.wine_slot, arch, args.wine_inf,
                            keep_stamp=args.keep_stamp))
    else:
        sys.exit(build_component(args.prefix, args.output, args.zstd_level,
                                 args.wine_slot, arch, args.wine_inf,
                                 args.directx))


if __name__ == "__main__":
    main()
