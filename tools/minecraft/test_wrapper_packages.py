#!/usr/bin/env python3
"""Load user-supplied real wrapper ICDs with production Bionic dispatch.

No Vulkan instance or device is created. libandroid is an unused platform fixture
because the standalone build environment lacks Android's full linkerconfig.
libnativewindow, Bionic, and the packaged wrapper dependencies are real libraries.
"""
import ast
import configparser
import hashlib
import io
import json
import os
from pathlib import Path
import subprocess
import tarfile
import tempfile
import zipfile

ROOT = Path(__file__).resolve().parents[2]
INPUTS = ['wrapper.tzst', 'wrapper-v2.tzst', 'wrapper-original.tzst', 'libvulkan_wrapper.tzst']
native = ROOT / 'app/build/minecraft-native/arm64-v8a'
machine = configparser.ConfigParser()
machine.read(ROOT / 'build/minecraft-gpu/android.ini')
compiler = ast.literal_eval(machine['binaries']['c'])
link = ast.literal_eval(machine['built-in options']['c_link_args'])
headers = ROOT / 'build/minecraft-zink/source/mesa-24.3.4/include'
with tempfile.TemporaryDirectory(prefix='winoid-real-wrapper-') as directory:
    work = Path(directory)
    support = work / 'support'
    support.mkdir()
    with zipfile.ZipFile(ROOT / 'app/build/wrapper-assets/gpu-wrapper/libraries.zip') as archive:
        archive.extractall(support)
    manifest = json.loads((ROOT / 'app/build/wrapper-assets/gpu-wrapper/libraries.json').read_text())
    for name, digest in manifest.items():
        assert hashlib.sha256((support / name).read_bytes()).hexdigest() == digest, name
    (work / 'android.c').write_text('void unused_android_fixture(void) {}\n')
    subprocess.run([*compiler, *link, '-shared', '-fPIC', '-Wl,-soname,libandroid.so',
                    str(work / 'android.c'), '-o', str(work / 'libandroid.so')], check=True)
    (work / 'probe.c').write_text(r'''
#define VK_NO_PROTOTYPES
#include <vulkan/vulkan.h>
#include <dlfcn.h>
#include <stdio.h>
#include <stdlib.h>
int main(void) {
    void *lib=dlopen("libwinoid_vulkan.so",RTLD_NOW|RTLD_LOCAL);
    if(!lib) { fprintf(stderr,"DISPATCH_LOAD_FAILED=%s\n",dlerror());return 1; }
    PFN_vkGetInstanceProcAddr get=dlsym(lib,"vkGetInstanceProcAddr");
    if(!get || !get(VK_NULL_HANDLE,"vkCreateInstance") ||
        !get(VK_NULL_HANDLE,"vkEnumerateInstanceExtensionProperties"))return 2;
    PFN_vkEnumerateInstanceLayerProperties layers=(PFN_vkEnumerateInstanceLayerProperties)
        get(VK_NULL_HANDLE,"vkEnumerateInstanceLayerProperties");
    uint32_t count=123; VkLayerProperties layer;
    if(!layers || layers(&count,NULL)!=VK_SUCCESS || count)return 3;
    count=1;
    if(layers(&count,&layer)!=VK_SUCCESS || count)return 4;
    /* All supplied ICDs omit this loader-level function. Check the real
     * missing entry, so a fixture cannot hide the original Zink failure. */
    char path[4096];snprintf(path,sizeof(path),"%s%s",getenv("WINOID_CUSTOM_DRIVER_DIR"),getenv("WINOID_CUSTOM_DRIVER_NAME"));
    void *raw=dlopen(path,RTLD_NOW|RTLD_LOCAL);
    PFN_vkGetInstanceProcAddr icd=dlsym(raw,"vk_icdGetInstanceProcAddr");
    if(!icd || icd(VK_NULL_HANDLE,"vkEnumerateInstanceLayerProperties"))return 5;
    puts("REAL_WRAPPER_LOADER_LAYERS_PASSED");
    puts("REAL_WRAPPER_GLOBAL_DISPATCH_PASSED");return 0;
}
''')
    subprocess.run([*compiler, *link, '-I' + str(headers), '-fPIE', '-pie', str(work / 'probe.c'),
                    '-ldl', '-o', str(work / 'probe')], check=True)
    clean = {key: value for key, value in os.environ.items()
             if not key.startswith(('LD_', 'WINOID_', 'ADRENOTOOLS_', 'WRAPPER_'))}
    results = []
    for name in INPUTS:
        source = ROOT / name
        data = subprocess.check_output(['zstd', '-dc', str(source)])
        package = work / source.stem
        package.mkdir()
        with tarfile.open(fileobj=io.BytesIO(data)) as archive:
            archive.extractall(package, filter='data')
        wrappers = list(package.rglob('libvulkan_wrapper.so'))
        assert len(wrappers) == 1
        wrapper = wrappers[0]
        env = {**clean,
               'LD_LIBRARY_PATH': ':'.join(map(str, [work, native, support, wrapper.parent,
                   '/apex/com.android.runtime/lib64/bionic', '/system/lib64', '/apex/com.android.i18n/lib64'])),
               'WINOID_NATIVE_LIBRARY_DIR': str(native), 'WINOID_CUSTOM_DRIVER_LOADER': 'wrapper',
               'WINOID_CUSTOM_DRIVER_DIR': str(wrapper.parent) + '/', 'WINOID_CUSTOM_DRIVER_NAME': wrapper.name,
               'ADRENOTOOLS_HOOKS_PATH': str(native) + '/'}
        result = subprocess.run(['/system/bin/linker64', str(work / 'probe')], env=env,
                                capture_output=True, text=True, timeout=15)
        print(name, result.stdout, result.stderr, flush=True)
        assert result.returncode == 0, result
        assert 'REAL_WRAPPER_GLOBAL_DISPATCH_PASSED' in result.stdout, result
        assert 'REAL_WRAPPER_LOADER_LAYERS_PASSED' in result.stdout, result
        assert 'WINOID_GPU_VULKAN_SOURCE=wrapper-system' in result.stderr, result
        assert 'WINOID_GPU_VULKAN_SOURCE=android-system' not in result.stderr, result
        results.append(dict(archive=name, sha256=hashlib.sha256(wrapper.read_bytes()).hexdigest(),
                            bionicLoad=True, globalIcdDispatch=True, loaderLayerEnumeration=True, deviceCreated=False))
    report = dict(results=results, limitations=['No Vulkan device, drawing, WSI, Minecraft or GPU performance tested.',
                  'libandroid is an unused platform fixture; real Android linker namespace still needs device validation.'])
    (ROOT / 'build/0727-wrapper-results.json').write_text(json.dumps(report, indent=2) + '\n')
print('REAL_WRAPPER_PACKAGES_PASSED (Bionic load and global ICD dispatch only)')
