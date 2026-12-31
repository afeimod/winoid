/* Included by Winoid's GLFW adapter. OpenGL 3.3 PBO/fence readback. */
#include <stddef.h>
#include <limits.h>
#include <stdatomic.h>
#include <sys/mman.h>
#include <sys/stat.h>
static int writeAll(int, const void*, size_t);
static unsigned char *sharedFrames;
#define FRAME_SLOT_SIZE (2560*1600*4)
static void winoidSharedInit(void) {
    const char* path=getenv("WINOID_FRAME_SHARED");
    if(!path)return;
    int fd=open(path,O_RDWR|O_CLOEXEC); struct stat st;
    const size_t size=4096+(size_t)3*FRAME_SLOT_SIZE;
    if(fd>=0 && !fstat(fd,&st) && (size_t)st.st_size==size) {
        void* p=mmap(NULL,size,PROT_READ|PROT_WRITE,MAP_SHARED,fd,0);
        if(p!=MAP_FAILED)sharedFrames=p;
    }
    if(fd>=0)close(fd);
    fprintf(stderr,"WINOID_DISPLAY_TRANSPORT=%s\n",sharedFrames?"shared-rgba-ring":"pipe-rgba");
}
static unsigned char* winoidReadTarget(int* slot) {
    if(!sharedFrames)return pixels;
    for(int i=0;i<3;i++) {
        _Atomic uint32_t* state=(_Atomic uint32_t*)(sharedFrames+i*64);
        uint32_t expected=0;
        if(!atomic_compare_exchange_strong_explicit(state,&expected,1,memory_order_acquire,memory_order_relaxed))continue;
        *slot=i;
        return sharedFrames+4096+(size_t)i*FRAME_SLOT_SIZE;
    }
    return NULL;
}
static int winoidSharedSend(int fd,int w,int h,int slot) {
    atomic_store_explicit((_Atomic uint32_t*)(sharedFrames+slot*64),2,memory_order_release);
    uint32_t packet[]={0,4,16,(uint32_t)slot,(uint32_t)w,(uint32_t)h,0};
    return writeAll(fd,packet,sizeof(packet));
}
static int writeAll(int, const void*, size_t);
static uint64_t winoidNow(void) {
    struct timespec ts; clock_gettime(CLOCK_MONOTONIC, &ts);
    return (uint64_t)ts.tv_sec*1000000000ULL+(uint64_t)ts.tv_nsec;
}
static uint64_t metricStart, metricSwaps, metricReads, metricDrops, metricSubmit, metricMap, metricWrite, metricFrame;
static uint64_t metricCaptures, metricIssued, metricPressure, metricQueue;
static void winoidMetrics(int fd) {
    uint64_t now=winoidNow();
    if (!metricStart) metricStart=now;
    if (now-metricStart<1000000000ULL) return;
    uint64_t values[]={ (now-metricStart)/1000, metricSwaps, metricReads, metricDrops, metricSubmit/1000, metricMap/1000, metricWrite/1000, metricFrame/1000,
                       metricCaptures, metricIssued, metricPressure, metricQueue/1000 };
    uint32_t packet[15]={0,3,48};
    for(int i=0;i<12;i++) packet[i+3]=values[i]>UINT32_MAX?UINT32_MAX:(uint32_t)values[i];
    writeAll(fd,packet,sizeof(packet));
    metricStart=now; metricSwaps=metricReads=metricDrops=metricSubmit=metricMap=metricWrite=metricFrame=0;
    metricCaptures=metricIssued=metricPressure=metricQueue=0;
}
struct winoidReadback {
    void (*read)(int,int,int,int,unsigned int,unsigned int,void*);
    void (*bindFramebuffer)(unsigned int,unsigned int);
    void (*get)(unsigned int,int*);
    void (*bind)(unsigned int,unsigned int);
    void (*store)(unsigned int,int);
    void (*gen)(int,unsigned int*);
    void (*destroy)(int,const unsigned int*);
    void (*data)(unsigned int,ptrdiff_t,const void*,unsigned int);
    void* (*map)(unsigned int,ptrdiff_t,ptrdiff_t,unsigned int);
    unsigned char (*unmap)(unsigned int);
    void* (*fence)(unsigned int,unsigned int);
    unsigned int (*wait)(void*,unsigned int,uint64_t);
    void (*deleteSync)(void*);
    void (*flush)(void);
    unsigned int buffers[3]; void* fences[3]; uint64_t serials[3], serial;
    int width,height,initialized,async,bottomUp;
    uint64_t interval,nextCapture;
};
static struct winoidReadback rb;
/* A pbuffer swap has no display consumer to bound the GPU queue. Limiting
 * readback alone lets uncaptured game frames build up ahead of the next read,
 * especially across virpipe/Zink. Keep at most three submitted frames ahead.
 * This is GPU completion backpressure, independent of the capture FPS. */
static void winoidLimitGpuQueue(_GLFWwindow* window) {
    static void* fences[3];
    static int initialized, depth=3, index;
    if(!initialized) {
        const char* value=getenv("WINOID_MAX_QUEUED_FRAMES");
        if(value && !strcmp(value,"0"))depth=0; /* diagnostic A/B only */
        if(!rb.fence || !rb.wait || !rb.deleteSync || !rb.flush)depth=0;
        fprintf(stderr,"WINOID_DISPLAY_MAX_QUEUED_FRAMES=%d\n",depth);
        initialized=1;
    }
    if(!depth)return;
    const uint64_t started=winoidNow();
    if(fences[index]) {
        unsigned int result;
        do {
            /* Block in the driver, never spin on timeout-zero fence queries.
             * A hung GPU must eventually return control to GLFW input/close. */
            result=rb.wait(fences[index],0,10000000ULL);
        } while(result==0x911B && winoidNow()-started<1000000000ULL);
        if(result==0x911B) {
            /* A long shader/driver operation is not proof of device loss.
             * Leave this fence owned and give the event loop a chance to run. */
            metricQueue+=winoidNow()-started;
            return;
        }
        if(result!=0x911A && result!=0x911C) {
            fprintf(stderr,"WINOID_DISPLAY_ERROR=gpu_queue_wait_failed\n");
            _glfwInputWindowCloseRequest(window);
            metricQueue+=winoidNow()-started;
            return;
        }
        rb.deleteSync(fences[index]);
    }
    fences[index]=rb.fence(0x9117,0);
    rb.flush();
    if(!fences[index]) {
        fprintf(stderr,"WINOID_DISPLAY_ERROR=gpu_queue_fence_failed\n");
        _glfwInputWindowCloseRequest(window);
    }
    index=(index+1)%depth;
    metricQueue+=winoidNow()-started;
}
static void winoidReadback(_GLFWwindow* window,int fd) {
    uint64_t frameStart=winoidNow(); metricSwaps++;
    if (!rb.initialized) {
#define LOAD(field,name) *(void**)(&rb.field)=(void*)window->context.getProcAddress(name)
        LOAD(read,"glReadPixels"); LOAD(bindFramebuffer,"glBindFramebuffer"); LOAD(get,"glGetIntegerv");
        LOAD(bind,"glBindBuffer"); LOAD(store,"glPixelStorei"); LOAD(gen,"glGenBuffers"); LOAD(destroy,"glDeleteBuffers");
        LOAD(data,"glBufferData"); LOAD(map,"glMapBufferRange"); LOAD(unmap,"glUnmapBuffer");
        LOAD(fence,"glFenceSync"); LOAD(wait,"glClientWaitSync"); LOAD(deleteSync,"glDeleteSync"); LOAD(flush,"glFlush");
#undef LOAD
        const char* mode=getenv("WINOID_READBACK");
        /* Virpipe's VTEST fences report the entire command stream's busy state,
         * not completion of an individual PBO. Game rendering can keep an old
         * read perpetually busy; the PBO path also adds a resource copy and
         * transfer. Read straight to the delivery slot on this transport. Real
         * local GL drivers retain the PBO ring. force-pbo is for diagnostic A/B. */
        const int vtest=getenv("VTEST_SOCKET_NAME")!=NULL;
        rb.async=(!mode||strcmp(mode,"sync"))&&(!vtest||(mode&&!strcmp(mode,"force-pbo")))&&rb.gen&&rb.destroy&&rb.data&&rb.map&&rb.unmap&&rb.fence&&rb.wait&&rb.deleteSync&&rb.flush;
        rb.bottomUp=getenv("WINOID_FRAME_BOTTOM_UP")!=NULL; rb.initialized=1;
        const char* rate=getenv("WINOID_CAPTURE_FPS");
        long fps=rate?strtol(rate,NULL,10):0;
        if(fps>0 && fps<=240)rb.interval=1000000000ULL/(unsigned long)fps;
        if(rb.bottomUp)winoidSharedInit();
        fprintf(stderr,"WINOID_DISPLAY_READBACK=%s\nWINOID_DISPLAY_ORIGIN=%s\n",rb.async?"pbo-fence-ring":"synchronous",rb.bottomUp?"bottom-left":"top-left");
        fprintf(stderr,"WINOID_DISPLAY_READBACK_POLICY=%s\n",mode&&!strcmp(mode,"sync")?"explicit-sync":rb.async?"pbo-fence-ring":vtest?"vtest-direct":"sync-no-pbo-support");
        fprintf(stderr,"WINOID_DISPLAY_CAPTURE_FPS=%ld\n",rb.interval?fps:0L);
    }
    /* Rendering can outpace presentation. Do not issue a GPU readback for every
     * swap when Android cannot present those extra frames. Preserve swap metrics. */
    if(rb.interval && rb.width==window->null.width && rb.height==window->null.height) {
        if(frameStart<rb.nextCapture) { metricFrame+=winoidNow()-frameStart; return; }
    }
    if(rb.interval) {
        rb.nextCapture+=rb.interval;
        if(rb.nextCapture<=frameStart)rb.nextCapture=frameStart+rb.interval;
    }
    /* There is one producer. A consumer can only free slots here, so seeing a
     * free slot is sufficient; reserve it later when a completed PBO is copied.
     * A stalled Android consumer must not trigger more GPU transfers. */
    if(sharedFrames) {
        int available=0;
        for(int i=0;i<3;i++)
            if(atomic_load_explicit((_Atomic uint32_t*)(sharedFrames+i*64),memory_order_acquire)==0) { available=1; break; }
        if(!available) { metricDrops++; metricPressure++; metricFrame+=winoidNow()-frameStart; return; }
    }
    metricCaptures++;
    const int w=window->null.width,h=window->null.height; const size_t size=(size_t)w*h*4;
    int framebuffer=0,pack=0,row=0,skipRows=0,skipPixels=0,alignment=4;
    rb.get(0x8CAA,&framebuffer); rb.get(0x88ED,&pack); rb.get(0x0D02,&row);
    rb.get(0x0D03,&skipRows); rb.get(0x0D04,&skipPixels); rb.get(0x0D05,&alignment);
    rb.bindFramebuffer(0x8CA8,0); rb.store(0x0D02,0); rb.store(0x0D03,0); rb.store(0x0D04,0); rb.store(0x0D05,4);
    int ready=0,sharedSlot=-1; unsigned char* target=NULL; uint64_t started=winoidNow();
    if(rb.async) {
        if(rb.width!=w||rb.height!=h) {
            for(int i=0;i<3;i++) { if(rb.fences[i]) rb.deleteSync(rb.fences[i]); rb.fences[i]=NULL; }
            rb.destroy(3,rb.buffers); rb.gen(3,rb.buffers);
            for(int i=0;i<3;i++) { rb.bind(0x88EB,rb.buffers[i]); rb.data(0x88EB,(ptrdiff_t)size,NULL,0x88E1); }
            rb.width=w; rb.height=h;
        }
        int newest=-1;
        for(int i=0;i<3;i++) if(rb.fences[i]) {
            unsigned int result=rb.wait(rb.fences[i],0,0);
            if(result==0x911A||result==0x911C) {
                if(newest>=0) metricDrops++;
                if(newest<0||rb.serials[i]>rb.serials[newest]) newest=i;
                rb.deleteSync(rb.fences[i]); rb.fences[i]=NULL;
            } else if(result==0x911D) {
                fprintf(stderr,"WINOID_DISPLAY_ERROR=fence_wait_failed\n"); _glfwInputWindowCloseRequest(window);
            }
        }
        if(newest>=0) {
            target=winoidReadTarget(&sharedSlot);
            if(target) {
                rb.bind(0x88EB,rb.buffers[newest]);
                const void* mapped=rb.map(0x88EB,0,(ptrdiff_t)size,1);
                if(mapped) { memcpy(target,mapped,size); ready=rb.unmap(0x88EB)!=0; }
                if(!ready) {
                    if(sharedSlot>=0)atomic_store_explicit((_Atomic uint32_t*)(sharedFrames+sharedSlot*64),0,memory_order_release);
                    fprintf(stderr,"WINOID_DISPLAY_ERROR=pbo_map_failed\n"); _glfwInputWindowCloseRequest(window);
                }
            } else metricDrops++;
        }
        metricMap+=winoidNow()-started; started=winoidNow();
        int slot=-1; for(int i=0;i<3;i++) if(!rb.fences[i]) { slot=i; break; }
        if(slot>=0) {
            rb.bind(0x88EB,rb.buffers[slot]); rb.read(0,0,w,h,0x1908,0x1401,NULL); metricIssued++;
            rb.fences[slot]=rb.fence(0x9117,0); rb.serials[slot]=++rb.serial; rb.flush();
            if(!rb.fences[slot]) { fprintf(stderr,"WINOID_DISPLAY_ERROR=fence_create_failed\n"); _glfwInputWindowCloseRequest(window); }
        } else metricDrops++;
    } else {
        rb.width=w; rb.height=h;
        target=winoidReadTarget(&sharedSlot);
        if(target) { rb.bind(0x88EB,0); rb.read(0,0,w,h,0x1908,0x1401,target); metricIssued++; ready=1; }
        else metricDrops++;
    }
    metricSubmit+=winoidNow()-started;
    rb.bindFramebuffer(0x8CA8,(unsigned int)framebuffer); rb.bind(0x88EB,(unsigned int)pack);
    rb.store(0x0D02,row); rb.store(0x0D03,skipRows); rb.store(0x0D04,skipPixels); rb.store(0x0D05,alignment);
    if(ready) {
        started=winoidNow();
        const unsigned char* output=target;
        if(!rb.bottomUp) {
            for(int y=0;y<h;y++) memcpy(flipped+(size_t)y*w*4,pixels+(size_t)(h-1-y)*w*4,(size_t)w*4);
            output=flipped;
        }
        const uint32_t header[]={w,h,(uint32_t)size};
        int sent=sharedFrames?winoidSharedSend(fd,w,h,sharedSlot):(writeAll(fd,header,sizeof(header))&&writeAll(fd,output,size));
        if(!sent)_glfwInputWindowCloseRequest(window);
        metricReads++;
        metricWrite+=winoidNow()-started;
    }
    metricFrame+=winoidNow()-frameStart;
}
