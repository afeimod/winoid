"""Run the staged browser against real shared frames and a local navigation target."""
import argparse
import http.server
import json
import mmap
from pathlib import Path
import struct
import subprocess as sp
import tempfile
import threading
import time
import sys
from PIL import Image

root = Path(__file__).resolve().parents[2]
work = root / 'build'
parser = argparse.ArgumentParser(description=__doc__)
parser.add_argument('--gpu', action='store_true', help='use the Winoid host-test virgl server')
parser.add_argument('--zink', action='store_true', help='test Zink via the host Vulkan software fixture')
parser.add_argument('--mesa', type=Path, metavar='SERVER', help='test the glibc Mesa server using software Vulkan')
parser.add_argument('--app', type=Path, default=work / 'linboxweb/stage/linux')
args = parser.parse_args()
args.gpu = args.gpu or args.zink or args.mesa is not None
folder = Path(tempfile.mkdtemp(dir=work / 'linboxweb', prefix='screen-'))
print(folder, flush=True)
slot_size = 2560 * 1600 * 4
with (folder / 'frames').open('w+b') as file:
    file.truncate(4096 + slot_size * 3)
    frames = mmap.mmap(file.fileno(), 0)


class Test(http.server.BaseHTTPRequestHandler):
    def do_GET(self):
        self.send_response(200)
        self.send_header('Content-Type', 'text/html; charset=UTF-8')
        self.end_headers()
        self.wfile.write(b"""<title>Local test</title><body style="background:#a035dd">
          <canvas width="128" height="128"></canvas><script>
          const gl = document.querySelector('canvas').getContext('webgl');
          if (gl) {
            gl.clearColor(0, 1, 1, 1);
            gl.clear(gl.COLOR_BUFFER_BIT);
          }
          </script></body>""")


server = http.server.HTTPServer(('127.0.0.1', 0), Test)
threading.Thread(target=server.serve_forever, daemon=True).start()
env = dict(WINOID_FRAME_DIR=str(folder), PATH='/usr/bin:/bin', HOME=str(folder), LANG='C.UTF-8',
           TMPDIR='/tmp', XDG_RUNTIME_DIR='/tmp', WINOID_LINUX_PRESENTATION='native')
env['WINOID_LINUX_RENDERER'] = 'zink' if args.mesa else 'zink-system' if args.zink else 'gles-system' if args.gpu else 'software'
slot = 0


def until(size, matches, name):
    global slot
    deadline = time.monotonic() + 65
    while time.monotonic() < deadline:
        assert proc.poll() is None, proc.returncode
        if frames[slot * 64] != 2:
            time.sleep(.01)
            continue
        w, h = struct.unpack_from('<II', frames, slot * 64 + 4)
        assert 640 <= w <= 2560 and 360 <= h <= 1600
        offset = 4096 + slot_size * slot
        image = Image.frombytes('RGBA', (w, h), frames[offset:offset+w*h*4], 'raw', 'RGBA', 0, -1).convert('RGB')
        frames[slot * 64] = 0
        slot = (slot + 1) % 3
        if size == image.size and matches(image) and all(image.getpixel((x, y)) != (0, 0, 0)
                for x in (2, w-3) for y in (2, h-3)):
            image.save(folder / (name + '.png'))
            print(name, image.size, round(time.monotonic() - start, 2), flush=True)
            return
        image.save(folder / 'last.png')
    raise TimeoutError(name)


def send(text):
    proc.stdin.write(text.encode())
    proc.stdin.flush()


host = proc = None
try:
    if args.gpu:
        host_dir = work / 'minecraft-gpu/host-test'
        socket = folder / 'gpu.sock'
        settings = dict(env, VTEST_SOCKET_NAME=str(socket), EGL_PLATFORM='surfaceless', GALLIUM_DRIVER='llvmpipe',
                        LIBGL_ALWAYS_SOFTWARE='1', LP_NUM_THREADS='4', WINOID_GPU_PBUFFER='1',
                        LD_LIBRARY_PATH=f'{work}/minecraft/gpu-host-prefix/lib:{host_dir}/src',
                        LD_PRELOAD=str(work / 'minecraft/host-cpu.so'))
        if args.zink:
            settings.update(WINOID_GPU_BACKEND='zink', GALLIUM_DRIVER='zink',
                            WINOID_GL_LIBRARY=str(work / 'minecraft-zink-host/native/src/gallium/targets/osmesa/libwinoid_zink.so'),
                            VK_DRIVER_FILES='/usr/share/vulkan/icd.d/lvp_icd.json', NODEVICE_SELECT='1',
                            MESA_GL_VERSION_OVERRIDE='3.3', MESA_GLSL_VERSION_OVERRIDE='330')
        options = ['--no-fork', '--use-egl-surfaceless']
        if args.mesa:
            sys.path.insert(0, str(root / 'tools/minecraft'))
            from test_mesa_virgl import fixture
            command, settings = fixture(args.mesa, folder)
            settings['VTEST_SOCKET_NAME'] = str(socket)
        else:
            command = [host_dir / 'vtest/virgl_test_server']
            if not args.zink:
                options.append('--use-gles')
        host = sp.Popen(command + options, env=settings,
                        stdout=(folder / 'host.log').open('wb'), stderr=sp.STDOUT)
        for _ in range(200):
            if socket.is_socket():
                break
            time.sleep(.02)
        assert socket.is_socket()
    start = time.monotonic()
    proc = sp.Popen(['./start.sh', '1000', '700'], cwd=args.app, env=env, stdin=sp.PIPE,
                    stdout=(folder / 'launch.log').open('wb'), stderr=sp.STDOUT)
    until((1000, 700), lambda im: im.getpixel((265, 300)) == (64, 84, 191), 'home')
    assert 'NOT SANDBOXED' not in (folder / 'launch.log').read_text()
    send('M 294 306\nB 1 1\nB 1 0\n')
    until((1000, 700), lambda im: im.getpixel((300, 306)) == (20, 190, 113), 'flash')
    if args.gpu:
        log = (folder / 'launch.log').read_text()
        status = json.loads(log.split('LINBOX_GPU_FEATURES=')[-1].splitlines()[0])
        print(status, flush=True)
        for feature in ['gpu_compositing', 'rasterization', 'oop_rasterization', '2d_canvas', 'webgl', 'webgl2']:
            assert status[feature].startswith('enabled'), feature
        assert 'client context created' in (folder / 'host.log').read_text()
    send('R 1920 870\n')
    until((1920, 870), lambda im: im.getpixel((760, 334)) == (20, 190, 113), 'wide')
    send('R 1152 705\n')
    until((1152, 705), lambda im: im.getpixel((376, 306)) == (20, 190, 113), 'restored')
    send(f'M 310 60\nB 1 1\nB 1 0\nT http://127.0.0.1:{server.server_port}/\n')
    time.sleep(.6)
    send('K 65293 0\n')
    def page(im):
        return im.getpixel((300, 400)) == (160, 53, 221) and (
            not args.gpu or im.getpixel((50, 180)) == (0, 255, 255))

    until((1152, 705), page, 'navigation')
    send('M 28 60\nB 1 1\nB 1 0\n')
    until((1152, 705), lambda im: im.getpixel((340, 300)) == (64, 84, 191), 'back')
    send('M 72 60\nB 1 1\nB 1 0\n')
    until((1152, 705), page, 'forward')
    assert 'Uncaught ' not in (folder / 'launch.log').read_text()
finally:
    if proc:
        proc.stdin.close()
        proc.wait(timeout=8)
    if host and host.poll() is None:
        host.terminate()
        host.wait(timeout=5)
    server.shutdown()
