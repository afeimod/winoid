#!/usr/bin/env python3
"""Exercise the glibc VirGL server using the shared Mesa and software Vulkan."""
import argparse
from pathlib import Path
import subprocess as sp
import tempfile

from renderer_config import ROOT, environment, library_directories
from runtime_config import prepare


def fixture(server, cache):
    base = ROOT / 'build/minecraft'
    core = prepare(base)
    icd = '/usr/share/vulkan/icd.d/lvp_icd.json'
    settings = environment('zink', base, cache)
    settings.update(PATH='/usr/bin:/bin', HOME=str(cache), TMPDIR=str(cache),
                    WINOID_GPU_PBUFFER='1', WINOID_GPU_BACKEND='zink-turnip',
                    VK_DRIVER_FILES=icd, VK_ICD_FILENAMES=icd, LIBGL_ALWAYS_SOFTWARE='1',
                    NODEVICE_SELECT='1', LD_PRELOAD=str(base / 'host-cpu.so'))
    libraries = [*library_directories('zink'), core / 'lib', '/usr/lib/aarch64-linux-gnu']
    return ([str(core / 'lib/ld-linux-aarch64.so.1'), '--inhibit-cache', '--library-path',
             ':'.join(map(str, libraries)), str(server.resolve())], settings)


def main():
    parser = argparse.ArgumentParser(description=__doc__)
    parser.add_argument('server', type=Path)
    args = parser.parse_args()
    with tempfile.TemporaryDirectory(prefix='mesa-virgl-') as temp:
        cmd, settings = fixture(args.server, Path(temp))
        for hardware_required in [False, True]:
            if hardware_required:
                settings['WINOID_REQUIRE_HARDWARE'] = '1'
            probe = sp.run(cmd + ['--probe'], env=settings, capture_output=True, text=True, timeout=30)
            print(probe.stderr, end='', flush=True)
            assert 'Mesa 24.3.4' in probe.stderr and 'zink Vulkan' in probe.stderr
            if hardware_required:
                assert probe.returncode == 1 and 'WINOID_GPU_ERROR=hardware_renderer_required' in probe.stderr
                assert 'WINOID_GPU_STAGE=draw_readback_passed' not in probe.stderr
            else:
                assert probe.returncode == 0 and 'WINOID_GPU_DRAW_PIXEL=64,128,191,255' in probe.stderr
                assert 'WINOID_GPU_STAGE=mesa_gl33_ready' in probe.stderr
    print('MESA_VIRGL_PREFLIGHT_PASSED (software Vulkan fixture)')


if __name__ == '__main__':
    main()
