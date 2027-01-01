#!/usr/bin/env python3
"""Reject glibc, wrong-architecture and incomplete Bionic Wine distributions."""
import argparse
from pathlib import Path
import struct
import subprocess
import sys

SYSTEM = {'libc.so', 'libdl.so', 'libm.so', 'liblog.so', 'libandroid.so',
          'libEGL.so', 'libGLESv1_CM.so', 'libGLESv2.so', 'libGLESv3.so',
          'libOpenSLES.so', 'libaaudio.so', 'libnativewindow.so', 'libz.so',
          'libvulkan.so', 'libmediandk.so', 'libcamera2ndk.so', 'libjnigraphics.so'}
MESA_REQUIRED = ['lib/libGL.so', 'lib/libEGL.so', 'lib/libgbm.so', 'lib/libvulkan_freedreno.so',
                 'lib/dri/zink_dri.so', 'lib/dri/kgsl_dri.so', 'lib/dri/swrast_dri.so',
                 'share/vulkan/icd.d/freedreno_icd.aarch64.json']


def elf(data):
    if not data.startswith(b'\x7fELF'):
        return None
    if data[4:6] != b'\x02\x01' or struct.unpack_from('<H', data, 18)[0] != 183:
        raise ValueError('Expected ELF64 little-endian AArch64')
    phoff = struct.unpack_from('<Q', data, 32)[0]
    size, count = struct.unpack_from('<HH', data, 54)
    loads, dynamic, interpreter = [], None, None
    for index in range(count):
        kind, _, offset, address, _, length, _, _ = struct.unpack_from('<IIQQQQQQ', data, phoff + index * size)
        if kind == 1:
            loads.append((address, offset, length))
        if kind == 2:
            dynamic = (offset, length)
        if kind == 3:
            interpreter = data[offset:offset + length].rstrip(b'\0').decode()
    needed, table = [], None
    if dynamic:
        for pos in range(dynamic[0], sum(dynamic), 16):
            tag, value = struct.unpack_from('<qQ', data, pos)
            if tag == 0:
                break
            if tag == 1:
                needed.append(value)
            if tag == 5:
                table = next((offset + value - address for address, offset, length in loads if address <= value < address + length), None)
    if needed and table is None:
        raise ValueError('Missing ELF dynamic string table')
    names = [data[table + offset:].split(b'\0', 1)[0].decode() for offset in needed]
    if interpreter and interpreter != '/system/bin/linker64':
        raise ValueError('Non-Bionic interpreter: ' + interpreter)
    if any(name == 'libc.so.6' or name.startswith('ld-linux') for name in names) or b'GLIBC_' in data:
        raise ValueError('glibc dependency in Android distribution')
    if any(marker in data for marker in (b'/data/data/com.linbox/', b'@TERMUX_', b'@ROOTFS_', b'@APP_PREFIX@')):
        raise ValueError('Unrelocated LinBox build prefix in Android distribution')
    return interpreter, names


def check(root, component='wine'):
    root = root.resolve()
    usr = root / 'usr'
    wine = usr / 'opt'
    libraries = {path.name for path in usr.rglob('*') if path.is_file()}
    checked = 0
    for path in usr.rglob('*'):
        if path.is_symlink() and (not path.exists() or not path.resolve().is_relative_to(root)):
            raise ValueError('Escaping or broken runtime link: ' + str(path))
        if not path.is_file():
            continue
        with path.open('rb') as stream:
            magic = stream.read(4)
        if magic != b'\x7fELF':
            continue
        try:
            _, needed = elf(path.read_bytes())
            missing = set(needed) - libraries - SYSTEM
            if missing:
                raise ValueError('Missing Android dependencies: ' + ', '.join(sorted(missing)))
        except (ValueError, struct.error) as error:
            raise ValueError(f'{path}: {error}') from error
        checked += 1
    if not checked:
        raise ValueError('No Android ELF files')
    if component != 'wine':
        required = MESA_REQUIRED if component == 'mesa' else ['local/bin/box64', 'bin/box64']
        for name in required:
            if not (usr / name).is_file():
                raise ValueError('Missing Bionic component: ' + name)
        if component == 'box64' and elf((usr / 'bin/box64').read_bytes())[0] != '/system/bin/linker64':
            raise ValueError('Box64 must use the Android linker')
        print(f'Bionic {component} ELF and dependency closure PASS ({checked} files)')
        return
    for name in MESA_REQUIRED:
        if not (usr / name).is_file():
            raise ValueError('Missing Wine GPU dependency: ' + name)
    loader = wine / 'lib/wine/aarch64-unix/wine'
    if not loader.is_file():
        loader = wine / 'bin/wine'
    result = elf(loader.read_bytes())
    if not result or result[0] != '/system/bin/linker64':
        raise ValueError('Wine must be a Bionic executable')
    required = ['lib/wine/aarch64-unix/ntdll.so', 'lib/wine/aarch64-unix/winex11.so',
                'lib/wine/aarch64-unix/winepulse.so', 'lib/wine/aarch64-unix/winealsa.so',
                'lib/wine/aarch64-unix/winegstreamer.so', 'lib/wine/aarch64-windows/ntdll.dll',
                'lib/wine/aarch64-windows/winex11.drv',
                'lib/wine/aarch64-windows/winepulse.drv', 'lib/wine/i386-windows/winepulse.drv',
                'lib/wine/aarch64-windows/libarm64ecfex.dll', 'lib/wine/aarch64-windows/libwow64fex.dll',
                'lib/wine/i386-windows/ntdll.dll', 'share/wine/wine.inf',
                'share/locale/zh_CN/LC_MESSAGES/wine.mo', 'share/wine/nls/locale.nls',
                'share/wine/fonts/tahoma.ttf']
    for name in required:
        if not (wine / name).is_file():
            raise ValueError('Missing Wine component: ' + name)
    for arch, machine in [('aarch64', 0xaa64), ('i386', 0x14c)]:
        data = (wine / f'lib/wine/{arch}-windows/ntdll.dll').read_bytes()
        offset = struct.unpack_from('<I', data, 0x3c)[0]
        if data[offset:offset + 4] != b'PE\0\0' or struct.unpack_from('<H', data, offset + 4)[0] != machine:
            raise ValueError('Wrong Windows architecture: ' + arch)
    if not checked:
        raise ValueError('No Android ELF files')
    subprocess.run([sys.executable, Path(__file__).resolve().parents[2] / 'third_party/linbox-bionic/verify-arm64x.py',
                    wine / 'lib/wine/aarch64-windows/ntdll.dll', wine / 'lib/wine/aarch64-windows/kernel32.dll'], check=True)
    print(f'Bionic AArch64 ELF and dependency closure PASS ({checked} files)')


if __name__ == '__main__':
    parser = argparse.ArgumentParser()
    parser.add_argument('root', type=Path)
    parser.add_argument('--component', choices=['wine', 'mesa', 'box64'], default='wine')
    args = parser.parse_args()
    check(args.root, component=args.component)
