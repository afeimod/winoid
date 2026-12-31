#!/usr/bin/env python3
"""Actual Bionic OSMesa/Zink must reject failed Vulkan setup without a signal.

The Vulkan loader is a fixture; no hardware compatibility is claimed.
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
with tempfile.TemporaryDirectory(prefix='winoid-osmesa-failure-') as directory:
    work = Path(directory)
    (work / 'loader.c').write_text(r'''
#define VK_NO_PROTOTYPES
#include <vulkan/vulkan.h>
#include <stdlib.h>
#include <stdio.h>
#include <string.h>
static VkResult VKAPI_CALL extensions(const char *layer,uint32_t *n,VkExtensionProperties *p) {
    (void)layer;(void)p;*n=0;return VK_SUCCESS;
}
static VkResult VKAPI_CALL layers(uint32_t *n,VkLayerProperties *p) {
    (void)p;*n=0;return VK_SUCCESS;
}
static VkResult VKAPI_CALL create(const VkInstanceCreateInfo *i,const VkAllocationCallbacks *a,VkInstance *out) {
    (void)i;(void)a;(void)out;fputs("FIXTURE_INSTANCE_REJECTED\n",stderr);return VK_ERROR_INCOMPATIBLE_DRIVER;
}
VKAPI_ATTR PFN_vkVoidFunction VKAPI_CALL vkGetInstanceProcAddr(VkInstance i,const char *n) {
    (void)i;
    if(!strcmp(n,"vkEnumerateInstanceExtensionProperties"))return (PFN_vkVoidFunction)extensions;
    if(!strcmp(n,"vkEnumerateInstanceLayerProperties") && !getenv("MISSING_LAYERS"))return (PFN_vkVoidFunction)layers;
    if(!strcmp(n,"vkCreateInstance"))return (PFN_vkVoidFunction)create;
    return NULL;
}
VKAPI_ATTR PFN_vkVoidFunction VKAPI_CALL vkGetDeviceProcAddr(VkDevice d,const char *n) {(void)d;(void)n;return NULL;}
VKAPI_ATTR PFN_vkVoidFunction VKAPI_CALL vk_icdGetInstanceProcAddr(VkInstance i,const char *n) {
    return vkGetInstanceProcAddr(i,n);
}
''')
    (work / 'probe.c').write_text(r'''
#include <dlfcn.h>
#include <stdio.h>
int main(void) {
    void *lib=dlopen("libwinoid_zink.so",RTLD_NOW|RTLD_LOCAL);
    if(!lib){fprintf(stderr,"%s\n",dlerror());return 1;}
    void *(*create)(const int *,void *)=dlsym(lib,"OSMesaCreateContextAttribs");
    const int attribs[]={0x33,0x34,0x36,3,0x37,3,0};
    if(!create || create(attribs,NULL) || create(attribs,NULL))return 2;
    puts("OSMESA_FAILED_SCREEN_REJECTED_WITHOUT_CRASH");return 0;
}
''')
    headers = ROOT / 'build/minecraft-zink/source/mesa-24.3.4/include'
    subprocess.run([*compiler, *link, '-shared', '-fPIC', '-I' + str(headers), str(work / 'loader.c'),
                    '-o', str(work / 'fixture.so')], check=True)
    subprocess.run([*compiler, *link, '-fPIE', '-pie', str(work / 'probe.c'), '-ldl', '-o', str(work / 'probe')], check=True)
    # The direct-ICD path loads hooks before the ICD, but does not invoke them.
    # Namespace-hook behavior is covered separately; keep this fixture explicit.
    (work / 'hooks.c').write_text('void unused_namespace_hook_fixture(void) {}\n')
    subprocess.run([*compiler, *link, '-shared', '-fPIC', str(work / 'hooks.c'),
                    '-o', str(work / 'libadrenotools.so')], check=True)
    clean = {key:value for key,value in os.environ.items()
             if not key.startswith(('LD_', 'WINOID_', 'GALLIUM_', 'MESA_', 'ZINK_'))}
    env = {**clean, 'LD_LIBRARY_PATH': ':'.join(map(str,[native, '/apex/com.android.runtime/lib64/bionic', '/system/lib64'])),
           'GALLIUM_DRIVER':'zink', 'MESA_LOG':'file', 'MESA_GL_VERSION_OVERRIDE':'3.3',
           'MESA_GLSL_VERSION_OVERRIDE':'330', 'WINOID_VULKAN_LIBRARY':str(work / 'fixture.so')}
    cases = [('missing_loader_layers', {'MISSING_LAYERS':'1'}, False),
             ('instance_rejected', {}, True),
             ('wrapper_adapts_missing_layers', {
                 'MISSING_LAYERS':'1', 'WINOID_VULKAN_LIBRARY':str(native / 'libwinoid_vulkan.so'),
                 'WINOID_NATIVE_LIBRARY_DIR':str(work), 'WINOID_CUSTOM_DRIVER_LOADER':'wrapper',
                 'WINOID_CUSTOM_DRIVER_DIR':str(work)+'/', 'WINOID_CUSTOM_DRIVER_NAME':'fixture.so'}, True)]
    for name, extra, create_reached in cases:
        result = subprocess.run(['/system/bin/linker64', str(work / 'probe')],
                                env={**env, **extra},
                                capture_output=True, text=True, timeout=20)
        print(name, result.stdout, result.stderr, flush=True)
        assert result.returncode == 0, result
        assert result.stderr.count('WINOID_GPU_ERROR=zink_screen_unavailable') == 2, result
        assert ('FIXTURE_INSTANCE_REJECTED' in result.stderr) == create_reached, result
        assert 'OSMESA_FAILED_SCREEN_REJECTED_WITHOUT_CRASH' in result.stdout, result
print('BIONIC_OSMESA_FAILURE_TESTS_PASSED (real Zink, fixture Vulkan)')
