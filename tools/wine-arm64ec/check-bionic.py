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


def pe_ui_languages(data):
    """Read LANGIDs from embedded PE menus, dialogs and string tables."""
    if data[:2] != b'MZ':
        raise ValueError('Expected a Windows PE image')
    pe = struct.unpack_from('<I', data, 0x3c)[0]
    if data[pe:pe + 4] != b'PE\0\0':
        raise ValueError('Missing PE signature')
    sections = struct.unpack_from('<H', data, pe + 6)[0]
    opt_size = struct.unpack_from('<H', data, pe + 20)[0]
    opt = pe + 24
    magic = struct.unpack_from('<H', data, opt)[0]
    if magic not in (0x10b, 0x20b):
        raise ValueError('Unsupported PE optional header')
    directories = opt + (112 if magic == 0x20b else 96)
    rva, size = struct.unpack_from('<II', data, directories + 16)
    if not rva or not size:
        return set()

    def file_offset(address, length):
        for index in range(sections):
            section = opt + opt_size + index * 40
            _, virtual, raw_size, raw = struct.unpack_from('<IIII', data, section + 8)
            offset = address - virtual
            if 0 <= offset and offset + length <= raw_size and raw + offset + length <= len(data):
                return raw + offset
        raise ValueError('Unmapped PE resource data')

    base = file_offset(rva, size)

    def entries(offset):
        if offset + 16 > size:
            raise ValueError('Invalid PE resource directory')
        named, ids = struct.unpack_from('<HH', data, base + offset + 12)
        if offset + 16 + (named + ids) * 8 > size:
            raise ValueError('Invalid PE resource entries')
        for index in range(named + ids):
            yield struct.unpack_from('<II', data, base + offset + 16 + index * 8)

    languages = set()
    for kind, names in entries(0):
        if kind not in (4, 5, 6) or not names & 0x80000000:
            continue
        for _, translations in entries(names & 0x7fffffff):
            if not translations & 0x80000000:
                raise ValueError('Missing PE resource language directory')
            for language, leaf in entries(translations & 0x7fffffff):
                if leaf & 0x80000000 or leaf + 16 > size:
                    raise ValueError('Invalid PE resource leaf')
                address, length = struct.unpack_from('<II', data, base + leaf)
                if length:
                    file_offset(address, length)
                    languages.add(language)
    return languages


def check_wine_translations(wine):
    # Wine's .mo catalogs are build inputs to wrc, not installed runtime files.
    # Check the installed UI resources in both native and WoW64 modules instead.
    for arch in ('aarch64', 'i386'):
        for name in ('shell32.dll', 'winecfg.exe'):
            path = wine / f'lib/wine/{arch}-windows' / name
            try:
                if 0x0804 not in pe_ui_languages(path.read_bytes()):
                    raise ValueError('Missing embedded zh_CN UI resources (LANGID 0x0804)')
            except (OSError, ValueError, struct.error) as error:
                raise ValueError(f'{path}: {error}') from error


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
    # A softpipe-only swrast library can exist without the VirGL guest driver.
    # Reject such an archive before advertising the transport in a Wine APE.
    gallium = list((usr / 'lib').glob('libgallium*.so*')) + list((usr / 'lib/dri').glob('*swrast*.so'))
    if not any(b'virpipe' in path.read_bytes() for path in gallium if path.is_file()):
        raise ValueError('Missing Bionic Mesa virpipe driver; rebuild with gallium-drivers=virgl')
    for name in MESA_REQUIRED:
        if not (usr / name).is_file():
            raise ValueError('Missing Wine GPU dependency: ' + name)
    display = usr / 'bin/winoid-wine-display'
    display_elf = elf(display.read_bytes()) if display.is_file() else None
    if not display_elf or display_elf[0] != '/system/bin/linker64':
        raise ValueError('Missing Bionic Wine native display helper; rebuild the runtime archive')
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
                'share/wine/nls/locale.nls',
                'share/wine/fonts/tahoma.ttf']
    for name in required:
        if not (wine / name).is_file():
            raise ValueError('Missing Wine component: ' + name)
    check_wine_translations(wine)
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
