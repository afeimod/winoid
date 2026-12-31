#!/usr/bin/env python3
"""Package pinned Bionic wrapper dependencies without installing a terminal/rootfs."""
import argparse
import hashlib
import json
from pathlib import Path
import shutil
import subprocess
import tempfile
import zipfile

ROOT = Path(__file__).resolve().parents[2]
SOURCE = ROOT / 'third_party/wrapper-deps'
LIBRARIES = ['libandroid-shmem.so', 'libandroid-support.so', 'libc++_shared.so',
             'libdrm.so', 'libX11-xcb.so', 'libXau.so', 'libXdmcp.so', 'libxcb.so',
             'libxcb-dri3.so', 'libxcb-present.so', 'libxcb-sync.so', 'libxcb-randr.so',
             'libxcb-shm.so', 'libxshmfence.so', 'libz.so.1', 'libzstd.so.1']


def build(output):
    output.mkdir(parents=True, exist_ok=True)
    bundled = json.loads((SOURCE / 'builtin-wrapper.json').read_text())
    driver = SOURCE / bundled.pop('archive')
    assert hashlib.sha256(driver.read_bytes()).hexdigest() == bundled['archiveSha256']
    shutil.copyfile(driver, output / 'builtin.tzst')
    (output / 'builtin.json').write_text(json.dumps(bundled, indent=2) + '\n')
    with tempfile.TemporaryDirectory(prefix='winoid-wrapper-support-') as directory:
        work = Path(directory)
        for name, info in json.loads((SOURCE / 'sources.json').read_text()).items():
            package = SOURCE / name
            assert hashlib.sha256(package.read_bytes()).hexdigest() == info['sha256'], name
            subprocess.run(['dpkg-deb', '-x', str(package), str(work)], check=True)
        prefix = work / 'data/data/com.termux/files/usr'
        files = {name: (prefix / 'lib' / name).read_bytes() for name in LIBRARIES}
        # Older wrappers require this SONAME and the libandroid_shm* interface.
        # Supply the real implementation, with its own SONAME, never no-op shims.
        alias = work / 'libandroid-sysvshm.so'
        alias.write_bytes(files['libandroid-shmem.so'])
        subprocess.run(['patchelf', '--page-size', '16384', '--set-soname', alias.name, str(alias)], check=True)
        files[alias.name] = alias.read_bytes()
        for name, data in files.items():
            assert data[:6] == b'\x7fELF\x02\x01' and int.from_bytes(data[18:20], 'little') == 183, name
            assert b'libc.so.6\0' not in data, name
        manifest = {name: hashlib.sha256(data).hexdigest() for name, data in sorted(files.items())}
        # Copy license texts supplied by the binary packages and supplemental notices.
        notices = output / 'notices'
        shutil.rmtree(notices, ignore_errors=True)
        notices.mkdir()
        for p in (prefix / 'share/doc').glob('*/*'):
            if p.name.lower().startswith(('copyright', 'license', 'copying')) and p.is_file():
                shutil.copyfile(p, notices / (p.parent.name + '-' + p.name + '.txt'))
        for p in SOURCE.glob('*.txt'):
            shutil.copyfile(p, notices / p.name)
        shutil.copyfile(SOURCE / 'sources.json', notices / 'sources.json')
        with zipfile.ZipFile(output / 'libraries.zip', 'w', compression=zipfile.ZIP_DEFLATED) as archive:
            for name, data in sorted(files.items()):
                entry = zipfile.ZipInfo(name, (2026, 12, 30, 0, 0, 0))
                entry.compress_type = zipfile.ZIP_DEFLATED
                archive.writestr(entry, data)
        (output / 'libraries.json').write_text(json.dumps(manifest, indent=2) + '\n')
        print('Wrapper support:', len(files), 'Bionic libraries,', sum(map(len, files.values())), 'bytes')


if __name__ == '__main__':
    parser = argparse.ArgumentParser(description=__doc__)
    parser.add_argument('--output', type=Path, required=True)
    build(parser.parse_args().output)
