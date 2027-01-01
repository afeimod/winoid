#!/usr/bin/env python3
# -*- coding: utf-8 -*-
r"""
LinBox 前缀构建器（v8.4 · CI / 本地）
======================================

在 CI（或本地）上**无头跑 wineboot -u** 构建一个可用 wine 前缀，
供 make_prefix_pack.py 打包成前缀模板包。三件套分工：

  build_prefix.py     构建（wineboot + 环境组装 + 布局修复 + 验收）
  make_prefix_pack.py 打包（full / component 布局，零 wineboot）
  verify_prefix.py    校验（魔数自适应 + 三 mode 契约）

v8.4 要点（arm64ec CI 构建失败逐项修复，2026-11-16）：

  * **wineboot 环境自组装**（v8.2 逻辑移植）—— LD_LIBRARY_PATH 按
    设备端 EnvSupport 同源语义组装：x86_64 形态前置 wine 自带
    lib/x86_64-bionic 依赖闭包 → rootfs usr/lib（**libandroid-shmem.so
    等 bionic 扩展库在此**，arm64ec qemu 冒烟报
    "library libandroid-shmem.so not found" 的直接根因就是缺它）
    → wine lib → /system/lib64（真 bionic，Android API29 镜像提取）；
  * **wine 槽位布局修复**（WineLayoutRepair 的 CI 镜像）—— 停用
    wine-preloader、bin/wine → lib 侧 loader 相对符号链接、bin 工具
    规整、lib/wine/nls → ../../share/wine/nls 补链；
  * **wineboot 调用修正** —— 直接 `bin/wineboot -u`（argv[0] 分发，
    参数干净；v8.2 的 `bin/wineboot wineboot -u` 多带一个位置参数，
    wineboot 选项解析器可能按未知参数拒绝）；
  * **无头零 GUI** —— WINEDLLOVERRIDES=mscoree,gecko=d;winedbg=d
    （gecko 安装器弹窗等待是 v8.2 只禁 mscoree 的遗留坑）、DISPLAY
    剥离 —— wineboot 本就不需要 X11（与设备端 PrefixFallbackBuilder
    v8.3 无头快速构建同款语义）；
  * **v8.5 WINEDLLPATH 兑底**（2026-11-17 arm64ec 冒烟 ntdll.so 双重
    路径根因修复配套）—— wine 10.0 loader 的 ntdll.so 搜索链里
    WINEDLLPATH/<arch>-unix/ntdll.so 是独立兑底路径。注入
    WINEDLLPATH=<槽位>/lib/wine 后，10.0（bin/wine 实文件）与
    10.17+（bin/wine → lib 侧符号链接）两种布局形态下 loader 均
    能定位 ntdll；叠加布局修复后另有静态可达性自检（布局被环境
    污染时秒级报错，不再烧 30 分钟 wineboot 超时）；
  * **esync 文件句柄** —— RLIMIT_NOFILE 提到 ≥8192（WINEESYNC=1 下
    wineserver 要为每个同步对象持有 eventfd，runner 默认 1024 不够）；
  * **qemu 自适配** —— 读 wine ELF e_machine 自动判定 aarch64/x86_64；
    aarch64 wine + x86_64 宿主时自动经 qemu-aarch64(-static) 执行，
    追加 -cpu max（TCG 全特性，规避 LSE 等指令集协商问题）；
    guest 内 wineserver/loader 的 exec 由宿主 binfmt_misc 接续
    （qemu-user-static 安装时注册，workflow 已自检兜底）；
  * **产物判定以文件为准** —— wineboot 尾部 ShellExecute 失败会带出
    非零退出码，成败只看 system.reg / user.reg / .update-timestamp /
    drive_c/windows 是否齐备（system.reg ≥ 100KB 阈值防最小 hive）；
  * **完整日志落盘** —— --log-file 全量 wineboot 输出（WINEDEBUG=
    err+all），workflow 失败时随 artifact 上传，现场诊断不再盲猜。

用法（CI 等价本地）：
  python3 tools/prefix-pack/build_prefix.py \
      --wine-dir /data/data/com.linbox/files/rootfs/usr/opt/wine \
      --rootfs  /data/data/com.linbox/files/rootfs \
      --prefix-out out/prefix-template \
      --log-file out/wineboot.log \
      --mode full --timeout 1800

退出码：0 = 构建成功（stdout 打印 MODE=full|skeleton）；
        1 = full 模式验收失败（--mode auto 时降级 skeleton 后为 0）。
"""

import argparse
import json
import os
import platform
import resource
import shutil
import subprocess
import sys
import tempfile
import time

STAMP_NAME = ".update-timestamp"

# ELF e_machine（偏移 18，2 字节小端）
EM_AARCH64 = 0xB7
EM_X86_64 = 0x3E

# 与 WineLayoutRepair 相同的 bin 工具组（argv[0] basename 分发）
BIN_TOOLS = ["wineboot", "winecfg", "reg", "regedit", "regsvr32", "msiexec", "rundll32"]
PRELOADER_NAMES = ["wine-preloader", "wine64-preloader"]

# full 模式产物验收阈值（实测：官方 9.2 全量 system.reg≈1.8MB；留足余量）
FULL_SYSTEM_REG_MIN = 100_000

# 无头 DLL 覆写（gecko 安装器弹窗等待 = v8.2 只禁 mscoree 的遗留坑）
HEADLESS_OVERRIDES = "mscoree,gecko=d;winedbg=d"


def log(msg):
    print(f"[build_prefix] {msg}", flush=True)


def die(msg, code=1):
    print(f"[build_prefix] FAIL: {msg}", flush=True)
    sys.exit(code)


# ----------------------------------------------------------------------
# ELF 探测（无外部依赖）
# ----------------------------------------------------------------------

def probe_elf_machine(path):
    """读 ELF64 e_machine；返回 EM_* 或 None。"""
    try:
        with open(path, "rb") as f:
            head = f.read(20)
        if len(head) < 20 or head[:4] != b"\x7fELF" or head[4] != 2:
            return None
        return head[18] | (head[19] << 8)
    except OSError:
        return None


def elf_arch_name(machine):
    return {EM_AARCH64: "aarch64", EM_X86_64: "x86_64"}.get(machine)


# ----------------------------------------------------------------------
# wine 槽位布局修复（设备端 WineLayoutRepair 的 CI 镜像，幂等）
# ----------------------------------------------------------------------

def repair_wine_layout(wine_dir):
    """停用 preloader / 规整 bin 符号链接 / 补 NLS 链。返回修复条数。"""
    fixed = 0
    bin_dir = os.path.join(wine_dir, "bin")

    # 1) 停用预加载器（preloader_exec ENOENT 官方兜底 → 直连 loader；
    #    box64/仿真环境实测 preloader 交接静默阵亡）
    if os.path.isdir(bin_dir):
        for name in PRELOADER_NAMES:
            active = os.path.join(bin_dir, name)
            if os.path.lexists(active):
                disabled = os.path.join(bin_dir, name + ".linbox-disabled")
                try:
                    if os.path.lexists(disabled):
                        os.remove(disabled)
                    os.rename(active, disabled)
                    fixed += 1
                    log(f"已停用 bin/{name}（preloader 直连 loader 兜底）")
                except OSError as e:
                    log(f"⚠ 停用 bin/{name} 失败：{e}")

    # 2) wine 10.17+ lib 布局：lib/wine/<arch>-unix/wine 为真身，
    #    bin/wine 与 bin 工具必须是【相对符号链接】（物化副本会让 loader
    #    在 bin/ 找 ntdll.so 必败 —— /proc/self/exe 全解析语义）
    lib_wine = os.path.join(wine_dir, "lib", "wine")
    arch_unix = None
    if os.path.isdir(lib_wine):
        for name in sorted(os.listdir(lib_wine)):
            cand = os.path.join(lib_wine, name)
            if name.endswith("-unix") and os.path.isfile(os.path.join(cand, "wine")):
                arch_unix = name
                break
    if arch_unix and os.path.isdir(bin_dir):
        expected = f"../lib/wine/{arch_unix}/wine"
        bin_wine = os.path.join(bin_dir, "wine")
        need_fix = True
        if os.path.islink(bin_wine) and os.readlink(bin_wine) == expected:
            need_fix = False
        if need_fix:
            try:
                if os.path.lexists(bin_wine):
                    os.remove(bin_wine)
                os.symlink(expected, bin_wine)
                fixed += 1
                log(f"已建立 bin/wine → {expected}（10.17+ lib 布局）")
            except OSError as e:
                log(f"⚠ bin/wine 符号链接重建失败：{e}")
        for tool in BIN_TOOLS:
            t = os.path.join(bin_dir, tool)
            if not os.path.lexists(t):
                continue
            if os.path.islink(t) and os.readlink(t) == "wine":
                continue
            try:
                os.remove(t)
                os.symlink("wine", t)
                fixed += 1
                log(f"已规整 bin/{tool} → wine")
            except OSError as e:
                log(f"⚠ bin/{tool} 规整失败：{e}")

    # 3) NLS 补链（10.17+ loader 在 lib/wine/nls 找 locale.nls；部分包
    #    把 NLS 装在 share/wine/nls —— 2026-11-16 arm64ec 实测缺失即报
    #    err:environ:read_nls_file）
    nls_lib = os.path.join(wine_dir, "lib", "wine", "nls")
    nls_share = os.path.join(wine_dir, "share", "wine", "nls")
    if not os.path.lexists(nls_lib) and os.path.isdir(nls_share):
        try:
            os.symlink("../../share/wine/nls", nls_lib)
            fixed += 1
            log("已补链 lib/wine/nls → ../../share/wine/nls（locale.nls 可寻址）")
        except OSError as e:
            log(f"⚠ NLS 补链失败：{e}")
    return fixed


# ----------------------------------------------------------------------
# ntdll.so 可达性静态自检（v8.5）
# ----------------------------------------------------------------------

def _loader_ntdll_style(exe_path, arch_unix):
    """读 loader 二进制判别 ntdll.so 搜索形态。

    wine 10.0 loader：内嵌 "wine/<arch>-unix/ntdll.so" 相对形态字符串
    （BINDIR→LIBDIR 相对路径寻址，bin/wine 必须是实文件且位于 <前缀>/bin）；
    wine 10.17+/master loader：只有 "ntdll.so" / "dlls/ntdll/ntdll.so"
    （同目录寻址，bin/wine 是指向 lib/wine/<arch>-unix/wine 的符号链接）。
    """
    try:
        with open(exe_path, "rb") as f:
            blob = f.read(256 * 1024)
    except OSError:
        return None
    if f"wine/{arch_unix}/ntdll.so".encode() in blob:
        return "10.0"
    return "10.17+"


def verify_ntdll_reachable(wine_dir, arch):
    """按 wine loader 的真实搜索链静态验证 ntdll.so 可寻址。

    wine 10.0 loader（bin/wine 实文件形态）：
        exe_dir + BINDIR→LIBDIR 相对路径("../lib") + "/wine/<arch>-unix/ntdll.so"
        —— 仅当 exe_dir == <槽位>/bin 时成立；
    wine 10.17+/master loader（bin/wine → lib 侧符号链接形态）：
        exe_dir + "/ntdll.so"（与 loader 同目录）；
    两形态共通兑底：WINEDLLPATH/<arch>-unix/ntdll.so（本构建器已注入）。

    判定：主形态命中 = 通过；主形态缺失但 WINEDLLPATH 兑底可用 =
    通过（附警告 —— 布局形态异常但运行时可定位，通常是槽位被污染）；
    全不命中 = die（比 wineboot 30 分钟超时后再猜快三个量级）。
    """
    arch_unix = {"aarch64": "aarch64-unix", "x86_64": "x86_64-unix"}.get(arch)
    if not arch_unix:
        return  # 未知架构：交给运行期报错
    bin_wine = os.path.join(wine_dir, "bin", "wine")
    exe = os.path.realpath(bin_wine)
    exe_dir = os.path.dirname(exe)
    style = _loader_ntdll_style(exe, arch_unix) or "10.17+"
    fallback = os.path.join(wine_dir, "lib", "wine", arch_unix, "ntdll.so")

    if style == "10.0":
        # 相对形态：exe_dir + ../lib/wine/<arch>-unix/ntdll.so
        primary = os.path.normpath(
            os.path.join(exe_dir, "..", "lib", "wine", arch_unix, "ntdll.so"))
        style_desc = f"10.0 相对形态（loader 自 {exe}，期望 exe 在 <槽位>/bin 下）"
        if exe_dir != os.path.normpath(os.path.join(wine_dir, "bin")):
            style_desc += f" —— ⚠ exe_dir 并非 {wine_dir}/bin（bin/wine 疑被符号链接劫持）"
    else:
        primary = os.path.join(exe_dir, "ntdll.so")
        style_desc = f"10.17+ 同目录形态（loader 自 {exe}）"

    if os.path.isfile(primary):
        log(f"ntdll 可达性自检通过：[{style_desc}] {primary}")
        return
    if os.path.isfile(fallback):
        log(f"⚠ ntdll 主形态路径缺失（{primary}），WINEDLLPATH 兑底可用：{fallback}")
        log(f"  （loader 形态：{style_desc}；布局与包形态不符 —— 检查槽位是否被")
        log("   rootfs 内置 wine 残留污染，叠加写入会穿过符号链接；运行时仍可经")
        log("   WINEDLLPATH 定位，但建议修槽位并入逻辑）")
        return
    die(
        "ntdll.so 不可达（loader 加载链断裂，wineboot 必败）：\n"
        f"  [{style_desc}]\n"
        f"  主形态路径 {primary} —— 缺失\n"
        f"  WINEDLLPATH 兑底 {fallback} —— 缺失\n"
        f"  bin/wine = {bin_wine}（{'符号链接→' + os.readlink(bin_wine) if os.path.islink(bin_wine) else '实文件'}，"
        f"realpath 解析到 {exe}）\n"
        "  诊断提示：bin/wine 形态与 wine 包布局不符 —— 检查槽位是否被"
        " rootfs 内置 wine 残留污染（叠加写入会穿过符号链接）",
        2,
    )


# ----------------------------------------------------------------------
# wineboot 环境组装（设备端 EnvSupport 同源语义）
# ----------------------------------------------------------------------

def build_wineboot_env(wine_dir, rootfs, machine, wine_prefix, system_lib="/system/lib64"):
    """组装与设备端一致的运行环境。

    * rootfs 提供 bionic 依赖库（aarch64 闭包，含 libandroid-shmem.so
      —— arm64ec wine 的 DT_NEEDED，冒烟 "not found" 的根因）与 usr/bin 工具；
    * x86_64 形态自带 lib/x86_64-bionic 依赖闭包（box64 加载闭包，
      x86_64 宿主原生加载同样适用）；
    * /system/lib64 由 CI 的 Android 镜像提取步骤提供（真 bionic）。
    """
    env = dict(os.environ)
    env.pop("DISPLAY", None)  # 无头 wineboot（winex11 连不上自动降级）
    env["WINEPREFIX"] = wine_prefix
    env["WINEDLLOVERRIDES"] = append_override(env.get("WINEDLLOVERRIDES"), HEADLESS_OVERRIDES)
    # err+all（而非 -all）：失败诊断需要尾部日志；wineboot 安静路径不受影响
    env["WINEDEBUG"] = env.get("WINEDEBUG") or "err+all"
    env["WINEESYNC"] = env.get("WINEESYNC") or "1"
    env["WINEFSYNC"] = "0"  # qemu-user 不支持 futex_waitv
    env["WINE_DISABLE_KERNEL_WRITEWATCH"] = "1"
    # 注意：不设 WINELOADERNOEXEC —— CI 宿主 binfmt 可接续 guest 内部
    # exec（wow64 重执行链）；noexec 的进程内退化路径在 wow64 内置 DLL
    # 搜索上有实测缺陷（2026-11-16 qemu 实证 kernel32 c0000135）。

    rfs_usr = os.path.join(rootfs, "usr") if rootfs else None
    if rfs_usr and os.path.isdir(rfs_usr):
        env["PREFIX"] = rfs_usr
        tmpdir = os.path.join(rfs_usr, "tmp")
        os.makedirs(tmpdir, exist_ok=True)
        env["TMPDIR"] = tmpdir
        env["XDG_RUNTIME_DIR"] = tmpdir  # wineserver socket 落此处（.wine-<uid>）
        home = os.path.join(rootfs, "home")
        os.makedirs(home, exist_ok=True)
        env["HOME"] = home
        env["XDG_CONFIG_HOME"] = os.path.join(home, ".config")
        env["XDG_CACHE_HOME"] = os.path.join(home, ".cache")

    env["LANG"] = env.get("LANG") or "zh_CN.UTF-8"
    env["LC_ALL"] = env["LANG"]

    wine_lib = os.path.join(wine_dir, "lib")
    closure = os.path.join(wine_lib, "x86_64-bionic")
    lp = []
    if machine == EM_X86_64 and os.path.isdir(closure):
        # x86_64 形态自带闭包优先（rootfs 是 aarch64，用不上）
        lp.append(closure)
    if rfs_usr:
        for d in ("lib", "local/lib", "opt/lib"):
            p = os.path.join(rfs_usr, d)
            if os.path.isdir(p):
                lp.append(p)
    if os.path.isdir(wine_lib):
        lp.append(wine_lib)
    if os.path.isdir(system_lib):
        lp.append(system_lib)
    env["LD_LIBRARY_PATH"] = ":".join(lp)
    log(f"LD_LIBRARY_PATH={'|'.join(lp)}")

    # v8.5：ntdll.so / 内置 unix 库定位兑底 —— wine 10.0 loader 的
    # WINEDLLPATH 搜索链（<entry>/<arch>-unix/ntdll.so 与 <entry>/ntdll.so）
    # 覆盖 10.0 实文件与 10.17+ 符号链接两种槽位布局；设备端 EnvSupport
    # 同源注入。仅在该目录存在时设置（不覆盖外部显式指定值）。
    lib_wine_dir = os.path.join(wine_dir, "lib", "wine")
    if os.path.isdir(lib_wine_dir) and not env.get("WINEDLLPATH"):
        env["WINEDLLPATH"] = lib_wine_dir
        log(f"WINEDLLPATH={lib_wine_dir}")

    path = [os.path.join(wine_dir, "bin")]
    if rfs_usr:
        for d in ("bin", "local/bin"):
            p = os.path.join(rfs_usr, d)
            if os.path.isdir(p):
                path.append(p)
    path.append("/usr/bin:/bin")  # CI 宿主工具兜底
    env["PATH"] = ":".join(path)

    # GStreamer（winegstreamer 运行库 dlopen 插件）
    gst_dirs = []
    if machine == EM_X86_64 and os.path.isdir(closure):
        g = os.path.join(closure, "gstreamer-1.0")
        if os.path.isdir(g):
            gst_dirs.append(g)
    if rfs_usr:
        g = os.path.join(rfs_usr, "lib", "gstreamer-1.0")
        if os.path.isdir(g):
            gst_dirs.append(g)
    if gst_dirs:
        env["GST_PLUGIN_SYSTEM_PATH"] = ":".join(gst_dirs)
        env["GST_REGISTRY_FORK"] = "false"

    # arm64ec 仿真器 DLL 注入（EnvSupport.applyWineCompatEnv 同款探测）
    if machine == EM_AARCH64:
        for name, var in (("libarm64ecfex.dll", "HODLL64"), ("libwow64fex.dll", "HODLL")):
            for sub in ("lib/wine/aarch64-windows", "lib/wine/arm64ec-windows", "lib/wine/x86_64-windows"):
                if os.path.isfile(os.path.join(wine_dir, sub, name)):
                    env.setdefault(var, name)
                    break
    return env


def append_override(current, item):
    cur = (current or "").strip()
    while cur.endswith(";"):
        cur = cur[:-1].strip()
    return f"{cur};{item}" if cur else item


def raise_nofile_limit():
    """WINEESYNC=1 下 wineserver 每个同步对象持一个 eventfd —— runner
    默认 nofile=1024 会触发 "Failed to get esync fd"（对象多于限额时
    wineboot 直接卡死）。提到 ≥8192（不超过 hard limit）。"""
    soft, hard = resource.getrlimit(resource.RLIMIT_NOFILE)
    want = min(max(8192, soft), hard if hard != resource.RLIM_INFINITY else 65536)
    if want > soft:
        resource.setrlimit(resource.RLIMIT_NOFILE, (want, hard))
        log(f"RLIMIT_NOFILE: {soft} → {want}（esync eventfd 余量）")


# ----------------------------------------------------------------------
# qemu 自适配
# ----------------------------------------------------------------------

def resolve_qemu(machine, explicit):
    """确定 qemu 执行器 argv 前缀（[] = 原生运行；None = 找不到）。"""
    host = platform.machine().lower()
    foreign = (machine == EM_AARCH64 and host in ("x86_64", "amd64")) or \
              (machine == EM_X86_64 and host in ("aarch64", "arm64"))
    if not foreign:
        return []
    if explicit == "none":
        return []
    if explicit and explicit != "auto":
        return [explicit]
    arch = "aarch64" if machine == EM_AARCH64 else "x86_64"
    for cand in (f"qemu-{arch}-static", f"qemu-{arch}"):
        p = shutil.which(cand)
        if p:
            return [p]
    return None


# ----------------------------------------------------------------------
# wineboot 执行
# ----------------------------------------------------------------------

def run_wineboot(wine_dir, prefix_dir, workdir, env, qemu, timeout, log_file,
                 ld_prefix=None):
    """无头跑 wineboot -u。返回 (已执行, 退出码)。

    入口用 bin/wineboot（argv[0] basename 分发，参数干净）；
    布局修复已保证它是 → wine 的相对符号链接。
    """
    boot = os.path.join(wine_dir, "bin", "wineboot")
    if not os.path.lexists(boot):
        die(f"bin/wineboot 不存在：{boot}（布局异常）")
    if qemu:
        cmd = list(qemu)
        if ld_prefix:
            cmd += ["-L", ld_prefix]
        cmd += ["-cpu", "max", boot, "-u"]
    else:
        cmd = [boot, "-u"]
    log(f"运行 wineboot（超时 {timeout}s）：{' '.join(cmd)}")
    t0 = time.time()
    logfh = open(log_file, "w", encoding="utf-8", errors="replace") if log_file else None
    try:
        proc = subprocess.run(
            cmd, env=env, cwd=workdir, timeout=timeout,
            stdout=subprocess.PIPE, stderr=subprocess.STDOUT,
        )
        out = (proc.stdout or b"").decode("utf-8", "replace")
        if logfh:
            logfh.write(out)
            logfh.flush()
        rc = proc.returncode
        log(f"wineboot 退出码 {rc}，耗时 {time.time() - t0:.0f}s"
            f"（尾部 ShellExecute 失败可带非零码 —— 以产物为准）")
        tail = "\n".join(out.strip().splitlines()[-40:])
        if tail:
            log("---- wineboot 输出尾部 ----\n" + tail + "\n--------------------------")
        return True, rc
    except subprocess.TimeoutExpired as e:
        raw = e.stdout if isinstance(e.stdout, (bytes, bytearray)) else None
        out = (raw or b"").decode("utf-8", "replace")
        if logfh and out:
            logfh.write(out)
        log(f"wineboot 超时（{timeout}s）—— 判定失败")
        return False, None
    except Exception as e:  # noqa: BLE001
        log(f"wineboot 执行异常：{e}")
        return False, None
    finally:
        if logfh:
            logfh.close()


# ----------------------------------------------------------------------
# 产物验收 / 骨架 / 规范化
# ----------------------------------------------------------------------

def full_mode_artifacts_ok(prefix_dir, wine_inf):
    """full 模式产物验收（文件为准，不看退出码）。"""
    sysreg = os.path.join(prefix_dir, "system.reg")
    userreg = os.path.join(prefix_dir, "user.reg")
    stamp = os.path.join(prefix_dir, STAMP_NAME)
    windir = os.path.join(prefix_dir, "drive_c", "windows")
    if not os.path.isfile(sysreg):
        return False, "system.reg 缺失"
    if os.path.getsize(sysreg) < FULL_SYSTEM_REG_MIN:
        return False, f"system.reg 过小（{os.path.getsize(sysreg)}B < {FULL_SYSTEM_REG_MIN}B）"
    if not os.path.isfile(userreg):
        return False, "user.reg 缺失"
    if not os.path.isdir(windir):
        return False, "drive_c/windows 缺失"
    if not os.path.isfile(stamp):
        return False, ".update-timestamp 缺失"
    if wine_inf and os.path.isfile(wine_inf):
        want = str(int(os.path.getmtime(wine_inf)))
        got = open(stamp, encoding="utf-8", errors="replace").read().strip()
        if not got.startswith("disable") and not got.startswith(want):
            return False, f".update-timestamp={got} != wine.inf mtime={want}"
    return True, "system.reg/user.reg/.update-timestamp/drive_c 齐备"


def build_skeleton(prefix_dir):
    """骨架兜底（--mode auto/skeleton 显式时）：目录骨架 + 最小 hive。

    设备端首启由 PrefixMaintainer 走有界增量 wineboot 补全。
    """
    skeleton_dirs = [
        "drive_c/windows/system32",
        "drive_c/windows/syswow64",
        "drive_c/windows/Fonts",
        "drive_c/windows/inf",
        "drive_c/windows/temp",
        "drive_c/Program Files",
        "drive_c/Program Files (x86)",
        "drive_c/ProgramData",
        "drive_c/users/Public/Desktop",
        "drive_c/users/Public/Start Menu",
        "drive_c/tmp",
        "dosdevices",
        "linboxmeta",
    ]
    for d in skeleton_dirs:
        os.makedirs(os.path.join(prefix_dir, d), exist_ok=True)
    header = "WINE REGISTRY Version 2\n\n"
    with open(os.path.join(prefix_dir, "user.reg"), "w", encoding="utf-8") as f:
        f.write(header + "[Software\\Wine\\DllOverrides]\n\"mscoree\"=\"disabled\"\n")
    with open(os.path.join(prefix_dir, "system.reg"), "w", encoding="utf-8") as f:
        f.write(header)
    with open(os.path.join(prefix_dir, "userdef.reg"), "w", encoding="utf-8") as f:
        f.write(header)
    dd = os.path.join(prefix_dir, "dosdevices")
    if not os.path.lexists(os.path.join(dd, "c:")):
        os.symlink("../drive_c", os.path.join(dd, "c:"))
    log(f"骨架合成完成：{len(skeleton_dirs)} 目录 + 3 hive + c: 相对链接")


def normalize(prefix_dir):
    """打包前规范化：去运行时残留、dosdevices 只留相对 c:、保证戳。"""
    for d in (".wineserver", "linboxmeta", ".linbox-regtmp"):
        shutil.rmtree(os.path.join(prefix_dir, d), ignore_errors=True)
    dd = os.path.join(prefix_dir, "dosdevices")
    if os.path.isdir(dd):
        for entry in os.listdir(dd):
            p = os.path.join(dd, entry)
            if entry == "c:":
                continue
            if os.path.islink(p) or os.path.isfile(p):
                os.remove(p)
            else:
                shutil.rmtree(p, ignore_errors=True)
    stamp = os.path.join(prefix_dir, STAMP_NAME)
    if not os.path.isfile(stamp):
        with open(stamp, "w", encoding="utf-8") as f:
            f.write("0\n")
    # .wineserver 残留二次清扫（wineserver 退出后异步落盘的竞态）
    shutil.rmtree(os.path.join(prefix_dir, ".wineserver"), ignore_errors=True)


def find_wine_inf(wine_dir):
    for c in ("share/wine/wine.inf", "files/share/wine/wine.inf", "share/default/wine.inf"):
        p = os.path.join(wine_dir, c)
        if os.path.isfile(p):
            return p
    return None


def emit_output(key, value):
    print(f"{key}={value}")
    gh = os.environ.get("GITHUB_OUTPUT")
    if gh:
        with open(gh, "a", encoding="utf-8") as f:
            f.write(f"{key}={value}\n")


# ----------------------------------------------------------------------
# main
# ----------------------------------------------------------------------

def main():
    ap = argparse.ArgumentParser(
        description="LinBox 前缀构建器（v8.4：无头 wineboot，构建与打包分离）",
        formatter_class=argparse.RawDescriptionHelpFormatter,
        epilog=__doc__,
    )
    ap.add_argument("--wine-dir", required=True, help="wine 槽位目录（含 bin/wine）")
    ap.add_argument("--rootfs", default="/data/data/com.linbox/files/rootfs",
                    help="设备形态 rootfs 根（usr/ 在其下）")
    ap.add_argument("--system-lib", default="/system/lib64",
                    help="bionic 运行库目录（Android 镜像提取产物）")
    ap.add_argument("--arch", default="auto", choices=["auto", "x86_64", "aarch64"],
                    help="wine 架构（auto=读 ELF e_machine）")
    ap.add_argument("--qemu", default="auto", help="qemu 执行器：auto|none|<路径>")
    ap.add_argument("--qemu-ld-prefix", default=None,
                    help="qemu -L 前缀（本地无真实 /system 时指向 bionic 提取"
                         "根，如 ~/android-bionic；CI 不需要）")
    ap.add_argument("--mode", default="full", choices=["full", "auto", "skeleton"],
                    help="full=真跑 wineboot（默认，失败即败）；auto=full 失败降级"
                         " skeleton；skeleton=直接骨架")
    ap.add_argument("--prefix-out", default="out/prefix-template",
                    help="构建产物前缀目录")
    ap.add_argument("--timeout", type=int, default=1800,
                    help="wineboot 超时秒数（qemu 下建议 ≥1800）")
    ap.add_argument("--wine-inf", default=None, help="wine.inf 路径（默认自动探测）")
    ap.add_argument("--log-file", default=None,
                    help="wineboot 全量输出落盘路径（失败诊断用）")
    args = ap.parse_args()

    wine_dir = os.path.abspath(args.wine_dir)
    wine_bin = os.path.join(wine_dir, "bin", "wine")
    if not os.path.lexists(wine_bin):
        die(f"bin/wine 不存在：{wine_bin}", 2)

    machine = probe_elf_machine(os.path.realpath(wine_bin))
    if machine is None:
        die(f"无法识别 wine ELF 架构：{wine_bin}", 2)
    arch = elf_arch_name(machine)
    if args.arch != "auto" and args.arch != arch:
        log(f"⚠ 指定 --arch {args.arch} 与 wine ELF 实际架构 {arch} 不一致 —— 以 ELF 为准")
    log(f"wine 形态：{arch}（slot={wine_dir}）")

    qemu = resolve_qemu(machine, args.qemu)
    if qemu is None:
        die("跨架构运行但未找到 qemu（安装 qemu-user-static 或 --qemu <路径>）")
    elif qemu:
        log(f"qemu 执行器：{' '.join(qemu)}（-cpu max）")
        # guest 内部 exec（wineserver / wow64 重执行）依赖宿主 binfmt_misc
        if not os.path.exists("/proc/sys/fs/binfmt_misc/qemu-aarch64"):
            log("⚠ /proc/sys/fs/binfmt_misc/qemu-aarch64 未注册 —— wineserver "
                "exec 链可能断裂（workflow 依赖安装步骤已自检，此处再提醒）")

    wine_inf = args.wine_inf or find_wine_inf(wine_dir)
    if wine_inf:
        log(f"wine.inf：{wine_inf}（mtime={int(os.path.getmtime(wine_inf))}）")

    n = repair_wine_layout(wine_dir)
    log(f"wine 槽位布局修复：{n} 处（0=本已正确）")

    # v8.5：布局修复后静态自检 ntdll 可达性（布局被污染时秒级失败，
    # 不烧 30 分钟 wineboot 超时）
    verify_ntdll_reachable(wine_dir, arch)

    raise_nofile_limit()

    prefix_dir = os.path.abspath(args.prefix_out)
    workdir = tempfile.mkdtemp(prefix="linbox-wd-")
    mode = args.mode
    if os.path.isdir(prefix_dir):
        shutil.rmtree(prefix_dir)
    os.makedirs(prefix_dir)  # 空目录直跑 —— 不能预置骨架/最小 hive
    # （空 system.reg 会让 wine 把前缀判成 32 位安装，wow64 形态
    #   直接报 "is a 32-bit installation"；2026-11-16 x86_64 实测）

    try:
        if mode in ("full", "auto"):
            env = build_wineboot_env(wine_dir, os.path.abspath(args.rootfs),
                                     machine, prefix_dir,
                                     system_lib=os.path.abspath(args.system_lib))
            ran, _ = run_wineboot(wine_dir, prefix_dir, workdir, env, qemu,
                                  args.timeout, args.log_file,
                                  ld_prefix=args.qemu_ld_prefix)
            ok, why = (False, "wineboot 未执行") if not ran else full_mode_artifacts_ok(prefix_dir, wine_inf)
            if ok:
                mode = "full"
                log(f"full 模式验收通过：{why}")
            else:
                if mode == "full":
                    die(f"full 模式验收失败：{why}")
                log(f"wineboot 未达 full 标准（{why}）—— auto 降级 skeleton（设备端首启增量补全）")
                shutil.rmtree(prefix_dir)
                os.makedirs(prefix_dir)
                build_skeleton(prefix_dir)
                mode = "skeleton"
        else:
            build_skeleton(prefix_dir)
            mode = "skeleton"

        normalize(prefix_dir)
        emit_output("MODE", mode)
        emit_output("ARCH", arch)
        # 简报（供日志检索）
        entries = sum(len(fs) for _, _, fs in os.walk(prefix_dir))
        size = sum(os.path.getsize(os.path.join(r, f)) for r, _, fs in os.walk(prefix_dir) for f in fs)
        log(f"构建完成：{prefix_dir}（mode={mode}，arch={arch}，"
            f"{entries} 文件，{size / 1048576:.1f}MiB）")
        return 0
    finally:
        shutil.rmtree(workdir, ignore_errors=True)


if __name__ == "__main__":
    sys.exit(main())
