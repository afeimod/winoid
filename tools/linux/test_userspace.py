#!/usr/bin/env python3
"""Execute clean Ubuntu binaries and the generic Linux APE's real GL probe."""
import json
import os
import subprocess
from pathlib import Path
from runtime_config import prepare

ROOT = Path(__file__).resolve().parents[2]
BASE = ROOT / 'build/linux-arm64'
root = prepare(BASE)
lib = root / 'usr/lib/aarch64-linux-gnu'
graphics = root / 'opt/winoid/graphics'
loader = lib / 'ld-linux-aarch64.so.1'
env = {'PATH': '/usr/bin:/bin', 'HOME': str(BASE), 'LANG': 'C.UTF-8',
       'EGL_PLATFORM': 'surfaceless', 'GALLIUM_DRIVER': 'llvmpipe', 'LIBGL_ALWAYS_SOFTWARE': '1',
       'LIBGL_DRIVERS_PATH': str(graphics / 'lib'), '__EGL_VENDOR_LIBRARY_FILENAMES': str(graphics / 'egl.json'),
       'LD_PRELOAD': str(graphics / 'lib/winoid-cpu.so'), 'LP_NUM_THREADS': '4'}
paths = str(graphics / 'lib') + ':' + str(lib)


def run(program, *args, extra_env=None):
    result = subprocess.run([str(loader), '--inhibit-cache', '--library-path', paths, str(program), *args],
                            env={**env, **(extra_env or {})}, capture_output=True, text=True, timeout=45)
    print(result.stdout + result.stderr, end='', flush=True)
    assert result.returncode == 0, (program, result.returncode)
    return result.stdout


shell = run(root / 'usr/bin/bash', '--noprofile', '--norc', '-c', "printf 'UBUNTU_BASH_EXECUTED\\n'")
assert 'UBUNTU_BASH_EXECUTED' in shell
apt = run(root / 'usr/bin/apt', '--version')
dpkg = run(root / 'usr/bin/dpkg-query', '--admindir=' + str(root / 'var/lib/dpkg'), '-W',
           '-f=${Package} ${Version}\n', 'bash', 'apt', 'dpkg', 'libc6')
assert 'libc6 2.39' in dpkg and 'bash ' in dpkg and 'apt ' in dpkg
probe = run(ROOT / 'examples/ape/linux-probe/linux/bin/egl-probe')
assert 'PROBE_DRAW=passed' in probe and 'PROBE_GL33_CONTEXT=ok' in probe
result = {'root': str(root), 'distribution': 'Ubuntu Base 24.04.5',
          'stockLoaderAndLibc': '2.39', 'bashExecuted': True, 'aptVersion': apt.strip(),
          'dpkgInstalledPackages': dpkg.splitlines(), 'genericApeGlProbe': 'passed over software GLES',
          'androidProotEndToEnd': 'Requires device verification; the build shell is already under a filesystem translation layer.'}
(BASE / 'userspace-result.json').write_text(json.dumps(result, indent=2) + '\n')
print('LINUX_USERSPACE_TESTS_PASSED', flush=True)
