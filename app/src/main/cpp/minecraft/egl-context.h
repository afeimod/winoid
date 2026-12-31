#ifndef WINOID_MINECRAFT_EGL_CONTEXT_H
#define WINOID_MINECRAFT_EGL_CONTEXT_H
#include "virglrenderer.h"
__attribute__((visibility("default"))) int winoid_egl_init(void);
__attribute__((visibility("default"))) void winoid_egl_cleanup(void);
virgl_renderer_gl_context winoid_egl_create(void *, int, struct virgl_renderer_gl_ctx_param *);
void winoid_egl_destroy(void *, virgl_renderer_gl_context);
int winoid_egl_current(void *, int, virgl_renderer_gl_context);
#endif
