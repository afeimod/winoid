/* Winoid's EGL context attribute compatibility, independent of the EGL loader. */
#ifndef WINOID_EGL_COMPAT_H
#define WINOID_EGL_COMPAT_H
#include <stdio.h>

typedef void *(*WinoidCreateContext)(void *, void *, void *, const int *);
typedef int (*WinoidEglError)(void);

static void *winoidCreateContext(void *display, void *config, void *share,
                                const int *attributes, WinoidCreateContext create,
                                WinoidEglError getError, int allowRetry, int *error)
{
    enum { NONE=0x3038, SUCCESS=0x3000, BAD_ATTRIBUTE=0x3004, BAD_MATCH=0x3009,
           FLAGS=0x30fc, NO_ERROR=0x31b3, RESET_STRATEGY=0x31bd };
    int compatible[40], count=0, changed=0;
    fprintf(stderr, "WINOID_EGL_CONTEXT_REQUEST=");
    for (int i=0; i<38 && attributes[i]!=NONE; i+=2)
        fprintf(stderr, "0x%x:%d ", attributes[i], attributes[i+1]);
    fprintf(stderr, "\n");
    void *context=create(display,config,share,attributes);
    *error=context ? SUCCESS : getError();
    if (context) return context;
    fprintf(stderr, "WINOID_EGL_CONTEXT_ERROR=0x%x\n", *error);
    if (!allowRetry || (*error!=BAD_ATTRIBUTE && *error!=BAD_MATCH)) return NULL;
    for (int i=0; i<38 && attributes[i]!=NONE; i+=2) {
        int key=attributes[i], value=attributes[i+1];
        if (key==NO_ERROR || key==RESET_STRATEGY) { changed=1; continue; }
        if (key==FLAGS) {
            /* Drop optional debug/robust-access bits, retain forward compatibility. */
            int optional=value & (1|4);
            if (optional) { value &= ~(1|4); changed=1; }
            if (!value) continue;
        }
        compatible[count++]=key; compatible[count++]=value;
    }
    if (!changed) return NULL;
    compatible[count]=NONE;
    fprintf(stderr, "WINOID_EGL_CONTEXT_RETRY=without_optional_flags\n");
    context=create(display,config,share,compatible);
    *error=context ? SUCCESS : getError();
    fprintf(stderr, "WINOID_EGL_CONTEXT_RETRY_RESULT=0x%x\n", *error);
    return context;
}
#endif
