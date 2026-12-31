/* Android GLES host for Minecraft's Mesa virpipe client. */
#include <stdio.h>
#include <stdlib.h>
#include <string.h>
#include <sys/stat.h>
#include <unistd.h>
#include "gpu-crash.h"
extern int vtest_main(int argc,char **argv);
extern int winoid_egl_init(void);
extern void winoid_egl_cleanup(void);
extern int winoid_driver_info(int vulkan);
int main(int argc,char **argv) {
    umask(0077);
    setbuf(stdout,NULL);setbuf(stderr,NULL);
    winoid_crash_install();
    setenv("WINOID_GPU_PBUFFER", "1", 1);
    setenv("WINOID_REQUIRE_HARDWARE", "1", 1);
    fprintf(stderr, "WINOID_GPU_ABI=bionic-aarch64\n");
    const char *backend = getenv("WINOID_GPU_BACKEND");
    if (!backend || (strcmp(backend, "gles") && strcmp(backend, "zink"))) {
        fprintf(stderr,"WINOID_GPU_ERROR=invalid_backend\n"); return 1;
    }
    int zink = backend && !strcmp(backend, "zink");
    const int custom=getenv("WINOID_CUSTOM_DRIVER_NAME")!=NULL;
    const char *loader=getenv("WINOID_CUSTOM_DRIVER_LOADER");
    fprintf(stderr,"WINOID_GPU_CUSTOM_LOADER=%s\n",custom?(loader?loader:"adrenotools"):"none");
    if(custom) {
        const char *id=getenv("WINOID_CUSTOM_DRIVER_ID"), *sha=getenv("WINOID_CUSTOM_DRIVER_SHA256");
        fprintf(stderr,"WINOID_GPU_CUSTOM_DRIVER_ID=%s\nWINOID_GPU_CUSTOM_DRIVER_SHA256=%s\n",id?id:"",sha?sha:"");
    }
    fprintf(stderr, "WINOID_GPU_DRIVER=%s\n", zink ? (custom ? "bionic-custom-vulkan" : "android-system-vulkan") : "android-system-egl-gles");
    if (zink) {
        setenv("WINOID_VULKAN_LIBRARY", "libwinoid_vulkan.so", 1);
        setenv("GALLIUM_DRIVER", "zink", 1);
        setenv("WINOID_GL_LIBRARY", "libwinoid_zink.so", 1);
        setenv("MESA_LOG", "file", 1);
        /* Zink loads Android's public libvulkan.so, which selects the device
         * vendor driver (KGSL on Adreno); glibc never loads Bionic drivers. */
        unsetenv("LIBGL_ALWAYS_SOFTWARE");
        /* Both the OSMesa/Zink host and the virpipe guest need this pair.
         * Keep the shader/readback preflight: version reporting alone is insufficient. */
        setenv("MESA_GL_VERSION_OVERRIDE", "3.3", 1);
        setenv("MESA_GLSL_VERSION_OVERRIDE", "330", 1);
        unsetenv("MESA_EXTENSION_OVERRIDE");
        fprintf(stderr, "WINOID_GPU_MESA_GL_VERSION_OVERRIDE=%s\nWINOID_GPU_MESA_GLSL_VERSION_OVERRIDE=%s\n",
                getenv("MESA_GL_VERSION_OVERRIDE"), getenv("MESA_GLSL_VERSION_OVERRIDE"));
        fprintf(stderr, "WINOID_GPU_VULKAN_LOADER=libwinoid_vulkan.so\n");
        fprintf(stderr, "WINOID_GPU_BACKEND=%s\n", custom ? "zink-custom-vulkan" : "zink-system-vulkan");
    } else {
        if (custom) { fprintf(stderr,"WINOID_GPU_ERROR=custom_driver_requires_vulkan\n"); return 1; }
        fprintf(stderr, "WINOID_GPU_BACKEND=android-gles\n");
        fprintf(stderr, "WINOID_GPU_EGL_LOADER=libEGL.so\n");
        unsetenv("WINOID_GL_LIBRARY");
        unsetenv("WINOID_VULKAN_LIBRARY");
        unsetenv("GALLIUM_DRIVER");
    }
    if (winoid_driver_info(zink) < 0) return 1;
    if (argc == 2 && !strcmp(argv[1], "--probe")) {
        int result = winoid_egl_init();
        winoid_egl_cleanup();
        return result == 0 ? 0 : 1;
    }
    fprintf(stderr,"WINOID_GPU_STAGE=server_start\n");
    return vtest_main(argc,argv);
}
