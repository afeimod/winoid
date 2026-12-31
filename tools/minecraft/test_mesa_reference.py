#!/usr/bin/env python3
"""Verify the supplied Mesa, direct loading, and GLSL drawing over fixture Vulkan.

The fixture is explicitly software Vulkan and never Android GPU validation.
Pass --hardware on a host with accessible KGSL to require production draw tests.
"""
import argparse
import hashlib
import json
import os
from pathlib import Path
import subprocess
from renderer_config import environment, graphics_directory, library_directories
from runtime_config import prepare

ROOT = Path(__file__).resolve().parents[2]
BASE = ROOT / 'build/minecraft'
OUT = ROOT / 'build/linux-arm64'


def main():
    parser = argparse.ArgumentParser(description=__doc__)
    parser.add_argument('--hardware', action='store_true')
    args = parser.parse_args()
    runtime = prepare(BASE)
    mesa = graphics_directory() / 'mesa'
    provenance = json.loads((mesa / 'provenance.json').read_text())
    for name, info in provenance['libraries'].items():
        assert hashlib.sha256((mesa / name).read_bytes()).hexdigest() == info['sha256'], name
    for name in ['lib/libEGL_mesa.so.0', 'lib/libgallium-24.3.4.so', 'lib/libvulkan_freedreno.so', 'lib/dri/kgsl_dri.so']:
        source = ROOT / provenance['libraries'][name]['source']
        assert (mesa / name).read_bytes() == source.read_bytes(), name
    load = OUT / 'mesa-load-probe'
    subprocess.run(['gcc', '-std=c11', '-Wall', '-Wextra', '-Werror', '-O2',
                    str(Path(__file__).with_name('MesaLoadProbe.c')), '-ldl', '-o', str(load)], check=True)
    cache = OUT / 'mesa-reference-cache'
    cache.mkdir(exist_ok=True)
    report = {'verifiedLibraries': len(provenance['libraries']), 'hardware': {}, 'fixture': []}

    def run(mode, program, extra=None, host_driver=False, arguments=()):
        env = environment(mode, BASE / 'stage', cache)
        assert env.get('LIBGL_ALWAYS_SOFTWARE') != '1'
        assert not any(k.startswith('VTEST_') for k in env)
        env.update(PATH='/usr/bin:/bin', HOME=str(OUT))
        env.update(extra or {})
        paths = [*library_directories(mode), runtime / 'lib']
        if host_driver:
            paths.append(Path('/usr/lib/aarch64-linux-gnu'))
        result = subprocess.run([str(runtime / 'lib/ld-linux-aarch64.so.1'), '--inhibit-cache',
            '--library-path', ':'.join(map(str, paths)), str(program), *map(str, arguments)],
            env=env, capture_output=True, text=True, timeout=45)
        print('MODE=' + mode + ' EXIT=' + str(result.returncode), flush=True)
        print(result.stdout + result.stderr, end='', flush=True)
        return result

    result = run('android', load, arguments=['libEGL_mesa.so.0', 'libGLX_mesa.so.0',
        'libgallium-24.3.4.so', 'libvulkan_freedreno.so', mesa / 'lib/dri/kgsl_dri.so', mesa / 'lib/dri/zink_dri.so'])
    assert result.returncode == 0 and result.stdout.count('MESA_LOAD_OK=') == 6
    assert str(mesa / 'lib/libEGL_mesa.so.0') in result.stdout
    for mode in ['android', 'android-compat', 'zink']:
        result = run(mode, mesa / 'egl-probe')
        report['hardware'][mode] = {'exitCode': result.returncode, 'drawPassed': 'PROBE_DRAW=passed' in result.stdout}
        if args.hardware:
            assert result.returncode == 0 and 'PROBE_GLSL330=passed' in result.stdout
            assert not any(name in result.stdout.lower() for name in ['llvmpipe', 'softpipe', 'swiftshader'])
        elif not os.access('/dev/kgsl-3d0', os.R_OK | os.W_OK):
            assert result.returncode == 3 and 'PROBE_EGL_INITIALIZE_ERROR=' in result.stderr
    # Exercise this exact supplied Zink binary without a virtual GL transport.
    # Only this test uses software Vulkan and its host dependency directory.
    for paired in [False, True]:
        fixture = {'VK_ICD_FILENAMES': '/usr/share/vulkan/icd.d/lvp_icd.json',
            'VK_DRIVER_FILES': '/usr/share/vulkan/icd.d/lvp_icd.json', 'LIBGL_ALWAYS_SOFTWARE': '1',
            'NODEVICE_SELECT': '1', 'LD_PRELOAD': str(BASE / 'host-cpu.so')}
        if paired:
            fixture.update(MESA_GL_VERSION_OVERRIDE='3.3', MESA_GLSL_VERSION_OVERRIDE='330')
        result = run('zink', mesa / 'egl-probe', fixture, host_driver=True)
        assert result.returncode == 0 and 'PROBE_GLSL330=passed' in result.stdout and 'PROBE_DRAW=passed' in result.stdout
        assert 'Mesa 24.3.4' in result.stdout and 'PROBE_GL_RENDERER=zink ' in result.stdout
        assert 'virgl' not in result.stdout and 'virpipe' not in result.stdout
        assert str(mesa / 'lib/libgallium-24.3.4.so') in result.stdout
        if paired:
            assert 'PROBE_GL_VERSION=3.3 (Core Profile)' in result.stdout
            assert 'PROBE_GLSL_VERSION=3.30' in result.stdout
        report['fixture'].append({'pairedOverrides': paired, 'glsl330AndReadback': 'passed'})
    report['hardwareRequired'] = args.hardware
    (OUT / 'mesa-reference-result.json').write_text(json.dumps(report, indent=2) + '\n')
    print('MESA_REFERENCE_TESTS_PASSED (fixture Vulkan; hardware only with --hardware)', flush=True)


if __name__ == '__main__':
    main()
