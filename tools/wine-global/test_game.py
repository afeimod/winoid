"""Run user-provided PAL4 / DX9 animation in an isolated Wine or Proton prefix.

Uses the packaged glibc runtime with a software Vulkan fixture on build hosts.
Never claims that this exercises the Android PRoot or a physical GPU.
"""
import argparse
import hashlib
import json
import mmap
import os
import re
from pathlib import Path
import shlex
import shutil
import socket
import struct
import subprocess as sp
import sys
import time

ROOT = Path(__file__).resolve().parents[2]
sys.path.insert(0, str(ROOT / 'tools/linux'))
from runtime_config import prepare


def check(runtime, backend, presentation, target, seconds, translator, dxvk_version=None, menu_reference=None, play=False, safe_cpu=False):
    from PIL import Image, ImageChops, ImageGrab, ImageStat
    work = ROOT / 'build/wine-game-tests'
    app = work / runtime / 'linux'
    if play and (not menu_reference or presentation != 'native' or target != 'pal4'):
        raise ValueError('--play requires --target pal4 --presentation native --menu-reference IMAGE')
    folder = work / f'{runtime}-{backend}-{presentation}-{target}-{translator}'
    if dxvk_version:
        folder = folder.with_name(folder.name + '-' + dxvk_version)
    if safe_cpu:
        folder = folder.with_name(folder.name + '-safe-cpu')
    folder.mkdir(parents=True, exist_ok=True)
    for pattern in ['sample-*.png', 'result.json', 'dxvk/*.log']:
        for path in folder.glob(pattern):
            path.unlink()
    image = prepare(ROOT / 'build/linux-arm64')
    graphics = image / 'opt/winoid/graphics/lib'
    global_root = work / 'global'
    if not global_root.exists():
        shutil.copytree(ROOT / 'build/proton-resolution-check/global', global_root, copy_function=os.link)
    for name in ['loader.sh', 'drives.sh']:
        path = global_root / name
        path.unlink(missing_ok=True)
        shutil.copyfile(ROOT / 'tools/wine-global' / name, path)
    registry = global_root / 'dxvk.reg'
    registry.unlink(missing_ok=True)
    shutil.copyfile(ROOT / 'tools/wine-arm64ec/dxvk.reg', registry)
    for name in ['start.sh', 'proton-start.sh'] + (['audio.sh'] if (app / 'audio/bin/pulseaudio').is_file() else []):
        path = app / name
        path.unlink(missing_ok=True)
        shutil.copyfile(ROOT / 'tools/wine-arm64ec' / name, path)
        path.chmod(0o700)
    real = app / 'wine/lib/wine/aarch64-unix/wine'
    if not real.is_file():
        real = app / 'wine/bin/wine'
    wrapper = app / 'game-test-loader'
    wrapper.write_text('#!/bin/sh\nexec /bin/sh "$WINOID_WINE_GLOBAL/loader.sh" ' + shlex.quote(str(real)) + ' "$@"\n')
    wrapper.chmod(0o700)
    # Isolate scripts even when the staging tree shares binary inodes.
    launch = app / 'launch.sh'
    launch.unlink()
    text = (ROOT / 'tools/wine-arm64ec/launch.sh').read_text()
    text = text.replace('wine="$PWD/wine/lib/wine/aarch64-unix/wine"', 'wine="$PWD/game-test-loader"')
    launch.write_text(text); launch.chmod(0o700)
    catalog = json.loads((ROOT / 'app/build/wine-assets/wine-global/catalog.json').read_text())
    settings = dict(catalog['environment'], WINOID_WINE_LOCALE='zh_CN.utf8', WINOID_WINE_GRAPHICS=backend,
                    WINOID_WINE_D3D_VERSION=(dxvk_version or catalog['defaults']['dxvk']) if backend == 'dxvk' else 'builtin',
                    WINOID_WINE_VKD3D='builtin', WINOID_WINE_TRANSLATOR=translator,
                    WINOID_WINE_TRANSLATOR_VERSION={'builtin':'builtin','fexcore':'fexcore-2609','wowbox64':'wowbox64-0.4.2'}[translator],
                    WINOID_WINE_CPU='wowbox64.dll' if translator == 'wowbox64' else 'libwow64fex.dll',
                    WINOID_WINE_FONTS='1', WINOID_WINE_FEX_VERSION='fexcore-2609',
                    WINOID_WINE_FONT_FAMILY='Sarasa Mono SC',
                    WINOID_WINE_OVERRIDES='mscoree,mshtml,winemenubuilder.exe=;d3d9,dxgi=' + ('n,b' if backend == 'dxvk' else 'b'))
    if safe_cpu:
        settings.update(BOX64_DYNAREC_BIGBLOCK='0', BOX64_DYNAREC_CALLRET='0', BOX64_DYNAREC_SAFEFLAGS='2',
                        BOX64_DYNAREC_STRONGMEM='1', BOX64_DYNAREC_WEAKBARRIER='0', BOX64_DYNAREC_FASTNAN='0',
                        BOX64_DYNAREC_FASTROUND='0', BOX64_DYNAREC_WAIT='0')
    settings['WINOID_WINE_REVISION'] = hashlib.sha256(json.dumps(settings, sort_keys=True).encode() + (global_root / 'loader.sh').read_bytes()).hexdigest()
    configuration = folder / 'settings.conf'
    configuration.write_text(''.join(f'export {key}={shlex.quote(value)}\n' for key, value in settings.items()))
    home = work / f'home-{runtime}-dxvk'
    home.mkdir(exist_ok=True)
    prefix = home / ('.winoid-proton10-arm64ec' if runtime == 'proton10' else '.winoid-wine-arm64ec')
    if target == 'pal4':
        game = work / 'pal4'
        exe = game / '仙剑奇侠传四语音版.exe'
        assert exe.is_file(), 'Copy the provided game to build/wine-game-tests/pal4 before testing'
        # These are generated files in the isolated test copy only.
        for name in ['pal4Logfile.log', 'pal4Exception.log']:
            (game / name).unlink(missing_ok=True)
    else:
        game = app
        exe = app / ('audio-test.exe' if target == 'audio' else 'TestD3D.exe')
    env = dict(os.environ, HOME=str(home), WINOID_GRAPHICS_DIR=str(graphics.parent),
               WINOID_LINUX_RENDERER='software', WINOID_LINUX_PRESENTATION=presentation,
               WINOID_FRAME_DIR=str(folder), WINOID_WINE_DESKTOP='1024x768',
               WINOID_WINE_GLOBAL=str(global_root), WINOID_WINE_CONFIG=str(configuration),
               WINOID_WINE_DOWNLOAD=str(work / 'download'), WINOID_WINE_EXAGEAR=str(work),
               WINEDEBUG='-all,+loaddll,+mmdevapi,+pulse,+module' if target == 'audio' else '-all,+loaddll', DXVK_LOG_PATH=str(folder),
               LD_PRELOAD=str(graphics / 'winoid-cpu.so'),
               LD_LIBRARY_PATH=f'{graphics}:{app}/lib:{image}/usr/lib/aarch64-linux-gnu', LP_NUM_THREADS='4')
    if target == 'audio':
        env['WINOID_AUDIO_LOG_LEVEL'] = 'debug'
    (work / 'download').mkdir(exist_ok=True)
    arguments = ['explorer.exe', '/desktop=Winoid,1024x768', 'start.exe', '/wait', '/d',
                 'Z:' + str(game).replace('/', '\\'), 'Z:' + str(exe).replace('/', '\\')]
    if target == 'audio':
        arguments = [str(exe)]
    slot_size = 2560 * 1600 * 4
    frames = None
    if presentation == 'native':
        with (folder / 'frames').open('w+b') as output:
            output.truncate(4096 + slot_size * 3)
            frames = mmap.mmap(output.fileno(), 0)
        arguments += ['1024', '768']
    audio_fd = None
    audio_bytes = audio_nonzero = 0
    if (app / 'audio.sh').is_file():
        pipe = folder / 'audio.fifo'
        pipe.unlink(missing_ok=True)
        os.mkfifo(pipe, 0o600)
        audio_fd = os.open(pipe, os.O_RDWR | os.O_NONBLOCK)
        with socket.socket() as allocation:
            allocation.bind(('127.0.0.1', 0))
            env['WINOID_WINE_AUDIO_PORT'] = str(allocation.getsockname()[1])
    entry = app / ('proton-start.sh' if runtime == 'proton10' else 'start.sh')
    slot = count = changes = 0
    change_times = []
    content_times = []
    best_colors = 0
    first = previous = last = None
    menu_box = (450, 90, 600, 410)
    template = Image.open(menu_reference).convert('RGB').crop(menu_box).resize((30, 64)) if menu_reference else None
    menu_seen = False
    input_at = None
    skipped = 0
    started = time.monotonic()
    with (folder / 'wine.log').open('wb') as log:
        child = sp.Popen([entry, *arguments], cwd=app, env=env, stdin=sp.PIPE, stdout=log, stderr=sp.STDOUT)
    try:
        last_sample = 0
        while child.poll() is None and time.monotonic() - started < seconds:
            if audio_fd is not None:
                try:
                    budget = min(8192, int((time.monotonic() - started) * 192000) - audio_bytes)
                    if budget >= 4:
                        data = os.read(audio_fd, budget - budget % 4)
                        audio_bytes += len(data)
                        audio_nonzero += sum(byte != 0 for byte in data)
                except BlockingIOError:
                    pass
            frame = None
            if frames is not None:
                if frames[slot * 64] == 2:
                    w, h = struct.unpack_from('<II', frames, slot * 64 + 4)
                    offset = 4096 + slot_size * slot
                    frame = Image.frombytes('RGBA', (w, h), frames[offset:offset+w*h*4], 'raw', 'RGBA', 0, -1).convert('RGB')
                    frames[slot * 64] = 0
                    slot = (slot + 1) % 3
                    count += 1
            elif time.monotonic() - last_sample > .5:
                frame = ImageGrab.grab(xdisplay=env['DISPLAY'])
                last_sample = time.monotonic()
                count += 1
            if frame is not None:
                last = frame
                if template is not None and not menu_seen:
                    difference = ImageChops.difference(template, frame.crop(menu_box).resize(template.size))
                    if sum(ImageStat.Stat(difference).mean) / 3 < 18:
                        menu_seen = True
                        frame.save(folder / 'menu.png')
                        if play:
                            assert presentation == 'native', 'Automated PAL4 input requires native presentation'
                            child.stdin.write(b'M 145 520\nB 1 1\nB 1 0\n'); child.stdin.flush()
                            input_at = time.monotonic()
                if input_at is not None and skipped < 2 and time.monotonic() - input_at > 15 + skipped * 20:
                    child.stdin.write(b'K 65307 0\n'); child.stdin.flush()
                    skipped += 1
                if input_at is not None and time.monotonic() - input_at > 45:
                    frame.save(folder / 'after-input.png')
                # Ignore cursor and HUD; require changes across the game area.
                sample = frame.crop((100, 150, min(frame.width, 900), min(frame.height, 700))).resize((160, 110))
                histogram = sample.convert('L').histogram()
                if sum(histogram[16:]) > sample.width * sample.height // 3:
                    content_times.append(time.monotonic() - started)
                    colors = len(sample.getcolors(sample.width * sample.height) or [])
                    if colors > best_colors:
                        best_colors = colors
                        frame.save(folder / 'content.png')
                if previous is not None and sum(ImageChops.difference(previous, sample).convert('L').histogram()[20:]) > 500:
                    changes += 1
                    change_times.append(time.monotonic() - started)
                previous = sample
                if first is None:
                    first = frame
                    first.save(folder / 'first.png')
                if count % 60 == 0:
                    frame.save(folder / 'latest.png')
                snapshot = int((time.monotonic() - started) // 15)
                if not (folder / f'sample-{snapshot:02}.png').exists():
                    frame.save(folder / f'sample-{snapshot:02}.png')
            time.sleep(.01)
        if last is not None:
            last.save(folder / 'last.png')
        windows = sp.run(['xwininfo', '-root', '-tree'], env=env, capture_output=True, text=True, timeout=8).stdout if presentation == 'x11' else ''
        (folder / 'windows.txt').write_text(windows)
        with (folder / 'wine.log').open('rb') as source:
            head = source.read(256 * 1024)
            source.seek(max(source.tell(), source.seek(0, 2) - 2 * 1024 * 1024))
            text = (head + source.read(2 * 1024 * 1024)).decode(errors='replace')
        dxvk_text = '\n'.join(path.read_text(errors='replace') for path in (folder / 'dxvk').glob('*.log'))
        # Check the actual prefix, not merely a message saying import was attempted.
        user_registry = (prefix / 'user.reg').read_text(errors='replace')
        section = (app / 'dxvk.reg').read_text().split(r'[HKEY_CURRENT_USER\Software\Wine\DllOverrides]')[1].split('\n\n')[0]
        expected = [line.strip() for line in section.splitlines() if line.startswith('"')]
        registry_applied = len(expected) == 105 and all(line in user_registry for line in expected)
        crashes = [line[:500] for line in text.splitlines() if any(marker in line for marker in
                   ('Unhandled page fault', 'unimplemented function', 'starting debugger', 'Exception frame is not in stack limits'))]
        recent_changes = sum(point > seconds - 25 for point in change_times)
        dxvk_loaded = 'DXVK: ' in dxvk_text and 'Presenter: Actual swap chain properties' in dxvk_text
        recent_content = sum(point > seconds - 25 for point in content_times)
        game_log = (game / 'pal4Logfile.log').read_text(errors='replace') if target == 'pal4' and (game / 'pal4Logfile.log').is_file() else ''
        scene_reached = bool(re.search(r'ExchangeGameEntry:.*to \[PALIV_SCENE\]', game_log))
        (folder / 'game.log').write_text(game_log)
        played = input_at is not None and time.monotonic() - input_at >= 45 and scene_reached
        passed = child.poll() is None and not crashes and count > 20 and recent_changes > 3 and recent_content > 5 and registry_applied and (backend != 'dxvk' or dxvk_loaded) and (template is None or menu_seen) and (not play or played)
        if target == 'audio':
            passed = not crashes and 'WINOID_WAVEOUT=passed' in text and audio_bytes > 0 and registry_applied and child.poll() == 0
        report = dict(runtime=runtime, backend=backend, presentation=presentation, target=target, translator=translator,
                      dxvkVersion=settings['WINOID_WINE_D3D_VERSION'], locale=settings['WINOID_WINE_LOCALE'],
                      safeCpu=safe_cpu,
                      duration=round(time.monotonic()-started, 1), frames=count, changingSamples=changes,
                      recentChangingSamples=recent_changes, dxvkSwapchainCreated=dxvk_loaded,
                      recentContentSamples=recent_content, contentSamples=len(content_times),
                      menuReached=menu_seen if template else None, newGameClicked=input_at is not None,
                      sceneReached=scene_reached if target == 'pal4' else None,
                      registryOverridesVerified=registry_applied, registryOverrideCount=len(expected),
                      audioBytes=audio_bytes, audioNonzeroBytes=audio_nonzero,
                      dxvkDevices=re.findall(r'Device(?: name)?\s*:+\s*(.*)', dxvk_text), crashes=crashes, passed=passed,
                      exitCode=child.poll(), hardwareGpuTested=False, androidProotTested=False,
                      errors=[line[:500] for line in text.splitlines() if 'err:' in line or 'unimplemented function' in line][-12:])
        (folder / 'result.json').write_text(json.dumps(report, indent=2) + '\n')
        print(json.dumps(report), flush=True)
        if not passed:
            raise RuntimeError('Game validation failed; inspect result.json, wine.log and sample screenshots')
    finally:
        sp.run([app / 'wine/bin/wineserver', '-k'], env=dict(env, WINEPREFIX=str(prefix)), capture_output=True, timeout=15)
        child.stdin.close()
        try:
            child.wait(timeout=10)
        except sp.TimeoutExpired:
            child.kill(); child.wait()
        if frames is not None:
            frames.close()
        if audio_fd is not None:
            os.close(audio_fd)


if __name__ == '__main__':
    parser = argparse.ArgumentParser(description=__doc__)
    parser.add_argument('runtime', choices=['wine11', 'proton10'])
    parser.add_argument('--backend', choices=['dxvk', 'wined3d'], default='dxvk')
    parser.add_argument('--presentation', choices=['native', 'x11'], default='native')
    parser.add_argument('--target', choices=['pal4', 'cube', 'audio'], default='pal4')
    parser.add_argument('--seconds', type=int, default=90)
    parser.add_argument('--translator', choices=['builtin','fexcore','wowbox64'], default='fexcore')
    parser.add_argument('--dxvk-version')
    parser.add_argument('--menu-reference', type=Path)
    parser.add_argument('--play', action='store_true')
    parser.add_argument('--safe-cpu', action='store_true')
    args = parser.parse_args()
    check(args.runtime, args.backend, args.presentation, args.target, args.seconds, args.translator, args.dxvk_version, args.menu_reference, args.play, args.safe_cpu)
