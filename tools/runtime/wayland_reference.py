"""Build the pinned Wayland ABI required by the supplied Mesa binaries."""
import hashlib
import json
from pathlib import Path
import subprocess
import tarfile

ROOT = Path(__file__).resolve().parents[2]


def build_wayland():
    archive = ROOT / 'third_party/linux-arm64/wayland-1.23.1.tar.xz'
    pin = json.loads((archive.parent / 'sources.json').read_text())[archive.name]['sha256']
    if hashlib.sha256(archive.read_bytes()).hexdigest() != pin:
        raise ValueError('Wayland source digest mismatch')
    work = ROOT / 'build/linux-arm64/wayland'
    prefix = work / 'prefix'
    library = prefix / 'lib/libwayland-client.so.0'
    stamp = work / 'source.sha256'
    if library.is_file() and stamp.is_file() and stamp.read_text().strip() == pin:
        return prefix / 'lib'
    work.mkdir(parents=True, exist_ok=True)
    with tarfile.open(archive) as source:
        source.extractall(work, filter='data')
    build = work / 'native'
    command = ['python3', '-m', 'mesonbuild.mesonmain', 'setup', str(build), str(work / 'wayland-1.23.1'),
               '--prefix=' + str(prefix), '--libdir=lib', '--buildtype=release',
               '-Dtests=false', '-Ddocumentation=false', '-Ddtd_validation=false']
    if (build / 'build.ninja').is_file():
        command.append('--reconfigure')
    subprocess.run(command, check=True)
    subprocess.run(['ninja', '-C', str(build), '-j3', 'install'], check=True)
    stamp.write_text(pin + '\n')
    return prefix / 'lib'
