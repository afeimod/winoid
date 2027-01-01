#!/usr/bin/env python3
"""Build the ARM64 glibc VirGL server for the shared Mesa drivers."""
import argparse
import hashlib
import json
import os
from pathlib import Path
import platform
import shutil
import subprocess as sp
import sys
import tarfile

ROOT = Path(__file__).resolve().parents[2]
SOURCES = ROOT / 'third_party/minecraft-gpu'
CONTEXT = ROOT / 'app/src/main/cpp/minecraft'


def build(output, ndk):
    work = ROOT / 'build/mesa-virgl'
    work.mkdir(parents=True, exist_ok=True)
    prefix = work / 'prefix'
    pc = prefix / 'lib/pkgconfig'
    pc.mkdir(parents=True, exist_ok=True)
    (pc / 'libdrm.pc').write_text('Name: libdrm headers\nDescription: DRM declarations for surfaceless VirGL\nVersion: 2.4.50\n')
    ndk_headers = Path(ndk) / 'toolchains/llvm/prebuilt/linux-x86_64/sysroot/usr/include/drm'
    if not (ndk_headers / 'drm.h').is_file():
        raise SystemExit('Set ANDROID_NDK_HOME to the Android NDK for DRM headers.')
    arm = platform.machine().lower() in ('aarch64', 'arm64')
    cc = shutil.which('gcc' if arm else 'aarch64-linux-gnu-gcc')
    if not cc:
        raise SystemExit('Install GCC for AArch64 (gcc-aarch64-linux-gnu on x86_64).')
    env = {**os.environ, 'PKG_CONFIG_LIBDIR': str(pc), 'PKG_CONFIG_PATH': ''}
    machine = work / 'aarch64.ini'
    machine.write_text(f"""[binaries]
c = {cc!r}
ar = 'aarch64-linux-gnu-ar'
strip = 'aarch64-linux-gnu-strip'
pkg-config = 'pkg-config'
[built-in options]
c_args = {['-I' + str(SOURCES), '-I' + str(ndk_headers)]!r}
c_link_args = ['-Wl,-z,max-page-size=16384']
[properties]
needs_exe_wrapper = true
[host_machine]
system = 'linux'
cpu_family = 'aarch64'
cpu = 'aarch64'
endian = 'little'
""")

    def run(*args, **kwargs):
        sp.run(list(map(str, args)), env=env, check=True, **kwargs)

    pins = json.loads((SOURCES / 'sources.json').read_text())
    for name in ('libepoxy', 'virglrenderer'):
        source, obj = work / name, work / (name + '-build')
        for path in (source, obj):
            shutil.rmtree(path, ignore_errors=True)
        source.mkdir()
        archive = SOURCES / (name + '.tar.xz')
        if hashlib.sha256(archive.read_bytes()).hexdigest() != pins[name]['sha256']:
            raise ValueError('Source checksum mismatch: ' + name)
        with tarfile.open(archive) as bundle:
            bundle.extractall(source, filter='data')
        if name == 'libepoxy':
            run('patch', '--fuzz=0', '-p1', '-i', SOURCES / 'epoxy-osmesa.patch', cwd=source)
            options = ['-Dglx=no', '-Degl=yes', '-Dx11=false']
        else:
            for patch in ('android-surfaceless.patch', 'virgl-wrapper-vertex-types.patch'):
                run('patch', '--fuzz=0', '-p1', '-i', SOURCES / patch, cwd=source)
            for filename in ('egl-context.c', 'egl-context.h'):
                shutil.copyfile(CONTEXT / filename, source / 'vtest' / filename)
            # Use the same EGL context and draw validation for probe and service.
            server = source / 'vtest/vtest_server.c'
            code = server.read_text().replace('#include "vtest.h"', '#include "vtest.h"\n#include "egl-context.h"')
            probe = '''   if (argc == 2 && !strcmp(argv[1], "--probe")) {
      int ret = winoid_egl_init();
      winoid_egl_cleanup();
      return ret != 0;
   }
'''
            server.write_text(code.replace('   vtest_server_getenv();', probe + '   vtest_server_getenv();', 1))
            # Linux libc declares memfd_create. Keep the existing raw syscall,
            # including compatibility with Android's lack of /dev/shm.
            shm = source / 'vtest/vtest_shm.c'
            shm.write_text(shm.read_text().replace('memfd_create(', 'vtest_memfd_create('))
            options = ['-Dplatforms=egl']
        run(sys.executable, '-m', 'mesonbuild.mesonmain', 'setup', obj, source,
            '--cross-file', machine, '--prefix', prefix, '--libdir', 'lib',
            '-Dbuildtype=release', '-Dtests=false', '-Ddefault_library=static', *options)
        run('ninja', '-C', obj, '-j3', 'install' if name == 'libepoxy' else 'vtest/virgl_test_server')

    output.mkdir(parents=True, exist_ok=True)
    run('aarch64-linux-gnu-strip', '-o', output / 'virgl_test_server', obj / 'vtest/virgl_test_server')
    for name, license_file in [('libepoxy', 'COPYING'), ('virglrenderer', 'COPYING')]:
        shutil.copyfile(work / name / license_file, output / (name + '-COPYING'))


if __name__ == '__main__':
    parser = argparse.ArgumentParser(description=__doc__)
    parser.add_argument('--output', type=Path, required=True)
    parser.add_argument('--ndk', default=os.environ.get('ANDROID_NDK_HOME', ''))
    args = parser.parse_args()
    build(args.output, args.ndk)
