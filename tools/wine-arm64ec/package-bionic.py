#!/usr/bin/env python3
"""Package the verified Bionic rootfs with X11 and Android texture display."""
import hashlib
import json
import os
from pathlib import Path
import shutil
import subprocess
import sys
import tempfile

ROOT = Path(__file__).resolve().parents[2]
HERE = Path(__file__).resolve().parent


def metadata(flavor):
    version = '11.0' if flavor == 'wine' else '10.0'
    manifest = json.loads((HERE / ('manifest.json' if flavor == 'wine' else 'proton10.json')).read_text())
    manifest['version'] = version + '.0-bionic.2'
    manifest['description'] = 'LinBox Bionic Wine ARM64EC：支持 X11 和 Android 原生显示、PulseAudio、Mesa/Vulkan。'
    manifest['launcher'].update(libc='bionic', entry='start.sh', renderer='auto')
    manifest['launcher'].pop('gpuTransport', None)
    return manifest


def stage_manifest(stage, flavor):
    manifest = metadata(flavor)
    shutil.copyfile(ROOT / 'termux-x11/src/main/res/drawable-hdpi/icon_wine.png', stage / 'icon.png')
    (stage / 'manifest.json').write_text(json.dumps(manifest, ensure_ascii=False, indent=2) + '\n')
    return manifest


def main():
    flavor = os.environ.get('WINE_FLAVOR', 'wine')
    if flavor not in ('wine', 'proton10'):
        raise ValueError('Unknown WINE_FLAVOR')
    version = '11.0' if flavor == 'wine' else '10.0'
    source = ROOT / f'build/wine-dist/{flavor}-{version}-arm64ec-bionic.tar.zst'
    # Never turn an old glibc install tree into a Bionic-labelled package.
    if not source.is_file():
        raise ValueError('Build the Bionic runtime first: ' + str(source))
    output = ROOT / 'build/wine-bionic' / flavor
    output.mkdir(parents=True, exist_ok=True)
    with tempfile.TemporaryDirectory(prefix='ape-', dir=output) as temporary:
        stage = Path(temporary)
        app = stage / 'linux'
        app.mkdir()
        archive = app / 'bionic-rootfs.tar.zst'
        shutil.copyfile(source, archive)
        with tempfile.TemporaryDirectory(dir=output) as extracted:
            subprocess.run(['tar', '--zstd', '-xf', str(archive), '-C', extracted], check=True)
            subprocess.run([sys.executable, HERE / 'check-bionic.py', extracted], check=True)
            # Wine lives in the fixed Android prefix, not a flattened copy of
            # its Unix loader (which would fail to locate the adjacent ntdll.so).
            unpacked = sum(path.stat().st_size for path in Path(extracted).rglob('*') if path.is_file() and not path.is_symlink())
        with archive.open('rb') as stream:
            pin = hashlib.file_digest(stream, 'sha256').hexdigest()
        (app / 'bionic-runtime.json').write_text(json.dumps({
            'schema': 1, 'libc': 'bionic', 'arch': 'arm64ec', 'api': 28,
            'prefix': '/data/data/com.winoid/files/rootfs/usr',
            'sha256': pin, 'unpackedSize': unpacked, 'flavor': flavor,
        }, indent=2) + '\n')
        for source_name, target in [('bionic-start.sh', 'start.sh'), ('bionic-graphics.sh', 'bionic-graphics.sh'),
                                    ('launch.sh', 'launch.sh'), ('dxvk.reg', 'dxvk.reg')]:
            shutil.copyfile(HERE / source_name, app / target)
        if (ROOT / 'wfm.exe').is_file():
            shutil.copyfile(ROOT / 'wfm.exe', app / 'wfm.exe')
        # Probes use the existing Windows toolchain, independent of Unix libc.
        work = ROOT / 'build/wine-bionic' / flavor / 'rootfs/src/hangover-wine'
        tools = work.parents[1] / 'tmp/llvm-mingw-22/bin'
        environment = dict(os.environ, PATH=str(tools) + os.pathsep + os.environ['PATH'])
        subprocess.run(['bash', HERE / 'build-probes.sh', app, work, 'arm64ec'], env=environment, check=True)
        subprocess.run(['bash', HERE / 'build-wgl.sh', work, work], env=environment, cwd=app, check=True)
        if (ROOT / 'EnvMapping DX9/TestD3D.exe').is_file():
            subprocess.run([sys.executable, HERE / 'stage-tools.py', app], check=True)
        (app / 'fonts').mkdir()
        for font in (ROOT / 'app/src/main/assets/ruffle').glob('NotoSansCJK*'):
            shutil.copyfile(font, app / 'fonts' / font.name)
        # Keep the same app IDs and separate Bionic prefixes from old glibc ones.
        manifest = stage_manifest(stage, flavor)
        subprocess.run(['node', ROOT / 'tools/pack-ape.mjs', stage], check=True)
        result = output / (manifest['id'] + '.ape')
        os.replace(stage / result.name, result)
        print(result)


if __name__ == '__main__':
    main()
