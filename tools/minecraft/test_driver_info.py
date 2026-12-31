#!/usr/bin/env python3
"""Exercise Vulkan diagnostic success/error paths with a fixture loader, not a GPU."""
import os
import json
from pathlib import Path
import subprocess
import tempfile

ROOT = Path(__file__).resolve().parents[2]
version = json.loads((ROOT / 'third_party/minecraft-gpu/zink-source.json').read_text())['version']
headers = ROOT / 'build/minecraft-zink/source' / ('mesa-' + version) / 'include'
assert (headers / 'vulkan/vulkan.h').is_file(), 'Run build_gpu.py first to prepare pinned Vulkan headers.'
include = ['-I' + str(headers)]
with tempfile.TemporaryDirectory(prefix='winoid-driver-test-') as directory:
    work = Path(directory)
    (work / 'loader.c').write_text(r'''
#include <vulkan/vulkan.h>
#include <stdlib.h>
#include <string.h>
VKAPI_ATTR VkResult VKAPI_CALL vkCreateInstance(const VkInstanceCreateInfo *i, const VkAllocationCallbacks *a, VkInstance *out) {
    (void)i; (void)a;
    if (getenv("FAIL_INSTANCE")) return VK_ERROR_INCOMPATIBLE_DRIVER;
    *out=(VkInstance)1; return VK_SUCCESS;
}
VKAPI_ATTR void VKAPI_CALL vkDestroyInstance(VkInstance i, const VkAllocationCallbacks *a) {(void)i;(void)a;}
VKAPI_ATTR VkResult VKAPI_CALL vkEnumeratePhysicalDevices(VkInstance i, uint32_t *n, VkPhysicalDevice *d) {
    (void)i;
    if (getenv("FAIL_ENUMERATE")) return VK_ERROR_INITIALIZATION_FAILED;
    *n=getenv("NO_DEVICES")?0:1; if(d && *n)d[0]=(VkPhysicalDevice)1;return VK_SUCCESS;
}
VKAPI_ATTR void VKAPI_CALL vkGetPhysicalDeviceProperties(VkPhysicalDevice d, VkPhysicalDeviceProperties *p) {
    (void)d;memset(p,0,sizeof(*p));strcpy(p->deviceName,"fixture system driver");
    p->apiVersion=VK_MAKE_VERSION(1,2,3);p->vendorID=0x5143;p->deviceType=VK_PHYSICAL_DEVICE_TYPE_INTEGRATED_GPU;
}
VKAPI_ATTR void VKAPI_CALL vkGetPhysicalDeviceFeatures(VkPhysicalDevice d, VkPhysicalDeviceFeatures *f) {
    (void)d;memset(f,0,sizeof(*f));f->geometryShader=VK_TRUE;
}
VKAPI_ATTR PFN_vkVoidFunction VKAPI_CALL vkGetDeviceProcAddr(VkDevice d,const char *n) {(void)d;(void)n;return NULL;}
VKAPI_ATTR VkResult VKAPI_CALL vkEnumerateInstanceLayerProperties(uint32_t *n,VkLayerProperties *p) {
    (void)p;*n=1;return VK_SUCCESS;
}
VKAPI_ATTR PFN_vkVoidFunction VKAPI_CALL vkGetInstanceProcAddr(VkInstance i,const char *n) {
    (void)i;
#define RETURN(name) if(!strcmp(n,#name))return (PFN_vkVoidFunction)name
    RETURN(vkCreateInstance);RETURN(vkDestroyInstance);RETURN(vkEnumeratePhysicalDevices);
    RETURN(vkGetPhysicalDeviceProperties);RETURN(vkGetPhysicalDeviceFeatures);
    RETURN(vkEnumerateInstanceLayerProperties);return NULL;
}
''')
    (work / 'probe.c').write_text('extern int winoid_driver_info(int);int main(void){return winoid_driver_info(1)==0?0:1;}')
    subprocess.run(['cc', *include, '-shared', '-fPIC', '-Wall', '-Wextra', '-Werror', str(work / 'loader.c'),
                    '-o', str(work / 'libvulkan.so')], check=True)
    subprocess.run(['cc', *include, '-Wall', '-Wextra', '-Werror', str(work / 'probe.c'),
                    str(ROOT / 'app/src/main/cpp/minecraft/driver-info.c'), '-ldl', '-o', str(work / 'probe')], check=True)
    cases = [({}, 0, 'WINOID_GPU_VULKAN_DEVICE=0 name=fixture system driver'),
             ({'FAIL_INSTANCE': '1'}, 1, 'WINOID_GPU_ERROR=vulkan_create_instance:-9'),
             ({'FAIL_ENUMERATE': '1'}, 1, 'WINOID_GPU_ERROR=vulkan_enumerate_devices:-3'),
             ({'NO_DEVICES': '1'}, 1, 'WINOID_GPU_ERROR=vulkan_enumerate_devices:0 count=0')]
    for extra, code, marker in cases:
        result = subprocess.run([str(work / 'probe')], env={**os.environ, 'LD_LIBRARY_PATH': str(work), **extra},
                                capture_output=True, text=True, timeout=10)
        assert result.returncode == code and marker in result.stderr, result
        print('PASSED', next(iter(extra), 'device enumeration'))
    # Execute the production dispatch wrapper. Only namespace injection is a
    # fixture here; Android linkernsbypass still needs a physical-device run.
    import shutil
    adreno = next((ROOT / 'build/minecraft-adrenotools/adrenotools').iterdir())
    (work / 'adrenotools-fixture.c').write_text(r'''
#include <adrenotools/driver.h>
#include <dlfcn.h>
#include <stdio.h>
#include <stdlib.h>
#include <unistd.h>
__attribute__((constructor)) static void loaded(void) {
    fprintf(stderr,"ADRENOTOOLS_FIXTURE_CONSTRUCTOR\n");
    if(getenv("ABORT_ADRENO_LOAD"))_exit(77);
}
void *adrenotools_open_libvulkan(int mode,int features,const char *tmp,const char *hooks,
    const char *dir,const char *name,const char *redirect,void **mapping) {
    (void)tmp;(void)hooks;(void)redirect;(void)mapping;
    fprintf(stderr,"ADRENOTOOLS_FIXTURE_OPEN=%d\n",features);
    if(getenv("FAIL_CUSTOM"))return NULL;
    char path[4096];snprintf(path,sizeof(path),"%s%s",dir,name);return dlopen(path,mode);
}
''')
    subprocess.run(['cc', '-I' + str(adreno / 'include'), '-shared', '-fPIC', '-Wall', '-Wextra', '-Werror',
                    str(work / 'adrenotools-fixture.c'), '-ldl', '-o', str(work / 'libadrenotools.so')], check=True)
    subprocess.run(['cc', *include, '-I' + str(adreno / 'include'), '-shared', '-fPIC', '-Wall', '-Wextra', '-Werror',
                    str(ROOT / 'app/src/main/cpp/minecraft/vulkan-loader.c'),
                    '-ldl', '-lpthread', '-o', str(work / 'libwinoid_vulkan.so')], check=True)
    dynamic=subprocess.check_output(['readelf','-d',str(work/'libwinoid_vulkan.so')],text=True)
    assert not any('(NEEDED)' in line and 'libadrenotools' in line for line in dynamic.splitlines()), dynamic
    shutil.copyfile(work / 'libvulkan.so', work / 'vulkan.custom.so')
    dispatch_env = {**os.environ, 'LD_LIBRARY_PATH': str(work), 'WINOID_VULKAN_LIBRARY': 'libwinoid_vulkan.so',
                    'WINOID_NATIVE_LIBRARY_DIR': str(work)}
    custom = {'WINOID_CUSTOM_DRIVER_DIR': str(work) + '/', 'WINOID_CUSTOM_DRIVER_NAME': 'vulkan.custom.so'}
    cases = [({}, 0, 'WINOID_GPU_VULKAN_SOURCE=android-system'),
             ({'ABORT_ADRENO_LOAD': '1'}, 0, 'WINOID_GPU_VULKAN_SOURCE=android-system'),
             (custom, 0, 'WINOID_GPU_CUSTOM_DRIVER_MAPPED=1'),
             ({**custom, 'FAIL_CUSTOM': '1'}, 1, 'WINOID_GPU_ERROR=adrenotools_custom_driver_load'),
             ({'WINOID_CUSTOM_DRIVER_NAME': 'vulkan.custom.so'}, 1, 'WINOID_GPU_ERROR=custom_driver_incomplete_selection')]
    for extra, code, marker in cases:
        result = subprocess.run([str(work / 'probe')], env={**dispatch_env, **extra}, capture_output=True, text=True, timeout=10)
        assert result.returncode == code and marker in result.stderr, result
        if 'WINOID_CUSTOM_DRIVER_NAME' in extra:
            assert 'WINOID_GPU_VULKAN_SOURCE=android-system' not in result.stderr, result
        else:
            assert 'ADRENOTOOLS_FIXTURE_OPEN' not in result.stderr and 'ADRENOTOOLS_FIXTURE_CONSTRUCTOR' not in result.stderr, result
        print('PASSED dispatch', marker)
    icd_source = '#define VK_NO_PROTOTYPES\n' + (work / 'loader.c').read_text().replace(
        'VKAPI_ATTR PFN_vkVoidFunction VKAPI_CALL vkGetDeviceProcAddr(',
        'static PFN_vkVoidFunction VKAPI_CALL vkGetDeviceProcAddr(').replace(
        'VKAPI_ATTR PFN_vkVoidFunction VKAPI_CALL vkGetInstanceProcAddr(',
        'static PFN_vkVoidFunction VKAPI_CALL vkGetInstanceProcAddr(').replace(
        '(void)d;(void)n;return NULL;',
        '(void)d;return !strcmp(n,"fixture")?(PFN_vkVoidFunction)vkCreateInstance:NULL;')
    icd_source = icd_source.replace('RETURN(vkEnumerateInstanceLayerProperties);','')
    (work / 'icd.c').write_text(icd_source + r'''
VKAPI_ATTR VkResult VKAPI_CALL vk_icdNegotiateLoaderICDInterfaceVersion(uint32_t *version) {
    if(getenv("FAIL_NEGOTIATE"))return VK_ERROR_INCOMPATIBLE_DRIVER;
    if(*version>5)*version=5;return VK_SUCCESS;
}
VKAPI_ATTR PFN_vkVoidFunction VKAPI_CALL vk_icdGetInstanceProcAddr(VkInstance instance,const char *name) {
    if(!strcmp(name,"vkGetDeviceProcAddr"))return instance?(PFN_vkVoidFunction)vkGetDeviceProcAddr:NULL;
    return vkGetInstanceProcAddr(instance,name);
}
''')
    subprocess.run(['cc', *include, '-shared', '-fPIC', '-Wall', '-Wextra', '-Werror',
                    '-Wno-misleading-indentation', str(work / 'icd.c'), '-o', str(work / 'libvulkan_wrapper.so')], check=True)
    icd = {'WINOID_CUSTOM_DRIVER_DIR': str(work) + '/', 'WINOID_CUSTOM_DRIVER_NAME': 'libvulkan_wrapper.so',
           'WINOID_CUSTOM_DRIVER_LOADER': 'wrapper'}
    cases = [(icd, 0, 'WINOID_GPU_VULKAN_SOURCE=wrapper-system'),
             ({**icd, 'FAIL_NEGOTIATE': '1'}, 1, 'WINOID_GPU_ERROR=wrapper_icd_negotiation'),
             ({**icd, 'WINOID_CUSTOM_DRIVER_NAME': 'absent.so'}, 1, 'WINOID_GPU_ERROR=wrapper_load'),
             ({**icd, 'WINOID_CUSTOM_DRIVER_LOADER': 'bogus'}, 1, 'WINOID_GPU_ERROR=custom_driver_loader_invalid'),
             ({'WINOID_CUSTOM_DRIVER_LOADER': 'wrapper'}, 1, 'WINOID_GPU_ERROR=wrapper_selection_missing')]
    for extra, code, marker in cases:
        result = subprocess.run([str(work / 'probe')], env={**dispatch_env, **extra}, capture_output=True, text=True, timeout=10)
        assert result.returncode == code and marker in result.stderr, result
        assert 'ADRENOTOOLS_FIXTURE_OPEN' not in result.stderr, result
        assert 'WINOID_GPU_VULKAN_SOURCE=android-system' not in result.stderr, result
        if code == 0:
            assert 'WINOID_GPU_CUSTOM_DRIVER_MAPPED=1' in result.stderr, result
        print('PASSED ICD dispatch', marker)
    # The ICD only offers GDPA through a real instance. Exercise the exported
    # device proxy after instance dispatch, rather than accepting a NULL stub.
    (work / 'device.c').write_text(r'''
#define VK_NO_PROTOTYPES
#include <vulkan/vulkan.h>
#include <dlfcn.h>
#include <string.h>
int main(void) {
    void *lib=dlopen("libwinoid_vulkan.so",RTLD_NOW|RTLD_LOCAL);
    PFN_vkGetInstanceProcAddr get=dlsym(lib,"vkGetInstanceProcAddr");
    PFN_vkGetDeviceProcAddr device=dlsym(lib,"vkGetDeviceProcAddr");
    if(!get || !device || get(VK_NULL_HANDLE,"vkGetDeviceProcAddr"))return 1;
    if(!get((VkInstance)1,"vkDestroyInstance"))return 2;
    return device((VkDevice)1,"fixture")==NULL;
}
''')
    subprocess.run(['cc', *include, '-Wall', '-Wextra', '-Werror', str(work / 'device.c'), '-ldl',
                    '-o', str(work / 'device')], check=True)
    result = subprocess.run([str(work / 'device')], env={**dispatch_env, **icd}, capture_output=True, text=True, timeout=10)
    assert result.returncode == 0, result
    print('PASSED instance-only ICD device dispatch')
    (work / 'layers.c').write_text(r'''
#define VK_NO_PROTOTYPES
#include <vulkan/vulkan.h>
#include <dlfcn.h>
#include <stdlib.h>
int main(void) {
    void *lib=dlopen("libwinoid_vulkan.so",RTLD_NOW|RTLD_LOCAL);
    PFN_vkGetInstanceProcAddr get=dlsym(lib,"vkGetInstanceProcAddr");
    PFN_vkEnumerateInstanceLayerProperties layers=(PFN_vkEnumerateInstanceLayerProperties)
        get(VK_NULL_HANDLE,"vkEnumerateInstanceLayerProperties");
    uint32_t expected=getenv("EXPECT_NO_LAYERS")?0:1,count=99;
    VkLayerProperties properties;
    if(!layers || layers(&count,NULL)!=VK_SUCCESS || count!=expected)return 1;
    count=1;
    if(layers(&count,&properties)!=VK_SUCCESS || count!=expected)return 2;
    return 0;
}
''')
    subprocess.run(['cc', *include, '-Wall', '-Wextra', '-Werror', str(work / 'layers.c'), '-ldl',
                    '-o', str(work / 'layers')], check=True)
    for extra in [{}, custom, {**icd, 'EXPECT_NO_LAYERS':'1'}]:
        result = subprocess.run([str(work / 'layers')], env={**dispatch_env, **extra}, capture_output=True, text=True, timeout=10)
        assert result.returncode == 0, result
        print('PASSED layer enumeration', extra.get('WINOID_CUSTOM_DRIVER_LOADER', 'loader'))
print('DRIVER_INFO_TESTS_PASSED (fixture loader only)')
