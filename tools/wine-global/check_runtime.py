#!/usr/bin/env python3
import argparse
import hashlib
import json
import os
from pathlib import Path
import shlex
import shutil
import subprocess
import sys
import zipfile

ROOT = Path(__file__).resolve().parents[2]
sys.path.insert(0, str(ROOT / 'tools/linux'))
from runtime_config import prepare


def check(app_source, assets, work):
    work.mkdir(parents=True, exist_ok=True)
    image = prepare(ROOT / 'build/linux-arm64')
    graphics = image / 'opt/winoid/graphics/lib'
    app = work / 'app'
    if not app.exists():
        shutil.copytree(app_source, app, copy_function=os.link)
    catalog = json.loads((assets / 'catalog.json').read_text())
    global_root = work / 'global'
    if not (global_root / '.source').is_file() or (global_root / '.source').read_text() != catalog['sha256']:
        shutil.rmtree(global_root, ignore_errors=True)
        with zipfile.ZipFile(assets / 'payload.zip') as archive:
            archive.extractall(global_root)
        (global_root / '.source').write_text(catalog['sha256'])
    (global_root / 'fonts.conf').write_text(f'<?xml version="1.0"?><fontconfig><dir>{global_root}/fonts</dir><dir>{app}/fonts</dir></fontconfig>')
    real = app / 'wine/lib/wine/aarch64-unix/wine'
    if not real.is_file():
        real = app / 'wine/bin/wine'
    old_real = real.with_name('wine.winoid-real')
    if old_real.exists():
        real.unlink()
        old_real.rename(real)
    loader = app / 'wine-global-entry'
    loader.write_text('#!/bin/sh\nexec /bin/sh "$WINOID_WINE_GLOBAL/loader.sh" ' + shlex.quote(str(real)) + ' "$@"\n')
    loader.chmod(0o700)
    server = app / 'wine/bin/wineserver'
    prefix = work / 'prefix'
    configuration = work / 'settings.conf'
    env = dict(os.environ, HOME=str(work), WINEPREFIX=str(prefix), WINEDEBUG='-all',
               WINOID_WINE_GLOBAL=str(global_root), WINOID_WINE_CONFIG=str(configuration),
               LD_PRELOAD=str(graphics / 'winoid-cpu.so'),
               LD_LIBRARY_PATH=f'{graphics}:{app}/lib:{image}/usr/lib/aarch64-linux-gnu',
               GALLIUM_DRIVER='llvmpipe', LIBGL_ALWAYS_SOFTWARE='1',
               LIBGL_DRIVERS_PATH=str(graphics), LP_NUM_THREADS='2')
    settings = dict(WINOID_WINE_LOCALE='zh_CN.utf8', WINOID_WINE_GRAPHICS='wined3d',
                    WINOID_WINE_D3D_VERSION='builtin', WINOID_WINE_VKD3D=catalog['defaults']['vkd3d'],
                    WINOID_WINE_TRANSLATOR='builtin', WINOID_WINE_TRANSLATOR_VERSION='builtin',
                    WINOID_WINE_CPU='libwow64fex.dll', WINOID_WINE_FONTS='1', WINOID_WINE_FEX_VERSION='fexcore-2609',
                    WINOID_WINE_FONT_FAMILY='Sarasa Mono SC',
                    WINOID_WINE_OVERRIDES='mscoree,mshtml,winemenubuilder.exe=;d3d9,dxgi,wined3d=b;d3d12,d3d12core=n,b')
    settings.update(catalog['environment'])

    def run(*arguments):
        configuration.write_text(''.join(f'export {key}={shlex.quote(value)}\n' for key, value in settings.items()))
        result = subprocess.run([loader, *map(str, arguments)], cwd=app, env=env,
                                capture_output=True, text=True, timeout=120)
        with (work / 'runtime.log').open('a') as log:
            log.write(result.stdout + result.stderr)
        if result.returncode:
            raise RuntimeError(f'{arguments}: exit {result.returncode}\n{result.stdout}\n{result.stderr}')
        return result.stdout

    def apply(revision, **updates):
        subprocess.run([server, '-k'], env=env, capture_output=True, timeout=15)
        subprocess.run([server, '-w'], env=env, capture_output=True, timeout=15, check=True)
        settings.update(updates, WINOID_WINE_REVISION=revision)
        assert 'GLOBAL_CONFIG_OK' in run('cmd.exe', '/c', 'echo GLOBAL_CONFIG_OK')

    try:
        apply('builtin')
        for name in ('arm64ec', 'x64', 'i386'):
            assert name.upper() + '_PE_OK' in run(app / f'{name}.exe')
        assert 'THREAD_SUSPEND_OK' in run(app / 'threads.exe')
        original = hashlib.sha256((prefix / 'drive_c/windows/system32/d3d9.dll').read_bytes()).hexdigest()
        assert 'zh_CN.utf8' in run('cmd.exe', '/c', 'echo %LANG%')
        assert (prefix / 'drive_c/windows/Fonts/TerminalCJK.ttf').is_file()
        assert (prefix / 'drive_c/windows/system32/d3d12.dll').read_bytes() == (global_root / f'components/vkd3d/{catalog["defaults"]["vkd3d"]}/system32/d3d12.dll').read_bytes()
        print('Bundled FEX, ARM64EC/x64/i386, zh_CN locale, VKD3D and font patch PASS', flush=True)
        apply('fexcore', WINOID_WINE_TRANSLATOR='fexcore', WINOID_WINE_TRANSLATOR_VERSION='fexcore-2609')
        for name in ('x64', 'i386'):
            assert name.upper() + '_PE_OK' in run(app / f'{name}.exe')
        assert 'THREAD_SUSPEND_OK' in run(app / 'threads.exe')
        print('FEXCore 2609 x64/i386 PASS', flush=True)
        apply('wowbox64', WINOID_WINE_TRANSLATOR='wowbox64', WINOID_WINE_TRANSLATOR_VERSION='wowbox64-0.4.2', WINOID_WINE_CPU='wowbox64.dll')
        assert 'I386_PE_OK' in run(app / 'i386.exe')
        assert 'THREAD_SUSPEND_OK' in run(app / 'threads.exe')
        assert 'X64_PE_OK' in run(app / 'x64.exe')
        print('WowBox64 i386 with FEX x64 PASS', flush=True)
        for kind, version in (('dxvk', catalog['defaults']['dxvk']), ('wined3d', 'wined3d-9'), ('wined3d', 'builtin')):
            apply(kind + version, WINOID_WINE_GRAPHICS=kind, WINOID_WINE_D3D_VERSION=version,
                  WINOID_WINE_TRANSLATOR='builtin', WINOID_WINE_CPU='libwow64fex.dll', WINOID_WINE_FONTS='0')
            actual = (prefix / 'drive_c/windows/system32/d3d9.dll').read_bytes()
            if version == 'builtin':
                assert hashlib.sha256(actual).hexdigest() == original
            else:
                assert actual == (global_root / f'components/{kind}/{version}/system32/d3d9.dll').read_bytes()
        assert not (prefix / 'drive_c/windows/Fonts/TerminalCJK.ttf').exists()
        print('DXVK / WineD3D / built-in switching and font removal PASS', flush=True)
    finally:
        subprocess.run([server, '-k'], env=env, capture_output=True, timeout=15)
        subprocess.run([server, '-w'], env=env, capture_output=True, timeout=15)


if __name__ == '__main__':
    parser = argparse.ArgumentParser()
    parser.add_argument('app', type=Path)
    parser.add_argument('--assets', type=Path, default=ROOT / 'app/build/wine-assets/wine-global')
    parser.add_argument('--work', type=Path, default=ROOT / 'build/wine-global-runtime')
    args = parser.parse_args()
    check(args.app.resolve(), args.assets.resolve(), args.work.resolve())
