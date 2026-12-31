#include <assert.h>
#include <stdint.h>
#include "egl-compat.h"

static int attempts, behavior, lastError;
static int attribute(const int *a, int key) {
    for (int i=0; i<38 && a[i]!=0x3038; i+=2) if(a[i]==key) return a[i+1];
    return -1;
}
static int error(void) { return lastError; }
static void *driver(void *display, void *config, void *share, const int *a) {
    assert(display==(void *)1 && config==(void *)2 && share==(void *)3);
    assert(attribute(a,0x3098)==3 && attribute(a,0x30fb)==3);
    assert(attribute(a,0x30fd)==1); /* Requested 3.3 core profile is never lowered. */
    attempts++;
    if(behavior==1) { lastError=0x3003; return NULL; } /* Allocation failure. */
    if(behavior==2) { lastError=0x3009; return NULL; } /* Required feature absent. */
    if(attribute(a,0x31b3)==1) { lastError=0x3009; return NULL; }
    assert(attribute(a,0x30fc)==2); /* Forward-compatible flag survives. */
    assert(attribute(a,0x31bd)==-1);
    return (void *)(uintptr_t)4;
}
int main(void) {
    const int request[]={0x3098,3,0x30fb,3,0x30fd,1,0x30fc,7,0x31b3,1,0x31bd,0x31be,0x3038};
    const int required[]={0x3098,3,0x30fb,3,0x30fd,1,0x30fc,2,0x3038};
    int e=0;
    void *c=winoidCreateContext((void *)1,(void *)2,(void *)3,request,driver,error,1,&e);
    assert(c==(void *)4 && attempts==2 && e==0x3000);
    attempts=0; behavior=1;
    assert(!winoidCreateContext((void *)1,(void *)2,(void *)3,request,driver,error,1,&e));
    assert(attempts==1 && e==0x3003);
    attempts=0; behavior=2;
    assert(!winoidCreateContext((void *)1,(void *)2,(void *)3,request,driver,error,1,&e));
    assert(attempts==2 && e==0x3009);
    attempts=0;
    assert(!winoidCreateContext((void *)1,(void *)2,(void *)3,required,driver,error,1,&e));
    assert(attempts==1 && e==0x3009);
    attempts=0; behavior=0;
    assert(!winoidCreateContext((void *)1,(void *)2,(void *)3,request,driver,error,0,&e));
    assert(attempts==1 && e==0x3009);
    puts("EGL_COMPAT_TESTS_PASSED");
}
