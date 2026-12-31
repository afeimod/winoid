/* Invoke exactly the EGL backend linked into the Android server. */
#include <dlfcn.h>
#include <stdio.h>

int main(int argc, char **argv) {
    if (argc != 2) return 2;
    void *library = dlopen(argv[1], RTLD_NOW | RTLD_LOCAL);
    if (!library) { fprintf(stderr, "%s\n", dlerror()); return 3; }
    int (*init)(void) = (int (*)(void))dlsym(library, "winoid_egl_init");
    void (*cleanup)(void) = (void (*)(void))dlsym(library, "winoid_egl_cleanup");
    if (!init || !cleanup) return 4;
    int result = init();
    cleanup();
    dlclose(library);
    return result == 0 ? 0 : 1;
}
