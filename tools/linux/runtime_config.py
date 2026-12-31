"""Extract the exact clean Linux image and fast prefix shipped in the APK."""
import hashlib
import json
import shutil
import subprocess
import tarfile
import zipfile
import os
from pathlib import Path

ROOT = Path(__file__).resolve().parents[2]
ASSETS = ROOT / 'app/src/main/assets'


def prepare(base):
    config = json.loads((ASSETS / 'linux-arm64/runtime.json').read_text())
    root = Path(os.environ['WINOID_TEST_LINUX_ROOT']) if os.environ.get('WINOID_TEST_LINUX_ROOT') else Path(base) / 'test-linux' / ('ubuntu-' + config['imageId'])
    for info in config['archives']:
        path = ASSETS / 'linux-arm64' / info['file']
        assert path.stat().st_size == info['size']
        assert hashlib.sha256(path.read_bytes()).hexdigest() == info['sha256'], path
    for name, pin in config['core'].items():
        assert hashlib.sha256((ASSETS / 'arm64-linux' / (name + '.zip')).read_bytes()).hexdigest() == pin
    if not (root / '.winoid-ready').is_file():
        shutil.rmtree(root, ignore_errors=True)
        root.mkdir(parents=True)
        for info in config['archives']:
            child = subprocess.Popen(['zstd', '-dc', str(ASSETS / 'linux-arm64' / info['file'])], stdout=subprocess.PIPE)
            try:
                with tarfile.open(fileobj=child.stdout, mode='r|') as archive:
                    archive.extractall(root, filter='data')
                assert child.wait() == 0
            finally:
                child.stdout.close()
                if child.poll() is None:
                    child.terminate(); child.wait()
        core = root / config['coreDirectory']
        core.mkdir(parents=True)
        for name in config['core']:
            with zipfile.ZipFile(ASSETS / 'arm64-linux' / (name + '.zip')) as archive:
                archive.extractall(core)
        (core / 'lib/ld-linux-aarch64.so.1').chmod(0o700)
        (core / 'bin/sh').chmod(0o700)
        (root / '.winoid-ready').write_text(config['imageId'] + '\n')
    return root
