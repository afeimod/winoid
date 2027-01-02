#!/usr/bin/env python3
import argparse
import hashlib
import io
import json
import os
from pathlib import Path, PurePosixPath
import subprocess
import tarfile
import tempfile
import zipfile

ROOT = Path(__file__).resolve().parents[2]
KINDS = ('dxvk', 'wined3d', 'vkd3d', 'fexcore', 'wowbox64')


def archive_files(path):
    raw = path.read_bytes()
    if raw[:4] == bytes.fromhex('28b52ffd'):
        raw = subprocess.check_output(['zstd', '-dq', '-c', str(path)])
    with tarfile.open(fileobj=io.BytesIO(raw), mode='r:*') as archive:
        for entry in archive:
            name = PurePosixPath(entry.name)
            if name.is_absolute() or '..' in name.parts or entry.issym() or entry.islnk():
                raise ValueError(f'Invalid component member: {path}: {name}')
            if not entry.isfile() or name.suffix.lower() != '.dll':
                continue
            folder = next((part for part in name.parts if part in ('system32', 'syswow64', 'x64', 'x32', 'x86')), 'system32')
            folder = {'x64': 'system32', 'x32': 'syswow64', 'x86': 'syswow64'}.get(folder, folder)
            yield f'{folder}/{name.name.lower()}', archive.extractfile(entry).read()


def configuration():
    choices = {}
    defaults = {}
    for name in ('custom', 'env', 'cores', 'dynarec_active', 'dynarec_fixmpeg'):
        content = (ROOT / f'opt/conf/{name}.conf').read_text()
        for line in content.splitlines():
            if not line.startswith('export ') or '=' not in line:
                continue
            key, value = line.removeprefix('export ').split('=', 1)
            value = value.split('  #')[0].strip().strip('"')
            if '/data/data/' in value or key in ('GALLIUM_DRIVER', 'WINEDLLOVERRIDES', 'MESA_GL_VERSION_OVERRIDE', 'MESA_GLSL_VERSION_OVERRIDE', 'MESA_VK_WSI_DEBUG'):
                continue
            if name == 'custom':
                choices[key] = value.split(',')
            else:
                defaults[key] = value
    # Android PRoot cannot rely on the host's eventfd/futex synchronization setup.
    defaults.update(WINEESYNC='0', WINEFSYNC='0')
    defaults.update(WINOID_WINE_VULKAN='renderer', WINOID_WINE_VULKAN_ICD='')
    choices['WINOID_WINE_VULKAN'] = ['renderer', 'turnip', 'system', 'custom', 'loader']
    return defaults, choices


def build_payload(destination):
    destination.mkdir(parents=True, exist_ok=True)
    defaults, choices = configuration()
    catalog = {'schema': 1, 'components': {}, 'environment': defaults, 'choices': choices,
               'locales': ['zh_CN.utf8', 'en_US.utf8', 'zh_TW.utf8', 'ja_JP.utf8', 'C.UTF-8'],
               'defaults': {'graphics': 'dxvk', 'dxvk': 'dxvk-2.5.3.1', 'wined3d': 'builtin',
                            'vkd3d': 'vkd3d-proton-3.0.1-0', 'translator': 'fexcore',
                            'fexcore': 'fexcore-2609', 'wowbox64': 'wowbox64-0.4.2',
                            'locale': (ROOT / 'opt/locale.conf').read_text().strip(), 'fonts': True,
                            'resolution': 'auto'}}
    with zipfile.ZipFile(destination / 'payload.zip', 'w', zipfile.ZIP_DEFLATED, compresslevel=6) as output:
        def write(name, data):
            entry = zipfile.ZipInfo(name, date_time=(2020, 1, 1, 0, 0, 0))
            entry.compress_type = zipfile.ZIP_DEFLATED
            entry.external_attr = 0o100644 << 16
            output.writestr(entry, data, compresslevel=6)

        for kind in KINDS:
            catalog['components'][kind] = []
            for path in sorted((ROOT / 'opt' / kind).iterdir()):
                suffix = next((suffix for suffix in ('.tgz', '.tzst', '.tar.gz', '.tar.zst') if path.name.endswith(suffix)), None)
                if suffix is None:
                    continue
                name = path.name.removesuffix(suffix)
                members = list(archive_files(path))
                if not members or len({member for member, _ in members}) != len(members):
                    raise ValueError(f'Invalid or empty component: {path}')
                catalog['components'][kind].append(name)
                for member, data in members:
                    write(f'components/{kind}/{name}/{member}', data)
            selected = catalog['defaults'][kind]
            if selected != 'builtin' and selected not in catalog['components'][kind]:
                raise ValueError(f'Missing default component: {selected}')
        for path in sorted((ROOT / 'opt/fonts').glob('*')):
            if path.is_file():
                write(f'fonts/{path.name}', path.read_bytes())
        for path in sorted((ROOT / 'opt/conf').glob('*.conf')):
            write(f'reference/{path.name}', path.read_bytes())
        for path in Path(__file__).parent.glob('*.sh'):
            write(path.name, path.read_bytes())
        for name in ['start.sh', 'launch.sh', 'proton-start.sh']:
            write('wine-' + name, (ROOT / 'tools/wine-arm64ec' / name).read_bytes())
        for name in ['bionic-start.sh', 'bionic-graphics.sh']:
            write(name, (ROOT / 'tools/wine-arm64ec' / name).read_bytes())
        write('dxvk.reg', (ROOT / 'tools/wine-arm64ec/dxvk.reg').read_bytes())
        with tempfile.TemporaryDirectory() as temporary:
            for locale in catalog['locales'][:-1]:
                target = Path(temporary) / locale
                subprocess.run(['localedef', '--no-archive', '-i', locale.split('.')[0], '-f', 'UTF-8', str(target)], check=True)
                for path in sorted(target.rglob('*')):
                    if path.is_file():
                        write('locales/' + str(path.relative_to(temporary)), path.read_bytes())
    catalog['sha256'] = hashlib.sha256((destination / 'payload.zip').read_bytes()).hexdigest()
    (destination / 'catalog.json').write_text(json.dumps(catalog, ensure_ascii=False, indent=2) + chr(10))


def pack(destination):
    destination.mkdir(parents=True, exist_ok=True)
    with tempfile.TemporaryDirectory(prefix='.wine-global-', dir=destination.parent) as temporary:
        stage = Path(temporary)
        build_payload(stage)
        for name in ('payload.zip', 'catalog.json'):
            os.replace(stage / name, destination / name)


if __name__ == '__main__':
    parser = argparse.ArgumentParser()
    parser.add_argument('destination', type=Path)
    pack(parser.parse_args().destination)
