#!/usr/bin/env python3
"""Build a standalone Bionic OSMesa/Zink library using Android's Vulkan loader.

OSMesa supplies the offscreen context API, not a CPU rasterizer. Only Zink is
compiled in; Vulkan device selection and shader execution stay in the driver.
"""
import hashlib
import json
import os
from pathlib import Path
import shutil
import subprocess
import tarfile
import filecmp
import configparser

ROOT = Path(__file__).resolve().parents[2]
SOURCES = ROOT / 'third_party/minecraft-gpu'
OPTIONS = ['-Dplatforms=', '-Dgallium-drivers=zink', '-Dvulkan-drivers=',
           '-Dglx=disabled', '-Degl=disabled', '-Dgbm=disabled',
           '-Dosmesa=true', '-Dshared-glapi=disabled', '-Dgles1=disabled', '-Dgles2=disabled',
           '-Dllvm=disabled', '-Dzlib=enabled', '-Dzstd=disabled', '-Dexpat=disabled',
           '-Dlibunwind=disabled', '-Dbuild-tests=false', '-Dvideo-codecs=',
           '-Dgallium-va=disabled', '-Dgallium-vdpau=disabled', '-Dgallium-opencl=disabled']
PATCHES = ['osmesa-zink.patch', 'zink-pipeline-failure.patch', 'zink-wrapper-vertex-input.patch',
           'zink-wrapper-static-pipeline.patch', 'zink-wrapper-shader-inputs.patch']


def build(cross, dest, env):
    info = json.loads((SOURCES / 'zink-source.json').read_text())
    archive = SOURCES / 'mesa.tar.xz'
    if hashlib.sha256(archive.read_bytes()).hexdigest() != info['sha256']:
        raise ValueError('Mesa source integrity failure')
    work = ROOT / 'build/minecraft-zink'
    source = work / 'source' / ('mesa-' + info['version'])
    builddir = work / 'android'
    # Validate the full source tree against a freshly extracted, patched copy.
    # Preserve identical files' mtimes so native incremental builds remain useful.
    candidate = work / 'source-check'
    shutil.rmtree(candidate, ignore_errors=True)
    candidate.mkdir(parents=True)
    with tarfile.open(archive) as stream:
        stream.extractall(candidate, filter='data')
    pinned = candidate / source.name
    for patch in PATCHES:
        subprocess.run(['patch', '-p1', '-i', str(SOURCES / patch)], cwd=pinned, check=True)
    screen = pinned / 'src/gallium/drivers/zink/zink_screen.c'
    original = screen.read_text()
    needle = 'screen->loader_lib = util_dl_open(VK_LIBNAME);'
    assert needle in original
    screen.write_text(original.replace(needle,
        'const char *winoid_loader = getenv("WINOID_VULKAN_LIBRARY");\n'
        '   screen->loader_lib = util_dl_open(winoid_loader && *winoid_loader ? winoid_loader : VK_LIBNAME);'))
    expected = {p.relative_to(pinned) for p in pinned.rglob('*')}
    source.mkdir(parents=True, exist_ok=True)
    if source.exists():
        for path in sorted(source.rglob('*'), reverse=True):
            if path.relative_to(source) not in expected:
                if path.is_dir() and not path.is_symlink(): path.rmdir()
                else: path.unlink()
    for path in sorted(pinned.rglob('*')):
        target = source / path.relative_to(pinned)
        if path.is_symlink():
            if not target.is_symlink() or os.readlink(target) != os.readlink(path):
                target.unlink(missing_ok=True)
                target.symlink_to(os.readlink(path))
        elif path.is_dir():
            target.mkdir(parents=True, exist_ok=True)
        elif not target.is_file() or not filecmp.cmp(path, target, shallow=False):
            target.unlink(missing_ok=True)
            shutil.copyfile(path, target)
    shutil.rmtree(candidate)
    # No system/host pkg-config files may leak glibc libraries into Bionic.
    empty_pc = work / 'pkgconfig'
    empty_pc.mkdir(exist_ok=True)
    (empty_pc / 'zlib.pc').write_text('Name: zlib\nDescription: Android public zlib\nVersion: 1.2.13\nLibs: -lz\n')
    buildenv = {**env, 'PKG_CONFIG_LIBDIR': str(empty_pc)}
    reconfigure = ['--reconfigure'] if (builddir / 'meson-private/coredata.dat').is_file() else []
    machine = configparser.ConfigParser()
    machine.read(cross)
    # Meson retains initial machine-file option defaults on reconfigure. Pass
    # current flags explicitly so NDK/linker changes cannot leave stale values.
    flags = ['-D' + name + '=' + machine['built-in options'][name]
             for name in ['c_args', 'cpp_args', 'c_link_args', 'cpp_link_args']]
    subprocess.run(['python3', '-m', 'mesonbuild.mesonmain', 'setup', *reconfigure, str(builddir), str(source),
                    '--cross-file', str(cross), '-Dbuildtype=release', '-Db_ndebug=true', *OPTIONS, *flags],
                   env=buildenv, check=True)
    subprocess.run(['ninja', '-C', str(builddir), '-j3', 'src/gallium/targets/osmesa/libwinoid_zink.so'],
                   env=buildenv, check=True)
    shutil.copyfile(builddir / 'src/gallium/targets/osmesa/libwinoid_zink.so', dest / 'libwinoid_zink.so')
