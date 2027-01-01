#!/usr/bin/env python3
import argparse
import hashlib
import io
import json
import mmap
import os
from pathlib import Path
import shutil
import struct
import subprocess
import sys
import time
import zipfile

from PIL import Image, ImageGrab

ROOT = Path(__file__).resolve().parents[2]
sys.path.insert(0, str(ROOT / 'tools/linux'))
from runtime_config import prepare
sys.path.insert(0, str(ROOT / 'tools/wine-arm64ec'))
from audio_fixture import AudioFixture


def unpack(ape, app):
    with ape.open('rb') as source:
        assert source.read(4) == b'APE2'
        length = struct.unpack('<I', source.read(4))[0]
        assert 0 < length < 4 * 1024 * 1024
        metadata = json.loads(source.read(length))
        payload = source.read()
    launcher = metadata['launcher']
    assert launcher['type'] == 'linux-arm64' and launcher['resource'] == 'linux.zip'
    assert hashlib.sha256(payload).hexdigest() == launcher['sha256']
    assert len(payload) == launcher['size']
    assert metadata['blocks'] == [{'name': 'linux.zip', 'size': len(payload)}]
    if not (app / '.source').exists() or (app / '.source').read_text() != launcher['sha256']:
        shutil.rmtree(app, ignore_errors=True)
        app.mkdir(parents=True)
        with zipfile.ZipFile(io.BytesIO(payload)) as archive:
            assert sum(entry.file_size for entry in archive.infolist()) == launcher['unpackedSize']
            for entry in archive.infolist():
                target = app / entry.filename
                assert target.resolve().is_relative_to(app.resolve())
                archive.extract(entry, app)
                target.chmod(0o700)
        (app / '.source').write_text(launcher['sha256'])
    return metadata


def check(ape, work):
    work.mkdir(parents=True, exist_ok=True)
    app = work / 'app'
    metadata = unpack(ape, app)
    image = prepare(ROOT / 'build/linux-arm64')
    graphics = image / 'opt/winoid/graphics/lib'
    home = work / 'home'
    home.mkdir(exist_ok=True)
    env = dict(os.environ, HOME=str(home), LANG='C.UTF-8', WINEDEBUG='-all',
               WINOID_GRAPHICS_DIR=str(graphics.parent), WINOID_LINUX_RENDERER='software',
               LD_PRELOAD=str(graphics / 'winoid-cpu.so'),
               LD_LIBRARY_PATH=f'{graphics}:{app}/lib:{image}/usr/lib/aarch64-linux-gnu', LP_NUM_THREADS='2')
    command = [app / metadata['launcher']['entry'], *metadata['launcher']['args']]
    for mode in ('x11', 'native'):
        frames = None
        session = work / mode
        session.mkdir(exist_ok=True)
        arguments = []
        if mode == 'native':
            with (session / 'frames').open('wb') as output:
                output.truncate(4096 + 2560 * 1600 * 4 * 3)
            with (session / 'frames').open('r+b') as source:
                frames = mmap.mmap(source.fileno(), 0)
            arguments = ['1024', '720']
        log = session / 'wine.log'
        audio = AudioFixture(session / 'audio')
        audio_environment = audio.__enter__()
        with log.open('wb') as output:
            child = subprocess.Popen(command + arguments, cwd=app,
                                     env=dict(env, **audio_environment, WINOID_LINUX_PRESENTATION=mode, WINOID_FRAME_DIR=str(session)),
                                     stdin=subprocess.PIPE, stdout=output, stderr=subprocess.STDOUT)
        try:
            deadline = time.monotonic() + 150
            captured = False
            slot = 0
            while child.poll() is None and time.monotonic() < deadline:
                text = log.read_text(errors='replace')
                ready = 'WINE_PROGRAM=wfm.exe' in text
                if mode == 'x11' and ready:
                    windows = subprocess.check_output(['xwininfo', '-root', '-tree'], text=True, timeout=10)
                    wfm = '"wfm.exe" "wfm.exe"' in windows
                    if 'proton10' in metadata['id']:
                        # Proton assigns steam_proton to all Windows applications.
                        wfm = '"Computer": ("steam_proton" "steam_proton")' in windows
                    if wfm and 'Winoid - Wine Desktop' in windows:
                        time.sleep(1)
                        ImageGrab.grab(xdisplay=env['DISPLAY']).save(session / 'wfm.png')
                        captured = True
                        break
                if frames is not None:
                    while frames[slot * 64] == 2:
                        width, height = struct.unpack_from('<II', frames, slot * 64 + 4)
                        assert (width, height) == (1024, 720)
                        offset = 4096 + 2560 * 1600 * 4 * slot
                        frame = Image.frombytes('RGBA', (width, height), frames[offset:offset + width * height * 4], 'raw', 'RGBA', 0, -1)
                        frames[slot * 64] = 0
                        slot = (slot + 1) % 3
                        if ready and len(frame.getcolors(65536) or []) > 50:
                            frame.save(session / 'wfm.png')
                            captured = True
                    if captured:
                        break
                time.sleep(.1)
            text = log.read_text(errors='replace')
            assert captured and 'WINE_CMD_OK' in text and 'WINOID_WGL=software_passed' in text, text
            assert 'WINOID_VULKAN=surface_passed' in text, text
            print(metadata['id'], mode, 'WFM / WGL / Vulkan PASS', flush=True)
        finally:
            prefix_name = '.winoid-proton10-arm64ec' if 'proton10' in metadata['id'] else '.winoid-wine-arm64ec'
            subprocess.run([app / 'wine/bin/wineserver', '-k'], env=dict(env, WINEPREFIX=str(home / prefix_name)), capture_output=True, timeout=15)
            child.stdin.close()
            try:
                child.wait(timeout=15)
            except subprocess.TimeoutExpired:
                child.kill(); child.wait()
            if frames is not None:
                frames.close()
            audio.__exit__()


if __name__ == '__main__':
    parser = argparse.ArgumentParser()
    parser.add_argument('ape', type=Path)
    parser.add_argument('--work', type=Path, default=ROOT / 'build/proton10-ape-check')
    args = parser.parse_args()
    check(args.ape.resolve(), args.work.resolve())
