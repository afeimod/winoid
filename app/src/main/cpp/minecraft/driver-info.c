/* Query the selected Android driver independently of desktop GL translation. */
#define VK_NO_PROTOTYPES
#include <vulkan/vulkan.h>
#include <dlfcn.h>
#include <stdio.h>
#include <stdlib.h>
#include <string.h>
#include <unistd.h>

int winoid_driver_info(int vulkan) {
    fprintf(stderr, "WINOID_GPU_KGSL_DEVICE_PRESENT=%d\nWINOID_GPU_KGSL_DEVICE_ACCESS=%d\n",
            access("/dev/kgsl-3d0", F_OK) == 0, access("/dev/kgsl-3d0", R_OK | W_OK) == 0);
    if (!vulkan) return 0;
    fprintf(stderr,"WINOID_GPU_VULKAN_STAGE=load_dispatch\n");
    void *library = dlopen(getenv("WINOID_VULKAN_LIBRARY") ? getenv("WINOID_VULKAN_LIBRARY") : "libvulkan.so", RTLD_NOW | RTLD_LOCAL | RTLD_NODELETE);
    if (!library) { fprintf(stderr, "WINOID_GPU_ERROR=vulkan_loader %s\n", dlerror()); return -1; }
    PFN_vkGetInstanceProcAddr get = (PFN_vkGetInstanceProcAddr)dlsym(library, "vkGetInstanceProcAddr");
    if (!get) { fprintf(stderr, "WINOID_GPU_ERROR=vulkan_get_instance_proc\n"); dlclose(library); return -1; }
    fprintf(stderr,"WINOID_GPU_VULKAN_STAGE=resolve_create_instance\n");
    PFN_vkCreateInstance create = (PFN_vkCreateInstance)get(VK_NULL_HANDLE, "vkCreateInstance");
    const VkApplicationInfo app = {.sType = VK_STRUCTURE_TYPE_APPLICATION_INFO,
        .pApplicationName = "Winoid driver diagnostics", .apiVersion = VK_API_VERSION_1_0};
    const VkInstanceCreateInfo info = {.sType = VK_STRUCTURE_TYPE_INSTANCE_CREATE_INFO, .pApplicationInfo = &app};
    VkInstance instance = VK_NULL_HANDLE;
    fprintf(stderr,"WINOID_GPU_VULKAN_STAGE=create_instance\n");
    VkResult result = create ? create(&info, NULL, &instance) : VK_ERROR_INITIALIZATION_FAILED;
    fprintf(stderr, "WINOID_GPU_VULKAN_INSTANCE_RESULT=%d\n", result);
    if (result != VK_SUCCESS) { fprintf(stderr, "WINOID_GPU_ERROR=vulkan_create_instance:%d\n", result); dlclose(library); return -1; }
    fprintf(stderr,"WINOID_GPU_VULKAN_STAGE=resolve_instance_dispatch\n");
    PFN_vkDestroyInstance destroy = (PFN_vkDestroyInstance)get(instance, "vkDestroyInstance");
    PFN_vkEnumeratePhysicalDevices enumerate = (PFN_vkEnumeratePhysicalDevices)get(instance, "vkEnumeratePhysicalDevices");
    PFN_vkGetPhysicalDeviceProperties properties = (PFN_vkGetPhysicalDeviceProperties)get(instance, "vkGetPhysicalDeviceProperties");
    PFN_vkGetPhysicalDeviceFeatures features = (PFN_vkGetPhysicalDeviceFeatures)get(instance, "vkGetPhysicalDeviceFeatures");
    uint32_t count = 0;
    fprintf(stderr,"WINOID_GPU_VULKAN_STAGE=enumerate_device_count\n");
    result = enumerate ? enumerate(instance, &count, NULL) : VK_ERROR_INITIALIZATION_FAILED;
    fprintf(stderr,"WINOID_GPU_VULKAN_DEVICE_COUNT_RESULT=%d count=%u\n",result,count);
    VkPhysicalDevice *devices = count && count <= 64 ? calloc(count, sizeof(*devices)) : NULL;
    if (devices && properties && features && result == VK_SUCCESS) {
        const uint32_t capacity=count;
        fprintf(stderr,"WINOID_GPU_VULKAN_STAGE=enumerate_devices\n");
        result = enumerate(instance, &count, devices);
        if(count>capacity) count=capacity;
        if (result == VK_SUCCESS || result == VK_INCOMPLETE) for (uint32_t i = 0; i < count; i++) {
            VkPhysicalDeviceProperties p; VkPhysicalDeviceFeatures f;
            fprintf(stderr,"WINOID_GPU_VULKAN_STAGE=device_properties index=%u\n",i);
            properties(devices[i], &p);
            fprintf(stderr,"WINOID_GPU_VULKAN_STAGE=device_features index=%u\n",i);
            features(devices[i], &f);
            fprintf(stderr, "WINOID_GPU_VULKAN_DEVICE=%u name=%s vendor=0x%x device=0x%x type=%u api=%u.%u.%u driver=%u\n",
                    i, p.deviceName, p.vendorID, p.deviceID, p.deviceType,
                    VK_VERSION_MAJOR(p.apiVersion), VK_VERSION_MINOR(p.apiVersion), VK_VERSION_PATCH(p.apiVersion), p.driverVersion);
            fprintf(stderr, "WINOID_GPU_VULKAN_FEATURES=%u geometryShader=%u tessellationShader=%u independentBlend=%u shaderClipDistance=%u shaderCullDistance=%u\n",
                    i, f.geometryShader, f.tessellationShader, f.independentBlend, f.shaderClipDistance, f.shaderCullDistance);
        }
    }
    int ok = devices && properties && features && count && (result == VK_SUCCESS || result == VK_INCOMPLETE);
    const char *custom=getenv("WINOID_CUSTOM_DRIVER_DIR"), *name=getenv("WINOID_CUSTOM_DRIVER_NAME");
    if(ok && custom && name) {
        char expected[2048]; snprintf(expected,sizeof(expected),"%s%s",custom,name);
        FILE *maps=fopen("/proc/self/maps","r"); char line[4096]; int found=0;
        if(maps) { while(fgets(line,sizeof(line),maps)) if(strstr(line,expected)) { found=1;break; } fclose(maps); }
        fprintf(stderr,"WINOID_GPU_CUSTOM_DRIVER_MAPPED=%d\n",found);
        if(!found) { fprintf(stderr,"WINOID_GPU_ERROR=custom_driver_not_mapped\n"); ok=0; }
    }
    if (!ok) fprintf(stderr, "WINOID_GPU_ERROR=vulkan_enumerate_devices:%d count=%u\n", result, count);
    free(devices);
    fprintf(stderr,"WINOID_GPU_VULKAN_STAGE=destroy_diagnostic_instance\n");
    if (destroy) destroy(instance, NULL);
    fprintf(stderr,"WINOID_GPU_VULKAN_STAGE=diagnostic_instance_destroyed\n");
    dlclose(library);
    return ok ? 0 : -1;
}
