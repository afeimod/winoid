#!/usr/bin/env python3
"""Check the shared GLES shader/readback probe and software-driver rejection.

Uses the existing host-test build. This exercises the actual backend code over
software GLES; passing it does not establish Android hardware compatibility.
"""
import os
import subprocess
from pathlib import Path

ROOT = Path(__file__).resolve().parents[2]
BASE = ROOT / 'build/minecraft'
BUILD = ROOT / 'build/minecraft-gpu/host-test'
subprocess.run(['ninja', '-C', str(BUILD), '-j3'], check=True)
probe = BASE / 'gpu-backend-probe'
subprocess.run(['gcc', '-std=c11', '-Wall', '-Wextra', '-Werror', '-O2',
                str(Path(__file__).with_name('GpuBackendProbe.c')), '-ldl', '-o', str(probe)], check=True)
env = {**os.environ, 'LD_LIBRARY_PATH': str(BASE / 'gpu-host-prefix/lib') + ':' + str(BUILD / 'src'),
       'LD_PRELOAD': str(BASE / 'host-cpu.so'), 'EGL_PLATFORM': 'surfaceless',
       'GALLIUM_DRIVER': 'llvmpipe', 'LIBGL_ALWAYS_SOFTWARE': '1', 'LP_NUM_THREADS': '4'}
env.pop('WINOID_REQUIRE_HARDWARE', None)
for require_hardware, version in ((False, None), (True, None), (False, '3.1')):
    run_env = {**env, **({'WINOID_REQUIRE_HARDWARE': '1'} if require_hardware else {})}
    if version:run_env['MESA_GLES_VERSION_OVERRIDE']=version
    result = subprocess.run([str(probe), str(BUILD / 'vtest/libvirgl_test_server.so')],
                            env=run_env, capture_output=True, text=True, timeout=30)
    output = result.stdout + result.stderr
    print('REQUIRE_HARDWARE=', require_hardware, 'EXIT=', result.returncode, flush=True)
    print(output, end='', flush=True)
    assert result.returncode == (1 if require_hardware else 0), output
    assert 'llvmpipe' in output, output
    if require_hardware:
        assert 'WINOID_GPU_ERROR=hardware_renderer_required' in output
        assert 'WINOID_GPU_STAGE=draw_readback_passed' not in output
    else:
        assert 'WINOID_GPU_STAGE=draw_readback_passed' in output
        assert 'WINOID_GPU_GLSL=' in output and 'WINOID_GPU_EXTENSION=' in output
        if version:
            assert 'WINOID_GPU_CONTEXT_REJECTED=3.2 backend=gles' in output
            assert 'WINOID_GPU_GLES_CONTEXT=3.1' in output
            assert 'WINOID_GPU_ERROR=' not in output
print('GPU_BACKEND_TESTS_PASSED')
