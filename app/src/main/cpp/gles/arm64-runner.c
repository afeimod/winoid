/* Canonical Linux ARM64 launcher for APEs and the Android terminal. */
#define _GNU_SOURCE
#include <stdio.h>
#include <stdlib.h>
#include <string.h>
#include <unistd.h>
#include <errno.h>
#include <fcntl.h>
#include <signal.h>
#include <stdarg.h>
#include <sys/stat.h>
#include <sys/wait.h>
#include <sys/prctl.h>
#include <elf.h>

static const char *graphics_keys[] = {
    "LD_PRELOAD", "LD_LIBRARY_PATH", "LIBGL_ALWAYS_SOFTWARE", "GALLIUM_DRIVER",
    "MESA_LOADER_DRIVER_OVERRIDE", "LIBGL_DRIVERS_PATH", "__EGL_VENDOR_LIBRARY_FILENAMES",
    "GBM_BACKENDS_PATH", "VK_ICD_FILENAMES", "VK_DRIVER_FILES", "DRIRC_CONFIGDIR",
    "MESA_GL_VERSION_OVERRIDE", "MESA_GLSL_VERSION_OVERRIDE", "VTEST_SOCKET_NAME",
    "WINOID_GL_LIBRARY", "WINOID_VULKAN_LIBRARY", NULL
};
static void clean_graphics(void) {
    for (int i = 0; graphics_keys[i]; i++) unsetenv(graphics_keys[i]);
}
static int bionic_program(const char *path) {
    FILE *f = fopen(path, "rb"); if (!f) return 0;
    Elf64_Ehdr eh; int valid = 0;
    if (fread(&eh, 1, sizeof(eh), f) == sizeof(eh) && !memcmp(eh.e_ident, ELFMAG, SELFMAG) &&
        eh.e_ident[EI_CLASS] == ELFCLASS64 && eh.e_ident[EI_DATA] == ELFDATA2LSB &&
        eh.e_machine == EM_AARCH64 && eh.e_phentsize == sizeof(Elf64_Phdr) && eh.e_phnum <= 128) {
        for (int i = 0; i < eh.e_phnum; i++) {
            Elf64_Phdr ph;
            if (fseek(f, (long)(eh.e_phoff + i * sizeof(ph)), SEEK_SET) || fread(&ph, 1, sizeof(ph), f) != sizeof(ph)) break;
            if (ph.p_type == PT_INTERP && ph.p_filesz > 0 && ph.p_filesz < 128) {
                char interpreter[128] = {0};
                if (!fseek(f, (long)ph.p_offset, SEEK_SET) && fread(interpreter, 1, ph.p_filesz, f) == ph.p_filesz)
                    valid = !strcmp(interpreter, "/system/bin/linker64");
                break;
            }
        }
    }
    fclose(f); return valid;
}

static volatile sig_atomic_t running;
static char *format(const char *pattern, ...) {
    va_list args; va_start(args, pattern); char *value = NULL;
    if (vasprintf(&value, pattern, args) < 0) exit(1);
    va_end(args); return value;
}
static const char *value(const char *key, const char *fallback) {
    const char *s = getenv(key); return s && *s ? s : fallback;
}
static int machine(const char *path) {
    unsigned char elf[20]; FILE *file = fopen(path, "rb"); if (!file) return 0;
    size_t n = fread(elf, 1, sizeof(elf), file); fclose(file);
    return n == sizeof(elf) && !memcmp(elf, "\177ELF", 4) ? elf[18] | elf[19] << 8 : 0;
}
static void stop(int signal) {
    (void)signal;
    if (running > 0) kill(-(pid_t)running, SIGTERM);
}
int main(int argc, char **argv) {
    if (argc < 2 || !strcmp(argv[1], "help")) {
        puts("winoid-arm64 shell [bash arguments]\nwinoid-arm64 run /absolute/linux-program-or-script [arguments]\nwinoid-arm64 native /absolute/glibc-arm64-ELF [arguments]\nwinoid-arm64 bionic /absolute/android-arm64-ELF [arguments]\nwinoid-arm64 bionic-shell [shell arguments]\nwinoid-arm64 fex [arguments]\nwinoid-arm64 exe /absolute/program.exe [arguments]\nWINOID_LINUX_RENDERER=android|android-compat|zink|software selects Mesa for native/run/shell.\nBionic programs use Android system EGL/GLES/Vulkan; glibc libraries stay isolated.\nInstall compatible FEX/Wine modules separately; x86 Wine also needs an x86 rootfs.");
        return 0;
    }
    const char *base = getenv("WINOID_ARM64_HOME"), *core = getenv("WINOID_ARM64_ROOT");
    const char *root = getenv("WINOID_LINUX_ROOTFS"), *native = getenv("WINOID_LINUX_NATIVE");
    if (!strcmp(argv[1], "bionic") || !strcmp(argv[1], "bionic-shell")) {
        int shell = !strcmp(argv[1], "bionic-shell");
        const char *target = shell ? "/system/bin/sh" : argc >= 3 ? argv[2] : "";
        if (!native || !bionic_program(target)) {
            fprintf(stderr, "Expected an ARM64 Bionic executable with /system/bin/linker64.\n"); return 1;
        }
        const char *prefix=getenv("WINOID_BIONIC_PREFIX");
        clean_graphics(); setenv("LD_LIBRARY_PATH", prefix ? format("%s:%s/lib",native,prefix) : native, 1);
        setenv("ANDROID_ROOT", "/system", 1); setenv("ANDROID_DATA", "/data", 1);
        if(prefix)setenv("PREFIX",prefix,1);
        setenv("PATH", prefix ? format("%s/bin:/system/bin",prefix) : "/system/bin", 1);
        char **args = calloc((size_t)argc + 2, sizeof(char *)); if (!args) return 1;
        int n = 0; args[n++] = (char *)target;
        for (int i = shell ? 2 : 3; i < argc; i++) args[n++] = argv[i];
        fprintf(stderr, "WINOID_RUNTIME_ABI=bionic-aarch64\nWINOID_GPU_DRIVER=android-system\n");
        execv(target, args); perror("Bionic launch"); return 1;
    }
    if (!base || !core || !root || !native || access(format("%s/bin/bash", root), X_OK)) {
        fprintf(stderr, "Prepare the Linux ARM64 environment in Winoid first.\n"); return 1;
    }
    umask(0077);
    const char *profile = value("WINOID_LINUX_PROFILE", format("%s/home", base));
    const char *app = value("WINOID_APP_DIR", profile);
    const char *renderer = value("WINOID_LINUX_RENDERER", "android");
    if (strcmp(renderer, "android") && strcmp(renderer, "android-compat") && strcmp(renderer, "zink") && strcmp(renderer, "software")) {
        fprintf(stderr, "Unknown Linux renderer: %s\n", renderer); return 1;
    }
    int gpu = strcmp(renderer, "software") != 0;
    char *program = NULL, *wine = NULL; int first = 2;
    if (!strcmp(argv[1], "native") && argc >= 3) {
        char *target = realpath(argv[2], NULL);
        if (!target || machine(target) != 183) { fprintf(stderr, "Expected an ARM64 Linux ELF program.\n"); return 1; }
        if(bionic_program(target)) { fprintf(stderr,"Android Bionic executable: use winoid-arm64 bionic for system GPU drivers.\n"); return 1; }
        char *loader = format("%s/lib/ld-linux-aarch64.so.1", core);
        char *graphics = format("%s/opt/winoid/graphics", root);
        char *libraries = gpu ? format("%s/mesa/lib:%s/lib:%s/lib:%s/lib", graphics, graphics, core, app) :
                                format("%s/lib:%s/lib:%s/lib", graphics, core, app);
        clean_graphics();
        setenv("LIBGL_DRIVERS_PATH", format("%s/%s", graphics, gpu ? "mesa/lib/dri" : "lib"), 1);
        setenv("__EGL_VENDOR_LIBRARY_FILENAMES", format("%s/%s", graphics, gpu ? "mesa/egl.json" : "egl.json"), 1);
        if (gpu) {
            setenv("MESA_LOADER_DRIVER_OVERRIDE", !strcmp(renderer, "zink") ? "zink" : "kgsl", 1);
            if (!strcmp(renderer, "zink")) setenv("GALLIUM_DRIVER", "zink", 1);
            setenv("GBM_BACKENDS_PATH", format("%s/mesa/lib/gbm", graphics), 1);
            setenv("VK_DRIVER_FILES", format("%s/mesa/freedreno_icd.aarch64.json", graphics), 1);
            setenv("VK_ICD_FILENAMES", getenv("VK_DRIVER_FILES"), 1);
            setenv("DRIRC_CONFIGDIR", format("%s/mesa/drirc.d", graphics), 1);
            setenv("TU_DEBUG", "noconform", 1);
        } else { setenv("LIBGL_ALWAYS_SOFTWARE", "1", 1); setenv("GALLIUM_DRIVER", "llvmpipe", 1); }
        if (!strcmp(renderer, "android") || !strcmp(renderer, "android-compat")) { setenv("MESA_GL_VERSION_OVERRIDE", "3.3", 1); setenv("MESA_GLSL_VERSION_OVERRIDE", "330", 1); }
        setenv("MESA_SHADER_CACHE_DIR", format("%s/.cache/mesa", profile), 1);
        setenv("MESA_SHADER_CACHE_MAX_SIZE", "256M", 1);
        setenv("XDG_RUNTIME_DIR", value("TMPDIR", format("%s/tmp", base)), 1);
        char **args = calloc((size_t)argc + 6, sizeof(char *)); if (!args) return 1;
        int n = 0; args[n++] = loader; args[n++] = "--inhibit-cache"; args[n++] = "--library-path"; args[n++] = libraries; args[n++] = target;
        for (int i = 3; i < argc; i++) args[n++] = argv[i];
        execv(loader, args); perror("Linux native launch"); return 1;
    }
    if (!strcmp(argv[1], "shell")) program = "/bin/bash";
    else if (!strcmp(argv[1], "run") && argc >= 3) {
        char *target = realpath(argv[2], NULL); first = 3;
        if (!target) { perror("Linux program"); return 1; }
        size_t length = strlen(root), app_length = strlen(app);
        if (!strncmp(target, root, length) && target[length] == '/') program = target + length;
        else {
            if (strncmp(target, app, app_length) || target[app_length] != '/') {
                char *slash = strrchr(target, '/'); app = strndup(target, (size_t)(slash - target)); app_length = strlen(app);
            }
            program = format("/app/%s", target + app_length + 1);
        }
    } else if (!strcmp(argv[1], "fex")) {
        if (machine(format("%s/modules/fex/bin/FEXInterpreter", base)) != 183) { fprintf(stderr, "Install an ARM64 Linux FEX module first.\n"); return 1; }
        program = "/opt/winoid/modules/fex/bin/FEXInterpreter";
    } else if (!strcmp(argv[1], "exe") && argc >= 3) {
        int arch = machine(format("%s/modules/wine/bin/wine", base));
        if (arch == 183) program = "/opt/winoid/modules/wine/bin/wine";
        else if ((arch == 62 || arch == 3) && machine(format("%s/modules/fex/bin/FEXInterpreter", base)) == 183) {
            program = "/opt/winoid/modules/fex/bin/FEXInterpreter"; wine = "/opt/winoid/modules/wine/bin/wine";
        } else { fprintf(stderr, "Install compatible Linux Wine and, for x86 Wine, FEX modules first.\n"); return 1; }
        char *exe = realpath(argv[2], NULL); if (!exe) { perror("EXE path"); return 1; }
        char *slash = strrchr(exe, '/'); app = strndup(exe, (size_t)(slash - exe));
        argv[2] = format("/app/%s", slash + 1);
    } else { fprintf(stderr, "Unknown command. Use winoid-arm64 help.\n"); return 1; }

    char *temporary = format("%s/tmp", base); mkdir(temporary, 0700); mkdir(profile, 0700);
    char *session = format("%s/session-XXXXXX", temporary);
    const char *specified = getenv("WINOID_LINUX_SESSION_DIR");
    if (specified && *specified) { session = strdup(specified); mkdir(session, 0700); }
    else if (!mkdtemp(session)) { perror("Linux temporary directory"); return 1; }
    struct sigaction handler = {0}; handler.sa_handler = stop; sigemptyset(&handler.sa_mask);
    sigaction(SIGTERM, &handler, NULL); sigaction(SIGINT, &handler, NULL); sigaction(SIGHUP, &handler, NULL);

    char *proot = format("%s/libwinoid_proot.so", native);
    char **args = calloc((size_t)argc + 100, sizeof(char *)); if (!args) return 1;
    int n = 0;
#define ADD(s) args[n++] = (char *)(s)
#define BIND(s) do { ADD("-b"); ADD(s); } while (0)
    ADD(proot); ADD("--kill-on-exit"); ADD("--sysvipc"); ADD("-0"); ADD("-r"); ADD(root);
    BIND("/dev"); BIND("/proc"); BIND("/sys");
    BIND(format("%s:/home/winoid", profile)); BIND(format("%s:/app", app));
    BIND(format("%s:/tmp", temporary)); BIND(format("%s/modules:/opt/winoid/modules", base));
    BIND(format("%s:/run/winoid-gpu", session));
    const char *x11 = getenv("WINOID_LINUX_X11_SOCKET_DIR");
    if (x11 && !access(x11, F_OK)) BIND(format("%s:/tmp/.X11-unix", x11));
    ADD("-w"); ADD(!strcmp(argv[1], "shell") ? "/home/winoid" : "/app");
    ADD("/usr/bin/env"); ADD("-i");
    ADD("HOME=/home/winoid"); ADD("USER=winoid"); ADD("LOGNAME=winoid"); ADD("LANG=C.UTF-8");
    ADD("TERM=xterm-256color"); ADD("COLORTERM=truecolor"); ADD("TMPDIR=/tmp"); ADD("XDG_RUNTIME_DIR=/tmp");
    ADD("PATH=/opt/winoid/modules/wine/bin:/opt/winoid/modules/fex/bin:/usr/local/bin:/usr/bin:/bin");
    ADD("WINOID_APP_DIR=/app"); ADD("WINOID_LINUX_ROOTFS=/");
    ADD("DISPLAY=:13"); ADD("PULSE_SERVER=tcp:127.0.0.1:4713");
    ADD("WINEPREFIX=/home/winoid/wine"); ADD("FEX_ROOTFS=/opt/winoid/modules/rootfs-x86_64");
    ADD(gpu ? "LD_LIBRARY_PATH=/opt/winoid/graphics/mesa/lib:/opt/winoid/graphics/lib:/app/lib:/opt/winoid/modules/lib" :
              "LD_LIBRARY_PATH=/opt/winoid/graphics/lib:/app/lib:/opt/winoid/modules/lib");
    ADD("LD_PRELOAD=/opt/winoid/graphics/lib/winoid-cpu.so");
    if (gpu) {
        ADD("LIBGL_DRIVERS_PATH=/opt/winoid/graphics/mesa/lib/dri");
        ADD("__EGL_VENDOR_LIBRARY_FILENAMES=/opt/winoid/graphics/mesa/egl.json");
        ADD("GBM_BACKENDS_PATH=/opt/winoid/graphics/mesa/lib/gbm");
        ADD("VK_ICD_FILENAMES=/opt/winoid/graphics/mesa/freedreno_icd.aarch64.json");
        ADD("VK_DRIVER_FILES=/opt/winoid/graphics/mesa/freedreno_icd.aarch64.json");
        ADD("TU_DEBUG=noconform");
        ADD("DRIRC_CONFIGDIR=/opt/winoid/graphics/mesa/drirc.d");
        if (!strcmp(renderer, "zink")) {
            ADD("MESA_LOADER_DRIVER_OVERRIDE=zink"); ADD("GALLIUM_DRIVER=zink");
        } else ADD("MESA_LOADER_DRIVER_OVERRIDE=kgsl");
    } else {
        ADD("LIBGL_DRIVERS_PATH=/opt/winoid/graphics/lib");
        ADD("__EGL_VENDOR_LIBRARY_FILENAMES=/opt/winoid/graphics/egl.json");
        ADD("LIBGL_ALWAYS_SOFTWARE=1"); ADD("GALLIUM_DRIVER=llvmpipe");
    }
    ADD("LP_NUM_THREADS=4"); ADD("MESA_SHADER_CACHE_DIR=/home/winoid/.cache/mesa"); ADD("MESA_SHADER_CACHE_MAX_SIZE=256M");
    if (!strcmp(renderer, "android") || !strcmp(renderer, "android-compat")) {
        ADD("MESA_GL_VERSION_OVERRIDE=3.3");
        ADD("MESA_GLSL_VERSION_OVERRIDE=330");
    }
    ADD(program); if (wine) ADD(wine);
    if (!strcmp(argv[1], "shell") && argc == 2) ADD("--login");
    for (int i = first; i < argc; i++) ADD(argv[i]);
    fprintf(stderr, "WINOID_LINUX_ENV=ubuntu-arm64\nWINOID_LINUX_RENDERER=%s\nWINOID_LINUX_PROGRAM=%s\n", renderer, program);
    pid_t child = fork();
    if (child == 0) {
        prctl(PR_SET_PDEATHSIG, SIGTERM);
        setpgid(0, 0);
        unsetenv("LD_PRELOAD"); setenv("LD_LIBRARY_PATH", native, 1);
        setenv("PROOT_LOADER", format("%s/libwinoid_proot_loader.so", native), 1);
        setenv("PROOT_TMP_DIR", temporary, 1);
        execv(proot, args); perror("Linux userspace launch"); _exit(127);
    }
    if (child < 0) return 1;
    running = child; setpgid(child, child);
    int status = 0;
    while (waitpid(child, &status, 0) < 0 && errno == EINTR) {}
    running = 0;
    int code = WIFEXITED(status) ? WEXITSTATUS(status) : 128 + WTERMSIG(status);
    fprintf(stderr, "WINOID_LINUX_EXIT=%d\n", code);
    return code;
}
