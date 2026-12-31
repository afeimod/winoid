/* Exercise the production queue limiter without a GPU or Android dependency. */
#include <assert.h>
#include <errno.h>
#include <fcntl.h>
#include <stdint.h>
#include <stdio.h>
#include <stdlib.h>
#include <string.h>
#include <time.h>
#include <unistd.h>
typedef struct {
    struct { int width, height; } null;
    struct { void* (*getProcAddress)(const char*); } context;
} _GLFWwindow;
static unsigned char pixels[4], flipped[4];
static unsigned closed;
static void _glfwInputWindowCloseRequest(_GLFWwindow* w) { (void)w; closed++; }
#include "../../examples/ape/minecraft/readback.h"
static int writeAll(int fd,const void* p,size_t size) { (void)fd; (void)p; (void)size; return 1; }
static unsigned created, deleted, waits, flushed, timeouts;
static int mode;
static void* fence(unsigned condition,unsigned flags) {
    assert(condition==0x9117 && !flags); return (void*)(uintptr_t)++created;
}
static unsigned wait_for(void* value,unsigned flags,uint64_t timeout) {
    assert((uintptr_t)value==deleted+1 && !flags && timeout==10000000ULL); waits++;
    if(mode==2)return 0x911D;
    if(mode==1) { struct timespec pause={0,10000000}; nanosleep(&pause,NULL); return 0x911B; }
    if(mode==3 && timeouts++<2)return 0x911B;
    return 0x911C;
}
static void delete_sync(void* value) { assert((uintptr_t)value==++deleted); }
static void flush(void) { flushed++; }
int main(int argc,char** argv) {
    assert(argc==2);
    rb.fence=fence; rb.wait=wait_for; rb.deleteSync=delete_sync; rb.flush=flush;
    _GLFWwindow window={0};
    for(int i=0;i<3;i++)winoidLimitGpuQueue(&window);
    if(!strcmp(argv[1],"disabled")) {
        assert(!created && !waits && !flushed && !closed);
    } else {
        assert(created==3 && !deleted && !waits);
        if(!strcmp(argv[1],"timeout")) {
            mode=1; winoidLimitGpuQueue(&window);
            assert(created==3 && !deleted && !closed && metricQueue>=1000000000ULL);
            mode=0; winoidLimitGpuQueue(&window);
            assert(created==4 && deleted==1 && !closed);
        } else if(!strcmp(argv[1],"failed")) {
            mode=2; winoidLimitGpuQueue(&window);
            assert(created==3 && !deleted && closed==1);
        } else {
            mode=3;
            for(int i=0;i<9;i++) { winoidLimitGpuQueue(&window); assert(created-deleted==3); }
            assert(created==12 && deleted==9 && waits==11 && flushed==12 && !closed);
        }
    }
    puts("GPU_QUEUE_CASE_PASSED"); return 0;
}
