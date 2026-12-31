#!/usr/bin/env python3
"""Build the pinned Bionic Zink/GLES VirGL server for Minecraft."""
import argparse
import hashlib
import json
import os
import platform
import shutil
import subprocess
import tarfile
from pathlib import Path
from build_zink import build as build_zink
from build_adrenotools import build as build_adrenotools

ROOT = Path(__file__).resolve().parents[2]
SOURCES = ROOT / 'third_party/minecraft-gpu'


def run(*args, **kwargs):
    subprocess.run(list(map(str, args)), check=True, **kwargs)


def main():
    parser = argparse.ArgumentParser(description=__doc__)
    parser.add_argument('--output', required=True)
    parser.add_argument('--ndk', default=os.environ.get('ANDROID_NDK_HOME', ''))
    args = parser.parse_args()
    ndk = Path(args.ndk)
    toolchain = ndk / 'toolchains/llvm/prebuilt/linux-x86_64'
    if not toolchain.is_dir():
        parser.error('Set ANDROID_NDK_HOME to Android NDK r26d.')
    native_arm = platform.machine().lower() in ('aarch64', 'arm64')
    compiler = shutil.which('clang-19') if native_arm else str(toolchain / 'bin/clang')
    linker = shutil.which('ld.lld-19') if native_arm else str(toolchain / 'bin/ld.lld')
    archiver = shutil.which('llvm-ar-19') if native_arm else str(toolchain / 'bin/llvm-ar')
    if not all((compiler, linker, archiver)):
        parser.error('Build requires clang-19, lld-19 and llvm-19 on ARM64 hosts.')
    work = ROOT / 'build/minecraft-gpu'
    work.mkdir(parents=True, exist_ok=True)
    for name, info in json.loads((SOURCES / 'sources.json').read_text()).items():
        archive = SOURCES / (name + '.tar.xz')
        assert hashlib.sha256(archive.read_bytes()).hexdigest() == info['sha256'], archive
        dest = work / name
        if dest.exists():
            shutil.rmtree(dest)
        dest.mkdir()
        with tarfile.open(archive) as source:
            source.extractall(dest, filter='data')
    run('patch', '-p1', '-i', SOURCES / 'android-surfaceless.patch', cwd=work / 'virglrenderer')
    run('patch', '--fuzz=0', '-p1', '-i', SOURCES / 'virgl-wrapper-vertex-types.patch', cwd=work / 'virglrenderer')
    run('patch', '-p1', '-i', SOURCES / 'epoxy-osmesa.patch', cwd=work / 'libepoxy')
    for name in ['egl-context.c', 'egl-context.h']:
        shutil.copyfile(ROOT / 'app/src/main/cpp/minecraft' / name, work / 'virglrenderer/vtest' / name)
    pkgconfig = shutil.which('pkg-config') or shutil.which('pkgconf')
    if not pkgconfig:
        pkgbuild = work / 'pkgconf-build'
        if not pkgbuild.exists():
            run('python3', '-m', 'mesonbuild.mesonmain', 'setup', pkgbuild, work / 'pkgconf', '-Dbuildtype=release')
        run('ninja', '-C', pkgbuild, '-j3', 'pkgconf')
        pkgconfig = str(pkgbuild / 'pkgconf')
    prefix = work / 'prefix'
    pc = prefix / 'lib/pkgconfig'
    pc.mkdir(parents=True, exist_ok=True)
    # Only the DRM declarations are used; the surfaceless backend opens no DRM device.
    (pc / 'libdrm.pc').write_text(chr(10).join(['Name: libdrm headers', 'Description: DRM declarations for surfaceless VirGL', 'Version: 2.4.50', '']))
    sysroot = toolchain / 'sysroot'
    resources = next(p for p in sorted((toolchain / 'lib/clang').iterdir()) if p.is_dir())
    if native_arm:
        # Clang's intrinsic headers must match the running compiler. Retain
        # the NDK's Android compiler-rt binaries, not the host glibc runtime.
        hybrid = work / 'clang-resource'
        hybrid.mkdir(exist_ok=True)
        host_resources = Path(subprocess.check_output([compiler, '--print-resource-dir'], text=True).strip())
        for name, target in [('include', host_resources / 'include'), ('lib', resources / 'lib')]:
            (hybrid / name).unlink(missing_ok=True)
            (hybrid / name).symlink_to(target)
        resources = hybrid
    compiler_flags = [compiler, '--target=aarch64-linux-android26', f'--sysroot={sysroot}',
                      f'-resource-dir={resources}', '--rtlib=compiler-rt']
    flags = ['-O2', '-fPIC', '-Wno-incompatible-pointer-types', '-Wno-implicit-function-declaration',
             '-I' + str(SOURCES), '-I' + str(sysroot / 'usr/include/drm')]
    link = ['--ld-path=' + linker, '-Wl,--threads=1', '-Wl,-z,max-page-size=16384', '-llog']
    cross = work / 'android.ini'
    cross.write_text(f"""[binaries]
c = {compiler_flags!r}
cpp = {[compiler.replace('clang-19', 'clang++-19') if native_arm else str(toolchain / 'bin/clang++'), *compiler_flags[1:]]!r}
ar = {archiver!r}
pkg-config = {pkgconfig!r}
[properties]
needs_exe_wrapper = true
[built-in options]
c_args = {flags!r}
c_link_args = {link!r}
cpp_args = {['-O2', '-fPIC', '-stdlib=libc++']!r}
cpp_link_args = {[*link, '-static-libstdc++', '-unwindlib=libunwind']!r}
pkg_config_path = {[str(pc)]!r}
[host_machine]
system = 'android'
cpu_family = 'aarch64'
cpu = 'armv8'
endian = 'little'
""")
    env = {**os.environ, 'PKG_CONFIG_LIBDIR': str(pc)}
    for name, options in [('libepoxy', ['-Dglx=no', '-Degl=yes', '-Dx11=false']),
                          ('virglrenderer', ['-Dplatforms=egl'])]:
        build = work / (name + '-build')
        if build.exists():
            shutil.rmtree(build)
        run('python3', '-m', 'mesonbuild.mesonmain', 'setup', build, work / name,
            '--cross-file', cross, '--prefix', prefix, '--libdir', 'lib',
            '-Dbuildtype=release', '-Dtests=false', *options, env=env)
        # Meson may emit an empty rpath on this ARM64 cross-build host.
        ninja = build / 'build.ninja'
        ninja.write_text(ninja.read_text().replace('-Wl,-rpath, ', ''))
        run('ninja', '-C', build, '-j3', 'install' if name == 'libepoxy' else 'all', env=env)
    dest = Path(args.output) / 'arm64-v8a'
    dest.mkdir(parents=True, exist_ok=True)
    zink_cross = work / 'zink-android.ini'
    zink_cross.write_text(cross.read_text().replace(str(pc), str(ROOT / 'build/minecraft-zink/pkgconfig')))
    build_adrenotools(compiler_flags, link, dest)
    build_zink(zink_cross, dest, env)
    virgl = work / 'virglrenderer-build'
    for source in [prefix / 'lib/libepoxy.so', virgl / 'src/libvirglrenderer.so',
                   virgl / 'vtest/libvirgl_test_server.so']:
        shutil.copyfile(source, dest / source.name)
    run(*compiler_flags, *flags, *link, '-fPIE', '-pie',
        '-I' + str(work / 'libepoxy/include'), '-I' + str(work / 'libepoxy-build/include'),
        ROOT / 'app/src/main/cpp/minecraft/gpu-server.c', '-L' + str(dest),
        ROOT / 'app/src/main/cpp/minecraft/driver-info.c',
        '-lvirgl_test_server', '-lvirglrenderer', '-lepoxy', '-ldl', '-lm',
        '-o', dest / 'libwinoid_linux_gpu.so')
    (dest / 'libwinoid_minecraft_gpu.so').unlink(missing_ok=True)
    print('Shared Linux ARM64 Android GLES server built:', dest, flush=True)


if __name__ == '__main__':
    main()
