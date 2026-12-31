#!/usr/bin/env python3
"""Exercise the packaged Bionic GPU executable's crash log, without a GPU.

Requires the build toolchain and an accessible Android linker/runtime. A tiny
fixture Vulkan loader faults inside vkCreateInstance; no vendor driver is used.
"""
import ast
import configparser
import os
from pathlib import Path
import subprocess
import tempfile

ROOT = Path(__file__).resolve().parents[2]
native = ROOT / 'app/build/minecraft-native/arm64-v8a'
machine = configparser.ConfigParser()
machine.read(ROOT / 'build/minecraft-gpu/android.ini')
compiler = ast.literal_eval(machine['binaries']['c'])
link = ast.literal_eval(machine['built-in options']['c_link_args'])
with tempfile.TemporaryDirectory(prefix='winoid-bionic-crash-') as directory:
    work = Path(directory)
    source = work / 'fault.c'
    source.write_text(r'''
#define VK_NO_PROTOTYPES
#include <vulkan/vulkan.h>
#include <string.h>
static VkResult fault(const VkInstanceCreateInfo *i, const VkAllocationCallbacks *a, VkInstance *out) {
    (void)i;(void)a;(void)out;
    volatile int *invalid=(volatile int *)0;*invalid=1;
    return VK_ERROR_INITIALIZATION_FAILED;
}
VKAPI_ATTR PFN_vkVoidFunction VKAPI_CALL vkGetInstanceProcAddr(VkInstance i,const char *name) {
    (void)i;return !strcmp(name,"vkCreateInstance")?(PFN_vkVoidFunction)fault:NULL;
}
VKAPI_ATTR PFN_vkVoidFunction VKAPI_CALL vkGetDeviceProcAddr(VkDevice d,const char *name) {
    (void)d;(void)name;return NULL;
}
''')
    subprocess.run([*compiler, *link, '-O0', '-shared', '-fPIC',
                    '-Wl,-soname,libvulkan.so',
                    '-I' + str(ROOT / 'build/minecraft-zink/source/mesa-24.3.4/include'),
                    str(source), '-o', str(work / 'libvulkan.so')], check=True)
    paths = [work, native, '/apex/com.android.runtime/lib64/bionic', '/system/lib64']
    env = {key:value for key,value in os.environ.items() if not key.startswith(('WINOID_', 'LD_'))}
    env.update(LD_LIBRARY_PATH=':'.join(map(str,paths)), WINOID_GPU_BACKEND='zink')
    result = subprocess.run(['/system/bin/linker64', str(native / 'libwinoid_linux_gpu.so'), '--probe'],
                            env=env, capture_output=True, text=True, timeout=15)
    print(result.stdout + result.stderr, end='')
    assert result.returncode in (-11,139), result
    for marker in ['WINOID_GPU_VULKAN_SOURCE=android-system', 'WINOID_GPU_VULKAN_STAGE=create_instance',
                   'WINOID_GPU_ERROR=native_signal', 'WINOID_GPU_CRASH_SIGNAL=0x000000000000000b',
                   'WINOID_GPU_CRASH_PC=', 'WINOID_GPU_CRASH_MAP=', 'libvulkan.so']:
        assert marker in result.stderr, marker
    assert 'WINOID_GPU_CRASH_PC=0x0000000000000000' not in result.stderr, result
print('BIONIC_CRASH_TEST_PASSED (faulting fixture; no vendor GPU coverage)')
