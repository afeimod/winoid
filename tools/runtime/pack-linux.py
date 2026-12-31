#!/usr/bin/env python3
"""Build a clean Ubuntu ARM64 userspace and the tested Mesa graphics overlay.

The input is the pinned official Ubuntu Base archive, never the build host's
home, /etc, credentials or installed development environment.
"""
import argparse
import hashlib
import json
import posixpath
import re
import shutil
import subprocess
import tarfile
import tempfile
from pathlib import Path
from mesa_reference import stage_mesa

ROOT = Path(__file__).resolve().parents[2]
ASSETS = ROOT / 'app/src/main/assets/linux-arm64'
BUILD = ROOT / 'build/linux-arm64'
SOURCES = ROOT / 'third_party/linux-arm64/sources.json'


def digest(path):
    h = hashlib.sha256()
    with path.open('rb') as stream:
        for block in iter(lambda: stream.read(1024 * 1024), b''):
            h.update(block)
    return h.hexdigest()


def compress(tarpath, target, unpacked_size):
    # Spend CPU at build time. Keep the Android streaming decoder's 4 MiB window.
    subprocess.run(['zstd', '-q', '--ultra', '-22', '--single-thread', '--zstd=wlog=22',
                    '-f', str(tarpath), '-o', str(target)], check=True)
    return {'file': target.name, 'sha256': digest(target), 'size': target.stat().st_size,
            'unpackedSize': unpacked_size}


def recompress():
    # A codec-only change must not invalidate existing installations or APEs.
    manifest_path = ASSETS / 'runtime.json'
    manifest = json.loads(manifest_path.read_text())
    with tempfile.TemporaryDirectory(dir=BUILD) as directory:
        stage = Path(directory)
        for entry in manifest['archives']:
            if Path(entry['file']).name != entry['file'] or not entry['file'].endswith('.tar.zst'):
                raise ValueError('Invalid Linux archive name')
            source = ASSETS / entry['file']
            if source.stat().st_size != entry['size'] or digest(source) != entry['sha256']:
                raise ValueError('Linux archive mismatch: ' + source.name)
            tarpath = stage / source.stem
            target = stage / source.name
            subprocess.run(['zstd', '-dq', str(source), '-o', str(tarpath)], check=True)
            entry.update(compress(tarpath, target, entry['unpackedSize']))
            with subprocess.Popen(['zstd', '-dc', str(target)], stdout=subprocess.PIPE) as decoder:
                decoded_hash = hashlib.file_digest(decoder.stdout, 'sha256').hexdigest()
                if decoder.wait() or decoded_hash != digest(tarpath):
                    raise ValueError('Recompression changed the tar: ' + source.name)
            tarpath.unlink()
        (stage / manifest_path.name).write_text(json.dumps(manifest, indent=2) + '\n')
        for entry in manifest['archives']:
            (stage / entry['file']).replace(ASSETS / entry['file'])
        (stage / manifest_path.name).replace(manifest_path)
    return manifest


def pack(source, target):
    tarpath = BUILD / target.stem
    size = 0
    with tarfile.open(tarpath, 'w', format=tarfile.PAX_FORMAT) as archive:
        for path in sorted(source.rglob('*')):
            info = archive.gettarinfo(str(path), path.relative_to(source).as_posix())
            if not (info.isfile() or info.isdir() or info.issym() or info.islnk()):
                raise ValueError('Unsupported image member: ' + str(path))
            info.uid = info.gid = info.mtime = 0
            info.uname = info.gname = ''
            info.mode &= 0o777
            if info.issym() and info.linkname.startswith('/'):
                info.linkname = posixpath.relpath(info.linkname.lstrip('/'), posixpath.dirname(info.name))
            if info.isfile():
                size += info.size
                with path.open('rb') as stream:
                    archive.addfile(info, stream)
            else:
                archive.addfile(info)
    info = compress(tarpath, target, size)
    tarpath.unlink()
    return info


def main():
    parser = argparse.ArgumentParser(description=__doc__)
    parser.add_argument('--base', type=Path, default=BUILD / 'ubuntu-base-24.04.5-base-arm64.tar.gz')
    parser.add_argument('--recompress', action='store_true',
                        help='Recompress the shipped archives without rebuilding Ubuntu or Mesa')
    args = parser.parse_args()
    BUILD.mkdir(parents=True, exist_ok=True)
    if args.recompress:
        print(json.dumps(recompress()['archives'], indent=2))
        return
    sources = json.loads(SOURCES.read_text())
    assert digest(args.base) == sources[args.base.name]['sha256'], 'Ubuntu Base digest mismatch'
    ASSETS.mkdir(parents=True, exist_ok=True)
    base = BUILD / 'base-stage'
    shutil.rmtree(base, ignore_errors=True)
    base.mkdir(parents=True)
    with tarfile.open(args.base) as archive:
        members = []
        for member in archive:
            if member.isdev() or member.isfifo():
                continue
            if member.issym() and member.linkname.startswith('/'):
                member.linkname = posixpath.relpath(member.linkname.lstrip('/'), posixpath.dirname(member.name))
            members.append(member)
        archive.extractall(base, members=members, filter='data')
    # Only public defaults; mutable home/modules/app data are bound at launch.
    for directory in ['dev', 'proc', 'sys', 'tmp', 'run/winoid-gpu', 'home/winoid',
                      'opt/winoid/modules', 'app', 'usr/local/bin']:
        (base / directory).mkdir(parents=True, exist_ok=True)
    (base / 'etc/resolv.conf').unlink(missing_ok=True)
    (base / 'etc/resolv.conf').write_text('nameserver 1.1.1.1\nnameserver 8.8.8.8\n')
    (base / 'etc/hostname').write_text('winoid\n')
    (base / 'etc/hosts').write_text('127.0.0.1 localhost winoid\n::1 localhost\n')
    (base / 'etc/profile.d/winoid.sh').write_text(
        'export DISPLAY=${DISPLAY:-:13}\n'
        'export PULSE_SERVER=${PULSE_SERVER:-tcp:127.0.0.1:4713}\n'
        'export WINEPREFIX=${WINEPREFIX:-$HOME/wine}\n')
    base_info = pack(base, ASSETS / 'ubuntu-base.tar.zst')

    overlay = BUILD / 'graphics-stage'
    shutil.rmtree(overlay, ignore_errors=True)
    lib = overlay / 'opt/winoid/graphics/lib'
    lib.mkdir(parents=True)
    search = [ROOT / 'build/minecraft/stage/lib', Path('/usr/lib/aarch64-linux-gnu'),
              Path('/usr/lib/aarch64-linux-gnu/dri')]
    pending = ['libEGL.so.1', 'libEGL_mesa.so.0', 'libGL.so.1', 'libGLX.so.0',
               'libGLX_mesa.so.0', 'libGLdispatch.so.0', 'swrast_dri.so']
    # Keep Ubuntu's loader/libc together. The separate glibc 2.44 fast prefix
    # remains available to Minecraft and other explicit-loader applications.
    system = {'libc.so.6', 'libm.so.6', 'libdl.so.2', 'libpthread.so.0', 'librt.so.1',
              'ld-linux-aarch64.so.1', 'libresolv.so.2', 'libutil.so.1'}
    origins = {}
    while pending:
        name = pending.pop()
        if name in origins or name in system:
            continue
        origin = next((folder / name for folder in search if (folder / name).is_file()), None)
        if origin is None:
            raise ValueError('Missing graphics dependency ' + name)
        header = subprocess.check_output(['readelf', '-h', str(origin)], text=True)
        assert 'AArch64' in header, origin
        shutil.copyfile(origin, lib / name)
        origins[name] = {'sha256': digest(origin), 'source': str(origin.relative_to(ROOT)) if origin.is_relative_to(ROOT) else str(origin)}
        dynamic = subprocess.check_output(['readelf', '-d', str(origin)], text=True)
        pending += re.findall(r'\(NEEDED\).*?\[(.*?)\]', dynamic)
    subprocess.run(['gcc', '-O2', '-Wall', '-shared', '-fPIC',
                    str(ROOT / 'examples/ape/minecraft/cpu.c'), '-o', str(lib / 'winoid-cpu.so')], check=True)
    graphics = lib.parent
    (graphics / 'egl.json').write_text(json.dumps({'file_format_version': '1.0.0', 'ICD': {'library_path': 'libEGL_mesa.so.0'}}) + '\n')
    notices = graphics / 'notices'
    notices.mkdir()
    packages = set()
    for name, info in origins.items():
        path = Path(info['source'])
        if not path.is_absolute():
            path = ROOT / path
        result = subprocess.run(['dpkg-query', '-S', str(path.resolve())], capture_output=True, text=True)
        if result.returncode:
            # Staged copies are matched to their host library by content.
            path = next((p / name for p in search[1:] if (p / name).is_file()), path)
            result = subprocess.run(['dpkg-query', '-S', str(path.resolve())], capture_output=True, text=True)
        packages.update(line.split(':')[0] for line in result.stdout.splitlines())
    for package in sorted(packages):
        copyright = Path('/usr/share/doc') / package / 'copyright'
        if copyright.is_file():
            shutil.copyfile(copyright, notices / (package + '.txt'))
    for path in Path('/usr/share/common-licenses').iterdir():
        if path.is_file():
            shutil.copyfile(path, notices / path.name)
    shutil.copyfile(ROOT / 'examples/ape/minecraft/cpu.c', notices / 'cpu.c')
    (notices / 'dependencies.json').write_text(json.dumps(origins, indent=2) + '\n')
    reference_mesa = stage_mesa(graphics, search, system)
    subprocess.run(['python3', str(ROOT / 'tools/minecraft/build_glfw.py'),
                    '--output', str(graphics / 'minecraft/libglfw.so')], check=True)
    shutil.copyfile(ROOT / 'app/src/main/assets/minecraft-gpu-notices/mesa-notices.txt', notices / 'reference-mesa.txt')
    graphics_info = pack(overlay, ASSETS / 'graphics.tar.zst')
    core_assets = ROOT / 'app/src/main/assets/arm64-linux'
    core = {name: (core_assets / (name + '.sha256')).read_text().strip() for name in ['glibc', 'support']}
    image_id = hashlib.sha256(('\n'.join([base_info['sha256'], graphics_info['sha256'], *core.values()])).encode()).hexdigest()[:20]
    manifest = {'format': 1, 'architecture': 'aarch64', 'distribution': 'Ubuntu Base 24.04.5',
                'imageId': image_id, 'archives': [base_info, graphics_info], 'core': core,
                'coreDirectory': 'opt/winoid/runtime-' + core['glibc'][:12] + '-' + core['support'][:12],
                'graphicsDirectory': 'opt/winoid/graphics', 'sources': sources,
                'referenceMesa': {'version': reference_mesa['version'], 'drivers': reference_mesa['drivers'],
                                  'provenance': 'opt/winoid/graphics/mesa/provenance.json'}}
    (ASSETS / 'runtime.json').write_text(json.dumps(manifest, indent=2) + '\n')
    print(json.dumps({k: manifest[k] for k in ['imageId', 'distribution', 'archives']}, indent=2), flush=True)


if __name__ == '__main__':
    main()
