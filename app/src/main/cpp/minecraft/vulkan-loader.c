/* Bionic-only Vulkan dispatch for Zink and diagnostics. No ABI mixing. */
#define VK_NO_PROTOTYPES
#include <vulkan/vulkan.h>
#include <adrenotools/driver.h>
#include <dlfcn.h>
#include <pthread.h>
#include <stdio.h>
#include <stdlib.h>
#include <stdatomic.h>
#include <string.h>
static pthread_once_t once=PTHREAD_ONCE_INIT;
static void *driver;
static int wrapper_icd;
static PFN_vkGetInstanceProcAddr instance_proc;
static _Atomic(PFN_vkGetDeviceProcAddr) device_proc;
/* An ICD does not enumerate loader layers. This direct-ICD path enables none.
 * Zink still needs the loader entry point, including the fill-list query. */
static VkResult VKAPI_CALL enumerate_no_layers(uint32_t *count, VkLayerProperties *properties) {
    (void)properties;
    if(!count) return VK_ERROR_INITIALIZATION_FAILED;
    *count=0;
    return VK_SUCCESS;
}
static void initialize(void) {
    const char *directory=getenv("WINOID_CUSTOM_DRIVER_DIR");
    const char *name=getenv("WINOID_CUSTOM_DRIVER_NAME");
    const char *loader=getenv("WINOID_CUSTOM_DRIVER_LOADER");
    const int wrapper=loader && !strcmp(loader,"wrapper");
    if(loader && strcmp(loader,"wrapper") && strcmp(loader,"adrenotools")) {
        fprintf(stderr,"WINOID_GPU_ERROR=custom_driver_loader_invalid\n"); return;
    }
    if(wrapper && (!directory || !name)) {
        fprintf(stderr,"WINOID_GPU_ERROR=wrapper_selection_missing\n"); return;
    }
    if ((directory != NULL) != (name != NULL)) {
        fprintf(stderr,"WINOID_GPU_ERROR=custom_driver_incomplete_selection\n"); return;
    }
    if(directory && name) {
        if (!*directory || !*name || !getenv("WINOID_NATIVE_LIBRARY_DIR")) {
            fprintf(stderr,"WINOID_GPU_ERROR=custom_driver_invalid_selection\n"); return;
        }
        /* liblinkernsbypass has a constructor that inspects Android's private
         * linker. Never execute it for the public system Vulkan path. */
        fprintf(stderr,"WINOID_GPU_VULKAN_STAGE=load_adrenotools\n");
        char hooks[4096];
        if(snprintf(hooks,sizeof(hooks),"%s/libadrenotools.so",getenv("WINOID_NATIVE_LIBRARY_DIR")) >= (int)sizeof(hooks)) {
            fprintf(stderr,"WINOID_GPU_ERROR=custom_driver_path_too_long\n"); return;
        }
        /* Wrapper archives can contain old hooks. Always load our patched SONAME first. */
        void *adreno=dlopen(hooks,RTLD_NOW|RTLD_LOCAL);
        if(!adreno) { fprintf(stderr,"WINOID_GPU_ERROR=adrenotools_load %s\n",dlerror()); return; }
        if(wrapper) {
            char path[4096];
            if(snprintf(path,sizeof(path),"%s%s",directory,name) >= (int)sizeof(path)) {
                fprintf(stderr,"WINOID_GPU_ERROR=custom_driver_path_too_long\n"); return;
            }
            fprintf(stderr,"WINOID_GPU_VULKAN_STAGE=load_wrapper_icd\n");
            driver=dlopen(path,RTLD_NOW|RTLD_LOCAL);
            fprintf(stderr,"WINOID_GPU_CUSTOM_DRIVER=%s\n",path);
            if(!driver) { fprintf(stderr,"WINOID_GPU_ERROR=wrapper_load %s\n",dlerror()); return; }
            typedef VkResult (*negotiate_fn)(uint32_t *);
            negotiate_fn negotiate=(negotiate_fn)dlsym(driver,"vk_icdNegotiateLoaderICDInterfaceVersion");
            uint32_t version=5;
            if(negotiate && (negotiate(&version)!=VK_SUCCESS || version>5)) {
                fprintf(stderr,"WINOID_GPU_ERROR=wrapper_icd_negotiation\n"); return;
            }
            fprintf(stderr,"WINOID_GPU_WRAPPER_ICD_INTERFACE=%u\n",negotiate?version:0);
            instance_proc=(PFN_vkGetInstanceProcAddr)dlsym(driver,"vk_icdGetInstanceProcAddr");
            if(!instance_proc) { fprintf(stderr,"WINOID_GPU_ERROR=wrapper_icd_entry_missing\n"); return; }
            wrapper_icd=1;
            /* ICDs need not export vkGetDeviceProcAddr or accept a NULL instance
             * for it. Capture device dispatch through a real instance below. */
            fprintf(stderr,"WINOID_GPU_VULKAN_SOURCE=wrapper-system\n");
            return;
        }
        __typeof__(&adrenotools_open_libvulkan) open_custom=dlsym(adreno,"adrenotools_open_libvulkan");
        if(!open_custom) { fprintf(stderr,"WINOID_GPU_ERROR=adrenotools_symbol %s\n",dlerror()); return; }
        fprintf(stderr,"WINOID_GPU_VULKAN_STAGE=open_custom_driver\n");
        driver=open_custom(RTLD_NOW|RTLD_LOCAL,ADRENOTOOLS_DRIVER_CUSTOM,
            getenv("TMPDIR"),getenv("WINOID_NATIVE_LIBRARY_DIR"),directory,name,NULL,NULL);
        fprintf(stderr,"WINOID_GPU_CUSTOM_DRIVER=%s%s\n",directory,name);
        if(!driver) { fprintf(stderr,"WINOID_GPU_ERROR=adrenotools_custom_driver_load\n"); return; }
        fprintf(stderr,"WINOID_GPU_VULKAN_SOURCE=adrenotools\n");
    } else {
        fprintf(stderr,"WINOID_GPU_VULKAN_STAGE=load_system_vulkan\n");
        driver=dlopen("libvulkan.so",RTLD_NOW|RTLD_LOCAL);
        fprintf(stderr,"WINOID_GPU_VULKAN_SOURCE=android-system\n");
    }
    if(!driver) { fprintf(stderr,"WINOID_GPU_ERROR=system_vulkan_loader %s\n",dlerror()); return; }
    instance_proc=(PFN_vkGetInstanceProcAddr)dlsym(driver,"vkGetInstanceProcAddr");
    atomic_store(&device_proc,(PFN_vkGetDeviceProcAddr)dlsym(driver,"vkGetDeviceProcAddr"));
    if (!instance_proc || !atomic_load(&device_proc)) {
        fprintf(stderr,"WINOID_GPU_ERROR=vulkan_dispatch_symbols\n");
        instance_proc=NULL; atomic_store(&device_proc,NULL);
    }
}
VKAPI_ATTR PFN_vkVoidFunction VKAPI_CALL vkGetInstanceProcAddr(VkInstance instance,const char *name) {
    pthread_once(&once,initialize);
    if(!instance_proc || !name) return NULL;
    if(wrapper_icd && !strcmp(name,"vkEnumerateInstanceLayerProperties"))
        return (PFN_vkVoidFunction)enumerate_no_layers;
    /* Zink looks GDPA up with dlsym and never has to request it by name
     * through GIPA. Bind it on the first real instance lookup. */
    if(instance && !atomic_load(&device_proc))
        atomic_store(&device_proc,(PFN_vkGetDeviceProcAddr)instance_proc(instance,"vkGetDeviceProcAddr"));
    PFN_vkVoidFunction result=instance_proc(instance,name);
    if(instance && result && !strcmp(name,"vkGetDeviceProcAddr"))
        atomic_store(&device_proc,(PFN_vkGetDeviceProcAddr)result);
    return result;
}
VKAPI_ATTR PFN_vkVoidFunction VKAPI_CALL vkGetDeviceProcAddr(VkDevice device,const char *name) {
    pthread_once(&once,initialize);
    PFN_vkGetDeviceProcAddr get=atomic_load(&device_proc);
    return get && name ? get(device,name) : NULL;
}
