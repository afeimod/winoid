#!/usr/bin/env python3
# -*- coding: utf-8 -*-
r"""
Android 系统镜像 bionic 运行时提取器（v8.2 前缀架构 · CI）
==========================================================

从 Android 官方模拟器系统镜像（system-images;android-29;default;<arch>，
dl.google.com 直链 zip）中提取**真实 bionic 运行时**，供 CI 上 qemu /
原生执行 LinBox bionic wine（wineboot）使用：

  /system/bin/linker64        真身来自 runtime APEX（镜像内 /system/bin 无此文件，
                              真机由 apexd 挂载 —— CI 由本工具物化）
  /system/lib64/*.so          真实 bionic libc/libm/libdl/liblog/libz/…
                              （/apex 符号链接已解引用为实体文件）
  /system/etc/                linkerconfig 等（linker 命中即用，缺失走默认）
  /apex/com.android.runtime/… APEX 目录物化（残余绝对 /apex 链接的落点）

## 为什么不用 NDK sysroot（v8.1 的老方案）
  * NDK r21+ sysroot **不含 linker64**（usr/lib/<triple>/<api>/ 下只有
    链接用桩库）—— PT_INTERP=/system/bin/linker64 无从满足，v8.1 的
    prefix-pack 工作流在“伪装 /system”步骤必然 cp 失败（2026-11-16
    CI 日志与本地实测双重确认）；
  * 桩库无运行时语义 —— 只有真机镜像的 bionic 才能跑 wine/wineserver。

## 实测记录（2026-11-16 沙箱）
  * arm64 镜像（arm64-v8a-29_r08.zip）：GPT 磁盘镜像，system ext4 在
    第 1 分区（LBA 6144）；runtime APEX = com.android.runtime.debug；
  * x86_64 镜像（x86_64-29_r08-linux.zip）：GPT + 动态分区（super），
    system ext4 在 super + 0x100000（liblp extent target_data=0x800 扇区）；
  * bionic 桩库不可用、真镜像库 qemu-aarch64 下 malloc/printf/fork/exec
    全链正常；wineserver/wineboot 均可运行。

用法：
  python3 tools/prefix-pack/extract_android_system.py \
      --image sysimg.zip --output /tmp/android-system [--member x86_64/system.img]

产物布局：<output>/system/{bin,lib64,etc} + <output>/apex/com.android.runtime/…
依赖：pip install ext4   （纯 Python ext4 只读解析器）
"""

import argparse
import os
import shutil
import struct
import sys
import zipfile

EXT4_MAGIC = b"\x53\xef"
RUNTIME_APEX_CANDIDATES = ("com.android.runtime", "com.android.runtime.debug")


def log(msg):
    print(f"[extract_android_system] {msg}", flush=True)


# ----------------------------------------------------------------------
# 镜像定位：zip → system.img → ext4 偏移
# ----------------------------------------------------------------------

class SubStream:
    """给底层流叠加偏移（ext4.Volume 需要 seekable stream）。"""

    def __init__(self, base, off, size=4 << 30):
        self.base = base
        self.off = off
        self.pos = 0
        self.size = size

    def seek(self, p, whence=0):
        if whence == 0:
            self.pos = p
        elif whence == 1:
            self.pos += p
        elif whence == 2:
            self.pos = max(0, self.size + p)
        return self.pos

    def tell(self):
        return self.pos

    def read(self, n=-1):
        self.base.seek(self.off + self.pos)
        data = self.base.read(n if n and n > 0 else 1 << 24)
        self.pos += len(data)
        return data

    def peek(self, n):
        self.base.seek(self.off + self.pos)
        return self.base.read(n)

    def __len__(self):
        return self.size


def gpt_partitions(rd):
    """返回 [(name, first_lba)]；非 GPT 返回 []。"""
    hdr = rd(512, 92)
    if hdr[:8] != b"EFI PART":
        return []
    part_lba = struct.unpack("<Q", hdr[72:80])[0]
    num = struct.unpack("<I", hdr[80:84])[0]
    psz = struct.unpack("<I", hdr[84:88])[0]
    entries = rd(part_lba * 512, psz * min(num, 16))
    out = []
    for i in range(min(num, 16)):
        e = entries[i * psz:(i + 1) * psz]
        if e[:16] == b"\x00" * 16:
            continue
        first = struct.unpack("<Q", e[32:40])[0]
        name = e[56:128].decode("utf-16-le", "replace").rstrip("\x00")
        out.append((name, first))
    return out


def find_ext4_offset(rd):
    """GPT → 直接 ext4 分区 / super 动态分区（super+0x100000）→ 0（裸 ext4）。"""
    if rd(1024 + 56, 2) == EXT4_MAGIC:
        return 0
    parts = gpt_partitions(rd)
    for _, first in parts:
        if rd(first * 512 + 1024 + 56, 2) == EXT4_MAGIC:
            return first * 512
    # 动态分区：super 卷内 system（liblp extent target 0x800 扇区 = 1MB，
    # API29 x86_64 镜像实测；对 arm64 亦兼容 —— 无 super 时不会走到）
    for _, first in parts:
        cand = first * 512 + 0x100000
        if rd(cand + 1024 + 56, 2) == EXT4_MAGIC:
            return cand
    return None


def open_volume(image_path):
    """打开 system.img 的 ext4 卷；image_path 可为 zip:member 形式。"""
    import ext4  # noqa: PLC0415
    if image_path.startswith("zip:"):
        zpath, member = image_path[4:].split("!", 1)
        base = zipfile.ZipFile(zpath).open(member)
    else:
        base = open(image_path, "rb")

    def rd(off, n):
        base.seek(off)
        return base.read(n)

    off = find_ext4_offset(rd)
    if off is None:
        raise RuntimeError("镜像内未找到 ext4 分区（GPT / super 动态分区均未命中）")
    log(f"ext4 文件系统偏移：{off}（0x{off:x}）")
    vol = ext4.Volume(SubStream(base, off), offset=0)
    log(f"ext4 卷打开成功（block={vol.block_size}）")
    return vol


# ----------------------------------------------------------------------
# ext4 提取（目录树 → 本地文件系统）
# ----------------------------------------------------------------------

def clean_name(raw: bytes) -> str:
    # ext4 库偶发把 dirent 尾字节带进名字 —— 剥掉控制字符尾巴
    while raw and raw[-1] < 0x20:
        raw = raw[:-1]
    return raw.decode("utf-8", "replace")


def lookup(vol, base, name):
    """路径查找（带脏尾重试）。"""
    for cand in (name, name[:-1], name[:-2], name[:-3]):
        if not cand:
            break
        try:
            return vol.inode_at(f"{base}/{cand}".rstrip("/")), cand
        except Exception:  # noqa: BLE001
            continue
    return None, None


def walk(vol, ino, path, dest):
    import ext4  # noqa: PLC0415
    n_files = n_dirs = 0
    for de, ft in ino.opendir():
        name = clean_name(de.name)
        if name in (".", ".."):
            continue
        child, resolved = lookup(vol, path, name)
        if child is None:
            continue
        child_path = f"{path}/{resolved}"
        target = os.path.join(dest, resolved)
        try:
            if ft == ext4.EXT4_FT.DIR:
                os.makedirs(target, exist_ok=True)
                _, nf, nd = walk(vol, child, child_path, target)
                n_files += nf
                n_dirs += nd + 1
            elif ft == ext4.EXT4_FT.REG_FILE:
                with child.open("rb") as fh, open(target, "wb") as out:
                    while True:
                        buf = fh.read(1 << 20)
                        if not buf:
                            break
                        out.write(buf)
                os.chmod(target, 0o755)
                n_files += 1
            elif ft == ext4.EXT4_FT.SYMLINK:
                link = child.readlink()
                if os.path.lexists(target):
                    os.remove(target)
                os.symlink(link, target)
        except OSError as e:
            log(f"  !! {child_path}: {e}")
    return None, n_files, n_dirs


def extract_tree(vol, sub, out_root):
    parts = [p for p in sub.split("/") if p]
    ino = vol.root
    # 逐级导航（lookup 自带脏尾重试）
    for i, p in enumerate(parts):
        base = "/" + "/".join(parts[:i])
        ino, _ = lookup(vol, base, p)
        if ino is None:
            try:
                ino = vol.inode_at("/".join(parts[:i + 1]))
            except Exception:  # noqa: BLE001
                log(f"!! 无法打开 {sub}")
                return 0
    dest = os.path.join(out_root, *parts)
    os.makedirs(dest, exist_ok=True)
    _, nf, nd = walk(vol, ino, sub, dest)
    log(f"{sub}: {nf} 文件 / {nd} 目录 → {dest}")
    return nf


# ----------------------------------------------------------------------
# runtime APEX 定位与 /system 组装
# ----------------------------------------------------------------------

def find_runtime_apex(vol, out_root):
    """镜像内 runtime APEX 目录名（com.android.runtime 或 .debug）。"""
    import ext4  # noqa: PLC0415
    try:
        ino = vol.inode_at("/system/apex")
    except Exception:  # noqa: BLE001
        return None
    names = []
    for de, ft in ino.opendir():
        n = clean_name(de.name)
        if n in (".", ".."):
            continue
        names.append((n, int(ft.value)))
    for cand in RUNTIME_APEX_CANDIDATES:
        if any(n == cand and ft == 2 for n, ft in names):
            return f"/system/apex/{cand}"
    # 容错：名字以 com.android.runtime 开头的目录
    for n, ft in names:
        if ft == 2 and n.startswith("com.android.runtime"):
            return f"/system/apex/{n}"
    return None


def assemble(root):
    """物化 /apex/com.android.runtime + 解引用 /system/lib64 的 /apex 链接
    + 确保 /system/bin/linker64、bionic 三件套齐备。"""
    sysroot = os.path.join(root, "system")
    runtime_src = None
    apex_base = os.path.join(sysroot, "apex")
    if os.path.isdir(apex_base):
        for n in sorted(os.listdir(apex_base)):
            if n.startswith("com.android.runtime"):
                runtime_src = os.path.join(apex_base, n)
                break
    if runtime_src:
        apex_dst = os.path.join(root, "apex", "com.android.runtime")
        if os.path.exists(apex_dst):
            shutil.rmtree(apex_dst)
        os.makedirs(os.path.dirname(apex_dst), exist_ok=True)
        shutil.copytree(runtime_src, apex_dst, symlinks=True)
        log(f"/apex/com.android.runtime 已物化（源：{os.path.basename(runtime_src)}）")

    # /system/lib64：绝对 /apex/... 链接 → 解引用为实体
    lib64 = os.path.join(sysroot, "lib64")
    resolved = kept = 0
    for name in sorted(os.listdir(lib64)):
        p = os.path.join(lib64, name)
        if not os.path.islink(p):
            continue
        target = os.readlink(p)
        if not target.startswith("/"):
            continue
        mapped = os.path.join(root, target.lstrip("/"))
        real = None
        if os.path.exists(mapped):
            real = os.path.realpath(mapped)
        elif runtime_src and target.startswith("/apex/"):
            rel = target[len("/apex/com.android.runtime/"):]
            cand = os.path.join(os.path.join(root, "apex", "com.android.runtime"), rel)
            if os.path.exists(cand):
                real = os.path.realpath(cand)
        if real and os.path.isfile(real):
            os.remove(p)
            shutil.copy2(real, p)
            resolved += 1
        else:
            kept += 1
    log(f"/system/lib64：解引用 {resolved} 个 /apex 链接（{kept} 个保留原样）")

    # bionic 三件套兜底（libdl.so 在 API29 镜像中不在 /system/lib64 顶层）
    bionic = os.path.join(root, "apex", "com.android.runtime", "lib64", "bionic")
    for lib in ("libc.so", "libm.so", "libdl.so"):
        dst = os.path.join(lib64, lib)
        src = os.path.join(bionic, lib)
        # 注意：dst 可能是指向绝对 /apex/... 的【悬空】链接（未安装到真实 /
        # 之前不可达）—— 先摘除再落实体，open() 才不会 ENOENT
        if os.path.lexists(dst) and not os.path.isfile(dst):
            os.remove(dst)
        if not os.path.isfile(dst) and os.path.isfile(src):
            shutil.copy2(src, dst)
            os.chmod(dst, 0o755)
            log(f"补齐 /system/lib64/{lib}（自 runtime APEX bionic/）")

    # linker64：物化自 APEX（真机由 apexd 挂载；镜像 /system/bin 里的
    # /apex 绝对链接在“安装到真实 /”之前悬空，统一替换为实体文件）
    lk = os.path.join(sysroot, "bin", "linker64")
    apex_lk = os.path.join(root, "apex", "com.android.runtime", "bin", "linker64")
    if os.path.lexists(lk) and not os.path.isfile(lk):
        os.remove(lk)
    if not os.path.isfile(lk) and os.path.isfile(apex_lk):
        shutil.copy2(os.path.realpath(apex_lk), lk)
        os.chmod(lk, 0o755)
        log("/system/bin/linker64 已物化（自 runtime APEX）")
    if not os.path.isfile(lk):
        raise RuntimeError("!! linker64 缺失（APEX 内亦无）—— 无法伪装 /system")
    return True


def verify(root):
    """关键文件自检。"""
    must = [
        "system/bin/linker64",
        "system/lib64/libc.so",
        "system/lib64/libm.so",
        "system/lib64/libdl.so",
        "system/lib64/liblog.so",
    ]
    bad = [m for m in must if not os.path.isfile(os.path.join(root, m))]
    if bad:
        raise RuntimeError(f"!! 自检失败：{bad} 缺失")
    log("自检通过：linker64 + bionic 运行库齐备")


def main():
    ap = argparse.ArgumentParser(description=__doc__.split("\n")[1])
    ap.add_argument("--image", required=True, help="镜像 zip 或 system.img 路径（zip:路径!成员）")
    ap.add_argument("--member", default=None, help="zip 内 system.img 成员名（默认自动探测）")
    ap.add_argument("--output", required=True, help="输出根目录（其下生成 system/ 与 apex/）")
    ap.add_argument("--extract-only", action="store_true", help="只提取不组装（高级用法）")
    args = ap.parse_args()

    os.makedirs(args.output, exist_ok=True)

    image = args.image
    if zipfile.is_zipfile(image):
        zf = zipfile.ZipFile(image)
        names = zf.namelist()
        member = args.member or next(
            (n for n in names if n.endswith("/system.img")), None)
        if not member:
            raise SystemExit("!! zip 内未找到 system.img")
        log(f"镜像成员：{member}")
        image = f"zip:{os.path.abspath(image)}!{member}"

    vol = open_volume(image)

    # 定位 runtime APEX 目录名
    apex_dir = find_runtime_apex(vol, args.output)
    log(f"runtime APEX：{apex_dir or '未找到（将从 /system 现有内容兜底）'}")

    subs = ["/system/bin", "/system/lib64", "/system/etc"]
    if apex_dir:
        subs += [f"{apex_dir}/bin", f"{apex_dir}/lib64"]
    total = 0
    for sub in subs:
        total += extract_tree(vol, sub, args.output)
    log(f"共提取 {total} 个文件")

    if not args.extract_only:
        assemble(args.output)
        verify(args.output)
    log(f"完成：{args.output}")


if __name__ == "__main__":
    sys.exit(main())
