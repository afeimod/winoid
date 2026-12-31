#!/usr/bin/env python3
"""Install pinned Android PRoot and dependencies into the APK ABI directory."""
import argparse
import hashlib
import json
import subprocess
import tempfile
from pathlib import Path

ROOT = Path(__file__).resolve().parents[2]
SOURCE = ROOT / 'third_party/linux-arm64'
parser = argparse.ArgumentParser(description=__doc__)
parser.add_argument('--output', required=True, type=Path)
args = parser.parse_args()
dest = args.output / 'arm64-v8a'
dest.mkdir(parents=True, exist_ok=True)
sources = json.loads((SOURCE / 'sources.json').read_text())
with tempfile.TemporaryDirectory() as folder:
    work = Path(folder)
    for name in ['proot_5.1.107.106_aarch64.deb', 'libtalloc_2.6.0_aarch64.deb', 'libandroid-shmem_0.7_aarch64.deb']:
        package = SOURCE / name
        assert hashlib.sha256(package.read_bytes()).hexdigest() == sources[name]['sha256'], package
        subprocess.run(['dpkg-deb', '-x', str(package), str(work)], check=True)
    prefix = work / 'data/data/com.termux/files/usr'
    for src, name in [('bin/proot', 'libwinoid_proot.so'), ('libexec/proot/loader', 'libwinoid_proot_loader.so'),
                      ('lib/libtalloc.so.2', 'libwtalloc.so'), ('lib/libandroid-shmem.so', 'libandroid-shmem.so')]:
        data = (prefix / src).read_bytes()
        # Keep the ELF string table length fixed. APK JNI entries use *.so names.
        old, new = b'libtalloc.so.2', b'libwtalloc.so'
        data = data.replace(old + b'\0', new + b'\0' * (len(old) + 1 - len(new)))
        target = dest / name
        target.write_bytes(data); target.chmod(0o755)
print('Pinned Android PRoot and libraries installed:', dest)
