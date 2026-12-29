#!/usr/bin/env python3
"""Build the Android ARM64 runtime from a verified Termux glibc package."""
import hashlib
import subprocess
import sys
import tempfile
import zipfile
from pathlib import Path

URL = 'https://packages.termux.dev/apt/termux-glibc/pool/stable/g/glibc/glibc_2.44_aarch64.deb'
SHA = '5392d254e84c436e96783bcb6ffffe429d6b24c7ad00490f23f06f66c4769fb6'
# Keep the runtime libraries and all character conversions. Development and
# package-manager files belong to the independent terminal installation.
LIBRARIES = ('ld-linux-aarch64.so.1', 'libc.so.6', 'libm.so.6', 'libdl.so.2',
             'libpthread.so.0', 'librt.so.1', 'libresolv.so.2', 'libutil.so.1',
             'libanl.so.1', 'libBrokenLocale.so.1', 'libmvec.so.1', 'libnsl.so.1',
             'libnss_dns.so.2', 'libnss_files.so.2')
ASSETS = Path(__file__).resolve().parents[1] / 'app/src/main/assets/arm64-linux'
if len(sys.argv) != 2:
    raise SystemExit('Usage: python3 tools/pack-arm64-runtime.py glibc_2.44_aarch64.deb\n' + URL)
deb = Path(sys.argv[1])
if hashlib.sha256(deb.read_bytes()).hexdigest() != SHA:
    raise SystemExit('Expected the pinned Termux ARM64 glibc 2.44 package')
with tempfile.TemporaryDirectory() as tmp:
    subprocess.run(['dpkg-deb', '-x', deb, tmp], check=True)
    lib = Path(tmp) / 'data/data/com.termux/files/usr/glibc/lib'
    files = [lib / name for name in LIBRARIES]
    files += [p for p in (lib / 'gconv').rglob('*') if p.is_file()]
    ASSETS.mkdir(parents=True, exist_ok=True)
    bundle = ASSETS / 'glibc.zip'
    with zipfile.ZipFile(bundle, 'w') as out:
        for path in sorted(files):
            out.writestr(zipfile.ZipInfo('lib/' + path.relative_to(lib).as_posix()),
                         path.read_bytes(), zipfile.ZIP_DEFLATED, 9)
    (ASSETS / 'glibc.sha256').write_text(hashlib.sha256(bundle.read_bytes()).hexdigest() + '\n')
