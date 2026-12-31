#!/usr/bin/env python3
"""Check Android GPU's guest Mesa overrides over a software GLES host fixture.

This covers the real VirGL protocol and GLSL draw, not Bionic or phone drivers.
"""
import argparse
import os
from pathlib import Path
import subprocess
import tempfile
import time
from renderer_config import environment, graphics_directory, library_directories
from runtime_config import prepare

ROOT = Path(__file__).resolve().parents[2]
parser=argparse.ArgumentParser(description=__doc__)
parser.add_argument('--backend',choices=['gles','zink'],default='gles')
parser.add_argument('--thread-sync', choices=['0','1'], default='1')
args=parser.parse_args()
BASE = ROOT / 'build/minecraft'
BUILD = ROOT / 'build/minecraft-gpu/host-test'
runtime = prepare(BASE)
subprocess.run(['ninja', '-C', str(BUILD), '-j3'], check=True)
with tempfile.TemporaryDirectory(prefix='winoid-android-gpu-') as directory:
    folder = Path(directory)
    socket = folder / 'gpu.sock'
    host_env = {**os.environ, 'LD_LIBRARY_PATH': str(BASE / 'gpu-host-prefix/lib') + ':' + str(BUILD / 'src'),
                'LD_PRELOAD': str(BASE / 'host-cpu.so'), 'EGL_PLATFORM': 'surfaceless',
                'GALLIUM_DRIVER': 'llvmpipe', 'LIBGL_ALWAYS_SOFTWARE': '1', 'LP_NUM_THREADS': '4',
                'WINOID_GPU_PBUFFER': '1', 'VTEST_SOCKET_NAME': str(socket)}
    host_env['WINOID_GPU_THREAD_SYNC']=args.thread_sync
    for key in ['WINOID_REQUIRE_HARDWARE', 'MESA_GL_VERSION_OVERRIDE', 'MESA_GLSL_VERSION_OVERRIDE']:
        host_env.pop(key, None)
    if args.backend=='zink':
        host_env.update(WINOID_GPU_BACKEND='zink',
                        WINOID_GL_LIBRARY=str(ROOT/'build/minecraft-zink-host/native/src/gallium/targets/osmesa/libwinoid_zink.so'),
                        GALLIUM_DRIVER='zink',VK_ICD_FILENAMES='/usr/share/vulkan/icd.d/lvp_icd.json',
                        VK_DRIVER_FILES='/usr/share/vulkan/icd.d/lvp_icd.json',NODEVICE_SELECT='1',
                        MESA_GL_VERSION_OVERRIDE='3.3',MESA_GLSL_VERSION_OVERRIDE='330')
    with (folder / 'host.log').open('w+') as log:
        server = subprocess.Popen([str(BUILD / 'vtest/virgl_test_server'), '--no-fork', '--no-loop-or-fork',
                                   '--use-egl-surfaceless']+(['--use-gles'] if args.backend=='gles' else []), env=host_env, stdout=log, stderr=log)
        try:
            deadline = time.monotonic() + 10
            while not socket.exists() and server.poll() is None and time.monotonic() < deadline:
                time.sleep(.025)
            assert socket.exists(), 'Fixture VirGL server did not create its socket'
            mode='gles-system' if args.backend=='gles' else 'zink-system'
            env = environment(mode, BASE / 'stage', folder)
            env.update(PATH='/usr/bin:/bin', HOME=str(folder), VTEST_SOCKET_NAME=str(socket))
            paths = ':'.join(map(str, [*library_directories(mode), runtime / 'lib']))
            result = subprocess.run([str(runtime / 'lib/ld-linux-aarch64.so.1'), '--inhibit-cache',
                                     '--library-path', paths, str(graphics_directory() / 'mesa/egl-probe')],
                                    env=env, capture_output=True, text=True, timeout=30)
            print(result.stdout + result.stderr, end='')
            assert result.returncode == 0, result
            for marker in ['PROBE_GL33_CONTEXT=ok', 'PROBE_GLSL330=passed', 'PROBE_DRAW=passed']:
                assert marker in result.stdout, marker
            color = next(line.split('=')[1] for line in result.stdout.splitlines() if line.startswith('PROBE_COLOR_BITS='))
            assert all(int(bits) >= 8 for bits in color.split(',')), color
            assert 'PROBE_GL_VERSION=3.3 (Core Profile)' in result.stdout and 'PROBE_GLSL_VERSION=3.30' in result.stdout
            assert 'virgl' in result.stdout.lower()
        finally:
            if server.poll() is None:
                server.terminate()
            try:
                server.wait(timeout=5)
            except subprocess.TimeoutExpired:
                server.kill(); server.wait()
            log.seek(0); output=log.read(); print(output, end='')
            assert ('WINOID_GPU_FENCE_SYNC=threaded-eventfd' if args.thread_sync=='1' else 'WINOID_GPU_FENCE_SYNC=inline-poll') in output, output
print('ANDROID_'+args.backend.upper()+'_GUEST_TEST_PASSED (software fixture; no Android device coverage)')
