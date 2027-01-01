#!/usr/bin/env python3
"""Build PTY JNI and executable reprefix for all Android ABIs, including ARM64 hosts.
Uses NDK clang on supported hosts; on Linux ARM64 uses native clang + NDK sysroot.
No Gradle externalNativeBuild or x86-only ndk-build executable is required.
"""
from pathlib import Path
import argparse, os, platform, shutil, subprocess, sys

ROOT = Path(__file__).resolve().parents[2]


def is_ndk(path):
    try:
        return (path / 'toolchains/llvm/prebuilt').is_dir()
    except PermissionError:
        return False


def find_ndk(explicit_path):
    for value in (explicit_path, os.environ.get('ANDROID_NDK_HOME'), os.environ.get('ANDROID_NDK_ROOT')):
        if value and is_ndk(Path(value)):
            return Path(value)

    sdk_roots = (os.environ.get('ANDROID_HOME'), os.environ.get('ANDROID_SDK_ROOT'))
    search_dirs = [Path(root) / 'ndk' for root in sdk_roots if root]
    search_dirs.append(Path.home() / '.cache/windroid-build')
    for directory in search_dirs:
        try:
            candidates = sorted(directory.iterdir())
        except (FileNotFoundError, NotADirectoryError, PermissionError):
            continue
        for candidate in candidates:
            if is_ndk(candidate):
                return candidate
    return None


p = argparse.ArgumentParser()
p.add_argument('--ndk')
p.add_argument('--output', default=str(ROOT / 'app/build/terminal-native'))
p.add_argument('--abis', default='arm64-v8a,armeabi-v7a,x86,x86_64')
a = p.parse_args()
ndk = find_ndk(a.ndk)
if not ndk: sys.exit('Android NDK is required. Set ANDROID_NDK_HOME to NDK r26d (26.3.11579264).')
prebuilts = ndk / 'toolchains/llvm/prebuilt'
host = 'darwin-x86_64' if sys.platform == 'darwin' else 'windows-x86_64' if os.name == 'nt' else 'linux-x86_64'
toolchain = prebuilts / host
if not toolchain.is_dir(): sys.exit(f'NDK host toolchain missing: {toolchain}')
sysroot = toolchain / 'sysroot'
arm_host = sys.platform.startswith('linux') and platform.machine().lower() in ('aarch64', 'arm64')
if arm_host:
    clang = next((shutil.which(v) for v in ('clang-19', 'clang-18', 'clang-17', 'clang') if shutil.which(v)), None)
    linker = next((shutil.which(v) for v in ('ld.lld-19', 'ld.lld-18', 'ld.lld-17', 'ld.lld') if shutil.which(v)), None)
    if not clang or not linker: sys.exit('ARM64 host needs native clang and ld.lld (apt install clang-19 lld-19).')
    resources = next(v for v in sorted((toolchain / 'lib/clang').iterdir()) if v.is_dir())
    common = [clang, f'--sysroot={sysroot}', f'-resource-dir={resources}', f'--ld-path={linker}', '--rtlib=compiler-rt']
else:
    common = [str(toolchain / 'bin/clang'), f'--sysroot={sysroot}']
abis = {'arm64-v8a':'aarch64-linux-android', 'armeabi-v7a':'armv7a-linux-androideabi', 'x86':'i686-linux-android', 'x86_64':'x86_64-linux-android'}
source = ROOT / 'app/src/main/cpp/termux'
output = Path(a.output).resolve()
output.mkdir(parents=True, exist_ok=True)
for abi in a.abis.split(','):
    triple = abis[abi]
    dest = output / abi; dest.mkdir(parents=True, exist_ok=True)
    flags = [f'--target={triple}26', '-O2', '-Wall', '-Wextra', '-Wl,-z,max-page-size=16384', '-Wl,--build-id=sha1']
    subprocess.run(common + flags + ['-fPIC', '-shared', str(source/'termux.c'), str(source/'linbox_bridge.c'), '-o', str(dest/'libtermux.so')], check=True)
    subprocess.run(common + flags + ['-fPIE', '-pie', str(source/'linbox_reprefix.c'), '-o', str(dest/'liblinbox_reprefix.so')], check=True)
    subprocess.run(common + flags + ['-fPIC', '-shared', str(ROOT/'app/src/main/cpp/gles/renderer.c'), '-o', str(dest/'libwinoid_gles.so'), '-lEGL', '-lGLESv2', '-landroid', '-llog'], check=True)
    subprocess.run(common + flags + ['-fPIE', '-pie', str(ROOT/'app/src/main/cpp/gles/arm64-runner.c'), '-o', str(dest/'libwinoid_arm64_runner.so')], check=True)
    subprocess.run(common + flags + ['-fPIE', '-pie', str(ROOT/'app/src/main/cpp/gles/wine-flock.c'), '-o', str(dest/'libwinoid_wine_flock.so')], check=True)
    print(f'{abi}: PTY, ARM64 launcher and GLES renderer built', flush=True)
print(f'NDK={ndk}; host={platform.machine()}; compiler={common[0]}; output={output}')
