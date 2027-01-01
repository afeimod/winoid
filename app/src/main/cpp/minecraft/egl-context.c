/* Explicit EGL/GLES pbuffer contexts, following the PvZ native renderer.
 * VirGL consumes these callbacks instead of its platform/fence winsys.
 * The same backend is exercised by the Linux ARM64 integration test. */
#include "egl-context.h"
#include <epoxy/egl.h>
#include <epoxy/gl.h>
#include <stdio.h>
#include <stdlib.h>
#include <string.h>
#include <dlfcn.h>

struct context { EGLContext gl; EGLSurface surface; unsigned char pixel[4]; };
static EGLDisplay display = EGL_NO_DISPLAY;
static EGLConfig config;
static struct context root;
static int zink;
static int mesa_egl;
static int gles_minor;
/* OSMesa's stable public context API; GL entry points come from epoxy.
 * No EGL/GLES symbols from Android may be used with these desktop contexts. */
static void *osmesa;
static void *(*os_create)(const int *, void *);
static unsigned char (*os_current)(void *, void *, unsigned, int, int);
static void *(*os_get_current)(void);
static void (*os_destroy)(void *);

static void driver_libraries(void) {
    FILE *maps = fopen("/proc/self/maps", "r");
    if (!maps) return;
    char line[2048], previous[2048] = {0};
    unsigned count = 0;
    while (count < 32 && fgets(line, sizeof(line), maps)) {
        char *path = strchr(line, '/');
        if (!path || !strstr(path, ".so") ||
            !(strstr(path, "/egl/") || strstr(path, "/hw/vulkan.") ||
              strstr(path, "/libEGL.so") || strstr(path, "/libGLES") || strstr(path, "/libvulkan.so") ||
              (mesa_egl && (strstr(path, "/libEGL_mesa.so") || strstr(path, "/libgallium-") ||
                           strstr(path, "/libvulkan_freedreno.so"))))) continue;
        path[strcspn(path, "\n")] = 0;
        if (!strcmp(previous, path)) continue;
        snprintf(previous, sizeof(previous), "%s", path);
        fprintf(stderr, "WINOID_GPU_DRIVER_LIBRARY=%s\n", path); count++;
    }
    fclose(maps);
}

static int create_zink(struct context *c, void *shared, int major, int minor) {
    enum { FORMAT=0x22, DEPTH=0x30, STENCIL=0x31, PROFILE=0x33, CORE=0x34, MAJOR=0x36, MINOR=0x37 };
    const int attributes[] = {FORMAT, GL_RGBA, DEPTH, 24, STENCIL, 8,
                              PROFILE, CORE, MAJOR, major, MINOR, minor, 0};
    c->gl = os_create(attributes, shared);
    if (!c->gl) fprintf(stderr, "WINOID_GPU_CONTEXT_REJECTED=%d.%d backend=zink\n", major, minor);
    return c->gl ? 0 : -1;
}

static int failure(const char *stage) {
    fprintf(stderr, "WINOID_GPU_ERROR=%s EGL=0x%x\n", stage, eglGetError());
    return -1;
}

static int create(struct context *c, EGLContext shared, int major, int minor) {
    const EGLint size[] = {EGL_WIDTH, 1, EGL_HEIGHT, 1, EGL_NONE};
    const EGLint version[] = {EGL_CONTEXT_MAJOR_VERSION_KHR, major,
                             EGL_CONTEXT_MINOR_VERSION_KHR, minor, EGL_NONE};
    const EGLint core[] = {EGL_CONTEXT_MAJOR_VERSION_KHR, major,
        EGL_CONTEXT_MINOR_VERSION_KHR, minor, EGL_CONTEXT_OPENGL_PROFILE_MASK_KHR,
        EGL_CONTEXT_OPENGL_CORE_PROFILE_BIT_KHR, EGL_NONE};
    c->gl = eglCreateContext(display, config, shared, mesa_egl ? core : version);
    if (c->gl == EGL_NO_CONTEXT) {
        fprintf(stderr,"WINOID_GPU_CONTEXT_REJECTED=%d.%d backend=%s EGL=0x%x\n",major,minor,mesa_egl ? "mesa-egl" : "gles",eglGetError());
        return -1;
    }
    c->surface = eglCreatePbufferSurface(display, config, size);
    if (c->surface == EGL_NO_SURFACE) {
        failure("create_pbuffer"); eglDestroyContext(display, c->gl);
        c->gl = EGL_NO_CONTEXT; return -1;
    }
    return 0;
}

/* Exercise the actual driver, including shader compilation and framebuffer readback. */
static int draw_test(void) {
    const char *gles_sources[] = {
        "#version 300 es\nvoid main(){vec2 p=vec2(float((gl_VertexID<<1)&2),float(gl_VertexID&2));gl_Position=vec4(p*2.0-1.0,0.0,1.0);}",
        "#version 300 es\nprecision highp float;out vec4 color;void main(){color=vec4(0.25,0.5,0.75,1.0);}"
    };
    const char *desktop_sources[] = {
        "#version 330 core\nvoid main(){vec2 p=vec2(float((gl_VertexID<<1)&2),float(gl_VertexID&2));gl_Position=vec4(p*2.0-1.0,0.0,1.0);}",
        "#version 330 core\nout vec4 color;void main(){color=vec4(0.25,0.5,0.75,1.0);}"
    };
    const char **sources = zink || mesa_egl ? desktop_sources : gles_sources;
    GLuint vao = 0;
    glGenVertexArrays(1, &vao); glBindVertexArray(vao);
    GLuint shaders[2] = {0, 0}, program = glCreateProgram();
    int result = -1;
    for (int i = 0; i < 2; i++) {
        shaders[i] = glCreateShader(i == 0 ? GL_VERTEX_SHADER : GL_FRAGMENT_SHADER);
        glShaderSource(shaders[i], 1, &sources[i], NULL);
        glCompileShader(shaders[i]);
        GLint ok = GL_FALSE; glGetShaderiv(shaders[i], GL_COMPILE_STATUS, &ok);
        if (!ok) {
            char info[2048] = {0}; glGetShaderInfoLog(shaders[i], sizeof(info), NULL, info);
            fprintf(stderr, "WINOID_GPU_ERROR=probe_shader_%d %s\n", i, info); goto done;
        }
        glAttachShader(program, shaders[i]);
    }
    glLinkProgram(program);
    GLint linked = GL_FALSE; glGetProgramiv(program, GL_LINK_STATUS, &linked);
    if (!linked) {
        char info[2048] = {0}; glGetProgramInfoLog(program, sizeof(info), NULL, info);
        fprintf(stderr, "WINOID_GPU_ERROR=probe_link %s\n", info); goto done;
    }
    glViewport(0, 0, 1, 1);
    glClearColor(0, 0, 0, 1); glClear(GL_COLOR_BUFFER_BIT);
    glUseProgram(program); glDrawArrays(GL_TRIANGLES, 0, 3);
    unsigned char pixel[4] = {0};
    glReadPixels(0, 0, 1, 1, GL_RGBA, GL_UNSIGNED_BYTE, pixel);
    GLenum error = glGetError();
    fprintf(stderr, "WINOID_GPU_DRAW_PIXEL=%u,%u,%u,%u GL=0x%x\n", pixel[0], pixel[1], pixel[2], pixel[3], error);
    if (error != GL_NO_ERROR || abs((int)pixel[0] - 64) > 2 ||
        abs((int)pixel[1] - 128) > 2 || abs((int)pixel[2] - 191) > 2 || pixel[3] != 255) {
        fprintf(stderr, "WINOID_GPU_ERROR=probe_readback\n"); goto done;
    }
    fprintf(stderr, "WINOID_GPU_STAGE=draw_readback_passed\n");
    result = 0;
done:
    glUseProgram(0); glDeleteProgram(program);
    glBindVertexArray(0); glDeleteVertexArrays(1, &vao);
    for (int i = 0; i < 2; i++) if (shaders[i]) glDeleteShader(shaders[i]);
    return result;
}

int winoid_egl_init(void) {
    if (root.gl != EGL_NO_CONTEXT) return 0;
    const char *backend = getenv("WINOID_GPU_BACKEND");
    mesa_egl = backend && (!strcmp(backend, "kgsl") || !strcmp(backend, "zink-turnip"));
    zink = backend && !strcmp(backend, "zink");
    fprintf(stderr, "WINOID_GPU_BACKEND=%s\n", mesa_egl ? backend : (zink ? (getenv("WINOID_CUSTOM_DRIVER_NAME") ? "zink-custom-vulkan" : "zink-system-vulkan") : "android-gles"));
    if (zink) {
        fprintf(stderr, "WINOID_GPU_STAGE=zink_load\n");
        const char *library = getenv("WINOID_GL_LIBRARY");
        osmesa = dlopen(library ? library : "libwinoid_zink.so", RTLD_NOW | RTLD_LOCAL);
        if (!osmesa) { fprintf(stderr, "WINOID_GPU_ERROR=zink_load %s\n", dlerror()); return -1; }
        os_create = dlsym(osmesa, "OSMesaCreateContextAttribs");
        os_current = dlsym(osmesa, "OSMesaMakeCurrent");
        os_get_current = dlsym(osmesa, "OSMesaGetCurrentContext");
        os_destroy = dlsym(osmesa, "OSMesaDestroyContext");
        if (!os_create || !os_current || !os_get_current || !os_destroy) {
            fprintf(stderr, "WINOID_GPU_ERROR=zink_context_api\n"); goto fail;
        }
        fprintf(stderr, "WINOID_GPU_STAGE=zink_create_context\n");
        if (create_zink(&root, NULL, 3, 3) < 0) {
            fprintf(stderr, "WINOID_GPU_ERROR=zink_gl33_context\n"); goto fail;
        }
        fprintf(stderr, "WINOID_GPU_STAGE=zink_make_current\n");
        if (!os_current(root.gl, root.pixel, GL_UNSIGNED_BYTE, 1, 1)) {
            fprintf(stderr, "WINOID_GPU_ERROR=zink_gl33_context\n"); goto fail;
        }
        fprintf(stderr, "WINOID_GPU_STAGE=desktop_gl33_context_ready\n");
        goto verify;
    }
    if (display != EGL_NO_DISPLAY) return 0;
    fprintf(stderr, "WINOID_GPU_STAGE=egl_initialize\n");
    display = eglGetDisplay(EGL_DEFAULT_DISPLAY);
    if (display == EGL_NO_DISPLAY || !eglInitialize(display, NULL, NULL) ||
        !eglBindAPI(mesa_egl ? EGL_OPENGL_API : EGL_OPENGL_ES_API)) goto fail;
    fprintf(stderr, "WINOID_GPU_EGL_VENDOR=%s\nWINOID_GPU_EGL_VERSION=%s\n",
            eglQueryString(display, EGL_VENDOR), eglQueryString(display, EGL_VERSION));
    const EGLint attributes[] = {
        EGL_SURFACE_TYPE, EGL_PBUFFER_BIT, EGL_RENDERABLE_TYPE, mesa_egl ? EGL_OPENGL_BIT : EGL_OPENGL_ES3_BIT_KHR,
        EGL_RED_SIZE, 8, EGL_GREEN_SIZE, 8, EGL_BLUE_SIZE, 8, EGL_ALPHA_SIZE, 8, EGL_NONE
    };
    EGLint count = 0;
    if (!eglChooseConfig(display, attributes, &config, 1, &count) || count != 1) goto fail;
    if (mesa_egl) {
        if (create(&root, EGL_NO_CONTEXT, 3, 3) < 0) goto fail;
    } else {
        for (gles_minor = 2; gles_minor >= 0; gles_minor--) {
            if (create(&root, EGL_NO_CONTEXT, 3, gles_minor) == 0) break;
            if (gles_minor > 0) fprintf(stderr, "WINOID_GPU_CONTEXT_RETRY=gles_3.%d\n", gles_minor - 1);
        }
    }
    if (root.gl == EGL_NO_CONTEXT) goto fail;
    if (!eglMakeCurrent(display, root.surface, root.surface, root.gl)) goto fail;
verify: ;
    const char *renderer = (const char *)glGetString(GL_RENDERER);
    const char *version = (const char *)glGetString(GL_VERSION);
    if (!renderer || !version) goto fail;
    fprintf(stderr, "WINOID_GPU_RENDERER=%s\nWINOID_GPU_VERSION=%s\n", renderer, version);
    fprintf(stderr, "WINOID_GPU_VENDOR=%s\nWINOID_GPU_GLSL=%s\n", glGetString(GL_VENDOR), glGetString(GL_SHADING_LANGUAGE_VERSION));
    driver_libraries();
    if (getenv("WINOID_REQUIRE_HARDWARE") &&
        (strstr(renderer, "llvmpipe") || strstr(renderer, "lavapipe") || strstr(renderer, "softpipe") ||
         strstr(renderer, "SwiftShader") || strstr(renderer, "Software") ||
         (mesa_egl && !strstr(renderer, "Adreno") && !strstr(renderer, "FD")))) {
        fprintf(stderr, "WINOID_GPU_ERROR=hardware_renderer_required\n"); goto fail;
    }
    const char *extensions[] = {
        "GL_EXT_depth_clamp", "GL_EXT_blend_func_extended", "GL_EXT_texture_buffer",
        "GL_EXT_disjoint_timer_query", "GL_KHR_robustness", "GL_EXT_robustness"
    };
    for (unsigned i = 0; i < sizeof(extensions) / sizeof(extensions[0]); i++)
        fprintf(stderr, "WINOID_GPU_EXTENSION=%s:%d\n", extensions[i], epoxy_has_gl_extension(extensions[i]));
    if (draw_test() < 0) goto fail;
    if (!zink && !mesa_egl) fprintf(stderr, "WINOID_GPU_GLES_CONTEXT=3.%d\n", gles_minor);
    fprintf(stderr, "WINOID_GPU_STAGE=%s\n", mesa_egl ? "mesa_gl33_ready" : (zink ? "zink_gl33_ready" : "gles_context_ready"));
    return 0;
fail:
    driver_libraries();
    if (!zink) failure("initialize");
    else fprintf(stderr, "WINOID_GPU_ERROR=zink_initialize\n");
    winoid_egl_cleanup(); return -1;
}

void winoid_egl_cleanup(void) {
    if (zink) {
        if (os_destroy && root.gl) os_destroy(root.gl);
        memset(&root, 0, sizeof(root));
        /* Epoxy caches dispatch pointers for the lifetime of this process. */
        return;
    }
    if (display != EGL_NO_DISPLAY) {
        eglMakeCurrent(display, EGL_NO_SURFACE, EGL_NO_SURFACE, EGL_NO_CONTEXT);
        if (root.gl != EGL_NO_CONTEXT) eglDestroyContext(display, root.gl);
        if (root.surface != EGL_NO_SURFACE) eglDestroySurface(display, root.surface);
        eglTerminate(display);
    }
    display = EGL_NO_DISPLAY; memset(&root, 0, sizeof(root));
}

virgl_renderer_gl_context winoid_egl_create(void *cookie, int scanout,
                                          struct virgl_renderer_gl_ctx_param *p) {
    (void)cookie; (void)scanout;
    /* VirGL probes desktop versions first. Never ask an Android GLES driver for GL 4.x. */
    if (!zink && !mesa_egl && (p->major_ver != 3 || p->minor_ver > gles_minor)) return NULL;
    struct context *c = calloc(1, sizeof(*c));
    if (!c) return NULL;
    EGLContext shared = p->shared ? (zink ? os_get_current() : eglGetCurrentContext()) : EGL_NO_CONTEXT;
    if (p->shared && shared == EGL_NO_CONTEXT) shared = root.gl;
    if ((zink ? create_zink(c, shared, p->major_ver, p->minor_ver) : create(c, shared, p->major_ver, p->minor_ver)) < 0) { free(c); return NULL; }
    return c;
}

void winoid_egl_destroy(void *cookie, virgl_renderer_gl_context value) {
    (void)cookie;
    struct context *c = value;
    if (!c) return;
    if (zink) { os_destroy(c->gl); free(c); return; }
    if (eglGetCurrentContext() == c->gl)
        eglMakeCurrent(display, EGL_NO_SURFACE, EGL_NO_SURFACE, EGL_NO_CONTEXT);
    eglDestroyContext(display, c->gl); eglDestroySurface(display, c->surface); free(c);
}

int winoid_egl_current(void *cookie, int scanout, virgl_renderer_gl_context value) {
    (void)cookie; (void)scanout;
    struct context *c = value;
    if (zink) {
        /* VirGL releases via a null context only during teardown. */
        return os_current(c ? c->gl : NULL, c ? c->pixel : NULL, GL_UNSIGNED_BYTE, 1, 1) ? 1 : -1;
    }
    if (!c) return eglMakeCurrent(display, EGL_NO_SURFACE, EGL_NO_SURFACE, EGL_NO_CONTEXT) ? 1 : failure("release_context");
    return eglMakeCurrent(display, c->surface, c->surface, c->gl) ? 1 : failure("make_current");
}
