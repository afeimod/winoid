#!/usr/bin/env python3
"""Run the staged browser on an external X display, including Mesa reconnect."""
import argparse
import json
import os
from pathlib import Path
import re
import secrets
import struct
import subprocess as sp
import sys
import tempfile
import time

root = Path(__file__).resolve().parents[2]
work = root / 'build'
sys.path.insert(0, str(root / 'tools/minecraft'))
from test_mesa_virgl import fixture

parser = argparse.ArgumentParser(description=__doc__)
parser.add_argument('server', type=Path, help='glibc Mesa VirGL server')
parser.add_argument('--app', type=Path, default=work / 'linboxweb/stage/linux')
args = parser.parse_args()
app = args.app.resolve()
folder = Path(tempfile.mkdtemp(dir=work / 'linboxweb', prefix='x11-'))
print(folder, flush=True)


def until(process, check, what):
    deadline = time.monotonic() + 90
    while time.monotonic() < deadline and process.poll() is None:
        if result := check():
            return result
        time.sleep(.25)
    raise AssertionError(f'{what} (exit status {process.poll()})')


def stop(proc):
    if proc is not None and proc.poll() is None:
        proc.terminate()
        try:
            proc.wait(timeout=8)
        except sp.TimeoutExpired:
            proc.kill()
            proc.wait(timeout=5)


# Exercise start.sh's default :13 and keep the test X server private.
assert not Path('/tmp/.X11-unix/X13').exists(), 'Test display :13 is busy'
auth = folder / 'Xauthority'
cookie = secrets.token_bytes(16)
with open(auth, 'wb', opener=lambda path, flags: os.open(path, flags, 0o600)) as f:
    f.write(struct.pack('!H', 65535))
    for field in (b'', b'13', b'MIT-MAGIC-COOKIE-1', cookie):
        f.write(struct.pack('!H', len(field)) + field)
xenv = dict(PATH='/usr/bin:/bin', HOME=str(folder), LANG='C.UTF-8', XAUTHORITY=str(auth), TMPDIR='/tmp')
env = dict(xenv, XDG_RUNTIME_DIR=str(folder), WINOID_FRAME_DIR=str(folder))
inspect = dict(xenv, DISPLAY=':13')
xserver = host = browser = None
try:
    with (folder / 'xvfb.log').open('wb') as log:
        xserver = sp.Popen([app / 'arm64/Xvfb', ':13', '-nolisten', 'tcp', '-auth', auth,
                            '-noreset', '-screen', '0', '1280x800x24', '-extension', 'GLX',
                            '-xkbdir', app / 'share/X11/xkb'], cwd=app,
                           env=dict(xenv, LD_LIBRARY_PATH=str(app / 'arm64')), stdout=log, stderr=sp.STDOUT)
    def windows():
        probe = sp.run(['xwininfo', '-root', '-tree'], env=inspect, capture_output=True, text=True, timeout=4)
        return probe.stdout if probe.returncode == 0 else ''

    until(xserver, windows, 'external X11 ready')
    command, settings = fixture(args.server, folder)
    socket = folder / 'gpu.sock'
    settings['VTEST_SOCKET_NAME'] = str(socket)
    host_log = folder / 'host.log'
    with host_log.open('wb') as log:
        host = sp.Popen(command + ['--no-fork', '--use-egl-surfaceless'], env=settings,
                        stdout=log, stderr=sp.STDOUT)
    until(host, socket.is_socket, 'Mesa server ready')
    for index, mode in enumerate(['zink', 'zink', 'software']):
        path = folder / f'browser-{index}.log'
        with path.open('wb') as log:
            browser = sp.Popen(['./start.sh'], cwd=app, env=dict(env, WINOID_LINUX_RENDERER=mode),
                               stdin=sp.DEVNULL, stdout=log, stderr=sp.STDOUT)

        def mapped():
            window = re.search(r'^\s*(0x[0-9a-f]+) "Linbox 浏览器":', windows(), re.M)
            if window:
                info = sp.check_output(['xwininfo', '-id', window[1]], env=inspect, text=True, timeout=4)
                if 'Map State: IsViewable' in info:
                    return info
            return ''

        (folder / f'window-{index}.txt').write_text(until(browser, mapped, 'mapped LinBoxWeb X11 window'))
        def features():
            reports = [s for s in path.read_text().splitlines() if s.startswith('LINBOX_GPU_FEATURES=')]
            return json.loads(reports[-1].split('=', 1)[1]) if reports else {}

        status = until(browser, features, 'Chromium feature report')
        contents = path.read_text()
        assert 'LINBOX_PRESENTATION=x11' in contents and 'LINBOX_DISPLAY=native-texture' not in contents
        assert not (folder / 'frames').exists()
        if mode == 'zink':
            for feature in ('gpu_compositing', 'rasterization', 'webgl', 'webgl2'):
                assert status[feature].startswith('enabled'), status
            assert host_log.read_text().count('client context created') >= index + 1
            assert 'WINOID_GPU_STAGE=virgl_protocol_ready' in host_log.read_text()
        else:
            assert 'LINBOX_GL=CPU' in contents and status['gpu_compositing'].startswith('disabled')
        print(mode, status['gpu_compositing'], 'WebGL', status['webgl'], flush=True)
        stop(browser)
        until(xserver, lambda: not re.search(r'"Linbox 浏览器":', windows()), 'X11 window closed')
    assert host.poll() is None
    print('LINBOX_X11_PASSED (software Vulkan fixture and CPU mode)', flush=True)
finally:
    for proc in (browser, host, xserver):
        stop(proc)
