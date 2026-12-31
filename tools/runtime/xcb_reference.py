"""Build the pinned XCB ABI used by the supplied Turnip's DRI3/Present code."""
import hashlib
import json
import os
from pathlib import Path
import subprocess
import tarfile

ROOT = Path(__file__).resolve().parents[2]


def remove_build_paths(prefix):
    for library in sorted({p.resolve() for p in (prefix / 'lib').glob('libxcb*.so*')}):
        subprocess.run(['patchelf', '--remove-rpath', str(library)], check=True)


def build_xcb():
    sources = ROOT / 'third_party/linux-arm64'
    pins = json.loads((sources / 'sources.json').read_text())
    names = ['xcb-proto-1.17.0', 'libxcb-1.17.0']
    hashes = []
    work = ROOT / 'build/linux-arm64/xcb'
    prefix = work / 'prefix'
    for name in names:
        archive = sources / (name + '.tar.xz')
        pin = pins[archive.name]['sha256']
        if hashlib.sha256(archive.read_bytes()).hexdigest() != pin:
            raise ValueError('XCB source digest mismatch: ' + name)
        hashes.append(pin)
    stamp = work / 'source.sha256'
    marker = ':'.join(hashes)
    if (prefix / 'lib/libxcb-present.so.0').is_file() and stamp.is_file() and stamp.read_text().strip() == marker:
        remove_build_paths(prefix)
        return prefix / 'lib'
    work.mkdir(parents=True, exist_ok=True)
    for name in names:
        with tarfile.open(sources / (name + '.tar.xz')) as archive:
            archive.extractall(work, filter='data')
    env = {**os.environ, 'PKG_CONFIG_PATH': str(prefix / 'lib/pkgconfig') + ':' + str(prefix / 'share/pkgconfig'),
           'PYTHONPATH': str(work / names[0]), 'PYTHON': 'python3'}
    for name in names:
        source = work / name
        command = [str(source / 'configure'), '--prefix=' + str(prefix), '--libdir=' + str(prefix / 'lib')]
        if name.startswith('libxcb'):
            command += ['--disable-static', '--disable-devel-docs']
        subprocess.run(command, cwd=source, env=env, check=True)
        subprocess.run(['make', '-j3', 'install'], cwd=source, env=env, check=True)
    remove_build_paths(prefix)
    stamp.write_text(marker + '\n')
    return prefix / 'lib'
