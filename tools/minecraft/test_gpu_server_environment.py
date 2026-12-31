#!/usr/bin/env python3
"""Run production startup with driver/context fixtures to inspect its environment.

Checks overrides before Vulkan loading and on both --probe and server paths.
Shader/readback coverage lives in test_gpu_backend.py and test_android_gles.py.
"""
import os
from pathlib import Path
import subprocess
import tempfile

ROOT = Path(__file__).resolve().parents[2]
with tempfile.TemporaryDirectory(prefix='winoid-gpu-environment-') as directory:
    folder = Path(directory)
    fixture = folder / 'fixture.c'
    fixture.write_text(r'''
#include <stdio.h>
#include <stdlib.h>
#include <string.h>
#include <signal.h>
static int matches(const char *key, const char *expected) {
    const char *value=getenv(key);
    return value && !strcmp(value,expected);
}
int winoid_driver_info(int vulkan) {
    if(getenv("CRASH_DRIVER")) raise(SIGSEGV);
    if (!matches("WINOID_REQUIRE_HARDWARE","1")) return -1;
    if (vulkan) {
        if (!matches("MESA_GL_VERSION_OVERRIDE","3.3") ||
            !matches("MESA_GLSL_VERSION_OVERRIDE","330") ||
            !matches("GALLIUM_DRIVER","zink") ||
            !matches("WINOID_GL_LIBRARY","libwinoid_zink.so") ||
            !matches("WINOID_VULKAN_LIBRARY","libwinoid_vulkan.so") ||
            getenv("LIBGL_ALWAYS_SOFTWARE") || getenv("MESA_EXTENSION_OVERRIDE")) return -1;
    } else if (getenv("GALLIUM_DRIVER") || getenv("WINOID_GL_LIBRARY") || getenv("WINOID_VULKAN_LIBRARY") ||
               getenv("MESA_GL_VERSION_OVERRIDE") || getenv("MESA_GLSL_VERSION_OVERRIDE")) return -1;
    puts("FIXTURE_ENVIRONMENT_PASSED_BEFORE_DRIVER_LOAD");
    return 0;
}
int winoid_egl_init(void) { return 0; }
void winoid_egl_cleanup(void) {}
int vtest_main(int argc, char **argv) { (void)argc; (void)argv; return 0; }
''')
    server = folder / 'gpu-server'
    subprocess.run(['cc', '-Wall', '-Wextra', '-Werror',
                    str(ROOT / 'app/src/main/cpp/minecraft/gpu-server.c'), str(fixture),
                    '-o', str(server)], check=True)
    clean = {key: value for key, value in os.environ.items()
             if not key.startswith(('MESA_', 'GALLIUM_', 'WINOID_', 'LIBGL_', 'LD_'))}
    for backend in ['gles', 'zink-system', 'zink-custom']:
        for args in [['--probe'], ['--no-fork', '--no-loop-or-fork']]:
            env = {**clean, 'WINOID_GPU_BACKEND': 'gles' if backend == 'gles' else 'zink'}
            if backend != 'gles':
                # Startup must replace stale versions and remove software/extension forcing.
                env.update(MESA_GL_VERSION_OVERRIDE='4.6', MESA_GLSL_VERSION_OVERRIDE='460',
                           LIBGL_ALWAYS_SOFTWARE='1', MESA_EXTENSION_OVERRIDE='-GL_ARB_texture_float')
            if backend == 'zink-custom':
                env.update(WINOID_CUSTOM_DRIVER_DIR='/fixture/', WINOID_CUSTOM_DRIVER_NAME='vulkan.custom.so')
            result = subprocess.run([str(server), *args], env=env, capture_output=True, text=True, timeout=10)
            assert result.returncode == 0, result
            assert 'FIXTURE_ENVIRONMENT_PASSED_BEFORE_DRIVER_LOAD' in result.stdout, result
            if backend != 'gles':
                assert 'WINOID_GPU_MESA_GL_VERSION_OVERRIDE=3.3' in result.stderr, result
                assert 'WINOID_GPU_MESA_GLSL_VERSION_OVERRIDE=330' in result.stderr, result
            print('PASSED', backend, *args)
    result = subprocess.run([str(server), '--probe'],
        env={**clean, 'WINOID_GPU_BACKEND':'zink', 'CRASH_DRIVER':'1'},
        capture_output=True, text=True, timeout=10)
    assert result.returncode in (-11,139), result
    assert 'WINOID_GPU_ERROR=native_signal' in result.stderr, result
    assert 'WINOID_GPU_CRASH_PC=' in result.stderr, result
    assert 'WINOID_GPU_CRASH_MAP=' in result.stderr, result
    print('PASSED native crash instruction/mapping and original signal exit')
print('GPU_SERVER_ENVIRONMENT_TESTS_PASSED (driver/context fixtures)')
