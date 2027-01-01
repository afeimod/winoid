#!/usr/bin/env python3
"""Check the locally built APE and run WFM on X11 and shared Android frames."""
import argparse
import mmap
from contextlib import contextmanager
from PIL import Image, ImageGrab, ImageChops
import hashlib
import io
import json
import os
from pathlib import Path
import struct
import subprocess as sp
import sys
import tempfile
import tarfile
import time
import zipfile
from audio_fixture import AudioFixture

ROOT = Path(__file__).resolve().parents[2]
WORK = ROOT / 'build/wine-ec'
sys.path.insert(0, str(ROOT / 'tools/linux'))
from runtime_config import prepare


def unpack(app):
    with (WORK / 'winoid.wine-arm64ec.ape').open('rb') as f:
        assert f.read(4) == b'APE2'
        metadata = json.loads(f.read(struct.unpack('<I', f.read(4))[0]))
        payload = f.read()
    config = metadata['launcher']
    assert config['renderer'] == 'auto' and config['presentation'] == 'x11-or-native'
    assert config['resize'] == 'scale' and config['gpuTransport'] == 'direct'
    assert metadata['id'] == 'winoid.wine-arm64ec'
    assert (config['entry'], config['display'], config['type']) == ('start.sh', 'x11', 'linux-arm64')
    assert metadata['blocks'] == [{'name': 'linux.zip', 'size': len(payload)}]
    assert len(payload) == config['size'] and hashlib.sha256(payload).hexdigest() == config['sha256']
    with zipfile.ZipFile(io.BytesIO(payload)) as archive:
        assert sum(f.file_size for f in archive.infolist()) == config['unpackedSize']
        for name in archive.namelist():
            assert not (app / name).exists() and (app / name).resolve().is_relative_to(app)
            Path(archive.extract(name, app)).chmod(0o700)
    return [app / config['entry'], *config['args']]


def check_pe32(path):
    with path.open('rb') as f:
        assert f.read(2) == b'MZ', path
        f.seek(0x3c)
        f.seek(struct.unpack('<I', f.read(4))[0])
        signature, machine = struct.unpack('<4sH', f.read(6))
        assert (signature, machine) == (b'PE\0\0', 0x14c), path
        f.seek(18, os.SEEK_CUR)
        assert struct.unpack('<H', f.read(2))[0] == 0x10b, path


@contextmanager
def gpu(mode, folder):
    if mode == 'software':
        yield
        return
    base = ROOT / 'build'
    server = base / 'minecraft-gpu/host-test'
    options = ['--no-fork', '--use-egl-surfaceless']
    if mode == 'zink':
        sys.path.insert(0, str(ROOT / 'tools/minecraft'))
        from test_mesa_virgl import fixture
        cmd, settings = fixture(base / 'mesa-virgl/out/virgl_test_server', folder)
    else:
        cmd = [server / 'vtest/virgl_test_server']
        settings = dict(HOME=str(folder), PATH='/usr/bin:/bin', TMPDIR='/tmp', XDG_RUNTIME_DIR='/tmp',
                        EGL_PLATFORM='surfaceless', GALLIUM_DRIVER='llvmpipe', LIBGL_ALWAYS_SOFTWARE='1',
                        LP_NUM_THREADS='4', WINOID_GPU_PBUFFER='1', LD_PRELOAD=str(base / 'minecraft/host-cpu.so'),
                        LD_LIBRARY_PATH=f'{base}/minecraft/gpu-host-prefix/lib:{server}/src')
        if mode == 'gles-system':
            options.append('--use-gles')
        else:
            settings.update(WINOID_GPU_BACKEND='zink', GALLIUM_DRIVER='zink', NODEVICE_SELECT='1',
                            WINOID_GL_LIBRARY=str(base / 'minecraft-zink-host/native/src/gallium/targets/osmesa/libwinoid_zink.so'),
                            VK_DRIVER_FILES='/usr/share/vulkan/icd.d/lvp_icd.json',
                            MESA_GL_VERSION_OVERRIDE='3.3', MESA_GLSL_VERSION_OVERRIDE='330')
    socket = folder / 'gpu.sock'
    settings['VTEST_SOCKET_NAME'] = str(socket)
    log = WORK / (folder.name + '-host.log')
    with log.open('wb') as out:
        host = sp.Popen(cmd + options, env=settings, stdout=out, stderr=sp.STDOUT)
    try:
        for _ in range(200):
            if socket.is_socket() or host.poll() is not None:
                break
            time.sleep(.05)
        assert socket.is_socket(), log.read_text()
        yield
        assert 'client context created' in log.read_text(), log.read_text()
    finally:
        host.terminate()
        host.wait(timeout=10)


NATIVE_SIZE = (1343, 813)


def snapshot(proc, log, frames, native, fresh):
    deadline = time.monotonic() + 85
    slot = 0
    last = ready = before = None
    directory = None
    centered = False
    stage = 0

    def click(x, y, button=1):
        proc.stdin.write(f'M {x} {y}\nB {button} 1\nB {button} 0\n'.encode())
        proc.stdin.flush()

    while proc.poll() is None and time.monotonic() < deadline:
        if native:
            while frames[slot * 64] == 2:
                w, h = struct.unpack_from('<II', frames, slot * 64 + 4)
                assert (w, h) == NATIVE_SIZE
                offset = 4096 + SLOT * slot
                last = Image.frombytes('RGBA', (w, h), frames[offset:offset+w*h*4], 'raw', 'RGBA', 0, -1).convert('RGB')
                frames[slot * 64] = 0
                slot = (slot + 1) % 3
                if fresh and not centered:
                    background = Image.new('RGB', last.size, last.getpixel((0, 0)))
                    bounds = ImageChops.difference(last, background).getbbox()
                    # The window can map before Wine has painted the text and icon.
                    if bounds and len(last.getcolors(256) or range(256)) > 8:
                        last.save(log.with_name('native-prefix.png'))
                        l, t, r, b = bounds
                        assert 100 <= r-l < w//2 and 40 <= b-t < h//2, bounds
                        assert abs(l+r-w) <= 8 and abs(t+b-h) <= 24, (bounds, NATIVE_SIZE)
                        centered = True
                        print('Fresh prefix dialog centered:', bounds, flush=True)
            if stage == 1:
                # Opening C: changes the address bar from Computer to a drive path.
                changed = ImageChops.difference(last, before).crop((5, 94, 160, 120)).convert('L')
                if sum(changed.histogram()[10:]) > 100:
                    last.save(log.with_name('native-double-click.png'))
                    directory = last
                    click(248, 150, button=3)
                    stage = 2
            elif stage == 2:
                changed = ImageChops.difference(last, directory).crop((260, 170, 370, 245)).convert('L')
                # Wait for the menu to paint before choosing its Open item.
                item = last.crop((265, 155, 300, 168)).convert('L').histogram()
                if sum(changed.histogram()[10:]) > 150 and sum(item[:64]) > 10 and sum(item[224:]) > 250:
                    last.save(log.with_name('native-context-menu.png'))
                    click(280, 162)
                    stage = 3
            elif stage == 3:
                changed = ImageChops.difference(last, directory).crop((126, 94, 220, 120)).convert('L')
                if sum(changed.histogram()[10:]) > 120:
                    return
            elif last and ready and time.monotonic() > ready + 2:
                assert centered or not fresh, 'No visible prefix dialog captured'
                last.save(log.with_suffix('.png'))
                assert len(last.getcolors(65536) or []) > 50
                # The WFM frame must fit inside the virtual desktop, including its right edge.
                x, y = NATIVE_SIZE
                assert all(last.getpixel(p) != (0, 0, 0) for p in [(x-14, 50), (x-14, y-14)])
                if log.stem != 'native-software':
                    return
                before = last
                click(248, 150)
                time.sleep(.1)
                click(248, 150)
                stage = 1
                deadline = time.monotonic() + 7
        else:
            windows = sp.check_output(['xwininfo', '-root', '-tree'], text=True, timeout=5)
            if '"wfm.exe" "wfm.exe"' in windows and 'Winoid - Wine Desktop' in windows:
                time.sleep(.8)
                ImageGrab.grab(xdisplay=os.environ['DISPLAY']).save(log.with_suffix('.png'))
                return
        if not ready and 'WINE_PROGRAM=wfm.exe' in log.read_text(errors='replace'):
            ready = time.monotonic()
        time.sleep(.06)
    if last is not None:
        last.save(log.with_name('native-failure.png'))
    raise RuntimeError(f'Failed waiting for stage {stage}\n'+log.read_text(errors='replace'))


def launch(command, env, home, folder, mode, native):
    log = WORK / (folder.name + '.log')
    with (folder / 'frames').open('w+b') as f:
        f.truncate(4096 + SLOT * 3)
        frames = mmap.mmap(f.fileno(), 0)
    params = list(map(str, NATIVE_SIZE)) if native else []
    fresh = not (home / '.winoid-wine-arm64ec/system.reg').exists()
    settings = dict(env, WINOID_FRAME_DIR=str(folder), WINOID_LINUX_RENDERER=mode,
                    WINOID_LINUX_PRESENTATION='native' if native else 'x11')
    if mode != 'software':
        settings['GALLIUM_DRIVER'] = 'virpipe'
    with log.open('wb') as output:
        proc = sp.Popen(command + params, cwd=command[0].parent, env=settings, stdin=sp.PIPE,
                        stdout=output, stderr=sp.STDOUT)
    try:
        snapshot(proc, log, frames, native, fresh)
        text = log.read_text(errors='replace')
        assert 'WINE_CMD_OK' in text and 'WINE_PROGRAM=wfm.exe' in text, text
        assert ('WINOID_DLL_OVERRIDES=imported_v1' in text) == fresh, text
        assert 'WINOID_WGL=' + ('software_passed' if mode == 'software' else 'virgl_passed') in text, text
        if mode == 'software':
            assert 'WINOID_VULKAN=surface_passed' in text and 'WINOID_VULKAN_DEVICE=llvmpipe' in text, text
        else:
            assert 'WINE_GL_TRANSPORT=virgl' in text and 'freedreno_icd.aarch64.json' in text, text
        assert 'Failed to set primary display settings' not in text, text
        if not native:
            result = sp.run(command + [command[0].parent / 'd3d9-test.exe'], cwd=command[0].parent,
                            env=dict(settings, WINEDEBUG='fixme-all,+d3d'), capture_output=True, timeout=45)
            d3d = result.stderr.decode(errors='replace').splitlines()
            renderer = [line for line in d3d if 'GL_RENDERER:' in line]
            assert result.returncode == 0 and b'D3D9_PIXEL_OK' in result.stdout, (result.returncode, d3d[-20:])
            assert any(('llvmpipe' if mode == 'software' else 'virgl') in line for line in renderer), renderer
            print('D3D9_PIXEL_OK', renderer[0], flush=True)
        print(log.name, 'PASS', flush=True)
    finally:
        server = command[0].parent / 'wine/bin/wineserver'
        settings = dict(env, WINEPREFIX=str(home / '.winoid-wine-arm64ec'))
        sp.run([server, '-k'], env=settings, timeout=10)
        proc.stdin.close()
        try:
            proc.wait(timeout=10)
        except sp.TimeoutExpired:
            proc.kill()
            proc.wait()
        sp.run([server, '-w'], env=settings, timeout=10, check=True)
        frames.close()


def check_overrides(command, env, home):
    app = command[0].parent
    key = r'HKCU\Software\Wine\DllOverrides'
    marker = r'HKCU\Software\Winoid\Wine'
    imported = 'WINOID_DLL_OVERRIDES=imported_v1'

    def reg(*args):
        return sp.check_output(command + ['reg.exe', *args], cwd=app, env=env, text=True, timeout=35)

    def wait_server():
        sp.run([app / 'wine/bin/wineserver', '-w'], env=dict(env, WINEPREFIX=str(home / '.winoid-wine-arm64ec')),
               timeout=20, check=True)

    def values(output):
        return dict(tuple(s.strip() for s in row.split('REG_SZ', 1))
                    for row in output.splitlines() if 'REG_SZ' in row)

    section = (app / 'dxvk.reg').read_text().split('[HKEY_CURRENT_USER\\Software\\Wine\\DllOverrides]\n')[1].split('\n\n')[0]
    expected = dict(row[1:-1].split('"="') for row in section.splitlines())
    assert len(expected) == 105 and expected['tabtip.exe'] == ''
    assert all(v == 'native,builtin' for k, v in expected.items() if k != 'tabtip.exe')
    fresh = reg('query', key)
    assert imported not in fresh and expected.items() <= values(fresh).items(), fresh

    # Simulate an older prefix with conflicting, missing and unrelated entries.
    reg('add', key, '/v', 'd3d9', '/d', 'builtin', '/f')
    reg('delete', key, '/v', 'dxgi', '/f')
    reg('add', key, '/v', 'unrelated', '/d', 'builtin', '/f')
    reg('delete', marker, '/v', 'DllOverridesV1', '/f')
    wait_server()
    upgrade = reg('query', key)
    assert imported in upgrade and expected.items() <= values(upgrade).items(), upgrade
    assert values(upgrade)['unrelated'] == 'builtin'
    reg('add', key, '/v', 'xaudio2_0', '/d', 'builtin', '/f')
    wait_server()
    restart = reg('query', key)
    assert imported not in restart and values(restart)['xaudio2_0'] == 'builtin', restart
    reg('add', key, '/v', 'xaudio2_0', '/d', expected['xaudio2_0'], '/f')
    wait_server()
    print('All 105 DLL overrides, prefix upgrade and user edits PASS', flush=True)


def cube(command, env, home, folder, dxvk, direct=False):
    """Check visible, changing pixels with the local i386 cube and DXVK in a disposable prefix."""
    folder.mkdir()
    app = command[0].parent
    game = folder / 'TestD3D.exe'
    game.write_bytes((ROOT / 'EnvMapping DX9/TestD3D.exe').read_bytes())
    check_pe32(game)
    settings = dict(env, WINOID_FRAME_DIR=str(folder), WINOID_LINUX_RENDERER='software',
                    DXVK_LOG_PATH=str(folder))
    if direct:
        # Exercise the actual direct Zink loader and X11 path, substituting only
        # the physical Vulkan device on hosts without /dev/kgsl-3d0.
        graphics = Path(env['WINOID_GRAPHICS_DIR'])
        mesa = folder / 'mesa'
        mesa.mkdir()
        for item in (graphics / 'mesa').iterdir():
            if item.name != 'freedreno_icd.aarch64.json':
                (mesa / item.name).symlink_to(item)
        icd = json.loads((app / 'lib/lvp_icd.json').read_text())
        icd['ICD']['library_path'] = str(app / 'lib/libvulkan_lvp.so')
        (mesa / 'freedreno_icd.aarch64.json').write_text(json.dumps(icd))
        settings.update(WINOID_GRAPHICS_DIR=str(folder), WINOID_LINUX_RENDERER='zink', D3D_ALWAYS_SOFTWARE='1')
        for exe, marker in [('wgl.exe', 'WINOID_WGL_RENDERER=zink'), ('vulkan-test.exe', 'WINOID_VULKAN_DEVICE=llvmpipe'),
                            ('d3d9-test.exe', 'D3D9_PIXEL_OK')]:
            check = sp.run(command + [app / exe], cwd=app, env=settings, capture_output=True, timeout=35, text=True)
            assert check.returncode == 0 and marker in check.stdout and 'WINE_GL_TRANSPORT=direct' in check.stdout, check
            assert 'virgl' not in check.stdout.lower(), check
        print('Direct Zink WGL, WoW64 Vulkan and WineD3D PASS (Lavapipe fixture)', flush=True)
    if dxvk:
        with tarfile.open(ROOT / 'opt/dxvk/dxvk-2.3.1.tar.gz') as archive:
            (folder / 'd3d9.dll').write_bytes(archive.extractfile('syswow64/d3d9.dll').read())
        check_pe32(folder / 'd3d9.dll')
    else:
        # Exercise the KGSL presentation code on a Mesa software EGL context.
        settings['WINOID_WINE_PBUFFER'] = '1'
    log = WORK / (folder.name + '.log')
    with (folder / 'frames').open('w+b') as f:
        f.truncate(4096 + SLOT * 3)
        frames = mmap.mmap(f.fileno(), 0)
    w, h = NATIVE_SIZE
    with log.open('wb') as out:
        proc = sp.Popen(command + ['explorer.exe', f'/desktop=Winoid,{w}x{h}', game, str(w), str(h)],
                        cwd=app, env=dict(settings, WINOID_LINUX_PRESENTATION='native'),
                        stdin=sp.PIPE, stdout=out, stderr=sp.STDOUT)
    try:
        deadline = time.monotonic() + 45
        first = last = None
        slot = 0
        while proc.poll() is None and time.monotonic() < deadline:
            if frames[slot * 64] != 2:
                time.sleep(.03)
                continue
            offset = 4096 + SLOT * slot
            last = Image.frombytes('RGBA', (w, h), frames[offset:offset+w*h*4], 'raw', 'RGBA', 0, -1).convert('RGB')
            frames[slot * 64] = 0
            slot = (slot + 1) % 3
            center = last.crop((w//2-180, h//2-180, w//2+180, h//2+180))
            red, green, blue = center.split()
            if min(sum(ImageChops.subtract(a, b).histogram()[55:]) for a, b in [(red,blue), (blue,red)]) < 1500:
                continue
            if first is None:
                first = center
                first_time = time.monotonic()
            elif time.monotonic() - first_time > 2 and sum(ImageChops.difference(center, first).convert('L').histogram()[20:]) > 3000:
                last.save(log.with_suffix('.png'))
                text = log.read_text(errors='replace')
                if dxvk:
                    assert 'DXVK: v2.3.1' in text and 'VK_KHR_win32_surface' in text and 'Actual swap chain properties' in text, text
                    if direct:
                        assert 'WINE_GL_TRANSPORT=direct' in text and 'virgl' not in text.lower(), text
                else:
                    assert 'DXVK:' not in text, text
                print(folder.name, 'animated cube PASS', flush=True)
                return
        if last:
            last.save(log.with_suffix('.png'))
        raise AssertionError(log.read_text(errors='replace'))
    finally:
        server = app / 'wine/bin/wineserver'
        wine_env = dict(env, WINEPREFIX=str(home / '.winoid-wine-arm64ec'))
        sp.run([server, '-k'], env=wine_env, timeout=10)
        proc.stdin.close()
        proc.wait(timeout=15)
        sp.run([server, '-w'], env=wine_env, timeout=10, check=True)
        frames.close()


SLOT = 2560 * 1600 * 4
if __name__ == '__main__':
    parser = argparse.ArgumentParser(description=__doc__)
    parser.add_argument('--cube', action='store_true')
    parser.add_argument('modes', nargs='*', default=['software'])
    args = parser.parse_args()
    image = prepare(ROOT / 'build/linux-arm64')
    graphics = image / 'opt/winoid/graphics/lib'
    with tempfile.TemporaryDirectory(dir=WORK) as tmp, AudioFixture(Path(tmp) / 'audio') as audio_environment:
        app, home = Path(tmp) / 'app', Path(tmp) / 'home'
        home.mkdir()
        command = unpack(app)
        assert (app / 'wfm.exe').read_bytes() == (ROOT / 'wfm.exe').read_bytes()
        for file in ['arm64/display', 'arm64/Xvfb', 'wgl.exe', 'wine/lib/wine/aarch64-windows/winevulkan.dll',
                     'wine/lib/wine/aarch64-windows/libwow64fex.dll', 'wine/lib/wine/aarch64-unix/libwow64fex.so',
                     'wine/lib/wine/aarch64-unix/opengl32.so', 'wine/lib/wine/aarch64-unix/winex11.so']:
            assert (app / file).is_file(), file
        for file in ['ntdll.dll', 'kernel32.dll', 'rundll32.exe', 'cmd.exe', 'd3d9.dll']:
            check_pe32(app / 'wine/lib/wine/i386-windows' / file)
        check_pe32(app / 'i386.exe')
        check_pe32(app / 'vulkan-test.exe')
        env = dict(HOME=str(home), PATH='/usr/bin:/bin', LANG='C.UTF-8', USER='winoid', LOGNAME='winoid',
                   DISPLAY=os.environ['DISPLAY'], XAUTHORITY=os.environ.get('XAUTHORITY', ''),
                   LD_PRELOAD=str(graphics / 'winoid-cpu.so'), WINOID_APP_DIR=str(app),
                   LD_LIBRARY_PATH=f'{graphics}:{app}/lib:{image}/usr/lib/aarch64-linux-gnu',
                   TMPDIR='/tmp', XDG_RUNTIME_DIR='/tmp', WINOID_GRAPHICS_DIR=str(graphics.parent), LP_NUM_THREADS='4')
        env.update(audio_environment)
        for mode in args.modes:
            assert mode in ['software', 'zink', 'gles-system', 'zink-system']
            for display in ['native', 'x11']:
                folder = Path(tmp) / (display + '-' + mode)
                folder.mkdir()
                with gpu(mode, folder):
                    launch(command, env, home, folder, mode, display == 'native')
        check_overrides(command, env, home)
        if args.cube:
            cube(command, env, home, Path(tmp) / 'native-pbuffer', False)
            cube(command, env, home, Path(tmp) / 'native-dxvk', True)
            cube(command, env, home, Path(tmp) / 'native-direct-dxvk', True, direct=True)
        for probe in ['arm64ec', 'x64', 'i386']:
            result = sp.run(command + [app / (probe + '.exe')], cwd=app, env=env, capture_output=True, timeout=45)
            assert result.returncode == 0 and (probe.upper() + '_PE_OK').encode() in result.stdout, result
            print(probe, 'PASS')
        syswow64 = home / '.winoid-wine-arm64ec/drive_c/windows/syswow64'
        for file in ['ntdll.dll', 'rundll32.exe', 'cmd.exe']:
            check_pe32(syswow64 / file)
        sp.run([app / 'wine/bin/wineserver', '-w'], env=dict(env, WINEPREFIX=str(home / '.winoid-wine-arm64ec')), timeout=15, check=True)
