#!/usr/bin/env python3
"""Stage the supplied Linbox Web distribution for the Winoid Linux ARM64 launcher."""
import argparse
from concurrent.futures import ThreadPoolExecutor
from hashlib import sha256
from pathlib import Path
import shutil
import struct
import subprocess as sp

from PIL import Image

HERE = Path(__file__).resolve().parent
ROOT = HERE.parents[1]
SOURCE = ROOT / 'linboxweb'
WORK = ROOT / 'build/linboxweb'
STAGE = WORK / 'stage'
LINUX = STAGE / 'linux'
DEBS = WORK / 'deb'
LIB = Path('usr/lib/arm-linux-gnueabihf')


def fetch(line):
    checksum, path = line.split()
    package = DEBS / (Path(path).name.split('_')[0] + '.deb')
    if not package.is_file() or sha256(package.read_bytes()).hexdigest() != checksum:
        for host in ['ports.ubuntu.com', 'mirrors.tuna.tsinghua.edu.cn', 'mirrors.ustc.edu.cn']:
            result = sp.run(['curl', '-fsSL', '--connect-timeout', '10', '--max-time', '100',
                             'https://' + host + '/ubuntu-ports/' + path, '-o', package])
            if result.returncode == 0 and sha256(package.read_bytes()).hexdigest() == checksum:
                break
        else:
            raise ValueError('Missing or mismatched Ubuntu package ' + path)
    return package


def copy(path, target):
    out = LINUX / target
    out.parent.mkdir(parents=True, exist_ok=True)
    shutil.copyfile(path, out)
    out.chmod(0o700)


def runtime():
    DEBS.mkdir(parents=True, exist_ok=True)
    sysroot = WORK / 'sysroot'
    shutil.rmtree(sysroot, ignore_errors=True)
    with ThreadPoolExecutor(6) as pool:
        for package in pool.map(fetch, (HERE / 'armhf.sha256').read_text().splitlines()):
            sp.run(['dpkg-deb', '-x', package, sysroot], check=True)
    # Android's APE extractor creates regular files. Copy each library under its SONAME.
    lib = sysroot / LIB
    for path in [*lib.glob('*.so*'), *lib.glob('pulseaudio/*.so*')]:
        if path.is_file() and not path.is_symlink():
            name = sp.check_output(['patchelf', '--print-soname', path], text=True).strip()
            copy(path, 'armhf/lib/' + (name or path.name))
    for path in lib.glob('alsa-lib/*pulse.so'):
        copy(path, 'armhf/alsa-lib/' + path.name)
    for path in lib.glob('*.chk'):
        copy(path, 'armhf/lib/' + path.name)
    for path in (sysroot / 'usr/share/X11/locale').rglob('*'):
        if path.is_file():
            copy(path, path.relative_to(sysroot / 'usr'))
    for path in (sysroot / 'usr/share/doc').glob('*/copyright'):
        copy(path, 'notices/armhf/' + path.parent.name + '.txt')
    copy(HERE / 'armhf.sha256', 'notices/armhf.sha256')
    for path in Path('/usr/share/common-licenses').iterdir():
        if path.is_file():
            copy(path, 'notices/common-licenses/' + path.name)
    for name in ['libglib-2.0.so.0', 'libpcre2-8.so.0']:
        copy(Path('/usr/lib/aarch64-linux-gnu') / name, 'arm64/' + name)
    copy('/usr/bin/qemu-arm', 'arm64/qemu-arm')
    packages = ['qemu-user', 'libglib2.0-0t64', 'libpcre2-8-0', 'fonts-dejavu-core']
    for pkg in packages:
        copy(Path('/usr/share/doc') / pkg / 'copyright', 'notices/' + pkg + '.txt')
    (LINUX / 'notices/host-packages.txt').write_bytes(sp.check_output(['dpkg-query', '-W', *packages]))
    copy('/usr/share/fonts/truetype/dejavu/DejaVuSans.ttf', 'fonts/DejaVuSans.ttf')
    for path in (ROOT / 'app/src/main/assets/ruffle').glob('NotoSansCJK*'):
        copy(path, ('fonts/' if path.suffix == '.otf' else 'notices/') + path.name)
    clang = shutil.which('clang-19') or 'clang'
    sp.run([clang, '--target=arm-linux-gnueabihf', '-fuse-ld=lld', '-nostdlib', '-O2', '-fPIC',
            '-shared', HERE / 'compat.c', '-o', LINUX / 'armhf/compat.so'], check=True)
    copy(HERE / 'compat.c', 'notices/compat.c')



def gpu_runtime():
    # ARMHF EGL -> Gallium virpipe -> the Android GLES server.
    gpu = WORK / 'gpu-root'
    shutil.rmtree(gpu, ignore_errors=True)
    for line in (HERE / 'gpu.sha256').read_text().splitlines():
        sp.run(['dpkg-deb', '-x', fetch(line), gpu], check=True)
    lib = gpu / LIB
    for name in ['libEGL.so.1', 'libGLESv2.so.2']:
        copy(lib / name, 'armhf/lib/' + name)
    for name in ['libGLdispatch.so.0', 'libEGL_mesa.so.0', 'libLLVM.so.20.1', 'libicuuc.so.74',
                 'libicudata.so.74', 'libtinfo.so.6', 'libedit.so.2', 'libxml2.so.2', 'libelf.so.1',
                 'libsensors.so.5', 'libdrm_amdgpu.so.1', 'dri/swrast_dri.so']:
        copy(lib / name, 'armhf/lib/' + name)
    gallium, = lib.glob('libgallium-*.so')
    copy(gallium, 'armhf/lib/' + gallium.name)
    copy(gpu / 'usr/share/glvnd/egl_vendor.d/50_mesa.json', 'armhf/egl.json')
    for path in (gpu / 'usr/share/doc').glob('*/copyright'):
        copy(path, 'notices/armhf/' + path.parent.name + '.txt')
    copy(HERE / 'gpu.sha256', 'notices/gpu.sha256')


def native_display():
    # Xvfb supplies only the private window system required by GTK. The
    # desktop reads the same three shared RGBA slots as Minecraft.
    runtime_dir = WORK / 'display-root'
    shutil.rmtree(runtime_dir, ignore_errors=True)
    for line in (HERE / 'display.sha256').read_text().splitlines():
        sp.run(['dpkg-deb', '-x', fetch(line), runtime_dir], check=True)
    usr = runtime_dir / 'usr'
    arch = Path('lib/aarch64-linux-gnu')
    for path in (usr / 'share/doc').glob('*/copyright'):
        copy(path, 'notices/' + path.parent.name + '.txt')
    copy(HERE / 'display.sha256', 'notices/display.sha256')
    copy(usr / 'bin/xkbcomp', 'arm64/xkbcomp')
    server = (usr / 'bin/Xvfb').read_bytes()
    # Ubuntu compiles the absolute xkbcomp directory into the server.
    assert server.count(b'/usr/bin\0') == 1
    out = LINUX / 'arm64/Xvfb'
    out.write_bytes(server.replace(b'/usr/bin\0', b'./arm64\0\0'))
    out.chmod(0o700)
    for path in Path('/usr/share/X11/xkb').rglob('*'):
        if path.is_file():
            copy(path, path.relative_to('/usr'))
    sp.run(['gcc', '-std=gnu11', '-O3', '-Wall', '-Wextra', '-Werror', HERE / 'display.c',
            '-o', LINUX / 'arm64/display', '-lX11', '-l:libXtst.so.6', '-l:libXdamage.so.1'], check=True)
    copy(HERE / 'display.c', 'notices/display.c')
    # Resolve the helper and X server dependencies from Ubuntu arm64.
    libs = set()
    for name in ['display', 'Xvfb', 'xkbcomp']:
        result = sp.check_output(['env', 'LD_LIBRARY_PATH=' + str(usr / arch), 'ldd',
                                  LINUX / 'arm64' / name], text=True)
        if 'not found' in result:
            raise RuntimeError(result)
        for line in result.splitlines():
            if ' => /' in line:
                libs.add(line.split()[0])
    packages = {'xkb-data'}
    for name in sorted(libs - {'libc.so.6','libm.so.6','libz.so.1','libpcre2-8.so.0'}):
        path = usr / arch / name
        if not path.exists():
            path = Path('/usr') / arch / name
            owner = sp.check_output(['dpkg-query', '-S', path.resolve()], text=True).split(':')[0]
            packages.add(owner)
        copy(path, 'arm64/' + name)
    for name in sorted(packages):
        copy(Path('/usr/share/doc') / name / 'copyright', 'notices/' + name + '.txt')
    (LINUX / 'notices/display-packages.txt').write_bytes(sp.check_output(['dpkg-query', '-W', *sorted(packages)]))


def browser():
    for name in ['linboxweb', 'LICENSE', 'LICENSES.chromium.html', 'resources.pak', 'version',
                 'chrome_100_percent.pak', 'chrome_200_percent.pak', 'icudtl.dat', 'libffmpeg.so',
                 'v8_context_snapshot.bin', 'snapshot_blob.bin', 'locales/en-US.pak', 'locales/zh-CN.pak',
                 'resources/app/plugins/linux_armhf/libpepflashplayer.so', 'resources/app/package.json']:
        copy(SOURCE / name, 'browser/' + name)
    with Image.open(SOURCE / 'icons/linboxweb.png') as icon:
        icon.thumbnail((112, 112), Image.Resampling.LANCZOS)
        icon.save(STAGE / 'icon.png', optimize=True)
    copy(STAGE / 'icon.png', 'browser/resources/app/icon.png')
    for name in ['start.sh', 'child.sh', 'fonts.conf', 'alsa.conf']:
        copy(HERE / name, name)
    app = LINUX / 'browser/resources/app'
    for name in ['main.js', 'tabs.js', 'home.html']:
        copy(HERE / name, app / name)
    html = (SOURCE / 'resources/app/index.html').read_text().split('<script>')[0]
    html = html.replace(' onclick="createNewTab()"', '').replace('</style>', (HERE / 'layout.css').read_text() + '</style>')
    (app / 'index.html').write_text(html + '<script src="tabs.js"></script></body></html>\n')
    # One green SWF frame. Only a working plugin will draw the test color.
    rect = '01110' + ''.join(f'{x:014b}' for x in [0, 6400, 0, 4000])
    body = int(rect.ljust(64, '0'), 2).to_bytes(8, 'big') + bytes.fromhex('00 0c 01 00 43 02 14 be 71 40 00 00 00')
    (app / 'check.swf').write_bytes(b'FWS' + bytes([8]) + struct.pack('<I', 8 + len(body)) + body)
    shutil.copyfile(HERE / 'manifest.json', STAGE / 'manifest.json')


if __name__ == '__main__':
    parser = argparse.ArgumentParser(description=__doc__)
    parser.add_argument('--publish', action='store_true', help='stage parts and refresh the local shop')
    parser.add_argument('--stage-only', action='store_true', help='prepare X11 testing without packaging')
    args = parser.parse_args()
    shutil.rmtree(STAGE, ignore_errors=True)
    runtime()
    gpu_runtime()
    native_display()
    browser()
    if not args.stage_only:
        sp.run(['node', ROOT / 'tools/pack-ape.mjs', STAGE], check=True)
        if args.publish:
            sp.run(['node', ROOT / 'tools/stage-ape2.mjs', STAGE / 'winoid.linboxweb.ape',
                    'tools', 'winoid.linboxweb.ape'], check=True)
